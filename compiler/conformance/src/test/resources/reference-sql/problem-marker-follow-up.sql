-- Reference SQL for "Problem Marker Follow Up" in StressPatterns (CQL: a correlated Last over the union of the
-- stress marker value sets, read through a let, a recorded-date span and `starts after`).
-- Inputs: global_temp.patient, global_temp.condition, global_temp.observation (see ReferenceSqlSpec).
-- Output: one row per patient, subject_id and value (a JSON array of the ids of its problems that have a later marker).
WITH markers AS (
  SELECT DISTINCT
    substring_index(o.resource.subject.reference, '/', -1) AS subject_id,
    o.resource.id AS marker_id,
    CASE WHEN o.resource.effectivePeriod IS NOT NULL
         THEN CAST(o.resource.effectivePeriod.start AS TIMESTAMP)
         ELSE CAST(o.resource.effectiveDateTime AS TIMESTAMP)
    END AS start_at
  FROM global_temp.observation o
  LATERAL VIEW explode(o.resource.code.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code IN ('ST-1', 'ST-2', 'ST-3')
),
problems AS (
  SELECT DISTINCT
    substring_index(p.resource.subject.reference, '/', -1) AS subject_id,
    p.resource.id AS problem_id,
    CAST(p.resource.recordedDate AS TIMESTAMP) AS recorded_at
  FROM global_temp.condition p
  LATERAL VIEW explode(p.resource.code.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code = 'SP-1'
),
-- Last(markers where start is after the problem's recorded span, sort by start): the latest such marker, if any.
problems_with_next AS (
  SELECT p.subject_id, p.problem_id
  FROM problems p
  JOIN LATERAL (
    SELECT m.marker_id
    FROM markers m
    WHERE m.subject_id = p.subject_id
      AND m.start_at > p.recorded_at
    ORDER BY m.start_at DESC
    LIMIT 1
  ) AS next_marker ON true
),
by_subject AS (
  SELECT subject_id, sort_array(collect_list(problem_id)) AS problem_ids
  FROM problems_with_next
  GROUP BY subject_id
)
SELECT pa.resource.id AS subject_id,
       to_json(coalesce(b.problem_ids, CAST(array() AS ARRAY<STRING>))) AS value
FROM global_temp.patient pa
LEFT JOIN by_subject b ON b.subject_id = pa.resource.id
