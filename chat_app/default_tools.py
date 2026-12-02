"""Standard-Werkzeuge, die jede Installation mitbringt (Gegenstück: android/app/src/main/assets/default_mcp_servers.json und
AppStorage.mergeNewDefaults). Neue Standard-Einträge werden einmal in eine bestehende mcp_servers.json übernommen; was der Nutzer
danach löscht, kommt nicht wieder (defaults_offered.txt neben der Datei merkt sich, was schon angeboten wurde)."""
from __future__ import annotations

import json
import logging
from pathlib import Path

log = logging.getLogger(__name__)

# "roots" fehlt = der Benutzerordner (~). Eigene Ordner: "roots": ["~", "Docs=D:/Dokumente"]
DEFAULT_SERVERS = {
    "files": {"builtin": "files", "raw": False},
}

DEFAULT_ALIASES = {
    "file-find": {
        "server": "files", "tool": "find", "params": ["pattern", "folder"],
        "hint": "Finds the user's files by name in all subfolders and lists path, size and date (also: 'Datei suchen', 'wo ist', "
                "'finde alle PDFs'; pattern with wildcards like *.pdf or Invoice_2026-??.docx; folder optional)",
        "example": "[[mcp:file-find|*.pdf]]", "result": "both", "confirm": False,
    },
    "file-list": {
        "server": "files", "tool": "list", "params": ["folder"],
        "hint": "Lists the files in one of the user's shared folders (also: 'Ordner anzeigen', 'was liegt in'; "
                "without folder: the shared folders)",
        "example": "[[mcp:file-list|Documents]]", "result": "both", "confirm": False,
    },
    "file-read": {
        "server": "files", "tool": "read", "params": ["path", "offset"],
        "hint": "Reads a text file of the user (path as file-find or file-list show it; offset continues a long file)",
        "example": "[[mcp:file-read|Documents/notes.txt]]", "result": "model", "confirm": True,
    },
    "file-info": {
        "server": "files", "tool": "info", "params": ["path"],
        "hint": "Shows type, size and date of one of the user's files or folders",
        "example": "[[mcp:file-info|Documents/report.pdf]]", "result": "model", "confirm": False,
    },
}

# In dieser Reihenfolge nachträglich angeboten (Server und Aliase gemischt, wie NEW_DEFAULTS in AppStorage.kt)
NEW_DEFAULTS = ["files", "file-find", "file-list", "file-read", "file-info"]


def merge_new_defaults(config_path: Path, offered_path: Path | None = None) -> bool:
    """Trägt noch nicht angebotene Standard-Einträge in mcp_servers.json ein (fehlt die Datei, entsteht sie nur mit ihnen).
    Vorhandene Einträge bleiben unverändert, eine kaputte Datei wird nicht angefasst. Liefert True, wenn geschrieben wurde."""
    config_path = Path(config_path)
    offered_path = Path(offered_path) if offered_path else config_path.with_name("defaults_offered.txt")
    try:
        offered = {line.strip() for line in offered_path.read_text(encoding="utf-8").splitlines() if line.strip()}
    except OSError:
        offered = set()
    pending = [n for n in NEW_DEFAULTS if n not in offered]
    if not pending:
        return False
    if config_path.exists():
        try:
            data = json.loads(config_path.read_text(encoding="utf-8-sig"))
        except (OSError, ValueError):
            return False
        if not isinstance(data, dict):
            return False
    else:
        data = {}
    key = "servers" if "servers" in data or "mcpServers" not in data else "mcpServers"
    servers = dict(data.get(key) or {})
    aliases = dict(data.get("aliases") or {})
    for name in pending:
        if name in DEFAULT_SERVERS:
            servers.setdefault(name, DEFAULT_SERVERS[name])
        if name in DEFAULT_ALIASES:
            aliases.setdefault(name, DEFAULT_ALIASES[name])
    merged = {**data, key: servers, "aliases": aliases}
    changed = merged != data
    try:
        if changed:
            config_path.write_text(json.dumps(merged, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
        offered_path.write_text("\n".join(sorted(offered | set(pending))) + "\n", encoding="utf-8", newline="\n")
    except OSError as exc:
        log.warning("Standard-Werkzeuge nicht eingetragen: %s", exc)
        return False
    return changed
