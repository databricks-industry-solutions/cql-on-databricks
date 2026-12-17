-- Reference SQL for "Fourteen Step Chain" in StressPatterns (CQL: per visit, a let chain of fourteen times. The first
-- step is the visit start. Each later step adds one hour to the coalesce of the two steps before it and the visit
-- start. The visit is listed when the fourteenth step is after the visit end and the ninth step is inside the visit).
-- Inputs: global_temp.patient, global_temp.encounter.
-- Output: one row per patient, subject_id and value (a JSON array of the ids of its stress visits that pass).
WITH visits AS (
  SELECT DISTINCT
    substring_index(e.resource.subject.reference, '/', -1) AS subject_id,
    e.resource.id AS visit_id,
    CAST(e.resource.period.start AS TIMESTAMP) AS start_at,
    CAST(e.resource.period.`end` AS TIMESTAMP) AS end_at
  FROM global_temp.encounter e
  LATERAL VIEW explode(e.resource.type) AS t
  LATERAL VIEW explode(t.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code = 'SV-1'
),
s1 AS (SELECT *, start_at AS l1 FROM visits),
s2 AS (SELECT *, l1 + INTERVAL '1' HOUR AS l2 FROM s1),
s3 AS (SELECT *, COALESCE(l2, l1, start_at) + INTERVAL '1' HOUR AS l3 FROM s2),
s4 AS (SELECT *, COALESCE(l3, l2, start_at) + INTERVAL '1' HOUR AS l4 FROM s3),
s5 AS (SELECT *, COALESCE(l4, l3, start_at) + INTERVAL '1' HOUR AS l5 FROM s4),
s6 AS (SELECT *, COALESCE(l5, l4, start_at) + INTERVAL '1' HOUR AS l6 FROM s5),
s7 AS (SELECT *, COALESCE(l6, l5, start_at) + INTERVAL '1' HOUR AS l7 FROM s6),
s8 AS (SELECT *, COALESCE(l7, l6, start_at) + INTERVAL '1' HOUR AS l8 FROM s7),
s9 AS (SELECT *, COALESCE(l8, l7, start_at) + INTERVAL '1' HOUR AS l9 FROM s8),
s10 AS (SELECT *, COALESCE(l9, l8, start_at) + INTERVAL '1' HOUR AS l10 FROM s9),
s11 AS (SELECT *, COALESCE(l10, l9, start_at) + INTERVAL '1' HOUR AS l11 FROM s10),
s12 AS (SELECT *, COALESCE(l11, l10, start_at) + INTERVAL '1' HOUR AS l12 FROM s11),
s13 AS (SELECT *, COALESCE(l12, l11, start_at) + INTERVAL '1' HOUR AS l13 FROM s12),
s14 AS (SELECT *, COALESCE(l13, l12, start_at) + INTERVAL '1' HOUR AS l14 FROM s13),
-- The visits where the fourteenth step is after the visit end and the ninth step is inside the visit, both ends
-- included. A null step fails the test.
passing_visits AS (
  SELECT subject_id, visit_id
  FROM s14
  WHERE l14 > end_at
    AND l9 >= start_at
    AND l9 <= end_at
),
by_subject AS (
  SELECT subject_id, sort_array(collect_list(visit_id)) AS visit_ids
  FROM passing_visits
  GROUP BY subject_id
)
SELECT pa.resource.id AS subject_id,
       to_json(coalesce(b.visit_ids, CAST(array() AS ARRAY<STRING>))) AS value
FROM global_temp.patient pa
LEFT JOIN by_subject b ON b.subject_id = pa.resource.id
