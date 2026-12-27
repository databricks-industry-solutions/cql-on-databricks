# Pipeline walkthrough

Two small CQL programs traced through the passes in [engine-design.md](engine-design.md) section 2, from
CQL to emitted Spark SQL. The SQL below is the output of the local compile host
(`./gradlew :compiler:service:runCompileHost`) for `POST /compile-sql`.

Only two steps cross a representation: Load (ELM to IR) and Lower (IR to SQL). The rest are IR to IR.

| Step | In → out | Code |
|---|---|---|
| Translate | CQL → ELM JSON | [`CqlToElmCli`](../core/src/main/scala/com/databricks/cql/translate/CqlToElmCli.scala) |
| Load | ELM JSON → IR | [`ElmCodec`](../core/src/main/scala/com/databricks/cql/load/ElmCodec.scala) |
| Resolve | IR → IR | [`Pipeline.resolve`](../core/src/main/scala/com/databricks/cql/passes/Pipeline.scala), [`DefineGraph`](../core/src/main/scala/com/databricks/cql/verify/Verifier.scala) |
| Normalize | IR → IR | [`FunctionInliner`](../core/src/main/scala/com/databricks/cql/passes/FunctionInliner.scala), [`ParameterResolver`](../core/src/main/scala/com/databricks/cql/passes/ParameterResolver.scala) and others in `Pipeline.runNormalize` |
| Optimize | IR → IR | [`Optimize`](../core/src/main/scala/com/databricks/cql/passes/Optimize.scala) |
| Lower | IR → Spark SQL | [`RelationalLowering`](../core/src/main/scala/com/databricks/cql/plan/RelationalLowering.scala), [`Planner`](../core/src/main/scala/com/databricks/cql/plan/Planner.scala), [`PlanEmit`](../core/src/main/scala/com/databricks/cql/plan/PlanEmit.scala).|
| Schedule | order the define graph | [`Schedule`](../core/src/main/scala/com/databricks/cql/passes/Schedule.scala) |

The IR is the case classes in [`Ir.scala`](../core/src/main/scala/com/databricks/cql/ir/Ir.scala). Load
drops the non-semantic ELM annotations (`localId`, `locator`, `annotation`, `resultType*`), so they are
left out below. [`SqlRender`](../core/src/main/scala/com/databricks/cql/transpiler/emit/SqlRender.scala)
renders the SQL. No `SparkSession` exists at compile time (`EXEC-SQL-BACKEND`).

## Example A: a function and a parameter

Normalize does the work here. A function is inlined and a parameter bound to its default, so Lower sees
plain arithmetic. There is no `context`, so the context is `Unfiltered`: one synthetic subject.

### CQL

```cql
library Demo version '1.0.0'

parameter "Threshold" Integer default 3

define function "Double"(n Integer): n * 2

define "Score": "Double"(2) + "Threshold"
```

### ELM (after Translate)

The cqframework front end resolves the overload. `"Double"(2)` is a `FunctionRef` to one target.

```jsonc
{ "library": {
  "identifier": { "id": "Demo", "version": "1.0.0" },
  "parameters": { "def": [
    { "name": "Threshold", "parameterTypeSpecifier": { "name": "Integer" },
      "default": { "type": "Literal", "valueType": "{urn:hl7-org:elm-types:r1}Integer", "value": "3" } } ] },
  "statements": { "def": [
    { "type": "FunctionDef", "name": "Double",
      "operand": [ { "name": "n", "operandTypeSpecifier": { "name": "Integer" } } ],
      "expression": { "type": "Multiply", "operand": [
        { "type": "OperandRef", "name": "n" },
        { "type": "Literal", "valueType": "...Integer", "value": "2" } ] } },
    { "type": "ExpressionDef", "name": "Score",
      "expression": { "type": "Add", "operand": [
        { "type": "FunctionRef", "name": "Double", "operand": [
          { "type": "Literal", "valueType": "...Integer", "value": "2" } ] },
        { "type": "ParameterRef", "name": "Threshold" } ] } } ] } } }
```

### IR (after Load)

One case class per node, shown with empty `Library` fields left out and type names shortened. `Double`
is still a `FunctionDef`. The `WellFormedLibrary` verifier runs here.

```scala
Library(id = "Demo", version = Some("1.0.0"),
  parameters = Seq(ParameterDef("Threshold", parameterTypeName = Some("Integer"), default = Some(Literal("Integer", Some("3"))))),
  statements = Seq(
    FunctionDef("Double", context = None,
      operands = Seq(OperandDef("n", Some("Integer"))),
      body = Multiply(OperandRef("n"), Literal("Integer", Some("2"))), fluent = false, external = false),
    ExpressionDef("Score", context = None,
      expression = Add(
        FunctionRef("Double", libraryName = None, operands = Seq(Literal("Integer", Some("2")))),
        ParameterRef("Threshold", libraryName = None)))))
```

### Resolve

Resolve builds the define graph and rejects cycles (`LANG-FUNCTION`). `Score` references no other define,
so the tree is unchanged.

### Normalize

Functions are inlined first, so parameters inside inlined bodies are bound too.

1. `FunctionInliner` replaces `Double(2)` with its body, `n` bound to `2`, and drops the `FunctionDef`.
2. `ParameterResolver` replaces `ParameterRef("Threshold")` with its default (`LANG-PARAMETER`).

```scala
ExpressionDef("Score", None,
  Add(Multiply(Literal("Integer", Some("2")), Literal("Integer", Some("2"))),
      Literal("Integer", Some("3"))))
```

The `OnlyKernelNodes` check runs on the loaded library, before any Normalize pass and in every build: no
unmodeled ELM (`UnknownExpr`, `UnknownStatement`) may reach Normalize.

### Lower

The `Unfiltered` context becomes a one-row base frame with subject `'*'`. Each define is a view over it,
with its value in `__val` (`EMIT-SQL-VALUE-COLUMN`). `Score` is a cheap scalar, so it is a view, not a
barrier ([data-format.md](data-format.md) section 6).

```sql
CREATE OR REPLACE TEMP VIEW __frame_base AS
SELECT
  '*' AS __subject_id
FROM (
  SELECT 1
) AS __one

CREATE OR REPLACE TEMP VIEW Score AS
SELECT
  __subject_id,
  ((2 * 2) + 3) AS __val
FROM __frame_base AS __b
```

| `__subject_id` | `__val` |
|---|---|
| `*` | `7` |

### A lowering rule encodes CQL semantics

Lower is not a transcription. Each rule applies CQL semantics where they differ from SQL's. CQL `22 / 7`
converts both operands to Decimal, returns null on division by zero (`LANG-RUNTIME-COND`) and keeps 8
decimal places:

```sql
CASE WHEN (CAST(7 AS DECIMAL(28,8)) = 0) THEN NULL
     ELSE round((CAST(CAST(22 AS DECIMAL(28,8)) AS DECIMAL(28,8)) / CAST(CAST(7 AS DECIMAL(28,8)) AS DECIMAL(28,8))), 8)
     END AS __val
```

See `SqlScalarForms.divide` (`SqlScalarForms.scala`).

## Example B: a FHIR retrieve

One expression evaluated across every patient at once, keyed by `__subject_id` (`ARCH-SET-EVAL`).
`FhirRetrieveSpec` runs this shape against sample data.

### CQL

```cql
library Demo version '1.0.0'
using FHIR version '4.0.1'
context Patient
define "HasAnyCondition": exists [Condition]
```

### ELM and IR

```jsonc
{ "type": "ExpressionDef", "name": "HasAnyCondition", "context": "Patient",
  "expression": { "type": "Exists", "operand": {
    "type": "Retrieve", "dataType": "{http://hl7.org/fhir}Condition" } } }
```

```scala
ExpressionDef("HasAnyCondition", context = Some("Patient"),
  expression = Exists(Retrieve(
    dataType = "{http://hl7.org/fhir}Condition",
    templateId = None, codeProperty = None, codes = None, dateProperty = None, dateRange = None)))
```

Resolve, Normalize and Schedule change nothing: no references, functions or parameters, and one define.

### Lower

The Patient context becomes a base frame over the relation bound to the `[Patient]` call site. Each retrieve
reads its bound relation's `resource` struct, untouched, as the engine's `__resource`, and its patient_id as `__subject_id`
([data-binding.md](data-binding.md)). Each `<… mount>` below stands for that read of the table its call site is
bound to. `exists` counts each subject's Condition rows, grouped by `__subject_id`, and the base frame left-joins
that count, so a subject with none is `false`.

```sql
CREATE OR REPLACE TEMP VIEW __frame_base AS
SELECT
  __subject_id,
  __resource AS Patient
FROM (<Patient mount>)

CREATE OR REPLACE TEMP VIEW HasAnyCondition AS
SELECT
  __subject_id,
  coalesce(__r0, false) AS __val
FROM __frame_base AS __b LEFT OUTER JOIN (
  SELECT
    __subject_id,
    (count(__val) > 0) AS __r0
  FROM (
    SELECT
      __subject_id,
      row_number() OVER (PARTITION BY __subject_id ORDER BY CAST(__resource.id AS STRING) ASC) AS __ordinal,
      __resource AS __val
    FROM (<Condition mount>) AS __m
  ) AS __i
  GROUP BY __subject_id
) AS __rj0 USING (__subject_id)
```

### Value-set membership

`exists [Condition: "Diabetes"]` differs only in how the subjects with a match are found. The retrieve
request carries the value set as `valueSet`, and the lowering joins each Condition to the value set's one row of
codes, read from the value-set table, and keeps a Condition whose codings overlap them (`arrays_overlap`,
`LANG-TERMINOLOGY`, `plan/PlanEmit.scala`). A request that binds no terminology is refused, naming the value set
(`BIND-CALL-SITE`).

## What each step guarantees

The verifiers (`CONF-VERIFIER`) turn the flow into checked invariants, so a pass bug surfaces at the pass
that caused it.

| After | Invariant | Check |
|---|---|---|
| Load | Every ELM node is lifted. An unmodeled node becomes an explicit unknown, never dropped, and fails the compile before Normalize in every build (`CORE-NO-SILENT-MISLOWER`) | `OnlyKernelNodes`, `WellFormedLibrary` |
| Resolve | No reference cycles | `DefineGraph.assertAcyclic` |
| Normalize | The kernel type-checks | `WellTyped` |
| Lower | Every node emits SQL, or compilation fails with `UnsupportedNode` | the lowering is total by rejection |
