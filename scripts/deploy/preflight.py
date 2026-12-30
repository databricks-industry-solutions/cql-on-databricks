"""DEPLOY-PREFLIGHT — check, as the deployer and before anything is built, that a deploy can succeed here.

Every check reads and nothing writes. Each check says what it found, and a failed one says what to ask the
workspace's admin for, in a note the deployer can forward. ``--json`` prints the same report for an agent, with the
serverless warehouses and the catalogs the deployer could pick (``DEPLOY-INSTALLER``).

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/preflight.py --audience sandbox \\
        [--catalog <c>] [--sandbox-name <name>] [--warehouse <id>] [--json]

Exit 0 when no check failed, 1 when one did. A check that can't tell (the deployer may not read a workspace setting)
is reported as unknown and does not fail: the deploy checks the same thing again once the Apps exist
(``DEPLOY-APP-USER-AUTHORIZATION``).
"""
from __future__ import annotations

import argparse
import json
import sys
from dataclasses import asdict, dataclass, field
from typing import Any

from cql_databricks.data_bindings.runner import READ_ONLY_WAREHOUSE_TYPES
from cql_databricks.resolvers.environment import DEFAULT_TAG, NAME_TAG, ROLE_TAG
from shipped_sources.environment import OLD_VERSION_TAG

#: DEPLOY-SANDBOX — the two audiences a deploy is for.
AUDIENCES = ("sandbox", "shared")

#: DEPLOY-ENVIRONMENT-TAG-POLICIES — the account role that may assign a governed tag.
ASSIGNER = "roles/tagPolicy.assigner"

#: DEPLOY-WORKSPACE-SETTINGS — the workspace setting that lets Apps act as the signed-in user (``SEC-OBO``).
USER_AUTHORIZATION_SETTING = "enable_obo_user_apps"

#: The catalog privileges that let the deployer grant the Apps and users on the catalog (``DEPLOY-APP-GRANTS``).
CATALOG_GRANTING = frozenset({"MANAGE", "ALL_PRIVILEGES"})


@dataclass
class Check:
    """One finding. ``ok`` is True, False, or None when the deployer can't tell."""

    name: str
    ok: bool | None
    detail: str
    admin_note: str = ""


@dataclass
class Report:
    user: str
    audience: str
    checks: list[Check] = field(default_factory=list)
    warehouses: list[dict[str, str]] = field(default_factory=list)
    catalogs: list[str] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        return all(c.ok is not False for c in self.checks)

    def to_dict(self) -> dict[str, Any]:
        return {"ok": self.ok, "user": self.user, "audience": self.audience,
                "checks": [{k: v for k, v in asdict(c).items() if v != ""} for c in self.checks],
                "warehouses": self.warehouses, "catalogs": self.catalogs}


def serverless_warehouses(records: list[dict]) -> list[dict[str, str]]:
    """DEPLOY-PREFLIGHT, APP-COMPUTE-TARGET — the serverless warehouses a run can use, by name: not a REALTIME one,
    which runs read queries only while every run writes tables."""
    picked = [{"id": r["id"], "name": r.get("name") or r["id"]} for r in records
              if r.get("enable_serverless_compute") and r.get("warehouse_type") not in READ_ONLY_WAREHOUSE_TYPES]
    return sorted(picked, key=lambda w: w["name"].lower())


def check_apps(workspace) -> Check:
    """Databricks Apps is on: listing Apps succeeds. The deploy creates three."""
    try:
        next(iter(workspace.apps.list(page_size=1)), None)
    except Exception as e:  # noqa: BLE001 — any refusal means the deploy can't create Apps; its text is the detail
        return Check("apps", False, f"listing Apps failed: {e}",
                     "Turn on Databricks Apps for this workspace. CQL on Databricks deploys three Apps.")
    return Check("apps", True, "Databricks Apps is on")


def check_user_authorization(workspace) -> Check:
    """User authorization for Apps is on (``SEC-OBO``). Unknown when the deployer may not read the setting."""
    try:
        setting = workspace.workspace_settings_v2.get_public_workspace_setting(USER_AUTHORIZATION_SETTING)
    except Exception as e:  # noqa: BLE001 — a non-admin may be refused the read; the deploy checks again later
        return Check("apps_user_authorization", None,
                     f"can't read the setting ({e}); the deploy checks the Apps' user scopes after they start")
    # The effective value: the setting as it applies, a workspace default included, not only an explicit one.
    value = getattr(getattr(setting, "effective_boolean_val", None), "value", None)
    if value:
        return Check("apps_user_authorization", True, "user authorization for Apps is on")
    return Check("apps_user_authorization", False, "user authorization for Apps is off",
                 "Turn on user authorization for Databricks Apps. The Apps run every query as the signed-in user, "
                 "and without it every data request fails.")


def check_warehouse(warehouses: list[dict[str, str]], warehouse_id: str) -> Check:
    """The named warehouse is one of the deployer's serverless warehouses that a run can use."""
    if not warehouse_id:
        if warehouses:
            return Check("warehouse", None, "no warehouse chosen yet; serverless warehouses you can use: "
                         + ", ".join(f"{w['name']} ({w['id']})" for w in warehouses))
        return Check("warehouse", False, "you can use no serverless SQL warehouse that a run can use",
                     "Give me CAN USE on a serverless SQL warehouse (not a REALTIME one, which runs read queries only).")
    for w in warehouses:
        if w["id"] == warehouse_id:
            return Check("warehouse", True, f"warehouse {w['name']} ({warehouse_id}) is serverless")
    return Check("warehouse", False,
                 f"warehouse {warehouse_id} is not a serverless warehouse a run can use (a REALTIME one runs read "
                 "queries only); pick one of: " + (", ".join(f"{w['name']} ({w['id']})" for w in warehouses) or "none"),
                 "Give me CAN USE on a serverless SQL warehouse (not a REALTIME one, which runs read queries only).")


def _held(workspace, catalog: str, user: str) -> set[str]:
    effective = workspace.grants.get_effective("catalog", catalog, principal=user)
    return {str(getattr(p.privilege, "value", p.privilege)) for a in effective.privilege_assignments or []
            for p in a.privileges or []}


def usable_catalogs(workspace, user: str) -> list[str]:
    """The managed catalogs the deployer owns or holds MANAGE on, by name: the ones a deploy can use. Shared, foreign
    and online catalogs can't hold the deploy's schemas, so they are not asked about."""
    out = []
    for c in workspace.catalogs.list():
        if not c.name or str(getattr(c.catalog_type, "value", c.catalog_type)) != "MANAGED_CATALOG":
            continue
        if c.owner == user:
            out.append(c.name)
            continue
        try:
            if _held(workspace, c.name, user) & CATALOG_GRANTING:
                out.append(c.name)
        except Exception:  # noqa: BLE001 — a catalog whose grants the deployer can't read is not one it can use
            continue
    return sorted(out)


def check_catalog(workspace, user: str, catalog: str, usable: list[str]) -> Check:
    """The deployer owns ``catalog`` or holds MANAGE on it, so the deploy can grant the Apps on it."""
    if not catalog:
        if usable:
            return Check("catalog", None, "no catalog chosen yet; catalogs you own or manage: " + ", ".join(usable))
        return Check("catalog", False, "you own or manage no catalog",
                     "Create a catalog for me to own, or give me MANAGE on one. The deploy creates its schemas "
                     "there and grants its Apps on it.")
    if catalog in usable and catalog in {c.name for c in workspace.catalogs.list() if c.owner == user}:
        return Check("catalog", True, f"you own {catalog}")
    try:
        held = _held(workspace, catalog, user)
    except Exception as e:  # noqa: BLE001 — a missing catalog or a refused read: either way the deploy can't use it
        return Check("catalog", False, f"can't read your privileges on {catalog}: {e}",
                     f"Create the catalog {catalog} for me to own, or give me MANAGE on it.")
    if held & CATALOG_GRANTING:
        return Check("catalog", True, f"you hold {', '.join(sorted(held & CATALOG_GRANTING))} on {catalog}")
    return Check("catalog", False, f"you neither own {catalog} nor hold MANAGE on it",
                 f"Give me MANAGE on the catalog {catalog}, or make me its owner.")


def check_catalog_tags(workspace, catalog: str, own: set[str]) -> Check:
    """CLIENT-ENVIRONMENT — ``catalog`` carries no environment name, since every schema in it would inherit it. The one
    exception is the catalog-tag layout of an earlier release, whose name is one in ``own``: the deploy moves it to
    the schemas (`DEPLOY-DEFAULT-ENVIRONMENT`). Unknown when the tags can't be read."""
    if not catalog:
        return Check("catalog_tags", None, "no catalog chosen yet")
    try:
        held = {t.tag_key: t.tag_value or "" for t in workspace.entity_tag_assignments.list("catalogs", catalog)}
    except Exception as e:  # noqa: BLE001 — a refused read can't tell; the deploy fails loud if the tag conflicts
        return Check("catalog_tags", None, f"can't read the tags on {catalog} ({e})")
    name = held.get(NAME_TAG)
    if not name:
        return Check("catalog_tags", True, f"{catalog} carries no environment name")
    if OLD_VERSION_TAG in held and name in own:
        return Check("catalog_tags", True, f"{catalog} carries an earlier release's environment tags, which the "
                                           f"deploy moves to the environment's schemas")
    return Check("catalog_tags", False,
                 f"{catalog} is tagged {NAME_TAG} = {name!r}, so every schema in it belongs to that environment",
                 f"Remove the tag {NAME_TAG} from the catalog {catalog}, or let me use another catalog.")


def check_tag_assignment(workspace, user: str, groups: list[str]) -> Check:
    """DEPLOY-SANDBOX, DEPLOY-ENVIRONMENT-TAG-POLICIES — a sandbox tags its schemas with plain tags. A key another
    deploy made governed can be assigned only by its policy's assigners, so the deployer must be one. Unknown when a
    policy or its rule set can't be read: the tag step then fails loud if it is refused."""
    from databricks.sdk.errors import NotFound
    account = workspace.config.account_id
    mine = {f"users/{user}", *(f"groups/{g}" for g in groups)}
    blocked, unknown = [], []
    for key in (NAME_TAG, ROLE_TAG, DEFAULT_TAG):
        try:
            policy = workspace.tag_policies.get_tag_policy(key)
        except NotFound:
            continue
        except Exception as e:  # noqa: BLE001 — a refused read can't tell whether the key is governed
            unknown.append(f"{key} ({e})")
            continue
        if not account:
            unknown.append(f"{key} (the account ID is not known)")
            continue
        try:
            rules = workspace.account_access_control_proxy.get_rule_set(
                name=f"accounts/{account}/tagPolicies/{policy.id}/ruleSets/default", etag="")
        except Exception as e:  # noqa: BLE001 — only a policy's managers may read its rules
            unknown.append(f"{key} ({e})")
            continue
        assigners = {p for r in rules.grant_rules or [] if r.role == ASSIGNER for p in r.principals or []}
        if not assigners & mine:
            blocked.append(key)
    if blocked:
        return Check("environment_tags", False,
                     f"{', '.join(blocked)} {'is a governed tag' if len(blocked) == 1 else 'are governed tags'} "
                     f"you may not assign, and a sandbox tags its schemas with them",
                     f"Make me an assigner of the tag policies {', '.join(blocked)}. A workspace admin, or one of "
                     f"each policy's assigners, can grant it.")
    if unknown:
        return Check("environment_tags", None, "can't tell whether you may assign " + "; ".join(unknown))
    return Check("environment_tags", True, "you may assign the environment tags")


def check_app_names(workspace, user: str, names: list[str]) -> Check:
    """App names are unique in a workspace: an App of the same name created by someone else means this workspace
    already has CQL on Databricks, and a second deploy would collide with it."""
    from databricks.sdk.errors import NotFound
    taken = []
    for name in names:
        try:
            app = workspace.apps.get(name)
        except NotFound:
            continue
        if app.creator and app.creator != user:
            taken.append(f"{name} (created by {app.creator})")
    if taken:
        return Check("app_names", False, "this workspace already has CQL on Databricks: " + ", ".join(taken),
                     "Give me CAN USE on the CQL on Databricks Apps this workspace already has, and on its "
                     "default environment, or redeploy it as its owner.")
    return Check("app_names", True, "the App names are free or yours")


def check_workspace_admin(groups: list[str]) -> Check:
    """DEPLOY-SANDBOX — a shared deploy creates a service principal and workspace folders only an admin may."""
    if "admins" in groups:
        return Check("workspace_admin", True, "you are a workspace admin")
    return Check("workspace_admin", False,
                 "a shared deploy needs a workspace admin; a sandbox does not",
                 "Run the shared deploy as a workspace admin, or make me one. Or I use a sandbox.")


def unprefixed_schemas() -> tuple[str, ...]:
    """DEPLOY-SANDBOX — every schema a deploy with no schema prefix makes in its catalog: the default environment's,
    the data model's, the runtime's and the run log's. ``test_deploy_requirements`` checks the bundle declares the
    same."""
    from shipped_sources.data_model import MODEL_SCHEMA
    from shipped_sources.environment import SCHEMA_NAMES
    return (*SCHEMA_NAMES.values(), MODEL_SCHEMA, "runtime", "explorer")


def check_schema_names(workspace, user: str, catalog: str, own: set[str]) -> Check:
    """DEPLOY-SANDBOX — a sandbox with no name makes its schemas under their plain names, the names a shared deploy
    uses, so none of them may already be someone else's. A schema that exists is this install's own when the deployer
    owns it and any environment name it carries is one of ``own``: an install run again finds its own schemas.
    Unknown when a schema can't be read."""
    from databricks.sdk.errors import NotFound
    if not catalog:
        return Check("schema_names", None, "no catalog chosen yet")
    taken, unknown = [], []
    for name in unprefixed_schemas():
        full = f"{catalog}.{name}"
        try:
            owner = workspace.schemas.get(full).owner or ""
            tags = {t.tag_key: t.tag_value or "" for t in workspace.entity_tag_assignments.list("schemas", full)}
        except NotFound:
            continue
        except Exception as e:  # noqa: BLE001 — a refused read can't tell; the deploy fails loud on a collision
            unknown.append(f"{full} ({e})")
            continue
        environment = tags.get(NAME_TAG)
        if owner != user or (environment and environment not in own):
            taken.append(f"{full} (owned by {owner or 'unknown'}"
                         + (f", environment {environment!r})" if environment else ")"))
    if taken:
        return Check("schema_names", False,
                     "a sandbox with no name uses the plain schema names, and these are already someone else's: "
                     + ", ".join(taken),
                     "Give me a catalog where these schemas are free, or I give my sandbox a name.")
    if unknown:
        return Check("schema_names", None, "can't tell whether these schemas are free: " + "; ".join(unknown))
    return Check("schema_names", True, f"the plain schema names in {catalog} are free or yours")


def own_environments(sandbox_name: str) -> set[str]:
    """DEPLOY-DEFAULT-ENVIRONMENT — the names this deploy's default environment has had: the one it builds, the name an
    earlier release gave the same schemas, and the shared name that release gave every deploy's, whose catalog tags
    the deploy removes."""
    from shipped_sources.sources import EARLIER_DEFAULT_ENVIRONMENT, earlier_environment_name, environment_name
    return {environment_name(sandbox_name), earlier_environment_name(sandbox_name), EARLIER_DEFAULT_ENVIRONMENT}


def preflight(workspace, *, audience: str, catalog: str = "", warehouse: str = "",
              app_names: list[str] | None = None, sandbox_name: str | None = None) -> Report:
    """DEPLOY-PREFLIGHT — every check, in order. ``sandbox_name`` is None while a sandbox's name is not answered yet,
    and empty for a sandbox with no name. Raises only when the deployer is not signed in."""
    if audience not in AUDIENCES:
        raise ValueError(f"audience must be one of {', '.join(AUDIENCES)}, not {audience!r}")
    me = workspace.current_user.me()
    user = me.user_name or ""
    report = Report(user=user, audience=audience)
    report.warehouses = serverless_warehouses(
        workspace.api_client.do("GET", "/api/2.0/sql/warehouses").get("warehouses") or [])
    report.catalogs = usable_catalogs(workspace, user)
    groups = [g.display or "" for g in me.groups or []]
    report.checks = [check_apps(workspace), check_user_authorization(workspace),
                     check_warehouse(report.warehouses, warehouse),
                     check_catalog(workspace, user, catalog, report.catalogs),
                     check_catalog_tags(workspace, catalog, own_environments(sandbox_name or ""))]
    if audience == "sandbox":
        report.checks.append(check_tag_assignment(workspace, user, groups))
    if audience == "sandbox" and sandbox_name == "":
        report.checks.append(check_schema_names(workspace, user, catalog, own_environments("")))
    if app_names and audience == "sandbox":
        report.checks.append(check_app_names(workspace, user, app_names))
    if audience == "shared":
        report.checks.append(check_workspace_admin(groups))
    return report


def render(report: Report) -> str:
    """The report for a person: one line per check, then the note for the admin when one failed."""
    mark = {True: "ok", False: "!!", None: "??"}
    lines = [f"==> preflight for {report.user}, {report.audience} deploy (DEPLOY-PREFLIGHT)"]
    lines += [f"    {mark[c.ok]} {c.name}: {c.detail}" for c in report.checks]
    notes = [c.admin_note for c in report.checks if c.ok is False and c.admin_note]
    if notes:
        lines += ["", "Ask your workspace admin:", ""] + [f"  - {n}" for n in notes]
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--audience", choices=AUDIENCES, required=True)
    parser.add_argument("--catalog", default="")
    parser.add_argument("--warehouse", default="")
    parser.add_argument("--sandbox-name", default=None,
                        help="a sandbox's name (DEPLOY-SANDBOX); an empty one is a sandbox with no name")
    parser.add_argument("--app", action="append", default=[], help="an App name the deploy creates; repeatable")
    parser.add_argument("--json", action="store_true", help="print the report as JSON, for an agent")
    args = parser.parse_args(argv)

    from databricks.sdk import WorkspaceClient
    report = preflight(WorkspaceClient(), audience=args.audience, catalog=args.catalog, warehouse=args.warehouse,
                       app_names=args.app, sandbox_name=args.sandbox_name)
    print(json.dumps(report.to_dict(), indent=2) if args.json else render(report))
    return 0 if report.ok else 1


if __name__ == "__main__":
    sys.exit(main())
