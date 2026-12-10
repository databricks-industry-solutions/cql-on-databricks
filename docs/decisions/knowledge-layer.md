# Knowledge layer and the Visualizer (proposed)

Status: agreed. `RENAME-VISUALIZER`, `APP-READ-ONLY`, `KNOWLEDGE-LINK-IDENTIFIER` and `APP-VISUALIZER-URL` are built; the rest is not. The steps are in the [roadmap](../roadmap.md#knowledge-layer-and-the-visualizer),
with the open decision `DEC-VERIFICATION-SURFACE`. When a step is built, its requirements move into their
registries and the docs that describe the product change with it.

An organization's clinical knowledge is the CQL it writes and the measures it imports from the organizations that
publish them. This design makes that knowledge something Genie can find, explain and run, and that a clinician
can check. The Visualizer, formerly the Designer, opens and runs what a link names, and nothing in it edits.

## Problem

- **Genie can't see the knowledge.** Business users ask questions in Genie One. The libraries in an
  environment's `knowledge` reach Genie only when it happens to call one of the agent's tools.
- **The Visualizer does too much.** It authors, runs and reads, and each part makes assumptions about how an
  organization works. Authoring is better done by Genie Code and Genie One, with tools.
- **Knowledge has no way in.** `DEC-NO-CONTENT-PUBLISHING` kept the product from ever writing an environment's
  `knowledge`, to keep the product small. But a store that people share needs a way to put content into it.

## An environment brings the parts together

This is unchanged (`DEC-ENVIRONMENT`). An environment is a tagged catalog with standard schemas: `data`,
`knowledge` (libraries, measures and value sets), `results` and `draft_results`. A run that names no environment
uses the default one. A run that doesn't use an environment gets each of these through a resolver it is given
([concepts](../concepts.md#resolvers)).

## The store stays. Pages explain it

The `knowledge` tables stay the only copy of the CQL that runs. Pages can't replace them:

| A run needs | The `knowledge` tables | Pages |
|---|---|---|
| A copy per environment, so PROD and UAT can hold different versions | One `knowledge` schema per catalog | Account-wide, organized by domain |
| An exact name and version, for the library and each include | Rows | No version history |
| A grant boundary on who changes PROD's knowledge | The schema's grants | Access comes from the domain. By default every account user may publish |
| Official results that match the libraries they came from | The library is a row in the same catalog | A Page can change at any time |
| CQL and ELM the compiler can read | Yes | Rich text for people |

Pages are where Genie learns what the knowledge means. Genie One prefers a Page over what it learns on its own,
and cites it.

- **One Page per clinical topic**, such as diabetes, hypertension or depression. People write it, and Genie Code can
  draft it. It says what the organization knows about the topic and links to the definitions that compute it.
- **A domain for clinical knowledge.** Its curators certify the Pages they vouch for. Who may publish Pages there is
  an account setting, the implementer's to restrict.
- **Synonyms** map a user's words ("diabetic", "A1c control") to the topic.
- **No Page holds the CQL.** A Page links to it.
- **Every link is checked.** A link the store can't resolve is reported, so a Page doesn't silently point at a
  removed library.

## Identifiers

A link names a library by its CQL identifier, with or without a version:

- **Name and version** read exactly that version.
- **A name alone** reads the newest version in the environment's `knowledge` (`KNOWLEDGE-RESOLVE-API`).

The identifier says *what*, and the environment says *where*. The same library can be in PROD and UAT, so an
identifier doesn't need to be unique across environments. A link names an environment only when it means one.
Otherwise it opens in the caller's environment, which for most users is the default.

## Publishing

This replaces `DEC-NO-CONTENT-PUBLISHING`. That decision kept the product small. But a shared store needs a way to
put content into it, and writing a library into a table is little to maintain.

- **A tool writes into an environment's `knowledge` as the caller.** Unity Catalog grants decide who may. Most
  organizations will grant it to a few people, such as engineering.
- **A published name and version is never overwritten.** A change is a new version.
- **The skill asks first.** It shows what will be written, and where, and waits for the user to confirm.
- **Review and audit beyond that stay the organization's.** That means its grants, the Unity Catalog audit log,
  and its curators certifying Pages.
- **Importing a published measure is one path.** With the import skill, Genie Code reads a measure package the
  user names and imports it into a folder of the user's own or straight into an environment. The skill asks the
  user to confirm they may use the content under its owner's terms.

## The Visualizer

The Visualizer is the application's name throughout the repository and the deployed App (`RENAME-VISUALIZER`).

- **Read-only.** It opens a library from an environment's `knowledge` or from a workspace folder, and doesn't edit
  it. There is no editor, auto-save, New, Save As or read-only banner.
- **It still runs.** A run writes the user's own draft results, as today.
- **A URL opens it.** The URL can name an environment, a location (`store:` or `folder:`), a library by identifier,
  and a define. Without an environment it opens in the default. So a link in a Page, a tool's answer or a message
  opens the same view.
- **Experiments can be shared.** An experiment is a library in the author's workspace folder. Workspace folder
  permissions decide who can open it. Each person who opens it runs it as themselves, so their numbers come from
  the data they can read. Any include the folder doesn't hold comes from the environment's `knowledge`.

## Genie

- **Genie One leads.** It finds a topic's Page, follows its link, and uses the agent's tools to explain, run,
  compare, save a draft or publish. It runs as the user (`SEC-OBO`).
- **Skills explain the product to Genie.** They cover how to read the knowledge and the Pages, how to run and
  compare, how to publish, how to build a Visualizer link, and which tools do what. The deploy publishes them where
  Genie One and Genie Code load skills (`DEPLOY-AGENT-SKILLS`).
- **Genie inside the Visualizer.** The aim is to replace the assistant drawer with Genie One's own view, which the
  Genie One MCP server returns from `view_ask`. The Visualizer would host it with the open library, environment and
  define as context. A test decides it first. As documented, a `view_ask` call gets its context only as question
  text, and nothing says it can call custom MCP tools or load skills. The drawer stays until the test shows Genie
  One can run the agent's tools from there.

## Verification

Clinicians still verify the logic before anyone relies on it. The Visualizer shows the CQL and its results, and
Pages carry a curator's certification. Two things are open (`DEC-VERIFICATION-SURFACE`): whether verification is a
view in the Visualizer or an App of its own, and what a sign-off records about the exact library version.
Publishing doesn't wait for a sign-off.
