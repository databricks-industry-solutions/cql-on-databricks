# Usage scenarios

What people do with CQL on Databricks, and how each piece of the product serves it. Each scenario says what works
today and what is planned. To start, see [getting-started.md](getting-started.md). For how runs find data and
keep results, see [concepts.md](concepts.md).

CQL is the HL7 standard language for clinical logic that people can read and computers can run. Written once, a
definition such as "controlled blood pressure" means the same thing to every person, Job and agent that uses it.
CQL on Databricks compiles it to Spark, so it runs over every patient at once, in your workspace, as you.

## Quality management

*Measure quality all year, not once a year, and act on gaps before the period closes.*

Most organizations learn how they did on a measure after the measurement period has closed. By then, the patients
who could have moved the rate were missed months ago. Here the same measure you report can run every night over the
whole population, so the rate becomes a line you watch all year.

- **The rate and the worklist come from one run.** Each define is a per-patient result, so the run that gives the
  rate also says which part of the measure each patient fails. Care teams work from the definition you report.
- **Follow-up questions are CQL too.** A measure says who failed, not why. An analyst adds defines next to the
  measure's own, reusing its helper library, to find why a patient or a group failed, or how many patients one step
  would move into the numerator. Some reasons turn out to be gaps in the data, not gaps in care.
- **The same definitions serve other programs.** Value-based care contracts and risk-adjustment rules can be
  written and run the same way.

| Today | Planned |
|---|---|
| Run a measure over everyone in a notebook or a Job you schedule; per-patient results as Delta tables; follow-up defines in the same library ([07_quality_measurement](../examples/07_quality_measurement.ipynb)); read the measure in the [Specification Explorer](../explorer/README.md), and in its Analytics view see where patients stop and why, the rate by stratum, each open gap and one patient's results | Care-gap agents that explain each patient's failure in bulk |

## Shared clinical definitions for models

*Share a model's inputs as CQL definitions, so they mean the same thing everywhere the model runs.*

A predictive model has two parts: the weights it learned and the definition of each input. Most models are shared
with the weights only. Each organization that adopts one rebuilds the inputs from its own reading of a written
description, and each rebuild drifts a little. A feature such as "emergency visits in the past 12 months", rebuilt
as "emergency visits this calendar year", silently changes the score, and with it who gets outreach.

Define each input in CQL and share the definitions with the weights. Every adopter computes the same features from
the same logic, over their own FHIR data.

| Today | Planned |
|---|---|
| Define a cohort, predictors and an outcome in CQL, shape them with SQL, and fit a model in Python ([08_clinical_research](../examples/08_clinical_research.ipynb)) | — |

## Agents that write CQL, people who check it

*Give agents a clinical language they can compute and people can review.*

An agent's work has to be checked before anyone acts on it, so each hand-off needs a language a clinician can read.
Natural language is ambiguous: "patients over 100 kg during the period" doesn't say whether one reading is enough,
or whether exactly 100 kg counts. SQL is precise, but it was built for querying tables, not for checking clinical
intent. CQL is precise and reads like the rule. Each rule is a named definition that people and agents can find
and reuse.

- In Genie One, the agent's tools find a definition, reuse a saved result, run an experiment that saves nothing,
  and show the CQL they ran, so a person can review it ([agent](../agent/README.md)).
- In the Specification Explorer, the Genie panel hosts Genie One's own view, with the open measure as context. Genie One uses the same tools there.

| Today | Planned |
|---|---|
| MCP tools and skills for Genie One and other MCP clients, in the default environment; Genie One inside the Specification Explorer, in the Genie panel, told the environment picked (`APP-GENIE-PANEL`); the Specification Explorer opened by a link that names the environment, the library (with or without a version) and a define (`APP-EXPLORER-URL`) | Naming an environment per tool call, such as comparing UAT with PROD; care-gap agents; Pages per clinical topic that link to the definitions; tools that save drafts and publish into an environment. See [knowledge-layer.md](decisions/knowledge-layer.md) |

## Mapping your data, and checking its quality

*Map only what your measures read, and see within minutes whether a change moved the rate the way you expected.*

Mapping is most of the work of running a measure on your own data: claims, labs and medications into the FHIR
shape the measure reads, with local codes mapped to standard ones. The team that maps the data is often not the team
that runs the measure, and a mapping error can surface months later as a wrong rate.

- **The measure runs in the same place as the mapping.** Change a view, rerun the measure, and see the result.
- **Map only what is read.** A view may hold any part of FHIR. If a measure reads a path your views leave out, the
  compile fails and names it ([concepts.md](concepts.md#the-data-contract)).
- **Check the mapping against the source.** Ask the same question of the source in plain SQL; CQL and SQL must name
  the same patients ([06_mapping_your_data](../examples/06_mapping_your_data.ipynb)).
- **Tables made by SQL on FHIR ViewDefinitions need no mapping back.** Give the ViewDefinitions and their tables.
  Each measure runs only when the tables kept everything it reads, and is refused otherwise, naming the fix
  ([09_sql_on_fhir_views](../examples/09_sql_on_fhir_views.ipynb)).
- **Data quality rules are CQL too.** A pregnancy recorded for a male patient, a pediatric screening for an
  80-year-old, or a surgical stay with no surgical procedure: each is a short define a clinician can read, run every
  night beside the measures. Charted over time, a define can show a feed problem, such as qualifying encounters
  that stop in May.

| Today | Planned |
|---|---|
| Views or a pipeline in FHIR shape; compile errors that name missing paths; a worked mapping with checks in notebook 06; tables made by SQL on FHIR ViewDefinitions, checked per measure, in notebook 09; data quality defines as ordinary CQL | Tools that draft mappings and their checks with AI for a person to approve (`DATA-MAPPING-VERIFY`) |

## Environments: who sees what

*Let people start without setup, and keep formal environments apart.*

- **Start with nothing to choose.** A business user, quality lead or data scientist opens a notebook or Genie One
  and runs CQL in the default environment.
- **Formal environments.** An organization with PROD, UAT and DEMO makes each an environment. Specification Explorer users pick
  one; notebooks and Jobs name one. Grants decide who sees which.
- **Projects.** An engineer prepares data for a team, makes it an environment, and grants the team. The team uses
  it from the Specification Explorer and notebooks like any other environment.

The model behind this is in [concepts.md](concepts.md#environments).

## Other uses

The same approach applies wherever clinical rules are written as logic: prior authorization (pre-filling
documentation, or testing a coverage change against past requests before it ships), payment integrity, public
health and research cohorts. The example measures include adult flu immunization and colorectal screening
([examples](../examples/README.md)).
