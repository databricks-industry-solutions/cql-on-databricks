# Environments

Status: agreed in review. It overlays
[providers.md](providers.md): what that record says about role interfaces, relations, the compile request,
identity and overlay stands, except where this record replaces it. The requirements it settles are written
in their registries.

## Problem

A run needs data, terminology, knowledge and somewhere to keep results. A workspace with several data sources makes
every notebook and tool name one, and business users in Genie and the Specification Explorer are asked to choose among sources
they should never see. A user's results need a place of their own, and official results must be trusted by
everyone who reuses them.

A customer's data and knowledge already sit in schemas and catalogs of their own, next to tables that have nothing
to do with this product. Requiring one catalog per environment, with fixed schema names, makes a customer copy or
wrap what they have, and it gives a trial on a shared catalog no room.

## Decision

Everything runs in an **environment**. An environment is the Unity Catalog objects tagged with its name. Each
member carries a role: data, knowledge (which holds terminology), draft results or official results. A client with
nothing named runs in the default environment, so no business user is ever asked which one.

### Terms

| Term | Means |
|---|---|
| Environment | The catalogs, schemas and tables tagged with one name, each member with its role |
| Member | An object in an environment that has a role |
| Resolver | Anything that answers a role or picks an environment. The role interfaces are `DataResolver`, `TerminologyResolver`, `KnowledgeResolver` and `ResultResolver`, and every implementation also ends in `Resolver`. `EnvironmentResolver` finds an environment and returns its four role resolvers. "Provider" is retired as a term |
| Published | What runs bind to by name: the data and knowledge tables and views. Business users and Genie read these |
| Draft | A library in a workspace folder of the user's own, which the Specification Explorer opens and runs (`APP-WORKSPACE-FOLDER`). Its results go to the draft schema |
| Sandbox | A deploy for the deployer alone, to try the product (`DEPLOY-SANDBOX`) |

### The tags

| Tag | Goes on | Holds |
|---|---|---|
| `cql_databricks_environment` | A catalog or a schema | The environment's name. Everything under it inherits it |
| `cql_databricks_role` | A schema or a table | `data`, `knowledge`, `draft` or `official`. The nearest tag wins |
| `cql_databricks_environment_default` | A catalog or a schema in the environment | `true` on the default environment |

The rules:

- A different name lower down fails loud, so an object belongs to at most one environment.
- `draft` and `official` go on a schema only. A table inside such a schema cannot change its role.
- An object with no role is not a member. A schema a user creates in an environment's catalog is ignored.
- One environment's members may sit in different catalogs.
- A data table's FHIR type is its name in lower case (`condition`). `change_log` is its change log.
- The knowledge tables are `library`, `measure` and `valueset`. Other names in a knowledge schema are ignored.
- There is no version tag. Binding checks each table's shape (`DATA-MODEL-SUBSET`).

An environment fails loud when a run resolves it, naming every rule it breaks: a missing role, more than one draft or
official schema, one FHIR type or knowledge table found twice, `draft` or `official` on a table, a name or default
tag on a table, or a role that is not one of the four. Two defaults fail, naming both. No default fails, naming the
tag, when a default is needed. An environment that breaks a rule does not hide the others. The Specification Explorer's picker
lists it with its problems.

The role tag is what makes this safe. In a shared deploy the role and default keys are governed tags, which only the
project's admins can assign (`DEPLOY-ENVIRONMENT-TAG-POLICIES`). The name key is a plain tag: names are free-form, and
a governed tag takes only the values its policy lists. Every user may create tables in the draft schema, and each such
table inherits the draft role and cannot take another. So no grant a user holds can make their object data,
knowledge or an official result. Owning a catalog or a schema is not enough to make it part of an environment.

### Discovery

Environments are found with one statement, as the caller, over `system.information_schema.catalog_tags`,
`schema_tags` and `table_tags`, and the table lists of every schema whose role is data or knowledge. Only objects the
caller can see are found. On a workspace with 24 catalogs and 2,518 tables the statement took about 2 seconds on the
warehouse, against about 1 second for the earlier catalog-only query. An App keeps each user's list for 300 seconds
(`CLIENT-ENVIRONMENT-CACHE`), so a user pays it once per five minutes, not once per call.

The client checks once per process whether the role and default keys are governed. A shared deploy's Apps refuse
every lookup while one of them is known not to be governed. A sandbox's Apps, notebooks and Jobs warn (`CLIENT-ENVIRONMENT`).

### Members

| Role | Holds | Who writes |
|---|---|---|
| `data` | One table or view per FHIR type, named for the type in lower case, returning the resource as a `resource` struct and optionally `patient_id`, `min_date` and `max_date` (`BIND-CONTRACT`, `DATA-SUBJECT-KEY`, `BIND-PREFILTER`), and `change_log` | The customer. The deploy and the shipped sources' population lander, as tables, for the environments this repository ships |
| `knowledge` | `library`, `measure` and `valueset(valueset_id, system, code, version)` | The deploy, as tables, for the environments this repository ships. Otherwise whoever the implementer grants. Nothing a user runs in the product writes it (`DEC-NO-CONTENT-PUBLISHING`) |
| `official` | Official results, reused by every identity: runs that bind only the environment's own resolvers | Whoever the implementer grants: publishing Jobs |
| `draft` | Each user's own results, in one shared schema | The Specification Explorer, as the user. The agent's tools read it |

Terminology is knowledge. A schema is the grant boundary, and value sets have the same readers and writers as
libraries and measures, and no patient data. Patient data and results, which derive from it and are written per user,
stay apart. Where value sets have writers of their own, put `valueset` in a schema of its own with the knowledge
role, or grant `MODIFY` on the table.

A role on a table lets a customer bring what they have. A customer may tag the FHIR tables in an existing schema one
by one and leave the other tables there out. A customer whose data needs a reshape defines views in a schema it
tags `data`, over tables in any catalog (`BIND-PUBLISH`).

### Results

A result's identity is what it computes (`RUN-CLIENT-RESULT-IDENTITY`). A run finds results through its result
resolver, in two layers, in order (`RUN-CLIENT-RESULT-OWNERSHIP`, `CLIENT-RESULT-RESOLVER`):

- **Its own.** The writer, a user or a service principal, owns each table it creates, and the name carries its
  digest: `<library>_<define>_<16 fingerprint hex>_<8 writer hex>`. In its own schemas a run reuses only tables its
  own identity owns. Unity Catalog shows a caller only what it holds a privilege on, and a view can return different
  rows to different callers, so a fingerprint match across identities proves nothing about the rows.
- **The official ones**, in the official schema, whoever wrote them. The official schema is the authority, trusted
  by construction like the published tables: the implementer decides who may write it, through grants. Its tables
  carry the row filters and column masks of the data they derive from, a deployment concern, so each reader sees
  its own rows. A writer of official results must read the data unfiltered. Only results this client wrote, with its
  fingerprint, are reused. Another engine's are read under grants. The governed role tag keeps anyone else from
  making a schema official.
- None found: the run computes, and a store writes the result to its own destination.

The resolver owns the chain. A run never composes layers. `EnvironmentResolver` builds them: `results(env)` reads
both layers and writes nothing, for the agent's tools and inline runs. `draft_store(env)` also writes the caller's
own into the draft schema, for the Specification Explorer. `official_store(env)` writes the official schema, for publishers. A
notebook may pass a store over a schema of its own. The client manages no other sandbox.

- Users get `USE SCHEMA` and `CREATE TABLE` on the draft schema, and no `SELECT` or `MODIFY` on it. The maintenance
  Job (`RUN-CLIENT-MAINTENANCE`) holds `MANAGE` on the default environment's and expires its tables.
- The draft schema is one schema. Retention keeps it under the 10,000-table limit per schema. A create refused
  because the schema is full fails, saying to shorten retention or run the cleanup.
- `official_store` writes a run only when it binds nothing but the environment's own resolvers: every library from
  its knowledge, every value set from its `valueset` table, every retrieve from its data. CQL text, `%%cql` cells, a
  folder library, value sets from a volume, a DataFrame or a custom resolver is refused before it computes, naming
  what it bound. `%%cql` and `cql()` keep nothing.
- A value set enters a kept result's identity as a digest of its codes, read in one query per kept run, so a value
  set edited in a volume or republished in place recomputes and an unchanged one is reused
  (`CLIENT-RESOLVER-IDENTITY`). The compile response lists each recipe's value sets and the client completes the
  fingerprint from the relations the binding created. Data enters by name.
- Concurrent writers of one result write the same rows to the same table, so a collision costs duplicate work or
  one failed writer, never a wrong result. The writer looks the result up again right before writing and after a
  conflict, and reuses it if it is done.

### Binding at the call site

`describe` reports every call site: each data retrieve, each value set reference and each library include, with
the library (name and version) and define it is in, and its request (`BIND-RETRIEVE-REQUEST`). A resolver binds
each site to a relation by its id, so a custom resolver can choose per site. Relations are tables, views, volume
folders and DataFrames. SQL functions are not a relation kind.

The compiler stays pure: it never calls a resolver or reads the catalog. It reports sites and takes answers.
Each role in the compile request carries a rule, a map by site id, or both. For each site the compiler uses the
map entry if there is one, else the rule. An environment binds each role to its own relations
(`BIND-PUBLISHED-VIEW`):

| Role | Binds |
|---|---|
| Data, in one schema whose role is data and whose tables all keep it | By rule, `<catalog>.<schema>.<type>`: one compiler call |
| Data, anywhere else | Per site, each retrieve to its type's table: `describe` first, then compile with the map, so the CQL is translated twice |
| Terminology | By rule, its `valueset` table |
| Knowledge | Read by the client from its `library` and `measure` tables. Its identity is the `library` table's schema |

The fingerprint covers the relation each site was bound to, whether it came from the rule or the map.

### Deployment

- The runtime schema lives in the catalog the deployer chooses, `uc_catalog`.
- The deploy builds the default environment in `uc_catalog` as four schemas, `data`, `knowledge`, `results` and
  `draft_results`, tagged with the name and their roles (`DEPLOY-DEFAULT-ENVIRONMENT`). The catalog carries no tag. A
  shared deploy keeps these names, so results already kept keep their identities and stay reusable.
- The deploy tags an environment the default only if no other environment the deployer can see is.
- An earlier layout tagged `uc_catalog` itself. The deploy tags the schemas first, then removes those catalog tags.
- A sandbox names itself (`sandbox_name`). Every schema it makes, and its environment's name, carry that name as a
  prefix, so sandboxes from different workspaces may share one catalog. It makes no tag policy, so its keys are
  plain tags, and its Apps only warn about them. It keeps no Specification Explorer run log, and its `explorer` schema stays
  empty.
- The large synthetic population is a second environment, as schemas of its own prefixed `large_` in a catalog its
  caller names (`DATA-SYNTH-LARGE`).
- No App's service principal reads an environment. The Specification Explorer and the agent read knowledge, data and results as
  the signed-in user (`DEPLOY-APP-GRANTS`, `KNOWLEDGE-LAKE-DIRECT`). Their principals hold only `USE CATALOG`, which
  the Apps platform needs to install the client wheel from the runtime volume.

### Who picks the environment

| Caller | Environment |
|---|---|
| Specification Explorer | The one the user picks. There is no data-source picker |
| Genie One in the Specification Explorer's Genie panel | The one picked in the Specification Explorer, told to Genie One as context. Never asked |
| Agent tools from Genie or MCP | The default, always. No tool takes an environment argument |
| Notebooks and Jobs | The default, or one named in `connect()`, or resolvers passed in |

## What this replaces

| Replaced | By |
|---|---|
| Schema tags `cql_databricks_data_source`, `_terminology`, `_knowledge`, and `TaggedResolver` | The name and role tags, and `EnvironmentResolver` |
| One catalog per environment, tagged with the name, a layout version and the default | The name on a catalog or a schema, inherited, and a role on each member |
| `cql_databricks_environment_version` and the client's supported layouts | Shape checks at binding (`DATA-MODEL-SUBSET`) |
| The catalog comment as the environment's description | Nothing. The picker shows the name and any problems |
| The Specification Explorer's principal reading knowledge as itself | Knowledge read as each user, held per user |
| `catalog_scopes`, and the scope as result trust boundary (`DEC-RESULT-SCOPE`) | The environment. Results are read from its official schema or the caller's own tables in its draft schema |
| `retrieve_<Type>` functions, `FunctionRelation`, named arguments, the layout and parameter queries | Published tables and views bound by name |
| `publish_data_source` writing functions (`BIND-PUBLISH`) | It writes the mapping as views in a data schema |
| Per-user result schemas | The draft schema with object isolation |
| The function branch in `DEC-PROVIDER-RELATION` | Views only for the Apps, and per-site choice through a custom resolver in notebooks and Jobs |
| `DEC-NOTEBOOK-DEFAULT-RESOLVER` | Settled: the default environment |
| `DEC-PUBLISHED-STORE-LOCATION` | Settled: the environment's members, by role |
| Provider names (`DataProvider`, `TerminologySource`, `KnowledgeSource`, `ResultStore`, `CLIENT-*-PROVIDER` IDs) | `*Resolver` names |

Kept from commit `c78e8e7`: the role interfaces (renamed), the relation kinds except functions, `Layered`
terminology, the compile request by role, the identity of bound relations in the fingerprint, overlays, the
volume and DataFrame reshape, the Delta result store.

## Requirements

With the renamed role IDs `CLIENT-DATA-RESOLVER`, `CLIENT-TERMINOLOGY-RESOLVER`, `CLIENT-KNOWLEDGE-RESOLVER`,
`CLIENT-RESULT-RESOLVER`, `CLIENT-RESOLVER-READ-WRITE`, `CLIENT-RESOLVER-OVERLAY` and `CLIENT-RESOLVER-IDENTITY`.

| ID | Says |
|---|---|
| `CLIENT-ENVIRONMENT` | An environment is the objects its name and role tags make members, with the rules above. Every run is in exactly one |
| `CLIENT-ENVIRONMENT-RESOLVER` | `EnvironmentResolver` finds environments in one statement, picks the default or a named one, and fails on two defaults, none, or an environment that breaks a rule |
| `CLIENT-ENVIRONMENT-CACHE` | An App keeps each user's environments for 300 seconds |
| `CLIENT-RESOLVERS` | The role interfaces and their naming |
| `DATA-ENVIRONMENT-LAYOUT` | The tables each role holds, by name, and where they may sit. No store schemas |
| `BIND-PUBLISHED-VIEW` | Each role binds its own relations by name. Data binds by rule when it is one schema's, else per site |
| `BIND-CALL-SITE` | `describe` reports every call site with its context and request. Each role in the compile request binds by a rule, a map by site id, or both, the map winning |
| `RUN-CLIENT-DRAFT-RESULTS` | The shared draft schema, its grants, its expiry, and published-only writes to the official schema |
| `RUN-CLIENT-RESULT-OWNERSHIP` | A result belongs to the identity that computed it, and only that identity reuses it |
| `DEPLOY-DEFAULT-ENVIRONMENT` | The deploy builds, loads and tags the default environment's schemas, and tags it default only if none is |
| `DEPLOY-ENVIRONMENT-TAG-POLICIES` | A shared deploy governs the three keys |
| `DEPLOY-SANDBOX` | A sandbox's prefix, plain tags, and no run log |
| `DOC-ENVIRONMENT-PICKER` | The Specification Explorer picks an environment, not a data source |
| `AGENT-DEFAULT-ENVIRONMENT` | The agent's tools run in the default environment and never ask for one |
