"""BIND-VIEWDEF-OMOP — the deploy loads the example OMOP tables after the default environment, and copies the mapping
into the OMOP schema's volume. Offline."""
from __future__ import annotations

import importlib.util
import json
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[3]


def _module():
    spec = importlib.util.spec_from_file_location("provision_omop", ROOT / "scripts/deploy/provision-omop.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_deploy_loads_omop_after_the_default_environment():
    deploy = (ROOT / "scripts/deploy/deploy.sh").read_text()
    assert deploy.index('provision-examples.py"') < deploy.index('provision-omop.py"') < deploy.index("first_run.py")


def test_the_volume_holds_every_mapping_file():
    files = _module().omop_files(ROOT / "examples")
    assert {"omop-mapping.json", "declarations.json"} <= set(files)
    views = sorted(p for p in files if p.startswith("view-definitions/"))
    assert views == sorted(f"view-definitions/{p.name}" for p in (ROOT / "examples/omop/view-definitions").glob("*.json"))
    assert all(json.loads(body) for body in files.values())


def test_the_bundle_makes_the_omop_schema_and_volume_for_readers():
    resources = yaml.safe_load((ROOT / "databricks.yml").read_text())["resources"]
    schema = resources["schemas"]["omop"]
    assert schema["name"] == "${var.schema_prefix}omop"
    assert schema["grants"] == [{"principal": "${var.environment_readers}", "privileges": ["USE_SCHEMA", "SELECT"]}]
    volume = resources["volumes"]["omop_files"]
    assert volume["schema_name"] == "${resources.schemas.omop.name}" and volume["name"] == "files"
    assert volume["grants"] == [{"principal": "${var.environment_readers}", "privileges": ["READ_VOLUME"]}]
