"""APP-EXPLORER-HOST, DEC-SPA-OUTPUT — the SPA the build writes is the SPA the Explorer App serves, deployed and local.

The build writes `explorer/web/dist`. The App serves `config.spa_dist_dir()`, which is `dist/` beside its packages. The
deploy and `scripts/run-app.sh` each copy the build to that one path. These tests pin each end of both copies, so a
moved path fails here and not as a 404 in a running App.
"""
from __future__ import annotations

import json
import re
from pathlib import Path

import cql_databricks_common
from cql_databricks_common import config


def _repo_root() -> Path:
    for candidate in Path(__file__).resolve().parents:
        if (candidate / "settings.gradle").is_file():
            return candidate
    raise RuntimeError("repository root not found")


_ROOT = _repo_root()
_WEB = _ROOT / "explorer" / "web"


def _build_output() -> Path:
    """Where `npm run explorer:build` writes: Vite's `build.outDir`, relative to the web package that runs `vite build`."""
    scripts = json.loads((_ROOT / "package.json").read_text())["scripts"]
    assert scripts["explorer:build"] == "npm run build -w @cql-databricks/explorer"
    web = json.loads((_WEB / "package.json").read_text())
    assert web["name"] == "@cql-databricks/explorer" and web["scripts"]["build"] == "vite build"
    vite = (_WEB / "vite.config.ts").read_text()
    assert "root:" not in vite, "a Vite root moves the output; update this test and the copies with it"
    [out_dir] = re.findall(r'outDir:\s*"([^"]+)"', vite)
    return (_WEB / out_dir).resolve()


def test_the_build_writes_explorer_web_dist():
    """DEC-SPA-OUTPUT — the one build of the SPA is `explorer/web/dist`, which the release and the local run copy."""
    assert _build_output() == _WEB / "dist"
    assert 'cp -R "$here/explorer/web/dist" "$out/explorer-dist"' in (_ROOT / "scripts" / "release" / "build.sh").read_text()


def test_the_server_reads_dist_beside_its_packages():
    """APP-EXPLORER-HOST — the App serves `dist/` beside `cql_databricks_common/`, in a checkout and in a payload alike."""
    assert config.spa_dist_dir() == Path(cql_databricks_common.__file__).resolve().parent.parent / "dist"


def test_the_deploy_copies_the_build_beside_the_packages_it_stages():
    """APP-EXPLORER-HOST — stage-app.sh stages common's packages and the release's copy of the build into one payload root,
    so `dist/` there is `spa_dist_dir()` in the App."""
    stage = (_ROOT / "scripts" / "deploy" / "stage-app.sh").read_text()
    assert 'stage "$out_explorer" "$here/explorer/server/deploy" "$explorer_src" "$common_src"' in stage
    assert 'cp -R "$release/explorer-dist" "$out_explorer/dist"' in stage


def test_a_local_run_copies_the_build_to_the_path_the_server_reads():
    """APP-EXPLORER-HOST — run-app.sh without --dev copies the build to the path `spa_dist_dir()` names, and stops when the
    build or the copy is missing."""
    run_app = (_ROOT / "scripts" / "run-app.sh").read_text()
    assert 'shell="$here/explorer/web"' in run_app
    assert ("from cql_databricks_common.config import spa_dist_dir; print(spa_dist_dir())" in run_app)
    assert 'cp -R "$shell/dist" "$spa_dist"' in run_app
    assert '[ ! -f "$shell/dist/index.html" ]' in run_app
    assert '[ ! -f "$spa_dist/index.html" ]' in run_app
