"""SPEC-MEASURE-METADATA — the Specification composition the specification route serves."""
from __future__ import annotations

from cql_databricks_explorer.specification.document import document


class _Corpus:
    def __init__(self, error: Exception | None = None):
        self.error = error

    def measure_resource(self, library, version, store=None):
        if self.error:
            raise self.error
        return None


class _Content:
    def __init__(self, corpus):
        self._corpus = corpus

    def corpus(self):
        return self._corpus


def test_a_failed_measure_read_is_logged_not_raised():
    """The Measure resource is an enrichment; a corpus failure must not take the document down."""
    content = _Content(_Corpus(error=RuntimeError("warehouse down")))
    assert document.specification_document("ExampleMeasure", "0.0.001", content=content) is None


def test_no_resource_is_no_specification():
    assert document.specification_document("ExampleMeasure", "0.0.001", content=_Content(_Corpus())) is None
