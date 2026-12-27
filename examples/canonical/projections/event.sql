-- DATA-CANONICAL-PROJECTION: every record of every type, one row each, on the columns all types share.
-- A name means the same in every table, so this is a plain union. Records that did not happen stay in;
-- filter on status.
SELECT 'Patient' AS resource_type, id, patient_id, `profile`, CAST(NULL AS STRING) AS `status`, CAST(NULL AS STRING) AS `code_system`, CAST(NULL AS STRING) AS `code`, CAST(NULL AS TIMESTAMP) AS `start`, CAST(NULL AS TIMESTAMP) AS `end`, CAST(NULL AS TIMESTAMP) AS `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, CAST(NULL AS STRING) AS `encounter_id`, data_source
FROM {canonical}.patient
UNION ALL
SELECT 'Encounter' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, CAST(NULL AS TIMESTAMP) AS `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, CAST(NULL AS STRING) AS `encounter_id`, data_source
FROM {canonical}.encounter
UNION ALL
SELECT 'Condition' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.condition
UNION ALL
SELECT 'Observation' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, `recorded`, `value_number`, `value_unit`, `encounter_id`, data_source
FROM {canonical}.observation
UNION ALL
SELECT 'Procedure' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, CAST(NULL AS TIMESTAMP) AS `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.procedure
UNION ALL
SELECT 'Immunization' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, CAST(NULL AS TIMESTAMP) AS `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.immunization
UNION ALL
SELECT 'MedicationRequest' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, CAST(NULL AS TIMESTAMP) AS `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.medication_request
UNION ALL
SELECT 'ServiceRequest' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, CAST(NULL AS TIMESTAMP) AS `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.service_request
UNION ALL
SELECT 'DeviceRequest' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, CAST(NULL AS TIMESTAMP) AS `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.device_request
UNION ALL
SELECT 'Coverage' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, CAST(NULL AS TIMESTAMP) AS `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, CAST(NULL AS STRING) AS `encounter_id`, data_source
FROM {canonical}.coverage
UNION ALL
SELECT 'AdverseEvent' AS resource_type, id, patient_id, `profile`, CAST(NULL AS STRING) AS `status`, `code_system`, `code`, `start`, CAST(NULL AS TIMESTAMP) AS `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.adverse_event
UNION ALL
SELECT 'AllergyIntolerance' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, CAST(NULL AS TIMESTAMP) AS `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.allergy_intolerance
UNION ALL
SELECT 'Claim' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, CAST(NULL AS STRING) AS `encounter_id`, data_source
FROM {canonical}.claim
UNION ALL
SELECT 'Communication' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, CAST(NULL AS TIMESTAMP) AS `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.communication
UNION ALL
SELECT 'Device' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, CAST(NULL AS TIMESTAMP) AS `start`, CAST(NULL AS TIMESTAMP) AS `end`, CAST(NULL AS TIMESTAMP) AS `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, CAST(NULL AS STRING) AS `encounter_id`, data_source
FROM {canonical}.device
UNION ALL
SELECT 'DiagnosticReport' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.diagnostic_report
UNION ALL
SELECT 'MedicationAdministration' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, CAST(NULL AS TIMESTAMP) AS `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.medication_administration
UNION ALL
SELECT 'MedicationDispense' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, CAST(NULL AS TIMESTAMP) AS `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.medication_dispense
UNION ALL
SELECT 'MedicationStatement' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.medication_statement
UNION ALL
SELECT 'Specimen' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, CAST(NULL AS TIMESTAMP) AS `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, CAST(NULL AS STRING) AS `encounter_id`, data_source
FROM {canonical}.specimen
UNION ALL
SELECT 'Task' AS resource_type, id, patient_id, `profile`, `status`, `code_system`, `code`, `start`, `end`, `recorded`, CAST(NULL AS DOUBLE) AS `value_number`, CAST(NULL AS STRING) AS `value_unit`, `encounter_id`, data_source
FROM {canonical}.task
