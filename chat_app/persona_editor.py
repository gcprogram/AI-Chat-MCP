"""Fenster zum Anlegen, Bearbeiten und Löschen von Companions (companions/*.char) inkl. Avatar und Werkzeug-Auswahl."""
from __future__ import annotations

import base64
import io
import re
import threading
import tkinter as tk
from dataclasses import replace
from pathlib import Path
from tkinter import filedialog, messagebox, simpledialog, ttk

from .avatar import FILE_TYPES, AvatarError, AvatarView, encode_avatar, load_photo
from .card_sources import fetch_card
from .chub_search import ChubSearchWindow, CredentialsDialog, chub_fetch
from .character_card import (IMPROVE, SHORTEN, CardError, apply_optimized, card_extras, card_file_text, card_to_persona, card_tokens, optimize_messages,
                             parse_optimized, persona_to_card, read_card, too_long, write_png)
from .config import MCP_CONFIG_PATH
from .llm_client import ChatClient, LLMError
from .persona import (Persona, delete_persona, list_personas, load_persona, remove_avatar_file, save_persona,
                      unique_id)


# Antwortsprachen zur Auswahl (wie in der Android-App)
LANGUAGES = ["Deutsch", "English", "English (UK)", "Français", "Español", "Italiano", "Japanese"]
MODE_LABELS = {"marker": "Textmarker (für kleine Modelle)", "native": "Nativ (tools-Parameter der API)"}


class ScrollFrame(ttk.Frame):
    """Rahmen mit senkrechter Scrollleiste: Inhalt kommt in .inner. Das Mausrad scrollt, solange die Maus darüber ist
    (nicht über einem Textfeld, das scrollt selbst)."""

    def __init__(self, master):
        super().__init__(master)
        self.canvas = tk.Canvas(self, highlightthickness=0, borderwidth=0)
        bar = ttk.Scrollbar(self, orient=tk.VERTICAL, command=self.canvas.yview)
        self.canvas.configure(yscrollcommand=bar.set)
        bar.pack(side=tk.RIGHT, fill=tk.Y)
        self.canvas.pack(side=tk.LEFT, fill=tk.BOTH, expand=True)
        self.inner = ttk.Frame(self.canvas)
        window = self.canvas.create_window((0, 0), window=self.inner, anchor="nw")
        self.inner.bind("<Configure>", lambda _e: self.canvas.configure(scrollregion=self.canvas.bbox("all")))
        self.canvas.bind("<Configure>", lambda e: self.canvas.itemconfigure(window, width=e.width))
        self.bind("<Enter>", lambda _e: self.bind_all("<MouseWheel>", self._wheel))
        self.bind("<Leave>", lambda _e: self.unbind_all("<MouseWheel>"))

    def _wheel(self, event) -> None:
        if isinstance(event.widget, (tk.Text, tk.Listbox)) or str(event.widget).find(str(self)) != 0:
            return
        if self.inner.winfo_height() > self.canvas.winfo_height():
            self.canvas.yview_scroll(-1 if event.delta > 0 else 1, "units")


class PersonaEditor(tk.Toplevel):
    def __init__(self, app, select: str | None = None):
        super().__init__(app.root)
        self.app = app
        self.title("Companions")
        self.geometry("860x780")
        self.minsize(640, 420)
        self.columnconfigure(0, weight=1)
        self.rowconfigure(1, weight=1)
        self.current_id = ""  # leer = neuer, noch nicht gespeicherter Companion
        self.avatar_new: Path | None = None  # frisch gewähltes Bild (wird beim Speichern kopiert)
        self.avatar_saved = ""  # bereits gespeicherter relativer Pfad (älteres Format)
        self.avatar_data_saved = ""  # bereits eingebettetes Bild (Base64)
        self.hidden_tools: list[str] = []  # freigeschaltet, aber gerade nicht verfügbar - nicht verlieren
        self.tool_vars: dict[str, tk.BooleanVar] = {}
        self.approve_vars: dict[str, tk.BooleanVar] = {}  # vorab genehmigt (ohne Rückfrage)
        self.hidden_approved: list[str] = []
        self.choice_vars: dict[str, tk.StringVar] = {}  # Tastensatz-Werkzeug -> erlaubte Tasten (kommagetrennt, leer = alle)
        self.hidden_choices: dict[str, list[str]] = {}
        self.last_card_error = ""  # letzter Fehler beim Sammel-Import
        self.card_saved: dict = {}  # übrige Felder einer importierten Charakterkarte (gehen beim PNG-Export wieder mit)
        self.optimizing = False

        header = ttk.Frame(self)
        header.grid(row=0, column=0, columnspan=2, sticky="we", padx=10, pady=8)
        top = ttk.Frame(header)
        top.pack(side=tk.TOP, anchor="w")
        cards = ttk.Frame(header)  # Charakterkarten (SillyTavern & Co.) in einer zweiten Zeile
        cards.pack(side=tk.TOP, anchor="w", pady=(6, 0))
        ttk.Label(top, text="Companion:").pack(side=tk.LEFT)
        self.combo = ttk.Combobox(top, state="readonly", width=24)
        self.combo.pack(side=tk.LEFT, padx=5)
        self.combo.bind("<<ComboboxSelected>>", lambda _e: self._load(self.combo.get()))
        ttk.Button(top, text="Neu", command=self.new).pack(side=tk.LEFT, padx=5)
        self.delete_btn = ttk.Button(top, text="Löschen", command=self.delete)
        self.delete_btn.pack(side=tk.LEFT)
        ttk.Label(cards, text="Charakterkarten:").pack(side=tk.LEFT)
        ttk.Button(cards, text="Datei…", command=self.import_card).pack(side=tk.LEFT, padx=(5, 5))
        self.url_btn = ttk.Button(cards, text="Von Adresse…", command=self.import_card_url)
        self.url_btn.pack(side=tk.LEFT, padx=(0, 5))
        ttk.Button(cards, text="Chub durchsuchen…", command=lambda: ChubSearchWindow(self)).pack(side=tk.LEFT, padx=(0, 5))
        ttk.Button(cards, text="Als PNG exportieren…", command=self.export_card).pack(side=tk.LEFT, padx=(0, 5))
        ttk.Button(cards, text="Zugangsdaten…", command=lambda: CredentialsDialog(self)).pack(side=tk.LEFT)

        # Zwei Reiter: die Figur selbst und ihre Werkzeuge (MCP); beide scrollen, Speichern bleibt unten stehen
        self.notebook = ttk.Notebook(self)
        self.notebook.grid(row=1, column=0, sticky="nsew", padx=10)
        form_page, tools_page = ScrollFrame(self.notebook), ScrollFrame(self.notebook)
        self.notebook.add(form_page, text="Companion")
        self.notebook.add(tools_page, text="Werkzeuge (MCP)")
        self.form = form_page.inner
        self.form.columnconfigure(1, weight=1)
        tools = tools_page.inner
        tools.columnconfigure(1, weight=1)

        self.name = self._entry("Name:", 1)
        self.description = self._text("Beschreibung:", 2, 5)
        ttk.Label(self.form, text="{{char}} = Name,\n{{user}} = du\n(werden ersetzt)", foreground="#666666",
                  justify=tk.LEFT).grid(row=3, column=0, sticky="nw", padx=10)
        length = ttk.Frame(self.form)
        length.grid(row=3, column=1, sticky="w", padx=10)
        self.length_label = ttk.Label(length, foreground="#666666")
        self.length_label.pack(side=tk.LEFT)
        self.shorten_btn = ttk.Button(length, text="Kürzen (KI)", command=lambda: self.optimize(SHORTEN))
        self.shorten_btn.pack(side=tk.LEFT, padx=(10, 4))
        self.improve_btn = ttk.Button(length, text="Verbessern (KI)", command=lambda: self.optimize(IMPROVE))
        self.improve_btn.pack(side=tk.LEFT)
        self.personality = self._text("Wesen:", 4, 2)
        self.scenario = self._text("Ausgangslage:", 5, 2)
        ttk.Label(self.form, text="Sprache:").grid(row=6, column=0, sticky="nw", padx=10, pady=5)
        self.language = ttk.Combobox(self.form, state="readonly", width=24, values=LANGUAGES)
        self.language.grid(row=6, column=1, sticky="w", padx=10, pady=5)
        self.greeting = self._text("Begrüßung:", 7, 3)
        self.examples = self._text("Beispieldialoge:", 8, 3)
        self.rules = self._text("Regeln (eine pro Zeile):", 9, 4)
        for widget in (self.description, self.personality, self.scenario, self.greeting, self.examples):
            widget.bind("<KeyRelease>", lambda _e: self._update_length())

        ttk.Label(self.form, text="Avatar:").grid(row=10, column=0, sticky="nw", padx=10, pady=5)
        avatar = ttk.Frame(self.form)
        avatar.grid(row=10, column=1, sticky="w", padx=10, pady=5)
        self.avatar_view = AvatarView(avatar)
        self.avatar_view.pack(side=tk.LEFT)
        ttk.Button(avatar, text="Bild wählen…", command=self.choose_avatar).pack(side=tk.LEFT, padx=8)
        ttk.Button(avatar, text="Entfernen", command=self.clear_avatar).pack(side=tk.LEFT)

        ttk.Label(tools, text="Werkzeug-Modus:").grid(row=0, column=0, sticky="nw", padx=10, pady=5)
        mode = ttk.Frame(tools)
        mode.grid(row=0, column=1, sticky="w", padx=10, pady=5)
        self.mode = ttk.Combobox(mode, state="readonly", width=34, values=list(MODE_LABELS.values()))
        self.mode.pack(side=tk.LEFT)
        ttk.Label(mode, foreground="#666666", text="  Nativ nur für Modelle mit Tool-Unterstützung.").pack(side=tk.LEFT)
        ttk.Label(tools, foreground="#666666", wraplength=640, justify=tk.LEFT,
                  text="Jedes freigeschaltete Werkzeug kostet Kontext (seine Beschreibung geht bei jeder Anfrage mit). "
                       "Neue und importierte Companions haben keine Werkzeuge.").grid(row=1, column=0, columnspan=2, sticky="w", padx=10)
        ttk.Label(tools, text="Werkzeuge:").grid(row=2, column=0, sticky="nw", padx=10, pady=5)
        tools_box = ttk.Frame(tools)
        tools_box.grid(row=2, column=1, sticky="w", padx=10, pady=5)
        tool_actions = ttk.Frame(tools_box)
        tool_actions.pack(anchor="w", pady=(0, 4))
        ttk.Button(tool_actions, text="Cleanup", command=self.cleanup_tools).pack(side=tk.LEFT)
        ttk.Button(tool_actions, text="Reload MCPs", command=self.reload_mcps).pack(side=tk.LEFT, padx=6)
        ttk.Label(tools_box, foreground="#666666",
                  text="Cleanup wählt alle Werkzeuge ab. Reload MCPs liest die Server neu; Neues bleibt abgewählt.").pack(anchor="w", pady=(0, 4))
        self.tools_frame = ttk.Frame(tools_box)
        self.tools_frame.pack(anchor="w")

        buttons = ttk.Frame(self)
        buttons.grid(row=2, column=0, pady=10)
        ttk.Button(buttons, text="Speichern", command=self.save).pack(side=tk.LEFT, padx=5)
        ttk.Button(buttons, text="Schließen", command=self.destroy).pack(side=tk.LEFT, padx=5)

        self._refresh_list()
        ids = list_personas(self.app.personas_dir)
        if select in ids:
            self._load(select)
        elif ids:
            self._load(ids[0])
        else:
            self.new()

    # --- Aufbau ----------------------------------------------------------------------------------

    def _entry(self, label: str, row: int) -> ttk.Entry:
        ttk.Label(self.form, text=label).grid(row=row, column=0, sticky="nw", padx=10, pady=5)
        entry = ttk.Entry(self.form, width=56)
        entry.grid(row=row, column=1, sticky="we", padx=10, pady=5)
        return entry

    def _text(self, label: str, row: int, height: int) -> tk.Text:
        ttk.Label(self.form, text=label).grid(row=row, column=0, sticky="nw", padx=10, pady=5)
        text = tk.Text(self.form, width=56, height=height, wrap=tk.WORD)
        text.grid(row=row, column=1, sticky="we", padx=10, pady=5)
        return text

    def _refresh_list(self, select: str | None = None) -> None:
        ids = list_personas(self.app.personas_dir)
        self.combo.configure(values=ids)
        self.combo.set(select if select in ids else "")
        self.delete_btn.configure(state=tk.NORMAL if len(ids) > 1 else tk.DISABLED)  # einer muss übrig bleiben

    def _build_tool_checks(self, enabled: list[str], approved: list[str], choices: dict[str, list[str]] | None = None) -> None:
        for child in self.tools_frame.winfo_children():
            child.destroy()
        choices = choices or {}
        running = set(self.app.registry.available())
        available = self.app.registry.selectable()  # auch Werkzeuge, deren Server gerade nicht läuft: der Companion lässt sich immer einrichten
        self.tool_vars = {a: tk.BooleanVar(value=a in enabled) for a in available}
        self.approve_vars = {a: tk.BooleanVar(value=a in approved) for a in available}
        self.hidden_tools = [t for t in enabled if t not in available]
        self.hidden_approved = [t for t in approved if t not in available]
        self.choice_vars = {}
        if available:
            ttk.Label(self.tools_frame, foreground="#666666",
                      text="Freischalten  ·  ohne Rückfrage (vorab genehmigt)").grid(row=0, column=0, columnspan=2,
                                                                                       sticky="w")
        row = 0
        for alias in available:
            row += 1
            spec = self.app.registry.tools.get(alias)
            text = f"{alias} – {spec.description}" if spec else f"{alias} – (Server derzeit nicht erreichbar)"
            ttk.Checkbutton(self.tools_frame, text=text, variable=self.tool_vars[alias]).grid(row=row, column=0, sticky="w")
            ttk.Checkbutton(self.tools_frame, text="ohne Rückfrage", variable=self.approve_vars[alias]
                            ).grid(row=row, column=1, sticky="w", padx=(12, 0))
            if spec is not None and spec.buttons and alias in running:  # Tastensatz: nur ausgewählte Tasten sind für den Companion sichtbar
                row += 1
                self.choice_vars[alias] = tk.StringVar(value=", ".join(choices.get(alias, [])))
                line = ttk.Frame(self.tools_frame)
                line.grid(row=row, column=0, columnspan=2, sticky="we", padx=(24, 0))
                ttk.Label(line, text="Erlaubte Tasten (leer = alle):", foreground="#666666").pack(side=tk.LEFT)
                ttk.Entry(line, textvariable=self.choice_vars[alias], width=40).pack(side=tk.LEFT, padx=6)
                ttk.Label(line, text=", ".join(spec.buttons), foreground="#999999").pack(side=tk.LEFT)
        self.hidden_choices = {a: v for a, v in choices.items() if a not in self.choice_vars}
        if not available:
            ttk.Label(self.tools_frame, foreground="#666666",
                      text="Keine Werkzeuge verfügbar (mcp_servers.json anlegen, siehe README).").grid(row=0, column=0)

    # --- Formular ----------------------------------------------------------------------------------

    def _fill(self, persona: Persona) -> None:
        self.current_id, self.avatar_new, self.avatar_saved = persona.id, None, persona.avatar
        self.avatar_data_saved = persona.avatar_data
        self.name.delete(0, tk.END)
        self.name.insert(0, persona.name)
        # ein bereits gespeicherter freier Wert (z. B. "Plattdeutsch") bleibt auswählbar
        self.language.configure(values=LANGUAGES + ([persona.language] if persona.language not in LANGUAGES else []))
        self.language.set(persona.language)
        self.card_saved = dict(persona.card)
        self._set_texts(persona)
        self._build_tool_checks(persona.tools, persona.approved_tools, persona.tool_choices)
        self.mode.set(MODE_LABELS.get(persona.tool_mode, MODE_LABELS["marker"]))
        self.avatar_view.show(persona, self.app.personas_dir)

    def _set_texts(self, persona: Persona) -> None:
        for widget, value in ((self.description, persona.description), (self.personality, persona.personality),
                              (self.scenario, persona.scenario), (self.greeting, persona.greeting), (self.examples, persona.examples),
                              (self.rules, "\n".join(persona.rules))):
            widget.delete("1.0", tk.END)
            widget.insert("1.0", value)
        self._update_length()

    def _update_length(self) -> None:
        persona = self._collect()
        tokens, limit = card_tokens(persona), self.app.config.context_tokens // 5
        warn = too_long(persona, self.app.config.context_tokens)
        self.length_label.configure(foreground="#b00020" if warn else "#666666",
                                    text=f"Figur ≈ {tokens} Token" + (f" – mehr als {limit} (ein Fünftel des Kontexts): kürzen empfohlen" if warn else ""))

    def _collect(self) -> Persona:
        return Persona(
            name=self.name.get().strip(),
            description=self.description.get("1.0", tk.END).strip(),
            personality=self.personality.get("1.0", tk.END).strip(),
            scenario=self.scenario.get("1.0", tk.END).strip(),
            examples=self.examples.get("1.0", tk.END).strip(),
            card=dict(self.card_saved),
            language=self.language.get().strip() or "Deutsch",
            greeting=self.greeting.get("1.0", tk.END).strip(),
            rules=[r.strip() for r in self.rules.get("1.0", tk.END).splitlines() if r.strip()],
            avatar=self.avatar_saved, avatar_data=self.avatar_data_saved,
            tools=[a for a, var in self.tool_vars.items() if var.get()] + self.hidden_tools,
            approved_tools=[a for a, var in self.approve_vars.items() if var.get() and self.tool_vars[a].get()]
            + self.hidden_approved,
            tool_choices=self._collect_choices(),
            tool_mode=next((k for k, v in MODE_LABELS.items() if v == self.mode.get()), "marker"),
            id=self.current_id)

    def _collect_choices(self) -> dict[str, list[str]]:
        """Erlaubte Tasten je freigeschaltetem Tastensatz; alle Tasten (oder keine Angabe) wird nicht gespeichert."""
        result = dict(self.hidden_choices)
        for alias, var in self.choice_vars.items():
            spec = self.app.registry.tools.get(alias)
            if spec is None or not self.tool_vars[alias].get():
                continue
            wanted = [w.strip() for w in re.split(r"[,;]", var.get()) if w.strip()]
            valid = [b for b in spec.buttons if b.lower() in {w.lower() for w in wanted}]
            if valid and len(valid) < len(spec.buttons):
                result[alias] = valid
        return result

    def cleanup_tools(self) -> None:
        """Alle Werkzeuge dieses Companions abwählen (Freischaltung, "ohne Rückfrage", erlaubte Tasten, auch nicht mehr vorhandene).
        Gespeichert wird erst mit "Speichern"."""
        if not messagebox.askyesno("Cleanup", "Alle Werkzeuge dieses Companions abwählen?\n(Gespeichert wird erst mit „Speichern“.)", parent=self):
            return
        self._build_tool_checks([], [], {})
        self.hidden_tools, self.hidden_approved, self.hidden_choices = [], [], {}

    def reload_mcps(self) -> None:
        """Server neu starten und alle Werkzeuge (bei der Fernbedienung auch jede Taste) neu einlesen. Was dieser Companion
        freigeschaltet hat, bleibt; neue Werkzeuge und neue Tasten kommen deaktiviert dazu (Tasten: "alle" wird dafür zur
        ausdrücklichen Liste). Ist ein Server nicht erreichbar, bleibt seine Freischaltung unverändert."""
        registry = self.app.registry
        persona = self._collect()
        before = {a: list(s.buttons) for a, s in registry.tools.items() if s.buttons}
        pinned = dict(persona.tool_choices)
        for alias, known in before.items():
            if alias in persona.tools and alias not in pinned:
                pinned[alias] = known  # bisher "alle": die damals bekannten Tasten festhalten, damit neue deaktiviert bleiben
        self.config(cursor="watch")
        self.update_idletasks()
        try:
            registry.reload(MCP_CONFIG_PATH)
        except Exception as exc:  # noqa: BLE001 - Anzeige für den Nutzer
            messagebox.showerror("Reload MCPs", f"Server konnten nicht neu gelesen werden: {exc}", parent=self)
            return
        finally:
            self.config(cursor="")
        self._build_tool_checks(persona.tools, persona.approved_tools, pinned)
        report = []
        for alias, spec in registry.tools.items():
            if spec.buttons and alias in before:
                new = [b for b in spec.buttons if b not in before[alias]]
                gone = [b for b in before[alias] if b not in spec.buttons]
                if new:
                    report.append(f"{alias}: neue Tasten (deaktiviert): {', '.join(new)}")
                if gone:
                    report.append(f"{alias}: nicht mehr vorhanden: {', '.join(gone)}")
        if registry.errors:
            report.append("Nicht erreichbar: " + " | ".join(registry.errors))
        report.append("Gespeichert wird erst mit „Speichern“.")
        messagebox.showinfo("Reload MCPs", "\n".join(report), parent=self)
        update = getattr(self.app, "_on_tools_ready", None)
        if callable(update):
            update(None)

    def _load(self, persona_id: str) -> None:
        self._fill(load_persona(persona_id, self.app.personas_dir))
        self.combo.set(persona_id)

    def new(self) -> None:
        self._fill(Persona(name="", description="Du bist eine freundliche, neugierige Gesprächspartnerin.",
                           greeting="Hallo! Schön, dass du da bist."))
        self.combo.set("")
        self.name.focus_set()

    # --- Aktionen ----------------------------------------------------------------------------------

    def choose_avatar(self) -> None:
        path = filedialog.askopenfilename(parent=self, title="Avatar-Bild wählen", filetypes=FILE_TYPES)
        if path:
            self.set_avatar(Path(path))

    def set_avatar(self, path: Path) -> bool:
        try:
            load_photo(path)  # früh prüfen, ob Tk/Pillow das Bild lesen kann
        except AvatarError as exc:
            messagebox.showerror("Avatar", str(exc), parent=self)
            return False
        self.avatar_new = path
        self.avatar_view.show_path(path, self.name.get())
        return True

    def clear_avatar(self) -> None:
        self.avatar_new, self.avatar_saved, self.avatar_data_saved = None, "", ""
        self.avatar_view.show_path(None, self.name.get())

    def save(self) -> str | None:
        persona = self._collect()
        if not persona.name:
            messagebox.showwarning("Name fehlt", "Bitte dem Companion einen Namen geben.", parent=self)
            return None
        directory = self.app.personas_dir
        persona.id = persona.id or unique_id(persona.name, directory)
        try:
            old = load_persona(persona.id, directory) if self.current_id else None
            if self.avatar_new is not None:  # neues Bild: es kommt in die Companion-Datei (ersetzt das bisherige)
                persona.avatar_data = encode_avatar(self.avatar_new)
                persona.avatar = ""
                if old is not None and old.avatar:
                    remove_avatar_file(old, directory)  # eine alte Bilddatei in avatars/ wird nicht mehr gebraucht
            elif old is not None and old.avatar and not persona.avatar:
                remove_avatar_file(old, directory)  # Avatar wurde entfernt
            save_persona(persona, directory)
        except (OSError, AvatarError) as exc:
            messagebox.showerror("Speichern fehlgeschlagen", str(exc), parent=self)
            return None
        self.current_id, self.avatar_new, self.avatar_saved = persona.id, None, persona.avatar
        self.avatar_data_saved = persona.avatar_data
        self._refresh_list(persona.id)
        self.app.on_personas_changed(saved=persona.id)
        return persona.id

    # --- Charakterkarten (SillyTavern, Chub, aicharactercards.com, …) ----------------------------------------

    def import_card(self) -> None:
        path = filedialog.askopenfilename(parent=self, title="Charakterkarte importieren",
                                          filetypes=[("Charakterkarten", "*.png *.aichar *.json"), ("Alle Dateien", "*.*")])
        if path:
            self.import_card_file(Path(path))

    def import_card_file(self, path: Path, ask: bool = True) -> str | None:
        """Legt aus einer Karte (PNG oder JSON) einen neuen Companion an (Werkzeuge aus) und zeigt ihn. Ist die Figur sehr lang,
        wird Kürzen mit der KI angeboten (das Ergebnis steht dann ungespeichert im Formular)."""
        try:
            data, image = read_card(path.read_bytes())
        except (OSError, CardError) as exc:
            messagebox.showerror("Karte importieren", str(exc), parent=self)
            return None
        return self._add_card(data, image, ask, from_file=True)

    def import_card_url(self) -> None:
        url = simpledialog.askstring(
            "Karte von Adresse importieren", "Adresse der Figur (Chub, aicharactercards.com, RisuRealm, Pygmalion) oder Link auf eine PNG-/JSON-Karte:",
            parent=self)
        if url and url.strip():
            self.import_card_from(url.strip())

    def import_cards_from(self, urls: list[str], on_done=None) -> None:
        """Importiert mehrere Karten nacheinander (ohne Rückfragen je Figur) und fasst am Ende zusammen. on_done(Kennungen) für Tests."""
        imported: list[str] = []
        failed: list[str] = []

        def step(index: int) -> None:
            if index >= len(urls):
                lines = [f"{len(imported)} von {len(urls)} importiert."]
                if failed:
                    lines += ["", "Nicht importiert:"] + failed
                long = [pid for pid in imported if too_long(load_persona(pid, self.app.personas_dir), self.app.config.context_tokens)]
                if long:
                    lines += ["", "Sehr lang (Kürzen empfohlen): " + ", ".join(long)]
                messagebox.showinfo("Charakterkarten importieren", "\n".join(lines), parent=self)
                if on_done is not None:
                    on_done(imported)
                return

            def done(persona_id: str | None) -> None:
                if persona_id:
                    imported.append(persona_id)
                else:
                    failed.append(f"{urls[index]}: {self.last_card_error}")
                step(index + 1)

            self.import_card_from(urls[index], ask=False, on_done=done, report=False)

        step(0)

    def import_card_from(self, url: str, ask: bool = True, on_done=None, report: bool = True) -> None:
        """Lädt die Karte im Hintergrund und legt danach den Companion an (wie beim Datei-Import). on_done(Kennung oder None) für Tests.
        report=False: Fehler nicht anzeigen, sondern in last_card_error ablegen (Sammel-Import)."""
        self.url_btn.configure(state=tk.DISABLED)
        self.length_label.configure(text="Lade die Karte …", foreground="#666666")
        outcome: list = []
        fetch = chub_fetch()  # mit dem gespeicherten Chub-Schlüssel, falls vorhanden

        def work() -> None:
            try:
                outcome.append(fetch_card(url, fetch))
            except Exception as exc:  # noqa: BLE001 - jeder Fehler muss im Fenster ankommen
                outcome.append(exc)

        def poll() -> None:
            if not self.winfo_exists():
                return
            if not outcome:
                self.after(100, poll)
                return
            self.url_btn.configure(state=tk.NORMAL)
            result, persona_id = outcome[0], None
            if isinstance(result, Exception):
                self._update_length()
                self.last_card_error = str(result).splitlines()[0] if isinstance(result, CardError) else f"Fehler: {result}"
                if report:
                    messagebox.showerror("Karte von Adresse importieren", str(result) if isinstance(result, CardError) else f"Fehler: {result}",
                                         parent=self)
            else:
                persona_id = self._add_card(*result, ask)
            if on_done is not None:
                on_done(persona_id)

        threading.Thread(target=work, daemon=True).start()
        self.after(100, poll)

    def _add_card(self, data: dict, image: bytes | None, ask: bool, from_file: bool = False) -> str:
        try:
            avatar = encode_avatar(image) if image is not None else ""
        except AvatarError:
            avatar = ""  # Bild unlesbar: die Figur kommt trotzdem, ein Bild lässt sich später wählen
        persona = card_to_persona(data, avatar_data=avatar, language="Deutsch")
        extras = card_extras(data) if from_file and ask else {}  # Karten aus dem Netz bringen nie Werkzeuge mit
        if extras and self._accept_extras(persona.name, extras):
            persona = replace(persona, **extras)
        persona.id = unique_id(persona.name, self.app.personas_dir)
        save_persona(persona, self.app.personas_dir)
        self._refresh_list(persona.id)
        self._load(persona.id)
        self.app.on_personas_changed(saved=persona.id)
        if ask and too_long(persona, self.app.config.context_tokens) and messagebox.askyesno(
                "Figur sehr lang", f"„{persona.name}“ braucht etwa {card_tokens(persona)} Token, mehr als ein Fünftel des Kontexts "
                f"({self.app.config.context_tokens}). Für Regeln, Werkzeuge und den Verlauf bleibt dann wenig Platz.\n\n"
                "Jetzt mit der KI kürzen? (Das Ergebnis erscheint im Formular und gilt erst nach „Speichern“.)", parent=self):
            self.optimize(SHORTEN)
        return persona.id

    def _accept_extras(self, name: str, extras: dict) -> bool:
        lines = []
        if extras["tools"]:
            lines.append("Werkzeuge: " + ", ".join(extras["tools"]))
        if extras["approved_tools"]:
            lines.append("Ohne Rückfrage: " + ", ".join(extras["approved_tools"]))
        if extras["daily_update"]:
            lines.append("Tagesupdate beim Start")
        if extras["nudge_hours"]:
            lines.append(f"Nudge me: nach {extras['nudge_hours']} Stunden (nur in der Android-App)")
        return messagebox.askyesno(
            "Werkzeuge übernehmen?", f"Die Karte „{name}“ bringt eigene Freigaben mit. Übernimm sie nur, wenn die Karte von dir stammt.\n\n"
            + "\n".join(lines), default=messagebox.NO, parent=self)

    def export_card(self) -> None:
        persona = self._collect()
        if not persona.name:
            messagebox.showwarning("Name fehlt", "Bitte dem Companion einen Namen geben.", parent=self)
            return
        path = filedialog.asksaveasfilename(parent=self, title="Als PNG-Karte exportieren", defaultextension=".png",
                                            initialfile=f"{persona.name}.png", filetypes=[("PNG-Charakterkarte", "*.png")])
        if path:
            try:
                had_png = Path(path).exists()  # dann hat der Dialog schon nach dem Ersetzen gefragt
                Path(path).write_bytes(self.card_png(persona))
                # dieselbe Karte als lesbarer Text daneben; das Bild kann noch das gespeicherte sein
                whole = replace(persona, avatar_data=persona.avatar_data or self.avatar_data_saved)
                text_file = Path(path).with_suffix(".aichar")
                if had_png or not text_file.exists() or messagebox.askyesno(
                        "Exportieren", f"„{text_file.name}“ gibt es schon. Ersetzen?", parent=self):
                    text_file.write_text(card_file_text(whole), encoding="utf-8", newline="\n")
            except (OSError, AvatarError) as exc:
                messagebox.showerror("Exportieren", str(exc), parent=self)

    def card_png(self, persona: Persona) -> bytes:
        """PNG mit Karte (wie SillyTavern): das Avatar-Bild (frisch gewählt oder eingebettet), sonst eine einfarbige Fläche."""
        from PIL import Image
        if self.avatar_new is not None:
            source = Image.open(self.avatar_new)
        elif persona.avatar_data or self.avatar_data_saved:
            source = Image.open(io.BytesIO(base64.b64decode(persona.avatar_data or self.avatar_data_saved)))
        elif persona.avatar and (self.app.personas_dir / persona.avatar).is_file():
            source = Image.open(self.app.personas_dir / persona.avatar)
        else:
            source = Image.new("RGB", (512, 512), (90, 110, 140))
        buffer = io.BytesIO()
        with source:
            source.convert("RGB").save(buffer, "PNG")
        return write_png(buffer.getvalue(), persona_to_card(persona))

    def optimize(self, mode: str) -> None:
        """Lässt das eingestellte Chat-Modell die Figur kürzen bzw. verbessern; das Ergebnis kommt ungespeichert ins Formular."""
        if self.optimizing:
            return
        persona = self._collect()
        if not persona.description:
            messagebox.showinfo("Optimieren", "Die Beschreibung ist leer.", parent=self)
            return
        config = self.app.config
        self.optimizing = True
        for button in (self.shorten_btn, self.improve_btn):
            button.configure(state=tk.DISABLED)
        self.length_label.configure(text="Das Modell schreibt die Figur um …", foreground="#666666")

        outcome: list[tuple[dict, str]] = []  # Tk darf nur der Hauptthread anfassen: er fragt das Ergebnis ab

        def work() -> None:
            try:
                client = ChatClient(config.base_url, config.api_key, config.ca_cert)
                text = "".join(e.text for e in client.stream_chat(config.model, optimize_messages(persona, mode), temperature=0.4,
                                                                  max_tokens=1200) if e.kind == "content")
                outcome.append((parse_optimized(text), ""))
            except Exception as exc:  # noqa: BLE001 - jeder Fehler muss die Knöpfe wieder freigeben
                outcome.append(({}, str(exc) if isinstance(exc, LLMError) else f"Fehler: {exc}"))

        def poll() -> None:
            if not self.winfo_exists():
                return
            if outcome:
                self._optimized(persona, *outcome[0])
            else:
                self.after(100, poll)

        threading.Thread(target=work, daemon=True).start()
        self.after(100, poll)

    def _optimized(self, before: Persona, result: dict, error: str) -> None:
        self.optimizing = False
        for button in (self.shorten_btn, self.improve_btn):
            button.configure(state=tk.NORMAL)
        if error or not result.get("description"):
            self._update_length()
            messagebox.showerror("Optimieren", error or "Das Modell hat keine brauchbare Beschreibung geliefert.", parent=self)
            return
        after = apply_optimized(before, result)
        self._set_texts(replace(after, rules=self._collect().rules))
        messagebox.showinfo("Optimieren", f"Vorher etwa {card_tokens(before)} Token, jetzt {card_tokens(after)}.\n"
                            "Noch nicht gespeichert: „Speichern“ übernimmt das Ergebnis, den Companion neu wählen verwirft es.", parent=self)

    def delete(self) -> None:
        if not self.current_id:
            return
        if not messagebox.askyesno("Companion löschen", f"'{self.name.get()}' endgültig löschen?", parent=self):
            return
        deleted = self.current_id
        delete_persona(deleted, self.app.personas_dir)
        self._refresh_list()
        self.app.on_personas_changed(deleted=deleted)
        remaining = list_personas(self.app.personas_dir)
        self._load(remaining[0]) if remaining else self.new()
