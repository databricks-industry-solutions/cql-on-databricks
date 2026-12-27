# Analytics

The Analytics tab shows what is true about a measure's population. It opens at `/explorer/analytics` as the measure's second tab (`APP-ANALYTICS`, `APP-PANE-TABS`). It reads the open measure's results from the runs and the environment's data, as the signed-in user, so Unity Catalog grants, row filters and column masks apply (`SEC-OBO`).

The questions a section asks are derived by rule from the compiled ELM of the measure and the libraries it includes, and from the page's own derivations (`SPEC-DATA-REQUIREMENTS`, `SPEC-CONCEPTS`). They are set when the measure opens. No question is written by hand for one measure, and no model writes one.

## Sections

The left pane is a tree of the sections, each with its cards as rows under it (`APP-ANALYTICS-NAV`). The URL names the section as `section` (`APP-URL-ROUTING`). Each section shows its name at the top, then its filters, then its cards.

| Section | Needs a run | What it shows |
|---|---|---|
| Overview | Yes | The rate, the population bars and the rate at risk |
| Trends | No | Rolling windows and how patients moved between them |
| Breakdowns | Yes | The rate and failures by stratum |
| Compare | Yes | Two defines and the patients who meet each |
| Patient Journey | Yes | The patients, one at a time |
| Terminology | No | Value set hits in the environment's data |
| Data Fitness | No | Records by month and element coverage |

Overview, Breakdowns, Compare and Patient Journey read a run's results. With no run for the environment and period, they say to refresh and show no figure.

## Overview

Overview states the performance rate with its numerator and base (`RUN-CLIENT-MEASURE-SCORE`). It states the open gaps, which are the base less the numerator, the Initial Population and exclusion counts, and the days left in the measurement period. Below them is each population as a bar. Under each gate, the criteria decisive for its departures are listed (`APP-DECISIVE-COUNT`). A criterion is decisive for a subject when flipping only that criterion changes their outcome.

### Rate at Risk

Overview states the band the reported rate could reach if the data's thin months filled in (`APP-RATE-AT-RISK`). The data check reads Data Fitness's records by month over the measurement period and the year before it, for each type a Numerator criterion reads.

- A month is thin when its records are under half that type's median month in the period, and under half the same month a year earlier. A season is therefore not a gap.
- Only months that have ended are read.
- A month under half the median whose year-earlier month holds no record is not judged, and Overview names it.
- A criterion reads the types its expression retrieves and those of every define and function it references, in any included library.
- A patient not in the Numerator is at risk when every Numerator criterion they fail reads a type with a thin month. A patient who also fails a criterion with no thin type could not cross into the Numerator. An `all-of` gate's criterion is failed by not meeting it, and an `any-of` gate's by meeting it.

The server counts the Numerator, the not-met and the at-risk patients in one statement, counts only. The band runs from the reported rate to the Numerator plus the at-risk patients, over the same base (`SPEC-POPULATION-CASCADE`). It names each criterion that widens it, with its thin types and months. With no thin month, the reported rate stands, and Overview says so. Only a proportion measure with a Numerator gate has a band.

## Trends

Trends runs the open library over windows when the reader asks (`APP-ROLLING-WINDOWS`). Each window is as long as the measurement period, in whole months, and each window is one run through the run path, as the signed-in user, in the page's environment, warehouse and location (`RUN-CLIENT-DRAFT-RESULTS`). Each window is logged as a run started by a sweep (`APP-RUN-LOG`).

- The windows end a month apart (rolling: 6, 12 or 24 of them), or a year apart (the same season each year: 3, 5 or 10 of them). The last window is the period itself.
- A period shorter than 12 months is a season, so its windows step a year apart unless the reader picks a month. With a rolling window of one, the page notes that the window mixes seasons.
- A period that is not whole months has no windows, and the page says so.
- A define whose closure never reads the measurement period has one result for every window, so it is computed once.
- No score history is kept. Each window's score is read from its own results (`RUN-CLIENT-MEASURE-SCORE`).
- The windows' runs stream as they go. A failed window shows why it failed, and the others stand.
- The chart draws each window's rate at the month it ends, and a table states each rate.

### Rate Movement

For two windows of a proportion measure, Trends shows how many patients moved between each pair of places (`APP-RATE-MOVEMENT`). Each place is a landing of the Patient Journey list (`APP-MEMBER-LIST`), and patients who are not in the Initial Population do not count. Patients join on their id across the two windows' results, in one statement.

Why the rate moved splits the change in the Numerator into exact counts. These are the patients who left the base while met, the patients still in the base who stopped or started meeting it, and the patients who joined the base met. The base's change is stated the same way.

Who moved draws every pair as a Sankey diagram. Each place in the earlier window is on the left and each place in the later window is on the right, each as tall as its patients. One band per pair is as thick as its patients, in the earlier place's color, and patients who stayed are drawn faint. A matrix under the diagram states each pair's count.

## Breakdowns

### Rate by Stratum

Breakdowns scores the measure within each bin of each subject cut the define profile uses (`APP-RATE-BY-STRATUM`, `APP-PROFILE-STRATA`). The cuts are sex, the age band at the start of the period, and the Patient's other curated scalar fields. Each bin is scored by the same cascade and arithmetic as the reported rate (`SPEC-POPULATION-CASCADE`, `RUN-CLIENT-MEASURE-SCORE`), in one statement per cut, and each bin shows its own base.

A patient with no value for a cut is in that cut's `Unknown` bin. Age bands are shown from low to high. Other cuts are shown by base, largest first, with `Unknown` last. A cut that every patient is `Unknown` in is named on one line instead of drawn. Proportion, ratio and cohort measures are stratified. A continuous-variable measure is not.

### Failure Combinations

For each gate of the flow, the exact set of sibling criteria each departing patient failed is shown, with each set's patient count (`APP-FAILURE-COMBINATIONS`). The sets come from the flow's one crosstab, do not overlap, and sum to the gate's entered patients less those who passed (`APP-COHORT-ALGEBRA`). Breakdowns draws the sets as columns over a criterion-by-set matrix, for gates with more than one set.

The failure sets are also cut by each subject cut (`APP-FAILURE-COMBINATIONS-BY-STRATUM`), so a patient falls in the same bin in both. For each bin, the server counts the patients who entered the gate and the patients who failed each exact set, by the flow's own CTEs, in one statement per cut. A bin's sets and its passed patients sum to its entered patients. Counts only leave the server.

The heatmap's rows are the gate's largest sets, at most 8. Its columns are the bins of the cut the reader picks. Each cell is the bin's share of patients who failed exactly that set, beside the gate's share overall. The cell is shaded orange when the bin's share is above the gate's and blue when it is below, by the distance. A bin of fewer than 20 entered patients is not shaded. A gate with any criterion the selection holds no result for is refused, and the refusal names it.

## Compare

Compare takes two defines of the measure's closure and, optionally, a population to count within (`APP-COMPARE-DEFINES`). It states, in one counting statement over the run's results, how many patients meet the first only, both, and the second only, and the population's own size. Compare returns counts only. A define the run holds no result for is refused, and the refusal names it.

## Patient Journey

### Member List

Patient Journey lists the patients in the Initial Population, 25 a page, beside the open patient (`APP-MEMBER-LIST`). The server returns at most 200 a page, and the list scrolls on its own, with the total that match. Each row shows the declared populations the patient is in, whether the patient meets each criterion of the Numerator gate, and, on a proportion measure, where the score's cascade places them: not met, numerator, exception, excluded, or Initial Population only. Open gaps come first, then the rows sort by id. A reader can filter by landing, and search by id at the top of the section.

The id travels in the request body, never in a URL (`APP-MEMBER-LIST`, `APP-MEMBER-DETAIL`, `APP-PATIENT-TIMELINE`, `APP-PATIENT-STANDING`, `APP-PATIENT-WINDOWS`).

### Patient Tabs

Each patient opened from the list opens in a tab beside the list (`APP-PATIENT-TABS`). At most eight tabs are open. Opening a ninth closes the oldest tab that is not shown. Closing the shown tab shows its neighbour. The tabs stay while the reader moves between sections, and reset when the measure, environment or period changes.

### Member Detail

For each gate, the open patient's page shows whether they are in its population and the criteria that kept them out or put them in (`APP-MEMBER-DETAIL`). Below the timeline and the standing, it shows their result at each define the run computed, in one statement: met or not, and the value. A list's first 20 elements and its length are shown. A define the run holds no result for is left out, never shown as not met. A define's name opens its lens (`SPEC-REF-LENS`).

### Peers

For each gate the open patient failed, the page shows how many patients failed exactly the same set of its criteria, this patient included (`APP-PATIENT-PEERS`). The count comes from the flow's failure sets (`APP-FAILURE-COMBINATIONS`). A patient the run holds no result for at one of the gate's criteria has no count.

### Windows

When Trends has computed two or more windows of a proportion measure, the open patient shows their landing in each window, oldest first (`APP-PATIENT-WINDOWS`). A window that does not hold the patient shows them as not in the Initial Population. The server reads every window's landing for the one patient in one statement. Without the windows, the page says to compute them in Trends.

### Timeline

The open patient's records appear on one time line in three bands, after the HL7 CPG's knowledge architecture (`APP-PATIENT-TIMELINE`).

- **The measure:** the measurement period, and how far back the logic looks.
- **The case features:** each define whose ELM result is a resource, or a list of them, of a type the measure retrieves. Each is marked where its records fall. A case feature is asserted when its own expression retrieves records, or inferred when it is built from other defines only.
- **The records:** one lane per type the measure retrieves, with its count.

Pressing a case feature brings out the records it holds, dims the rest, and names the defines whose expression references it. A request type has its own band (`APP-PATIENT-CARE-PLAN`). A record a define kept is filled. A record whose code is in a value set the measure filters that type by, and that no define kept, is hollow. Any other record is grey. A record with an end is drawn as a span.

A record's date is the first of the elements the CQL reads on its type as a date, by rule from the ELM. These are a cast or type test to a date, a date-time or an interval of them, a FHIRHelpers conversion to one, the value of a primitive the ELM types as one, or an operand of a timing operator. A choice element reads the column for each of those types, and a Period reads its start. How far back the logic looks is the earliest date that any `start of` or `end of` the measurement period, less a quantity, reaches. Each type returns its latest 500 records with its full count. The page says so for a type with no data table, no `patient_id` or no date read.

### Care Plan

When the measure retrieves a request type, its band appears between the case features and the records (`APP-PATIENT-CARE-PLAN`). Each record whose type has a `basedOn` element names the requests it says it fulfils, read from the data as `Type/id` references. A request a record is based on is filled and linked to that record. A request no record is based on is hollow.

### Evidence

For each record of the open patient that a define with a lookback kept, the case shows the day the record ages out of that lookback (`APP-PATIENT-EVIDENCE`). That day is the record's date plus the lookback's quantity, by HL7 CQL date arithmetic. A define's lookback is the earliest `start of` or `end of` the measurement period, less a quantity, in its expression or in the defines it references. The record counts while the period's start or end, as the lookback reads it, is on or before that day. The case states whether the record still counts in the next period, which is the open period moved on by its own length. The record's tooltip states the day. At most 8 records are listed, earliest ageing out first. A record that no define keeps, such as one only an `exists` reads, has no such day.

### Standing

For each define whose ELM result is a number, a Quantity or a list, the page ranks the open patient's value among the Initial Population patients who have one, for at most 12 defines (`APP-PATIENT-STANDING`). A Quantity ranks by its value, and a list ranks by its length. The page shows the count below, equal and in all, the range, and a 20-bin histogram with the patient's bin marked. The percentile is the share below plus half the share equal.

Under each value, the page shows every threshold the CQL compares the define with: a `<`, `<=`, `>` or `>=` of the define, its `value` or its `Count`, either way round, with a number or a quantity written in the CQL, through FHIRHelpers conversions. It names the define the comparison is written in, the patient's distance from the threshold, and whether the comparison holds. A threshold in another unit than the patient's value is left out.

## Terminology

Terminology reads each coded element the measure filters by a value set, from the reads the page derives (`APP-VALUESET-HITS`, `SPEC-DATA-REQUIREMENTS`). For each element, it counts the coded values on the environment's records of that type, by code system, and marks each system by whether any value set read there holds codes of it.

For each value set, the page counts by code system the codes its expansion holds and the records that have one. These are drawn as one stacked bar of hits over a thin bar of codes. For the value set and element picked at the top, the page lists the codes of the expansion that the data contains, at most 50 by records, with each one's share and the running share. It also gives the records on the codes past those, and the count of codes no record has. The expansion is the one a run reads (`LANG-VALUESET-VERSION`). Counts are records in the environment, not patients of the measure. The page says so for an element that is not a CodeableConcept or a type with no data table, and the other elements stand.

## Data Fitness

Data Fitness reads the environment's data, not a run's results, for each type the measure retrieves (`APP-DATA-FITNESS`).

- **Records by month:** over the 12, 24 or 36 months to the period's end. Each month is shaded against that type's own median month, and a month under half of it is marked.
- **Element coverage:** the share of the type's records that hold a value at each element the measure reads (`SPEC-DATA-REQUIREMENTS`). A choice element is covered by any of its columns, and a list when it holds one.
- **Dates:** the span of the type's dates, using the dates of the Patient Journey timeline.

When the logic looks back before the period, Data Fitness states how many patients have a record on or before the earliest date it reaches, keyed by the data tables' `patient_id` (`DATA-SUBJECT-KEY`). Counts are records and patients of the environment, as the signed-in user, and only counts reach the browser. The page says so for a type with no data table or no rows, and the other types stand.
