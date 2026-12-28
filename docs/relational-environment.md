# Relational Environment

The deploy builds a second environment beside the default one, `synthetic-population-small-relational` (`DEPLOY-RELATIONAL-ENVIRONMENT`). It holds the same example patients and measures, but stores the patients' FHIR data as plain tables and columns, and gives the engine views that rebuild FHIR from them. It's never the default. Pick it in the Explorer's environment picker, or in a notebook with `connect(spark, environment="synthetic-population-small-relational")`. A sandbox names it `<sandbox_name>-synthetic-population-small-relational`.

## Why Store FHIR Relationally

The engine has no opinion about how data is stored in the lake. Its one rule is that the data it reads conforms to the data requirements of the measures it computes, in both shape and coverage ([data-contract.md](data-contract.md)). One way to meet that rule is to flatten FHIR into a relational model, the way SQL on FHIR ViewDefinitions flatten it, and map it back for the engine. That works only when the mapping is reversible and lossless. So the model the data is stored in has to be a superset of FHIR, of OMOP, and of any other model used downstream, and every other use becomes a view over it.

OMOP can't be that model. The OMOP CDM 5.4 holds exactly 17 of the 557 columns the 10 example measures read, and 42 more with a loss, so none of the measures can run on OMOP alone. Most of what it lacks is what makes a model lossless: whether an element is present, list positions, dates as their FHIR text, every coding rather than one standard concept, statuses, records of things that didn't happen, and every form of a choice. OMOP's `concept_id` also comes from a many-to-one vocabulary mapping that can't be reversed. OMOP serves research well as a set of views over a lossless model.

## What the Deploy Builds

The deploy builds the environment right after it fills the default one, from the default environment's `data` tables, so both environments hold exactly the same patients. Its schemas are in `uc_catalog`, after the deploy's schema prefix:

| Schema | Holds | Role |
|---|---|---|
| `relational_tables` | The model's 84 tables | None. The engine never reads them directly |
| `relational_data` | One view per FHIR type, `patient_id` and `resource`, rebuilt from the tables, and `change_log` | `data` |
| `relational_knowledge` | The example measures, libraries, and value sets, loaded as in the default environment | `knowledge` |
| `relational_results` | Official results | `official` |
| `relational_draft_results` | Each user's own results | `draft` |

Readers get the same grants as in the default environment, and `SELECT` on `relational_tables` too, so the one copy also serves analytics. For example, every HbA1c result is one query over a plain table:

```sql
SELECT resource_id, code, display
FROM relational_tables.coding
WHERE resource_type = 'Observation' AND path = 'code.coding' AND system = 'http://loinc.org' AND code = '4548-4'
```

## The Model

The model is generated from the `resource` struct of each of the 16 types the deploy lands (`resource-schemas.json`) by six rules:

1. **Table:** Each resource type has one table, with one row per resource.
2. **Column:** An element that isn't a list is a column of the row it's in, named by its path in snake case (`value_quantity_unit`).
3. **List:** Each entry of a list is a row of a child table, keyed by its resource's `resource_id`, its `element_key` (its path with every list position, such as `component[2].code.coding[0]`), its parent row's `element_key`, and its `position`.
4. **Shared:** A list of a datatype, such as `Coding` or `Reference`, goes to that datatype's one table, and a list of a primitive goes to the one `primitive` table. A shared table adds `resource_type` and `path` to the keys. A list of a backbone element, such as `Observation.component`, gets a table of its own, `observation_component`.
5. **Present:** A complex element that isn't a list has a boolean `<path>_present` column.
6. **Value:** A value is stored as the struct holds it: FHIR text for dates, times, and codes, and `BIGINT`, `DOUBLE`, or `BOOLEAN` otherwise.

Follow one observation's first coding through the rules. Its row in `observation` holds `id`, `status`, `code_present`, `code_text`, and the observation's other single values. The coding itself is a row of `coding`, with `resource_type` `Observation`, `resource_id` the observation's `id`, `path` `code.coding`, `element_key` `code.coding[0]`, and `position` 0, beside its `system`, `code`, and `display`.

The presence marker is what keeps the model lossless. A `CodeableConcept` that holds only an extension (a data-absent reason, say) has no value in any column the model stores, and the engine still counts it as present, so `code is not null` is true. Without `code_present`, the view would rebuild that element as null, and a measure that tests for it would change its answer.

The rules give every element of the struct exactly one home. The 16 types have 12,934 elements, which come to 84 tables (16 resource tables, 14 shared tables, and 54 tables for lists of backbone elements) and 4,709 columns. [relational-environment-erd.md](relational-environment-erd.md) has one diagram per type, and `model.json` lists every column.

## How the Views Rebuild FHIR

Each view in `relational_data` regroups a type's child rows into arrays in `position` order, joins each array to the row it belongs to on `resource_id` and `parent_key`, and builds each complex element only where its presence marker is true. The result has the same columns and the same `resource` struct type as the default environment's table, so the engine reads it by name like any data table (`BIND-PUBLISHED-VIEW`).

The deploy checks the rebuild before it tags the environment. For each type, it compares the view with the data table it came from in both directions with `EXCEPT ALL`, which counts a repeated or missing row, and it compares their column types. Any difference fails the deploy, so a tagged relational environment always gives back exactly the data it was built from.

The build does in SQL what ViewDefinitions do: it flattens each resource into the rows and columns the rules give. ViewDefinitions describe only that direction, from FHIR to tables, and they have no form for the rebuild, so the model ships as generated SQL rather than as ViewDefinitions.

## What It Costs

The same rules, over all 25 modeled types, were measured on a SQL warehouse at 1,000,000 synthetic patients for each of 6 of the example measures, 39,911,800 resources in all. Every row was rebuilt exactly, and every population of every measure agreed for every patient.

| | FHIR tables | Relational model | Ratio |
|---|---|---|---|
| Measure time, all 6 | 637.0 s | 716.2 s | 1.12 |
| Space | 213.6 MB | 578.0 MB | 2.71 |

Almost all the extra space is in the list tables, where each entry repeats its key strings (`resource_type`, `resource_id`, `path`, and `element_key`), whereas the FHIR struct stores the same entries nested in one compressed column. The resource tables are about the size of their FHIR tables or smaller.

## The Generated Files

The model is in `scripts/deploy/shipped_sources/src/shipped_sources/relational/`, and `shipped_sources/relational.py` builds it (`DEPLOY-SHIPPED-SOURCES`):

- **`model.json`:** Each table, its kind, its keys, the list paths whose entries are its rows, and each column's type and the struct paths it stores.
- **`build.json`:** For each table, the queries that fill it from the data tables.
- **`views/<Type>.sql`:** The query that rebuilds each type's rows from the tables.

The files are generated from `resource-schemas.json` and aren't edited by hand. A test checks that every element of every landed type's struct has exactly one home in `model.json`, so a change to the struct fails it until the files are generated again.
