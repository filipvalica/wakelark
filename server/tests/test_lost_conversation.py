"""A lost conversation: an unknown previous id sends a chat notice before the reply; a known session sends none."""
from conftest import SID, sse_events

# ---------------------------------------------------------------- a lost conversation


def test_an_unknown_previous_id_sends_a_chat_notice_before_the_reply(br, server, stub_turns):
    status, raw, _ = server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": "99999999-2222-4333-8444-555555555555"})
    kinds = [e for e, _ in sse_events(raw)]
    assert status == 200 and "response.wakelark_notice" in kinds
    assert kinds.index("response.created") < kinds.index("response.wakelark_notice")
    notice = dict(sse_events(raw))["response.wakelark_notice"]
    assert notice["chat"] == "New conversation"


def test_a_known_session_and_a_first_message_send_no_notice(br, server, stub_turns, known_session):
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": SID})
    assert "response.wakelark_notice" not in [e for e, _ in sse_events(raw)]
    _, raw2, _ = server.request("POST", "/v1/responses", {"input": "hello"})
    assert "response.wakelark_notice" not in [e for e, _ in sse_events(raw2)]
