# Databricks notebook source
# MAGIC %md
# MAGIC <img src="./start-here-hero.png" width="820" alt="CQL on Databricks example notebooks — Start here">
# MAGIC
# MAGIC **CQL on Databricks** compiles CQL — HL7's Clinical Quality Language — to run natively on Spark.
# MAGIC The notebooks below take it from a one-line expression to applied scenarios over FHIR data. Each
# MAGIC is self-contained and runs on serverless with nothing to attach or install, so **Run All** is the
# MAGIC whole instruction.
# MAGIC
# MAGIC **Before you start.** Open a module, hit **Run All**, then read it top to bottom. Every section says
# MAGIC what it is about to show and **exactly what the next cell should print**, so a module is worth reading
# MAGIC even before you run it — and worth comparing against once you have. Everything runs in your own
# MAGIC session against temporary views: nothing is written to a catalog, and no state is left behind. The one
# MAGIC prerequisite is that CQL on Databricks is deployed in this workspace — the **CQL on Databricks** base
# MAGIC environment each module runs on, the `cql_*` functions in Unity Catalog, and the Compiler Service.
# MAGIC
# MAGIC **Start with 01 Getting Started.** The rest assume you have seen it. The numbers are the reading order.
# MAGIC
# MAGIC ---
# MAGIC
# MAGIC ## Learning the client
# MAGIC
# MAGIC ### 01 Getting Started
# MAGIC *Setup · the two front doors · results in Python and SQL*
# MAGIC
# MAGIC The two ways to run CQL from a notebook, and how each hands its results back to Python and SQL.
# MAGIC
# MAGIC - `%%cql` — a cell whose first line is `%%cql` *is* CQL; it declares, like a Python `def`, and runs nothing
# MAGIC - `cql(...)` — the Python API: a lazy handle you can inspect, parameterize and run; `exec()` returns DataFrames
# MAGIC - Every define also lands as a session temp view, so a plain `%sql` cell can query it
# MAGIC - One session library across cells, and parameters bound from Python
# MAGIC
# MAGIC <a href="$./01_getting_started">Open the notebook →</a>
# MAGIC
# MAGIC ### 02 CQL Language Tour
# MAGIC *Mostly data-free · one idea per cell*
# MAGIC
# MAGIC What the language can express, and why it is not SQL with clinical vocabulary.
# MAGIC
# MAGIC - Null handling and three-valued logic; equality (`=`) and equivalence (`~`)
# MAGIC - Dates that carry their own precision, and timing expressions — `during`, `overlaps`, `before`
# MAGIC - Quantities with UCUM units, lists, parameters, and terminology filtering
# MAGIC - Polymorphic choice types — FHIR `value[x]` and `Choice<Encounter, Condition>`
# MAGIC
# MAGIC <a href="$./02_cql_language_tour">Open the notebook →</a>
# MAGIC
# MAGIC ### 03 Authoring Libraries
# MAGIC *Libraries in cells · edited in place · published to a folder*
# MAGIC
# MAGIC A library and a measure written in cells, run over FHIR data, edited, and published to a folder of `.cql` files.
# MAGIC
# MAGIC - A cell with a `library` header is a library a later cell can `include`
# MAGIC - The draft runs by name from Python, for any measurement period
# MAGIC - Re-running a cell replaces the library it declared, and every measure that includes it follows
# MAGIC - Write it to a folder and it runs by name; mount a Git Folder of your measures the same way
# MAGIC
# MAGIC <a href="$./03_authoring_libraries">Open the notebook →</a>
# MAGIC
# MAGIC ### 04 Inspection
# MAGIC *The define graph · ELM · the Spark plan · no data read*
# MAGIC
# MAGIC How a compiled measure is read without running it.
# MAGIC
# MAGIC - The neutral define DAG: defines, dependencies, populations and materialization boundaries
# MAGIC - The ELM, HL7's interchange form for CQL logic
# MAGIC - The Spark physical plan, over typed stubs instead of clinical data
# MAGIC
# MAGIC <a href="$./04_inspection">Open the notebook →</a>
# MAGIC
# MAGIC ### 05 Data and Knowledge Resolution
# MAGIC *Tables, files in a Volume, DataFrames, cells and folders · one answer from each*
# MAGIC
# MAGIC Every role a run reads, from each place it can come from: the environment's tables, the same content as files in its volumes, the notebook itself, or a workspace folder.
# MAGIC
# MAGIC - Data and value sets from the tables, from FHIR NDJSON and `ValueSet` JSON files, and from DataFrames
# MAGIC - A measure's libraries from the environment, from a Volume folder, or from a workspace folder
# MAGIC - `use_resolvers` sets a source for this notebook's `cql()` calls and `%%cql` cells; the rest stay the environment's
# MAGIC - Results kept for the session only, in temporary tables, and reused by the next run
# MAGIC
# MAGIC <a href="$./05_data_and_knowledge_resolution">Open the notebook →</a>
# MAGIC
# MAGIC ### 06 Mapping Your Data
# MAGIC *Your own table · SQL views to FHIR · checked against the source*
# MAGIC
# MAGIC Map patients and visits in an EHR's own shape to the FHIR resources CQL reads, run CQL over the mapping, and check it: nothing unmapped or lost, and the same answers as an independent SQL query over the source.
# MAGIC
# MAGIC - One SQL view per FHIR type returns the `resource` struct, with a crosswalk table from local codes to SNOMED CT
# MAGIC - `use_resolvers` binds the mapped views as DataFrames, so nothing is written to a catalog
# MAGIC - Completeness checks: unmapped local codes, empty required fields, rows the mapping dropped
# MAGIC - The answers check fails, naming the patients, wherever CQL and the source disagree
# MAGIC
# MAGIC <a href="$./06_mapping_your_data">Open the notebook →</a>
# MAGIC
# MAGIC ---
# MAGIC
# MAGIC ## Scenarios
# MAGIC
# MAGIC ### 07 Quality Measurement
# MAGIC *Synthetic FHIR · 10,000 patients · nothing authored in the notebook*
# MAGIC
# MAGIC A published example measure run by name from the environment's knowledge.
# MAGIC
# MAGIC - The measure `include`s a helper library, and the client resolves that closure from the environment
# MAGIC - The per-patient results, then the rate as one SQL cell
# MAGIC - A follow-up question asked of the *same* library the measure uses
# MAGIC - The same measure over a different measurement period
# MAGIC
# MAGIC <a href="$./07_quality_measurement">Open the notebook →</a>
# MAGIC
# MAGIC ### 08 Clinical Research
# MAGIC *One CQL cell · SQL · Python · the default environment, nothing loaded*
# MAGIC
# MAGIC A research question across three languages: do age, gender, palliative care and dialysis predict whether blood pressure is controlled?
# MAGIC
# MAGIC - One `%%cql` cell defines the cohort, the predictors and the outcome as standard definitions
# MAGIC - A `%sql` cell shapes the result into an analysis table
# MAGIC - A Python cell fits a logistic regression, scores it on held-out patients and bootstraps confidence intervals
# MAGIC
# MAGIC <a href="$./08_clinical_research">Open the notebook →</a>
# MAGIC
# MAGIC ### 09 SQL on FHIR Views
# MAGIC *Map your data any way you like · SQL on FHIR in four steps · a check before every run*
# MAGIC
# MAGIC CQL needs your data in the shape its model reads, however you build it. Here SQL on FHIR ViewDefinitions build it, and a measure over their tables gives the answer its FHIR gives.
# MAGIC
# MAGIC - Part 1: your ViewDefinitions, your tables, bind them, and run a measure
# MAGIC - The measure over the tables equals the measure over FHIR, for every patient
# MAGIC - Part 2: what each view kept, which example measures the tables can answer, and a view the client refuses
# MAGIC - A declaration, checked against FHIR, unblocks the refused view
# MAGIC
# MAGIC <a href="$./09_sql_on_fhir_views">Open the notebook →</a>
# MAGIC
# MAGIC ### 10 OMOP from SQL on FHIR
# MAGIC *The same patients in OMOP CDM tables · one mapping, both ways · proven per measure*
# MAGIC
# MAGIC The deploy loaded OMOP tables from the example FHIR through SQL on FHIR ViewDefinitions and a declared mapping. The same mapping reads OMOP back into FHIR, and measures run over it.
# MAGIC
# MAGIC - The mapping, and the OMOP tables it loaded
# MAGIC - OMOP read back into FHIR, and what OMOP kept of each path
# MAGIC - A measure over OMOP gives the FHIR answer, checked by running it both ways
# MAGIC - A measure OMOP can't answer as FHIR does, refused, naming the patient
# MAGIC
# MAGIC <a href="$./10_omop_from_sql_on_fhir">Open the notebook →</a>
