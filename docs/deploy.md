# Deploy

Everything deploys as one Asset Bundle, `databricks.yml`, with one command, `scripts/deploy/deploy.sh`. A deploy is one of two kinds, set by the `audience` setting (`DEPLOY-SANDBOX`):

| Kind | For | Needs |
|---|---|---|
| `sandbox` | You alone, to try it. Nothing in it is official | A catalog you own or hold `MANAGE` on, a serverless SQL warehouse, and optionally a name for the sandbox. No admin and no groups |
| `shared` (the default) | The groups you name | A workspace admin, the groups, and an account admin to connect Genie One |

## Sandbox

A sandbox is a deploy for one person. [Getting Started](getting-started.md#install-a-sandbox) installs one and says what it makes. A few more facts matter to whoever runs it:

- **Default Environment:** A sandbox's environment is the default only if no other environment you can see is.
- **Settings File:** `scripts/install.sh` never overwrites a `databricks.local.yml`, and it stops when an answer differs from the file's.
- **Plain Tags:** Its environment tags are plain tags, and its Apps warn about that.
- **Skills:** It publishes the skills to your own Genie Code skills folder.
- **One Deploy per Workspace:** If the workspace already has CQL on Databricks, the check says so.

To share a sandbox later, set `audience: shared` and the group settings below, and deploy again as a workspace admin.

## Before You Start a Shared Deploy

In the workspace:

- **Catalog:** A Unity Catalog catalog for the product, `uc_catalog`. The deploy creates the `runtime` and `explorer` schemas, the default environment's schemas, and a Volume in it, and grants the Apps and users on it. The deployer must own the catalog or hold `MANAGE` on it.
- **Warehouse:** A serverless SQL warehouse.
- **Workspace settings:** Databricks Apps, user authorization for Apps, so the Apps act as the signed-in user (without it the Apps start, and every data request fails), and Unity Gateway. Set `enable_databricks_apps`, `enable_apps_user_authorization` and `enable_unity_gateway` to `true`, and the deploy turns them on, as a workspace admin (`DEPLOY-WORKSPACE-SETTINGS`). Each defaults to `false`, which leaves the setting as it is.
- **Admin rights:** Workspace admin rights for the first deploy, which creates a maintenance service principal.
- **Genie One:** Account admin rights, through an account-level CLI profile, to connect Genie One. The deploy creates the agent's OAuth client in the account ([below](#the-agent-in-genie-one)). Without them, everything else deploys.
- **Skills:** For Genie One to load the agent's skills, "Unity Gateway skills in Genie" is on (Previews page). UC skills are in Beta. `enable_genie_uc_skills: true` turns it on the same way.

On the machine you deploy from:

- **CLI:** The Databricks CLI, signed in with OAuth: `databricks auth login --profile <profile>`.
- **Toolchain:** The Databricks CLI and the root venv from `scripts/setup.sh` (Python 3.12). A clean checkout of a release tag deploys that tag's published release (`DEPLOY-RELEASE-ARTIFACTS`). Any other checkout builds the release from source first, which also needs `python3.11`, JDK 17 and Node 22 or later.
- **Network:** Internet access to Maven Central, GitHub, npm, and PyPI for the build. The Apps install their Python packages from PyPI when they start. Behind a proxy or a mirror, see [Proxies and Mirrors](#proxies-and-mirrors).

## Configure

Both kinds of deploy read their settings from `databricks.local.yml`, which is gitignored. `scripts/deploy/deploy.sh` stops if a setting the deploy's kind requires is empty, and it stops a sandbox on any setting that would grant someone else access. `databricks.yml` holds no workspace settings. Never commit host names, profiles, or tokens.

For a sandbox, let the installer write the file: `scripts/install.sh` (or `install()` in a notebook) asks for the catalog, the sandbox's name, and the warehouse, checks them, writes the sandbox's settings, and runs the deploy ([Getting Started](getting-started.md#install-a-sandbox)). For a shared deploy, copy the template and fill it in:

```bash
cp databricks.local.yml.example databricks.local.yml
```

### Settings for Both Kinds

| Setting | What it is |
|---|---|
| `audience` | `sandbox` or `shared`, `shared` by default (`DEPLOY-SANDBOX`). The deploy writes it into each App as `CQL_DATABRICKS_DEPLOYMENT`, and a shared deploy's Apps refuse environments while the role and default tags aren't governed |
| `workspace.host`, `workspace.profile` | The workspace and the CLI profile. Scripts read the profile from here |
| `uc_catalog` | The catalog for the runtime schema and the Volume. The deploy builds the default environment in it: its schemas, the example measures and patients, and its tags (`DEPLOY-DEFAULT-ENVIRONMENT`). Required |
| `warehouse_id` | The serverless SQL warehouse. The Apps run on it. Required |
| `explorer_catalog` | Optional. The catalog of the Explorer's `explorer` schema, which holds the run log (`APP-RUN-LOG`). Defaults to `uc_catalog` |
| `default_base_environment` | Optional, `false` by default. `true` makes the "CQL on Databricks" base environment the workspace default for new serverless notebooks, for every user in the workspace (`DEPLOY-BASE-ENVIRONMENT`). `false` leaves the default as it is, and users pick the base environment in a notebook's Environment pane |
| `genie_panel` | Optional, `false` by default. `true` sets up the Explorer's Genie panel, which shows Genie One's own view as the signed-in user (`APP-GENIE-PANEL`). The deploy first checks that you can open an MCP Apps session with Genie One, and stops if you can't. With `false`, the panel is off, and the Explorer shows a notice in its place (`DEPLOY-WITHOUT-ADMIN`) |
| `enable_databricks_apps`, `enable_apps_user_authorization`, `enable_unity_gateway`, `enable_genie_uc_skills` | Optional, each `false` by default, which leaves the workspace setting as it is. `true` turns that workspace setting on, which only a workspace admin can do (`DEPLOY-WORKSPACE-SETTINGS`) |

### Settings for a Sandbox

The installer writes all of these, and `deploy.sh` stops when one differs from the value below (`DEPLOY-SANDBOX`).

| Setting | Value in a sandbox |
|---|---|
| `audience` | `sandbox` |
| `sandbox_name` | Optional. The sandbox's name, which isolates it from other installs in the catalog: lower-case letters, digits, and underscores, starting with a letter. Empty for a sandbox that uses the plain schema names, which the preflight checks are free or yours |
| `schema_prefix` | `<sandbox_name>_`, the start of every schema the deploy makes, or empty when the sandbox has no name |
| `environment_readers`, `run_log_readers` | You, the deployer. The default environment's and the run log's Unity Catalog grants go to you alone |
| `maintenance_run_as` | `{user_name: <you>}`, so the maintenance Job runs as you, because a sandbox creates no service principal |

A sandbox stops the deploy if any of `app_users_group`, `workspace_users_group`, `run_log_readers_group`, `agent_users_group`, `agent_account_profile`, or `admins` is set, since each would grant someone else access or add an admin. It ignores `agent_skills_schema`, because it publishes the skills only to your own Genie Code folder.

### Settings for a Shared Deploy

A shared deploy leaves `sandbox_name` and `schema_prefix` empty and stops if either is set. `environment_readers` and `run_log_readers` default to `app_users_group` and `run_log_readers_group`, and the maintenance Job runs as the maintenance service principal the first deploy creates.

| Setting | What it is |
|---|---|
| `app_users_group` | The account group allowed to use the Apps. It gets read access to the default environment and `CREATE TABLE` on its draft schema, `draft_results`. Unity Catalog grants take account groups only, so a workspace-local group such as `users` fails the deploy. Required |
| `workspace_users_group` | The workspace group that may read the workspace skills folder Genie Code loads, such as the workspace's `users`. A workspace folder takes workspace groups, whereas Unity Catalog takes account groups only, so one group can't serve both. Required |
| `run_log_readers_group` | The account group allowed to read the Explorer run log. Required |
| `agent_skills_schema` | The `catalog.schema` for the agent's Unity Catalog skills and its MCP Service. Created if missing. Required |
| `agent_users_group` | The account group that may use the agent from Genie One. Unity Catalog grants take account groups only, so `app_users_group` may not do. Required |
| `agent_account_profile` | Optional. An account admin's account-level CLI profile, which the deploy uses to create the agent's OAuth client ([below](#the-agent-in-genie-one)). It's needed only to create or repoint the agent's Genie One connection |
| `admins` | Optional, empty by default. The project's admins besides you: users by email, service principals by application ID, or groups, as a list. Every deploy adds each to the workspace and its `admins` group (`DEPLOY-PROJECT-ADMINS`), and lets each assign the environment tags (`DEPLOY-ENVIRONMENT-TAG-POLICIES`). A group must already be in the workspace, or the deploy fails |

## Content

The deploy builds the default environment, `synthetic-population`, in `uc_catalog` and loads its content itself. The example measures, their libraries and value sets go into its `knowledge` tables. The example patients are stored once, as normalized tables in `data_model`, and `data` holds one materialized view per FHIR type that rebuilds them as one row per resource with each resource nested in one column (`DEPLOY-DEFAULT-ENVIRONMENT`, `DEPLOY-DATA-MODEL`, `CONTENT-EXAMPLE-PRELOAD`, `DATA-SYNTH-EXAMPLE`). Nothing needs importing first. The population is about 1,000 patients per example measure. To import other measures, ask Genie Code or Genie One. The deploy publishes the agent's `import-quality-measures` skill for that (`CONTENT-IMPORT-SKILL`).

The deploy fails if any view differs from the pre-shredded FHIR it was built from, rows or column types. `data_model` has no environment tag, and readers get `SELECT` on it, so the same tables serve analytics. The [Data Model](data-model.md) explains the tables and the check.

The deploy's own loader lives in `scripts/deploy/shipped_sources`, which the deploy runs and never ships to the Volume (`DEPLOY-SHIPPED-SOURCES`):

- **Example content:** `knowledge_tables.py` is the only writer of an environment's `knowledge` tables. It writes the example measures only after the client's import check, `cql_databricks.data_bindings.measure_import.check_import`, accepts them (`CONTENT-IMPORT-MEASURES`). Users import measures into a folder of their own with the client's `import_measures`, through the `import-quality-measures` skill (`CONTENT-IMPORT-SKILL`). Nothing they run writes `knowledge` (`DEC-NO-CONTENT-PUBLISHING`).
- **Populations:** `population.py` reshapes a FHIR bulk-data population to the data contract, `patient_id` and `resource`, a typed `STRUCT` from `resource-schemas.json` (`CONTENT-IMPORTER-FHIR-SCHEMAS`, `BIND-CONTRACT`). The example patients come from `examples/data`, and `sources.py` names the environment.
- **Change log:** `change_data_log.py` is the example change log that ships with the sources (`DATA-CHANGE-LOG`).
- **Data model:** `data_model.py` stores the reshaped patients as the generated model's tables in `data_model`, from the files in `data_model/`, and builds the views in `data` over them (`DEPLOY-DATA-MODEL`).

The repository ships no official measure content and no list of measures. Everything in `examples/` is written for this repository. The measure tables and how they load are in the [data-bindings README](../compiler/client/src/cql_databricks/data_bindings/README.md#importing-measures).

An environment is the schemas and tables tagged with its name, each with a role (`CLIENT-ENVIRONMENT`, [client README](../compiler/client/README.md#environments)). The deploy tags each environment's 4 schemas, and makes it the default only if no other environment the deployer can see is the default already. To add an environment over your own data, tag your data tables, or a schema of views, `cql_databricks_role = data`, a schema of knowledge tables `knowledge`, and one schema each `draft` and `official`, all with one `cql_databricks_environment` name. In a shared deploy only you and `admins` can assign these tags. The role policy allows `data`, `knowledge`, `draft`, and `official`, the default policy allows only `true`, and the name tag stays a plain tag (`DEPLOY-ENVIRONMENT-TAG-POLICIES`). Each example measure has an authored FHIR `Measure` with its scoring, populations, and improvement notation. Its value sets use codes from ICD-10-CM, ICD-10-PCS, HCPCS Level II, RxNorm, CVX, the Source of Payment Typology, HL7 terminology, LOINC, and SNOMED CT under their licenses, which `NOTICE.md` attributes, or local codes, and no value set uses CPT. The compiler's conformance corpus keeps its own copies of the example CQL, value sets and FHIRHelpers, changed in lock step by hand, and its own patients and answer keys. The small population has no expected results. An earlier release tagged `uc_catalog` itself. The deploy tags the schemas first, then removes those catalog tags, and keeps the schema names, so results kept before stay reusable.

## Deploy

```bash
scripts/deploy/deploy.sh -t default       # the target in databricks.local.yml; -p <profile> overrides its profile
```

The same script deploys both kinds. The sandbox installer runs these steps for you, and `deploy.sh` deploys a sandbox directly from a `databricks.local.yml` that already holds the sandbox's settings. It runs from any directory and stops on an unknown argument. In order, it adds the `admins`, creates, or reuses the maintenance service principal (`RUN-CLIENT-MAINTENANCE`), builds and stages each App, deploys the bundle, uploads the artifacts and publishes the base environment, grants the Apps their access, creates the run log, publishes the example notebooks and the skills (`DEPLOY-AGENT-SKILLS`), registers the agent under Unity Gateway (`DEPLOY-AGENT-REGISTRATION`), starts the Apps, makes the environment tags governed, and fills the default environment and then the relational one. Each step is a script under `scripts/deploy/`.

Before anything is built, the preflight checks, reading only, that the deploy can succeed: Databricks Apps and user authorization for Apps are on, the warehouse is a serverless one you can use and not `REALTIME`, and the catalog has no `cql_databricks_environment` tag other than the earlier layout this deploy removes (`DEPLOY-PREFLIGHT`).

A sandbox skips the project-admin step, the maintenance principal, the run log grants, the Unity Catalog skills and agent registration, the tag policies, and the grants at the end of the environments' step (`DEPLOY-SANDBOX`).

After the Apps start, the deploy checks that each App acts as the signed-in user (`DEPLOY-APP-USER-AUTHORIZATION`). It ends by running the example measure `HypertensionBPControl` as you, and prints its counts, the time it took and the link to the welcome tour in the Explorer App (`DEPLOY-FIRST-RUN`, `APP-WELCOME`).

The script can run again. If a step fails, fix the cause and run the script again.

The bundle's `Job` for the Explorer, `cql-databricks-explorer-maintenance`, runs as the maintenance principal. Its daily schedule deploys paused. Unpause it after one run has been checked on the workspace.

## Redeploy

Run the script again.

### Bundle Grants Replace Hand Grants

The bundle's grants on an environment schema are that schema's whole grant list, so a grant you make on one by hand is revoked by the next deploy. Put it in `databricks.yml` instead. A schema that existed before the bundle managed it, from an earlier deploy, is bound to the bundle once:

```bash
databricks bundle deployment bind environment_<role> <uc_catalog>.<schema>
```

### Upgrading From an Earlier Release

An earlier release named the default environment `synthetic-population-small` and stored the example patients as one table per FHIR type in `data`. This release names it `synthetic-population` and keeps its schemas, `data`, `knowledge`, `results`, and `draft_results`, so kept official results and users' draft results stay (`DEPLOY-DEFAULT-ENVIRONMENT`). The deploy drops each table in `data` that a view takes the name of, and builds the view in its place (`DEPLOY-DATA-MODEL`). It logs the reload in the change log, so each result computes again for the periods it covers. Environments are found by their tags, so the Apps and notebooks find the environment without a change, but a notebook that names `synthetic-population-small` must name `synthetic-population` instead.

A deploy that the bundle asks to delete schemas it no longer declares stops first, because a schema is deleted with every table in it. Deploy once with `--auto-approve` to allow it:

```bash
scripts/deploy/deploy.sh -t default --auto-approve
```

Also redeploy after loading a new schema into a catalog that holds Explorer results too. In that case the Apps are granted schema by schema, so they don't see a new schema until `scripts/deploy/grant-app-access.sh` runs again.

## Uninstall

```bash
scripts/deploy/uninstall.sh          # prints what it removes, and changes nothing
scripts/deploy/uninstall.sh --yes    # removes it
```

It stops before removing a base environment that is the workspace default. It removes any environment tags an earlier release put on `uc_catalog`, the published skills and notebooks, the base environment, and every bundle resource: the Apps, the Job, the Volumes, and the schemas with their tags and every table in them, the run log and kept results included (`DEPLOY-UNINSTALL`). In a shared deploy it first removes the agent's objects that are there: the MCP Service, the Unity Catalog skills, `agent_skills_schema` once nothing else is left in it, and the connection the MCP Service is bound to. A metastore can hold another workspace's agent connection, so the uninstall removes a connection only when it points at this deploy's agent App. Removing the connection's account OAuth integration needs `agent_account_profile` set to an account admin's profile, as creating it did. Without one, the integration stays, and the uninstall says so. It keeps `uc_catalog`, and it lists what else it leaves: the maintenance service principal, the project's admins, and the tag policies, including `cql_databricks_environment_version` from an earlier release, since they may serve other deploys.

## Proxies and Mirrors

Set these on the machine you deploy from. None of them goes in `databricks.local.yml`.

| What | Fetched from | To use a mirror or proxy |
|---|---|---|
| The release, for a checkout of a release tag | GitHub Releases | Set `HTTPS_PROXY`, or set `CQL_DATABRICKS_RELEASE_URL` to a mirror that keeps GitHub's `<base>/<tag>/<file>` layout. Every file is checked against the release's checksums (`DEPLOY-RELEASE-ARTIFACTS`) |
| The Compiler App's three large jars | `CQL_DATABRICKS_MAVEN_URL`, else the workspace's default Maven repository, else Maven Central | Set `CQL_DATABRICKS_MAVEN_URL`, or have a workspace admin set a default Maven repository (Settings, Compute, Default package repositories). Each jar must match the sha256 the release pins |
| The Compiler App's Java runtime | pip, in the App | The `jdk4py` package. The App installs it through the workspace's default Python package repository when an admin configured one (`SVC-PACKAGING`) |
| Building a release from source: JVM dependencies | Maven Central | Set `mavenRepoUrl=<url>` in `~/.gradle/gradle.properties`, or pass `-PmavenRepoUrl=<url>`. A mirror that needs auth reads `MAVEN_REPO_USER` and `MAVEN_REPO_TOKEN`. A proxy goes in the same file: `systemProp.https.proxyHost` and `systemProp.https.proxyPort` |
| Building a release from source: the Explorer's web packages | npm | npm's own `registry` and `https-proxy` settings |
| Python packages | PyPI | Set `HTTPS_PROXY`. For a PyPI mirror, set pip's `PIP_INDEX_URL` before `scripts/setup.sh` |

If an artifact can't be fetched or uploaded, the deploy stops.

## Make a Release

Genie Code and the notebook cells install the newest release, from `releases/latest/download/cql-databricks-installer.tar.gz`. The terminal install in `INSTALL.md` checks out the newest release tag, and a checkout of a release tag deploys that release (`DEPLOY-RELEASE-ARTIFACTS`). So a change merged to `main` reaches these users only with the next release.

A tag whose version is a PEP 440 pre-release, such as `v0.4.0rc1`, is published as a GitHub pre-release, which `releases/latest/` skips, so a branch can be tested in a workspace first. CI builds the release on every pull request. `scripts/release/prepare.sh`, the deploy's first step, fetches the published release for a checkout of a release tag with no changes to tracked files, and builds one for any other checkout.

Make one when a merged change matters to users. Make one in the same sitting as any change to `install()`, its answers, or the cells in `INSTALL.md`: Genie Code reads `INSTALL.md` from `main` but installs the newest release, so the two must agree. Raise the patch number for fixes (`v0.1.2`) and the minor number for features (`v0.2.0`).

From a clean checkout, with the repository venv (`scripts/setup.sh`), what `scripts/release/build.sh` needs (JDK 17, Node 22 or later, Python 3.11) and the GitHub CLI signed in with an account that can create releases here:

```bash
git fetch origin
git tag -a v0.1.2 -m "v0.1.2" origin/main
git push origin v0.1.2
git checkout v0.1.2
scripts/release/publish.sh v0.1.2
```

`scripts/release/publish.sh` refuses before it builds anything unless the checkout is exactly the tag with no changes to tracked files and no GitHub Release for the tag exists yet. It builds the release and the installer, publishes them to the tag's GitHub Release with `SHA256SUMS`, and fetches the release back to check every file. It ends by naming the release `releases/latest/` points to. The release workflow, `.github/workflows/release.yml`, runs the same script on a tag push when GitHub Actions is on for the repository, and then adds a build attestation. A release made from a laptop has no attestation.

An install updates to the newest release when its user runs `install(...)` again with the same answers.

The examples folder, `/Shared/cql_databricks/examples`, holds only what the deploy published: the index, the notebooks, the index's masthead and `measures/`. The deploy creates no Job for the notebooks, and the integration tests run them once.

## The Agent in Genie One

Genie One calls only MCP servers connected through Unity Gateway. The deploy connects the agent App per user, so each tool call runs as the person asking (`SEC-OBO`):

1. A Unity Catalog HTTP connection to the App's `/mcp`. Each user signs in to it once, as themselves. The first deploy names it `mcp_cql_databricks_<workspace id>`. A redeploy keeps the connection the MCP Service is bound to, whatever its name, because that is the one users have signed in to.
2. An MCP Service, `<agent_skills_schema>.cql_databricks`, over that connection. `agent_users_group` gets `EXECUTE` on it, never `USE CONNECTION`.
3. The 7 skills, `population_question`, `what_if`, `explain_cql`, `cql_authoring`, `import_quality_measures`, `clinical_explain` and `measure_job`, in the same schema. `agent_users_group` gets `READ VOLUME` on each.

The deploy publishes every skill in `agent/skills/`, `clinical-explain` included, in two places: as a Unity Catalog skill for Genie One, and to `/Workspace/.assistant/skills/` for Genie Code, which reads no Unity Catalog skills. Only a workspace admin can create that folder, so another deployer gets `/Shared/cql_databricks/skills` and a warning. A sandbox publishes only to the deployer's own `/Users/<deployer>/.assistant/skills/`.

The connection signs users in through an account OAuth app integration, `mcp_cql_databricks_<workspace id>_u2m`. The workspace offers no dynamic client registration, so the deploy creates the integration through the account API, and only an account admin may. **The first deploy that connects Genie One is run by an account admin.** Sign in to the account once, with an account-level CLI profile:

```bash
# AWS. Azure: https://accounts.azuredatabricks.net. GCP: https://accounts.gcp.databricks.com
databricks auth login --host https://accounts.cloud.databricks.com --account-id <account id> --profile <account profile>
```

Set that profile's name as `agent_account_profile` in `databricks.local.yml`. The deploy checks it early and stops if it can't list the account's OAuth clients. The client's secret goes straight from the account API into the connection: nobody sees it or stores it.

After that, redeploys need no account admin and no account profile. A redeploy that finds the connection pointing at the App changes nothing and makes no account call, so changing the agent's code or tools is a normal deploy. Only a connection that must be created or repointed needs the account admin again: a new workspace, or an App with a new URL. It gets a new client, and every user signs in again. Without `agent_account_profile`, the deploy leaves such a connection alone and says Genie One is not connected.

Then each user signs in once: Catalog, External data, Connections, the connection, Sign in. In Genie One they add the MCP Service as a connector. Genie One shows the tools' results as tables and text. It does not draw MCP App views.

Unity Gateway can't register a Databricks App as your own MCP server, so the deploy reaches the App through this HTTP connection instead.

## What It Creates

| Resource | Name |
|---|---|
| Compiler App | `cql-databricks-compiler` |
| Explorer App, which serves the Explorer: the Specification and the welcome tour | `cql-databricks-explorer` |
| MCP App | `mcp-cql-databricks` |
| Skills and MCP Service | 7 UC skills and `cql_databricks` in `<agent_skills_schema>`, and the same 7 skills in `/Workspace/.assistant/skills` |
| Agent connection | `mcp_cql_databricks_<workspace id>` |
| Runtime schema and Volume | `<uc_catalog>.runtime`, Volume `artifacts` |
| Base environment | "CQL on Databricks" (`workspace-base-environments/cql-on-databricks`), over `cql-databricks-env.yaml` in the Volume |
| Explorer shared schema | `<explorer_catalog>.explorer` |
| Example notebooks | `/Shared/cql_databricks/examples` |

No App uses a database. Data sources, content, and results are Unity Catalog tables found by tag.

## Grants

### Users

The Apps act as the signed-in user, so users need their own grants. The deploy grants `app_users_group` `CAN_USE` on the Apps and, in the default environment, `USE CATALOG`, `SELECT` on `data`, `data_model`, `knowledge`, and `results`, `READ VOLUME` on the `files` volumes of `data` and `knowledge`, and `USE SCHEMA` and `CREATE TABLE` on `draft_results` (`DEPLOY-DEFAULT-ENVIRONMENT`, `DEPLOY-DATA-MODEL`). No user gets `SELECT` on a draft schema: each reads only the tables they own (`RUN-CLIENT-DRAFT-RESULTS`). Grant the same group:

| On | Grant | Why |
|---|---|---|
| The SQL warehouse | `CAN_USE` | Every App query runs on it as the user |
| `<uc_catalog>.runtime` | `USE SCHEMA` | Reaching the `artifacts` Volume |
| Volume `<uc_catalog>.runtime.artifacts` | `READ VOLUME` | Notebooks install the client wheel from it, through the base environment or a `%pip` cell |
| Each other environment's catalog | The same grants the deploy makes in the default one | Its data, value sets, libraries, and results |
| `system.ai.genie_one_mcp` | `EXECUTE`, with `USE CATALOG` on `system` and `USE SCHEMA` on `system.ai` | The Genie panel, when `genie_panel` is `true` |

### App Service Principals

Each App has its own service principal. Everything the Apps read, data, knowledge, and results, they read as the signed-in user (`SEC-OBO`, `KNOWLEDGE-LAKE-DIRECT`). No App's principal is granted on an environment. The deploy grants the Explorer App's and the agent's principals `USE CATALOG` on `uc_catalog`, because the Apps platform installs the client wheel from the Volume as them. The bundle grants the Explorer App's `USE SCHEMA` and `MODIFY` on the `explorer` schema, where it writes the run log in a shared deploy (`DEPLOY-APP-GRANTS`, `APP-RUN-LOG`). The bundle creates the Explorer App and the agent App one after the other, since created together, their two writes to the compiler App's permissions conflict and leave one App unrecoverable. The deploy never grants a catalog-wide `SELECT`, which the draft schema would inherit, and it revokes one an earlier deploy granted. It doesn't grant the Apps' principals `CAN_USE` on the SQL warehouse. Grant it yourself, unless the warehouse already allows `users`.

`databricks apps get <app> -o json` shows an App's `service_principal_client_id`.

### Official Results

An environment's `results` is official: every run reuses what is there, whoever wrote it, after the user's own results (`RUN-CLIENT-RESULT-OWNERSHIP`). So decide who may write it, and grant `CREATE TABLE` and `MODIFY` on it to those principals only, typically one service principal that runs your publishing Jobs through `EnvironmentResolver.official_store` (`RUN-CLIENT-PUBLISHED`). Two rules the client doesn't check:

- **Unfiltered reads:** A writer of `results` must read the data unfiltered. A result computed through a row filter or column mask is a partial result that every reader reuses.
- **Row filters on results:** Put on the result tables the row filters and column masks of the data they derive from, so each reader sees only their own rows of a shared result.

### Official Knowledge

An environment's `knowledge` tables, `library`, `measure`, and `valueset`, are the measures and value sets every run in it reads by name. Nothing a user runs in CQL on Databricks writes them. There is no Publish, and the measure import writes into the user's own folder (`DEC-NO-CONTENT-PUBLISHING`, `CONTENT-IMPORT-MEASURES`). The deploy loads the example measures into the default environment. Beyond that, how content becomes official is your process: decide who may write `knowledge`, and grant `MODIFY` on its tables to those principals only, typically the one service principal your own publication workflow runs as. Users keep `SELECT`.

What you write must meet the contract that runs read it by:

- **Columns:** The tables' columns are those of `DATA-ENVIRONMENT-LAYOUT`. `valueset` is `(valueset_id, system, code, version)`, one row per code.
- **Versions:** `version` is the FHIR `ValueSet.version`, the version a CQL declaration pins with `version '<v>'`. A run reads only the pinned version's codes. A value set its CQL declares with no version must hold exactly one version, or every run of that CQL fails, naming it (`LANG-VALUESET-VERSION`). Keep several versions of a value set only when the CQL that reads it pins one.
- **Released versions:** Don't change what a released `(url, version)` holds. Release a new version instead. Kept results stay correct either way, because a result's identity covers the codes it read (`CLIENT-RESOLVER-IDENTITY`), but reports and people cite a measure by its version.

The deploy makes the role and default tags governed where the account allows it (`DEPLOY-ENVIRONMENT-TAG-POLICIES`), so only the principals it allows can make an object part of an environment. The name tag is a plain tag.

Each user consents once to an App's user API scopes. Adding a scope later doesn't prompt again. Until the user consents again, calls that need the new scope fail. Restarting the App doesn't help. The Explorer App asks for `ai-gateway` for the Explorer's Genie panel, so a user who consented before it was added consents again before the panel works. The agent App asks for `workspace.workspace` so `save_library` can write a draft into the user's folder. A user who reached the agent App directly before it was added consents again before saving works.

## Tests Against a Workspace

Two live tests need a deployed workspace. They are the only tests in the repository that do:

| Test | What it proves |
|---|---|
| `test_deployed_compiler_smoke.py` | The minimal case. Client to the deployed Compiler Service App to emitted SQL to local Spark, asserting `1 + 1 = 2`. If this fails, nothing below it can pass |
| `examples/tests/test_examples_run.py` | The full cases. Submits every notebook in `examples/` as a serverless job run and asserts each exits `{"ok": true}`. It stops the examples from rotting |

They sit under `examples/` because the examples are the exemplar of a working deployment: the smoke test is the floor, and the notebooks are the ladder. Both skip cleanly without a configured workspace, so they never break a hermetic run. A skipped test fails the integration run.

```bash
scripts/test.sh integration
```

It reads the profile from `databricks.local.yml`, resolves the runtime Volume, the compiler App's URL and a token, and sets the variables both tests read. `deploy.sh` never runs it. The tests are deliberately not part of `./gradlew checkAll`, which is hermetic: no secrets, no workspace, and it runs on a fork.

The conformance suite runs on a local Spark Connect server by default. To point it at a Databricks Spark Connect endpoint, pass `-Dcqldatabricks.sparkRemote=sc://<host>...` to Gradle (`compiler/conformance/build.gradle` shows the form).

The scale specs (`FixtureScaleSpec`, `MeasureScaleSpec`) are opt-in. They skip unless `-Dcqldatabricks.scale=true`. They replicate small test decks on a local server, so their timings are directional only, not benchmarks.
