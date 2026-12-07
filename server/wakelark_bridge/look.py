"""
Camera mode (POST /v1/look) and the photos attached to a turn: one stateless side call per frame,
the contract it must answer in, and the notes that carry what was seen into the next turn.

bridge.configure() hands this module the config, the log and image paths, the corrections function
and a "is this a session we created" check, so it never imports the bridge.
"""
import base64
import binascii
import json
import logging
import math
import re
import subprocess
import threading
import time
import uuid
from datetime import datetime
from pathlib import Path

from . import claude_cli
from .config import Config
from .inbox import note_safe

log = logging.getLogger("wakelark-bridge")

CFG = Config()
TURNS_LOG = IMAGE_DIR = None
correct = lambda text: text
known_session = lambda session_id: False

UUID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")


def configure(cfg: Config, turns_log: Path, image_dir: Path, correct_fn, known_session_fn) -> None:
    global CFG, TURNS_LOG, IMAGE_DIR, correct, known_session
    CFG, TURNS_LOG, IMAGE_DIR, correct, known_session = cfg, turns_log, image_dir, correct_fn, known_session_fn


class BadImage(ValueError):
    """An image that is not valid base64; answered with 400 before anything streams."""


def decode_image(b64: str) -> bytes:
    try:
        return base64.b64decode(b64, validate=True)
    except (binascii.Error, ValueError):
        raise BadImage("image data is not valid base64") from None


def save_images(images: list[tuple[str, str]], data: list[bytes] | None = None) -> list[str]:
    """Keep each photo on disk so the session can file it where it belongs. Raises BadImage before writing any.
    `data` is the already-decoded bytes of `images`, when the caller validated them."""
    data = data or [decode_image(b64) for _, b64 in images]
    IMAGE_DIR.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    paths = []
    for i, ((media, _), raw) in enumerate(zip(images, data)):
        ext = media.split("/")[1].replace("jpeg", "jpg")
        path = IMAGE_DIR / f"{stamp}-{uuid.uuid4().hex[:6]}-{i + 1}.{ext}"
        path.write_bytes(raw)
        paths.append(str(path))
    return paths


def photo_turn_text(text: str, paths: list[str]) -> str:
    '''
    The turn's words for photos attached from the phone. One photo reads exactly as it always has;
    several are the frames of one "take a look at this" pan, in the order taken (the phone sends 1 to 4).
    '''
    if len(paths) <= 1:
        return (text or "What do you see in this photo?") + "\n\n[Photo attached from the phone, saved at " + ", ".join(paths) + "]"
    return ((text or "What do you see in these photos?") + f"\n\n[{len(paths)} photos attached from the phone, frames of one scene "
            "taken while it panned, in the order taken, saved at " + ", ".join(paths) + "]")


LOOK_TIMEOUT_S = 25  # per attempt; a typical look takes about 4 s, a retry doubles it
LOOK_MAX_B64 = 4_000_000
LOOK_MAX_BOXES = 6
LOOK_EDGE_SLACK = 0.03  # keep equal to EDGE_SLACK in the app's camera/LookAnswer.kt
LOOK_REQUESTS = ("closer", "hold_still", "turn_light_on", "ask_assistant", "zoom_to")
LOOK_ROLES = ("pick", "avoid", "other")  # the item recommended, an item to skip, anything else
LOOK_MAX_FRAMES = 4  # a burst look sends up to this many frames in one call
LOOK_SAY_SENTENCES = 2  # spoken at most; the rest of the answer moves to "detail" (shown in the chat, never spoken)
LOOK_DETAIL_MAX = 700
LOOK_NEXT_MAX = 100  # the next step of a multi-step task, one short phrase the phone shows and says after the answer

_point = {"type": "array", "items": {"type": "number"}, "minItems": 2, "maxItems": 2}
_rect = {"type": "array", "items": {"type": "number"}, "minItems": 4, "maxItems": 4}
LOOK_SCHEMA = {
    "type": "object",
    "properties": {
        "say": {"type": "string"},
        "detail": {"type": "string"},
        "next": {"type": "string"},
        "speak": {"type": "boolean"},
        "boxes": {"type": "array", "maxItems": LOOK_MAX_BOXES, "items": {
            "type": "object",
            "properties": {"label": {"type": "string"}, "box": _rect, "confidence": {"type": "number"},
                           "role": {"type": "string"}, "frame": {"type": "integer"}},
            "required": ["label", "box", "confidence"]}},
        "arrow": {"anyOf": [{"type": "null"}, {"type": "object", "properties": {"from": _point, "to": _point},
                                                "required": ["from", "to"]}]},
        "request": {"anyOf": [{"type": "null"}, {"type": "string", "enum": list(LOOK_REQUESTS)}]},
        "crop": {"anyOf": [{"type": "null"}, _rect]},
    },
    "required": ["say", "speak", "boxes", "request", "crop"],
}


def split_say(text: str, keep: int = LOOK_SAY_SENTENCES) -> tuple[str, str]:
    '''
    Cuts [text] after its [keep]th sentence end: (spoken, rest). A dot is not a sentence end
    when it sits inside a token ("2.5 mm", "7 a.m.", "U.S."), after a known abbreviation
    ("Dr.", "vs."), or is followed by a lowercase letter. Text with [keep] sentences or fewer
    comes back whole with an empty rest.
    '''
    text = text.strip()
    ends = 0
    for m in re.finditer(r"[.!?]+[\"')\]]*(?=\s)", text):
        before = text[:m.start()].split()
        word = before[-1].lower().lstrip("\"'(") if before else ""
        rest = text[m.end():].lstrip()
        if not rest:
            break
        if m.group(0).startswith(".") and not re.search(r"[!?]", m.group(0)) and ("." in word or word in LOOK_ABBREVIATIONS):
            continue  # "7 a.m. Then", "Dr. Lee": the dot belongs to the word
        if rest[0].islower():
            continue
        ends += 1
        if ends == keep:
            return text[:m.end()].strip(), rest
    return text, ""


LOOK_ABBREVIATIONS = frozenset({"mr", "mrs", "ms", "dr", "vs", "etc", "approx", "st", "inc", "ft", "oz", "lb", "lbs"})


def cap_say(say: str, detail: str = "") -> tuple[str, str]:
    '''
    A spoken look answer is short: the pick, where it is, one key step. What follows the second
    sentence moves in front of the model's own "detail", which is shown in the chat and never spoken.
    '''
    spoken, rest = split_say(say)
    more = " ".join(p for p in (rest, (detail or "").strip()) if p)
    return spoken, more[:LOOK_DETAIL_MAX].strip()


def look_prompt(question: str, context: str, w: int, h: int, crop_box=None, zoomed: bool = False, frames: int = 1, compare: bool = False) -> str:
    """
    The side call's whole brief. It never sees the voice session, so the app sends the last
    few chat turns as `context`. Absolute pixels on the frame sent, because the model does
    poorly with normalized 0-1000 boxes.
    """
    images = f"Image 1 is the phone's camera frame, {w} x {h} pixels."
    if frames > 1:
        images = (f"Images 1 to {frames} are camera frames of one scene, {w} x {h} pixels each, taken a moment apart while the phone "
                  "was panned. An item can show in more than one: box it once, in the frame where it is clearest, and give each box "
                  "its frame number (1 to " + str(frames) + "). A box's coordinates are on the image its frame names. "
                  "Never ask for zoom_to or closer, and set crop to null.")
    if compare and frames == 2:
        images = (f"Image 1 is the earlier view they asked to compare with (\"the one before\"), image 2 is what the phone sees now; "
                  f"{w} x {h} pixels each. Compare the two to answer, and say which is which (\"the earlier one\", \"this one\"). "
                  "Box each item you mean in the image it is on and give each box its frame number (1 or 2), coordinates on that image. "
                  "Never ask for zoom_to or closer, and set crop to null.")
    if crop_box:
        images += (f" Image 2 is a close-up of the region {[round(v) for v in crop_box]} of image 1, "
                   "sent because you asked to look closer; read small text from it. All coordinates stay on image 1.")
    if zoomed:
        images += (" The phone already zoomed its camera toward the target and cut this picture to it from a full-resolution "
                   "photo: answer from it, and never ask for zoom_to or closer again.")
    asked = question.strip() or ("(They only said \"look\": answer the last thing asked in the conversation about this "
                                 "view, or say in a sentence what matters in it.)")
    return f"""You are the eyes of a voice assistant. The user is holding up a phone camera and talking hands-free; your "say" is read aloud to them.
{images}

Recent conversation, oldest first:
{context.strip() or "(none)"}

What they just said: {asked}

Answer as JSON only:
- say: at most two short spoken sentences: the pick, where it is, one key step (anything longer goes in detail). No markdown, lists or emoji. The phone can take and save a photo ("take a photo") and can zoom its camera and focus by itself (see request), so never tell them to move closer to something small and far when zoom_to will do. Read prices and labels only when you can actually read them; if a label is too small, say so.
- boxes: at most {LOOK_MAX_BOXES}, around the things your answer is about, as absolute pixels [x1, y1, x2, y2] on image 1 (0 <= x1 < x2 <= {w}, 0 <= y1 < y2 <= {h}), each with a one or two word label ("pick", "left one") and your confidence from 0 to 1 that the box is on the right thing, a role ("pick" for the item you recommend or the answer to what they asked, "avoid" for an item to skip, otherwise "other") and a frame (the image number, 1 when there is one image). When choosing among items, box the chosen one as pick and each item to skip as avoid. An empty list when there is nothing specific to point at.
- detail: text for the screen only, never spoken: the longer explanation, steps, specs or alternatives. An empty string when the short answer is enough.
- next: "" unless the task has more steps after this one (a shelf unit with several shelves, a list of items to find); then one short sentence naming only the next step, such as "Now the second shelf." Never repeat the answer in it.
- arrow: null, or {{"from": [x, y], "to": [x, y]}} on image 1 to show where to look or move.
- request: "zoom_to" when they want something far or small read or photographed (a license plate, a sign, a bulletin board, a label across the room) and it is visible in image 1: set crop to its [x1, y1, x2, y2] box on image 1 and say to a few words such as "Zooming in." (not spoken); the phone zooms in on it by itself, takes a full-resolution picture and asks you once more, so do not answer the question yet. Otherwise "closer" when a label or detail is too small to read (then set crop to the pixel box on image 1 to zoom into next), "hold_still" when the frame is blurred, "turn_light_on" when it is too dark, "ask_assistant" when what they said is not about the camera view at all (their files, calendar, a message, the web, the app itself, its settings or features, testing, reminders) so the main assistant should answer instead, otherwise null. With "ask_assistant", leave say empty: never mention another assistant or session.
- crop: null, or the [x1, y1, x2, y2] box on image 1 to look at closer next.
- speak: true."""


def watch_prompt(context: str, w: int, h: int, quiet: bool = False) -> str:
    """
    The brief for a watch-mode frame (tripod, hands busy). The app sent this frame because the
    scene changed and then held still, not because the user spoke. The default answer is
    silence: speak only when there is something worth interrupting for.
    """
    bar = ("Speak only for a safety problem (a hot tool, a blade, a spill, something about to fall) or a clear "
           "mismatch with what they said they are doing." if quiet else
           "Speak when you see a mistake, a missed step, a part in the wrong place, a safety problem, or the "
           "task looks finished. Stay silent for ordinary progress and for anything you already said.")
    return f"""You are the eyes of a voice assistant, glancing at a phone camera on a stand while the user works with their hands. Image 1 is the frame, {w} x {h} pixels. The scene just changed and then held still. Your "say" is read aloud, so it must be worth interrupting for.

Recent conversation and remarks, oldest first (the last thing they said is the task):
{context.strip() or "(none)"}

{bar}

Answer as JSON only:
- speak: false unless you have something worth saying. When false, say is "" and boxes is [].
- say: one short spoken sentence. No markdown, lists or emoji.
- boxes: at most {LOOK_MAX_BOXES} as absolute pixels [x1, y1, x2, y2] on image 1 (0 <= x1 < x2 <= {w}, 0 <= y1 < y2 <= {h}) around what your remark is about, each with a one or two word label and a confidence from 0 to 1. Empty when speak is false.
- arrow: null, or {{"from": [x, y], "to": [x, y]}} on image 1.
- request: null, "hold_still" when the frame is blurred, "turn_light_on" when it is too dark.
- crop: null."""


def validate_look(ans, w: int, h: int, watch: bool = False, zoomed: bool = False, frames: int = 1) -> tuple[dict, list[str]]:
    """
    The output contract checked in code, not trusted to the schema: boxes inside the frame,
    at most six, confidence 0 to 1. Returns (clean answer, problems); problems earn the
    model one retry, and the clean copy has every bad part dropped.
    """
    problems = []
    if not isinstance(ans, dict):
        return {"say": "", "boxes": [], "arrow": None, "request": None, "crop": None, "speak": True}, ["not a JSON object"]
    say = ans.get("say")
    # No "speak" at all with no words is the same silence (a small model may leave the key out).
    if watch and (ans.get("speak") is False or (ans.get("speak") is None and not str(ans.get("say") or "").strip())):
        # Watch mode: nothing worth saying is a valid answer, and it carries no drawing.
        return {"say": "", "speak": False, "boxes": [], "arrow": None, "request": None, "crop": None, "next": ""}, []
    if not isinstance(say, str) or not say.strip():
        problems.append("say is empty")
        say = ""
    say, detail = cap_say(say, ans.get("detail") if isinstance(ans.get("detail"), str) else "")
    nxt = ans.get("next")
    nxt = " ".join(nxt.split())[:LOOK_NEXT_MAX].strip() if isinstance(nxt, str) else ""

    def num(v):
        return isinstance(v, (int, float)) and not isinstance(v, bool) and v == v

    '''
    Same tolerance as the phone's LookAnswer parser (EDGE_SLACK): up to 3% past an edge is the
    model's imprecision, so it is clamped, not a broken rule; without it a box at x2 = 1030 on
    a 1024 frame cost a doubled look for a box the phone draws anyway.
    '''
    def clamp(v, dim):
        if not num(v) or v < -dim * LOOK_EDGE_SLACK or v > dim * (1 + LOOK_EDGE_SLACK):
            return None
        return min(max(float(v), 0.0), float(dim))

    def rect(r):
        if not isinstance(r, list) or len(r) != 4:
            return None
        c = [clamp(r[0], w), clamp(r[1], h), clamp(r[2], w), clamp(r[3], h)]
        if None in c or c[2] <= c[0] or c[3] <= c[1]:
            return None
        return c

    def point(pt):
        if not isinstance(pt, list) or len(pt) != 2:
            return None
        c = [clamp(pt[0], w), clamp(pt[1], h)]
        return None if None in c else c

    boxes = []
    raw = ans.get("boxes") or []
    if not isinstance(raw, list):
        problems.append("boxes is not a list")
        raw = []
    if len(raw) > LOOK_MAX_BOXES:
        problems.append(f"{len(raw)} boxes, at most {LOOK_MAX_BOXES}")
    for i, b in enumerate(raw[:LOOK_MAX_BOXES]):
        r = rect(b.get("box")) if isinstance(b, dict) else None
        if r is None:
            problems.append(f"box {i + 1} is not [x1, y1, x2, y2] inside the {w} x {h} frame")
            continue
        c = b.get("confidence")
        if not num(c) or not 0 <= c <= 1:
            problems.append(f"box {i + 1} confidence is not between 0 and 1")
            continue
        role = b.get("role") if b.get("role") in LOOK_ROLES else "other"
        fr = b.get("frame")
        fr = min(max(int(fr), 1), max(frames, 1)) if isinstance(fr, (int, float)) and not isinstance(fr, bool) and fr == fr and abs(fr) < 1e6 else 1
        boxes.append({"label": str(b.get("label") or "")[:40], "box": r, "confidence": float(c), "role": role, "frame": fr})
    arrow = ans.get("arrow")
    if arrow is not None:
        f, t = (point(arrow.get("from")), point(arrow.get("to"))) if isinstance(arrow, dict) else (None, None)
        if f is None or t is None:
            problems.append("arrow points are not inside the frame")
            arrow = None
        else:
            arrow = {"from": f, "to": t}
    request = ans.get("request")
    if request is not None and request not in LOOK_REQUESTS:
        problems.append(f"request {request!r} is not one of {', '.join(LOOK_REQUESTS)} or null")
        request = None
    crop = ans.get("crop")
    if crop is not None:
        crop = rect(crop)
        if crop is None:
            problems.append("crop is not a box inside the frame")
    if request in ("zoom_to", "closer") and (zoomed or frames > 1):
        request = None  # the picture is already zoomed, or a pan has no single view to zoom: one extra round at most
        crop = None
    elif request == "zoom_to" and crop is None and not boxes:
        problems.append("zoom_to needs crop (or a box) around the target on image 1")
    if frames > 1:
        crop = None
    clean = {"say": say.strip(), "detail": detail, "next": nxt, "speak": ans.get("speak") is not False, "boxes": boxes,
             "arrow": arrow, "request": request, "crop": crop}
    return clean, problems


'''
After a look, the next session turn carries one text line about it, so the conversation knows
what was said about the camera view without ever holding the image (a frame kept in a
conversation is paid for again on every later turn). In memory only: a bridge restart drops
undelivered notes, which costs a line of context. Only the last few count, and looks for a
session id the bridge never created are dropped, so any well-formed UUID cannot park lines.
'''
CAMERA_NOTES: dict[str, list[str]] = {}
CAMERA_NOTES_GUARD = threading.Lock()
CAMERA_NOTES_MAX = 3


def queue_camera_note(session_id: str | None, say: str, saved: list[str]) -> None:
    if not session_id or not say:
        return
    if not known_session(session_id):
        return
    line = "[camera] I looked: " + note_safe(say)[:500]
    if saved:
        line += f" (frame saved at {saved[0]})"
    with CAMERA_NOTES_GUARD:
        notes = CAMERA_NOTES.setdefault(session_id, [])
        notes.append(line)
        del notes[:-CAMERA_NOTES_MAX]


def camera_note(session_id: str) -> str | None:
    '''The queued [camera] lines for this session, taken once, or None.'''
    with CAMERA_NOTES_GUARD:
        notes = CAMERA_NOTES.pop(session_id, [])
    return "\n".join(notes) or None


def camera_notes_restore(session_id: str, note: str | None) -> None:
    '''
    Put back the lines camera_note took, when the turn that carried them failed (barge-in
    kill, spawn or exit error): the model never saw them (review 2026-10-29). They go in
    front of any look queued since, and the cap still holds.
    '''
    if not note:
        return
    with CAMERA_NOTES_GUARD:
        notes = note.split("\n") + CAMERA_NOTES.get(session_id, [])
        CAMERA_NOTES[session_id] = notes[-CAMERA_NOTES_MAX:]


def _append_jsonl(path: Path, rec: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a") as f:
        f.write(json.dumps(rec) + "\n")


def _default_look(images, prompt, schema, model, timeout):
    return claude_cli.look(CFG.resolved_claude_bin(), images, prompt, schema, model, timeout, CFG.look_effort,
                           env=CFG.child_env())


def handle_look(body: dict, app_version: str | None = None, look_fn=None) -> tuple[int, dict]:
    """
    POST /v1/look: one stateless side call per frame. Never touches a Session.
    body: {session_id, image (base64 JPEG) or images (burst of 1 to LOOK_MAX_FRAMES), width, height, crop? {image, box},
    mode, question, context, zoomed?, compare?, quiet?}
    """
    look_fn = look_fn or _default_look
    t0 = time.time()
    burst = body.get("images")
    if isinstance(burst, list) and burst:
        # A burst look: 1 to LOOK_MAX_FRAMES frames of one scene in one call; "image" is the single-frame form.
        if len(burst) > LOOK_MAX_FRAMES or not all(isinstance(b, str) and b and len(b) <= LOOK_MAX_B64 for b in burst):
            return 400, {"error": f"images must be 1 to {LOOK_MAX_FRAMES} base64 pictures"}
        body = {**body, "image": burst[0]}
    else:
        burst = None
    image = body.get("image")
    if not isinstance(image, str) or not image or len(image) > LOOK_MAX_B64:
        return 400, {"error": "image missing or too large"}
    try:
        w, h = int(body.get("width")), int(body.get("height"))
    except (TypeError, ValueError):
        return 400, {"error": "width and height are required"}
    if not (16 <= w <= 4096 and 16 <= h <= 4096):
        return 400, {"error": "bad frame size"}
    images = [("image/jpeg", b) for b in (burst or [image])]
    crop = body.get("crop") if isinstance(body.get("crop"), dict) and len(images) == 1 else None
    crop_box = None
    if crop and isinstance(crop.get("image"), str) and len(crop["image"]) <= LOOK_MAX_B64:
        images.append(("image/jpeg", crop["image"]))
        crop_box = crop.get("box")
        if crop_box is None:
            crop_box = [0, 0, w, h]
        elif not (isinstance(crop_box, list) and len(crop_box) == 4 and all(
                isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v) for v in crop_box)):
            return 400, {"error": "crop.box must be four numbers"}
    try:
        raw = [decode_image(b64) for _, b64 in images]
    except BadImage as e:
        return 400, {"error": str(e)}
    question = correct(str(body.get("question") or "")[:2000])
    context = str(body.get("context") or "")[:6000]
    sid = body.get("session_id")
    session_id = sid if isinstance(sid, str) and UUID_RE.match(sid) else None
    watch = body.get("mode") == "watch"
    zoomed = body.get("zoomed") is True
    if watch:
        images = images[:1]
    frames = len(images) if crop_box is None else 1
    compare = body.get("compare") is True and frames == 2 and not watch  # the earlier answered frame, then the live one
    prompt = watch_prompt(context, w, h, body.get("quiet") is True) if watch else look_prompt(question, context, w, h, crop_box, zoomed, frames, compare)
    model = CFG.watch_model if watch else CFG.look_model

    rec = {"ts": datetime.now().isoformat(timespec="seconds"), "kind": "look", "session": session_id,
           "model": model, "mode": str(body.get("mode") or "find")[:20], "user": question, "user_raw": None,
           "reply": "", "tools": [], "tool_inputs": [],
           "app_version": app_version, "attempts": 0, "cost_usd": 0.0, "tokens": {}, "error": None, "images": []}
    tokens: dict = {}
    clean, problems, errors = None, [], []  # problems: contract breaks in an answer; errors: the CLI failing (never fed back)
    try:
        for attempt in (1, 2):
            rec["attempts"] = attempt
            p = prompt if not problems else (prompt + "\n\nYour previous answer broke these rules: "
                                             + "; ".join(problems) + ". Answer again, following them exactly.")
            try:
                ans, result = look_fn(images, p, LOOK_SCHEMA, model, LOOK_TIMEOUT_S)
            except RuntimeError as e:
                ans, result = None, {}
                errors.append(str(e)[:200])
                log.warning("look attempt %d failed: %s", attempt, e)
            except subprocess.TimeoutExpired:
                if clean is None:
                    raise
                log.warning("look attempt %d timed out; speaking attempt 1's answer", attempt)
                break
            rec["cost_usd"] = round(rec["cost_usd"] + (result.get("total_cost_usd") or 0.0), 6)
            for k, v in (result.get("usage") or {}).items():
                if k in ("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens", "output_tokens") \
                        and isinstance(v, (int, float)):
                    tokens[k] = tokens.get(k, 0) + v
            if ans is None:
                continue
            clean, problems = validate_look(ans, w, h, watch, zoomed, frames)
            if not problems:
                break
            log.info("look attempt %d broke the contract: %s", attempt, "; ".join(problems))
    except subprocess.TimeoutExpired:
        rec.update(error="timeout", tokens=tokens, total_ms=int((time.time() - t0) * 1000))
        _append_jsonl(TURNS_LOG, rec)
        return 504, {"error": "timeout"}
    rec["tokens"] = tokens
    if errors:
        rec["cli_errors"] = errors
    if not clean or (not clean["say"] and not (watch and not clean["speak"])):
        rec.update(error="; ".join(problems + errors)[:500] or "no answer", total_ms=int((time.time() - t0) * 1000))
        _append_jsonl(TURNS_LOG, rec)
        return 502, {"error": "no usable answer"}
    if problems:
        clean.update(boxes=[], arrow=None, crop=None)  # the retry still broke the rules: speak, draw nothing
        rec["contract_problems"] = problems
    # zoom_to with nothing to aim at cannot be acted on by the phone.
    if clean["request"] == "zoom_to" and not clean["crop"] and not clean["boxes"]:
        rec.update(error="zoom_to without a target", total_ms=int((time.time() - t0) * 1000))
        _append_jsonl(TURNS_LOG, rec)
        return 502, {"error": "no usable answer"}
    # Frames that got an answer are kept like photos; a hand-off to the main assistant is not an answer,
    # and a watch frame with nothing to say is not kept at all (spec §3.4).
    # "zoom_to" is the phone's cue to zoom and ask again: that wide frame is not an answer, so no note and no kept frame.
    answered = clean["request"] not in ("ask_assistant", "zoom_to") and not (watch and not clean["speak"])
    saved = save_images(images, raw) if answered else []
    if answered:
        queue_camera_note(session_id, " ".join(p for p in (clean["say"], clean.get("detail", ""), clean.get("next", "")) if p), saved)
    rec.update(reply=clean["say"], images=saved, total_ms=int((time.time() - t0) * 1000),
               boxes=len(clean["boxes"]), request=clean["request"], spoke=clean["speak"], frames=frames)
    _append_jsonl(TURNS_LOG, rec)
    return 200, {**clean, "frame": [w, h], "saved": saved, "ms": rec["total_ms"], "cost_usd": rec["cost_usd"]}
