-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 care_site, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Each organization that gives care.
SELECT pmod(xxhash64(id), 1000000000000000000) AS care_site_id, name AS care_site_name, id AS care_site_source_value
FROM {canonical}.organization
