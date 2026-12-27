-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 procedure_occurrence, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Procedures done: not-done and entered-in-error stay in the canonical model only.
SELECT pmod(xxhash64(id), 1000000000000000000) AS procedure_occurrence_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id,
  CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS procedure_concept_id, to_date(start) AS procedure_date,
  start AS procedure_datetime, `end` AS procedure_end_datetime, 32817 AS procedure_type_concept_id,
  code AS procedure_source_value
FROM {canonical}.procedure
WHERE status IN ('completed', 'in-progress') AND start IS NOT NULL
