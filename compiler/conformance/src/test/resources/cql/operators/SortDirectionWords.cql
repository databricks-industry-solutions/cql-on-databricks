library SortDirectionWords version '1.0.0'

// LANG-QUERY-SORT: a sort by the element written `asc`, `ascending`, `desc` or `descending`. HL7 CQL 1.5.3 Author's
// Guide, Queries, Sorting: `asc` and `ascending` order from least to greatest, with nulls first, and `desc` and
// `descending` the reverse, with nulls last. ELM writes the direction as the CQL spells it.
//   Asc Short:        {1, 2, 3}           Ascending Word:   {1, 2, 3}
//   Desc Short:       {3, 2, 1}           Descending Word:  {3, 2, 1}
//   Ascending Nulls:  {null, 1, 3}        Descending Nulls: {3, 1, null}
//   First Ascending:  1                   Last Ascending:   3

define "Asc Short": ({3, 1, 2}) X sort asc
define "Ascending Word": ({3, 1, 2}) X sort ascending
define "Desc Short": ({3, 1, 2}) X sort desc
define "Descending Word": ({3, 1, 2}) X sort descending
define "Ascending Nulls": ({3, null, 1}) X sort ascending
define "Descending Nulls": ({3, null, 1}) X sort descending
define "First Ascending": First(({3, 1, 2}) X sort ascending)
define "Last Ascending": Last(({3, 1, 2}) X sort ascending)
