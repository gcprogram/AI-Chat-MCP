"""Streaming-Client für OpenAI-kompatible Chat-Endpunkte (LM Studio, OpenAI, OpenRouter, ...)."""
from __future__ import annotations

import ipaddress
import hashlib
import json
import os
import re
import tempfile
import threading
from dataclasses import dataclass
from typing import Iterator
from urllib.parse import urlparse

import requests
import requests.certs


class LLMError(Exception):
    pass


def tls_message(exc: BaseException, url: str) -> str | None:
    """Verständliche Meldung, wenn die Ursache ein Zertifikatsproblem ist (sonst None)."""
    text = str(exc)
    if "CERTIFICATE_VERIFY_FAILED" not in text and not isinstance(exc, requests.exceptions.SSLError):
        return None
    host = urlparse(url).hostname or url
    if "IP address mismatch" in text or "Hostname mismatch" in text or "doesn't match" in text:
        return (f"Das Zertifikat des Servers gilt nicht für {host}. Hat sich die IP des Servers geändert? "
                "Auf dem Server './llm.sh cert' ausführen; die CA-Datei hier bleibt gültig.")
    if "has expired" in text or "not yet valid" in text:
        return "Das Zertifikat des Servers ist abgelaufen (oder die Uhr stimmt nicht). Auf dem Server './llm.sh cert' ausführen."
    if "WRONG_VERSION_NUMBER" in text or "record layer failure" in text:
        return f"{host} spricht kein TLS (alter Stand?). Adresse mit http:// versuchen oder den Server aktualisieren."
    return (f"Dem Zertifikat von {host} wird nicht vertraut. In den Einstellungen die CA-Datei des Servers "
            "(llm-ca.crt, './llm.sh cert') eintragen.")


@dataclass(frozen=True)
class StreamEvent:
    kind: str  # "content" | "reasoning" | "usage" | "tool_call" (text = Funktionsname)
    text: str = ""
    usage: dict | None = None
    arguments: str = ""  # nur bei tool_call: Argumente als JSON-Text


def dialect_for(base_url: str) -> str:
    """Welcher Anbieter hinter der Adresse steckt: "openai", "anthropic", "gemini" oder "standard" (LM Studio, Ollama, eigene Server).
    OpenAI und Gemini lehnen Felder wie repeat_penalty mit HTTP 400 ab, neuere OpenAI-Modelle wollen max_completion_tokens."""
    url = base_url.lower()
    if "api.openai.com" in url:
        return "openai"
    if "api.anthropic.com" in url:
        return "anthropic"
    if "generativelanguage.googleapis.com" in url:
        return "gemini"
    return "standard"


def is_local_server(base_url: str) -> bool:
    """Eigener Server im Heimnetz oder auf dem Rechner (LM Studio, Ollama): nur dort wird das Modell vorab geladen,
    bei Anbietern im Internet kostete die Anfrage Geld."""
    host = (urlparse(base_url if "://" in base_url else "http://" + base_url).hostname or "").lower()
    if not host:
        return False
    if host == "localhost" or host.endswith((".local", ".lan", ".localhost", ".home.arpa")) or "." not in host:
        return True
    try:
        address = ipaddress.ip_address(host)
    except ValueError:
        return False
    return address.is_private or address.is_loopback or address.is_link_local


def warm_up_messages(messages: list[dict]) -> list[dict]:
    """Nachrichten für das Vorladen: der echte Anfang (System-Prompt, Verlauf), damit der Server ihn zwischenspeichert, plus eine
    kurze Nutzerzeile, falls der Verlauf nicht mit einer endet (manche Chat-Vorlagen verlangen eine Nutzernachricht)."""
    if messages and messages[-1].get("role") == "user":
        return list(messages)
    return [*messages, {"role": "user", "content": "Hallo"}]


def is_openai_reasoning(model: str) -> bool:
    """OpenAI-Denkmodelle (o1, o3, o4-mini, gpt-5 ...): nur die Standardtemperatur, kein stop, keine Sampling-Parameter."""
    m = model.lower().removeprefix("ft:")
    return bool(re.match(r"^(o\d|gpt-5)", m)) and not m.startswith("gpt-5-chat")


def thinking_switch(model: str) -> bool:
    """Qwen3.5 und neuer (auch von OpenVINO Model Server/Ollama hinter dem llm-server): das Nachdenken ist eingeschaltet und
    lässt sich nicht per Text ("/no_think") abschalten, nur über `chat_template_kwargs`. Im Chat verbraucht es die Antwort-Token."""
    m = model.lower()
    # Qwen3 (ohne .5) denkt ebenfalls von sich aus (Qwen3-14B: leere Antwort); "Instruct"/"Coder" nie, bei "Thinking" ist es fest eingebaut
    old_qwen3 = re.search(r"qwen-?3(?![.\d])", m) and not any(w in m for w in ("instruct", "thinking", "coder"))
    return bool(re.search(r"qwen-?(3\.\d|[4-9]|14b)", m) or old_qwen3)


def build_payload(dialect: str, model: str, messages: list[dict], temperature: float, max_tokens: int,
                  stop: list[str] | None, extra: dict | None) -> dict:
    """Die Chat-Anfrage, auf das beschränkt, was der Anbieter annimmt (gleiche Regeln wie ChatPayload in der Android-App)."""
    reasoning = dialect == "openai" and is_openai_reasoning(model)
    payload: dict = {"model": model, "messages": messages, "stream": True}
    if not reasoning:
        payload["temperature"] = temperature
    payload["max_completion_tokens" if dialect == "openai" else "max_tokens"] = max_tokens
    if dialect in ("standard", "openai"):
        payload["stream_options"] = {"include_usage": True}
    if dialect == "standard" and thinking_switch(model):
        payload["chat_template_kwargs"] = {"enable_thinking": False}
    allowed = {
        "standard": None,
        "openai": set() if reasoning else {"top_p", "frequency_penalty", "presence_penalty"},
        "anthropic": {"top_p"},
        "gemini": {"top_p", "frequency_penalty", "presence_penalty"},
    }[dialect]
    for key, value in (extra or {}).items():
        if allowed is None or key in allowed:
            payload[key] = value
    if stop and not reasoning:
        payload["stop"] = stop
    return payload


def ca_bundle(path: str) -> str:
    """Zertifikate des Systems (certifi, wie requests sie nutzt) plus die eigene CA in einer Datei.

    requests vertraut mit verify=<Datei> nur dieser Datei. Mit der reinen CA wären öffentliche Anbieter nicht mehr erreichbar,
    deshalb wird sie an die normale Liste angehängt (zwischengespeichert im Temp-Ordner, Name = Prüfsumme des Inhalts).
    """
    with open(requests.certs.where(), "rb") as handle:
        base = handle.read()
    with open(path, "rb") as handle:
        own = handle.read()
    data = base.rstrip(b"\n") + b"\n" + own.strip() + b"\n"
    target = os.path.join(tempfile.gettempdir(), f"llm-ca-bundle-{hashlib.sha256(data).hexdigest()[:16]}.pem")
    if not os.path.isfile(target):
        part = f"{target}.{os.getpid()}"
        with open(part, "wb") as handle:
            handle.write(data)
        os.replace(part, target)
    return target


class ChatClient:
    def __init__(self, base_url: str, api_key: str = "", ca_cert: str = ""):
        self.base_url = base_url.rstrip("/")
        self.api_key = api_key
        self.ca_cert = (ca_cert or "").strip()
        self.dialect = dialect_for(self.base_url)

    def _verify(self) -> bool | str:
        """requests: Zertifikate des Systems (certifi), mit eigener CA zusätzlich diese."""
        if not self.ca_cert:
            return True
        path = os.path.expanduser(self.ca_cert)
        if not os.path.isfile(path):
            raise LLMError(f"CA-Datei nicht gefunden: {self.ca_cert}")
        return ca_bundle(path)

    def _unreachable(self, url: str, exc: requests.RequestException) -> LLMError:
        return LLMError(tls_message(exc, url) or f"Server nicht erreichbar ({url}): {exc}")

    def _headers(self) -> dict[str, str]:
        headers = {"Content-Type": "application/json"}
        if self.api_key:
            headers["Authorization"] = f"Bearer {self.api_key}"
            if self.dialect == "anthropic":
                headers["x-api-key"] = self.api_key
                headers["anthropic-version"] = "2023-06-01"
        return headers

    def list_models(self) -> list[str]:
        url = f"{self.base_url}/models"
        try:
            response = requests.get(url, headers=self._headers(), timeout=10, verify=self._verify())
        except requests.RequestException as exc:
            raise self._unreachable(url, exc) from exc
        if response.status_code == 401:
            raise LLMError("Nicht autorisiert - API-Schlüssel prüfen.")
        if response.status_code != 200:
            raise LLMError(f"Serverfehler {response.status_code}: {response.text[:300]}")
        try:
            ids = [m["id"] for m in response.json()["data"]]
        except (ValueError, KeyError, TypeError) as exc:
            raise LLMError(f"Unerwartetes Antwortformat: {response.text[:200]}") from exc
        return [i for i in ids if "embed" not in i.lower()]

    def warm_up(self, model: str, messages: list[dict], *, temperature: float, stop: list[str] | None = None,
                extra: dict | None = None, tools: list[dict] | None = None) -> bool:
        """Lädt das Modell auf dem Server (LM Studio lädt bei der ersten Anfrage) und lässt den Prompt-Anfang berechnen:
        eine Anfrage mit einem Token Antwort. Fehler werden verschluckt, die erste echte Anfrage meldet sie."""
        try:
            stream = self.stream_chat(model, warm_up_messages(messages), temperature=temperature, max_tokens=1, stop=stop,
                                      extra=extra, tools=tools)
            try:
                for _event in stream:
                    pass
            finally:
                stream.close()
            return True
        except (LLMError, requests.RequestException):
            return False

    def stream_chat(self, model: str, messages: list[dict], *, temperature: float, max_tokens: int,
                    stop: list[str] | None = None, cancel: threading.Event | None = None,
                    extra: dict | None = None, tools: list[dict] | None = None) -> Iterator[StreamEvent]:
        """tools: Funktionsbeschreibungen (OpenAI-Format) für natives Tool-Calling; Aufrufe kommen am Ende des
        Streams als StreamEvent("tool_call") - die Deltas werden hier zusammengesetzt."""
        payload = build_payload(self.dialect, model, messages, temperature, max_tokens, stop, extra)
        if tools:
            payload["tools"] = tools
        calls: dict[int, dict] = {}
        url = f"{self.base_url}/chat/completions"
        try:
            # Lese-Timeout großzügig: LM Studio lädt das Modell beim ersten Request nach.
            response = requests.post(url, headers=self._headers(), json=payload, stream=True, timeout=(10, 300),
                                     verify=self._verify())
        except requests.RequestException as exc:
            raise self._unreachable(url, exc) from exc
        with response:
            if response.status_code == 401:
                raise LLMError("Nicht autorisiert - API-Schlüssel prüfen.")
            if response.status_code != 200:
                raise LLMError(f"Serverfehler {response.status_code}: {response.text[:300]}")
            try:
                for raw in response.iter_lines():  # Bytes: SSE hat kein Charset, Umlaute selbst als UTF-8 lesen
                    if cancel is not None and cancel.is_set():
                        return
                    line = raw.decode("utf-8", errors="replace").strip()
                    if not line.startswith("data:"):
                        continue
                    data = line[5:].strip()
                    if data == "[DONE]":
                        break
                    yield from self._events(data, calls)
            except requests.RequestException as exc:
                raise LLMError(f"Verbindung während der Antwort abgebrochen: {exc}") from exc
            for _, call in sorted(calls.items()):
                if call["name"]:
                    yield StreamEvent("tool_call", call["name"], arguments=call["arguments"])

    @staticmethod
    def _events(data: str, calls: dict[int, dict] | None = None) -> Iterator[StreamEvent]:
        try:
            chunk = json.loads(data)
        except ValueError:
            return
        if chunk.get("error"):
            raise LLMError(f"Serverfehler: {chunk['error']}")
        for choice in chunk.get("choices") or []:
            delta = choice.get("delta") or {}
            reasoning = delta.get("reasoning_content") or delta.get("reasoning")
            if reasoning:
                yield StreamEvent("reasoning", reasoning)
            if delta.get("content"):
                yield StreamEvent("content", delta["content"])
            for part in delta.get("tool_calls") or []:  # Name kommt im ersten Fragment, Argumente stückweise
                if calls is None or not isinstance(part, dict):
                    continue
                call = calls.setdefault(int(part.get("index") or 0), {"name": "", "arguments": ""})
                function = part.get("function") or {}
                name = function.get("name") or ""
                if name != call["name"]:  # manche Server wiederholen den vollständigen Namen in jedem Fragment
                    call["name"] += name
                call["arguments"] += function.get("arguments") or ""
        if chunk.get("usage"):
            yield StreamEvent("usage", usage=chunk["usage"])
