"""One location resolver behind weather and "nearest X": spoken places, the four modes, the free weather source (offline)."""
import pytest

from wakelark_bridge import locationresolve as lr
from wakelark_bridge import weather

from conftest import SID


@pytest.mark.parametrize("text,want", [
    ("weather in 62701", "62701"),
    ("what's the weather for 62701-1234", "62701"),
    ("what's the weather in Austin, Texas?", "Austin, Texas"),
    ("weather in Austin Texas tomorrow", "Austin Texas"),
    ("nearest gas station in Springfield, Illinois", "Springfield, Illinois"),
    ("weather for the weekend in Paris", "Paris"),
    ("weather in New York City right now", "New York City"),
    ("what is the weather at home", lr.HOME),
    ("nearest pharmacy near my house", lr.HOME),
    ("what's the weather", None),
    ("is it raining in the area", None),
    ("weather in my backyard", None),
    ("put the umbrella in the car", None),
    ("remember to call sam in Austin", None),     # not a location request
    ("nearest gas station", None),
    ("weather in 10,001", "10001"),               # the recognizer writes a spoken zip as a number
    ("weather in 10 001", "10001"),
    ("nearest gas station near 62,701", "62701"),
    ("weather in 10,001,000", None),
])
def test_spoken_place(text, want):
    assert lr.spoken_place(text) == want


@pytest.mark.parametrize("text,want", [
    ("what's the weather", True), ("nearest gas station", True), ("coffee shops nearby", True),
    ("set a timer", False), ("tell me a joke", False), ("", False), (None, False),
])
def test_needs_location(text, want):
    assert lr.needs_location(text) is want


@pytest.mark.parametrize("mode,text,has_loc,expect", [
    # spoken place wins in every mode
    ("send", "weather in 62701", True, "Spoken place: 62701"),
    ("none", "weather in Austin, Texas", False, "Spoken place: Austin, Texas"),
    ("fixed", "nearest gas station in Paris", True, "Spoken place: Paris"),
    # no spoken place
    ("none", "what's the weather", False, "sent no location"),
    ("ask", "nearest pharmacy", False, "sent no location"),
    ("send", "what's the weather", False, "sent no location"),
    ("send", "what's the weather", True, None),
    ("fixed", "what's the weather", True, None),
    ("fixed", "weather at home", True, "fixed place"),
    ("send", "weather at home", True, "no home place"),
    (None, "what's the weather", False, None),        # older app: nothing to say
    ("none", "set a timer", False, None),
])
def test_place_note(mode, text, has_loc, expect):
    note = lr.place_note(mode, text, has_loc)
    if expect is None:
        assert note is None
    else:
        assert note and expect in note


def test_turn_lines_drops_the_position_when_a_place_is_spoken_and_marks_the_fixed_place():
    loc = "[location] 40.69000,-74.04000 (5 s old)"
    assert lr.turn_lines("send", None, None, "weather in 62701", loc)[0] is None
    got, _ = lr.turn_lines("fixed", "fixed", "Lake%20House%5Binject%5D", "what's the weather", "[location] 40.69000,-74.04000")
    assert got == "[location] 40.69000,-74.04000 [fixed place: Lake Houseinject]"
    assert lr.turn_lines("bogus", None, None, "what's the weather", None)[1] is None   # unknown mode is ignored


ZIP_JSON = {"places": [{"place name": "Springfield", "latitude": "39.80", "longitude": "-89.64", "state abbreviation": "IL"}]}
GEO_JSON = {"results": [
    {"name": "Austin", "latitude": 44.67, "longitude": -92.97, "admin1": "Minnesota", "country_code": "US"},
    {"name": "Austin", "latitude": 30.27, "longitude": -97.74, "admin1": "Texas", "country_code": "US"},
]}
FC_JSON = {
    "current": {"temperature_2m": 71.6, "weather_code": 2, "wind_speed_10m": 8.2},
    "daily": {"time": ["2026-11-05", "2026-11-06"], "temperature_2m_max": [78.1, 70], "temperature_2m_min": [60.4, 55],
              "precipitation_probability_max": [10, 60], "weather_code": [1, 63]},
}


def springfield_austin_fetch(calls):
    def fetch(url, params=None):
        calls.append((url, params))
        if url.startswith(weather.ZIP_URL):
            return ZIP_JSON
        if url == weather.GEOCODE_URL:
            return GEO_JSON
        if url == weather.FORECAST_URL:
            return FC_JSON
        raise AssertionError(url)
    return fetch


def test_zip_uses_the_zip_source_and_state_picks_between_cities():
    calls = []
    g = weather.geocode("62701", springfield_austin_fetch(calls))
    assert g["label"] == "Springfield, IL" and abs(g["lat"] - 39.80) < 1e-6 and calls[0][0].startswith(weather.ZIP_URL)
    g = weather.geocode("Austin, Texas", springfield_austin_fetch([]))
    assert g["lat"] == 30.27 and g["label"] == "Austin, Texas"
    assert weather.geocode("Austin TX", springfield_austin_fetch([]))["lat"] == 30.27
    assert weather.geocode("Austin Minnesota", springfield_austin_fetch([]))["lat"] == 44.67


def test_unknown_place_raises_and_cli_says_so(capsys):
    empty = lambda url, params=None: {}
    with pytest.raises(weather.PlaceNotFound):
        weather.geocode("Nowhereville", empty)
    assert weather.main(["--place", "Nowhereville"], empty) == 2
    assert "couldn't find that place" in capsys.readouterr().out


def test_report_is_short_plain_and_has_no_coordinates(capsys):
    calls = []
    assert weather.main(["--place", "Austin, Texas", "--days", "2"], springfield_austin_fetch(calls)) == 0
    out = capsys.readouterr().out
    assert out.splitlines()[0].startswith("Austin, Texas now: 72 degrees, partly cloudy")
    assert "Tomorrow: rain, high 70, low 55, 60 percent" in out
    fc = calls[-1][1]
    assert fc["temperature_unit"] == "fahrenheit" and fc["wind_speed_unit"] == "mph" and fc["timezone"] == "auto"
    assert "30.27" not in out


def test_a_spoken_place_beats_coordinates_and_units_follow_the_country(capsys):
    calls = []
    assert weather.main(["--request", "weather in Austin, Texas", "--lat", "48.85", "--lon", "2.35"], springfield_austin_fetch(calls)) == 0
    assert calls[-1][1]["latitude"] == "30.2700"
    calls.clear()
    capsys.readouterr()
    assert weather.main(["--lat", "48.85", "--lon", "2.35", "--label", "the fixed place"], springfield_austin_fetch(calls)) == 0
    assert calls[-1][1]["temperature_unit"] == "celsius"
    assert capsys.readouterr().out.startswith("the fixed place now")


def test_coordinates_out_of_range_are_refused_politely(capsys):
    assert weather.main(["--lat", "95", "--lon", "2"], springfield_austin_fetch([])) == 2


def test_every_request_names_itself():
    assert "wakelark" in weather.USER_AGENT.lower() and len(weather.USER_AGENT) > 20


def test_bridge_adds_place_note_and_drops_the_position(br, server, stub_turns, known_session):
    h = {"x-location": "40.69,-74.04;acc=15;age=20", "x-location-mode": "send"}
    server.request("POST", "/v1/responses", {"input": "weather in 62701", "previous_response_id": SID}, h)
    t = stub_turns[0]["text"]
    assert "[place] Spoken place: 62701" in t and "[location]" not in t
    server.request("POST", "/v1/responses", {"input": "what's the weather", "previous_response_id": SID}, h)
    assert "[location] 40.69000,-74.04000" in stub_turns[1]["text"] and "[place]" not in stub_turns[1]["text"]
    server.request("POST", "/v1/responses", {"input": "what's the weather", "previous_response_id": SID}, {"x-location-mode": "none"})
    assert "[place] The phone sent no location" in stub_turns[2]["text"]
    server.request("POST", "/v1/responses", {"input": "what's the weather", "previous_response_id": SID},
                   {"x-location": "40.69,-74.04", "x-location-mode": "fixed", "x-location-source": "fixed", "x-location-label": "Lake%20House"})
    assert "[fixed place: Lake House]" in stub_turns[3]["text"]
    server.request("POST", "/v1/responses", {"input": "set a timer for five minutes", "previous_response_id": SID}, {"x-location-mode": "none"})
    assert "[place]" not in stub_turns[4]["text"]


def test_prompt_ships_the_weather_command_and_place_rules(br):
    p = br.voice_prompt()
    assert "weather.py" in p and "{weather_cmd}" not in p and "garden_weather" not in p
    assert '"[place]"' in p and "never guess" in p and "fixed place" in p


# ---------------------------------------------------------------- v54 round 2: the bridge looks the forecast up itself

def houston_paris_fetch(calls):
    def fetch(url, params=None):
        calls.append((url, params))
        if url.startswith("https://api.zippopotam.us/us/77043"):
            return {"places": [{"place name": "Houston", "latitude": "29.8052", "longitude": "-95.5607", "state abbreviation": "TX"}]}
        if "zippopotam" in url:
            raise OSError("unknown")
        if "geocoding" in url:
            if params["name"].lower().startswith("paris"):
                return {"results": [{"name": "Paris", "country": "France", "country_code": "FR", "latitude": 48.85, "longitude": 2.35}]}
            return {}
        return {"current": {"temperature_2m": 21.0, "weather_code": 1, "wind_speed_10m": 6.0},
                "daily": {"time": ["d1", "d2"], "temperature_2m_max": [25.0, 24.0], "temperature_2m_min": [12.0, 11.0],
                          "precipitation_probability_max": [10, 20], "weather_code": [1, 3]}}
    return fetch


def test_weather_by_us_zip_resolves_then_forecasts():
    calls = []
    note = weather.prefetch_note("what's the weather in 77043", None, "none", None, None, "imperial", houston_paris_fetch(calls))
    assert note.startswith("[weather]") and "Houston, TX now:" in note and "high 25" in note
    assert calls[0][0].endswith("/us/77043") and "open-meteo" in calls[-1][0]


def test_a_non_us_place_goes_through_the_geocoder_with_metric_units():
    note = weather.prefetch_note("weather in Paris", None, "send", None, None, None, houston_paris_fetch([]))
    assert "Paris, France now:" in note and "degrees Celsius" in note


def test_a_fixed_place_is_home_whatever_it_is():
    note = weather.prefetch_note("what's the weather at home", (-77.85, 166.67), "fixed", "fixed", "Antarctica", None, houston_paris_fetch([]))
    assert "At your home, Antarctica now:" in note and "degrees Celsius" in note
    plain = weather.prefetch_note("what's the weather", (-77.85, 166.67), "fixed", "fixed", "", "imperial", houston_paris_fetch([]))
    assert "At your home now:" in plain and "degrees," in plain


def test_the_phones_own_fix_is_labelled_here_and_nothing_names_coordinates():
    note = weather.prefetch_note("will it rain today", (40.69, -74.04), "send", "device", None, "imperial", houston_paris_fetch([]))
    assert "Here now:" in note and "40.69" not in note and "-74.04" not in note


@pytest.mark.parametrize("text,loc,fetch_ok", [
    ("put the milk in the fridge", (1.0, 2.0), True),   # not a weather request
    ("what's the weather", None, True),                  # nowhere to look: the model asks which place
    ("weather in Atlantis City", None, True),            # unknown place: fall back to the model
    ("what's the weather", (1.0, 2.0), False),           # source down: fall back to the model
])
def test_no_note_when_there_is_nothing_to_look_up_or_the_lookup_fails(text, loc, fetch_ok):
    def down(url, params=None):
        raise OSError("offline")
    f = houston_paris_fetch([]) if fetch_ok else down
    assert weather.prefetch_note(text, loc, "send", "device", None, "imperial", f) is None


def test_the_turn_carries_the_forecast_note(br, server, stub_turns, monkeypatch):
    monkeypatch.setattr(weather, "http_json", houston_paris_fetch([]))
    monkeypatch.setattr(weather.prefetch_note, "__defaults__", (houston_paris_fetch([]),))
    server.request("POST", "/v1/responses", {"input": "what's the weather in 77043"})
    assert "[weather]" in stub_turns[-1]["text"] and "Houston, TX now:" in stub_turns[-1]["text"]
