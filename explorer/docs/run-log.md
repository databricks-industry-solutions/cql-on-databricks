# Run Log

In a shared deploy, every Explorer run is logged to two Delta tables in `<explorer_catalog>.explorer` (`APP-RUN-LOG`). An operator can see who ran what, on which data and warehouse, which defines were computed or reused, how long each step took, and any errors. The log holds no CQL, patient data, or result values. A sandbox keeps no run log (`DEPLOY-SANDBOX`), and `/api/health` says so.

The column definitions are `RUN_COLUMNS` and `STEP_COLUMNS` in `explorer/server/src/cql_databricks_explorer/specification/run_log.py`.

## `explorer.runs`: One Row per Run

| Column | Meaning |
|---|---|
| `run_id` | UUID, also sent to the browser in the run's `done` or `error` frame |
| `user` | the signed-in user's email, from `x-forwarded-email`. Null in a local run |
| `library`, `version` | the measure |
| `environment` | the environment the run read |
| `period_start`, `period_end` | the measurement period |
| `warehouse_id` | the warehouse the run used |
| `trigger` | `refresh`, `automatic`, or `sweep` for one window of a [rolling sweep](analytics.md#trends) |
| `mode` | `recompute` or `skip_if_computed` |
| `started_at`, `ended_at`, `duration_ms` | the whole run, including compile |
| `compile_ms` | time spent compiling |
| `defines_computed`, `defines_reused` | how many defines were computed and reused |
| `status` | `completed` or `failed` |
| `error` | the error message on failure, truncated |
| `app_version` | the deployed source revision that `scripts/deploy/stage-app.sh` bakes in (`CQL_APP_VERSION`). Null locally |

## `explorer.run_steps`: One Row per Define

| Column | Meaning |
|---|---|
| `run_id` | joins to `explorer.runs` |
| `library`, `define` | the define |
| `decision`, `reason` | `computed`, `reused`, or `cancelled`, and why |
| `result_table` | the result table |
| `statement_id` | the warehouse statement ID. Null when reused |
| `started_at`, `ended_at`, `duration_ms` | the statement's execution time |
| `error` | the error message if this define failed |

## Reading the Log

Query the two tables with SQL or a dashboard. For a computed step's profile, rows, and cost, join `explorer.run_steps.statement_id` to `system.query.history.statement_id`.

## Configuration and Grants

Set in `databricks.local.yml`:

- **`explorer_catalog`:** The catalog that holds the `explorer` schema. It defaults to `uc_catalog`.
- **`run_log_readers_group`:** The group that gets `SELECT` on the `explorer` schema, and so on both tables and any later one there. In a shared deploy, `scripts/deploy/deploy.sh` refuses to deploy while it's empty.

The bundle creates the `explorer` schema with its grants: `USE SCHEMA` and `MODIFY` to the Explorer App's service principal, and `USE SCHEMA` and `SELECT` to the readers group. They are the schema's whole grant list, so the next deploy revokes a grant made on it by hand. In a shared deploy, `scripts/deploy/deploy.sh` then runs `scripts/deploy/provision-run-log.py`, which creates both tables with `CREATE TABLE IF NOT EXISTS`, fails if their columns differ from the definition, and grants the readers group `USE CATALOG` on `explorer_catalog`, which the bundle doesn't manage. `scripts/deploy/grant-app-access.sh` grants the Explorer App's principal the same. A sandbox still gets the schema, named after the sandbox, but it stays empty.

The App only inserts. It writes in the background, so logging never delays a run, and a failed write is logged at `ERROR` with the run ID (`DEC-RUN-LOG-FAILURE`).
