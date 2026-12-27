# Relations and Resolvers

This record says why a run gets each role (data, terminology, knowledge, and results) through one interface, and why a retrieve reads a relation. The rules for environments are in [environments.md](environments.md). The requirements are in the [compiler registry](../../compiler/docs/requirements.md), and `DEC-PROVIDER-RELATION` is listed in the [decision index](README.md).

## Why Each Role Has One Interface

Before the resolvers, the client found each role in many ways, and each way had its own precedence and failure modes. Data came from a schema tag, a mount, a catalog setting, or the only tagged schema in scope. Two separate mechanisms turned tables into table functions. The compiler request mixed FHIR types with reserved keys, and the same data could arrive in two forms.

A result's identity also covered the data source's address rather than the relation it read. An edited mapping behind the same address could then reuse an old result. The identity now covers each relation a site was bound to, so a change to the mapping computes again.

One interface per role gives one lookup path, one request field per role, and one place where a shape is checked against the model.

## Where CQL Runs

| Compute | Who runs it | Why |
|---|---|---|
| SQL warehouse | The Specification Explorer, the agent and Genie's tools, as the user | The Apps' forwarded user token reaches only the `sql` compute scope, so no Databricks Connect, cluster, or Jobs compute is open to them |
| Spark session | Notebooks, Jobs, and SDP pipelines | Customer code runs there |

Both run the same compiled SQL. The warehouse is the fast path, so published data must be readable by SQL alone.

## How a Retrieve Gets Its Rows

A relation locates the rows. It never has a mapping language of its own, so the mapping lives in the view, the pipeline, or the DataFrame. The options, from the simplest to the most custom:

| Need | Build it as | Runs on |
|---|---|---|
| Data already in FHIR shape | A Delta table or UC view. Catalyst pushes predicates and projections into the scans. | Warehouse and Spark |
| A mapping SQL can express | A UC view, pushed down through the view into the source scans | Warehouse and Spark |
| A different source per retrieve | A custom resolver that picks the relation from the call site. The Apps read published views only. | Warehouse and Spark, with custom code in notebooks and Jobs only |
| A mapping that needs PySpark | A pipeline or Job that materializes FHIR to Delta, which then becomes the source | Warehouse and Spark |
| Iterating on a PySpark mapping | A DataFrame, for development only | Spark only |

A DataFrame lives in one Spark session, and a warehouse cannot read it. A DataFrame on a warehouse run therefore fails, naming the resolver. Nothing is materialized behind the caller's back. The shape of every relation is checked against the model before the run (`BIND-SCHEMA-CHECK`), and the shared reshape code (`BIND-RESHAPE`) absorbs the difference once, so a model change touches one place.

## Why Reads and Writes Are Separate

Reading and writing are separate interfaces (`CLIENT-RESOLVER-READ-WRITE`). One class may implement both. Code that reads takes a source, and publishing takes a store. Publishing into a read-only folder is then a type error, not a runtime surprise. Knowledge is looked up at compile time and returns CQL and ELM rather than rows, and the include-closure algorithm stays in one place in the client.

## Why Overrides Compose

A developer overrides one part of a run by layering a resolver over the others. An overlay exists for each role: per type for data, per value set for terminology, and per library for knowledge. A developer can replace one FHIR type's data or one value set without copying the rest. An overlay is reusable only when every layer is, so a developer's override never leaves its results in a shared store (`CLIENT-RESOLVER-OVERLAY`).
