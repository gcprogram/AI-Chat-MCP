"""Wetter-Server: Ort und Tag in beliebiger Reihenfolge, Ortszusätze, zuletzt benutzter Ort, Heimatort (ohne Netz)."""
import json
import sys
import tempfile
import unittest
from datetime import date
from pathlib import Path
from unittest import mock
from urllib.parse import parse_qs, unquote, urlparse

from chat_app.tools import ToolRegistry

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "servers"))

import weather_server as ws  # noqa: E402
from mini_mcp import ToolError  # noqa: E402

TODAY = date(2026, 12, 13)  # ein Sonntag

# Open-Meteo-Geocoding: englische und deutsche Namen der Regionen
PLACES = {
    "langen": [
        {"name": "Langen", "admin1": "Lower Saxony", "country": "Germany", "country_code": "DE", "latitude": 53.6, "longitude": 8.6},
        {"name": "Langen", "admin1": "Hesse", "admin2": "Offenbach", "country": "Germany", "country_code": "DE",
         "latitude": 49.99, "longitude": 8.67},
    ],
    "berlin": [{"name": "Berlin", "admin1": "Land Berlin", "country": "Germany", "latitude": 52.52, "longitude": 13.41}],
    "63225": [{"name": "Langen", "admin1": "Hesse", "country": "Germany", "latitude": 49.99, "longitude": 8.67}],
}
GERMAN = {"Lower Saxony": "Niedersachsen", "Hesse": "Hessen", "Land Berlin": "Berlin", "Germany": "Deutschland"}


def forecast_json(first=TODAY):
    days = []
    for offset in range(3):
        day = date.fromordinal(first.toordinal() + offset).isoformat()
        hours = [{"time": str(h * 100), "tempC": str(offset), "FeelsLikeC": "0", "chanceofrain": "10", "winddirDegree": "225",
                  "windspeedKmph": "7", "weatherDesc": [{"value": "Sunny"}]} for h in range(0, 24, 3)]
        days.append({"date": day, "mintempC": str(offset), "maxtempC": str(offset + 5), "hourly": hours})
    return json.dumps({"nearest_area": [{"areaName": [{"value": "Squamish"}]}], "weather": days})


class FakeNet:
    """Ersetzt fetch/fetch_json des Servers und merkt sich die Adressen."""

    def __init__(self):
        self.urls = []

    def fetch(self, url, *args, **kwargs):
        self.urls.append(url)
        if "wttr.in" in url:
            return forecast_json()
        raise AssertionError(url)

    def fetch_json(self, url, *args, **kwargs):
        self.urls.append(url)
        query = parse_qs(urlparse(url).query)
        if "geocoding" in url:
            results = [dict(r) for r in PLACES.get(query["name"][0].lower(), [])]
            if query["language"][0] == "de":
                for r in results:
                    for key in ("admin1", "country"):
                        r[key] = GERMAN.get(r.get(key), r.get(key))
            return {"results": results} if results else {}
        if "archive" in url:
            return {"daily": {"temperature_2m_max": [6.1], "temperature_2m_min": [0.3], "precipitation_sum": [0.0],
                              "weathercode": [3], "windspeed_10m_max": [10.7], "winddirection_10m_dominant": [157]}}
        raise AssertionError(url)

    def geocoded(self):
        return [parse_qs(urlparse(u).query)["name"][0] for u in self.urls if "geocoding" in u]

    def weather_coords(self):
        return [unquote(urlparse(u).path.strip("/")) for u in self.urls if "wttr.in" in u]


class WeatherArgumentsTest(unittest.TestCase):
    def setUp(self):
        ws.LAST_PLACE.clear()
        self.net = FakeNet()
        for name in ("fetch", "fetch_json"):
            patcher = mock.patch.object(ws, name, getattr(self.net, name))
            patcher.start()
            self.addCleanup(patcher.stop)

    def forecast(self, **arguments):
        return ws.forecast(arguments, today=TODAY)

    def test_day_words_german_english_weekdays_and_dates(self):
        cases = {"today": 0, "heute": 0, "Tomorrow": 1, "morgen": 1, "morgen früh": 1, "day after tomorrow": 2,
                 "the day after tomorrow": 2, "übermorgen": 2, "uebermorgen": 2, "Monday": 1, "am Dienstag": 2,
                 "Sonntag": 0, "2026-12-15": 2, "14.12.": 1, "14.12.2026": 1}
        for text, offset in cases.items():
            self.assertEqual((ws.day_of(text, TODAY) - TODAY).days, offset, text)
        for place in ("Langen", "Langen Hesse", "Frankfurt am Main", "Squamish", ""):
            self.assertIsNone(ws.day_of(place, TODAY), place)
        self.assertEqual(ws.day_of("Monday", TODAY, past=True), date(2026, 12, 7))  # Rückblick: der letzte Montag
        self.assertEqual(ws.day_of("Sonntag", TODAY, past=True), date(2026, 12, 6))

    def test_place_and_day_in_any_order(self):
        tomorrow = date(2026, 12, 14)
        cases = [
            ({"place": "tomorrow", "day": "today"}, ("", tomorrow)),  # Tag im Ortsfeld, Tagesfeld = Alias-Standard
            ({"place": "tomorrow", "day": "Langen Hesse"}, ("Langen Hesse", tomorrow)),  # vertauscht
            ({"place": "Langen (Hessen)", "day": "morgen"}, ("Langen (Hessen)", tomorrow)),
            ({"place": "Langen morgen"}, ("Langen", tomorrow)),
            ({"place": "morgen in Langen, Hessen"}, ("Langen, Hessen", tomorrow)),
            ({"place": "Langen", "day": "2026-12-14"}, ("Langen", tomorrow)),
            ({"place": "Frankfurt am Main"}, ("Frankfurt am Main", None)),
        ]
        for arguments, expected in cases:
            self.assertEqual(ws.place_and_day(arguments, "day", TODAY, past=False), expected, arguments)

    def test_tomorrow_alone_uses_last_place_and_is_never_searched(self):
        self.forecast(place="Berlin", day="today")
        text = self.forecast(place="tomorrow", day="today")
        self.assertTrue(text.startswith("Weather for Berlin, Land Berlin, Germany, Monday, 2026-12-14"), text)
        self.assertNotIn("tomorrow", [n.lower() for n in self.net.geocoded()])
        self.assertEqual(self.net.geocoded(), ["Berlin"])  # der letzte Ort wird nicht neu gesucht
        self.assertNotIn("Squamish", text)

    def test_without_place_home_is_used_and_without_home_the_model_asks(self):
        text = self.forecast(place="tomorrow", day="today", home="Langen, Hesse")
        self.assertIn("Weather for Langen, Hesse, Germany, Monday, 2026-12-14", text)
        ws.LAST_PLACE.clear()
        with self.assertRaises(ToolError) as caught:
            self.forecast(place="tomorrow")
        self.assertIn("Ask the user which place", str(caught.exception))
        self.assertEqual(self.net.geocoded(), ["Langen"])  # beim zweiten Mal nichts gesucht

    def test_swapped_arguments_and_region_suffix_are_resolved(self):
        for place, day in (("tomorrow", "Langen Hesse"), ("Langen (Hessen)", "morgen"), ("Langen Hessen", "tomorrow"),
                           ("Langen, Hesse", "Monday"), ("63225", "2026-12-14")):
            ws.LAST_PLACE.clear()
            self.net.urls.clear()
            text = self.forecast(place=place, day=day)
            self.assertIn("Langen, Hesse, Germany, Monday, 2026-12-14: 1 to 6°C", text, (place, day))
            self.assertEqual(self.net.weather_coords(), ["49.99,8.67"], (place, day))

    def test_out_of_range_and_bad_days_say_what_is_expected(self):
        for day in ("2026-12-20", "Friday"):
            with self.assertRaises(ToolError) as caught:
                self.forecast(place="Berlin", day=day)
            message = str(caught.exception)
            self.assertIn("covers only today (Sunday, 2026-12-13) to the day after tomorrow (Tuesday, 2026-12-15)", message)
        with self.assertRaises(ToolError) as caught:
            self.forecast(place="Berlin", day="yesterday")
        self.assertIn("weather-past", str(caught.exception))
        with self.assertRaises(ToolError) as caught:
            self.forecast(place="Berlin", day="nextweek")
        self.assertIn("'nextweek' is not a day. Use today, tomorrow, day after tomorrow, a weekday", str(caught.exception))
        self.assertEqual(self.net.urls, [])  # nichts gesucht

    def test_unknown_place_is_not_guessed(self):
        with self.assertRaises(ToolError) as caught:
            self.forecast(place="Padaborn", day="tomorrow")
        self.assertIn("Place 'Padaborn' not found", str(caught.exception))
        self.assertEqual(self.net.weather_coords(), [])

    def test_historical_takes_swapped_arguments_and_last_place(self):
        text = ws.historical({"place": "yesterday", "date": "Langen (Hessen)"}, today=TODAY)
        self.assertIn("Weather in Langen, Hesse, Germany on Saturday, 2026-12-12: overcast", text)
        text = ws.historical({"place": "vorgestern"}, today=TODAY)  # ohne Ort: der zuletzt benutzte
        self.assertIn("Langen, Hesse, Germany on Friday, 2026-12-11", text)
        with self.assertRaises(ToolError) as caught:
            ws.historical({"place": "Langen", "date": "2026-12-20"}, today=TODAY)
        self.assertIn("use the forecast", str(caught.exception))


class WeatherAliasTest(unittest.TestCase):
    def test_default_place_of_an_old_config_becomes_the_home_place(self):
        config = {"mcpServers": {"weather": {"command": "python", "args": ["servers/weather_server.py"], "raw": False}},
                  "aliases": {"weather": {"server": "weather", "tool": "forecast", "params": ["place", "day"],
                                          "defaults": {"place": "Langen, Hesse", "day": "today"}},
                              "weather-past": {"server": "weather", "tool": "historical", "params": ["place", "date"],
                                               "args": {"home": "Berlin"}}}}
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "mcp.json"
            path.write_text(json.dumps(config), encoding="utf-8")
            registry = ToolRegistry()
            try:
                registry.start_from_config(path, base_dir=ROOT)
                self.assertEqual(registry.errors, [])
                weather = registry.tools["weather"]
                self.assertEqual(weather.resolve("tomorrow"), {"place": "tomorrow", "day": "today", "home": "Langen, Hesse"})
                self.assertEqual(weather.resolve(""), {"day": "today", "home": "Langen, Hesse"})  # kein fester Ort
                self.assertEqual(registry.tools["weather-past"].resolve("yesterday"), {"place": "yesterday", "home": "Berlin"})
            finally:
                registry.shutdown()


if __name__ == "__main__":
    unittest.main()
