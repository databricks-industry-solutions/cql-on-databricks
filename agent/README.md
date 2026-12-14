# Agent

The agent is an MCP server over the definitions, results and data this product works with. It reads saved
results and runs CQL inline. The one thing it saves is a draft measure the user asks to keep, into the user's own
folder (`SVC-MCP-TOOLS`, `AGENT-SAVE-DRAFT-LIBRARY`). It runs as its own App,
`mcp-cql-databricks`, at `/mcp`. Any MCP client can use it, including Genie One.

## Components

Three components, like the compiler's `service` and `server` (`docs/structure.md`):

| Component | Package | Distribution | What it is |
|---|---|---|---|
| `service/` | `cql_databricks.agent.service` | `cql-databricks-agent-service` | The tools, as plain functions over the client. Host-agnostic: it imports nothing that hosts it, and `tests/test_host_agnostic.py` fails if it does |
| `server/` | `cql_databricks.agent.server` | `cql-databricks-agent-server` | The MCP surface over the service, and the App that serves it |
| `skills/` | `cql_databricks.agent.skills` | `cql-databricks-agent-skills` | One folder per skill, and the code that reads them |

| Path under `agent/` | What it does |
|---|---|
| `service/src/cql_databricks/agent/service/data.py` | The data tools |
| `service/src/cql_databricks/agent/service/definitions.py` | Definition and value-set lookups |
| `service/src/cql_databricks/agent/service/saved.py` | Finding and summarizing saved results |
| `service/src/cql_databricks/agent/service/experiments.py` | Inline experiments: check, run and compare CQL |
| `service/src/cql_databricks/agent/service/drafts.py` | Saving a draft measure and linking to it in the Specification Explorer |
| `service/src/cql_databricks/agent/service/model.py` | Result-set types |
| `server/src/cql_databricks/agent/server/mcp.py` | Every MCP tool: publishes the service's tools and the skill pair on a FastMCP server |
| `server/src/cql_databricks/agent/server/instructions.py` | The standing instructions every client gets at `initialize` |
| `server/src/cql_databricks/agent/server/app.py` | The App: serves only `/mcp` |
| `server/src/cql_databricks/agent/server/wiring.py` | Binds the tools to the signed-in user's session and the client (`cql_databricks.result`) |
| `server/deploy/` | The App's `app.yaml` and `requirements.txt` |
| `skills/<name>/SKILL.md` | One skill |
| `skills/__init__.py` | Reads the skills: `list_skills` and `get_skill` |

## Tools

Every tool runs in the default environment (`AGENT-DEFAULT-ENVIRONMENT`). No tool takes an environment argument, and
the agent never asks for one.

| Tool | What it answers |
|---|---|
| `list_tables` | The output names in one complete result set |
| `get_output` | One define's output: a bounded preview, its row count and its address |
| `query_data` | One read-only `SELECT` or `WITH` statement over those outputs and the environment's data views |
| `get_freshness` | Whether a result exists and when it was computed. It doesn't track source data |

The research tools find a definition, read what was saved, run experiments that save nothing, and save a draft:

| Tool | What it answers |
|---|---|
| `list_definitions` | Every library in the environment's knowledge, with its title and description. The model matches the user's words and asks them to pick (`AGENT-DEFINITION-DISCOVERY`) |
| `get_definition` | One library's CQL as written, and its declared scoring |
| `list_value_sets` | Every value set the libraries declare, the names it is declared under, and who uses it (`AGENT-VALUE-SET-LOOKUP`) |
| `value_sets_with_code` | The value sets in the terminology that contain a code |
| `find_results` | Whether the caller saved a calculation of exactly this definition and period, draft or published, and when. Never computes (`AGENT-SAVED-RESULTS`) |
| `get_population_summary` | A saved calculation's populations, counted as written, and its score (`RUN-CLIENT-MEASURE-SCORE`) |
| `check_cql` | Translates a library and reports diagnostics, with a diff against a baseline |
| `run_cql` | Runs a library inline and returns its counts, score and the CQL that ran (`AGENT-INLINE-EXPERIMENTS`) |
| `compare_cql` | Runs a baseline and an edit inline, and reports what changed and who moved |
| `save_library` | Saves a draft measure into the user's own `/Workspace` folder and returns a Specification Explorer link that opens it (`AGENT-SAVE-DRAFT-LIBRARY`, `AGENT-EXPLORER-LINK`) |

`run_cql` and `compare_cql` run on the caller's SQL warehouse session through the client's inline path
(`CLIENT-INLINE-WAREHOUSE`). They create temporary views and temporary tables only, and drop them before returning. Their figures
are labelled `experiment`, never the measure's result. The agent runs the CQL it writes without waiting for a
review, and offers the CQL that ran with its results (`AGENT-CQL-REVIEW`).

Result tools take an explicit result-set locator from the Specification Explorer or a publishing Job. No tool reads a
selection or conversation state, so an external client gets the same answers as the Specification Explorer. The agent never
imports the Specification Explorer.

`save_library` saves a variant of a measure in the environment's knowledge. It writes the CQL, its `Library`
resource and a `Measure` derived from the base measure into `cql-drafts/<Name>-<version>` in the user's home, or a
`/Workspace` folder the user names. It writes as the user, through the Workspace API. Includes and value sets stay
in the environment. A draft takes a new name, and the tool refuses a name the environment's knowledge holds. It
never writes an environment's knowledge. A draft is the user's own work, never an official result.

No other tool saves anything: no table, tag, schedule, binding or measure change. Tools for care-gap probes are
planned.

## Skills

`list_skills` and `get_skill(name)` serve longer guidance on demand. Each skill is a folder under `skills/`
holding one `SKILL.md`: `name` and `description` frontmatter over the body. The folder name is the skill's name.
`get_skill` serves the file as it is, and the deploy publishes the same file, so adding a skill is adding a
folder:

| Skill | For |
|---|---|
| `clinical-explain` | Writing a measure's narrative tags in its CQL: the notation, the banned words, the check (`SPEC-EXPLAIN-VOICE`) |
| `population-question` | A population question in the user's words: choose a definition, find and reuse a saved result, report it |
| `what-if` | A what-if scenario: changing a definition, comparing it with the original, and saving it as a draft |
| `explain-cql` | Explaining a define to a clinician from its CQL |
| `cql-authoring` | Writing and editing CQL a measure author would accept (`APP-AUTHORING-SKILL`) |
| `import-quality-measures` | Importing a user's measures and value-set codes into Unity Catalog with `import_measures` (`CONTENT-IMPORT-SKILL`) |
| `measure-job` | Running a measure as a Lakeflow Job, one SQL task per define, and when `materialize()` or a Spark Declarative Pipeline fits better (`AGENT-MEASURE-JOB-SKILL`) |

## Identity

Every tool call runs as the signed-in user, with their token, so Unity Catalog decides what they can read
(`SEC-OBO`). Genie One reaches the App through Unity Gateway: the deploy registers it as an MCP Service with a per-user
connection, and publishes every skill as UC skills and to the workspace skills folder ([deploy guide](../docs/deploy.md#the-agent-in-genie-one),
`DEPLOY-AGENT-REGISTRATION`, `DEPLOY-AGENT-SKILLS`). The App allows any origin for CORS, because MCP clients register it from a browser. The App
uses no cookies or ambient credentials. Every call carries the user's own token, which another page can't
mint.

The agent's requirements are in [docs/requirements.md](docs/requirements.md).

## Build and test

```bash
.venv/bin/python -m pytest -q agent     # the tests of all three components (extra: [test])
scripts/run-app.sh --dev                # runs the MCP server locally on :3002/mcp, with the Specification Explorer
```

`scripts/setup.sh` installs the three components editable. `scripts/test.sh` runs the agent tests.
`scripts/deploy/stage-app.sh` installs all three into the App's payload, `agent/server/build/app`, and into the
Specification Explorer's, for deploy.
