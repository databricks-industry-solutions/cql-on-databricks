package com.databricks.cql.sema

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** BUILD-MODEL-EXTENSIONS: the extension values generated from the QICore 6.0.0 model info, and the slots each is
  * read from. */
@RunWith(classOf[JUnitRunner])
class ExtensionModelSpec extends AnyFunSuite {

  private val race = "http://hl7.org/fhir/us/core/StructureDefinition/us-core-race"

  test("a sub-extension is keyed under its owner's url and read from the slot its type names (BUILD-MODEL-EXTENSIONS)") {
    assert(ExtensionModel.valueSlots(Some(race), "ombCategory").contains(Seq("valueCoding")))
    assert(ExtensionModel.valueSlots(Some(race), "detailed").contains(Seq("valueCoding")))
    assert(ExtensionModel.valueSlots(None, "ombCategory").isEmpty, "a relative url names nothing without its owner")
  }

  test("a primitive value reads every slot of its System type that the Extension shape holds (BUILD-MODEL-EXTENSIONS)") {
    assert(ExtensionModel.valueSlots(Some(race), "text").contains(
      Seq("valueString", "valueCode", "valueUri", "valueUrl", "valueCanonical")))
    assert(ExtensionModel.valueSlots(None, "http://hl7.org/fhir/us/qicore/StructureDefinition/qicore-recorded")
      .contains(Seq("valueDateTime", "valueInstant")))
  }

  test("the extensions QI-Core measures read come from the model info (BUILD-MODEL-EXTENSIONS)") {
    val qicore = "http://hl7.org/fhir/us/qicore/StructureDefinition/"
    assert(ExtensionModel.valueSlots(None, qicore + "qicore-notDoneReason").contains(Seq("valueCodeableConcept")))
    assert(ExtensionModel.valueSlots(None, qicore + "qicore-doNotPerformReason").contains(Seq("valueCodeableConcept")))
    assert(ExtensionModel.valueSlots(None, "http://hl7.org/fhir/us/core/StructureDefinition/us-core-sex")
      .exists(_.contains("valueCode")))
  }

  test("a complex extension has no value of its own, and an unknown url has no slots (BUILD-MODEL-EXTENSIONS)") {
    assert(ExtensionModel.valueSlots(None, race).isEmpty)
    assert(ExtensionModel.valueSlots(None, "http://example.org/fhir/StructureDefinition/unknown").isEmpty)
  }
}
