-- Reference SQL for "Nested Tuple Lists" in StressPatterns (CQL: a tuple of a list of visit tuples, each holding the
-- list of marker ids that start inside the visit, and a list of two lists of codes).
-- Inputs: global_temp.patient, global_temp.encounter, global_temp.observation.
-- Output: one row per patient, subject_id and value (a JSON object with rows and codeGroups).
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
visits AS (
  SELECT DISTINCT
    substring_index(e.resource.subject.reference, '/', -1) AS subject_id,
    e.resource.id AS visit_id,
    CAST(e.resource.period.start AS TIMESTAMP) AS visit_start,
    CAST(e.resource.period.`end` AS TIMESTAMP) AS visit_end
  FROM global_temp.encounter e
  LATERAL VIEW explode(e.resource.type) AS t
  LATERAL VIEW explode(t.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code = 'SV-1'
),
-- Each visit with the markers that start inside it. A visit with none has an empty list.
visit_rows AS (
  SELECT v.subject_id, v.visit_id, sort_array(collect_list(m.marker_id)) AS markers
  FROM visits v
  LEFT JOIN markers m
    ON m.subject_id = v.subject_id
   AND m.start_at >= v.visit_start
   AND m.start_at <= v.visit_end
  GROUP BY v.subject_id, v.visit_id
),
by_subject AS (
  SELECT subject_id, sort_array(collect_list(named_struct('visit', visit_id, 'markers', markers))) AS rows
  FROM visit_rows
  GROUP BY subject_id
)
SELECT pa.resource.id AS subject_id,
       to_json(named_struct(
         'rows', coalesce(b.rows, CAST(array() AS ARRAY<STRUCT<visit: STRING, markers: ARRAY<STRING>>>)),
         'codeGroups', array(array('ST-1', 'ST-3'), array('ST-2')))) AS value
FROM global_temp.patient pa
LEFT JOIN by_subject b ON b.subject_id = pa.resource.id
