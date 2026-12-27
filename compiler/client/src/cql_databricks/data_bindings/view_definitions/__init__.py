"""BIND-VIEWDEF: run CQL over tables made by SQL on FHIR v2 ViewDefinitions (`DEC-VIEWDEF-BINDING`).

The reader accepts an allowlisted part of the specification (`BIND-VIEWDEF-SUBSET`). The rebuild turns each
ViewDefinition's table back into its FHIR type on the data contract, holding only the paths it kept
(`BIND-VIEWDEF-REBUILD`), and labels every path with what the ViewDefinition did to it (`BIND-VIEWDEF-LOSS`). The
forward runner makes a ViewDefinition's table from FHIR (`BIND-VIEWDEF-FORWARD`). The check runs a measure only when
every data requirement is shown safe or declared (`BIND-VIEWDEF-CHECK`, `BIND-VIEWDEF-DECLARE`), and the coverage report
runs it over many measures without running them (`BIND-VIEWDEF-COVERAGE`).

A canonical model keeps each resource beside the columns ViewDefinitions derive from it, so it needs no rebuild: its
FHIR view is the data contract as it is (`DATA-CANONICAL-MODEL`, `DATA-CANONICAL-PROMOTE`,
`DATA-CANONICAL-PROJECTION`, `DEC-CANONICAL-SUPERSET`).
"""
from __future__ import annotations

from .canonical import (CanonicalColumn, CanonicalModel, CanonicalModelError, CanonicalTable, build_canonical,
                        fhir_view_sql, projection_sql, publish_fhir_views, publish_views, read_canonical_model,
                        table_sql)
from .check import CheckReport, Refusal, ViewDefinitionRefused, check
from .coverage import CoverageReport, coverage
from .declarations import Declaration, DeclarationError, read_declarations
from .fhirpath import FhirPathUnsupported
from .forward import ForwardError, forward_sql
from .labels import Loss, PathLabels
from .reader import Column, Select, ViewDefinition, ViewDefinitionUnsupported, read_view_definition, \
    read_view_definitions
from .rebuild import Rebuild, RebuildError, rebuild
from .resolver import ViewDefinitionDataResolver, bind_view_definitions, publish_view_definitions, run_forward

__all__ = [
    "CanonicalColumn", "CanonicalModel", "CanonicalModelError", "CanonicalTable", "CheckReport", "Column",
    "CoverageReport", "Declaration", "DeclarationError", "FhirPathUnsupported", "ForwardError", "Loss", "PathLabels",
    "Rebuild", "RebuildError", "Refusal", "Select", "ViewDefinition", "ViewDefinitionDataResolver",
    "ViewDefinitionRefused", "ViewDefinitionUnsupported", "bind_view_definitions", "build_canonical", "check",
    "coverage", "fhir_view_sql", "forward_sql", "projection_sql", "publish_fhir_views", "publish_view_definitions",
    "publish_views", "read_canonical_model", "read_declarations", "read_view_definition", "read_view_definitions",
    "rebuild", "run_forward", "table_sql",
]
