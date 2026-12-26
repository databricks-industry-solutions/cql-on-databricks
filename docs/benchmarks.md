# Benchmarks

How fast CQL on Databricks runs published quality measures at scale, what it costs, and how we checked that the
answers are right. Every number below comes from one measured run. The method and its limits are stated in full.

## Summary

We ran all 71 measures of the [2026 Draft FHIR dQMs](https://ecqi.healthit.gov/dqm/draft-dqms) from the eCQI
Resource Center, unchanged, each over about one million synthetic patients, on one Medium Databricks SQL Serverless
warehouse.

| Metric | Result |
|---|---|
| Measures that ran in full | 68 of 71 (3 ran in part[^partial]) |
| Measures checked against a reference | 58 of 71 |
| Checked measures whose every result agrees | 57 of 58[^cms771] |
| Patient results compared | 127,929,800, of which 127,929,200 agree (99.9995%) |
| Run time per measure | median 71 s, 90th percentile 184 s, longest 266 s, shortest 23 s |
| Measures done in under 1, 2 and 5 minutes | 29, 56 and 71 of 71 |
| All 71 measures, end to end | 104 minutes of run time for 70,895,280 patient-measure evaluations |
| Throughput | 11,413 patients per second over the whole run, median 13,996 per measure |
| Compute cost at list price | $28.99 for all 71 measures, median $0.33 per measure, $0.41 per million patient-measures |
| Compile time | median 1.6 s per measure, 109 s for all 71 |

## Method

### What ran

- **Engine:** CQL on Databricks at commit `b2596755`, with its default relational lowering. The Compiler Service
  turns each measure's CQL into SQL. It only compiles. Every statement runs on the warehouse.
- **Measures:** the 71 packages of the eCQI 2026 Draft FHIR dQMs, with their CQL and libraries as published.
  We changed nothing in them. Each measure is named here by its CMS identifier only.
- **Value sets:** for the verification population, the expansions that NLM's VSAC served for each value set the
  measures declare, loaded as a table. Each other data set uses the value-set table it was built with.
- **Measurement period:** January 1 to December 31, 2026.
- **The call:** for each measure, one `materialize()` call of the Python client over every population of the
  measure, with `mode="recompute"`. Every define is computed again and written to a Delta table. Nothing is reused
  from an earlier run.

### Where it ran

| Setting | Value |
|---|---|
| Compute | Databricks SQL warehouse, Serverless, Pro, size Medium |
| Clusters | 1 (minimum 1, maximum 1) |
| Photon | on |
| Billing rate | 24 DBU per hour, read from the workspace's billing records |
| Price | $0.70 per DBU, the list price of the SKU, AWS US East (Ohio) |
| Concurrency | one measure at a time. No other query ran on the warehouse during the run, checked in its query history. |
| Cache | the warehouse was warm. One short query started it before the first measure. |

### Data

All patients are synthetic. No real patient data was used.

| Data set | Patients | FHIR resources | Used for |
|---|---:|---:|---|
| Verification population | 997,200 | 4,867,600 | 66 measures |
| One generated population per measure | 990,000 to 1,000,000 | 2,193,350 to 3,097,385 | CMS124, CMS68, CMS69, CMS165 |
| CMS646 population | 1,100,080 | 4,639,602 | CMS646 |

The verification population is 4,986 synthetic patients, cloned 200 times. They were written as test cases for
32 measures, each case aimed at one path through a measure's logic, including near misses. Every clone holds its
own copy of each resource, so a clone is a separate patient to the engine. The four generated populations were
built for their measure at full size by a data generator. The CMS646 population is that measure's 135 test patients,
cloned to 1,000,080, plus 100,000 other synthetic patients. Each data set is stored as one Delta table per FHIR
resource type.

### What is measured

| Column | Meaning |
|---|---|
| Patients | Patients in the data set the measure ran over |
| Run (s) | Wall time of the `materialize()` call: from its first statement to its last. Compile and checking are not in it. |
| Patients per second | Patients divided by run time |
| Compile (s) | Time for the Compiler Service to compile every population of the measure to SQL |
| SQL statements, SQL (MB) | The statements the compiled plan runs, and their total text size |
| Task time (s) | Executor time summed over every statement, from the warehouse's query history |
| Cost (USD) | Run time × 24 DBU per hour × $0.70 per DBU |

## How we validated

The reference is the open-source CQL engine of the [cqframework](https://github.com/cqframework/clinical_quality_language)
project, version 4.8.0, which the CQL community uses as its reference implementation.

1. The CQF engine evaluated each synthetic patient with the measure's own CQL and the same value sets. That
   gives each patient's expected result in each population of the measure.
2. The engine's result for each patient was compared with that expected result, population by population. A
   boolean counts 1 when true. A list counts its members. A missing patient counts 0.
3. A measure agrees when every compared patient result is equal. The comparison runs on the warehouse, over the
   tables the run wrote.

Who is compared depends on the data:

- 37 measures have no test cases of their own. For 24 of them, the CQF engine evaluated all 4,986 patients of the
  verification population, and every clone was compared with its patient's answer. That is 997,200 patients, less
  any the reference engine could not evaluate[^dropped]. The other 13 are not checked yet[^unchecked].
- For the 29 measures that ran on the verification population and have test cases in it, the measure's own
  patients were compared. Those are its cases and their clones.
- For CMS646, its 1,000,080 cloned test patients were compared. For the four generated populations, every patient
  in that population's expected table was compared.

## Results

| Measure | Patients | Ran in full | Agrees with reference | Run (s) | Patients per second | Compile (s) | SQL statements | SQL (MB) | Task time (s) | Cost (USD) |
|---|---:|---|---|---:|---:|---:|---:|---:|---:|---:|
| CMS1017[^dropped] | 997,200 | yes | 100% | 135.6 | 7,352 | 1.8 | 169 | 0.47 | 89 | 0.63 |
| CMS1028 | 997,200 | yes | 100% | 212.2 | 4,700 | 1.8 | 284 | 1.56 | 126 | 0.99 |
| CMS104 | 997,200 | yes | 100% | 94.1 | 10,596 | 1.5 | 110 | 0.49 | 102 | 0.44 |
| CMS1056 | 997,200 | yes | 100% | 41.4 | 24,099 | 1.5 | 31 | 0.08 | 50 | 0.19 |
| CMS1074 | 997,200 | yes | 100% | 43.2 | 23,083 | 1.5 | 31 | 0.11 | 35 | 0.20 |
| CMS108 | 997,200 | yes | 100% | 202.6 | 4,922 | 1.9 | 382 | 2.70 | 304 | 0.95 |
| CMS1154 | 997,200 | yes | not checked[^unchecked] | 56.5 | 17,665 | 1.6 | 77 | 0.55 | 141 | 0.26 |
| CMS1157 | 997,200 | yes | 100% | 50.9 | 19,611 | 1.6 | 43 | 0.41 | 145 | 0.24 |
| CMS1173 | 997,200 | yes | 100% | 71.5 | 13,953 | 1.5 | 93 | 1.05 | 138 | 0.33 |
| CMS1206 | 997,200 | yes | 100% | 51.1 | 19,503 | 1.5 | 31 | 0.11 | 57 | 0.24 |
| CMS1218 | 997,200 | yes | 100% | 266.0 | 3,749 | 2.6 | 414 | 4.64 | 274 | 1.24 |
| CMS122 | 997,200 | yes | 100% | 89.1 | 11,194 | 1.6 | 142 | 1.31 | 224 | 0.42 |
| CMS124[^generator] | 1,000,000 | yes | 100% | 40.6 | 24,637 | 1.6 | 74 | 0.80 | 123 | 0.19 |
| CMS1244 | 997,200 | yes | 100% | 78.7 | 12,664 | 1.6 | 142 | 0.60 | 82 | 0.37 |
| CMS125 | 997,200 | yes | 100% | 78.1 | 12,762 | 1.6 | 146 | 1.55 | 166 | 0.36 |
| CMS1264 | 997,200 | yes | 100% | 53.7 | 18,573 | 1.5 | 96 | 0.40 | 42 | 0.25 |
| CMS128 | 997,200 | yes | 100% | 68.0 | 14,673 | 1.7 | 106 | 0.79 | 137 | 0.32 |
| CMS129 | 997,200 | yes | 100% | 50.1 | 19,916 | 1.6 | 100 | 0.93 | 46 | 0.23 |
| CMS130 | 997,200 | yes | 100% | 77.9 | 12,801 | 1.7 | 141 | 1.41 | 160 | 0.36 |
| CMS131 | 997,200 | yes | 100% | 91.1 | 10,941 | 1.8 | 197 | 1.51 | 176 | 0.43 |
| CMS133 | 997,200 | yes | 100% | 62.7 | 15,912 | 1.6 | 28 | 0.82 | 203 | 0.29 |
| CMS135 | 997,200 | yes | 100% | 94.6 | 10,538 | 1.6 | 165 | 1.45 | 172 | 0.44 |
| CMS136 | 997,200 | yes | 100% | 163.7 | 6,093 | 1.7 | 254 | 3.28 | 296 | 0.76 |
| CMS137 | 997,200 | yes | 100% | 93.7 | 10,647 | 1.6 | 189 | 1.34 | 178 | 0.44 |
| CMS138 | 997,200 | yes | 100% | 77.4 | 12,887 | 1.6 | 94 | 0.80 | 238 | 0.36 |
| CMS139 | 997,200 | yes | 100% | 29.1 | 34,292 | 1.4 | 37 | 0.36 | 96 | 0.14 |
| CMS142 | 997,200 | yes | 100% | 53.9 | 18,501 | 1.6 | 77 | 0.41 | 80 | 0.25 |
| CMS143 | 997,200 | yes | 100% | 50.6 | 19,723 | 1.4 | 51 | 0.32 | 80 | 0.24 |
| CMS144 | 997,200 | yes | 100% | 96.2 | 10,364 | 1.6 | 231 | 2.09 | 147 | 0.45 |
| CMS145 | 997,200 | yes | 100% | 133.5 | 7,471 | 1.8 | 307 | 3.07 | 197 | 0.62 |
| CMS146 | 997,200 | yes | 100% | 76.7 | 12,995 | 1.5 | 85 | 0.91 | 137 | 0.36 |
| CMS149 | 997,200 | yes | 100% | 51.8 | 19,244 | 1.4 | 39 | 0.32 | 97 | 0.24 |
| CMS153 | 997,200 | yes | 100% | 67.5 | 14,762 | 1.4 | 119 | 0.87 | 159 | 0.32 |
| CMS154 | 997,200 | yes | 100% | 61.5 | 16,220 | 1.5 | 75 | 0.87 | 113 | 0.29 |
| CMS155 | 997,200 | yes | 100% | 46.0 | 21,692 | 1.6 | 62 | 0.61 | 121 | 0.21 |
| CMS156 | 997,200 | yes | 100% | 192.1 | 5,192 | 2.0 | 364 | 6.31 | 392 | 0.90 |
| CMS157 | 997,200 | yes | 100% | 25.7 | 38,756 | 1.4 | 41 | 0.52 | 13 | 0.12 |
| CMS159 | 997,200 | yes | 100% | 72.0 | 13,854 | 1.5 | 91 | 0.97 | 119 | 0.34 |
| CMS165[^generator] | 1,000,000 | yes | 100% | 169.9 | 5,884 | 1.7 | 164 | 1.51 | 387 | 0.79 |
| CMS177 | 997,200 | yes | 100% | 39.0 | 25,576 | 1.5 | 36 | 0.30 | 133 | 0.18 |
| CMS190 | 997,200 | yes | 100% | 190.7 | 5,230 | 1.8 | 418 | 2.93 | 212 | 0.89 |
| CMS2[^partial] | 997,200 | partly | 100% | 29.1 | 34,268 | 0.2 | 56 | 0.29 | 47 | 0.14 |
| CMS22 | 997,200 | yes | 100% | 87.5 | 11,395 | 1.5 | 180 | 1.14 | 118 | 0.41 |
| CMS314 | 997,200 | yes | 100% | 31.2 | 31,992 | 1.6 | 31 | 0.28 | 89 | 0.15 |
| CMS334 | 997,200 | yes | 100% | 184.1 | 5,416 | 1.6 | 194 | 1.92 | 104 | 0.86 |
| CMS347 | 997,200 | yes | 100% | 90.4 | 11,035 | 1.6 | 184 | 1.82 | 246 | 0.42 |
| CMS349 | 997,200 | yes | 100% | 23.1 | 43,244 | 1.4 | 31 | 0.19 | 56 | 0.11 |
| CMS50 | 997,200 | yes | 100% | 27.7 | 36,013 | 1.4 | 39 | 0.19 | 55 | 0.13 |
| CMS506 | 997,200 | yes | 100% | 49.0 | 20,330 | 1.6 | 92 | 0.87 | 65 | 0.23 |
| CMS529[^dropped] | 997,200 | yes | 100% | 49.1 | 20,305 | 1.4 | 21 | 0.19 | 43 | 0.23 |
| CMS56 | 997,200 | yes | 100% | 199.9 | 4,988 | 1.6 | 235 | 1.99 | 246 | 0.93 |
| CMS645 | 997,200 | yes | not checked[^unchecked] | 64.5 | 15,456 | 1.5 | 104 | 0.65 | 58 | 0.30 |
| CMS646 | 1,100,080 | yes | 100% | 176.2 | 6,245 | 1.6 | 173 | 1.60 | 485 | 0.82 |
| CMS68[^generator] | 990,000 | yes | 100% | 54.4 | 18,192 | 1.5 | 23 | 0.12 | 83 | 0.25 |
| CMS69[^generator] | 990,000 | yes | 100% | 163.7 | 6,049 | 1.7 | 159 | 1.63 | 351 | 0.76 |
| CMS71 | 997,200 | yes | not checked[^unchecked] | 105.5 | 9,452 | 1.5 | 129 | 0.80 | 72 | 0.49 |
| CMS72 | 997,200 | yes | not checked[^unchecked] | 99.7 | 10,000 | 1.5 | 182 | 0.91 | 73 | 0.47 |
| CMS74 | 997,200 | yes | 100% | 30.9 | 32,324 | 1.4 | 40 | 0.34 | 41 | 0.14 |
| CMS75 | 997,200 | yes | 100% | 23.5 | 42,362 | 1.4 | 40 | 0.39 | 37 | 0.11 |
| CMS771[^cms771] | 997,200 | yes | 99.19% | 83.6 | 11,925 | 1.6 | 130 | 1.18 | 121 | 0.39 |
| CMS816 | 997,200 | yes | not checked[^unchecked] | 122.5 | 8,139 | 1.5 | 92 | 0.68 | 44 | 0.57 |
| CMS819 | 997,200 | yes | not checked[^unchecked] | 71.2 | 13,996 | 1.5 | 77 | 0.40 | 38 | 0.33 |
| CMS826 | 997,200 | yes | not checked[^unchecked] | 77.0 | 12,942 | 1.4 | 109 | 0.46 | 66 | 0.36 |
| CMS832[^partial] | 997,200 | partly | not checked[^unchecked] | 70.2 | 14,197 | 0.2 | 50 | 0.30 | 29 | 0.33 |
| CMS844 | 997,200 | yes | not checked[^unchecked] | 48.0 | 20,753 | 1.5 | 21 | 0.19 | 39 | 0.22 |
| CMS871 | 997,200 | yes | not checked[^unchecked] | 225.4 | 4,424 | 1.5 | 241 | 1.61 | 187 | 1.05 |
| CMS90 | 997,200 | yes | 100% | 112.8 | 8,841 | 1.6 | 163 | 1.48 | 260 | 0.53 |
| CMS951 | 997,200 | yes | 100% | 49.0 | 20,355 | 1.6 | 95 | 0.90 | 128 | 0.23 |
| CMS986 | 997,200 | yes | not checked[^unchecked] | 47.0 | 21,235 | 2.1 | 34 | 0.22 | 32 | 0.22 |
| CMS996[^partial] | 997,200 | partly | not checked[^unchecked] | 55.6 | 17,935 | 0.2 | 110 | 0.58 | 25 | 0.26 |
| NHSNHypoglycemia | 997,200 | yes | not checked[^unchecked] | 59.5 | 16,751 | 1.4 | 45 | 0.23 | 58 | 0.28 |

### Measure observations

Three measures also report measure observations. They ran after the populations, in a second call that reuses the
populations just computed. Observation values have no reference answer[^observations]. The check is that each
observation has a value for exactly the patients of the population it observes, less its exclusions.

| Measure | Run (s) | Cost (USD) | Membership check |
|---|---:|---:|---|
| CMS1017 | 30.4 | 0.14 | passes |
| CMS871 | 19.2 | 0.09 | passes |
| CMS986[^split] | 294.5 | 1.37 | passes |

## Limits

- **Not a certification.** Agreement here means agreement with the CQF reference engine on synthetic patients. It
  is not NCQA measure certification, ONC certification or a CMS test deck. The measures are drafts published for
  public comment, not measures adopted for a reporting period. The measures belong to their stewards, and their
  terms apply.
- **Synthetic data.** The patients were built to exercise measure logic, not to look like a real population. Real
  data with more resources per patient takes longer to read and join.
- **One run.** Each measure ran once. Three earlier runs of one measure (CMS165) with the same method took 162.5,
  165.5 and 163.3 s, and it took 169.9 s in this run. Expect a few percent between runs.
- **Cost.** The cost is compute at list price for the measured run time. It leaves out storage, the Compiler
  Service, warehouse start-up and the idle time before auto-stop. Negotiated prices are often lower.
- **Not included.** Supplemental data and stratifiers were not run. Measure observations are reported separately.
- **Reproducing.** The data sets and expected answers used here are not published. The method works on any data
  in the binding contract: compile and run a measure with the client's `materialize()`, and compare with a
  reference you trust.

[^partial]: CMS2, CMS832 and CMS996 ran in part. In each, one part of the measure uses a CQL form the compiler does
    not handle yet, and fails at compile time or at run time. The rest of the measure ran in one call. The row
    reports that call.
[^cms771]: CMS771 differs for 3 test patients, 600 patient results with their clones. The engine counts them in
    one population and the expected answer does not. We have not found the cause yet.
[^generator]: The expected answers for these generated populations come from the data generator's own evaluator,
    not from the CQF engine.
[^dropped]: The CQF engine could not evaluate some synthetic patients for CMS1017 and CMS529, because an
    Observation's value type did not fit its profile. Those patients and their clones were left out of the
    comparison, and still ran.
[^unchecked]: These 13 measures have no reference answers yet. The CQF engine has not yet evaluated the
    verification population for them. They ran, and their results are not compared.
[^observations]: The reference run returns the value of each define for each patient. Measure observations are
    functions, so it gives no value to compare.
[^split]: CMS986's observations cannot all compile in one call yet: one observation calls others, and the
    compiler fails on that form. Each ran in its own call, so its time includes some repeated work.
