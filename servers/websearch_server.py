"""MCP-Server Websuche (stdio, nur Standardbibliothek, ohne API-Schlüssel). Beschreibungen und Ausgabe englisch.

search  Liefert die ersten Treffer mit Titel, Adresse und Auszug. Zuerst über SearXNG (eigene Metasuche, JSON-Schnittstelle),
        sonst über die HTML-Ausgabe von DuckDuckGo. Das Seitenformat von DuckDuckGo ist nicht garantiert (parse_results()),
        und DuckDuckGo antwortet Programmen oft mit einer Bot-Abfrage; SearXNG ist dafür gedacht, von Programmen gefragt zu werden.

SearXNG-Adresse: Argument --searxng URL, sonst Umgebungsvariable SEARXNG_URL (in mcp_servers.json: "searxng": "http://..."),
sonst wird http://127.0.0.1:8888 probiert (tools/searxng/ startet es dort). "off" schaltet SearXNG ab."""
import html
import json
import os
import re
import sys
from urllib.parse import parse_qs, urlencode, urlparse

from mini_mcp import ToolError, fetch, serve, tool

LINK_RE = re.compile(r'<a[^>]+class="result__a"[^>]+href="(?P<url>[^"]+)"[^>]*>(?P<title>.*?)</a>', re.S)
SNIPPET_RE = re.compile(r'<a[^>]+class="result__snippet"[^>]*>(?P<text>.*?)</a>', re.S)


def clean(fragment):
    return " ".join(html.unescape(re.sub(r"<[^>]+>", "", fragment)).split())


def real_url(url):
    """DuckDuckGo verpackt Links teils als //duckduckgo.com/l/?uddg=<Ziel>."""
    url = html.unescape(url)
    target = parse_qs(urlparse(url).query).get("uddg")
    return target[0] if target else url


SEARXNG_DEFAULT = "http://127.0.0.1:8888"


def searxng_setting(argv, environ):
    """(Adresse, ausdrücklich eingestellt?) Ohne Einstellung wird die lokale Standardadresse still probiert."""
    value = ""
    if "--searxng" in argv[:-1]:
        value = argv[argv.index("--searxng") + 1]
    value = (value or environ.get("SEARXNG_URL", "")).strip()
    if value.lower() in ("off", "none", "aus"):
        return "", True
    if value:
        return (value if "://" in value else "http://" + value).rstrip("/"), True
    return SEARXNG_DEFAULT, False


def searxng_url(base, query):
    return f"{base}/search?" + urlencode({"q": query, "format": "json"})


def parse_searxng(data, limit):
    """Treffer aus der JSON-Antwort von SearXNG: results[] mit title, url, content."""
    results = []
    for item in (data.get("results") or []) if isinstance(data, dict) else []:
        if isinstance(item, dict) and item.get("url"):
            results.append((clean(str(item.get("title") or item["url"])), str(item["url"]), clean(str(item.get("content") or ""))))
        if len(results) >= limit:
            break
    return results


def search_searxng(base, query, limit, get=None):
    """Treffer von SearXNG oder ToolError mit dem Grund (für den Hinweis, falls auch DuckDuckGo nichts liefert)."""
    try:
        page = (get or fetch)(searxng_url(base, query), timeout=10)
    except ToolError as exc:
        raise ToolError(f"SearXNG ({base}) not reachable: {exc}") from exc
    try:
        data = json.loads(page)
    except ValueError as exc:
        raise ToolError(f"SearXNG ({base}) gave no JSON (enable 'json' under search.formats in settings.yml).") from exc
    return parse_searxng(data, limit)


def parse_results(page, limit):
    links = list(LINK_RE.finditer(page))
    results = []
    for index, link in enumerate(links[:limit]):
        end = links[index + 1].start() if index + 1 < len(links) else len(page)
        snippet = SNIPPET_RE.search(page, link.end(), end)
        results.append((clean(link["title"]), real_url(link["url"]), clean(snippet["text"]) if snippet else ""))
    return results


def is_blocked(page):
    """DuckDuckGo antwortet Programmen manchmal mit einer Bot-Abfrage statt Treffern (Enten-Bilder anklicken). Die wird nicht umgangen,
    sondern klar gemeldet: sonst kam eine leere Seite zurück und das Modell erfand Ergebnisse."""
    lower = page.lower()
    return "anomaly-modal" in lower or "bots use duckduckgo too" in lower or "complete the following challenge" in lower


SKIP_HOSTS = ("youtube.", "youtu.be", "reddit.", "twitter.", "x.com", "instagram.", "tiktok.", "facebook.", "pinterest.")
PREFER_HOSTS = ("wikipedia.org", "fandom.com", "myanimelist.net", "anilist.co", "wiki")
_ATTRS = r"""(?:[^>"']|"[^"]*"|'[^']*')*"""  # Attributwerte können ">" enthalten (Wikipedia: Wiki-Quelltext in data-mw)
DROP_BLOCKS = re.compile(r"<(script|style|noscript|nav|header|footer|form|svg|template|textarea|sup)\b" + _ATTRS + r">.*?</\1\s*>", re.S | re.I)
BLOCK_TAG = re.compile(r"<(?:/?(?:p|div|li|h[1-6]|tr|td|th|dd|dt|section|article|blockquote|aside|figcaption)|br)\b" + _ATTRS + ">", re.I)
ANY_TAG = re.compile(r"<[a-zA-Z/!]" + _ATTRS + ">")
END_SECTION = re.compile(r'id="(?:References|Notes|Citations|External_links|See_also|Einzelnachweise|Weblinks|Anmerkungen|Literatur)"', re.I)
CITE_MARK = re.compile(r"\[(?:\d{1,3}|[a-z]|citation needed|Anm\. \d+)\]")
QUERY_WORD = re.compile(r"[^\W_]{3,}")
STOP_WORDS = frozenset("""about and any are auch can das dem den der des did die does ein eine einen einer erzähl erzähle for from für gibt has have her his how ihre ist mehr mich mir mit more noch oder sein seine sind some tell that the their there they this und von wann war waren warum was welche welcher welches wer were what when where which who wie with wo you your über""".split())  # Füllwörter von Fragen zählen nicht
EXCERPT_CHARS = 900
PARAGRAPH_CHARS = 450  # höchstens so viel je Absatz: sonst füllt ein langer Handlungsabsatz den ganzen Auszug
MIN_PARAGRAPH = 40
TRIES = 2


def _host(url):
    return url.split("://", 1)[-1].split("/", 1)[0].lower()


def excerpt_candidates(results):
    """Treffer für den Auszug, in Versuchsreihenfolge: Wikipedia/Fandom u. Ä. zuerst, Video- und Social-Media-Seiten nie."""
    usable = [r for r in results if r[1].startswith("http") and not any(s in _host(r[1]) for s in SKIP_HOSTS)]
    return list(dict.fromkeys([r for r in usable if any(p in _host(r[1]) for p in PREFER_HOSTS)] + usable))


def pick_excerpt_result(results):
    candidates = excerpt_candidates(results)
    return candidates[0] if candidates else None


def _paragraphs(page):
    end = END_SECTION.search(page)
    body = DROP_BLOCKS.sub(" ", page[:end.start()] if end else page)
    found = (clean(CITE_MARK.sub("", ANY_TAG.sub("", part))) for part in BLOCK_TAG.split(body))
    kept = (p for p in found if len(p) >= MIN_PARAGRAPH and not p.startswith(("↑", "^")) and "{{" not in p and "[[" not in p)
    return list(dict.fromkeys(p if len(p) <= PARAGRAPH_CHARS else p[:PARAGRAPH_CHARS].rsplit(" ", 1)[0].rstrip() + " …" for p in kept))


def excerpt(page, query, budget=EXCERPT_CHARS):
    """Die Absätze der Seite mit den meisten Suchwörtern, in Seitenreihenfolge, zusammen höchstens budget Zeichen (wie Kotlin).
    Der erste längere Absatz (bei Wikis die Zusammenfassung) zählt doppelt."""
    paragraphs = _paragraphs(page)
    if not paragraphs:
        return ""
    words = set(QUERY_WORD.findall(query.lower())) - STOP_WORDS
    scores = [sum(1 for w in words if w in p.lower()) for p in paragraphs]
    lead = next((i for i, p in enumerate(paragraphs) if len(p) >= 80), -1)
    if lead >= 0 and scores[lead] > 0:
        scores[lead] += 2
    if max(scores) == 0:
        order = list(range(len(paragraphs)))
    else:
        order = sorted((i for i in range(len(paragraphs)) if scores[i] > 0), key=lambda i: -scores[i])
    chosen, used = [], 0
    for i in order:
        if used >= budget:
            break
        chosen.append(i)
        used += min(len(paragraphs[i]), budget - used) + 1
    parts, left = [], budget
    for i in sorted(chosen):
        if left <= 0:
            break
        p = paragraphs[i]
        part = p[:left].rstrip() + " …" if len(p) > left else p
        parts.append(part)
        left -= len(part) + 1
    return "\n".join(parts)


def page_excerpt(results, query, get=None):
    """Auszug aus dem besten Treffer; Fandom u. a. sperren Programme (403), dann der nächste. Fehler bleiben still."""
    for title, url, _ in excerpt_candidates(results)[:TRIES]:
        try:
            text = excerpt((get or fetch)(url, timeout=10), query)
        except Exception:  # noqa: BLE001 - der Auszug ist eine Zugabe
            continue
        if text:
            return f"\n\nExcerpt from {title} ({url}):\n{text}"
    return ""


def format_results(results):
    return "\n".join(f"{i}. {title} ({url})\n   {snippet}".rstrip() for i, (title, url, snippet) in enumerate(results, 1))


def search(arguments, setting=None, get=None):
    query = str(arguments.get("query", "")).strip()
    if not query:
        raise ToolError("The search query is missing.")
    try:
        limit = max(1, min(8, int(float(str(arguments.get("count", 5))))))
    except ValueError:
        limit = 5
    base, explicit = setting if setting is not None else SEARXNG
    note = ""
    if base:
        try:
            results = search_searxng(base, query, limit, get)
            if results:
                return format_results(results) + page_excerpt(results, query, get)
            note = " SearXNG found nothing either."
        except ToolError as exc:
            note = f" {exc}" if explicit else ""  # nicht eingerichtet: lokale Standardadresse still übergehen
    page = (get or fetch)("https://html.duckduckgo.com/html/", urlencode({"q": query, "kl": "wt-wt"}).encode())
    results = parse_results(page, limit)
    if not results and is_blocked(page):
        raise ToolError("The search service asked for a human check (bot protection) and returned no results. Tell the user the web search is currently blocked; do not make up results." + note)
    if not results:
        raise ToolError("No results (or the search service rejected the request)." + note)
    return format_results(results) + page_excerpt(results, query, get)


TOOLS = [tool("search", "Searches the web and returns the top results with a short excerpt.",
              {"query": ("string", "What to search for"), "count": ("integer", "Number of results, default 5")},
              ["query"])]

SEARXNG = searxng_setting(sys.argv, os.environ)

if __name__ == "__main__":
    serve("websearch", TOOLS, {"search": search})
