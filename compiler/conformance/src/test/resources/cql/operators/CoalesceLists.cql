library CoalesceLists version '1.0.0'

// LANG-LIST-NULL-STATE: Coalesce over lists gives the first list that is not null (HL7 CQL 1.5.3 Reference, Nullological
// Operators, Coalesce). A null list is not an empty list, so an empty list that comes first is kept.
//
// First Of Three:    {'a'}
// Last Of Three:     {'a'}
// Empty First:       {} (an empty list is not null)
// Null Then Empty:   {}
// All Null Lists:    null
// Count Of First:    2 ({'a', 'b'} is the first list)

define "First Of Three": Coalesce({'a'}, null, null)

define "Last Of Three": Coalesce(null, null, {'a'})

define "Empty First": Coalesce({}, {'a'})

define "Null Then Empty": Coalesce(null as List<String>, {})

define "All Null Lists": Coalesce(null as List<String>, null as List<String>)

define "Count Of First": Count(Coalesce({'a', 'b'}, {'c'}))
