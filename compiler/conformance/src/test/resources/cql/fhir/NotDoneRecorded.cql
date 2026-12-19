library NotDoneRecorded version '1.0.0'

// BUILD-MODEL-VALUE-TYPES, LANG-INTERVAL: the QI-Core `recorded` of a not-done profile is typed `NotDoneRecorded`.
// That type is based on System.DateTime, so the value is a dateTime.
// The fixture reads it during a day, returned, and compared, for ProcedureNotDone and CommunicationNotDone.
//
// DATA (`data/fhir-coverage/`): cv-nd-same-day has a Visit A encounter, a not-done counseling Procedure, and a
// not-done counseling Communication, all recorded on the day of the visit.
// cv-nd-day-after has the same, recorded the day after.
// cv-nd-next-year has a not-done counseling Procedure recorded in 2027, after the Measurement Period.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Visit A": 'http://example.org/fhir/ValueSet/visit-a'
valueset "Counseling": 'http://example.org/fhir/ValueSet/counseling'

parameter "Measurement Period" Interval<DateTime>
context Patient

define "Counseling Not Done At Visit":
  [Encounter: "Visit A"] E
    with [ProcedureNotDone: "Counseling"] N
      such that N.recorded during day of E.period

define "Counseling Not Done Recorded":
  [ProcedureNotDone: "Counseling"] N
    return N.recorded

define "Counseling Not Done Recorded In Period":
  [ProcedureNotDone: "Counseling"] N
    where N.recorded <= end of "Measurement Period"
    return N.recorded

define "Communication Not Done At Visit":
  [Encounter: "Visit A"] E
    with [CommunicationNotDone: "Counseling"] C
      such that C.recorded during day of E.period

define "Communication Not Done Recorded":
  [CommunicationNotDone: "Counseling"] C
    return C.recorded

define "Communication Not Done Recorded In Period":
  [CommunicationNotDone: "Counseling"] C
    where C.recorded <= end of "Measurement Period"
    return C.recorded
