"""APP-GENIE-PANEL, SEC-OBO — the Genie One MCP client: one MCP Apps session per user, as that user."""
from __future__ import annotations

import json
from types import SimpleNamespace

import pytest

from cql_databricks_explorer.specification import genie_one


class _Response:
    def __init__(self, status=200, body=None, *, sse=False, session=None):
        self.status_code = status
        self.headers = {"content-type": "text/event-stream" if sse else "application/json"}
        if session:
            self.headers["mcp-session-id"] = session
        payload = json.dumps(body) if body is not None else ""
        self.text = f"event: message\ndata: {payload}\n\n" if sse else payload

    def json(self):
        return json.loads(self.text)


class _Genie:
    """A fake Genie One MCP server: records each request and answers from a script."""

    def __init__(self, *, extensions=True):
        self.posts = []
        self.extensions = extensions
        self.ended = set()
        self.sessions = 0

    def post(self, url, *, headers, json, timeout):
        self.posts.append({"url": url, "headers": headers, "body": json})
        method = json["method"]
        if method == "initialize":
            self.sessions += 1
            caps = {"extensions": {genie_one.UI_EXTENSION: {}}} if self.extensions else {}
            return _Response(body={"jsonrpc": "2.0", "id": 0, "result": {"capabilities": caps}},
                             session=f"s{self.sessions}")
        if method == "notifications/initialized":
            return _Response(status=202)
        if headers.get("Mcp-Session-Id") in self.ended:
            return _Response(status=404, body={"error": "session not found"})
        if method == "tools/call" and json["params"]["name"] == "boom":
            return _Response(body={"jsonrpc": "2.0", "id": 1, "error": {"code": -32602, "message": "Unknown tool: boom"}})
        return _Response(body={"jsonrpc": "2.0", "id": 1, "result": {"echo": method}}, sse=True)


def _client(token="user-token"):
    return SimpleNamespace(config=SimpleNamespace(
        host="https://example.cloud.databricks.com",
        authenticate=lambda: {"Authorization": f"Bearer {token}"}))


@pytest.fixture
def genie(monkeypatch):
    fake = _Genie()
    monkeypatch.setattr(genie_one.requests, "post", fake.post)
    monkeypatch.setattr(genie_one, "service_principal_client",
                        lambda: SimpleNamespace(get_workspace_id=lambda: 1234))
    monkeypatch.setattr(genie_one, "forwarded_identity", lambda: ("user-token", "a@example.org"))
    return fake


def test_the_session_declares_mcp_apps_so_the_view_is_offered(genie):
    genie_one.GenieOneClient().request(_client(), "tools/list")
    init = genie.posts[0]
    assert init["body"]["method"] == "initialize"
    assert init["body"]["params"]["capabilities"] == {
        "extensions": {"io.modelcontextprotocol/ui": {"mimeTypes": ["text/html;profile=mcp-app"]}}}
    assert init["url"] == ("https://example.cloud.databricks.com/ai-gateway/mcp-services/"
                           "system.ai.genie_one_mcp?o=1234")


def test_every_request_carries_the_signed_in_users_credentials_and_the_session(genie):
    result = genie_one.GenieOneClient().request(_client("their-token"), "tools/list")
    assert result == {"echo": "tools/list"}
    call = genie.posts[-1]
    assert call["headers"]["Authorization"] == "Bearer their-token"
    assert call["headers"]["Mcp-Session-Id"] == "s1"


def test_one_session_per_user_is_reused(genie):
    client = genie_one.GenieOneClient()
    client.request(_client(), "tools/list")
    client.request(_client(), "tools/list")
    assert genie.sessions == 1


def test_a_session_the_server_ended_is_started_again_once(genie):
    client = genie_one.GenieOneClient()
    client.request(_client(), "tools/list")
    genie.ended.add("s1")
    assert client.request(_client(), "tools/list") == {"echo": "tools/list"}
    assert genie.sessions == 2


def test_a_server_without_the_view_fails_loud(monkeypatch):
    fake = _Genie(extensions=False)
    monkeypatch.setattr(genie_one.requests, "post", fake.post)
    monkeypatch.setattr(genie_one, "service_principal_client", lambda: SimpleNamespace(get_workspace_id=lambda: 1))
    monkeypatch.setattr(genie_one, "forwarded_identity", lambda: None)
    with pytest.raises(genie_one.GenieOneError, match="io.modelcontextprotocol/ui"):
        genie_one.GenieOneClient().request(_client(), "tools/list")


def test_a_json_rpc_error_carries_genies_message(genie):
    with pytest.raises(genie_one.GenieOneError, match="Unknown tool: boom"):
        genie_one.GenieOneClient().request(_client(), "tools/call", {"name": "boom"})


def test_a_refusal_keeps_its_status_and_reason(monkeypatch):
    def refuse(url, *, headers, json, timeout):
        return _Response(status=403, body={"message": "does not have required scopes: ai-gateway"})
    monkeypatch.setattr(genie_one.requests, "post", refuse)
    monkeypatch.setattr(genie_one, "service_principal_client", lambda: SimpleNamespace(get_workspace_id=lambda: 1))
    monkeypatch.setattr(genie_one, "forwarded_identity", lambda: None)
    with pytest.raises(genie_one.GenieOneError, match="ai-gateway") as raised:
        genie_one.GenieOneClient().request(_client(), "tools/list")
    assert raised.value.status == 403
