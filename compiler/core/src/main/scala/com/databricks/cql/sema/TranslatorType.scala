package com.databricks.cql.sema

import com.databricks.cql.ir.CqlType
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.ir.TypeSpecifier
import com.databricks.cql.sema.generated.ModelValueTypes

/** ARCH-TYPE-DIRECTED-LOWER: a CQL translator result type read the way the compiler reads FHIR data. A FHIR primitive
  * is its value's type (`dateTime` is a DateTime, `id` a String, TYPE-FHIR-MODEL). A choice of equal members is that
  * member: the translator types a union of two `Condition` profiles as `Choice<Condition, Condition>`. `Any` is
  * [[AnyType]]. A model type based on System.DateTime is a DateTime, one based on System.Concept a Concept, and one
  * based on System.String a String (BUILD-MODEL-VALUE-TYPES). */
object TranslatorType {

  /** `spec` as a [[CqlType]]. A FHIR type the compiler's model does not hold (a profile, a code binding) becomes
    * `outside(localName)`, a [[NamedType]] of its local name unless the caller marks it. */
  def of(spec: TypeSpecifier, outside: String => CqlType = NamedType(_)): CqlType = {
    def go(s: TypeSpecifier): CqlType = s match {
      // BUILD-MODEL-VALUE-TYPES: a model type based on System.DateTime (QI-Core's `NotDoneRecorded`) is the DateTime it
      // holds, as the model info says and the data reads it (BUILD-MODEL-EXTENSIONS).
      case TypeSpecifier.Named(n) if ModelValueTypes.dateTimes.contains(n) && !FhirModel.isModeled(n) => DateTimeType()
      // A model type based on System.Concept (QI-Core's `DoNotPerformReason`) is the Concept it holds, the
      // CodeableConcept its extension's value is read as (FHIRHelpers 4.0.1, ToConcept).
      case TypeSpecifier.Named(n) if ModelValueTypes.concepts.contains(n) && !FhirModel.isModeled(n) => NamedType("Concept")
      // A model type based on System.String (QI-Core's `ServiceRequestStatus`, a code bound to a value set) is the String
      // its element holds.
      case TypeSpecifier.Named(n) if ModelValueTypes.strings.contains(n) && !FhirModel.isModeled(n) => StringType
      // A profile's name for an element's type (QI-Core's `Patient.Telecom`) is the type the model holds the element as
      // (`Patient.telecom`, a ContactPoint), when that is a complex FHIR type.
      case TypeSpecifier.Named(n) if n.startsWith("{http://hl7.org/fhir") && profileElementType(n).isDefined =>
        NamedType(profileElementType(n).get)
      case TypeSpecifier.Named(n) if n.startsWith("{http://hl7.org/fhir") =>
        FhirModel.primitiveType(n).getOrElse(
          // A FHIR type is named as the model holds it: a backbone element by its path (`Encounter.Hospitalization`),
          // and a FHIR Quantity stays the FHIR type, not the System one.
          if (FhirModel.isModeled(n)) NamedType(FhirModel.localName(n)) else outside(FhirModel.localName(n)))
      case TypeSpecifier.Named(n)      => CqlType.parse(n) match { case NamedType("Any") => AnyType; case t => t }
      case TypeSpecifier.ListOf(e)     => ListType(go(e))
      case TypeSpecifier.IntervalOf(p) => IntervalType(go(p))
      case TypeSpecifier.ChoiceOf(ms)  => ms.map(go).distinctBy(sameType) match {
        case Seq(one) => one
        case members  => ChoiceType(members)
      }
      case TypeSpecifier.TupleOf(es)   => TupleType(es.map { case (n, t) => n -> go(t) })
    }
    go(spec)
  }

  /** The complex FHIR type the model holds element `y` of `X` as, for a type name `X.Y` the model does not hold. */
  private def profileElementType(n: String): Option[String] = FhirModel.localName(n).split('.') match {
    case Array(owner, element) if !FhirModel.isModeled(n) && FhirModel.isModeled(owner) && element.nonEmpty =>
      FhirModel.elementType(owner, s"${element.head.toLower}${element.tail}")
        .filter(ft => FhirModel.isModeled(ft) && FhirModel.primitiveType(ft).isEmpty)
    case _ => None
  }

  /** A type up to precision and a quantity's unit, which the translator's types do not carry. */
  private def sameType(t: CqlType): CqlType = t match {
    case _: DateType     => DateType()
    case _: DateTimeType => DateTimeType()
    case _: TimeType     => TimeType()
    case _: QuantityType => QuantityType()
    case other           => other
  }
}
