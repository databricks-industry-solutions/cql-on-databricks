"""DEPLOY-INSTALLER, DEPLOY-SANDBOX — the installer's one path: asked for a person, listed as missing for an agent."""
from __future__ import annotations

import importlib.util
import sys
from pathlib import Path
from types import SimpleNamespace as NS

import pytest
import yaml

_ROOT = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("install", _ROOT / "scripts/deploy/install.py")
install = importlib.util.module_from_spec(_spec)
sys.modules["install"] = install  # dataclasses look their module up by name
_spec.loader.exec_module(install)

PROFILES = [{"name": "dev", "host": "https://dev.example.com"}, {"name": "other", "host": "https://other.example.com"}]


def _report(catalogs=("mine",), warehouses=({"id": "w1", "name": "Starter"},)):
    return NS(catalogs=list(catalogs), warehouses=list(warehouses), ok=True, user="Dev.Person@example.com")


def _gather(answers, *, interactive, replies=(), report=None, sandbox=True):
    asked, replies = [], list(replies)

    def prompt(question, choices):
        asked.append((question, choices))
        return replies.pop(0)

    got = install.gather(answers, interactive=interactive, list_profiles=lambda: PROFILES,
                         check=lambda a: report or _report(), prompt=prompt, sandbox=sandbox)
    return got, asked


def test_an_agent_with_no_profile_gets_the_profiles_to_choose_from():
    (_, _, missing), asked = _gather(install.Answers(), interactive=False)
    assert [m.to_dict() for m in missing] == [{"answer": "--profile", "choices": ["dev", "other"]}]
    assert asked == []


def test_an_agent_with_a_profile_gets_the_catalogs_and_warehouses_to_choose_from():
    (answers, _, missing), asked = _gather(install.Answers(profile="dev"), interactive=False)
    assert answers.host == "https://dev.example.com"
    assert [m.to_dict() for m in missing] == [{"answer": "--catalog", "choices": ["mine"]},
                                               {"answer": "--sandbox-name", "choices": ["dev_person", ""]},
                                               {"answer": "--warehouse", "choices": ["w1"]}]
    assert asked == []


def test_an_agent_with_every_answer_is_asked_nothing():
    (answers, report, missing), asked = _gather(install.Answers(profile="dev", catalog="mine", warehouse="w1",
                                                               sandbox_name="dev"), interactive=False)
    assert missing == [] and asked == [] and report.ok


def test_a_person_is_asked_each_missing_answer_from_the_workspace_choices():
    (answers, _, missing), asked = _gather(install.Answers(), interactive=True,
                                           replies=["dev", "mine", "", "Starter (w1)"])
    assert missing == []
    assert (answers.profile, answers.catalog, answers.warehouse) == ("dev", "mine", "w1")
    assert [choices for _, choices in asked] == [["dev", "other"], ["mine"], [], ["Starter (w1)"]]
    # DEPLOY-SANDBOX: the sandbox name is confirmed together with the catalog, the user name suggested.
    assert "catalog mine" in asked[2][0] and "dev_person_data" in asked[2][0]
    assert answers.sandbox_name == "dev_person"


def test_a_person_may_type_another_sandbox_name_and_a_bad_one_stops():
    (answers, _, _), _ = _gather(install.Answers(profile="dev", catalog="mine", warehouse="w1"), interactive=True,
                                 replies=["trial"])
    assert answers.sandbox_name == "trial"
    with pytest.raises(install.InstallError, match="lower-case letters"):
        _gather(install.Answers(profile="dev", catalog="mine", warehouse="w1"), interactive=True, replies=["Bad-Name"])


def test_a_shared_install_asks_no_sandbox_name():
    (answers, _, missing), asked = _gather(install.Answers(profile="dev", catalog="mine", warehouse="w1"),
                                           interactive=False, sandbox=False)
    assert missing == [] and answers.sandbox_name is None


def test_a_person_may_choose_no_sandbox_name_and_an_agent_may_pass_an_empty_one():
    """DEPLOY-SANDBOX — "-" at the prompt and --sandbox-name '' both mean no name, and neither is asked again."""
    (answers, _, missing), _ = _gather(install.Answers(profile="dev", catalog="mine", warehouse="w1"),
                                       interactive=True, replies=["-"])
    assert missing == [] and answers.sandbox_name == ""
    (answers, _, missing), asked = _gather(install.Answers(profile="dev", catalog="mine", warehouse="w1",
                                                           sandbox_name=""), interactive=False)
    assert missing == [] and asked == [] and answers.sandbox_name == ""


def test_the_sandbox_name_prompt_says_it_is_optional_and_what_it_is_for():
    """DEPLOY-SANDBOX."""
    _, asked = _gather(install.Answers(profile="dev", catalog="mine", warehouse="w1"), interactive=True,
                       replies=[""])
    assert asked[0][0].startswith("A sandbox name is optional")
    assert "apart from any other install" in asked[0][0] and "type - for no name" in asked[0][0]


def test_a_sandbox_with_no_name_writes_no_schema_prefix():
    """DEPLOY-SANDBOX — and its config reads back as answered with no name, not as unanswered."""
    text = install.sandbox_config(install.Answers(profile="dev", host="https://dev.example.com", catalog="mine",
                                                  warehouse="w1", sandbox_name=""), "dev@example.com")
    variables = yaml.safe_load(text)["targets"]["default"]["variables"]
    assert (variables["sandbox_name"], variables["schema_prefix"]) == ("", "")
    assert install.from_config(yaml.safe_load(text)["targets"]["default"]).sandbox_name == ""
    assert install.from_config({"variables": {}}).sandbox_name is None


def test_the_suggested_name_is_the_users_name_as_a_schema_prefix():
    """DEPLOY-SANDBOX."""
    assert install.suggested_name("Pat.Lee@example.com") == "pat_lee"
    assert install.suggested_name("9lives@example.com") == "s_9lives"


def test_a_profile_without_a_workspace_host_stops_with_what_to_run():
    with pytest.raises(install.InstallError, match="databricks auth login"):
        _gather(install.Answers(profile="unknown"), interactive=False)


def test_the_sandbox_config_is_valid_yaml_with_only_the_answers():
    text = install.sandbox_config(install.Answers(profile="dev", host="https://dev.example.com", catalog="my cat",
                                                  warehouse="w1", sandbox_name="dev"), "dev@example.com")
    target = yaml.safe_load(text)["targets"]["default"]
    assert target == {"workspace": {"host": "https://dev.example.com", "profile": "dev"},
                      "variables": {"audience": "sandbox", "sandbox_name": "dev", "schema_prefix": "dev_",
                                    "uc_catalog": "my cat", "warehouse_id": "w1",
                                    "environment_readers": "dev@example.com", "run_log_readers": "dev@example.com",
                                    "maintenance_run_as": {"user_name": "dev@example.com"}}}


def test_answers_read_back_from_the_config_and_a_differing_one_is_named(tmp_path):
    path = tmp_path / "databricks.local.yml"
    path.write_text(install.sandbox_config(install.Answers(profile="dev", host="h", catalog="mine", warehouse="w1",
                                                           sandbox_name="dev"), "dev@example.com"))
    held = install.from_config(install.local_target(path))
    assert (held.profile, held.catalog, held.warehouse, held.host, held.sandbox_name) == ("dev", "mine", "w1", "h",
                                                                                          "dev")
    assert install.conflicts(install.Answers(sandbox_name="other"), held) == [
        "sandbox_name: databricks.local.yml has 'dev', you gave 'other'"]
    assert install.conflicts(install.Answers(catalog="mine"), held) == []
    assert install.conflicts(install.Answers(catalog="theirs"), held) == [
        "catalog: databricks.local.yml has 'mine', you gave 'theirs'"]


def test_no_config_is_an_empty_target(tmp_path):
    assert install.local_target(tmp_path / "absent.yml") == {}


def test_the_plan_says_a_sandbox_grants_nobody_else_and_makes_no_run_log():
    assert any("Grants nobody else" in line and "no run log" in line for line in install.PLAN["sandbox"])


def test_the_entry_script_parses_and_hands_over_to_the_installer():
    script = (_ROOT / "scripts/install.sh").read_text()
    assert "scripts/deploy/install.py" in script and "set -euo pipefail" in script


def test_the_preflight_checks_the_app_names_the_bundle_declares():
    assert install.app_names() == ["cql-databricks-compiler", "cql-databricks-explorer", "mcp-cql-databricks"]


def test_install_md_names_only_flags_and_exit_codes_the_installer_has():
    """DEPLOY-INSTALLER — INSTALL.md is what an agent follows, so every installer flag it names must exist."""
    import re
    doc = (_ROOT / "INSTALL.md").read_text()
    source = (_ROOT / "scripts/deploy/install.py").read_text()
    named = {f for line in doc.splitlines() if "install.sh" in line for f in re.findall(r"--[a-z][a-z-]*", line)}
    assert named == {"--yes", "--json", "--profile", "--catalog", "--sandbox-name", "--warehouse"}
    assert all(f'"{flag}"' in source for flag in named | {"--plan"})
    assert "--plan" in doc
    for code in ("return 3", "return 2", "return 1"):
        assert code in source
