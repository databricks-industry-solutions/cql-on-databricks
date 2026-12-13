package com.databricks.cql.sema

import com.databricks.cql.sema.generated.ModelExtensions

/** DATA-MODEL-SCHEMA, BUILD-MODEL-EXTENSIONS: where a model's extension value is read in the data. A CQL model
  * (QICore) surfaces a FHIR extension as an element (`Patient.race`, `Procedure.recorded`); the extension holds its
  * value in one `value[x]` slot. The generated table ([[ModelExtensions]]) gives each extension's value type, from
  * the model info; this maps the type to the slots of the Extension shape ([[FhirShape.OpenValueTypes]]) that can
  * hold it. It is the one place that maps a model's types to FHIR's.
  *
  * An absolute extension url names one definition, so the lookup needs no model: `parent` is `None` for an absolute
  * url, and the enclosing extension's absolute url for a relative sub-extension url (`ombCategory`). */
object ExtensionModel {

  /** The FHIR types a model value type is held in: a primitive the model unwraps (`value.value`) by its System
    * type, any other value by the FHIR type its conversion reads. Several where FHIR has more than one primitive for
    * one System type; FHIR sets at most one `value[x]` slot, so they never compete. */
  private def fhirTypes(v: ModelExtensions.Value): Seq[String] = (v.valueType, v.primitive) match {
    case ("System.String", true)   => Seq("string", "code", "uri", "url", "canonical", "id", "markdown", "oid", "uuid")
    case ("System.Boolean", true)  => Seq("boolean")
    case ("System.Integer", true)  => Seq("integer", "positiveInt", "unsignedInt")
    case ("System.Decimal", true)  => Seq("decimal")
    case ("System.DateTime", true) => Seq("dateTime", "instant")
    case ("System.Date", true)     => Seq("date")
    case ("System.Time", true)     => Seq("time")
    case ("System.Code", false)    => Seq("Coding")
    case ("System.Concept", false) => Seq("CodeableConcept")
    case ("System.Quantity", false) => Seq("Quantity", "Age", "Duration", "Count", "Distance")
    case ("System.Ratio", false)   => Seq("Ratio")
    case (t, false) if t.startsWith("FHIR.") => Seq(t.stripPrefix("FHIR."))
    case _                         => Nil
  }

  /** The Extension `value[x]` slots (`valueCoding`) the extension at `url` keeps its value in, in the order to read
    * them, or `None` when no supported model declares it or the shape holds none of its slots. */
  def valueSlots(parent: Option[String], url: String): Option[Seq[String]] =
    ModelExtensions.values.get((parent.getOrElse(""), url)).map { v =>
      fhirTypes(v).filter(FhirShape.OpenValueTypes.contains).map(t => "value" + t.capitalize)
    }.filter(_.nonEmpty)
}
