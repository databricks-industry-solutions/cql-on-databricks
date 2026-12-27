# Common

`cql-databricks-common` (`cql_databricks_common`) is the shared server library (`COMMON-LIBRARY`). It holds functionality needed by multiple features. The Specification Explorer server, the UI App, the agent and the scripts in `scripts/` use it. The client (`cql_databricks.*`) does not depend on it.

A module belongs here only when two or more features import it.

## Modules

| Module | What it does | Used by |
|---|---|---|
| `config.py` | Reads settings from the environment: the compiler endpoint and token, catalogs, the warehouse, the local Spark remote | Specification Explorer, agent, scripts |
| `workspace.py` | One process-wide Databricks SDK client, and the forwarded user identity (`SEC-WS-CLIENT-SHARED`, `SEC-OBO`) | Specification Explorer, agent, scripts |
| `compiler.py` | HTTP client for the Compiler Service App (`/translate`, `/capabilities`, `/health`) | Specification Explorer, agent, scripts |
| `app_auth.py` | Chooses the credential for a compile endpoint: the process identity for a deployed App, a static token for a local host (`SEC-APP-TO-APP`) | `compiler.py` |
| `databricks_profile.py` | Finds the CLI profile from `--profile`, then `databricks.local.yml`, then `DATABRICKS_CONFIG_PROFILE`. Standard library only | Scripts, `scripts/lib/databricks-profile.sh` |
| `local_env.py` | Builds the environment for a local run from `databricks.local.yml` and `.env` (`SVC-LOCAL-CONFIG-BUNDLE`) | Specification Explorer, `scripts/lib/local-env.sh` |
| `environments.py` | The environments each signed-in user can see, kept for the App's process (`CLIENT-ENVIRONMENT-CACHE`). One user's list is never handed to another (`SEC-OBO`) | UI App, Specification Explorer |
| `warehouse.py` | The App's SQL warehouse sessions, one per identity per warehouse, kept until the process shuts down (`RUN-CLIENT-SESSION-REUSE`) | UI App, Specification Explorer |

## Build and Test

`scripts/setup.sh` installs it into the root venv with its `test` extra. Then:

```bash
scripts/test.sh                       # includes the common tests
.venv/bin/python -m pytest -q common  # these tests only
```
