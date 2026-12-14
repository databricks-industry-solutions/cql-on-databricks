"""APP-UI-HOST, APP-UI-CONTRACT, APP-UI-URLS, APP-UI-SCOPES — the UI App mounts the UIs `uis.json` lists, each under
its own prefix, and declares every scope they call with."""
from __future__ import annotations

import json
from pathlib import Path

import pytest
import yaml
from fastapi import APIRouter

from cql_databricks_ui import registry
from cql_databricks_ui.app import HOST_SCOPES, app_scopes, create_app
from cql_databricks_ui.contract import UI, Mount

REPO = Path(__file__).resolve().parents[5]


def _ui(id_: str, *paths: str, scopes=frozenset()) -> UI:
    def mount(host):
        router = APIRouter()
        for p in paths:
            router.add_api_route(p, lambda: {"ok": True}, methods=["GET"], name=p.replace("/", "_"))
        return Mount(routers=(router,))
    return UI(id=id_, scopes=frozenset(scopes), mount=mount)


def test_the_shipped_list_names_the_explorer_and_the_welcome_tour():
    listing = registry.read()
    assert [u.id for u in listing.uis] == ["welcome", "explorer"]
    assert listing.home == "explorer" and listing.intro == "welcome"
    # A web-only UI has no server, and the Specification Explorer's server is the module that exposes its `UI`.
    assert [u.id for u in registry.servers(listing)] == ["explorer"]


def test_a_ui_route_outside_its_prefix_is_refused():
    """Two UIs can never answer one path: every route of UI `a` sits under /api/a/."""
    with pytest.raises(ValueError, match="outside /api/a/"):
        create_app([_ui("a", "/api/a/ok", "/api/b/theirs")])


def test_each_ui_is_mounted_under_its_own_prefix():
    app = create_app([_ui("a", "/api/a/ok"), _ui("b", "/api/b/ok")])
    from fastapi.testclient import TestClient
    client = TestClient(app)
    assert client.get("/api/a/ok").json() == {"ok": True}
    assert client.get("/api/b/ok").json() == {"ok": True}


@pytest.mark.parametrize("listing, error", [
    ({"home": "a", "uis": [{"id": "A", "title": "A", "web": "a"}]}, "invalid UI ids"),
    ({"home": "api", "uis": [{"id": "api", "title": "A", "web": "a"}]}, "invalid UI ids"),
    ({"home": "a", "uis": [{"id": "a", "title": "A", "web": "a"}, {"id": "a", "title": "B", "web": "b"}]}, "twice"),
    ({"home": "b", "uis": [{"id": "a", "title": "A", "web": "a"}]}, "home 'b'"),
    ({"home": "a", "intro": "c", "uis": [{"id": "a", "title": "A", "web": "a"}]}, "intro 'c'"),
])
def test_a_bad_list_fails_before_anything_is_served(tmp_path, listing, error):
    path = tmp_path / "uis.json"
    path.write_text(json.dumps(listing))
    with pytest.raises(ValueError, match=error):
        registry.read(path)


def test_a_server_module_must_expose_a_ui_with_its_listed_id(tmp_path):
    listing = registry.Listing(uis=(registry.Entry("other", "Other", "x", "cql_databricks_explorer.ui"),),
                               home="other", intro=None)
    with pytest.raises(ValueError, match="declares id 'explorer'"):
        registry.servers(listing)


def test_the_app_declares_every_scope_its_uis_call_with():
    """APP-UI-SCOPES — scopes belong to the App, so the bundle's list is the host's and every UI's, no more, no less."""
    bundle = yaml.safe_load((REPO / "databricks.yml").read_text())
    declared = set(bundle["resources"]["apps"]["cql_databricks_ui"]["user_api_scopes"])
    assert declared == set(app_scopes(registry.servers(registry.read())))
    assert HOST_SCOPES <= declared
