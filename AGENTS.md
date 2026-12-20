# AGENTS.md

Instructions for any AI coding agent working in this repository.

To install the product for a user rather than change it, follow [INSTALL.md](INSTALL.md).

## How to communicate

- Be concise. Speak plainly and simply. Short sentences, no filler.
- Say what you changed, what you checked, and what you did not check.
- If something failed, show the error. Do not guess or round up.
- If a request is unclear, ask one clear question instead of guessing.

## How to write

This applies to replies, docs, comments, requirements and commit messages.

- One idea per sentence. Keep sentences to about 25 words.
- Use the active voice and name who acts. Use simple tenses.
- Use the plain word ("use", not "utilize"). Use one term for each thing.
- In prose, use no dashes or semicolons. Use a period, comma, colon or parentheses.
- No filler: no run-up, no closing line that repeats the point, no "not X but Y".
- Keep every fact, number, ID and qualifier exact. Do not drop a "may" or a "must".

Commit messages:

- Subject: what changed, in about 12 words or fewer, with no period at the end.
- Body: short sentences, one fact each. Use a list when there are several changes.
- Last line before any trailers, when the change realizes requirements: `Requirements:` and the IDs,
  comma-separated. A change that realizes none, such as a typo fix or a rule edit, has no such line.

## Git: always ask first

- Never stage (`git add`), commit, create or switch branches, or push without approval in the current request.
- Work in a git worktree on a branch off `main`, one worktree per task. Leave the main checkout on `main`.
  [Develop locally](docs/getting-started.md#develop-locally) shows how to create and set one up.
- Approval covers only the action approved. Ask again next time.
- Leave changes in the working tree and list the files you touched.
- Never discard or rewrite work (`reset --hard`, `checkout -- .`, `rebase`, `push --force`, `stash drop`)
  without approval.

## Ask before building

- Propose the approach first for: new requirements, architecture or data-model changes, new
  dependencies, and new derived data. Wait for a yes.
- Stay in scope. Mention other problems you find; do not fix them unasked.

## Hard rules

- No patient data. Every fixture is synthetic.
- No hostnames, tokens, or credentials in tracked files. Workspace settings (host, profile, catalogs,
  warehouse, Lakebase) go only in `databricks.local.yml`; local-run settings and secrets go in `.env`
  (both gitignored; `SVC-LOCAL-CONFIG-BUNDLE`). Update the `*.example` templates instead.
- Never hardcode a Databricks profile name. Read it from `databricks.local.yml`
  (`scripts/lib/databricks-profile.sh`, `cql_databricks_common/databricks_profile.py`).
- `compiler/core` and `compiler/runtime/udf` take no Databricks dependency. `./gradlew checkNeutrality` enforces it.
- Lakebase DDL lives only in the deploy definition (`DEPLOY-LAKEBASE-SCHEMA`). Seed scripts do DML only.
- One implementation path per feature. No silent fallbacks. Fail loud.
- Do not regex-patch or string-patch output from an upstream dependency. Fix it upstream.

## Optimization

The rule is `ARCH-OPTIMIZATION-OPTIONAL`, with its gate `CONF-GATE-NO-OPTIMIZATIONS`
([engine-design.md](compiler/docs/engine-design.md), section 11).

- The lowering emits plain SQL, one way per construct, as a person would write it: CTEs read more than once,
  joins, GROUP BY. The SQL optimizer deduplicates scans and reuses work. The compiler does not.
- Change the base lowering only for correctness or feasibility. Correctness means a match to the CQL Reference.
  Feasibility means a reproduction that breaks a hard limit: the 5-minute plan or run limit, the analyzer bound or
  the statement size.
- A feasibility fix is the simplest general rule with margin. Never tune it for speed or to one engine's current
  optimizer.
- A change made only for speed is an optimization. It is a separate, optional rewrite. List it with its ID, the
  measured need, when it fires and when to drop it.
- Dropping an optimization must not change a result. The differential runs with no optimizations and must pass
  within every limit. If a fixture needs an optimization to pass, fix the base lowering.
- Gates check correctness and feasibility only. They report statement counts, bytes and duplicate statements and
  do not pin them.
- Measure a speed need where the code ships: on the warehouse, at real size, run the way the client runs it. A
  difference on local Spark alone does not justify an optimization.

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
| Make a release (tag `v<version>` on `main` and push it, then check it out) | `scripts/release/publish.sh v<version>` (`docs/deploy.md`, "Make a release") |

## Tests

- New functionality ships with its tests in the same change: every new function, route, tool, option or deploy
  step has a test that exercises it and cites its requirement ID.
- Run the tests that cover your change before saying it works. Say which ones you ran.
- Semantic compiler changes need a conformance test, not only a unit test.
- A compiler gap, when found, gets a conformance test with its fix: the smallest CQL that causes and checks it,
  under `compiler/conformance/src/test/resources/cql/operators/` or `fhir/`. Never a measure.

## Specs and citations

- Requirement IDs (`LANG-3VL`, `PIPE-DURABLE-IDENTITY`) are the source of truth. Cite the ID in the
  docstring of code that implements it, and in tests (`PROC-CITE-REQ`).
- Every ID is a meaningful mnemonic, `<TYPE>-<SLUG>`, never a bare number (`PROC-DESCRIPTIVE-ID`).
  This applies to requirements, plan steps, phases, workstreams, decisions, options and tasks.
  - Good: `SPLIT-PACKAGES`, `DEPLOY-LAKEBASE-SCHEMA`. Bad: `A6`, `W3`, `FR-001`, `T004`.
  - The name says what it is, so a reader can follow a sentence without looking it up.
  - If order matters, put it in a separate "after" column. Never encode order in the name, so
    inserting a step renumbers nothing.
  - Reuse an existing type prefix (see the registries below) before inventing a new one.
- New work with no requirement adds one, in the same change, to its topic doc and its system's
  registry.
- `DEC-<SLUG>` is a decision, never a requirement. A settled one amends or creates a requirement, and its ID
  is listed in `docs/decisions/README.md`. Code and docs cite requirements and settled decisions only, never a
  plan step or an open question.
- A requirement says what is true now, in full (`PROC-CURRENT-DEFINITION`). When it changes, rewrite it
  as one current definition. No "Added", "Amended" or "Built" notes, no dates, and nothing about what it
  used to say. History lives in git.
- A requirement that stops being true is deleted from its registry, in the same change that removes every
  citation of it. Search the whole repository for the ID first; none may remain. Git keeps its history.
- For CQL semantics, cite the HL7 CQL spec clause in a code comment.
- Never show a requirement ID in the product's UI text (`PROC-NO-ID-IN-UI`). Cite it in comments only.
- Docs say what is true now. History lives in git. A durable design rationale goes in `docs/decisions/`.

## Where to look

| Topic | File |
|---|---|
| Docs map | `docs/README.md` |
| Getting started, by kind of user | `docs/getting-started.md` |
| Environments, resolvers, the data contract, results | `docs/concepts.md` |
| What people use it for | `docs/usage-scenarios.md` |
| A feature: what it does, components, build and test | `<feature>/README.md`, then `<feature>/docs/` |
| Repo layout and feature names | `docs/structure.md`, `docs/systems.md` |
| Code conventions (read before writing code) | `docs/coding-standards.md` |
| Requirements that span features, and where each registry is | `docs/requirements.md` |
| A feature's requirements | `<feature>/docs/requirements.md` |
| Decision records | `docs/decisions/` |
| Deploying | `docs/deploy.md` |
| Writing a measure's narrative tags | `agent/skills/clinical-explain/SKILL.md` |
