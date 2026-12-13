"""APP-UI-HOST — the UIs this deploy ships, read from ``uis.json``.

``uis.json`` sits in this package, so it reaches the deployed App with the package and a local run finds it in the same
place. The shell's web build reads the same file (`ui/web/vite.config.ts`), so the browser and the server list the same
UIs. It names UIs as data, so the host imports no UI by name in its code.
"""
from __future__ import annotations

import importlib
import json
import re
from dataclasses import dataclass
from pathlib import Path

from .contract import UI

UIS_FILE = Path(__file__).with_name("uis.json")

#: A UI id is its first path segment and its API prefix (`APP-UI-URLS`): lower-case letters, digits and hyphens.
_ID = re.compile(r"^[a-z][a-z0-9-]*$")

#: Path segments the host serves itself, which no UI may take.
RESERVED_IDS = frozenset({"api", "assets"})


@dataclass(frozen=True)
class Entry:
    """One UI as ``uis.json`` lists it."""

    id: str
    title: str
    web: str
    server: str | None


@dataclass(frozen=True)
class Listing:
    """The whole list: the UIs in menu order, the home UI and the first-run intro."""

    uis: tuple[Entry, ...]
    home: str
    intro: str | None


def read(path: Path = UIS_FILE) -> Listing:
    """The listing, checked. A bad id, a repeated id, or a ``home`` or ``intro`` that names no UI fails here."""
    raw = json.loads(path.read_text())
    entries = tuple(Entry(id=u["id"], title=u["title"], web=u["web"], server=u.get("server")) for u in raw["uis"])
    ids = [e.id for e in entries]
    bad = [i for i in ids if not _ID.match(i) or i in RESERVED_IDS]
    if bad:
        raise ValueError(f"{path}: invalid UI ids {bad}: lower-case letters, digits and hyphens, not {sorted(RESERVED_IDS)}")
    if len(set(ids)) != len(ids):
        raise ValueError(f"{path}: a UI id is listed twice: {ids}")
    home, intro = raw["home"], raw.get("intro")
    for key, value in (("home", home), ("intro", intro)):
        if value is not None and value not in ids:
            raise ValueError(f"{path}: {key} {value!r} is not a listed UI ({ids})")
    return Listing(uis=entries, home=home, intro=intro)


def servers(listing: Listing) -> tuple[UI, ...]:
    """Each listed UI's server, imported by its module name. A module with no ``UI``, or one whose id differs from its
    entry's, fails here, before the App serves anything."""
    out = []
    for entry in listing.uis:
        if entry.server is None:
            continue
        ui = getattr(importlib.import_module(entry.server), "UI", None)
        if not isinstance(ui, UI):
            raise TypeError(f"{entry.server} has no `UI` value (APP-UI-CONTRACT)")
        if ui.id != entry.id:
            raise ValueError(f"{entry.server} declares id {ui.id!r}, but uis.json lists it as {entry.id!r}")
        out.append(ui)
    return tuple(out)
