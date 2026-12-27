-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 drug_exposure, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Vaccines given, and medication orders in force that are not orders not to give.
SELECT pmod(xxhash64(id), 1000000000000000000) AS drug_exposure_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id,
  CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS drug_concept_id, to_date(start) AS drug_exposure_start_date,
  start AS drug_exposure_start_datetime, to_date(start) AS drug_exposure_end_date, 32817 AS drug_type_concept_id,
  code AS drug_source_value
FROM {canonical}.immunization
WHERE status = 'completed'
UNION ALL
SELECT pmod(xxhash64(id), 1000000000000000000), pmod(xxhash64(patient_id), 1000000000000000000), CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT), to_date(start), start, to_date(start),
  32817, code
FROM {canonical}.medication_request
WHERE status IN ('active', 'completed', 'stopped') AND intent = 'order' AND NOT coalesce(do_not_perform, false)
