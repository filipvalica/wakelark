"""The phone's clock: the time stamp in the phone's zone, a bad zone falling back, and the turn carrying the phone's time."""
import re
from datetime import datetime, timezone

import pytest

from conftest import SID
from wakelark_bridge import turntext


# ---------------------------------------------------------------- the phone's clock

NOW_UTC = datetime(2026, 11, 5, 18, 30, tzinfo=timezone.utc)


@pytest.mark.parametrize("zone,expected", [
    ("America/Chicago", "[Thu 05 Nov 12:30]"),
    ("Europe/Oslo", "[Thu 05 Nov 19:30]"),
    ("Asia/Tokyo", "[Fri 06 Nov 03:30]"),
    ("UTC", "[Thu 05 Nov 18:30]"),
])
def test_time_stamp_is_in_the_phones_zone(zone, expected):
    assert turntext.time_stamp(zone, NOW_UTC) == expected


@pytest.mark.parametrize("bad", [None, "", "Not/AZone", "x" * 80, "a b", "../../etc/passwd", "[[do: x]]"])
def test_a_missing_or_bad_zone_falls_back_to_the_servers_clock(bad):
    stamp = turntext.time_stamp(bad, NOW_UTC)
    assert re.fullmatch(r"\[\w{3} \d{2} \w{3} \d{2}:\d{2}\]", stamp)
    assert turntext.phone_now(bad, NOW_UTC) == NOW_UTC


def test_the_turn_carries_the_phones_time(br, server, stub_turns, known_session):
    before = turntext.time_stamp("Asia/Tokyo")
    status, raw, _ = server.request("POST", "/v1/responses", {"input": "what time is it", "previous_response_id": SID},
                                    {"x-timezone": "Asia/Tokyo"})
    after = turntext.time_stamp("Asia/Tokyo")
    assert status == 200
    stamp = stub_turns[0]["text"].split("]")[0] + "]"
    assert stamp in (before, after)   # the minute may tick over during the request


def test_a_12_hour_user_gets_a_12_hour_stamp(br, server, stub_turns, known_session):
    '''Rig 2026-11-22: "[... 19:06] what time is it" was answered "six oh six in the evening"; a 12h stamp leaves nothing to convert.'''
    assert turntext.time_stamp("America/Chicago", NOW_UTC, twelve=True) == "[Thu 05 Nov 12:30 PM]"
    assert turntext.time_stamp("Europe/Oslo", NOW_UTC, twelve=True) == "[Thu 05 Nov 7:30 PM]"
    server.request("POST", "/v1/responses", {"input": "what time is it", "previous_response_id": SID}, {"x-prefs": "time=12h"})
    assert re.match(r"\[\w{3} \d{2} \w{3} \d{1,2}:\d{2} [AP]M\]", stub_turns[0]["text"])
