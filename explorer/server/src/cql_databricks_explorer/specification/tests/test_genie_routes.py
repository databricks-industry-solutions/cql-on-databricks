"""APP-GENIE-PANEL, DEPLOY-WITHOUT-ADMIN — the Genie panel's routes: ask, the View's allowlist, and off."""
from __future__ import annotations

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from cql_databricks_explorer.specification.genie_one import GenieOneError
from cql_databricks_explorer.specification.routes import genie

VIEW_ASK = {"name": "view_ask", "inputSchema": {"type": "object"}}


class _Genie:
    def __init__(self, error: GenieOneError | None = None):
        self.calls = []
        self.error = error

    def request(self, client, method, params=None):
        self.calls.append((method, params))
        if self.error:
            raise self.error
        if method == "tools/list":
            return {"tools": [{"name": "genie_ask"}, VIEW_ASK]}
        if method == "tools/call":
            return {"content": [], "structuredContent": {"conversation_id": "c1", "status": "in_progress"}}
        if method == "resources/read":
            return {"contents": [{"uri": genie.VIEW_RESOURCE, "text": "<html></html>"}]}
        raise AssertionError(method)


def _client(monkeypatch, *, enabled=True, fake=None):
    monkeypatch.setenv("CQL_GENIE_PANEL", "true" if enabled else "false")
    monkeypatch.setattr(genie, "user_client", lambda: object())
    app = FastAPI()
    fake = fake or _Genie()
    app.include_router(genie.router(genie=fake))
    return TestClient(app), fake


def test_off_says_so_and_refuses(monkeypatch):
    client, fake = _client(monkeypatch, enabled=False)
    assert client.get("/api/explorer/genie").json() == {"enabled": False, "reason": genie.NOT_SET_UP}
    assert client.post("/api/explorer/genie/ask", json={"question": "q"}).status_code == 409
    assert client.post("/api/explorer/genie/call", json={"method": "tools/call",
                                                 "params": {"name": "view_poll_response"}}).status_code == 409
    assert fake.calls == []


def test_on_reports_enabled(monkeypatch):
    client, _ = _client(monkeypatch)
    assert client.get("/api/explorer/genie").json() == {"enabled": True, "reason": None}


def test_ask_returns_what_the_host_needs_to_render_the_view(monkeypatch):
    client, fake = _client(monkeypatch)
    body = client.post("/api/explorer/genie/ask", json={"question": "How many?", "conversationId": "c0"}).json()
    assert body["tool"] == VIEW_ASK
    assert body["arguments"] == {"question": "How many?", "conversation_id": "c0"}
    assert body["result"]["structuredContent"]["conversation_id"] == "c1"
    assert body["resource"]["uri"] == genie.VIEW_RESOURCE
    assert ("tools/call", {"name": "view_ask", "arguments": {"question": "How many?", "conversation_id": "c0"}}) \
        in fake.calls


def test_an_empty_question_is_refused(monkeypatch):
    client, fake = _client(monkeypatch)
    assert client.post("/api/explorer/genie/ask", json={"question": "  "}).status_code == 400
    assert fake.calls == []


@pytest.mark.parametrize("method,params", [
    ("tools/call", {"name": "view_poll_response", "arguments": {}}),
    ("tools/call", {"name": "view_fetch_query_results", "arguments": {}}),
    ("tools/call", {"name": "view_respond_approval", "arguments": {}}),
    ("resources/read", {"uri": "ui://genie/mcp-app.html"}),
])
def test_the_views_own_requests_are_forwarded(monkeypatch, method, params):
    class _Echo(_Genie):
        def request(self, client, method, params=None):
            self.calls.append((method, params))
            return {"ok": True}
    client, fake = _client(monkeypatch, fake=_Echo())
    assert client.post("/api/explorer/genie/call", json={"method": method, "params": params}).json() == {"ok": True}
    assert fake.calls == [(method, params)]


@pytest.mark.parametrize("method,params", [
    ("tools/call", {"name": "genie_ask", "arguments": {"question": "q"}}),
    ("tools/call", {"name": "view_ask", "arguments": {"question": "q"}}),
    ("resources/read", {"uri": "ui://other/app.html"}),
    ("tools/list", {}),
])
def test_anything_else_the_view_asks_for_is_refused(monkeypatch, method, params):
    client, fake = _client(monkeypatch)
    assert client.post("/api/explorer/genie/call", json={"method": method, "params": params}).status_code == 403
    assert fake.calls == []


def test_genies_refusal_reaches_the_panel_with_its_status(monkeypatch):
    client, _ = _client(monkeypatch, fake=_Genie(error=GenieOneError("missing ai-gateway", status=403)))
    response = client.post("/api/explorer/genie/ask", json={"question": "q"})
    assert response.status_code == 403
    assert "ai-gateway" in response.json()["error"]


def test_an_unclear_switch_fails_loud(monkeypatch):
    monkeypatch.setenv("CQL_GENIE_PANEL", "yes")
    from cql_databricks_common import config
    with pytest.raises(RuntimeError, match="CQL_GENIE_PANEL"):
        config.genie_panel()
