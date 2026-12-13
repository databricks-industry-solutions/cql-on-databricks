library FhirUnionListProperty version '1.0.0'

// LANG-LIST: a property read off a union of two lists of resources. HL7 CQL 1.5.3 Author's Guide, Queries and
// Reference, Lists: a property of a list is the list of each element's property, flattened when the property is
// itself a list.
//
// DATA (`data/qicore-constructs/Observation.ndjson`): the cs1 and cs2 screenings of FhirChoiceSortKey.
//   Screening Statuses:      cs1 {final, final, final, amended}   cs2 {final} (a property of a list keeps duplicates)
//   Screening Categories:    cs1 four concepts      cs2 one
//   Screened In Period:      cs1 true               cs2 true   others false
//   Screening Times Count:   cs1 4                  cs2 1
//   Latest Issued:           cs1 2026-07-02T09:00   cs2 2026-04-04T09:00
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define fluent function window(c Choice<DateTime, Interval<DateTime>>):
  case
    when c is DateTime then Interval[c as DateTime, c as DateTime]
    when c is Interval<DateTime> then c as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Final Screenings":
  [ObservationScreeningAssessment] O where O.status = 'final'

define "Amended Screenings":
  [ObservationScreeningAssessment] O where O.status = 'amended'

define "Screening Statuses":
  ("Final Screenings" union "Amended Screenings").status

define "Screening Categories":
  ("Final Screenings" union "Amended Screenings").category

define "Screened In Period":
  exists ((("Final Screenings" union "Amended Screenings").effective) E where E.window() during "Measurement Period")

define "Screening Times Count":
  Count(("Final Screenings" union "Amended Screenings").effective)

define "Issued Times":
  ("Final Screenings" union "Amended Screenings").issued

define "Latest Issued":
  Max(("Final Screenings" union "Amended Screenings").issued)

define "Latest Effective Start":
  Max((("Final Screenings" union "Amended Screenings").effective) E return start of E.window())
