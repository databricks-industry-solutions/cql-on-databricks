# Overview

Clinical Quality Language (CQL) is a domain-specific language that healthcare uses to express clinical logic so clinicians can read it and machines can compute it. CMS publishes its quality measures in CQL, but the language can do much more: care gap closure, care management, risk adjustment, research, interoperable analytics, and clinically-aware agents. Most CQL today runs on a specialized engine, or someone hand-translates it into another language that can quickly drift from the original specification.

CQL on Databricks runs that clinical logic where your data already lives. It compiles CQL to run on Spark, over your whole population, in your own workspace, and under your Unity Catalog governance. One Spark job evaluates every patient at once, inside your existing data pipelines. Mapping your data to FHIR, computing measures, and checking the results all happen in the same pipeline.

We want CQL to become the common language of clinical agents and analytical systems, connecting regulatory reporting and care management. And we want running it to be cheap enough that teams spend their time on what CQL can do, not on how to run it.

## Benefits

**Translation Drift:** You run the published CQL itself. Nobody hand-ports it to another language, so there is no copy that drifts from the spec, and the clinician who wrote the intent can still read what runs.

**Clinical Semantic Layer:** A guideline or measure spec written in prose gets read a little differently by every team that implements it. CQL fixes that meaning in a formal language, and it compiles and runs the same way every time. Agents and models are probabilistic; the clinical definitions they act on shouldn't be. An agent's answer, a model's feature and a quality report all rest on the same logic, and a clinician can check it.

**Unified Stack:** Your analytics stack becomes your measurement stack. Results are Delta tables, so dashboards, alerts, pipelines and Genie work on them directly. A measure stops being a quarterly report and becomes a metric anyone can ask about.

**Governance:** The compute runs in your workspace as the signed-in user: no extract, no copy, nothing leaving your perimeter. Measures and results are Unity Catalog assets, so tags, lineage, row filters and column masks apply to them like any other table.

## Uses

HL7 describes clinical knowledge in three layers: the narrative guideline, the structured knowledge and the executable logic. CQL is the executable layer, and this solution runs it on a platform most organizations already operate. You define a clinical condition once, in a CQL library that any tool can use. Then the measure, the model and the care team all mean the same thing by it.

A few of the things teams can build on the results:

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

| Example use | Status |
|---|---|
| Calculate measure populations over everyone, and keep the results as tables | Available |
| Dashboards, alerts and pipelines on the results | Available. Results are ordinary Delta tables |
| Ask questions about results from Genie or any MCP client | Available. Read-only MCP tools ([agent](agent/README.md)) |
| Read a measure as a document, run it, and trace a count down to one patient | Available ([Specification Explorer](explorer/README.md)) |
| Find each patient's open care gap, with the evidence, from the measure's own definitions | Planned |
| Care-management cohorts, model features, payment-integrity rules | Build on the result tables. Not separate features |

This solution does not replace your existing quality measure vendor. Its goal is getting CQL running on Databricks. What gets built on top of it is up to you and the community.

## Measure verification

### Published measures

We ran all 71 of the [2026 draft FHIR dQMs](https://ecqi.healthit.gov/dqm/draft-dqms) from the eCQI Resource Center, unchanged, each over about a million synthetic patients on one Medium SQL warehouse. 68 ran in full. The median measure took 71 seconds and cost $0.33 in compute at list price. Of the 58 measures with reference answers, 57 match the CQF reference engine on every patient. [docs/benchmarks.md](docs/benchmarks.md) has the method, every measure's result and the limits. We aim to support all CMS and HEDIS measures in the near future. If you have trouble with a specific measure, please open a GitHub issue.

### Example measures

The repository ships ten example measures written for it, with synthetic patients, in [`examples/measures`](examples/README.md). They follow the shape CMS uses for FHIR quality measures (QI-Core 6.0.0, exclusions and exceptions), with value sets of our own. They are examples, not published measures.

| Measure | Library | Scoring and basis | What it computes |
|---|---|---|---|
| Hypertension control | `HypertensionBPControl` | Proportion, patient | Adults 18–85 with hypertension whose most recent blood pressure is below 140/90 |
| Diabetes, high or missing HbA1c | `DiabetesHighOrMissingA1c` | Proportion, patient | Adults 18–75 with diabetes whose most recent HbA1c is above 9% or missing (lower is better) |
| Adult flu immunization | `AdultFluImmunization` | Proportion, patient | Adults seen in the flu season who were vaccinated in it, with declined or contraindicated vaccines as exceptions |
| Colorectal screening | `ColorectalScreening` | Proportion, patient | Adults 45–75 current on colorectal cancer screening, each test with its own lookback |
| Diabetes kidney protection | `DiabetesKidneyProtection` | Proportion, patient | Adults 18–80 with diabetes and kidney disease covered by a renin-angiotensin blocker for 180 days, on an SGLT2 inhibitor, and monitored |
| Statin after a cardiac event | `StatinAfterCardiacEvent` | Proportion, patient | Adults 21–85 after a heart attack, unstable angina or revascularization who started a statin within 30 days and stayed on it for 80% of the days |
| Older adult preventive care | `OlderAdultPreventiveCare` | Proportion, patient | Adults 65 and older with vaccines current, cognition assessed, and depression screened and followed up |
| Child asthma emergency follow-up | `ChildAsthmaEmergencyFollowUp` | Proportion, encounter | Emergency visits for asthma by patients 5–17 with a controller medication and a follow-up visit within 14 days |
| Emergency return within 72 hours | `EmergencyReturnWithin72Hours` | Ratio, encounter | Unplanned returns within 72 hours, per emergency visit that ended at home (lower is better) |
| Emergency time to glucose | `EmergencyTimeToGlucose` | Continuous variable, encounter | Minutes from arrival to the first blood glucose for adults with altered mental status, as a median (lower is better) |

All ten run over the 10,000 synthetic patients in `examples/data`, 1,000 synthesized for each of them (`DATA-SYNTH-SMALL`). The first four share `MeasureCommon`. The other six share five larger libraries: status helpers, common exclusions, medication coverage, emergency episodes and payer category. The compiler compiles all ten, and their results match the CQF reference engine apart from the deviations each declares. The conformance tests keep their own hand-written patients per measure, whose answer keys are checked against the CQF reference engine and the compiler ([testing-and-conformance.md](compiler/docs/testing-and-conformance.md)).

## Components

Each component has a `README.md` in its folder. Docs that span components start at [docs/README.md](docs/README.md).

| Component | Code | What it does |
|---|---|---|
| [Python client](compiler/client/README.md) (`cql-databricks`) | `compiler/client` | Runs CQL from a notebook or Job and gives you a DataFrame back. Includes Data Bindings and [durable calculations](compiler/client/docs/calculation-architecture.md), which compute the defines you ask for, and what they depend on, into Delta tables you own, with reuse |
| [Compiler](compiler/README.md) | `compiler/{core,service,server,runtime}` | Compiles CQL to run on Spark. Includes the compile service and its App, which are stateless and store nothing, and the runtime functions |
| Conformance | `compiler/conformance`, `compiler/cqf` | Measure corpus, test patients, expected results, the CQF reference engine |
| [Specification Explorer](explorer/README.md) | `explorer/`, `explorer/server/` | An App to read, edit, run and review measures |
| [Agent](agent/README.md) | `agent/` | MCP tools and skills over the results |
| [Common](common/README.md) | `common/` | The shared server library |
| [Deploy](docs/deploy.md) | `databricks.yml`, `scripts/deploy/`, `scripts/jobs/` | The Asset Bundle, its deploy scripts and Job entry points |

## Getting started

### Install

The quickest way to try it is a sandbox, a copy that only you can use. You don't need admin rights.

In Databricks, ask Genie Code:

> Install https://github.com/databricks-industry-solutions/cql-on-databricks by following the INSTALL.md instructions

Genie Code asks you for a catalog, a name for your sandbox and a serverless SQL warehouse. The install takes about 15 minutes. If you'd rather run the steps yourself, [INSTALL.md](INSTALL.md) shows how to do it in a notebook or from a terminal. To deploy it for your whole organization, see the [deploy guide](docs/deploy.md).

**Coding agents:** install it with the notebook cells in [INSTALL.md](INSTALL.md). Don't clone this repository and don't run `databricks bundle deploy`. The deploy needs built files that only a release has.

### Run your first CQL

Once it's installed, open a serverless notebook and pick the **CQL on Databricks** base environment in its Environment pane. The client is already in it, so there's nothing to install. If you don't name an environment, CQL runs in the default one, with its data, value sets and libraries.

```python
from cql_databricks.compiler import cql
cql('define "Two": 2 + 2').exec("Two").display()
```

### Run CQL over your own data

CQL reads FHIR resources. Your data can stay in its own shape: a view maps it to FHIR, and CQL runs over the view. This example does it for OMOP visits.

**1. Map the data.** A view turns OMOP `visit_occurrence` rows into FHIR `Encounter` resources. It returns the resource as a struct column, `resource`, beside the patient key, `patient_id`. It maps only the fields the CQL reads.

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

**2. Write the CQL.** A `%%cql` cell declares a library, once the notebook has run `%reload_ext cql_databricks.compiler`. The CQL speaks only FHIR. It knows nothing of OMOP.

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

**3. Run it over the views.** `use_resolvers` points the run at the views. The library it includes, FHIRHelpers, still comes from the default environment. `exec()` returns one DataFrame per define, with one row per patient.

```python
from cql_databricks.compiler import cql, use_resolvers
from cql_databricks.resolvers import DataFrameDataResolver

use_resolvers(data=DataFrameDataResolver({"Patient": spark.table("patient"), "Encounter": spark.table("encounter")}))
results = cql(library="OmopVisits").exec("Visit Count", "Had Emergency Visit")
```

[docs/getting-started.md](docs/getting-started.md) has a path for each kind of user: business users in a notebook, Genie One or the Specification Explorer; named environments such as PROD and UAT; engineers bringing their own data; and contributors building locally. [docs/concepts.md](docs/concepts.md) explains environments, resolvers, the data contract and results, and [docs/usage-scenarios.md](docs/usage-scenarios.md) what people use it for.

## How it works

A CQL engine usually evaluates one patient at a time. This compiler translates CQL, through ELM and a typed intermediate form, into a Spark job that evaluates every patient at once. You get DataFrames back, and you can trace any result to the CQL define that produced it.

It runs on your warehouse or cluster, as you, under your Unity Catalog grants, and results go where you put them. The only shared service is the compiler, which is stateless and stores nothing.

The compiler and its runtime functions take no Databricks dependency. That keeps them testable on a local Spark server, and the build checks it (`./gradlew checkNeutrality`).

## Support and contributing

To adopt it in production, talk to your Databricks account team. Databricks Professional Services can help you deploy it, connect your own data and measures, and run it at scale.

Open a GitHub issue for bugs or questions, and the team will review it on a best-effort basis. Report security issues to bugbounty@databricks.com.

All patient data in this repository is synthetic. There are no real patients and no PHI. Never attach real patient data, PHI or credentials to an issue or a security report.

## License

[LICENSE](LICENSE.md). The copyright notice and open-source dependency attributions are in [NOTICE](NOTICE.md).
