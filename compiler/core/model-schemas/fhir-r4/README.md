# Vendored FHIR R4 XSD Schema Set

These XSDs are a **committed build input** (`BUILD-FHIR-CODEGEN`). The `generateFhirModel` Gradle task parses them at build time to emit the static FHIR element model that the engine types and lowers against. The build host has no network access, so the schemas are vendored here rather than downloaded at build time. Codegen never fetches. It only reads these files. The model's design is in [The Model behind the Types](../../../docs/internals.md#the-model-behind-the-types) (`TYPE-FHIR-MODEL`).

## Provenance (Pinned)

- **FHIR version:** R4, `4.0.1` (the `version="4.0.1"` attribute on the schema root).
- **Source:** HL7 FHIR R4 XSD package, <https://hl7.org/fhir/R4/fhir-all-xsd.zip> (download index: <https://fhir.hl7.org/fhir/downloads.html>).
- **Retrieved:** 2026-06-20.
- **Contents:** The official `.xsd` set, unzipped verbatim: the per-resource schemas, `fhir-base.xsd`, the self-contained `fhir-single.xsd`, `fhir-all.xsd`, and `xml.xsd`. The Schematron (`.sch`) files from the zip are not vendored, because codegen needs only the XSDs.
- **Primary parse input:** `fhir-single.xsd`, which is self-contained: every `complexType` is in one file, so no `xs:include` resolution is needed. Checksum (sha256): `aa40cefca6e6c8b2740da41dbe12c0d627d3ffaa2de7887b36865b2998c09506`.

## Scope Boundary

The base FHIR R4 XSDs model only the base resources and datatypes. Profile constraints and extensions, such as the us-core-sex extension that a measure reads for `Patient.sex`, are not in the base XSD. They stay hand-modeled in the engine mapping layer (`sema/FhirModel`). The engine resolves profiles to their base at retrieve time, so the base XSD is enough for navigation, `value[x]`, and schema completeness.

To re-vendor, for example for a FHIR version bump, download the official `fhir-all-xsd.zip` for that version, unzip it, copy the `.xsd` files here, update the provenance above, and re-run `./gradlew :compiler:generateFhirModel`.
