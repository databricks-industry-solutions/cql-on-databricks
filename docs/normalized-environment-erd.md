# Normalized Environment: Tables by Resource Type

One entity-relationship diagram per FHIR type of the normalized environment's base tables ([normalized-environment.md](normalized-environment.md)). Each diagram shows the type's resource table and every table its lists reach, with keys only. A child row joins the row it belongs to on `resource_id`, and on `parent_key` equal to that row's `element_key` (or on `resource_id` equal to `id` when it belongs to the resource row). A shared table also filters on `resource_type` and `path`. Each link's label lists up to three of the list paths it holds. `model.json` in `scripts/deploy/shipped_sources/src/shipped_sources/normalized/` lists every column.

The model has 84 tables: 16 resource tables, 14 shared tables, and 54 tables of their own for lists of backbone elements.

## AdverseEvent

15 links, 8 tables, 44 list paths.

```mermaid
erDiagram
    base_adverse_event ||--o{ base_adverse_event_suspect_entity : "suspectEntity"
    base_adverse_event ||--o{ base_codeable_concept : "category"
    base_adverse_event ||--o{ base_coding : "meta.security, meta.tag, identifier.type.coding, … (11)"
    base_adverse_event ||--o{ base_extension : "extension, modifierExtension"
    base_adverse_event ||--o{ base_primitive : "meta.profile"
    base_adverse_event ||--o{ base_reference : "resultingCondition, contributor, subjectMedicalHistory, … (5)"
    base_adverse_event_suspect_entity ||--o{ base_adverse_event_suspect_entity_causality : "suspectEntity.causality"
    base_adverse_event_suspect_entity ||--o{ base_coding : "suspectEntity.instance.identifier.type.coding"
    base_adverse_event_suspect_entity ||--o{ base_extension : "suspectEntity.modifierExtension"
    base_adverse_event_suspect_entity_causality ||--o{ base_coding : "suspectEntity.causality.assessment.coding, suspectEntity.causality.author.identifier.type.coding, suspectEntity.causality.method.coding"
    base_adverse_event_suspect_entity_causality ||--o{ base_extension : "suspectEntity.causality.modifierExtension"
    base_codeable_concept ||--o{ base_coding : "category.coding"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_reference ||--o{ base_coding : "resultingCondition.identifier.type.coding, contributor.identifier.type.coding, subjectMedicalHistory.identifier.type.coding, … (5)"
    base_adverse_event {
        string id PK
        string patient_id FK
    }
    base_adverse_event_suspect_entity {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_adverse_event_suspect_entity_causality {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Claim

47 links, 16 tables, 119 list paths.

```mermaid
erDiagram
    base_claim ||--o{ base_claim_care_team : "careTeam"
    base_claim ||--o{ base_claim_diagnosis : "diagnosis"
    base_claim ||--o{ base_claim_insurance : "insurance"
    base_claim ||--o{ base_claim_item : "item"
    base_claim ||--o{ base_claim_procedure : "procedure"
    base_claim ||--o{ base_claim_related : "related"
    base_claim ||--o{ base_claim_supporting_info : "supportingInfo"
    base_claim ||--o{ base_coding : "meta.security, meta.tag, type.coding, … (18)"
    base_claim ||--o{ base_extension : "extension, modifierExtension, payee.modifierExtension, … (4)"
    base_claim ||--o{ base_identifier : "identifier"
    base_claim ||--o{ base_primitive : "meta.profile, accident.locationAddress.line"
    base_claim_care_team ||--o{ base_coding : "careTeam.provider.identifier.type.coding, careTeam.role.coding, careTeam.qualification.coding"
    base_claim_care_team ||--o{ base_extension : "careTeam.modifierExtension"
    base_claim_diagnosis ||--o{ base_codeable_concept : "diagnosis.type"
    base_claim_diagnosis ||--o{ base_coding : "diagnosis.diagnosisCodeableConcept.coding, diagnosis.diagnosisReference.identifier.type.coding, diagnosis.onAdmission.coding, … (4)"
    base_claim_diagnosis ||--o{ base_extension : "diagnosis.modifierExtension"
    base_claim_insurance ||--o{ base_coding : "insurance.identifier.type.coding, insurance.coverage.identifier.type.coding, insurance.claimResponse.identifier.type.coding"
    base_claim_insurance ||--o{ base_extension : "insurance.modifierExtension"
    base_claim_insurance ||--o{ base_primitive : "insurance.preAuthRef"
    base_claim_item ||--o{ base_claim_item_detail : "item.detail"
    base_claim_item ||--o{ base_codeable_concept : "item.modifier, item.programCode, item.subSite"
    base_claim_item ||--o{ base_coding : "item.revenue.coding, item.category.coding, item.productOrService.coding, … (6)"
    base_claim_item ||--o{ base_extension : "item.modifierExtension"
    base_claim_item ||--o{ base_primitive : "item.careTeamSequence, item.diagnosisSequence, item.procedureSequence, … (5)"
    base_claim_item ||--o{ base_reference : "item.udi, item.encounter"
    base_claim_item_detail ||--o{ base_claim_item_detail_sub_detail : "item.detail.subDetail"
    base_claim_item_detail ||--o{ base_codeable_concept : "item.detail.modifier, item.detail.programCode"
    base_claim_item_detail ||--o{ base_coding : "item.detail.revenue.coding, item.detail.category.coding, item.detail.productOrService.coding"
    base_claim_item_detail ||--o{ base_extension : "item.detail.modifierExtension"
    base_claim_item_detail ||--o{ base_reference : "item.detail.udi"
    base_claim_item_detail_sub_detail ||--o{ base_codeable_concept : "item.detail.subDetail.modifier, item.detail.subDetail.programCode"
    base_claim_item_detail_sub_detail ||--o{ base_coding : "item.detail.subDetail.revenue.coding, item.detail.subDetail.category.coding, item.detail.subDetail.productOrService.coding"
    base_claim_item_detail_sub_detail ||--o{ base_extension : "item.detail.subDetail.modifierExtension"
    base_claim_item_detail_sub_detail ||--o{ base_reference : "item.detail.subDetail.udi"
    base_claim_procedure ||--o{ base_codeable_concept : "procedure.type"
    base_claim_procedure ||--o{ base_coding : "procedure.procedureCodeableConcept.coding, procedure.procedureReference.identifier.type.coding"
    base_claim_procedure ||--o{ base_extension : "procedure.modifierExtension"
    base_claim_procedure ||--o{ base_reference : "procedure.udi"
    base_claim_related ||--o{ base_coding : "related.claim.identifier.type.coding, related.relationship.coding, related.reference.type.coding"
    base_claim_related ||--o{ base_extension : "related.modifierExtension"
    base_claim_supporting_info ||--o{ base_coding : "supportingInfo.category.coding, supportingInfo.code.coding, supportingInfo.valueReference.identifier.type.coding, … (4)"
    base_claim_supporting_info ||--o{ base_extension : "supportingInfo.modifierExtension"
    base_codeable_concept ||--o{ base_coding : "diagnosis.type.coding, procedure.type.coding, item.modifier.coding, … (9)"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_reference ||--o{ base_coding : "procedure.udi.identifier.type.coding, item.udi.identifier.type.coding, item.encounter.identifier.type.coding, … (5)"
    base_claim {
        string id PK
        string patient_id FK
    }
    base_claim_care_team {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_claim_diagnosis {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_claim_insurance {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_claim_item {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_claim_item_detail {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_claim_item_detail_sub_detail {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_claim_procedure {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_claim_related {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_claim_supporting_info {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Communication

16 links, 9 tables, 47 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "category.coding, medium.coding, reasonCode.coding"
    base_communication ||--o{ base_annotation : "note"
    base_communication ||--o{ base_codeable_concept : "category, medium, reasonCode"
    base_communication ||--o{ base_coding : "meta.security, meta.tag, statusReason.coding, … (7)"
    base_communication ||--o{ base_communication_payload : "payload"
    base_communication ||--o{ base_extension : "extension, modifierExtension"
    base_communication ||--o{ base_identifier : "identifier"
    base_communication ||--o{ base_primitive : "meta.profile, instantiatesCanonical, instantiatesUri"
    base_communication ||--o{ base_reference : "basedOn, partOf, inResponseTo, … (6)"
    base_communication_payload ||--o{ base_coding : "payload.contentReference.identifier.type.coding"
    base_communication_payload ||--o{ base_extension : "payload.modifierExtension"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_reference ||--o{ base_coding : "basedOn.identifier.type.coding, partOf.identifier.type.coding, inResponseTo.identifier.type.coding, … (6)"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_communication {
        string id PK
        string patient_id FK
    }
    base_communication_payload {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Condition

20 links, 10 tables, 43 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "category.coding, bodySite.coding, evidence.code.coding"
    base_condition ||--o{ base_annotation : "note"
    base_condition ||--o{ base_codeable_concept : "category, bodySite"
    base_condition ||--o{ base_coding : "meta.security, meta.tag, clinicalStatus.coding, … (10)"
    base_condition ||--o{ base_condition_evidence : "evidence"
    base_condition ||--o{ base_condition_stage : "stage"
    base_condition ||--o{ base_extension : "extension, modifierExtension"
    base_condition ||--o{ base_identifier : "identifier"
    base_condition ||--o{ base_primitive : "meta.profile"
    base_condition_evidence ||--o{ base_codeable_concept : "evidence.code"
    base_condition_evidence ||--o{ base_extension : "evidence.modifierExtension"
    base_condition_evidence ||--o{ base_reference : "evidence.detail"
    base_condition_stage ||--o{ base_coding : "stage.summary.coding, stage.type.coding"
    base_condition_stage ||--o{ base_extension : "stage.modifierExtension"
    base_condition_stage ||--o{ base_reference : "stage.assessment"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_reference ||--o{ base_coding : "stage.assessment.identifier.type.coding, evidence.detail.identifier.type.coding"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_condition {
        string id PK
        string patient_id FK
    }
    base_condition_evidence {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_condition_stage {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Coverage

18 links, 9 tables, 35 list paths.

```mermaid
erDiagram
    base_coverage ||--o{ base_coding : "meta.security, meta.tag, type.coding, … (7)"
    base_coverage ||--o{ base_coverage_class : "class"
    base_coverage ||--o{ base_coverage_cost_to_beneficiary : "costToBeneficiary"
    base_coverage ||--o{ base_extension : "extension, modifierExtension"
    base_coverage ||--o{ base_identifier : "identifier"
    base_coverage ||--o{ base_primitive : "meta.profile"
    base_coverage ||--o{ base_reference : "payor, contract"
    base_coverage_class ||--o{ base_coding : "class.type.coding"
    base_coverage_class ||--o{ base_extension : "class.modifierExtension"
    base_coverage_cost_to_beneficiary ||--o{ base_coding : "costToBeneficiary.type.coding"
    base_coverage_cost_to_beneficiary ||--o{ base_coverage_cost_to_beneficiary_exception : "costToBeneficiary.exception"
    base_coverage_cost_to_beneficiary ||--o{ base_extension : "costToBeneficiary.modifierExtension"
    base_coverage_cost_to_beneficiary_exception ||--o{ base_coding : "costToBeneficiary.exception.type.coding"
    base_coverage_cost_to_beneficiary_exception ||--o{ base_extension : "costToBeneficiary.exception.modifierExtension"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_reference ||--o{ base_coding : "payor.identifier.type.coding, contract.identifier.type.coding"
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coverage {
        string id PK
        string patient_id FK
    }
    base_coverage_class {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_coverage_cost_to_beneficiary {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_coverage_cost_to_beneficiary_exception {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## DeviceRequest

16 links, 9 tables, 54 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "reasonCode.coding"
    base_device_request ||--o{ base_annotation : "note"
    base_device_request ||--o{ base_codeable_concept : "reasonCode"
    base_device_request ||--o{ base_coding : "meta.security, meta.tag, groupIdentifier.type.coding, … (11)"
    base_device_request ||--o{ base_device_request_parameter : "parameter"
    base_device_request ||--o{ base_extension : "extension, modifierExtension, occurrenceTiming.modifierExtension, … (4)"
    base_device_request ||--o{ base_identifier : "identifier"
    base_device_request ||--o{ base_primitive : "meta.profile, instantiatesCanonical, instantiatesUri, … (7)"
    base_device_request ||--o{ base_reference : "basedOn, priorRequest, reasonReference, … (6)"
    base_device_request_parameter ||--o{ base_coding : "parameter.code.coding, parameter.valueCodeableConcept.coding"
    base_device_request_parameter ||--o{ base_extension : "parameter.modifierExtension"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_reference ||--o{ base_coding : "basedOn.identifier.type.coding, priorRequest.identifier.type.coding, reasonReference.identifier.type.coding, … (6)"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_device_request {
        string id PK
        string patient_id FK
    }
    base_device_request_parameter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Encounter

25 links, 12 tables, 66 list paths.

```mermaid
erDiagram
    base_codeable_concept ||--o{ base_coding : "type.coding, participant.type.coding, reasonCode.coding, … (6)"
    base_encounter ||--o{ base_codeable_concept : "type, reasonCode, hospitalization.dietPreference, … (5)"
    base_encounter ||--o{ base_coding : "meta.security, meta.tag, serviceType.coding, … (13)"
    base_encounter ||--o{ base_encounter_class_history : "classHistory"
    base_encounter ||--o{ base_encounter_diagnosis : "diagnosis"
    base_encounter ||--o{ base_encounter_location : "location"
    base_encounter ||--o{ base_encounter_participant : "participant"
    base_encounter ||--o{ base_encounter_status_history : "statusHistory"
    base_encounter ||--o{ base_extension : "extension, modifierExtension, hospitalization.modifierExtension"
    base_encounter ||--o{ base_identifier : "identifier"
    base_encounter ||--o{ base_primitive : "meta.profile"
    base_encounter ||--o{ base_reference : "episodeOfCare, basedOn, appointment, … (5)"
    base_encounter_class_history ||--o{ base_extension : "classHistory.modifierExtension"
    base_encounter_diagnosis ||--o{ base_coding : "diagnosis.condition.identifier.type.coding, diagnosis.use.coding"
    base_encounter_diagnosis ||--o{ base_extension : "diagnosis.modifierExtension"
    base_encounter_location ||--o{ base_coding : "location.location.identifier.type.coding, location.physicalType.coding"
    base_encounter_location ||--o{ base_extension : "location.modifierExtension"
    base_encounter_participant ||--o{ base_codeable_concept : "participant.type"
    base_encounter_participant ||--o{ base_coding : "participant.individual.identifier.type.coding"
    base_encounter_participant ||--o{ base_extension : "participant.modifierExtension"
    base_encounter_status_history ||--o{ base_extension : "statusHistory.modifierExtension"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_reference ||--o{ base_coding : "episodeOfCare.identifier.type.coding, basedOn.identifier.type.coding, appointment.identifier.type.coding, … (5)"
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_encounter {
        string id PK
        string patient_id FK
    }
    base_encounter_class_history {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_encounter_diagnosis {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_encounter_location {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_encounter_participant {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_encounter_status_history {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Immunization

25 links, 12 tables, 51 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "reasonCode.coding, subpotentReason.coding, programEligibility.coding, … (4)"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_immunization ||--o{ base_annotation : "note"
    base_immunization ||--o{ base_codeable_concept : "reasonCode, subpotentReason, programEligibility"
    base_immunization ||--o{ base_coding : "meta.security, meta.tag, statusReason.coding, … (12)"
    base_immunization ||--o{ base_extension : "extension, modifierExtension"
    base_immunization ||--o{ base_identifier : "identifier"
    base_immunization ||--o{ base_immunization_education : "education"
    base_immunization ||--o{ base_immunization_performer : "performer"
    base_immunization ||--o{ base_immunization_protocol_applied : "protocolApplied"
    base_immunization ||--o{ base_immunization_reaction : "reaction"
    base_immunization ||--o{ base_primitive : "meta.profile"
    base_immunization ||--o{ base_reference : "reasonReference"
    base_immunization_education ||--o{ base_extension : "education.modifierExtension"
    base_immunization_performer ||--o{ base_coding : "performer.function.coding, performer.actor.identifier.type.coding"
    base_immunization_performer ||--o{ base_extension : "performer.modifierExtension"
    base_immunization_protocol_applied ||--o{ base_codeable_concept : "protocolApplied.targetDisease"
    base_immunization_protocol_applied ||--o{ base_coding : "protocolApplied.authority.identifier.type.coding"
    base_immunization_protocol_applied ||--o{ base_extension : "protocolApplied.modifierExtension"
    base_immunization_reaction ||--o{ base_coding : "reaction.detail.identifier.type.coding"
    base_immunization_reaction ||--o{ base_extension : "reaction.modifierExtension"
    base_reference ||--o{ base_coding : "reasonReference.identifier.type.coding"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_immunization {
        string id PK
        string patient_id FK
    }
    base_immunization_education {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_immunization_performer {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_immunization_protocol_applied {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_immunization_reaction {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Medication

10 links, 6 tables, 25 list paths.

```mermaid
erDiagram
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_medication ||--o{ base_coding : "meta.security, meta.tag, code.coding, … (5)"
    base_medication ||--o{ base_extension : "extension, modifierExtension, batch.modifierExtension"
    base_medication ||--o{ base_identifier : "identifier"
    base_medication ||--o{ base_medication_ingredient : "ingredient"
    base_medication ||--o{ base_primitive : "meta.profile"
    base_medication_ingredient ||--o{ base_coding : "ingredient.itemCodeableConcept.coding, ingredient.itemReference.identifier.type.coding"
    base_medication_ingredient ||--o{ base_extension : "ingredient.modifierExtension"
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_medication {
        string id PK
    }
    base_medication_ingredient {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## MedicationAdministration

16 links, 9 tables, 48 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "statusReason.coding, reasonCode.coding"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_medication_administration ||--o{ base_annotation : "note"
    base_medication_administration ||--o{ base_codeable_concept : "statusReason, reasonCode"
    base_medication_administration ||--o{ base_coding : "meta.security, meta.tag, category.coding, … (11)"
    base_medication_administration ||--o{ base_extension : "extension, modifierExtension, dosage.modifierExtension"
    base_medication_administration ||--o{ base_identifier : "identifier"
    base_medication_administration ||--o{ base_medication_administration_performer : "performer"
    base_medication_administration ||--o{ base_primitive : "meta.profile, instantiates"
    base_medication_administration ||--o{ base_reference : "partOf, supportingInformation, reasonReference, … (5)"
    base_medication_administration_performer ||--o{ base_coding : "performer.function.coding, performer.actor.identifier.type.coding"
    base_medication_administration_performer ||--o{ base_extension : "performer.modifierExtension"
    base_reference ||--o{ base_coding : "partOf.identifier.type.coding, supportingInformation.identifier.type.coding, reasonReference.identifier.type.coding, … (5)"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_medication_administration {
        string id PK
        string patient_id FK
    }
    base_medication_administration_performer {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## MedicationRequest

21 links, 10 tables, 74 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "category.coding, reasonCode.coding, dosageInstruction.additionalInstruction.coding"
    base_dosage ||--o{ base_codeable_concept : "dosageInstruction.additionalInstruction"
    base_dosage ||--o{ base_coding : "dosageInstruction.timing.code.coding, dosageInstruction.asNeededCodeableConcept.coding, dosageInstruction.site.coding, … (5)"
    base_dosage ||--o{ base_extension : "dosageInstruction.modifierExtension, dosageInstruction.timing.modifierExtension, dosageInstruction.timing.repeat.modifierExtension"
    base_dosage ||--o{ base_medication_request_dosage_instruction_dose_and_rate : "dosageInstruction.doseAndRate"
    base_dosage ||--o{ base_primitive : "dosageInstruction.timing.event, dosageInstruction.timing.repeat.dayOfWeek, dosageInstruction.timing.repeat.timeOfDay, … (4)"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_medication_request ||--o{ base_annotation : "note"
    base_medication_request ||--o{ base_codeable_concept : "category, reasonCode"
    base_medication_request ||--o{ base_coding : "meta.security, meta.tag, statusReason.coding, … (18)"
    base_medication_request ||--o{ base_dosage : "dosageInstruction"
    base_medication_request ||--o{ base_extension : "extension, modifierExtension, dispenseRequest.modifierExtension, … (5)"
    base_medication_request ||--o{ base_identifier : "identifier"
    base_medication_request ||--o{ base_primitive : "meta.profile, instantiatesCanonical, instantiatesUri"
    base_medication_request ||--o{ base_reference : "supportingInformation, reasonReference, basedOn, … (6)"
    base_medication_request_dosage_instruction_dose_and_rate ||--o{ base_coding : "dosageInstruction.doseAndRate.type.coding"
    base_medication_request_dosage_instruction_dose_and_rate ||--o{ base_extension : "dosageInstruction.doseAndRate.modifierExtension"
    base_reference ||--o{ base_coding : "supportingInformation.identifier.type.coding, reasonReference.identifier.type.coding, basedOn.identifier.type.coding, … (6)"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_dosage {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_medication_request {
        string id PK
        string patient_id FK
    }
    base_medication_request_dosage_instruction_dose_and_rate {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Observation

25 links, 11 tables, 68 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "category.coding, interpretation.coding, referenceRange.appliesTo.coding, … (5)"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_observation ||--o{ base_annotation : "note"
    base_observation ||--o{ base_codeable_concept : "category, interpretation"
    base_observation ||--o{ base_coding : "meta.security, meta.tag, code.coding, … (12)"
    base_observation ||--o{ base_extension : "extension, modifierExtension, effectiveTiming.modifierExtension, … (4)"
    base_observation ||--o{ base_identifier : "identifier"
    base_observation ||--o{ base_observation_component : "component"
    base_observation ||--o{ base_observation_reference_range : "referenceRange"
    base_observation ||--o{ base_primitive : "meta.profile, effectiveTiming.event, effectiveTiming.repeat.dayOfWeek, … (5)"
    base_observation ||--o{ base_reference : "basedOn, partOf, focus, … (6)"
    base_observation_component ||--o{ base_codeable_concept : "component.interpretation"
    base_observation_component ||--o{ base_coding : "component.code.coding, component.valueCodeableConcept.coding, component.dataAbsentReason.coding"
    base_observation_component ||--o{ base_extension : "component.modifierExtension"
    base_observation_component ||--o{ base_observation_component_reference_range : "component.referenceRange"
    base_observation_component_reference_range ||--o{ base_codeable_concept : "component.referenceRange.appliesTo"
    base_observation_component_reference_range ||--o{ base_coding : "component.referenceRange.type.coding"
    base_observation_component_reference_range ||--o{ base_extension : "component.referenceRange.modifierExtension"
    base_observation_reference_range ||--o{ base_codeable_concept : "referenceRange.appliesTo"
    base_observation_reference_range ||--o{ base_coding : "referenceRange.type.coding"
    base_observation_reference_range ||--o{ base_extension : "referenceRange.modifierExtension"
    base_reference ||--o{ base_coding : "basedOn.identifier.type.coding, partOf.identifier.type.coding, focus.identifier.type.coding, … (6)"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_observation {
        string id PK
        string patient_id FK
    }
    base_observation_component {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_observation_component_reference_range {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_observation_reference_range {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Patient

28 links, 14 tables, 45 list paths.

```mermaid
erDiagram
    base_address ||--o{ base_primitive : "address.line"
    base_codeable_concept ||--o{ base_coding : "contact.relationship.coding"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_human_name ||--o{ base_primitive : "name.given, name.prefix, name.suffix"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_patient ||--o{ base_address : "address"
    base_patient ||--o{ base_attachment : "photo"
    base_patient ||--o{ base_coding : "meta.security, meta.tag, maritalStatus.coding, … (4)"
    base_patient ||--o{ base_contact_point : "telecom"
    base_patient ||--o{ base_extension : "extension, modifierExtension"
    base_patient ||--o{ base_human_name : "name"
    base_patient ||--o{ base_identifier : "identifier"
    base_patient ||--o{ base_patient_communication : "communication"
    base_patient ||--o{ base_patient_contact : "contact"
    base_patient ||--o{ base_patient_link : "link"
    base_patient ||--o{ base_primitive : "meta.profile"
    base_patient ||--o{ base_reference : "generalPractitioner"
    base_patient_communication ||--o{ base_coding : "communication.language.coding"
    base_patient_communication ||--o{ base_extension : "communication.modifierExtension"
    base_patient_contact ||--o{ base_codeable_concept : "contact.relationship"
    base_patient_contact ||--o{ base_coding : "contact.organization.identifier.type.coding"
    base_patient_contact ||--o{ base_contact_point : "contact.telecom"
    base_patient_contact ||--o{ base_extension : "contact.modifierExtension"
    base_patient_contact ||--o{ base_primitive : "contact.name.given, contact.name.prefix, contact.name.suffix, … (4)"
    base_patient_link ||--o{ base_coding : "link.other.identifier.type.coding"
    base_patient_link ||--o{ base_extension : "link.modifierExtension"
    base_reference ||--o{ base_coding : "generalPractitioner.identifier.type.coding"
    base_address {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_attachment {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_contact_point {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_human_name {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_patient {
        string id PK
        string patient_id FK
    }
    base_patient_communication {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_patient_contact {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_patient_link {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## Procedure

19 links, 10 tables, 61 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "reasonCode.coding, bodySite.coding, complication.coding, … (5)"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_procedure ||--o{ base_annotation : "note"
    base_procedure ||--o{ base_codeable_concept : "reasonCode, bodySite, complication, … (5)"
    base_procedure ||--o{ base_coding : "meta.security, meta.tag, statusReason.coding, … (11)"
    base_procedure ||--o{ base_extension : "extension, modifierExtension"
    base_procedure ||--o{ base_identifier : "identifier"
    base_procedure ||--o{ base_primitive : "meta.profile, instantiatesCanonical, instantiatesUri"
    base_procedure ||--o{ base_procedure_focal_device : "focalDevice"
    base_procedure ||--o{ base_procedure_performer : "performer"
    base_procedure ||--o{ base_reference : "basedOn, partOf, reasonReference, … (6)"
    base_procedure_focal_device ||--o{ base_coding : "focalDevice.action.coding, focalDevice.manipulated.identifier.type.coding"
    base_procedure_focal_device ||--o{ base_extension : "focalDevice.modifierExtension"
    base_procedure_performer ||--o{ base_coding : "performer.function.coding, performer.actor.identifier.type.coding, performer.onBehalfOf.identifier.type.coding"
    base_procedure_performer ||--o{ base_extension : "performer.modifierExtension"
    base_reference ||--o{ base_coding : "basedOn.identifier.type.coding, partOf.identifier.type.coding, reasonReference.identifier.type.coding, … (6)"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_procedure {
        string id PK
        string patient_id FK
    }
    base_procedure_focal_device {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_procedure_performer {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
```

## ServiceRequest

13 links, 8 tables, 63 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "category.coding, orderDetail.coding, locationCode.coding, … (5)"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_reference ||--o{ base_coding : "basedOn.identifier.type.coding, replaces.identifier.type.coding, performer.identifier.type.coding, … (9)"
    base_service_request ||--o{ base_annotation : "note"
    base_service_request ||--o{ base_codeable_concept : "category, orderDetail, locationCode, … (5)"
    base_service_request ||--o{ base_coding : "meta.security, meta.tag, requisition.type.coding, … (10)"
    base_service_request ||--o{ base_extension : "extension, modifierExtension, occurrenceTiming.modifierExtension, … (4)"
    base_service_request ||--o{ base_identifier : "identifier"
    base_service_request ||--o{ base_primitive : "meta.profile, instantiatesCanonical, instantiatesUri, … (7)"
    base_service_request ||--o{ base_reference : "basedOn, replaces, performer, … (9)"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_service_request {
        string id PK
        string patient_id FK
    }
```

## Task

54 links, 27 tables, 186 list paths.

```mermaid
erDiagram
    base_annotation ||--o{ base_coding : "note.authorReference.identifier.type.coding"
    base_codeable_concept ||--o{ base_coding : "performerType.coding, input.valueDosage.additionalInstruction.coding, output.valueDosage.additionalInstruction.coding"
    base_contact_detail ||--o{ base_contact_point : "input.valueContributor.contact.telecom, output.valueContributor.contact.telecom"
    base_data_requirement ||--o{ base_coding : "input.valueTriggerDefinition.data.subjectCodeableConcept.coding, input.valueTriggerDefinition.data.subjectReference.identifier.type.coding, output.valueTriggerDefinition.data.subjectCodeableConcept.coding, … (4)"
    base_data_requirement ||--o{ base_primitive : "input.valueTriggerDefinition.data.profile, input.valueTriggerDefinition.data.mustSupport, output.valueTriggerDefinition.data.profile, … (4)"
    base_data_requirement ||--o{ base_task_input_value_trigger_definition_data_code_filter : "input.valueTriggerDefinition.data.codeFilter"
    base_data_requirement ||--o{ base_task_input_value_trigger_definition_data_date_filter : "input.valueTriggerDefinition.data.dateFilter"
    base_data_requirement ||--o{ base_task_input_value_trigger_definition_data_sort : "input.valueTriggerDefinition.data.sort"
    base_data_requirement ||--o{ base_task_output_value_trigger_definition_data_code_filter : "output.valueTriggerDefinition.data.codeFilter"
    base_data_requirement ||--o{ base_task_output_value_trigger_definition_data_date_filter : "output.valueTriggerDefinition.data.dateFilter"
    base_data_requirement ||--o{ base_task_output_value_trigger_definition_data_sort : "output.valueTriggerDefinition.data.sort"
    base_extension ||--o{ base_coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    base_extension ||--o{ base_extension : "extension.extension"
    base_identifier ||--o{ base_coding : "identifier.type.coding"
    base_reference ||--o{ base_coding : "basedOn.identifier.type.coding, partOf.identifier.type.coding, insurance.identifier.type.coding, … (5)"
    base_task ||--o{ base_annotation : "note"
    base_task ||--o{ base_codeable_concept : "performerType"
    base_task ||--o{ base_coding : "meta.security, meta.tag, groupIdentifier.type.coding, … (14)"
    base_task ||--o{ base_extension : "extension, modifierExtension, restriction.modifierExtension"
    base_task ||--o{ base_identifier : "identifier"
    base_task ||--o{ base_primitive : "meta.profile"
    base_task ||--o{ base_reference : "basedOn, partOf, insurance, … (5)"
    base_task ||--o{ base_task_input : "input"
    base_task ||--o{ base_task_output : "output"
    base_task_input ||--o{ base_codeable_concept : "input.valueDosage.additionalInstruction"
    base_task_input ||--o{ base_coding : "input.type.coding, input.valueAnnotation.authorReference.identifier.type.coding, input.valueCodeableConcept.coding, … (22)"
    base_task_input ||--o{ base_contact_detail : "input.valueContributor.contact"
    base_task_input ||--o{ base_contact_point : "input.valueContactDetail.telecom"
    base_task_input ||--o{ base_data_requirement : "input.valueTriggerDefinition.data"
    base_task_input ||--o{ base_extension : "input.modifierExtension, input.valueTiming.modifierExtension, input.valueTiming.repeat.modifierExtension, … (8)"
    base_task_input ||--o{ base_primitive : "input.valueAddress.line, input.valueHumanName.given, input.valueHumanName.prefix, … (19)"
    base_task_input ||--o{ base_task_input_value_data_requirement_code_filter : "input.valueDataRequirement.codeFilter"
    base_task_input ||--o{ base_task_input_value_data_requirement_date_filter : "input.valueDataRequirement.dateFilter"
    base_task_input ||--o{ base_task_input_value_data_requirement_sort : "input.valueDataRequirement.sort"
    base_task_input ||--o{ base_task_input_value_dosage_dose_and_rate : "input.valueDosage.doseAndRate"
    base_task_input_value_data_requirement_code_filter ||--o{ base_coding : "input.valueDataRequirement.codeFilter.code"
    base_task_input_value_dosage_dose_and_rate ||--o{ base_coding : "input.valueDosage.doseAndRate.type.coding"
    base_task_input_value_dosage_dose_and_rate ||--o{ base_extension : "input.valueDosage.doseAndRate.modifierExtension"
    base_task_input_value_trigger_definition_data_code_filter ||--o{ base_coding : "input.valueTriggerDefinition.data.codeFilter.code"
    base_task_output ||--o{ base_codeable_concept : "output.valueDosage.additionalInstruction"
    base_task_output ||--o{ base_coding : "output.type.coding, output.valueAnnotation.authorReference.identifier.type.coding, output.valueCodeableConcept.coding, … (22)"
    base_task_output ||--o{ base_contact_detail : "output.valueContributor.contact"
    base_task_output ||--o{ base_contact_point : "output.valueContactDetail.telecom"
    base_task_output ||--o{ base_data_requirement : "output.valueTriggerDefinition.data"
    base_task_output ||--o{ base_extension : "output.modifierExtension, output.valueTiming.modifierExtension, output.valueTiming.repeat.modifierExtension, … (8)"
    base_task_output ||--o{ base_primitive : "output.valueAddress.line, output.valueHumanName.given, output.valueHumanName.prefix, … (19)"
    base_task_output ||--o{ base_task_output_value_data_requirement_code_filter : "output.valueDataRequirement.codeFilter"
    base_task_output ||--o{ base_task_output_value_data_requirement_date_filter : "output.valueDataRequirement.dateFilter"
    base_task_output ||--o{ base_task_output_value_data_requirement_sort : "output.valueDataRequirement.sort"
    base_task_output ||--o{ base_task_output_value_dosage_dose_and_rate : "output.valueDosage.doseAndRate"
    base_task_output_value_data_requirement_code_filter ||--o{ base_coding : "output.valueDataRequirement.codeFilter.code"
    base_task_output_value_dosage_dose_and_rate ||--o{ base_coding : "output.valueDosage.doseAndRate.type.coding"
    base_task_output_value_dosage_dose_and_rate ||--o{ base_extension : "output.valueDosage.doseAndRate.modifierExtension"
    base_task_output_value_trigger_definition_data_code_filter ||--o{ base_coding : "output.valueTriggerDefinition.data.codeFilter.code"
    base_annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_contact_detail {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_contact_point {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_data_requirement {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    base_task {
        string id PK
        string patient_id FK
    }
    base_task_input {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_input_value_data_requirement_code_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_input_value_data_requirement_date_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_input_value_data_requirement_sort {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_input_value_dosage_dose_and_rate {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_input_value_trigger_definition_data_code_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_input_value_trigger_definition_data_date_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_input_value_trigger_definition_data_sort {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_output {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_output_value_data_requirement_code_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_output_value_data_requirement_date_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_output_value_data_requirement_sort {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_output_value_dosage_dose_and_rate {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_output_value_trigger_definition_data_code_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_output_value_trigger_definition_data_date_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    base_task_output_value_trigger_definition_data_sort {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
```
