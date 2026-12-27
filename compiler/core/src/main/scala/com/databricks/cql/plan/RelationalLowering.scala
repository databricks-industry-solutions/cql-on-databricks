package com.databricks.cql.plan

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.passes.{SchemaPaths, TypeEncoding}
import com.databricks.cql.sema.{FhirModel, ViewSlots}
import com.databricks.cql.transpiler.lower.{SqlEvalEnv, SqlLoweredLibrary}

/** ARCH-PLAN-DAG: the SQL lowering. It plans the library ([[Planner]]) and writes the SQL of the finished plan
  * ([[PlanEmit]]). A construct the planner does not plan yet fails the compile, naming it.
  *
  * DATA-MODEL-SUBSET: the planner reads a choice's slots the bound data holds ([[ViewSlots]]), so the SQL names no
  * field a view leaves out. */
object RelationalLowering {
  def lower(lib: Library, env: SqlEvalEnv, target: Option[String] = None): SqlLoweredLibrary = {
    // DATA-PATH-IN-SCHEMA, DATA-MODEL-SUBSET: before any planning, so a path the bound data's shape lacks fails here,
    // naming it.
    SchemaPaths.check(lib, typeOfLib(lib), env.shapes)
    ViewSlots.withShapes(env.shapes.map(_.values))(PlanEmit.emit(Planner.plan(lib), lib, env, target))
  }

  /** The type of each expression of `lib`: the translator's types, with the FHIR types [[TypeEncoding]] reads from
    * the model. */
  private[cql] def typeOfLib(lib: Library): Expr => CqlType = {
    val tctx = TypeEncoding.ctxOf(lib)
    // ARCH-TYPE-ATTR, LANG-CHOICE-MODEL: a FHIR choice element read whole (`A.effective`) is the choice of its slots'
    // System types, and `ToValue` of it has its type, in a define as in a query scope, so a define that returns it in a
    // tuple types the tuple's element (a union of such tuples then types `is DateTime` on it).
    TypeEncoding.extend(TypeEncoding.extendNav(TypeEncoding.typer(tctx)) {
      case (CqlType.NamedType(n), p) if FhirModel.isModeled(n) => wholeChoiceType(FhirModel.localName(n), p)
      case _                                                    => None
    }) { case (FunctionRef("ToValue", Some("FHIRHelpers"), Seq(a), _), self) => Some(self(a)); case _ => None }
  }

  /** The type of choice element `p` on FHIR type `rt` read whole: the choice of its members ([[wholeChoiceMembers]]). */
  private def wholeChoiceType(rt: String, p: String): Option[CqlType] =
    if (!FhirModel.isChoiceElement(p)) None
    else wholeChoiceMembers(rt, p).map(m => CqlType.parse(m._2)).distinct match {
      case Seq()    => None
      case Seq(one) => Some(one)
      case many     => Some(CqlType.ChoiceType(many))
    }

  /** The System member types a FHIR choice slot can hold, in the order a choice struct lists them. */
  private val SlotMemberTypes = Seq("DateTime", "Date", "Time", "Quantity", "Interval<DateTime>", "Interval<Quantity>",
    "Boolean", "Integer", "String", "Concept")

  /** LANG-CHOICE: each declared slot of choice element `p` on FHIR type `rt` with the member type its value reads as:
    * its System type, an `instant` a DateTime, and a FHIR type with no System member (`Timing`) as that FHIR type. */
  private def wholeChoiceMembers(rt: String, p: String): Seq[(String, String)] =
    ViewSlots.choiceSlots(rt, p).map { s =>
      s -> SlotMemberTypes.find(m => fhirSlotOn(rt, p, m).contains(s)).getOrElse(
        FhirModel.elementType(rt, s) match {
          case Some("instant") => "DateTime"
          case Some(t)         => s"{http://hl7.org/fhir}$t"
          case None            => throw UnsupportedNode("ToValue", s"choice slot '$s' of '$rt.$p' is not modeled")
        })
    }

  /** The declared slot for `sysType` on choice element `path` of FHIR type `rt`, or `None`. */
  private def fhirSlotOn(rt: String, path: String, sysType: String): Option[String] = {
    val declared = ViewSlots.choiceSlots(rt, path)
    fhirSlotSuffixes(sysType).map(path + _).find(declared.contains)
  }

  /** LANG-CHOICE-MODEL: the FHIR `value[x]` slot suffixes a System type can land on, in preference order; the caller
    * picks the first the model declares for that element. A System.Quantity is three FHIR datatypes (`Quantity`,
    * `Age`, `Duration`: `Condition.onsetAge`, `Timing.boundsDuration`, `Dosage.doseQuantity`), so an age-coded onset
    * resolves to its slot. `Quantity` is first, and `Age`/`Duration` are reached only when no `…Quantity` slot is
    * declared, so no element resolves to two slots. */
  private def fhirSlotSuffixes(sysType: String): Seq[String] = CqlType.parse(sysType) match {
    case _: CqlType.DateTimeType                                             => Seq("DateTime")
    case _: CqlType.DateType                                                 => Seq("Date")
    case _: CqlType.TimeType                                                 => Seq("Time")
    case _: CqlType.QuantityType                                             => Seq("Quantity", "Age", "Duration")
    case CqlType.IntervalType(_: CqlType.DateTimeType | _: CqlType.DateType) => Seq("Period")
    case CqlType.IntervalType(_: CqlType.QuantityType)                       => Seq("Range")
    case CqlType.BooleanType                                                 => Seq("Boolean")
    case CqlType.IntegerType                                                 => Seq("Integer")
    case CqlType.StringType                                                  => Seq("String")
    case CqlType.NamedType("Concept")                                        => Seq("CodeableConcept")
    case CqlType.RatioType                                                   => Seq("Ratio")
    case CqlType.NamedType(n)                                                => Seq(FhirModel.localName(n).capitalize)
    case _                                                                   => Nil
  }
}
