"""DATA-ENVIRONMENT-LAYOUT, DATA-CONTRACT — a FHIR bulk-data population, reshaped to the data contract.

A caller hands over one raw NDJSON text frame per FHIR type that has data (a ``value`` column, one resource per row),
and :func:`contract_frames` reshapes each to the data contract ``(resource, patient_id)`` through the client's
reshape (``BIND-RESHAPE``), with the ``resource`` struct taken from this package's ``resource-schemas.json``, the same
static model the compiler's ``/resource-schema`` serves (``SVC-RESOURCE-SCHEMA``). Every bound type gets a frame,
EMPTY when the population has no rows of that type, so a retrieve of any bound type reads a relation that exists and
returns no rows rather than failing. The frames are the pre-shredded FHIR that ``data_model.load`` stores as the
data model's tables and checks the data schema's views against (`DEPLOY-DATA-MODEL`).
"""
from __future__ import annotations

import json
import os

#: The bound type set: every population has a relation for each.
RESOURCE_TYPES = ["Patient", "Condition", "Encounter", "Observation", "Procedure",
                  "Coverage", "Medication", "MedicationRequest",
                  "MedicationAdministration", "DeviceRequest", "ServiceRequest", "Immunization",
                  "AdverseEvent", "Communication", "Task", "Claim"]


def load_resource_schemas() -> dict[str, dict]:
    """This package's own ``resource-schemas.json`` (``CONTENT-IMPORTER-FHIR-SCHEMAS``): ``{Type: {modeled,
    patientContext, ddl}}``, the static FHIR model the compiler's ``/resource-schema`` endpoint serves."""
    with open(os.path.join(os.path.dirname(__file__), "resource-schemas.json")) as f:
        return json.load(f)


def resource_ddl(fhir_type: str) -> str:
    """The stock ``resource`` struct type for ``fhir_type``, from ``resource-schemas.json``."""
    entry = load_resource_schemas().get(fhir_type)
    if not entry or not entry.get("modeled") or not entry.get("ddl"):
        raise ValueError(f"{fhir_type} is not a modeled FHIR type in resource-schemas.json")
    ddl = entry["ddl"]
    return ddl if ddl.strip().upper().startswith("STRUCT<") else f"STRUCT<{ddl}>"


def contract_frames(spark, raw_by_type: dict) -> dict:
    """``raw_by_type`` (FHIR type -> raw NDJSON text frame with a ``value`` column) reshaped to the data contract:
    FHIR type -> a ``(patient_id, resource)`` frame, for every bound type, empty when the type is absent."""
    from cql_databricks.compiler.reshape import json_frame, schema_from_ddl

    unknown = sorted(set(raw_by_type) - set(RESOURCE_TYPES))
    if unknown:
        raise ValueError(f"no table for FHIR types {unknown}; bound types are {RESOURCE_TYPES}")
    if "Patient" not in raw_by_type:
        raise ValueError("a population needs Patient rows")
    frames = {}
    for fhir_type in RESOURCE_TYPES:
        raw = raw_by_type.get(fhir_type)
        if raw is None:
            raw = spark.createDataFrame([], "value STRING")
        schema = schema_from_ddl(fhir_type, resource_ddl(fhir_type), patient_context=fhir_type != "Patient")
        frames[fhir_type] = json_frame(spark, raw, schema, column="value")
    return frames
