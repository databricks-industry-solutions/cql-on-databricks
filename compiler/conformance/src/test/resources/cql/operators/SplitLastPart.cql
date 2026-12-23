library SplitLastPart version '1.0.0'

// The last part of a Split (LANG-STRING, EMIT-SQL-NO-REGEX). HL7 CQL 1.5.3 Reference, String Operators, Split, and List
// Operators, Last: `Last(Split(s, sep))` is the text after the last separator, null for a null string and the string
// itself when the separator is not in it. QICoreCommon reads a reference's id this way. At a separator that cannot
// overlap itself, any single character included, the engine reads the text after the last separator. At `::`, which
// overlaps itself, it still splits. Each text is read per row of a query and as a literal. The texts have no empty
// part and no separator at an end, where the reference drops empty parts and the engine keeps them.

define "References": { 'Patient/123', 'Encounter/e-1', 'https://example.org/fhir/Patient/9', 'urn:uuid:abc', 'abc', 'x/😀' }
define "LastAtSlash": "References" R return all Last(Split(R, '/'))
define "LastAtColon": "References" R return all Last(Split(R, ':'))
define "LastAtDot": ({ 'a.b.c', 'abc', 'v1.2' }) T return all Last(Split(T, '.'))
define "LastAtWord": ({ '1ab2ab3', 'xaby', 'none' }) T return all Last(Split(T, 'ab'))
define "LastAtOverlapping": ({ 'a::b::c', 'a::b', 'x' }) T return all Last(Split(T, '::'))
define "LastOfLiteral": Last(Split('Patient/123', '/'))
define "LastOfLiteralNoSeparator": Last(Split('abc', '/'))
define "LastOfNull": Last(Split(null as String, '/'))
define "LastOfComputedNull": Last(Split(Upper(null as String), '/'))
define "FirstAtSlash": "References" R return all First(Split(R, '/'))
define "PartsAtSlash": Split('a/b/c', '/')
define "PartsCount": Count(Split('a/b/c', '/'))
