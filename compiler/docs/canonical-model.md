# A canonical model

The architecture is unopinionated about how you store your data in your lake. The only rule is that when the data
is lifted into the engine, it conforms to the data requirements of the measures it is computing, in both shape and
coverage. One powerful pattern is using SQL on FHIR ViewDefinitions to flatten FHIR into a relational model. This
engine can use the ViewDefinition to map your data automatically if two things are true: the ViewDefinition is
reversible, and it is lossless. That means your canonical model, how you store your data in the lake, must be a
superset of FHIR, OMOP, or any other purpose-built data model used downstream. An example canonical model and its
accompanying ViewDefinitions are provided for you.

This page explains why a superset is needed, the rules the example follows, and how the engine reads it. The
decision and its measurements are in [canonical-superset.md](../../docs/decisions/canonical-superset.md)
(`DEC-CANONICAL-SUPERSET`).

## Why a superset

A mapping is lossless when the original can be rebuilt from what it wrote. So a lossless model holds all the
information its sources hold, and can't hold less. Each purpose-built model drops what its own use doesn't need:

- **OMOP**, built for research, drops status, records of things that didn't happen, choice forms, all codings but
  one, and the FHIR id.
- **FHIR**, built for exchange, keeps a source's own fields only where someone defines an extension for them.

A store that must feed both, and the formats that come after them, holds the union of what they need: a superset.
It doesn't have to be shaped like any of them.

A flat shape is easier for analytics, but a flat copy that is the only copy needs a reversal rule for every list,
choice and date. For the 10 example measures, flat ViewDefinitions that keep what the measures read need 557
columns, and OMOP's own columns hold only 17 of them exactly. The example model keeps the original instead, and
derives the flat columns from it, one way. No derived column is the only copy of a fact, so nothing needs reversing.

## The rules

| Rule | Statement | Requirement |
|---|---|---|
| Keep the original | Every row keeps its source record unchanged: for FHIR, the resource, as `resource` | `DATA-CANONICAL-MODEL` |
| One row per resource | One table per FHIR type, one row per resource, keyed by the FHIR `id`, with `patient_id` | `DATA-CANONICAL-MODEL` |
| Never drop rows | Cancelled, refuted, entered-in-error and not-done records stay. A projection filters them | `DATA-CANONICAL-MODEL` |
| Derived, one way | ViewDefinitions derive the flat columns from `resource`. They can be dropped and rebuilt, and never feed back | `DATA-CANONICAL-PROMOTE` |
| One meaning per column | A column is the first non-empty of an ordered list of FHIRPaths, cast to its analytic type. A name means the same in every table | `DATA-CANONICAL-PROMOTE` |
| Lists as child rows | A list analysts need, every coding and each Observation component, is a child table keyed by the resource and the position | `DATA-CANONICAL-PROMOTE` |
| Every use is a view | FHIR for the engine, an `event` view across types, and OMOP for research, all views over the tables | `DATA-CANONICAL-PROJECTION` |

The mapping from FHIR to a row of the model is reversible and lossless, because the row keeps the resource. The
flat columns don't have to be: they choose the first coding, cast times to UTC, and merge the forms of a choice,
and the original stays beside them.

## The example model

[`examples/canonical/`](../../examples/canonical/) holds `model.json` and the ViewDefinitions it names. How the
tables link is [below](#how-the-tables-link).

| Table | One row per | Columns besides `id`, `patient_id`, `profile`, `data_source` and `resource` |
|---|---|---|
| `patient` | patient | `gender`, `birth_date`, `deceased`, `deceased_at` |
| `encounter` | encounter | `status`, `class`, `code*`, `start`, `end`, `discharge` |
| `condition` | condition | `encounter_id`, `status`, `verification`, `category`, `code*`, `start`, `end`, `recorded` |
| `observation` | observation | `encounter_id`, `status`, `category`, `code*`, `start`, `end`, `recorded`, `value_number`, `value_unit`, `value_code_system`, `value_code` |
| `procedure` | procedure | `encounter_id`, `status`, `code*`, `start`, `end`, `status_reason` |
| `immunization` | immunization | `encounter_id`, `status`, `code*`, `start`, `recorded`, `status_reason` |
| `medication_request` | order | `encounter_id`, `status`, `intent`, `do_not_perform`, `code*`, `medication_id`, `start`, `recorded`, `status_reason` |
| `medication` | drug a `medication_request` names by `medication_id` | `status`, `code*`. It has no `patient_id`, since a Medication belongs to no patient |
| `service_request` | order | `encounter_id`, `status`, `intent`, `do_not_perform`, `code*`, `start`, `recorded` |
| `device_request` | order | `encounter_id`, `status`, `intent`, `code*`, `start`, `recorded` |
| `coverage` | coverage | `status`, `code*`, `start`, `end` |
| `adverse_event` | adverse event | `encounter_id`, `actuality`, `category`, `code*`, `start`, `recorded`, `seriousness` |
| `allergy_intolerance` | allergy or intolerance | `encounter_id`, `status`, `verification`, `type`, `category`, `criticality`, `code*`, `start`, `recorded` |
| `claim` | claim | `status`, `use`, `code*`, `start`, `end`, `recorded` |
| `communication` | communication | `encounter_id`, `status`, `category`, `code*`, `start`, `end`, `status_reason` |
| `device` | device | `status`, `code*` |
| `diagnostic_report` | report | `encounter_id`, `status`, `category`, `code*`, `start`, `end`, `recorded` |
| `location` | place | `status`, `name`, `mode`, `code*`, `managing_organization_id`, `part_of_id`, `address_line`, `city`, `state`, `postal_code`. It has no `patient_id`, since a Location belongs to no patient |
| `medication_administration` | administration | `encounter_id`, `status`, `category`, `code*`, `medication_id`, `start`, `end`, `request_id`, `status_reason` |
| `medication_dispense` | dispense | `encounter_id`, `status`, `category`, `code*`, `medication_id`, `start`, `recorded`, `days_supply`, `quantity`, `status_reason` |
| `medication_statement` | statement | `encounter_id`, `status`, `category`, `code*`, `medication_id`, `start`, `end`, `recorded`, `status_reason` |
| `organization` | organization | `active`, `name`, `code*`, `part_of_id`. It has no `patient_id`, since an Organization belongs to no patient |
| `practitioner` | practitioner | `active`, `family`, `given`, `gender`, `birth_date`. It has no `patient_id`, since a Practitioner belongs to no patient |
| `specimen` | specimen | `status`, `code*`, `start`, `recorded` |
| `task` | task | `encounter_id`, `status`, `intent`, `code*`, `start`, `end`, `recorded`, `business_status`, `status_reason` |
| `coding` | coding | `resource_type`, `resource_id`, `patient_id`, `element`, `position`, `system`, `code`, `display` |
| `observation_component` | component | `observation_id`, `patient_id`, `position`, `code_system`, `code`, `value_number`, `value_unit` |

`code*` is `code_system`, `code` and `code_display`, from the first coding. `start`, `end` and `recorded` are
TIMESTAMPs in UTC.

### How the tables link

Each table's keys and the references between them. Every resource table also holds the columns listed above, its
`data_source` and its `resource`. A `coding` row names the row it belongs to by `resource_type` and `resource_id`, so
it links to every patient table; the diagram draws only its link to `patient`.

```mermaid
erDiagram
    patient {
        string id PK
        string data_source
        struct resource
    }
    encounter {
        string id PK
        string patient_id FK
        string data_source
        struct resource
    }
    condition {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    observation {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    procedure {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    immunization {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    medication_request {
        string id PK
        string patient_id FK
        string encounter_id FK
        string medication_id FK
        string data_source
        struct resource
    }
    medication {
        string id PK
        string data_source
        struct resource
    }
    service_request {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    device_request {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    coverage {
        string id PK
        string patient_id FK
        string data_source
        struct resource
    }
    adverse_event {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    allergy_intolerance {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    claim {
        string id PK
        string patient_id FK
        string data_source
        struct resource
    }
    communication {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    device {
        string id PK
        string patient_id FK
        string data_source
        struct resource
    }
    diagnostic_report {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    location {
        string id PK
        string managing_organization_id FK
        string part_of_id FK
        string data_source
        struct resource
    }
    medication_administration {
        string id PK
        string patient_id FK
        string encounter_id FK
        string medication_id FK
        string request_id FK
        string data_source
        struct resource
    }
    medication_dispense {
        string id PK
        string patient_id FK
        string encounter_id FK
        string medication_id FK
        string data_source
        struct resource
    }
    medication_statement {
        string id PK
        string patient_id FK
        string encounter_id FK
        string medication_id FK
        string data_source
        struct resource
    }
    organization {
        string id PK
        string part_of_id FK
        string data_source
        struct resource
    }
    practitioner {
        string id PK
        string data_source
        struct resource
    }
    specimen {
        string id PK
        string patient_id FK
        string data_source
        struct resource
    }
    task {
        string id PK
        string patient_id FK
        string encounter_id FK
        string data_source
        struct resource
    }
    coding {
        string resource_type
        string resource_id FK
        string patient_id FK
        string element
    }
    observation_component {
        string observation_id FK
        string patient_id FK
    }
    patient ||--o{ encounter : "patient_id"
    patient ||--o{ condition : "patient_id"
    encounter ||--o{ condition : "encounter_id"
    patient ||--o{ observation : "patient_id"
    encounter ||--o{ observation : "encounter_id"
    patient ||--o{ procedure : "patient_id"
    encounter ||--o{ procedure : "encounter_id"
    patient ||--o{ immunization : "patient_id"
    encounter ||--o{ immunization : "encounter_id"
    patient ||--o{ medication_request : "patient_id"
    encounter ||--o{ medication_request : "encounter_id"
    medication ||--o{ medication_request : "medication_id"
    patient ||--o{ service_request : "patient_id"
    encounter ||--o{ service_request : "encounter_id"
    patient ||--o{ device_request : "patient_id"
    encounter ||--o{ device_request : "encounter_id"
    patient ||--o{ coverage : "patient_id"
    patient ||--o{ adverse_event : "patient_id"
    encounter ||--o{ adverse_event : "encounter_id"
    patient ||--o{ allergy_intolerance : "patient_id"
    encounter ||--o{ allergy_intolerance : "encounter_id"
    patient ||--o{ claim : "patient_id"
    patient ||--o{ communication : "patient_id"
    encounter ||--o{ communication : "encounter_id"
    patient ||--o{ device : "patient_id"
    patient ||--o{ diagnostic_report : "patient_id"
    encounter ||--o{ diagnostic_report : "encounter_id"
    organization ||--o{ location : "managing_organization_id"
    location ||--o{ location : "part_of_id"
    patient ||--o{ medication_administration : "patient_id"
    encounter ||--o{ medication_administration : "encounter_id"
    medication ||--o{ medication_administration : "medication_id"
    medication_request ||--o{ medication_administration : "request_id"
    patient ||--o{ medication_dispense : "patient_id"
    encounter ||--o{ medication_dispense : "encounter_id"
    medication ||--o{ medication_dispense : "medication_id"
    patient ||--o{ medication_statement : "patient_id"
    encounter ||--o{ medication_statement : "encounter_id"
    medication ||--o{ medication_statement : "medication_id"
    organization ||--o{ organization : "part_of_id"
    patient ||--o{ specimen : "patient_id"
    patient ||--o{ task : "patient_id"
    encounter ||--o{ task : "encounter_id"
    patient ||--o{ coding : "patient_id"
    observation ||--o{ observation_component : "observation_id"
    patient ||--o{ observation_component : "patient_id"
```

A resource table's ViewDefinition is a plain SQL on FHIR v2 ViewDefinition with two column tags, which the
specification leaves to implementations:

- **`canonical/column`:** the table column a ViewDefinition column feeds. Columns that feed one table column give
  its value in order, the first non-empty winning. That is how the forms of a choice become one column: `start` on
  `condition` is `onset.ofType(dateTime)`, else `onset.ofType(Period).start`.
- **`ansi/type`:** the type the column is cast to, the tag the specification names for an ANSI SQL type.

Build it, then publish its views:

```python
from cql_databricks.data_bindings.view_definitions import (build_canonical, publish_fhir_views, publish_views,
                                                           read_canonical_model)

model = read_canonical_model("examples/canonical")
build_canonical(spark, model, fhir=fhir_tables, schema="main.canonical")        # FHIR type -> table
publish_fhir_views(spark, model, canonical="main.canonical", schema="main.canonical_fhir")
publish_views(spark, "examples/canonical/projections", schema="main.canonical", canonical="main.canonical")
publish_views(spark, "examples/canonical/projections/omop", schema="main.canonical_omop",
              canonical="main.canonical")
```

`build_canonical` refuses a model that breaks the rules, naming the table or ViewDefinition: a resource table whose
ViewDefinition has a `where` or a `forEach`, or no `getResourceKey()` key, or columns that feed one column with two
types.

## How the engine reads it

The FHIR view of a resource table is `SELECT patient_id, resource FROM <canonical>.<table>`, the data contract as it
is (`BIND-CONTRACT`). Spark inlines the view, so the plan reads the canonical table directly, the same plan as over
the FHIR it came from. Nothing is mapped and unmapped at run time.

Measured locally on the 10,000 example patients, for the define `Has Diabetes`:

| Read | Plan lines | Aggregates | Struct builds |
|---|---|---|---|
| The FHIR tables | 337 | 12 | 21 |
| The canonical model's FHIR view | 337 | 12 | 21 |
| Flat tables, rebuilt by their ViewDefinitions (`BIND-VIEWDEF-REBUILD`) | 734 | 44 | 83 |

Over flat tables, the rebuild groups each list back into the resource, and the engine unnests it again. Over the
canonical model there is no rebuild.

## Projections

Each projection is a SQL file that names the model's schema `{canonical}`. `publish_views` writes each one as a view.

- **`event`:** every record of every type, on the columns all types share, as a plain union.
- **OMOP CDM 5.4:** `person`, `observation_period`, `visit_occurrence`, `condition_occurrence`, `measurement`,
  `procedure_occurrence`, `drug_exposure`, `payer_plan_period`, `observation` (allergies), `specimen`, `location`,
  `provider`, `care_site` and `concept`. `drug_exposure` holds vaccines given, orders, administrations, dispenses and
  statements, and a drug named by reference takes its code from `medication`. The views leave out what didn't
  happen. Keys are hashes of FHIR ids, which stay in the `*_source_value` columns. Concept ids are local, in the
  range OMOP leaves for local concepts; a real deployment joins the licensed standard vocabulary in the same view.

## Flat tables with no original

Data that lives only in flat tables, with no resource beside it, binds through its ViewDefinitions
([view-definitions.md](../client/docs/view-definitions.md)). The client rebuilds FHIR from them, labels what each
path lost, and runs a measure only when every path it reads is shown safe (`BIND-VIEWDEF-CHECK`). That is where a
ViewDefinition must itself be reversible.

## Limits

- The example model is a proof point, not a standard.
- Concepts in the OMOP views are local.
- A Device has no date, and OMOP's `device_exposure` requires a start date, so no OMOP view holds devices.
- Codings of the types that belong to no patient (Medication, Location, Organization, Practitioner) are not
  in `coding`, whose rows each name a patient; the first coding is on the type's own table.
- The FHIR views return no `min_date` or `max_date` (`BIND-PREFILTER`): those must cover every date in a record, and
  `start` and `end` don't.
- Sources other than FHIR aren't in the example. Such a source would keep its own record beside the columns, build
  `resource` where it can, and leave a fact it never had null.
