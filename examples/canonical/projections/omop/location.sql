-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 location, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Each FHIR Location's address. OMOP's location is an address; the place of care is a care_site.
SELECT pmod(xxhash64(id), 1000000000000000000) AS location_id, address_line AS address_1, city, state, postal_code AS zip,
  id AS location_source_value
FROM {canonical}.location
