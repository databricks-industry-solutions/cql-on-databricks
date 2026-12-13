library DateTimeComponent version '1.0.0'

// LANG-DATETIME-COMPONENT: `year from` and the other component extractors. HL7 CQL 1.5.3 Reference, Date and Time
// Operators, Component From: the component as an Integer. "If the argument is null, or is not specified to the level
// of precision being extracted, the result is null."

define "Year From DateTime": year from @2024-03-15T10:30:45.123                  // 2024
define "Month From DateTime": month from @2024-03-15T10:30:45.123                // 3
define "Day From DateTime": day from @2024-03-15T10:30:45.123                    // 15
define "Hour From DateTime": hour from @2024-03-15T10:30:45.123                  // 10
define "Minute From DateTime": minute from @2024-03-15T10:30:45.123              // 30
define "Second From DateTime": second from @2024-03-15T10:30:45.123              // 45
define "Millisecond From DateTime": millisecond from @2024-03-15T10:30:45.123    // 123
define "Year From Date": year from @2024-03-15                                   // 2024
define "Month From Date": month from @2024-03-15                                 // 3
define "Day From Date": day from @2024-03-05                                     // 5
define "Year From Year Date": year from @2024                                    // 2024
define "Month From Year Date": month from @2024                                  // null
define "Day From Month Date": day from @2024-03                                  // null
define "Hour From Day DateTime": hour from DateTime(2024, 3, 15)                 // null
define "Second From Minute DateTime": second from @2024-03-15T10:30              // null
define "Hour From Time": hour from @T08:05:09.007                                // 8
define "Minute From Time": minute from @T08:05:09.007                            // 5
define "Second From Time": second from @T08:05:09.007                            // 9
define "Millisecond From Time": millisecond from @T08:05:09.007                  // 7
define "Minute From Hour Time": minute from @T08                                 // null
define "Year From Null": year from (null as Date)                                // null
define "Year Arithmetic": year from @2024-03-15 - 1                              // 2023
define "Month Comparison": month from @2024-11-01T00:00:00.0 >= 10               // true
