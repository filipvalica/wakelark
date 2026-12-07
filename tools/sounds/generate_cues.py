#!/usr/bin/env python3
"""
Generate the app's own cue sounds into app/src/main/res/raw.

Why this exists (2026-10-29): most cues in res/raw had no recorded origin, so they could
not ship in a public release. Each one was measured (length, pitch contour, envelope) and
replaced by a synthesized cue of the same role and character, written by this script.
The output is the project's own work, released under CC0 1.0 (see docs/SOUNDS.md).

Standard library only, no randomness: running it again gives byte-identical files (on the
same platform; another libm may round a few samples differently), so a
change to a cue shows up as a change to this script.

Conventions (docs/SOUNDS.md): the listening cue rises, the end cue falls, cancel sits low
as two separate notes; mono, 44.1 kHz, 16-bit PCM, peak at -6 dBFS.

Usage: python3 tools/sounds/generate_cues.py [--out DIR] [--check]
  --check  exit 1 if any file on disk differs from what the script would write, or if a file
           shares a generated cue's name with another extension (a build error in Android);
           without --check such a file is deleted
"""
import argparse
import io
import math
import os
import struct
import sys
import wave

SR = 44100
PEAK = 10 ** (-6 / 20)  # -6 dBFS, the level every cue in the app is matched to
REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEFAULT_OUT = os.path.join(REPO, "app", "src", "main", "res", "raw")


def silence(sec):
    return [0.0] * int(round(sec * SR))


def tone(f0, sec, f1=None, attack=0.004, release=0.02, decay=None, partials=((1, 1.0),), soft_attack=False):
    """
    One note. f0 -> f1 is an exponential glide (pitch moves evenly in musical steps).
    Envelope: linear attack (a raised cosine when soft_attack is set, for a cue that plays
    every two seconds and must not start with a knock), then either a sustain with a cosine
    release, or (decay set) an exponential fall with that time constant. Short ramps keep the
    edges click-free.
    partials: (harmonic multiple, amplitude) pairs, for a little warmth over a bare sine.
    """
    n = int(round(sec * SR))
    f1 = f0 if f1 is None else f1
    out = []
    phase = 0.0
    a_n = max(1, int(attack * SR))
    r_n = max(1, int(release * SR))
    for i in range(n):
        t = i / SR
        f = f0 * (f1 / f0) ** (i / max(1, n - 1))
        phase += 2 * math.pi * f / SR
        s = sum(a * math.sin(k * phase) for k, a in partials)
        if i < a_n:
            env = 0.5 * (1 - math.cos(math.pi * i / a_n)) if soft_attack else i / a_n
        elif decay is not None:
            env = math.exp(-(t - attack) / decay)
        else:
            env = 1.0
        if i >= n - r_n:  # always fade the last samples to zero
            env *= 0.5 * (1 + math.cos(math.pi * (i - (n - r_n)) / r_n))
        out.append(s * env)
    return out


def mix(*parts):
    n = max(len(p) for p in parts)
    return [sum(p[i] for p in parts if i < len(p)) for i in range(n)]


def cat(*parts):
    out = []
    for p in parts:
        out.extend(p)
    return out


WARM = ((1, 1.0), (2, 0.12))  # soft second harmonic, so cues are not a bare test tone

# name -> (role, how it is made). Lengths and pitches follow the cue each one replaced.
CUES = {
    # Listening (default): two short rising steps with a gap between, as the cue it replaced
    # did (spectral peaks near 1.09, 1.4 and 1.87 kHz, a dip of about 18 dB in the middle):
    # 1.1 to 1.45 kHz, a 20 ms gap, then 1.45 to 1.9 kHz. 160 ms in all. Two steps, not one
    # glide: existing users know the two-step shape.
    "ack_tone": lambda: cat(
        tone(1100, 0.07, f1=1450, attack=0.012, release=0.015, partials=WARM, soft_attack=True),
        silence(0.02),
        tone(1450, 0.07, f1=1900, attack=0.008, release=0.03, partials=WARM, soft_attack=True),
    ),
    # Listening choice, also "paused" and the missed-wake confirm: one short 800 Hz blip.
    "ack_chirp_01": lambda: tone(800, 0.077, attack=0.003, release=0.025, partials=WARM),
    # Listening choice: two notes a fifth apart, rising (660 then 990 Hz).
    "ack_chirp_02": lambda: cat(
        tone(660, 0.08, attack=0.003, release=0.012, partials=WARM),
        tone(990, 0.137, attack=0.003, release=0.05, partials=WARM),
    ),
    # Thinking tick (default): a soft wooden knock. It plays every two seconds through every
    # thinking pause, so it must swell in rather than start with a hit: a 25 ms raised-cosine
    # attack to a peak near 30 ms, a body of two inharmonic partials, and one short accent at
    # the peak (the old file had the same crest, about 11 dB between its sample peak and its
    # loudest 5 ms). Measured against the file it replaced: active-part RMS within 1 dB
    # (-22 dB vs -23 dB), first 10 ms -34 dB vs -33 dB, peak at 31 ms vs 32 ms, both
    # peak-normalized to -6 dBFS. The attack must be soft (25 ms): a 1 ms attack measures 5 dB
    # louder overall and 10 dB hotter at the onset. Kept to 120 ms so the loop's spacing is silence.
    "thinking_tick": lambda: mix(
        tone(430, 0.12, attack=0.025, release=0.02, decay=0.03, soft_attack=True),
        [0.4 * s for s in tone(985, 0.12, attack=0.025, release=0.02, decay=0.015, soft_attack=True)],
        silence(0.028) + [2.0 * s for s in tone(1500, 0.006, attack=0.002, release=0.003)],
    ),
    # Thinking tick choice: a bright 15 ms click at 1.3 kHz, in a 40 ms file.
    "processing_tick": lambda: cat(
        tone(1318, 0.016, attack=0.0005, release=0.004, decay=0.006), silence(0.024)
    ),
    # Thinking tick choice: a short soft beep at 1.2 kHz.
    "tick_click_01": lambda: tone(1200, 0.097, attack=0.004, release=0.03, partials=WARM),
    # End choice: three falling notes (C6, A5, E5), the last left to ring out.
    "end_chime_02": lambda: cat(
        tone(1047, 0.18, attack=0.004, release=0.015, partials=WARM),
        tone(880, 0.20, attack=0.004, release=0.015, partials=WARM),
        tone(659, 0.27, attack=0.004, release=0.06, decay=0.09, partials=WARM),
    ),
    # End choice: one low held note (C5) with a gentle fall-off.
    "end_chime_03": lambda: tone(523, 0.40, attack=0.005, release=0.11, partials=WARM),
    # "Heard you" choice: one short mid note at 660 Hz (flat; the default is stt_accept_fall).
    "stt_accept_01": lambda: tone(660, 0.12, attack=0.004, release=0.03, partials=WARM),
    # "Heard you" (default): the mic has closed on what was said. One short falling step,
    # 660 down to 500 Hz in 140 ms with a 20 ms raised-cosine attack so it never knocks, the
    # mirror of the rising listening cue. It plays on every turn, so it is soft and brief.
    "stt_accept_fall": lambda: tone(660, 0.14, f1=500, attack=0.02, release=0.05, partials=WARM, soft_attack=True),
    # Error (the session ended on repeated failures, or a stuck listen was re-armed): one low
    # 330 Hz note, 150 ms, 20 ms soft attack. Low and single, so it cannot be taken for the
    # rising listening cue or the two-note cancel.
    "error_tone": lambda: tone(330, 0.15, attack=0.02, release=0.05, partials=WARM, soft_attack=True),
    # Done (a phone action finished, v52): one clear bell-like note at D6 (1175 Hz) with a fast
    # fall-off, 190 ms. A single note that neither rises (listening) nor falls (end), higher and
    # longer than the 800 Hz listening blip, so "I did it" is not heard as "I'm listening".
    "done_tone": lambda: tone(1175, 0.19, attack=0.004, release=0.04, decay=0.07, partials=WARM),
    # Cancelled: two separate low notes, falling (E5 then A4), each decaying.
    "cancel_tone": lambda: cat(
        tone(659, 0.14, attack=0.003, release=0.01, decay=0.09, partials=WARM),
        tone(440, 0.29, attack=0.003, release=0.04, decay=0.11, partials=WARM),
    ),
}


def render(samples):
    """Normalize to -6 dBFS peak and encode as a mono 16-bit wav (bytes)."""
    peak = max(abs(s) for s in samples)
    scale = PEAK / peak
    pcm = b"".join(struct.pack("<h", int(round(s * scale * 32767))) for s in samples)
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm)
    return buf.getvalue()


def clashes(out):
    """
    Files in [out] that share a basename with a generated cue but not its extension. Android
    refuses to build with both ("Duplicate resources"), and the baseline tree had the same
    names as .ogg (ack_chirp_01, ack_chirp_02, end_chime_02, end_chime_03, stt_accept_01,
    tick_click_01), so running the generator over it left both (review, 2026-10-29).
    """
    if not os.path.isdir(out):
        return []
    return sorted(
        f for f in os.listdir(out)
        if os.path.splitext(f)[0] in CUES and not f.endswith(".wav")
    )


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[1])
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    stale = []
    clash = clashes(args.out)
    if clash and not args.check:
        for f in clash:
            os.remove(os.path.join(args.out, f))
            print(f"removed {f} (same cue name as a generated .wav)")
        clash = []
    for name, make in CUES.items():
        data = render(make())
        path = os.path.join(args.out, name + ".wav")
        if args.check:
            try:
                with open(path, "rb") as f:
                    if f.read() != data:
                        stale.append(name)
            except FileNotFoundError:
                stale.append(name)
            continue
        with open(path, "wb") as f:
            f.write(data)
        print(f"{name}.wav  {len(data) - 44} bytes of audio")
    if clash:
        print("same name as a generated cue, different extension (delete them, or run without --check): "
              + ", ".join(clash), file=sys.stderr)
    if stale:
        print("differs from the generator: " + ", ".join(stale), file=sys.stderr)
    return 1 if stale or clash else 0


if __name__ == "__main__":
    sys.exit(main())
