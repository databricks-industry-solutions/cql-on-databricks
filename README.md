# Overview

Clinical Quality Language (CQL) is a domain-specific language that healthcare uses to express clinical logic so clinicians can read it and machines can compute it. CMS publishes its quality measures in CQL, but the language can do much more: care gap closure, care management, risk adjustment, research, interoperable analytics, and clinically aware agents. Most CQL today runs on a specialized engine, or someone hand-translates it into another language that can quickly drift from the original specification.

CQL on Databricks runs that clinical logic where your data already lives. It compiles CQL to run on Spark, over your whole population, in your own workspace, and under your Unity Catalog governance. One Spark job evaluates every patient at once, inside your existing data pipelines. Mapping your data to FHIR, computing measures, and checking the results all happen in the same pipeline.

This project aims to make CQL the common language of clinical agents and analytical systems, connecting regulatory reporting and care management. It also aims to make running CQL cheap enough that teams spend their time on what CQL can do, not on how to run it.

## Benefits

**Translation Drift:** The published CQL runs as written. Nobody hand-translates it to another language, so there is no copy that drifts from the specification, and the clinician who wrote it can still understand the intent.

**Clinical Semantic Layer:** A specification written in natural language is interpreted a little differently by everyone who reads it. CQL addresses that issue using a formal and unambiguous language that compiles and runs the same way every time. Agents and models are probabilistic, but the clinical definitions they act on should not be.

**Unified Stack:** Your analytics stack becomes your measurement stack. Results are Delta tables, so dashboards, alerts, pipelines, and Genie work on them directly. Everything becomes simpler, and you iterate faster and more efficiently.

**Governance:** The compute runs in your workspace as the current user. There's no extract to another system and no external engine to configure or manage. Measures and results are Unity Catalog assets, so they get its full range of capabilities: a semantic layer (search, tags, lineage, pages), access controls (row filters, column masks), and much more.

## Uses

HL7 describes clinical knowledge in three layers: the narrative guideline, the structured knowledge, and the executable logic. CQL is the executable layer, and this solution runs it on a platform most organizations already operate. Define a clinical condition once, in a CQL library that any tool in any use case can use. Here are a few examples.

```mermaid
flowchart LR
  CQL["CQL<br/>your own libraries and measures"] --> S["Compiled for Spark"]
  S --> T[("Governed Delta tables")]
  T --> Q["Quality reporting"]
  T --> G["Care gaps"]
  T --> C["Care-management cohorts"]
  T --> M["Model features"]
  T --> A["Agent answers"]
```

| Scenario | Description |
|---|---|
| Population Measures | Calculate measure populations over everyone, and keep the results as tables. |
| Dashboards and Alerts | Build dashboards, alerts, and pipelines on the results as ordinary tables in Unity. |
| Questions About Results | Ask questions about results from Genie or any MCP client, through read-only MCP tools ([agent](agent/README.md)). |
| Measure Review | Read a measure as a document, run it, and trace a count down to one patient in the [Specification Explorer](explorer/README.md). |
| Care Gaps | Find each patient's open care gap, with the evidence, from the measure's own definitions.  |
| Cohorts, Features, and Rules | Build care-management cohorts, model features, and payment-integrity rules on the result tables. |
| Data Mapping and Quality | Map only what the measures read, check each mapping against its source in plain SQL, and run data-quality rules as ordinary CQL defines ([notebook 06](examples/06_mapping_your_data.ipynb)). |

This solution does not replace your existing quality measure vendor. Its goal is getting CQL running on Databricks. What gets built on top of it is up to you.

## Measure Testing

### Official Measures

The benchmark ran all 71 of the [2026 draft FHIR dQMs](https://ecqi.healthit.gov/dqm/draft-dqms) from the eCQI Resource Center against a million synthetic patients on one Medium SQL warehouse. Of those, 68 ran in full. The median measure took 71 seconds and cost less than $1 in compute at list price. The run measured agreement with the CQF reference engine on synthetic patients, and it isn't a certification.

### Example Measures

The repository ships ten example measures written for it, with synthetic patients, in [`examples/measures`](examples/README.md). They follow the shape CMS uses for FHIR quality measures (QI-Core 6.0.0, exclusions, and exceptions), with their own value sets. They are examples, not published measures.

| Measure | Library | Scoring and basis | What it computes |
|---|---|---|---|
| Hypertension control | `HypertensionBPControl` | Proportion, patient | Adults 18 to 85 with hypertension whose most recent blood pressure is below 140/90 |
| Diabetes, high or missing HbA1c | `DiabetesHighOrMissingA1c` | Proportion, patient | Adults 18 to 75 with diabetes whose most recent HbA1c is above 9% or missing (lower is better) |
| Adult flu immunization | `AdultFluImmunization` | Proportion, patient | Adults seen in the flu season who were vaccinated in it, with declined or contraindicated vaccines as exceptions |
| Colorectal screening | `ColorectalScreening` | Proportion, patient | Adults 45 to 75 current on colorectal cancer screening, each test with its own lookback |
| Diabetes kidney protection | `DiabetesKidneyProtection` | Proportion, patient | Adults 18 to 80 with diabetes and kidney disease covered by a renin-angiotensin blocker for 180 days, on an SGLT2 inhibitor, and monitored |
| Statin after a cardiac event | `StatinAfterCardiacEvent` | Proportion, patient | Adults 21 to 85 after a heart attack, unstable angina, or revascularization who started a statin within 30 days, stayed on it for 80% of the days, and had an LDL check |
| Older adult preventive care | `OlderAdultPreventiveCare` | Proportion, patient | Adults 65 and older with vaccines current, cognition assessed, and depression screened and followed up |
| Child asthma emergency follow-up | `ChildAsthmaEmergencyFollowUp` | Proportion, encounter | Emergency visits for asthma by patients 5 to 17 with a controller medication and a follow-up visit within 14 days |
| Emergency return within 72 hours | `EmergencyReturnWithin72Hours` | Ratio, encounter | Unplanned returns within 72 hours, per emergency visit that ended at home (lower is better) |
| Emergency time to glucose | `EmergencyTimeToGlucose` | Continuous variable, encounter | Minutes from arrival to the first blood glucose for adults with altered mental status, as a median (lower is better) |

All ten run over the 10,000 synthetic patients in `examples/data`, 1,000 synthesized for each measure (`DATA-SYNTH-SMALL`). The first four share `MeasureCommon`. The other six share five larger libraries: status helpers, common exclusions, medication coverage, emergency episodes, and payer category. The compiler compiles all ten, and their results match the CQF reference engine apart from the deviations each declares. The conformance tests keep their own hand-written patients per measure, whose answer keys are checked against the CQF reference engine and the compiler ([conformance.md](compiler/docs/conformance.md)).

## Features and Components

The repository is split into features, and a feature with more than one build unit is split into components. Each feature has a `README.md` in its folder (the welcome tour's docs are in the UI App's), and [docs/architecture.md](docs/architecture.md) maps the whole repository. The client and the conformance suite are components of the compiler, listed here on their own because people use them directly.

| Part | Code | What it does |
|---|---|---|
| [Python client](compiler/client/README.md) (`cql-databricks`), a component of the compiler | `compiler/client` | Runs CQL from a notebook or Job and returns a DataFrame. Includes Data Bindings and [durable calculations](compiler/client/docs/calculation-architecture.md), which compute the requested defines and their dependencies into Delta tables you own, and reuse results already computed |
| [Compiler](compiler/README.md) | `compiler/{core,service,server,runtime}` | Compiles CQL to run on Spark. Includes the compile service and its App, which are stateless and store nothing |
| Conformance, components of the compiler | `compiler/conformance`, `compiler/cqf` | Measure corpus, test patients, expected results, and the CQF reference engine |
| [UI App](ui/README.md) | `ui/` | The one Databricks App that serves every UI, including the Specification Explorer and the welcome tour |
| [Specification Explorer](explorer/README.md) | `explorer/` | A UI of the UI App for reading and running a measure |
| [Agent](agent/README.md) | `agent/` | MCP tools and skills over the results |
| [Installer](installer/README.md) | `installer/` | Installs a sandbox from a Databricks notebook |
| [Common](common/README.md) | `common/` | The shared server library (not a feature) |
| [Deploy](docs/deploy.md) | `databricks.yml`, `scripts/deploy/`, `scripts/jobs/` | The Asset Bundle, its deploy scripts, and Job entry points (not a feature) |

## Getting Started

### Install

The quickest way to try it is a sandbox (a copy that only you can use). A sandbox needs no admin rights, unlike the full deployment which requires elevated permission to install the MCP Tools for Genie.

In Databricks, ask Genie Code:

> Install https://github.com/databricks-industry-solutions/cql-on-databricks by following the INSTALL.md instructions

Genie Code asks you for a catalog, a name for your sandbox, and a serverless SQL warehouse. The install takes about 15 minutes. To run the steps by hand, follow [INSTALL.md](INSTALL.md) in a notebook or from a terminal. To deploy it for your whole organization, see the [deploy guide](docs/deploy.md).

### Run Your First CQL

Once it's installed, open a serverless notebook and pick the **CQL on Databricks** base environment in its Environment pane which include the client tools. Without a named environment, CQL runs in the default one, with its data, value sets, and libraries.

```python
from cql_databricks.compiler import cql
cql('define "Two": 2 + 2').exec("Two").display()
```

### Run CQL over Your Own Data

A CQL library defines the expected data model (e.g. FHIR). Any data provided to the engine must be mapped to that model. You can map and materialize ahead of time, or at runtime using a view. For example, here we map OMOP visits to FHIR.

**1. Map the Data:** A view turns OMOP `visit_occurrence` rows into FHIR `Encounter` resources. It returns the resource as a struct column, `resource`, beside the patient key, `patient_id`. It only maps the data required by the measure.

```sql
CREATE OR REPLACE TEMP VIEW encounter AS
SELECT
  person_id AS patient_id,
  named_struct(
    'id',     CAST(visit_occurrence_id AS STRING),
    'status', 'finished',
    'class',  named_struct('system', 'http://terminology.hl7.org/CodeSystem/v3-ActCode',
                           'code',   CASE visit_concept_id WHEN 9201 THEN 'IMP'
                                                           WHEN 9202 THEN 'AMB'
                                                           WHEN 9203 THEN 'EMER' END),
    'period', named_struct('start', date_format(visit_start_datetime, "yyyy-MM-dd'T'HH:mm:ss"),
                           'end',   date_format(visit_end_datetime,   "yyyy-MM-dd'T'HH:mm:ss"))
  ) AS resource
FROM visit_occurrence;
```

A second view, `patient`, gives one Patient per person: `patient_id` and a `resource` holding the `id`.

**2. Write the CQL:** Once the notebook has run `%reload_ext cql_databricks.compiler`, a `%%cql` cell declares a library. The CQL reads only FHIR resources, so nothing in it depends on OMOP.

```cql
%%cql
library OmopVisits version '1.0.0'

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Visits In 2026":
  [Encounter] E
    where start of E.period during Interval[@2026-01-01T00:00:00, @2027-01-01T00:00:00)

define "Visit Count":
  Count("Visits In 2026")

define "Had Emergency Visit":
  exists ("Visits In 2026" E where E.class.code = 'EMER')
```

**3. Run It over the Views:** The `use_resolvers` call points the run at the views. The library it includes, FHIRHelpers, still comes from the default environment. The `exec()` call returns one DataFrame per define, with one row per patient.

```python
from cql_databricks.compiler import cql, use_resolvers
from cql_databricks.resolvers import DataFrameDataResolver

use_resolvers(data=DataFrameDataResolver({"Patient": spark.table("patient"), "Encounter": spark.table("encounter")}))
results = cql(library="OmopVisits").exec("Visit Count", "Had Emergency Visit")
```

[Getting Started](docs/getting-started.md) goes further: installing, each tool and who it's for, the environments every evaluation reads from, and bringing your own data.

## How It Works

A CQL engine usually evaluates one patient at a time, whereas this compiler translates CQL (through ELM and a typed intermediate form) into Spark SQL that evaluates every patient at once. Patient context is enforced through an implicit join on every SQL expression. It returns ordinary DataFrames, which can be further composed downstream, and ensures lineage back to the original CQL that produced them.

To learn more, start with [environments](docs/getting-started.md#environments), which decide where every evaluation finds its inputs, then read the guide for each major component:

- **Data Mapping:** [data-contract.md](compiler/docs/data-contract.md) shows how to map your own tables to FHIR with a view per type, and defines the contract those views meet.
- **Client:** [compiler/client/README.md](compiler/client/README.md) covers `cql-databricks`, the Python package that helps run and manage the CQL execution and results.
- **Compiler:** [compiler/README.md](compiler/README.md) describes the compiler and its compile service. [From CQL to SQL](compiler/docs/cql-to-sql-guide.md) follows one worked example through each step that turns CQL into Spark SQL, and [compiler-internals.md](compiler/docs/compiler-internals.md) lists every rule by stage.
- **Specification Explorer:** [explorer/README.md](explorer/README.md) covers the App that visualizes a measure for clinical review, allows you to run it against your SQL warehouse, and analyze the results.
- **Genie Integration:** [agent/README.md](agent/README.md) describes the MCP tools and skills that let Genie One answer questions from the results and run CQL. [The Agent in Genie One](docs/deploy.md#the-agent-in-genie-one) shows how the deploy connects it for each user.

## Support and Contributing

To adopt it in production, talk to your Databricks account team. Databricks Professional Services can help you deploy it, connect your own data and measures, and run it at scale.

Open a GitHub issue for bugs or questions, and the team will review it on a best-effort basis. 

All patient data in this repository is synthetic. There are no real patients and no PHI. Never attach real patient data, PHI, or credentials to an issue.

## License

[LICENSE](LICENSE.md). The copyright notice and open-source dependency attributions are in [NOTICE](NOTICE.md).
