package com.databricks.cql.harness

/** The SINGLE normalization from a runtime value to stable, deterministic JSON
  * (TECH-DETERMINISM, CONF-GROUND-TRUTH). Both sides of every differential — a Spark `Row`
  * value collected from the engine, and a value from the Java CQF reference — pass through
  * here, so the comparison can never diverge through two hand-synced copies of the rules
  * (PROC-DRY). It therefore handles BOTH worlds' value shapes: JVM box types, Scala/Java
  * collections (Spark array columns), and HAPI FHIR primitives (a bare `return E.status`).
  *
  * The rules for everything that is not a Spark `Row` live in `com.databricks.cql.cqf.CqfJson`, shared with the
  * evaluator's point App (`DEC-SAME-ANSWER`). */
object JsonNormalize {
  import com.databricks.cql.ir.CqlType
  import com.databricks.cql.ir.CqlType.{AnyType, ChoiceType, ListType, NamedType, TupleType}
  import com.databricks.cql.sema.FhirModel

  /** DATA-EXPORT: the FHIR resource type a CQL type names, if it names one. */
  private def resourceType(t: CqlType): Option[String] = t match {
    case NamedType(n) => Some(FhirModel.localName(n.stripPrefix("FHIR."))).filter(FhirModel.resourceTypes.contains)
    // A union of two profiles of one resource (`ConditionProblemsHealthConcerns` union `ConditionEncounterDiagnosis`)
    // types as a Choice of them but is that one resource (LANG-CHOICE-RESOURCE), and renders by its identity.
    case ChoiceType(ms) => ms.map(resourceType).distinct match {
      case Seq(Some(r)) => Some(r)
      case _            => None
    }
    case _            => None
  }

  /** The engine's Spark `Row` shapes are handled here; every other value, including the CQF reference's runtime
    * types, renders through `CqfJson` with this function for nested values, so both sides share one rule set.
    * `t` is the value's CQL type when the caller knows it (the engine side), so a resource renders by its type.
    * `zone` is the evaluation request's zone a reference date-time renders in (LANG-EVALUATION-OFFSET). */
  def value(v: Any, t: CqlType = AnyType, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): ujson.Value =
    (v, t) match {
    // A raw FHIR resource result (DATA-EXPORT): the resource struct carries no lineage; its type is the value's
    // CQL type and its identity its own `id`. Render it to the canonical `Type/id` reference `CqfJson` renders
    // the Java reference's resource to, so a `return E` or bare-`[Encounter]` define diffs clean by identity.
    case (r: org.apache.spark.sql.Row, _) if resourceType(t).isDefined && r.schema != null &&
        r.schema.fieldNames.contains("id") =>
      ujson.Str(s"${resourceType(t).get}/${r.get(r.schema.fieldIndex("id"))}")
    // The engine's demand-pruned handle for a resource in a mixed list carries its identity (ARCH-RESOURCE-HANDLE).
    case (r: org.apache.spark.sql.Row, _) if isResourceHandle(r) => ujson.Str(handleRef(r))
    // A Choice is a discriminated `struct(__choice, as<Type>…)`; the reference returns the concrete
    // value, so unwrap to the populated slot (LANG-CHOICE), typed by its tag. This comes before a FHIR element type,
    // since the translator may type a list of mixed FHIR elements by their common base (`FHIR.Element`).
    case (r: org.apache.spark.sql.Row, _) if isChoiceStruct(r) =>
      value(choiceValue(r), NamedType(String.valueOf(r.get(0))), zone)
    // A FHIR complex datatype that is no resource (a Reference, a ContactPoint), which the engine holds as its FHIR
    // struct: an object of the fields that hold a value, the shape a HAPI value of the type renders to below.
    case (r: org.apache.spark.sql.Row, _) if fhirElementType(t) && r.schema != null => fhirElement(r)
    // LANG-CHOICE-MODEL: a FHIR Quantity the reference returns (a choice `as Quantity` under the FHIR model) is
    // compared as the System Quantity FHIRHelpers 4.0.1 ToQuantity makes of it, the form the compiler publishes. It comes before
    // the rendering of other FHIR complex values below.
    case (q: org.hl7.fhir.r4.model.Quantity, _) if fhirQuantityReads(q) =>
      val unit = Option(q.getCode).orElse(Option(q.getUnit)).getOrElse("1")
      ujson.Obj("value" -> value(q.getValue, AnyType, zone), "unit" -> ujson.Str(CalendarUnits.getOrElse(unit, unit)))
    // FHIR R4 ele-1: an element holds a value or children, so an empty one is absent. HAPI makes an empty `meta` when it
    // parses a resource that has none.
    case (b: org.hl7.fhir.r4.model.Type, _) if !b.isPrimitive && b.isEmpty => ujson.Null
    case (b: org.hl7.fhir.r4.model.Type, _) if !b.isPrimitive => hapiElement(b)
    // A tuple: an object by field name, each field typed when the tuple's type is known.
    case (r: org.apache.spark.sql.Row, TupleType(elements)) if r.schema != null =>
      val types = elements.toMap
      ujson.Obj.from(r.schema.fieldNames.toSeq.zip(r.toSeq).map { case (n, fv) => n -> value(fv, types.getOrElse(n, AnyType), zone) })
    // A struct (a quantity `{value,unit}`, an interval `{low,high}`): an object by field name, the
    // shape `CqfJson` renders the reference's runtime Quantity/Interval/Tuple to.
    case (r: org.apache.spark.sql.Row, _) if r.schema != null =>
      ujson.Obj.from(r.schema.fieldNames.toSeq.zip(r.toSeq).map { case (n, fv) => n -> value(fv, AnyType, zone) })
    case (xs: scala.collection.Seq[_], ListType(element)) => ujson.Arr.from(xs.map(value(_, element, zone)))
    case (other, _) => com.databricks.cql.cqf.CqfJson.render(other, x => value(x, AnyType, zone), zone)
  }

  /** FHIRHelpers 4.0.1 ToQuantity reads a FHIR Quantity with a value, no comparator and a UCUM or calendar system. */
  private def fhirQuantityReads(q: org.hl7.fhir.r4.model.Quantity): Boolean =
    q.getValue != null && !q.hasComparator &&
      Option(q.getSystem).forall(s => s == "http://unitsofmeasure.org" || s == "http://hl7.org/fhirpath/CodeSystem/calendar-units")

  /** FHIRHelpers 4.0.1 ToCalendarUnit: a UCUM time unit as its CQL calendar unit. */
  private val CalendarUnits = Map("ms" -> "millisecond", "s" -> "second", "min" -> "minute", "h" -> "hour", "d" -> "day",
    "wk" -> "week", "mo" -> "month", "a" -> "year")

  /** Whether `t` names a FHIR complex datatype that is no resource and no primitive (a Reference, a ContactPoint). */
  private def fhirElementType(t: CqlType): Boolean = t match {
    case NamedType(n) =>
      val local = FhirModel.localName(n.stripPrefix("FHIR."))
      FhirModel.isModeled(local) && !FhirModel.resourceTypes.contains(local) && FhirModel.primitiveType(local).isEmpty
    case _ => false
  }

  /** An engine FHIR struct as the object of its fields that hold a value, nested structs alike. */
  private def fhirElement(r: org.apache.spark.sql.Row): ujson.Value = {
    def one(v: Any): Option[ujson.Value] = v match {
      case null                                  => None
      case xs: scala.collection.Seq[_] if xs.isEmpty => None
      case xs: scala.collection.Seq[_]           => Some(ujson.Arr.from(xs.flatMap(one)))
      case row: org.apache.spark.sql.Row if row.schema != null =>
        Some(fhirElement(row)).filter(_.obj.nonEmpty)
      case other                                 => Some(value(other))
    }
    ujson.Obj.from(r.schema.fieldNames.toSeq.zip(r.toSeq).flatMap { case (n, v) => one(v).map(n -> _) })
  }

  /** A HAPI FHIR complex datatype as the object of its elements that hold a value: a list element as an array, a
    * boolean or number primitive as a JSON boolean or number, another primitive as its text. */
  private def hapiElement(b: org.hl7.fhir.r4.model.Base): ujson.Value = {
    import scala.jdk.CollectionConverters._
    def one(v: org.hl7.fhir.r4.model.Base): ujson.Value = v match {
      case x: org.hl7.fhir.r4.model.BooleanType => ujson.Bool(x.booleanValue)
      case x: org.hl7.fhir.r4.model.IntegerType => ujson.Num(x.getValue.doubleValue)
      case x: org.hl7.fhir.r4.model.DecimalType => ujson.Num(x.getValue.doubleValue)
      case x: org.hl7.fhir.instance.model.api.IPrimitiveType[_] => ujson.Str(x.getValueAsString)
      case other => hapiElement(other)
    }
    ujson.Obj.from(b.children().asScala.toSeq.filter(_.hasValues).map { p =>
      val vs = p.getValues.asScala.toSeq.map(one)
      p.getName -> (if (p.isList) ujson.Arr.from(vs) else vs.head)
    })
  }

  /** The engine's own handle for a resource in a mixed list carries its identity (`__resource_type`/`__resource_id`,
    * ARCH-RESOURCE-HANDLE); a resource itself carries none (DATA-EXPORT). */
  private def isResourceHandle(r: org.apache.spark.sql.Row): Boolean =
    r.schema != null && {
      val fs = r.schema.fieldNames.toSeq
      fs.contains("__resource_type") && fs.contains("__resource_id")
    }

  /** Render an engine resource handle to its `Type/id` reference. */
  private def handleRef(r: org.apache.spark.sql.Row): String =
    s"${r.get(r.schema.fieldIndex("__resource_type"))}/${r.get(r.schema.fieldIndex("__resource_id"))}"

  /** The engine's Choice encoding is a `struct(__choice, as<Type>…)`. */
  private def isChoiceStruct(r: org.apache.spark.sql.Row): Boolean =
    r.schema != null && r.schema.fieldNames.headOption.contains("__choice")

  /** The populated member of a Choice struct: the slot named by the `__choice` discriminator. The slot
    * name sanitizes the tag to an identifier (`ColumnLowering.choiceSlot`), so a resource/composite tag
    * (`FHIR.Encounter`, `Interval<DateTime>`) maps to `asFHIR_Encounter` / `asInterval_DateTime_` — apply
    * the SAME sanitization here, not a bare `"as" + tag`, or such a slot is never found (LANG-CHOICE-RESOURCE). */
  private def choiceValue(r: org.apache.spark.sql.Row): Any = {
    val slot = "as" + String.valueOf(r.get(0)).replaceAll("[^A-Za-z0-9]", "_")
    val idx  = r.schema.fieldNames.indexOf(slot)
    if (idx >= 0) r.get(idx) else null
  }

}
