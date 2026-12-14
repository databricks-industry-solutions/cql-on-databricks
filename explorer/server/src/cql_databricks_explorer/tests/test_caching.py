"""PERF-CACHE-REVISION, APP-UI-CONTRACT — which of the Specification Explorer's GETs a browser may cache (`caching.py`).

The UI App's stamp asks each UI (`Mount.cacheable`); this is the Specification Explorer's answer.
"""
from __future__ import annotations

import pytest

from cql_databricks_explorer.caching import cacheable


@pytest.mark.parametrize("path", [
    "/api/explorer/libraries/discover",
    "/api/explorer/libraries/ExampleMeasure/1.0.0/source",
    "/api/explorer/libraries/ExampleMeasure/1.0.0/specification",
    "/api/explorer/libraries/ExampleMeasure/1.0.0/data-requirements",
    "/api/explorer/libraries/ExampleMeasure/1.0.0/defines/Initial Population/profile",
    "/api/explorer/modeled-types",
    "/api/explorer/results",
])
def test_the_reading_surface_is_cacheable(path):
    assert cacheable(path)


@pytest.mark.parametrize("path", [
    "/api/health",                       # the host's liveness probe
    "/api/explorer/warehouses",        # live: which warehouses are running
    "/api/explorer/genie",             # live: whether the panel is set up
    "/api/explorer/run-stream",        # SSE — a stream has no entity to validate
    "/api/libraries/discover",           # the old flat path: no UI serves it
    "/api/cache/bust",
])
def test_live_state_is_never_cacheable(path):
    """An allowlist, so the cost of forgetting is a round trip rather than a pinned wrong answer."""
    assert not cacheable(path)


def test_a_read_at_a_folder_location_is_never_cacheable():
    """RUN-ADDRESS-LOCATION — the stamp tracks tagged knowledge; a workspace file changes without moving it."""
    path = "/api/explorer/libraries/Measure/1.0.0/source"
    assert cacheable(path, "location=store%3Ak.measures")
    assert not cacheable(path, "location=folder%3A%2FWorkspace%2FUsers%2Fa%2Fm")
    assert not cacheable("/api/explorer/libraries/discover", "location=folder:/Workspace/Shared/m")
