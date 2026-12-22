library UnionEquality version '1.0.0'

// LANG-TERMINOLOGY, LANG-QUANTITY, LANG-LIST: union removes duplicates by equality (HL7 CQL 1.5.3 Reference, List
// Operators, Union). Each define counts the union of two lists, so the count shows whether the two values are one.
// Codes are equal when code, system, version and display are equal, and a null version or display makes them not
// equal (Comparison Operators, Equal). Quantities are equal in a common unit.
//
// Codes Same:             1
// Codes Other Display:    2
// Codes Other Version:    2
// Codes No Display:       2
// Quantities Converted:   1
// Null Versus Empty, Null Versus Null and Empty Versus Empty are decided by the CQF reference.

codesystem "Union Codes": 'http://example.org/fhir/CodeSystem/cql-test-union'
codesystem "Union Codes V2": 'http://example.org/fhir/CodeSystem/cql-test-union' version '2'

code "U A": 'code-u' from "Union Codes" display 'Code U'
code "U A Other Display": 'code-u' from "Union Codes" display 'Other'
code "U A No Display": 'code-u' from "Union Codes"
code "U A V2": 'code-u' from "Union Codes V2" display 'Code U'

define "Codes Same": Count({ "U A" } union { "U A" })

define "Codes Other Display": Count({ "U A" } union { "U A Other Display" })

define "Codes Other Version": Count({ "U A" } union { "U A V2" })

define "Codes No Display": Count({ "U A" } union { "U A No Display" })

define "Quantities Converted": Count({ 1 'g' } union { 1000 'mg' })

define "Null Versus Empty":
  Count({ Tuple { id: 1, tags: (null as List<String>) } } union { Tuple { id: 1, tags: ({} as List<String>) } })

define "Null Versus Null":
  Count({ Tuple { id: 1, tags: (null as List<String>) } } union { Tuple { id: 1, tags: (null as List<String>) } })

define "Empty Versus Empty":
  Count({ Tuple { id: 1, tags: ({} as List<String>) } } union { Tuple { id: 1, tags: ({} as List<String>) } })
