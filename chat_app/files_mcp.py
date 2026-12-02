"""Eingebauter MCP-Server "files": Lesen und Suchen in freigegebenen Ordnern (PC: Festplatte; Android-Gegenstück: core/FilesServer.kt).

Werkzeuge (Namen, Parameter und Ausgaben englisch, gleiche Texte wie in Kotlin):
  roots  freigegebene Wurzelordner
  list   Inhalt eines Ordners (ohne Ordner: die Wurzelordner)
  find   Dateisuche mit Wildcards (* ? **), immer rekursiv, mit Obergrenze
  info   Größe, Datum, Art einer Datei oder eines Ordners
  read   Textdatei lesen, abschnittsweise (offset, max_chars)

Nur lesen: Schreiben/Löschen gibt es bewusst nicht. Pfade heißen nach außen "<Wurzel>/<Unterpfad>" mit "/"; der Zugriff endet an
den Wurzelordnern (kein "..", keine Verknüpfungen hinaus). Dateien, die typischerweise Geheimnisse enthalten (.env, Schlüssel, Token),
werden nicht gelesen, und Werte wie "api_key = …" in gelesenem Text werden unkenntlich gemacht.
"""
from __future__ import annotations

import os
import re
import time
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path

from .mcp_client import LocalMcpServer


class ToolError(Exception):
    """Fehler, der als Werkzeugergebnis (isError) an das Modell geht."""


DEFAULT_LIMIT = 50
MAX_LIMIT = 200
LIST_LIMIT = 200
DEFAULT_CHARS = 2000
MAX_CHARS = 10000
READ_BYTES = 1024 * 1024  # mehr wird von einer Datei nie gelesen
BINARY_PROBE = 8192

# Dateien, deren Inhalt nie ausgegeben wird (Namen klein geschrieben)
SECRET_NAMES = frozenset({
    ".env", ".netrc", ".npmrc", ".pypirc", ".git-credentials", ".pgpass", "credentials", "credentials.json",
    "secrets.json", "secrets.yaml", "secrets.yml", "mcp_servers.json", "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519",
})
SECRET_SUFFIXES = (".pem", ".key", ".p12", ".pfx", ".jks", ".keystore", ".kdbx", ".ppk")
# Ordner, die weder gelesen noch durchsucht werden
SECRET_DIRS = frozenset({".ssh", ".gnupg", ".aws", ".azure", ".kube", ".password-store"})
# Ordner, die die Suche überspringt (groß, technisch); auflisten lassen sie sich trotzdem
SKIP_DIRS = frozenset({"node_modules", "__pycache__", "appdata", "$recycle.bin", "system volume information"})

_SECRET_VALUE_RE = re.compile(
    r"(?i)((?:api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd|pwd)[\"']?\s*[:=]\s*[\"']?)([^\s\"',;]{6,})")
_BEARER_RE = re.compile(r"(?i)(bearer\s+)[A-Za-z0-9._~+/=-]{10,}")
_PRIVATE_KEY_RE = re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----.*?(?:-----END [A-Z ]*PRIVATE KEY-----|$)", re.S)


def is_secret_name(name: str) -> bool:
    low = name.lower()
    return low in SECRET_NAMES or low.startswith(".env.") or low.endswith(SECRET_SUFFIXES) or low in SECRET_DIRS


def redact(text: str) -> str:
    """Macht Schlüssel, Token und Passwörter in Text unkenntlich (für Dateien, die nicht als geheim erkennbar sind, z. B. config.json)."""
    text = _PRIVATE_KEY_RE.sub("[private key hidden]", text)
    text = _BEARER_RE.sub(r"\1[hidden]", text)
    return _SECRET_VALUE_RE.sub(r"\1[hidden]", text)


def wildcard_regex(pattern: str) -> re.Pattern:
    """Wildcards: * = beliebig viele Zeichen außer "/", ? = ein Zeichen, ** = auch über Ordner hinweg. Ohne * und ? wird
    *Muster* daraus (Teil des Namens). Verglichen wird mit dem Ende des Pfads an einer Ordnergrenze, ohne Groß/klein."""
    pattern = pattern.strip().replace("\\", "/").strip("/")
    if "*" not in pattern and "?" not in pattern:
        pattern = f"*{pattern}*"
    out = []
    i = 0
    while i < len(pattern):
        c = pattern[i]
        if pattern.startswith("**/", i):
            out.append("(?:.*/)?")
            i += 3
            continue
        if pattern.startswith("**", i):
            out.append(".*")
            i += 2
            continue
        out.append("[^/]*" if c == "*" else "[^/]" if c == "?" else re.escape(c))
        i += 1
    return re.compile("(?:^|.*/)" + "".join(out) + "$", re.I | re.S)


def human_size(size: int) -> str:
    if size < 1024:
        return f"{size} B"
    value = float(size)
    for unit in ("KB", "MB", "GB", "TB"):
        value /= 1024
        if value < 1024 or unit == "TB":
            return f"{value:.1f} {unit}"
    return f"{size} B"  # nicht erreichbar


def format_time(epoch_ms: int) -> str:
    return datetime.fromtimestamp(epoch_ms / 1000).strftime("%Y-%m-%d %H:%M")


def incomplete_tail(data: bytes) -> int:
    """Wie viele Bytes am Ende ein angefangenes UTF-8-Zeichen sind (die Datei wurde nach READ_BYTES abgeschnitten)."""
    for k in range(1, min(3, len(data)) + 1):
        b = data[-k]
        if b & 0xC0 == 0x80:  # Folgebyte: weiter nach vorn
            continue
        if b >= 0xC0:
            need = 2 if b < 0xE0 else 3 if b < 0xF0 else 4
            return k if need > k else 0
        return 0
    return 0


def decode_text(data: bytes) -> str:
    """UTF-8 (ohne BOM; ein am Ende abgeschnittenes Zeichen fällt weg), sonst Windows-1252; Zeilenenden werden zu \\n."""
    if data.startswith(b"\xef\xbb\xbf"):
        data = data[3:]
    try:
        text = data[:len(data) - incomplete_tail(data)].decode("utf-8")
    except UnicodeDecodeError:
        text = data.decode("cp1252", errors="replace")
    return text.replace("\r\n", "\n").replace("\r", "\n")


def _int_arg(arguments: dict, key: str, default: int, low: int, high: int) -> int:
    raw = arguments.get(key)
    if raw in (None, ""):
        return default
    try:
        return max(low, min(high, int(float(str(raw).strip()))))
    except ValueError:
        raise ToolError(f"'{key}' must be a number.") from None


@dataclass(frozen=True)
class Root:
    name: str
    path: Path


def parse_roots(entries: list[str] | tuple[str, ...]) -> list[Root]:
    """"Name=Pfad" oder nur "Pfad" (Name = Ordnername, "~" heißt Home). Gleiche Namen bekommen eine Nummer."""
    roots: list[Root] = []
    for entry in entries:
        entry = str(entry).strip()
        if not entry:
            continue
        name, sep, raw = entry.partition("=")
        if not sep:
            name, raw = "", entry
        path = Path(os.path.expandvars(os.path.expanduser(raw.strip())))
        name = name.strip() or ("Home" if raw.strip() == "~" else path.name or str(path).rstrip(":\\/") or "Root")
        name = name.replace("/", "-").replace("\\", "-")
        base, n = name, 2
        while any(r.name.lower() == name.lower() for r in roots):
            name, n = f"{base} {n}", n + 1
        roots.append(Root(name, path))
    return roots


class FilesServer:
    """Die Werkzeuge über einer festen Liste von Wurzelordnern. scan_limit: höchstens so viele Einträge je Suche."""

    def __init__(self, roots: list[Root], scan_limit: int = 100_000, time_limit: float = 30.0,
                 protected: tuple[Path, ...] = ()) -> None:
        self.roots = roots
        self.scan_limit = scan_limit
        self.time_limit = time_limit
        self.protected = {self._norm(p) for p in protected}

    # --- Pfade ---------------------------------------------------------------------------------

    @staticmethod
    def _norm(path: Path) -> str:
        try:
            return os.path.normcase(str(Path(path).resolve()))
        except OSError:
            return os.path.normcase(str(path))

    def _check_roots(self) -> None:
        if not self.roots:
            raise ToolError("No folders are shared. The user can share folders in the settings.")

    def resolve(self, raw: str) -> tuple[Root, Path, str]:
        """Pfad des Modells -> (Wurzel, echter Pfad, Anzeigepfad). Erlaubt "<Wurzel>/…", absolute Pfade innerhalb einer Wurzel und,
        bei nur einer Wurzel, Pfade relativ zu ihr."""
        self._check_roots()
        text = str(raw or "").strip().strip("\"'")
        absolute = Path(os.path.expanduser(text)) if text else None
        if absolute is not None and absolute.is_absolute():
            for root in self.roots:
                try:
                    rel = absolute.resolve().relative_to(root.path.resolve())
                except (ValueError, OSError):
                    continue
                return self._inside(root, list(rel.parts))
            raise self._denied()
        parts = [p for p in text.replace("\\", "/").split("/") if p not in ("", ".")]
        if not parts:
            raise ToolError("A path is missing.")
        root = next((r for r in self.roots if r.name.lower() == parts[0].lower()), None)
        if root is not None:
            return self._inside(root, parts[1:])
        if len(self.roots) == 1:
            return self._inside(self.roots[0], parts)
        raise ToolError(f"Unknown folder '{parts[0]}'. Paths start with a shared folder: {', '.join(r.name for r in self.roots)}.")

    def _inside(self, root: Root, parts: list[str]) -> tuple[Root, Path, str]:
        if any(p == ".." for p in parts):
            raise self._denied()
        path = root.path.joinpath(*parts)
        try:
            path.resolve().relative_to(root.path.resolve())  # keine Verknüpfung aus der Wurzel hinaus
        except ValueError:
            raise self._denied() from None
        except OSError:
            pass
        return root, path, "/".join([root.name, *parts])

    def _denied(self) -> ToolError:
        return ToolError("Access denied: only these shared folders can be used: " + ", ".join(r.name for r in self.roots) + ".")

    def _is_protected(self, path: Path, shown: str) -> bool:
        return any(is_secret_name(p) for p in shown.split("/")[1:]) or self._norm(path) in self.protected

    @staticmethod
    def _entries(path: Path) -> list[os.DirEntry]:
        with os.scandir(path) as it:
            return sorted(it, key=lambda e: (e.name.lower(), e.name))

    @staticmethod
    def _is_dir(entry: os.DirEntry) -> bool:
        try:
            return entry.is_dir(follow_symlinks=False)
        except OSError:
            return False

    @staticmethod
    def _stat(entry: os.DirEntry) -> tuple[int, int]:
        try:
            st = entry.stat(follow_symlinks=False)
            return st.st_size, int(st.st_mtime * 1000)
        except OSError:
            return 0, 0

    def _file_line(self, shown: str, size: int, modified: int) -> str:
        return f"{shown} | {human_size(size)} | {format_time(modified)}"

    # --- Werkzeuge -----------------------------------------------------------------------------

    def roots_tool(self, arguments: dict) -> str:
        self._check_roots()
        return "Shared folders:\n" + "\n".join(f"- {r.name} ({r.path})" for r in self.roots)

    def list_tool(self, arguments: dict) -> str:
        folder = str(arguments.get("folder") or "").strip()
        if not folder:
            return self.roots_tool(arguments)
        root, path, shown = self.resolve(folder)
        if self._is_protected(path, shown):
            raise ToolError(f"{shown} may contain secrets and is not shown.")
        if not path.exists():
            raise ToolError(f"{shown} does not exist.")
        if not path.is_dir():
            raise ToolError(f"{shown} is a file, not a folder. Use info or read.")
        try:
            entries = self._entries(path)
        except OSError as exc:
            raise ToolError(f"{shown} cannot be read ({exc.strerror or exc}).") from None
        dirs = [e for e in entries if self._is_dir(e)]
        files = [e for e in entries if not self._is_dir(e)]
        lines = [f"{shown}/{e.name}/" for e in dirs] + [self._file_line(f"{shown}/{e.name}", *self._stat(e)) for e in files]
        head = f"Folder {shown} ({len(dirs)} folders, {len(files)} files)" + (":" if lines else ", empty.")
        if len(lines) > LIST_LIMIT:
            lines = lines[:LIST_LIMIT] + [f"... and {len(entries) - LIST_LIMIT} more."]
        return "\n".join([head, *lines])

    def find_tool(self, arguments: dict) -> str:
        pattern = str(arguments.get("pattern") or "").strip()
        if not pattern:
            raise ToolError("The search pattern is missing (for example *.pdf).")
        limit = _int_arg(arguments, "limit", DEFAULT_LIMIT, 1, MAX_LIMIT)
        regex = wildcard_regex(pattern)
        folder = str(arguments.get("folder") or "").strip()
        if folder:
            root, path, shown = self.resolve(folder)
            if self._is_protected(path, shown):
                raise ToolError(f"{shown} may contain secrets and is not searched.")
            if not path.exists():
                raise ToolError(f"{shown} does not exist.")
            if not path.is_dir():
                raise ToolError(f"{shown} is not a folder.")
            starts = [(path, shown)]
        else:
            self._check_roots()
            starts = [(r.path, r.name) for r in self.roots]
            shown = ", ".join(r.name for r in self.roots)
        found: list[str] = []
        state = {"scanned": 0, "stopped": False}
        deadline = time.monotonic() + self.time_limit

        def walk(path: Path, prefix: str) -> bool:  # False = genug gefunden
            try:
                entries = self._entries(path)
            except OSError:
                return True
            for entry in entries:
                state["scanned"] += 1
                if state["scanned"] > self.scan_limit or time.monotonic() > deadline:
                    state["stopped"] = True
                    return False
                child = f"{prefix}/{entry.name}"
                if self._is_dir(entry):
                    low = entry.name.lower()
                    if low.startswith(".") or low in SKIP_DIRS or low in SECRET_DIRS:
                        continue
                    if not walk(Path(entry.path), child):
                        return False
                elif regex.match(child):
                    found.append(self._file_line(child, *self._stat(entry)))
                    if len(found) > limit:
                        return False
            return True

        for start, prefix in starts:
            if not walk(start, prefix):
                break
        more = len(found) > limit
        found = found[:limit]
        if not found:
            text = f'No files match "{pattern}" in {shown}.'
        elif more:
            text = f'More than {limit} files match "{pattern}" in {shown}; the first {limit}:'
        else:
            text = f'{len(found)} {"file matches" if len(found) == 1 else "files match"} "{pattern}" in {shown}:'
        lines = [text, *found]
        if more:
            lines.append("Narrow the pattern or give a folder to see the rest.")
        elif state["stopped"]:
            lines.append(f"The search stopped after {min(state['scanned'], self.scan_limit)} entries; give a folder to search the rest.")
        return "\n".join(lines)

    def info_tool(self, arguments: dict) -> str:
        root, path, shown = self.resolve(str(arguments.get("path") or ""))
        try:
            st = path.stat()
        except OSError:
            raise ToolError(f"{shown} does not exist.") from None
        lines = [f"Path: {shown}"]
        if path.is_dir():
            lines.append("Type: folder")
            if not self._is_protected(path, shown):
                try:
                    entries = self._entries(path)
                    dirs = sum(1 for e in entries if self._is_dir(e))
                    lines.append(f"Contains: {dirs} folders, {len(entries) - dirs} files")
                except OSError:
                    pass
        else:
            kind = "file (may contain secrets, not readable)" if self._is_protected(path, shown) else f"file{_extension_note(path.name)}"
            lines.append(f"Type: {kind}")
            lines.append(f"Size: {human_size(st.st_size)} ({st.st_size} bytes)")
        lines.append(f"Modified: {format_time(int(st.st_mtime * 1000))}")
        return "\n".join(lines)

    def read_tool(self, arguments: dict) -> str:
        root, path, shown = self.resolve(str(arguments.get("path") or ""))
        offset = _int_arg(arguments, "offset", 0, 0, 10 ** 9)
        max_chars = _int_arg(arguments, "max_chars", DEFAULT_CHARS, 100, MAX_CHARS)
        if path.is_dir():
            raise ToolError(f"{shown} is a folder. Use list.")
        if not path.is_file():
            raise ToolError(f"{shown} does not exist.")
        if self._is_protected(path, shown):
            raise ToolError(f"{shown} may contain secrets (passwords, keys, tokens) and is not shown. The user can open it themselves.")
        try:
            size = path.stat().st_size
            with open(path, "rb") as handle:
                data = handle.read(READ_BYTES)
        except OSError as exc:
            raise ToolError(f"{shown} cannot be read ({exc.strerror or exc}).") from None
        return read_result(shown, data, size, offset, max_chars)

    def handlers(self) -> dict:
        return {"roots": self.roots_tool, "list": self.list_tool, "find": self.find_tool, "info": self.info_tool, "read": self.read_tool}


def _extension_note(name: str) -> str:
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    return f" ({ext})" if ext else ""


def read_result(shown: str, data: bytes, size: int, offset: int, max_chars: int) -> str:
    """Gemeinsamer Teil von read (auch für Android gespiegelt): Binärprüfung, Dekodieren, Ausschnitt, Schwärzen."""
    if b"\x00" in data[:BINARY_PROBE]:
        raise ToolError(f"{shown} is not a text file ({human_size(size)}). Only text files can be read.")
    text = decode_text(data)
    cut = size > len(data)
    if offset >= len(text) and text:
        raise ToolError(f"Offset {offset} is past the end of {shown} ({len(text)} characters).")
    part = text[offset:offset + max_chars]
    end = offset + len(part)
    total = f"at least {len(text)}" if cut else str(len(text))
    head = f"File {shown} (characters {offset}-{end} of {total}):"
    lines = [head, redact(part)]
    if end < len(text):
        lines.append(f"[More text follows; continue with offset {end}.]")
    elif cut:
        lines.append(f"[Only the first {human_size(len(data))} of this file can be read.]")
    return "\n".join(lines)


def tool_specs() -> list[dict]:
    """Werkzeugliste (tools/list) - wortgleich mit FilesServer.kt."""
    def tool(name, description, properties, required=()):
        schema = {"type": "object", "properties": {k: {"type": t, "description": d} for k, (t, d) in properties.items()}}
        if required:
            schema["required"] = list(required)
        return {"name": name, "description": description, "inputSchema": schema, "annotations": {"readOnlyHint": True}}

    return [
        tool("roots", "Lists the folders the user has shared for file access.", {}),
        tool("list", "Lists the files and subfolders of a shared folder (without folder: the shared folders).",
             {"folder": ("string", "Folder path, for example Documents/Invoices")}),
        tool("find", "Finds files by name with wildcards (* any characters, ? one character, ** any subfolders) in all subfolders "
                     "and lists path, size and date.",
             {"pattern": ("string", "File name pattern, for example *.pdf or Invoice_2026-??.docx"),
              "folder": ("string", "Folder to search in; default: all shared folders"),
              "limit": ("integer", f"Maximum number of results, default {DEFAULT_LIMIT}, at most {MAX_LIMIT}")}, ["pattern"]),
        tool("info", "Shows type, size and date of a file or folder.", {"path": ("string", "Path of the file or folder")}, ["path"]),
        tool("read", "Reads a text file, a part at a time.",
             {"path": ("string", "Path of the file"),
              "offset": ("integer", "Character position to start at, default 0"),
              "max_chars": ("integer", f"Number of characters, default {DEFAULT_CHARS}, at most {MAX_CHARS}")}, ["path"]),
    ]


DEFAULT_ROOTS = ("~",)


def local_files_client(name: str, roots: list[str] | None = None, protected: tuple[Path, ...] = ()) -> LocalMcpServer:
    """Der Server im Prozess (wie die eingebauten Server der Android-App): kein Unterprozess, läuft auch in der gepackten Exe."""
    server = FilesServer(parse_roots(list(roots) if roots else list(DEFAULT_ROOTS)), protected=protected)
    return LocalMcpServer(name, tool_specs(), server.handlers(), ToolError)
