-- Reference SQL for "Fourteen Step Chain" in StressPatterns. The CQL is a let chain of fourteen integer bindings,
-- each read from the one before, with a division by the marker count less two. It lists the visits where the last
-- binding is at least 10. The chain is per patient, so it is computed once and each visit is kept or dropped with it.
-- Inputs: global_temp.patient, global_temp.encounter, global_temp.condition, global_temp.observation.
-- Output: one row per patient, subject_id and value (a JSON array of the ids of its stress visits that pass).
WITH markers AS (
  SELECT DISTINCT
    substring_index(o.resource.subject.reference, '/', -1) AS subject_id,
    o.resource.id AS marker_id,
    c.code AS code
  FROM global_temp.observation o
  LATERAL VIEW explode(o.resource.code.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code IN ('ST-1', 'ST-2', 'ST-3')
),
problems AS (
  SELECT DISTINCT
    substring_index(p.resource.subject.reference, '/', -1) AS subject_id,
    p.resource.id AS problem_id
  FROM global_temp.condition p
  LATERAL VIEW explode(p.resource.code.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code = 'SP-1'
),
visits AS (
  SELECT DISTINCT
    substring_index(e.resource.subject.reference, '/', -1) AS subject_id,
    e.resource.id AS visit_id
  FROM global_temp.encounter e
  LATERAL VIEW explode(e.resource.type) AS t
  LATERAL VIEW explode(t.coding) AS c
  WHERE c.system = 'http://example.org/fhir/CodeSystem/stress'
    AND c.code = 'SV-1'
),
-- Count("Marker Events"), Count(ST-3 markers) and Count(problems) per patient, a patient with none counts 0.
counts AS (
  SELECT pa.resource.id AS subject_id,
         coalesce(mc.n1, 0) AS n1,
         coalesce(mc.n_alt, 0) AS n_alt,
         coalesce(pc.n_problem, 0) AS n_problem
  FROM global_temp.patient pa
  LEFT JOIN (
    SELECT subject_id, count(DISTINCT marker_id) AS n1,
           count(DISTINCT CASE WHEN code = 'ST-3' THEN marker_id END) AS n_alt
    FROM markers GROUP BY subject_id
  ) mc ON mc.subject_id = pa.resource.id
  LEFT JOIN (
    SELECT subject_id, count(DISTINCT problem_id) AS n_problem
    FROM problems GROUP BY subject_id
  ) pc ON pc.subject_id = pa.resource.id
),
-- The let bindings n2 to n14, one step per CTE. `/` is a real division, the CASE keeps a zero divisor null.
s2  AS (SELECT *, n1 + 1 AS n2 FROM counts),
s3  AS (SELECT *, n2 * 2 AS n3 FROM s2),
s4  AS (SELECT *, n3 - n_problem AS n4 FROM s3),
s5  AS (SELECT *, n4 + n1 AS n5 FROM s4),
s6  AS (SELECT *, n5 * 3 AS n6 FROM s5),
s7  AS (SELECT *, CASE WHEN n1 = 2 THEN NULL ELSE CAST(n6 / (n1 - 2) AS BIGINT) END AS n7 FROM s6),
s8  AS (SELECT *, n7 + 5 AS n8 FROM s7),
s9  AS (SELECT *, n8 - n1 AS n9 FROM s8),
s10 AS (SELECT *, n9 * 2 AS n10 FROM s9),
s11 AS (SELECT *, CAST(n10 / 4 AS BIGINT) AS n11 FROM s10),
s12 AS (SELECT *, n11 + n_alt AS n12 FROM s11),
s13 AS (SELECT *, n12 - 1 AS n13 FROM s12),
s14 AS (SELECT *, n13 * 2 AS n14 FROM s13),
-- Where n14 >= 10, the visits of the patient are listed. A null chain fails the test.
passing_visits AS (
  SELECT s.subject_id, v.visit_id
  FROM s14 s
  JOIN visits v ON v.subject_id = s.subject_id
  WHERE s.n14 >= 10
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
