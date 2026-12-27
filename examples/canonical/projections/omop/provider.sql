-- DATA-CANONICAL-PROJECTION: OMOP CDM 5.4 provider, a view over the canonical model. OMOP numbers its rows, so keys
-- are hashes of FHIR ids, which stay in the *_source_value columns. Concept ids are local (2,000,000,000 and
-- up, the range OMOP leaves for local concepts); a real deployment joins the licensed standard vocabulary
-- here instead. 32817 is OMOP's type concept for an EHR record.
-- Each practitioner.
SELECT pmod(xxhash64(id), 1000000000000000000) AS provider_id, concat_ws(' ', given, family) AS provider_name,
  CASE gender WHEN 'male' THEN 8507 WHEN 'female' THEN 8532 ELSE 0 END AS gender_concept_id,
  year(birth_date) AS year_of_birth, id AS provider_source_value, gender AS gender_source_value
FROM {canonical}.practitioner
