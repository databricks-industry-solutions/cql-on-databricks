library FhirRatioObservation version '1.0.0'

// BUILD-CLIENT-OBSERVATION: a ratio measure's observations observe its Denominator and its Numerator, each named by
// the Measure's `cqfm-criteriaReference` (FHIR Quality Measure IG, ratio measures with observations). The library
// declares no Measure Population. The harness builds a define for each function below over the population the
// corpus states for it, and checks it against the reference's value of the define written beside it:
// "Stay Minutes" over the Denominator less the Denominator Exclusions against "Observed Stay Minutes", and "Stay Hours"
// over the Numerator against "Observed Stay Hours". Each returns all its values, so two visits of one length keep both.
//
// DATA (`data/qicore/`): mo1 has two finished visits of 60 minutes and one cancelled visit of 30 minutes. q4 has a
// 30-minute and a 60-minute visit. fl1 has a 2,940-minute admission and a 60-minute follow-up. Other patients have
// one 60-minute visit or none.
//   Observed Stay Minutes:   mo1 {60, 60}   q4 {30, 60}   fl1 {2940, 60}
//   Observed Stay Hours:     mo1 {1, 1}     q4 {1}        fl1 {49, 1}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Initial Population":
  [Encounter] E where start of E.period is not null sort by start of period

define "Denominator":
  "Initial Population"

define "Denominator Exclusions":
  "Denominator" E where E.status = 'cancelled'

define "Numerator":
  "Denominator" E
    where E.status = 'finished'
      and minutes between start of E.period and end of E.period >= 60

define function "Stay Minutes"(Visit Encounter):
  minutes between start of Visit.period and end of Visit.period

define function "Stay Hours"(Visit Encounter):
  hours between start of Visit.period and end of Visit.period

define "Observed Stay Minutes":
  ("Denominator" except "Denominator Exclusions") V return all "Stay Minutes"(V)

define "Observed Stay Hours":
  "Numerator" V return all "Stay Hours"(V)
