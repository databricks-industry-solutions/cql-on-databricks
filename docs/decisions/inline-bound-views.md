# A bound view is read by name, not inlined and rewritten

Status: settled, not adopted (`DEC-INLINE-BOUND-VIEWS`). The compiler reads a bound view by name (`BIND-RELATION`)
and sets no requirement for inlining it. The measurements below are why.

## Problem

Over flat tables, a view rebuilds each FHIR resource from its rows (`BIND-VIEWDEF-REBUILD`): rows that hold one list
element each are grouped by resource and collected into an array, and the measure's SQL then tests or explodes that
array again. The question was whether the compiler should inline the view's own SQL, sent by the client, and rewrite
the combined SQL with general laws, so the measure's SQL reads the flat rows simply. The goal was readable SQL, at no
major cost.

## What was measured

One define, "Colonoscopy Within 10 Years", over a flat table of one row per procedure coding, 10,000 synthetic
patients, local Spark, with a working prototype of the inlining.

| Read | Patients | SQL | Inlined view | Date-time precision and offset handling | Plan lines | Aggregates | Median time |
|---|---|---|---|---|---|---|---|
| FHIR tables | 2,480 | 12,607 chars | — | 57% | 223 | 8 | 0.97 s |
| Rebuild, by name | 2,480 | 12,550 chars | — | 57% | 356 | 24 | 0.91 s |
| Rebuild, inlined | 2,480 | 16,400 chars | 19% | 44% | 356 | 24 | 0.95 s |

- Inlining gives the same answers and the same plan: Spark inlines a view too, and it already reads a field of a
  struct the query builds as the expression the field was built from.
- Inlining makes the SQL a third longer, so it reads worse, not better.
- A rewrite can't make it shorter than the view read by name. The engine carries each resource whole from statement
  to statement and stores it in its barriers, so the rebuilt struct, its collected lists included, is built whatever
  the rewrites do. Undoing it needs four rewrite laws over the SQL tree and a rule that stores only the fields later
  statements read, which works across statements and conflicts with a durable plan, whose stored defines other
  compiles read.
- The rebuild costs no measured time over the FHIR tables at this size.
- Most of the SQL is the engine's own encoding of CQL date-time precision and offset over FHIR's date strings, the same
  over FHIR. A short query over the flat table is short because it skips that encoding and the engine's barriers and
  ordinals, not because it skips the rebuild.

## Options

| Option | For | Against |
|---|---|---|
| Read the view by name | No new code. Spark plans the view and the measure as one query | The SQL shows the view's name, not what it reads |
| Inline the view's SQL, sent by the client | Any view, hand-written or generated, is in the SQL | A parser for a subset of SQL and a request field, for longer SQL and the same plan |
| Inline and rewrite with general laws | The rebuild's lists could be read as rows | A major cost: four rewrite laws and a cross-statement field rule, for at most the view's fifth of the text and no measured gain |

## Decision

The compiler reads a bound view by name. A flat model reaches the engine through its rebuild view with the FHIR
answers and no measured cost at this size (`DEC-VIEWDEF-BINDING`, `DEC-CANONICAL-SUPERSET`). Readable SQL is a question
for the engine's own lowering, chiefly its date-time encoding, not for the binding.

## What this doesn't cover

- A measurement at real size on a SQL warehouse. A rebuild's grouping and collection could cost there what it doesn't
  cost locally.
- Simpler SQL for the engine's date-time encoding.
