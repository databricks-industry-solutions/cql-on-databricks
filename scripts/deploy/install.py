"""DEPLOY-INSTALLER — install CQL on Databricks: gather the few answers a deploy needs, check them, write
``databricks.local.yml`` and run the deploy.

One path for a person and for an agent. Every answer is an argument. A person at a terminal is asked for each one
that is missing, from the choices the workspace offers. Run without a terminal, or with ``--yes``, nothing is asked:
a missing answer stops the install with exit 3, and ``--json`` prints each missing answer and its choices, so an
agent asks the user and runs it again with the answers.

    scripts/install.sh [--profile <p>] [--catalog <c>] [--sandbox-name <name>] [--warehouse <id>]
                       [--audience sandbox|shared] [--plan] [--yes] [--json]

A sandbox install (``DEPLOY-SANDBOX``, the default) needs a profile, a catalog the deployer owns or manages, a
sandbox name and a serverless warehouse. The installer suggests the deployer's user name as the sandbox name, and the
person confirms it together with the catalog: the name prefixes every schema the deploy makes there. A shared install reads every setting from ``databricks.local.yml``, which the implementer
fills from ``databricks.local.yml.example``, and asks nothing. ``--plan`` prints what the deploy will do and changes
nothing. The installer never overwrites a ``databricks.local.yml`` whose answers differ from the ones given: it
stops and names them.

Exit 0 when the deploy succeeded (or the plan printed), 1 when a check failed, 2 on a usage error, 3 when an answer
is missing.
"""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

ROOT = Path(__file__).resolve().parents[2]
LOCAL_CONFIG = ROOT / "databricks.local.yml"
TARGET = "default"

#: DEPLOY-SANDBOX — a sandbox's name: it prefixes every schema the deploy makes, so it is a schema name's start.
SANDBOX_NAME = re.compile(r"^[a-z][a-z0-9_]*$")

#: DEPLOY-SANDBOX — what each audience deploys, and what it leaves out, for ``--plan``.
PLAN = {
    "sandbox": [
        "Creates the runtime and default environment schemas in your catalog, each starting with your sandbox name "
        "when it has one, and the Volume.",
        "Uploads the compiler, runtime functions and client, and publishes the base environment.",
        "Deploys the three Apps (compiler, the Explorer App, agent). Only you can use them.",
        "Loads the example measures and the synthetic patients into the default environment.",
        "Publishes the example notebooks to /Shared/cql_databricks/examples, and the skills to your own Genie Code folder.",
        "Runs one example measure and prints the link to the welcome tour.",
        "Grants nobody else anything. Keeps no run log (its explorer schema stays empty), and creates no service "
        "principal, no tag policy and no Genie One connection.",
    ],
    "shared": [
        "Everything a sandbox does, with no schema prefix, then:",
        "Grants the groups in databricks.local.yml on the Apps and the default environment.",
        "Creates the Explorer run log tables in the explorer schema.",
        "Creates the maintenance service principal and the draft-results expiry Job.",
        "Publishes the skills to the workspace skills folder and as Unity Catalog skills.",
        "Governs the environment tags, adds the project's admins, and connects Genie One if configured.",
    ],
}


@dataclass
class Answers:
    """The answers a sandbox needs. Empty means not given yet, except ``sandbox_name``: None is not given yet, and
    empty is a sandbox with no name, which keeps the plain schema names (`DEPLOY-SANDBOX`)."""

    profile: str = ""
    catalog: str = ""
    warehouse: str = ""
    host: str = ""
    sandbox_name: str | None = None

    def as_variables(self) -> dict[str, str]:
        return {"uc_catalog": self.catalog, "warehouse_id": self.warehouse}


@dataclass
class Missing:
    answer: str
    choices: list[str] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return {"answer": self.answer, "choices": self.choices}


class InstallError(Exception):
    """A stop the user must act on; the message says what to do."""


def local_target(path: Path = LOCAL_CONFIG) -> dict[str, Any]:
    """``targets.default`` from ``databricks.local.yml``, or an empty mapping when there is none."""
    if not path.is_file():
        return {}
    import yaml
    body = yaml.safe_load(path.read_text()) or {}
    return ((body.get("targets") or {}).get(TARGET)) or {}


def from_config(target: dict[str, Any]) -> Answers:
    """The answers ``databricks.local.yml`` already holds."""
    workspace, variables = target.get("workspace") or {}, target.get("variables") or {}
    return Answers(profile=str(workspace.get("profile") or ""), host=str(workspace.get("host") or ""),
                   catalog=str(variables.get("uc_catalog") or ""), warehouse=str(variables.get("warehouse_id") or ""),
                   sandbox_name=None if variables.get("sandbox_name") is None else str(variables["sandbox_name"]))


def conflicts(given: Answers, held: Answers) -> list[str]:
    """Each answer given on the command line that differs from the one ``databricks.local.yml`` holds."""
    def answered(a: Answers, name: str) -> bool:
        return getattr(a, name) is not None if name == "sandbox_name" else bool(getattr(a, name))
    return [f"{name}: databricks.local.yml has {getattr(held, name)!r}, you gave {getattr(given, name)!r}"
            for name in ("profile", "catalog", "warehouse", "sandbox_name")
            if answered(given, name) and answered(held, name) and getattr(given, name) != getattr(held, name)]


def merged(given: Answers, held: Answers) -> Answers:
    return Answers(profile=given.profile or held.profile, catalog=given.catalog or held.catalog,
                   warehouse=given.warehouse or held.warehouse, host=held.host,
                   sandbox_name=held.sandbox_name if given.sandbox_name is None else given.sandbox_name)


def suggested_name(user: str) -> str:
    """DEPLOY-SANDBOX — the sandbox name the installer suggests: the local part of the deployer's email, in lower
    case, every character but a letter or digit an underscore, and starting with a letter."""
    name = re.sub(r"[^a-z0-9]", "_", user.split("@", 1)[0].lower())
    return name if name[:1].isalpha() else f"s_{name}"


def sandbox_config(answers: Answers, user: str) -> str:
    """DEPLOY-SANDBOX — the ``databricks.local.yml`` a sandbox install writes. JSON strings are YAML strings.

    Its Unity Catalog grants name ``user``, the deployer: a grant needs a principal, and a sandbox has no group.
    ``schema_prefix`` is derived from the sandbox name, and the deploy checks they agree."""
    q = json.dumps
    return (
        "# databricks.local.yml — written by scripts/install.sh (DEPLOY-INSTALLER). Gitignored.\n"
        "# A sandbox: only you use it, and nothing in it is official (DEPLOY-SANDBOX). To share a deploy with groups,\n"
        "# make a shared one from databricks.local.yml.example in its own catalog (docs/deploy.md).\n"
        "targets:\n"
        f"  {TARGET}:\n"
        "    workspace:\n"
        f"      host: {q(answers.host)}\n"
        f"      profile: {q(answers.profile)}\n"
        "    variables:\n"
        '      audience: "sandbox"\n'
        f"      sandbox_name: {q(answers.sandbox_name)}\n"
        f"      schema_prefix: {q(f'{answers.sandbox_name}_' if answers.sandbox_name else '')}\n"
        f"      uc_catalog: {q(answers.catalog)}\n"
        f"      warehouse_id: {q(answers.warehouse)}\n"
        f"      environment_readers: {q(user)}\n"
        f"      run_log_readers: {q(user)}\n"
        "      maintenance_run_as:\n"
        f"        user_name: {q(user)}\n"
    )


def app_names(bundle: Path = ROOT / "databricks.yml") -> list[str]:
    """The App names ``databricks.yml`` declares, for the preflight's collision check (``DEPLOY-PREFLIGHT``)."""
    import yaml
    apps = ((yaml.safe_load(bundle.read_text()) or {}).get("resources") or {}).get("apps") or {}
    return [a["name"] for a in apps.values()]


def profiles() -> list[dict[str, str]]:
    """The CLI's profiles that hold a workspace host, by name. The installer offers them and never picks one."""
    out = subprocess.run(["databricks", "auth", "profiles", "-o", "json", "--skip-validate"],
                         capture_output=True, text=True, check=True).stdout
    listed = (json.loads(out) or {}).get("profiles") or []
    return [{"name": p["name"], "host": p.get("host") or ""} for p in listed
            if p.get("host") and "accounts." not in (p.get("host") or "")]


def ask(question: str, choices: list[str]) -> str:
    """Ask a person to pick one of ``choices`` by number, or type a value."""
    print(question)
    for i, c in enumerate(choices, 1):
        print(f"  {i}. {c}")
    reply = input("> ").strip()
    if reply.isdigit() and 1 <= int(reply) <= len(choices):
        return choices[int(reply) - 1]
    return reply


def _choice_id(choice: str) -> str:
    """A warehouse is offered as ``name (id)``; the answer is the id."""
    return choice.rsplit("(", 1)[-1].rstrip(")") if choice.endswith(")") else choice


def gather(answers: Answers, *, interactive: bool, list_profiles: Callable[[], list[dict[str, str]]],
           check: Callable[[Answers], Any], prompt: Callable[[str, list[str]], str] = ask, sandbox: bool = True
           ) -> tuple[Answers, Any, list[Missing]]:
    """DEPLOY-INSTALLER — fill each missing answer: asked when ``interactive``, else listed as missing with its choices.

    ``check`` runs the preflight for the answers so far (``DEPLOY-PREFLIGHT``); its report offers the catalogs and
    warehouses to choose from. In a sandbox (``DEPLOY-SANDBOX``) a person confirms the sandbox name together with the
    catalog, the user name suggested; without a terminal the suggestion is the one choice offered. Returns the answers,
    the last report, and what is still missing.
    """
    missing: list[Missing] = []
    if not answers.profile:
        found = list_profiles()
        names = [p["name"] for p in found]
        if not interactive:
            return answers, None, [Missing("--profile", names)]
        answers.profile = prompt("Which Databricks CLI profile? (`databricks auth login` makes one)", names)
    if not answers.host:
        answers.host = next((p["host"] for p in list_profiles() if p["name"] == answers.profile), "")
        if not answers.host:
            raise InstallError(f"the CLI profile {answers.profile!r} has no workspace host. Run "
                               f"`databricks auth login --host <workspace-url> --profile {answers.profile}`.")
    report = check(answers)
    if not answers.catalog:
        if interactive and report.catalogs:
            answers.catalog = prompt("Which catalog? You own or manage these:", report.catalogs)
        elif interactive:
            answers.catalog = prompt("Which catalog? Type the name of one you own or hold MANAGE on.", [])
        else:
            missing.append(Missing("--catalog", report.catalogs))
    if sandbox and answers.sandbox_name is None:
        suggested = suggested_name(report.user)
        if interactive and answers.catalog:
            reply = prompt(f"A sandbox name is optional. It keeps your sandbox apart from any other install in catalog "
                           f"{answers.catalog}: every schema starts with it, as {suggested}_data. Press Enter for "
                           f"{suggested}, type another name, or type - for no name and the plain schema names "
                           f"(data, knowledge, ...), which must not belong to someone else:", [])
            answers.sandbox_name = "" if reply == "-" else reply or suggested
        elif not interactive:
            missing.append(Missing("--sandbox-name", [suggested, ""]))
    if sandbox and answers.sandbox_name and not SANDBOX_NAME.match(answers.sandbox_name):
        raise InstallError(f"the sandbox name {answers.sandbox_name!r} must be lower-case letters, digits and "
                           f"underscores, starting with a letter (DEPLOY-SANDBOX)")
    if not answers.warehouse:
        offered = [f"{w['name']} ({w['id']})" for w in report.warehouses]
        if interactive and offered:
            answers.warehouse = _choice_id(prompt("Which serverless SQL warehouse?", offered))
        elif not interactive:
            missing.append(Missing("--warehouse", [w["id"] for w in report.warehouses]))
    if missing:
        return answers, report, missing
    return answers, check(answers), []


def run_deploy() -> int:
    """Hand over to the one deploy (``SVC-DEPLOY-BUNDLE``). Our own output goes first, so it reads in order."""
    sys.stdout.flush()
    return subprocess.run([str(ROOT / "scripts/deploy/deploy.sh"), "-t", TARGET]).returncode


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--profile", default="")
    parser.add_argument("--catalog", default="")
    parser.add_argument("--warehouse", default="")
    parser.add_argument("--sandbox-name", default=None,
                        help="the sandbox's name, which prefixes its schemas; '' for no name and the plain schema names")
    parser.add_argument("--audience", choices=("sandbox", "shared"), default="")
    parser.add_argument("--plan", action="store_true", help="print what the deploy will do, and change nothing")
    parser.add_argument("--yes", action="store_true", help="ask nothing: stop on a missing answer (for an agent)")
    parser.add_argument("--json", action="store_true", help="print missing answers and checks as JSON")
    args = parser.parse_args(argv)
    interactive = sys.stdin.isatty() and not args.yes

    held_target = local_target()
    held = from_config(held_target)
    # No databricks.local.yml: a sandbox install. One without an audience: the bundle's default, shared.
    held_audience = str((held_target.get("variables") or {}).get("audience") or "")
    if held_audience not in ("", "sandbox", "shared"):
        print(f"!!! databricks.local.yml says audience {held_audience!r}. A deploy for one person is now a sandbox: "
              f"remove the file and run the installer again, which asks for a sandbox name (DEPLOY-SANDBOX).",
              file=sys.stderr)
        return 2
    audience = args.audience or held_audience or ("shared" if held_target else "sandbox")
    if args.audience and held_target and args.audience != (held_audience or "shared"):
        print(f"!!! databricks.local.yml is a {held_audience or 'shared'} deploy. Edit its audience to change it.",
              file=sys.stderr)
        return 2
    if audience == "shared" and args.sandbox_name:
        print("!!! a shared deploy has no sandbox name: its schemas keep their names (DEPLOY-SANDBOX).", file=sys.stderr)
        return 2
    given = Answers(profile=args.profile, catalog=args.catalog, warehouse=args.warehouse,
                    sandbox_name=args.sandbox_name)
    clash = conflicts(given, held)
    if clash:
        print("!!! databricks.local.yml already holds other answers. Edit it, or pass the same ones:", file=sys.stderr)
        for c in clash:
            print(f"!!!   {c}", file=sys.stderr)
        return 2
    if audience == "shared" and not LOCAL_CONFIG.is_file():
        print("!!! a shared install reads its settings from databricks.local.yml. Copy databricks.local.yml.example "
              "to it and fill it in (docs/deploy.md).", file=sys.stderr)
        return 2

    sys.path.insert(0, str(ROOT / "scripts/deploy"))
    import preflight

    def check(a: Answers):
        from databricks.sdk import WorkspaceClient
        return preflight.preflight(WorkspaceClient(profile=a.profile), audience=audience, catalog=a.catalog,
                                   warehouse=a.warehouse, app_names=app_names(), sandbox_name=a.sandbox_name)

    try:
        answers, report, missing = gather(merged(given, held), interactive=interactive, list_profiles=profiles,
                                          check=check, sandbox=audience == "sandbox")
    except InstallError as e:
        print(f"!!! {e}", file=sys.stderr)
        return 1
    if missing:
        if args.json:
            print(json.dumps({"missing": [m.to_dict() for m in missing]}, indent=2))
        else:
            for m in missing:
                print(f"!!! missing {m.answer}" + (f": one of {', '.join(m.choices)}" if m.choices else ""),
                      file=sys.stderr)
        return 3
    print(json.dumps(report.to_dict(), indent=2) if args.json else preflight.render(report))
    if not report.ok:
        return 1

    if args.plan:
        named = (f", sandbox {answers.sandbox_name or '(no name)'}" if audience == "sandbox" else "")
        print(f"\n==> plan: a {audience} deploy of CQL on Databricks to {answers.host}, catalog {answers.catalog}"
              f"{named}, warehouse {answers.warehouse}")
        for line in PLAN["sandbox"] if audience == "sandbox" else PLAN["shared"]:
            print(f"    - {line}")
        print("    Nothing was changed. Run again without --plan to install.")
        return 0

    if audience == "sandbox" and not LOCAL_CONFIG.is_file():
        LOCAL_CONFIG.write_text(sandbox_config(answers, report.user))
        print(f"==> wrote {LOCAL_CONFIG.name} (gitignored)")
    elif audience == "sandbox" and (not held.catalog or not held.warehouse or held.sandbox_name is None):
        print("!!! databricks.local.yml is missing uc_catalog, warehouse_id or sandbox_name. Add them, or remove the "
              "file and run the installer again.", file=sys.stderr)
        return 2
    return run_deploy()


if __name__ == "__main__":
    sys.exit(main())
