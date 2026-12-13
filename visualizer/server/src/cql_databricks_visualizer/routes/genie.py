"""APP-GENIE-PANEL — the Genie panel's routes: ask Genie One, and forward the View's own requests.

`POST /api/genie/ask` starts a Genie turn with `view_ask` and returns what the SPA needs to host the View: the
`view_ask` tool definition (the View rejects a host context without it), the tool result and the View's HTML
resource. `POST /api/genie/call` forwards what the View asks its host for, and nothing else: its own three tools
and its own resource. The View is Databricks' code running on this App's origin (`docs/decisions/genie-panel.md`),
so the allowlist keeps it to the requests it is documented to make.

`GET /api/genie` says whether the deployment set the panel up (`DEPLOY-WITHOUT-ADMIN`). Off, the ask and call
routes refuse with that reason, and the SPA says it where the panel would be.
"""
from __future__ import annotations

import logging
from typing import Any

from fastapi import APIRouter
from fastapi.responses import JSONResponse
from pydantic import BaseModel
from pydantic import Field

from cql_databricks_common import config
from cql_databricks_common.workspace import user_client

from ..genie_one import GenieOneClient, GenieOneError

log = logging.getLogger("cql_databricks_visualizer")

VIEW_RESOURCE = "ui://genie/mcp-app.html"
VIEW_TOOLS = frozenset({"view_poll_response", "view_fetch_query_results", "view_respond_approval"})
NOT_SET_UP = ("Genie is not set up on this deployment. The deploy sets it up when the bundle variable "
              "genie_panel is true (DEPLOY-WITHOUT-ADMIN).")


class GenieAskRequest(BaseModel):
    """One question to Genie One. ``conversation_id`` continues an earlier turn's conversation."""

    model_config = {"populate_by_name": True}
    question: str = ""
    conversation_id: str | None = Field(default=None, alias="conversationId")


class GenieCallRequest(BaseModel):
    """One JSON-RPC request from the View, as the bridge received it."""

    method: str
    params: dict[str, Any] = Field(default_factory=dict)


def _allowed(method: str, params: dict[str, Any]) -> bool:
    if method == "tools/call":
        return params.get("name") in VIEW_TOOLS
    if method == "resources/read":
        return params.get("uri") == VIEW_RESOURCE
    return False


def router(*, genie: GenieOneClient | None = None) -> APIRouter:
    router = APIRouter()
    genie = genie or GenieOneClient()

    def _error(e: GenieOneError) -> JSONResponse:
        log.warning("APP-GENIE-PANEL: %s", e)
        return JSONResponse(status_code=e.status, content={"error": str(e)})

    @router.get("/api/visualizer/genie")
    def genie_status() -> dict[str, Any]:
        enabled = config.genie_panel()
        return {"enabled": enabled, "reason": None if enabled else NOT_SET_UP}

    @router.post("/api/visualizer/genie/ask")
    def genie_ask(req: GenieAskRequest) -> Any:
        if not config.genie_panel():
            return JSONResponse(status_code=409, content={"error": NOT_SET_UP})
        if not req.question.strip():
            return JSONResponse(status_code=400, content={"error": "question is required"})
        arguments: dict[str, Any] = {"question": req.question}
        if req.conversation_id:
            arguments["conversation_id"] = req.conversation_id
        client = user_client()
        try:
            tools = genie.request(client, "tools/list").get("tools") or []
            tool = next((t for t in tools if t.get("name") == "view_ask"), None)
            if tool is None:
                raise GenieOneError("Genie One offered no view_ask tool in an MCP Apps session")
            result = genie.request(client, "tools/call", {"name": "view_ask", "arguments": arguments})
            contents = genie.request(client, "resources/read", {"uri": VIEW_RESOURCE}).get("contents") or []
        except GenieOneError as e:
            return _error(e)
        if not contents:
            return JSONResponse(status_code=502, content={"error": f"Genie One returned no {VIEW_RESOURCE}"})
        return {"tool": tool, "arguments": arguments, "result": result, "resource": contents[0]}

    @router.post("/api/visualizer/genie/call")
    def genie_call(req: GenieCallRequest) -> Any:
        if not config.genie_panel():
            return JSONResponse(status_code=409, content={"error": NOT_SET_UP})
        if not _allowed(req.method, req.params):
            return JSONResponse(status_code=403, content={
                "error": f"the Genie panel forwards only the View's own tools and resource, not {req.method} "
                         f"{req.params.get('name') or req.params.get('uri') or ''}".rstrip()})
        try:
            return genie.request(user_client(), req.method, req.params)
        except GenieOneError as e:
            return _error(e)

    return router
