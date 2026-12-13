library CodeEquality version '1.0.0'

// LANG-TERMINOLOGY, LANG-LIST: equality and list membership of System.Code values, and list membership with nulls.
// HL7 CQL 1.5.3 Reference, Comparison Operators, Equal: null if either argument is null, else true when "the values
// for all elements that have values, by name, are equal". The Java CQF reference answers null when an element is
// null on one side only, and equal when it is null on both. List Operators, In and Contains: equality, "with the
// exception that null elements are considered equal"; a null element is in a list that holds a null; a null list
// holds nothing.

codesystem "Test Codes": 'http://example.org/fhir/CodeSystem/cql-test'
codesystem "Test Codes V2": 'http://example.org/fhir/CodeSystem/cql-test' version '2'

code "A": 'code-a' from "Test Codes" display 'Code A'
code "A No Display": 'code-a' from "Test Codes"
code "A Other Display": 'code-a' from "Test Codes" display 'Other'
code "A V2": 'code-a' from "Test Codes V2" display 'Code A'
code "B": 'code-b' from "Test Codes" display 'Code B'

define "Equal Same": "A" = "A"                                                                  // true
define "Equal Both No Display": "A No Display" = "A No Display"                                 // true
define "Equal No Display": "A" = "A No Display"                                                 // null
define "Not Equal No Display": "A" != "A No Display"                                            // null
define "Equal Other Display": "A" = "A Other Display"                                           // false
define "Equal Other Version": "A" = "A V2"                                                      // null
define "Equal Other Code No Display": "B" = "A No Display"                                      // null
define "Equal Literal":                                                                         // true
  "A" = Code { code: 'code-a', system: 'http://example.org/fhir/CodeSystem/cql-test', display: 'Code A' }

define "Contains Same": { "A", "B" } contains "A"                                               // true
define "Contains Same No Display": { "A No Display" } contains "A No Display"                   // true
define "Contains No Display": { "A", "B" } contains "A No Display"                              // false
define "Contains Other Display": { "A", "B" } contains "A Other Display"                        // false
define "Contains Other Version": { "A", "B" } contains "A V2"                                   // false
define "Contains Absent": { "A" } contains "B"                                                  // false
define "In Same": "B" in { "A", "B" }                                                           // true
define "In No Display": "A No Display" in { "A" }                                               // false
define "Contains Null Code": { "A", null } contains (null as Code)                              // true
define "Contains Code After Null": { null, "A" } contains "A"                                   // true
define "Contains Code Not Among Null": { null, "B" } contains "A"                               // false
define "Contains In Null List": (null as List<Code>) contains "A"                               // false

define "String In Null Element List": 'a' in { 'b', null }                                      // false
define "String Null In List With Null": (null as String) in { 'b', null }                       // true
define "String Null In List": (null as String) in { 'b' }                                       // false
define "String In Null List": 'a' in (null as List<String>)                                     // false
