# Requirements

Requirements that span features. Each feature's own requirements are in its registry:

| Feature | Registry |
|---|---|
| compiler, including the client | [`compiler/docs/requirements.md`](../compiler/docs/requirements.md) |
| explorer, including its App and every module | [`explorer/docs/requirements.md`](../explorer/docs/requirements.md) |
| agent | [`agent/docs/requirements.md`](../agent/docs/requirements.md) |

A requirement lives in the registry of the one feature that implements it. One that two or more features implement, or that no feature owns (the product, process, hosting, and deploy, identity), lives here. An ID is defined in exactly one registry. Each ID is stable and cited from code (`PROC-CITE-REQ`). A requirement that stops being true is deleted, with every citation of it (`PROC-CURRENT-DEFINITION`).

## Product

What the product is for and who it serves.

| ID | Requirement |
|---|---|
| `APP-AUDIENCE` | The primary user is a non-technical clinical user. The experience is low-code and no-code, never an IDE, and engineer artifacts stay out of the clinical path. |
| `APP-CLINICAL-BOUNDARY` | Databricks provides the mechanics of trust and radical transparency. Clinical authority stays with standards bodies, customer staff and publishers. |
| `APP-COMMODITIZE` | The competitor is the incumbent specialized stack, not another tool. The accelerator collapses that stack onto Databricks, and ergonomic sharing amplifies it. |
| `APP-ERGONOMICS` | The path from connected data to an installed pack, a computed result and stepping into a patient must be rapid, ergonomic, convenient, and effective on owned compute. |
| `APP-FOCUS` | Executing measures against customer data and mapping that data into pipelines are the primary value. Authoring is secondary and local, and making content official in an environment is the implementer's process (`DEC-NO-CONTENT-PUBLISHING`). |
| `APP-PLUGGABLE-CLINICAL` | Clinical judgment enters as pluggable, governed, versioned, and attributed content, authored by clinicians and publishers, including AI authoring instructions that steer NL guidance. |

## Process and Repository Structure

How work in this repository is done and how it is laid out. Sources are relative to this folder.

| ID | Requirement | Source |
|---|---|---|
| `BUILD-FEATURE-BOUNDARIES` | Each feature states what it owns, what it does not own, and its interface. Dependencies go one way, HTTP counts, and the common library `cql_databricks_common` is its own distribution at `common/`. | architecture.md |
| `BUILD-TAXONOMY` | A feature is a functional unit with its own scope, interface, docs, and requirements. A component is a build unit inside a feature. There is no product level. | architecture.md |
| `PROC-CITE-REQ` | Every change cites the requirement IDs it realizes in code, commits, pull requests and tests. | ../CONTRIBUTING.md |
| `PROC-CURRENT-DEFINITION` | A requirement's text is its whole current definition, rewritten in place when it changes. A requirement that stops being true is deleted, with every citation of it, in the same change. | ../CONTRIBUTING.md |
| `PROC-DESCRIPTIVE-ID` | Every referenceable label is a descriptive mnemonic, never a bare sequence number. Sequence goes in an explicit `after` column. | ../CONTRIBUTING.md |
| `PROC-NO-ID-IN-UI` | No text a user reads in the product shows a requirement ID, including rendered text, labels, tooltips, and messages. A test scans the Explorer's web source, comments removed, for any registered ID. | ../CONTRIBUTING.md |
| `PROC-DRY` | Every piece of knowledge has one authoritative representation, and callers reference it rather than restate it. | ../CONTRIBUTING.md |
| `PROC-SOLID` | Each module has a single responsibility, extension goes through seams rather than edits, providers are substitutable, and interfaces stay minimal. | ../CONTRIBUTING.md |
| `PROC-TDD` | Each new kernel primitive ships with operator-level tests and desugaring or lowering tests before it is done. | ../CONTRIBUTING.md |

## Services, Hosting, and Deploy

The Apps, the bundle, packaging, and local runs.

| ID | Requirement |
|---|---|
| `APP-LOCAL-FIRST` | The Explorer builds and validates locally first. The compiler and notebook track deploy through Databricks, since measuring against Unity Catalog data requires the platform. |
| `APP-PER-FEATURE` | The compiler, the agent and the Explorer each have their own App, which serves requests as the signed-in user with its own identity and persisted state, so they scale independently. The Explorer App serves every module of the Explorer, which is everything people open in a browser (`APP-EXPLORER-HOST`). |
| `APP-PLANES` | Three separated planes: Presentation (a React and TypeScript SPA with a Python and FastAPI backend-for-frontend), and the Compiler Service (JVM), which hosts the CQL engine in `compiler/core`. |
| `CONTENT-ENV-CONSOLIDATE` | Workspace settings go only in `databricks.local.yml`. Local-run settings and secrets go only in `.env`. Each is documented by a tracked `*.example` template. |
| `DEPLOY-AGENT-REGISTRATION` | Genie One calls only MCP servers connected through Unity Gateway, so the deploy connects the agent App per user, and each tool call runs as the signed-in user (`SEC-OBO`). A redeploy keeps the connection the MCP Service is bound to, and only an account admin can create or repoint it. A sandbox registers nothing. |
| `DEPLOY-SCRIPTS-PARSE` | Every shell script in `scripts/deploy/` parses with `bash -n`, checked by the offline deploy tests, so a quoting mistake fails before a deploy runs. |
| `DEPLOY-WORKSPACE-SETTINGS` | As a workspace admin and before the Apps are built, the deploy turns on each workspace setting whose bundle variable is true: Databricks Apps (`enable_databricks_apps`), user authorization for Apps (`enable_apps_user_authorization`, `SEC-OBO`), Unity Gateway (`enable_unity_gateway`) and Unity Gateway skills in Genie (`enable_genie_uc_skills`). A false variable leaves its setting as it is, and the deploy fails on any error. |
| `DEPLOY-AGENT-SKILLS` | The deploy publishes each skill in `agent/skills/` from its `SKILL.md`, as a Unity Catalog skill for Genie One and to `/Workspace/.assistant/skills/` for Genie Code. That folder is readable by `workspace_users_group`, and a deployer who is not a workspace admin gets `/Shared/cql_databricks/skills` with a warning. Idempotent, and fails the deploy on any error. |
| `DEPLOY-APP-GRANTS` | Each App has its own service principal, and no App principal is granted on an environment, because the Apps read data, knowledge, and results as the signed-in user (`SEC-OBO`, `KNOWLEDGE-LAKE-DIRECT`). The deploy grants `USE CATALOG` on `uc_catalog` to the Explorer App's and the agent's principals, and no App principal holds a catalog-wide data privilege. The bundle creates the Explorer App and the agent App one after the other, never at once. |
| `DEPLOY-DEFAULT-ENVIRONMENT` | The deploy builds the default environment, `synthetic-population`, in `uc_catalog` as four schemas, `data`, `knowledge`, `results`, and `draft_results`, after the deploy's schema prefix (`DEPLOY-SANDBOX`), with its data stored in the data model (`DEPLOY-DATA-MODEL`). It fills them, tags each schema with the environment's name and role, and makes the environment the default only if no other visible environment is, counting the name an earlier release gave the same schemas as its own. Then it grants `USE CATALOG` on `uc_catalog` to `environment_readers`, and `USE SCHEMA` and `MANAGE` on `draft_results` to the maintenance principal. |
| `DEPLOY-DATA-MODEL` | The default environment's data is stored once, as normalized tables generated from the resource struct, in which every element of each landed type has exactly one home. They are in a fifth schema, `data_model`, after the deploy's schema prefix (`DEPLOY-SANDBOX`), which has no environment tag, and readers get `SELECT` on it. `data` holds one materialized view per landed FHIR type, which rebuilds the data contract's rows from those tables, and `change_log`. The deploy builds the tables from the pre-shredded FHIR, which it holds only in its session, and before it tags the schemas it compares each view with the pre-shredded FHIR, both rows and column types, and fails on any difference. |
| `DEPLOY-ENVIRONMENT-TAG-POLICIES` | In a shared deploy, the role and default tags are governed, so owning an object does not make it part of an environment, change its role or make an environment the default. The deploy sets the policy values before it tags a schema: `cql_databricks_role` allows `data`, `knowledge`, `draft`, and `official`, and `cql_databricks_environment_default` allows only `true`. The name tag is a plain tag. |
| `DEPLOY-BASE-ENVIRONMENT` | The deploy publishes the workspace base environment "CQL on Databricks", so a serverless notebook that selects it has the client and no install cell. Each deploy rewrites its YAML, refreshes the environment and waits for the build, and fails if a wheel is missing or the build fails. With `default_base_environment` true, the deploy also makes it the workspace default, as a workspace admin. |
| `DEPLOY-PROJECT-ADMINS` | The `admins` bundle variable lists the project's admins besides the deployer, as users by email, service principals by application ID, or groups. Each deploy adds them to the workspace and its `admins` group, and never removes anyone. A deploy that names a group the workspace lacks fails, and a sandbox refuses `admins`. |
| `DEPLOY-WITHOUT-ADMIN` | A feature that needs more than deploy rights is chosen by a bundle variable, so a developer without those rights can still deploy and run the product. A sandbox needs no admin at all. With `genie_panel` false, the Explorer says "Genie is not set up on this deployment." where the panel would be. |
| `DEPLOY-SANDBOX` | A sandbox is the deploy kind that `audience: sandbox` sets, for the deployer alone to try the product, and nothing in it is official. It grants nobody else access, adds no project admins, creates no service principal, and makes no tag policy or Genie One connection. Its catalog must be one the deployer owns or holds `MANAGE` on. Its name is optional and isolates it. With a name, every schema it makes starts with `<sandbox_name>_` and its environment is `<sandbox_name>-synthetic-population`, so it stays apart from any other install in the catalog. With none, it uses the plain schema names and environment name a shared deploy uses, so it may be installed only where none of those schemas belongs to someone else. |
| `DEPLOY-INSTALLER` | `scripts/install.sh` installs a sandbox in one command, for a person or a coding agent. It checks the tools the deploy needs, runs the preflight, and writes a sandbox `databricks.local.yml` only when none exists. It asks for a missing answer only at a terminal, never chooses a profile itself, and stops when an answer differs from the existing file's. It offers the sandbox name as optional (`-` at the prompt, or `--sandbox-name ''`, for no name). |
| `DEPLOY-WORKSPACE-INSTALLER` | The `cql-databricks-installer` package installs a sandbox from a Databricks notebook on serverless compute, as the notebook's user, with no CLI, profile, or token. Its `install()` takes each answer as an argument, runs the preflight, and makes the same resources as the laptop deploy. The sandbox name is optional: `sandbox_name=""` is a sandbox with no name, and an answer not given is asked for with what the name is for. Running it again with the same answers updates the install in place. |
| `DEPLOY-PREFLIGHT` | Before anything is built, `scripts/deploy/preflight.py` checks, reading only, that a deploy can succeed. It checks that Databricks Apps and user authorization for Apps are on, that the warehouse is a serverless one the deployer can use and not `REALTIME`, and that the deployer owns the catalog or holds `MANAGE` on it. For a sandbox with no name, it checks that each plain schema name the deploy would use is free, or is a schema the deployer owns that carries no other environment's name. A failed check names what to ask the workspace admin for. |
| `DEPLOY-APP-USER-AUTHORIZATION` | After the Apps start, the deploy checks that every App acting as the signed-in user has each of its declared user scopes in effect (`SEC-OBO`). A scope not in effect means user authorization for Apps is off, and the deploy fails, telling the deployer what to ask the workspace admin for. |
| `DEPLOY-FIRST-RUN` | The deploy ends by running the example measure `HypertensionBPControl` over the default environment, as the deployer, through the compiler App. It prints the population counts, the seconds the run took and the link to the welcome tour at `/welcome`, and a failed run fails the deploy (`APP-WELCOME`, `APP-MODULE-URLS`). |
| `DEPLOY-UNINSTALL` | `scripts/deploy/uninstall.sh` prints what it removes and changes nothing, unless it is given `--yes`. With `--yes`, it removes the catalog tags an earlier layout put on `uc_catalog`, the published skills and notebooks, the base environment and every bundle resource, including the environment schemas with their tables and the run log. In a shared deploy it also removes, before the bundle resources, the agent's objects that are there: the MCP Service, the Unity Catalog skills, `agent_skills_schema` when nothing else is left in it, the connection the MCP Service is bound to when that connection points at this deploy's agent App, and the connection's account OAuth integration when `agent_account_profile` is set. It keeps `uc_catalog`, and each step can run again. |
| `DEPLOY-RELEASE-ARTIFACTS` | The deploy reads one folder, `build/release/`, and builds and fetches nothing in it. The release holds one wheel per package an App runs, and the compiler App's wheel contains every jar the compiler runs on. `scripts/release/publish.sh v<version>` makes a release from a checkout of exactly that tag, and the deploy fails when a release file is missing, changed, or unlisted. |
| `DEPLOY-SHIPPED-SOURCES` | The deploy's own data is the package `shipped_sources`, in `scripts/deploy/shipped_sources`, which is installed in the repository venv and never shipped to the Volume. It holds the example preload (`CONTENT-EXAMPLE-PRELOAD`), the population reshape, the shipped environment's name, its FHIR resource schemas (`CONTENT-IMPORTER-FHIR-SCHEMAS`), the generated data model (`DEPLOY-DATA-MODEL`), and the change-log exemplar (`DATA-CHANGE-LOG`). |
| `PIPE-DEPLOY-NO-PLACEHOLDER-ENV` | Deployment never ships unsubstituted `__PLACEHOLDER__` env variables. All substitutions happen at bundle time, before any service starts. |
| `RUN-CLIENT-MAINTENANCE` | One daily `cql-databricks-explorer-maintenance` Job expires completed draft results across users, after a configurable retention set by Unity Catalog tags, in the default environment's draft schema. The deploy owns the Job and the principal it runs as, and the schedule deploys paused until a run is checked on the workspace. |
| `SVC-ANSWER-PROVENANCE` | Distinguish engine-computed answers from agent-derived answers via provenance metadata on each result. |
| `SVC-APP-TOPOLOGY` | Three independent Apps: the compiler (JVM), the Explorer App (Python and React, serving every module of the Explorer) and the agent (Python, MCP). |
| `SVC-CATALOG-LAYOUT` | The catalog set by the `uc_catalog` bundle variable holds the runtime schema, with the `artifacts` volume, and the default environment's schemas, with its data model's. No catalog name appears in source. |
| `SVC-DEPLOY-BUNDLE` | One Asset Bundle declares every App and its permissions, and deploys them together. The workspace installer makes the same resources from the same `databricks.yml` through the SDK, and stops on any resource kind, key, or reference it does not make. |
| `SVC-DEPLOY-ENV-LOCAL` | Workspace hosts, profiles, cluster IDs and warehouse IDs are never committed. They live in gitignored local files. |
| `SVC-DEPLOY-TARGETS` | One codebase runs unchanged on Local and Databricks targets through a platform-provider abstraction. |
| `SVC-EXAMPLE-INDEX` | The published examples begin with `00_start_here`, a one-page index cell with no computation, at the top of `/Shared/cql_databricks/examples`. It lists every example in reading order, under a heading for each group, and links to each. |
| `SVC-EXAMPLE-KNOWLEDGE` | The example CQL libraries and their measures are published beside the notebooks, in `/Shared/cql_databricks/examples/measures`. That folder holds exactly the `.cql` files that the default environment's knowledge volume holds under `libraries/`, and each example measure's `.measure.json`, the FHIR `Measure` that names its library, so the Explorer opens each measure from the folder as a measure (`DOC-OPEN-SAVE`). Nothing else is published beside the notebooks. |
| `SVC-EXAMPLE-NOTEBOOKS` | The example notebooks are product artifacts at the top of `/Shared/cql_databricks/examples`, each named in snake_case after its two-digit place in the reading order, from `01`. Each runs on the base environment the deploy publishes, with no install cell, and its first code cell is `%reload_ext cql_databricks.compiler` followed by `from cql_databricks.compiler import cql`. The integration tests run them once. |
| `SVC-EXAMPLE-RESOLUTION-PATHS` | Example notebook `05_data_and_knowledge_resolution` answers one question from every place each role can come from, with the same population counts. Data and value sets come from tables, volume files and DataFrames, and libraries come from the environment's knowledge, `.cql` files and the `measures/` folder. Its results are kept for the session, so the second run reuses the first. |
| `SVC-LOCAL-CONFIG-BUNDLE` | All local settings have one home: workspace settings in gitignored local files, and session configuration in code. |
| `SVC-PACKAGING` | An App's source is its `app.yaml` and `requirements.txt`. Its code is the release's wheels, which its `requirements.txt` installs from the runtime UC Volume: the compiler App's launcher and jars, the Explorer's server with its web SPA, the agent's packages, common, and the client. The deploy uploads the wheels to the Volume before it starts the Apps, and each App's service principal reads them through its `READ_VOLUME` grant. The Java runtime is the `jdk4py` package, pinned in the compiler App's `requirements.txt`, so no JRE is downloaded, staged, or kept in the Volume. |
| `SVC-PLATFORM-API` | The API has three composable levels: an App-to-App resource, a published SDK, and MCP and agents. |
| `SVC-PROTOCOL` | Browser to BFF and BFF to compiler use REST and JSON over HTTPS, with bearer tokens and OAuth. The compiler ignores an unknown request key and refuses a retired one with a 400 that names it. |
| `SVC-PY311-SYNTAX` | Deployed backend code parses under Python 3.11, the Apps' runtime, including each App's source and the client wheel it installs. The release build checks this with `python3.11 -m compileall` and fails before a release exists. |
| `SVC-RUN-DBCONNECT` | In-process execution via Spark Connect to serverless or all-purpose clusters. |
| `SVC-STATE-BOUNDARY` | Knowledge sources are UC-based, and per-instance state and terminology are stored separately. |
| `SVC-WHEEL-VERSION` | Wheel filenames encode their version, and every wheel of a release has the release's version. Staging writes that version into each App's `requirements.txt` and guards against drift. The version is a release tag's, or `<pyproject version>+src<content hash>` for a build of any other checkout, with the hash taken over every source an App's wheels are built from, so a changed package always installs over an App's kept venv. |

## Identity and Governance

Who a request runs as, and how Unity Catalog governs it.

| ID | Requirement |
|---|---|
| `APP-TO-APP-OBO` | A user reached through one App who makes requests to another is reached as themselves, on-behalf-of, through a shared OAuth identity, so inter-App calls keep the caller's identity and permissions. |
| `SEC-APP-TO-APP` | The BFF reaches the Compiler Service App with its own Databricks identity, read from the shared WorkspaceClient so the SDK owns caching and refresh. The gate sits in front of every path. |
| `SEC-GOVERNANCE` | Bindings, value-set tables, the registry and shared objects are ordinary Unity Catalog objects, so access control, lineage, and audit are Unity Catalog's. |
| `SEC-LOCAL-AUTH-PREFLIGHT` | Local runs settle Databricks auth before the stack starts, through `databricks auth token` with the OS keyring cache. Interactive login runs only on failure. |
| `SEC-LOCAL-IDENTITY` | The local target uses one dev identity and a local catalog, with no OAuth on-behalf-of. It is a development convenience, not a production posture. |
| `SEC-OBO` | The Explorer's environment lookups, runs, and saves run as the signed-in user, through OAuth on-behalf-of. The BFF builds a per-request user client from the forwarded token, and the service-principal client handles App plumbing and startup. A missing token raises an error, and nothing falls back. |
| `SEC-OBO-SCOPE-GAP` | Jobs and pipelines scopes cannot be declared in `user_api_scopes`, so interactive runs orchestrate through the service-principal client. This is an accepted cost, and it is not mitigated. |
| `SEC-WS-CLIENT-SHARED` | The process has one Databricks SDK WorkspaceClient, built lazily behind a lock and reached only through the service-principal client. It is never cached per call, and its refresh is single and serialized. |

## Data Sources

The data-source contract several features share, and data-source features no one feature owns.

| ID | Requirement |
|---|---|
| `DATA-CONTRACT` | An environment's data is one table or view per FHIR type, each returning the resource as a `resource` struct and optionally the root columns `patient_id`, `min_date`, and `max_date` (`BIND-CONTRACT`). Value sets sit in its `valueset` table, with an optional `ConceptMap`. The compiler owns none of the data. |
| `DATA-ENVIRONMENT-LAYOUT` | An environment's members are found by their role tag, wherever they sit, and use these names. Data tables or views are named for their FHIR type in lower case, such as `condition`, and knowledge is `library`, `measure`, and `valueset`. Nothing checks the layout at run time (`BIND-PUBLISHED-VIEW`). |
| `DATA-RESOLUTION` | Retrieve-to-source resolution is engine-owned. The compiler reads the catalog metadata for observability, and it neither implements nor overrides the engine's best-match algorithm over `cql.*` properties. |
| `DATA-SYNTH-EXAMPLE` | The example patients are the data of the default environment, as tables in its data schema, with roughly 1,000 patients per example measure and no expected results. They are committed in `examples/data`, and a change to an example measure replaces them in the same pull request. No build, test, or deploy step regenerates them. |
| `DATA-VIEW-SCAFFOLD` | The compiler generates starter retrieve-view DDL with `cql.*` properties as a template. The customer adopts and owns the deployed object, so the compiler writes the shell and never the view. |

## Results

Results that the client, the Explorer and the agent all read.

| ID | Requirement |
|---|---|
| `RUN-CLIENT-MIGRATION` | A path is retired only after its callers move to the client, and released contracts are preserved until then. |
| `RUN-CLIENT-RESULT-SETS` | The Explorer writes its results to the environment's draft schema, with session-scoped completions. Readers match results by identity (`RUN-CLIENT-RESULT-IDENTITY`), not by exact upstream artifact versions, and every derivation reads only the pinned tables of one complete selection. |
| `RUN-CLIENT-DRAFT-RESULTS` | Each environment has one draft schema, its schema with role `draft`, shared by every user and holding the Explorer's results, written as the user through `EnvironmentResolver.draft_store` (`CLIENT-ENVIRONMENT-RESOLVER`). Users get `USE SCHEMA` and `CREATE TABLE` on it, and no `SELECT` or `MODIFY`, so each reads only the tables they own. The official schema holds only official results, and the agent's tools read the draft schema and write nothing. |
| `RUN-CLIENT-RESULT-OWNERSHIP` | A run looks up a result in two layers, one statement each: first the caller's own results, then the environment's official results, and it computes only what neither holds. A writer's table name includes its digest (`RUN-CLIENT-TABLE-NAMES`), and another identity's table is never reused, whatever the caller can read. A failed write sends the writer back to the lookup, so a collision costs duplicate work, never a wrong result. |
| `RUN-LINEAGE` | Unity Catalog captures lineage per query for SQL interfaces and `CREATE TABLE AS SELECT`. |

## Example Content

The example measures and patients in `examples/`.

| ID | Requirement |
|---|---|
| `CONTENT-EXAMPLE-PRELOAD` | `examples/` is the one place that pre-loads a workspace with example measures. The deploy loads their CQL as FHIR `Library` resources, each measure's `Measure` resource and its value sets into the default environment's `knowledge`, and the small synthetic population into its `data`, with no expected results. Nothing outside `compiler/` reads the conformance corpus, and nothing reads one copy of the example measures from the other, so they may diverge. |
| `CONTENT-EXAMPLE-STANDARDS` | The example measures follow the published FHIR quality measurement standards and use only open content. Each is written against QI-Core 6.0.0, includes FHIRHelpers 4.0.1 unmodified, and has an authored FHIR `Measure`. Every library except FHIRHelpers has a full narrative in its tags, and `SPEC-NARRATIVE-CHECK` passes over all of them. |

## Content

Importing, storing, and resolving measure content and value sets.

| ID | Requirement |
|---|---|
| `CONTENT-FHIR-VARIANT` | Knowledge tables store each FHIR resource in one `VARIANT` column, so nothing is lost and no schema is generated. A typed struct is not used: the Measure resource alone has thousands of fields. |
| `CONTENT-IMPORT-MEASURES` | The client's `import_measures` function imports FHIR `Measure`, `Library`, and `ValueSet` resources, or Bundles of them, into a `/Volumes` or `/Workspace` folder of the caller's own, never an environment's `knowledge` (`DEC-NO-CONTENT-PUBLISHING`). It fetches nothing and checks every problem before it writes, reporting them together, and a dry run writes nothing. A file it writes replaces the same library or value set and version, unless the caller passes `replace=False`. |
| `CONTENT-IMPORT-SKILL` | The agent's `import-quality-measures` skill guides a user through importing measures with `CONTENT-IMPORT-MEASURES` into a folder the user may write, and it never writes an environment's `knowledge`. It asks the user to confirm they may use the content under its terms, and it names no content source. |
| `CONTENT-IMPORTER-FHIR-SCHEMAS` | The shipped sources' FHIR resource schemas are the compiler's committed `dumpResourceSchemas` output, so the synthetic population loads in the shape the compiler reads (`DATA-MODEL-SCHEMA`). `./gradlew checkResourceSchemas`, part of `checkAll`, fails when they differ. |
| `CONTENT-INCREMENTAL` | The deploy's writer of the `knowledge` tables, `knowledge_tables.py`, merges Measure and Library rows on (url, version), so loading the same content again loses nothing. A value set's codes replace its earlier codes whole, keyed on `valueset_id`, and no load deletes a value set it did not bring. |
| `CONTENT-INGEST` | FHIR Measure, Library, and ValueSet resources a caller has read are loaded with no dependency on an App or the engine, and nothing is fetched. |
| `CONTENT-LAKEHOUSE-STANDARD-ONLY` | Published tables are standardized FHIR resources, and junctions and denormalizations are derived downstream. The published schema has no `measure_library` or `valueset_ref` table, and `valueset` keeps its tall shape. |
| `CONTENT-MEASURE-LIBRARY-LINK` | The link from a Measure to its root CQL Library is derived from the Measure resource when read. It is an index with no truth of its own. |
| `CONTENT-NO-DERIVED-COLUMNS` | A knowledge table holds the resource, its identity and its provenance only. `url` and `version` are generated columns. Anything else derived from the resource is computed when read. |
| `CONTENT-SHARE-FAITHFUL` | Published knowledge stays faithful to FHIR spec including where inconvenient (base64 stays base64). Ergonomics live downstream of the share. Consumers derive optimized forms. |

## Knowledge

Measures, libraries, and value sets as content the product reads.

| ID | Requirement |
|---|---|
| `KNOWLEDGE-FAIL-LOUD` | Knowledge read failures propagate rather than returning empty results. Failed loads are retried on next access and never cached. |
| `KNOWLEDGE-LINK-IDENTIFIER` | A link names a library by its CQL identifier, as a name or a name and version. A name and version reads exactly that version, and a name alone reads the newest version at the link's location, or in the environment's knowledge when it names no location. A name the location does not hold fails, and each answer names the version it read. |

## Accelerator and Compiler Integration

How the rest of the system uses the compiler.

| ID | Requirement |
|---|---|
| `ACC-BRAND-NAMING` | The product and repository are `cql-databricks`, and the Explorer is its name in visible labels, code, headers, paths, docs, and requirement IDs. |
| `ACC-ENGINE-CLIENT` | The accelerator is a client of the compiler. It never re-implements CQL semantics or edits emitted SQL by hand. |
| `ACC-ENGINE-DEP` | The compiler is an ordinary dependency of the accelerator, within one Gradle build with its `compiler:*` projects. `./gradlew checkNeutrality` enforces neutrality mechanically. |
| `ACC-KA-LAYERS` | Adopt the HL7 CPG separation of concerns: Pathway (PlanDefinition), Care Plan (CarePlan), Case and Features (FHIR events, CQL `define`), Measurement and Prediction, and Workflow (delivery, out of scope). Each capability declares its layers. |
| `APP-DECOUPLE` | Engine modules remain unmodified for this accelerator. The accelerator depends on the engine one way, and the engine has no Databricks-specific dependency. |

