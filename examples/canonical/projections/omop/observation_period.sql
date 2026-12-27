-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 observation_period, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- From the first to the last dated record of each person.
SELECT pmod(xxhash64(patient_id), 1000000000000000000) AS observation_period_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id,
  to_date(min(start)) AS observation_period_start_date,
  to_date(max(coalesce(`end`, start))) AS observation_period_end_date, 32817 AS period_type_concept_id
FROM {canonical}.event
WHERE start IS NOT NULL AND resource_type <> 'Patient'
GROUP BY patient_id
