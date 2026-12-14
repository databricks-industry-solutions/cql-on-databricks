"""APP-GENIE-PANEL — the Specification Explorer's client of the Genie One MCP server, as the signed-in user (`SEC-OBO`).

The Genie panel hosts Genie One's own View. The View exists only for an MCP Apps client: the server offers
`view_ask` and the View's own tools (`view_poll_response`, `view_fetch_query_results`, `view_respond_approval`)
only inside a session whose `initialize` declared the `io.modelcontextprotocol/ui` extension. A call outside such
a session gets `Unknown tool`. So this client holds one session per user and per process, and starts a new one
when the server ends it (MCP Streamable HTTP, "Session Management": a 404 on a request that carries a session ID
means the session is gone, and the client starts a new one).

THE BROWSER NEVER HOLDS A TOKEN. The SPA's bridge forwards the View's requests to `/api/genie/call`, and this
client makes them with the signed-in user's credentials from `user_client()`. The user authorization scope it
needs is `ai-gateway` (`databricks.yml`).

Plain JSON-RPC over `requests`, which the Specification Explorer already depends on. The server answers either JSON or one
server-sent event per request; both are read.
"""
from __future__ import annotations

import json
import logging
import threading
from dataclasses import dataclass
from typing import Any

import requests

from cql_databricks_common.workspace import forwarded_identity, service_principal_client

log = logging.getLogger("cql_databricks_explorer.genie_one")

#: The Genie One MCP Service in Unity Catalog. Callers need EXECUTE on it.
SERVICE = "system.ai.genie_one_mcp"
#: The MCP Apps extension a client declares to be offered the View (ext-apps, 2026-01-26).
UI_EXTENSION = "io.modelcontextprotocol/ui"
VIEW_MIME_TYPE = "text/html;profile=mcp-app"
CAPABILITIES = {"extensions": {UI_EXTENSION: {"mimeTypes": [VIEW_MIME_TYPE]}}}
PROTOCOL_VERSION = "2025-06-18"
#: A Genie turn is started by `view_ask` and polled by the View, so no single request waits on a whole answer.
TIMEOUT_SECONDS = 120


class GenieOneError(RuntimeError):
    """Genie One refused a request or answered with an error. The message is what it said."""

    def __init__(self, message: str, *, status: int = 502):
        super().__init__(message)
        self.status = status


@dataclass(frozen=True)
class _Session:
    id: str
    url: str


def _parse(response: requests.Response) -> dict[str, Any]:
    """The JSON-RPC message in ``response``: its JSON body, or the last event of a server-sent stream."""
    if "text/event-stream" in response.headers.get("content-type", ""):
        events = [json.loads(line[5:].strip()) for line in response.text.splitlines() if line.startswith("data:")]
        if not events:
            raise GenieOneError("Genie One returned an empty event stream")
        return events[-1]
    return response.json()


class GenieOneClient:
    """One MCP Apps session per user, kept for this process.

    Keyed by the signed-in user's email and the workspace host. Locally there is one user (`SEC-LOCAL-IDENTITY`),
    so the key is the host alone.
    """

    def __init__(self) -> None:
        self._sessions: dict[str, _Session] = {}
        self._workspace_ids: dict[str, int] = {}
        self._lock = threading.Lock()

    def request(self, client, method: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
        """Send one JSON-RPC request to Genie One as ``client``'s user and return its ``result``.

        ``client`` is `user_client()`. Raises `GenieOneError` with Genie One's own message on any error.
        """
        key = self._key(client)
        session = self._session(client, key)
        response = self._post(client, session, method, params)
        if response.status_code == 404:
            # The server ended the session (Streamable HTTP "Session Management"): start a new one, once.
            with self._lock:
                self._sessions.pop(key, None)
            session = self._session(client, key)
            response = self._post(client, session, method, params)
        return self._result(response, method)

    def _key(self, client) -> str:
        identity = forwarded_identity()
        return f"{client.config.host}|{identity[1] if identity else ''}"

    def _url(self, client) -> str:
        host = client.config.host.rstrip("/")
        with self._lock:
            workspace_id = self._workspace_ids.get(host)
        if workspace_id is None:
            # The App's own identity reads the workspace ID: it is not the user's data, and the user's token may
            # carry no scope for the call that returns it.
            workspace_id = service_principal_client().get_workspace_id()
            with self._lock:
                self._workspace_ids[host] = workspace_id
        return f"{host}/ai-gateway/mcp-services/{SERVICE}?o={workspace_id}"

    def _session(self, client, key: str) -> _Session:
        with self._lock:
            session = self._sessions.get(key)
        if session:
            return session
        url = self._url(client)
        response = self._send(client, url, None, {
            "jsonrpc": "2.0", "id": 0, "method": "initialize",
            "params": {"protocolVersion": PROTOCOL_VERSION, "capabilities": CAPABILITIES,
                       "clientInfo": {"name": "cql-databricks-explorer", "version": "0.1.0"}}})
        result = self._result(response, "initialize")
        session_id = response.headers.get("mcp-session-id")
        if not session_id:
            raise GenieOneError("Genie One started no MCP session, so it cannot offer the View")
        if UI_EXTENSION not in ((result.get("capabilities") or {}).get("extensions") or {}):
            raise GenieOneError(f"Genie One does not offer the {UI_EXTENSION} extension, so it has no View to host")
        session = _Session(id=session_id, url=url)
        self._send(client, url, session_id, {"jsonrpc": "2.0", "method": "notifications/initialized"})
        with self._lock:
            self._sessions[key] = session
        return session

    def _post(self, client, session: _Session, method: str, params: dict[str, Any] | None) -> requests.Response:
        body: dict[str, Any] = {"jsonrpc": "2.0", "id": 1, "method": method}
        if params is not None:
            body["params"] = params
        return self._send(client, session.url, session.id, body)

    @staticmethod
    def _send(client, url: str, session_id: str | None, body: dict[str, Any]) -> requests.Response:
        headers = dict(client.config.authenticate())
        headers["Accept"] = "application/json, text/event-stream"
        headers["Content-Type"] = "application/json"
        if session_id:
            headers["Mcp-Session-Id"] = session_id
        try:
            return requests.post(url, headers=headers, json=body, timeout=TIMEOUT_SECONDS)
        except requests.RequestException as e:
            raise GenieOneError(f"Genie One could not be reached: {e}") from e

    @staticmethod
    def _result(response: requests.Response, method: str) -> dict[str, Any]:
        if response.status_code >= 400:
            # 401/403 carry Genie One's reason, such as a missing `ai-gateway` scope or EXECUTE on the service.
            raise GenieOneError(f"Genie One refused {method} ({response.status_code}): {response.text[:1000]}",
                                status=response.status_code if response.status_code in (401, 403) else 502)
        message = _parse(response)
        if "error" in message:
            error = message["error"]
            raise GenieOneError(f"Genie One {method} failed: {error.get('message', error)}")
        return message.get("result") or {}
