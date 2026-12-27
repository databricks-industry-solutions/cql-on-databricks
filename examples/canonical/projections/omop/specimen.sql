-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 specimen, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Specimens with a collection or receipt time.
SELECT pmod(xxhash64(id), 1000000000000000000) AS specimen_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id, CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS specimen_concept_id,
  32817 AS specimen_type_concept_id, to_date(coalesce(start, recorded)) AS specimen_date,
  coalesce(start, recorded) AS specimen_datetime, id AS specimen_source_id, code AS specimen_source_value
FROM {canonical}.specimen
WHERE coalesce(start, recorded) IS NOT NULL AND coalesce(status, '') <> 'entered-in-error'
