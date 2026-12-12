library FunctionOverloads version '1.0.0'

// Overloaded user-defined functions (LANG-FUNCTION). HL7 CQL 1.5.3 Author's Guide, Libraries, Functions: a function
// may be overloaded by operand type, and the call resolves to the overload whose operand types match.

define function "Describe"(value Integer): 'integer'
define function "Describe"(value String): 'string'

define "DescribeInteger": Describe(1)                                                               // 'integer'
define "DescribeString": Describe('a')                                                              // 'string'
