# Knowledge Layer and the Specification Explorer

The Specification Explorer opens and runs the clinical knowledge that an environment or a workspace folder holds. It does not edit that knowledge. This record says why knowledge stays in tables, why the Explorer is read-only, and how Genie uses the same knowledge. The rules are in the [requirements registries](../../docs/requirements.md).

## Why Knowledge Stays in Tables

The `knowledge` tables (`library`, `measure`, and `valueset`) hold the only copy of the CQL that runs. A run needs an exact name and version for each library and each include, and a table gives each one a row. Each environment holds its own copy, so PROD and UAT can hold different versions. The schema's grants decide who changes the knowledge.

## Why the Explorer Is Read-Only

Nothing a user runs writes an environment's `knowledge` (`DEC-NO-CONTENT-PUBLISHING`). Publishing is a hand-off from one person's work to the organization's, and it needs review, approval, immutable releases, and an audit trail. The customer's own change control owns that. Building it here would rebuild the specialized stack the product replaces (`APP-COMMODITIZE`).

The Explorer therefore opens a library from an environment's `knowledge` or from a workspace folder, and it shows the library with no editor, no auto-save, and no New or Save As. A run still writes the user's own draft results. Authoring is left to Genie Code and Genie One, which reach the agent's tools.

## Identifiers and Links

A link names a library by its CQL identifier, with or without a version. A name and version read exactly that version. A name alone reads the newest version at the location (`KNOWLEDGE-LINK-IDENTIFIER`).

The identifier says what, and the environment says where. The same library can sit in PROD and UAT, so an identifier does not need to be unique across environments. A URL can name an environment, a location (`store:` or `folder:`), a library, and a define. Without an environment, the link opens in the caller's default environment. A link in a Genie answer or a message therefore opens the same view as a link in the Explorer (`APP-EXPLORER-URL`).

## Experiments in Folders

An experiment is a library in its author's workspace folder. The folder's permissions decide who can open it. Each person who opens it runs it as themselves, so the numbers come from the data that person can read. Any include the folder does not hold comes from the environment's `knowledge`.

## Genie

Genie One leads, and it runs as the user (`SEC-OBO`). It uses the agent's tools to explain, run, compare, and save a draft. Skills explain the product to Genie One and Genie Code, and the deploy publishes them (`DEPLOY-AGENT-SKILLS`). The Genie panel hosts Genie One's own view inside the Explorer (`APP-GENIE-PANEL`), as [genie-panel.md](genie-panel.md) describes.

## Verification

Clinicians check the logic before anyone relies on it. The Explorer shows the CQL and its results, so a reviewer can read both.
