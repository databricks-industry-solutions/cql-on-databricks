"""PERF-CACHE-REVISION — which of the Specification Explorer's GETs a browser may cache (`Mount.cacheable`, `APP-UI-CONTRACT`).

An ALLOWLIST, and the direction is the whole point. Under a denylist a route added without a thought about caching would
be served with an ETag, and the failure mode of getting that wrong is a live status endpoint pinned at an answer that was
true once. Under this one the same oversight costs a round trip nobody notices. A route earns its place here by being a
fact about stored content: the knowledge documents, a define's profile for an evaluation, the results.

What is deliberately ABSENT, each for its own reason rather than by omission: the runs (live run state, the thing that
moves fastest), the warehouses and the Genie panel's status (live), and every POST, by construction. The two expensive
reads that are POSTs (``/metrics``, ``/translate``) are not browser-cacheable at all, and making them GETs is
`API-CONTENT-ADDRESSED`, a separate change.
"""
from __future__ import annotations

import re
from urllib.parse import unquote

CACHEABLE = (
    re.compile(r"^/api/explorer/libraries/"),  # discover, source, specification, data-requirements, profile
    re.compile(r"^/api/explorer/modeled-types$"),
    re.compile(r"^/api/explorer/results$"),
)


def cacheable(path: str, query: str = "") -> bool:
    """Whether a GET of ``path`` is served from the browser's cache under revalidation.

    RUN-ADDRESS-LOCATION — a read at a FOLDER location never is: the stamp tracks tagged knowledge, and a workspace
    file changes without moving it, so an ETag would pin a folder library at a version that was true once."""
    if "location=folder" in unquote(query):
        return False
    return any(pattern.match(path) for pattern in CACHEABLE)
