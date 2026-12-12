library StringConcatenate version '1.0.0'

// String concatenation (LANG-STRING). HL7 CQL 1.5.3 Reference, String Operators, Concatenate: `+` joins strings
// in order and is null when any operand is null; `&` reads a null operand as the empty string.

define "PlusTwo": 'Encounter' + '/' // 'Encounter/'
define "PlusThree": 'a' + 'b' + 'c' // 'abc'
define "PlusEmpty": '' + 'x' // 'x'
define "PlusNull": 'a' + (null as String) // null
define "AmpersandNull": 'a' & (null as String) // 'a'
define "AmpersandBothNull": (null as String) & (null as String) // ''
define "PlusComputed": '/' + Upper('id-1') // '/ID-1'
