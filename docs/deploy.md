# Deploy

Everything deploys as one Asset Bundle, `databricks.yml`, with one command, `scripts/deploy/deploy.sh`.

A deploy is one of two kinds, the `audience` setting (`DEPLOY-SANDBOX`):

| Kind | For | Needs |
|---|---|---|
| `sandbox` | You alone, to try it. Nothing in it is official | A catalog you own or hold `MANAGE` on, a name for the sandbox, and a serverless SQL warehouse. No admin and no groups |
| `shared` (the default) | The groups you name | A workspace admin, the groups, and an account admin to connect Genie One |

## Try it on your own

In Databricks, ask Genie Code: "Install https://github.com/databricks-industry-solutions/cql-on-databricks by following the INSTALL.md instructions". Or run three cells in a serverless notebook
(`DEPLOY-WORKSPACE-INSTALLER`):

```python
%pip install https://github.com/databricks-industry-solutions/cql-on-databricks/releases/latest/download/cql-databricks-installer.tar.gz
dbutils.library.restartPython()
from cql_databricks_installer import install; install()   # then install(catalog=, sandbox_name=, warehouse=)
```

It needs no CLI, profile or token, and installs the same sandbox the terminal installer does ([INSTALL.md](../INSTALL.md)).

From a terminal:

```bash
databricks auth login --host <workspace-url> --profile <name>   # once
scripts/install.sh
```

The installer (`DEPLOY-INSTALLER`) asks for four answers: the CLI profile, the catalog, the sandbox's name and the
warehouse. Each one can be an argument: `--profile`, `--catalog`, `--sandbox-name`, `--warehouse`. It suggests your
user name as the sandbox's name, and you confirm it together with the catalog. It checks the workspace first
(`DEPLOY-PREFLIGHT`). If Apps or user authorization for Apps is off, you own no catalog, or an environment key is a
governed tag you can't assign, it stops and says what to ask your workspace admin for. It then writes a sandbox
`databricks.local.yml` and runs the deploy. `--plan` prints what the deploy
will do and changes nothing.

An agent runs `scripts/install.sh --yes --json`. It asks nothing. A missing answer exits 3 with the choices, so the
agent asks you and runs it again.

A sandbox grants nobody else anything: its Unity Catalog grants name you. It creates no service principal, so the
maintenance Job runs as you, and no tag policy and no Genie One connection. It keeps no Specification Explorer run log, so its
`explorer` schema stays empty. Its environment
tags are plain tags, and its Apps warn about that. It publishes the skills to your own Genie Code skills folder.
Every schema it makes is named after the sandbox, `<sandbox_name>_data` and so on, and so is its environment,
`<sandbox_name>-synthetic-population-small`, so sandboxes from different workspaces can share one catalog. One
workspace holds one deploy, because App names are unique in a workspace: if the workspace already has CQL on
Databricks, the check says so.

To share it later, set `audience: shared` and the group settings below, and deploy again as a workspace admin.

## Before you start a shared deploy

In the workspace:

- A Unity Catalog catalog for the product, `uc_catalog`. The deploy creates the `runtime` and `explorer`
  schemas, the default environment's schemas and a Volume in it, and grants the Apps and users on it, so the deployer
  must own the catalog or hold `MANAGE` on it.
- A serverless SQL warehouse.
- These workspace settings are on: Databricks Apps; user authorization for Apps, so the Apps act as the
  signed-in user (without it the Apps start, and every data request fails); and Unity Gateway. Set
  `enable_databricks_apps`, `enable_apps_user_authorization` and `enable_unity_gateway` to `true` and the deploy
  turns them on, as a workspace admin (`DEPLOY-WORKSPACE-SETTINGS`). Each defaults to `false`, which leaves the
  setting as it is.
- Workspace admin rights for the first deploy: it creates a maintenance service principal.
- To connect Genie One: account admin rights, through an account-level CLI profile. The deploy creates the
  agent's OAuth client in the account ([below](#the-agent-in-genie-one)). Without them, everything else deploys.
- For Genie One to load the agent's skills, "Unity Gateway skills in Genie" is on (Previews page). UC skills are
  in Beta. `enable_genie_uc_skills: true` turns it on the same way.

On the machine you deploy from:

- The Databricks CLI, signed in with OAuth: `databricks auth login --profile <profile>`.
- The Databricks CLI and the root venv from `scripts/setup.sh` (Python 3.12). A clean checkout of a release tag
  deploys that tag's published release (`DEPLOY-RELEASE-ARTIFACTS`). Any other checkout builds the release from
  source first, which also needs `python3.11`, JDK 17 and Node 22 or later.
- Internet access to Maven Central, GitHub, npm and PyPI for the build. The Apps install their Python
  packages from PyPI when they start.
  Behind a proxy or a mirror, see [Proxies and mirrors](#proxies-and-mirrors).

## Configure

Copy the template and fill it in. The file is gitignored.

```bash
cp databricks.local.yml.example databricks.local.yml
```

| Setting | What it is |
|---|---|
| `audience` | `sandbox` or `shared`, `shared` by default (`DEPLOY-SANDBOX`). A sandbox refuses every group setting below and `admins`, and needs none of them. The deploy writes it into each App as `CQL_DATABRICKS_DEPLOYMENT`, and a shared deploy's Apps refuse environments while the role and default tags are not governed |
| `sandbox_name`, `schema_prefix` | A sandbox's name, a lower-case identifier, and `<sandbox_name>_`, the prefix of every schema it makes. The installer writes both, and the deploy refuses them when they differ. Empty in a shared deploy (`DEPLOY-SANDBOX`) |
| `environment_readers`, `run_log_readers` | The principals the default environment's and the run log's Unity Catalog grants name. They default to `app_users_group` and `run_log_readers_group`. A sandbox sets both to you, and the installer writes them (`DEPLOY-SANDBOX`) |
| `workspace.host`, `workspace.profile` | Your workspace and CLI profile. Scripts read the profile from here |
| `uc_catalog` | The catalog for the runtime schema and the Volume. The deploy builds the default environment in it: its schemas, the example measures and patients, its tags (`DEPLOY-DEFAULT-ENVIRONMENT`). Required |
| `warehouse_id` | The serverless SQL warehouse. The deploy registers the runtime functions with it for the arrays lowering, and the Apps run on it. Required |
| `app_users_group` | The account group allowed to use the Apps. It gets read access to the default environment and `CREATE TABLE` on its draft schema, `draft_results`. Unity Catalog grants take account groups only, so a workspace-local group such as `users` fails the deploy. Required |
| `admins` | Optional. The project's admins besides you: users by email, service principals by application ID, or groups, as a list. Every deploy adds each to the workspace and its `admins` group (`DEPLOY-PROJECT-ADMINS`), and lets each assign the environment tags (`DEPLOY-ENVIRONMENT-TAG-POLICIES`). Empty by default |
| `default_base_environment` | Optional, `false` by default: `true` makes the "CQL on Databricks" base environment the workspace default for new serverless notebooks (`DEPLOY-BASE-ENVIRONMENT`). It is workspace-wide, for every user. `false` leaves the default as it is; users then pick the base environment in a notebook's Environment pane |
| `workspace_users_group` | The workspace group that may read the workspace skills folder Genie Code loads, such as the workspace's `users`. A workspace folder takes workspace groups; Unity Catalog takes account groups only, so the other groups can't serve. Required |
| `run_log_readers_group` | The group allowed to read the Specification Explorer run log. Required |
| `explorer_catalog` | Optional. The catalog of the Specification Explorer's `explorer` schema, which holds the run log (`APP-RUN-LOG`). Defaults to `uc_catalog` |
| `genie_panel` | Optional, `false` by default: `true` sets up the Specification Explorer's Genie panel, which hosts Genie One's own View as the signed-in user (`APP-GENIE-PANEL`). The deploy first checks that you can open an MCP Apps session with Genie One, and stops if you can't. `false` leaves the panel off, and the Specification Explorer says so in the panel (`DEPLOY-WITHOUT-ADMIN`) |
| `agent_skills_schema` | The `catalog.schema` the agent's skills and its MCP Service are in. Created if missing. Required |
| `agent_users_group` | The account group that may use the agent from Genie One. Unity Catalog grants take account groups only, so `app_users_group` may not do. Required |
| `agent_account_profile` | An account admin's account-level CLI profile. The deploy creates the agent's OAuth client with it ([below](#the-agent-in-genie-one)). Optional: needed only to create or repoint the agent's Genie One connection |
| `enable_databricks_apps`, `enable_apps_user_authorization`, `enable_unity_gateway`, `enable_genie_uc_skills` | `true` turns that workspace setting on, as a workspace admin (`DEPLOY-WORKSPACE-SETTINGS`). Optional, each default `false`, which leaves the setting as it is |

`scripts/deploy/deploy.sh` stops if a required setting is empty. `databricks.yml` holds no workspace settings.
Never commit host names, profiles or tokens.

## Content

The deploy builds the default environment in `uc_catalog` and loads the example measures and their patients from
`examples/` into its `knowledge` and `data` tables itself (step 13 below, `DEPLOY-DEFAULT-ENVIRONMENT`, `CONTENT-EXAMPLE-PRELOAD`, with
`scripts/deploy/shipped_sources`); there is nothing to import first. To import other measures, ask Genie Code or
Genie One: the deploy publishes the agent's `import-quality-measures` skill (step 10 below, `CONTENT-IMPORT-SKILL`).

An environment is the schemas and tables tagged with its name, each with a role (`CLIENT-ENVIRONMENT`,
[client README](../compiler/client/README.md#environments)). The deploy tags the default environment's four schemas,
and makes it the default only if no other environment the deployer can see is the default already. To add an
environment over your own data, tag your data tables or a schema of views `cql_databricks_role = data`, a schema
of knowledge tables `knowledge`, and one schema each `draft` and `official`, all with one
`cql_databricks_environment` name. In a shared deploy only you and `admins` can assign these tags. An earlier
release tagged `uc_catalog` itself. The deploy tags the schemas first, then removes those catalog tags, and keeps
the schema names, so results kept before stay reusable.

## Deploy

```bash
scripts/deploy/deploy.sh -t default       # the target in databricks.local.yml; -p <profile> overrides its profile
```

It runs from any directory and stops on an unknown argument.

The script, in order:

1. Adds each of `admins` to the workspace and its `admins` group (`scripts/deploy/project_admins.py`,
   `DEPLOY-PROJECT-ADMINS`).
2. Creates or reuses the maintenance service principal and grants it `USE CATALOG` on `uc_catalog`
   (`scripts/deploy/grant-maintenance-access.sh`, `RUN-CLIENT-MAINTENANCE`). Its application ID becomes the
   `cql-databricks-explorer-maintenance` Job's run-as. The deployer gets the Service Principal: User role on it,
   which a Job's run-as needs.
3. Builds and stages each App.
4. Runs `databricks bundle deploy`, which creates the runtime schema and Volume, the Specification Explorer's `explorer`
   schema, the default environment's schemas and their schema grants (`DEPLOY-DEFAULT-ENVIRONMENT`, `APP-RUN-LOG`),
   the Apps and their permissions, and the `cql-databricks-explorer-maintenance` Job. `environment_readers` gets
   `USE SCHEMA` and `SELECT` on `data`, `knowledge` and `results`, and `USE SCHEMA` and `CREATE TABLE` on
   `draft_results`. No App's service principal is granted on them: the Apps read as the signed-in user
   (`DEPLOY-APP-GRANTS`). On `explorer`, the Specification Explorer's principal gets `USE SCHEMA` and `MODIFY`, and
   `run_log_readers` `USE SCHEMA` and `SELECT`. The Job's daily schedule deploys
   paused: unpause it after one run has
   been checked on the workspace.
5. Uploads the compiler's JRE and jars, the runtime function jar, and the client and agent wheels to the Volume.
   Then publishes the "CQL on Databricks" base environment over the client wheel and waits for Databricks to build
   it (`scripts/deploy/base-environment.sh`, `DEPLOY-BASE-ENVIRONMENT`). With `default_base_environment` true it
   becomes the workspace default for new serverless notebooks.
6. Registers the `cql_*` runtime functions in Unity Catalog for the arrays lowering (`scripts/deploy/register-uc-udfs.sh`).
7. Grants the UI App's and the agent's service principals `USE CATALOG` on `uc_catalog`, which the Apps
   platform needs to install the client wheel from the Volume, and the UI App's on `explorer_catalog` too in
   a shared deploy. Revokes the catalog-wide `USE SCHEMA` and `SELECT` an earlier deploy granted
   (`scripts/deploy/grant-app-access.sh`, `DEPLOY-APP-GRANTS`).
8. Creates the Specification Explorer run log tables in the `explorer` schema, and grants `run_log_readers_group`
   `USE CATALOG` on `explorer_catalog` (`scripts/deploy/provision-run-log.py`, `APP-RUN-LOG`).
9. Publishes the example notebooks to a shared workspace folder (`scripts/deploy/publish-examples.sh`).
10. Starts every App.
11. Publishes every skill from one definition (`scripts/deploy/publish-skills.sh`, `DEPLOY-AGENT-SKILLS`): as Unity
    Catalog skills, which Genie One loads, and to the workspace skills folder `/Workspace/.assistant/skills/`, which
    Genie Code loads. It creates that folder and lets `app_users_group` read it. Creating it needs a workspace
    admin; for any other deployer the skills go to `/Shared/cql_databricks/skills`, and the deploy says Genie Code
    won't load them from there. It then registers the agent under Unity Gateway (`scripts/deploy/register_agent_mcp.py`,
    `DEPLOY-AGENT-REGISTRATION`). See [The agent in Genie One](#the-agent-in-genie-one).
12. Makes the role and default tags governed tags (`scripts/deploy/environment-tag-policies.sh`,
    `DEPLOY-ENVIRONMENT-TAG-POLICIES`), so only you and `admins` can make an object part of an environment, give it
    a role, or make an environment the default. The name tag stays a plain tag, so you name each environment freely.
    It deletes a policy on the name tag that an earlier release made.
    Creating a tag policy needs a workspace admin, unless an account admin changed who may.
13. Fills the default environment's schemas (`scripts/deploy/provision-examples.py`, `DEPLOY-DEFAULT-ENVIRONMENT`):
    the same examples as files in the `files` volumes of `data` and `knowledge`; the example measures and value
    sets as tables in `knowledge`, through the import, and the synthetic small population as tables in `data`.
    Then the schema tags, the name, the roles and the default, and last it removes any catalog tags an earlier
    release set. Then the two grants the bundle can't make: `USE CATALOG` on `uc_catalog` to `app_users_group`,
    and `USE SCHEMA` and `MANAGE` on `draft_results` to the maintenance principal.
14. Builds the example canonical model from the default environment's FHIR (`scripts/deploy/provision-canonical.py`,
    `DATA-CANONICAL-MODEL`): its tables in `canonical`, the FHIR views in `canonical_fhir`, the `event` view in
    `canonical`, and the OMOP views in `canonical_omop` (`DATA-CANONICAL-PROJECTION`), and copies
    `examples/canonical/` into the `files` volume of `canonical`, for notebook 10. The bundle makes the three schemas
    and the volume, and grants `environment_readers` `USE SCHEMA` and `SELECT` on each schema, and `READ VOLUME` on
    the volume. They carry no environment tags.

After the Apps start, the deploy checks that each App acts as the signed-in user (`DEPLOY-APP-USER-AUTHORIZATION`).
It ends by running the example measure `HypertensionBPControl` as you, and prints its counts, the time it took and
the link to the welcome tour in the UI App (`DEPLOY-FIRST-RUN`, `APP-WELCOME`).

A sandbox skips steps 1, 2, 8, 11's Unity Catalog skills and agent registration, and 12, and makes neither of
step 13's two grants (`DEPLOY-SANDBOX`).

Every step can be run again. If a step fails, fix the cause and run the whole script again.

To check the deploy, open the UI App, or run `scripts/test.sh integration` from your checkout. It
runs the compiler smoke and every example notebook against the workspace `databricks.local.yml` names,
as one-time serverless runs. `deploy.sh` never runs it.

## Uninstall

```bash
scripts/deploy/uninstall.sh          # prints what it removes, and changes nothing
scripts/deploy/uninstall.sh --yes    # removes it
```

It removes any environment tags an earlier release put on `uc_catalog`, the published skills and notebooks, the base
environment, and every bundle resource: the Apps, the Job, the Volumes, and the schemas with their tags and every
table in them, the run log and kept results included (`DEPLOY-UNINSTALL`). It
keeps `uc_catalog`. A shared deploy also made objects it leaves in place, and it names them: the Unity Catalog skills
and MCP Service, the agent's connection and account OAuth integration, the maintenance service principal, and the tag
policies, including `cql_databricks_environment_version` from an earlier release.

## Load synthetic data

Optional. The deploy loads the synthetic population small, about 1,000 patients per example measure, as the
default environment (`synthetic-population-small`). A large synthesized population with expected results per patient
is an environment of its own, as schemas prefixed `large_` in a catalog its builder names (`DATA-SYNTH-LARGE`). It is generated outside
this repository and landed through the shipped sources' population lander.

## Proxies and mirrors

Set these on the machine you deploy from. None of them goes in `databricks.local.yml`.

| What | Fetched from | To use a mirror or proxy |
|---|---|---|
| The release, for a checkout of a release tag | GitHub Releases | Set `HTTPS_PROXY`, or set `CQL_DATABRICKS_RELEASE_URL` to a mirror that keeps GitHub's `<base>/<tag>/<file>` layout. Every file is checked against the release's checksums (`DEPLOY-RELEASE-ARTIFACTS`) |
| The Compiler App's three large jars | `CQL_DATABRICKS_MAVEN_URL`, else the workspace's default Maven repository, else Maven Central | Set `CQL_DATABRICKS_MAVEN_URL`, or have a workspace admin set a default Maven repository (Settings, Compute, Default package repositories). Each jar must match the sha256 the release pins |
| The Compiler App's Java runtime | pip, in the App | The `jdk4py` package. The App installs it through the workspace's default Python package repository when an admin configured one (`SVC-PACKAGING`) |
| Building a release from source: JVM dependencies | Maven Central | Set `mavenRepoUrl=<url>` in `~/.gradle/gradle.properties`, or pass `-PmavenRepoUrl=<url>`. A mirror that needs auth reads `MAVEN_REPO_USER` and `MAVEN_REPO_TOKEN`. A proxy goes in the same file: `systemProp.https.proxyHost` and `systemProp.https.proxyPort` |
| Building a release from source: the UI App's packages | npm | npm's own `registry` and `https-proxy` settings |
| Python packages | PyPI | Set `HTTPS_PROXY`. For a PyPI mirror, set pip's `PIP_INDEX_URL` before `scripts/setup.sh` |

If an artifact can't be fetched or uploaded, the deploy stops.

## Redeploy

Run the script again.

The bundle's grants on an environment schema are that schema's whole grant list: a grant you make on one by hand is
revoked by the next deploy. Put it in `databricks.yml` instead. A schema that existed before the bundle managed it, from
an earlier deploy, is bound to the bundle once: `databricks bundle deployment bind environment_<schema>
<uc_catalog>.<schema>`. Also redeploy after loading a new schema into a catalog that holds Specification Explorer results
too: in that case the Apps are granted schema by schema, so they don't see a new schema until
`scripts/deploy/grant-app-access.sh` runs again.

## Make a release

Genie Code and the notebook cells install the newest release, from
`releases/latest/download/cql-databricks-installer.tar.gz`. The terminal install in `INSTALL.md` checks out the newest
release tag, and a checkout of a release tag deploys that release (`DEPLOY-RELEASE-ARTIFACTS`). So a change merged to
`main` reaches these users only with the next release.

Make one when a merged change matters to users. Make one in the same sitting as any change to `install()`, its answers,
or the cells in `INSTALL.md`: Genie Code reads `INSTALL.md` from `main` but installs the newest release, so the two must
agree. Raise the patch number for fixes (`v0.1.2`) and the minor number for features (`v0.2.0`). Add `rc1` to test a
branch first (`v0.2.0rc1`): that makes a GitHub pre-release, which `releases/latest/` skips.

From a clean checkout, with the repository venv (`scripts/setup.sh`), what `scripts/release/build.sh` needs (JDK 17,
Node 22 or later, Python 3.11) and the GitHub CLI signed in with an account that can create releases here:

```bash
git fetch origin
git tag -a v0.1.2 -m "v0.1.2" origin/main
git push origin v0.1.2
git checkout v0.1.2
scripts/release/publish.sh v0.1.2
```

`scripts/release/publish.sh` refuses before it builds anything unless the checkout is exactly the tag with no changes
to tracked files and no GitHub Release for the tag exists yet. It builds the release and the installer, publishes them
to the tag's GitHub Release with `SHA256SUMS`, and fetches the release back to check every file. It ends by naming the
release `releases/latest/` points to. The release workflow, `.github/workflows/release.yml`, runs the same script on a
tag push when GitHub Actions is on for the repository, and then adds a build attestation. A release made from a laptop
has no attestation.

An install updates to the newest release when its user runs `install(...)` again with the same answers.

## The agent in Genie One

Genie One calls only MCP servers connected through Unity Gateway. The deploy connects the agent App per user, so
each tool call runs as the person asking (`SEC-OBO`):

1. A Unity Catalog HTTP connection to the App's `/mcp`. Each user signs in to it once, as themselves. The first
   deploy names it `mcp_cql_databricks_<workspace id>`. A redeploy keeps the connection the MCP Service is bound
   to, whatever its name, because that is the one users have signed in to.
2. An MCP Service, `<agent_skills_schema>.cql_databricks`, over that connection. `agent_users_group` gets
   `EXECUTE` on it, never `USE CONNECTION`.
3. The UC skills `population_question`, `what_if`, `explain_cql`, `cql_authoring`, `import_quality_measures` and
   `clinical_explain`, in the same schema. `agent_users_group` gets `READ VOLUME` on each.

The connection signs users in through an account OAuth app integration, `mcp_cql_databricks_<workspace id>_u2m`.
The workspace offers no dynamic client registration, so the deploy creates the integration through the account
API, and only an account admin may. **The first deploy that connects Genie One is run by an account admin.**
Sign in to the account once, with an account-level CLI profile:

```bash
# AWS. Azure: https://accounts.azuredatabricks.net. GCP: https://accounts.gcp.databricks.com
databricks auth login --host https://accounts.cloud.databricks.com --account-id <account id> --profile <account profile>
```

Set that profile's name as `agent_account_profile` in `databricks.local.yml`. The deploy checks it early and
stops if it can't list the account's OAuth clients. The client's secret goes straight from the account API into
the connection: nobody sees it or stores it.

After that, redeploys need no account admin and no account profile. A redeploy that finds the connection
pointing at the App changes nothing and makes no account call, so changing the agent's code or tools is a normal
deploy. Only a connection that must be created or repointed needs the account admin again: a new workspace, or
an App with a new URL. It gets a new client, and every user signs in again. Without `agent_account_profile`,
the deploy leaves such a connection alone and says Genie One is not connected.

Then each user signs in once: Catalog, External data, Connections, the connection, Sign in. In Genie One they
add the MCP Service as a connector. Genie One shows the tools' results as tables and text; it does not draw MCP
App views.

Unity Gateway can't register a Databricks App as your own MCP server, so the deploy reaches the App through
this HTTP connection instead.

## What it creates

| Resource | Name |
|---|---|
| Compiler App | `cql-databricks-compiler` |
| UI App, which serves the Specification Explorer and the welcome tour | `cql-databricks-ui` |
| MCP App | `mcp-cql-databricks` |
| Skills and MCP Service | Five UC skills and `cql_databricks` in `<agent_skills_schema>`; the same skills in `/Workspace/.assistant/skills` |
| Agent connection | `mcp_cql_databricks_<workspace id>` |
| Runtime schema and Volume | `<uc_catalog>.runtime`, Volume `artifacts` |
| Base environment | "CQL on Databricks" (`workspace-base-environments/cql-on-databricks`), over `cql-databricks-env.yaml` in the Volume |
| Specification Explorer shared schema | `<explorer_catalog>.explorer` |
| Example notebooks | `/Shared/cql_databricks/examples` |

No App uses a database. Data sources, content and results are Unity Catalog tables found by tag.

## Runtime functions

The compiled SQL under the arrays lowering calls `cql_*` runtime functions by name (`SVC-RUNTIME-UDF`). The relational lowering calls none. The deploy registers them as
Unity Catalog Scala functions in `<uc_catalog>.runtime`, through `warehouse_id` (`SVC-RUNTIME-UDF-UC`).
They then resolve on every compute type, including serverless. `scripts/deploy/register-uc-udfs.sh` run on its
own skips registration when `warehouse_id` is empty; `scripts/deploy/deploy.sh` stops instead.
[compiler/runtime/uc](../compiler/runtime/uc/README.md) covers the other ways a session gets them.

## Users

The Apps act as the signed-in user, so users need their own grants. The deploy grants `app_users_group`
`CAN_USE` on the Apps and, in the default environment, `USE CATALOG`, `SELECT` on `data`, `knowledge` and
`results`, `READ VOLUME` on the `files` volumes of `data` and `knowledge`, and `USE SCHEMA` and `CREATE TABLE` on
`draft_results` (`DEPLOY-DEFAULT-ENVIRONMENT`). No user gets
`SELECT` on `draft_results`: each reads only the tables they own (`RUN-CLIENT-DRAFT-RESULTS`). Grant the same group:

| On | Grant | Why |
|---|---|---|
| The SQL warehouse | `CAN_USE` | Every App query runs on it as the user |
| `<uc_catalog>.runtime` | `USE SCHEMA`, `EXECUTE` | The `cql_*` functions the arrays lowering calls |
| Volume `<uc_catalog>.runtime.artifacts` | `READ VOLUME` | Notebooks install the client wheel from it, through the base environment or a `%pip` cell |
| Each other environment's catalog | The same grants the deploy makes in the default one | Its data, value sets, libraries and results |
| `system.ai.genie_one_mcp` | `EXECUTE`, with `USE CATALOG` on `system` and `USE SCHEMA` on `system.ai` | The Genie panel, when `genie_panel` is `true` |

## Official results

An environment's `results` is official: every run reuses what is there, whoever wrote it, after the user's own
results (`RUN-CLIENT-RESULT-OWNERSHIP`). So decide who may write it, and grant `CREATE TABLE` and `MODIFY` on it to
those principals only, typically one service principal that runs your publishing Jobs through
`EnvironmentResolver.official_store` (`RUN-CLIENT-PUBLISHED`). Two rules the client doesn't check:

- A writer of `results` must read the data unfiltered. A result computed through a row filter or column mask is a
  partial result that every reader reuses.
- Put on the result tables the row filters and column masks of the data they derive from, so each reader sees only
  their own rows of a shared result.

## Official knowledge

An environment's `knowledge` tables, `library`, `measure` and `valueset`, are the measures and value sets every run
in it reads by name. Nothing a user runs in CQL on Databricks writes them: there is no Publish, and the measure import
writes into the user's own folder (`DEC-NO-CONTENT-PUBLISHING`, `CONTENT-IMPORT-MEASURES`). The deploy loads the
example measures into the default environment. Beyond that, how content becomes official is your process: decide who
may write `knowledge`, and grant `MODIFY` on its tables to those principals only, typically the one service principal
your own publication workflow runs as. Users keep `SELECT`.

What you write must meet the contract runs read it by:

- The tables' columns are those of `DATA-ENVIRONMENT-LAYOUT`. `valueset` is `(valueset_id, system, code, version)`,
  one row per code.
- `version` is the FHIR `ValueSet.version`, the version a CQL declaration pins with `version '<v>'`. A run reads only
  the pinned version's codes. A value set its CQL declares with no version must hold exactly one version, or every
  run of that CQL fails, naming it (`LANG-VALUESET-VERSION`). Keep several versions of a value set only when the CQL
  that reads it pins one.
- Don't change what a released `(url, version)` holds: release a new version instead. Kept results stay correct
  either way, because a result's identity covers the codes it read (`CLIENT-RESOLVER-IDENTITY`), but reports and
  people cite a measure by its version.

The deploy makes the role and default tags governed where the account allows it (`DEPLOY-ENVIRONMENT-TAG-POLICIES`),
so only the principals it names can make an object part of an environment. The name tag is a plain tag.

Each user consents once to an App's user API scopes. Adding a scope later doesn't prompt again. Until the
user consents again, calls that need the new scope fail. Restarting the App doesn't help. The UI App asks for
`ai-gateway` for the Specification Explorer's Genie panel, so a user who consented before it was added consents again before the panel works.
The agent App asks for `workspace.workspace` so `save_library` can write a draft into the user's folder. A user who reached the agent App directly before it was added consents again before saving works.

## App service principals

Each App has its own service principal. Everything the Apps read, data, knowledge and results, they read as the
signed-in user (`SEC-OBO`, `KNOWLEDGE-LAKE-DIRECT`). No App's principal is granted on an environment. The deploy
grants the UI App's and the agent's principals `USE CATALOG` on `uc_catalog`, because the Apps platform installs
the client wheel from the Volume as them. The bundle grants the UI App's `USE SCHEMA` and `MODIFY` on the
`explorer` schema, where it writes the run log in a shared deploy (`DEPLOY-APP-GRANTS`, `APP-RUN-LOG`). The deploy never grants a catalog-wide `SELECT`, which the draft schema would
inherit, and revokes one an earlier deploy granted. It doesn't grant them `CAN_USE` on the SQL warehouse. Grant it,
unless the warehouse already allows `users`.

`databricks apps get <app> -o json` shows an App's `service_principal_client_id`.

## Run locally

```bash
scripts/setup.sh          # once
scripts/run-app.sh --dev  # compiler, MCP server and the UI App, with hot reload
```

It reads the same `databricks.local.yml`. Calculations run on the configured SQL warehouse. Local-run
settings and secrets go in the optional root `.env` (`.env.example`).

## Tests against a workspace

The conformance suite runs on a local Spark Connect server by default. To point it at a Databricks Spark
Connect endpoint, pass `-Dcqldatabricks.sparkRemote=sc://<host>...` to Gradle
(`compiler/conformance/build.gradle` shows the form).

The scale specs (`FixtureScaleSpec`, `MeasureScaleSpec`) are opt-in. They skip unless
`-Dcqldatabricks.scale=true`. They replicate small test decks on a local server, so their timings are
directional only, not benchmarks.
