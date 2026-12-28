# Implementer-Owned Data Shapes

This record says why the compiler checks CQL against a superset of FHIR R4, and why each bound view returns only the part of it that its data fills. The rules are `DATA-MODEL-SUBSET`, `BIND-CONTRACT`, and `DATA-SUBJECT-KEY` in the [compiler registry](../../compiler/docs/requirements.md), and the decision is `DEC-MODEL-SUPERSET-BOUND`. The fixed shape it replaces is in [resource-schema.md](resource-schema.md).

## Why the Compiler Checks a Superset

The compiler's superset is FHIR R4 for the modeled resources. Every element of every modeled type is present at any depth, and the value slots of `value[x]` are all present. A published view returns any subset of that superset as its `resource` struct, and the compile checks each path against what the view returns.

A fixed shape with loop cuts drops the data beyond the cuts, so CQL that reads that data cannot compile. Widening a fixed shape also takes a code change and a release. A superset avoids both, because the implementer decides how much of FHIR a view fills.

CQL declares its model. `using QICore '4.1.1'` fixes the meaning of every path, so the compiler always runs against that model, and views fill a subset of it. No third model sits in between, because a second translation would need its own maintenance and its meaning could drift from the model.

## The Contract a View Returns

A view returns the resource as a `resource` struct that holds FHIR's fields only. It may also return three root columns: `patient_id` (`DATA-SUBJECT-KEY`), `min_date`, and `max_date` (`BIND-PREFILTER`). The implementer learns FHIR and these three names. The engine's internal columns are not part of the contract, so the engine can change them without breaking a view (`BIND-CONTRACT`).

The engine renames `resource` to its own `__resource` and never rebuilds the struct. Rebuilding a struct at read time defeats Catalyst's nested-column pruning and adds planning to every statement that reads it. In a measured run, a mount that rebuilt the struct from root columns lost all of its extra time to Spark planning. Deriving a resource's identity from its `id` ran as fast as reading a stored struct.

The three columns sit beside `resource`, not inside it. Delta partitions on a top-level column and collects statistics on the first columns it meets. Snake case keeps the names clear of FHIR element names, which contain no underscore.

## What `patient_id` Promises

`patient_id` is a key, not a fact. The engine uses it for joins and for the subject filter, and a view may leave it out for any type, Patient included. Without it, the engine reads FHIR's own field: `id` on a Patient, and the subject reference on other types.

When a view does provide it, the view promises that the value is the id the other views' references name. A broken promise breaks joins without an error, and wrong `min_date` or `max_date` values drop rows. A type with no patient context has no key, and its `patient_id` is not read. One Medication, for example, can be named by many patients' MedicationRequests, so it belongs to no one patient.

## How a Path Is Checked

A compile receives the environment's shape in its request (`TYPE-OFFLINE-COMPILE`). It then checks each path, and a path that fails never reads as null.

| Path | In FHIR R4 | In the environment's shape | Result |
|---|---|---|---|
| `Observation.valueQuantity` | Yes | Yes | Compiles, typed against the shape |
| `Condition.code.coding.code` | Yes | Yes | Compiles |
| `Condition.clinicalStatus` | Yes | No | Fails the compile: not in this environment. The implementer adds it to the view, as nulls where there is no data |
| `Patient.extension.extension` | Yes | No | Fails the compile: not in this environment |
| `Observation.result` | No | n/a | Fails the compile: not a FHIR path |
| `legacy_flag`, a column a view returns | No | n/a | The compile refuses the view's shape |

The SQL reads the view's `resource`, so the warehouse types it from the view. Lowering reads only the `value[x]` slots that the shape holds. A slot the view leaves out holds no value, so no SQL names it.

The shape of each type a compile retrieves is part of a kept result's identity. A changed view therefore never reuses an old result (`CLIENT-RESOLVER-IDENTITY`).

## Considered and Set Aside

| Option | Why it was set aside |
|---|---|
| Keep one fixed shape with cuts | Data beyond a cut cannot be read, and widening the shape takes a release |
| `VARIANT` for every resource | A view that builds `VARIANT` prunes no source columns, so it reads everything. Typing a whole record at the mount crashed the warehouse. Wrong types surface while a measure runs instead of at publish |
| An internal canonical model | CQL declares QI-Core, so a second translation would be needed, and its meaning could drift |
| A custom mapping language | SQL is readable to the people who write the mappings, and a new language would have to be learned |
| FHIR StructureMap as the runtime | It runs resource by resource in a mapping engine, with no pushdown into the source tables. ConceptMap stays, for codes |
