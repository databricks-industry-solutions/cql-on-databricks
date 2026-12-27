"""A library's Specification document, served by ``/api/explorer/libraries/{name}/{version}/specification``.

The prose a measure's FHIR resource states, overlaid on the document its ELM builds (`SPEC-MEASURE-METADATA`).
"""
from __future__ import annotations

import logging
from typing import Any

from cql_databricks.data_bindings import ContentResolver

from cql_databricks.compiler.folder_content import folder_measure
from cql_databricks.compiler.location import Location

from ..data_bindings import files_for
from .measure_metadata import authored_overlay

log = logging.getLogger("cql_databricks_explorer.specification.document")


def specification_document(library: str, version: str, *, content: ContentResolver,
                           location: str | None = None) -> dict[str, Any] | None:
    """A library's Specification: the prose its measure's FHIR resource states (`SPEC-MEASURE-METADATA`), read from
    the store or folder ``location`` names (RUN-ADDRESS-LOCATION) — in a folder, the package's ``Measure`` JSON.

    The resource is an enrichment of a document that stands without it, so a failed read is logged and
    the document is served without it — `KNOWLEDGE-FAIL-LOUD` governs reads whose result IS the answer,
    and this is not one.

    ``None`` when there is no Specification at all, which the route reports as a 404 — a real answer.
    """
    at = Location.parse(location) if location else None
    try:
        if at is not None and at.kind == "folder":
            found = folder_measure(files_for(location), at.path, library, version)
            resource = found[1] if found else None
        else:
            resource = content.corpus().measure_resource(library, version,
                                                         store=at.catalog_schema if at else None)
    except Exception as e:  # noqa: BLE001 — an enrichment must not take the document down
        log.warning("Measure metadata unavailable for %s@%s: %s", library, version, e)
        return None
    authored = authored_overlay(resource, library=library, version=version) if resource else None
    return authored.to_dict() if authored is not None else None
