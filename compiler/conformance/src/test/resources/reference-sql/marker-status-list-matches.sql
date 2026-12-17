-- Reference SQL for "Marker Status List Matches" in StressPatterns (CQL: a list function, Has Status In, called
-- with a list of twelve status codes, the define holds when some marker's status is in the list).
-- Inputs: global_temp.patient, global_temp.observation.
-- Output: one row per patient, subject_id and value ("true" or "false").
WITH markers AS (
  SELECT DISTINCT
    substring_index(o.resource.subject.reference, '/', -1) AS subject_id,
    o.resource.id AS marker_id,
    o.resource.status AS status
  FROM global_temp.observation o
  LATERAL VIEW explode(o.resource.code.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code IN ('ST-1', 'ST-2', 'ST-3')
),
by_subject AS (
  SELECT subject_id,
         bool_or(status IN ('final', 'amended', 'corrected', 'registered', 'cancelled', 'entered-in-error',
                            'unknown', 'appended', 'retracted', 'partial', 'on-hold', 'superseded')) AS matches
  FROM markers
  GROUP BY subject_id
)
SELECT pa.resource.id AS subject_id,
       CAST(coalesce(b.matches, false) AS STRING) AS value
FROM global_temp.patient pa
LEFT JOIN by_subject b ON b.subject_id = pa.resource.id
