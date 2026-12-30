/*
@description: Adults aged 45 to 75 inclusive at the end of the period who are current on colorectal cancer
  screening.
@intent: Get more adults screened for colorectal cancer, and keep them current. Each screening test has its
  own lookback, so a colonoscopy counts for longer than a stool test.
@clinicalRationale: Screening finds colorectal cancer early, when it is easier to treat, and can prevent it by
  removing polyps.
@scope: Adults aged 45 to 75 inclusive at the end of the period, with a qualifying outpatient visit in the
  ![](<#Measurement Period>) measurement period. The measure reads QI-Core 6.0.0 resources.
@nonGoal: This is not a published measure. It is an example, written for this repository.
@nonGoal: Screening that is ordered but not done does not count.
@guidance: A higher rate is better. Each lookback ends at the end of the measurement period, and reaches back
  as follows:
  - A colonoscopy: the period and the nine years before it
  - A flexible sigmoidoscopy or CT colonography: the period and the four years before it
  - A stool DNA test: the period and the two years before it
  - A fecal immunochemical test: the period only
  Patients in hospice or palliative care, with colorectal cancer, or after a total colectomy are excluded.
@howToRead: Each criterion starts with the patients it is about. Words in the text link to the lines of the
  logic that decide them. Figures count patients, unless the text says it counts records. Figures stay empty
  until the measure runs.
*/
library ColorectalScreening version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include MeasureCommon version '1.0.0' called Common

valueset "Colorectal Cancer": 'http://example.org/fhir/ValueSet/colorectal-cancer'
valueset "Total Colectomy": 'http://example.org/fhir/ValueSet/total-colectomy'
valueset "Colonoscopy": 'http://example.org/fhir/ValueSet/colonoscopy'
valueset "Flexible Sigmoidoscopy": 'http://example.org/fhir/ValueSet/flexible-sigmoidoscopy'
valueset "CT Colonography": 'http://example.org/fhir/ValueSet/ct-colonography'
valueset "Stool DNA Test": 'http://example.org/fhir/ValueSet/stool-dna-test'
valueset "Fecal Immunochemical Test": 'http://example.org/fhir/ValueSet/fecal-immunochemical-test'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: Adults who are [45 to 75 inclusive at the end of the period](#L1), with a [qualifying
  visit](<#Common.Qualifying Encounters>) in the period. Ages of the patients in this group, at the start of
  the period: ![](<#Initial Population?show=histogram&by=age>)
@guidance: Age for the limit is taken on the last day of the period. A patient who turns 76 during the period
  does not count. The chart groups patients by age at the start of the period, so its bands can differ from
  the limit.
*/
define "Initial Population":
  Common."Age At End Of Period" in Interval[45, 75]
    and exists Common."Qualifying Encounters"

/*
@description: Adults aged 45 to 75 inclusive at the end of the period who had a [qualifying
  visit](<#Common.Qualifying Encounters>) in the period. ![](#Denominator) patients fall in this group.
*/
define "Denominator":
  "Initial Population"

/*
@description: The patient is left out when any one of these holds:
@exclude:
  - [Hospice care](<#Common.In Hospice Care>) during the period, or a discharge to hospice in the period
  - A [palliative care diagnosis](<#Common.Has Palliative Care>) that overlaps the period
  - [Colorectal cancer](<#Has Colorectal Cancer>) that starts on or before the last day of the period
  - A [total colectomy](<#Had Total Colectomy>) completed on or before the last day of the period
  ![](<#Denominator Exclusions>) patients are left out.
@rationale: Care goals change in hospice and palliative care. A patient who has had colorectal cancer or a
  total colectomy no longer needs routine screening for it.
*/
define "Denominator Exclusions":
  Common."In Hospice Care"
    or Common."Has Palliative Care"
    or "Has Colorectal Cancer"
    or "Had Total Colectomy"

/*
@description: A [colorectal cancer diagnosis](#ConditionProblemsHealthConcerns?kind=retrieve) on the problem list or in an
  [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve) that is [not refuted](#L3). It must [start on or
  before the last day of the period](#L4). ![](<#Has Colorectal Cancer>) patients have the diagnosis.
@guidance: The diagnosis excludes the patient even when it starts after the last screening test.
*/
define "Has Colorectal Cancer":
  exists (([ConditionProblemsHealthConcerns: "Colorectal Cancer"]
    union [ConditionEncounterDiagnosis: "Colorectal Cancer"]) Cancer
      where Cancer.isNotRefuted()
        and start of Cancer.prevalencePeriod() on or before day of end of "Measurement Period")

/*
@description: A [total colectomy](#Procedure?kind=retrieve) that is [completed](#L2) and [ended on or before the last day
  of the period](#L3). ![](<#Had Total Colectomy>) patients had one.
*/
define "Had Total Colectomy":
  exists ([Procedure: "Total Colectomy"] Colectomy
    where Colectomy.status = 'completed'
      and end of Colectomy.performedPeriod() on or before day of end of "Measurement Period")

/*
@description: A [colonoscopy](#Procedure?kind=retrieve) that is [completed](#L2) and was [performed in the period or in
  the nine years before it](#L3-L4). ![](<#Colonoscopy Within 10 Years>) patients meet this.
*/
define "Colonoscopy Within 10 Years":
  exists ([Procedure: "Colonoscopy"] Colonoscopy
    where Colonoscopy.status = 'completed'
      and end of Colonoscopy.performedPeriod() during day of
        Interval[start of "Measurement Period" - 9 years, end of "Measurement Period"])

/*
@description: A [flexible sigmoidoscopy](#Procedure?kind=retrieve) that is [completed](#L2) and was [performed in the
  period or in the four years before it](#L3-L4). ![](<#Flexible Sigmoidoscopy Within 5 Years>) patients meet this.
*/
define "Flexible Sigmoidoscopy Within 5 Years":
  exists ([Procedure: "Flexible Sigmoidoscopy"] Sigmoidoscopy
    where Sigmoidoscopy.status = 'completed'
      and end of Sigmoidoscopy.performedPeriod() during day of
        Interval[start of "Measurement Period" - 4 years, end of "Measurement Period"])

/*
@description: A [CT colonography](#Procedure?kind=retrieve) that is [completed](#L2) and was [performed in the period or
  in the four years before it](#L3-L4). ![](<#CT Colonography Within 5 Years>) patients meet this.
*/
define "CT Colonography Within 5 Years":
  exists ([Procedure: "CT Colonography"] Colonography
    where Colonography.status = 'completed'
      and end of Colonography.performedPeriod() during day of
        Interval[start of "Measurement Period" - 4 years, end of "Measurement Period"])

/*
@description: A [stool DNA test](#LaboratoryResultObservation?kind=retrieve) that is [final, amended or corrected](#L2),
  has [a result](#L3), and is [dated in the period or in the two years before it](#L4-L5). ![](<#Stool DNA Test Within 3 Years>) patients meet this.
*/
define "Stool DNA Test Within 3 Years":
  exists ([LaboratoryResultObservation: "Stool DNA Test"] StoolDna
    where StoolDna.status in { 'final', 'amended', 'corrected' }
      and StoolDna.value is not null
      and StoolDna.latestResult() during day of
        Interval[start of "Measurement Period" - 2 years, end of "Measurement Period"])

/*
@description: A [fecal immunochemical test](#LaboratoryResultObservation?kind=retrieve) that is [final, amended or
  corrected](#L2), has [a result](#L3), and is [dated in the period](#L4). ![](<#Fecal Immunochemical Test In Period>) patients meet this.
*/
define "Fecal Immunochemical Test In Period":
  exists ([LaboratoryResultObservation: "Fecal Immunochemical Test"] Fit
    where Fit.status in { 'final', 'amended', 'corrected' }
      and Fit.value is not null
      and Fit.latestResult() during day of "Measurement Period")

/*
@description: Patients with any one of these tests inside its own lookback:
@include:
  - [A colonoscopy](<#Colonoscopy Within 10 Years>)
  - [A flexible sigmoidoscopy](<#Flexible Sigmoidoscopy Within 5 Years>)
  - [A CT colonography](<#CT Colonography Within 5 Years>)
  - [A stool DNA test](<#Stool DNA Test Within 3 Years>)
  - [A fecal immunochemical test](<#Fecal Immunochemical Test In Period>)
  Of the patients counted, ![](#Numerator?show=progress) are current on screening.
*/
define "Numerator":
  "Colonoscopy Within 10 Years"
    or "Flexible Sigmoidoscopy Within 5 Years"
    or "CT Colonography Within 5 Years"
    or "Stool DNA Test Within 3 Years"
    or "Fecal Immunochemical Test In Period"
