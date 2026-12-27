# Run Log

Every Explorer run is logged to two Delta tables in `<explorer_catalog>.explorer` (`APP-RUN-LOG`). An operator can see who ran what, on which data and warehouse, which defines were computed or reused, how long each step took, and any errors. The log holds no CQL, patient data or result values.

The column definitions are `RUN_COLUMNS` and `STEP_COLUMNS` in `explorer/server/src/cql_databricks_explorer/specification/run_log.py`.

## `explorer.runs`: One Row per Run

| Column | Meaning |
|---|---|
| `run_id` | UUID, also sent to the browser in the run's `done` or `error` frame |
| `user` | the signed-in user's email, from `x-forwarded-email`. Empty in a local run |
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
| `app_version` | the deployed source revision that `scripts/deploy/stage-app.sh` bakes in (`CQL_APP_VERSION`). Empty locally |

## `explorer.run_steps`: One Row per Define

| Column | Meaning |
|---|---|
| `run_id` | joins to `explorer.runs` |
| `library`, `define` | the define |
| `decision`, `reason` | `computed` or `reused`, and why |
| `result_table` | the result table |
| `statement_id` | the warehouse statement ID. Empty when reused |
| `started_at`, `ended_at`, `duration_ms` | the statement's execution time |
| `error` | the error message if this define failed |

## Reading the Log

Query the two tables with SQL or a dashboard. For a computed step's profile, rows and cost, join `explorer.run_steps.statement_id` to `system.query.history.statement_id`.

## Configuration and Grants

Set in `databricks.local.yml`:

- `explorer_catalog`: the catalog holding the `explorer` schema. Defaults to `uc_catalog`.
- `run_log_readers_group`: the group that gets `SELECT` on the `explorer` schema, so on both tables and any later one there. `scripts/deploy/deploy.sh` refuses to deploy while it is empty.

The bundle creates the `explorer` schema with its grants: `USE SCHEMA` and `MODIFY` to the Explorer App's service principal, `USE SCHEMA` and `SELECT` to the readers group. They are the schema's whole grant list, so a grant made on it by hand is revoked by the next deploy. `scripts/deploy/deploy.sh` then runs `scripts/deploy/provision-run-log.py`, in a shared deploy, which creates both tables with `CREATE TABLE IF NOT EXISTS`, fails if their columns differ from the definition, and grants the readers group `USE CATALOG` on `explorer_catalog`, which the bundle doesn't hold. `scripts/deploy/grant-app-access.sh` grants the Explorer App's principal the same. A sandbox keeps no run log, so its `explorer` schema, named after the sandbox, stays empty (`DEPLOY-SANDBOX`).

The App only inserts. It writes in the background, so logging never delays a run. A failed write is logged at ERROR with the run ID (`DEC-RUN-LOG-FAILURE`).
