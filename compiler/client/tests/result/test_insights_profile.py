"""APP-DATA-PROFILE / APP-NO-UI-MOCK — one define's profile, derived where it can be.

The thing worth pinning here is not the arithmetic, it is the PROVENANCE. This payload is the first in
the product that is part real and part invented, and the whole argument for allowing that is that a
reader can tell which is which without being told. So: what is derived says so, what is fabricated says
so, and the two claims are made per block (and per stratum, where a block is mixed within itself).

Fixtures use mock synthetic measure data (ExampleMeasure): a boolean population relation whose
value column is named after the define, and a list-valued relation whose `__ordinal` carries no values.
"""
from __future__ import annotations

from unittest.mock import patch

from cql_databricks.result.insights.extractors import (
    DEFAULT_MODEL, KIND_SCALAR, elements_for,
)

import pytest

from cql_databricks.result.insights.evaluation import MetricsUnavailable
from cql_databricks.result.insights.model import PROVENANCE_MIXED, PROVENANCE_RUN
from cql_databricks.result.insights.profile import define_profile
from closure_fixture import CATALOG, DATA_SOURCE, SELECTION_ID, FixedClosure, library, pinned


def _warehouse(warehouse_id, sql):
    """The warehouse these tests stand in for: the derivations read through an injected ``execute``
    (DERIVATIONS-TO-LIBRARY), and each test patches this hook where it patched the service's executor."""
    raise AssertionError("a test must patch _warehouse")


#: BIND-CONTRACT: the environment's Patient view on the contract, as `DESCRIBE` reports it.
PATIENT_VIEW_COLUMNS = [("resource", "struct<id:string,gender:string>", None), ("patient_id", "string", None)]


def _execute(warehouse_id="wh-1"):
    return lambda sql: (PATIENT_VIEW_COLUMNS if sql.startswith("DESCRIBE ") else _warehouse(warehouse_id, sql))


def _default_rows(sql):
    if "IS NULL THEN" in sql:          # the null-rate probe
        return [["0", "67"]]
    if "GROUP BY 1 ORDER BY n DESC, v" in sql:   # top values
        return [["true", "67"], ["false", "1"]]
    return [["female", "65"], ["male", "2"]]     # a stratum cut


MEASURE_SCHEMA = "examplemeasure_1_0_0"
PERIOD = ("2026-01-01", "2026-12-31")
PATIENT_VIEW = "acme.data.patient"

#: The boolean population relation. Its value column is named after the DEFINE, which is why the
#: value column is found by elimination rather than by looking for `__val`.
BOOLEAN = {"__subject_id": "STRING", "Initial_Population": "BOOLEAN"}
#: A list-valued relation. `__ordinal` is present and carries no values (measured), so the element
#: grain is absent rather than zero.
LIST_VALUED = {"__subject_id": "STRING", "__ordinal": "STRING", "__val": "STRUCT"}


def _run(define="Initial Population", columns=BOOLEAN,
         counts=(67, None), patient_relation=PATIENT_VIEW, rows=None, *, present=True, **overrides):
    """Drive the builder with every warehouse read stubbed, capturing the SQL it issued.

    The define's relation is pinned with ``columns``; ``present=False`` gives the selection no relation for it.
    """
    issued: list[str] = []
    relation_name = define.lower().replace(" ", "_")
    relations = {define: pinned(MEASURE_SCHEMA, relation_name, columns)} if present else {}
    closure = FixedClosure({"ExampleMeasure": library("ExampleMeasure", "1.0.0", relations)})

    from cql_databricks.result.insights import profile as profile_module
    count_statement = profile_module.count_relations_sql

    def count_sql(cols, *, eval_id):
        assert eval_id == SELECTION_ID  # RUN-CLIENT-RESULT-SETS: the complete selection's identity, per count
        return count_statement(cols, eval_id=eval_id)

    def count(_rows, cols):
        return {r: counts for r in cols}

    def execute(_warehouse_id, sql):
        issued.append(sql)
        return rows(sql) if rows is not None else _default_rows(sql)

    kwargs = dict(
        library="ExampleMeasure", version="1.0.0",
        define=define, define_library="ExampleMeasure",
        data_source_id=DATA_SOURCE, period_start=PERIOD[0], period_end=PERIOD[1], eval_id=SELECTION_ID, draft="",
        closure=closure, patient_relation=patient_relation,
        results_catalog=CATALOG, execute=_execute(),
    )
    kwargs.update(overrides)
    with patch("cql_databricks.result.insights.profile.count_relations_sql", side_effect=count_sql), \
         patch("cql_databricks.result.insights.profile.counted_relations", side_effect=count), \
         patch(f"{__name__}._warehouse", side_effect=execute):
        return define_profile(**kwargs), issued


# ── what is derived ───────────────────────────────────────────────────────────────────────────────

def test_the_value_profile_is_read_not_invented():
    profile, _ = _run()
    assert profile.values.subjects == 67
    assert profile.values.null_rate == 0.0


def test_the_two_grains_come_from_the_same_counts_the_metric_set_uses():
    """APP-SPEC-MODEL — the pane and the document must not print different numbers for one define,
    so both read `count_relations` rather than each counting the relation their own way."""
    profile, _ = _run(counts=(17, 41))
    assert (profile.values.subjects, profile.values.elements) == (17, 41)


def test_top_values_group_by_the_value_column_found_by_elimination():
    """The value column of a boolean relation is named after the DEFINE, so a reader looking for
    `__val` finds nothing. `relation.value_column` eliminates the keys the emit owns instead."""
    profile, issued = _run()
    assert [(s.value, s.count) for s in profile.sample] == [("true", 67), ("false", 1)]
    assert any("`Initial_Population`" in sql and "GROUP BY 1" in sql for sql in issued)


def test_a_struct_valued_define_renders_its_values_as_json():
    """A scalar define returns a CQL Quantity and a list-valued one a resource, so there is no single
    field to project — picking one per FHIR type is the client-side knowledge APP-DECOUPLE keeps
    out of this layer."""
    _, issued = _run(define="Example Results",
                     columns=LIST_VALUED,
                     counts=(33, None))
    assert any("to_json(`__val`)" in sql for sql in issued)


def test_strata_are_cut_over_the_subjects_the_define_is_TRUE_of():
    """On a measured deck 96% of a boolean relation's rows are false, so cutting every subject the
    relation TOUCHES would describe the population the pipeline scanned, not the one it selected."""
    _, issued = _run()
    cut = next(sql for sql in issued if "GROUP BY 1 ORDER BY n DESC" in sql and "__resource" in sql)
    assert "CASE WHEN `Initial_Population` THEN __subject_id END" in cut


def test_the_patient_view_is_read_with_no_argument():
    """BIND-PUBLISHED-VIEW, EMIT-ROOT-INDEPENDENT — the same call the evaluated total makes: the data source is the
    population, so no argument names a measure."""
    _, issued = _run()
    assert any("FROM acme.data.patient) p" in sql for sql in issued)  # BIND-CONTRACT: read through patient_rows
    assert not any("library" in sql for sql in issued)


def test_age_is_measured_at_the_start_of_the_measurement_period():
    """What the label says, and what an eCQM means by an age criterion."""
    _, issued = _run()
    assert any("months_between('2026-01-01'" in sql for sql in issued)


def test_no_period_means_no_age_band_rather_than_an_age_measured_from_today():
    """A band measured from the wall clock would drift between two reads of the same evaluation."""
    profile, _ = _run(period_start=None)
    assert "age" not in {s.id for s in profile.strata}
    assert "sex" in {s.id for s in profile.strata}


def test_no_patient_binding_drops_the_cuts_and_keeps_the_rest():
    """Unlike the evaluated total — which is a BASE and must be stated or the whole set fails — a
    missing demographic cut is an absence the rest of the profile survives."""
    profile, _ = _run(patient_relation=None)
    assert profile.values.subjects == 67
    assert not [s for s in profile.strata if not s.sampled]


# ── what is NOT derived, and says so ──────────────────────────────────────────────────────────────

def test_a_failed_codes_read_is_stated_and_the_rest_of_the_profile_stands():
    """SPEC-TERMINOLOGY-EXTRACT — a warehouse failure on the coded values is not "no codes". The payload
    carries the reason where the codes would be, and the value profile still reads."""
    def rows(sql):
        if "resourceType AS resource_type" in sql:
            raise RuntimeError("SQL warehouse stopped")
        return _default_rows(sql)

    profile, _ = _run(define="Example Results", columns=LIST_VALUED, counts=(33, 80), rows=rows)
    assert profile.terminology == []
    assert profile.terminology_error == "SQL warehouse stopped"
    assert profile.values.subjects == 33
    wire = profile.to_dict()
    assert "terminology" not in wire and wire["terminologyError"] == "SQL warehouse stopped"


def test_a_boolean_value_column_named_val_reads_no_codes():
    """SPEC-TERMINOLOGY-EXTRACT — a boolean define whose value column is named `__val` holds no resource. The codes read
    asked the warehouse for `__val.resourceType` and failed with INVALID_EXTRACT_BASE_FIELD_TYPE, so the tab said
    "Couldn't read codes". It now runs no codes statement and reports no sections and no error."""
    seen = []

    def rows(sql):
        seen.append(sql)
        return _default_rows(sql)

    profile, _ = _run(define="Initial Population", columns={"__subject_id": "STRING", "__val": "BOOLEAN"},
                      counts=(33, None), rows=rows)
    assert not [s for s in seen if "resourceType" in s]
    assert profile.terminology == [] and profile.terminology_error is None


def test_cardinality_is_omitted_rather_than_sampled():
    """It sits inside `values`, a block this builder marks as REAL, and an invented histogram inside a
    real block is the one thing a per-block mark cannot express. `__ordinal` carries no values yet."""
    profile, _ = _run(counts=(33, None))
    assert profile.values.cardinality == []


def test_nothing_on_this_payload_is_fabricated_any_more():
    """`value_sets` is not fabricated: `SPEC-TERMINOLOGY-EXTRACT` reads real codes off the define's own
    results. `temporal` is rendered by nothing. The race / ethnicity / payer cuts are UNDERIVABLE rather than merely
    underived: US Core
    nests race and ethnicity under `extension[url=…].extension[url=ombCategory]` and the emitted
    extension struct is flat, so the accessor fails with `No such struct field 'extension'`
    (`DATA-INSIGHT-EXTRACTION`), and payer lives on Coverage, not Patient.

    A cut that is fabricated is MARKED; an absent cut is a finding, not a gap to fill."""
    profile, _ = _run(define="Example Results",
                      columns=LIST_VALUED, counts=(33, 80))
    assert profile.sampled == []
    assert profile.value_sets == []
    assert profile.temporal == []
    assert not [s for s in profile.strata if s.sampled]


def test_a_wholly_derived_payload_says_run_without_qualification():
    """`mixed` on a page with nothing to warn about is a warning that trains readers to ignore it — and
    it was doing exactly that: the banner was raised by `value_sets` and `temporal`, blocks no surface
    drew, over tabs whose every figure was real."""
    profile, _ = _run()
    assert profile.provenance == PROVENANCE_RUN
    assert profile.sampled == []


def test_the_derived_cuts_are_the_only_cuts():
    """Every cut comes from the Patient extractor (`DATA-INSIGHT-EXTRACTION`) plus the composed age
    band. Nothing rides along, so the set is exactly the catalog — which is also what makes adding a
    demographic an entry in `extractors.py` rather than an edit to the query builder."""
    profile, _ = _run()
    curated = {e.id for e in elements_for(DEFAULT_MODEL, "Patient", kind=KIND_SCALAR)}
    assert {s.id for s in profile.strata} == curated | {"age"}


# ── absence ───────────────────────────────────────────────────────────────────────────────────────

def test_an_evaluation_that_was_never_run_raises_rather_than_profiling_nothing():
    with pytest.raises(MetricsUnavailable, match="has not been run"):
        _run(data_source_id="never-run")


def test_a_define_with_no_relation_here_raises_rather_than_returning_an_empty_profile():
    """CORE-NO-SILENT-MISLOWER — "never materialized here" and "materialized and found nothing" are
    opposite claims, and an empty profile would render as the second."""
    with pytest.raises(MetricsUnavailable, match="no result relation"):
        _run(define="Never Reached", present=False)


def test_a_profiles_independent_reads_run_together_then_its_cuts():
    """RUN-CLIENT-SESSION-REUSE — on a warehouse session the profile's reads run side by side in two rounds: the
    counts, null rate, top values and the Patient view's columns, which need nothing else, then every cut, which
    needs the view's columns. The profile is the one it is when each statement runs alone."""
    rounds: list[list[str]] = []

    class Together:
        def __call__(self, sql):
            return PATIENT_VIEW_COLUMNS if sql.startswith("DESCRIBE ") else _default_rows(sql)

        def together(self, statements):
            rounds.append(list(statements))
            return [self(sql) for sql in statements]

    together, _ = _run(execute=Together())
    alone, _ = _run()
    from cql_databricks.result.insights.profile import subject_cuts

    first, cuts = rounds
    assert len(first) == 4 and len(cuts) == len(subject_cuts(PERIOD[0]))
    assert " AS d, " in first[0] and "IS NULL THEN" in first[1] and "ORDER BY n DESC, v" in first[2]
    assert first[3] == f"DESCRIBE {PATIENT_VIEW}"
    assert all("FROM (SELECT CAST(patient_id AS STRING) AS __subject_id" in sql for sql in cuts)
    assert together.to_dict() | {"generated": None} == alone.to_dict() | {"generated": None}
