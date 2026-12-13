library FhirMeasureObservation version '1.0.0'

// BUILD-CLIENT-OBSERVATION: a target that names a measure observation function compiles a define the compiler builds.
// The harness builds one for each function below and checks it against the reference's value of the define written
// beside it (Corpus `observations`): "Visit Minutes" against "Observed Minutes", "Visit Count" against "Counted".
// An episode function runs over the Measure Population less the Measure Population Exclusions, and returns all its
// values, so two visits of the same length keep both.
//
// DATA (`data/qicore/`): mo1 has two finished visits of 60 minutes and one cancelled visit of 30 minutes. q4 has a
// 30-minute and a 60-minute visit. fl1 has a 2,940-minute admission and a 60-minute follow-up. Other patients have
// one 60-minute visit or none.
//   Observed Minutes:   mo1 {60, 60}   q4 {30, 60}   fl1 {2940, 60}
//   Counted:            mo1 3   q4 2   fl1 2
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Initial Population":
  [Encounter] E where start of E.period is not null sort by start of period

define "Measure Population":
  "Initial Population"

define "Measure Population Exclusions":
  "Measure Population" E where E.status = 'cancelled'

define function "Visit Minutes"(Visit Encounter):
  minutes between start of Visit.period and end of Visit.period

define function "Visit Count"():
  Count("Measure Population")

define "Observed Minutes":
  ("Measure Population" except "Measure Population Exclusions") M return all "Visit Minutes"(M)

define "Counted":
  "Visit Count"()
