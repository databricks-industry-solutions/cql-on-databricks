"""RUN-CLIENT-RESULT-SETS, PIPE-RESULT-DERIVATIONS — synthetic pinned counts and shared insights."""
from __future__ import annotations

import re
from dataclasses import replace
from types import SimpleNamespace

import pytest

from cql_databricks.result import durable
from cql_databricks.result._durable import ResultsUnavailable
from cql_databricks.result.insights.evaluation import locate
from cql_databricks.result.insights.flow import GateRequest, cohort_flow
from cql_databricks.result.insights.metrics import Cohort, measure_metrics
from cql_databricks.result.insights.profile import define_profile
from cql_databricks.result.results import PinnedRelation, count_relations, relation_columns, result_relation
from cql_databricks.result.selection_reading import (SelectedOutput, SelectionClosure, open_selection,
                                                        selection_address, selection_counts)
from cql_databricks.resolvers.interfaces import Resolvers
from cql_databricks.result.store import OFFICIAL, SchemaResultResolver
from test_catalog_runtime import DESTINATION, DRAFT, CatalogRunner, layered, store_over
from test_durable_plan import plan


def readers(selected):
    """CLIENT-RESOLVERS — the reader's resolvers; only the result resolver is read when the query is given."""
    return Resolvers(data=None, terminology=None, results=selected.settings["results"])


@pytest.fixture
def selected():
    """RUN-CLIENT-CATALOG-CHECKPOINTS — real runtime/selection with synthetic catalog SQL."""
    from test_catalog_runtime import CatalogRunner
    runner = CatalogRunner()
    runner.columns = [("__subject_id", "string"), ("__val", "boolean")]
    compiled = plan()
    query = SimpleNamespace(compile_pipeline=lambda **kwargs: compiled, request={"environment": "synthetic-all"})
    settings = dict(run=runner, results=store_over(DRAFT, runner, [DESTINATION]), session_id="session")
    results = durable.materialize(query, "Base", "Output", **settings)
    return SimpleNamespace(results=results, backend=results._backend, compiled=compiled, runner=runner,
                           query=query, settings=settings)


class Reader:
    """SPEC-METRIC — no result discovery or evaluation-row filtering is allowed by this transport."""

    def __init__(self, results):
        self.results = results
        self.statements = []

    def __call__(self, statement):
        self.statements.append(statement)
        assert "information_schema" not in statement
        assert "cql_completed_results" not in statement
        assert "COUNT(*)" not in statement
        if statement.startswith("DESCRIBE synthetic.data.patient"):
            return [("resource", "struct<id:string>", None)]  # BIND-CONTRACT: the Patient view's columns
        if "'__entered' AS c" in statement:
            return [(0, "__entered", 2, None), (0, "__reached", 0, None), (0, "__passed", 0, None),
                    (0, "__multiple", 0, None), (0, "c0", 2, 2)]
        if " AS subjects," in statement:
            rows = []
            for outcome in self.results.outcomes:
                artifact = outcome.result.artifact
                label = f"{self.results.selection.selection_id}:{'.'.join(artifact.table)}"
                if f"'{label}' AS d" in statement:
                    rows.append((label, 0 if outcome.definition == "output" else 2, None, 0))
            return rows
        if "IS NULL THEN" in statement:
            return [(0, 2)]
        if "GROUP BY 1 ORDER BY n DESC, v" in statement:
            return [("true", 2)]
        if "COUNT(DISTINCT __subject_id) AS subjects FROM" in statement:
            return [(2,)]
        return []


def options(selected):
    """PIPE-RESULT-DERIVATIONS — selection identity, not a legacy independently reconstructed eval ID."""
    return dict(library="Synthetic", version="1", data_source_id="synthetic-all", period_start=None,
                period_end=None, eval_id=selected.results.selection.selection_id, draft="",
                closure=SelectionClosure(selected.results, root="Synthetic"),
                results_catalog=DESTINATION[0])


def test_counts_read_one_complete_selection_and_successful_empty_is_zero(selected):
    """RUN-CLIENT-RESULT-SETS — current per-definition completions cannot change these output counts."""
    reader = Reader(selected.results)
    assert selection_counts(selected.results, execute=reader) == {"Base": (2, None), "Output": (0, None)}
    assert len(reader.statements) == 1
    assert "VERSION AS OF" not in reader.statements[0]
    assert "CASE WHEN `__val` THEN __subject_id END" in reader.statements[0]
    selected.runner.fail_write = selected.results.results["Output"].result.artifact.table[2]
    with pytest.raises(RuntimeError, match="compute failure"):
        durable.materialize(selected.query, "Base", "Output", mode="recompute", **selected.settings)
    with pytest.raises(ResultsUnavailable):
        durable.open_result_set(selected.query, "Base", "Output", **selected.settings)


def test_compiler_names_are_used_exactly_without_legacy_normalization(selected):
    """RUN-CLIENT-RESULT-SETS — definition names come from the selected compiler metadata."""
    closure = SelectionClosure(selected.results, root="Synthetic")
    libraries = closure.closure("synthetic-all", selected.results.selection.selection_id, root="Synthetic", draft="")
    assert isinstance(locate(libraries, "Synthetic", "Output"), PinnedRelation)
    assert locate(libraries, "Synthetic", "output") is None
    assert locate(libraries, "Other", "Output") is None


def test_selection_handles_do_not_obey_legacy_sdp_draft_naming(selected):
    """RUN-CLIENT-RESULT-SETS — a selected library carries metadata, not a legacy table address."""
    closure = SelectionClosure(selected.results, root="Synthetic", draft="durable.opaque-selection")
    libraries = closure.closure("synthetic-all", selected.results.selection.selection_id,
                                root="Synthetic", draft="durable.opaque-selection")
    assert libraries["Synthetic"].scope.draft == "durable.opaque-selection"
    assert isinstance(locate(libraries, "Synthetic", "Output"), PinnedRelation)


def test_a_cut_below_a_define_is_in_the_selection_but_not_in_the_closure():
    """RUN-CLIENT-RESULT-SETS, EMIT-SQL-CUT-RECIPE — a cut has a library and no define, and only the plan reads it, so
    the closure holds the defines alone."""
    from test_catalog_runtime import CatalogRunner
    from test_durable_plan import identity

    from cql_databricks.compiler.providers import CUT, DatasetRecipe

    runner = CatalogRunner()
    runner.columns = [("__subject_id", "string"), ("__val", "boolean")]
    compiled = plan()
    cut = DatasetRecipe(name="output_let_1", target="output_let_1", reads=["base"], statements=[],
                        query="SELECT __val FROM base", library="Synthetic", library_version="1", define="",
                        kind=CUT, durable=identity("c" * 64))
    output = replace(compiled.datasets[1], reads=["output_let_1"],
                     query="WITH local AS (SELECT __val FROM output_let_1) SELECT __val + 3 FROM local")
    compiled = replace(compiled, datasets=[compiled.datasets[0], cut, output])
    query = SimpleNamespace(compile_pipeline=lambda **kwargs: compiled, request={"environment": "synthetic-all"})
    results = durable.materialize(query, "Base", "Output", run=runner, results=store_over(DRAFT, runner, [DESTINATION]),
                                  session_id="session")
    assert "output_let_1" in {d.key for d in results.selection.definitions}
    libraries = SelectionClosure(results, root="Synthetic").closure(
        "synthetic-all", results.selection.selection_id, root="Synthetic", draft="")
    assert set(libraries["Synthetic"].relations) == {"Base", "Output"}


@pytest.mark.parametrize("changes", [{"data_source_id": "other"}, {"eval_id": "other"},
                                     {"root": "Other"}, {"draft": "other"}])
def test_closure_rejects_a_different_request(selected, changes):
    # The data source comes from the calculation request, not from the result's identity.
    """RUN-CLIENT-RESULT-SETS — do not relabel a previous selection as a different request."""
    closure = SelectionClosure(selected.results, root="Synthetic")
    settings = dict(data_source_id="synthetic-all", eval_id=selected.results.selection.selection_id,
                    root="Synthetic", draft="")
    with pytest.raises(ValueError, match="does not match"):
        closure.closure(**(settings | changes))


def test_actual_count_failure_propagates_without_a_physical_probe(selected):
    """RUN-CLIENT-OPTIMISTIC — derivation SQL owns access failures; readers do not preflight tables."""
    statements = []
    def denied(sql):
        statements.append(sql)
        raise PermissionError("synthetic denied read")
    with pytest.raises(PermissionError, match="synthetic denied read"):
        selection_counts(selected.results, execute=denied)
    assert len(statements) == 1
    assert "DESCRIBE" not in statements[0] and "information_schema" not in statements[0]


def test_metrics_profile_and_flow_share_the_pinned_relation_path(selected):
    """PIPE-RESULT-DERIVATIONS — count, profile and flow SQL all retain exact selection versions."""
    reader = Reader(selected.results)
    metrics = measure_metrics(**options(selected), defines=[("Synthetic", "Output", "Boolean")],
                              cohorts={("Synthetic", "Output"): Cohort()},
                              patient_relation="synthetic.data.patient", execute=reader)
    assert metrics.defines[0].subjects == 0
    profile = define_profile(**options(selected), define="Output", define_library="Synthetic",
                             patient_relation=None, execute=reader)
    assert profile.values.subjects == 0
    cohort_flow(**options(selected), gates=[GateRequest(stage="Output", stage_library="Synthetic", base="Base",
                                                        base_library="Synthetic", polarity="all",
                                                        criteria=[("Synthetic", "Output")])],
                patient_relation=None, execute=reader)
    result_queries = [statement for statement in reader.statements if re.search(r"_[0-9a-f]{16}_[0-9a-f]{8}`", statement)]
    assert len(result_queries) >= 5
    assert all("VERSION AS OF" not in statement for statement in result_queries)


def test_pins_reject_mixed_selections_and_missing_counts(selected):
    """RUN-CLIENT-RESULT-SETS — a caller cannot silently mix selections or turn absent counts into zero."""
    artifact = selected.results.outcomes[0].result.artifact
    ref = PinnedRelation(artifact, selected.results.selection.selection_id, selected.backend.usable)
    other = replace(ref, selection_id="another-selection")
    reader = Reader(selected.results)
    with pytest.raises(ValueError, match="mix complete selections"):
        relation_columns(DESTINATION[0], [ref, other])
    with pytest.raises(ValueError, match="selection's identity"):
        result_relation(ref, "another-selection")
    with pytest.raises(ResultsUnavailable, match="every selected output"):
        count_relations(lambda sql: [], {ref: {"__val": "boolean"}}, eval_id=ref.selection_id)
    assert not reader.statements


def test_portable_locator_opens_only_its_complete_selection_as_the_reader(selected):
    """RUN-CLIENT-PUBLISHED, RUN-CLIENT-RESULT-IDENTITY — a locator names a destination, never a publisher."""
    address = selection_address(selected.results)
    assert "publisher" not in address and "population" not in address
    selected.runner.calls.clear()
    reopened = open_selection(address, query=selected.query, run=selected.runner, resolvers=readers(selected))
    assert reopened.selection.selection_id == selected.results.selection.selection_id
    output = SelectedOutput(reopened, "Output")
    assert "VERSION AS OF" not in output.relation()
    assert output.columns == [("__subject_id", "string"), ("__val", "boolean")]
    assert output.origin["define"] == "Output"
    assert all(not sql.startswith(("CREATE", "MERGE", "INSERT", "UPDATE"))
               and "cql_completed_results" not in sql for sql, _ in selected.runner.calls)


def test_reopen_accepts_and_ignores_runtime_keys_in_older_addresses(selected, monkeypatch):
    """RUN-CLIENT-REQUEST-REOPEN — an address written before the runtime functions were removed still reopens; its
    runtime catalog and schema are dropped, because the SQL needs neither."""
    from cql_databricks.result import selection_reading
    prepared = []

    def prepare(**kwargs):
        prepared.append(kwargs)
        return selected.query
    monkeypatch.setattr(selection_reading, "prepare_calculation", prepare)
    address = selection_address(selected.results)
    address["calculation"] = {"environment": "synthetic", "library": "Synthetic", "version": "1", "cql": "synthetic",
                              "period": None, "runtime_catalog": "older_catalog", "runtime_schema": "older_schema"}
    reopened = open_selection(address, content=object(), compiler=object(), run=selected.runner,
                              resolvers=readers(selected))
    assert reopened.selection.selection_id == selected.results.selection.selection_id
    assert prepared and "runtime_catalog" not in prepared[0] and "runtime_schema" not in prepared[0]
    assert prepared[0]["library"] == "Synthetic"


def test_locator_refuses_replaced_selection_and_corrupt_artifact(selected):
    """RUN-CLIENT-RESULT-SETS — no independent-latest discovery or partial closure reads."""
    address = selection_address(selected.results)
    durable.materialize(selected.query, "Base", "Output", mode="recompute", **selected.settings)
    with pytest.raises(ResultsUnavailable, match="replaced"):
        open_selection(address, query=selected.query, run=selected.runner, resolvers=readers(selected))
    latest = durable.open_result_set(selected.query, "Base", "Output", **selected.settings)
    del selected.runner.tables[latest.outcomes[0].result.artifact.table[2]]
    with pytest.raises(ResultsUnavailable):
        open_selection(selection_address(latest), query=selected.query, run=selected.runner,
                       resolvers=readers(selected))


def test_an_address_opens_only_through_a_resolver_addressed_by_its_destination(selected):
    """RUN-CLIENT-RESULT-SETS — the address names where its results were written; another resolver's destination is
    refused before any SQL."""
    address = selection_address(selected.results)
    assert "purpose" not in address
    official = Resolvers(data=None, terminology=None, results=SchemaResultResolver(DESTINATION, selected.runner,
                                                                                   reuse=OFFICIAL))
    with pytest.raises(ValueError, match="this result resolver's are in synthetic_catalog.results"):
        open_selection(address, query=selected.query, run=selected.runner, resolvers=official)
    reader = Resolvers(data=None, terminology=None, results=layered(SchemaResultResolver(DRAFT, selected.runner),
                                                                    selected.runner, [DESTINATION]))
    reopened = open_selection(address, query=selected.query, run=selected.runner, resolvers=reader)
    assert reopened.selection.selection_id == selected.results.selection.selection_id


@pytest.mark.parametrize("address", [None, {}, {"destination": ["synthetic", "results"]},
                                    {"destination": ["synthetic"], "session_id": "session",
                                     "selection_id": "selection"}])
def test_invalid_locators_fail_before_sql(address):
    """RUN-CLIENT-RESULT-SETS — explicit complete addresses are mandatory."""
    with pytest.raises(ValueError, match="address"):
        open_selection(address, run=lambda *args: pytest.fail("invalid locator issued SQL"), resolvers=None)


def test_locator_does_not_turn_permission_failure_into_a_miss(selected):
    """SEC-OBO — preserve the caller's denied read; no alternate credential or discovery path."""
    def denied(*args, **kwargs):
        raise PermissionError("synthetic denied read")
    with pytest.raises(PermissionError, match="synthetic denied read"):
        open_selection(selection_address(selected.results), query=selected.query, run=denied,
                       resolvers=Resolvers(data=None, terminology=None,
                                           results=layered(SchemaResultResolver(DRAFT, denied), denied, [DESTINATION])))
