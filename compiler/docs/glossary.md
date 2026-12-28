# Glossary

Terms used in the compiler docs. These entries explain the terms, and [requirements.md](requirements.md) states the rules.

## Standards

- **CQL:** Clinical Quality Language, an HL7 specification. The compiler takes authored CQL as its input.
- **ELM:** Expression Logical Model, the machine-readable form of CQL. The translator produces it from CQL, and the compiler reads it as JSON.
- **FHIR:** Fast Healthcare Interoperability Resources, an HL7 standard. The compiler supports FHIR R4.
- **UCUM:** Unified Code for Units of Measure, the unit system that CQL quantities use.
- **MeasureReport:** The FHIR resource that holds measure results. The compiler does not build one.

## CQL

- **Context:** The grouping scope of a library, such as `Patient` or `Population`. The compiler treats it as a grouping key, not as a per-patient loop.
- **Define (`ExpressionDef`):** A named CQL expression and a node in the define graph. Each define lowers to one stored relation or view, plus any cuts.
- **Retrieve:** A data access, such as `[Encounter]` or `[Condition: "Diabetes"]`. It reads the relation that the request binds to the retrieve's call site.
- **Three-Valued Logic (3VL):** A Boolean is `true`, `false`, or `null`.
- **`cqlTrue`:** True only when a value is exactly `true`. `not cqlTrue(x)` covers both `false` and `null`.
- **Equality and Equivalence:** `=` and `~` differ around nulls and precision. List `in` and `distinct` use equality.
- **Interval:** A typed range with open or closed bounds.
- **Precision:** The granularity of a temporal value, such as year, month, day, or time. A comparison is null when the precision is too coarse to decide it.
- **Quantity:** A `(value, unit)` pair. Arithmetic on quantities needs a UCUM conversion.
- **Choice Type:** `Choice<T1, T2, …>`, a value of one of several types, as in FHIR `value[x]`.
- **Value Set:** A named set of codes. Membership is one of the most common measure operations.
- **Query:** A set of sources with `with`, `without`, `where`, `return`, `sort`, and `aggregate` clauses.
- **`with` and `without`:** A semi-join and an anti-join, each filtered by a three-valued `such that`.

## Compiler

- **IR:** The intermediate representation, a sealed ADT that mirrors ELM.
- **Kernel:** The IR node cases that the compiler models. Load turns an ELM node outside the kernel into an unknown node, and the `OnlyKernelNodes` check fails the compile on it before Resolve.
- **Stage:** A compiler stage, one step of the compiler pipeline and not a Spark stage: Load (ELM to IR), Resolve (checks for cycles), Normalize and Optimize (rewrite the IR), and Lower (IR to SQL).
- **Lowering:** Generating Spark SQL from the IR. The compiler's one lowering, the relational lowering, plans each define as a relational plan and writes that plan as SQL, with no UDF.
- **Emitted SQL:** The output script, with a temporary view, a temporary table, or a table for each define.
- **Grain:** The natural shape of a result. A scalar is one row per subject. A list of resources is one row per element, keyed by `__subject_id` and `__ordinal`.
- **Subject:** The entity being measured, keyed by `__subject_id`.
- **Call Site:** One retrieve in a compiled library, identified by an id and its context (the library it is written in and its define). A data resolver answers it with a relation.
- **Data Resolver:** The client object that chooses the data a run reads (`CLIENT-DATA-RESOLVER`). It serves every type by one rule or answers each call site with a relation, and the client sends its answers in the compile request. The compiler never calls a resolver (`BIND-CALL-SITE`).
- **Base View:** The per-subject relation that every define starts from. It is named `__frame_base`.
- **Define Graph:** The dependency graph of defines. The compiler sorts it to order the statements.
- **Relation, Scalar, and Reduction:** The three kinds of plan value. A relation is rows of a list, a scalar is one value per subject, and a reduction turns a relation into a scalar.
- **Binder:** A name that a query binds: a source alias, a `let`, a related source, or an `aggregate` accumulator. Normalize gives each binder a name unique within its define.
- **Frame:** The values that one statement computes per row of one input, either the base view or a relation's rows. Its computed columns stack in levels, and a depth cut stores the levels below before the stack gets too deep for Spark's analyzer.
- **Lift:** The rows that a correlated relation joins to: one row for each enclosing query row, with its subject, the ordinals of its binders, and their values. It turns a correlated reduction into a join and a `GROUP BY`.
- **Cut:** A part of a define that the planner stores as a statement of its own, so that the rest of the define reads it by name.
- **Materialization Barrier:** A define stored as a temporary table or a table, so its readers scan stored rows instead of planning its query again (`DATA-MATERIALIZE-STORAGE`).
- **Pushdown:** Moving a filter onto the scan, so that rows are pruned early.
- **Recipe:** One published dataset of a pipeline plan, with the SQL that computes it and the names of the datasets it reads.
- **Durable Identity:** A fingerprint of a calculation, which a caller can use to decide whether a stored result can be reused (`PIPE-DURABLE-IDENTITY`).
