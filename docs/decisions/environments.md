# Environments

A run needs data, terminology, knowledge, and somewhere to keep its results. [The model](../getting-started.md#environments) says what an environment is, which tags mark it, and which role each member holds. This record says why it is built that way. The rules are in the [requirements registry](../../compiler/docs/requirements.md).

## Why a Run Names an Environment, Not a Data Source

When a workspace holds several data sources, every notebook and tool has to name one. Business users in Genie One and the Specification Explorer would then choose among sources they should never see. An environment moves that choice to the deployment. A caller who picks no environment gets the default one, so no business user is asked which one to use.

## Why Tags Mark an Environment

Customers already keep their data and knowledge in schemas and catalogs, next to tables that have nothing to do with this product. Requiring one catalog per environment, with fixed schema names, would make a customer copy or wrap what it already has. A tag marks objects that exist, so a customer can tag the FHIR tables in one schema and leave the rest alone. A trial can also run on a shared catalog, because it needs no catalog of its own.

Terminology counts as knowledge. Value sets have the same readers and writers as libraries and measures, and they hold no patient data. Patient data and the results derived from it stay in their own schemas, so their grants stay separate.

The name tag is a plain tag, because names are free-form. A governed tag accepts only the values its policy lists, so the role and default tags are the ones a shared deploy governs (`DEPLOY-ENVIRONMENT-TAG-POLICIES`).

## Why Results Are Read in Two Layers

A user's own results are owner-only. Unity Catalog shows a caller only the tables it holds a privilege on, and one view can return different rows to different callers. A fingerprint match across two identities therefore proves nothing about the rows. A run reuses its own results only when its identity owns the table that holds them.

Official results are shared by construction. They are the authority, like the published views, and the implementer decides who may write them through grants. Their tables have the row filters and column masks of their source data, so each reader sees its own rows. The writers of official results must therefore read the data unfiltered.

The resolver owns the whole lookup chain. A run never composes the two layers itself, which keeps the rule for finding a result in one place.

## Why the Compiler Takes Rules and Maps

The compiler never calls a resolver or reads the catalog. It reports each call site, and the client answers each one before the compile. The compiler therefore needs no catalog access, and the result fingerprint can name the relation each site was bound to, whether a rule or a map chose it (`DEC-RESULT-IDENTITY`).

## Why Apps Read as the Signed-In User

The Specification Explorer and the agent read knowledge, data, and results as the signed-in user. Each user's own Unity Catalog grants then decide what that user sees. An App's principal holds only `USE CATALOG`, which the Apps platform needs to install the client wheel. A principal that could read an environment would show every user the same rows, whatever their grants.

## Why Draft Results Share One Schema

Each user's results are isolated by object, not by schema. Per-user result schemas grew with the number of users, so one draft schema replaced them. Retention keeps that schema under the per-schema table limit.

## Why a Sandbox Prefixes Its Names

A sandbox makes no tag policy. Its keys are plain tags, and its Apps only warn about problems. Prefixing every schema and the environment name with the sandbox's name lets sandboxes from different workspaces share one catalog.

## Why the Lookup Is One Statement and Is Cached

An environment is found with one statement, run as the caller over the Unity Catalog tag and table views, so the result holds only objects the caller can see. An App keeps each user's list for 300 seconds (`CLIENT-ENVIRONMENT-CACHE`). A user pays for the lookup once per five minutes, not once per call.
