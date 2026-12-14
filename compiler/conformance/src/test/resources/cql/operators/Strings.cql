library Strings version '1.0.0'

// The CQL string operators (LANG-STRING), each on ordinary input, the empty string and null, including a null
// computed by another expression. The Java CQF reference decides each operator's null and edge behaviour: case
// sensitivity, Upper and Lower outside ASCII, a combining mark, and characters outside the Basic Multilingual
// Plane. Length of a computed null is left out: the reference raises an error for it, which a fixture cannot
// declare (language-semantics.md section 13). Substring and PositionOf index by UTF-16 code units, as Length counts.
// Substring is null when its start is outside the string, and a null length reads to the end. Two differences from
// the reference are declared in the Corpus. A Substring that splits a character outside the Basic Multilingual
// Plane is null, where the reference returns half of it. A length that wraps the reference's 32-bit end reads to
// the end, where the reference returns ''.

define "UpperOrdinary": Upper('Hello World')
define "UpperEmpty": Upper('')
define "UpperNull": Upper(null as String)
define "UpperNullFromExpression": Upper(Lower(null as String))
define "UpperSharpS": Upper('straße')
define "UpperLigature": Upper('ﬁ')
define "UpperCompared": Upper('abc') = 'ABC'

define "LowerOrdinary": Lower('Hello World')
define "LowerEmpty": Lower('')
define "LowerNull": Lower(null as String)
define "LowerNullFromExpression": Lower(Upper(null as String))
define "LowerAccented": Lower('É')
define "LowerDottedCapitalI": Lower('İ')
define "LowerFinalSigma": Lower('ΟΔΟΣ')

define "LengthOrdinary": Length('Hello World')
define "LengthEmpty": Length('')
define "LengthNull": Length(null as String)
define "LengthOutsideBmp": Length('😀')
define "LengthCombiningMark": Length('e\u0301')
define "LengthPlusOne": Length('Hello') + 1

define "StartsWithTrue": StartsWith('Hello World', 'Hello')
define "StartsWithFalse": StartsWith('Hello World', 'World')
define "StartsWithCaseSensitive": StartsWith('Hello World', 'hello')
define "StartsWithEmptyPrefix": StartsWith('Hello World', '')
define "StartsWithOnEmpty": StartsWith('', 'Hello')
define "StartsWithEmptyOnEmpty": StartsWith('', '')
define "StartsWithNullArgument": StartsWith(null as String, 'Hello')
define "StartsWithNullPrefix": StartsWith('Hello World', null as String)
define "StartsWithBothNull": StartsWith(null as String, null as String)
define "StartsWithNullFromExpression": StartsWith(Lower(null as String), 'Hello')

define "EndsWithTrue": EndsWith('Hello World', 'World')
define "EndsWithFalse": EndsWith('Hello World', 'Hello')
define "EndsWithCaseSensitive": EndsWith('Hello World', 'WORLD')
define "EndsWithEmptySuffix": EndsWith('Hello World', '')
define "EndsWithOnEmpty": EndsWith('', 'World')
define "EndsWithEmptyOnEmpty": EndsWith('', '')
define "EndsWithOutsideBmp": EndsWith('a😀', '😀')
define "EndsWithNullArgument": EndsWith(null as String, 'World')
define "EndsWithNullSuffix": EndsWith('Hello World', null as String)
define "EndsWithNullFromExpression": EndsWith('Hello World', Upper(null as String))

define "SubstringToEnd": Substring('Hello World', 6)
define "SubstringWithLength": Substring('Hello World', 0, 5)
define "SubstringLengthPastEnd": Substring('Hello', 2, 10)
define "SubstringZeroLength": Substring('Hello', 1, 0)
define "SubstringNegativeLength": Substring('Hello', 1, -1)
define "SubstringLastCharacter": Substring('Hello', 4)
define "SubstringStartAtEnd": Substring('Hello', 5)
define "SubstringStartBeyondEnd": Substring('Hello', 9, 2)
define "SubstringNegativeStart": Substring('Hello', -1)
define "SubstringLargeStart": Substring('Hello', 2147483647)
define "SubstringLargeLength": Substring('Hello', 0, 2147483647)
define "SubstringLargeNegativeLength": Substring('Hello', 1, -2147483647)
define "SubstringLengthPastIntegerMaximum": Substring('Hello', 1, 2147483647)
define "SubstringOfEmpty": Substring('', 0)
define "SubstringNull": Substring(null as String, 0)
define "SubstringNullStart": Substring('Hello', null as Integer)
define "SubstringNullLength": Substring('Hello', 1, null as Integer)
define "SubstringNullFromExpression": Substring(Lower(null as String), 0)
define "SubstringOutsideBmp": Substring('a😀b', 1, 2)
define "SubstringAfterOutsideBmp": Substring('😀b', 2)
define "SubstringStartSplitsCharacter": Substring('a😀', 2)
define "SubstringEndSplitsCharacter": Substring('a😀', 1, 1)
define "SubstringEmptyAtSplit": Substring('a😀', 2, 0)
define "SubstringLengthOfResult": Length(Substring('Hello World', 6))

define "PositionOfFound": PositionOf('World', 'Hello World')
define "PositionOfFirstOccurrence": PositionOf('l', 'Hello')
define "PositionOfAbsent": PositionOf('z', 'Hello')
define "PositionOfCaseSensitive": PositionOf('h', 'Hello')
define "PositionOfEmptyPattern": PositionOf('', 'Hello')
define "PositionOfOnEmpty": PositionOf('a', '')
define "PositionOfEmptyOnEmpty": PositionOf('', '')
define "PositionOfNullPattern": PositionOf(null as String, 'Hello')
define "PositionOfNull": PositionOf('l', null as String)
define "PositionOfNullFromExpression": PositionOf('l', Upper(null as String))
define "PositionOfAfterOutsideBmp": PositionOf('b', '😀b')
define "PositionOfThenSubstring": Substring('id-123', PositionOf('-', 'id-123') + 1)
