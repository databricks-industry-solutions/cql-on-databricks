"""DEPLOY-WORKSPACE-INSTALLER, DEPLOY-INSTALLER — a missing answer comes back as data with its choices and changes
nothing; the install runs only in a notebook; INSTALL.md tells Genie Code the calls the package has. No live
workspace."""
from __future__ import annotations

import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "installer/src"))
from cql_databricks_installer import deploy  # noqa: E402

REPORT = SimpleNamespace(catalogs=["synthetic_catalog"], warehouses=[{"id": "0123456789abcdef", "name": "Starter"}])


def test_each_missing_answer_comes_back_with_the_choices_the_workspace_offers():
    missing = deploy.answers_missing(REPORT, catalog="", sandbox_name=None, warehouse="", suggested="pat_lee")
    assert [m["answer"] for m in missing] == list(deploy.ANSWERS)
    assert [m["choices"] for m in missing] == [["synthetic_catalog"], ["pat_lee", ""], ["0123456789abcdef"]]
    assert deploy.answers_missing(REPORT, catalog="c", sandbox_name="s", warehouse="w", suggested="pat_lee") == []


def test_the_sandbox_name_is_optional_and_its_question_says_what_it_is_for():
    """DEPLOY-SANDBOX, DEPLOY-WORKSPACE-INSTALLER — "" answers the question with no name; None leaves it unanswered."""
    assert deploy.answers_missing(REPORT, catalog="c", sandbox_name="", warehouse="w", suggested="pat_lee") == []
    (asked,) = [m for m in deploy.answers_missing(REPORT, catalog="c", sandbox_name=None, warehouse="w",
                                                 suggested="pat_lee")]
    assert asked["question"].startswith("Optional:")
    assert "apart from any other install" in asked["question"] and "plain schema names" in asked["question"]


def test_a_sandbox_with_no_name_keeps_its_files_where_no_name_can_collide():
    """DEPLOY-SANDBOX — a name starts with a letter, so ``_unnamed`` is never a named sandbox's folder."""
    assert deploy.install_folder("pat_lee") == "pat_lee"
    assert deploy.install_folder("") == "_unnamed"


def test_the_install_runs_only_in_a_databricks_notebook(monkeypatch):
    monkeypatch.delenv("DATABRICKS_RUNTIME_VERSION", raising=False)
    with pytest.raises(deploy.InstallError, match="run this in a Databricks notebook"):
        deploy.install()


def test_install_md_gives_genie_code_the_calls_the_package_has():
    """DEPLOY-INSTALLER, DEPLOY-WORKSPACE-INSTALLER — the cells INSTALL.md lists install the newest release's installer from
    GitHub and name install()'s arguments."""
    guide = (ROOT / "INSTALL.md").read_text()
    section = guide.split("## In Databricks", 1)[1].split("\n## ", 1)[0]
    pip = next(l for l in section.splitlines() if l.startswith("%pip install "))
    assert pip == ("%pip install https://github.com/databricks-industry-solutions/cql-on-databricks/releases/latest/download/"
                   "cql-databricks-installer.tar.gz")
    assert "dbutils.library.restartPython()" in section
    assert "from cql_databricks_installer import install" in section
    for answer in deploy.ANSWERS:
        assert f"{answer}=" in section
    assert guide.index("## In Databricks") < guide.index("## Install")
