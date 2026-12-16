library DateArithmeticPrecision version '1.0.0'

// LANG-INTERVAL: date arithmetic by calendar unit, checked against the CQF reference before any typed representation
// relies on it (HL7 CQL 1.5.3 Reference, Date and Time Operators, Add and Subtract). The readings under test: month
// and year steps clamp to the last day of the target month, and a unit finer than the value's precision is first
// converted to the value's precision with the remainder truncated, so the result keeps the value's precision.

// Month-end and leap-day clamping.
define "Jan 31 Plus 1 Month Leap Year": @2024-01-31 + 1 month
define "Jan 31 Plus 1 Month": @2023-01-31 + 1 month
define "Mar 31 Minus 1 Month": @2024-03-31 - 1 month
define "Dec 31 Plus 2 Months": @2023-12-31 + 2 months
define "Leap Day Plus 1 Year": @2024-02-29 + 1 year
define "Leap Day Plus 4 Years": @2024-02-29 + 4 years
define "Leap Day Minus 4 Years": @2024-02-29 - 4 years
define "Feb 26 Plus 1 Week Leap Year": @2024-02-26 + 1 week
define "Date Time Jan 31 Plus 1 Month": @2024-01-31T10:00:00.000Z + 1 month
define "Date Time Feb 28 Plus 1 Day": @2024-02-28T12:00:00.000Z + 1 day

// A unit finer than the value's precision.
define "Year Date Plus 30 Days": @2024 + 30 days
define "Year Date Plus 400 Days": @2024 + 400 days
define "Year Date Plus 13 Months": @2024 + 13 months
define "Month Date Plus 45 Days": @2024-01 + 45 days
define "Month Date Plus 5 Weeks": @2024-01 + 5 weeks
define "Year Date Time Plus 30 Days": @2024T + 30 days
define "Year Date Time Plus 400 Days": @2024T + 400 days
define "Month Date Time Plus 45 Days": @2024-01T + 45 days
define "Day Date Time Plus 36 Hours": @2024-01-15T + 36 hours
define "Hour Date Time Plus 90 Minutes": @2024-01-15T10 + 90 minutes
