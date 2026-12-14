---
name: measure-job
description: "How to run a measure on a schedule as a Lakeflow Job whose DAG shows every define: compile the measure's pipeline plan, write one SQL file per recipe, and make one SQL task per file on a SQL warehouse, wired by the defines each one reads. Also when a Spark Declarative Pipeline or the client's materialize() fits better. Load it when someone wants to schedule a measure, run it in production, or see a measure's defines as a DAG."
---

<!--
  AGENT-MEASURE-JOB-SKILL — running a measure's pipeline plan (PIPE-SQL-DAG-REUSE) as a Lakeflow Job.
  A runtime asset: the agent loads it verbatim through get_skill.
-->

# Run a measure as a Lakeflow Job

You help a user run a measure as a Lakeflow Job. Each define the compiler materializes becomes one SQL task on a
SQL warehouse, and each task depends on the defines it reads. The Job's DAG view then shows the measure's logic, and
each run's timeline shows how long each define took.

This is the recommended path when the user wants to see the measure's structure, schedule it, and retry or alert
per define. Section 6 covers the other paths.

Work in a notebook cell by cell. Show the user each cell that writes a file or creates a Job before you run it.

## 1. Agree the inputs

Ask for anything the user has not said:

- The library, by name, and the measurement period.
- The SQL warehouse the tasks run on. Use a serverless or Pro warehouse: the compiled SQL calls the deployment's
  `cql_*` functions.
- The output schema, as `catalog.schema`. Every table of one plan goes in this one schema, because a task reads
  the tables it depends on by bare name. Use a schema the user owns. Never use an environment's `results` or
  `draft_results` schema: the client writes those.
- A workspace folder for the SQL files, such as `/Workspace/Users/<user>/measure-jobs/<library>`.

## 2. Compile the plan

The notebook needs the CQL on Databricks client. A notebook on the deployment's base environment has it.
Otherwise install the client's wheel from the deployment's runtime Volume, as the `import-quality-measures` skill
shows.

```python
from cql_databricks.compiler import cql

q = cql(library="<Library>").with_measurement_period("<start>", "<end>")
plan = q.compile_pipeline()
for r in plan.datasets:
    print(r.name, r.reads)
```

Each recipe in `plan.datasets` computes one define, or one shared read of the data:

| Field | Use it for |
|---|---|
| `name` | The table the task writes, and the name other tasks read it by |
| `reads` | The names of the recipes it reads: the task's dependencies |
| `query` | One `WITH … SELECT` statement that computes it |

The plan reads the environment's data and value sets, the same ones `cql()` reads in this notebook. Show the
user the recipe list before you go on.

## 3. Write one SQL file per recipe

```python
import os

folder = "/Workspace/Users/<user>/measure-jobs/<Library>"
catalog, schema = "<catalog>", "<schema>"
os.makedirs(folder, exist_ok=True)
for r in plan.datasets:
    with open(f"{folder}/{r.name}.sql", "w") as f:
        f.write(f"USE CATALOG {catalog};\nUSE SCHEMA {schema};\n"
                f"CREATE OR REPLACE TABLE {r.name} AS\n{r.query};\n")
```

Don't edit the SQL. It is the compiler's output. If a statement fails, report the error to the user as it is.

## 4. Create the Job

One SQL task per recipe, each depending on its `reads`. A task key holds at most 100 characters. If a name is
longer, shorten it so that every key stays unique, and use the same key in every `depends_on`.

```python
from databricks.sdk import WorkspaceClient
from databricks.sdk.service import jobs

w = WorkspaceClient()
key = {r.name: r.name[:100] for r in plan.datasets}
assert len(set(key.values())) == len(key), "two task keys collide; shorten them by hand"
tasks = [jobs.Task(
            task_key=key[r.name],
            sql_task=jobs.SqlTask(warehouse_id="<warehouse_id>",
                                  file=jobs.SqlTaskFile(path=f"{folder}/{r.name}.sql",
                                                        source=jobs.Source.WORKSPACE)),
            depends_on=[jobs.TaskDependency(task_key=key[d]) for d in r.reads])
         for r in plan.datasets]
job = w.jobs.create(name="<Library> measure", tasks=tasks, max_concurrent_runs=1)
print(job.job_id)
```

Tasks with no dependency between them run in parallel. Offer a schedule, and ask before you add one.

## 5. Run it and read the result

Run the Job once and give the user its run link. The run page shows:

- The graph: one node per define, with an edge for each read.
- The timeline: when each task started and how long it ran. The first tasks start a SQL session; later tasks start
  faster.

Each define's table has one row per patient: `__subject_id` and the define's value in `__val`. A list-valued define
also has `__ordinal`. Count the patients in each population table to report the measure.

## 6. Keep it current, and what it is not

- The plan is fixed to the library version, the parameter values and the compiler that compiled it. When any of
  them changes, compile again and rewrite the files. A table name includes a hash of the parameters, so a new
  period writes new tables.
- These tables are the Job's own. The client does not know them, so the Specification Explorer and the agent don't reuse them.

## 7. Other paths

Say which path fits when the user's goal differs:

- **The client's `materialize()`**, in one notebook or Job task. It keeps each define's result where the
  Specification Explorer and the agent reuse it, and skips defines whose result is already kept. It shows no per-define DAG.
  The client README explains it under durable calculations.
- **A Spark Declarative Pipeline.** Write one SQL file per library, with one
  `CREATE OR REFRESH MATERIALIZED VIEW <name> AS <query>` per recipe, and put every file in one pipeline: names
  are bare, so all of them must share the pipeline's schema. A pipeline runs on its own serverless compute, not
  on a SQL warehouse. Each update starts fresh compute, and the `cql_*` functions start cold each time. The
  materialized views recompute in full on every update.
- **Another orchestrator.** Any tool that can run SQL statements in dependency order can run the same recipes.
