-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 condition_occurrence, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Conditions not refuted or entered in error.
SELECT pmod(xxhash64(id), 1000000000000000000) AS condition_occurrence_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id,
  CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS condition_concept_id,
  to_date(coalesce(start, recorded)) AS condition_start_date, coalesce(start, recorded) AS condition_start_datetime,
  to_date(`end`) AS condition_end_date, `end` AS condition_end_datetime, 32817 AS condition_type_concept_id,
  CASE WHEN encounter_id IS NULL THEN NULL ELSE pmod(xxhash64(encounter_id), 1000000000000000000) END AS visit_occurrence_id,
  code AS condition_source_value, CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS condition_source_concept_id
FROM {canonical}.condition
WHERE coalesce(verification, '') NOT IN ('refuted', 'entered-in-error') AND coalesce(start, recorded) IS NOT NULL
