library FhirCoarseDateFilter version '1.0.0'

// BIND-PREFILTER, ARCH-PUSHDOWN: the birth-date range folds into the Patient retrieve, so its relation is
// coarse-filtered by the view's `min_date` and `max_date`, one day wider than the range on each side, and the exact
// `in` is applied above it. The range's bounds are two patients' birth dates, so a coarse filter that cut at the
// bounds themselves, or a day inside them, would drop a patient the reference keeps. The other patients are pruned by
// the coarse filter and by the exact test alike.
using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Born In Window":
  [Patient] P where P.birthDate in Interval[@1980-05-01, @1985-07-07]

define "In Window":
  exists "Born In Window"
