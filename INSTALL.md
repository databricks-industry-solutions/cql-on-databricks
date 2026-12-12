# Install CQL on Databricks

This page is for a person or a coding agent installing CQL on Databricks to try it. It installs a sandbox, a copy that
only you can use (`DEPLOY-SANDBOX`, `DEPLOY-INSTALLER`). To deploy it for your organization, see
[docs/deploy.md](docs/deploy.md).

## What you need

- A Databricks workspace where Databricks Apps and user authorization for Apps are on. The installer checks both.
- A Unity Catalog catalog you own or hold `MANAGE` on, and a serverless SQL warehouse you can use.
- On your machine: the [Databricks CLI](https://docs.databricks.com/dev-tools/cli/install.html) and Python 3.12.
  A checkout of a release tag installs the published release. Any other checkout builds it first, which also needs
  Python 3.11, JDK 17 and Node 22 or later.
- A CLI profile for the workspace:

  ```bash
  databricks auth login --host <workspace-url> --profile <name>
  ```

You don't need to be an admin, and you don't need any groups.

## Install

```bash
git clone https://github.com/databricks-industry-solutions/cql-on-databricks.git
cd cql-on-databricks
git checkout "$(git describe --tags --abbrev=0)"   # the latest release
scripts/install.sh
```

The installer asks for the CLI profile, the catalog, the sandbox's name and the warehouse, and offers the choices the
workspace has. It suggests your user name as the sandbox's name, and you confirm it with the catalog. Every schema
the install makes starts with that name. It checks the workspace, writes `databricks.local.yml` and deploys. Add `--plan` to see what it will do without
changing anything.

It takes several minutes. It ends like this:

```text
==> HypertensionBPControl ran over the example patients in 12 s (DEPLOY-FIRST-RUN):
    Initial Population ..., Denominator ..., Denominator Exclusions ..., Numerator ...
==> Open the Visualizer's welcome page: https://<visualizer-app-url>/welcome
```

Open that link. The welcome page walks you through the product, and each step opens it at a real example.

## For a coding agent

Run the installer without prompts, and give it each answer as you get it from the user:

```bash
scripts/install.sh --yes --json [--profile <p>] [--catalog <c>] [--sandbox-name <name>] [--warehouse <id>]
```

| Exit | Meaning | What to do |
|---|---|---|
| 0 | Installed | Show the user the measure's counts and the welcome link |
| 3 | An answer is missing | The JSON lists each missing answer and its choices. Ask the user to pick one, then run it again with that answer. Never pick a profile, catalog, sandbox name or warehouse for the user |
| 1 | A check failed | Show the user each failed check and the note for their workspace admin. Don't retry until it is fixed |
| 2 | A usage or config problem | Show the message. If `databricks.local.yml` holds other answers, ask the user before changing it |
| Other | The deploy failed | Show the error output. Running the installer again is safe once the cause is fixed |

Tell the user what you ran and what it created: three Apps, schemas named after the sandbox and a Volume in their catalog, the example
notebooks under `/Shared/cql_databricks/examples`, and the skills in their Genie Code skills folder.

## After you install

- **Visualizer:** the welcome link above. Open a measure, run it, and trace a count to one patient.
- **Notebooks:** `/Shared/cql_databricks/examples/00_start_here`. Pick the **CQL on Databricks** base environment
  in the notebook's Environment pane.
- **Genie Code:** in a notebook, ask it to explain a measure's define. The installer published its skills.

## Uninstall

```bash
scripts/deploy/uninstall.sh          # prints what it removes, and changes nothing
scripts/deploy/uninstall.sh --yes    # removes it
```

Your catalog stays. Everything the install made in it goes, results included (`DEPLOY-UNINSTALL`).
