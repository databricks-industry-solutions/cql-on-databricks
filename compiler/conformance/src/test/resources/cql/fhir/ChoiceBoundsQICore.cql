library ChoiceBoundsQICore version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

// The fluent helper of the QI-Core common library, as a measure writes it: an interval from a choice of FHIR dates,
// ages and periods. Its Interval<Quantity> arm reads the bounds of a choice of intervals (`choice.low`, `choice.high`).
define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Interval<Quantity> then Interval[Patient.birthDate + (choice.low as Quantity), Patient.birthDate + (choice.high as Quantity) + 1 year)
    when choice is Timing then Message(null as Interval<DateTime>, true, 'NOT_IMPLEMENTED', 'Error', 'Calculation of an interval from a Timing value is not supported') as Interval<DateTime>
    else null as Interval<DateTime>
  end

// Observation.effective: a dateTime, a Period, a Timing or an instant.
define "Observation Interval Known":
  exists ([ObservationClinicalResult] O where O.effective.toInterval() is not null)

define "Observation Interval Starts Before End":
  exists ([ObservationClinicalResult] O where O.effective.toInterval() starts before end of "Measurement Period")

// DiagnosticReport.effective: a dateTime or a Period.
define "Diagnostic Report Interval Known":
  exists ([DiagnosticReportLab] D where D.effective.toInterval() is not null)

define "Diagnostic Report Interval Starts Before End":
  exists ([DiagnosticReportLab] D where D.effective.toInterval() starts before end of "Measurement Period")

// Condition.onset: a dateTime, an Age, a Period or a Range.
// There is no starts-before define over Condition.onset. The data has an untagged Range (cv-c4, read by every profile
// retrieve, as the reference and the relational lowering both keep untagged rows), and the reference cannot compare a
// Range's start, read by the Interval<Quantity> arm of toInterval, with the measurement period.
define "Onset Interval Known":
  exists ([ConditionProblemsHealthConcerns] C where C.onset.toInterval() is not null)

// The bounds of the choice read straight off it, in the form the translator gives a property of a choice.
define "Observation Low Known":
  exists ([ObservationClinicalResult] O where O.effective.low is not null)

define "Diagnostic Report High Known":
  exists ([DiagnosticReportLab] D where D.effective.high is not null)
