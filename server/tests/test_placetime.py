"""The time for a pinned place (placetime): which requests ask the time, the zone lookup, and the sentence fixed by code."""
from datetime import datetime, timezone

import pytest

from conftest import SID
from wakelark_bridge import placetime

# ---------------------------------------------------------------- the time with a pinned place

# 2026-11-06 20:41 UTC: 14:41 Friday in Chicago (CST), 20:41 Friday in London, 05:41 Saturday in Tokyo.
NOW = datetime(2026, 11, 6, 20, 41, tzinfo=timezone.utc)
PIN = "[location] 29.76000,-95.37000 [fixed place: {}]"


def zone_fetch(zone, calls=None):
    def fetch(url, params=None):
        if calls is not None:
            calls.append(params)
        if zone is None:
            raise OSError("offline")
        return {"timezone": zone}
    return fetch


@pytest.mark.parametrize("text,want", [
    ("what time is it", True), ("What's the time?", True), ("what is the time right now", True), ("what time is it now please", True),
    ("current time", True), ("tell me the time", True),
    ("what time does the store open", False), ("what time is it in Tokyo", False), ("what's the time in London", False),
    ("set a timer for five minutes", False), ("what's the weather", False), ("", False), (None, False),
])
def test_which_requests_are_clock_questions(text, want):
    assert placetime.is_time_question(text) is want


def test_the_fixed_place_label_is_read_from_the_location_line():
    assert placetime.fixed_label(PIN.format("Lake House")) == "Lake House"
    assert placetime.fixed_label("[location] 1.0,2.0 [fixed place]") == ""
    assert placetime.fixed_label("[location] 1.0,2.0 (±15 m)") is None
    assert placetime.fixed_label(None) is None


def phone_and_pin(pin_zone):
    from zoneinfo import ZoneInfo
    return NOW.astimezone(ZoneInfo(pin_zone)), NOW.astimezone(ZoneInfo("America/Chicago"))


@pytest.mark.parametrize("pin_zone,label,hour24,want", [
    ("Asia/Tokyo", "Tokyo", False, "It is 5:41 AM on Saturday in Tokyo, and 2:41 PM on Friday where you are."),   # another zone, another day
    ("Europe/London", "London", False, "It is 8:41 PM in London, and 2:41 PM where you are."),                      # another zone, same day
    ("Europe/London", "London", True, "It is 20:41 in London, and 14:41 where you are."),
    ("America/Chicago", "Chicago", False, "It is 2:41 PM in Chicago."),                                            # same zone: the phone adds nothing
    ("America/Indiana/Knox", "Knox", False, "It is 2:41 PM in Knox."),                                             # same offset, other id
])
def test_the_sentence_is_fixed_by_code(pin_zone, label, hour24, want):
    there, here = phone_and_pin(pin_zone)
    assert placetime.sentence(label, there, here, hour24) == want


def test_the_sentence_names_a_nameless_pin():
    there, here = phone_and_pin("Europe/London")
    assert placetime.sentence("", there, here) == "It is 8:41 PM in your pinned place, and 2:41 PM where you are."


def note(pin_zone, text="what time is it", loc=PIN.format("Houston"), tz="America/Chicago", location=(29.76, -95.37)):
    placetime._zones.clear()
    return placetime.time_note(text, location, loc, tz, False, zone_fetch(pin_zone), NOW)


def test_pinned_place_in_another_zone_gives_both_times():
    n = note("Europe/London")
    assert n.startswith("[time] ") and "It is 8:41 PM in Houston, and 2:41 PM where you are." in n


def test_pinned_place_in_the_same_zone_gives_one_time():
    n = note("America/Chicago")
    assert n.endswith("It is 2:41 PM in Houston.") and "where you are" not in n


def test_no_pin_no_line():
    assert note("Europe/London", loc="[location] 29.76000,-95.37000 (±15 m)") is None
    assert note("Europe/London", loc=None, location=None) is None


def test_other_requests_and_spoken_places_get_no_line():
    assert note("Europe/London", text="what's the weather") is None
    assert note("Europe/London", text="what time is it in Tokyo") is None


def test_the_zone_is_looked_up_once_for_a_pin():
    calls = []
    placetime._zones.clear()
    f = zone_fetch("Europe/London", calls)
    for _ in range(3):
        assert placetime.time_note("what time is it", (29.76, -95.37), PIN.format("Houston"), "America/Chicago", False, f, NOW)
    assert len(calls) == 1 and calls[0]["timezone"] == "auto"


def test_a_failed_lookup_says_so_in_fixed_words():
    n = note(None)
    assert "It is 2:41 PM where you are. I could not check the time in Houston." in n


@pytest.mark.parametrize("bad", ["", "../../etc", "x" * 60, "Not/AZone"])
def test_a_bad_zone_from_the_service_is_refused(bad):
    placetime._zones.clear()
    assert placetime.zone_for(1.0, 2.0, lambda url, params=None: {"timezone": bad}) is None


def test_phone_without_a_zone_header_falls_back_to_the_servers_clock():
    n = note("America/Chicago", tz=None)
    assert n.startswith("[time] ")


def test_the_bridge_gives_the_model_the_time_line(br, server, stub_turns, known_session, monkeypatch):
    placetime._zones.clear()
    monkeypatch.setattr(br.weather, "http_json", lambda url, params=None: {"timezone": "Asia/Tokyo"})
    h = {"x-timezone": "America/Chicago", "x-location": "29.76,-95.37", "x-location-mode": "fixed",
         "x-location-source": "fixed", "x-location-label": "Tokyo%20flat", "x-prefs": "time=24h;units=metric"}
    server.request("POST", "/v1/responses", {"input": "what time is it", "previous_response_id": SID}, h)
    t = stub_turns[0]["text"]
    assert "[time] " in t and " in Tokyo flat, and " in t and "where you are." in t
    server.request("POST", "/v1/responses", {"input": "set a timer for five minutes", "previous_response_id": SID}, h)
    assert "[time]" not in stub_turns[1]["text"]
    server.request("POST", "/v1/responses", {"input": "what time is it", "previous_response_id": SID}, {"x-timezone": "America/Chicago"})
    assert "[time]" not in stub_turns[2]["text"]


def test_the_time_line_does_not_break_a_yes(br):
    assert br.is_affirmative("[Thu 29 Oct 13:44] yes go ahead\n\n[time] The user asked the time. Say exactly this sentence: It is 2:41 PM in Houston.")
