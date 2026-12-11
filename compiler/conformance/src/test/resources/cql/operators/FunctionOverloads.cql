library FunctionOverloads version '1.0.0'

// Gap (LANG-FUNCTION): two user-defined functions with the same name and different operand types fail at Normalize
// ("type-based overload resolution not yet supported"). HL7 CQL 1.5.3 Author's Guide, Libraries, Functions: a
// function may be overloaded by operand type, and the call resolves to the overload whose operand types match. The
// larger example measures overload `isResulted`, `resultTime` and `isOrdered` by resource type.

define function "Describe"(value Integer): 'integer'
define function "Describe"(value String): 'string'

define "DescribeInteger": Describe(1)                                                               // 'integer'
define "DescribeString": Describe('a')                                                              // 'string'
