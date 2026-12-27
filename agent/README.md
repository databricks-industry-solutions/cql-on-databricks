# Agent

The agent is an MCP server over the definitions, results and data this product works with. It reads saved results and runs CQL inline. It saves one thing: a draft measure that the user asks to keep, into a folder of the user's own. It runs as its own App, `mcp-cql-databricks`, at `/mcp`. Any MCP client can use it, including Genie One.

## Components

| Component | Package | What it is |
|---|---|---|
| `service/` | `cql_databricks.agent.service` | The tools, as plain functions over the client. Host-agnostic: it imports nothing that hosts it, and `tests/test_host_agnostic.py` fails if it does |
| `server/` | `cql_databricks.agent.server` | The MCP surface over the service, and the App that serves it |
| `skills/` | `cql_databricks.agent.skills` | One folder per skill, and the code that reads them |

The main modules are `service/src/cql_databricks/agent/service/data.py`, `definitions.py`, `saved.py`, `experiments.py`, `drafts.py` and `model.py`. On the server side, `server/src/cql_databricks/agent/server/mcp.py` publishes every tool and the skill pair on a FastMCP server, `instructions.py` holds the standing instructions every client gets at `initialize`, `app.py` serves only `/mcp`, and `wiring.py` binds the tools to the signed-in user's session and the client.

## Tools

Every tool runs in the default environment (`AGENT-DEFAULT-ENVIRONMENT`). No tool takes an environment argument, and the agent never asks for one. Some tools take a `location` (`store:<catalog>.<schema>` or `folder:<path>`) to read a library from somewhere other than the environment's knowledge.

Result tools take an explicit result-set locator from the Specification Explorer or a publishing Job:

| Tool | What it answers |
|---|---|
| `list_tables` | The output names in one complete result set |
| `get_output` | One define's output: a bounded preview, its row count and its address |
| `query_data` | One read-only `SELECT` or `WITH` statement over those outputs and the environment's data views |
| `get_freshness` | Whether a result exists and when it was computed. It doesn't track source data |
| `get_population_summary` | A saved calculation's populations, counted as written, and its score (`RUN-CLIENT-MEASURE-SCORE`) |

The tools fall into three groups: the result tools, the research tools (which include `save_library`), and the skill pair (`SVC-MCP-TOOLS`). The research tools find a definition, read what was saved, run experiments, and save a draft:

| Tool | What it answers |
|---|---|
| `list_definitions` | Every library in the environment's knowledge, with its title and description. The model matches the user's words and asks them to pick (`AGENT-DEFINITION-DISCOVERY`) |
| `get_definition` | One library's CQL as written, and its declared scoring |
| `list_value_sets` | Every value set the libraries declare, the names it is declared under, and who uses it (`AGENT-VALUE-SET-LOOKUP`) |
| `value_sets_with_code` | The value sets in the terminology that contain a code |
| `find_results` | Whether the caller saved a calculation of exactly this definition and period, draft or published, and when. Never computes (`AGENT-SAVED-RESULTS`) |
| `check_cql` | Translates a library and reports its diagnostics, with a diff against a baseline |
| `run_cql` | Runs a library inline and returns its counts, its score and the CQL that ran (`AGENT-INLINE-EXPERIMENTS`) |
| `compare_cql` | Runs a baseline and an edit inline, and reports what changed and who moved |
| `save_library` | Saves a draft measure and returns a Specification Explorer link that opens it (`AGENT-SAVE-DRAFT-LIBRARY`, `AGENT-EXPLORER-LINK`) |

## Write Rules

- **Only One Save:** `save_library` is the only tool that saves anything. No other tool writes a table, a tag, a schedule, a binding or a measure change.
- **Save a Draft:** `save_library` writes the CQL, its `Library` resource and a `Measure` derived from the base measure into `cql-drafts/<Name>-<version>` in the user's home, or a `/Workspace` folder the user names. It writes as the user, through the Workspace API. Includes and value sets stay in the environment. A draft is the user's own work, never an official result, and it never writes the environment's knowledge. It refuses, writing nothing, when the base is not a measure in the environment's knowledge, the CQL has no library header, the folder is outside `/Workspace`, or the CQL does not translate at the folder's location.
- **Dry Run First:** The agent calls `save_library` with `dry_run=true`, shows the user what it will save and where, and saves only after the user agrees.
- **New Names Only:** A draft takes a new name. The tool refuses a name the environment's knowledge holds, and it refuses a name and version the folder already holds unless `overwrite` is true.
- **Experiments Save Nothing:** `run_cql` and `compare_cql` run on the caller's SQL warehouse session through the client's inline path (`CLIENT-INLINE-WAREHOUSE`). They create temporary views and temporary tables only, and they drop them before returning. Their figures are labelled `experiment`, never the measure's result.
- **Run Without Review:** The agent runs the CQL it writes without waiting for a review, and it offers the CQL that ran with its results (`AGENT-CQL-REVIEW`).
- **No Selection State:** No tool reads a selection or conversation state. An external client gets the same answers as the Specification Explorer, because the result tools take the explicit locator above. The agent never imports the Specification Explorer.

## Skills

`list_skills` and `get_skill(name)` serve longer guidance on demand. Each skill is one folder under `skills/`, holding one `SKILL.md` with `name` and `description` frontmatter. The deploy publishes the same file, so adding a skill is adding a folder.

- `clinical-explain`: writes a measure's narrative tags, with the notation and the check (`SPEC-EXPLAIN-VOICE`).
- `population-question`: answers a population question in the user's words, from a saved result where one exists.
- `what-if`: changes a definition, compares it with the original, and saves it as a draft.
- `explain-cql`: explains a define to a clinician from its CQL.
- `cql-authoring`: writes and edits CQL that a measure author would accept (`APP-AUTHORING-SKILL`).
- `import-quality-measures`: imports measures and value-set codes into Unity Catalog with `import_measures` (`CONTENT-IMPORT-SKILL`).
- `measure-job`: runs a measure as a Lakeflow Job, one SQL task per define (`AGENT-MEASURE-JOB-SKILL`).

## Identity

Every tool call runs as the signed-in user, with their token, so Unity Catalog decides what they can read (`SEC-OBO`). The App uses no cookies or ambient credentials, and every call sends the user's own token. The App allows any origin for CORS, because MCP clients register it from a browser.

The deploy registers the App with Genie One as an MCP Service with a per-user connection, and it publishes every skill as a UC skill and to the workspace skills folder. See [The Agent in Genie One](../docs/deploy.md#the-agent-in-genie-one) (`DEPLOY-AGENT-REGISTRATION`, `DEPLOY-AGENT-SKILLS`).

The agent's requirements are in [docs/requirements.md](docs/requirements.md).

## Build and Test

```bash
.venv/bin/python -m pytest -q agent     # the tests of all three components (extra: [test])
scripts/run-app.sh --dev                # runs the MCP server locally on :3002/mcp, with the Specification Explorer
```

`scripts/setup.sh` installs the three components editable. `scripts/test.sh` runs the agent tests. `scripts/deploy/stage-app.sh` installs all three into the App's payload, `agent/server/build/app`, and into the Specification Explorer's, for deploy.
