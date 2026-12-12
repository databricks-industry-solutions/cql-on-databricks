library FhirFlattenLocations version '1.0.0'

// LANG-LIST: `flatten` over a list of lists built per resource, here the locations of each encounter. HL7 CQL 1.5.3
// Reference, List Operators, Flatten: a list of lists becomes one list of their elements.
//
// DATA (`data/qicore/`): fl1 has an admission at ward-b then icu (both completed) and a follow-up at clinic-a
// (active). fl2 has one encounter with no location. fl3 has no encounter.
//   Location References:   fl1 {Location/clinic-a, Location/icu, Location/ward-b}   fl2 {}   fl3 {}
//   Location Count:        fl1 3   fl2 0   fl3 0
//   Completed Locations:   fl1 {Location/icu, Location/ward-b}   fl2 {}   fl3 {}
//   Was In ICU:            fl1 true   fl2 false   fl3 false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define function "Encounter Locations"():
  flatten ([Encounter] E return E.location)

define "Location References":
  (("Encounter Locations"()) L return L.location.reference) R sort asc

define "Location Count":
  Count(flatten ([Encounter] E return (E.location L return L.location.reference)))

define "Completed Locations":
  (flatten ([Encounter] E return (E.location L where L.status = 'completed' return L.location.reference))) R
    sort asc

define "Was In ICU":
  exists ((flatten ([Encounter] E return E.location)) L where L.location.reference = 'Location/icu')
