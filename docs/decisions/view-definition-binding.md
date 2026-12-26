# Binding tables made by SQL on FHIR ViewDefinitions

Status: settled (`DEC-VIEWDEF-BINDING`). It revises `BIND-STD-SCOPE` and sets `BIND-VIEWDEF`,
`BIND-VIEWDEF-SUBSET`, `BIND-VIEWDEF-REBUILD`, `BIND-VIEWDEF-LOSS`, `BIND-VIEWDEF-CHECK`, `BIND-VIEWDEF-DECLARE`,
`BIND-VIEWDEF-COVERAGE`, `BIND-VIEWDEF-FORWARD` and `EMIT-DESCRIBE-DATA-REQUIREMENTS`, in the
[compiler registry](../../compiler/docs/requirements.md). How a binding works is in
[data-binding.md](../../compiler/docs/data-binding.md#tables-made-by-viewdefinitions--bind-viewdef).

## Problem

Many organizations flatten FHIR into their own tables with SQL on FHIR v2 ViewDefinitions. CQL reads FHIR, so it
can't read those tables. The tables usually keep less than the FHIR they came from. They may keep the first coding
only, keep one status, or cut a date to the day. A measure that reads a dropped part gives a different answer, and
nothing says so.

## What the design respects

| Constraint | Answer |
|---|---|
| The data contract stays the FHIR struct (`BIND-CONTRACT`, `DEC-RESOURCE-VARIANT`) | The ViewDefinitions describe the customer's tables. They do not become the engine's model. The client rebuilds each FHIR type on the contract |
| The user writes no reverse mapping | The rebuild comes from the ViewDefinitions alone |
| A wrong answer is worse than no answer (`CORE-FAITHFULNESS`) | A measure runs only when every path it reads is shown safe, or is covered by a declaration. Otherwise it is refused, with the fix |
| Derived data comes from the compiler (`coding-standards.md`) | The measure's data requirements come from `describe`. The client never reads ELM |
| A path that isn't there must fail, never read as null (`DATA-PATH-IN-SCHEMA`) | The rebuild holds only the kept paths and is bound without the reshape, which fills missing fields with nulls (`BIND-RESHAPE`) |

## Why one-way ViewDefinitions are enough

Write V for the ViewDefinitions (FHIR to tables) and M for a measure. A query M′ over the tables with
M′(V(D)) = M(D) for every FHIR dataset D exists exactly when V(D1) = V(D2) implies M(D1) = M(D2). In database
theory this is determinacy. Its proof builds M′: rebuild any FHIR dataset R(T) that V maps back to the tables T,
and run M on it. R needs only V(R(T)) = T, so it never has to recover the original FHIR.

Two checks follow. The round trip V(R(T)) = T checks the rebuild. A comparison of the measure's data requirements
with what V kept checks that the measure is answerable. The round trip alone is not enough. A view that keeps only
SNOMED codings round-trips exactly, but an exclusion over ICD-10 codes then never fires.

## Options

| Option | For | Against |
|---|---|---|
| The user writes SQL views from their tables to the contract | Works today, with no new code | The user writes the inverse by hand. Nothing says what it lost, so a measure can be silently wrong |
| The engine reads the ViewDefinition tables as its model | No rebuild | CQL walks lists inside a row, so most of lowering is rewritten ([resource-schema.md](resource-schema.md)) |
| Rebuild on the contract from the ViewDefinitions, label every loss, check each measure | No user-written inverse. The existing compiler runs unchanged. Every loss is named | The rebuild regroups `forEach` rows, which costs a group-by per type. Conservative checks refuse some measures that would be right |

## Decision

ViewDefinitions and the tables they made bind as a data source (`BIND-VIEWDEF`):

- The client reads an allowlisted part of the specification (`BIND-VIEWDEF-SUBSET`).
- It rebuilds each FHIR type on the contract from the tables (`BIND-VIEWDEF-REBUILD`): as one view per type in a
  schema the caller names, or as DataFrames of one Spark session, which write nothing to a catalog.
- Every rebuilt path carries a loss label (`BIND-VIEWDEF-LOSS`).
- `describe` publishes each measure's data requirements (`EMIT-DESCRIBE-DATA-REQUIREMENTS`).
- Before a run binds the rebuild, the client compares each requirement with its path's label (`BIND-VIEWDEF-CHECK`).
- A user unblocks a refusal by changing a ViewDefinition, or by a declaration per path (`BIND-VIEWDEF-DECLARE`).
- A coverage report says what runs, what runs under declarations, and what is refused (`BIND-VIEWDEF-COVERAGE`).
- A forward runner makes tables from FHIR. It serves the round trip and the examples (`BIND-VIEWDEF-FORWARD`).
- Several ViewDefinitions over one type rebuild it as their union (`BIND-VIEWDEF-UNION`).
- OMOP CDM tables load from the ViewDefinitions' tables, and read back to them, through a mapping declared as data
  (`BIND-VIEWDEF-OMOP`). A ViewDefinition can't look up a concept or number a key, so this step can't be one.

Per-path declarations don't scale to a store that keeps much less than FHIR, such as OMOP: nearly every path a
measure reads carries a loss. So a `same-answer` fact covers every loss for the measures it names, and is never
taken unchecked: the measure runs over the FHIR and over the rebuild, and every answer must be equal. It proves the
answer for that data and that period only, which is what a declaration about data can prove.

Refuse unless shown safe. No setting skips the check. Where the analysis can't tell, the requirement is the
strictest need.

`StructureMap` stays deferred. `ConceptMap` and FHIRPath stay adopted, and the client parses the FHIRPath subset
the allowlist accepts, with no new dependency.

## What this doesn't cover

- Tables changed further by other SQL after the ViewDefinitions made them. The ViewDefinitions then don't describe
  them.
- Environments and the Apps. A rebuild is bound in notebooks and Jobs only.
- Reading `forEach` tables directly, without the regroup. That is a compiler rewrite, and a later speed step.
- Proving that a measure gives the same answer over OMOP for any data. That needs the compiler to show which
  records a measure can't see, and the binding takes no compiler change for it.
