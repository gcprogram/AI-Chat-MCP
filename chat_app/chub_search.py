"""Fenster „Chub durchsuchen“ und Dialog „Zugangsdaten“ für den Companion-Editor.

Die Suche läuft ohne Anmeldung; der Inhaltsfilter ist standardmäßig an (keine NSFW-Figuren). Ein Treffer wird über den Editor importiert
(import_card_from), also wie „Von Adresse…“: Werkzeuge aus, Kürzen bei sehr langen Figuren angeboten.
"""
from __future__ import annotations

import threading
import tkinter as tk
from tkinter import messagebox, ttk

from . import credentials
from .card_sources import CHUB_SORTS, ChubHit, chub_search, make_fetch
from .character_card import CardError


def chub_fetch():
    """Abruf mit dem gespeicherten Chub-Schlüssel (falls vorhanden); der Schlüssel geht nur an api.chub.ai."""
    return make_fetch(credentials.get(credentials.CHUB_API_KEY))


class ChubSearchWindow(tk.Toplevel):
    def __init__(self, editor):
        super().__init__(editor)
        self.editor = editor
        self.title("Chub durchsuchen")
        self.geometry("760x480")
        self.hits: list[ChubHit] = []
        self.page = 1
        self.count = 0
        self.busy = False

        bar = ttk.Frame(self)
        bar.pack(fill=tk.X, padx=10, pady=(10, 4))
        self.query = ttk.Entry(bar, width=32)
        self.query.pack(side=tk.LEFT)
        self.query.bind("<Return>", lambda _e: self.search(1))
        self.sort = ttk.Combobox(bar, state="readonly", width=10, values=list(CHUB_SORTS.values()))
        self.sort.set(CHUB_SORTS["download_count"])
        self.sort.pack(side=tk.LEFT, padx=6)
        self.filter = tk.BooleanVar(value=True)  # Inhaltsfilter standardmäßig an
        ttk.Checkbutton(bar, text="Inhaltsfilter (keine NSFW-Figuren)", variable=self.filter).pack(side=tk.LEFT, padx=6)
        self.search_btn = ttk.Button(bar, text="Suchen", command=lambda: self.search(1))
        self.search_btn.pack(side=tk.LEFT)

        columns = ("name", "tagline", "stars", "chats", "tokens")
        self.tree = ttk.Treeview(self, columns=columns, show="headings", selectmode="browse")
        for column, title, width in zip(columns, ("Name", "Kurzbeschreibung", "Sterne", "Chats", "Token"), (150, 380, 60, 70, 60)):
            self.tree.heading(column, text=title)
            self.tree.column(column, width=width, stretch=column == "tagline", anchor="w" if column in ("name", "tagline") else "e")
        self.tree.pack(fill=tk.BOTH, expand=True, padx=10)
        self.tree.bind("<Double-1>", lambda _e: self.import_selected())

        bottom = ttk.Frame(self)
        bottom.pack(fill=tk.X, padx=10, pady=8)
        self.prev_btn = ttk.Button(bottom, text="◀ Zurück", command=lambda: self.search(self.page - 1), state=tk.DISABLED)
        self.prev_btn.pack(side=tk.LEFT)
        self.next_btn = ttk.Button(bottom, text="Weiter ▶", command=lambda: self.search(self.page + 1), state=tk.DISABLED)
        self.next_btn.pack(side=tk.LEFT, padx=6)
        self.status = ttk.Label(bottom, foreground="#666666")
        self.status.pack(side=tk.LEFT, padx=10)
        self.import_btn = ttk.Button(bottom, text="Importieren", command=self.import_selected)
        self.import_btn.pack(side=tk.RIGHT)
        self.query.focus_set()

    def _sort_key(self) -> str:
        return next((k for k, v in CHUB_SORTS.items() if v == self.sort.get()), "download_count")

    def search(self, page: int, fetch=None, on_done=None) -> None:
        """Sucht im Hintergrund; on_done() für Tests."""
        if self.busy or page < 1:
            return
        self.busy = True
        self.search_btn.configure(state=tk.DISABLED)
        self.status.configure(text="Suche …")
        query, allow_nsfw, sort = self.query.get(), not self.filter.get(), self._sort_key()
        fetch = fetch or chub_fetch()
        outcome: list = []

        def work() -> None:
            try:
                outcome.append(chub_search(query, page, allow_nsfw, sort, fetch))
            except Exception as exc:  # noqa: BLE001 - jeder Fehler muss im Fenster ankommen
                outcome.append(exc)

        def poll() -> None:
            if not self.winfo_exists():
                return
            if not outcome:
                self.after(100, poll)
                return
            self.busy = False
            self.search_btn.configure(state=tk.NORMAL)
            result = outcome[0]
            if isinstance(result, Exception):
                self.status.configure(text="")
                messagebox.showerror("Chub durchsuchen", str(result) if isinstance(result, CardError) else f"Fehler: {result}", parent=self)
            else:
                self._show(result[0], result[1], page)
            if on_done is not None:
                on_done()

        threading.Thread(target=work, daemon=True).start()
        self.after(100, poll)

    def _show(self, hits: list[ChubHit], count: int, page: int) -> None:
        self.hits, self.count, self.page = hits, count, page
        self.tree.delete(*self.tree.get_children())
        for i, hit in enumerate(hits):
            self.tree.insert("", tk.END, iid=str(i), values=(hit.name, hit.tagline, hit.stars, hit.chats, hit.tokens))
        self.prev_btn.configure(state=tk.NORMAL if page > 1 else tk.DISABLED)
        self.next_btn.configure(state=tk.NORMAL if page * 24 < count else tk.DISABLED)
        hidden = "" if not self.filter.get() else " (Inhaltsfilter an)"
        self.status.configure(text=f"Seite {page}, {count} Treffer{hidden}" if hits else f"Keine Treffer{hidden}")

    def import_selected(self) -> None:
        selected = self.tree.selection()
        if not selected:
            messagebox.showinfo("Chub durchsuchen", "Bitte einen Treffer wählen.", parent=self)
            return
        self.editor.import_card_from(self.hits[int(selected[0])].url)


class CredentialsDialog(tk.Toplevel):
    """Zugangsdaten der Portale (zurzeit: Chub-API-Schlüssel). Verschlüsselt gespeichert, nie angezeigt."""

    def __init__(self, master):
        super().__init__(master)
        self.title("Zugangsdaten")
        self.resizable(False, False)
        frame = ttk.Frame(self, padding=12)
        frame.pack(fill=tk.BOTH)
        stored = bool(credentials.get(credentials.CHUB_API_KEY))
        ttk.Label(frame, text="Chub-API-Schlüssel (chub.ai → Konto → API-Schlüssel):").grid(row=0, column=0, columnspan=2, sticky="w")
        self.chub = ttk.Entry(frame, width=48, show="•")
        self.chub.grid(row=1, column=0, columnspan=2, sticky="we", pady=4)
        state = "gespeichert" if stored else "nicht gesetzt"
        note = (f"Zurzeit: {state}. Leer lassen und „Speichern“ behält ihn; „Entfernen“ löscht ihn. "
                "Er wird verschlüsselt (Windows-Konto) abgelegt und nur an api.chub.ai geschickt.")
        if not credentials.available():
            note = "Auf diesem System gibt es keine verschlüsselte Ablage: Zugangsdaten können nicht gespeichert werden."
        ttk.Label(frame, text=note, wraplength=380, foreground="#666666").grid(row=2, column=0, columnspan=2, sticky="w", pady=(0, 8))
        buttons = ttk.Frame(frame)
        buttons.grid(row=3, column=0, columnspan=2, sticky="e")
        ttk.Button(buttons, text="Entfernen", command=self.remove).pack(side=tk.LEFT, padx=4)
        ttk.Button(buttons, text="Speichern", command=self.save).pack(side=tk.LEFT)
        self.chub.focus_set()

    def save(self) -> bool:
        value = self.chub.get().strip()
        try:
            if value:
                credentials.put(credentials.CHUB_API_KEY, value)
        except credentials.CredentialError as exc:
            messagebox.showerror("Zugangsdaten", str(exc), parent=self)
            return False
        self.destroy()
        return True

    def remove(self) -> None:
        try:
            credentials.put(credentials.CHUB_API_KEY, "")
        except credentials.CredentialError as exc:
            messagebox.showerror("Zugangsdaten", str(exc), parent=self)
            return
        self.destroy()
