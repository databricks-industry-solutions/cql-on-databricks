library ToConceptEdges version '1.0.0'

// LANG-TERMINOLOGY: ToConcept of a Code and of a list of Codes, and the display and codes of the Concept. HL7 CQL 1.5.3
// Reference, Type Operators, ToConcept: a Code converts to a Concept of that one code, whose display CQF leaves null; a list
// of Codes converts to a Concept whose codes are the list's codes. Comparison Operators, Equivalent: a Concept and a
// Code are equivalent when they have the same code, whatever the display. A null Code gives a null Concept (LANG-3VL).

codesystem "Test Codes": 'http://example.org/fhir/CodeSystem/cql-test'

code "A": 'code-a' from "Test Codes" display 'Code A'
code "A No Display": 'code-a' from "Test Codes"
code "A Other Display": 'code-a' from "Test Codes" display 'Other'
code "B": 'code-b' from "Test Codes" display 'Code B'

define "Display Of Code": ToConcept(First({ "A" })).display
define "Display Of Code Without Display": ToConcept(First({ "A No Display" })).display
define "Codes Of List": Count(ToConcept({ "A", "B" }).codes)
define "First Code Of List": First(ToConcept({ "A", "B" }).codes).code
define "Null Code Is Null": ToConcept(null as Code) is null
define "Null Code Display": ToConcept(null as Code).display
define "Concept Equivalent Display Only": ToConcept(First({ "A" })) ~ First({ "A Other Display" })
define "Concept Equivalent Other Code": ToConcept(First({ "A" })) ~ First({ "B" })
