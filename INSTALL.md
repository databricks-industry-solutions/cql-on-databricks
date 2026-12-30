# Install

This page is for a person or a coding agent installing CQL on Databricks to try it. It installs a sandbox, a copy that only you can use (`DEPLOY-SANDBOX`). Install it from inside Databricks, in a notebook or by asking Genie Code (`DEPLOY-WORKSPACE-INSTALLER`), or from a terminal with the Databricks CLI (`DEPLOY-INSTALLER`). To deploy it for your organization, see [docs/deploy.md](docs/deploy.md).

Either way you need:

- A Databricks workspace where Databricks Apps and user authorization for Apps are on. The installer checks both.
- A Unity Catalog catalog you own or hold `MANAGE` on, and a serverless SQL warehouse you can use.

You don't need to be an admin, and you don't need any groups.

## In Databricks (Genie Code or a Notebook)

Ask Genie Code:

> Install https://github.com/databricks-industry-solutions/cql-on-databricks by following the INSTALL.md instructions

Or run the cells below yourself, in a notebook on serverless compute. Nothing else is needed: no CLI, no profile and no token. The installer signs in as you.

**For Genie Code or any agent:** run these cells in order in a notebook on serverless compute. Don't run `scripts/install.sh`, and don't clone anything: the package holds the whole release. Don't check the requirements above by hand, and don't ask for the answers first: `install()` checks the workspace itself and lists each answer it needs, with the choices this workspace offers.

```python
%pip install https://github.com/databricks-industry-solutions/cql-on-databricks/releases/latest/download/cql-databricks-installer.tar.gz
```

```python
dbutils.library.restartPython()
```

```python
from cql_databricks_installer import install
install()
```

The first `install()` changes nothing. It prints each answer it needs, with the choices this workspace offers, and returns them as `{"missing": [...]}`. Ask the user for each one. Never pick one for the user. Then run it with every answer:

```python
install(catalog="<catalog>", sandbox_name="<sandbox name, or empty for none>", warehouse="<warehouse id>")
```

| Answer | What to ask |
|---|---|
| `catalog=` | Which catalog to install into. The choices are the catalogs the user owns or manages |
| `sandbox_name=` | Optional, and tell the user so. The name isolates the sandbox: every schema it makes starts with it (`<name>_data`, `<name>_knowledge`, ...), so it stays apart from any other install in the catalog. Offer the suggested name to confirm, another name, or none (`sandbox_name=""`). With none, the sandbox uses the plain schema names (`data`, `knowledge`, ...), and the install stops if any of them already belongs to someone else |
| `warehouse=` | Which serverless SQL warehouse to use. Show each choice's name with its ID |

If it returns `{"failed": ...}`, a check failed and nothing changed: show the user each failed check and its note for the workspace admin. Any other error names the step that failed. Running `install(...)` again with the same answers is safe once the cause is fixed. Add `plan=True` to see what it will do without changing anything.

It takes about 15 minutes and ends with the example measure's counts and a link. Show the user both, and tell them what it created: three Apps, the schemas (named after the sandbox, if it has a name) and a Volume in their catalog, the example notebooks under `/Shared/cql_databricks/examples`, and the skills in their Genie Code skills folder.

## Install

From a terminal, you also need the [Databricks CLI](https://docs.databricks.com/dev-tools/cli/install.html) and Python 3.12. A checkout of a release tag installs the published release. Any other checkout builds it first, which also needs Python 3.11, JDK 17 and Node 22 or later. Sign in to the workspace with a CLI profile:

```bash
databricks auth login --host <workspace-url> --profile <name>
```

Then:

```bash
git clone https://github.com/databricks-industry-solutions/cql-on-databricks.git
cd cql-on-databricks
git checkout "$(git describe --tags --abbrev=0)"   # the latest release
scripts/install.sh
```

The installer asks for the CLI profile, the catalog, the sandbox's name and the warehouse, and offers the choices the workspace has. The sandbox's name is optional. It isolates the sandbox: every schema the install makes starts with it, so the sandbox stays apart from any other install in the catalog. The installer suggests your user name, and you confirm it with the catalog, type another, or type `-` for no name. With no name, the sandbox uses the plain schema names (`data`, `knowledge`, ...), and the install stops if any of them already belongs to someone else. It checks the workspace, writes `databricks.local.yml` and deploys. Add `--plan` to see what it will do without changing anything.

It takes about 15 minutes. It ends like this:

```text
==> HypertensionBPControl ran over the example patients in 12 s (DEPLOY-FIRST-RUN):
    Initial Population ..., Denominator ..., Denominator Exclusions ..., Numerator ...
==> Open the welcome tour: https://<explorer-app-url>/welcome
```

Open that link. The welcome tour walks you through the product, and each step opens it at a real example.

## For a Coding Agent in a Terminal

Run the installer without prompts, and give it each answer as you get it from the user:

```bash
scripts/install.sh --yes --json [--profile <p>] [--catalog <c>] [--sandbox-name <name, or '' for none>] [--warehouse <id>]
```

| Exit | Meaning | What to do |
|---|---|---|
| 0 | Installed | Show the user the measure's counts and the welcome link |
| 3 | An answer is missing | The JSON lists each missing answer and its choices. Ask the user to pick one, then run it again with that answer. The sandbox name is optional, and its choice `""` is no name: tell the user what the name is for, as in the table above. Never pick a profile, catalog, sandbox name or warehouse for the user |
| 1 | A check failed | Show the user each failed check and the note for their workspace admin. Don't retry until it is fixed |
| 2 | A usage or config problem | Show the message. If `databricks.local.yml` holds other answers, ask the user before changing it |
| Other | The deploy failed | Show the error output. Running the installer again is safe once the cause is fixed |

Tell the user what you ran and what it created: three Apps, the schemas (named after the sandbox, if it has a name) and a Volume in their catalog, the example notebooks under `/Shared/cql_databricks/examples`, and the skills in their Genie Code skills folder.

## After You Install

- **Explorer:** the welcome link above. Open a measure, run it, and trace a count to one patient.
- **Notebooks:** `/Shared/cql_databricks/examples/00_start_here`. Pick the **CQL on Databricks** base environment in the notebook's Environment pane.
- **Genie Code:** in a notebook, ask it to explain a measure's define. The installer published its skills.

## Uninstall

In a notebook, with the answers the install used:

```python
from cql_databricks_installer import uninstall
uninstall(sandbox_name="<sandbox name>", catalog="<catalog>")             # prints what it removes, and changes nothing
uninstall(sandbox_name="<sandbox name>", catalog="<catalog>", yes=True)   # removes it
```

For a sandbox with no name, pass `sandbox_name=""`. The uninstall then removes the plain-named schemas only if they're the sandbox's own.

From a terminal:

```bash
scripts/deploy/uninstall.sh          # prints what it removes, and changes nothing
scripts/deploy/uninstall.sh --yes    # removes it
```

Your catalog stays. Everything the install made in it goes, results included (`DEPLOY-UNINSTALL`).
