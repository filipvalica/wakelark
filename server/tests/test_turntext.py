"""The lead-in filter (turntext.LeadInFilter): a sentence said before a tool call is dropped when the answer follows."""

from wakelark_bridge import turntext



def lead_run(events, cap=None):
    sent = []
    f = turntext.LeadInFilter(sent.append, **({"cap": cap} if cap else {}))
    for e in events:
        f.event(e)
    f.finish()
    return "".join(sent), f


def _txt(s):
    return [{"type": "content_block_start", "content_block": {"type": "text"}},
            {"type": "content_block_delta", "delta": {"type": "text_delta", "text": s}},
            {"type": "content_block_stop"}]


TOOL = [{"type": "content_block_start", "content_block": {"type": "tool_use", "name": "Bash"}},
        {"type": "content_block_stop"}, {"type": "message_delta", "delta": {"stop_reason": "tool_use"}}, {"type": "message_stop"}]


def test_the_three_v51_drive_repeats_are_inside_the_cap():
    # first blocks of 212, 231 and 288 characters on the 2026-11-03 drive: each was said, a tool ran, then it was said again
    for n in (212, 231, 288):
        first = ("The screenshot shows the line twice in the chat. " * 7)[:n]
        out, f = lead_run(_txt(first) + TOOL + _txt("It shows it twice.") + [{"type": "message_stop"}])
        assert out == "It shows it twice." and f.dropped == [first]


def test_lead_in_is_dropped_when_text_follows_the_tool():
    out, f = lead_run(_txt("Let me check that.") + TOOL + _txt("Your next alarm is at 7.") + [{"type": "message_stop"}])
    assert out == "Your next alarm is at 7." and f.dropped == ["Let me check that."] and f.reply == out


def test_lead_in_is_spoken_when_nothing_follows_the_tool():
    out, _ = lead_run(_txt("Done, filed it.") + TOOL)
    assert out == "Done, filed it."


def test_plain_answers_are_unchanged_short_and_long():
    assert lead_run(_txt("Yes.") + [{"type": "message_stop"}])[0] == "Yes."
    long = "This is a longer answer that goes past the lead-in length and streams at once. " * (turntext.LEAD_IN_CAP // 40)
    sent = []
    f = turntext.LeadInFilter(sent.append)
    f.event({"type": "content_block_start", "content_block": {"type": "text"}})
    f.event({"type": "content_block_delta", "delta": {"type": "text_delta", "text": long}})
    assert "".join(sent) == long    # streamed before the block ends
    f.finish()
    assert "".join(sent) == long


def test_a_long_lead_in_streams_and_the_answer_is_separated():
    lead = "I will look through your calendar and your notes. " * 9
    out, f = lead_run(_txt(lead) + TOOL + _txt("Found it.") + [{"type": "message_stop"}])
    assert len(lead) > turntext.LEAD_IN_CAP
    assert out == lead + " Found it." and f.dropped == [] and f.reply == lead + "\nFound it."


def test_two_tool_calls_drop_every_lead_in():
    out, f = lead_run(_txt("Checking.") + TOOL + _txt("One more look.") + TOOL + _txt("All set.") + [{"type": "message_stop"}])
    assert out == "All set." and f.dropped == ["Checking.", "One more look."]


def test_tool_message_end_does_not_flush_the_held_lead_in():
    sent = []
    f = turntext.LeadInFilter(sent.append)
    for e in _txt("Let me check.") + TOOL:
        f.event(e)
    assert sent == []          # still held while the tool runs
    for e in _txt("Answer.") + [{"type": "message_stop"}]:
        f.event(e)
    assert "".join(sent) == "Answer."
