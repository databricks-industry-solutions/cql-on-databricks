"""DEPLOY-FIRST-RUN, APP-WELCOME — the deploy ends on the example measure's counts and the welcome page's link."""
from __future__ import annotations

import importlib.util
import re
from pathlib import Path

import pytest

_ROOT = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("first_run", _ROOT / "scripts/deploy/first_run.py")
first_run = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(first_run)


def test_the_measure_and_its_populations_exist_in_the_examples():
    cql = (first_run.EXAMPLES / f"{first_run.MEASURE}.cql").read_text()
    defined = set(re.findall(r'^define "([^"]+)"', cql, re.M))
    assert set(first_run.POPULATIONS) <= defined


def test_the_summary_names_the_populations_in_order_and_the_time():
    lines = first_run.summary({"Numerator": 812, "Initial Population": 1500, "Denominator": 1400,
                               "Has Hypertension": 1500}, 11.6)
    assert lines[0].startswith("==> HypertensionBPControl ran over the example patients in 12 s")
    assert lines[1].strip() == "Initial Population 1,500, Denominator 1,400, Numerator 812"


def test_a_run_with_no_population_fails_the_deploy():
    with pytest.raises(ValueError, match="returned none of"):
        first_run.summary({"Has Hypertension": 3}, 1.0)


def test_the_link_is_the_welcome_tour():
    assert first_run.welcome_url("https://viz.example.databricksapps.com/") == \
        "https://viz.example.databricksapps.com/welcome"
    with pytest.raises(ValueError, match="no URL"):
        first_run.welcome_url("")


def test_the_welcome_path_is_the_tour_modules_id():
    """APP-MODULE-URLS — a module's path is its id, so the link the deploy prints opens the welcome tour, the Explorer's
    intro (`explorer/web/src/shell/modules.test.tsx` pins that the tour is the intro)."""
    tour = (_ROOT / "explorer/web/src/welcome/index.tsx").read_text()
    assert first_run.WELCOME_PATH == "/welcome"
    assert 'id: "welcome"' in tour


def test_the_compiler_gets_the_deployers_own_sign_in_fresh_on_each_request():
    from types import SimpleNamespace as NS
    issued = iter(["Bearer one", "Bearer two"])
    workspace = NS(config=NS(authenticate=lambda: {"Authorization": next(issued)}))
    creds = first_run.deployer_sign_in(workspace)
    assert creds.auth_headers() == {"Authorization": "Bearer one"}
    assert creds.auth_headers() == {"Authorization": "Bearer two"}


def test_the_client_it_runs_is_imported_when_the_module_loads():
    """DEPLOY-FIRST-RUN — the client is imported at load, so a name the client no longer has fails this module's
    load, here, and not step 9 of a deploy."""
    from cql_databricks.compiler import RemoteProvider
    assert first_run.RemoteProvider is RemoteProvider


def test_the_run_reaches_the_compiler_by_the_sign_in_its_caller_names():
    """DEPLOY-FIRST-RUN, DEPLOY-WORKSPACE-INSTALLER — a laptop's profile or a notebook's token exchange, nothing else."""
    from types import SimpleNamespace as NS
    workspace = NS(apps=NS(get=lambda name: NS(url="https://compiler.example.databricksapps.com")),
                   config=NS(authenticate=lambda: {"Authorization": "Bearer synthetic"}))
    url, creds = first_run.compiler_endpoint(workspace, "cql-databricks-compiler", "profile")
    assert url == "https://compiler.example.databricksapps.com"
    assert creds.auth_headers() == {"Authorization": "Bearer synthetic"}
    with pytest.raises(ValueError, match="sign_in must be one of profile, notebook"):
        first_run.compiler_endpoint(workspace, "cql-databricks-compiler", "token")
