-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 concept, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- One row per code: a code several types share is one concept, its domain the first of those types by name.
SELECT CAST(2000100000 + pmod(xxhash64(system, code), 100000000) AS INT) AS concept_id,
  coalesce(min(display), code) AS concept_name, min(resource_type) AS domain_id, system AS vocabulary_id,
  'Local' AS concept_class_id, CAST(NULL AS STRING) AS standard_concept, code AS concept_code,
  DATE'1970-01-01' AS valid_start_date, DATE'2099-12-31' AS valid_end_date, CAST(NULL AS STRING) AS invalid_reason
FROM (
  SELECT resource_type, system, code, display FROM {canonical}.coding
  UNION ALL
  SELECT 'Medication', code_system, code, code_display FROM {canonical}.medication
) AS c
WHERE code IS NOT NULL
GROUP BY system, code
