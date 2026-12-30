# Normalized Environment: Tables by Resource Type

One entity-relationship diagram per FHIR type of the normalized environment's tables in `normalized_data_model` ([normalized-environment.md](normalized-environment.md)). Each diagram shows the type's resource table and every table its lists reach, with keys only. A child row joins the row it belongs to on `resource_id`, and on `parent_key` equal to that row's `element_key` (or on `resource_id` equal to `id` when it belongs to the resource row). A shared table also filters on `resource_type` and `path`. Each link's label lists up to three of the list paths it holds. `model.json` in `scripts/deploy/shipped_sources/src/shipped_sources/normalized/` lists every column.

The model has 84 tables: 16 resource tables, 14 shared tables, and 54 tables of their own for lists of backbone elements.

## AdverseEvent

15 links, 8 tables, 44 list paths.

```mermaid
erDiagram
    adverse_event ||--o{ adverse_event_suspect_entity : "suspectEntity"
    adverse_event ||--o{ codeable_concept : "category"
    adverse_event ||--o{ coding : "meta.security, meta.tag, identifier.type.coding, … (11)"
    adverse_event ||--o{ extension : "extension, modifierExtension"
    adverse_event ||--o{ primitive : "meta.profile"
    adverse_event ||--o{ reference : "resultingCondition, contributor, subjectMedicalHistory, … (5)"
    adverse_event_suspect_entity ||--o{ adverse_event_suspect_entity_causality : "suspectEntity.causality"
    adverse_event_suspect_entity ||--o{ coding : "suspectEntity.instance.identifier.type.coding"
    adverse_event_suspect_entity ||--o{ extension : "suspectEntity.modifierExtension"
    adverse_event_suspect_entity_causality ||--o{ coding : "suspectEntity.causality.assessment.coding, suspectEntity.causality.author.identifier.type.coding, suspectEntity.causality.method.coding"
    adverse_event_suspect_entity_causality ||--o{ extension : "suspectEntity.causality.modifierExtension"
    codeable_concept ||--o{ coding : "category.coding"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    reference ||--o{ coding : "resultingCondition.identifier.type.coding, contributor.identifier.type.coding, subjectMedicalHistory.identifier.type.coding, … (5)"
    adverse_event {
        string id PK
        string patient_id FK
    }
    adverse_event_suspect_entity {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    adverse_event_suspect_entity_causality {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    claim ||--o{ claim_care_team : "careTeam"
    claim ||--o{ claim_diagnosis : "diagnosis"
    claim ||--o{ claim_insurance : "insurance"
    claim ||--o{ claim_item : "item"
    claim ||--o{ claim_procedure : "procedure"
    claim ||--o{ claim_related : "related"
    claim ||--o{ claim_supporting_info : "supportingInfo"
    claim ||--o{ coding : "meta.security, meta.tag, type.coding, … (18)"
    claim ||--o{ extension : "extension, modifierExtension, payee.modifierExtension, … (4)"
    claim ||--o{ identifier : "identifier"
    claim ||--o{ primitive : "meta.profile, accident.locationAddress.line"
    claim_care_team ||--o{ coding : "careTeam.provider.identifier.type.coding, careTeam.role.coding, careTeam.qualification.coding"
    claim_care_team ||--o{ extension : "careTeam.modifierExtension"
    claim_diagnosis ||--o{ codeable_concept : "diagnosis.type"
    claim_diagnosis ||--o{ coding : "diagnosis.diagnosisCodeableConcept.coding, diagnosis.diagnosisReference.identifier.type.coding, diagnosis.onAdmission.coding, … (4)"
    claim_diagnosis ||--o{ extension : "diagnosis.modifierExtension"
    claim_insurance ||--o{ coding : "insurance.identifier.type.coding, insurance.coverage.identifier.type.coding, insurance.claimResponse.identifier.type.coding"
    claim_insurance ||--o{ extension : "insurance.modifierExtension"
    claim_insurance ||--o{ primitive : "insurance.preAuthRef"
    claim_item ||--o{ claim_item_detail : "item.detail"
    claim_item ||--o{ codeable_concept : "item.modifier, item.programCode, item.subSite"
    claim_item ||--o{ coding : "item.revenue.coding, item.category.coding, item.productOrService.coding, … (6)"
    claim_item ||--o{ extension : "item.modifierExtension"
    claim_item ||--o{ primitive : "item.careTeamSequence, item.diagnosisSequence, item.procedureSequence, … (5)"
    claim_item ||--o{ reference : "item.udi, item.encounter"
    claim_item_detail ||--o{ claim_item_detail_sub_detail : "item.detail.subDetail"
    claim_item_detail ||--o{ codeable_concept : "item.detail.modifier, item.detail.programCode"
    claim_item_detail ||--o{ coding : "item.detail.revenue.coding, item.detail.category.coding, item.detail.productOrService.coding"
    claim_item_detail ||--o{ extension : "item.detail.modifierExtension"
    claim_item_detail ||--o{ reference : "item.detail.udi"
    claim_item_detail_sub_detail ||--o{ codeable_concept : "item.detail.subDetail.modifier, item.detail.subDetail.programCode"
    claim_item_detail_sub_detail ||--o{ coding : "item.detail.subDetail.revenue.coding, item.detail.subDetail.category.coding, item.detail.subDetail.productOrService.coding"
    claim_item_detail_sub_detail ||--o{ extension : "item.detail.subDetail.modifierExtension"
    claim_item_detail_sub_detail ||--o{ reference : "item.detail.subDetail.udi"
    claim_procedure ||--o{ codeable_concept : "procedure.type"
    claim_procedure ||--o{ coding : "procedure.procedureCodeableConcept.coding, procedure.procedureReference.identifier.type.coding"
    claim_procedure ||--o{ extension : "procedure.modifierExtension"
    claim_procedure ||--o{ reference : "procedure.udi"
    claim_related ||--o{ coding : "related.claim.identifier.type.coding, related.relationship.coding, related.reference.type.coding"
    claim_related ||--o{ extension : "related.modifierExtension"
    claim_supporting_info ||--o{ coding : "supportingInfo.category.coding, supportingInfo.code.coding, supportingInfo.valueReference.identifier.type.coding, … (4)"
    claim_supporting_info ||--o{ extension : "supportingInfo.modifierExtension"
    codeable_concept ||--o{ coding : "diagnosis.type.coding, procedure.type.coding, item.modifier.coding, … (9)"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    reference ||--o{ coding : "procedure.udi.identifier.type.coding, item.udi.identifier.type.coding, item.encounter.identifier.type.coding, … (5)"
    claim {
        string id PK
        string patient_id FK
    }
    claim_care_team {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    claim_diagnosis {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    claim_insurance {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    claim_item {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    claim_item_detail {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    claim_item_detail_sub_detail {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    claim_procedure {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    claim_related {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    claim_supporting_info {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "category.coding, medium.coding, reasonCode.coding"
    communication ||--o{ annotation : "note"
    communication ||--o{ codeable_concept : "category, medium, reasonCode"
    communication ||--o{ coding : "meta.security, meta.tag, statusReason.coding, … (7)"
    communication ||--o{ communication_payload : "payload"
    communication ||--o{ extension : "extension, modifierExtension"
    communication ||--o{ identifier : "identifier"
    communication ||--o{ primitive : "meta.profile, instantiatesCanonical, instantiatesUri"
    communication ||--o{ reference : "basedOn, partOf, inResponseTo, … (6)"
    communication_payload ||--o{ coding : "payload.contentReference.identifier.type.coding"
    communication_payload ||--o{ extension : "payload.modifierExtension"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    reference ||--o{ coding : "basedOn.identifier.type.coding, partOf.identifier.type.coding, inResponseTo.identifier.type.coding, … (6)"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    communication {
        string id PK
        string patient_id FK
    }
    communication_payload {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "category.coding, bodySite.coding, evidence.code.coding"
    condition ||--o{ annotation : "note"
    condition ||--o{ codeable_concept : "category, bodySite"
    condition ||--o{ coding : "meta.security, meta.tag, clinicalStatus.coding, … (10)"
    condition ||--o{ condition_evidence : "evidence"
    condition ||--o{ condition_stage : "stage"
    condition ||--o{ extension : "extension, modifierExtension"
    condition ||--o{ identifier : "identifier"
    condition ||--o{ primitive : "meta.profile"
    condition_evidence ||--o{ codeable_concept : "evidence.code"
    condition_evidence ||--o{ extension : "evidence.modifierExtension"
    condition_evidence ||--o{ reference : "evidence.detail"
    condition_stage ||--o{ coding : "stage.summary.coding, stage.type.coding"
    condition_stage ||--o{ extension : "stage.modifierExtension"
    condition_stage ||--o{ reference : "stage.assessment"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    reference ||--o{ coding : "stage.assessment.identifier.type.coding, evidence.detail.identifier.type.coding"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    condition {
        string id PK
        string patient_id FK
    }
    condition_evidence {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    condition_stage {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    coverage ||--o{ coding : "meta.security, meta.tag, type.coding, … (7)"
    coverage ||--o{ coverage_class : "class"
    coverage ||--o{ coverage_cost_to_beneficiary : "costToBeneficiary"
    coverage ||--o{ extension : "extension, modifierExtension"
    coverage ||--o{ identifier : "identifier"
    coverage ||--o{ primitive : "meta.profile"
    coverage ||--o{ reference : "payor, contract"
    coverage_class ||--o{ coding : "class.type.coding"
    coverage_class ||--o{ extension : "class.modifierExtension"
    coverage_cost_to_beneficiary ||--o{ coding : "costToBeneficiary.type.coding"
    coverage_cost_to_beneficiary ||--o{ coverage_cost_to_beneficiary_exception : "costToBeneficiary.exception"
    coverage_cost_to_beneficiary ||--o{ extension : "costToBeneficiary.modifierExtension"
    coverage_cost_to_beneficiary_exception ||--o{ coding : "costToBeneficiary.exception.type.coding"
    coverage_cost_to_beneficiary_exception ||--o{ extension : "costToBeneficiary.exception.modifierExtension"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    reference ||--o{ coding : "payor.identifier.type.coding, contract.identifier.type.coding"
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coverage {
        string id PK
        string patient_id FK
    }
    coverage_class {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    coverage_cost_to_beneficiary {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    coverage_cost_to_beneficiary_exception {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "reasonCode.coding"
    device_request ||--o{ annotation : "note"
    device_request ||--o{ codeable_concept : "reasonCode"
    device_request ||--o{ coding : "meta.security, meta.tag, groupIdentifier.type.coding, … (11)"
    device_request ||--o{ device_request_parameter : "parameter"
    device_request ||--o{ extension : "extension, modifierExtension, occurrenceTiming.modifierExtension, … (4)"
    device_request ||--o{ identifier : "identifier"
    device_request ||--o{ primitive : "meta.profile, instantiatesCanonical, instantiatesUri, … (7)"
    device_request ||--o{ reference : "basedOn, priorRequest, reasonReference, … (6)"
    device_request_parameter ||--o{ coding : "parameter.code.coding, parameter.valueCodeableConcept.coding"
    device_request_parameter ||--o{ extension : "parameter.modifierExtension"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    reference ||--o{ coding : "basedOn.identifier.type.coding, priorRequest.identifier.type.coding, reasonReference.identifier.type.coding, … (6)"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    device_request {
        string id PK
        string patient_id FK
    }
    device_request_parameter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    codeable_concept ||--o{ coding : "type.coding, participant.type.coding, reasonCode.coding, … (6)"
    encounter ||--o{ codeable_concept : "type, reasonCode, hospitalization.dietPreference, … (5)"
    encounter ||--o{ coding : "meta.security, meta.tag, serviceType.coding, … (13)"
    encounter ||--o{ encounter_class_history : "classHistory"
    encounter ||--o{ encounter_diagnosis : "diagnosis"
    encounter ||--o{ encounter_location : "location"
    encounter ||--o{ encounter_participant : "participant"
    encounter ||--o{ encounter_status_history : "statusHistory"
    encounter ||--o{ extension : "extension, modifierExtension, hospitalization.modifierExtension"
    encounter ||--o{ identifier : "identifier"
    encounter ||--o{ primitive : "meta.profile"
    encounter ||--o{ reference : "episodeOfCare, basedOn, appointment, … (5)"
    encounter_class_history ||--o{ extension : "classHistory.modifierExtension"
    encounter_diagnosis ||--o{ coding : "diagnosis.condition.identifier.type.coding, diagnosis.use.coding"
    encounter_diagnosis ||--o{ extension : "diagnosis.modifierExtension"
    encounter_location ||--o{ coding : "location.location.identifier.type.coding, location.physicalType.coding"
    encounter_location ||--o{ extension : "location.modifierExtension"
    encounter_participant ||--o{ codeable_concept : "participant.type"
    encounter_participant ||--o{ coding : "participant.individual.identifier.type.coding"
    encounter_participant ||--o{ extension : "participant.modifierExtension"
    encounter_status_history ||--o{ extension : "statusHistory.modifierExtension"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    reference ||--o{ coding : "episodeOfCare.identifier.type.coding, basedOn.identifier.type.coding, appointment.identifier.type.coding, … (5)"
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    encounter {
        string id PK
        string patient_id FK
    }
    encounter_class_history {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    encounter_diagnosis {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    encounter_location {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    encounter_participant {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    encounter_status_history {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "reasonCode.coding, subpotentReason.coding, programEligibility.coding, … (4)"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    immunization ||--o{ annotation : "note"
    immunization ||--o{ codeable_concept : "reasonCode, subpotentReason, programEligibility"
    immunization ||--o{ coding : "meta.security, meta.tag, statusReason.coding, … (12)"
    immunization ||--o{ extension : "extension, modifierExtension"
    immunization ||--o{ identifier : "identifier"
    immunization ||--o{ immunization_education : "education"
    immunization ||--o{ immunization_performer : "performer"
    immunization ||--o{ immunization_protocol_applied : "protocolApplied"
    immunization ||--o{ immunization_reaction : "reaction"
    immunization ||--o{ primitive : "meta.profile"
    immunization ||--o{ reference : "reasonReference"
    immunization_education ||--o{ extension : "education.modifierExtension"
    immunization_performer ||--o{ coding : "performer.function.coding, performer.actor.identifier.type.coding"
    immunization_performer ||--o{ extension : "performer.modifierExtension"
    immunization_protocol_applied ||--o{ codeable_concept : "protocolApplied.targetDisease"
    immunization_protocol_applied ||--o{ coding : "protocolApplied.authority.identifier.type.coding"
    immunization_protocol_applied ||--o{ extension : "protocolApplied.modifierExtension"
    immunization_reaction ||--o{ coding : "reaction.detail.identifier.type.coding"
    immunization_reaction ||--o{ extension : "reaction.modifierExtension"
    reference ||--o{ coding : "reasonReference.identifier.type.coding"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    immunization {
        string id PK
        string patient_id FK
    }
    immunization_education {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    immunization_performer {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    immunization_protocol_applied {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    immunization_reaction {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    medication ||--o{ coding : "meta.security, meta.tag, code.coding, … (5)"
    medication ||--o{ extension : "extension, modifierExtension, batch.modifierExtension"
    medication ||--o{ identifier : "identifier"
    medication ||--o{ medication_ingredient : "ingredient"
    medication ||--o{ primitive : "meta.profile"
    medication_ingredient ||--o{ coding : "ingredient.itemCodeableConcept.coding, ingredient.itemReference.identifier.type.coding"
    medication_ingredient ||--o{ extension : "ingredient.modifierExtension"
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    medication {
        string id PK
    }
    medication_ingredient {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "statusReason.coding, reasonCode.coding"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    medication_administration ||--o{ annotation : "note"
    medication_administration ||--o{ codeable_concept : "statusReason, reasonCode"
    medication_administration ||--o{ coding : "meta.security, meta.tag, category.coding, … (11)"
    medication_administration ||--o{ extension : "extension, modifierExtension, dosage.modifierExtension"
    medication_administration ||--o{ identifier : "identifier"
    medication_administration ||--o{ medication_administration_performer : "performer"
    medication_administration ||--o{ primitive : "meta.profile, instantiates"
    medication_administration ||--o{ reference : "partOf, supportingInformation, reasonReference, … (5)"
    medication_administration_performer ||--o{ coding : "performer.function.coding, performer.actor.identifier.type.coding"
    medication_administration_performer ||--o{ extension : "performer.modifierExtension"
    reference ||--o{ coding : "partOf.identifier.type.coding, supportingInformation.identifier.type.coding, reasonReference.identifier.type.coding, … (5)"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    medication_administration {
        string id PK
        string patient_id FK
    }
    medication_administration_performer {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "category.coding, reasonCode.coding, dosageInstruction.additionalInstruction.coding"
    dosage ||--o{ codeable_concept : "dosageInstruction.additionalInstruction"
    dosage ||--o{ coding : "dosageInstruction.timing.code.coding, dosageInstruction.asNeededCodeableConcept.coding, dosageInstruction.site.coding, … (5)"
    dosage ||--o{ extension : "dosageInstruction.modifierExtension, dosageInstruction.timing.modifierExtension, dosageInstruction.timing.repeat.modifierExtension"
    dosage ||--o{ medication_request_dosage_instruction_dose_and_rate : "dosageInstruction.doseAndRate"
    dosage ||--o{ primitive : "dosageInstruction.timing.event, dosageInstruction.timing.repeat.dayOfWeek, dosageInstruction.timing.repeat.timeOfDay, … (4)"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    medication_request ||--o{ annotation : "note"
    medication_request ||--o{ codeable_concept : "category, reasonCode"
    medication_request ||--o{ coding : "meta.security, meta.tag, statusReason.coding, … (18)"
    medication_request ||--o{ dosage : "dosageInstruction"
    medication_request ||--o{ extension : "extension, modifierExtension, dispenseRequest.modifierExtension, … (5)"
    medication_request ||--o{ identifier : "identifier"
    medication_request ||--o{ primitive : "meta.profile, instantiatesCanonical, instantiatesUri"
    medication_request ||--o{ reference : "supportingInformation, reasonReference, basedOn, … (6)"
    medication_request_dosage_instruction_dose_and_rate ||--o{ coding : "dosageInstruction.doseAndRate.type.coding"
    medication_request_dosage_instruction_dose_and_rate ||--o{ extension : "dosageInstruction.doseAndRate.modifierExtension"
    reference ||--o{ coding : "supportingInformation.identifier.type.coding, reasonReference.identifier.type.coding, basedOn.identifier.type.coding, … (6)"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    dosage {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    medication_request {
        string id PK
        string patient_id FK
    }
    medication_request_dosage_instruction_dose_and_rate {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "category.coding, interpretation.coding, referenceRange.appliesTo.coding, … (5)"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    observation ||--o{ annotation : "note"
    observation ||--o{ codeable_concept : "category, interpretation"
    observation ||--o{ coding : "meta.security, meta.tag, code.coding, … (12)"
    observation ||--o{ extension : "extension, modifierExtension, effectiveTiming.modifierExtension, … (4)"
    observation ||--o{ identifier : "identifier"
    observation ||--o{ observation_component : "component"
    observation ||--o{ observation_reference_range : "referenceRange"
    observation ||--o{ primitive : "meta.profile, effectiveTiming.event, effectiveTiming.repeat.dayOfWeek, … (5)"
    observation ||--o{ reference : "basedOn, partOf, focus, … (6)"
    observation_component ||--o{ codeable_concept : "component.interpretation"
    observation_component ||--o{ coding : "component.code.coding, component.valueCodeableConcept.coding, component.dataAbsentReason.coding"
    observation_component ||--o{ extension : "component.modifierExtension"
    observation_component ||--o{ observation_component_reference_range : "component.referenceRange"
    observation_component_reference_range ||--o{ codeable_concept : "component.referenceRange.appliesTo"
    observation_component_reference_range ||--o{ coding : "component.referenceRange.type.coding"
    observation_component_reference_range ||--o{ extension : "component.referenceRange.modifierExtension"
    observation_reference_range ||--o{ codeable_concept : "referenceRange.appliesTo"
    observation_reference_range ||--o{ coding : "referenceRange.type.coding"
    observation_reference_range ||--o{ extension : "referenceRange.modifierExtension"
    reference ||--o{ coding : "basedOn.identifier.type.coding, partOf.identifier.type.coding, focus.identifier.type.coding, … (6)"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    observation {
        string id PK
        string patient_id FK
    }
    observation_component {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    observation_component_reference_range {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    observation_reference_range {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    address ||--o{ primitive : "address.line"
    codeable_concept ||--o{ coding : "contact.relationship.coding"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    human_name ||--o{ primitive : "name.given, name.prefix, name.suffix"
    identifier ||--o{ coding : "identifier.type.coding"
    patient ||--o{ address : "address"
    patient ||--o{ attachment : "photo"
    patient ||--o{ coding : "meta.security, meta.tag, maritalStatus.coding, … (4)"
    patient ||--o{ contact_point : "telecom"
    patient ||--o{ extension : "extension, modifierExtension"
    patient ||--o{ human_name : "name"
    patient ||--o{ identifier : "identifier"
    patient ||--o{ patient_communication : "communication"
    patient ||--o{ patient_contact : "contact"
    patient ||--o{ patient_link : "link"
    patient ||--o{ primitive : "meta.profile"
    patient ||--o{ reference : "generalPractitioner"
    patient_communication ||--o{ coding : "communication.language.coding"
    patient_communication ||--o{ extension : "communication.modifierExtension"
    patient_contact ||--o{ codeable_concept : "contact.relationship"
    patient_contact ||--o{ coding : "contact.organization.identifier.type.coding"
    patient_contact ||--o{ contact_point : "contact.telecom"
    patient_contact ||--o{ extension : "contact.modifierExtension"
    patient_contact ||--o{ primitive : "contact.name.given, contact.name.prefix, contact.name.suffix, … (4)"
    patient_link ||--o{ coding : "link.other.identifier.type.coding"
    patient_link ||--o{ extension : "link.modifierExtension"
    reference ||--o{ coding : "generalPractitioner.identifier.type.coding"
    address {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    attachment {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    contact_point {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    human_name {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    patient {
        string id PK
        string patient_id FK
    }
    patient_communication {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    patient_contact {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    patient_link {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "reasonCode.coding, bodySite.coding, complication.coding, … (5)"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    procedure ||--o{ annotation : "note"
    procedure ||--o{ codeable_concept : "reasonCode, bodySite, complication, … (5)"
    procedure ||--o{ coding : "meta.security, meta.tag, statusReason.coding, … (11)"
    procedure ||--o{ extension : "extension, modifierExtension"
    procedure ||--o{ identifier : "identifier"
    procedure ||--o{ primitive : "meta.profile, instantiatesCanonical, instantiatesUri"
    procedure ||--o{ procedure_focal_device : "focalDevice"
    procedure ||--o{ procedure_performer : "performer"
    procedure ||--o{ reference : "basedOn, partOf, reasonReference, … (6)"
    procedure_focal_device ||--o{ coding : "focalDevice.action.coding, focalDevice.manipulated.identifier.type.coding"
    procedure_focal_device ||--o{ extension : "focalDevice.modifierExtension"
    procedure_performer ||--o{ coding : "performer.function.coding, performer.actor.identifier.type.coding, performer.onBehalfOf.identifier.type.coding"
    procedure_performer ||--o{ extension : "performer.modifierExtension"
    reference ||--o{ coding : "basedOn.identifier.type.coding, partOf.identifier.type.coding, reasonReference.identifier.type.coding, … (6)"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    procedure {
        string id PK
        string patient_id FK
    }
    procedure_focal_device {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    procedure_performer {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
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
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "category.coding, orderDetail.coding, locationCode.coding, … (5)"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    reference ||--o{ coding : "basedOn.identifier.type.coding, replaces.identifier.type.coding, performer.identifier.type.coding, … (9)"
    service_request ||--o{ annotation : "note"
    service_request ||--o{ codeable_concept : "category, orderDetail, locationCode, … (5)"
    service_request ||--o{ coding : "meta.security, meta.tag, requisition.type.coding, … (10)"
    service_request ||--o{ extension : "extension, modifierExtension, occurrenceTiming.modifierExtension, … (4)"
    service_request ||--o{ identifier : "identifier"
    service_request ||--o{ primitive : "meta.profile, instantiatesCanonical, instantiatesUri, … (7)"
    service_request ||--o{ reference : "basedOn, replaces, performer, … (9)"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    service_request {
        string id PK
        string patient_id FK
    }
```

## Task

54 links, 27 tables, 186 list paths.

```mermaid
erDiagram
    annotation ||--o{ coding : "note.authorReference.identifier.type.coding"
    codeable_concept ||--o{ coding : "performerType.coding, input.valueDosage.additionalInstruction.coding, output.valueDosage.additionalInstruction.coding"
    contact_detail ||--o{ contact_point : "input.valueContributor.contact.telecom, output.valueContributor.contact.telecom"
    data_requirement ||--o{ coding : "input.valueTriggerDefinition.data.subjectCodeableConcept.coding, input.valueTriggerDefinition.data.subjectReference.identifier.type.coding, output.valueTriggerDefinition.data.subjectCodeableConcept.coding, … (4)"
    data_requirement ||--o{ primitive : "input.valueTriggerDefinition.data.profile, input.valueTriggerDefinition.data.mustSupport, output.valueTriggerDefinition.data.profile, … (4)"
    data_requirement ||--o{ task_input_value_trigger_definition_data_code_filter : "input.valueTriggerDefinition.data.codeFilter"
    data_requirement ||--o{ task_input_value_trigger_definition_data_date_filter : "input.valueTriggerDefinition.data.dateFilter"
    data_requirement ||--o{ task_input_value_trigger_definition_data_sort : "input.valueTriggerDefinition.data.sort"
    data_requirement ||--o{ task_output_value_trigger_definition_data_code_filter : "output.valueTriggerDefinition.data.codeFilter"
    data_requirement ||--o{ task_output_value_trigger_definition_data_date_filter : "output.valueTriggerDefinition.data.dateFilter"
    data_requirement ||--o{ task_output_value_trigger_definition_data_sort : "output.valueTriggerDefinition.data.sort"
    extension ||--o{ coding : "extension.valueCodeableConcept.coding, extension.valueReference.identifier.type.coding, extension.valueIdentifier.type.coding, … (9)"
    extension ||--o{ extension : "extension.extension"
    identifier ||--o{ coding : "identifier.type.coding"
    reference ||--o{ coding : "basedOn.identifier.type.coding, partOf.identifier.type.coding, insurance.identifier.type.coding, … (5)"
    task ||--o{ annotation : "note"
    task ||--o{ codeable_concept : "performerType"
    task ||--o{ coding : "meta.security, meta.tag, groupIdentifier.type.coding, … (14)"
    task ||--o{ extension : "extension, modifierExtension, restriction.modifierExtension"
    task ||--o{ identifier : "identifier"
    task ||--o{ primitive : "meta.profile"
    task ||--o{ reference : "basedOn, partOf, insurance, … (5)"
    task ||--o{ task_input : "input"
    task ||--o{ task_output : "output"
    task_input ||--o{ codeable_concept : "input.valueDosage.additionalInstruction"
    task_input ||--o{ coding : "input.type.coding, input.valueAnnotation.authorReference.identifier.type.coding, input.valueCodeableConcept.coding, … (22)"
    task_input ||--o{ contact_detail : "input.valueContributor.contact"
    task_input ||--o{ contact_point : "input.valueContactDetail.telecom"
    task_input ||--o{ data_requirement : "input.valueTriggerDefinition.data"
    task_input ||--o{ extension : "input.modifierExtension, input.valueTiming.modifierExtension, input.valueTiming.repeat.modifierExtension, … (8)"
    task_input ||--o{ primitive : "input.valueAddress.line, input.valueHumanName.given, input.valueHumanName.prefix, … (19)"
    task_input ||--o{ task_input_value_data_requirement_code_filter : "input.valueDataRequirement.codeFilter"
    task_input ||--o{ task_input_value_data_requirement_date_filter : "input.valueDataRequirement.dateFilter"
    task_input ||--o{ task_input_value_data_requirement_sort : "input.valueDataRequirement.sort"
    task_input ||--o{ task_input_value_dosage_dose_and_rate : "input.valueDosage.doseAndRate"
    task_input_value_data_requirement_code_filter ||--o{ coding : "input.valueDataRequirement.codeFilter.code"
    task_input_value_dosage_dose_and_rate ||--o{ coding : "input.valueDosage.doseAndRate.type.coding"
    task_input_value_dosage_dose_and_rate ||--o{ extension : "input.valueDosage.doseAndRate.modifierExtension"
    task_input_value_trigger_definition_data_code_filter ||--o{ coding : "input.valueTriggerDefinition.data.codeFilter.code"
    task_output ||--o{ codeable_concept : "output.valueDosage.additionalInstruction"
    task_output ||--o{ coding : "output.type.coding, output.valueAnnotation.authorReference.identifier.type.coding, output.valueCodeableConcept.coding, … (22)"
    task_output ||--o{ contact_detail : "output.valueContributor.contact"
    task_output ||--o{ contact_point : "output.valueContactDetail.telecom"
    task_output ||--o{ data_requirement : "output.valueTriggerDefinition.data"
    task_output ||--o{ extension : "output.modifierExtension, output.valueTiming.modifierExtension, output.valueTiming.repeat.modifierExtension, … (8)"
    task_output ||--o{ primitive : "output.valueAddress.line, output.valueHumanName.given, output.valueHumanName.prefix, … (19)"
    task_output ||--o{ task_output_value_data_requirement_code_filter : "output.valueDataRequirement.codeFilter"
    task_output ||--o{ task_output_value_data_requirement_date_filter : "output.valueDataRequirement.dateFilter"
    task_output ||--o{ task_output_value_data_requirement_sort : "output.valueDataRequirement.sort"
    task_output ||--o{ task_output_value_dosage_dose_and_rate : "output.valueDosage.doseAndRate"
    task_output_value_data_requirement_code_filter ||--o{ coding : "output.valueDataRequirement.codeFilter.code"
    task_output_value_dosage_dose_and_rate ||--o{ coding : "output.valueDosage.doseAndRate.type.coding"
    task_output_value_dosage_dose_and_rate ||--o{ extension : "output.valueDosage.doseAndRate.modifierExtension"
    task_output_value_trigger_definition_data_code_filter ||--o{ coding : "output.valueTriggerDefinition.data.codeFilter.code"
    annotation {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    codeable_concept {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    coding {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    contact_detail {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    contact_point {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    data_requirement {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    extension {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    identifier {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    primitive {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    reference {
        string resource_type PK
        string resource_id PK
        string path
        string element_key PK
        string parent_key FK
        int position
    }
    task {
        string id PK
        string patient_id FK
    }
    task_input {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_input_value_data_requirement_code_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_input_value_data_requirement_date_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_input_value_data_requirement_sort {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_input_value_dosage_dose_and_rate {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_input_value_trigger_definition_data_code_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_input_value_trigger_definition_data_date_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_input_value_trigger_definition_data_sort {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_output {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_output_value_data_requirement_code_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_output_value_data_requirement_date_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_output_value_data_requirement_sort {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_output_value_dosage_dose_and_rate {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_output_value_trigger_definition_data_code_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_output_value_trigger_definition_data_date_filter {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
    task_output_value_trigger_definition_data_sort {
        string resource_id PK
        string element_key PK
        string parent_key FK
        int position
    }
```
