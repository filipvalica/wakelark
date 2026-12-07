"""The spoken weather report (weather.report): what it says for missing readings."""
from wakelark_bridge import weather


def test_a_missing_wind_reading_is_left_out_not_spoken_as_zero():
    data = {"current": {"temperature_2m": 71.4, "weather_code": 0, "wind_speed_10m": None}}
    out = weather.report("Houston", data, "imperial")
    assert "wind" not in out and out.startswith("Houston now: 71 degrees")
    data["current"]["wind_speed_10m"] = 0
    assert "wind 0 miles per hour" in weather.report("Houston", data, "imperial")  # a real calm reading is still said
