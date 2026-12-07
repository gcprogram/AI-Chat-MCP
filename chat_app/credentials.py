"""Zugangsdaten für Portale (z. B. der API-Schlüssel von Chub), verschlüsselt neben der Konfiguration (Gegenstück: Android CredentialStore).

Windows: DPAPI (CryptProtectData) – nur dasselbe Windows-Konto kann die Datei wieder lesen, ohne eigenes Passwort und ohne Zusatzpaket.
Andere Systeme haben hier keine eingebaute Verschlüsselung: Speichern wird dort abgelehnt (lieber nichts als Klartext).
Die Werte erscheinen nie in Protokollen oder Fehlermeldungen.
"""
from __future__ import annotations

import ctypes
import json
import sys
from ctypes import wintypes
from pathlib import Path

from .config import APP_DIR

CREDENTIALS_PATH = APP_DIR / "credentials.bin"
CHUB_API_KEY = "chub_api_key"
_ENTROPY = b"AI-Chat-MCP credentials v1"  # bindet die Daten zusätzlich an diese App


class CredentialError(Exception):
    pass


class _Blob(ctypes.Structure):
    _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]


def _blob(data: bytes) -> tuple[_Blob, ctypes.Array]:
    buffer = ctypes.create_string_buffer(data, len(data))
    return _Blob(len(data), ctypes.cast(buffer, ctypes.POINTER(ctypes.c_char))), buffer


def available() -> bool:
    return sys.platform == "win32"


def _dpapi(data: bytes, protect: bool) -> bytes:
    if not available():
        raise CredentialError("Verschlüsselte Ablage gibt es nur unter Windows.")
    crypt32, kernel32 = ctypes.windll.crypt32, ctypes.windll.kernel32
    source, _keep = _blob(data)
    entropy, _keep2 = _blob(_ENTROPY)
    out = _Blob()
    function = crypt32.CryptProtectData if protect else crypt32.CryptUnprotectData
    # Flag 0x1 = CRYPTPROTECT_UI_FORBIDDEN (nie ein Dialog); die Beschreibung bleibt leer
    if not function(ctypes.byref(source), None, ctypes.byref(entropy), None, None, 0x1, ctypes.byref(out)):
        raise CredentialError("Ver- oder Entschlüsseln fehlgeschlagen (andere Windows-Anmeldung?).")
    try:
        return ctypes.string_at(out.pbData, out.cbData)
    finally:
        kernel32.LocalFree(out.pbData)


def load(path: Path | None = None) -> dict[str, str]:
    """Alle gespeicherten Zugangsdaten; leer, wenn es keine gibt oder sie nicht lesbar sind."""
    path = path or CREDENTIALS_PATH
    if not path.is_file() or not available():
        return {}
    try:
        data = json.loads(_dpapi(path.read_bytes(), protect=False).decode("utf-8"))
    except (CredentialError, OSError, ValueError, UnicodeDecodeError):
        return {}
    return {str(k): str(v) for k, v in data.items()} if isinstance(data, dict) else {}


def get(key: str, path: Path | None = None) -> str:
    return load(path).get(key, "")


def put(key: str, value: str, path: Path | None = None) -> None:
    """Setzt (oder löscht bei leerem Wert) einen Eintrag und schreibt die Datei verschlüsselt neu."""
    path = path or CREDENTIALS_PATH
    values = load(path)
    if value.strip():
        values[key] = value.strip()
    else:
        values.pop(key, None)
    if not values:
        path.unlink(missing_ok=True)
        return
    encrypted = _dpapi(json.dumps(values).encode("utf-8"), protect=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_bytes(encrypted)
    tmp.replace(path)
