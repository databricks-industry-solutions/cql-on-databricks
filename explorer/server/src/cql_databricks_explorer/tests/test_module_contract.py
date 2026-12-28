"""APP-EXPLORER-HOST, APP-MODULE-CONTRACT, APP-MODULE-URLS, APP-EXPLORER-SCOPES — the Explorer App mounts the modules `app.py` lists, each
under its own prefix, and declares every scope they call with."""
from __future__ import annotations

from pathlib import Path

import pytest
import yaml
from fastapi import APIRouter
from fastapi.testclient import TestClient

from cql_databricks_explorer.app import HOST_SCOPES, MODULES, app_scopes, create_app
from cql_databricks_explorer.contract import Module, Mount

REPO = Path(__file__).resolve().parents[5]


def _module(id_: str, *paths: str, scopes=frozenset()) -> Module:
    def mount(host):
        router = APIRouter()
        for p in paths:
            router.add_api_route(p, lambda: {"ok": True}, methods=["GET"], name=p.replace("/", "_"))
        return Mount(routers=(router,))
    return Module(id=id_, scopes=frozenset(scopes), mount=mount)


def test_the_app_mounts_the_specification_under_explorer():
    """The Specification's URLs stay at /explorer and /api/explorer, which links and the agent build."""
    assert [m.id for m in MODULES] == ["explorer"]


def test_a_module_route_outside_its_prefix_is_refused():
    """Two modules can never answer one path: every route of module `a` sits under /api/a/."""
    with pytest.raises(ValueError, match="outside /api/a/"):
        create_app([_module("a", "/api/a/ok", "/api/b/theirs")])


def test_each_module_is_mounted_under_its_own_prefix():
    client = TestClient(create_app([_module("a", "/api/a/ok"), _module("b", "/api/b/ok")]))
    assert client.get("/api/a/ok").json() == {"ok": True}
    assert client.get("/api/b/ok").json() == {"ok": True}


@pytest.mark.parametrize("ids, error", [
    (["A"], "invalid module ids"),
    (["api"], "invalid module ids"),
    (["assets"], "invalid module ids"),
    (["a", "a"], "twice"),
])
def test_a_bad_module_id_fails_before_anything_is_served(ids, error):
    with pytest.raises(ValueError, match=error):
        create_app([_module(i) for i in ids])


def test_the_app_declares_every_scope_its_modules_call_with():
    """APP-EXPLORER-SCOPES — scopes belong to the App, so the bundle's list is the App's own and every module's, no more, no
    less."""
    bundle = yaml.safe_load((REPO / "databricks.yml").read_text())
    declared = set(bundle["resources"]["apps"]["cql_databricks_explorer"]["user_api_scopes"])
    assert declared == set(app_scopes(MODULES))
    assert HOST_SCOPES <= declared
