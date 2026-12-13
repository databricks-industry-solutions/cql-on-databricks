"""PERF-CACHE-REVISION, APP-UI-CONTRACT — which of the Visualizer's GETs a browser may cache (`caching.py`).

The UI App's stamp asks each UI (`Mount.cacheable`); this is the Visualizer's answer.
"""
from __future__ import annotations

import pytest

from cql_databricks_visualizer.caching import cacheable


@pytest.mark.parametrize("path", [
    "/api/visualizer/libraries/discover",
    "/api/visualizer/libraries/ExampleMeasure/1.0.0/source",
    "/api/visualizer/libraries/ExampleMeasure/1.0.0/specification",
    "/api/visualizer/libraries/ExampleMeasure/1.0.0/data-requirements",
    "/api/visualizer/libraries/ExampleMeasure/1.0.0/defines/Initial Population/profile",
    "/api/visualizer/modeled-types",
    "/api/visualizer/results",
])
def test_the_reading_surface_is_cacheable(path):
    assert cacheable(path)


@pytest.mark.parametrize("path", [
    "/api/health",                       # the host's liveness probe
    "/api/visualizer/warehouses",        # live: which warehouses are running
    "/api/visualizer/genie",             # live: whether the panel is set up
    "/api/visualizer/run-stream",        # SSE — a stream has no entity to validate
    "/api/libraries/discover",           # the old flat path: no UI serves it
    "/api/cache/bust",
])
def test_live_state_is_never_cacheable(path):
    """An allowlist, so the cost of forgetting is a round trip rather than a pinned wrong answer."""
    assert not cacheable(path)


def test_a_read_at_a_folder_location_is_never_cacheable():
    """RUN-ADDRESS-LOCATION — the stamp tracks tagged knowledge; a workspace file changes without moving it."""
    path = "/api/visualizer/libraries/Measure/1.0.0/source"
    assert cacheable(path, "location=store%3Ak.measures")
    assert not cacheable(path, "location=folder%3A%2FWorkspace%2FUsers%2Fa%2Fm")
    assert not cacheable("/api/visualizer/libraries/discover", "location=folder:/Workspace/Shared/m")
