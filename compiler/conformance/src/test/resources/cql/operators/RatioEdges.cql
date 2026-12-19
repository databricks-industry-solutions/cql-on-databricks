library RatioEdges version '1.0.0'

// LANG-QUANTITY, LANG-3VL: a Ratio is a numerator and a denominator, each a quantity, and Equal and Equivalent compare
// the two parts in turn (HL7 CQL 1.5.3 Reference, Comparison Operators, Equal and Equivalent, over Ratios). These cover
// what the operator suite does not: a null ratio, a unit scaled between the parts, and ratios in a list read per row.
//
// Ratios:          {1:2, 3:4, 1:2} (all 'cm')
// Matching:        the two rows equal to 1 'cm' : 2 'cm'
// Matching Count:  2
// Not Matching:    the one row that is not

define "Null Ratio Equal": (null as Ratio) = 1 'cm' : 2 'cm'

define "Null Ratio Equivalent": (null as Ratio) ~ (null as Ratio)

define "Scaled Unit Equal": 1 'm' : 2 'cm' = 100 'cm' : 2 'cm'

define "Ratios": { 1 'cm' : 2 'cm', 3 'cm' : 4 'cm', 1 'cm' : 2 'cm' }

define "Matching": "Ratios" R where R = 1 'cm' : 2 'cm' return R

define "Matching Count": Count("Matching")

define "Not Matching": "Ratios" R where R != 1 'cm' : 2 'cm' return R
