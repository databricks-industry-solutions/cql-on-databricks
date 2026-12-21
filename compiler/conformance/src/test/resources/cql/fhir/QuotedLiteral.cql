library QuotedLiteral version '1.0.0'

// EMIT-SQL-LITERAL: a string literal holding an escape reaches SQL as the same characters.
// CQL 1.5 String Literals: `\'` is an apostrophe, and `\"`, `\``, `\\`, `\n`, `\t`, `\f`, `\r` and `\uXXXX` are
// escapes too. A SQL literal that doubles the quote reads as two adjacent literals, so `'it''s'` is `its`.
//
// DATA (`data/fhir-coverage/`): cv-ql-quote has an Observation whose valueQuantity unit and code are `kg'm`;
// cv-ql-plain has one whose unit and code are `kg.m`.
using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "Example": 'http://example.org/fhir/CodeSystem/quoted'

code "Patient's Code": 'it\'s' from "Example" display 'the patient\'s code'

parameter "Quoted Parameter" String default 'O\'Brien'

context Patient

// A. Where the apostrophe is: the third character, so 2 (CQL counts from 0).
define "Apostrophe Position": PositionOf('\'', 'it\'s')

// B. Its length: four characters.
define "Escaped Length": Length('it\'s')

// C. A unit read off data, compared with a literal holding an apostrophe.
define "Results In Unit":
  [Observation] O
    where (O.value as Quantity).unit = 'kg\'m'

// D. For contrast: the same test with a unit that has no apostrophe.
define "Results In Plain Unit":
  [Observation] O
    where (O.value as Quantity).unit = 'kg.m'

// The other escapes, each by its length and the code of its character.
define "Escaped Text": 'a\'b\"c\`d\\e'
define "Escaped Text Length": Length('a\'b\"c\`d\\e')
define "Backslash Position": PositionOf('\\', 'a\\b')
define "Control Characters Length": Length('\n\t\f\r')
define "Unicode Escape": 'Aé'
define "Unicode Escape Length": Length('Aé')

// The same text through other paths: a code's code and display, a parameter's default, a tuple element's name.
define "Code With Apostrophe": "Patient's Code".code
define "Display With Apostrophe": "Patient's Code".display
define "Parameter With Apostrophe": "Quoted Parameter"
define "Parameter Length": Length("Quoted Parameter")
define "Tuple Element With Apostrophe": Tuple { "it's": 1 }."it's"
define "Concatenated": 'it\'s' + ' ' + "Quoted Parameter"
