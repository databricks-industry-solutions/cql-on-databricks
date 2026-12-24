package com.databricks.cql.plan

import com.databricks.cql.ir.{CqlType, Retrieve}
import com.databricks.cql.transpiler.emit.SqlExpr

/** ARCH-PLAN-DAG: the relational lowering's logical plan. Each node is an immutable value whose identity is its kind,
  * its parameters and its children, so two equal nodes are one node. The plan holds no statement and no cut:
  * `PlanEmit` writes SQL from the finished plan and places the cuts. Two nodes hold an encoding: a [[Scalar.Const]] is
  * a literal in the value encoding, and [[ScalarOp.Stored]] is a value in the result encoding. */
sealed trait Scalar extends Product {
  /** The node's CQL type, the translator's where it gave one (ARCH-TYPE-DIRECTED-LOWER). */
  def tpe: CqlType

  /** The structural hash, computed once per node, since a plan is a DAG whose tree can be far larger than it. */
  override lazy val hashCode: Int = scala.util.hashing.MurmurHash3.orderedHash(productIterator, productPrefix.hashCode)

  /** The query binders this value reads that it does not bind itself, computed once per node. A value with none is
    * one value per subject. */
  lazy val free: Set[String] = this match {
    case Scalar.Element(a, _)          => Set(a)
    case Scalar.Op(_, args, _)         => args.iterator.flatMap(_.free).toSet
    case Scalar.MakeList(elems, _)     => elems.iterator.flatMap(_.free).toSet
    case Scalar.Reduce(_, rel, args, _) => rel.free ++ args.iterator.flatMap(_.free)
    case _: Scalar.Const | _: Scalar.DefineValue | _: Scalar.Context => Set.empty
  }
}

object Scalar {
  /** A literal, already in the value encoding (`SqlScalarForms.literal`). A null literal carries its expected type. */
  final case class Const(sql: SqlExpr, tpe: CqlType) extends Scalar

  /** The value of define `name` for the subject being evaluated. A list define's value is its array. */
  final case class DefineValue(name: String, tpe: CqlType) extends Scalar

  /** The context resource `name` of the subject being evaluated (`Patient`). */
  final case class Context(name: String, tpe: CqlType) extends Scalar

  /** Operator `op` over `args`. */
  final case class Op(op: ScalarOp, args: Seq[Scalar], tpe: CqlType) extends Scalar

  /** The element a query binds to `alias`: the value of the row of the relation that binds it. */
  final case class Element(alias: String, tpe: CqlType) extends Scalar

  /** A list held as an array of `elems`, in order. `tpe` is the list type. */
  final case class MakeList(elems: Seq[Scalar], tpe: CqlType) extends Scalar

  /** The rows of `rel` reduced to one value per subject by `kind`. `args` are the reduction's operands, one value per
    * subject. */
  final case class Reduce(kind: Reduction, rel: Rel, args: Seq[Scalar], tpe: CqlType) extends Scalar
}

/** A list as a relation: for each subject, rows of an ordinal and a value. The ordinal orders the rows of one
  * subject. It may have gaps (DATA-LIST-ENCODING). */
sealed trait Rel extends Product {
  /** The CQL type of each element. */
  def elem: CqlType

  override lazy val hashCode: Int = scala.util.hashing.MurmurHash3.orderedHash(productIterator, productPrefix.hashCode)

  /** The query binders the relation reads that it does not bind, as for [[Scalar.free]]. */
  lazy val free: Set[String] = this match {
    case Rel.Unnest(list, _)          => list.free
    case _: Rel.Scan | _: Rel.Rows    => Set.empty
    case Rel.Filter(in, a, pred)      => in.free ++ (pred.free - a)
    case Rel.Map(in, a, value, _)     => in.free ++ (value.free - a)
    case Rel.Sort(in, a, keys)        => in.free ++ (keys.iterator.flatMap(_.key.free).toSet - a)
    case Rel.Distinct(in)             => in.free
    case Rel.Concat(l, r, _)          => l.free ++ r.free
    case Rel.InValueSet(in, _)        => in.free
    case Rel.Flatten(in, _)           => in.free
    case Rel.Collapse(in, _)          => in.free
    case Rel.Follow(_, ref)           => ref.free
    case Rel.Except(l, r)             => l.free ++ r.free
    case Rel.Intersect(l, r)          => l.free ++ r.free
    case Rel.Product(srcs, _)         => srcs.iterator.flatMap(_._2.free).toSet
    case Rel.Fold(in, a, acc, start, step, _, _) => in.free ++ start.free ++ (step.free - a - acc)
  }
}

object Rel {
  /** One row per element of the array `list`, the ordinal its position from 0. A null array has no rows. */
  final case class Unnest(list: Scalar, elem: CqlType) extends Rel

  /** The resources retrieve `retrieve` reads for each subject, filtered by its codes and profile, ordered by
    * resource id (DATA-RETRIEVER, LANG-TERMINOLOGY). */
  final case class Scan(retrieve: Retrieve, elem: CqlType) extends Rel

  /** The stored rows of list define `define`. */
  final case class Rows(define: String, elem: CqlType) extends Rel

  /** The rows of `input` where `pred` is true, `alias` bound to each row's value (LANG-QUERY-WHERE). */
  final case class Filter(input: Rel, alias: String, pred: Scalar) extends Rel { def elem: CqlType = input.elem }

  /** `value` for each row of `input`, `alias` bound to the row's value. */
  final case class Map(input: Rel, alias: String, value: Scalar, elem: CqlType) extends Rel

  /** The rows of `input` reordered by `keys`, ties in input order, `alias` bound to each row's value
    * (LANG-QUERY-SORT). */
  final case class Sort(input: Rel, alias: String, keys: Seq[SortKey]) extends Rel { def elem: CqlType = input.elem }

  /** The first row of each value of `input`, in input order. Nulls are equal (LANG-EQUIV). */
  final case class Distinct(input: Rel) extends Rel { def elem: CqlType = input.elem }

  /** The rows of `left`, then the rows of `right`. */
  final case class Concat(left: Rel, right: Rel, elem: CqlType) extends Rel

  /** List Operators, Except: the rows of `left` whose value is in no row of `right`, nulls equal, a resource by its
    * identity. */
  final case class Except(left: Rel, right: Rel) extends Rel { def elem: CqlType = left.elem }

  /** List Operators, Intersect: the rows of `left` whose value is in a row of `right`, as [[Except]] tells values
    * apart. */
  final case class Intersect(left: Rel, right: Rel) extends Rel { def elem: CqlType = left.elem }

  /** LANG-QUERY-MULTISOURCE: every combination of one row of each source, as a tuple of the sources' aliases, ordered
    * by the first source's order, then the second's, and so on. */
  final case class Product(sources: Seq[(String, Rel)], elem: CqlType) extends Rel

  /** List Operators, Flatten: the elements of each row's list, in row order then list order. */
  final case class Flatten(input: Rel, elem: CqlType) extends Rel

  /** EVAL-COLLAPSE-ISLANDS, Interval Operators, Collapse: the intervals of `input` that overlap or meet, merged, in
    * order of their starts, null intervals dropped. Two meet when the later starts on or before the successor of the
    * earlier's end: at the point's own unit, or one `per` unit (`year` to `second`, a `CqlType.DateTimePrecision`
    * rank) when the query names one. */
  final case class Collapse(input: Rel, per: Option[Int]) extends Rel { def elem: CqlType = input.elem }

  /** LANG-REFERENCE-FOLLOW: the rows of `scan`, a retrieve of a type outside the patient compartment (`Location`,
    * `Medication`), whose resource id is `ref`. Such a resource belongs to no subject, so it is found by id. */
  final case class Follow(scan: Scan, ref: Scalar) extends Rel { def elem: CqlType = scan.elem }

  /** LANG-TERMINOLOGY: the rows of `input`, each a System.Code or FHIR Coding, whose system and code are in value set
    * `vsId`. */
  final case class InValueSet(input: Rel, vsId: String) extends Rel { def elem: CqlType = input.elem }

  /** LANG-QUERY-AGGREGATE, HL7 CQL 1.5.3 Reference, Query Evaluation, Aggregate: a fold over the rows of `input` in
    * order. Each step binds `alias` to the row's value and `acc` to the running value, and computes `step`. `start` is
    * the running value before the first step.
    *
    * A fold to one value (`append` false) has one row per input row: the running value after that step, as the one
    * element `v` of a tuple, so a step that gives null is a row. A fold that appends (`append` true) is
    * `R union { step }`: `acc` is the last element of the running list, and the rows are each step's value that is no
    * element of the list before it (List Operators, Union: the distinct elements, the first kept), in order. Its list
    * starts empty, and `start` is that last element, null. */
  final case class Fold(input: Rel, alias: String, acc: String, start: Scalar, step: Scalar, append: Boolean,
                        elem: CqlType) extends Rel
}

/** A sort key: `key`, ascending or descending. Nulls sort lowest (HL7 CQL 1.5.3 Reference, Query Evaluation). */
final case class SortKey(key: Scalar, ascending: Boolean)

/** How a [[Scalar.Reduce]] reduces a relation's rows. Each has one SQL form, in `PlanEmit`. */
sealed trait Reduction

object Reduction {
  /** True when a value is not null. */
  case object Exists extends Reduction
  /** The number of values that are not null. */
  case object Count extends Reduction
  case object First extends Reduction
  case object Last extends Reduction
  /** The one value, null when there are several (LANG-RUNTIME-COND). */
  case object Singleton extends Reduction
  /** The value at zero-based position `args(0)`. */
  case object At extends Reduction
  /** True when a value equals `args(0)`, nulls equal (List Operators, In). */
  case object Contains extends Reduction
  /** The first value that is not null. */
  case object FirstNotNull extends Reduction
  /** The values as an array, in order: an empty array when there are none. A define's list of Date or DateTime values
    * nests them in the result encoding ([[ScalarOp.Stored]]). */
  case object Nest extends Reduction
  case object Sum extends Reduction
  case object Min extends Reduction
  case object Max extends Reduction
  case object Avg extends Reduction
  case object AllTrue extends Reduction
  case object AnyTrue extends Reduction
  /** The middle value in order, or the mean of the middle two for an even count. */
  case object Median extends Reduction
  /** The most frequent value, the least of those that tie. */
  case object Mode extends Reduction
  /** The sample variance (n - 1) and standard deviation, and the population ones (n). */
  case object Variance extends Reduction
  case object StdDev extends Reduction
  case object PopulationVariance extends Reduction
  case object PopulationStdDev extends Reduction
  case object Product extends Reduction
  /** The product to the power of one over the count. */
  case object GeometricMean extends Reduction
}

/** The scalar operators of the plan. Each has one SQL form, in `PlanEmit`. */
sealed trait ScalarOp

object ScalarOp {
  case object And extends ScalarOp
  case object Or extends ScalarOp
  case object Not extends ScalarOp
  case object Xor extends ScalarOp
  case object Implies extends ScalarOp
  case object IsTrue extends ScalarOp
  case object IsFalse extends ScalarOp
  case object IsNull extends ScalarOp
  case object Equal extends ScalarOp
  case object NotEqual extends ScalarOp
  case object Equivalent extends ScalarOp
  case object Less extends ScalarOp
  case object Greater extends ScalarOp
  case object LessOrEqual extends ScalarOp
  case object GreaterOrEqual extends ScalarOp
  case object Add extends ScalarOp
  case object Subtract extends ScalarOp
  case object Multiply extends ScalarOp
  case object Divide extends ScalarOp
  case object Modulo extends ScalarOp
  case object TruncatedDivide extends ScalarOp
  case object Negate extends ScalarOp
  case object Abs extends ScalarOp
  case object Power extends ScalarOp
  case object Floor extends ScalarOp
  case object Ceiling extends ScalarOp
  case object Truncate extends ScalarOp
  /** Round to `scale` places, known at compile time. */
  final case class Round(scale: Int) extends ScalarOp
  case object Exp extends ScalarOp
  case object Ln extends ScalarOp
  /** `args` are the operand and the base. */
  case object Log extends ScalarOp
  case object Predecessor extends ScalarOp
  case object Successor extends ScalarOp
  /** The first operand that is not null. */
  case object Coalesce extends ScalarOp
  /** `args` are condition 1, value 1, condition 2, value 2, and so on, then the value when no condition is true. */
  case object CaseWhen extends ScalarOp
  case object Upper extends ScalarOp
  case object Lower extends ScalarOp
  /** The length of a String. */
  case object Length extends ScalarOp
  case object StartsWith extends ScalarOp
  case object EndsWith extends ScalarOp
  /** `args` are the string, the start and, when given, the length. */
  case object Substring extends ScalarOp
  /** `args` are the pattern and the string. */
  case object PositionOf extends ScalarOp
  case object Concatenate extends ScalarOp
  /** The element `path` (dotted) of a resource or tuple. */
  final case class Field(path: String) extends ScalarOp
  /** A conversion to CQL type `to` (`{urn:hl7-org:elm-types:r1}Decimal`). */
  final case class Convert(to: String) extends ScalarOp

  /** `op` (`Less`, `LessOrEqual`, `Greater`, `GreaterOrEqual` or `Equal`) over two Date or DateTime values, at
    * `precision` (a `CqlType.DateTimePrecision` rank) when one is named. */
  final case class AtPrecision(op: ScalarOp, precision: Option[Int]) extends ScalarOp
  /** A Date or DateTime read from text: a FHIR `date` or `dateTime`, or CQL date-time text. */
  case object FromText extends ScalarOp
  /** A value in the result encoding: what a define publishes. Its type stays the value's CQL type. */
  case object Stored extends ScalarOp
  /** A value read from the result encoding as a value of its type: the reverse of [[Stored]]. */
  case object Restored extends ScalarOp
  /** The date of a Date or DateTime. */
  case object DateFrom extends ScalarOp
  /** HL7 CQL 1.5.3 Reference, Date and Time Operators, Date and DateTime: a value built from its Integer components, year
    * first, some computed. `offsetMinutes` is the DateTime's offset when it gives one; a Date has none. */
  final case class MakeTemporal(offsetMinutes: Option[Int]) extends ScalarOp
  /** Component `rank` (a `CqlType.DateTimePrecision` rank) of a Date or DateTime. */
  final case class Component(rank: Int) extends ScalarOp
  /** LANG-CHOICE-MODEL: choice element `base` of FHIR resource or element type `typeName`, one typed slot per member
    * (`performedDateTime`, `performedPeriod`). It has no value of its own: `is` and `as` read one slot. */
  final case class Choice(typeName: String, base: String) extends ScalarOp
  /** LANG-CHOICE: a choice built by a conditional, `args` as for [[CaseWhen]], each value a member of the choice of its
    * own type. Like [[Choice]] it has no value of its own: `is` and `as` read each branch. */
  case object ChoiceCase extends ScalarOp
  /** EMIT-SQL-FLAT-CHOICE, LANG-CHOICE-RESOURCE: a member, or a tagged choice of some members, as a value of the tagged
    * choice of `members` (in tag order, a resource by its local name): a struct of the member's tag (`__choice`) and
    * one field per member, each null but the one the value is. */
  final case class ToChoice(members: Seq[CqlType]) extends ScalarOp
  /** A tuple of `names`, one element per argument, held as a struct. */
  final case class MakeTuple(names: Seq[String]) extends ScalarOp
  /** LANG-INTERVAL: an interval, `args` its low and high bounds as they count ([[Intervals]]), or, where the library
    * holds them too, its low and high bounds as given and then as they count. `low` and `high` read the given bounds,
    * and `start of`, `end of` and every comparison the ones that count ([[Bound]]). */
  case object MakeInterval extends ScalarOp
  /** The low bound (or the high one, `high`) of an interval as it counts: its start or end ([[MakeInterval]]). */
  final case class Bound(high: Boolean) extends ScalarOp
  /** LANG-TERMINOLOGY: the codings of a FHIR CodeableConcept or Coding, or of a list of them (`list`), as one array of
    * Codings. */
  final case class Codings(concept: Boolean, list: Boolean) extends ScalarOp
  /** LANG-TERMINOLOGY: the System.Code of a FHIR Coding, as FHIRHelpers' ToCode makes it. */
  case object CodeOfCoding extends ScalarOp
  /** The System.Code of a FHIR Coding element of FHIR data: the fields the bound view leaves out are null, as every row of
    * them is (DATA-MODEL-SUBSET). A System Code or Concept the planner builds reads its fields as they are (`CodeOfCoding`). */
  case object FhirCodeOfCoding extends ScalarOp
  /** HL7 CQL 1.5.3 Reference, Interval Operators, Expand: the points of an interval of Integers, or the days of an
    * interval of Dates as SQL dates (`date`), one unit apart from the low to the high. Null for a null interval. A
    * null bound has no end to expand to, so it raises an error, as the CQF reference does. */
  final case class ExpandPoints(date: Boolean) extends ScalarOp
  /** A SQL date as a Date value of day precision. */
  case object DayValue extends ScalarOp
  /** LANG-TERMINOLOGY, Comparison Operators, Equivalent: a FHIR CodeableConcept equivalent to a concept of `codes`
    * (system, code): one of its codings has a system and code of one of them. Never null. */
  final case class ConceptHas(codes: Seq[(String, String)]) extends ScalarOp
  /** String Operators, Split: the parts of a string at separator `separator`, a literal. */
  final case class Split(separator: String) extends ScalarOp
  /** String Operators, Split, and List Operators, Last: the last part of a string at separator `separator`, a literal
    * that cannot overlap itself (`SqlScalarForms.lastPartIsSubstringIndex`). */
  final case class LastPart(separator: String) extends ScalarOp
  /** FHIRHelpers 4.0.1, ToQuantity: a FHIR Quantity as a System Quantity, `STRUCT<value, unit>`. */
  case object FhirQuantity extends ScalarOp
  /** HL7 CQL 1.5.3 Reference, Quantity Operators, ConvertQuantity: a Quantity in unit `unit`. */
  final case class ConvertUnit(unit: String) extends ScalarOp
  /** A Date or DateTime moved by a Quantity whose unit is known only per row: back when `minus`. */
  final case class AddQuantity(minus: Boolean) extends ScalarOp
  /** A Date or DateTime moved by an Integer count of calendar unit `unit` (`month`, `d`): back when `minus`. */
  final case class AddCalendar(unit: String, minus: Boolean) extends ScalarOp
  /** Predecessor or Successor (`minus`) of a Date, DateTime or Time written in CQL, an error past the type's range. An
    * open interval bound and a collapse's step use [[Predecessor]] and [[Successor]], which do not check the range. */
  final case class TemporalStep(minus: Boolean) extends ScalarOp
  /** Precision of a Date, DateTime or Time, as its digit count. `time` for a Time. */
  final case class TemporalPrecision(time: Boolean) extends ScalarOp
  /** LowBoundary or HighBoundary of a Date, DateTime or Time at precision `rank` (a `CqlType.DateTimePrecision` rank). */
  final case class TemporalBoundary(high: Boolean, rank: Int) extends ScalarOp
  /** LowBoundary or HighBoundary of a Decimal: the value plus `padding`, the amount that fills its places to the
    * precision (zero for the low boundary). */
  final case class DecimalBoundary(padding: BigDecimal) extends ScalarOp
  /** LANG-TERMINOLOGY, Comparison Operators, Equivalent, over two concepts, each a Concept or a CodeableConcept with a
    * `coding` array: true when a coding of one has the system and code of a coding of the other. Both null is true, one
    * null is false (HL7 CQL 1.5.3 Reference, Comparison Operators). */
  case object ConceptOverlap extends ScalarOp
  /** The count of `unit` (a `timestampdiff` unit) between two Date or DateTime values: the whole periods, or the unit
    * boundaries crossed when `difference`. `rank` is the unit's precision. `high` picks an end of the uncertainty
    * interval, `None` the one value (LANG-INTERVAL-UNCERTAINTY). */
  final case class Between(difference: Boolean, unit: String, rank: Int, high: Option[Boolean]) extends ScalarOp
}

/** A define the plan computes once per subject. */
sealed trait DefinePlan {
  def name: String
  /** The define's CQL type. */
  def tpe: CqlType
}

/** A define whose value is one value per subject. A list of scalars is its array. */
final case class ValueDefine(name: String, value: Scalar) extends DefinePlan { def tpe: CqlType = value.tpe }

/** A list define stored as its rows: a list of resources, as the array lowering stores it. */
final case class RowsDefine(name: String, rows: Rel) extends DefinePlan {
  def tpe: CqlType = CqlType.ListType(rows.elem)
}

/** A library's plan: its defines in dependency order, and the form its intervals take ([[Intervals]]). */
final case class LibraryPlan(defines: Seq[DefinePlan], intervals: Intervals = Intervals(asGiven = false))

/** LANG-INTERVAL: the form a library's intervals take. Each holds its bounds as they count (HL7 CQL 1.5.3 Reference,
  * Interval Operators, Start and End): a closed null bound is the point type's minimum or maximum, an open bound its
  * successor or predecessor, and an open null bound unknown (null). A library that reads an interval's `low` or `high`
  * holds its bounds as given too (`asGiven`), `low` and `high` beside `start` and `end`. One that does not holds only
  * the bounds as they count, as `low` and `high`, which keeps its SQL the size it was. */
final case class Intervals(asGiven: Boolean) {
  /** The field of the bound as it counts, the low one or (`high`) the high one. */
  def counted(high: Boolean): String = if (asGiven) { if (high) "end" else "start" } else { if (high) "high" else "low" }
}
