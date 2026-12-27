-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 visit_occurrence, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Visits that happened: cancelled and planned encounters stay in the canonical model only.
SELECT pmod(xxhash64(id), 1000000000000000000) AS visit_occurrence_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id,
  CASE class WHEN 'AMB' THEN 9202 WHEN 'IMP' THEN 9201 WHEN 'EMER' THEN 9203 WHEN 'HH' THEN 581476 ELSE 0 END
    AS visit_concept_id,
  to_date(start) AS visit_start_date, start AS visit_start_datetime,
  to_date(coalesce(`end`, start)) AS visit_end_date, `end` AS visit_end_datetime, 32817 AS visit_type_concept_id,
  code AS visit_source_value, CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS visit_source_concept_id
FROM {canonical}.encounter
WHERE status IN ('finished', 'in-progress')
