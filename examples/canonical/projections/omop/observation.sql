-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 observation, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Allergies and intolerances not refuted or entered in error. OMOP keeps an allergy in observation.
SELECT pmod(xxhash64(id), 1000000000000000000) AS observation_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id,
  CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS observation_concept_id, to_date(coalesce(start, recorded)) AS observation_date,
  coalesce(start, recorded) AS observation_datetime, 32817 AS observation_type_concept_id,
  CASE WHEN encounter_id IS NULL THEN NULL ELSE pmod(xxhash64(encounter_id), 1000000000000000000) END AS visit_occurrence_id,
  code AS observation_source_value, CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS observation_source_concept_id
FROM {canonical}.allergy_intolerance
WHERE coalesce(verification, '') NOT IN ('refuted', 'entered-in-error') AND coalesce(start, recorded) IS NOT NULL
