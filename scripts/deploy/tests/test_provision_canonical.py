"""DATA-CANONICAL-MODEL, DATA-CANONICAL-PROJECTION — the deploy builds the example canonical model after the default
environment, publishes its views, and copies the model into its volume. Offline."""
from __future__ import annotations

import importlib.util
import json
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[3]


def _module():
    spec = importlib.util.spec_from_file_location("provision_canonical", ROOT / "scripts/deploy/provision-canonical.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_deploy_builds_the_canonical_model_after_the_default_environment():
    deploy = (ROOT / "scripts/deploy/deploy.sh").read_text()
    assert deploy.index('provision-examples.py"') < deploy.index('provision-canonical.py"') < deploy.index("first_run.py")


def test_the_volume_holds_the_model_its_view_definitions_and_projections():
    files = _module().canonical_files(ROOT / "examples")
    root = ROOT / "examples/canonical"
    assert "model.json" in files
    assert sorted(p for p in files if p.endswith(".json")) == sorted(p.name for p in root.glob("*.json"))
    assert sorted(p for p in files if p.endswith(".sql")) == sorted(
        str(p.relative_to(root)) for p in root.rglob("*.sql"))
    assert all(json.loads(body) for path, body in files.items() if path.endswith(".json"))


def test_the_bundle_makes_the_schemas_and_volume_for_readers():
    resources = yaml.safe_load((ROOT / "databricks.yml").read_text())["resources"]
    for key in ("canonical", "canonical_fhir", "canonical_omop"):
        schema = resources["schemas"][key]
        assert schema["name"] == "${var.schema_prefix}" + key
        assert schema["grants"] == [{"principal": "${var.environment_readers}",
                                     "privileges": ["USE_SCHEMA", "SELECT"]}]
    volume = resources["volumes"]["canonical_files"]
    assert volume["schema_name"] == "${resources.schemas.canonical.name}" and volume["name"] == "files"
    assert volume["grants"] == [{"principal": "${var.environment_readers}", "privileges": ["READ_VOLUME"]}]
