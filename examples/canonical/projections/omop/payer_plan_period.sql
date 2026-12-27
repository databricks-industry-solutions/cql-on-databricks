-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 payer_plan_period, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
SELECT pmod(xxhash64(id), 1000000000000000000) AS payer_plan_period_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id,
  to_date(start) AS payer_plan_period_start_date, to_date(`end`) AS payer_plan_period_end_date,
  code AS plan_source_value
FROM {canonical}.coverage
WHERE status = 'active'
