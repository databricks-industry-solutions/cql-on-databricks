"""BIND-VIEWDEF: run CQL over tables made by SQL on FHIR v2 ViewDefinitions (`DEC-VIEWDEF-BINDING`).

The reader accepts an allowlisted part of the specification (`BIND-VIEWDEF-SUBSET`). The rebuild turns each
ViewDefinition's table back into its FHIR type on the data contract, holding only the paths it kept
(`BIND-VIEWDEF-REBUILD`), and labels every path with what the ViewDefinition did to it (`BIND-VIEWDEF-LOSS`). The
forward runner makes a ViewDefinition's table from FHIR (`BIND-VIEWDEF-FORWARD`). The check runs a measure only when
every data requirement is shown safe or declared (`BIND-VIEWDEF-CHECK`, `BIND-VIEWDEF-DECLARE`), and the coverage report
runs it over many measures without running them (`BIND-VIEWDEF-COVERAGE`).
"""
from __future__ import annotations

from .check import CheckReport, Refusal, ViewDefinitionRefused, check
from .coverage import CoverageReport, coverage
from .declarations import Declaration, DeclarationError, read_declarations
from .fhirpath import FhirPathUnsupported
from .forward import ForwardError, forward_sql
from .labels import Loss, PathLabels
from .omop import OmopMapping, OmopMappingError, load_omop, read_back, read_omop_mapping
from .reader import Column, Select, ViewDefinition, ViewDefinitionUnsupported, read_view_definition, \
    read_view_definitions
from .rebuild import Rebuild, RebuildError, rebuild
from .resolver import ViewDefinitionDataResolver, bind_view_definitions, publish_view_definitions, run_forward

__all__ = [
    "CheckReport", "Column", "CoverageReport", "Declaration", "DeclarationError", "FhirPathUnsupported",
    "ForwardError", "Loss", "OmopMapping", "OmopMappingError", "PathLabels", "Rebuild", "RebuildError", "Refusal", "Select", "ViewDefinition",
    "ViewDefinitionDataResolver", "ViewDefinitionRefused", "ViewDefinitionUnsupported", "bind_view_definitions",
    "check", "coverage", "forward_sql", "load_omop", "publish_view_definitions", "read_back", "read_declarations",
    "read_omop_mapping", "read_view_definition", "read_view_definitions", "rebuild", "run_forward",
]
