-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 measurement, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Results that stand, and each component of a vital sign, such as both readings of a blood pressure.
SELECT pmod(xxhash64(id), 1000000000000000000) AS measurement_id, pmod(xxhash64(patient_id), 1000000000000000000) AS person_id,
  CAST(2000100000 + pmod(xxhash64(code_system, code), 100000000) AS INT) AS measurement_concept_id, to_date(start) AS measurement_date,
  start AS measurement_datetime, 32817 AS measurement_type_concept_id, value_number AS value_as_number,
  CASE WHEN value_code IS NULL THEN NULL ELSE CAST(2000100000 + pmod(xxhash64(value_code_system, value_code), 100000000) AS INT) END AS value_as_concept_id,
  value_unit AS unit_source_value, code AS measurement_source_value
FROM {canonical}.observation
WHERE status IN ('final', 'amended', 'corrected', 'preliminary') AND start IS NOT NULL
  AND coalesce(category, '') <> 'vital-signs'
UNION ALL
SELECT pmod(xxhash64(concat(o.id, '/', c.position)), 1000000000000000000), pmod(xxhash64(o.patient_id), 1000000000000000000), CAST(2000100000 + pmod(xxhash64(c.code_system, c.code), 100000000) AS INT),
  to_date(o.start), o.start, 32817, c.value_number, CAST(NULL AS INT), c.value_unit, c.code
FROM {canonical}.observation o JOIN {canonical}.observation_component c ON c.observation_id = o.id
WHERE o.status IN ('final', 'amended', 'corrected', 'preliminary') AND o.start IS NOT NULL
