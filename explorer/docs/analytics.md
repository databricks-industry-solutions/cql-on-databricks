# Analytics

The Analytics tab, the measure's second tab at `/explorer/analytics`, shows what is true about the measure's population (`APP-ANALYTICS`, `APP-PANE-TABS`). It reads the open measure's results from the runs and the environment's data, as the signed-in user, so Unity Catalog grants, row filters, and column masks apply (`SEC-OBO`).

When the measure opens, the page derives every question a section asks, by rule, from the compiled ELM of the measure and its included libraries, and from what the page has already derived from them (`SPEC-DATA-REQUIREMENTS`, `SPEC-CONCEPTS`). No question is written by hand for one measure, and no model writes one.

## Sections

The left pane is a tree of the sections, each with its cards as rows under it (`APP-ANALYTICS-NAV`). The URL's `section` parameter holds the open section (`APP-URL-ROUTING`). Each section shows its name at the top, then its filters, then its cards.

| Section | Needs a Run | What It Shows |
|---|---|---|
| Overview | Yes | The rate, the population bars, and the rate at risk |
| Trends | No | Rolling windows and how patients moved between them |
| Breakdowns | Yes | The rate and failures by stratum |
| Compare | Yes | Two defines and the patients who meet each |
| Patient Journey | Yes | The patients, one at a time |
| Terminology | No | Value set hits in the environment's data |
| Data Fitness | No | Records by month and element coverage |

A section that needs a run reads that run's results. With no run for the environment and period, it says to refresh and shows no figure.

## Overview

Overview states the performance rate with its numerator and base (`RUN-CLIENT-MEASURE-SCORE`). It also states the open gaps (the base less the numerator), the Initial Population and exclusion counts, and the days left in the measurement period. Below them is the measure's cohort flow: each population as a bar, and under each gate the criteria decisive for the patients who leave there (`APP-DECISIVE-COUNT`). A criterion is decisive for a subject when flipping only that criterion changes their outcome.

### Rate at Risk

Overview states the band the reported rate could reach if the data's thin months filled in (`APP-RATE-AT-RISK`). To find thin months, Overview reads Data Fitness's records by month for each type a Numerator criterion reads, over the measurement period and the year before it (up to 60 months).

- **Thin Months:** A month is thin when its records are under half that type's median month in the period, and under half the same month a year earlier, so a seasonal dip isn't a gap. Only months that have ended count.
- **Unjudged Months:** A month under half the median whose year-earlier month holds no record isn't judged, and Overview names it.
- **Types a Criterion Reads:** A criterion reads the types its own expression retrieves and those of every define and function it references, in any included library.
- **At-Risk Patients:** A patient not in the Numerator is at risk when every Numerator criterion they fail reads a type with a thin month. A patient who also fails a criterion with no thin type couldn't cross into the Numerator. In an `all-of` gate, a patient fails a criterion by not meeting it, and in an `any-of` gate, by meeting it.

The server counts the Numerator, not-met, and at-risk patients in one statement, and returns counts only. The band runs from the reported rate to the Numerator plus the at-risk patients, over the same base (`SPEC-POPULATION-CASCADE`), and it names each criterion that widens it, with its thin types and months. With no thin month, the reported rate stands, and Overview says so. Only a proportion measure with a Numerator gate has a band.

## Trends

Trends runs the open library over a series of windows when the reader asks (`APP-ROLLING-WINDOWS`). Each window is as long as the measurement period, in whole months, and each is one ordinary run, as the signed-in user, in the page's environment, warehouse, and location (`RUN-CLIENT-DRAFT-RESULTS`). Each window is logged as a run with the trigger `sweep` (`APP-RUN-LOG`).

- **Windows:** The windows end a month apart (6, 12, or 24 of them) or a year apart, on the same season each year (3, 5, or 10 of them). The last window is the period itself.
- **Short Periods:** A period shorter than 12 months steps a year apart by default. If the reader steps a month instead, the page notes that a rolling window mixes seasons.
- **Partial Months:** The server refuses a period that isn't whole months, and the page shows its error.
- **Unchanged Defines:** A define whose closure never reads the measurement period has the same result in every window, so it is computed once.
- **Scores:** No score history is kept. Each window's score is read from its own results (`RUN-CLIENT-MEASURE-SCORE`).
- **Progress:** The windows' runs stream as they go. A failed window shows why it failed, and the others still show.
- **Chart:** The chart draws each window's rate at the month it ends, with a table of the rates for screen readers.

### Rate Movement

For two windows of a proportion measure, Trends shows how many patients moved between each pair of places (`APP-RATE-MOVEMENT`). A place is a landing of the Patient Journey list (`APP-MEMBER-LIST`), or Not in the Initial Population for a patient in the other window's Initial Population only. The server matches patients by id across the two windows' results, in one statement.

The Why the rate moved card splits the change in the Numerator into exact counts: the patients who left the base while they met it, the patients still in the base who stopped or started meeting it, and the patients who joined the base already meeting it. The change in the base is broken down the same way.

The Who moved card draws every pair as a Sankey diagram, with each place in the earlier window on the left and each place in the later window on the right, each as tall as its number of patients. Each pair is one band, as thick as its number of patients and in the earlier place's color, and patients who stayed are drawn faint. A matrix under the diagram states each pair's count.

## Breakdowns

### Rate by Stratum

Breakdowns scores the measure within each bin of each subject cut, the same cuts as the right pane's Demographics tab (`APP-RATE-BY-STRATUM`, `APP-PROFILE-STRATA`). The cuts are sex, the age band at the start of the period, and the Patient's other curated scalar fields. Each bin is scored by the same cascade and arithmetic as the reported rate (`SPEC-POPULATION-CASCADE`, `RUN-CLIENT-MEASURE-SCORE`), in one statement per cut, and each bin shows its own base.

A patient with no value for a cut is in that cut's `Unknown` bin. Age bands are shown from low to high, and other cuts by base, largest first, with `Unknown` last. A cut in which every patient is `Unknown` is named on one line instead of drawn. Proportion, ratio, and cohort measures are stratified, and a continuous-variable measure isn't.

### Failure Combinations

For each gate, Breakdowns shows the exact set of sibling criteria each patient who left at that gate failed, with each set's patient count (`APP-FAILURE-COMBINATIONS`). The sets come from the cohort flow's one crosstab, don't overlap, and sum to the patients who entered the gate less those who passed (`APP-COHORT-ALGEBRA`). For a gate with more than one set, Breakdowns draws the sets as columns over a criterion-by-set matrix.

Breakdowns also splits the failure sets by each subject cut, so a patient falls in the same bin in both views (`APP-FAILURE-COMBINATIONS-BY-STRATUM`). For each bin, the server counts the patients who entered the gate and the patients who failed each exact set, from the cohort flow's own CTEs, in one statement per cut. A bin's sets and its passed patients sum to its entered patients, and only counts leave the server.

The heatmap's rows are the gate's largest sets, at most 8, and its columns are the bins of the cut the reader picks. Each cell is the bin's share of patients who failed exactly that set, beside the gate's share overall. The cell is shaded orange when the bin's share is above the gate's and blue when it's below, deeper as the distance grows. A bin of fewer than 20 entered patients isn't shaded. If the selected results have no result for one of the gate's criteria, the page refuses the gate and names that criterion.

## Compare

Compare takes two defines of the measure's closure and, optionally, a population to count within (`APP-COMPARE-DEFINES`). In one counting statement over the run's results, it states how many patients meet the first only, both, and the second only, and the population's own size. Compare returns counts only. If the run has no result for a define, Compare refuses it and names it.

## Patient Journey

### Member List

Patient Journey lists the patients in the Initial Population, 25 a page, beside the open patient, with the total that match (`APP-MEMBER-LIST`). The server returns at most 200 a page. Each row shows the patient's id, their landing on a proportion measure (not met, numerator, exception, excluded, or Initial Population only, by the score's cascade), and whether they meet each criterion of the Numerator gate. The rows sort by landing in that order, then by id, and on a proportion measure the list opens filtered to not met. The reader can filter by landing and search by any part of an id.

The id travels in the request body, never in a URL, on every patient read (`APP-MEMBER-DETAIL`, `APP-PATIENT-TIMELINE`, `APP-PATIENT-STANDING`, `APP-PATIENT-WINDOWS`).

### Patient Tabs

Each patient opened from the list opens in a tab beside the list (`APP-PATIENT-TABS`). At most eight tabs are open, and opening a ninth closes the oldest tab that isn't shown. Closing the shown tab shows its neighbor. The tabs stay while the reader moves between sections, and reset when the measure, environment, or period changes.

### Member Detail

For each gate, the open patient's page shows whether they are in its population and the criteria that kept them out or put them in (`APP-MEMBER-DETAIL`). Below the timeline and the standing, it shows their result at each define the run computed, read in one statement: met or not, and the value, with a list's first 20 elements and its length. A define with no result in the run is left out, never shown as not met. A define's name opens its lens (`SPEC-REF-LENS`).

### Peers

For each gate the open patient failed, the page shows how many patients failed exactly the same set of its criteria, this patient included (`APP-PATIENT-PEERS`). The count comes from the cohort flow's failure sets (`APP-FAILURE-COMBINATIONS`). If the run has no result for this patient at one of the gate's criteria, the page shows no count.

### Windows

When Trends has computed two or more windows of a proportion measure, the page shows the open patient's landing in each window, oldest first (`APP-PATIENT-WINDOWS`). A window that doesn't hold the patient shows them as not in the Initial Population. The server reads every window's landing for the one patient in one statement. Without the windows, the page says to compute them in Trends.

### Timeline

The open patient's records appear on one timeline in three bands, after the knowledge architecture of HL7 Clinical Practice Guidelines (`APP-PATIENT-TIMELINE`):

- **The Measure:** The measurement period, and how far back the logic looks.
- **The Case Features:** Each define whose ELM result is a resource, or a list of them, of a type the measure retrieves, marked where its records fall. A case feature is asserted when its own expression retrieves records, or inferred when it's built from other defines only.
- **The Records:** One lane per type the measure retrieves, with its count.

Pressing a case feature brings out the records it holds, dims the rest, and names the defines whose expression references it. A record a define kept is filled. A record that no define kept, but whose code is in a value set the measure filters that type by, is hollow. Any other record is gray. A record with an end is drawn as a span.

A record's date is the first of the elements the CQL reads on its type as a date, found by rule from the ELM. An element is read as a date when the ELM casts or type-tests it to a date, a date-time, or an interval of them, converts it to one through FHIRHelpers, types it as such a primitive, or passes it to a timing operator. A choice element reads the column for each of those types, and a Period reads its start.

How far back the logic looks is the earliest date that any `start of` or `end of` the measurement period, less a quantity, reaches. Each type returns its latest 500 records with its full count. The page says so for a type with no data table, no `patient_id`, or no date read.

### Care Plan

When the measure retrieves a request type, its band appears between the case features and the records (`APP-PATIENT-CARE-PLAN`). A record whose type has a `basedOn` element links to the requests it fulfills, which are read from the data as `Type/id` references. A request that a record is based on is filled and linked to that record, and a request no record is based on is hollow.

### Evidence

For each record of the open patient that a define with a lookback kept, the page shows the day the record ages out of that lookback (`APP-PATIENT-EVIDENCE`):

- **Lookback:** A define's lookback is the earliest `start of` or `end of` the measurement period, less a quantity, in its expression or in the defines it references.
- **Aging Out:** The day is the record's date plus the lookback's quantity, by HL7 CQL date arithmetic. The record counts while the period's start or end, whichever the lookback reads, is on or before that day.
- **Next Period:** The page states whether the record still counts in the next period, which is the open period moved on by its own length, and the record's tooltip states the day.

At most 8 records are listed, earliest aging out first. A record that no define keeps, such as one that only an `exists` reads, has no such day.

### Standing

For each define whose ELM result is a number, a Quantity, or a list, the page ranks the open patient's value among the Initial Population patients who have one, for at most 12 defines (`APP-PATIENT-STANDING`). A Quantity ranks by its value, and a list by its length. The page shows how many patients are below, equal, and in all, the range, and a 20-bin histogram with the patient's bin marked. The percentile is the share below plus half the share equal.

Under each value, the page shows every threshold the CQL compares the define with. A threshold is a `<`, `<=`, `>`, or `>=` comparison between a number or quantity written in the CQL and the define, its `value`, or its `Count`, on either side and through FHIRHelpers conversions. For each threshold, the page names the define the comparison is written in, the patient's distance from the threshold, and whether the comparison holds. A threshold in a different unit from the patient's value is left out.

## Terminology

Terminology reads each coded element the measure filters by a value set, from the reads the page derives (`APP-VALUESET-HITS`, `SPEC-DATA-REQUIREMENTS`). For each element, it counts the coded values on the environment's records of that type, by code system, and marks whether any value set read there holds codes of that system.

For each value set, the page counts, by code system, the codes its expansion holds and the records that have one, drawn as one stacked bar of hits over a thin bar of codes. For the value set and element picked at the top, the page lists the codes of the expansion that the data contains, at most 50 by records, with each one's share and the running share. It also gives the records on the remaining codes, and the count of codes no record has. The expansion is the one a run reads (`LANG-VALUESET-VERSION`). Counts are records in the environment, not patients of the measure. The page says so for an element that isn't a CodeableConcept or a type with no data table, and the other elements still show.

## Data Fitness

Data Fitness reads the environment's data, not a run's results, for each type the measure retrieves (`APP-DATA-FITNESS`):

- **Records by Month:** Over the 12, 24, or 36 months to the period's end. Each month is shaded against that type's own median month, and a month under half of it is marked.
- **Element Coverage:** The share of the type's records that hold a value at each element the measure reads (`SPEC-DATA-REQUIREMENTS`). A choice element is covered by any of its columns, and a list when it holds at least one item.
- **Dates:** The span of the type's dates, read the same way as the Patient Journey timeline's.

When the logic looks back before the period, Data Fitness states how many patients have a record on or before the earliest date it reaches, keyed by the data tables' `patient_id` (`DATA-SUBJECT-KEY`). Counts are records and patients of the environment, read as the signed-in user, and only counts reach the browser. The page says so for a type with no data table or no rows, and the other types still show.
