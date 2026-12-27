-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 drug_exposure, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Vaccines given, medication orders in force that are not orders not to give, and administrations, dispenses and
-- statements of medication taken. A drug named by reference takes its code from the medication table.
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
UNION ALL
SELECT pmod(xxhash64(x.id), 1000000000000000000), pmod(xxhash64(x.patient_id), 1000000000000000000), CAST(2000100000 + pmod(xxhash64(coalesce(x.code_system, m.code_system), coalesce(x.code, m.code)), 100000000) AS INT),
  to_date(x.start), x.start, to_date(coalesce(x.`end`, x.start)), 32817, coalesce(x.code, m.code)
FROM {canonical}.medication_administration x LEFT JOIN {canonical}.medication m ON m.id = x.medication_id
WHERE x.status IN ('completed', 'in-progress') AND x.start IS NOT NULL
UNION ALL
SELECT pmod(xxhash64(x.id), 1000000000000000000), pmod(xxhash64(x.patient_id), 1000000000000000000), CAST(2000100000 + pmod(xxhash64(coalesce(x.code_system, m.code_system), coalesce(x.code, m.code)), 100000000) AS INT),
  to_date(x.start), x.start, to_date(x.start), 32817, coalesce(x.code, m.code)
FROM {canonical}.medication_dispense x LEFT JOIN {canonical}.medication m ON m.id = x.medication_id
WHERE x.status = 'completed' AND x.start IS NOT NULL
UNION ALL
SELECT pmod(xxhash64(x.id), 1000000000000000000), pmod(xxhash64(x.patient_id), 1000000000000000000), CAST(2000100000 + pmod(xxhash64(coalesce(x.code_system, m.code_system), coalesce(x.code, m.code)), 100000000) AS INT),
  to_date(x.start), x.start, to_date(coalesce(x.`end`, x.start)), 32817, coalesce(x.code, m.code)
FROM {canonical}.medication_statement x LEFT JOIN {canonical}.medication m ON m.id = x.medication_id
WHERE x.status IN ('active', 'completed') AND x.start IS NOT NULL
