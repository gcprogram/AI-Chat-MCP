"""MCP-Server Wetter (stdio, nur Standardbibliothek, ohne API-Schlüssel). Beschreibungen und Ausgabe englisch.

forecast   Vorhersage für heute/morgen/übermorgen in Stundenschritten (wttr.in, Ort über Open-Meteo-Geocoding)
historical Wetter an einem vergangenen Tag (Open-Meteo-Archiv)

Kleine Modelle rechnen nicht zuverlässig mit Daten und vertauschen Argumente ('[[mcp:weather|tomorrow|Langen]]').
Deshalb versteht der Server Tag und Ort in beliebiger Reihenfolge, deutsch und englisch ('morgen', 'tomorrow',
'Montag', '2026-12-14', '14.12.'), auch zusammen in einem Argument ('Langen morgen'). Ein Tageswort wird nie als Ort
gesucht. Ohne Ort gilt der zuletzt benutzte Ort, sonst 'home' (Heimatort aus den Alias-Standardwerten)."""
import json
import re
import unicodedata
from datetime import date, datetime, timedelta
from urllib.parse import quote

from mini_mcp import ToolError, fetch, fetch_json, serve, tool

# Klare Anweisung an das Modell, sonst deutet es den Fehler als "kein Zugriff auf Wetterdaten"
NOT_FOUND = ("Place '%s' not found. Tell the user that this place was not found and ask them to check the spelling. "
             "Do not call the tool again.")
NO_PLACE = ("No place was given and no place was used before. Ask the user which place they mean, then call the tool "
            "again with the place (e.g. 'Berlin' or 'Langen, Hesse').")
DAY_HELP = "today, tomorrow, day after tomorrow, a weekday (e.g. Monday) or a date (YYYY-MM-DD)"

DIRECTIONS = ["N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"]
# Relative Tage (Abstand zu heute), Schlüssel ohne Akzente und klein
RELATIVE_DAYS = {
    "today": 0, "heute": 0, "tonight": 0, "this morning": 0, "this afternoon": 0, "this evening": 0, "now": 0,
    "jetzt": 0, "heute morgen": 0, "heute fruh": 0, "heute vormittag": 0, "heute mittag": 0, "heute nachmittag": 0,
    "heute abend": 0, "heute nacht": 0,
    "tomorrow": 1, "morgen": 1, "tomorrow morning": 1, "tomorrow afternoon": 1, "tomorrow evening": 1,
    "tomorrow night": 1, "morgen fruh": 1, "morgen vormittag": 1, "morgen mittag": 1, "morgen nachmittag": 1,
    "morgen abend": 1, "morgen nacht": 1,
    "day after tomorrow": 2, "the day after tomorrow": 2, "uebermorgen": 2, "ubermorgen": 2,
    "yesterday": -1, "gestern": -1, "day before yesterday": -2, "the day before yesterday": -2, "vorgestern": -2,
}
WEEKDAY_WORDS = {
    "monday": 0, "montag": 0, "tuesday": 1, "dienstag": 1, "wednesday": 2, "mittwoch": 2, "thursday": 3,
    "donnerstag": 3, "friday": 4, "freitag": 4, "saturday": 5, "samstag": 5, "sonnabend": 5, "sunday": 6, "sonntag": 6,
}
# Füllwörter vor/nach einem Tag ("on Monday", "am Montag", "next Friday") und zwischen Tag und Ort ("morgen in Langen")
DAY_PREFIXES = ("on", "am", "next", "this", "coming", "kommenden", "kommender", "nachsten", "nachster", "diesen",
                "dieser", "for", "fur", "the")
CONNECTORS = {"in", "at", "for", "fur", "bei", "im", "on", "am", "um", "weather", "wetter", "forecast", "vorhersage", "-"}
FORECAST_DAYS = 3  # wttr.in liefert heute, morgen, übermorgen
WEEKDAYS = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
WMO = {0: "clear", 1: "mostly clear", 2: "partly cloudy", 3: "overcast", 45: "fog", 48: "rime fog",
       51: "light drizzle", 53: "drizzle", 55: "heavy drizzle", 56: "freezing drizzle", 57: "freezing drizzle",
       61: "light rain", 63: "rain", 65: "heavy rain", 66: "freezing rain", 67: "freezing rain",
       71: "light snow", 73: "snow", 75: "heavy snow", 77: "snow grains", 80: "light rain showers",
       81: "rain showers", 82: "violent rain showers", 85: "light snow showers", 86: "snow showers",
       95: "thunderstorm", 96: "thunderstorm with hail", 99: "thunderstorm with hail"}

# Zuletzt benutzter Ort (Anfragetext, aufgelöster Ort); gilt für beide Werkzeuge, solange der Server läuft
LAST_PLACE = {}


def compass(degrees):
    return DIRECTIONS[round(float(degrees) / 22.5) % 16]


def fold(text):
    """Klein, ohne Akzente (ü -> u, é -> e), Leerraum zusammengefasst: Grundlage aller Wortvergleiche."""
    text = unicodedata.normalize("NFKD", str(text or "")).encode("ascii", "ignore").decode()
    return " ".join(text.lower().replace("-", " ").split())


def _calendar_date(text, today, past):
    """'2026-12-14', '14.12.2026', '14.12.26', '14.12.' -> Datum, sonst None. Ohne Jahr: bei past das letzte Mal,
    sonst das nächste Mal. Ungültige Daten ('31.02.') -> ToolError."""
    raw = str(text or "").strip().lower()
    match = re.fullmatch(r"(\d{4})-(\d{1,2})-(\d{1,2})", raw)
    if match:
        year, month, day = map(int, match.groups())
        given_year = True
    else:
        match = re.fullmatch(r"(\d{1,2})\.\s*(\d{1,2})\.?\s*(\d{2,4})?", raw)
        if not match:
            return None
        day, month = int(match[1]), int(match[2])
        given_year = bool(match[3])
        year = int(match[3]) if match[3] else today.year
        if year < 100:
            year += 2000
    try:
        result = date(year, month, day)
    except ValueError as exc:
        raise ToolError(f"Date '{text}' does not exist.") from exc
    try:
        if not given_year and past and result > today:
            result = result.replace(year=year - 1)  # '25.11.' ohne Jahr meint beim Rückblick das letzte Mal
        elif not given_year and not past and result < today - timedelta(days=7):
            result = result.replace(year=year + 1)  # Vorhersage: '02.01.' im Dezember meint das nächste Jahr
    except ValueError:
        pass  # 29.02. ohne Schaltjahr: beim angegebenen Jahr bleiben
    return result


def day_of(text, today, past=False):
    """Tagesangabe -> Datum, sonst None (dann ist es kein Tag, z. B. ein Ort). Versteht heute/morgen/übermorgen,
    gestern/vorgestern, Wochentage (bei past der letzte, sonst der nächste; heute zählt mit) und Daten."""
    words = fold(text).rstrip(".,!?").strip()
    if not words:
        return None
    if words in RELATIVE_DAYS:
        return today + timedelta(days=RELATIVE_DAYS[words])
    found = _calendar_date(text, today, past)
    if found:
        return found
    parts = words.split()
    while len(parts) > 1 and parts[0] in DAY_PREFIXES:
        parts = parts[1:]
    if len(parts) == 1 and parts[0] in WEEKDAY_WORDS:
        if past:  # der letzte vergangene dieses Namens
            return today - timedelta(days=(today.weekday() - WEEKDAY_WORDS[parts[0]]) % 7 or 7)
        return today + timedelta(days=(WEEKDAY_WORDS[parts[0]] - today.weekday()) % 7)
    joined = " ".join(parts)
    if joined in RELATIVE_DAYS:
        return today + timedelta(days=RELATIVE_DAYS[joined])
    return None


def split_day(text, today, past=False):
    """'morgen in Langen', 'Langen, tomorrow', 'tomorrow' -> (Ort ohne Tag, Datum oder None). Der Tag darf am Anfang
    oder am Ende stehen (bis zu vier Wörter), Füllwörter dazwischen fallen weg."""
    raw = str(text or "").strip()
    if not raw:
        return "", None
    whole = day_of(raw, today, past)
    if whole:
        return "", whole
    words = raw.replace(",", " , ").split()
    for size in range(min(4, len(words) - 1), 0, -1):
        for head, rest in ((words[:size], words[size:]), (words[-size:], words[:-size])):
            found = day_of(" ".join(head), today, past)
            if found:
                return _trim_connectors(rest), found
    return raw, None


def _trim_connectors(words):
    words = list(words)
    while words and (fold(words[0]) in CONNECTORS or words[0] == ","):
        words = words[1:]
    while words and (fold(words[-1]) in CONNECTORS or words[-1] == ","):
        words = words[:-1]
    return " ".join(words).replace(" , ", ", ").strip(" ,")


def parse_date(text, today=None):
    """Vergangener Tag: 'yesterday', 'day before yesterday', 'today', Wochentag, '2020-11-25', '25.11.2020', '25.11.20',
    '25.11.' -> Datum. Leer = gestern."""
    today = today or date.today()
    if not str(text or "").strip():
        return today - timedelta(days=1)
    found = day_of(text, today, past=True)
    if found is None:
        raise ToolError(f"Date '{text}' not understood. Allowed: yesterday, day before yesterday, a weekday "
                        f"(e.g. Monday), 2020-11-25 or 25.11.2020.")
    return found


def long_date(day):
    return f"{WEEKDAYS[day.weekday()]}, {day.isoformat()}"


def forecast_text(data, day_index, start, end, step, place=None):
    """place: Name aus dem Geocoding; ohne ihn der Ort, den wttr.in nennt."""
    if not place:
        areas = (data.get("nearest_area") or [{}])[0]
        parts = [v[0]["value"] for v in (areas.get("areaName"), areas.get("region"), areas.get("country"))
                 if v and v[0].get("value")]
        place = ", ".join(dict.fromkeys(parts))  # "Berlin, Berlin, Germany" -> "Berlin, Germany"
    days = data.get("weather") or []
    if day_index >= len(days):
        raise ToolError("There is no forecast for that day.")
    day = days[day_index]
    lines = [f"Weather for {place}, {long_date(datetime.strptime(day['date'], '%Y-%m-%d').date())}: "
             f"{day['mintempC']} to {day['maxtempC']}°C"]
    for hour in day.get("hourly", []):
        clock = int(hour["time"]) // 100
        if not start <= clock < end or (clock - start) % step:
            continue
        desc = (hour.get("weatherDesc") or [{"value": "?"}])[0]["value"].strip()
        lines.append(f"{clock:02d}:00 {desc}, {hour['tempC']}°C (feels like {hour['FeelsLikeC']}°C), "
                     f"rain {hour['chanceofrain']}%, wind {compass(hour['winddirDegree'])} {hour['windspeedKmph']} km/h")
    if len(lines) == 1:
        raise ToolError("There is no data for the requested hours.")
    return "\n".join(lines)


def historical_text(place, day, daily):
    def value(key):
        return (daily.get(key) or [None])[0]

    if value("temperature_2m_max") is None:
        raise ToolError(f"No data for {day.isoformat()} yet (the archive lags a few days behind).")
    code = value("weathercode")
    wind = value("winddirection_10m_dominant")
    return "\n".join([
        f"Weather in {place} on {long_date(day)}: {WMO.get(code, 'unknown')}",
        f"High {value('temperature_2m_max')}°C, low {value('temperature_2m_min')}°C",
        f"Precipitation {value('precipitation_sum')} mm",
        f"Wind up to {value('windspeed_10m_max')} km/h" + (f" from {compass(wind)}" if wind is not None else ""),
    ])


def _int(arguments, key, default, low, high):
    try:
        return max(low, min(high, int(float(str(arguments.get(key, default)).replace(",", ".")))))
    except ValueError:
        return default


def place_and_day(arguments, day_key, today, past):
    """Ort und Tag aus den Argumenten, egal in welchem Feld sie stehen. Ein Tag im Ortsfeld gewinnt (das Tagesfeld
    kann ein Standardwert des Alias sein); steht dort ein Tag, darf das Tagesfeld den Ort enthalten."""
    place_raw = str(arguments.get("place") or "").strip()
    day_raw = str(arguments.get(day_key) or "").strip()
    place, day = split_day(place_raw, today, past)
    if day_raw:
        rest, other = split_day(day_raw, today, past)
        if rest and not other and (day or not place):
            place = ", ".join(filter(None, (place, rest)))  # vertauscht: Ort im Tagesfeld
        elif rest and not other:
            raise ToolError(f"'{day_raw}' is not a day. Use {DAY_HELP}." if not past else
                            f"Date '{day_raw}' not understood. Allowed: yesterday, day before yesterday, a weekday "
                            f"(e.g. Monday), 2020-11-25 or 25.11.2020.")
        else:
            if rest:
                place = ", ".join(filter(None, (place, rest)))
            day = day or other
    return place, day


def _hint_matches(found, hint):
    """Passt der Zusatz ('Hesse', 'Hessen', 'DE') zum Treffer? Wortanfänge genügen (Hesse/Hessen, Thüringen/Thuringia)."""
    have = fold(" ".join(str(found.get(k) or "") for k in ("admin1", "admin2", "admin3", "country"))).split()
    code = str(found.get("country_code") or "").lower()
    for wanted in fold(hint).split():
        if wanted == code or wanted in have:
            return True
        size = min(5, len(wanted))
        if size >= 4 and any(len(word) >= size and word[:size] == wanted[:size] for word in have):
            return True
    return False


def pick_place(results, hint):
    """Mehrdeutiger Ortsname ('Langen'): bei Zusatz ('Langen, Hessen') den passenden Treffer wählen, sonst den ersten."""
    if hint.strip():
        for found in results:
            if _hint_matches(found, hint):
                return found
    return results[0]


def _geocode(name, language):
    data = fetch_json(f"https://geocoding-api.open-meteo.com/v1/search?name={quote(name)}"
                      f"&count=10&language={language}&format=json")
    return data.get("results") or []


def locate(place):
    """Ortstext -> {"latitude", "longitude", "name"}. Versteht 'Langen, Hesse', 'Langen (Hessen)', 'Langen Hesse',
    Postleitzahlen und 'Breite, Länge'. Gesucht wird nur über das Geocoding (kein unscharfes Raten wie bei wttr.in)."""
    coords = re.fullmatch(r"([-+]?\d{1,2}(?:\.\d+)?),\s*([-+]?\d{1,3}(?:\.\d+)?)", place)
    if coords:
        return {"latitude": coords[1], "longitude": coords[2], "name": place}
    text = re.sub(r"\s+", " ", place.replace("(", ",").replace(")", " ")).strip(" ,")
    name, _, hint = text.partition(",")
    name, hint = name.strip(), hint.replace(",", " ").strip()
    candidates = [(name, hint)]
    words = name.split()
    if not hint:  # 'Langen Hesse': hinten stehende Wörter als Zusatz probieren
        candidates += [(" ".join(words[:k]), " ".join(words[k:])) for k in range(len(words) - 1, 0, -1)]
    fallback = None
    for name, hint in candidates:
        for language in ("en", "de") if hint else ("en",):
            results = _geocode(name, language)
            if not results:
                break
            fallback = fallback or results[0]
            if not hint:
                return _found(results[0])
            match = next((r for r in results if _hint_matches(r, hint)), None)
            if match:
                return _found(match)
    if fallback:
        return _found(fallback)
    raise ToolError(NOT_FOUND % place)


def _found(result):
    parts = [str(result.get(k) or "") for k in ("name", "admin1", "country")]
    return {"latitude": result["latitude"], "longitude": result["longitude"],
            "name": ", ".join(dict.fromkeys(p for p in parts if p))}


def resolve_place(place, home):
    """Ort auflösen; ohne Ort der zuletzt benutzte, sonst der Heimatort. Merkt sich den Ort für spätere Aufrufe."""
    if not place:
        if LAST_PLACE:
            return LAST_PLACE["found"]
        place = str(home or "").strip()
        if not place:
            raise ToolError(NO_PLACE)
    if LAST_PLACE.get("text") == fold(place):
        return LAST_PLACE["found"]
    found = locate(place)
    LAST_PLACE.update(text=fold(place), found=found)
    return found


def _range_text(today):
    last = today + timedelta(days=FORECAST_DAYS - 1)
    return f"today ({long_date(today)}) to the day after tomorrow ({long_date(last)})"


def forecast(arguments, today=None):
    today = today or date.today()
    place, day = place_and_day(arguments, "day", today, past=False)
    day = day or today
    offset = (day - today).days
    if offset < 0:
        raise ToolError(f"{long_date(day)} is in the past. The forecast covers {_range_text(today)}; "
                        f"use weather-past for past days.")
    if offset >= FORECAST_DAYS:
        raise ToolError(f"The forecast covers only {_range_text(today)}; {long_date(day)} is too far ahead. "
                        f"Tell the user so.")
    found = resolve_place(place, arguments.get("home"))
    start, end = _int(arguments, "from_hour", 6, 0, 23), _int(arguments, "to_hour", 21, 1, 24)
    raw = fetch(f"https://wttr.in/{found['latitude']},{found['longitude']}?format=j1")
    try:
        data = json.loads(raw)
    except ValueError:
        raise ToolError("The weather service returned no valid answer.")
    dates = [d.get("date") for d in data.get("weather") or []]
    index = dates.index(day.isoformat()) if day.isoformat() in dates else offset  # Zeitzone des Ortes
    return forecast_text(data, index, start, max(end, start + 1), _int(arguments, "step", 3, 1, 12), found["name"])


def historical(arguments, today=None):
    today = today or date.today()
    place, day = place_and_day(arguments, "date", today, past=True)
    day = day or today - timedelta(days=1)
    if day > today:
        raise ToolError(f"{long_date(day)} is in the future; use the forecast (weather) for today and later days.")
    found = resolve_place(place, arguments.get("home"))
    daily_keys = ("temperature_2m_max,temperature_2m_min,precipitation_sum,weathercode,"
                  "windspeed_10m_max,winddirection_10m_dominant")
    data = fetch_json(f"https://archive-api.open-meteo.com/v1/archive?latitude={found['latitude']}"
                      f"&longitude={found['longitude']}&start_date={day.isoformat()}&end_date={day.isoformat()}"
                      f"&daily={daily_keys}&timezone=auto")
    return historical_text(found["name"], day, data.get("daily") or {})


PLACE_HELP = ("City, optionally with region ('Langen, Hesse'), postal code or 'latitude, longitude'. "
              "May be left out: then the last used place (or the home place) is taken.")
HOME_HELP = "Home place, used when no place is given and none was used before (set by the app)"
TOOLS = [
    tool("forecast", "Weather forecast hour by hour for today, tomorrow or the day after tomorrow. Place and day may "
                     "come in any order; never put a day into the place.",
         {"place": ("string", PLACE_HELP),
          "day": ("string", f"{DAY_HELP}; only the next three days, default today"),
          "from_hour": ("integer", "First hour (0-23), default 6"), "to_hour": ("integer", "Last hour, default 21"),
          "step": ("integer", "Hours between lines, default 3"),
          "home": ("string", HOME_HELP)}, []),
    tool("historical", "Weather on a past day (temperature, precipitation, wind).",
         {"place": ("string", PLACE_HELP),
          "date": ("string", "yesterday, day before yesterday, a weekday (the last one), 2020-11-25 or 25.11.2020"),
          "home": ("string", HOME_HELP)}, []),
]

if __name__ == "__main__":
    serve("weather", TOOLS, {"forecast": forecast, "historical": historical})
