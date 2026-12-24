package com.databricks.cql.plan

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir.{Case => CqlCase, _}
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.passes.{Schedule, TypeEncoding}
import com.databricks.cql.plan.Scalar._
import com.databricks.cql.sema.{FhirModel, TranslatorType, ViewSlots}
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.lower.{SqlScalarForms, SqlSites}

/** ARCH-PLAN-DAG: builds a library's logical plan. It is a pure function of the library: it emits nothing, plans each
  * IR node once (a node read twice, such as an inlined argument, is one plan node) and plans no define it does not
  * lower. A construct it does not plan yet fails the compile, naming it (EMIT-SQL-LOWERING-KEY).
  *
  * A list a computation iterates is a relation ([[Rel]]), and a list define's value is its array. A query binds its
  * alias to the element of the relation it iterates. A query that reads a binder of an enclosing query is planned per
  * row of that query and written as joins (EMIT-SQL-CORRELATED-JOIN).
  *
  * ARCH-TYPE-DIRECTED-LOWER: a node's type is the translator's result type where Load kept one, else the IR typer's
  * (a node a pass built). Each operator takes its form from its operands' types. */
object Planner {
  def plan(lib: Library): LibraryPlan = new Planner(lib).library

  /** A System.Code, held as its struct (`SqlScalarForms.codeFields`, LANG-TERMINOLOGY). */
  private[plan] def isCode(t: CqlType): Boolean = t == NamedType("Code")

  /** A System.Concept, held as the FHIR CodeableConcept it came from: FHIRHelpers' ToConcept keeps its codings, and
    * its display is the concept's text (LANG-TERMINOLOGY). */
  private[plan] def isConcept(t: CqlType): Boolean = t == NamedType("Concept")

  /** The scalar types the plan reads and writes so far. */
  private[plan] def isScalar(t: CqlType): Boolean = isPlain(t) || isTemporal(t) || t.isInstanceOf[QuantityType]

  /** A scalar held as one SQL value of a native type. */
  private[plan] def isPlain(t: CqlType): Boolean = t match {
    case BooleanType | IntegerType | LongType | DecimalType | StringType => true
    case _                                                               => false
  }

  /** A Date, DateTime or Time, held as a struct of its time, precision and offset (EXEC-CANON-TYPE,
    * `TemporalForms`). A Time is a time of day on 1970-01-01, as the result encoding holds it. */
  private[plan] def isTemporal(t: CqlType): Boolean = t match {
    case _: DateType | _: DateTimeType | _: TimeType => true
    case _                                           => false
  }

  /** An interval of scalar points, held as a struct of its two closed bounds (LANG-INTERVAL). */
  private[plan] def isInterval(t: CqlType): Boolean = t match {
    case IntervalType(p) => isScalar(p)
    case _               => false
  }

  /** A tuple whose elements are values: held as a struct of them (LANG-QUERY-MULTISOURCE). A list element is its
    * array. */
  private[plan] def isTuple(t: CqlType): Boolean = t match {
    case TupleType(es) => es.forall { case (_, et) => isElementValue(et) }
    case _             => false
  }

  /** A member of a list that is a list element value: a plain or temporal scalar, a Ratio, a resource, a tuple, a Code
    * or a Concept. */
  private def isListMember(e: CqlType): Boolean =
    isScalar(e) || isRatio(e) || isResource(e) || isTuple(e) || isCode(e) || isConcept(e) || e == AnyType

  /** HL7 CQL 1.5.3 Reference, List Operators: a list of lists is an array of arrays. One level of nesting is held, so
    * the stored SQL stays small. */
  private def isElementValue(t: CqlType): Boolean = t match {
    case ListType(e) => isListMember(e) || (e match { case ListType(x) => isListMember(x); case _ => false })
    case other       => isScalar(other) || isRatio(other) || isInterval(other) || isResource(other) || isTuple(other) ||
      isCode(other) || isConcept(other) || other == AnyType || isTaggedChoice(other)
  }

  /** A System Ratio, held as a struct of its numerator and denominator, each a System Quantity (LANG-QUANTITY). */
  private[plan] def isRatio(t: CqlType): Boolean = t == RatioType

  /** EMIT-SQL-FLAT-CHOICE, LANG-CHOICE-RESOURCE: a choice held as a tagged struct ([[ScalarOp.ToChoice]]), its member's
    * tag and one field per member type. Its members are FHIR resource types (`[Encounter] union [Condition]`) or plain
    * System types (`{ 1, 'a' }`), two or more tags. */
  private[plan] def isTaggedChoice(t: CqlType): Boolean = t match {
    case ChoiceType(ms) => ms.nonEmpty && ms.forall(isMemberType) && choiceTags(t).size > 1 && !tagCollision(ms)
    case _              => false
  }

  /** Whether two different member types of a choice have one tag, so the tag cannot tell them apart (two tuples with the
    * same element names and other types). A resource is compared by its local name, as [[choiceMemberTypes]] does. */
  private def tagCollision(ms: Seq[CqlType]): Boolean = {
    val members = ms.map(canon).map {
      case m @ NamedType(n) if isResource(m) => NamedType(FhirModel.localName(n))
      case m                                 => m
    }.distinct
    members.map(tagOf).distinct.size != members.size
  }

  /** A FHIR Timing. FHIRHelpers 4.0.1 has no form that converts one, so ToValue keeps it as itself: a tagged choice holds
    * it as its FHIR struct, as it holds a Reference. An `as Timing` and a conditional with a Timing branch are refused. */
  private[plan] def isTiming(t: CqlType): Boolean = t match {
    case NamedType(n) => FhirModel.localName(n) == "Timing" && FhirModel.isModeled(n)
    case _            => false
  }

  /** A type a tagged choice holds as a member: a modeled FHIR type held as its struct (a resource or a Reference), a
    * plain System value, a Quantity, a Ratio, a Concept, a Code, or a tuple of plain or temporal values, Concepts, or
    * lists of plain values or Concepts. A union of two lists of tuples whose element names differ, one holding a list
    * of Concepts (a not-done resource's `statusReason`) and both a DateTime, is a list of the choice
    * of the two (LANG-CHOICE, LANG-LIST). */
  private[plan] def isMemberType(t: CqlType): Boolean = isResource(t) || isPlain(t) || isTemporal(t) || isConcept(t) || isCode(t) || (t match {
    case _: QuantityType => true
    case RatioType       => true
    case IntervalType(p) => isTemporal(p) || p.isInstanceOf[QuantityType]
    case TupleType(es) => es.nonEmpty && es.forall {
      case (_, ListType(e)) => isPlain(e) || isConcept(e)
      case (_, et)          => isPlain(et) || isTemporal(et) || isConcept(et)
    }
    case _             => false
  })

  /** LANG-CHOICE-RESOURCE: a tagged choice of FHIR resource types only. */
  private[plan] def isResourceChoice(t: CqlType): Boolean = isTaggedChoice(t) && (t match {
    case ChoiceType(ms) => ms.forall(isResource)
    case _              => false
  })

  /** The tag of member type `t`, as the array lowering tags it: `FHIR.<Type>` for a resource, the System type's name
    * otherwise. */
  private[plan] def tagOf(t: CqlType): String = t match {
    case NamedType(n) if isResource(t) => SqlScalarForms.resourceTag(FhirModel.localName(n))
    // A tuple is tagged by its element names.
    case TupleType(es)                 => es.map(_._1).mkString("Tuple<", ",", ">")
    case other                         => other.show
  }

  /** The member types of a tagged choice, one per tag, in tag order, a resource by its local name. A type that is no
    * choice is its own one member. */
  private[plan] def choiceMemberTypes(t: CqlType): Seq[CqlType] = (t match {
    case ChoiceType(ms) => ms
    case other          => Seq(other)
  }).map {
    case m @ NamedType(n) if isResource(m) => NamedType(FhirModel.localName(n))
    case m                                 => m
  }.groupBy(tagOf).map(_._2.head).toSeq.sortBy(tagOf)

  /** The tags of a tagged choice's members, in order. */
  private[plan] def choiceTags(t: CqlType): Seq[String] = choiceMemberTypes(t).map(tagOf)

  /** The member resource types of a choice of resources, by local name, in tag order. */
  private[plan] def choiceMembers(t: CqlType): Seq[String] = choiceMemberTypes(t).collect { case NamedType(n) => n }

  /** A type whose values a define publishes in another form (`ScalarOp.Stored`): a Date or DateTime as its text, and
    * an interval that holds its bounds as given as its bounds as they count (LANG-INTERVAL, [[Intervals]]). */
  private[plan] def published(t: CqlType, iv: Intervals): Boolean = t match {
    // A tagged choice is published when a member is: each member as it is published (CQF renders a member's value).
    case ChoiceType(_) if isTaggedChoice(t) => choiceMemberTypes(t).exists(published(_, iv))
    case IntervalType(p) => iv.asGiven || isTemporal(p)
    case TupleType(es)   => es.exists { case (_, et) => published(et, iv) }
    case ListType(e)     => published(e, iv)
    case other           => isTemporal(other)
  }

  /** A type whose values hold a Date or DateTime. */
  private[plan] def holdsTemporal(t: CqlType): Boolean = t match {
    case IntervalType(p) => isTemporal(p)
    case TupleType(es)   => es.exists { case (_, et) => holdsTemporal(et) }
    case ListType(e)     => holdsTemporal(e)
    case other           => isTemporal(other)
  }

  /** `t` with each Date and DateTime type's precision dropped: a value's precision is in its data. */
  private def canon(t: CqlType): CqlType = t match {
    // A FHIR binding type (a code bound to a value set) is held as its primitive, the data's base value (FHIR R4,
    // Element Definition, Binding; TYPE-FHIR-MODEL).
    case NamedType(n) if FhirModel.isBindingType(n) => FhirModel.primitiveType(n).getOrElse(t)
    case _: DateType     => DateType()
    case _: DateTimeType => DateTimeType()
    case _: TimeType     => TimeType()
    case _: QuantityType => QuantityType()
    case ListType(e)     => ListType(canon(e))
    case IntervalType(p) => IntervalType(canon(p))
    case TupleType(es)   => TupleType(es.map { case (n, et) => n -> canon(et) })
    case other           => other
  }

  /** Two names of one FHIR type (`{http://hl7.org/fhir}Condition` and `Condition`). */
  private[plan] def sameResource(a: CqlType, b: CqlType): Boolean = (a, b) match {
    case (NamedType(x), NamedType(y)) => FhirModel.localName(x) == FhirModel.localName(y)
    case _                            => false
  }

  /** A FHIR resource or element type of the compiler's model, held as a struct. */
  private[plan] def isResource(t: CqlType): Boolean = t match {
    case NamedType(n) => FhirModel.isModeled(n)
    case _            => false
  }

  /** An element type whose values the relational lowering tells apart (`Distinct`, `Union`, `Except`): a scalar, a
    * resource, an interval of plain or temporal points, or a tuple of values none of which is a list. Two intervals are
    * equal when their starts and ends are (HL7 CQL 1.5.3 Reference, Comparison Operators, Equal, LANG-INTERVAL). */
  private[plan] def distinctable(t: CqlType): Boolean = t match {
    // A list field is held as its array, which distinct compares by its elements (a list of Concepts or of values).
    case TupleType(es) => isTuple(t) && es.forall {
      case (_, ListType(e)) => isCodeable(e) || isConcept(e) || isPlain(e)
      case (_, et)          => !et.isInstanceOf[ListType]
    }
    case IntervalType(p) => isPlain(p) || isTemporal(p)
    case other         => isScalar(other) || isResource(other) || isCode(other) || isConcept(other) || isTaggedChoice(other)
  }

  /** A FHIR CodeableConcept, held as the struct it is. A Concept is the CodeableConcept FHIRHelpers' ToConcept keeps. Both
    * are compared by that struct, as the array lowering's distinct does (LANG-LIST). */
  private[plan] def isCodeable(t: CqlType): Boolean = t match {
    case NamedType(n) => FhirModel.localName(n) == "CodeableConcept"
    case _            => false
  }

  /** A value held as a struct: a FHIR type, in the compiler's model or not, or a tuple. */
  private[plan] def isStruct(t: CqlType): Boolean = t match {
    case _: NamedType | _: TupleType => true
    case _                           => false
  }

  /** A member of a list a define publishes: a scalar, a Ratio, an interval, a resource, a tuple, a Code, a Concept or a
    * tagged choice. */
  private def isValueMember(e: CqlType): Boolean =
    isScalar(e) || isRatio(e) || isInterval(e) || e == AnyType || isResource(e) || isTuple(e) || isCode(e) ||
      isConcept(e) || isTaggedChoice(e)

  /** A list of scalars or resources, or a scalar, or a list of lists of those (one level of nesting). */
  private[plan] def isValue(t: CqlType): Boolean = t match {
    case ListType(e) => isValueMember(e) || (e match { case ListType(x) => isValueMember(x); case _ => false })
    // A value of no known type is a null. One resource is its struct, as a row of a list of them is.
    case other       => isScalar(other) || isRatio(other) || isInterval(other) || isResource(other) || isTuple(other) ||
      isCode(other) || isConcept(other) || other == AnyType || isTaggedChoice(other)
  }

  /** The FHIR resource types of the model. */
  private lazy val fhirResources: Set[String] = FhirModel.resourceTypes

  /** FHIRHelpers' conversions of a FHIR primitive to its System value. */
  private val FhirPrimitiveConversions = Set("ToString", "ToBoolean", "ToInteger", "ToDecimal", "ToValue")

  private[plan] def isNumeric(t: CqlType): Boolean = t match {
    case IntegerType | LongType | DecimalType => true
    case _                                    => false
  }
}

/** One planning of `lib`. `timesPlanned` counts the finished plannings of each IR node, for the check that each is
  * one. */
final class Planner(lib: Library) {
  import Planner._

  /** ARCH-TYPE-DIRECTED-LOWER: the IR typer, taking the translator's type of each node that has one. A node the
    * translator gave no type (a property of a `let`) is then typed from its operands' translator types, with no query
    * scope: a `let` typed alone is `Any`, and a typer per scope would type a node once per scope. */
  private val typer = TypeEncoding.typer(TypeEncoding.ctxOf(lib))
    .withRule((e, _) => e.elmResultType.map(TranslatorType.of(_)).filter(_ != AnyType))
  private val planned = new java.util.IdentityHashMap[Expr, Scalar]()
  private val plannedRel = new java.util.IdentityHashMap[Expr, Rel]()
  /** The query binders in scope while a query's clauses are planned: each alias and `let` to its value. */
  private var scope: Map[String, Scalar] = Map.empty
  val timesPlanned = new java.util.IdentityHashMap[Expr, Integer]()
  /** The finished relation plannings of each IR node. A list value has a scalar plan (its array) and a relation plan
    * (its rows), each built once. */
  val relsPlanned = new java.util.IdentityHashMap[Expr, Integer]()

  private val contextNames = lib.contexts.map(_.name).toSet
  private val defines: Seq[ExpressionDef] =
    Schedule.order(lib.statements.collect { case d: ExpressionDef => d }).filterNot(d => contextNames.contains(d.name))
  private val defineNames = defines.map(_.name).toSet
  /** The list defines stored as rows. */
  private val rowsDefines = defines.filter(d => typeOf(d.expression) match {
    case ListType(e) => isResource(e) || isResourceChoice(e)
    case _           => false
  }).map(_.name).toSet

  /** ARCH-PLAN-DAG: the rows define whose rows define `name`'s are. A define that is another rows define
    * (`define "Denominator": "Initial Population"`) has its rows, so its readers read that define's, and a
    * reduction over them is one statement under both. */
  private def rowsSource(name: String): String = defines.find(_.name == name).map(_.expression) match {
    case Some(ExpressionRef(n, None)) if rowsDefines.contains(n) => rowsSource(n)
    case _                                                     => name
  }

  /** ARCH-TYPE-DIRECTED-LOWER: the type define `name`'s plan gives it, for a reader the translator types `Any`. */
  private def plannedType(name: String): CqlType = plannedTypes.getOrElseUpdate(name,
    defines.find(_.name == name).map(define(_) match {
      case ValueDefine(_, v) => v.tpe
      case RowsDefine(_, r)  => ListType(r.elem)
    }).getOrElse(AnyType))
  private val plannedTypes = scala.collection.mutable.HashMap[String, CqlType]()

  lazy val library: LibraryPlan = LibraryPlan(defines.map(named), intervals)

  /** CORE-NO-SILENT-MISLOWER: define `d`'s plan, a refusal naming the define it came from. */
  private def named(d: ExpressionDef): DefinePlan =
    try define(d)
    catch {
      case u: UnsupportedNode if !u.detail.contains(s"define '${d.name}'") =>
        throw UnsupportedNode(u.elmType, s"${u.detail} (in define '${d.name}')")
    }

  /** LANG-INTERVAL: the form this library's intervals take. They hold their bounds as given when the library reads a
    * `low` or `high`, of an interval or of a value the planner reads as one. */
  private lazy val intervals: Intervals = Intervals(asGiven = lib.statements.exists {
    case d: ExpressionDef => readsGivenBound(d.expression)
    case f: FunctionDef   => readsGivenBound(f.body)
    case _                => false
  })

  /** Whether `e` reads an interval's `low` or `high`. An expression is a DAG whose tree can be far larger than it (a
    * `let` read by the lets after it), so each node is visited once. */
  private def readsGivenBound(e: Expr): Boolean = {
    val seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap[Expr, java.lang.Boolean]())
    def go(x: Expr): Boolean = seen.add(x) && (x match {
      // Any `low` or `high`: one the translator types a FHIR Range or a choice is read as an interval's.
      case Property(_, _, path) if path == "low" || path == "high" => true
      case _ => x.children.exists { case c: Expr => go(c); case _ => false }
    })
    go(e)
  }

  private def published(t: CqlType): Boolean = Planner.published(t, intervals)

  /** An interval of type `t`: its bounds as given, `gl` and `gh`, and as they count, `el` and `eh` ([[Intervals]]). */
  private def makeInterval(t: CqlType, gl: Scalar, gh: Scalar, el: Scalar, eh: Scalar): Scalar =
    Op(ScalarOp.MakeInterval, if (intervals.asGiven) Seq(gl, gh, el, eh) else Seq(el, eh), t)

  /** Each define's plan, or the construct that refused it. Every define is planned, so a refusal in one does not stop
    * the rest. */
  def eachDefine: Seq[(String, Either[UnsupportedNode, DefinePlan])] =
    defines.map(d => d.name -> (try Right(define(d)) catch { case u: UnsupportedNode => Left(u) }))

  private def define(d: ExpressionDef): DefinePlan = {
    // A choice the translator types from names the compiler's FHIR model does not hold (a code's value set,
    // `MedicationRequestStatus`) is typed by its plan, as an `Any` is.
    val t = typeOf(d.expression) match {
      case ListType(c: ChoiceType) if !isTaggedChoice(c) && isList(d.expression) => ListType(rel(d.expression).elem)
      // A conditional that builds a choice of plain values is published as its tagged struct.
      case c: ChoiceType if !isTaggedChoice(c) => tagged(scalar(d.expression)).fold(scalar(d.expression).tpe)(_.tpe)
      case other => other
    }
    if (!isValue(t))
      refuse(d.expression, s"define '${d.name}' has type ${t.show}, which the relational lowering does not lower yet")
    t match {
      case ListType(e) if isResource(e) || isResourceChoice(e) => RowsDefine(d.name, rel(d.expression))
      // A define publishes its value in the result encoding (EXEC-CANON-TYPE): a Date or DateTime as its text.
      // A define is published by its planned type, which knows what a translator `Any` holds.
      case ListType(_) =>
        val r = rel(d.expression)
        val nested = r.elem match {
          case ListType(x) if published(x) => publishedLists(r, x)
          case _ if holdsList(r.elem) =>
            Reduce(Reduction.Nest, Rel.Map(r, "$stored", storedValue(Element("$stored", r.elem)), storedOf(r.elem)),
              Nil, ListType(r.elem))
          case _ if published(r.elem) =>
            Reduce(Reduction.Nest, Rel.Map(r, "$stored", Op(ScalarOp.Stored, Seq(Element("$stored", r.elem)), r.elem), r.elem),
              Nil, ListType(r.elem))
          case _ => array(r)
        }
        ValueDefine(d.name, nullSource(d.expression).fold(nested) { list =>
          Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(list), BooleanType), Const(SqlExpr.Null, nested.tpe), nested),
            nested.tpe)
        })
      case _ =>
        val planned = scalar(d.expression)
        val v = coerce(planned, readType(t, planned.tpe), d.expression)
        if (holdsList(v.tpe)) ValueDefine(d.name, storedValue(v))
        else if (published(v.tpe)) ValueDefine(d.name, Op(ScalarOp.Stored, Seq(v), v.tpe)) else ValueDefine(d.name, v)
    }
  }

  /** A list of lists of temporal values in the result encoding (EXEC-CANON-TYPE). Each outer row's inner list is stored
    * element by element and collected back into its own array, read from that row (a correlated reduction, joined on the
    * row's subject and ordinal, as ARCH-PLAN-DAG does for any reduction that reads a row). The outer rows are collected
    * in order. A null inner list is null; an empty one is an empty array. No lambda is written. The rows are typed by
    * their stored form, so every arm of the collection and its empty default have that one SQL type. */
  private def publishedLists(r: Rel, x: CqlType): Scalar = {
    val outer = "$outer"
    val inner = ListType(x)
    val storedInner = ListType(storedOf(x))
    val stored = Reduce(Reduction.Nest, Rel.Map(Rel.Unnest(Element(outer, inner), x), "$stored",
      Op(ScalarOp.Stored, Seq(Element("$stored", x)), x), x), Nil, inner)
    val rowList = Op(ScalarOp.Coalesce, Seq(stored, MakeList(Nil, storedInner)), storedInner)
    val row = Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(Element(outer, inner)), BooleanType),
      Const(SqlExpr.Null, storedInner), rowList), storedInner)
    Reduce(Reduction.Nest, Rel.Map(r, outer, row, storedInner), Nil, ListType(inner))
  }

  /** Whether a value of type `t` holds, inside a tuple, a list whose values a define publishes in another form. */
  private def holdsList(t: CqlType): Boolean = t match {
    case TupleType(es) => es.exists {
      case (_, ListType(x)) => published(x)
      case (_, et)          => holdsList(et)
    }
    case _ => false
  }

  private var nestedBinders = 0
  private def binder(prefix: String): String = { nestedBinders += 1; s"$prefix$nestedBinders" }

  /** EXEC-CANON-TYPE: value `v` in the result encoding, a list inside it too. A list inside a tuple is stored element by
    * element and collected back into its array, read from the row that holds it (a correlated reduction, as
    * [[publishedLists]] reads one), so no lambda is written. A null list is null, and an empty one an empty array. The
    * value is typed by its stored form ([[storedOf]]). */
  private def storedValue(v: Scalar): Scalar = v.tpe match {
    case t @ TupleType(es) if holdsList(t) =>
      val fields = es.map {
        case (n, lt @ ListType(x)) if published(x) =>
          val list = Op(ScalarOp.Field(n), Seq(v), lt)
          val b = binder("$stored")
          val nested = Reduce(Reduction.Nest, Rel.Map(Rel.Unnest(list, x), b, storedValue(Element(b, x)), storedOf(x)),
            Nil, ListType(storedOf(x)))
          val storedList = ListType(storedOf(x))
          Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(list), BooleanType), Const(SqlExpr.Null, storedList),
            Op(ScalarOp.Coalesce, Seq(nested, MakeList(Nil, storedList)), storedList)), storedList): Scalar
        case (n, et) => storedValue(Op(ScalarOp.Field(n), Seq(v), et))
      }
      val st = storedOf(t)
      Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(v), BooleanType), Const(SqlExpr.Null, st),
        Op(ScalarOp.MakeTuple(es.map(_._1)), fields, st)), st)
    case t if published(t) => Op(ScalarOp.Stored, Seq(v), t)
    case _                 => v
  }

  /** EXEC-CANON-TYPE: `v`, a value of type `t` in the result encoding ([[storedValue]]), read as a value of type `t`. A
    * list inside a tuple is read element by element and collected back, as it was stored. */
  private def restoredValue(v: Scalar, t: CqlType): Scalar = t match {
    case TupleType(es) if holdsList(t) =>
      val fields = es.map {
        case (n, lt @ ListType(x)) if published(x) =>
          val list = Op(ScalarOp.Field(n), Seq(v), ListType(storedOf(x)))
          val b = binder("$restored")
          val nested = Reduce(Reduction.Nest, Rel.Map(Rel.Unnest(list, storedOf(x)), b,
            restoredValue(Element(b, storedOf(x)), x), x), Nil, lt)
          Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(list), BooleanType), Const(SqlExpr.Null, lt),
            Op(ScalarOp.Coalesce, Seq(nested, MakeList(Nil, lt)), lt)), lt): Scalar
        case (n, et) => restoredValue(Op(ScalarOp.Field(n), Seq(v), storedOf(et)), et)
      }
      Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(v), BooleanType), Const(SqlExpr.Null, t),
        Op(ScalarOp.MakeTuple(es.map(_._1)), fields, t)), t)
    case _ if published(t) => Op(ScalarOp.Restored, Seq(v), t)
    case _                 => v
  }

  /** EXEC-CANON-TYPE: the type of a value of type `t` in the result encoding, as a CQL type. A Date or DateTime is its
    * text, and an interval is its bounds as they count, `low` and `high`. Its SQL type is the stored type of the
    * compiler's result encoding. A tagged choice has no such type here, so a list of lists of one fails loudly. */
  private def storedOf(t: CqlType): CqlType = t match {
    case _ if isTemporal(t) => StringType
    case IntervalType(p)    => TupleType(Seq("low" -> storedOf(p), "high" -> storedOf(p)))
    case TupleType(es)      => TupleType(es.map { case (n, et) => n -> storedOf(et) })
    case ListType(e)        => ListType(storedOf(e))
    case c: ChoiceType      =>
      throw UnsupportedNode("List", s"a list of lists of ${c.show} values, which the relational lowering does not publish yet")
    case other              => other
  }

  /** ARCH-LIST-NULL-SIDECAR: the array whose null state list `e` takes, where `e` is null exactly when its input is and
    * that input is array-encoded (its null state is the array itself). Interval Operators, Collapse: a null list gives
    * null, where its rows alone would give an empty list. */
  private def nullSource(e: Expr): Option[Scalar] = e match {
    // LANG-QUERY-AGGREGATE: an aggregate from a null start gives it when no row is folded.
    case q: Query if q.aggregate.exists(a => nullStart(a.starting)) && isList(e) => rel(e) match {
      case Rel.Fold(rows, a, _, _, _, true, _) =>
        val folded = Reduce(Reduction.Exists, Rel.Map(rows, a, Const(SqlExpr.bool(true), BooleanType), BooleanType), Nil,
          BooleanType)
        Some(Op(ScalarOp.CaseWhen, Seq(folded, Const(SqlExpr.bool(true), BooleanType),
          Const(SqlExpr.Cast(SqlExpr.Null, "BOOLEAN"), BooleanType)), BooleanType))
      case _ => None
    }
    case Collapse(a, _, _) => rel(a) match { case Rel.Unnest(list, _) => Some(list); case _ => None }
    // LANG-QUERY: a query over one value that is null returns a null list (its one value is the list's source).
    case q: Query if q.sources.size == 1 && q.aggregate.isEmpty && q.sort.isEmpty && q.returnExpr.isDefined &&
        !isList(q.sources.head.expr) && isList(e) && q.where.isEmpty && q.relationships.isEmpty =>
      Some(scalar(q.sources.head.expr))
    // LANG-QUERY: a query over a null list is null.
    case q: Query if q.sources.size == 1 && q.aggregate.isEmpty && isList(q.sources.head.expr) =>
      val src = q.sources.head.expr
      rel(src) match {
        case Rel.Unnest(_: MakeList, _) => None
        case Rel.Unnest(list, _)        => Some(list)
        case _                          => nullSource(src)
      }
    // Interval Operators, Expand: a null list or interval gives null.
    case Expand(src, _, _) => if (isList(src)) rel(src) match {
        case Rel.Unnest(_: MakeList, _) => None
        case Rel.Unnest(list, _)        => Some(list)
        case _                          => nullSource(src)
      } else Some(scalar(src))
    // List Operators, Flatten: a null list gives null.
    case Flatten(a, _) => rel(a) match { case Rel.Unnest(list, _) => Some(list); case _ => None }
    // HL7 CQL 1.5.3 Reference, Conditional Operators: a conditional over lists is null when the branch it takes is.
    case _: If | _: CqlCase if isList(e) =>
      val arms = conditionalArms(e)
      def array(x: Expr): Scalar = rel(x) match {
        case Rel.Unnest(list, _) => list
        case r                   => MakeList(Nil, ListType(r.elem))
      }
      val nullable = arms.exists { case (_, x) => rel(x) match {
        case Rel.Unnest(_: MakeList, _) => false
        case Rel.Unnest(_, _)           => true
        case _                          => false
      } }
      if (!nullable) None
      else Some(Op(ScalarOp.CaseWhen, arms.init.flatMap { case (k, x) => Seq(k, array(x)) } :+ array(arms.last._2),
        ListType(elementOf(e))))
    case _                 => None
  }

  /** ARCH-COND-UNION, HL7 CQL 1.5.3 Reference, Conditional Operators, over lists: each branch with what keeps it, the
    * first condition that is true and none before it. The last branch is the `else`. */
  private def conditionalArms(e: Expr): Seq[(Scalar, Expr)] = {
    val (whens, els) = e match {
      case If(c, t, f)                   => (if (neverTaken(e, c)) Nil else Seq(coerce(scalar(c), BooleanType, c) -> t), f)
      case CqlCase(None, items, f)       => (taken(e, items).map(i => coerce(scalar(i.when), BooleanType, i.when) -> i.thenExpr), f)
      case CqlCase(Some(cmp), items, f)  => (items.map(i => compare(ScalarOp.Equal, e, cmp, i.when) -> i.thenExpr), f)
      case other                         => refuse(other, "a conditional over lists of no known form")
    }
    val isTrue = whens.map { case (c, _) => Op(ScalarOp.IsTrue, Seq(c), BooleanType): Scalar }
    def noneBefore(k: Int): Seq[Scalar] = isTrue.take(k).map(t => Op(ScalarOp.Not, Seq(t), BooleanType))
    whens.indices.map(k => (noneBefore(k) :+ isTrue(k)).reduce(and) -> whens(k)._2) :+
      (noneBefore(whens.size).reduceOption(and).getOrElse(Const(SqlExpr.bool(true), BooleanType)) -> els)
  }

  private def typeOf(e: Expr): CqlType = (e match {
    case _: If | _: CqlCase if intervalOfChoice(e) && narrowedBranchType(e).isDefined => narrowedBranchType(e).get
    case _: If | _: CqlCase if e.elmResultType.isEmpty && ownBranchChoice(e).isDefined => ownBranchChoice(e).get
    case _ => withStringEvidence(asList(canon(e.elmResultType.map(TranslatorType.of(_)).getOrElse(typer(e)))), e)
  }) match {
    // An interval of FHIR Quantities is an interval of System Quantities, as every FHIR Quantity is read (ToQuantity).
    case IntervalType(p @ NamedType(n)) if FhirModel.isModeled(n) && isFhirQuantity(p) => IntervalType(QuantityType())
    case t => t
  }

  /** A conditional the translator gave no type (a conversion it inserts, such as a FHIR choice passed as a choice of
    * System types) is a choice of its branches' types when they do not join. The IR typer joins them with
    * [[CqlType.join]], which gives Any for a mismatch and then takes the next branch's type, so a mismatch would type the
    * conditional as an arbitrary branch. Branches that join keep the typer's type (LANG-CHOICE). */
  private def ownBranchChoice(e: Expr): Option[CqlType] = {
    val branches = branchesOf(e)
    if (branches.exists(isList)) return None
    val ts = branches.map(b => canon(scalar(b).tpe)).filter(_ != AnyType).distinct
    // A join holding an Any (an interval of two point types, say) does not join.
    def hasAny(t: CqlType): Boolean = t match {
      case AnyType                => true
      case IntervalType(p)        => hasAny(p)
      case ListType(x)            => hasAny(x)
      case TupleType(es)          => es.exists { case (_, et) => hasAny(et) }
      case _                      => false
    }
    def joins(a: CqlType, b: CqlType): Boolean = !hasAny(CqlType.join(a, b))
    if (ts.size < 2 || ts.forall(a => ts.forall(b => joins(a, b)))) None
    else Some(ChoiceType(ts))
  }

  /** A bare type name the FHIR model does not hold, such as a QICore value-set code (`MedicationRequestStatus`). The
    * translator types a value of it by that name. Such a name is accepted only with evidence: the value navigates an
    * element that FhirModel reads as String. Any other unknown name keeps its type, and the plan refuses it. */
  private def bareUnknown(t: CqlType): Boolean = t match {
    case NamedType(n) => !FhirModel.isModeled(n) && !n.contains('{') && n != "Code" && n != "Concept" && n != "Any" &&
      n.headOption.exists(_.isUpper)
    case _ => false
  }

  private def withStringEvidence(t: CqlType, e: Expr): CqlType = t match {
    case ListType(x) if bareUnknown(x) => stringEvidence(e, Map.empty).fold(t)(ListType(_))
    case x if bareUnknown(x)           => stringEvidence(e, Map.empty).getOrElse(t)
    case _                             => t
  }

  /** The string element type of `e`, from the FHIR model's type of the element it navigates (`MedicationRequest.status`),
    * through a query alias bound in `aliases` or in the scope being planned, and through a query's return. */
  private def stringEvidence(e: Expr, aliases: Map[String, CqlType]): Option[CqlType] = {
    def aliasType(a: String): Option[CqlType] = aliases.get(a).orElse(scope.get(a).map(_.tpe))
    def elemString(base: CqlType, path: String): Option[CqlType] = base match {
      case NamedType(n) if FhirModel.isModeled(n) => FhirModel.navType(n, path).collect {
        case StringType => StringType
        case ListType(StringType) => StringType
      }
      case _ => None
    }
    e match {
      case Property(Some(src), _, path)  => elemString(typeOf(src), path)
      case Property(None, Some(a), path) => aliasType(a).flatMap(elemString(_, path))
      case q: Query if q.returnExpr.isDefined && q.aggregate.isEmpty =>
        val inner = q.sources.map(src => src.alias -> (typeOf(src.expr) match {
          case ListType(x) => x
          case x           => x
        })).toMap
        stringEvidence(q.returnExpr.get, aliases ++ inner)
      case _ => None
    }
  }

  /** LANG-CHOICE: a choice of lists (a conditional that gives a list of one type or of another) is a list of the
    * choice of their elements' types, one type when they agree. */
  private def asList(t: CqlType): CqlType = t match {
    case ChoiceType(ms) if ms.nonEmpty && ms.forall(_.isInstanceOf[ListType]) =>
      ms.collect { case ListType(x) => canon(x) }.distinct match {
        case Seq(one) => ListType(one)
        case many     => ListType(ChoiceType(many))
      }
    case other => other
  }

  private def refuse(e: Expr, why: String): Nothing =
    throw UnsupportedNode(e.elmType, s"the relational lowering does not lower ${e.elmType}: $why")

  /** The plan of `e`, built once per IR node. */
  def scalar(e: Expr): Scalar = once(planned, timesPlanned, e)(planOnce(e))

  /** The relation of list `e`, built once per IR node. */
  def rel(e: Expr): Rel = once(plannedRel, relsPlanned, e)(relOnce(e))

  private def once[P](memo: java.util.IdentityHashMap[Expr, P], times: java.util.IdentityHashMap[Expr, Integer], e: Expr)(
      build: => P): P = {
    val hit = memo.get(e)
    if (hit != null) hit
    else {
      val p = build
      times.put(e, Integer.valueOf(Option(times.get(e)).map(_.intValue).getOrElse(0) + 1))
      memo.put(e, p)
      p
    }
  }

  /** The element type of list `e`. */
  private def elementOf(e: Expr): CqlType = listTypeOf(e) match {
    case ListType(t) if isScalar(t) || isRatio(t) || isInterval(t) || t == AnyType || isResource(t) || isTuple(t) ||
        isCode(t) || isConcept(t) || isTaggedChoice(t) => t
    // A list of lists (List Operators, Flatten): each element is an array.
    case ListType(t @ ListType(_)) if isElementValue(t) => t
    // HL7 CQL 1.5.3 Reference, Types, Choice; LANG-LIST: a choice of tuples of one set of element names is the tuple whose
    // elements join (a union of `List<Tuple{x: A}>` and `List<Tuple{x: B}>` holds `Tuple{x: Choice<A, B>}`).
    case ListType(c @ ChoiceType(ms)) if ms.nonEmpty && ms.forall(_.isInstanceOf[TupleType]) && !isTaggedChoice(c) &&
        ms.map { case TupleType(es) => es.map(_._1); case _ => Nil }.distinct.size == 1 &&
        (ms.reduceLeft(CqlType.join) match { case TupleType(es) => es.forall(_._2 != AnyType); case _ => false }) =>
      ms.reduceLeft(CqlType.join)
    case t => refuse(e, s"a list of type ${t.show}")
  }

  /** A FHIR Coding. */
  private def isCoding(t: CqlType): Boolean = t match {
    case NamedType(n) => FhirModel.localName(n) == "Coding"
    case _            => false
  }

  /** The type of one element of list `e`. A list the translator types `List<Any>` has its rows' type. */
  private def rowType(e: Expr): CqlType = elementOf(e) match {
    case AnyType => rel(e).elem
    case t       => readType(t, rel(e).elem)
  }

  /** LANG-CHOICE-MODEL: the type of a value the translator types `known` and the plan reads as `planned`. A FHIR
    * Quantity the plan already reads as a System Quantity (a choice's slot `as Quantity`) keeps that type, so each later
    * step reads it as the System value it holds. Any other value takes the translator's type. */
  private def readType(known: CqlType, planned: CqlType): CqlType =
    if (isFhirQuantity(known) && planned.isInstanceOf[QuantityType]) planned else known

  /** ARCH-LIST-NULL-SIDECAR: list `e` as one value, its array, null when `e` is null ([[nullSource]]). */
  private def listValue(e: Expr): Scalar = {
    val a = array(rel(e))
    nullSource(e).fold(a) { src =>
      Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(src), BooleanType), Const(SqlExpr.Null, a.tpe), a), a.tpe)
    }
  }

  /** A list's value as an array: the array a relation unnests, or its rows nested. */
  private def array(r: Rel): Scalar = r match {
    case Rel.Unnest(list, _) => list
    case _                   => Reduce(Reduction.Nest, r, Nil, ListType(r.elem))
  }

  /** A reduction of list `list` to one value per subject. A list that reads an enclosing query's binder is
    * correlated, which is not planned yet. */
  private def reduce(kind: Reduction, e: Expr, list: Expr, tpe: CqlType, args: Scalar*): Scalar = {
    val r = rel(list)
    correlated(e, r)
    Reduce(kind, r, args, tpe)
  }

  private def isList(e: Expr): Boolean = listTypeOf(e).isInstanceOf[ListType]

  /** ARCH-TYPE-DIRECTED-LOWER: the type of `e` where it may be a list. The translator leaves some lists untyped: an
    * element of a query binder whose type it does not carry (`C.bodySite` over a union) and a `let` or alias read in
    * its query. Such a node has the type its plan gives it, from the FHIR model or the value bound to the name. */
  private def listTypeOf(e: Expr): CqlType = typeOf(e) match {
    case AnyType => e match {
      case QueryLetRef(n) => scope.get(n).map(s => canon(s.tpe)).getOrElse(AnyType)
      case AliasRef(n)    => scope.get(n).map(s => canon(s.tpe)).getOrElse(AnyType)
      case _: Property =>
        try scalar(e).tpe match {
          case l: ListType => canon(l)
          case _           => AnyType
        } catch { case _: UnsupportedNode => AnyType }
      case _ => AnyType
    }
    case t => t
  }

  /** LANG-QUERY-LET: each `let` of `lets` bound in turn, each in the scope of those before it. A list is bound as its
    * array, which a read of the `let` as a list unnests. */
  private def bindLets(lets: Seq[LetClause]): Seq[(String, Scalar)] =
    lets.foldLeft(Seq.empty[(String, Scalar)]) { (acc, l) =>
      acc :+ (l.identifier -> within(acc: _*)(if (isList(l.expr)) listValue(l.expr) else scalar(l.expr)))
    }

  /** ARCH-PLAN-DAG: a relation that reads an enclosing query's binders is planned per row of that query (decorrelation
    * into joins, plan section 3.4). Each binder it reads must be a query's row: a value bound by substitution has no
    * free binder. */
  private def correlated(e: Expr, r: Rel): Unit =
    r.free.foreach { b =>
      if (!scope.get(b).exists(_.isInstanceOf[Element])) refuse(e, s"a list that reads $b, which no query row binds")
    }

  /** The relation of list `e`. */
  private def relOnce(e: Expr): Rel = e match {
    case ListExpr(elems) =>
      // LANG-CHOICE: a list the translator types `List<Any>` whose elements are values of two or more plain types
      // (`{ 1, 'a' }`) is a list of the choice of those types. Elements of one type are a list of that type.
      val t = elementOf(e) match {
        case AnyType if elems.nonEmpty && !elems.exists(isList) =>
          elems.map(x => canon(listMember(x).tpe)).filter(_ != AnyType).distinct match {
            case Seq(one)                                    => one
            case many if isTaggedChoice(ChoiceType(many))     => ChoiceType(many)
            case _                                           => AnyType
          }
        case known => known
      }
      Rel.Unnest(MakeList(elems.map(x => if (isList(x)) listValue(x) else coerce(listMember(x), t, x)), ListType(t)), t)
    case ExpressionRef(name, None) if rowsDefines.contains(name) => Rel.Rows(rowsSource(name), elementOf(e))
    // LANG-QUERY-WITH, HL7 CQL 1.5.3 Reference, Type Operators, ToList: a single resource or tuple a related source names
    // is a list of that value, and a null is an empty list. The translator types the name as the value, not as a list.
    case ref @ ExpressionRef(name, None) if defineNames.contains(name) && !isList(ref) &&
        (isResource(typeOf(ref)) || isTuple(typeOf(ref))) =>
      val t = typeOf(ref)
      val one = Rel.Unnest(MakeList(Seq(scalar(ref)), ListType(t)), t)
      Rel.Filter(one, "$toList", Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(Element("$toList", t)), BooleanType)),
        BooleanType))
    case ExpressionRef(name, None) if defineNames.contains(name) =>
      val t = elementOf(e) match {
        case AnyType => plannedType(name) match { case ListType(x) => x; case _ => AnyType }
        case known   => known
      }
      // EXEC-CANON-TYPE: a define's rows that hold a list inside them are read by their stored form, then read again.
      if (holdsList(t)) {
        val st = storedOf(t)
        val b = binder("$read")
        Rel.Map(Rel.Unnest(DefineValue(name, ListType(st)), st), b, restoredValue(Element(b, st), t), t)
      } else Rel.Unnest(DefineValue(name, ListType(t)), t)
    // DATA-RETRIEVER: a retrieve is a scan of its type, filtered by its codes (LANG-TERMINOLOGY) and profile
    // (LANG-RETRIEVE-PROFILE). ARCH-PUSHDOWN: a date range folded into it is the `in` it came from, over the scan's
    // rows. A Period pre-filter adds nothing to the `during` the query keeps, so the scan does not read it.
    case r: Retrieve =>
      r.codes.foreach {
        case ValueSetRef(_, None) | ToList(ValueSetRef(_, None)) | CodeRef(_, None) | ToList(CodeRef(_, None)) => ()
        case other => refuse(r, s"a retrieve filtered by a ${other.elmType}")
      }
      val t = elementOf(e)
      val scan = Rel.Scan(r.copy(dateProperty = None, dateRange = None, datePointConverter = None,
        periodScanFilter = None), t)
      (r.dateProperty, r.dateRange) match {
        case (Some(path), Some(range)) =>
          val read = Op(ScalarOp.FromText, Seq(Op(ScalarOp.Field(path), Seq(Element("$date", t)), StringType)), DateTimeType())
          val point = if (r.datePointConverter.contains("ToDate")) Op(ScalarOp.DateFrom, Seq(read), DateType()) else read
          Rel.Filter(scan, "$date", inInterval(point, scalar(range), None))
        case _ => scan
      }
    case NullExpr() | As(NullExpr(), _, _, _) =>
      val t = elementOf(e)
      Rel.Unnest(Const(SqlExpr.Cast(SqlExpr.Null, s"ARRAY<${sqlTypeOf(t, e)}>"), ListType(t)), t)
    case As(a, _, _, Nil) if isList(a) && elementOf(a) == elementOf(e) => rel(a)
    // A list the translator types a list of Any (`{} as List<String>`) takes the element type of the `as`.
    case As(a, _, _, Nil) if isList(a) && isList(e) => coerceRel(rel(a), elementOf(e), a)
    // LANG-CHOICE-RESOURCE: a list of resources as a list of a choice of resources (a union's arm).
    case As(a, _, _, _) if isList(a) && isList(e) && isTaggedChoice(elementOf(e)) => coerceRel(rel(a), elementOf(e), a)
    case Distinct(a) if distinctable(elementOf(a)) => Rel.Distinct(rel(a))
    // ARCH-COND-UNION: a conditional over lists is its branches' rows, each kept where it is the branch taken.
    case _: If | _: CqlCase if !typeOf(e).isInstanceOf[ChoiceType] =>
      val t = elementOf(e)
      conditionalArms(e).map { case (keep, x) => Rel.Filter(coerceRel(rel(x), t, x), "$branch", keep): Rel }
        .reduceLeft((l, r) => Rel.Concat(l, r, t))
    // HL7 CQL 1.5.3 Reference, List Operators, Union: the distinct elements of both, a null list read as empty. Two
    // resources are equal when they are one resource, and two tuples when each element is equal.
    case Union(a, b) if distinctable(elementOf(e)) =>
      val t = elementOf(e)
      Rel.Distinct(Rel.Concat(coerceRel(rel(a), t, a), coerceRel(rel(b), t, b), t))
    // A union whose elements are not held for equality yet, such as intervals of quantities, fails loudly rather than
    // keeping duplicates (CORE-NO-SILENT-MISLOWER).
    case u @ Union(_, _) => refuse(u, s"a union of lists of ${listTypeOf(u).show}, whose elements are not held for equality yet")
    // HL7 CQL 1.5.3 Reference, Type Operators, ToList: a null gives an empty list, a value a list of it.
    case ToList(a) => listOfOne(coerce(scalar(a), elementOf(e), a))
    case q: Query if q.sources.nonEmpty && q.sources.forall(s => isList(s.expr)) => queryRel(q)
    // LANG-QUERY: a query over one value that returns a list is that list, its `let`s bound over the value (the body
    // of a fluent function on a query row). A null value gives a null list (`nullSource`). A `where` that drops the value
    // is not planned, so the value is one row and there is no `where` or `with`.
    case q: Query if q.sources.size == 1 && q.aggregate.isEmpty && q.sort.isEmpty && q.returnExpr.isDefined &&
        isList(e) =>
      val src = q.sources.head
      val value = scalar(src.expr)
      if (value.tpe.isInstanceOf[ListType]) refuse(e, s"a query over one list-valued value that returns a list")
      if (q.where.isDefined || q.relationships.nonEmpty) refuse(e, "a query over one value with a where, returning a list")
      within(src.alias -> value)(within(bindLets(q.lets): _*)(rel(q.returnExpr.get)))
    // LANG-QUERY-LET: a `let` of a list is the rows of its array.
    case QueryLetRef(_) | AliasRef(_) if isList(e) =>
      scalar(e) match {
        case Reduce(Reduction.Nest, r, Nil, _) => r
        case Op(ScalarOp.CaseWhen, Seq(_, _, Reduce(Reduction.Nest, r, Nil, _)), _) => r
        case s                                 => Rel.Unnest(s, elementOf(e))
      }
    // HL7 CQL 1.5.3 Reference, List Operators, Except: the distinct elements of the first list that are not in the
    // second.
    // List Operators, Intersect: the distinct elements of the first list that are in the second.
    case Intersect(a, b) if isList(e) && distinctable(elementOf(e)) =>
      val t = elementOf(e)
      Rel.Distinct(Rel.Intersect(coerceRel(rel(a), t, a), coerceRel(rel(b), t, b)))
    case Except(a, b) if isList(e) && distinctable(elementOf(e)) =>
      val t = elementOf(e)
      Rel.Distinct(Rel.Except(coerceRel(rel(a), t, a), coerceRel(rel(b), t, b)))
    // List Operators, Flatten: a list of lists (a query that returns a list per row, a flatten of one), each row's
    // list in turn.
    case Flatten(a, _) if isList(a) =>
      val r = rel(a)
      r.elem match {
        case ListType(t) if isElementValue(t) => Rel.Flatten(r, t)
        case other => refuse(e, s"flatten of a list of ${other.show}")
      }
    // HL7 CQL 1.5.3 Reference, Interval Operators, Expand: the points of one interval, or the unit intervals `[p, p]`
    // of the points of a list's intervals, once each and in order, a null interval dropped. Only the cases where the
    // CQL Reference and the CQF reference agree are planned, as under the array lowering: a Date interval with no
    // `per` or `per 1 day`, and an Integer interval with no `per` or `per 1`.
    case Expand(src, per, _) =>
      val (overList, point) = listTypeOf(src) match {
        case ListType(IntervalType(p)) => (true, canon(p))
        case IntervalType(p)           => (false, canon(p))
        case other                     => refuse(e, s"expand of a ${other.show}")
      }
      val date = point match {
        case IntegerType => per match {
          case NullExpr() => false
          case QuantityExpr(n, None | Some("1")) if n == 1 => false
          case _ => refuse(e, "expand of Integer intervals by a per other than 1")
        }
        case _: DateType => per match {
          case NullExpr() => true
          case QuantityExpr(n, Some("day" | "days")) if n == 1 => true
          case _ => refuse(e, "expand of Date intervals by a per other than 1 day")
        }
        case other => refuse(e, s"expand of intervals of ${other.show}")
      }
      val it = IntervalType(point)
      def points(iv: Scalar): Rel = {
        val raw = Op(ScalarOp.ExpandPoints(date), Seq(iv), ListType(if (date) AnyType else IntegerType))
        if (!date) Rel.Unnest(raw, IntegerType)
        else Rel.Map(Rel.Unnest(raw, AnyType), "$day", Op(ScalarOp.DayValue, Seq(Element("$day", AnyType)), point), point)
      }
      if (!overList) points(coerce(scalar(src), it, src))
      else {
        val r = coerceRel(rel(src), it, src)
        val kept = Rel.Filter(r, "$iv", Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(Element("$iv", it)), BooleanType)),
          BooleanType))
        val raw = Rel.Flatten(Rel.Map(kept, "$iv", Op(ScalarOp.ExpandPoints(date), Seq(Element("$iv", it)),
          ListType(if (date) AnyType else IntegerType)), ListType(if (date) AnyType else IntegerType)),
          if (date) AnyType else IntegerType)
        val pts = if (!date) raw
          else Rel.Map(raw, "$day", Op(ScalarOp.DayValue, Seq(Element("$day", AnyType)), point), point)
        val sorted = Rel.Sort(Rel.Distinct(pts), "$point", Seq(SortKey(Element("$point", point), ascending = true)))
        Rel.Map(sorted, "$point", makeInterval(it, Element("$point", point), Element("$point", point), Element("$point", point), Element("$point", point)), it)
      }
    // EVAL-COLLAPSE-ISLANDS: intervals of Integer, Date or DateTime points. A `per` is one unit: a DateTime one from
    // year to second, a Date one day. Any other `per` is refused, as under the array lowering.
    case Collapse(a, per, _) =>
      val point = elementOf(e) match {
        case IntervalType(p) => p
        case other           => refuse(e, s"collapse of a list of ${other.show}")
      }
      val units = Map("year" -> 0, "years" -> 0, "month" -> 1, "months" -> 1, "day" -> 2, "days" -> 2, "hour" -> 3,
        "hours" -> 3, "minute" -> 4, "minutes" -> 4, "second" -> 5, "seconds" -> 5)
      val step = (point, per) match {
        case (IntegerType | _: DateType | _: DateTimeType, NullExpr()) => None
        case (_: DateTimeType, QuantityExpr(n, Some(u))) if n == 1 && units.contains(u) => Some(units(u))
        case (_: DateType, QuantityExpr(n, Some("day" | "days"))) if n == 1 => Some(2)
        case (other, NullExpr()) => refuse(e, s"collapse of intervals of ${other.show}")
        case (other, p) => refuse(e, s"collapse of intervals of ${other.show} per ${p.elmType}")
      }
      Rel.Collapse(rel(a), step)
    // String Operators, Split, at a literal separator.
    case Split(str, Literal(_, Some(sep))) =>
      Rel.Unnest(Op(ScalarOp.Split(sep), Seq(coerce(scalar(str), StringType, str)), ListType(StringType)), StringType)
    // TYPE-FHIR-MODEL: a list element of one FHIR value is its array.
    // LANG-TERMINOLOGY: the codes of a FHIR CodeableConcept (FHIRHelpers' ToConcept keeps its codings), each Coding
    // as the System.Code FHIRHelpers' ToCode makes, one row per coding.
    case p @ Property(_, _, "codes") if conceptBase(p).isDefined =>
      val coding = NamedType("{http://hl7.org/fhir}Coding")
      val base = conceptBase(p).get
      // DATA-MODEL-SUBSET: a CodeableConcept the bound data leaves no coding in has no codings, one row for none.
      val codingsOf: Scalar =
        if (isCodeable(base.tpe) && !ViewSlots.holds("CodeableConcept", "coding"))
          Const(SqlExpr.Cast(SqlExpr.Null, s"ARRAY<${SqlScalarForms.codeSparkType}>"), ListType(coding))
        else Op(ScalarOp.Field("coding"), Seq(base), ListType(coding))
      val codings = Rel.Unnest(codingsOf, coding)
      // A Code of a planner Concept is the Code it was made from; a Code of a FHIR CodeableConcept's coding is FHIR data.
      val codeOf = if (isCodeable(base.tpe)) ScalarOp.FhirCodeOfCoding else ScalarOp.CodeOfCoding
      Rel.Map(codings, "$coding", Op(codeOf, Seq(Element("$coding", coding)), NamedType("Code")), NamedType("Code"))
    // EXEC-CANON-TYPE, TYPE-FHIR-MODEL: a list of FHIR dates or dateTimes read off FHIR data (`Timing.event`) is held as
    // their text, so each element is typed from its text where it is read, as a single one is. A list of FHIR times
    // (`Timing.repeat.timeOfDay`) is not: a date-time parse of a time's text gives null.
    case p: Property if isDateOrDateTime(elementOf(p)) && fhirTextList(scalar(p)) =>
      val t = elementOf(p)
      val Op(o, args, _) = scalar(p)
      Rel.Map(Rel.Unnest(Op(o, args, ListType(StringType)), StringType), "$text",
        Op(ScalarOp.FromText, Seq(Element("$text", StringType)), t), t)
    case p: Property => Rel.Unnest(scalar(p), elementOf(p))
    // HL7 CQL 1.5.3 Reference, Nullological Operators, Coalesce, over lists: the rows of the first list that is not null.
    case c @ Coalesce(_) if isCoalesceOfLists(c) => Rel.Unnest(scalar(c), coalesceElement(c))
    case other => refuse(other, "a list not yet planned")
  }

  /** Whether `s` is a list element read off a FHIR value, which holds a FHIR date or dateTime as its text. A tuple's
    * list holds the values the plan made. */
  private def isDateOrDateTime(t: CqlType): Boolean = t match {
    case _: DateType | _: DateTimeType => true
    case _                             => false
  }

  private def fhirTextList(s: Scalar): Boolean = s match {
    case Op(ScalarOp.Field(_), Seq(src), ListType(_)) => src.tpe match {
      case NamedType(n) => FhirModel.isModeled(n)
      case _            => false
    }
    case _ => false
  }

  /** Whether an element of type `a` is an element of type `b` where a list or a tuple field is typed Any: a list of
    * Any holds the elements of any list, and a tuple's fields must match by name. */
  private def widensTo(a: CqlType, b: CqlType): Boolean = (a, b) match {
    case (TupleType(xs), TupleType(ys)) =>
      xs.map(_._1) == ys.map(_._1) && xs.zip(ys).forall { case ((_, x), (_, y)) => widensTo(x, y) }
    case (ListType(AnyType), ListType(_)) => true
    case (ListType(x), ListType(y))       => widensTo(x, y)
    case _                                => a == b
  }

  /** `r` with elements of type `t`. */
  private def coerceRel(r: Rel, t: CqlType, at: Expr): Rel =
    if (r.elem == t || r.elem == AnyType) r
    else if (isResource(r.elem) && isResource(t) && sameResource(r.elem, t)) r
    // A list the translator types a list of Any, such as `{} as List<String>` in a tuple field, is the list of `t`'s element.
    else if (widensTo(r.elem, t)) r
    // A FHIR CodeableConcept is the Concept FHIRHelpers' ToConcept makes of it, held as the same struct.
    else if (isConcept(t) && isCodeable(r.elem)) r
    // LANG-CHOICE-RESOURCE, LANG-CHOICE: a list of members, or of a choice of some of the members, as a list of the
    // choice.
    else if (isTaggedChoice(t) && (isMemberType(r.elem) || isTaggedChoice(r.elem)) &&
        choiceTags(r.elem).forall(choiceTags(t).contains)) {
      if (choiceTags(r.elem) == choiceTags(t) && isTaggedChoice(r.elem)) r
      else Rel.Map(r, "$choice", Op(ScalarOp.ToChoice(choiceMemberTypes(t)), Seq(Element("$choice", r.elem)), t), t)
    }
    else if (isCode(t) && isCoding(r.elem))
      Rel.Map(r, "$code", Op(ScalarOp.FhirCodeOfCoding, Seq(Element("$code", r.elem)), t), t)
    else if (sameNamesTuples(r.elem, t))
      Rel.Map(r, "$tuple", coerce(Element("$tuple", r.elem), t, at), t)
    else refuse(at, s"a list of ${r.elem.show} where a list of ${t.show} is expected")

  /** LANG-INTERVAL: the query binders whose rows may be read from a stored define. A binder's name is unique within its
    * define (ARCH-RESOLVED-NAMES), so the set needs no scoping. */
  private val storedBinders = scala.collection.mutable.Set.empty[String]

  /** Binder `alias` over the rows of `r`, noted when they may come from a stored define. */
  private def noteRows(alias: String, r: Rel): Unit = if (fromStorage(r)) storedBinders += alias

  /** Whether `s` may be an interval read from a stored define. A define publishes an interval as its bounds as they
    * count (`published`), so its bounds as given are not known once it is read back. */
  private def fromStorage(s: Scalar): Boolean = s match {
    case DefineValue(_, t)                  => published(t)
    case Element(a, _)                      => storedBinders(a)
    case Reduce(_, r, args, _)              => fromStorage(r) || args.exists(fromStorage)
    case Op(ScalarOp.MakeInterval, _, _)    => false
    case NullBoundsGuard(_, _)              => false
    case Op(_, args, _)                     => args.exists(fromStorage)
    case MakeList(es, _)                    => es.exists(fromStorage)
    case _                                  => false
  }

  private def fromStorage(r: Rel): Boolean = r match {
    case Rel.Unnest(l, _)          => fromStorage(l)
    case Rel.Map(in, _, v, _)      => fromStorage(in) || fromStorage(v)
    case Rel.Filter(in, _, _)      => fromStorage(in)
    case Rel.Sort(in, _, _)        => fromStorage(in)
    case Rel.Distinct(in)          => fromStorage(in)
    case Rel.Flatten(in, _)        => fromStorage(in)
    case Rel.Concat(l, rr, _)      => fromStorage(l) || fromStorage(rr)
    case Rel.Except(l, rr)         => fromStorage(l) || fromStorage(rr)
    case Rel.Intersect(l, rr)      => fromStorage(l) || fromStorage(rr)
    case Rel.Product(srcs, _)      => srcs.exists { case (_, x) => fromStorage(x) }
    case Rel.Fold(_, _, _, _, step, _, _) => fromStorage(step)
    case _                         => false
  }

  /** `body` planned with `binds` in scope. */
  private def within[A](binds: (String, Scalar)*)(body: => A): A = {
    val saved = scope
    scope = scope ++ binds
    try body finally scope = saved
  }

  /** LANG-QUERY-WITH: `with` keeps a row when a row of the related list meets `such that`, `without` when none does: a
    * semi-join and an anti-join, as an `exists` per row. */
  private def related(r: RelationshipClause): Scalar = {
    // LANG-QUERY-WITH: a related source that is one value (`with (Min(X)) D`) is the list of that value, a null an empty
    // list (HL7 CQL 1.5.3 Reference, Type Operators, ToList).
    val inner = if (isList(r.expr)) rel(r.expr) else listOfOne(scalar(r.expr))
    noteRows(r.alias, inner)
    val meets = within(r.alias -> Element(r.alias, inner.elem))(coerce(scalar(r.suchThat), BooleanType, r.suchThat))
    val exists: Scalar = Reduce(Reduction.Exists, filter(inner, r.alias, meets), Nil, BooleanType)
    if (r.negated) Op(ScalarOp.Not, Seq(exists), BooleanType) else exists
  }

  /** HL7 CQL 1.5.3 Reference, Type Operators, ToList: the list of value `v`, empty when `v` is null. */
  private def listOfOne(v: Scalar): Rel = {
    val one = Rel.Unnest(MakeList(Seq(v), ListType(v.tpe)), v.tpe)
    Rel.Filter(one, "$toList", Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(Element("$toList", v.tpe)), BooleanType)),
      BooleanType))
  }

  /** The rows of `in` where `pred` holds, `a` bound to each. LANG-REFERENCE-FOLLOW: over a retrieve of a type outside
    * the patient compartment, one conjunct must read the resource's id as a value that does not read `a`, and the
    * rows are found by it ([[Rel.Follow]]). Any other read of such a retrieve is refused: it has no subject to join
    * on. */
  private def filter(in: Rel, a: String, pred: Scalar): Rel = in match {
    case s: Rel.Scan if contextLess(s) =>
      def conjuncts(p: Scalar): Seq[Scalar] = p match {
        case Op(ScalarOp.And, Seq(l, r), _) => conjuncts(l) ++ conjuncts(r)
        case other                          => Seq(other)
      }
      def isId(x: Scalar): Boolean = x match {
        case Op(ScalarOp.Field("id"), Seq(Element(`a`, _)), _) => true
        case Op(ScalarOp.Field("value"), Seq(inner), _)        => isId(inner)
        case _                                                 => false
      }
      val cs = conjuncts(pred)
      val byId = cs.collectFirst {
        case c @ Op(ScalarOp.Equal, Seq(l, r), _) if isId(l) && !r.free.contains(a) => (c, r)
        case c @ Op(ScalarOp.Equal, Seq(l, r), _) if isId(r) && !l.free.contains(a) => (c, l)
      }
      byId match {
        case Some((c, ref)) =>
          val followed = Rel.Follow(s, ref)
          cs.filterNot(_ eq c).reduceOption(and).fold(followed: Rel)(rest => Rel.Filter(followed, a, rest))
        case None => refuse(s.retrieve, s"a retrieve of ${FhirModel.localName(s.retrieve.dataType)}, which belongs to no " +
          "patient, read other than by its id")
      }
    case _ => Rel.Filter(in, a, pred)
  }

  /** A retrieve of a modeled type outside the patient compartment. */
  private def contextLess(s: Rel.Scan): Boolean = {
    val rt = FhirModel.localName(s.retrieve.dataType)
    FhirModel.isModeled(rt) && !FhirModel.isPatientContext(rt)
  }

  /** LANG-QUERY: a query over one list. `where` filters (LANG-QUERY-WHERE), `let` binds values in the alias's scope
    * (LANG-QUERY-LET), `return` maps and, unless `return all`, keeps distinct values, and `sort` orders
    * (LANG-QUERY-SORT). */
  private def queryRel(q: Query): Rel = q.aggregate match {
    case Some(agg) => appendFold(q, agg)
    case None      => plainQueryRel(q)
  }

  /** LANG-QUERY-AGGREGATE: the rows an aggregate clause folds, a query's one list source filtered by its `where` and
    * its relationships, each once when the clause is `distinct` (HL7 CQL 1.5.3 Reference, Query Evaluation, Aggregate).
    * A query with a `return`, a `sort` or `let`s, or of several sources, fails. */
  private def foldRows(q: Query, distinct: Boolean): (QuerySource, Rel) = {
    val src = q.sources match {
      case Seq(s) if isList(s.expr) => s
      case _ => refuse(q, "an aggregate over several sources or over one value")
    }
    if (q.returnExpr.isDefined || q.sort.nonEmpty) refuse(q, "an aggregate with a return or a sort")
    if (q.lets.nonEmpty) refuse(q, "an aggregate over a query with lets")
    val r = rel(q.copy(aggregate = None))
    val rows = if (distinct) Rel.Distinct(r) else r
    noteRows(src.alias, rows)
    (src, rows)
  }

  /** LANG-QUERY-AGGREGATE: whether `start` is an aggregate's null start, written or not. */
  private def nullStart(start: Expr): Boolean = start match {
    case NullExpr()                   => true
    case a: As if a.operand == NullExpr() => true
    case _                            => false
  }

  /** The planning of an aggregate clause's step: a Min or Max of a list literal in it is a fold of its elements
    * (LANG-QUERY-AGGREGATE). */
  private var foldStep = 0
  private def folding[A](body: => A): A = { foldStep += 1; try body finally foldStep -= 1 }

  /** LANG-QUERY-AGGREGATE, HL7 CQL 1.5.3 Reference, Query Evaluation, Aggregate: an aggregate clause whose accumulator
    * is a list, `R union { e }` from a null or empty start, where `e` reads `R` only as `Last(R)`
    * (CumulativeMedicationDuration's rolloutIntervals). Each step adds `e` to the list unless an element equals it
    * (List Operators, Union), so `Last(R)` is the last value added. Any other list accumulator fails. */
  private def appendFold(q: Query, agg: AggregateClause): Rel = {
    val AggregateClause(acc, start, body, distinct) = agg
    val t = elementOf(q)
    val step = body match {
      case Union(QueryLetRef(`acc`), ListExpr(Seq(v))) if nullStart(start) || start == ListExpr(Nil) => v
      case _ => refuse(q, "an aggregate to a list other than R union { e } from a null or empty start")
    }
    // The last element of the list is a binder of the step. `$` is in no CQL identifier, so the name is free.
    val last = acc + "$last"
    val reading = Expr.coerce(step.transformUp { case Last(QueryLetRef(`acc`)) => QueryLetRef(last) })
    if (reading.exists { case QueryLetRef(`acc`) => true; case _ => false })
      refuse(q, "an aggregate whose step reads its list other than as Last")
    if (!isElementValue(t)) refuse(q, s"an aggregate to a list of ${t.show}")
    val (src, rows) = foldRows(q, distinct)
    val value = folding(within(src.alias -> Element(src.alias, rows.elem), last -> Element(last, t)) {
      coerce(scalar(reading), t, step)
    })
    Rel.Fold(rows, src.alias, last, typedNull(t, q), value, append = true, t)
  }

  private def plainQueryRel(q: Query): Rel = {
    // LANG-QUERY-MULTISOURCE: several sources are one relation of tuples of them, each alias an element of the tuple.
    val (input, x, aliases) = q.sources match {
      case Seq(src) =>
        val r = rel(src.expr)
        noteRows(src.alias, r)
        (r, src.alias, Seq(src.alias -> (Element(src.alias, r.elem): Scalar)))
      case srcs =>
        val rels = srcs.map(s => s.alias -> rel(s.expr))
        val t = TupleType(rels.map { case (a, r) => a -> r.elem })
        val row = "$from_" + srcs.map(_.alias).mkString("_")
        rels.foreach { case (_, r) => noteRows(row, r) }
        (Rel.Product(rels, t): Rel, row, (row -> (Element(row, t): Scalar)) +:
          rels.map { case (a, r) => a -> (Op(ScalarOp.Field(a), Seq(Element(row, t)), r.elem): Scalar) })
    }
    within(aliases: _*) {
      val lets = bindLets(q.lets)
      within(lets: _*) {
        // LANG-QUERY-WITH: each `with` and `without` is an exists per row ([[related]]).
        val conditions = q.relationships.map(related) ++ q.where.map(w => coerce(scalar(w), BooleanType, w))
        val filtered = conditions.reduceOption(and).fold(input)(c => filter(input, x, c))
        val returned = q.returnExpr.fold(filtered) { r =>
          // The query's type is the list of what it returns. A return the translator types `Any` has its own type.
          val (t, value) = typeOf(q) match {
            // A return of a list (for `flatten`) is the list's array per row.
            case ListType(ListType(inner)) if isList(r) =>
              (ListType(inner), listValue(r))
            case _ =>
              val v = choiceValue(r, scalar(r))
              val t = typeOf(q) match {
                case ListType(c: ChoiceType) if !isTaggedChoice(c) => v.tpe
                case _ => elementOf(q) match {
                  case AnyType => v.tpe
                  case known   => readType(known, v.tpe)
                }
              }
              (t, coerce(v, t, r))
          }
          val mapped = Rel.Map(filtered, x, value, t)
          if (q.returnDistinct) Rel.Distinct(mapped) else mapped
        }
        if (q.sort.isEmpty) returned
        else {
          // A sort after a return orders the returned values; one without orders the source's elements.
          val b = if (q.returnExpr.isDefined) "$sort" else x
          val self = Element(b, returned.elem)
          val keys = q.sort.map {
            case SortItem(dir, None, None) => SortKey(self, dir == "asc")
            case SortItem(dir, Some(k), None) =>
              SortKey(within("$this" -> self)(coerceSortKey(scalar(k), k)), dir == "asc")
            case SortItem(dir, None, Some(path)) =>
              SortKey(coerceSortKey(sortPath(q, self, path), q), dir == "asc")
            case SortItem(_, _, Some(path)) => refuse(q, s"a sort by the field $path")
          }
          Rel.Sort(returned, b, keys)
        }
      }
    }
  }

  /** LANG-CHOICE, LANG-TERMINOLOGY: element `x` of a list selector as the value of the type the translator gives it. A
    * FHIR Coding FHIRHelpers 4.0.1 ToCode makes a System Code of is that Code, so a list of mixed types holds it as
    * the Code member the CQF reference returns. */
  private def listMember(x: Expr): Scalar = {
    val s = scalar(x)
    if (isCoding(s.tpe) && isCode(canon(typeOf(x)))) coerce(s, NamedType("Code"), x) else s
  }

  private def coerceSortKey(k: Scalar, at: Expr): Scalar =
    if (isScalar(k.tpe) || k.tpe == AnyType) k
    else refuse(at, s"a sort key of type ${k.tpe.show}")

  /** A value of type `a` is one of type `b`: equal, or a tuple whose elements are, an element of `b` typed `Any`
    * taking `a`'s. */
  private def compatible(a: CqlType, b: CqlType): Boolean = (a, b) match {
    case (_, AnyType)                     => true
    case (TupleType(xs), TupleType(ys))   => xs.size == ys.size && xs.zip(ys).forall { case ((n, x), (m, y)) => n == m && compatible(x, y) }
    case (ListType(x), ListType(y))       => compatible(x, y)
    // LANG-CHOICE-RESOURCE: a tagged choice is its members, in any order.
    case _ if isTaggedChoice(a) && isTaggedChoice(b) => choiceTags(a) == choiceTags(b)
    // A FHIR CodeableConcept is the System.Concept FHIRHelpers' ToConcept makes of it.
    case (NamedType(n), c) if isConcept(c) => a == b || FhirModel.localName(n) == "CodeableConcept"
    case _                                => a == b || sameResource(a, b)
  }

  /** `s` as a value of type `to`: a null takes the type, and a value of another type fails. */
  private def coerce(s: Scalar, to: CqlType, at: Expr): Scalar = (s, to) match {
    case (Const(SqlExpr.Null, _), _)            => Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(to, at)), to)
    case _ if s.tpe == to                       => s
    case _ if sameResource(s.tpe, to)           => s
    case _ if compatible(s.tpe, to)             => s
    case _ if widensTo(s.tpe, to)               => s
    case (Const(SqlExpr.Cast(SqlExpr.Null, _), _), _) => Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(to, at)), to)
    case _ if s.tpe == AnyType && isScalar(to)  => s
    // LANG-CHOICE: a member, a tagged choice of some of the members, or a conditional that builds one, as a value of
    // the tagged choice `to`.
    case _ if isTaggedChoice(to) && isChoice(s) && tagged(s).exists(x => choiceTags(x.tpe) == choiceTags(to)) =>
      tagged(s).get
    case _ if sameNamesTuples(s.tpe, to) =>
      val (TupleType(xs), TupleType(ys)) = (s.tpe, to)
      Op(ScalarOp.MakeTuple(ys.map(_._1)), xs.zip(ys).map { case ((n, from), (_, et)) =>
        coerce(Op(ScalarOp.Field(n), Seq(s), from), et, at) }, to)
    case _ if isTaggedChoice(to) && isChoice(s) && tagged(s).exists(x => choiceTags(x.tpe).forall(choiceTags(to).contains)) =>
      Op(ScalarOp.ToChoice(choiceMemberTypes(to)), Seq(tagged(s).get), to)
    // HL7 CQL 1.5.3 Reference, Type Operators, As: a tagged value of some members of `to` is `to`'s member when it has
    // one of them, and null otherwise.
    case _ if isTaggedChoice(to) && isTaggedChoice(s.tpe) && choiceTags(s.tpe).exists(choiceTags(to).contains) =>
      val inTo = choiceMemberTypes(to).map(m => isMember(s, m)).reduce((a, b) => Op(ScalarOp.Or, Seq(a, b), BooleanType))
      Op(ScalarOp.CaseWhen, Seq(inTo, Op(ScalarOp.ToChoice(choiceMemberTypes(to)), Seq(s), to), Const(SqlExpr.Null, to)), to)
    case _ if isTaggedChoice(to) && (isMemberType(s.tpe) || isTaggedChoice(s.tpe)) &&
        choiceTags(s.tpe).forall(choiceTags(to).contains) =>
      Op(ScalarOp.ToChoice(choiceMemberTypes(to)), Seq(s), to)
    // LANG-TERMINOLOGY: a FHIR Coding as a System Code is the Code FHIRHelpers' ToCode makes of it.
    case _ if isCode(to) && isCoding(s.tpe)     => Op(ScalarOp.FhirCodeOfCoding, Seq(s), to)
    case _ => refuse(at, s"a ${s.tpe.show} where a ${to.show} is expected")
  }

  private def sqlTypeOf(t: CqlType, at: Expr): String = t match {
    case BooleanType => "BOOLEAN"
    case IntegerType => "INT"
    case LongType    => "BIGINT"
    case DecimalType => "DECIMAL(28,8)"
    case StringType  => "STRING"
    case AnyType     => "STRING"
    case t if isTemporal(t) => TemporalForms.SqlType
    case _: QuantityType => QuantityForms.SqlType
    case RatioType       => QuantityForms.RatioSqlType
    case IntervalType(p) if isScalar(p) || p.isInstanceOf[QuantityType] =>
      val pt = sqlTypeOf(p, at)
      if (intervals.asGiven) s"STRUCT<low: $pt, high: $pt, start: $pt, end: $pt>" else s"STRUCT<low: $pt, high: $pt>"
    case t if isCode(t) => SqlScalarForms.codeSparkType
    // A System.Concept: its codings, each a Code, and its display text (HL7 CQL 1.5.3 Reference, Types, Concept).
    case t if isConcept(t) => s"STRUCT<coding: ARRAY<${SqlScalarForms.codeSparkType}>, text: STRING>"
    case TupleType(es) if isTuple(t) => es.map { case (n, et) => s"$n: ${sqlTypeOf(et, at)}" }.mkString("STRUCT<", ", ", ">")
    case ListType(e) => s"ARRAY<${sqlTypeOf(e, at)}>"
    case other       => refuse(at, s"a null of type ${other.show}")
  }

  private def op(o: ScalarOp, e: Expr, args: Expr*): Scalar = Op(o, args.map(scalar), typeOf(e))

  /** A comparison or equivalence of two operands of one scalar type, or of two resources of one type. */
  private def compare(o: ScalarOp, e: Expr, a: Expr, b: Expr): Scalar = {
    val (sa, sb) = (scalar(a), scalar(b))
    val t = if (sa.tpe == AnyType) sb.tpe else sa.tpe
    if (isResource(sa.tpe) && isResource(sb.tpe) && sameResource(sa.tpe, sb.tpe)) return resourceCompare(o, e, sa, sb)
    if (!isScalar(t) && t != AnyType && !(isCode(t) && Set[ScalarOp](ScalarOp.Equal, ScalarOp.NotEqual, ScalarOp.Equivalent)(o)))
      refuse(e, s"a comparison of ${t.show} values")
    Op(o, Seq(coerce(sa, t, a), coerce(sb, t, b)), BooleanType)
  }

  /** LANG-EQUIV-RESOURCE: `=`, `!=` and `~` of two resources of one type. A resource is one row of its type's data per id,
    * so two resources are equal, and equivalent, when they have one id (HL7 CQL 1.5.3 Reference, Comparison Operators,
    * Equal and Equivalent: a structured value is equal or equivalent when every element is). Equal of a null operand is
    * null. Equivalent is true of two nulls and false of one. An id is compared as written, case and all. */
  private def resourceCompare(o: ScalarOp, e: Expr, a: Scalar, b: Scalar): Scalar = {
    def id(s: Scalar): Scalar = Op(ScalarOp.Field("id"), Seq(s), StringType)
    def isNull(s: Scalar): Scalar = Op(ScalarOp.IsNull, Seq(s), BooleanType)
    val equal = Op(ScalarOp.Equal, Seq(id(a), id(b)), BooleanType)
    o match {
      case ScalarOp.Equal      => equal
      case ScalarOp.NotEqual   => Op(ScalarOp.Not, Seq(equal), BooleanType)
      case ScalarOp.Equivalent =>
        Op(ScalarOp.CaseWhen, Seq(isNull(a), isNull(b), isNull(b), Const(SqlExpr.bool(false), BooleanType), equal),
          BooleanType)
      case other => refuse(e, s"a comparison $other of ${a.tpe.show} values")
    }
  }

  /** Whether a comparison of `a` and `b` has a Ratio operand, so it compares their parts. */
  private def isRatioPair(a: Expr, b: Expr): Boolean = typeOf(a) == RatioType || typeOf(b) == RatioType

  /** A quantity operand as a System Quantity. */
  private def quantityOf(x: Expr): Scalar = coerce(scalar(x), QuantityType(), x)

  /** The numerator and the denominator of ratio `e`. A null ratio gives null parts. */
  private def ratioParts(e: Expr): (Scalar, Scalar) = e match {
    case RatioExpr(n, d) => (quantityOf(n), quantityOf(d))
    case _ => scalar(e) match {
      case Const(SqlExpr.Null, _) | Const(SqlExpr.Cast(SqlExpr.Null, _), _) =>
        val nul = Const(SqlExpr.Cast(SqlExpr.Null, QuantityForms.SqlType), QuantityType())
        (nul, nul)
      case r =>
        val ratio = coerce(r, RatioType, e)
        (Op(ScalarOp.Field("numerator"), Seq(ratio), QuantityType()), Op(ScalarOp.Field("denominator"), Seq(ratio), QuantityType()))
    }
  }

  /** HL7 CQL 1.5.3 Reference, Comparison Operators, Equal and Equivalent, over Ratios: the numerators and the denominators
    * compare as quantities, and both results are combined by `and` (LANG-3VL). Not Equal is the negation of Equal. */
  private def ratioCompare(o: ScalarOp, a: Expr, b: Expr): Scalar = {
    val ((na, da), (nb, db)) = (ratioParts(a), ratioParts(b))
    Op(ScalarOp.And, Seq(Op(o, Seq(na, nb), BooleanType), Op(o, Seq(da, db), BooleanType)), BooleanType)
  }

  /** FHIR Ratio type, as FHIRHelpers names it. */
  private def isFhirRatio(t: CqlType): Boolean = t match {
    case NamedType(n) => FhirModel.localName(n) == "Ratio"
    case _            => false
  }

  /** A FHIR element `field` of `src` read as a FHIR quantity (FHIRHelpers ToQuantity) at path `read`: null where the
    * bound view leaves the element out, as every row of it is (DATA-MODEL-SUBSET). */
  private def fhirQuantityField(typeName: String, field: String, read: String, src: Scalar): Scalar =
    if (ViewSlots.holds(typeName, field))
      Op(ScalarOp.FhirQuantity, Seq(Op(ScalarOp.Field(read), Seq(src), AnyType)), QuantityType())
    else Const(SqlExpr.Cast(SqlExpr.Null, QuantityForms.SqlType), QuantityType())

  /** A FHIR element `field` of `src` read as a String at path `read`: null where the bound view leaves it out. */
  private def fhirStringField(typeName: String, field: String, read: String, src: Scalar): Scalar =
    if (ViewSlots.holds(typeName, field)) Op(ScalarOp.Field(read), Seq(src), StringType)
    else Const(SqlExpr.Cast(SqlExpr.Null, "STRING"), StringType)

  /** FHIRHelpers 4.0.1, ToRatio: a null FHIR Ratio is null, else the System Ratio of its numerator and denominator, each
    * converted as ToQuantity converts a Quantity. `raw` is the FHIR Ratio. */
  private def fhirRatio(e: Expr, raw: Scalar): Scalar = {
    def part(f: String): Scalar = fhirQuantityField("Ratio", f, f, raw)
    Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(raw), BooleanType), Const(SqlExpr.Cast(SqlExpr.Null,
      sqlTypeOf(RatioType, e)), RatioType), Op(ScalarOp.MakeTuple(Seq("numerator", "denominator")),
      Seq(part("numerator"), part("denominator")), RatioType)), RatioType)
  }

  /** Coalesce `e` over lists: typed a list, or with a list operand. The translator types `Coalesce(null, null, {'a'})` as Any,
    * as its first operand is an untyped null, so the operands decide. */
  private def isCoalesceOfLists(e: Expr): Boolean = isList(e) || (e match {
    case Coalesce(args) => args.exists(isList)
    case _              => false
  })

  /** The element type of Coalesce `e` over lists. The translator may type it a list of Any, as `{}` is, so the type is the
    * first typed list operand's. */
  private def coalesceElement(e: Expr): CqlType = (listTypeOf(e) match {
    case ListType(t) => t
    case _           => AnyType
  }) match {
    case AnyType => e match {
      case Coalesce(args) => args.map(listTypeOf).collectFirst { case ListType(x) if x != AnyType => canon(x) }.getOrElse(AnyType)
      case _              => AnyType
    }
    case t => t
  }

  /** One operand of Coalesce over lists, as an array of the list's element type: a null is a null array and `{}` an
    * empty one, and any other list must already hold that element type. */
  private def listOperand(e: Expr, a: Expr): Scalar = {
    val t = coalesceElement(e)
    val arrayType = s"ARRAY<${sqlTypeOf(t, e)}>"
    a match {
      case NullExpr()   => Const(SqlExpr.Cast(SqlExpr.Null, arrayType), ListType(t))
      case ListExpr(Nil) => Const(SqlExpr.Cast(SqlExpr.Call("array", Nil), arrayType), ListType(t))
      case _ =>
        val v = listValue(a)
        if (v.tpe != ListType(t)) refuse(e, s"a list of ${v.tpe.show} where a list of ${t.show} is expected")
        v
    }
  }

  private def arithmetic(o: ScalarOp, e: Expr, args: Expr*): Scalar = {
    val t = typeOf(e)
    // LANG-QUANTITY: `+`, `-`, `*`, `/`, `mod` and `div` of two quantities, and the negation and absolute value of one.
    if (t.isInstanceOf[QuantityType] && (args.size == 2 && Set[ScalarOp](ScalarOp.Add, ScalarOp.Subtract,
        ScalarOp.Multiply, ScalarOp.Divide, ScalarOp.Modulo, ScalarOp.TruncatedDivide)(o) ||
        args.size == 1 && Set[ScalarOp](ScalarOp.Negate, ScalarOp.Abs)(o)))
      return Op(o, args.map(a => coerce(scalar(a), t, a)), t)
    if (!isNumeric(t)) refuse(e, s"arithmetic giving ${t.show}")
    Op(o, args.map(a => coerce(scalar(a), t, a)), t)
  }

  /** Operator `o` giving a `out`, over `args`, each a value of its type: a null takes the type, and a value of another
    * type fails. */
  private def typed(o: ScalarOp, out: CqlType, args: (Expr, CqlType)*): Scalar =
    Op(o, args.map { case (a, t) => coerce(scalar(a), t, a) }, out)

  /** TYPE-FHIR-MODEL: element `path` of `src`. A FHIR primitive is its value, so its `value` is itself. The element's
    * type is the translator's, else the FHIR model's for the source's type. */
  private def property(e: Expr, src: Scalar, path: String, typed: Boolean = true): Scalar =
    if (isResourceChoice(src.tpe)) memberProperty(e, src, path, typed)
    else if (path.contains('.') && !src.tpe.isInstanceOf[TupleType]) {
      // A dotted path is read one element at a time, so a choice on the way dispatches to its slot.
      val segs = path.split('.')
      property(e, segs.init.foldLeft(src)((s, seg) => step(e, s, seg)), segs.last, typed)
    } else element(e, src, path, typed)

  /** LANG-QUERY-SORT: the sort key `sort by <path>` reads off each element `self`. Its type is the element's, from the
    * FHIR model or the tuple, never the query's, and a FHIR primitive is read as its value. */
  private def sortPath(q: Query, self: Scalar, path: String): Scalar = asSystem(property(q, self, path, typed = false))

  /** `k`, a FHIR primitive read as its System value: a date or dateTime typed from its text (TYPE-FHIR-MODEL). */
  private def asSystem(k: Scalar): Scalar = k.tpe match {
    case NamedType(n) if FhirModel.primitiveType(n).exists(isScalar) =>
      val t = FhirModel.primitiveType(n).get
      if (isTemporal(t)) Op(ScalarOp.FromText, Seq(coerceAny(k, StringType)), t) else coerceAny(k, t)
    case _ => k
  }

  /** LANG-CHOICE-RESOURCE: whether `c`, a value of a tagged choice, is a value of member type `m`. */
  private def isMember(c: Scalar, m: CqlType): Scalar =
    Op(ScalarOp.Equal, Seq(Op(ScalarOp.Field(SystemColumns.Choice), Seq(c), StringType),
      Const(SqlExpr.str(tagOf(m)), StringType)), BooleanType)

  /** LANG-CHOICE-RESOURCE: `c`, a value of a tagged choice, as a value of member type `m`: null when it is another. */
  private def memberValue(c: Scalar, m: CqlType): Scalar =
    Op(ScalarOp.Field(SqlScalarForms.choiceSlotOf(tagOf(m))), Seq(c), m)

  /** LANG-CHOICE-RESOURCE: element `path` of `src`, a value of a choice of resources, read from the member `src` is.
    * A member with no such element gives null. When the members' elements have one type, the element is a value of
    * that type. Otherwise it is a choice built per member ([[ScalarOp.ChoiceCase]]), which `is` and `as` read. */
  private def memberProperty(e: Expr, src: Scalar, path: String, typed: Boolean): Scalar = {
    val head = path.takeWhile(_ != '.')
    val reads = choiceMembers(src.tpe).collect {
      case m if FhirModel.navType(m, head).isDefined || FhirModel.choiceSlots(m, head).nonEmpty =>
        isMember(src, NamedType(m)) -> asSystem(property(e, memberValue(src, NamedType(m)), path, typed = false))
    }
    if (reads.isEmpty) refuse(e, s"the element $path, which no member of ${src.tpe.show} has")
    val expected = if (typed) typeOf(e) else AnyType
    val types = reads.map { case (_, v) => canon(v.tpe) }.distinct
    val t = if (types.size == 1 && types.head != AnyType) types.head else expected
    if (reads.exists { case (_, v) => isChoice(v) } || t == AnyType || t.isInstanceOf[ChoiceType])
      Op(ScalarOp.ChoiceCase, reads.flatMap { case (w, v) => Seq(w, v) } :+ Const(SqlExpr.Null, AnyType), ChoiceType(Nil))
    else Op(ScalarOp.CaseWhen, reads.flatMap { case (w, v) => Seq(w, coerce(v, t, e)) } :+ typedNull(t, e), t)
  }

  /** A null of type `t`. A FHIR type, or a list of one, has no Spark SQL type the plan knows, so its null takes the type
    * of the value beside it (a `CASE` branch): a member of a choice of resources with no `reasonCode` gives a null list
    * of CodeableConcepts beside the member that has one (LANG-CHOICE-RESOURCE). */
  private def typedNull(t: CqlType, at: Expr): Scalar = t match {
    case NamedType(_) if !isCode(t) => Const(SqlExpr.Null, t)
    case ListType(m @ NamedType(_)) if !isCode(m) && !isConcept(m) => Const(SqlExpr.Null, t)
    case _                          => Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(t, at)), t)
  }

  /** Element `seg` of `s` on the way along a dotted path, typed from the FHIR model. An element of a value the plan holds
    * as null (an `as` to a member a row is not) is a null of the element's type, so no field is read off a bare NULL. */
  private def step(e: Expr, s: Scalar, seg: String): Scalar = {
    val read = stepOf(e, s, seg)
    if (heldNull(s)) typedNull(read.tpe, e) else read
  }

  /** Whether the plan holds `s` as null: a null constant, typed or not. */
  private def heldNull(s: Scalar): Boolean = s match {
    case Const(SqlExpr.Null, _) | Const(SqlExpr.Cast(SqlExpr.Null, _), _) => true
    case _                                                                 => false
  }

  /** A null of the codings' struct for a CodeableConcept or Coding the plan holds as null, so the codings it is matched by
    * are typed (DATA-MODEL-SUBSET reads the same struct when the view leaves the codings out). */
  private def codeableHeldNull(s: Scalar): Scalar = s.tpe match {
    case NamedType(_) if isCodeable(s.tpe) && heldNull(s) =>
      Const(SqlExpr.Cast(SqlExpr.Null, s"STRUCT<coding: ARRAY<${SqlScalarForms.codeSparkType}>>"), s.tpe)
    case ListType(t) if isCodeable(t) && heldNull(s) =>
      Const(SqlExpr.Cast(SqlExpr.Null, s"ARRAY<STRUCT<coding: ARRAY<${SqlScalarForms.codeSparkType}>>>"), s.tpe)
    case _ => s
  }

  private def stepOf(e: Expr, s: Scalar, seg: String): Scalar = s.tpe match {
    case t if isResourceChoice(t) => memberProperty(e, s, seg, typed = false)
    case NamedType(n) if FhirModel.isModeled(n) && FhirModel.choiceSlots(n, seg).nonEmpty =>
      Op(ScalarOp.Choice(FhirModel.localName(n), seg), Seq(s), ChoiceType(Nil))
    case _ if isChoice(s) => element(e, s, seg)
    // A typed slot (`valueDateTime`) has its slot's type. EXEC-CANON-TYPE: a FHIR date or dateTime is typed from its
    // text where it is read.
    case NamedType(n) =>
      val t = FhirModel.navType(n, seg).orElse(FhirModel.slotType(n, seg)).getOrElse(AnyType)
      if (isTemporal(t)) Op(ScalarOp.FromText, Seq(Op(ScalarOp.Field(seg), Seq(s), StringType)), t)
      else Op(ScalarOp.Field(seg), Seq(s), t)
    case other => refuse(e, s"the element $seg of a ${other.show}")
  }

  /** Element `path` of `src`. An element of a value the plan holds as null is a null of the element's type ([[step]]). */
  private def element(e: Expr, src: Scalar, path: String, typed: Boolean = true): Scalar = {
    val read = elementRead(e, src, path, typed)
    if (heldNull(src)) typedNull(read.tpe, e) else read
  }

  private def elementRead(e: Expr, src: Scalar, path: String, typed: Boolean): Scalar = src.tpe match {
    // LANG-CHOICE-RESOURCE: a tuple's element read from a tagged choice of tuples, from the member the value is.
    case t if isTaggedChoice(t) && choiceMemberTypes(t).exists(m => m.isInstanceOf[TupleType] && tupleField(m, path).isDefined) =>
      val reads = choiceMemberTypes(t).collect { case m: TupleType if tupleField(m, path).isDefined =>
        Op(ScalarOp.Field(path), Seq(memberValue(src, m)), tupleField(m, path).get) }
      val types = reads.map(_.tpe).distinct
      if (types.size != 1) refuse(e, s"the property $path of a choice of tuples whose $path has types ${types.map(_.show).mkString(", ")}")
      Op(ScalarOp.Coalesce, reads, types.head)
    // HL7 CQL 1.5.3 Reference, Interval Operators (LANG-CHOICE-MODEL): `low` and `high` of a tagged choice with an
    // interval member, a FHIR choice read as a value (`Timing.repeat.bounds[x]`), are those of the member the value
    // is, and null for a member with no bounds (a Quantity or a DateTime).
    case t if isTaggedChoice(t) && (path == "low" || path == "high") && choiceMemberTypes(t).exists(isInterval) =>
      taggedBound(e, src, path)
    // FHIRHelpers 4.0.1, ToConcept: a Concept's display is its CodeableConcept's text, and a CodeableConcept's display
    // read as its Concept's is that text (LANG-TERMINOLOGY).
    case t if isCodeable(t) && path == "display" => fhirStringField("CodeableConcept", "text", "text", src)
    case t if isConcept(t) && path == "display" => Op(ScalarOp.Field("text"), Seq(src), StringType)
    // HL7 CQL 1.5.3 Reference, Types, Concept: the codes of a System.Concept, its coding array of Codes.
    case t if isConcept(t) && path == "codes" => Op(ScalarOp.Field("coding"), Seq(src), ListType(NamedType("Code")))
    case t if isConcept(t) => refuse(e, s"the element $path of a Concept")
    // A System Quantity's value and unit.
    case _: QuantityType if path == "value" => Op(ScalarOp.Field("value"), Seq(src), DecimalType)
    case _: QuantityType if path == "unit"  => Op(ScalarOp.Field("unit"), Seq(src), StringType)
    // A System Ratio's numerator and denominator, each a System Quantity.
    case RatioType if path == "numerator" || path == "denominator" => Op(ScalarOp.Field(path), Seq(src), QuantityType())
    case t if path == "value" && isScalar(t) => src
    case NamedType(n) if FhirModel.isModeled(n) && FhirModel.choiceSlots(n, path).nonEmpty =>
      Op(ScalarOp.Choice(FhirModel.localName(n), path), Seq(src), ChoiceType(Nil))
    // LANG-CHOICE-MODEL: a sub-field of a choice is that field of the one slot whose type has it (`onset.low` is
    // `onsetRange.low`).
    // HL7 CQL 1.5.3 Reference, Interval Operators: `low` and `high` of a choice that may be a Range or a Period read
    // as an interval are the Range's quantities or the Period's start and end. Typed a choice, the read is a choice
    // built per slot, which `as` narrows.
    // A choice with one bounded member, a Period, is read the same way: its start or end, a Period having no Range member.
    case _ if isChoice(src) && (path == "low" || path == "high") && (typed && typeOf(e).isInstanceOf[ChoiceType]) &&
        (bounded(src).size > 1 || bounded(src).forall(_._2 == "Period") && bounded(src).nonEmpty) =>
      slotBound(src, path)
    // HL7 CQL 1.5.3 Reference, Interval Operators (LANG-CHOICE-MODEL): `low` or `high` of a choice whose only bounded
    // member is a Period, typed a DateTime by the translator (`Observation.effective.low`). The Period's start or end,
    // and null for a member with no bounds (a dateTime or an instant), so the read is a DateTime.
    case _ if isChoice(src) && (path == "low" || path == "high") && typed && isTemporal(typeOf(e)) &&
        bounded(src).nonEmpty && bounded(src).forall(_._2 == "Period") =>
      val Op(ScalarOp.Choice(_, _), Seq(res), _) = src
      val t = typeOf(e)
      val bound = if (path == "low") "start" else "end"
      val arms = bounded(src).flatMap { case (slot, _) =>
        val present = Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(Op(ScalarOp.Field(slot), Seq(res), AnyType)), BooleanType)),
          BooleanType)
        Seq(present, Op(ScalarOp.FromText, Seq(fhirStringField("Period", bound, s"$slot.$bound", res)), t))
      }
      Op(ScalarOp.CaseWhen, arms :+ Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(t, e)), t), t)
    // FHIRHelpers 4.0.1, ToValue: a choice's value is the choice itself, so its `value` is the choice.
    case _ if isChoice(src) && path == "value" => src
    // LANG-CHOICE-MODEL: a property of a choice a conditional built is read from the member its branch gives: `low` and
    // `high` of an interval member, and null for a member with no bounds. Any other property is refused, by name.
    case _ if isBuiltChoice(src) && (path == "low" || path == "high") => builtBound(e, src, path)
    case _ if isBuiltChoice(src) => refuse(e, s"the property $path of a choice a conditional builds")
    case _ if isChoice(src) =>
      val Op(ScalarOp.Choice(t, base), Seq(res), _) = src
      val slot = FhirModel.choiceSlotForSubfield(t, base, path).getOrElse(refuse(e, s"the field $path of the choice $t.$base"))
      val ft = FhirModel.elementType(t, slot).getOrElse(refuse(e, s"the slot $slot of $t"))
      Op(ScalarOp.Field(s"$slot.$path"), Seq(res), FhirModel.navType(ft, path).getOrElse(AnyType))
    case NamedType(n) if path == "value" && FhirModel.primitiveType(n).exists(isScalar) =>
      coerceAny(src, FhirModel.primitiveType(n).get)
    case t if isStruct(t) =>
      val modeled = t match {
        case NamedType(n) => path.split('.').foldLeft(Option(NamedType(n): CqlType)) {
          case (Some(NamedType(m)), seg) => FhirModel.navType(m, seg).orElse(FhirModel.slotType(m, seg))
          case _                         => None
        }
        case _ => None
      }
      val tpe = (if (typed) typeOf(e) else AnyType) match {
        case AnyType => modeled.getOrElse(AnyType)
        case known   => known
      }
      // A tuple's element has the type the tuple gives it.
      val elemType = t match {
        case TupleType(es) => es.collectFirst { case (`path`, et) if et != AnyType => et }.getOrElse(tpe)
        case _             => tpe
      }
      // EXEC-CANON-TYPE: a FHIR date or dateTime is typed from its text where it is read.
      if (isTemporal(elemType) && !t.isInstanceOf[TupleType])
        Op(ScalarOp.FromText, Seq(Op(ScalarOp.Field(path), Seq(src), StringType)), elemType)
      else Op(ScalarOp.Field(path), Seq(src), elemType)
    // HL7 CQL 1.5.3 Reference, Interval Operators: `low` and `high` are an interval's bounds as given.
    // A define publishes an interval as its bounds as they count, so the bounds as given of one read back are not
    // known: a closed null bound reads back as the minimum or maximum.
    case IntervalType(_) if (path == "low" || path == "high") && fromStorage(src) =>
      refuse(e, s"the property $path of an interval read from a stored define")
    case IntervalType(p) if path == "low" || path == "high" =>
      if (!intervals.asGiven) throw new IllegalStateException(s"an interval's $path is read, but its library holds no bounds as given")
      Op(ScalarOp.Field(path), Seq(src), p)
    case t => refuse(e, s"the property $path of a ${t.show}")
  }

  /** `s`, read as a value of type `t`. */
  private def coerceAny(s: Scalar, t: CqlType): Scalar = s match {
    case Op(o, args, _)        => Op(o, args, t)
    case Element(a, _)         => Element(a, t)
    case Const(c, _)           => Const(c, t)
    case DefineValue(n, _)     => DefineValue(n, t)
    case Reduce(k, r, args, _) => Reduce(k, r, args, t)
    case other                 => other
  }

  /** `Floor`, `Ceiling` or `Truncate` of a number, giving an Integer. */
  private def toInteger(o: ScalarOp, e: Expr, a: Expr): Scalar = {
    val t = scalar(a).tpe
    if (!isNumeric(t) && t != AnyType) refuse(e, s"${e.elmType} of a ${t.show}")
    Op(o, Seq(coerce(scalar(a), if (t == AnyType) DecimalType else t, a)), IntegerType)
  }

  /** `Predecessor` or `Successor` of an Integer, a Decimal, a Quantity, or a Date, DateTime or Time. HL7 CQL 1.5.3
    * Reference, Arithmetic Operators, Predecessor and Successor: a temporal value steps by its own precision. */
  private def step(o: ScalarOp, e: Expr, a: Expr): Scalar = {
    val t = typeOf(e)
    if (t != IntegerType && t != DecimalType && !t.isInstanceOf[QuantityType] && !isTemporal(t))
      refuse(e, s"${e.elmType} of a ${t.show}")
    val op = if (isTemporal(t)) ScalarOp.TemporalStep(o == ScalarOp.Predecessor) else o
    Op(op, Seq(coerce(scalar(a), t, a)), t)
  }

  /** MinValue and MaxValue of a number or temporal type (HL7 CQL 1.5.3 Reference, Arithmetic Operators, and Date and
    * Time Operators): the least or greatest value of the type. */
  private def typeBound(e: Expr, valueType: String, high: Boolean): Scalar = {
    val t = CqlType.parse(valueType)
    if (isTemporal(t)) extreme(t, high) match {
      case Some(Const(c, _)) => Const(c, typeOf(e))
      case _                 => refuse(e, s"${if (high) "MaxValue" else "MinValue"} of $valueType")
    }
    else Const(SqlScalarForms.numberBound(valueType, min = !high)
      .getOrElse(refuse(e, s"${if (high) "MaxValue" else "MinValue"} of $valueType")), typeOf(e))
  }

  /** LowBoundary and HighBoundary (HL7 CQL 1.5.3 Reference, Arithmetic Operators, and Date and Time Operators): the least
    * (`high` false) or greatest value of `v` at the precision `p`. A null precision of a Decimal means 8 places. A
    * temporal boundary needs a precision, so a null one fails. A Decimal's places must be a literal's, and at most the
    * precision. */
  private def boundary(e: Expr, v: Expr, p: Expr, high: Boolean): Scalar = {
    val count: Option[Int] = p match {
      case Literal(_, Some(raw)) => Some(raw.toIntOption.getOrElse(refuse(e, s"the precision $raw")))
      case NullExpr() | As(NullExpr(), _, _, _) => None
      case _ => refuse(e, "a boundary at a precision that is not a literal")
    }
    typeOf(e) match {
      case DecimalType =>
        val places = count.getOrElse(8)
        if (places < 0 || places > 8) refuse(e, s"a Decimal boundary at $places places, outside 0 to 8")
        // A null takes any precision. A literal's places are its digits after the point.
        val scale: Option[Int] = v match {
          case Literal(_, Some(raw))                => Some(raw.dropWhile(_ != '.').drop(1).count(_.isDigit))
          case NullExpr() | As(NullExpr(), _, _, _) => Some(places)
          case _                                    => None
        }
        scale match {
          case None                    => refuse(e, "a boundary of a Decimal that is not a literal, whose places are not known")
          case Some(sc) if sc > places => refuse(e, s"a boundary of a Decimal with $sc places at $places places")
          case Some(sc)                =>
            // HL7 CQL 1.5.3 Reference, Arithmetic Operators, HighBoundary: the places below the value's are padded with 9s.
            val padding = if (high) BigDecimal(java.math.BigDecimal.ONE.movePointLeft(sc)) -
              BigDecimal(java.math.BigDecimal.ONE.movePointLeft(places)) else BigDecimal(0)
            Op(ScalarOp.DecimalBoundary(padding), Seq(coerce(scalar(v), DecimalType, v)), DecimalType)
        }
      case t if isTemporal(t) =>
        val c = count.getOrElse(refuse(e, "a temporal boundary needs a precision"))
        val time = t.isInstanceOf[TimeType]
        val rank = TemporalForms.rankOfCount(c, time).getOrElse(refuse(e, s"a boundary at the precision $c"))
        if (t.isInstanceOf[DateType] && rank > 2) refuse(e, s"a Date boundary at the precision $c, finer than a day")
        Op(ScalarOp.TemporalBoundary(high, rank), Seq(temporalArg(e, v)), t)
      case other => refuse(e, s"a boundary of a ${other.show}")
    }
  }

  /** The type of conditional `e`. One the translator types `Any` (a coalesce of an extension's `value[x]` slots) has
    * the type its branches agree on, nulls aside. */
  private def conditionalType(e: Expr): CqlType = typeOf(e) match {
    case AnyType =>
      val branches = e match {
        case Coalesce(args) => args
        case _              => branchesOf(e)
      }
      branches.map(b => canon(scalar(b).tpe)).filter(_ != AnyType).distinct match {
        case Seq(t) => t
        case _      => AnyType
      }
    // HL7 CQL 1.5.3 Reference, Types, FHIRHelpers (LANG-CHOICE-MODEL): a FHIR Range, Period or Quantity is read as its
    // System type, the interval of its quantities or its dates, or a Quantity. A conditional the translator types by one
    // is that System type when its branches all give it.
    case t @ NamedType(n) if FhirModel.isModeled(n) && systemOf(t) != t =>
      val branches = branchesOf(e)
      branches.map(b => canon(scalar(b).tpe)).filter(_ != AnyType).distinct match {
        case Seq(one) if one == canon(systemOf(t)) => one
        case _                                     => t
      }
    case t => t
  }

  /** The System type a FHIR Range, Period or Quantity reads as (LANG-CHOICE-MODEL), by the FHIRHelpers conversions; any
    * other type is itself. */
  private def systemOf(t: CqlType): CqlType = t match {
    case NamedType(n) if FhirModel.isModeled(n) && isFhirQuantity(t) => QuantityType()
    case NamedType(n) if FhirModel.isModeled(n) && FhirModel.localName(n) == "Range" => IntervalType(QuantityType())
    case NamedType(n) if FhirModel.isModeled(n) && FhirModel.localName(n) == "Period" => IntervalType(DateTimeType())
    case other => other
  }

  /** The FHIRHelpers conversions of a FHIR element to one System type, which read a choice element by its member. */
  private lazy val ConversionsOfChoice = Set("ToQuantity", "ToDateTime", "ToDate", "ToString", "ToBoolean", "ToInteger",
    "ToDecimal", "ToInterval", "ToRatio", "ToConcept")

  /** HL7 CQL 1.5.3 Reference, Conditional Operators: a branch is taken only where its condition is true, so a branch
    * whose condition the plan holds as false is never taken, and is not planned. An `is` of a value of one known type
    * to another is such a condition (Type Operators, Is): a plain dateTime passed to a helper over a choice is never an
    * `Interval<Quantity>`, so that branch's `choice.low` is never read. A conditional `e` the translator types a choice
    * keeps every branch: its branches are the choice's members ([[choiceCase]]). */
  private def neverTaken(e: Expr, condition: Expr): Boolean =
    !e.elmResultType.exists(t => canon(TranslatorType.of(t)).isInstanceOf[ChoiceType]) &&
      scalar(condition) == Const(SqlExpr.bool(false), BooleanType)

  private val FhirNamespace = "{http://hl7.org/fhir}"

  /** Whether `a` is of a System type: as the translator types it (`{urn:hl7-org:elm-types:r1}DateTime`, an interval or
    * list of one), or, with no type given, as a FHIRHelpers conversion returns it (FHIRHelpers 4.0.1, the To*
    * functions). A FHIR element the plan reads as a System value is not one: its translator type is the FHIR type. */
  private def ofSystemType(a: Expr): Boolean = {
    def system(t: TypeSpecifier): Boolean = t match {
      case TypeSpecifier.Named(n)      => n.startsWith("{urn:hl7-org:elm-types:r1}")
      case TypeSpecifier.IntervalOf(p) => system(p)
      case TypeSpecifier.ListOf(x)     => system(x)
      case _                           => false
    }
    a.elmResultType match {
      case Some(t) => system(t)
      case None    => a match {
        case FunctionRef(fn, Some("FHIRHelpers"), Seq(_), _) => ConversionsOfChoice(fn)
        case _                                               => false
      }
    }
  }

  /** The items of case `e` whose condition may be true ([[neverTaken]]). */
  private def taken(e: Expr, items: Seq[CaseItem]): Seq[CaseItem] = items.filterNot(i => neverTaken(e, i.when))

  /** The branches of conditional `e`, each `then` narrowed by its condition ([[narrowed]]). A branch never taken is
    * left out. */
  private def branchesOf(e: Expr): Seq[Expr] = e match {
    case If(c, t, f)               => (if (neverTaken(e, c)) Nil else Seq(narrowed(c, t))) :+ f
    case CqlCase(None, items, els) => taken(e, items).map(i => narrowed(i.when, i.thenExpr)) :+ els
    case CqlCase(_, items, els)    => items.map(_.thenExpr) :+ els
    case _                         => Nil
  }

  /** Whether the translator types conditional `e` an interval of a choice, which the plan does not hold: an interval's
    * point is one type. */
  private def intervalOfChoice(e: Expr): Boolean = givenType(e) match {
    case IntervalType(ChoiceType(_)) => true
    case _                           => false
  }

  /** The type the translator, or the IR typer where it gave none (a node a pass built), gives `e`. */
  private def givenType(e: Expr): CqlType = canon(e.elmResultType.map(TranslatorType.of(_)).getOrElse(typer(e)))

  /** LANG-CHOICE-MODEL: the one type the narrowed branches of conditional `e` plan to, when it is an interval of a
    * scalar point. A null branch has no type of its own. */
  private def narrowedBranchType(e: Expr): Option[CqlType] =
    branchesOf(e).map(b => canon(scalar(b).tpe)).filter(_ != AnyType).distinct match {
      case Seq(t) if isInterval(t) => Some(t)
      case _                       => None
    }

  /** HL7 CQL 1.5.3 Reference, Type Operators, Is and As, and Conditional Operators: the `then` of a conditional runs
    * only when its condition is true, so where the condition is `x is T` (or a conjunction holding it), `x` there is a
    * T, and `x as T` is the same value. A `then` the translator types an interval of a choice reads `x` as `x as T`:
    * the property of a choice is the choice of its alternatives' properties (`onset.low` of a dateTime, Age, Period,
    * Range or string is a DateTime or a Quantity), and read off the T alone it is one type. Every other `then` is
    * itself, so this changes no plan the conditional had. */
  private lazy val narrowedThen = new java.util.IdentityHashMap[Expr, Expr]()
  private def narrowed(condition: Expr, thenExpr: Expr): Expr = {
    val hit = narrowedThen.get(thenExpr)
    if (hit != null) hit
    else {
      val out = givenType(thenExpr) match {
        case IntervalType(ChoiceType(_)) =>
          def facts(c: Expr): Seq[(Expr, String)] = c match {
            case Is(x, t)  => Seq(x -> t)
            case And(a, b) => facts(a) ++ facts(b)
            case _         => Nil
          }
          facts(condition).foldLeft(thenExpr) { case (acc, (x, t)) => readAs(acc, x, t) }
        case _ => thenExpr
      }
      narrowedThen.put(thenExpr, out)
      out
    }
  }

  /** `e` with each `x` in it read as `x as t`. A node that holds one is rebuilt with no translator type, so the IR typer
    * types it from what it now reads. */
  private def readAs(e: Expr, x: Expr, t: String): Expr = substitute(e, x, As(x, t, strict = false))

  /** `e` with each `x` in it replaced by `by`, each node that held one rebuilt with no translator type. */
  private def substitute(e: Expr, x: Expr, by: Expr): Expr =
    if (e == x) by
    else {
      val kids = e.children
      val next = kids.map { case k: Expr => substitute(k, x, by); case k => k }
      if (next.zip(kids).forall { case (a, b) => a eq b }) e
      else {
        val r = Expr.coerce(e.withNewChildren(next))
        r.elmResultType = None
        r
      }
    }

  /** The branches of a conditional, each as a value of the conditional's type. A Concept branch is the CodeableConcept
    * struct FHIRHelpers' ToConcept keeps, the layout a null Concept takes too (HL7 CQL 1.5.3 Reference, Conditional
    * Operators, If and Case: the value of the branch taken, LANG-TERMINOLOGY). */
  private def branch(e: Expr, b: Expr): Scalar = {
    val t = conditionalType(e)
    if (!isScalar(t) && !isInterval(t) && !isTuple(t) && !isResource(t) && !isCode(t) && !isConcept(t))
      refuse(e, s"a conditional giving ${t.show}")
    coerce(scalar(b), t, b)
  }

  private def planOnce(e: Expr): Scalar = e match {
    case NullExpr()     => Const(SqlExpr.Null, AnyType)
    case l: Literal     =>
      val t = typeOf(l)
      if (!isScalar(t)) refuse(l, s"a ${t.show} literal")
      Const(SqlScalarForms.literal(l), t)

    // LANG-3VL: SQL's three-valued logic is CQL's (EVAL-3VL-VIA-SQL).
    case And(a, b)      => op(ScalarOp.And, e, a, b)
    case Or(a, b)       => op(ScalarOp.Or, e, a, b)
    case Not(a)         => op(ScalarOp.Not, e, a)
    case Xor(a, b)      => op(ScalarOp.Xor, e, a, b)
    case Implies(a, b)  => op(ScalarOp.Implies, e, a, b)
    case IsTrue(a)      => op(ScalarOp.IsTrue, e, a)
    case IsFalse(a)     => op(ScalarOp.IsFalse, e, a)
    // ARCH-LIST-NULL-SIDECAR: a list is null when its array is.
    case IsNull(a) if isList(a) => Op(ScalarOp.IsNull, Seq(listValue(a)), BooleanType)
    // LANG-CHOICE-MODEL: a choice is null when every slot is.
    case IsNull(a) if isChoice(scalar(a)) && scalar(a).isInstanceOf[Op] && scalar(a).asInstanceOf[Op].op == ScalarOp.ChoiceCase =>
      choiceIsNull(scalar(a))
    case IsNull(a) if isChoice(scalar(a)) =>
      val c = scalar(a)
      // A choice none of whose slots the data holds is always null (DATA-MODEL-SUBSET).
      choiceSlots(c).map { case (slot, _) => Op(ScalarOp.IsNull, Seq(slotValue(c, slot)), BooleanType): Scalar }
        .reduceOption(and).getOrElse(Const(SqlExpr.bool(true), BooleanType))
    case IsNull(a)      =>
      val t = scalar(a).tpe
      if (!isScalar(t) && !isInterval(t) && !isStruct(t) && t != AnyType && !isTaggedChoice(t))
        refuse(e, s"a null test of a ${t.show}")
      op(ScalarOp.IsNull, e, a)

    // HL7 CQL 1.5.3 Reference, Comparison Operators, over Ratios: the numerators and the denominators compare as
    // quantities (LANG-QUANTITY).
    case Equal(a, b) if isRatioPair(a, b)      => ratioCompare(ScalarOp.Equal, a, b)
    case NotEqual(a, b) if isRatioPair(a, b)   => Op(ScalarOp.Not, Seq(ratioCompare(ScalarOp.Equal, a, b)), BooleanType)
    case Equivalent(a, b) if isRatioPair(a, b) => ratioCompare(ScalarOp.Equivalent, a, b)
    case Equal(a, b)          => compare(ScalarOp.Equal, e, a, b)
    case NotEqual(a, b)       => compare(ScalarOp.NotEqual, e, a, b)
    // LANG-TERMINOLOGY: a FHIR concept against a concept literal.
    case Equivalent(a, ConceptValue(codes)) => conceptHas(e, a, codes)
    case Equivalent(ConceptValue(codes), b) => conceptHas(e, b, codes)
    case Equivalent(a, b) if isConceptEquivalence(a, b) => conceptOverlap(e, a, b)
    case Equivalent(a, b)     => compare(ScalarOp.Equivalent, e, a, b)
    // HL7 CQL 1.5.3 Reference, Type Operators, ToConcept: a Code is a Concept of that one code. A list of Codes is not
    // a Code, so it fails.
    // HL7 CQL 1.5.3 Reference, Type Operators, ToConcept(List<Code>): a Concept whose codes are the list's codes, with
    // no display.
    case ToConcept(a) if isList(a) =>
      if (!isCode(elementOf(a))) refuse(e, s"ToConcept of a list of ${elementOf(a).show}")
      val codes = listValue(a)
      conceptOf(codes, Const(SqlExpr.Cast(SqlExpr.Null, "STRING"), StringType), codes)
    // ToConcept(Code): the Concept of that one code, with a null display (Reference, Type Operators, ToConcept; CQF).
    case ToConcept(a) =>
      val s = scalar(a)
      if (!isCode(s.tpe)) refuse(e, s"ToConcept of a ${s.tpe.show}")
      singleCoding(s, s.tpe)
    case Less(a, b)           => compare(ScalarOp.Less, e, a, b)
    case Greater(a, b)        => compare(ScalarOp.Greater, e, a, b)
    case LessOrEqual(a, b)    => compare(ScalarOp.LessOrEqual, e, a, b)
    case GreaterOrEqual(a, b) => compare(ScalarOp.GreaterOrEqual, e, a, b)

    // HL7 CQL 1.5.3 Reference, Date and Time Operators, Add and Subtract: a calendar quantity literal.
    case Add(a, QuantityExpr(n, Some(u))) if isTemporal(typeOf(a)) => calendar(e, a, n, u, minus = false)
    case Subtract(a, QuantityExpr(n, Some(u))) if isTemporal(typeOf(a)) => calendar(e, a, n, u, minus = true)
    // A quantity whose unit is known only per row (a FHIR Age).
    case Add(a, b) if isTemporal(typeOf(a)) && typeOf(b).isInstanceOf[QuantityType] => byQuantity(e, a, b, minus = false)
    case Subtract(a, b) if isTemporal(typeOf(a)) && typeOf(b).isInstanceOf[QuantityType] => byQuantity(e, a, b, minus = true)
    case Add(a, b)             => arithmetic(ScalarOp.Add, e, a, b)
    case Subtract(a, b)        => arithmetic(ScalarOp.Subtract, e, a, b)
    case Multiply(a, b)        => arithmetic(ScalarOp.Multiply, e, a, b)
    case Divide(a, b)          => arithmetic(ScalarOp.Divide, e, a, b)
    case Modulo(a, b)          => arithmetic(ScalarOp.Modulo, e, a, b)
    case TruncatedDivide(a, b) => arithmetic(ScalarOp.TruncatedDivide, e, a, b)
    case Negate(a)             => arithmetic(ScalarOp.Negate, e, a)
    case Abs(a)                => arithmetic(ScalarOp.Abs, e, a)

    case Power(a, b)  => arithmetic(ScalarOp.Power, e, a, b)
    case Exp(a)       => arithmetic(ScalarOp.Exp, e, a)
    case Ln(a)        => arithmetic(ScalarOp.Ln, e, a)
    case Log(a, b)    => arithmetic(ScalarOp.Log, e, a, b)
    case Floor(a)     => toInteger(ScalarOp.Floor, e, a)
    case Ceiling(a)   => toInteger(ScalarOp.Ceiling, e, a)
    case Truncate(a)  => toInteger(ScalarOp.Truncate, e, a)
    case Round(a, precision) =>
      val scale = precision match {
        case None                      => 0
        case Some(Literal(_, Some(p))) => p.toInt
        case Some(p)                   => refuse(p, "a Round precision that is not a literal")
      }
      arithmetic(ScalarOp.Round(scale), e, a)
    case Predecessor(a) => step(ScalarOp.Predecessor, e, a)
    case Successor(a)   => step(ScalarOp.Successor, e, a)
    case MinValue(t) => typeBound(e, t, high = false)
    case MaxValue(t) => typeBound(e, t, high = true)
    // HL7 CQL 1.5.3 Reference, Arithmetic Operators, Precision: the number of digits after a Decimal's point. Only a
    // literal's is known.
    case Precision(l @ Literal(_, Some(raw))) if typeOf(l) == DecimalType =>
      Const(SqlExpr.int(raw.dropWhile(_ != '.').drop(1).count(_.isDigit)), IntegerType)
    // HL7 CQL 1.5.3 Reference, Date and Time Operators, Precision: the digit count of a temporal value's precision.
    case Precision(a) if isTemporal(typeOf(a)) =>
      Op(ScalarOp.TemporalPrecision(typeOf(a).isInstanceOf[TimeType]), Seq(temporalArg(e, a)), IntegerType)
    case LowBoundary(v, p)  => boundary(e, v, p, high = false)
    case HighBoundary(v, p) => boundary(e, v, p, high = true)

    // LANG-CHOICE: a conditional giving a choice builds one.
    // A branch never taken is left out ([[neverTaken]]), and a conditional left with no branch but its `else` is that.
    case If(c, _, f) if neverTaken(e, c) => branch(e, f)
    case CqlCase(None, items, els) if taken(e, items).isEmpty => branch(e, els)
    case CqlCase(None, items, els) if typeOf(e).isInstanceOf[ChoiceType] =>
      choiceCase(taken(e, items).map(i => i.when -> i.thenExpr), els)
    case If(c, t, f) if typeOf(e).isInstanceOf[ChoiceType] => choiceCase(Seq(c -> t), f)
    case If(c, t, f) => Op(ScalarOp.CaseWhen, Seq(scalar(c), branch(e, narrowed(c, t)), branch(e, f)), conditionalType(e))
    case CqlCase(None, items, els) =>
      Op(ScalarOp.CaseWhen, taken(e, items).flatMap(i => Seq(scalar(i.when), branch(e, narrowed(i.when, i.thenExpr)))) :+
        branch(e, els), conditionalType(e))
    // HL7 CQL 1.5.3 Reference, Conditional Operators, Case: with a comparand, an item matches when its value equals
    // the comparand.
    case CqlCase(Some(comparand), items, els) =>
      Op(ScalarOp.CaseWhen,
        items.flatMap(i => Seq(compare(ScalarOp.Equal, e, comparand, i.when), branch(e, i.thenExpr))) :+ branch(e, els),
        conditionalType(e))
    // HL7 CQL 1.5.3 Reference, Nullological Operators, Coalesce: one list operand gives its first value that is not
    // null.
    case Coalesce(Seq(a)) if isList(a) => reduce(Reduction.FirstNotNull, e, a, elementOf(a))
    // HL7 CQL 1.5.3 Reference, Nullological Operators, Coalesce, over lists: the first list that is not null, as its
    // array. A null list is not an empty one, so an empty list is kept (LANG-LIST-NULL-STATE).
    case Coalesce(args) if isCoalesceOfLists(e) => Op(ScalarOp.Coalesce, args.map(a => listOperand(e, a)), ListType(coalesceElement(e)))
    case Coalesce(args) if args.forall(a => scalar(a) == Const(SqlExpr.Null, AnyType)) => Const(SqlExpr.Null, AnyType)
    case Coalesce(args) => Op(ScalarOp.Coalesce, args.map(a => branch(e, a)), conditionalType(e))
    // HL7 CQL 1.5.3 Reference, Nullological Operators, Message: the value is its source. The IR holds only the source
    // (`Message`), as the array lowering reads it. CQF raises on a true condition with severity Error. The declared
    // deviation (docs/decisions/relational-lowering.md) raises nothing at run time (LANG-RUNTIME-COND).
    case Message(source) => typeOf(e) match {
      case AnyType => scalar(source)
      case t       => coerce(scalar(source), t, source)
    }

    // LANG-TERMINOLOGY: a code is in a value set when one of its codings is in the set's expansion: the codings as
    // rows, semi-joined to the expansion, then `exists` per row.
    case InValueSet(code, ValueSetRef(n, None), _) =>
      val codings = codingsOf(e, code)
      val coding = NamedType("{http://hl7.org/fhir}Coding")
      val rows = Rel.Unnest(codings, coding)
      val r = Rel.InValueSet(rows, SqlSites.valueSetId(lib, n))
      correlated(e, r)
      Reduce(Reduction.Exists, r, Nil, BooleanType)

    // LANG-STRING: the string operators over String operands. Length of a list is a list operator.
    case Upper(a)         => typed(ScalarOp.Upper, StringType, a -> StringType)
    case Lower(a)         => typed(ScalarOp.Lower, StringType, a -> StringType)
    case Length(a) if typeOf(a) == StringType || typeOf(a) == AnyType =>
      typed(ScalarOp.Length, IntegerType, a -> StringType)
    case StartsWith(a, b) => typed(ScalarOp.StartsWith, BooleanType, a -> StringType, b -> StringType)
    case EndsWith(a, b)   => typed(ScalarOp.EndsWith, BooleanType, a -> StringType, b -> StringType)
    case Substring(s, start, length) =>
      typed(ScalarOp.Substring, StringType, Seq(s -> StringType, start -> IntegerType) ++ length.map(_ -> IntegerType): _*)
    case PositionOf(p, s) => typed(ScalarOp.PositionOf, IntegerType, p -> StringType, s -> StringType)
    case Concatenate(ps)  => typed(ScalarOp.Concatenate, StringType, ps.map(_ -> StringType): _*)

    case Convert(a, _) if isTemporal(typeOf(e)) => temporalOf(e, a)
    case ToDateTimeExpr(a) => temporalOf(e, a)
    // HL7 CQL 1.5.3 Reference, Type Operators, ToQuantity: an Integer or a Decimal is that number in unit '1'.
    case Convert(a, to) if typeOf(e).isInstanceOf[QuantityType] && Set[CqlType](IntegerType, DecimalType)(scalar(a).tpe) =>
      Op(ScalarOp.Convert(to), Seq(scalar(a)), typeOf(e))
    case Convert(a, to) =>
      val (from, t) = (scalar(a).tpe, typeOf(e))
      if (!isPlain(t) || !(isPlain(from) || from == AnyType)) refuse(e, s"a conversion from ${from.show} to ${t.show}")
      Op(ScalarOp.Convert(to), Seq(scalar(a)), t)
    // LANG-CHOICE-MODEL: FHIRHelpers' ToValue of a choice element is the choice, and `is` and `as` read its slots.
    case FunctionRef("ToValue", Some("FHIRHelpers"), Seq(a), _) if isChoice(scalar(a)) => scalar(a)
    // FHIRHelpers 4.0.1, the To* conversions: a profile that fixes a choice element to one type (US Core's body height
    // `value`, a Quantity) has the translator convert the element itself. The element is a choice in the FHIR model, so
    // the conversion reads its member of that type, as `as` does, and converts it. Another member is null.
    case FunctionRef(fn, Some("FHIRHelpers"), Seq(a), _) if ConversionsOfChoice(fn) && isChoice(scalar(a)) =>
      choiceAs(e, scalar(a), typeOf(e))
    // FHIRHelpers 4.0.1 ToValue gives a slot of a type it converts as its System value (a CodeableConcept as a Concept), so
    // no value it gives is of that FHIR type, as CQF's class test reads it. A slot of a type it keeps (a Reference) is.
    case Is(FunctionRef("ToValue", Some("FHIRHelpers"), Seq(_), _), t) if t.startsWith(FhirNamespace) &&
        toValueConverts(e, FhirModel.localName(t)) => Const(SqlExpr.bool(false), BooleanType)
    case Is(a, t) if isChoice(scalar(a)) => choiceIs(e, scalar(a), CqlType.parse(t))
    case As(a, _, _, ms) if isChoice(scalar(a)) => if (ms.nonEmpty) scalar(a) else choiceAs(e, scalar(a), typeOf(e))
    // HL7 CQL 1.5.3 Reference, Type Operators, Is and As, over a tagged choice (LANG-CHOICE-RESOURCE): its tag names
    // the member it is. A null is of no type, and `as` a type that is no member is null.
    case Is(a, t) if isTaggedChoice(scalar(a).tpe) =>
      val c = scalar(a)
      choiceMemberTypes(canon(CqlType.parse(t))).headOption.filter(m => choiceTags(c.tpe).contains(tagOf(m))) match {
        case Some(m) => Op(ScalarOp.Coalesce, Seq(isMember(c, m), Const(SqlExpr.bool(false), BooleanType)), BooleanType)
        case None    => Const(SqlExpr.bool(false), BooleanType)
      }
    case As(_, _, _, _) if isTiming(typeOf(e)) => refuse(e, "a Timing value, which no FHIRHelpers form converts")
    case As(a, _, _, Nil) if isTaggedChoice(scalar(a).tpe) && isMemberType(canon(typeOf(e))) =>
      val c = scalar(a)
      choiceMemberTypes(typeOf(e)).headOption.filter(m => choiceTags(c.tpe).contains(tagOf(m))).map(memberValue(c, _))
        .getOrElse(typedNull(typeOf(e), e))
    // HL7 CQL 1.5.3 Reference, Type Operators, Is and As, at a FHIR type that binds a primitive to a value set
    // (`E.status is FHIR.EncounterStatus`): data holds the base primitive (`code`), so no value is of the type, as the
    // CQF reference and the array lowering read it.
    case Is(a, t) if FhirModel.isBindingType(t) && !isChoice(scalar(a)) && !isTaggedChoice(scalar(a).tpe) =>
      Const(SqlExpr.bool(false), BooleanType)
    case As(a, t, _, Nil) if FhirModel.isBindingType(t) && !isChoice(scalar(a)) && !isTaggedChoice(scalar(a).tpe) =>
      typedNull(typeOf(e), e)
    // Type Operators, Is, over a value whose type is known when it is planned: a value of the type that is not null.
    case Is(a, t) if staticType(scalar(a).tpe) && staticType(canon(CqlType.parse(t))) =>
      val (s, to) = (scalar(a), canon(CqlType.parse(t)))
      if (canon(s.tpe) == to || sameResource(s.tpe, to))
        Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(s), BooleanType)), BooleanType)
      else Const(SqlExpr.bool(false), BooleanType)
    // Type Operators, Is, of a value of a System type to a FHIR type: false. A System value is no instance of a FHIR
    // type, as CQF's class test reads it: `FHIRHelpers.ToDateTime(R.authoredOn) is FHIR.Timing` is false for every
    // value. The System type is the translator's or a FHIRHelpers conversion's, not the plan's reading of an element.
    case Is(a, t) if t.startsWith(FhirNamespace) && ofSystemType(a) && !isChoice(scalar(a)) &&
        !isTaggedChoice(scalar(a).tpe) => Const(SqlExpr.bool(false), BooleanType)
    // Type Operators, Is, of a value the plan holds as a System value (a DateTime, an interval) to a FHIR complex datatype
    // (a Timing): false, whatever the translator typed the operand, since no System value is of a FHIR complex type. A
    // helper's `choice is Timing` folds so where its argument is bound.
    case Is(a, t) if t.startsWith(FhirNamespace) && isComplexFhir(t) && !isChoice(scalar(a)) &&
        !isTaggedChoice(scalar(a).tpe) && staticType(scalar(a).tpe) && !isResource(scalar(a).tpe) =>
      Const(SqlExpr.bool(false), BooleanType)
    // Type Operators, As, of a value of another known type: null. A FHIR Quantity is read as its System Quantity, so an
    // `as` to a FHIR Quantity of a DateTime is null (LANG-CHOICE-MODEL).
    case As(a, _, _, Nil) if staticType(scalar(a).tpe) && staticType(systemOf(typeOf(e))) &&
        canon(scalar(a).tpe) != systemOf(typeOf(e)) && !sameResource(scalar(a).tpe, systemOf(typeOf(e))) &&
        !(isNumeric(scalar(a).tpe) && isNumeric(systemOf(typeOf(e)))) => typedNull(systemOf(typeOf(e)), e)
    // An `As` to a choice type makes a member of a choice: the value keeps its own type (LANG-CHOICE).
    case As(a, _, _, ms) if ms.nonEmpty => scalar(a)
    // LANG-TERMINOLOGY: FHIRHelpers' ToConcept and ToCode keep a FHIR value's codings, which is all a null test, a
    // membership or an equivalence with a concept literal reads. A Concept or Code define is not planned yet.
    case FunctionRef("ToConcept" | "ToCode", Some("FHIRHelpers"), Seq(a), _) if isCoded(scalar(a).tpe) => scalar(a)
    // HL7 CQL 1.5.3 Reference, Quantity Operators, ConvertQuantity (LANG-QUANTITY).
    case ConvertQuantity(a, unit) =>
      Op(ScalarOp.ConvertUnit(unit), Seq(coerce(scalar(a), QuantityType(), a)), QuantityType())
    // FHIRHelpers 4.0.1, ToQuantity of a FHIR Quantity, and an `As` to Quantity of one.
    case FunctionRef("ToQuantity", Some("FHIRHelpers"), Seq(a), _) if isFhirQuantity(scalar(a).tpe) =>
      Op(ScalarOp.FhirQuantity, Seq(scalar(a)), QuantityType())
    // FHIRHelpers 4.0.1, ToQuantity of a value already read as a System Quantity (a choice `as FHIR.Quantity`) is it.
    case FunctionRef("ToQuantity", Some("FHIRHelpers"), Seq(a), _) if scalar(a).tpe.isInstanceOf[QuantityType] => scalar(a)
    // FHIRHelpers 4.0.1, ToRatio of a FHIR Ratio: null for a null Ratio, else its numerator and denominator as ToQuantity
    // makes them.
    case FunctionRef("ToRatio", Some("FHIRHelpers"), Seq(a), _) if isFhirRatio(scalar(a).tpe) => fhirRatio(e, scalar(a))
    case As(a, _, _, Nil) if typeOf(e).isInstanceOf[QuantityType] && isFhirQuantity(scalar(a).tpe) =>
      Op(ScalarOp.FhirQuantity, Seq(scalar(a)), QuantityType())
    // An `As` to a FHIR Quantity of a value already read as a System Quantity (a choice slot, LANG-CHOICE-MODEL) is
    // it, as FHIRHelpers' ToQuantity of one is.
    case As(a, _, _, Nil) if isFhirQuantity(typeOf(e)) && scalar(a).tpe.isInstanceOf[QuantityType] => scalar(a)
    // An `As` to a scalar or interval type keeps a value of that type and types a null.
    // HL7 CQL 1.5.3 Reference, Types, Concept (FHIRHelpers ToConcept): a CodeableConcept is the Concept of its codings. Both
    // have the one layout (`coding` of Codings, then `text`), so the value is the same.
    // A FHIR Range or Period `as` is the System interval it reads as (LANG-CHOICE-MODEL).
    case As(n: NullExpr, _, _, Nil) => coerce(scalar(n), systemOf(typeOf(e)), n)
    case As(a, _, _, Nil) if systemOf(typeOf(e)) != typeOf(e) && isInterval(systemOf(typeOf(e))) && isInterval(scalar(a).tpe) =>
      coerce(scalar(a), systemOf(typeOf(e)), a)
    case As(a, _, _, Nil) if isConcept(canon(typeOf(e))) && isCodeableConcept(scalar(a).tpe) => coerceAny(scalar(a), typeOf(e))
    case As(a, _, _, Nil) if isScalar(typeOf(e)) || isInterval(typeOf(e)) || isCode(typeOf(e)) => coerce(scalar(a), typeOf(e), a)
    // A Ratio `as` a Ratio, or a null as one: a null is a null Ratio.
    case As(a, _, _, Nil) if typeOf(e) == RatioType => coerce(scalar(a), RatioType, a)

    case ExpressionRef(name, None) if defineNames.contains(name) && !isList(e) =>
      val t = typeOf(e) match {
        case AnyType => plannedType(name)
        // LANG-CHOICE-MODEL: only a FHIR Quantity can be read as another type than the translator's.
        case known if isFhirQuantity(known) => readType(known, plannedType(name))
        case known => known
      }
      // EXEC-CANON-TYPE: a define that holds a list inside it is read by its stored form, then read again.
      if (holdsList(t)) restoredValue(DefineValue(name, storedOf(t)), t) else DefineValue(name, t)
    case ExpressionRef(name, None) if contextNames.contains(name) => Context(name, typeOf(e))
    // TYPE-FHIR-MODEL: a FHIR primitive is its value, so its `value` is itself, and FHIRHelpers' conversion of one
    // to a System type reads it as it is.
    case FunctionRef(fn, Some("FHIRHelpers"), Seq(a), _) if FhirPrimitiveConversions.contains(fn) && isScalar(scalar(a).tpe) =>
      scalar(a)
    // An argument the FHIR model does not type (`Extension.url`, an attribute) is the FHIR primitive the function's
    // signature names.
    case FunctionRef(fn, Some("FHIRHelpers"), Seq(a), Seq(TypeSpecifier.Named(n))) if FhirPrimitiveConversions.contains(fn) &&
        scalar(a).tpe == AnyType && FhirModel.primitiveType(n).exists(isScalar) =>
      asSystem(coerceAny(scalar(a), NamedType(n)))
    case FunctionRef("ToDateTime" | "ToDate", Some("FHIRHelpers"), Seq(a), _) if isTemporal(scalar(a).tpe) =>
      coerce(scalar(a), typeOf(e), a)
    case Property(Some(src), _, path) => property(e, scalar(src), path)
    case Property(None, Some(alias), path) =>
      property(e, scope.getOrElse(alias, refuse(e, s"the alias $alias outside the query that binds it")), path)
    case AliasRef(name)    => scope.getOrElse(name, refuse(e, s"the alias $name outside the query that binds it"))
    case QueryLetRef(name) => scope.getOrElse(name, refuse(e, s"the let $name outside the query that binds it"))

    // LANG-LIST: list operators that give one value. HL7 CQL 1.5.3 Reference, List Operators.
    case Exists(a)       => reduce(Reduction.Exists, e, a, BooleanType)
    case Count(a)        => reduce(Reduction.Count, e, a, IntegerType)
    case First(a)        => reduce(Reduction.First, e, a, rowType(a))
    // EMIT-SQL-NO-REGEX: the last part of a Split is the text after the last separator, with no list built.
    case Last(Split(str, Literal(_, Some(sep)))) if SqlScalarForms.lastPartIsSubstringIndex(sep) =>
      Op(ScalarOp.LastPart(sep), Seq(coerce(scalar(str), StringType, str)), StringType)
    case Last(a)         => reduce(Reduction.Last, e, a, rowType(a))
    case SingletonFrom(a) => reduce(Reduction.Singleton, e, a, rowType(a))
    case Indexer(a, i) if isList(a) => reduce(Reduction.At, e, a, rowType(a), coerce(scalar(i), IntegerType, i))
    case In(x, a) if isList(a) =>
      if (published(elementOf(a)) || elementOf(a).isInstanceOf[QuantityType] || isTaggedChoice(elementOf(a)))
        refuse(e, s"In over a list of ${elementOf(a).show}")
      reduce(Reduction.Contains, e, a, BooleanType, coerce(scalar(x), elementOf(a), x))
    // LANG-QUERY-AGGREGATE, HL7 CQL 1.5.3 Reference, Aggregate Functions, Min and Max: in an aggregate clause's step, the
    // Min or Max of a list literal is CQF's left fold over its elements, written out: a null keeps the running value, a
    // first value replaces null, and a value replaces the running one only when it is certainly greater (less, for Min).
    // A recursive step has no rows to reduce.
    case AggregateFunction(op @ (AggregateOp.Min | AggregateOp.Max), ListExpr(elems))
        if foldStep > 0 && elems.nonEmpty && isScalar(typeOf(e)) =>
      val t = typeOf(e)
      val wins = if (op == AggregateOp.Max) ScalarOp.Greater else ScalarOp.Less
      elems.map(x => coerce(scalar(x), t, x)).reduceLeft { (m, x) =>
        Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(x), BooleanType), m, Op(ScalarOp.IsNull, Seq(m), BooleanType), x,
          Op(ScalarOp.IsTrue, Seq(pointCompare(wins, None)(x, m)), BooleanType), x, m), t)
      }
    case AggregateFunction(op, a) =>
      val kind = op match {
        case AggregateOp.Sum     => Reduction.Sum
        case AggregateOp.Min     => Reduction.Min
        case AggregateOp.Max     => Reduction.Max
        case AggregateOp.Avg     => Reduction.Avg
        case AggregateOp.AllTrue => Reduction.AllTrue
        case AggregateOp.AnyTrue => Reduction.AnyTrue
        case AggregateOp.Median  => Reduction.Median
        case AggregateOp.Mode    => Reduction.Mode
        case AggregateOp.Variance => Reduction.Variance
        case AggregateOp.StdDev  => Reduction.StdDev
        case AggregateOp.PopulationVariance => Reduction.PopulationVariance
        case AggregateOp.PopulationStdDev   => Reduction.PopulationStdDev
        case AggregateOp.Product => Reduction.Product
        case AggregateOp.GeometricMean => Reduction.GeometricMean
      }
      val t = typeOf(e)
      // LANG-AGGREGATE-FUNCTIONS: the aggregates of quantities that give a quantity.
      val ofQuantities = elementOf(a).isInstanceOf[QuantityType] && t.isInstanceOf[QuantityType] &&
        Set[Reduction](Reduction.Sum, Reduction.Min, Reduction.Max, Reduction.Avg, Reduction.Median, Reduction.Variance,
          Reduction.StdDev, Reduction.PopulationVariance, Reduction.PopulationStdDev)(kind)
      if (!ofQuantities && (!isScalar(t) || t.isInstanceOf[QuantityType] || elementOf(a).isInstanceOf[QuantityType]))
        refuse(e, s"${op.elmType} giving ${t.show}")
      reduce(kind, e, a, t)

    // LANG-QUERY-AGGREGATE, HL7 CQL 1.5.3 Reference, Query Evaluation, Aggregate: `aggregate R starting s: e` sets `R` to
    // `s` (null when no start is given), then to `e` for each row in order, and gives the last `R`: `s` with no rows.
    case q @ Query(_, _, _, _, _, Some(AggregateClause(acc, start, body, distinct)), _, _) if !isList(e) =>
      val (src, rows) = foldRows(q, distinct)
      val t = typeOf(e)
      def readsAcc(x: Expr): Boolean = x.exists { case QueryLetRef(`acc`) => true; case _ => false }
      val runningSum = body match {
        case Add(QueryLetRef(`acc`), x) if !readsAcc(x) => Some(x)
        case Add(x, QueryLetRef(`acc`)) if !readsAcc(x) => Some(x)
        case _ => None
      }
      runningSum.filter(_ => isNumeric(t)) match {
        // A running sum of Integers, Longs or Decimals: addition is exact and order does not change it, so the fold is
        // `s` plus the sum of `e` over the rows, and null when any `e` is null (`R + null` is null, and stays null).
        case Some(step) =>
          val each = Rel.Map(rows, src.alias, within(src.alias -> Element(src.alias, rows.elem))(coerce(scalar(step), t, step)), t)
          val anyNull = Reduce(Reduction.Exists, Rel.Map(Rel.Filter(each, "$fold", Op(ScalarOp.IsNull, Seq(Element("$fold", t)),
            BooleanType)), "$fold", Const(SqlExpr.bool(true), BooleanType), BooleanType), Nil, BooleanType)
          val zero = Const(if (t == DecimalType) SqlExpr.Cast(SqlExpr.int(0), "DECIMAL(28,8)") else SqlExpr.int(0), t)
          val total = Op(ScalarOp.Add, Seq(coerce(scalar(start), t, start),
            Op(ScalarOp.Coalesce, Seq(Reduce(Reduction.Sum, each, Nil, t), zero), t)), t)
          Op(ScalarOp.CaseWhen, Seq(anyNull, typedNull(t, e), total), t)
        // Any other fold is a recursive step per row (`Rel.Fold`), each row's running value the element `v` of a tuple,
        // so a running value that is null is still a row. No row gives the start.
        case None =>
          if (!isScalar(t) && !isInterval(t) && !isTuple(t)) refuse(e, s"an aggregate to ${t.show}")
          val first = coerce(scalar(start), t, start)
          val step = folding(within(src.alias -> Element(src.alias, rows.elem), acc -> Element(acc, t)) {
            coerce(scalar(body), t, body)
          })
          val row = TupleType(Seq("v" -> t))
          val last = Reduce(Reduction.Last, Rel.Fold(rows, src.alias, acc, first, step, append = false, row), Nil, row)
          Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(last), BooleanType), first,
            Op(ScalarOp.Field("v"), Seq(last), t)), t)
      }
    // LANG-QUERY: a query over one value is that value, null when the value is null or `where` drops it.
    // LANG-QUERY-MULTISOURCE: a query whose sources are all single values is one value, with every alias in scope.
    // CQL Developer's Guide, Non-Retrieve Queries: a query is a list only when a source is, and is null when all its
    // sources are null. CQF 4.8.0 holds a null single source as an empty list, so the product of the sources is empty
    // and the query is null when any one source is null; its lets, `where` and `return` are not evaluated.
    // LANG-QUERY-WITH: a `with` keeps it when a row of the related list meets `such that`, a `without` when none does.
    case q: Query if q.sources.nonEmpty && q.sources.forall(s => !isList(s.expr)) && q.aggregate.isEmpty &&
        q.sort.isEmpty =>
      val t = typeOf(e)
      if (!isScalar(t) && !isInterval(t) && !isTuple(t) && !isResource(t)) refuse(e, s"a query over one value giving ${t.show}")
      val sources = q.sources.map(s => s.alias -> scalar(s.expr))
      // A row of a list of resources is never null, nor is a literal.
      val present = sources.flatMap { case (_, source) => source match {
        case Element(_, rt) if isResource(rt) => None
        case Const(c, _) if c != SqlExpr.Null && !c.isInstanceOf[SqlExpr.Cast] => None
        case _ => Some(Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(source), BooleanType)), BooleanType): Scalar)
      } }
      within(sources: _*) {
        val lets = bindLets(q.lets)
        within(lets: _*) {
          // Author's Guide, Multi-source Queries: with no `return`, the query's value is the tuple of its aliases.
          val value = (q.returnExpr, sources, t) match {
            case (Some(r), _, _)        => coerce(scalar(r), t, e)
            case (None, Seq((a, _)), _) => coerce(scalar(AliasRef(a)), t, e)
            case (None, _, TupleType(els)) if els.map(_._1).toSet == sources.map(_._1).toSet =>
              val byAlias = sources.toMap
              Op(ScalarOp.MakeTuple(els.map(_._1)), els.map { case (n, et) => coerce(byAlias(n), et, e) }, t)
            case (None, _, other)       => refuse(e, s"a query over several values giving ${other.show}")
          }
          val conditions = present.toSeq ++ q.relationships.map(related) ++
            q.where.map(w => coerce(scalar(w), BooleanType, w))
          conditions.reduceOption(and).fold(value) { c =>
            Op(ScalarOp.CaseWhen, Seq(c, value, typedNull(t, e)), t)
          }
        }
      }

    // A tuple is a struct of its elements; a list element is its array. An element that is a conditional of branches
    // of different types is the tagged choice of them (Conditional Operators: its type is the choice of theirs).
    case TupleExpr(els) =>
      val values = els.map { el =>
        val s = if (isList(el.value)) null else scalar(el.value)
        if (isList(el.value)) listValue(el.value)
        // A FHIR choice the model types as one of its members (QI-Core's MedicationRequest.reported, a Reference) is
        // the value of that member's slot.
        else if (isChoice(s) && !isBuiltChoice(s) && isMemberType(typeOf(el.value)) && !typeOf(el.value).isInstanceOf[ChoiceType])
          choiceAs(el.value, s, typeOf(el.value))
        else { val v = choiceValue(el.value, s); tagged(v).getOrElse(v) }
      }
      values.zip(els).foreach { case (v, el) => if (!isElementValue(v.tpe)) refuse(e, s"a tuple element ${el.name} of type ${v.tpe.show}") }
      Op(ScalarOp.MakeTuple(els.map(_.name)), values, TupleType(els.map(_.name).zip(values.map(_.tpe))))
    // LANG-TERMINOLOGY: a declared code as a value, and a System.Code instance, its absent elements null.
    case CodeValue(system, code, display, version) =>
      Const(SqlScalarForms.codeValue(system, code, display, version), NamedType("Code"))
    case InstanceExpr(ct, els) if isCode(CqlType.parse(ct)) =>
      val byName = els.map(el => el.name -> el.value).toMap
      val values = SqlScalarForms.codeFields.map { case (n, ddl) =>
        val t = if (ddl == "boolean") BooleanType else StringType
        byName.get(n).map(v => coerce(scalar(v), t, v)).getOrElse(Const(SqlExpr.Cast(SqlExpr.Null, ddl.toUpperCase), t))
      }
      Op(ScalarOp.MakeTuple(SqlScalarForms.codeFields.map(_._1)), values, NamedType("Code"))
    // LANG-QUANTITY: a System.Quantity instance is its value and unit.
    case InstanceExpr(ct, els) if CqlType.parse(ct).isInstanceOf[QuantityType] =>
      val byName = els.map(el => el.name -> el.value).toMap
      val value = byName.get("value").map(v => coerce(scalar(v), DecimalType, v)).getOrElse(Const(SqlExpr.Cast(SqlExpr.Null, "DECIMAL(28,8)"), DecimalType))
      val unit = byName.get("unit").map(u => coerce(scalar(u), StringType, u)).getOrElse(Const(SqlExpr.str("1"), StringType))
      Op(ScalarOp.MakeTuple(Seq("value", "unit")), Seq(Op(ScalarOp.Convert("{urn:hl7-org:elm-types:r1}Decimal"), Seq(value), DecimalType), unit), QuantityType())
    // LANG-QUANTITY: a quantity literal.
    case QuantityExpr(n, unit) => Const(QuantityForms.literal(n, unit.getOrElse("1")), QuantityType())
    // HL7 CQL 1.5.3 Reference, Types, Ratio: a ratio of two quantities, held as its numerator and denominator.
    case RatioExpr(n, d) => Op(ScalarOp.MakeTuple(Seq("numerator", "denominator")), Seq(quantityOf(n), quantityOf(d)), RatioType)
    // HL7 CQL 1.5.3 Reference, Types, Date and DateTime: a literal's precision is its last component.
    case DateExpr(parts)                 => temporalLiteral(e, parts, None)
    case DateTimeExpr(parts, offsetHours) => temporalLiteral(e, parts, offsetHours)
    case TimeExpr(parts) =>
      val values = parts.map {
        case Literal(_, Some(raw)) => raw.toIntOption.getOrElse(refuse(e, s"the component $raw"))
        case other                 => refuse(e, s"a Time built from a ${other.elmType}")
      }
      Const(TemporalForms.timeLiteral(values), TimeType())
    // LANG-INTERVAL, LANG-INTERVAL-PRECISION: point comparisons, at a precision when one is named.
    case SameAs(a, b, p) if isPoint(a, b)       => atPrecision(ScalarOp.Equal, e, a, b, p)
    // HL7 CQL 1.5.3 Reference, Interval Operators, Same As: two intervals are the same at a precision when their starts
    // are and their ends are. A null interval has a null start, so the result is null.
    case SameAs(a, b, p) if isIntervalOfPoints(a) && isIntervalOfPoints(b) =>
      val rank = p.map(n => DateTimePrecision.byName(n).getOrElse(refuse(e, s"the precision $n")).rank)
      def same(high: Boolean): Scalar = {
        val (x, y) = (boundOf(e, a, high), boundOf(e, b, high))
        val t = if (x.tpe == AnyType) y.tpe else x.tpe
        Op(ScalarOp.AtPrecision(ScalarOp.Equal, rank), Seq(coerce(x, t, a), coerce(y, t, b)), BooleanType)
      }
      and(same(high = false), same(high = true))
    case SameOrBefore(a, b, p) if isPoint(a, b) => atPrecision(ScalarOp.LessOrEqual, e, a, b, p)
    case SameOrAfter(a, b, p) if isPoint(a, b)  => atPrecision(ScalarOp.GreaterOrEqual, e, a, b, p)
    case Before(a, b, p) if isPoint(a, b)       => atPrecision(ScalarOp.Less, e, a, b, p)
    case After(a, b, p) if isPoint(a, b)        => atPrecision(ScalarOp.Greater, e, a, b, p)
    // LANG-INTERVAL-UNCERTAINTY: an end of the uncertainty interval of a duration, a difference or an age.
    case UncertainEnd(n, high) =>
      val (a, b, difference, unitName) = n match {
        case DurationBetween(x, y, p)              => (x, y, false, p)
        case DifferenceBetween(x, y, p) if p != "Week" => (x, y, true, p)
        // Clinical Operators, CalculateAgeAt: the age in a unit is the duration in it from the birth date.
        case CalculateAgeAt(x, y, Some(p))         => (x, y, false, p)
        case other                                 => refuse(e, s"the uncertainty interval of ${other.elmType}")
      }
      val (unit, rank) = TemporalForms.countUnit(unitName).getOrElse(refuse(e, s"a count in $unitName"))
      val (sa, sb) = (temporalArg(e, a), temporalArg(e, b))
      val t = if (sa.tpe == sb.tpe) sa.tpe else DateTimeType()
      Op(ScalarOp.Between(difference, unit, rank, high), Seq(retype(sa, t), retype(sb, t)), IntegerType)
    case DateFrom(a) => Op(ScalarOp.DateFrom, Seq(temporalArg(e, a)), DateType())

    // LANG-INTERVAL: an interval is its two bounds, an open bound closed at its successor or predecessor. HL7 CQL 1.5.3
    // Reference, Interval Operators, Start and End: a closed null bound is the point type's minimum or maximum value,
    // and an open null bound is unknown (null).
    case IntervalExpr(low, high, lowClosed, highClosed) =>
      val t = intervalTypeOf(e, low, high)
      val p = t match {
        case IntervalType(pt) if isScalar(pt) => pt
        case other                            => refuse(e, s"an interval of type ${other.show}")
      }
      // Each bound as given, and as it counts.
      def bound(b: Option[Expr], closed: Boolean, minus: Boolean): (Scalar, Scalar) = b match {
        case None    =>
          val none = Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(p, e)), p)
          (none, (if (closed) extreme(p, high = minus) else None).getOrElse(none))
        case Some(x) =>
          val v = coerce(scalar(x), p, x)
          if (closed) (v, closedBound(v, p, high = minus))
          // A Quantity steps by its value, in its own unit (Arithmetic Operators, Predecessor and Successor).
          else if (isTemporal(p) || p == IntegerType || p == DecimalType || p.isInstanceOf[QuantityType])
            (v, Op(if (minus) ScalarOp.Predecessor else ScalarOp.Successor, Seq(v), p))
          else refuse(e, s"an open bound of a ${p.show} interval")
      }
      val ((gl, el), (gh, eh)) = (bound(low, lowClosed, minus = false), bound(high, highClosed, minus = true))
      val built = makeInterval(t, gl, gh, el, eh)
      // LANG-INTERVAL: an interval whose low and high are both null is null, as the CQF reference reads it. The rule
      // reads the bounds as given and never the translator type. A single closed null bound still counts as the point
      // type's minimum or maximum (HL7 CQL 1.5.3 Reference, Interval Operators, Start and End). A bound the plan holds
      // as a value that is not null needs no test.
      if (Seq(gl, gh).exists(knownNotNull)) built
      else if (heldNull(gl) && heldNull(gh)) Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(t, e)), t)
      else Op(ScalarOp.CaseWhen, Seq(and(Op(ScalarOp.IsNull, Seq(gl), BooleanType), Op(ScalarOp.IsNull, Seq(gh), BooleanType)),
        Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(t, e)), t), built), t)
    // LANG-INTERVAL, HL7 CQL 1.5.3 Reference, Interval Operators: an interval with its source's closedness
    // ([[IntervalPromotion]]). Its bounds as given are its own, a conversion of the source's (`X.low as DateTime`). As
    // they count, they are the same conversion of the source's start and end, which hold the source's closedness: an
    // open bound counts as its predecessor or successor.
    case IntervalPromotion(src, IntervalExpr(Some(lo), Some(hi), _, _)) =>
      // A promotion to an interval of a choice (the translator's conversion of a branch to a conditional typed so) is
      // of its bounds' one planned type, as `Interval[low, high]` is ([[intervalTypeOf]]).
      val t = typeOf(e) match {
        case IntervalType(ChoiceType(_)) =>
          Seq(lo, hi).map(b => canon(scalar(b).tpe)).filter(_ != AnyType).distinct match {
            case Seq(one) if isScalar(one) => IntervalType(one)
            case other => refuse(e, s"an interval promotion of type ${typeOf(e).show}, whose bounds have no one point " +
              s"type (${other.map(_.show).mkString(", ")})")
          }
        case other => other
      }
      val p = t match {
        case IntervalType(pt) if isScalar(pt) => pt
        case other                            => refuse(e, s"an interval promotion of type ${other.show}")
      }
      def counted(b: Expr, field: String, of: Expr): Scalar = {
        val read = Property(Some(src), None, field)
        if (!b.exists { case x: Expr => x == read; case _ => false })
          refuse(e, s"an interval promotion whose $field is not its source's $field")
        coerce(scalar(substitute(b, read, of)), p, b)
      }
      val (el, eh) = (counted(lo, "low", Start(src)), counted(hi, "high", End(src)))
      // A source read from a stored define holds its bounds as they count only, which are its bounds as given once read
      // back (EXEC-CANON-TYPE), so the promotion's are their conversions too.
      val (gl, gh) = if (fromStorage(scalar(src))) (el, eh) else (coerce(scalar(lo), p, lo), coerce(scalar(hi), p, hi))
      makeInterval(t, gl, gh, el, eh)
    case IntervalPromotion(_, _) => refuse(e, "an interval promotion with a bound missing")
    case Start(iv) => boundOf(e, iv, high = false)
    case End(iv)   => boundOf(e, iv, high = true)
    case In(x, iv) if isInterval(typeOf(iv)) => inInterval(scalar(x), scalar(iv), None)
    case IncludedIn(a, b, p) if isInterval(typeOf(b)) => relation(e, a, b, p) { (al, ah, bl, bh, at) =>
      and(at(ScalarOp.LessOrEqual, bl, al), at(ScalarOp.LessOrEqual, ah, bh)) }
    case Includes(a, b, p) if isInterval(typeOf(a)) => relation(e, a, b, p) { (al, ah, bl, bh, at) =>
      and(at(ScalarOp.LessOrEqual, al, bl), at(ScalarOp.LessOrEqual, bh, ah)) }
    case Overlaps(a, b, p) => relation(e, a, b, p) { (al, ah, bl, bh, at) =>
      and(at(ScalarOp.LessOrEqual, al, bh), at(ScalarOp.LessOrEqual, bl, ah)) }
    case Before(a, b, p) => relation(e, a, b, p) { (_, ah, bl, _, at) => at(ScalarOp.Less, ah, bl) }
    case After(a, b, p) => relation(e, a, b, p) { (al, _, _, bh, at) => at(ScalarOp.Greater, al, bh) }
    case SameOrBefore(a, b, p) => relation(e, a, b, p) { (_, ah, bl, _, at) => at(ScalarOp.LessOrEqual, ah, bl) }
    case SameOrAfter(a, b, p) => relation(e, a, b, p) { (al, _, _, bh, at) => at(ScalarOp.GreaterOrEqual, al, bh) }
    case Starts(a, b, p) => relation(e, a, b, p) { (al, ah, bl, bh, at) =>
      and(at(ScalarOp.Equal, al, bl), at(ScalarOp.LessOrEqual, ah, bh)) }
    case Ends(a, b, p) => relation(e, a, b, p) { (al, ah, bl, bh, at) =>
      and(at(ScalarOp.Equal, ah, bh), at(ScalarOp.GreaterOrEqual, al, bl)) }
    // HL7 CQL 1.5.3 Reference, Interval Operators, Intersect: the later low bound and the earlier high bound when the
    // intervals overlap, else null. A null bound is unknown, so the bound it decides is unknown too.
    case Intersect(a, b) if isInterval(typeOf(e)) =>
      val t = typeOf(e)
      val p = pointOf(t, e)
      val (sa, sb) = (coerce(scalar(a), t, a), coerce(scalar(b), t, b))
      def bound(s: Scalar, high: Boolean): Scalar = Planner.this.bound(s, high, p)
      def pick(high: Boolean): Scalar = {
        val (x, y) = (bound(sa, high), bound(sb, high))
        val o = if (high) ScalarOp.LessOrEqual else ScalarOp.GreaterOrEqual
        Op(ScalarOp.CaseWhen, Seq(pointCompare(o, None)(x, y), x, y), p)
      }
      val overlaps = and(pointCompare(ScalarOp.LessOrEqual, None)(bound(sa, high = false), bound(sb, high = true)),
        pointCompare(ScalarOp.LessOrEqual, None)(bound(sb, high = false), bound(sa, high = true)))
      val (lo, hi) = (pick(high = false), pick(high = true))
      Op(ScalarOp.CaseWhen, Seq(overlaps, makeInterval(t, lo, hi, lo, hi),
        Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(t, e)), t)), t)
    // Interval Operators, Width: the high bound less the low one, for an interval of numbers.
    case Width(iv) if isInterval(typeOf(iv)) && isNumeric(pointOf(typeOf(iv), e)) =>
      val s = scalar(iv)
      val p = pointOf(s.tpe, e)
      Op(ScalarOp.Subtract, Seq(bound(s, high = true, p), bound(s, high = false, p)), p)
    // FHIRHelpers 4.0.1, ToInterval of a Period: null for a null period, else its start and end, a missing one
    // unbounded.
    case FunctionRef("ToInterval", Some("FHIRHelpers"), Seq(a), _) =>
      val src = scalar(a)
      src.tpe match {
        case NamedType(n) if FhirModel.localName(n) == "Period" => periodInterval(e, src)
        // A Period read as an interval already (`x as FHIR.Period` of a choice, which reads the interval of its dates) is
        // the interval ToInterval gives.
        case IntervalType(DateTimeType(_)) => src
        case other => refuse(e, s"ToInterval of a ${other.show}")
      }
    // LANG-DATETIME-COMPONENT
    case DateTimeComponentFrom(a, p) =>
      val rank = DateTimePrecision.byName(p).getOrElse(refuse(e, s"the component $p"))
      Op(ScalarOp.Component(rank.rank), Seq(temporalArg(e, a)), IntegerType)

    // HL7 CQL 1.5.3 Reference, Type Operators, As: an As to the type its operand has is the operand. A QI-Core profile
    // is read as its FHIR resource type (`ObservationScreeningAssessment` as `Observation`).
    case As(a, t, _, Nil) if isResource(scalar(a).tpe) && sameResource(scalar(a).tpe, CqlType.parse(t)) => scalar(a)
    // Named, so the refusal says which operand shape it does not plan.
    case Is(a, t) => refuse(e, s"an Is of a ${scalar(a).tpe.show} to $t")
    case As(a, t, _, _) => refuse(e, s"an As of a ${scalar(a).tpe.show} to $t")
    case FunctionRef(fn, lib, args, _) =>
      refuse(e, s"a call of ${lib.fold("")(_ + ".")}$fn(${args.map(a => scalar(a).tpe.show).mkString(", ")})")
    case other => refuse(other, "not yet planned")
  }

  private def isPoint(a: Expr, b: Expr): Boolean = isTemporal(typeOf(a)) && isTemporal(typeOf(b))

  /** Is `a` an interval of Date or DateTime points? */
  private def isIntervalOfPoints(a: Expr): Boolean = typeOf(a) match {
    case IntervalType(p) => isTemporal(p)
    case _               => false
  }

  /** Whether `a ~ b` compares concepts: one side is a Concept, a CodeableConcept or a ToConcept, and the other is one of
    * those, a Code or a Coding. */
  private def isConceptEquivalence(a: Expr, b: Expr): Boolean = {
    def concept(x: Expr): Boolean = x match {
      case _: ToConcept => true
      case _            => isCodeableConcept(typeOf(x))
    }
    def codeable(x: Expr): Boolean = concept(x) || isCode(typeOf(x)) || isCoding(typeOf(x))
    (concept(a) && codeable(b)) || (concept(b) && codeable(a))
  }

  /** The Concept of one Code or Coding `s` of type `t`: its coding is the one-element array of it, and its text is null
    * (HL7 CQL 1.5.3 Reference, Type Operators, ToConcept). A null code is a null concept. */
  // The reference gives a Concept of one Code a null display, whatever the Code's display (CQF, ToConcept of a Code).
  private def singleCoding(s: Scalar, t: CqlType): Scalar =
    conceptOf(MakeList(Seq(s), ListType(t)), Const(SqlExpr.Cast(SqlExpr.Null, "STRING"), StringType), s)

  /** The Concept of codings `codings` (an array of Codes) with display `text`, null when `nullWhen` is null. */
  private def conceptOf(codings: Scalar, text: Scalar, nullWhen: Scalar): Scalar = {
    val concept = NamedType("Concept")
    val value = Op(ScalarOp.MakeTuple(Seq("coding", "text")), Seq(codings, text), concept)
    Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(nullWhen), BooleanType), Const(SqlExpr.Null, concept), value), concept)
  }

  /** Equivalence of concepts `a` and `b` (LANG-TERMINOLOGY, Comparison Operators, Equivalent). A FHIR ToConcept is read
    * through. A Code or a Coding is the concept of that one code. */
  private def conceptOverlap(e: Expr, a: Expr, b: Expr): Scalar =
    Op(ScalarOp.ConceptOverlap, Seq(conceptSide(e, a), conceptSide(e, b)), BooleanType)

  private def conceptSide(e: Expr, x: Expr): Scalar = {
    val inner = x match {
      case FunctionRef("ToConcept" | "ToCode", Some("FHIRHelpers"), Seq(y), _) => y
      case other                                                             => other
    }
    val s = codeableHeldNull(scalar(inner))
    s.tpe match {
      case t if isCodeableConcept(t)    => s
      case t if isCode(t) || isCoding(t) => singleCoding(s, t)
      case other                         => refuse(e, s"equivalence of a ${other.show} and a concept")
    }
  }

  /** HL7 CQL 1.5.3 Reference, Comparison Operators, Equivalent, over Concepts: a FHIR CodeableConcept `a` is
    * equivalent to a concept of `codes` when a coding of it has the system and code of one of them. A Coding or a
    * System.Code is the concept of that one code (Type Operators, ToConcept). FHIRHelpers' ToConcept and ToCode keep
    * the codings, so they are read through. */
  private def conceptHas(e: Expr, a: Expr, codes: Seq[(String, String)]): Scalar = {
    val inner = a match {
      case FunctionRef("ToConcept" | "ToCode", Some("FHIRHelpers"), Seq(x), _) => x
      case other                                                             => other
    }
    val s = codeableHeldNull(scalar(inner))
    if (codes.isEmpty) refuse(e, "equivalence to a concept of no codes")
    s.tpe match {
      // A code is matched by a coding's system and code: a view that leaves out any of them matches no coding.
      case t if isCodeable(t) && !(ViewSlots.holds("CodeableConcept", "coding") && ViewSlots.holds("Coding", "system") &&
          ViewSlots.holds("Coding", "code")) => Const(SqlExpr.bool(false), BooleanType)
      case t if isCodeableConcept(t) => Op(ScalarOp.ConceptHas(codes), Seq(s), BooleanType)
      case t if isCoding(t) || isCode(t) =>
        val one = Op(ScalarOp.MakeTuple(Seq("coding")), Seq(MakeList(Seq(s), ListType(t))),
          TupleType(Seq("coding" -> ListType(t))))
        Op(ScalarOp.ConceptHas(codes), Seq(one), BooleanType)
      case other => refuse(e, s"equivalence of a ${other.show} and a concept")
    }
  }

  /** The codings of `code`, a FHIR CodeableConcept or Coding or a list of them, as an array of Codings. FHIRHelpers'
    * ToConcept and ToCode keep the codings, so they are read through. */
  private def codingsOf(e: Expr, code: Expr): Scalar = {
    val inner = code match {
      case FunctionRef("ToConcept" | "ToCode", Some("FHIRHelpers"), Seq(a), _) => a
      case other                                                             => other
    }
    // LANG-CHOICE-MODEL: a FHIR choice element (a US Core profile's `value`) is its CodeableConcept slot, the value
    // FHIRHelpers 4.0.1 ToConcept reads. A choice with no such slot holds no concept, so it is in no value set.
    val s0 = scalar(inner) match {
      case c if isChoice(c) && !isBuiltChoice(c) => choiceAs(inner, c, NamedType("{http://hl7.org/fhir}CodeableConcept"))
      case other                                 => other
    }
    // DATA-MODEL-SUBSET: a CodeableConcept whose codings, system or code the bound data leaves out has no coding a code
    // matches, so its membership reads a null of the codings' struct, which those fields are typed in.
    val codedHeld = ViewSlots.holds("CodeableConcept", "coding") && ViewSlots.holds("Coding", "system") &&
      ViewSlots.holds("Coding", "code")
    val codedNull = s"STRUCT<coding: ARRAY<${SqlScalarForms.codeSparkType}>>"
    val s: Scalar = s0.tpe match {
      case NamedType(_) if isCodeable(s0.tpe) && !codedHeld => Const(SqlExpr.Cast(SqlExpr.Null, codedNull), s0.tpe)
      case ListType(t) if isCodeable(t) && !codedHeld       => Const(SqlExpr.Cast(SqlExpr.Null, s"ARRAY<$codedNull>"), s0.tpe)
      case _                                                => codeableHeldNull(s0)
    }
    def kind(t: CqlType): Option[Boolean] = t match {
      case t if isCodeableConcept(t)                                   => Some(true)
      case NamedType(n) if FhirModel.localName(n) == "Coding"          => Some(false)
      // A System.Code has the system and code of a Coding.
      case t if isCode(t)                                              => Some(false)
      case _                                                           => None
    }
    val (concept, list) = s.tpe match {
      case ListType(t) => (kind(t).getOrElse(refuse(e, s"membership of a list of ${t.show}")), true)
      case t           => (kind(t).getOrElse(refuse(e, s"membership of a ${t.show}")), false)
    }
    Op(ScalarOp.Codings(concept, list), Seq(s), ListType(NamedType("{http://hl7.org/fhir}Coding")))
  }

  private def and(a: Scalar, b: Scalar): Scalar = Op(ScalarOp.And, Seq(a, b), BooleanType)

  /** The FHIR CodeableConcept property `p` reads `codes` of, through FHIRHelpers' ToConcept. */
  private def conceptBase(p: Property): Option[Scalar] = {
    val src = p match {
      case Property(Some(s), _, _)    => Some(scalar(s))
      case Property(None, Some(a), _) => scope.get(a)
      case _                          => None
    }
    src.filter(s => isCodeableConcept(s.tpe))
  }

  /** A FHIR CodeableConcept, or the System.Concept that holds one. */
  private def isCodeableConcept(t: CqlType): Boolean = isConcept(t) || (t match {
    case NamedType(n) => FhirModel.localName(n) == "CodeableConcept"
    case _            => false
  })

  /** A FHIR CodeableConcept or Coding. */
  private def isCoded(t: CqlType): Boolean = t match {
    case NamedType(n) => Set("CodeableConcept", "Coding").contains(FhirModel.localName(n))
    case _            => false
  }

  /** A FHIR Quantity or one of its profiles. */
  private def isFhirQuantity(t: CqlType): Boolean = t match {
    case NamedType(n) => Set("Quantity", "Age", "Duration", "Distance", "Count", "SimpleQuantity").contains(FhirModel.localName(n))
    case _            => false
  }

  /** `a` moved by quantity `b`, whose unit is read per row. */
  private def byQuantity(e: Expr, a: Expr, b: Expr, minus: Boolean): Scalar = {
    val q = scalar(b)
    if (!q.tpe.isInstanceOf[QuantityType]) refuse(e, s"date arithmetic by a ${q.tpe.show}")
    Op(ScalarOp.AddQuantity(minus), Seq(temporalArg(e, a), q), typeOf(e))
  }

  /** A type a value has when it is planned: a scalar, an interval or a FHIR resource, not `Any`, a choice nor a FHIR
    * element type (a FHIR Quantity is read as a System Quantity). */
  private def staticType(t: CqlType): Boolean = isScalar(t) || isInterval(t) || (t match {
    case NamedType(n) => fhirResources.contains(FhirModel.localName(n))
    case _            => false
  })

  /** A FHIR complex datatype the model holds: no primitive and no resource (a Timing, a Reference). */
  private def isComplexFhir(t: String): Boolean =
    FhirModel.isModeled(t) && FhirModel.primitiveType(t).isEmpty && !fhirResources.contains(FhirModel.localName(t))

  private def isChoice(s: Scalar): Boolean = s match {
    case Op(_: ScalarOp.Choice, _, _) | Op(ScalarOp.ChoiceCase, _, _) => true
    case _                                                           => false
  }

  /** A choice built by a conditional: each branch's value is a member of its own type. */
  private def choiceCase(arms: Seq[(Expr, Expr)], els: Expr): Scalar = {
    // An `else` that is itself a choice case (an `if` chain) joins this one, so the chain is one case, not a case in a case.
    val rest = scalar(els) match {
      case Op(ScalarOp.ChoiceCase, parts, _) => parts
      case other                              => Seq(other)
    }
    Op(ScalarOp.ChoiceCase, arms.flatMap { case (w, v) => Seq(coerce(scalar(w), BooleanType, w), scalar(v)) } ++ rest,
      ChoiceType(Nil))
  }

  /** EMIT-SQL-FLAT-CHOICE, LANG-CHOICE: `c`, a conditional that builds a choice of plain values or resources
    * ([[ScalarOp.ChoiceCase]]), as its tagged struct: the tag of the branch taken and one field per member type, each
    * null but the branch's own. Null when the branch taken is null. */
  private def tagged(c: Scalar): Option[Scalar] = c match {
    case Op(ScalarOp.ChoiceCase, parts, _) =>
      def isNull(v: Scalar) = v match {
        case Const(SqlExpr.Null, _) | Const(SqlExpr.Cast(SqlExpr.Null, _), _) => true
        case _                                                              => false
      }
      val values = (parts.init.grouped(2).map(_(1)) ++ Iterator(parts.last)).filterNot(isNull).toSeq
      if (values.exists(v => isTiming(v.tpe))) throw UnsupportedNode("Choice", "a Timing value, which no FHIRHelpers form converts")
      if (values.exists(v => isChoice(v) || !(isResource(v.tpe) || isPlain(canon(v.tpe))))) None
      else {
        val t = ChoiceType(values.map(v => canon(v.tpe)))
        if (!isTaggedChoice(t)) None
        else {
          val members = choiceMemberTypes(t)
          val tag = eachMember(c, StringType)(v =>
            if (isNull(v)) Const(SqlExpr.Cast(SqlExpr.Null, "STRING"), StringType) else Const(SqlExpr.str(tagOf(canon(v.tpe))), StringType))
          val valued = members
          val slots = valued.map(m => eachMember(c, m)(v => if (!isNull(v) && tagOf(canon(v.tpe)) == tagOf(m)) v
            else m match { case NamedType(_) => Const(SqlExpr.Null, m); case _ => Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(m, null)), m) }))
          val struct = Op(ScalarOp.MakeTuple(SystemColumns.Choice +: valued.map(m => SqlScalarForms.choiceSlotOf(tagOf(m)))),
            tag +: slots, t)
          Some(Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(tag), BooleanType), Const(SqlExpr.Null, t), struct), t))
        }
      }
    case _ => None
  }

  /** `c`, a [[ScalarOp.ChoiceCase]], with `f` applied to each branch's member, as a conditional of type `t`. */
  private def eachMember(c: Scalar, t: CqlType)(f: Scalar => Scalar): Scalar = {
    val Op(_, parts, _) = c
    Op(ScalarOp.CaseWhen, parts.init.grouped(2).flatMap { case Seq(w, v) => Seq(w, f(v)) }.toSeq :+ f(parts.last), t)
  }

  /** Whether member `m` of a built choice, of its own type, is a value of type `t`. */
  private def memberOf(m: Scalar, t: CqlType): Boolean = canon(m.tpe) == canon(t)

  /** The typed slots of choice `c`, each with its FHIR type (`performedPeriod` -> `Period`). */
  private def choiceSlots(c: Scalar): Seq[(String, String)] = c match {
    case Op(ScalarOp.Choice(t, base), _, _) =>
      ViewSlots.choiceSlots(t, base).map(s => s -> FhirModel.elementType(t, s).getOrElse(""))
    case _ => Nil
  }

  /** The raw value of slot `slot` of choice `c`. */
  /** The slots of choice `c` that are a Range or a Period, each with its FHIR type. */
  private def bounded(c: Scalar): Seq[(String, String)] = choiceSlots(c).filter { case (_, ft) => ft == "Range" || ft == "Period" }

  private def slotValue(c: Scalar, slot: String): Scalar = c match {
    case Op(_: ScalarOp.Choice, Seq(src), _) => Op(ScalarOp.Field(slot), Seq(src), AnyType)
    case other                               => other
  }

  /** The FHIR types a choice slot of CQL type `t` can have. */
  private def fhirTypesOf(t: CqlType): Set[String] = t match {
    case _: DateTimeType                => Set("dateTime", "instant")
    case _: DateType                    => Set("date")
    case IntervalType(_: DateTimeType)  => Set("Period")
    case StringType                     => Set("string")
    case BooleanType                    => Set("boolean")
    case IntegerType                    => Set("integer")
    case DecimalType                    => Set("decimal")
    case _: QuantityType                => Set("Quantity", "Age", "Duration", "Distance", "Count", "SimpleQuantity")
    case IntervalType(_: QuantityType)  => Set("Range")
    case RatioType                      => Set("Ratio")
    // A System.Concept is the CodeableConcept FHIRHelpers' ToConcept reads.
    case t if isConcept(t)              => Set("CodeableConcept")
    case NamedType(n)                   => Set(FhirModel.localName(n))
    case _                              => Set.empty
  }

  /** The slot of choice `c` that holds a value of type `t`, if it has one. */
  private def slotOf(c: Scalar, t: CqlType): Option[(String, String)] =
    choiceSlots(c).find { case (_, ft) => fhirTypesOf(t).contains(ft) }

  /** LANG-CHOICE-MODEL: a choice is null when every slot is, and a choice built by a conditional is null when the branch it
    * takes gives a null member. A member that is itself a choice is tested by its own slots. */
  private def choiceIsNull(c: Scalar): Scalar = c match {
    case Op(ScalarOp.ChoiceCase, _, _) => eachMember(c, BooleanType) {
      case m if isChoice(m) => choiceIsNull(m)
      case m                => Op(ScalarOp.IsNull, Seq(m), BooleanType)
    }
    case _ => choiceSlots(c).map { case (slot, _) => Op(ScalarOp.IsNull, Seq(slotValue(c, slot)), BooleanType): Scalar }
      .reduceOption(and).getOrElse(Const(SqlExpr.bool(true), BooleanType))
  }

  /** Whether `s` is a choice a conditional built ([[ScalarOp.ChoiceCase]]), whose members are its branches' values. */
  private def isBuiltChoice(s: Scalar): Boolean = s match {
    case Op(ScalarOp.ChoiceCase, _, _) => true
    case _                             => false
  }

  /** HL7 CQL 1.5.3 Reference, Interval Operators (LANG-CHOICE-MODEL): `low` or `high` of FHIR choice `src`, read off the
    * slot that holds a value: a Range's quantity or a Period's start or end. A slot with no bounds gives null. The read is
    * a choice built per slot ([[ScalarOp.ChoiceCase]]), which `is` and `as` read. */
  private def slotBound(src: Scalar, path: String): Scalar = {
    val Op(ScalarOp.Choice(_, _), Seq(res), _) = src
    val arms = bounded(src).flatMap { case (slot, ft) =>
      val present = Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(Op(ScalarOp.Field(slot), Seq(res), AnyType)), BooleanType)),
        BooleanType)
      val value: Scalar = ft match {
        case "Range" => fhirQuantityField("Range", path, s"$slot.$path", res)
        case _ =>
          val bound = if (path == "low") "start" else "end"
          Op(ScalarOp.FromText, Seq(fhirStringField("Period", bound, s"$slot.$bound", res)), DateTimeType())
      }
      Seq(present, value)
    }
    Op(ScalarOp.ChoiceCase, arms :+ Const(SqlExpr.Null, AnyType), ChoiceType(Nil))
  }

  /** HL7 CQL 1.5.3 Reference, Interval Operators (LANG-CHOICE-MODEL): `low` or `high` of `src`, a value of a tagged choice,
    * read off the interval member it is. A member that is no interval gives null. The members' bounds keep their type
    * when they agree, else the read is a choice built per member ([[ScalarOp.ChoiceCase]]), which `is` and `as` read. */
  private def taggedBound(e: Expr, src: Scalar, path: String): Scalar = {
    val arms = choiceMemberTypes(src.tpe).filter(isInterval).map(m => isMember(src, m) -> element(e, memberValue(src, m), path, typed = false))
    arms.map(_._2.tpe).distinct match {
      case Seq(t) => Op(ScalarOp.CaseWhen, arms.flatMap { case (w, v) => Seq(w, v) } :+ typedNull(t, e), t)
      case _      => Op(ScalarOp.ChoiceCase, arms.flatMap { case (w, v) => Seq(w, v) } :+ Const(SqlExpr.Null, AnyType), ChoiceType(Nil))
    }
  }

  /** LANG-CHOICE-MODEL: `low` or `high` of a choice a conditional built, as a conditional over its branches: each branch's
    * member gives its bound when it is an interval, and null when it has none (a Quantity or a DateTime). The members'
    * bounds keep their type when they agree, else the result is a choice of them (`is` and `as` read it). A member that
    * is itself a FHIR choice gives the bound of the slot that holds a value ([[slotBound]]), and null when it has no
    * Range or Period slot. */
  private def builtBound(e: Expr, c: Scalar, path: String): Scalar = {
    val Op(_, parts, _) = c
    def bound(v: Scalar): Scalar = v match {
      case _ if isBuiltChoice(v) => builtBound(e, v, path)
      case Op(_: ScalarOp.Choice, _, _) if bounded(v).nonEmpty => slotBound(v, path)
      case Op(_: ScalarOp.Choice, _, _) => Const(SqlExpr.Null, AnyType)
      case _ if isInterval(v.tpe) => Op(ScalarOp.Field(path), Seq(v), pointOf(v.tpe, e))
      case _ => Const(SqlExpr.Null, AnyType)
    }
    val bounds = parts.init.grouped(2).map { case Seq(w, v) => w -> bound(v) }.toSeq
    val els = bound(parts.last)
    val typed = (bounds.map(_._2) :+ els).filter(_.tpe != AnyType).map(_.tpe).distinct
    typed match {
      case Seq(t) if !t.isInstanceOf[ChoiceType] =>
        def fill(v: Scalar): Scalar = if (v.tpe == AnyType) Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(t, e)), t) else v
        Op(ScalarOp.CaseWhen, bounds.flatMap { case (w, v) => Seq(w, fill(v)) } :+ fill(els), t)
      case _ =>
        Op(ScalarOp.ChoiceCase, bounds.flatMap { case (w, v) => Seq(w, v) } :+ els, ChoiceType(Nil))
    }
  }

  /** HL7 CQL 1.5.3 Reference, Type Operators, Is: a choice is of type `t` when the slot of `t` holds a value. A type it
    * has no slot for is false. */
  private def choiceIs(e: Expr, c: Scalar, t: CqlType): Scalar = c match {
    case Op(ScalarOp.ChoiceCase, _, _) => eachMember(c, BooleanType) {
      case m if isChoice(m)  => choiceIs(e, m, t)
      case m if memberOf(m, readAs(t)) => Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(m), BooleanType)), BooleanType)
      case _                 => Const(SqlExpr.bool(false), BooleanType)
    }
    case _ => slotIs(c, t)
  }

  /** The System type a FHIR type reads as when a value of it is read from a choice built by a conditional: a FHIR Quantity
    * is a Quantity, a Range or Period its interval, a FHIR primitive its value (LANG-CHOICE-MODEL). A member of a built
    * choice holds that System value, so the test and the `as` compare with it. Any other type is itself. */
  private def readAs(t: CqlType): CqlType = t match {
    case NamedType(n) if FhirModel.isModeled(n) && isFhirQuantity(t) => QuantityType()
    case NamedType(n) if FhirModel.isModeled(n) && systemOf(t) != t => systemOf(t)
    case NamedType(n) if FhirModel.primitiveType(n).exists(isScalar) => FhirModel.primitiveType(n).get
    case IntervalType(p @ NamedType(n)) if FhirModel.isModeled(n) && isFhirQuantity(p) => IntervalType(QuantityType())
    case other => other
  }

  private def slotIs(c: Scalar, t: CqlType): Scalar = slotOf(c, t) match {
    case Some((slot, _)) =>
      Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(slotValue(c, slot)), BooleanType)), BooleanType)
    case None => Const(SqlExpr.bool(false), BooleanType)
  }

  /** HL7 CQL 1.5.3 Reference, Type Operators, As: the value of the slot of type `t`, typed from FHIR, null when the
    * choice has no slot for it. */
  private def choiceAs(e: Expr, c: Scalar, t: CqlType): Scalar = c match {
    case Op(ScalarOp.ChoiceCase, _, _) =>
      val st = readAs(t)
      eachMember(c, st) {
        case m if isChoice(m)     => choiceAs(e, m, t)
        case m if memberOf(m, st) => m
        case _                    => typedNull(st, e)
      }
    case _ => slotAs(e, c, t)
  }

  private def slotAs(e: Expr, c: Scalar, t: CqlType): Scalar = slotOf(c, t) match {
    case None => typedNull(t, e)
    case Some((slot, ft)) => typedSlot(e, slotValue(c, slot), ft)
  }

  /** The value of a FHIR choice slot `raw` of FHIR type `ft`, typed as CQL reads it (HL7 CQL 1.5.3 Reference, Types,
    * FHIRHelpers 4.0.1). Null for a null slot. */
  private def typedSlot(e: Expr, raw: Scalar, ft: String): Scalar = ft match {
    case "dateTime" | "instant" => Op(ScalarOp.FromText, Seq(raw), DateTimeType())
    case "date"                 => Op(ScalarOp.FromText, Seq(raw), DateType())
    // A FHIR time is a time of day, held on 1970-01-01 as a Time is (HL7 CQL 1.5.3 Reference, Types, Time).
    case "time" => Op(ScalarOp.FromText, Seq(Op(ScalarOp.Concatenate, Seq(Const(SqlExpr.str("1970-01-01T"), StringType),
      raw), StringType)), TimeType())
    case "Period"               => periodInterval(e, raw)
    case "Quantity" | "Age" | "Duration" | "Distance" | "Count" | "SimpleQuantity" =>
      Op(ScalarOp.FhirQuantity, Seq(raw), QuantityType())
    case "Ratio" => fhirRatio(e, raw)
    // A Range is the interval of its two quantities, null for a null range.
    case "Range" =>
      val it = IntervalType(QuantityType())
      def bound(f: String): Scalar = fhirQuantityField("Range", f, f, raw)
      Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(raw), BooleanType), Const(SqlExpr.Cast(SqlExpr.Null,
        sqlTypeOf(it, e)), it), { val (lo, hi) = (bound("low"), bound("high")); makeInterval(it, lo, hi, lo, hi) }), it)
    case _ if FhirModel.primitiveType(ft).exists(isPlain) => coerceAny(raw, FhirModel.primitiveType(ft).get)
    // FHIRHelpers 4.0.1 ToConcept: a CodeableConcept is the Concept of its codings, held as its struct.
    case "CodeableConcept" => coerceAny(raw, NamedType("Concept"))
    // A FHIR element type (a Reference) is its struct.
    case _ if FhirModel.isModeled(ft) && FhirModel.primitiveType(ft).isEmpty => coerceAny(raw, NamedType(ft))
    case other => refuse(e, s"a choice read as a FHIR $other")
  }

  /** Whether FHIRHelpers 4.0.1 ToValue gives a slot of FHIR type `ft` as a System value, not as the FHIR value itself. */
  private def toValueConverts(e: Expr, ft: String): Boolean = fhirMemberType(e, ft) match {
    case NamedType(n) => FhirModel.localName(n) != ft
    case _            => true
  }

  /** The CQL member type of a FHIR choice slot of FHIR type `ft` when a choice read as a value holds it (LANG-CHOICE-MODEL),
    * as FHIRHelpers 4.0.1 ToValue gives it. A CodeableConcept is the System Concept ToConcept makes of it, and another
    * FHIR element type (a Reference) is itself. */
  private def fhirMemberType(e: Expr, ft: String): CqlType = ft match {
    case "dateTime" | "instant" => DateTimeType()
    case "date"                 => DateType()
    case "time"                 => TimeType()
    case "Period"               => IntervalType(DateTimeType())
    case "Range"                => IntervalType(QuantityType())
    case "Quantity" | "Age" | "Duration" | "Distance" | "Count" | "SimpleQuantity" => QuantityType()
    case _ if FhirModel.primitiveType(ft).exists(isPlain) => FhirModel.primitiveType(ft).get
    case "Timing" => NamedType("{http://hl7.org/fhir}Timing")
    case "CodeableConcept" => NamedType("Concept")
    case "Ratio" => RatioType
    case _ if FhirModel.isModeled(ft) && FhirModel.primitiveType(ft).isEmpty => NamedType(ft)
    case other => refuse(e, s"a choice whose $other slot is read as a value, which no FHIRHelpers form converts")
  }


  /** LANG-CHOICE-MODEL, LANG-CHOICE-RESOURCE: a FHIR choice `c` read as a value is a tagged choice of its typed slots.
    * Each member has one field, its slot's value, null when the slot is empty. The tag is the first slot that holds a
    * value. A choice with no value is null. Any other value is itself. */
  private def choiceValue(e: Expr, c: Scalar): Scalar = c match {
    case Op(ScalarOp.Choice(_, _), _, _) =>
      val slots = choiceSlots(c)
      // The members in tag order, as every tagged choice lays its fields out (LANG-CHOICE-RESOURCE): the same struct
      // whichever slot order the choice came from, so a union of two choices holds one layout.
      val members = slots.map { case (_, ft) => fhirMemberType(e, ft) }.distinct.sortBy(tagOf)
      val t = ChoiceType(members)
      if (!isTaggedChoice(t)) refuse(e, s"a choice of ${members.map(_.show).mkString(", ")} is not a tagged choice")
      def present(slot: String): Scalar = Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(slotValue(c, slot)), BooleanType)),
        BooleanType)
      val tag = Op(ScalarOp.CaseWhen, slots.flatMap { case (slot, ft) =>
        Seq(present(slot), Const(SqlExpr.str(tagOf(fhirMemberType(e, ft))), StringType)) } :+
        Const(SqlExpr.Cast(SqlExpr.Null, "STRING"), StringType), StringType)
      val valued = members
      val fields = valued.map { m =>
        val of = slots.filter { case (_, ft) => fhirMemberType(e, ft) == m }
        of.map { case (slot, ft) => typedSlot(e, slotValue(c, slot), ft) } match {
          case Seq(one) => one
          case many     => Op(ScalarOp.Coalesce, many, m)
        }
      }
      val struct = Op(ScalarOp.MakeTuple(SystemColumns.Choice +: valued.map(m => SqlScalarForms.choiceSlotOf(tagOf(m)))),
        tag +: fields, t)
      Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(tag), BooleanType), Const(SqlExpr.Null, t), struct), t)
    case other => other
  }


  /** FHIRHelpers 4.0.1, ToInterval of a Period: null for a null period. A missing start is an open null low, unknown
    * (`Interval(start, end]`), and a missing end a closed null high: null as given, and the maximum DateTime as it
    * counts (Interval Operators, End). */
  private def periodInterval(e: Expr, period: Scalar): Scalar = {
    val t = IntervalType(DateTimeType())
    def read(f: String) = Op(ScalarOp.FromText, Seq(fhirStringField("Period", f, f, period)), DateTimeType())
    val (start, end) = (read("start"), read("end"))
    Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(period), BooleanType), Const(SqlExpr.Cast(SqlExpr.Null,
      sqlTypeOf(t, e)), t), makeInterval(t, start, end, start, closedBound(end, DateTimeType(),
      high = true))), t)
  }

  /** HL7 CQL 1.5.3 Reference, Interval Operators, Start and End: the minimum (`high` false) or maximum value of point
    * type `p`, for a closed null bound. A type with no such value here (a Quantity) has none. */
  private def extreme(p: CqlType, high: Boolean): Option[Scalar] = {
    import SqlExpr.{Cast, Lit}
    p match {
      case IntegerType     => Some(Const(Cast(Lit(if (high) "2147483647" else "-2147483648"), "INT"), p))
      case DecimalType     => Some(Const(Cast(Lit(if (high) "99999999999999999999.99999999"
                                                  else "-99999999999999999999.99999999"), "DECIMAL(28,8)"), p))
      case _: DateType     => Some(Const(TemporalForms.literal(if (high) Seq(9999, 12, 31) else Seq(1, 1, 1), None), p))
      case _: DateTimeType => Some(Const(TemporalForms.literal(if (high) Seq(9999, 12, 31, 23, 59, 59, 999)
                                                               else Seq(1, 1, 1, 0, 0, 0, 0), None), p))
      case _: TimeType     => Some(Const(TemporalForms.timeLiteral(if (high) Seq(23, 59, 59, 999) else Seq(0, 0, 0, 0)), p))
      case _               => None
    }
  }

  /** A closed bound `v` of point type `p`: its value, else the type's minimum or maximum when it is null. A literal
    * that is not null needs no default. */
  private def closedBound(v: Scalar, p: CqlType, high: Boolean): Scalar = v match {
    case Const(SqlExpr.Lit(_), _) => v
    case _ => extreme(p, high).fold(v)(x => Op(ScalarOp.Coalesce, Seq(v, x), p))
  }

  /** LANG-INTERVAL, LANG-CHOICE-MODEL: the type of `Interval[low, high]`. The translator types an interval whose bounds
    * are read off a choice of intervals (`value.low`, `value.high`) by the choice of its point types. The bounds are
    * planned, so when they all have one scalar type every row's bounds have that type, and the interval is of it. Bounds
    * of two types, or a bound the plan holds as a choice, have no one point type, so the construct is refused. */
  private def intervalTypeOf(e: Expr, low: Option[Expr], high: Option[Expr]): CqlType = typeOf(e) match {
    case IntervalType(ChoiceType(_)) =>
      val bounds = Seq(low, high).flatten.map(b => canon(scalar(b).tpe)).filter(_ != AnyType).distinct
      bounds match {
        case Seq(one) if isScalar(one) => IntervalType(one)
        case _ => refuse(e, s"an interval of type ${typeOf(e).show}, whose bounds have no one point type " +
          s"(${bounds.map(_.show).mkString(", ")})")
      }
    case other => other
  }

  /** Whether the plan holds `s` as a constant that is not null. */
  private def knownNotNull(s: Scalar): Boolean = s match {
    case Const(_, _) => !heldNull(s)
    case _           => false
  }

  /** The point type of interval `t`. */
  private def pointOf(t: CqlType, at: Expr): CqlType = t match {
    case IntervalType(p) if isScalar(p) || p.isInstanceOf[QuantityType] => p
    case other                          => refuse(at, s"an interval of type ${other.show}")
  }

  /** `start of` or `end of` interval `iv`. */
  private def boundOf(e: Expr, iv: Expr, high: Boolean): Scalar = {
    val s = scalar(iv)
    bound(s, high, pointOf(s.tpe, e))
  }

  /** HL7 CQL 1.5.3 Reference, Interval Operators, Start and End: bound `high` of interval `s`, as it counts, of point type
    * `pt`. An interval built here is never null and holds that bound as one of its arguments ([[makeInterval]]), so its
    * bound is that argument. Reading it there, not from the built interval, keeps an interval that only its bounds read
    * from being a column of its own: a chain of intervals, each built from the bounds of the ones before, is then one
    * column a step, not two (ARCH-PLAN-DAG). */
  private def bound(s: Scalar, high: Boolean, pt: CqlType): Scalar = s match {
    case Op(ScalarOp.MakeInterval, args, _) => args(args.size - (if (high) 1 else 2))
    case NullBoundsGuard(test, built)       =>
      // The CASE takes its type from the bound, so its null needs no cast.
      Op(ScalarOp.CaseWhen, Seq(test, Const(SqlExpr.Null, pt), bound(built, high, pt)), pt)
    case _                                  => Op(ScalarOp.Bound(high), Seq(s), pt)
  }

  /** LANG-INTERVAL: an interval built here, held as null when both its bounds as given are null: the test of those
    * bounds and the built interval. Its start and end are read off the build under the same test, so no interval
    * struct is written to read them. */
  private object NullBoundsGuard {
    def unapply(s: Scalar): Option[(Scalar, Scalar)] = s match {
      case Op(ScalarOp.CaseWhen, Seq(test @ Op(ScalarOp.And, Seq(Op(ScalarOp.IsNull, _, _), Op(ScalarOp.IsNull, _, _)), _),
          nul, built @ Op(ScalarOp.MakeInterval, _, _)), _) if heldNull(nul) => Some((test, built))
      case _ => None
    }
  }

  /** Comparison `o` of points `x` and `y`, at precision `p` (a rank) when they are temporal. */
  private def pointCompare(o: ScalarOp, p: Option[Int])(x: Scalar, y: Scalar): Scalar =
    if (isTemporal(x.tpe) || isTemporal(y.tpe)) Op(ScalarOp.AtPrecision(o, p), Seq(x, y), BooleanType)
    else Op(o, Seq(x, y), BooleanType)

  /** HL7 CQL 1.5.3 Reference, Interval Operators, In and Contains: `x` is at or after the low bound and at or before the
    * high one. A null interval gives false, and a null point null. An interval built here is never null. */
  private def inInterval(x: Scalar, iv: Scalar, p: Option[Int]): Scalar = {
    val pt = iv.tpe match { case IntervalType(t) => t; case _ => x.tpe }
    val (lo, hi) = (bound(iv, high = false, pt), bound(iv, high = true, pt))
    val within = and(pointCompare(ScalarOp.LessOrEqual, p)(lo, x), pointCompare(ScalarOp.LessOrEqual, p)(x, hi))
    iv match {
      case Op(ScalarOp.MakeInterval, _, _) => within
      case NullBoundsGuard(test, _) => Op(ScalarOp.CaseWhen, Seq(test, Const(SqlExpr.bool(false), BooleanType), within),
        BooleanType)
      case _ => Op(ScalarOp.CaseWhen, Seq(Op(ScalarOp.IsNull, Seq(iv), BooleanType), Const(SqlExpr.bool(false), BooleanType),
        within), BooleanType)
    }
  }

  /** LANG-INTERVAL, LANG-INTERVAL-PRECISION: an interval relation of `a` and `b`, each an interval or a point (a point
    * is both of its bounds), as comparisons of their bounds at precision `p` when one is named. `body` gets the low
    * and high bound of each and the comparison. */
  private def relation(e: Expr, a: Expr, b: Expr, p: Option[String])(
      body: (Scalar, Scalar, Scalar, Scalar, (ScalarOp, Scalar, Scalar) => Scalar) => Scalar): Scalar = {
    val rank = p.map(n => DateTimePrecision.byName(n).getOrElse(refuse(e, s"the precision $n")).rank)
    def bounds(x: Expr): (Scalar, Scalar) = {
      val s = scalar(x)
      if (isInterval(s.tpe)) {
        val pt = pointOf(s.tpe, e)
        (bound(s, high = false, pt), bound(s, high = true, pt))
      } else if (isScalar(s.tpe)) (s, s)
      else refuse(e, s"${e.elmType} of a ${s.tpe.show}")
    }
    val ((al, ah), (bl, bh)) = (bounds(a), bounds(b))
    body(al, ah, bl, bh, (o, x, y) => pointCompare(o, rank)(x, y))
  }

  /** The type of element `path` of tuple type `m`, if it has one. */
  private def tupleField(m: CqlType, path: String): Option[CqlType] = m match {
    case TupleType(es) => es.collectFirst { case (n, et) if n == path => et }
    case _             => None
  }

  /** Whether `from` and `to` are tuples of the same element names, so `from` is `to` element by element. */
  private def sameNamesTuples(from: CqlType, to: CqlType): Boolean = (from, to) match {
    case (TupleType(xs), TupleType(ys)) => xs != ys && xs.map(_._1) == ys.map(_._1)
    case _                              => false
  }

  /** A Date read as a DateTime where the two meet: the value is the same. */
  private def retype(s: Scalar, t: CqlType): Scalar = if (s.tpe == t) s else coerceAny(s, t)

  /** `a` moved by `n` of calendar unit `u`. A unit that is not a calendar unit is refused. */
  private def calendar(e: Expr, a: Expr, n: BigDecimal, u: String, minus: Boolean): Scalar = {
    if (!TemporalForms.isCalendarUnit(u)) refuse(e, s"date arithmetic in the unit '$u'")
    if (!n.isValidInt) refuse(e, s"date arithmetic by the quantity $n, which is not an Integer")
    Op(ScalarOp.AddCalendar(u, minus), Seq(temporalArg(e, a), Const(SqlExpr.int(n.toInt), IntegerType)), typeOf(e))
  }

  /** Operand `a` of `e`, a Date or DateTime. */
  private def temporalArg(e: Expr, a: Expr): Scalar = {
    val s = scalar(a)
    if (isTemporal(s.tpe)) s
    else if (s.tpe == AnyType) coerce(s, typeOf(a), a)
    else refuse(e, s"${e.elmType} of a ${s.tpe.show}")
  }

  /** `op` over Date or DateTime points `a` and `b`, at precision `p` when one is named. */
  private def atPrecision(o: ScalarOp, e: Expr, a: Expr, b: Expr, p: Option[String]): Scalar = {
    val rank = p.map(n => DateTimePrecision.byName(n).getOrElse(refuse(e, s"the precision $n")).rank)
    val (sa, sb) = (scalar(a), scalar(b))
    val t = if (sa.tpe == AnyType) sb.tpe else sa.tpe
    Op(ScalarOp.AtPrecision(o, rank), Seq(coerce(sa, t, a), coerce(sb, t, b)), BooleanType)
  }

  /** A Date or DateTime built from literal components, or from null ones. HL7 CQL 1.5.3 Reference, Types, Date and
    * DateTime: a null year makes it null, and null components after the last given one leave it at that precision
    * (`DateTime(2001, 1, 1, null)` is a day). A null component before a given one fails. */
  private def temporalLiteral(e: Expr, parts: Seq[Expr], offsetHours: Option[BigDecimal]): Scalar = {
    def isLiteral(p: Expr) = p match {
      case Literal(_, Some(_)) | NullExpr() | As(NullExpr(), _, _, _) => true
      case _                                                         => false
    }
    // LANG-DATETIME-COMPONENT: a component computed per row (`year from start of "Measurement Period"`) is an Integer
    // read at run time, so the precision is the run of components that are not null there.
    if (!parts.forall(isLiteral)) return Op(ScalarOp.MakeTemporal(offsetHours.map(h => (h * 60).toIntExact)),
      parts.map {
        case NullExpr() | As(NullExpr(), _, _, _) => Const(SqlExpr.Cast(SqlExpr.Null, "INT"), IntegerType)
        case p                                    => coerce(scalar(p), IntegerType, p)
      }, typeOf(e))
    val values = parts.map {
      case Literal(_, Some(raw)) => Some(raw.toIntOption.getOrElse(refuse(e, s"the component $raw")))
      case _                     => None
    }
    val known = values.takeWhile(_.isDefined).flatten
    if (values.drop(known.size).exists(_.isDefined)) refuse(e, s"a ${e.elmType} with a null component before a given one")
    if (known.isEmpty) Const(SqlExpr.Cast(SqlExpr.Null, TemporalForms.SqlType), typeOf(e))
    else Const(TemporalForms.literal(known, offsetHours.map(h => (h * 60).toIntExact)), typeOf(e))
  }

  /** HL7 CQL 1.5.3 Reference, Type Operators, ToDateTime and ToDate: a Date as a DateTime keeps its value, and text
    * is read as CQL date-time text, null when it is none. */
  private def temporalOf(e: Expr, a: Expr): Scalar = {
    val (s, t) = (scalar(a), typeOf(e))
    s.tpe match {
      case StringType | AnyType =>
        val read = Op(ScalarOp.FromText, Seq(coerce(s, StringType, a)), DateTimeType())
        if (t == DateType()) Op(ScalarOp.DateFrom, Seq(read), t) else read
      case DateType(_) if t == DateTimeType() => coerceAny(s, t)
      case from if from == t => s
      case from => refuse(e, s"a conversion from ${from.show} to ${t.show}")
    }
  }
}
