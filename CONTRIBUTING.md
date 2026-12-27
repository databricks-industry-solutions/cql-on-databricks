# Contributing

These rules bind every change to this repository, whether a person or an agent makes it. AI coding agents also follow [AGENTS.md](AGENTS.md).

## Setup

Run `scripts/setup.sh` once in each checkout. It builds the Python venv and installs the npm packages against that checkout's own paths, so checkouts can't share them. `databricks.local.yml` and the optional root `.env` are gitignored, so each new clone or worktree needs its own copy. `scripts/run-app.sh` reads both, and its calculations run on the configured SQL warehouse.

## Hard Rules

- **Patient Data:** No patient data. Every fixture is synthetic.
- **Credentials:** No hostnames, tokens, credentials, workspace IDs, or profile names in tracked files. Workspace settings (host, profile, catalogs, and warehouse) go only in `databricks.local.yml`, and local-run settings and secrets go only in `.env` (both gitignored, see `SVC-LOCAL-CONFIG-BUNDLE`). Add a new setting to the `*.example` templates instead.
- **Profiles:** Never hardcode a Databricks profile name. Read it from `databricks.local.yml` (`scripts/lib/databricks-profile.sh`, `cql_databricks_common/databricks_profile.py`).
- **Neutrality:** `compiler/core` takes no Databricks dependency. `./gradlew checkNeutrality` enforces it.
- **Feature Order:** Feature dependencies go one way, HTTP included, and the Apps use the compiler only through its client and HTTP API ([architecture.md](docs/architecture.md)).
- **One Implementation Path:** Each feature has one implementation path. No silent fallback, no "try X, then Y," and no swallowed error. A failure raises a typed error with useful text.
- **Upstream Output:** Don't regex-patch or string-patch output from an upstream dependency. Fix it upstream. This repository's own compiler output is fixed in the compiler.
- **Derived Data:** Derived data comes from the compiler or the backend. The frontend never derives from regex or source scans what the compiler provides or could provide. When the compiler doesn't provide something yet, raise the gap instead of approximating it. Regex that edits source text is fine.
- **Settings:** Settings resolve by `BUILD-RESOLVE`. Don't add a `spark.cqldatabricks.*` key, because serverless compute refuses to set one. A client setting gets a `connect()` keyword and a `CQL_DATABRICKS_*` environment variable instead.
- **Runs as the User:** App code that reads or writes data runs as the signed-in user (`SEC-OBO`). No App principal gets a catalog-wide data privilege (`DEPLOY-APP-GRANTS`).
- **Safe SQL:** SQL built from input quotes its identifiers and passes values as parameters or quoted literals. Scala SQL text goes through `SqlRender`.
- **Clean Logs:** Logs and errors contain no token, credential, or patient row.
- **Nothing Internal:** Nothing exposes Databricks internals: no internal ticket or incident IDs, no links to Slack, Jira, Confluence, or `go/`, no unreleased features or limits, no internal workarounds, and no people's names. State the constraint itself, not where it came from.
- **No Source Names:** Nothing names or alludes to a specific measure steward, publisher, program, vendor, or content source, in code, docs, comments, tests, fixtures, object names, or IDs, and no measure is named by its catalogue number. Say what the thing is ("a measure package," "a value-set service"). These aren't sources: the standards and their bodies (HL7, FHIR, CQL, QI-Core), the generic terms eCQM and dQM, the canonical URIs of standard code systems, dependency coordinates, and license attributions. `README.md` may name the published measure set the benchmark computed and the results measured on it, but never a single measure.

## Optimization

- **Simplicity:** Prefer the simplest general form that gives the right answer and stays inside the hard limits.
- **Speed:** Don't add complexity only for speed unless a measurement on the warehouse, at real size, shows the need. Put that measurement in the commit.
- **SQL Size:** Smaller SQL or fewer statements alone isn't a reason to add complexity.

## Commands

| What | Command |
|---|---|
| All JVM checks and conformance | `./gradlew checkAll` |
| Platform wall | `./gradlew checkNeutrality` |
| Offline tests | `scripts/test.sh` (same as `scripts/test.sh unit`) |
| Live tests against the deployed workspace | `scripts/test.sh integration` |
| Both | `scripts/test.sh all` |
| Local setup | `scripts/setup.sh` |
| Run the app locally | `scripts/run-app.sh --dev` |
| Make a release (tag `v<version>` on `main` and push it, then check it out) | `scripts/release/publish.sh v<version>` (see "Make a Release" in `docs/deploy.md`) |

The compiler's toolchain and build commands are in [compiler/README.md](compiler/README.md#build-and-test), and its conformance gates are in [compiler/docs/conformance.md](compiler/docs/conformance.md).

## Tests

- **New Functionality:** New functionality ships with its tests in the same change. Every new function, method, route, MCP tool, resolver, option, deploy step, or script has a test that exercises it and cites its requirement ID.
- **Changed Behavior:** Changed behavior has a test that fails without the change. Prefer real objects to mocks, and mock an external service only when there's no other way.
- **No Skips:** Never skip, disable, or loosen a test to make it pass.
- **Verification:** Run the tests that cover your change before saying it works. Say which ones you ran.
- **Conformance:** A change to CQL semantics or emitted SQL needs a conformance test, not only a unit test.
- **Compiler Gaps:** A compiler gap, when found, gets a conformance test with its fix: the smallest CQL that causes and checks it, under `compiler/conformance/src/test/resources/cql/operators/` or `fhir/`. Never a measure.
- **Live Tests:** CI runs no live tests. A change to the deploy, grants, Apps, or warehouse paths runs `scripts/test.sh integration` and reports the result.

## Code

- **No Dead Code:** No commented-out code, unused code, or speculative abstraction. Remove the code a change replaces.
- **No Markers:** Add no `TODO` or `HACK`, and build nothing new on an existing one.
- **Names and Comments:** Names say what things are. Comments say why, at the density of the surrounding code.
- **Pinned Dependencies:** Pin GitHub Actions to a commit SHA. Record JVM artifacts in `gradle/verification-metadata.xml`. Give every Python dependency a lower bound.
- **Licenses:** A new dependency's license must allow redistribution. A maintainer approves every change to `NOTICE.md`.

### Python

- **Annotations and Types:** A new module starts with `from __future__ import annotations`, and new code writes `str | None`, `list[str]`, and `dict[str, Any]`. Some older modules still use `Optional`, `List`, and `Dict`.
- **Imports:** Group standard library, third-party, and local imports, each group sorted. Import heavy dependencies (the Databricks SDK, pyspark) inside the function that needs them.
- **Models:** Use dataclasses for models, and a `Protocol` for a store or service contract, satisfied structurally.
- **Wire Format:** JSON on the wire is camelCase, through `to_dict()` and `from_dict()`, with `None` fields omitted.
- **Exceptions:** A bare `except Exception:` is only for best-effort cleanup, and it logs. Re-raise with `from e`.
- **Local Environment:** Call `load_local_env()` (`cql_databricks_common.local_env`, `SVC-LOCAL-CONFIG-BUNDLE`) once, in `__main__.py`. Never call `load_dotenv()` directly.
- **Logging:** One logger per module, `log = logging.getLogger(__name__)`.
- **Tests:** Use pytest, and name each test for its scenario, such as `test_skip_fresh_library()`.

### TypeScript

- **Components:** Function components with hooks. No class components, and no Redux or Zustand.
- **Storage:** Wrap `localStorage` access in try/catch.
- **Types:** `interface` for props, and `type` for unions and aliases.
- **File Names:** PascalCase for component files (`AgentPane.tsx`), and kebab-case for others (`run-client.ts`).
- **Imports:** Write the `.ts` or `.tsx` extension in every import.
- **Styling:** Plain CSS with the design tokens as custom properties ([design system](explorer/docs/design-system.md)). No CSS-in-JS or CSS modules. Inline `style=` only for dynamic values.
- **Wire Types:** `wire.ts` mirrors the backend's Pydantic models by hand.
- **Tests:** vitest and Testing Library, with no snapshot tests. Query by role, text, or label, and cite the requirement in the `describe` name.

### Scala

- **Warnings:** The build runs with `-Xfatal-warnings`, and matches over the IR are exhaustive.
- **One Representation of Each Fact:** A semantic rule, a physical convention, a value normalization, or an evaluation path is written once, and callers reference it (`PROC-DRY`). The compiler has one lowering path (`SqlFrameLowering`, where an Unfiltered library is the one-subject case and only the `SqlEvalEnv` differs), one differential driver (`Differential`), one value normalization (`JsonNormalize`), and one home for three-valued logic (`Bool3`, `LANG-3VL`). Two lines that only look alike but encode separate decisions stay separate.
- **Seams:** Write plain Scala, with sealed ADTs, immutable case classes, and small traits and functions (`PROC-SOLID`). The compile-time `Env` holds pure inherited attributes and no session (`ARCH-ENV`, `ARCH-PURITY`). A new data model or terminology source is a new binding behind a seam, not an edit to the passes (`ARCH-SEAMS`). The seam traits stay small (`DataProvider` has one method, `retrieve`, and `TerminologyProvider` has one, `expand`), and dependencies are passed in, so a test can wire in-memory adapters.
- **Tests with Each Primitive:** Each new kernel primitive ships with operator-level tests and desugaring or lowering tests before it is done (`PROC-TDD`). A new operator is a new IR case and its lowering, behind a conformance test.

## Deploy

- **Deploy Steps:** A deploy step gives the same result when run twice, and fails the deploy on any error. A new bundle variable, grant, or deploy step goes in [deploy.md](docs/deploy.md) and `databricks.local.yml.example`.
- **Migrations:** A change to a persisted table, tag, or file layout ships its migration, or says why it needs none (see Compatibility).

## Pull Requests and Commits

- **Agreed First:** A new requirement, an architecture or data-model change, a new dependency (a library, an action, or a service), or new derived data is proposed and agreed before the pull request.
- **One Concern:** Each pull request has one concern. No unrelated edits, reformatting, or drive-by fixes.
- **Description:** The description says what changed, which tests ran, and what wasn't checked. A change to a grant, group, scope, or principal says who gains or loses what.
- **Citations:** The title, commits, and description cite the requirement IDs the change realizes (`PROC-CITE-REQ`).
- **Requirements Line:** The last line of a commit message before any trailers is `Requirements:` and the IDs, comma-separated, when the change realizes requirements. A change that realizes none (a typo fix or a rule edit, for example) has no such line.
- **No Local Files:** Commit no generated or local files: `build/`, `dist/`, `*.egg-info`, `node_modules/`, `.env`, or `databricks.local.yml`.

## Compatibility

Customers build on the contracts below. A pull request that changes one states its level in the description, with one note per contract changed:

```
Compatibility: COMPAT-CODE
Contract: DataResolver (compiler/client/src/cql_databricks/resolvers/interfaces.py)
Who breaks: every custom DataResolver subclass
What they must do: implement scope(); no data change
Release note: <the text customers will read>
```

| Level | What breaking it costs the customer | What the change needs |
|---|---|---|
| `COMPAT-SILENT` | Results change with no error, so wrong numbers can be reported | A maintainer's approval and a release note |
| `COMPAT-DATA` | They redeploy schemas, migrate tables, or recompute results | A maintainer's approval, a migration or recompute path, and a release note |
| `COMPAT-CODE` | Their notebooks, Jobs, or resolver plugins fail until they edit code | A maintainer's approval and a release note |
| `COMPAT-CONFIG` | They edit config, register again, or upgrade the wheel and the Apps together | A maintainer's approval |
| `COMPAT-ADDITIVE` | Nothing breaks | Nothing |

- **Silent Contracts:** How a retrieve, value-set membership, or `__subject_id` resolves (`SqlEvalEnv.scala`, `reshape.py`) never changes in place, and membership keys on `valueset_id` alone. `RetrieveRequest` filters stay advisory, so the plan applies them again and never trusts a resolver's filtering (`BIND-CAPABILITY`). The translator, FHIR, and FHIRHelpers versions (`gradle.properties`) change only with a conformance run and a release note.
- **Data Contracts:** Environment tags (the three keys, the four role values, and the table names in `resolvers/environment.py`) take new roles or table names only, each added to the tag policy (`DEPLOY-ENVIRONMENT-TAG-POLICIES`), because renaming a key or value would stop every customer environment from being found. The data contract (the `resource` struct and the optional root columns `patient_id`, `min_date`, and `max_date`, see `DATA-CONTRACT`, `BIND-CONTRACT`, `DATA-SUBJECT-KEY`, and `BIND-PREFILTER`) takes new optional snake-case root columns only and never requires an engine field in `resource`, and a breaking change ships the client, the compiler App, and the default environment's views together with the view rewrite in the release note. FHIR resource structs (`resource-schemas.json`) take new fields and safe widenings only. Knowledge and terminology tables (`knowledge_tables.py`) and the run log tables (`run_log.py`, `provision-run-log.py`) take new columns only. Result tables (`result/_catalog_completion.py`) change by bumping the format, and the change says how orphaned tables are cleaned up. Any change to the fingerprint inputs (`DurablePlan.scala`, `value_set_digest.py`, `resolvers/`) makes every kept result recompute, so plan and announce it. The folder package reader (`compiler/folder_content.py`) keeps reading every older layout.
- **Code Contracts:** In the resolver, provider, and plugin interfaces (`resolvers/interfaces.py`, `providers.py`, `libraries.py`, `engines.py`, `runner.py`, and the `cql_databricks.libraries` and `cql_databricks.engines` entry-point groups), a new method gets a concrete default and a new parameter is a keyword with a default. Exported names (each package's `__all__`) and exception classes keep their names and bases, and a moved name is exported again from its old place. Public dataclasses take new fields last, with a default. Return shapes (`exec()` columns and its single-or-dict return, `LibraryGraph`, and insight `to_dict()` keys) only grow. Source-string forms, `spark.cqldatabricks.*` keys, and `CQL_DATABRICKS_*` variables are never renamed.
- **Config Contracts:** The compiler HTTP API (paths, request and response keys, and status codes, see `SVC-PROTOCOL`) only grows, because a customer's pinned wheel meets a newer App, which ignores unknown keys and refuses retired ones. MCP tool names, parameters, return keys, and the `resultSet` locator, skill names, UC skill IDs, the MCP connection and service names, the App names, the Job name, and the maintenance principal name are never renamed. Bundle variables, `databricks.local.yml` keys, and script flags keep an old name as an alias.
- **Additive Changes:** A new resolver class, a new optional keyword or field with a default, a new MCP tool, a new endpoint, and a new bundle variable with a default are all `COMPAT-ADDITIVE`.
- **Not Contracts:** The Specification Explorer's `/api/*` routes (only its own web UI calls them), the emitted SQL text, the Specification XSD (rebuilt on every read), and imports between this repository's features (which deploy together).

## Specifications and Citations

- **Source of Truth:** Requirement IDs (`LANG-3VL`, `PIPE-DURABLE-IDENTITY`) are the source of truth. Cite the ID in the docstring of code that implements it, and in its tests (`PROC-CITE-REQ`).
- **Naming:** Every ID is a meaningful mnemonic, `<TYPE>-<SLUG>`, never a bare number (`PROC-DESCRIPTIVE-ID`). This applies to requirements, plan steps, phases, workstreams, decisions, options, and tasks.
  - **Examples:** `SPLIT-PACKAGES` and `DEPLOY-APP-GRANTS` are good. `A6`, `W3`, `FR-001`, and `T004` are bad.
  - **Readable Names:** The name says what it is, so a reader can follow a sentence without looking it up.
  - **Order:** If order matters, put it in a separate "after" column. Never encode order in the name, so inserting a step renumbers nothing.
  - **Prefixes:** Reuse an existing type prefix before inventing a new one. [docs/requirements.md](docs/requirements.md) lists every registry.
- **New Requirements:** New work with no requirement adds one, agreed before the change, to its topic doc and its feature's registry in the same change.
- **Decisions:** `DEC-<SLUG>` is a decision, never a requirement. A settled one amends or creates a requirement, and its ID is listed in `docs/decisions/README.md`. Code and docs cite requirements and settled decisions only, never a plan step or an open question.
- **Current Definitions:** A requirement says what is true now, in full (`PROC-CURRENT-DEFINITION`). When it changes, rewrite it as one current definition. No "Added," "Amended," or "Built" notes, no dates, and nothing about what it used to say.
- **Removed Requirements:** A requirement that stops being true is deleted from its registry, in the same change that removes every citation of it. Search the whole repository for the ID first, and none may remain. Every cited ID resolves to exactly one registry.
- **CQL Semantics:** For CQL semantics, cite the HL7 CQL specification clause in a code comment.
- **UI Text:** Never show a requirement ID in the product's UI text (`PROC-NO-ID-IN-UI`). Cite it in comments only.
- **Docs:** Docs, comments, and decision records say what is true now, and why in a sentence or two (the constraint and what it protects). No "previously," "we tried," "replaced by," or dated notes, because history lives in git. A durable design rationale goes in `docs/decisions/`. A change that makes a doc stale fixes the doc in the same change.
