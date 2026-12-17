-- Reference SQL for "Marker Code Calls Match" in StressPatterns (CQL: a function called twelve times, each call with a
-- different constant code, OR-ed in one query over the markers. A marker matches when it has a stress coding whose
-- code is one of the twelve codes. The markers are those in the stress value sets, which hold ST-1, ST-2 and ST-3).
-- Inputs: global_temp.patient, global_temp.observation.
-- Output: one row per patient, subject_id and value ("true" or "false").
WITH markers AS (
  SELECT DISTINCT
    substring_index(o.resource.subject.reference, '/', -1) AS subject_id
  FROM global_temp.observation o
  LATERAL VIEW explode(o.resource.code.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code IN ('ST-1', 'ST-2', 'ST-3')
),
by_subject AS (
  SELECT subject_id, true AS hit
  FROM markers
  GROUP BY subject_id
)
SELECT pa.resource.id AS subject_id,
       CAST(coalesce(b.hit, false) AS STRING) AS value
FROM global_temp.patient pa
LEFT JOIN by_subject b ON b.subject_id = pa.resource.id
