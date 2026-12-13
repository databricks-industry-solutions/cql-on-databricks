"""BIND-DISCOVER-MEASURE-FACTS — the card facts read off a FHIR Measure, and the definitions read off CQL."""
from __future__ import annotations

from cql_databricks.data_bindings.cql import count_definitions, strip_comments
from cql_databricks.data_bindings.measure_facts import MeasureFacts, measure_facts

SCORING = "http://terminology.hl7.org/CodeSystem/measure-scoring"
IMPROVEMENT = "http://terminology.hl7.org/CodeSystem/measure-improvement-notation"
BASIS = "http://hl7.org/fhir/us/cqfmeasures/StructureDefinition/cqfm-populationBasis"


def _group(basis: str | None = None, strata: int = 0) -> dict:
    g: dict = {"stratifier": [{"criteria": {"expression": f"S{i}"}} for i in range(strata)]}
    if basis:
        g["extension"] = [{"url": BASIS, "valueCode": basis}]
    return g


def test_reads_each_declared_fact():
    m = {"scoring": {"coding": [{"system": SCORING, "code": "ratio"}]},
         "improvementNotation": {"coding": [{"system": IMPROVEMENT, "code": "decrease"}]},
         "group": [_group("Encounter", 2)]}
    assert measure_facts(m) == MeasureFacts(scoring="ratio", improvement="decrease", subject="Patient",
                                            basis="Encounter", strata=2)


def test_a_measure_that_declares_nothing_has_no_facts():
    assert measure_facts({"resourceType": "Measure"}) == MeasureFacts(None, None, "Patient", None, 0)


def test_the_subject_is_patient_unless_the_measure_names_another():
    named = {"subjectCodeableConcept": {"coding": [{"system": "http://hl7.org/fhir/resource-types",
                                                    "code": "Practitioner"}]}}
    assert measure_facts(named).subject == "Practitioner"
    unreadable = {"subjectCodeableConcept": {"text": "clinicians"}}
    assert measure_facts(unreadable).subject is None


def test_a_code_from_another_system_is_not_the_declared_fact():
    m = {"scoring": {"coding": [{"system": "http://example.org/other", "code": "proportion"}]}}
    assert measure_facts(m).scoring is None


def test_groups_sum_their_strata_and_share_a_basis_only_when_they_agree():
    assert measure_facts({"group": [_group("boolean", 1), _group("boolean", 3)]}) == \
        MeasureFacts(None, None, "Patient", "boolean", 4)
    assert measure_facts({"group": [_group("boolean"), _group("Encounter")]}).basis is None
    assert measure_facts({"group": [_group("boolean"), _group()]}).basis is None


def test_counts_expression_and_function_definitions():
    cql = 'library L version \'1\'\ndefine "A": 1\n  define function F(x Integer): x\ndefine fluent function G(): 2'
    assert count_definitions(cql) == 3


def test_a_define_in_a_comment_is_not_counted():
    cql = 'define "A": 1\n// define "B": 2\n/* define "C": 3\ndefine "D": 4 */\ndefine "E": 5'
    assert count_definitions(cql) == 2


def test_a_double_slash_in_quoted_text_is_not_a_comment():
    cql = "valueset \"V\": 'http://example.org/vs//1'\ndefine \"A\": 1"
    assert strip_comments(cql) == cql
    assert count_definitions(cql) == 1


def test_a_block_comment_keeps_its_lines():
    assert strip_comments("a\n/* x\ny */\nb") == "a\n\n\nb"
