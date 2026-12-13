"""RUN-CLIENT-RESULT-SETS, SEC-OBO — real MCP wiring, synthetic caller and selection transports."""
from __future__ import annotations

import asyncio
from types import SimpleNamespace

import pytest

from cql_databricks.resolvers.environment_rows import environment_rows
from cql_databricks.agent.server import wiring
from agent.service.tests.durable_fixture import RESULT_SET, reference


#: CLIENT-ENVIRONMENT — the catalog tags the caller can see: a default environment and one other.
TAGS = environment_rows("synthetic", "synthetic", default=True) + environment_rows("other", "other_cat")


class Runner:
    """The signed-in user's held session: ``__call__`` answers the environment query, ``rows`` the tool reads."""

    def __init__(self, rows=None):
        self.statements = []
        self._rows = rows

    def __call__(self, sql, params=None):
        assert "catalog_tags" in sql, sql
        return TAGS

    def rows(self, sql):
        self.statements.append(sql)
        return self._rows(sql)


def test_result_tools_open_explicit_selection_and_query_as_the_same_reader(monkeypatch):
    """RUN-CLIENT-PUBLISHED — no service-principal result reads, latest discovery or source logs.

    RUN-CLIENT-SESSION-REUSE — every tool reads on the signed-in user's one held session.
    RUN-CLIENT-REQUEST-REOPEN — a selection reopens with the content of the environment its calculation names."""
    opened = []
    selected = reference()
    results = SimpleNamespace(results={"Synthetic.Output": selected})
    monkeypatch.setattr(wiring.config, "warehouse_id", lambda: "synthetic-warehouse")
    address = {**RESULT_SET, "calculation": {"environment": "synthetic"}}

    def rows(sql):
        assert "VERSION AS OF" not in sql
        assert "change_log" not in sql and "cql_completed_results" not in sql
        return [[0]] if "COUNT(*)" in sql else []
    runner = Runner(rows)

    def held(warehouse):
        assert warehouse == "synthetic-warehouse"
        return runner

    def open_selected(given, *, run, resolvers, content, compiler, files):
        assert run is runner and given == address
        # RUN-CLIENT-REQUEST-REOPEN — read-only, addressed by the schema the selection was written to.
        assert resolvers.environment == "synthetic" and resolvers.results.destination == ("synthetic", "results")
        assert not hasattr(resolvers.results, "writes")
        # CLIENT-ENVIRONMENT — the environment's own content, by its standard schemas; no catalog scopes.
        assert content.catalog == "synthetic"
        assert compiler is not None
        # RUN-ADDRESS-LOCATION — a reopen can replay a folder request; the client is built only if it does.
        assert isinstance(files, wiring.WorkspaceLibraryFiles)
        opened.append(given)
        return results
    monkeypatch.setattr(wiring, "user_session", held)
    monkeypatch.setattr(wiring, "open_selection", open_selected)
    monkeypatch.setattr(wiring, "SelectedOutput", lambda value, name:
                        selected if value is results and name == "Synthetic.Output" else pytest.fail("output"))
    server = wiring.assistant_server()
    listed = asyncio.run(server.call_tool("list_tables", {"result_set": address}))
    assert "Synthetic.Output" in listed.content[0].text
    output = asyncio.run(server.call_tool("get_output", {"result_set": address, "define": "Synthetic.Output"}))
    assert '"rows":0' in output.content[0].text.replace(" ", "")
    completion = asyncio.run(server.call_tool("get_freshness", {
        "result_set": address, "define": "Synthetic.Output"}))
    assert "not_tracked" in completion.content[0].text
    assert len(opened) == 3 and len(runner.statements) == 2


def test_a_selection_that_names_no_environment_is_refused(monkeypatch):
    """CLIENT-ENVIRONMENT — a reopen never guesses the environment."""
    monkeypatch.setattr(wiring.config, "warehouse_id", lambda: "synthetic-warehouse")
    monkeypatch.setattr(wiring, "user_session", lambda warehouse: Runner())
    monkeypatch.setattr(wiring, "open_selection", lambda *args, **kwargs: pytest.fail("opened without environment"))
    from fastmcp.exceptions import ToolError
    with pytest.raises(ToolError, match="names no environment"):
        asyncio.run(wiring.assistant_server().call_tool("list_tables", {"result_set": RESULT_SET}))


def test_the_tools_run_in_the_default_environment(monkeypatch):
    """AGENT-DEFAULT-ENVIRONMENT — no argument and no caller picks the environment: every client gets the default."""
    monkeypatch.setattr(wiring.config, "runtime_catalog", lambda: "synthetic")
    research = wiring.research(lambda: Runner())
    assert research.saved().resolvers.environment == "synthetic"


def test_missing_reader_fails_without_opening_any_selection(monkeypatch):
    """SEC-OBO — authentication failure never chooses service credentials."""
    def denied():
        raise PermissionError("synthetic caller missing")
    monkeypatch.setattr(wiring, "user_session", lambda warehouse: denied())
    monkeypatch.setattr(wiring.config, "warehouse_id", lambda: "synthetic-warehouse")
    monkeypatch.setattr(wiring, "open_selection", lambda *args, **kwargs: pytest.fail("opened without caller"))
    from fastmcp.exceptions import ToolError
    with pytest.raises(ToolError, match="synthetic caller missing"):
        asyncio.run(wiring.assistant_server().call_tool("list_tables", {"result_set": RESULT_SET}))


def test_drafts_are_written_through_the_workspace_api_as_the_reader(monkeypatch):
    """AGENT-SAVE-DRAFT-LIBRARY, SEC-OBO — the writer uses the signed-in user's client: each folder made once, each
    file uploaded with overwrite."""
    from types import SimpleNamespace

    calls = []
    workspace = SimpleNamespace(mkdirs=lambda path: calls.append(("mkdirs", path)),
                                upload=lambda path, body, **kw: calls.append(("upload", path, body.read(),
                                                                              kw["overwrite"])))
    monkeypatch.setattr(wiring, "user_client", lambda: SimpleNamespace(workspace=workspace))
    writer = wiring.user_writer()
    writer.write_text("/Workspace/Users/a/d/libraries/X.cql", "library X version '1'\n")
    writer.write_text("/Workspace/Users/a/d/libraries/Y.cql", "y")
    assert calls == [("mkdirs", "/Workspace/Users/a/d/libraries"),
                     ("upload", "/Workspace/Users/a/d/libraries/X.cql", b"library X version '1'\n", True),
                     ("upload", "/Workspace/Users/a/d/libraries/Y.cql", b"y", True)]
