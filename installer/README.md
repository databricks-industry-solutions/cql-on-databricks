# CQL on Databricks installer

`cql-databricks-installer` installs a CQL on Databricks sandbox from a Databricks notebook, as the notebook's user
(`DEPLOY-WORKSPACE-INSTALLER`, `DEPLOY-SANDBOX`). It needs no CLI, no profile and no token. Genie Code runs it when you
ask: "Install https://github.com/databricks-industry-solutions/cql-on-databricks by following the INSTALL.md instructions".

```python
%pip install https://github.com/databricks-industry-solutions/cql-on-databricks/releases/latest/download/cql-databricks-installer.tar.gz
dbutils.library.restartPython()
```

```python
from cql_databricks_installer import install
install()   # each missing answer, with its choices; changes nothing
install(catalog="main", sandbox_name="pat_lee", warehouse="0123456789abcdef")
```

It ends on the example measure's counts and the Specification Explorer's welcome link. `uninstall(sandbox_name=..., catalog=...,
yes=True)` removes what it made (`DEPLOY-UNINSTALL`).

## What it does

The wheel carries one release (`DEPLOY-RELEASE-ARTIFACTS`) and the repository files the deploy reads, at their paths in
the repository. It runs the deploy's steps in the order `scripts/deploy/deploy.sh` runs them for a sandbox, each the
same code the laptop deploy runs:

- the preflight, `scripts/deploy/preflight.py` (`DEPLOY-PREFLIGHT`)
- staging, `scripts/deploy/stage-compiler.sh` and `stage-app.sh`
- the Volume, `runtime_artifacts.py`; the base environment, `base_environment.py`; the functions the arrays lowering calls, `register_uc_udfs.py`
- the App grants, `app_grants.py`; the notebooks, `publish_examples.py`; the skills, `publish_skills.py`
- the default environment, `provision-examples.py`; the first run, `first_run.py`, through the notebook's token exchange

A notebook can't run `databricks bundle deploy`, so `bundle.py` reads the resources from the release's `databricks.yml`
and makes each one through the SDK by name: the schemas and Volumes with their grants, the three Apps, and the
maintenance Job. A resource kind, key or reference it does not make stops it (`SVC-DEPLOY-BUNDLE`).

## Components

| File | What it is |
|---|---|
| `src/cql_databricks_installer/deploy.py` | `install()` and `uninstall()`: the answers, the steps, the result |
| `src/cql_databricks_installer/bundle.py` | `databricks.yml` read and made through the SDK |
| `src/cql_databricks_installer/payload.py` | The carried release, copied to local disk, with the deploy's modules importable |
| `build.sh` | Builds the installer over `build/release/` as `build/installer/cql-databricks-installer.tar.gz` |

## Build and test

```bash
scripts/release/build.sh      # or a release tag's scripts/release/prepare.sh
installer/build.sh            # build/installer/cql-databricks-installer.tar.gz
scripts/test.sh               # includes installer/tests
```

A tag `v<version>` attaches it to that tag's GitHub Release through the release workflow
(`.github/workflows/release.yml`). It is published nowhere else. `releases/latest/download/cql-databricks-installer.tar.gz`
is the newest release's, and `releases/download/v<version>/cql-databricks-installer.tar.gz` is one release's. A
pre-release tag, such as `v0.4.0rc1`, makes a GitHub pre-release, which `latest` skips: to test a branch, install its
installer by the tag's URL.
