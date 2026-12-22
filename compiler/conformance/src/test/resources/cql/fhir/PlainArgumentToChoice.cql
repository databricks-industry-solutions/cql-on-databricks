library PlainArgumentToChoice version '1.0.0'

// LANG-CHOICE, LANG-INTERVAL: a helper over a choice, called with elements that are a plain dateTime (DeviceRequest
// authoredOn, Condition recordedDate), a choice (Observation effective) and a plain Period (Encounter period). A plain
// dateTime converts to the choice, and is never an Interval<Quantity>, so the branch that reads `choice.low` and
// `choice.high` is never taken for it. F and G: a helper over a choice that also includes Timing, whose Timing branch
// reports that a Timing has no single interval. A plain dateTime is never a Timing either. No resource here holds a
// Timing, so the Message (severity Error, which CQF raises) is never reached.
//
// DATA (`data/fhir-plain-choice/`), Measurement Period 2026:
// pc-dr-in: a DeviceRequest authored 2026-03-15. pc-dr-before: one authored 2025-12-31. pc-dr-none: one with no
// authoredOn. pc-c-in: a Condition recorded 2026-06-01. pc-c-after: one recorded 2027-01-02. pc-o-dt: an Observation
// effective 2026-02-01. pc-o-per: one effective 2026-05-01 to 2026-05-03. pc-o-none: one with no effective.
// pc-e-span: an Encounter 2025-12-30 to 2026-01-02. pc-e-before: one in 2025.
using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

// A helper over a choice: each branch tests the choice's type, and the Interval<Quantity> branch reads its bounds.
define fluent function toPeriod(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Interval<Quantity> then
      Interval[@2000-01-01T00:00:00.0 + (choice.low as Quantity), @2000-01-01T00:00:00.0 + (choice.high as Quantity))
    else null as Interval<DateTime>
  end

// A. Called with an element that is a plain dateTime, not a choice.
define "Requests In Period":
  [DeviceRequest] R where R.authoredOn.toPeriod() during day of "Measurement Period"

// B. For contrast: called with a choice element.
define "Results In Period":
  [Observation] O where O.effective.toPeriod() during day of "Measurement Period"

// C. Called with an element that is a plain Period, not a choice.
define "Visits In Period":
  [Encounter] E where E.period.toPeriod() overlaps day of "Measurement Period"

// D. Called with a plain dateTime of another resource type.
define "Conditions Recorded In Period":
  [Condition] C where C.recordedDate.toPeriod() during day of "Measurement Period"

// E. The same helper with no Interval<Quantity> branch, called with the plain dateTime.
define fluent function toPeriodNoQuantityBounds(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Requests In Period Without Bounds Branch":
  [DeviceRequest] R where R.authoredOn.toPeriodNoQuantityBounds() during day of "Measurement Period"

// F. The helper over a choice that also includes Timing, with a Timing branch, called with the plain dateTime.
define fluent function toPeriodWithTiming(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, Timing>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Timing then Message(null as Interval<DateTime>, true, 'NOT_IMPLEMENTED', 'Error', 'A Timing has no single interval')
    else null as Interval<DateTime>
  end

define "Requests In Period With Timing Branch":
  [DeviceRequest] R where R.authoredOn.toPeriodWithTiming() during day of "Measurement Period"

// G. For contrast: the same helper called with a choice element.
define "Results In Period With Timing Branch":
  [Observation] O where O.effective.toPeriodWithTiming() during day of "Measurement Period"

// The helper's values, for each kind of argument.
define "Request Periods": [DeviceRequest] R return R.authoredOn.toPeriod()
define "Visit Periods": [Encounter] E return E.period.toPeriod()
