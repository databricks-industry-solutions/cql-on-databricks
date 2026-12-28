# Installer

`cql-databricks-installer` is a Python package that installs a sandbox from a Databricks notebook. It is attached to each GitHub Release. For what users do with it, see [INSTALL.md](../INSTALL.md) and the [deploy guide](../docs/deploy.md).

## Why a Notebook

The installer makes a first install as short and painless as it can be: one sentence to Genie Code, or three notebook cells, and about 15 minutes later a working sandbox. The terminal install makes the same sandbox, but it needs a laptop with the Databricks CLI, a signed-in CLI profile, and Python 3.12, plus Python 3.11, JDK 17, and Node 22 or later when the checkout isn't a release tag. A notebook needs none of that setup, because it already meets the install's two needs:

- **The User's Own Sign-In:** A sandbox belongs to the person who installs it (`DEPLOY-SANDBOX`), and the first run reaches the compiler App as that person (`DEPLOY-FIRST-RUN`). A notebook already runs as its user, and the Databricks SDK signs in there with no profile or token, so the install never handles a credential (`DEPLOY-WORKSPACE-INSTALLER`).
- **A Built Release:** The Apps and the client run from built artifacts, and serverless compute has no Node or Python 3.11 to build them. The package holds a release that is already built and checked (`DEPLOY-RELEASE-ARTIFACTS`), so the notebook builds nothing.

A notebook is also where Genie Code works, so an agent can run the same cells for a user who only asks for the install. The notebook's one cost is the bundle deploy, which the installer has to do itself (see the next section).

## What the Package Contains

The wheel contains one release (`DEPLOY-RELEASE-ARTIFACTS`) and the repository files the deploy reads, at their paths in the repository. The CLI signs in only with a profile or a token, so a notebook can't run `databricks bundle deploy`. Instead, `bundle.py` reads the resources from the release's `databricks.yml` and makes each one through the SDK by name. It stops on a resource kind, key, or reference it does not make (`SVC-DEPLOY-BUNDLE`).

## Components

| File | What it is |
|---|---|
| `src/cql_databricks_installer/deploy.py` | `install()` and `uninstall()`: the answers, the steps, and the result |
| `src/cql_databricks_installer/bundle.py` | `databricks.yml` read and made through the SDK |
| `src/cql_databricks_installer/payload.py` | The wheel's release, copied to local disk, with the deploy's modules importable |
| `build.sh` | Builds the installer over `build/release/` as `build/installer/cql-databricks-installer.tar.gz` |

## Build and Test

```bash
scripts/release/build.sh      # or, on a release tag, scripts/release/prepare.sh, which makes build/release/
installer/build.sh            # build/installer/cql-databricks-installer.tar.gz
scripts/test.sh               # includes installer/tests
```

`build.sh` refuses to run unless `build/release/` holds a checked release. It writes the archive with a fixed name, so `releases/latest/download/cql-databricks-installer.tar.gz` always means the newest release.

## Release Assets

A tag `v<version>` attaches the installer to that tag's GitHub Release through the release workflow (`.github/workflows/release.yml`). `scripts/release/publish.sh` attaches it too when a release is made from a laptop. The installer is published nowhere else. `releases/download/v<version>/cql-databricks-installer.tar.gz` is one release's installer.
