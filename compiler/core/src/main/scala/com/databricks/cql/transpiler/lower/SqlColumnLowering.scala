package com.databricks.cql.transpiler.lower

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.ir.{Case => CqlCase, _}
import com.databricks.cql.sema.{FhirModel, Ucum, ViewSlots}
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.emit.SqlNames

/** SQL-target scalar lowering (EMIT-SQL-EXECUTE): the SQL twin of the compiler's `ColumnLowering`. A
  * pure function from a scalar kernel `Expr` to a [[SqlExpr]] (SQL AST) — never a Spark `Column` and
  * never a Connect proto. The semantic ALGORITHMS are copied from `ColumnLowering` verbatim (CQL 3VL,
  * precision-aware temporal comparison, canonical-string dates, UCUM quantity algebra, interval/Allen
  * relations, discriminated Choice); only the target type changes, via a small operator DSL so the port
  * reads 1:1 with the original.
  *
  * WHY THIS FIXES THE OOM: in `ColumnLowering` these towers are inlined into a share-free proto and
  * re-serialized thousands of times (one measure's `Patient.birthDate` tower x5546). Here each is a
  * [[SqlExpr]] the frame lowering (Phase 3) binds to ONE CTE/column referenced by name.
  *
  * Total by rejection: an unmodeled node raises `UnsupportedNode` (CORE-NO-SILENT-MISLOWER). The
  * heterogeneous-RESOURCE Choice handle (ARCH-RESOURCE-HANDLE) and Query (SqlQueryLowering, Phase 3) are
  * the two remaining frontiers. */
object SqlColumnLowering {

  type RefResolver = String => SqlExpr
  private[lower] val rejectRefs: RefResolver = name =>
    throw UnsupportedNode("ExpressionRef", s"unresolved reference '$name' (lower a define DAG with a resolver)")
  private val rejectAlias: RefResolver = name =>
    throw UnsupportedNode("AliasRef", s"query alias '$name' referenced outside a query")

  /** A SQL sub-expression hoister — binds a duplication-prone sub-expression to a named CTE/column and
    * returns a reference. Default identity (the frame lowering wires the real binding in Phase 3). */
  type Hoister = SqlExpr => SqlExpr
  private[lower] val noHoist: Hoister = identity

  private type TConst = Option[String]

  private val FhirPrimitiveConversions: Set[String] =
    Set("ToString", "ToBoolean", "ToInteger", "ToLong", "ToDecimal", "ToTime")

  private sealed trait Cmp
  private case object Lt extends Cmp; private case object Gt extends Cmp
  private case object Le extends Cmp; private case object Ge extends Cmp
  private case object Eq extends Cmp; private case object Ne extends Cmp
  private case object Equiv extends Cmp

  // A tiny operator DSL so the port reads like the Column original. Every binary infix is parenthesized
  // by the renderer, so precedence is always explicit.
  private implicit class Ops(private val e: SqlExpr) extends AnyVal {
    def ===(o: SqlExpr): SqlExpr = Infix("=", e, o)
    def =!=(o: SqlExpr): SqlExpr = Infix("<>", e, o)
    def <(o: SqlExpr): SqlExpr = Infix("<", e, o)
    def >(o: SqlExpr): SqlExpr = Infix(">", e, o)
    def <=(o: SqlExpr): SqlExpr = Infix("<=", e, o)
    def >=(o: SqlExpr): SqlExpr = Infix(">=", e, o)
    def &&(o: SqlExpr): SqlExpr = Infix("AND", e, o)
    def ||(o: SqlExpr): SqlExpr = Infix("OR", e, o)
    def <=>(o: SqlExpr): SqlExpr = Infix("<=>", e, o)
    def +(o: SqlExpr): SqlExpr = Infix("+", e, o)
    def -(o: SqlExpr): SqlExpr = Infix("-", e, o)
    def *(o: SqlExpr): SqlExpr = Infix("*", e, o)
    def /(o: SqlExpr): SqlExpr = Infix("/", e, o)
    def %(o: SqlExpr): SqlExpr = Infix("%", e, o)
    def unary_! : SqlExpr = Prefix("NOT", e)
    def isNull: SqlExpr = Postfix(e, "IS NULL")
    def isNotNull: SqlExpr = Postfix(e, "IS NOT NULL")
    def getField(n: String): SqlExpr = Field(e, n)
    def cast(t: String): SqlExpr = Cast(e, sqlType(t))
    def substr(pos: SqlExpr, len: SqlExpr): SqlExpr = Call("substr", Seq(e, pos, len))
  }

  private def ifc(c: SqlExpr, t: SqlExpr, e: SqlExpr): SqlExpr = CqlSql.caseWhen(Seq(c -> t), e)
  private def whenChain(pairs: Seq[(SqlExpr, SqlExpr)], orElse: SqlExpr): SqlExpr = CqlSql.caseWhen(pairs, orElse)
  private val nullBool: SqlExpr = Cast(Null, "BOOLEAN")

  // A tiny indirection so a bare `Case` never collides with the IR's `Case` (renamed CqlCase on import).
  private object CqlSql {
    def caseWhen(pairs: Seq[(SqlExpr, SqlExpr)], orElse: SqlExpr): SqlExpr = SqlExpr.Case(pairs, Some(orElse))
  }

  private def sqlType(ddl: String): String = ddl.trim.toLowerCase match {
    case "int"           => "INT"
    case "long"          => "BIGINT"
    case "string"        => "STRING"
    case "boolean"       => "BOOLEAN"
    case "timestamp_ntz" => "TIMESTAMP_NTZ"
    // A struct or array type keeps its field names as written: upper-casing them renames the fields of the value
    // (a choice's Quantity member would return `VALUE` and `UNIT`). LANG-CHOICE.
    case other if other.contains("<") => other
    case other           => other.toUpperCase
  }

  /** The `op` token each `Cmp` maps to for the `cql_temporal_cmp` opaque UDF (EMIT-SQL-TEMPORAL-UDF-OPAQUE). */
  private def cmpOp(kind: Cmp): String = kind match {
    case Lt => "lt"; case Gt => "gt"; case Le => "le"; case Ge => "ge"
    case Eq => "eq"; case Ne => "ne"; case Equiv => "equiv"
  }

  // ---------------------------------------------------------------------------
  // Equivalence (`LANG-EQUIV`) — ONE primitive for `~`.
  //
  // NOTE the boundary, which is easy to get wrong: `distinct` and list `in`/`contains` are defined on
  // EQUALITY, not equivalence ("the distinct operator returns the given list with duplicates
  // eliminated using equality semantics"; "the in operator for lists returns true if the given element
  // is in the given list using equality semantics"). Equivalence-based membership exists in the
  // reference only behind an opt-in compatibility option. So those operators correctly stay
  // on Spark's native `array_distinct`/`array_contains` and must NOT be routed through the equivalence
  // primitive below — doing so makes `'diabetes' in { 'Diabetes' }` wrongly true.
  // ---------------------------------------------------------------------------

  /** STRING equivalence normalization: case- and locale-insensitive, with whitespace normalized.
    *
    * "Normalizing whitespace" is defined per CHARACTER — the CQL Reference (and FHIRPath, which it
    * inherits from) says "all whitespace characters are treated as equivalent", over the whitespace
    * lexical element `[ \t\r\n]`. It does NOT collapse runs and does NOT trim, so `'a b' ~ 'a  b'` and
    * `'Diabetes ' ~ 'Diabetes'` are both FALSE; only `'a\tb' ~ 'a b'` is true. HL7's own fhirpath.js
    * settled on this same reading ("treats different Unicode whitespace characters and ordinary spaces
    * as identical and does not collapse consecutive spaces"), so a run-collapsing/trimming variant
    * would be a deliberate divergence from the spec, not a stricter reading of it.
    *
    * CONF-REF-DEVIATION: the Java CQF reference (`EquivalentEvaluator`, 4.8.0) compares strings with a
    * bare `equalsIgnoreCase` and so does NOT normalize whitespace at all — it returns false for
    * `'a\tb' ~ 'a b'`. This engine follows the SPEC there; the divergence is declared on the
    * `Comparison` fixture rather than quietly matching an upstream bug. */
  private[lower] def normalizeString(e: SqlExpr): SqlExpr =
    Call("regexp_replace", Seq(Call("lower", Seq(e)), str("[ \\t\\r\\n]"), str(" ")))

  /** Equivalence at a CQL type, as a reusable two-argument comparison — the ONE place a type's
    * equivalence rule lives, so the `~` arms cannot drift apart. Total by construction (`<=>`):
    * equivalence NEVER returns null. Types whose equivalence needs the operand IR (precision-aware
    * temporals, dimensional quantities, Code/Concept) keep their dedicated `Equivalent` arms in
    * [[lower]] and reach here only as `<=>` on the already canonical struct/string encoding. */
  private[lower] def equivAt(t: CqlType): (SqlExpr, SqlExpr) => SqlExpr = t match {
    case StringType  => (a, b) => normalizeString(a) <=> normalizeString(b)
    case DecimalType => (a, b) => Call("round", Seq(a, int(2))) <=> Call("round", Seq(b, int(2)))
    case _           => (a, b) => a <=> b
  }

  def lower(expr: Expr,
            resolveRef: RefResolver = rejectRefs,
            resolveAlias: RefResolver = rejectAlias,
            typeOf: Expr => CqlType = _ => AnyType,
            hoist: Hoister = noHoist,
            hoistT: Hoister = noHoist,
            temporalUdf: Boolean = false): SqlExpr = {
    val lowered = new java.util.IdentityHashMap[Expr, SqlExpr]() // each IR node's lowering ([[go]])

    def isDate(e: Expr): Boolean = typeOf(e) match { case _: DateType | _: DateTimeType | _: TimeType => true; case _ => false }
    def isDateType(t: CqlType): Boolean = t match { case _: DateType | _: DateTimeType | _: TimeType => true; case _ => false }
    def isQuantity(e: Expr): Boolean = typeOf(e) match { case _: QuantityType => true; case _ => false }
    // A System.Quantity (or a FHIR quantity-family datatype) is a STRUCT with a numeric `value` FIELD, so
    // `.value` reads that field — NOT the `navigate` FHIR-primitive-`value` unwrap (which would return the
    // whole struct). E.g. `dose.value` / `quantity.value` in a medication-request period helper.
    def isQuantityLikeType(t: CqlType): Boolean = t match {
      case _: QuantityType => true
      case NamedType(n)    => Set("Quantity", "SimpleQuantity", "Age", "Count", "Distance", "Duration", "MoneyQuantity")(n)
      case _               => false
    }
    def isInterval(e: Expr): Boolean = typeOf(e) match { case _: IntervalType => true; case _ => false }
    def isRatio(e: Expr): Boolean = typeOf(e) == RatioType
    def isCode(e: Expr): Boolean = typeOf(e) == NamedType("Code")
    def isChoice(e: Expr): Boolean = typeOf(e) match { case _: ChoiceType => true; case _ => false }
    def isList(e: Expr): Boolean = typeOf(e) match { case _: ListType => true; case _ => false }
    def elementOfList(e: Expr): CqlType = typeOf(e) match { case ListType(t) => t; case _ => AnyType }
    def choiceMembers(e: Expr): Seq[CqlType] = typeOf(e) match { case ChoiceType(m) => m; case _ => Nil }
    // The Choice member `Interval<Point>` whose POINT type matches `asType` — for a helper library's fluent
    // `onsetSpan`'s `choice.low as <Point>` / `choice.high as <Point>` over a `Choice<…, Interval<DateTime>,
    // Interval<Quantity>, …>`: `as Quantity` selects the `Interval<Quantity>` arm, `as DateTime` the
    // `Interval<DateTime>` arm. `None` when the base is not such a Choice (so a plain interval falls through).
    def choiceIvArm(base: Expr, asType: String): Option[CqlType] = {
      val pt = choiceTag(CqlType.parse(asType))
      choiceMembers(base).collectFirst { case m @ IntervalType(p) if choiceTag(p) == pt => m }
    }

    // --- `~` between a FHIR CodeableConcept/Coding and a resolved concept: coding membership. ---
    def conceptEquiv(cc: Expr, codes: Seq[(String, String)]): SqlExpr = {
      val col = asConcept(go(cc), typeOf(cc)); val coding = col.getField("coding")
      val pred =
        if (codes.isEmpty) bool(false)
        else codes.map[SqlExpr] { case (sys, code) =>
          Call("exists", Seq(coding, Lambda(Seq("x"),
            (Field(Col("x"), "system") === str(sys)) && (Field(Col("x"), "code") === str(code)))))
        }.reduce(_ || _)
      ifc(col.isNull || coding.isNull, bool(false), Call("coalesce", Seq(pred, bool(false))))
    }

    // CQL Reference, Arithmetic Operators, Floor, Ceiling, Truncate: an Integer, null when the result does not fit one
    // (LANG-RUNTIME-COND). `try_cast` reads its operand once, so a large operand is not copied into the SQL again.
    def toInt32OrNull(c: SqlExpr): SqlExpr = TryCast(c, "INT")
    def step(o: Expr, minus: Boolean): SqlExpr = {
      val d = if (minus) -1 else 1
      // EXEC-SQL-DECIMAL-STEP: the ±1e-8 CQL decimal step lives in the 8th decimal place. Decimal
      // literals lower to DECIMAL(38,8) (`decimal`), and Spark's addition of two (38,8) operands
      // overflows precision 38 and — under allowPrecisionLoss — rounds the result to scale 7,
      // silently erasing the step (1.0 ± 1e-8 → 1.0000000). Narrowing both operands to DECIMAL(28,8)
      // keeps the natural sum at (29,8) so the 8th digit survives.
      val decStep = decimal(BigDecimal("0.00000001") * d).cast("decimal(28,8)")
      typeOf(o) match {
        case IntegerType     => go(o) + int(d)
        case DecimalType     => go(o).cast("decimal(28,8)") + decStep
        case QuantityType(u) => qStruct(qValue(o).cast("decimal(28,8)") + decStep, u.getOrElse("1"))
        case t               => throw UnsupportedNode(if (minus) "Predecessor" else "Successor",
                                  s"stepping a ${t.show} is not yet lowered (only Integer/Decimal/Quantity)")
      }
    }
    def boundValue(valueType: String, min: Boolean): SqlExpr = {
      val ty = valueType.substring(valueType.lastIndexOf('}') + 1)
      ty match {
        case "Integer"  => int(if (min) Int.MinValue else Int.MaxValue)
        case "Decimal"  =>
          val mag = BigDecimal("99999999999999999999.99999999")
          Cast(decimal(if (min) -mag else mag), "DECIMAL(28,8)")
        case "DateTime" => str(if (min) "0001-01-01T00:00:00.000" else "9999-12-31T23:59:59.999")
        case "Date"     => str(if (min) "0001-01-01" else "9999-12-31")
        case "Time"     => str(if (min) "1970-01-01T00:00:00.000" else "1970-01-01T23:59:59.999")
        case t          => throw UnsupportedNode(if (min) "MinValue" else "MaxValue",
                             s"$t bounds are not yet lowered (only Integer/Decimal/Date/DateTime/Time)")
      }
    }

    // --- Quantity helpers (LANG-QUANTITY): struct(value, unit); cross-unit ops use compile-time UCUM. ---
    def qUnit(e: Expr): String = (typeOf(e) match { case QuantityType(u) => u; case _ => None }).getOrElse("1")
    def qValue(e: Expr): SqlExpr = go(e).getField("value")
    // CQL Reference, Arithmetic Operators, Divide; Types, Decimal: a CQL Decimal is DECIMAL(28,8). Both operands are
    // cast to it first: without the casts Spark gives an integer quotient as DOUBLE, and a low-scale decimal quotient
    // only 6 places. The quotient is rounded to 8 places. The CQL spec names no rounding mode and the Java CQF
    // reference floors, so a quotient can differ from the reference by 1 in the 8th place (2/3 is 0.66666667 here,
    // 0.66666666 there). The fixtures declare each such difference as a deviation.
    def decDivide(n: SqlExpr, d: SqlExpr): SqlExpr =
      Call("round", Seq(Cast(n, "DECIMAL(28,8)") / Cast(d, "DECIMAL(28,8)"), int(8)))
    // The unit known at compile time: the quantity's type, or the string literal a `Quantity { value: …, unit: 'hour' }`
    // selector gives it (LANG-QUANTITY), so `date + Quantity { value: Hours, unit: 'hour' }` steps a static slot.
    def qStaticUnit(e: Expr): Option[String] = typeOf(e) match {
      case QuantityType(Some(u)) => Some(u)
      case _ => e match {
        case InstanceExpr(ct, els) if CqlType.parse(ct).isInstanceOf[QuantityType] =>
          els.collectFirst { case TupleElement("unit", Literal(_, Some(u))) => u }
        case _ => None
      }
    }
    def qUnitCol(e: Expr): SqlExpr = qStaticUnit(e).map(str).getOrElse(go(e).getField("unit"))
    def qStruct(value: SqlExpr, unit: String): SqlExpr =
      Struct(Seq("value" -> value.cast("decimal(28,8)"), "unit" -> str(unit)))
    // The System.Quantity UNIT of a FHIR Quantity struct: `Coalesce(code, unit, '1')` — the UCUM `code`
    // FIRST (FHIRHelpers.ToQuantity), then the human-display `unit`, then dimensionless `'1'`. A FHIR
    // Quantity commonly carries `unit`='mmHg' (display) alongside `code`='mm[Hg]' (UCUM); reading `unit`
    // alone yields a non-UCUM string that no cross-unit conversion recognizes, so `<value> 'mm[Hg]'`
    // compares to NULL (a vital-sign measurement reading `mm[Hg]`). LANG-QUANTITY.
    // FHIRHelpers 4.0.1, ToQuantity: the unit is `ToCalendarUnit(Coalesce(code, unit, '1'))`, so a UCUM duration code
    // (`d`, `wk`, `a`, ...) becomes its calendar unit (`day`, `week`, `year`, ...).
    def fhirQuantityUnit(q: SqlExpr): SqlExpr = {
      val u = Call("coalesce", Seq(q.getField("code"), q.getField("unit"), str("1")))
      val calendar = Call("map", SqlColumnLowering.CalendarUnits.flatMap { case (ucum, cal) => Seq(str(ucum), str(cal)) })
      Call("coalesce", Seq(Call("try_element_at", Seq(calendar, u)), u))
    }
    def ucumFactor(u: String): BigDecimal =
      Ucum.factor(u).getOrElse(throw UnsupportedNode("Quantity", s"unmodeled UCUM unit '$u'"))
    def requireCommensurable(ua: String, ub: String): Unit =
      if (!Ucum.commensurable(ua, ub)) throw UnsupportedNode("Quantity", s"incommensurable units '$ua' and '$ub'")
    def quantityCompare(a: Expr, b: Expr)(op: (SqlExpr, SqlExpr) => SqlExpr): SqlExpr =
      (qStaticUnit(a), qStaticUnit(b)) match {
        case (Some(ua), Some(ub)) =>
          requireCommensurable(ua, ub)
          if (ua == ub) op(qValue(a), qValue(b))
          else op(qValue(a) * decimal(ucumFactor(ua)), qValue(b) * decimal(ucumFactor(ub)))
        // One unit known only per row (a FHIR quantity's): scale it to the other's static unit, null when the two are
        // not commensurable (CQL Reference, Comparison Operators: quantities compare in a common unit).
        case (None, Some(ub)) if Ucum.baseFactors(ub).isDefined => op(scaledTo(a, ub), qValue(b))
        case (Some(ua), None) if Ucum.baseFactors(ua).isDefined => op(qValue(a), scaledTo(b, ua))
        case _ => ifc(qUnitCol(a) === qUnitCol(b), op(qValue(a), qValue(b)), Null)
      }
    def scaledTo(q: Expr, target: String): SqlExpr = {
      val (units, t) = Ucum.baseFactors(target).get
      val v = hoist(go(q))
      val factors = Call("map", units.flatMap { case (u, f) => Seq(str(u), decimal(f)) })
      v.getField("value") * Call("try_element_at", Seq(factors, v.getField("unit"))) / decimal(t)
    }
    def quantityArith(a: Expr, b: Expr)(op: (SqlExpr, SqlExpr) => SqlExpr): SqlExpr = {
      val (ua, ub) = (qUnit(a), qUnit(b)); requireCommensurable(ua, ub)
      val target =
        if (ua == ub) ua
        else if (Ucum.factor(ua).getOrElse(BigDecimal(0)) >= Ucum.factor(ub).getOrElse(BigDecimal(0))) ua else ub
      def toTarget(u: String, v: SqlExpr): SqlExpr = if (u == target) v else v * decimal(Ucum.conversion(u, target).get)
      qStruct(op(toTarget(ua, qValue(a)), toTarget(ub, qValue(b))), target)
    }
    def isDurationCmp(a: Expr, b: Expr): Boolean =
      isQuantity(a) && isQuantity(b) && Ucum.isDurationUnit(qUnit(a)) && Ucum.isDurationUnit(qUnit(b))
    def durationEq(a: Expr, b: Expr, eq: Boolean): SqlExpr = {
      val (ua, ub) = (qUnit(a), qUnit(b))
      val decided: Option[SqlExpr] =
        (Ucum.durationPreciseMs(ua), Ucum.durationPreciseMs(ub)) match {
          case (Some(ma), Some(mb)) => Some((qValue(a) * decimal(ma)) === (qValue(b) * decimal(mb)))
          case _ =>
            (Ucum.durationImprecise(ua), Ucum.durationImprecise(ub)) match {
              case (Some(ia), Some(ib)) if ia == ib => Some(qValue(a) === qValue(b))
              case _                                => None
            }
        }
      decided.map(c => if (eq) c else !c).getOrElse(nullBool)
    }
    def durationEquiv(a: Expr, b: Expr): SqlExpr = {
      sealed trait K
      final case class P(ms: BigDecimal) extends K
      case object Y extends K
      case object Mo extends K
      def kind(u: String): K =
        Ucum.durationPreciseMs(u).map(P).orElse(Ucum.durationImprecise(u).map(i => if (i._1 == "year") Y else Mo)).get
      val (va, vb) = (qValue(a), qValue(b))
      val dayMs = BigDecimal(86400000)
      (kind(qUnit(a)), kind(qUnit(b))) match {
        case (P(ma), P(mb))    => (va * decimal(ma)) <=> (vb * decimal(mb))
        case (Y, Y) | (Mo, Mo) => va <=> vb
        case (Y, Mo)           => (va * decimal(BigDecimal(12))) <=> vb
        case (Mo, Y)           => va <=> (vb * decimal(BigDecimal(12)))
        case (Y, P(mb))        => (va * decimal(BigDecimal(365) * dayMs)) <=> (vb * decimal(mb))
        case (P(ma), Y)        => (va * decimal(ma)) <=> (vb * decimal(BigDecimal(365) * dayMs))
        case (Mo, P(mb))       => (va * decimal(BigDecimal(30) * dayMs)) <=> (vb * decimal(mb))
        case (P(ma), Mo)       => (va * decimal(ma)) <=> (vb * decimal(BigDecimal(30) * dayMs))
      }
    }

    // --- Interval helpers (LANG-INTERVAL). ---
    def lo(e: Expr): SqlExpr = hoist(go(e)).getField("low")
    def hi(e: Expr): SqlExpr = hoist(go(e)).getField("high")
    def ivPointType(e: Expr): CqlType = typeOf(e) match { case IntervalType(p) => p; case _ => AnyType }
    def ivIsDate(e: Expr): Boolean = isDateType(ivPointType(e))
    def constTemporal(e: Expr): TConst = e match {
      case DateExpr(parts)     => literalIso(parts, isDateTime = false)
      case DateTimeExpr(parts, None) => literalIso(parts, isDateTime = true)
      case ToDateTimeExpr(o)   => constTemporal(o)
      case Start(IntervalExpr(Some(loB), _, true, _)) => constTemporal(loB)
      case End(IntervalExpr(_, Some(hiB), _, true))   => constTemporal(hiB)
      case _ => None
    }
    final case class Bnd(col: SqlExpr, const: TConst, inf: Option[Boolean])
    def infDir(e: Expr, min: Boolean): Option[Boolean] = ivPointType(e) match {
      case _: DateTimeType | _: DateType | _: TimeType | IntegerType | DecimalType => Some(min)
      case _                                                                       => None
    }
    def ivOperand(e: Expr): (Bnd, Bnd) = e match {
      case iv: IntervalExpr =>
        val loC = if (iv.lowClosed) iv.low.flatMap(constTemporal) else None
        val hiC = if (iv.highClosed) iv.high.flatMap(constTemporal) else None
        if (loC.isDefined && hiC.isDefined) (Bnd(Null, loC, None), Bnd(Null, hiC, None))
        else { val c = hoist(go(e)); (Bnd(c.getField("low"), loC, infDir(e, true)), Bnd(c.getField("high"), hiC, infDir(e, false))) }
      case _ =>
        val c = hoist(go(e)); (Bnd(c.getField("low"), None, infDir(e, true)), Bnd(c.getField("high"), None, infDir(e, false)))
    }
    // Truncate an interval bound to DAY precision — used when the containment POINT was normalized to
    // day (`during day of`, [[In]]): both operands must reach the comparison at the SAME precision, or
    // `temporalCompare`'s "same precision?" tie-breaker treats a day point vs a full-precision bound as
    // UNCERTAIN (null) on a boundary date (the point on the interval's first/last day — a day-precision
    // `during` in a denominator exclusion). A finite col substrs to day; a const string truncates; an open (inf) bound is
    // untouched. Truncating never flips a DECIDED (prefix-differing) compare — only resolves the tie.
    def truncBnd(b: Bnd, rank: Int): Bnd =
      Bnd(if (b.col == Null) b.col else fhirTemporal(b.col, rank, hoist),
          b.const.map(_.take(lenOfRank(rank))), b.inf)
    def truncBndDay(b: Bnd): Bnd = truncBnd(b, DateTimePrecision.Day.rank)
    // LANG-INTERVAL-PRECISION: an Allen relation may NAME the precision it compares at (`X during day of
    // Y`, ELM `precision: "Day"`). The name is a property of the COMPARISON, not the operands, so BOTH
    // sides truncate to it — otherwise `day of` compares whatever precisions the operands happened to
    // arrive at, and a coarse bound against a fine value ties into an UNCERTAIN null (the row then fails
    // its WHERE). That is the opposite of what naming `day of` asks for. Concretely: a Measurement Period
    // bound as `Interval[@2026-01-01, @2026-12-31]` (day) against encounter periods starting
    // `2026-01-01T00:00:00.000` (ms) nulled ALL N clinical encounters in a measure and emptied the
    // denominator, silently. Unnamed (`None`) keeps the prior per-operand behaviour exactly.
    def atPrecision(p: Option[String])(bs: (Bnd, Bnd)): (Bnd, Bnd) =
      p.flatMap(DateTimePrecision.byName) match {
        case Some(prec) => (truncBnd(bs._1, prec.rank), truncBnd(bs._2, prec.rank))
        case None       => bs
      }
    // A point operand that is `start of`/`end of` an interval carries THAT BOUND's open-end infinity.
    // CQL `end of Interval[lo, null]` with a CLOSED null high (an ongoing condition's
    // `onsetSpan`) is +infinity (the max value), NOT a plain null — so `X ends before Y`
    // must be definitively FALSE, not an UNCERTAIN null. Routing the boundary point through the
    // interval's `Bnd` (whose `inf` = `infDir`) lets `cmpPoints` substitute ±infinity for a null open
    // bound; a non-boundary point stays a finite `Bnd` (no infinity), identical to a bare compare.
    def pointBnd(e: Expr): Bnd = e match {
      case Start(iv) if isInterval(iv) => ivOperand(iv)._1
      case End(iv)   if isInterval(iv) => ivOperand(iv)._2
      case _                           => Bnd(go(e), constTemporal(e), None)
    }
    // CQL: an Allen interval relation yields NULL when either INTERVAL operand is itself the NULL interval
    // — as opposed to an interval with a null/unbounded BOUND (which stays ±inf via `infDir`). A whole-null
    // interval lowers to a SQL-NULL struct (a medication-request period helper with no dosage, or any interval
    // PROMOTION of a null source — ElmCodec preserves that null through the Date→DateTime promotion), so
    // short-circuit the bound-comparison to NULL when the operand STRUCT is null. A non-null struct with a
    // null bound is untouched (the CSE cache makes the extra `hoist(go(e))` a no-op reuse). LANG-INTERVAL.
    def ivGuard(es: Expr*)(body: SqlExpr): SqlExpr = {
      val gs = es.collect { case e if isInterval(e) => hoist(go(e)).isNull }
      gs.reduceOption(_ || _).map(g => ifc(g, nullBool, body)).getOrElse(body)
    }

    def temporalCompare(a: SqlExpr, b: SqlExpr, aC: TConst, bC: TConst, inLambda: Boolean = false)(kind: Cmp): SqlExpr = {
      // EMIT-SQL-TEMPORAL-UDF-OPAQUE (opaque): collapse the precision-aware compare tower to one black-box call at
      // its leaves. Only when a RUNTIME operand is involved — two literals stay native so they const-fold
      // (federated-retrieve arm elimination keeps its foldable guards). A scalar compare has no infinity.
      // `inLambda` keeps it native: Databricks forbids catalog UDFs inside a higher-order function's lambda.
      if (temporalUdf && !inLambda && (aC.isEmpty || bC.isEmpty))
        Call(SqlNames.TemporalCmp,
          Seq(aC.map(str).getOrElse(a), int(0), bC.map(str).getOrElse(b), int(0), str(cmpOp(kind))))
      else {
      val sa = aC.map(str).getOrElse(a)
      val sb = bC.map(str).getOrElse(b)
      val la = aC.map(s => int(s.length)).getOrElse(Call("length", Seq(sa)))
      val lb = bC.map(s => int(s.length)).getOrElse(Call("length", Seq(sb)))
      val L  = (aC, bC) match {
        case (Some(x), Some(y)) => int(math.min(x.length, y.length))
        case _                  => Call("least", Seq(la, lb))
      }
      val same = la === lb
      val ta = sa.substr(int(1), L); val tb = sb.substr(int(1), L)
      def tie(decided: SqlExpr): SqlExpr = ifc(same, decided, nullBool)
      val core = kind match {
        case Eq    => ifc(ta === tb, tie(bool(true)), bool(false))
        case Ne    => ifc(ta === tb, tie(bool(false)), bool(true))
        case Lt    => whenChain(Seq((ta < tb) -> bool(true), (ta > tb) -> bool(false)), tie(bool(false)))
        case Gt    => whenChain(Seq((ta > tb) -> bool(true), (ta < tb) -> bool(false)), tie(bool(false)))
        case Le    => whenChain(Seq((ta < tb) -> bool(true), (ta > tb) -> bool(false)), tie(bool(true)))
        case Ge    => whenChain(Seq((ta > tb) -> bool(true), (ta < tb) -> bool(false)), tie(bool(true)))
        case Equiv => ta <=> tb
      }
      val guards =
        if (kind != Eq && kind != Ne) Nil
        else Seq(aC.isEmpty -> sa, bC.isEmpty -> sb).collect { case (true, s) => s.isNull }
      guards.reduceOption(_ || _).map(g => ifc(g, nullBool, core)).getOrElse(core)
      }
    }

    def cmpPoints(a: SqlExpr, aC: TConst, b: SqlExpr, bC: TConst, dateMode: Boolean)
                 (kind: Cmp, aInf: Option[Boolean] = None, bInf: Option[Boolean] = None): SqlExpr = {
      // EMIT-SQL-TEMPORAL-UDF-OPAQUE (opaque): a DATE-mode bound/point compare collapses to one call, carrying each
      // operand's open-end infinity (−1 low / +1 high / 0 finite) so the whole cmpPoints infinity ladder
      // lives in the UDF. Integer/non-date compares and all-const operands stay native (fold/pushdown).
      if (temporalUdf && dateMode && (aC.isEmpty || bC.isEmpty)) {
        def infArg(c: TConst, inf: Option[Boolean]): Int =
          if (c.isDefined) 0 else inf.map(m => if (m) -1 else 1).getOrElse(0)
        Call(SqlNames.TemporalCmp, Seq(
          aC.map(str).getOrElse(a), int(infArg(aC, aInf)),
          bC.map(str).getOrElse(b), int(infArg(bC, bInf)), str(cmpOp(kind))))
      } else {
      val core =
        if (dateMode) temporalCompare(a, b, aC, bC)(kind)
        else kind match {
          case Lt => a < b; case Gt => a > b; case Le => a <= b
          case Ge => a >= b; case Eq => a === b; case Ne => a =!= b; case Equiv => a <=> b
        }
      def pos(inf: Boolean): Int = if (inf) -1 else 1
      def decide(pa: Int, pb: Int): SqlExpr = bool(kind match {
        case Lt => pa < pb; case Le => pa <= pb; case Gt => pa > pb
        case Ge => pa >= pb; case Eq | Equiv => pa == pb; case Ne => pa != pb
      })
      val an = if (aC.isEmpty) aInf.map(d => (a.isNull, pos(d))) else None
      val bn = if (bC.isEmpty) bInf.map(d => (b.isNull, pos(d))) else None
      (an, bn) match {
        case (Some((ac, ap)), Some((bc, bp))) =>
          whenChain(Seq((ac && bc) -> decide(ap, bp), ac -> decide(ap, 0), bc -> decide(0, bp)), core)
        case (Some((ac, ap)), None) => ifc(ac, decide(ap, 0), core)
        case (None, Some((bc, bp))) => ifc(bc, decide(0, bp), core)
        case (None, None)           => core
      }
      }
    }
    def cmpB(a: Bnd, b: Bnd, dateMode: Boolean)(kind: Cmp): SqlExpr =
      cmpPoints(a.col, a.const, b.col, b.const, dateMode)(kind, a.inf, b.inf)
    // A `start of` or `end of` operand reads its null bound as unbounded, as the Allen relations do ([[pointBnd]]), so
    // `end of P > X` is true for a period with no end. A null interval still gives null ([[ivGuard]]).
    def boundaryOf(e: Expr): Option[Expr] = e match {
      case Start(iv) if isInterval(iv) => Some(iv); case End(iv) if isInterval(iv) => Some(iv); case _ => None }
    def isBoundary(e: Expr): Boolean = boundaryOf(e).isDefined
    // A named `precision` (LANG-INTERVAL-PRECISION) truncates both temporal points to it, as [[atPrecision]] does
    // for interval bounds.
    def pointCmp(a: Expr, b: Expr, dateMode: Boolean, precision: Option[String] = None)(kind: Cmp): SqlExpr = {
      val (pa, pb) = if (dateMode) atPrecision(precision)((pointBnd(a), pointBnd(b))) else (pointBnd(a), pointBnd(b))
      ivGuard(Seq(a, b).flatMap(boundaryOf): _*)(cmpB(pa, pb, dateMode)(kind))
    }
    def dateScalarCmp(a: Expr, b: Expr)(kind: Cmp): SqlExpr = pointCmp(a, b, dateMode = true)(kind)

    def sameAs(a: Expr, b: Expr, precision: Option[String]): SqlExpr = {
      val (ca, cb) = (go(a), go(b))
      precision match {
        case None => temporalCompare(ca, cb, constTemporal(a), constTemporal(b))(Eq)
        case Some(name) if temporalUdf && (constTemporal(a).isEmpty || constTemporal(b).isEmpty) =>
          Call(SqlNames.TemporalSamePrec, Seq(ca, cb, int(lenOfRank(precRank(name)))))
        case Some(name) =>
          val pl = int(lenOfRank(precRank(name)))
          val ta = ca.substr(int(1), pl); val tb = cb.substr(int(1), pl)
          whenChain(Seq(
            (ca.isNull || cb.isNull) -> nullBool,
            (Call("length", Seq(ca)) < pl || Call("length", Seq(cb)) < pl) -> nullBool),
            ta === tb)
      }
    }

    def dateArith(a: Expr, b: Expr, minus: Boolean): SqlExpr = {
      val s = a match {
        case _: Property if !typeOf(a).isInstanceOf[DateTimeType] => fhirTemporal(go(a), DateTimePrecision.Day.rank, hoist)
        case _: Property => fhirTemporal(go(a), DateTimePrecision.Millisecond.rank, hoist)
        case _           => go(a)
      }
      // The calendar unit is a RUNTIME value whenever the Quantity comes from DATA rather than a literal:
      // a FHIR `Age`/`Range` bound carries its UCUM code in `code`/`unit` (a helper's age arms —
      // `Patient.birthDate + (choice as Quantity)`), so the TYPE has no static unit. Baking the
      // dimensionless `'1'` fallback there (what `qUnit`'s `getOrElse` yields) made `cql_date_add` return
      // NULL for EVERY age-based interval across the measure corpus — a silent wrong answer, not a loud one
      // (`CORE-NO-SILENT-MISLOWER`). Read the unit off the quantity instead; a statically-known unit
      // (`+ 1 year`, the common case) still emits its literal, byte-unchanged.
      val staticUnit = qStaticUnit(b)
      // With a runtime unit the count AND the unit are read off the SAME quantity struct — bind it once
      // (`ARCH-SQL-CSE`) rather than re-inlining the struct per read.
      val qBound = if (staticUnit.isEmpty) Some(hoist(go(b))) else None
      val n = {
        val v = qBound.map(_.getField("value")).getOrElse(qValue(b)).cast("int")
        if (minus) Prefix("-", v) else v
      }
      val unitArg = staticUnit.map(str).getOrElse(qBound.get.getField("unit"))
      // EMIT-SQL-TEMPORAL-UDF-OPAQUE (opaque): one call folds the unit dispatch + make_interval step + re-truncate.
      if (temporalUdf) return hoistT(Call(SqlNames.DateAdd, Seq(s, n, unitArg)))
      val z = int(0)
      def mk(args: SqlExpr*): SqlExpr = Call("make_interval", args)
      // The unit families `cql_date_add` accepts — (CQL name | UCUM code)* per `make_interval` slot, in
      // slot order (years, months, weeks, days, hours, minutes, seconds); milliseconds ride the seconds
      // slot as a fraction.
      val families: Seq[Seq[String]] = Seq(
        Seq("year", "years", "a"), Seq("month", "months", "mo"), Seq("week", "weeks", "wk"),
        Seq("day", "days", "d"), Seq("hour", "hours", "h"), Seq("minute", "minutes", "min"),
        Seq("second", "seconds", "s"))
      val millis = Seq("millisecond", "milliseconds", "ms")
      def msCount(c: SqlExpr): SqlExpr = c.cast("decimal(28,3)") * decimal(BigDecimal("0.001"))
      // A dimensionless unit yields a NULL interval (mirrors `CqlOps.dateAdd`'s `"1"` arm).
      val nullIv = mk(Cast(Null, "INT"), z, z, z, z, z, z)
      val iv = staticUnit match {
        // Statically known: pick the slot at COMPILE time, emission unchanged.
        case Some(u) =>
          val slot = families.indexWhere(_.contains(u))
          if (slot >= 0) mk(families.indices.map(i => if (i == slot) n else z): _*)
          else if (millis.contains(u)) mk(z, z, z, z, z, z, msCount(n))
          else if (u == "1") nullIv
          else throw UnsupportedNode("Date arithmetic", s"unmodeled duration unit '$u'")
        // Runtime unit on the NATIVE path: DELIBERATELY still a NULL interval — the one place the
        // dimensionless behaviour survives, tracked as `EXEC-SQL-TEMPORAL-RUNTIME-UNIT`.
        //
        // Native lowering is FORCED inside a JOIN ON — Databricks rejects a catalog UDF in the ON clause of
        // a LEFT SEMI/ANTI join (44bd5f1), so `EMIT-SQL-TEMPORAL-UDF-OPAQUE` is switched off there — which
        // is exactly where a helper's age arms sit inside a two-sided `such that`. A runtime
        // unit has no compile-time `make_interval` slot, so honouring it means EMITTING the dispatch — and
        // this expression is re-inlined per use by the let-carrier, with no hoister available inside a
        // JOIN ON, so every count/unit reference re-emits its whole subtree. Three shapes were measured
        // against one measure's 272 KB baseline:
        //   - CASE over eight whole `make_interval` shapes -> 6 MB/statement, OVER the 4 MB emit-size gate
        //   - one `make_interval`, a CASE per slot         -> 4.30 MB total (15.8x), gate passes
        //   - count factored out, unit -> constant via map -> 4.58 MB total (16.9x), gate passes
        // None is shippable. `make_interval` sites go 30 -> 4024 because these arms previously folded to a
        // shared constant NULL and vanished entirely, so making them LIVE multiplies the plan wherever
        // a helper's prevalence-interval function is inlined (another measure likewise 15 KB -> 209 KB, 13.9x). Per-instance the
        // expression is already only ~1 KB — the cost is the SITE COUNT, which no rewrite of this
        // expression can reduce. The fix is to bind the age interval ONCE upstream rather than re-inline it
        // into a join predicate (an `EMIT-SQL-LET-CARRIER` extension), so this stays NULL until that lands
        // instead of shipping a 17x plan.
        //
        // The residual is NARROW: the UDF path above — every retrieve-level projection, i.e. all of the
        // emitted `cql_date_add` sites — is correct, so an age-coded onset/abatement computes properly
        // everywhere except inside a join predicate.
        case None => nullIv
      }
      hoistT(fmtTrunc((tsOf(s) + iv).cast("timestamp_ntz"), Call("length", Seq(s))))
    }
    def tStep(o: Expr, minus: Boolean): SqlExpr = {
      val s = go(o)
      if (temporalUdf) hoistT(Call(SqlNames.TemporalStep, Seq(s, bool(minus))))
      else hoistT(strStep(s, rankOfLen(Call("length", Seq(s))), minus, hoist))
    }

    def precVal(p: Expr): Option[Int] = p match { case Literal(_, Some(n)) => n.toIntOption; case _ => None }
    def isNullish(e: Expr): Boolean = e match {
      case NullExpr() | Literal(_, None) => true
      case As(inner, _, _, _)            => isNullish(inner)
      case Convert(inner, _)             => isNullish(inner)
      case _                             => false
    }
    def decimalScale(e: Expr): Option[Int] = e match {
      case Literal(vt, Some(raw)) if vt.endsWith("Decimal") => Some(raw.dropWhile(_ != '.').drop(1).count(_.isDigit))
      case _                                                => None
    }
    def dateRankFromCount(c: Int): Int = if (c >= 17) 6 else (c - 4) / 2
    def timeRankFromCount(c: Int): Int = if (c >= 9) 6 else c / 2 + 2
    def boundary(v: Expr, p: Expr, high: Boolean): SqlExpr = typeOf(v) match {
      case DecimalType =>
        if (!high) go(v)
        else decimalScale(v) match {
          case Some(sc) =>
            val pp = precVal(p).getOrElse(8)
            val incr = java.math.BigDecimal.ONE.movePointLeft(sc).subtract(java.math.BigDecimal.ONE.movePointLeft(pp))
            // EXEC-SQL-DECIMAL-STEP: same DECIMAL(38,8) addition precision loss as `step` — the pad
            // increment reaches into the 8th decimal (e.g. HighBoundary(1.587, 8) = 1.587 + 0.00099999
            // = 1.58799999). Narrow both operands to DECIMAL(28,8) so the sum stays (29,8), not (38,7).
            go(v).cast("decimal(28,8)") + decimal(BigDecimal(incr)).cast("decimal(28,8)")
          case None if isNullish(v) => Cast(Null, "DECIMAL(28,8)")
          case None => throw UnsupportedNode("HighBoundary", "HighBoundary of a non-literal Decimal is not yet lowered")
        }
      case t if t.isInstanceOf[DateType] || t.isInstanceOf[DateTimeType] || t.isInstanceOf[TimeType] =>
        val cnt = precVal(p).getOrElse(throw UnsupportedNode("Boundary", "temporal boundary needs an explicit precision"))
        val target = if (t.isInstanceOf[TimeType]) timeRankFromCount(cnt) else dateRankFromCount(cnt)
        temporalBoundary(go(v), target, high)
      case t => throw UnsupportedNode(if (high) "HighBoundary" else "LowBoundary", s"boundary of ${t.show} is not yet lowered")
    }
    // The least (or, `high`, the greatest) value of a temporal ISO string `s` at precision rank `target`: its missing
    // components at their first (or last) value (CQL Reference, Date and Time Operators, LowBoundary, HighBoundary).
    // `h` binds its repeated parts; a caller inside a lambda that keeps its carrier shallow passes `noHoist`.
    def temporalBoundary(s: SqlExpr, target: Int, high: Boolean, h: Hoister = hoist, hT: Hoister = hoistT): SqlExpr =
      // EMIT-SQL-TEMPORAL-UDF-OPAQUE (opaque): one call folds the step-up/step-down + re-truncate tower.
      if (temporalUdf) hT(Call(SqlNames.TemporalBoundary, Seq(s, int(target), bool(high))))
      else {
        val ownRank = h(rankOfLen(Call("length", Seq(s)))); val baseTs = tsOf(s)
        val ts = if (!high) baseTs else addUnit(addUnit(baseTs, ownRank, minus = false), int(target), minus = true)
        hT(fmtTrunc(ts, int(lenOfRank(target))))
      }

    // --- Choice (LANG-CHOICE). Discriminated struct(__choice, as<Type>…); scalar members only here. ---
    // A DEGENERATE Choice whose members all share one physical tag (`Choice<Condition, Condition>` — two
    // QI-Core profiles of one resource; a helper library's fluent functions typed over both) does NOT build a
    // discriminated struct: its slots would COLLIDE (two `asFHIR_Condition`) and navigation reads the field
    // DIRECTLY (`collapseChoice`/`dedupByTag` treat it as the plain resource, `hetAliasMembers` -> None). So
    // collapse to the plain value; a genuine multi-tag Choice builds the struct over its DEDUPED members.
    def buildChoice(operand: Expr, members: Seq[CqlType]): SqlExpr = {
      val deduped = dedupByTag(members)
      if (deduped.sizeIs <= 1) go(operand)
      else choiceStructOf(go(operand), choiceTag(typeOf(operand)), deduped)
    }
    def buildChoiceList(operand: Expr, members: Seq[CqlType]): SqlExpr = {
      val deduped = dedupByTag(members)
      if (deduped.sizeIs <= 1) go(operand)
      else {
        val elemTag = choiceTag(typeOf(operand) match { case ListType(el) => el; case t => t })
        Call("transform", Seq(go(operand), Lambda(Seq("x"), choiceStructOf(Col("x"), elemTag, deduped))))
      }
    }
    def isFhirType(t: String): Boolean = t.contains("hl7.org/fhir") || t.startsWith("FHIR.")
    def fhirSlotName(path: String, fhirType: String): String = {
      val tyName = { val a = fhirType.substring(fhirType.lastIndexOf('}') + 1); a.substring(a.lastIndexOf('.') + 1) }
      path + tyName.capitalize
    }
    // DATA-MODEL-SUBSET: whether the bound data holds the `fhirType` slot of choice `path` on the value's owner
    // ([[ViewSlots]]). An owner whose FHIR type is not known here is taken to hold it.
    def slotHeld(src: Option[Expr], scope: Option[String], path: String, fhirType: String): Boolean = {
      val owner = src.map(typeOf).orElse(scope.map(a => typeOf(AliasRef(a))))
      owner match {
        case Some(NamedType(rt)) if FhirModel.isModeled(rt) =>
          val declared = FhirModel.choiceSlots(rt, path)
          val slot = fhirSlotName(path, fhirType)
          !declared.contains(slot) || ViewSlots.choiceSlots(rt, path).contains(slot)
        case _ => true
      }
    }
    def fhirChoiceSlot(src: Option[Expr], scope: Option[String], path: String, fhirType: String): SqlExpr = {
      val slot = fhirSlotName(path, fhirType)
      (src, scope) match {
        case (Some(s), _)    => go(s).getField(slot)
        case (None, Some(_)) => Col(slot)
        case _ => throw UnsupportedNode("As", "FHIR value[x] navigation needs a source expression or scope alias")
      }
    }

    def navigate(base: SqlExpr, segs: List[String]): SqlExpr = segs match {
      case Nil            => base
      case "value" :: Nil => base
      case seg :: rest    => navigate(base.getField(seg), rest)
    }

    // --- Aggregate functions (LANG-AGGREGATE-FUNCTIONS). The list arrives as an array (the frame lowering boxes a
    // relation-encoded list first). CQL Reference, Aggregate Functions: every one ignores null elements, and all
    // but Count, AllTrue and AnyTrue return null for a null list or one with no non-null element. ---
    def nullDec: SqlExpr = Cast(Null, "DECIMAL(28,8)")
    def d28(e: SqlExpr): SqlExpr = Cast(e, "DECIMAL(28,8)")
    def lam1(name: String)(body: SqlExpr => SqlExpr): SqlExpr = Lambda(Seq(name), body(Col(name)))
    def lam2(l: String, r: String)(body: (SqlExpr, SqlExpr) => SqlExpr): SqlExpr =
      Lambda(Seq(l, r), body(Col(l), Col(r)))
    def sizeOf(arr: SqlExpr): SqlExpr = ifc(arr.isNull, int(0), Call("size", Seq(arr)))
    // A quantity with no value is a null element (`null as Quantity` is a struct with a null value).
    def nonNull(arr: SqlExpr, quantity: Boolean): SqlExpr = Call("filter", Seq(arr, lam1("__ag_x") { x =>
      if (quantity) x.isNotNull && x.getField("value").isNotNull else x.isNotNull }))

    // The non-null elements as DECIMAL(28,8), and how many there are.
    final case class Nums(vs: SqlExpr, n: SqlExpr)
    def nums(vs: SqlExpr): Nums = Nums(vs, hoist(sizeOf(vs)))
    def decSum(v: Nums): SqlExpr =
      ifc(v.n === int(0), nullDec,
        Call("aggregate", Seq(v.vs, d28(int(0)), lam2("__ag_acc", "__ag_x")((acc, x) => d28(acc + x)))))
    def decAvg(v: Nums): SqlExpr =
      ifc(v.n === int(0), nullDec, d28(Call("round", Seq(hoist(decSum(v)) / v.n, int(8)))))
    // An even count averages the middle two, as the reference's MedianEvaluator does.
    def decMedian(v: Nums): SqlExpr = {
      val s = hoist(Call("sort_array", Seq(v.vs)))
      val half = Cast(Infix("div", v.n, int(2)), "INT")
      whenChain(Seq(
        (v.n === int(0)) -> nullDec,
        ((v.n % int(2)) === int(1)) -> Call("get", Seq(s, half))),
        d28(Call("round", Seq((Call("get", Seq(s, half - int(1))) + Call("get", Seq(s, half))) / int(2), int(8)))))
    }
    // The sum of squared differences from the mean, then over n - 1 (sample) or n (population). A difference is
    // narrowed to DECIMAL(19,8) so its square keeps 8 places (two DECIMAL(28,8) operands would round to 6).
    def decVariance(v: Nums, population: Boolean): SqlExpr = {
      val mean = hoist(decAvg(v))
      val ssd = hoist(Call("aggregate", Seq(v.vs, d28(int(0)), lam2("__ag_acc", "__ag_x") { (acc, x) =>
        val dx = Cast(x - mean, "DECIMAL(19,8)"); d28(acc + dx * dx) })))
      if (population) ifc(v.n === int(0), nullDec, d28(Call("round", Seq(ssd / v.n, int(8)))))
      else ifc(v.n < int(2), nullDec, d28(Call("round", Seq(ssd / (v.n - int(1)), int(8)))))
    }
    def decStdDev(v: Nums, population: Boolean): SqlExpr = d28(Call("sqrt", Seq(decVariance(v, population))))

    // The most frequent element; a tie goes to the least, as the reference's ModeEvaluator (sort, then a strict
    // `>` on the count) decides it. Elements compare by equality, so precisions that differ never match.
    def modeOf(nn: SqlExpr): SqlExpr = {
      val counted = Call("transform", Seq(Call("array_distinct", Seq(nn)), lam1("__ag_d") { d =>
        Struct(Seq("c" -> Call("size", Seq(Call("filter", Seq(nn, lam1("__ag_y")(_ === d))))), "v" -> d)) }))
      val ranked = Call("array_sort", Seq(counted, lam2("__ag_l", "__ag_r") { (l, r) =>
        val (lc, rc, lv, rv) = (l.getField("c"), r.getField("c"), l.getField("v"), r.getField("v"))
        whenChain(Seq((lc > rc) -> int(-1), (lc < rc) -> int(1), (lv < rv) -> int(-1), (lv > rv) -> int(1)), int(0))
      }))
      Call("get", Seq(ranked, int(0))).getField("v")
    }

    // Min/Max of dates, date-times and times: a left fold that replaces the running value only when the comparison
    // is DECIDED (CQL ordering is precision-aware, so `@2012 < @2012-05` is null and keeps the running value), which
    // is the reference's MinEvaluator/MaxEvaluator fold.
    def temporalExtreme(arr: SqlExpr, max: Boolean): SqlExpr =
      Call("aggregate", Seq(arr, Cast(Null, "STRING"), lam2("__ag_m", "__ag_x") { (m, x) =>
        whenChain(Seq(x.isNull -> m, m.isNull -> x,
          temporalCompare(x, m, None, None, inLambda = true)(if (max) Gt else Lt) -> x), m) }))

    // A product over the non-null elements (CQL Reference, Product). Decimal factors narrow to DECIMAL(19,8) so the
    // product keeps 8 places, which holds for factors below 10^11.
    def productOf(nn: SqlExpr, t: CqlType): SqlExpr = {
      val ty = sqlType(sparkType(t))
      def mul(acc: SqlExpr, x: SqlExpr): SqlExpr =
        if (t == DecimalType) Cast(acc, "DECIMAL(19,8)") * Cast(x, "DECIMAL(19,8)") else acc * x
      Call("aggregate", Seq(nn, Cast(Null, ty), lam2("__ag_acc", "__ag_x") { (acc, x) =>
        ifc(acc.isNull, Cast(x, ty), Cast(mul(acc, x), ty)) }))
    }

    // A list of quantities brought to one unit (LANG-QUANTITY): `vs` the non-null values in `unit`, `nn` the
    // non-null quantities themselves (Min, Max and Mode return one of them), `ok` false when some unit cannot be
    // converted, which makes the result null. A statically known unit needs no conversion. Otherwise the unit is
    // known per row: a list in one unit keeps it (even one the UCUM table lacks), and a mixed list goes to its
    // coarsest unit, as the reference's addition does (`1 'g' + 500 'mg'` is `1.5 'g'`), through the
    // compile-time UCUM factors.
    final case class Qs(nn: SqlExpr, v: Nums, unit: SqlExpr, ok: SqlExpr)
    def quantities(arr: SqlExpr, staticUnit: Option[String]): Qs = {
      val nn = hoist(nonNull(arr, quantity = true))
      def value(x: SqlExpr): SqlExpr = d28(x.getField("value"))
      staticUnit match {
        case Some(u) =>
          Qs(nn, nums(hoist(Call("transform", Seq(nn, lam1("__ag_x")(value))))), str(u), bool(true))
        case None =>
          def unitOf(x: SqlExpr): SqlExpr = Call("coalesce", Seq(x.getField("unit"), str("1")))
          val units = hoist(Call("transform", Seq(nn, lam1("__ag_x")(unitOf))))
          val factorMap = Call("map", Ucum.factors.flatMap { case (u, f) =>
            Seq(str(u), Cast(Lit(f.bigDecimal.toPlainString), "DECIMAL(15,9)")) })
          val coarsest = Call("array_max", Seq(Call("transform", Seq(nn, lam1("__ag_x") { x =>
            Struct(Seq("f" -> Call("element_at", Seq(factorMap, unitOf(x))), "u" -> unitOf(x))) })))).getField("u")
          val unit = hoist(ifc(Call("size", Seq(Call("array_distinct", Seq(units)))) <= int(1),
            Call("get", Seq(units, int(0))), coarsest))
          val toCoarser = Call("map", Ucum.toCoarserFactors(12).flatMap { case (from, to, f) =>
            Seq(str(s"$from|$to"), Cast(Lit(f.bigDecimal.toPlainString), "DECIMAL(13,12)")) })
          val vs = hoist(Call("transform", Seq(nn, lam1("__ag_x") { x =>
            val factor = ifc(unitOf(x) === unit, int(1),
              Call("element_at", Seq(toCoarser, Call("concat", Seq(unitOf(x), str("|"), unit)))))
            d28(value(x) * Cast(factor, "DECIMAL(13,12)")) })))
          val ok = hoist(Call("forall", Seq(vs, lam1("__ag_v")(_.isNotNull))))
          Qs(nn, nums(vs), unit, ok)
      }
    }
    def quantityOf(q: Qs, value: SqlExpr, unit: SqlExpr): SqlExpr =
      ifc(q.ok && value.isNotNull, Struct(Seq("value" -> d28(value), "unit" -> unit)), Null)
    // The element whose converted value is `picked` (the first such, as the reference's strict-comparison folds keep).
    def elementWith(q: Qs, picked: SqlExpr): SqlExpr =
      ifc(q.ok, Call("get", Seq(q.nn, Cast(Call("array_position", Seq(q.v.vs, picked)) - int(1), "INT"))), Null)

    // The list an aggregate reads. A bare `null` list (`AllTrue(null)`) is typed so the higher-order functions
    // accept it.
    def listOperand(src: Expr): SqlExpr = go(src) match {
      case Null => Cast(Null, s"array<${sparkType(elementOfList(src))}>")
      case a    => hoist(a)
    }

    def aggregate(op: AggregateOp, src: Expr): SqlExpr = {
      import AggregateOp._
      val elem = elementOfList(src)
      val arr = listOperand(src)
      def unsupported(why: String): Nothing = throw UnsupportedNode(op.elmType, why)
      op match {
        // AllTrue of a null or empty list is true and AnyTrue is false (the reference agrees).
        case AllTrue => Call("coalesce", Seq(!Call("exists", Seq(arr, lam1("__ag_x")(_ <=> bool(false)))), bool(true)))
        case AnyTrue => Call("coalesce", Seq(Call("exists", Seq(arr, lam1("__ag_x")(_ <=> bool(true)))), bool(false)))
        case _ => elem match {
          case QuantityType(u) =>
            val q = quantities(arr, u)
            op match {
              case Sum      => quantityOf(q, decSum(q.v), q.unit)
              case Avg      => quantityOf(q, decAvg(q.v), q.unit)
              case Median   => quantityOf(q, decMedian(q.v), q.unit)
              case Min      => elementWith(q, Call("array_min", Seq(q.v.vs)))
              case Max      => elementWith(q, Call("array_max", Seq(q.v.vs)))
              case Mode     => elementWith(q, modeOf(q.v.vs))
              case StdDev   => quantityOf(q, decStdDev(q.v, population = false), q.unit)
              case PopulationStdDev => quantityOf(q, decStdDev(q.v, population = true), q.unit)
              // The square of the unit, spelled as `Ucum.squared` spells it.
              case Variance | PopulationVariance =>
                val sq = u.map(s => str(Ucum.squared(s))).getOrElse(ifc(q.unit === str("1"), str("1"), Call("concat", Seq(q.unit, str("2")))))
                quantityOf(q, decVariance(q.v, population = op == PopulationVariance), sq)
              case Product | GeometricMean =>
                unsupported("over quantities needs compound-unit algebra, which is not built")
              case AllTrue | AnyTrue => unsupported("over quantities")
            }
          case t @ (IntegerType | LongType | DecimalType | StringType | _: DateType | _: DateTimeType | _: TimeType | BooleanType) =>
            val numeric = t == IntegerType || t == LongType || t == DecimalType
            def decimals: Nums = nums(hoist(Call("transform", Seq(nonNull(arr, quantity = false), lam1("__ag_x")(d28)))))
            op match {
              case Min | Max if isDateType(t)          => temporalExtreme(arr, max = op == Max)
              case Min | Max if t != BooleanType       => Call(if (op == Max) "array_max" else "array_min", Seq(arr))
              case Mode                                => modeOf(hoist(nonNull(arr, quantity = false)))
              case Sum if t == DecimalType             => decSum(decimals)
              case Sum | Product if t == IntegerType || t == LongType =>
                val ty = sqlType(sparkType(t))
                if (op == Product) productOf(hoist(nonNull(arr, quantity = false)), t)
                else Call("aggregate", Seq(arr, Cast(Null, ty), lam2("__ag_acc", "__ag_x") { (acc, x) =>
                  whenChain(Seq(x.isNull -> acc, acc.isNull -> x), Cast(acc + x, ty)) }))
              case Product if t == DecimalType         => productOf(hoist(nonNull(arr, quantity = false)), t)
              case Avg if numeric                      => decAvg(decimals)
              case Median if numeric                   => decMedian(decimals)
              case Variance if numeric                 => decVariance(decimals, population = false)
              case PopulationVariance if numeric       => decVariance(decimals, population = true)
              case StdDev if numeric                   => decStdDev(decimals, population = false)
              case PopulationStdDev if numeric         => decStdDev(decimals, population = true)
              // GeometricMean(X) = Power(Product(X), 1 / Count(X)) (CQL Reference, GeometricMean), the exponent a
              // CQL Decimal division.
              case GeometricMean if numeric =>
                val nn = hoist(nonNull(arr, quantity = false))
                val n = hoist(sizeOf(nn))
                ifc(n === int(0), nullDec,
                  d28(Call("power", Seq(productOf(nn, DecimalType), Call("round", Seq(decimal(BigDecimal(1)) / n, int(8)))))))
              case _ => unsupported(s"over ${t.show}")
            }
          // A list with no element type: only a list of nulls (or no elements) types this way, and it has no
          // non-null element to aggregate.
          case AnyType => src match {
            case ListExpr(es) if es.forall(isNullish) => Null
            case _ => unsupported("over a list whose element type is unknown")
          }
          case t => unsupported(s"over ${t.show}")
        }
      }
    }

    // EMIT-SQL-EXECUTE: a `let` or an inlined function argument is one IR node at every use, so the IR is a graph whose
    // paths multiply with the uses. Each node lowers once and every path to it reads that lowering, keeping the compile
    // linear in the graph. Within one call the resolvers and hoisters are fixed, so a node's lowering is the same on
    // every path.
    def go(e: Expr): SqlExpr = {
      val hit = lowered.get(e)
      if (hit != null) hit else { val out = goOnce(e); lowered.put(e, out); out }
    }

    def goOnce(e: Expr): SqlExpr = e match {
      case NullExpr()             => Null
      case l: Literal             => literal(l)
      case ExpressionRef(name, _) => resolveRef(name)
      case AliasRef(name)         => resolveAlias(name)
      case QueryLetRef(name)      => resolveAlias(name)

      // --- 3VL logical connectives (LANG-3VL). ---
      case And(a, b)  => go(a) && go(b)
      case Or(a, b)   => go(a) || go(b)
      case Not(o)     => !go(o)
      case IsTrue(o)  => go(o) <=> bool(true)
      case IsFalse(o) => go(o) <=> bool(false)
      case Xor(a, b)  => val (ca, cb) = (go(a), go(b)); ifc(ca.isNull || cb.isNull, Null, ca =!= cb)
      case Implies(a, b) => !go(a) || go(b)

      // --- Concept equivalence (LANG-TERMINOLOGY): coding membership. ---
      case Equivalent(a, ConceptValue(codes)) => conceptEquiv(a, codes)
      case Equivalent(ConceptValue(codes), b) => conceptEquiv(b, codes)

      // --- Ratio comparison (component-wise struct equality). ---
      case Equal(a, b)      if isRatio(a) || isRatio(b) => go(a) === go(b)
      case NotEqual(a, b)   if isRatio(a) || isRatio(b) => go(a) =!= go(b)
      case Equivalent(a, b) if isRatio(a) || isRatio(b) => go(a) <=> go(b)

      // --- System.Code equality (LANG-TERMINOLOGY): element by element, three-valued ([[codeEq]]). ---
      case Equal(a, b)    if isCode(a) || isCode(b) => codeEq(go(a), go(b))
      case NotEqual(a, b) if isCode(a) || isCode(b) => !codeEq(go(a), go(b))

      // --- CQL duration-unit comparison (LANG-QUANTITY). ---
      case Equal(a, b)      if isDurationCmp(a, b) => durationEq(a, b, eq = true)
      case NotEqual(a, b)   if isDurationCmp(a, b) => durationEq(a, b, eq = false)
      case Equivalent(a, b) if isDurationCmp(a, b) => durationEquiv(a, b)

      // --- Dimensional quantity comparison (normalize units, then compare values). ---
      case Equal(a, b)          if isQuantity(a) || isQuantity(b) => quantityCompare(a, b)(_ === _)
      case NotEqual(a, b)       if isQuantity(a) || isQuantity(b) => quantityCompare(a, b)(_ =!= _)
      case Equivalent(a, b)     if isQuantity(a) || isQuantity(b) => quantityCompare(a, b)(_ <=> _)
      case Less(a, b)           if isQuantity(a) || isQuantity(b) => quantityCompare(a, b)(_ < _)
      case Greater(a, b)        if isQuantity(a) || isQuantity(b) => quantityCompare(a, b)(_ > _)
      case LessOrEqual(a, b)    if isQuantity(a) || isQuantity(b) => quantityCompare(a, b)(_ <= _)
      case GreaterOrEqual(a, b) if isQuantity(a) || isQuantity(b) => quantityCompare(a, b)(_ >= _)

      // --- Precision-aware temporal comparison (LANG-INTERVAL). ---
      case Equal(a, b)          if isDate(a) || isDate(b) => dateScalarCmp(a, b)(Eq)
      case NotEqual(a, b)       if isDate(a) || isDate(b) => dateScalarCmp(a, b)(Ne)
      case Equivalent(a, b)     if isDate(a) || isDate(b) => dateScalarCmp(a, b)(Equiv)
      case Less(a, b)           if isDate(a) || isDate(b) => dateScalarCmp(a, b)(Lt)
      case Greater(a, b)        if isDate(a) || isDate(b) => dateScalarCmp(a, b)(Gt)
      case LessOrEqual(a, b)    if isDate(a) || isDate(b) => dateScalarCmp(a, b)(Le)
      case GreaterOrEqual(a, b) if isDate(a) || isDate(b) => dateScalarCmp(a, b)(Ge)
      case SameAs(a, b, prec)   => sameAs(a, b, prec)

      // --- Type-specific equivalence (LANG-EQUIV): String case+whitespace, Decimal to 2 places. Both
      // route through the shared `equivAt` primitive, so the `~` arms cannot drift apart. ---
      case Equivalent(a, b) if typeOf(a) == StringType && typeOf(b) == StringType =>
        equivAt(StringType)(go(a), go(b))
      case Equivalent(a, b) if typeOf(a) == DecimalType || typeOf(b) == DecimalType =>
        equivAt(DecimalType)(go(a), go(b))

      // An Integer or Decimal `start of` / `end of` operand: a null bound is unbounded, as for dates above.
      case Equal(a, b)          if isBoundary(a) || isBoundary(b) => pointCmp(a, b, dateMode = false)(Eq)
      case NotEqual(a, b)       if isBoundary(a) || isBoundary(b) => pointCmp(a, b, dateMode = false)(Ne)
      case Less(a, b)           if isBoundary(a) || isBoundary(b) => pointCmp(a, b, dateMode = false)(Lt)
      case Greater(a, b)        if isBoundary(a) || isBoundary(b) => pointCmp(a, b, dateMode = false)(Gt)
      case LessOrEqual(a, b)    if isBoundary(a) || isBoundary(b) => pointCmp(a, b, dateMode = false)(Le)
      case GreaterOrEqual(a, b) if isBoundary(a) || isBoundary(b) => pointCmp(a, b, dateMode = false)(Ge)
      case Equal(a, b)          => go(a) === go(b)
      case NotEqual(a, b)       => go(a) =!= go(b)
      case Equivalent(a, b)     => go(a) <=> go(b)
      case Less(a, b)           => go(a) < go(b)
      case Greater(a, b)        => go(a) > go(b)
      case LessOrEqual(a, b)    => go(a) <= go(b)
      case GreaterOrEqual(a, b) => go(a) >= go(b)
      case IsNull(o)            => go(o).isNull

      case q: QuantityExpr =>
        Struct(Seq("value" -> Cast(decimal(q.value), "DECIMAL(28,8)"),
                   "unit"  -> q.unit.map(str).getOrElse(Cast(Null, "STRING"))))

      // ELM Instance (LANG-INSTANCE): a typed constructor → the canonical struct of its named element
      // slots. A Quantity/Ratio's value fields cast to the canonical DECIMAL(28,8) so downstream
      // quantity ops read the same schema a `Quantity` literal produces.
      // A System.Code instance builds the struct a declared code lowers to ([[CodeValue]]), its absent elements null.
      case InstanceExpr(classType, elements) if CqlType.parse(classType) == NamedType("Code") =>
        val named = elements.map(e => e.name -> go(e.value)).toMap
        Struct(codeFields.map { case (n, t) => n -> named.getOrElse(n, Cast(Null, t.toUpperCase)) })
      case InstanceExpr(classType, elements) =>
        val isQty = CqlType.parse(classType).isInstanceOf[QuantityType]
        val decimalFields = if (isQty) Set("value") else Set("numerator", "denominator")
        Struct(elements.map { e =>
          val v = go(e.value)
          e.name -> (if (decimalFields.contains(e.name)) v.cast("DECIMAL(28,8)") else v)
        })

      // ELM ConvertQuantity (LANG-QUANTITY): rescale a quantity into `toUnit` via the UCUM table. A
      // static source unit folds to a compile-time factor; a dynamic (runtime-column) unit becomes a
      // CASE over the units commensurable with the target (an unmodeled/incommensurable unit -> null).
      case ConvertQuantity(op, toUnit) =>
        qStaticUnit(op) match {
          case Some(src) =>
            requireCommensurable(src, toUnit)
            qStruct(qValue(op) * decimal(Ucum.conversion(src, toUnit)
              .getOrElse(throw UnsupportedNode("ConvertQuantity", s"no UCUM conversion '$src'->'$toUnit'"))), toUnit)
          case None =>
            val units = Ucum.commensurableUnits(toUnit)
            if (units.isEmpty) throw UnsupportedNode("ConvertQuantity", s"target unit '$toUnit' is unmodeled in UCUM")
            if (temporalUdf) {
              // EMIT-SQL-QUANTITY-UDF (opaque): collapse the UCUM CASE ladder — whose every arm re-embedded
              // the operand quantity struct — to ONE `cql_convert_quantity` call over ONE struct operand.
              // The compiler owns UCUM (ARCH-PURITY: the udf module cannot import `sema.Ucum`), so it passes
              // the unit->factor table as a compile-time literal `map(...)`; the UDF is a lookup × multiply.
              val factorMap = Call("map", units.flatMap(u => Seq(str(u), decimal(Ucum.conversion(u, toUnit).get))))
              // A null quantity converts to null (CQL Reference, Quantity Operators, ConvertQuantity); the UDF's typed
              // argument cannot take a null struct, so the call is guarded.
              val q = hoist(go(op))
              ifc(q.isNull, Null, Call(SqlNames.ConvertQuantity, Seq(q, factorMap, str(toUnit))))
            } else {
              val v = go(op)
              val cases = units.map { u =>
                (v.getField("unit") === str(u)) -> (v.getField("value") * decimal(Ucum.conversion(u, toUnit).get))
              }
              qStruct(SqlExpr.Case(cases, Some(Null)), toUnit)
            }
        }

      case DateExpr(parts)     => dateStruct(parts, isDateTime = false, go)
      case DateTimeExpr(parts, None)    => dateStruct(parts, isDateTime = true, go)
      case DateTimeExpr(parts, Some(h)) => offsetDateTime(parts, h)
      case TimeExpr(parts)     => timeStruct(parts, go)
      case RatioExpr(n, d)     => Struct(Seq("numerator" -> go(n), "denominator" -> go(d)))

      // --- Date/DateTime ± calendar Quantity (temporal), before quantity-quantity arithmetic. ---
      case Add(a, b)      if isDate(a) && isQuantity(b) => dateArith(a, b, minus = false)
      case Subtract(a, b) if isDate(a) && isQuantity(b) => dateArith(a, b, minus = true)
      case Add(a, b)      if isQuantity(a) || isQuantity(b) => quantityArith(a, b)(_ + _)
      case Subtract(a, b) if isQuantity(a) || isQuantity(b) => quantityArith(a, b)(_ - _)
      case Divide(a, b) if isQuantity(a) && isQuantity(b) && qUnit(b) == "1" =>
        val d = qValue(b); ifc(d === int(0), Null, qStruct(decDivide(qValue(a), d), qUnit(a)))
      // CQL Reference, Arithmetic Operators, Divide: the quotient of quantities has the quotient of their units (UCUM).
      // Commensurable units are converted to the dimensionless ratio; others give `a/b`, per row when a unit is
      // known only per row.
      case Divide(a, b) if isQuantity(a) && isQuantity(b) =>
        (qStaticUnit(a), qStaticUnit(b)) match {
          case (Some(ua), Some(ub)) if Ucum.commensurable(ua, ub) =>
            val (va, vb) = if (ua == ub) (qValue(a), qValue(b))
              else (qValue(a) * decimal(ucumFactor(ua)), qValue(b) * decimal(ucumFactor(ub)))
            ifc(vb === int(0), Null, qStruct(decDivide(va, vb), "1"))
          case (Some(ua), Some(ub)) =>
            val vb = qValue(b); ifc(vb === int(0), Null, qStruct(decDivide(qValue(a), vb), s"$ua/$ub"))
          case _ =>
            val (ua, ub) = (qUnitCol(a), qUnitCol(b)); val vb = qValue(b)
            val unit = SqlExpr.Case(Seq((ub === str("1")) -> ua, (ua === ub) -> str("1")),
              Some(Call("concat", Seq(ua, str("/"), ub))))
            ifc(vb === int(0), Null, Struct(Seq("value" -> decDivide(qValue(a), vb).cast("decimal(28,8)"), "unit" -> unit)))
        }
      case Divide(a, b) if isQuantity(a) =>
        val d = go(b); ifc(d === int(0), Null, qStruct(decDivide(qValue(a), d), qUnit(a)))
      case Modulo(a, b) if isQuantity(a) && isQuantity(b) =>
        requireCommensurable(qUnit(a), qUnit(b))
        val vb = if (qUnit(a) == qUnit(b)) qValue(b) else qValue(b) * decimal(Ucum.conversion(qUnit(b), qUnit(a)).get)
        ifc(vb === int(0), Null, qStruct(qValue(a) % vb, qUnit(a)))
      case TruncatedDivide(a, b) if isQuantity(a) && isQuantity(b) =>
        requireCommensurable(qUnit(a), qUnit(b))
        val vb = if (qUnit(a) == qUnit(b)) qValue(b) else qValue(b) * decimal(Ucum.conversion(qUnit(b), qUnit(a)).get)
        val qq = qValue(a) / vb
        ifc(vb === int(0), Null, qStruct(ifc(qq < int(0), Call("ceil", Seq(qq)), Call("floor", Seq(qq))), qUnit(a)))
      // CQL Reference, Arithmetic Operators, Multiply: the product of quantities has the product of their units (UCUM);
      // a dimensionless `'1'` leaves the other unit.
      case Multiply(a, b) if isQuantity(a) && isQuantity(b) && (qStaticUnit(a).isEmpty || qStaticUnit(b).isEmpty ||
          Ucum.product(qStaticUnit(a), qStaticUnit(b)).isDefined) =>
        Ucum.product(qStaticUnit(a), qStaticUnit(b)) match {
          case Some(u) => qStruct(qValue(a) * qValue(b), u)
          case None    =>
            val (ua, ub) = (qUnitCol(a), qUnitCol(b))
            val unit = SqlExpr.Case(Seq((ub === str("1")) -> ua, (ua === str("1")) -> ub),
              Some(Call("concat", Seq(ua, str("."), ub))))
            Struct(Seq("value" -> (qValue(a) * qValue(b)).cast("decimal(28,8)"), "unit" -> unit))
        }
      case (_: Multiply | _: Power | _: TruncatedDivide) if isQuantity(e) =>
        throw UnsupportedNode(e.elmType, "quantity multiply/power (compound-unit algebra) arrives in a later phase")

      // --- Arithmetic. Runtime conditions (÷0, mod 0) become null (LANG-RUNTIME-COND). ---
      case Add(a, b)      => go(a) + go(b)
      case Subtract(a, b) => go(a) - go(b)
      case Multiply(a, b) => go(a) * go(b)
      case Divide(a, b)   => val d = go(b); ifc(d === int(0), Null, decDivide(go(a), d))
      case Modulo(a, b)   => val d = go(b); ifc(d === int(0), Null, go(a) % d)
      case TruncatedDivide(a, b) =>
        val (n, d) = (go(a), go(b)); val qq = n / d
        ifc(d === int(0), Null, ifc(qq < int(0), Call("ceil", Seq(qq)), Call("floor", Seq(qq))))
      case Power(a, b)    => Call("power", Seq(go(a), go(b)))
      case Negate(o) if isQuantity(o) => qStruct(Prefix("-", qValue(o)), qUnit(o))
      case Negate(o)      => Prefix("-", go(o))
      case Abs(o) if isQuantity(o) => qStruct(Call("abs", Seq(qValue(o))), qUnit(o))
      case Abs(o)         => Call("abs", Seq(go(o)))
      case Floor(o)       => toInt32OrNull(Call("floor", Seq(go(o))))
      case Ceiling(o)     => toInt32OrNull(Call("ceil", Seq(go(o))))
      // A decimal cast to an integer truncates toward zero, which is Truncate: one read of the operand.
      case Truncate(o)    => toInt32OrNull(go(o))
      case Round(o, prec) =>
        val scale = prec match {
          case None                      => 0
          case Some(Literal(_, Some(p))) => p.toInt
          case Some(_)                   => throw UnsupportedNode("Round", "non-literal Round precision is not yet lowered")
        }
        Call("round", Seq(go(o), int(scale)))
      case Predecessor(o) if isDate(o) => tStep(o, minus = true)
      case Successor(o)   if isDate(o) => tStep(o, minus = false)
      case Predecessor(o) => step(o, minus = true)
      case Successor(o)   => step(o, minus = false)
      case Precision(o)   =>
        def dateCount(r: Int): Int = if (r <= 5) 4 + 2 * r else 17
        def timeCount(r: Int): Int = if (r <= 5) 2 * (r - 2) else 9
        typeOf(o) match {
          case DateType(Some(p))     => int(dateCount(p.rank))
          case DateTimeType(Some(p)) => int(dateCount(p.rank))
          case TimeType(Some(p))     => int(timeCount(p.rank))
          case DecimalType => o match {
            case Literal(_, Some(raw)) => int(raw.dropWhile(_ != '.').drop(1).count(_.isDigit))
            case _ => throw UnsupportedNode("Precision", "Precision of a non-literal Decimal is not yet lowered")
          }
          case t => throw UnsupportedNode("Precision", s"Precision of ${t.show} is not yet lowered")
        }
      case LowBoundary(v, p)  => boundary(v, p, high = false)
      case HighBoundary(v, p) => boundary(v, p, high = true)
      case Exp(o)             => Call("exp", Seq(go(o)))
      case Ln(o)              => val x = go(o); ifc(x < int(0), Null, Call("ln", Seq(x)))
      case Log(x, base)       =>
        val (xx, bb) = (go(x), go(base)); val lb = Call("ln", Seq(bb))
        ifc(xx <= int(0) || bb <= int(0) || lb === int(0), Null, Call("ln", Seq(xx)) / lb)
      case MinValue(vt)       => boundValue(vt, min = true)
      case MaxValue(vt)       => boundValue(vt, min = false)

      case Coalesce(Seq(list)) if isList(list) =>
        Call("get", Seq(Call("filter", Seq(go(list), Lambda(Seq("x"), Col("x").isNotNull))), int(0)))
      case Coalesce(os)       => Call("coalesce", os.map(go))
      // LANG-DATETIME-OFFSET: text converted to a date-time (ELM `ToDateTime` of a String) is read as a FHIR value is,
      // in the evaluation offset.
      case Convert(o, toType) if toType.endsWith("DateTime") && typeOf(o) == StringType => toEvaluationOffset(go(o))
      case Convert(o, toType) => castScalar(go(o), toType)

      // LANG-TERMINOLOGY: a declared code as a value, the System.Code struct the reference returns (its code, its
      // code system's url and version, its display).
      case CodeValue(system, code, display, version) =>
        def opt(s: Option[String]): SqlExpr = s.map(str).getOrElse(Cast(Null, "STRING"))
        Struct(Seq("system" -> str(system), "version" -> opt(version), "code" -> str(code), "display" -> opt(display),
          "userSelected" -> Cast(Null, "BOOLEAN")))

      // --- Choice / FHIR value[x] / As-Is (order mirrors ColumnLowering). ---
      case As(o, _, _, cts) if cts.nonEmpty =>
        val members = cts.map(CqlType.parse)
        if (isList(o)) buildChoiceList(o, members) else buildChoice(o, members)
      // A helper's fluent `onsetSpan`: `choice.low as <Point>` / `choice.high as <Point>` on a Choice-of-intervals
      // (`Choice<DateTime, Interval<DateTime>, Interval<Quantity>, …>`). Read the bound of the interval ARM
      // whose point type is <Point>, guarded by the discriminator — NOT `.low` off the whole choice struct
      // (which fails analysis: `[FIELD_NOT_FOUND] low in __choice, asDateTime, asInterval_DateTime_, …`).
      // Must precede the generic `As … if isChoice(o)` (which would `go(Property(choice,"low"))` → that read).
      case As(Property(Some(base), _, bound), asType, _, Nil)
          if (bound == "low" || bound == "high") && choiceIvArm(base, asType).isDefined =>
        val m = choiceIvArm(base, asType).get
        val c = hoist(go(base))
        ifc(c.getField("__choice") === str(choiceTag(m)), c.getField(choiceSlot(m)).getField(bound), Null)
      // DATA-MODEL-SUBSET: a slot the bound data does not hold has no value on any row.
      case As(Property(src, scope, path), asType, _, Nil)
          if isFhirType(asType) && FhirModel.isChoiceElement(path) && !slotHeld(src, scope, path, asType) =>
        castScalar(Null, asType)
      case Is(Property(src, scope, path), isType)
          if isFhirType(isType) && FhirModel.isChoiceElement(path) && !slotHeld(src, scope, path, isType) =>
        bool(false)
      case As(Property(src, scope, path), asType, _, Nil) if isFhirType(asType) && FhirModel.isChoiceElement(path) =>
        fhirChoiceSlot(src, scope, path, asType)
      case Is(Property(src, scope, path), isType) if isFhirType(isType) && FhirModel.isChoiceElement(path) =>
        fhirChoiceSlot(src, scope, path, isType).isNotNull
      case As(Property(_, _, _), asType, _, Nil) if isFhirType(asType) => castScalar(Null, asType)
      case Is(Property(_, _, _), isType)         if isFhirType(isType) => bool(false)
      case As(o, asType, _, _) if isChoice(o) =>
        val target = CqlType.parse(asType)
        if (choiceMembers(o).map(choiceTag).contains(choiceTag(target))) {
          // ARCH-SQL-CSE: a choice is tested and cast at every use (`toInterval`'s `is`/`as` per member), so it is
          // built once.
          val c = hoist(go(o))
          ifc(c.getField("__choice") === str(choiceTag(target)), c.getField(choiceSlot(target)), Null)
        } else Null
      // `as Quantity` on an operand that is ALREADY a quantity-family struct (a resolved value[x] slot, a
      // FHIR Quantity element) is NOT a scalar promotion — normalize it to the System.Quantity shape
      // `{value, unit}` (matching FHIRHelpers.ToQuantity), so `.value`/arithmetic and a Coalesce across
      // sibling quantity branches see one struct type (a `Coalesce` over a dose range's end and a dose quantity).
      case As(o, asType, _, Nil) if CqlType.parse(asType).isInstanceOf[QuantityType] && isQuantityLikeType(typeOf(o)) =>
        val q = go(o); Struct(Seq("value" -> q.getField("value").cast("decimal(28,8)"), "unit" -> fhirQuantityUnit(q)))
      // `null as Interval<T>` (LANG-INTERVAL): a typed null interval struct, so the interval operators can read its
      // bounds (an untyped `NULL` has no fields).
      case As(NullExpr(), asType, _, Nil) if CqlType.parse(asType).isInstanceOf[IntervalType] &&
          primitiveSparkType(CqlType.parse(asType)).isDefined =>
        Cast(Null, primitiveSparkType(CqlType.parse(asType)).get)
      case As(o, asType, _, _) => castScalar(go(o), asType)
      case Is(o, isType) if isChoice(o) =>
        Call("coalesce", Seq(hoist(go(o)).getField("__choice") === str(choiceTag(CqlType.parse(isType))), bool(false)))
      // CQL Reference, Type Operators, Is: decided by the operand's static type. An operand whose type is unknown here
      // cannot be decided, so it fails loudly rather than reading as false (CORE-NO-SILENT-MISLOWER).
      case Is(o, isType) if typeOf(o) == AnyType =>
        throw UnsupportedNode("Is", s"cannot decide `is $isType`: the operand's type is unknown (${o.toString.take(160)})")
      case Is(o, isType) => bool(choiceTag(typeOf(o)) == choiceTag(CqlType.parse(isType)))

      // --- EXEC-OPAQUE-UDF: an opaque het-union-nav catalog call the rewrite tagged with the reserved
      // marker library. Lower to a raw `Call(<udf name>, <alias struct>, '<field>')` — Catalyst sees one
      // black-box node, never the per-arm cast/coalesce tree. The struct operand stays a native column
      // (EXEC-NATIVE-DISCRIMINATOR). ---
      case FunctionRef(fn, Some(SqlNames.UdfMarkerLib), Seq(structOperand, Literal(_, Some(field))), _) =>
        Call(fn, Seq(go(structOperand), str(field)))

      // --- FHIR property navigation + FHIRHelpers converters (DATA-RETRIEVER). ---
      case Property(None, Some(_), path) => Col(path)
      // `.value` on a System.Quantity reads the numeric FIELD (a Quantity is a struct with `value`), not
      // the FHIR-primitive `.value` unwrap that `navigate` applies (which returns the whole struct).
      case Property(Some(src), _, "value") if isQuantityLikeType(typeOf(src)) => go(src).getField("value")
      // `.value` on a FHIR date or dateTime (the model info's path for some elements, `AdverseEvent.date.value`) is the
      // System value FHIRHelpers.ToDate or ToDateTime gives, so it is read as they are: at its own precision, with no
      // offset (LANG-DATETIME-OFFSET).
      case Property(Some(src), _, "value") if typeOf(src).isInstanceOf[DateTimeType] =>
        fhirTemporal(go(src), DateTimePrecision.Millisecond.rank, hoist)
      case Property(Some(src), _, "value") if typeOf(src).isInstanceOf[DateType] =>
        fhirTemporal(go(src), DateTimePrecision.Day.rank, hoist)
      // A Concept is kept as the FHIR CodeableConcept it came from (FHIRHelpers.ToConcept lowers as itself), so its
      // `codes` are its codings, each as a System.Code. FHIRHelpers 4.0.1, ToConcept: `codes: concept.coding C return
      // ToCode(C)` (LANG-TERMINOLOGY).
      case Property(Some(src), _, "codes") if typeOf(src) == NamedType("Concept") =>
        Call("transform", Seq(go(src).getField("coding"), Lambda(Seq("__coding"), codeOfCoding(Col("__coding")))))
      // FHIRHelpers 4.0.1, ToConcept: `display: concept.text.value`, so a Concept's display is its CodeableConcept's text.
      case Property(Some(src), _, "display") if typeOf(src) == NamedType("Concept") => go(src).getField("text")
      // LANG-LIST, LANG-CHOICE: an element of a choice of tuple types (a union of tuple lists of different shapes)
      // is read off the member the value holds; a member without the element gives null. HL7 CQL 1.5.3 Author's
      // Guide, Queries: the union of lists of different types is a list of a choice of the types.
      case Property(Some(src), _, path) if isChoice(src) && choiceMembers(src).exists(_.isInstanceOf[TupleType]) =>
        val c = hoist(go(src))
        val segs = path.split("\\.").toList
        val arms = choiceMembers(src).collect {
          case m @ TupleType(es) if es.exists(_._1 == segs.head) =>
            (c.getField("__choice") === str(choiceTag(m))) -> navigate(c.getField(choiceSlot(m)), segs)
        }
        if (arms.isEmpty) Null else SqlExpr.Case(arms, None)
      case Property(Some(src), _, path)  => navigate(go(src), path.split("\\.").toList)
      case FunctionRef("ToDateTime", Some("FHIRHelpers"), Seq(arg), _) => fhirTemporal(go(arg), DateTimePrecision.Millisecond.rank, hoist)
      case FunctionRef("ToDate", Some("FHIRHelpers"), Seq(arg), _)     => fhirTemporal(go(arg), DateTimePrecision.Day.rank, hoist)
      // FHIRHelpers.ToInterval: a null Period is a null interval (`if period is null then null`), so a resource with
      // no period compares to null, not as an interval unbounded at both ends (LANG-INTERVAL).
      case FunctionRef("ToInterval", Some("FHIRHelpers"), Seq(arg), _) =>
        val period = hoist(go(arg))
        // EMIT-SQL-TEMPORAL-UDF-OPAQUE (opaque): return the {low,high} struct from one call, so Catalyst never
        // recurses into the per-endpoint normalization (and the named_struct leaves the plan).
        val iv =
          if (temporalUdf) Call(SqlNames.ToInterval, Seq(period.getField("start"), period.getField("end")))
          else Struct(Seq(
            "low"  -> fhirTemporal(period.getField("start"), DateTimePrecision.Millisecond.rank, hoist),
            "high" -> fhirTemporal(period.getField("end"), DateTimePrecision.Millisecond.rank, hoist)))
        ifc(period.isNull, Null, iv)
      // FHIRHelpers.ToQuantity: a null FHIR Quantity is a null System.Quantity, not a quantity whose value is
      // null — so `(O.value as Quantity) is not null` is false when the slot is absent (LANG-QUANTITY).
      case FunctionRef("ToQuantity", Some("FHIRHelpers"), Seq(arg), _) =>
        val q = go(arg)
        ifc(q.isNull, Null,
          Struct(Seq("value" -> q.getField("value").cast("decimal(28,8)"), "unit" -> fhirQuantityUnit(q))))
      // FHIRHelpers 4.0.1, ToRatio: a null Ratio is null, else the System.Ratio of its numerator and denominator, each
      // converted as ToQuantity converts a Quantity (LANG-QUANTITY).
      case FunctionRef("ToRatio", Some("FHIRHelpers"), Seq(arg), _) =>
        val r = hoist(go(arg))
        def q(part: String): SqlExpr = {
          val x = r.getField(part)
          ifc(x.isNull, Null, Struct(Seq("value" -> x.getField("value").cast("decimal(28,8)"), "unit" -> fhirQuantityUnit(x))))
        }
        ifc(r.isNull, Null, Struct(Seq("numerator" -> q("numerator"), "denominator" -> q("denominator"))))
      case FunctionRef("ToConcept", Some("FHIRHelpers"), Seq(arg), _) => go(arg)
      // FHIRHelpers.ToCode: the System.Code of a FHIR Coding ([[codeOfCoding]]). A membership test reads it as a Concept
      // ([[asConcept]]).
      case FunctionRef("ToCode", Some("FHIRHelpers"), Seq(arg), _) => codeOfCoding(hoist(go(arg)))
      // ToValue on a NON-choice FHIR primitive is an identity unwrap in the bare-primitive model (as the
      // other FHIRHelpers primitive conversions are). The value[x] CHOICE forms are resolved upstream:
      // alias-rooted by `SqlQueryLowering.rewriteChoiceValueXStatic` (relation and Array query paths), and
      // any other statically typed base (a `let` chain, or a define reference in a scalar define body) by
      // `SqlQueryLowering.rewriteTypedChoiceValueX`. So any ToValue reaching here is monomorphic.
      case FunctionRef("ToValue", Some("FHIRHelpers"), Seq(arg), _)   => go(arg)
      case FunctionRef(fn, Some("FHIRHelpers"), Seq(arg), _) if FhirPrimitiveConversions.contains(fn) => go(arg)

      // --- Conditionals (ARCH-CONDITIONAL). ---
      // LANG-CHOICE: a branch a static test rules out (`c is Interval<DateTime>` on a DateTime) is not emitted, and one
      // a static test takes ends the chain, so a dead branch of another type never meets a live one in the CASE.
      case If(cond, t, e0) => go(cond) match {
        case c if c == bool(true)  => go(t)
        case c if c == bool(false) => go(e0)
        case c                     => ifc(c, go(t), go(e0))
      }
      case CqlCase(comparand, items, elseExpr) =>
        val conds = items.map { it =>
          it -> (comparand match { case Some(c) => go(c) === go(it.when); case None => go(it.when) })
        }.filterNot(_._2 == bool(false))
        val (open, taken) = conds.span(_._2 != bool(true))
        val tail = taken.headOption.map(t => go(t._1.thenExpr)).getOrElse(go(elseExpr))
        if (open.isEmpty) tail else whenChain(open.map { case (it, c) => c -> go(it.thenExpr) }, tail)

      // --- Scalar lists (LANG-LIST). ---
      case ListExpr(elems)  => Call("array", elems.map(go))
      case Exists(o)        => Call("size", Seq(go(o))) > int(0)
      case First(o)         => Call("get", Seq(go(o), int(0)))
      case Last(o)          => val a = go(o); Call("get", Seq(a, Call("size", Seq(a)) - int(1)))
      // CQL Count is the number of non-null elements, 0 for a null list (CQL Reference, Count).
      case Count(o) =>
        val a = listOperand(o)
        ifc(a.isNull, int(0), Call("size", Seq(nonNull(a, quantity = isQuantityLikeType(elementOfList(o))))))
      case AggregateFunction(op, src) => aggregate(op, src)
      case Split(s, sep) =>
        val pattern = sep match {
          case Literal(_, Some(v)) => java.util.regex.Pattern.quote(v)
          case _ => throw UnsupportedNode("Split", "only a constant string separator is supported")
        }
        Call("split", Seq(go(s), str(pattern)))
      // String operators (LANG-STRING). Upper, Lower, StartsWith and EndsWith are the matching Spark function.
      case Upper(o)         => Call("upper", Seq(go(o)))             // CQL Reference, String Operators, Upper
      case Lower(o)         => Call("lower", Seq(go(o)))             // CQL Reference, String Operators, Lower
      case Length(o) if isList(o) => throw UnsupportedNode("Length", "only Length of a String is supported")
      // CQL Reference, String Operators, Length. The Java CQF reference counts UTF-16 code units, so a character
      // outside the Basic Multilingual Plane counts 2.
      case Length(o) => unitCount(utf16(go(o)))
      case StartsWith(s, p) => Call("startswith", Seq(go(s), go(p))) // CQL Reference, String Operators, StartsWith
      case EndsWith(s, x)   => Call("endswith", Seq(go(s), go(x)))   // CQL Reference, String Operators, EndsWith
      // CQL Reference, String Operators, Substring: null when the string or the start is null, or the start is outside
      // the string. The CQF reference indexes UTF-16 code units, as Length counts them, so the slice is cut from the
      // string's UTF-16 bytes. A null length reads to the end, as in the reference, and a negative one gives ''.
      // The length is clamped to the string before it is doubled, so a large one cannot overflow. Each hoisted operand
      // is safe to compute on every row. The arithmetic on the start runs only once the start is inside the string.
      // A non-empty slice that starts or ends between the two code units of a character outside the Basic
      // Multilingual Plane is null, since a Spark string cannot hold half of one (LANG-RUNTIME-COND).
      case Substring(s, start, length) =>
        val bytes = hoist(utf16(go(s)))
        val units = hoist(unitCount(bytes))
        val i     = hoist(go(start))
        val take  = length.map(n =>
          hoist(Call("least", Seq(Call("greatest", Seq(Call("coalesce", Seq(go(n), units)), int(0))), units))))
        // True when the code unit at index `at` has a high byte from `lo` to `hi`. DC to DF marks the second unit of
        // a pair, and D8 to DB the first.
        def unitIn(at: SqlExpr, lo: String, hi: String): SqlExpr = {
          val high = Call("substring", Seq(bytes, at * int(2) + int(1), int(1)))
          (high >= Lit(s"X'$lo'")) && (high <= Lit(s"X'$hi'"))
        }
        val splits = take match {
          case None    => unitIn(i, "DC", "DF")
          case Some(t) =>
            (t > int(0)) && (unitIn(i, "DC", "DF") || unitIn(Call("least", Seq(i + t, units)) - int(1), "D8", "DB"))
        }
        whenChain(Seq(
          (i.isNull || units.isNull || (i < int(0)) || (i >= units)) -> Null,
          splits -> Null),
          Call("decode", Seq(Call("substring", Seq(bytes, i * int(2) + int(1)) ++ take.map(_ * int(2))), str("UTF-16BE"))))
      // CQL Reference, String Operators, PositionOf: the zero-based index of the first `pattern`, -1 when there is
      // none. Spark `instr` gives the one-based code-point position, 0 when there is none. The index counts the UTF-16
      // code units before it, as the CQF reference does.
      case PositionOf(p, s) =>
        val text = hoist(go(s))
        val at   = hoist(Call("instr", Seq(text, go(p))))
        ifc(at === int(0), int(-1), unitCount(utf16(Call("substring", Seq(text, int(1), at - int(1))))))
      // CQL Reference, Terminology Operators, In (Codes): true when a coding of the code is in the value set, false
      // for a null code. Reached only on the Array path (EMIT-SQL-CORRELATED-ARRAY), where a semi-join cannot run:
      // the caller rewrote the value set to a reference to one constant column, the expansion's `system|code` keys
      // ([[SqlQueryLowering.valueSetKeys]]). A list of concepts is in the value set when any of them is.
      case InValueSet(code, keysRef: ExpressionRef, anyOf) =>
        val keys = go(keysRef)
        def codingIn(c: SqlExpr): SqlExpr =
          Call("array_contains", Seq(keys, Call("concat", Seq(Field(c, "system"), str("|"), Field(c, "code")))))
        def conceptIn(cc: SqlExpr): SqlExpr =
          Call("exists", Seq(Field(cc, "coding"), Lambda(Seq("__vsc"), codingIn(Col("__vsc")))))
        val concepts = asConcept(go(code), typeOf(code))
        val test = if (anyOf || isList(code)) Call("exists", Seq(concepts, Lambda(Seq("__vscc"), conceptIn(Col("__vscc")))))
                   else conceptIn(concepts)
        Call("coalesce", Seq(test, bool(false)))
      // CQL Reference, String Operators, Concatenate: null if any operand is null, as Spark `concat` is.
      case Concatenate(os)  => Call("concat", os.map(go))
      case Indexer(list, ix) => Call("get", Seq(go(list), go(ix)))
      case In(point, iv) if isInterval(iv) =>
        val dm = ivIsDate(iv)
        val (il0, ih0) = ivOperand(iv)
        val pcc = constTemporal(point)
        // A FHIR `date` property (`birthDate`) is a Date point; a `dateTime` or `instant` one (QICore reads
        // `Observation.issued` as `issued.value`) keeps its time, so a 09:00 instant is not in an interval from 10:00.
        val dayPoint = dm && pcc.isEmpty && point.isInstanceOf[Property] && !typeOf(point).isInstanceOf[DateTimeType]
        val pcRaw = if (dayPoint) fhirTemporal(go(point), DateTimePrecision.Day.rank, hoist) else go(point)
        val pc = if (dm && pcc.isEmpty) hoist(pcRaw) else pcRaw
        // Point truncated to day -> truncate the bounds to day too, so the compare is at ONE precision.
        val (il, ih) = if (dayPoint) (truncBndDay(il0), truncBndDay(ih0)) else (il0, ih0)
        cmpPoints(il.col, il.const, pc, pcc, dm)(Le, il.inf, None) &&
          cmpPoints(pc, pcc, ih.col, ih.const, dm)(Le, None, ih.inf)
      // List membership uses EQUALITY, not equivalence (LANG-EQUIV), so `'diabetes' in { 'Diabetes' }` is FALSE. HL7
      // CQL 1.5.3 Reference, List Operators, In: "true if the given element is in the given list using equality
      // semantics, with the exception that null elements are considered equal. If the first argument is null, the
      // result is true if the list contains any null elements, and false otherwise. If the second argument is null,
      // the result is false." Contains loads as In reversed. Spark `<=>` is that equality on a primitive; `array_contains`
      // is not, as it answers null for a null element or a list holding a null. A Code compares by [[codeEq]].
      case In(elem, list) if isCode(elem) || elementOfList(list) == NamedType("Code") =>
        val e = Cast(go(elem), codeSparkType)
        listHas(Cast(go(list), s"array<$codeSparkType>"),
          x => (x.isNull && e.isNull) || Call("coalesce", Seq(codeEq(x, e), bool(false))))
      case In(elem, list)   =>
        // A null list or element literal lowers untyped (`NULL`), so type it when the element type is primitive.
        val t = primitiveSparkType(elementOfList(list))
        val e = t.fold(go(elem))(Cast(go(elem), _))
        listHas(t.fold(go(list))(t => Cast(go(list), s"array<$t>")), _ <=> e)
      // ELM `Distinct` — `distinct X`, likewise EQUALITY-based ("duplicates eliminated using equality
      // semantics"), so Spark's `array_distinct` is the faithful lowering. This node previously did not
      // decode at all and failed the Normalize verifier as `UnknownExpr(Distinct)`.
      case Distinct(o)      => Call("array_distinct", Seq(go(o)))
      // CQL Reference, List Operators, Flatten: the inner lists' elements in order, null for a null argument.
      // An empty list literal or a null list lowers untyped (`array()`, `NULL`), which `flatten` refuses, so the
      // operand is cast to its typed form when the inner element has a primitive Spark type (a no-op on a typed
      // array). Lists of resources and tuples are never untyped literals.
      case f @ Flatten(o, _) =>
        val inner = elementOfList(f)
        val arg = primitiveSparkType(inner).fold(go(o))(t => Cast(go(o), s"array<array<$t>>"))
        // The Java CQF reference skips a null inner list; Spark `flatten` would return null, so drop them first.
        Call("flatten", Seq(Call("filter", Seq(arg, Lambda(Seq("__fl"), Col("__fl").isNotNull)))))
      case SingletonFrom(o) => val a = go(o); ifc(Call("size", Seq(a)) === int(1), Call("get", Seq(a, int(0))), Null)
      case ToList(o)        =>
        val c = go(o); ifc(c.isNull, Cast(Call("array", Nil), s"array<${sparkType(typeOf(o))}>"), Call("array", Seq(c)))
      // CQL Reference, List Operators, Union: a null argument is treated as an empty list (Spark `array_union` is null).
      case u @ Union(a, b) =>
        // A null list literal lowers untyped (`NULL`); typed when the element has a primitive Spark type. Both null is
        // the empty list.
        val elemT = typeOf(u) match { case ListType(el) => primitiveSparkType(el); case _ => None }
        def typed(x: Expr): SqlExpr = elemT.fold(go(x))(t => Cast(go(x), s"array<$t>"))
        // Each operand is read once: the lists that are not null, concatenated, without duplicates, in the order
        // `array_union` gives them.
        Call("array_distinct", Seq(Call("flatten", Seq(Call("array_compact", Seq(Call("array", Seq(typed(a), typed(b)))))))))
      // CQL Reference, Interval Operators, Intersect: the interval where both overlap, null when they do not or
      // either is null. Intervals lower closed, a null bound unbounded, so the low is the greater low and the high
      // the lesser high, `greatest`/`least` skipping a null (unbounded) bound as an unbounded bound is skipped.
      case Intersect(a, b) if isInterval(a) || isInterval(b) =>
        // A null interval literal lowers untyped (`NULL`); type it so its bounds can be read.
        def typed(x: Expr): SqlExpr = primitiveSparkType(typeOf(x)).fold(go(x))(t => Cast(go(x), t))
        val (ca, cb) = (hoist(typed(a)), hoist(typed(b)))
        ifc(go(Overlaps(a, b)) <=> bool(true),
          Struct(Seq(
            "low"  -> Call("greatest", Seq(ca.getField("low"), cb.getField("low"))),
            "high" -> Call("least", Seq(ca.getField("high"), cb.getField("high"))))),
          Cast(Null, sparkType(typeOf(Intersect(a, b)))))
      case Intersect(a, b) => Call("array_intersect", Seq(go(a), go(b)))
      case Except(a, b)    => Call("array_except", Seq(go(a), go(b)))

      case TupleExpr(elems) => Struct(elems.map(el => el.name -> go(el.value)))

      // Array-encoded query -> HOF SqlExpr (the Relation encoding is lowered at the frame level).
      // ARCH-SQL-CSE: the query's operands of the enclosing rows go to this lowering's hoister.
      case q: Query => SqlQueryLowering.array(q, resolveRef, resolveAlias, typeOf, temporalUdf, hoist)

      // --- Intervals (LANG-INTERVAL). ---
      case iv: IntervalExpr => intervalStruct(iv, go, typeOf, hoist, hoistT, temporalUdf)
      // CQL Reference, Interval Operators, Collapse: the intervals that overlap or meet, merged, in order of their
      // starts; null elements dropped; null for a null list. Intervals lower closed (`{low, high}`), a null bound
      // unbounded. Drop the nulls, sort by start (a null start first), then fold: an interval that starts on or
      // before the successor of the last merged end joins it, else it starts a new one. Without `per`, "meets" is
      // the successor at the point's own unit (Integer + 1; a date or date-time one unit at its own precision).
      // With `per` (LANG-INTERVAL, `collapse per`), the successor is taken at the `per` unit: the next start and the
      // last merged end are cut to that unit's precision, and they join when the start is on or before the end plus
      // the quantity. A merged interval keeps its own bounds. Only the cases where this rule and the CQF reference
      // agree lower: a DateTime list `per 1` year, month, day, hour, minute or second, and a Date list `per 1 day`.
      // Every other `per` is refused.
      // Native only, so it also lowers inside a higher-order function's lambda.
      case c @ Collapse(src, per, _) =>
        val pt = elementOfList(c) match { case IntervalType(p) => p; case _ => AnyType }
        def perStep(rank: Int, slot: Int, n: Int): (SqlExpr => SqlExpr, SqlExpr => SqlExpr) = {
          def cut(t: SqlExpr): SqlExpr = Call("substr", Seq(t, int(1), int(lenOfRank(rank))))
          val step = Call("make_interval", (0 to 6).map(i => if (i == slot) int(n) else int(0)))
          (cut, h => fmtTrunc(Cast(Infix("+", tsOf(cut(h)), step), "TIMESTAMP_NTZ"), Call("length", Seq(cut(h)))))
        }
        val (cutLow, succ): (SqlExpr => SqlExpr, SqlExpr => SqlExpr) = (pt, per) match {
          case (IntegerType, NullExpr()) => (identity, _ + int(1))
          case (_: DateType | _: DateTimeType, NullExpr()) =>
            (identity, h => strStep(h, rankOfLen(Call("length", Seq(h))), minus = false))
          case (_: DateTimeType, QuantityExpr(n, Some(u))) if n == 1 && collapseDateTimeUnit.contains(u) =>
            val (rank, slot) = collapseDateTimeUnit(u)
            perStep(rank, slot, 1)
          case (_: DateType, QuantityExpr(n, Some("day" | "days"))) if n == 1 => perStep(2, 3, 1)
          case (other, NullExpr()) =>
            throw UnsupportedNode("Collapse", s"intervals of ${other.show} points are not modeled")
          case (other, _) =>
            val perText = per match {
              case QuantityExpr(n, u) => (n.bigDecimal.toPlainString +: u.toSeq).mkString(" ")
              case _                  => "a computed quantity"
            }
            throw UnsupportedNode("Collapse", s"a `per` of $perText over intervals of ${other.show} points is not " +
              "modeled: only a DateTime list per 1 year, month, day, hour, minute or second, or a Date list per 1 day")
        }
        // A null bound stays null in the result: the Java CQF
        // reference returns the point type's minimum or maximum value in its place.
        val ivType = sparkType(IntervalType(pt))
        val (l, r, acc, x) = (Col("__cl"), Col("__cr"), Col("__ca"), Col("__cx"))
        val byStart = Lambda(Seq("__cl", "__cr"), whenChain(Seq(
          (l.getField("low").isNull && r.getField("low").isNull) -> int(0),
          l.getField("low").isNull -> int(-1),
          r.getField("low").isNull -> int(1),
          (l.getField("low") < r.getField("low")) -> int(-1),
          (l.getField("low") > r.getField("low")) -> int(1)), int(0)))
        val last = Call("element_at", Seq(acc, int(-1)))
        val joins = last.getField("high").isNull || x.getField("low").isNull ||
          (cutLow(x.getField("low")) <= succ(last.getField("high")))
        val high = ifc(last.getField("high").isNull || x.getField("high").isNull, Cast(Null, sparkType(pt)),
          Call("greatest", Seq(last.getField("high"), x.getField("high"))))
        val merged = Call("concat", Seq(
          Call("slice", Seq(acc, int(1), Call("size", Seq(acc)) - int(1))),
          Call("array", Seq(Struct(Seq("low" -> last.getField("low"), "high" -> high))))))
        val step = Lambda(Seq("__ca", "__cx"), whenChain(Seq(
          (Call("size", Seq(acc)) === int(0)) -> Call("array", Seq(x)),
          joins -> merged), Call("concat", Seq(acc, Call("array", Seq(x))))))
        val sorted = Call("array_sort", Seq(
          Call("filter", Seq(Cast(go(src), s"array<$ivType>"), Lambda(Seq("__cx"), x.isNotNull))), byStart))
        Call("aggregate", Seq(sorted, Cast(Call("array", Nil), s"array<$ivType>"), step))
      // CQL Reference, Interval Operators, Expand: the unit intervals of size `per` that cover the intervals of a list,
      // once each and in order, or the points of one interval: each point from the low to the high one unit apart is
      // one unit interval `[p, p]`. A null list or interval is null and a null element is dropped. An interval with a
      // null bound runs to the point type's minimum or maximum, which no run can expand, so it raises an error, as the
      // reference does. Only the cases where the CQL Reference and the CQF reference agree lower: a Date interval
      // with no `per` or `per 1 day`, and an Integer interval with no `per` or `per 1`. A DateTime interval is refused:
      // the Reference cuts both bounds to the `per` unit and keeps the last unit, and CQF 4.8.0 drops it
      // (compiler/docs/language-semantics.md). Native only, so it also lowers inside a higher-order function's lambda.
      case e @ Expand(src, per, _) =>
        val (overList, pt) = typeOf(src) match {
          case ListType(IntervalType(p)) => (true, p)
          case IntervalType(p)           => (false, p)
          case _ => typeOf(e) match {
            case ListType(IntervalType(p)) => (true, p)
            case other => throw UnsupportedNode("Expand", s"an argument of type ${other.show} is not modeled")
          }
        }
        def perText: String = per match {
          case QuantityExpr(n, u) => (n.bigDecimal.toPlainString +: u.toSeq).mkString(" ")
          case NullExpr()         => "none"
          case _                  => "a computed quantity"
        }
        def refuse: Nothing = throw UnsupportedNode("Expand", s"a `per` of $perText over intervals of ${pt.show} " +
          "points is not modeled: only a Date interval per 1 day or an Integer interval per 1, where the CQL " +
          "Reference and the CQF reference agree")
        def unbounded: SqlExpr = Call("raise_error", Seq(str("expand of an interval with a null bound: it has no end to expand to")))
        // The points of one closed interval `iv`, null when it is null.
        val points: SqlExpr => SqlExpr = pt match {
          case IntegerType =>
            val unitPer = per match {
              case NullExpr()                        => true
              case QuantityExpr(n, None | Some("1")) => n == 1
              case _                                 => false
            }
            if (!unitPer) refuse
            iv => ifc(iv.isNull, Null, ifc(iv.getField("low").isNull || iv.getField("high").isNull, unbounded,
              ifc(iv.getField("low") > iv.getField("high"), Call("array", Nil),
                Call("sequence", Seq(iv.getField("low"), iv.getField("high"))))))
          case _: DateType =>
            val (rank, slot) = per match {
              case NullExpr()                                  => (2, 3)
              case QuantityExpr(n, Some("day" | "days")) if n == 1 => (2, 3)
              case _                                           => refuse
            }
            val len = int(lenOfRank(rank))
            val step = Call("make_interval", (0 to 6).map(i => if (i == slot) int(1) else int(0)))
            def cut(t: SqlExpr): SqlExpr = Call("substr", Seq(t, int(1), len))
            iv => {
              val (lo, hi) = (iv.getField("low"), iv.getField("high"))
              ifc(iv.isNull, Null, ifc(lo.isNull || hi.isNull, unbounded,
                Call("transform", Seq(
                  Call("filter", Seq(
                    Call("sequence", Seq(tsOf(cut(lo)), tsOf(cut(hi)), step)),
                    Lambda(Seq("__xt"), Col("__xt") <= tsOf(cut(hi))))),
                  Lambda(Seq("__xt"), fmtTrunc(Col("__xt"), len))))))
            }
          case _: DateTimeType => refuse
          case other => throw UnsupportedNode("Expand", s"intervals of ${other.show} points are not modeled")
        }
        val arg = hoist(go(src))
        if (!overList) points(arg)
        else {
          val units = Call("flatten", Seq(Call("transform", Seq(
            Call("filter", Seq(arg, Lambda(Seq("__xi"), Col("__xi").isNotNull))),
            Lambda(Seq("__xi"), Call("coalesce", Seq(
              Call("transform", Seq(points(Col("__xi")), Lambda(Seq("__xp"), Struct(Seq("low" -> Col("__xp"), "high" -> Col("__xp")))))),
              Cast(Call("array", Nil), s"array<${sparkType(IntervalType(pt))}>"))))))))
          ifc(arg.isNull, Null, Call("array_sort", Seq(Call("array_distinct", Seq(units)))))
        }
      // CQL Reference, Interval Operators, Start and End: the bound itself. A closed null bound is null here, where the
      // spec gives the point type's minimum or maximum value.
      // A comparison with `start of` or `end of` still reads a null bound as unbounded ([[pointBnd]]).
      case Start(o)  => lo(o)
      case End(o)    => hi(o)
      case Width(o)  => hi(o) - lo(o)
      case DateFrom(o) => go(o).substr(int(1), int(10))
      // LANG-DATETIME-COMPONENT: HL7 CQL 1.5.3 Reference, Date and Time Operators, Component From: "If the argument is
      // null, or is not specified to the level of precision being extracted, the result is null." A date, date-time or
      // time is its ISO text cut at its precision (a time after `1970-01-01T`), so the component is the digits at its
      // place when the text reaches its precision.
      case DateTimeComponentFrom(o, p) =>
        val rank = precRank(p)
        val start = if (rank == 0) 1 else lenOfRank(rank - 1) + 2
        val t = hoist(go(o))
        ifc(Call("length", Seq(t)) >= int(lenOfRank(rank)),
          Cast(Call("substr", Seq(t, int(start), int(lenOfRank(rank) - start + 1))), "INT"), Cast(Null, "INT"))
      // LANG-DATETIME-OFFSET: text converted to a date-time reads in the evaluation offset, as a FHIR value does.
      case ToDateTimeExpr(o) if typeOf(o) == StringType => toEvaluationOffset(go(o))
      case ToDateTimeExpr(o) => go(o)
      case Message(o)        => go(o)
      // LANG-INTERVAL-UNCERTAINTY: one end of the uncertainty interval of a duration, a difference or an age (CQL
      // Reference, Date and Time Operators, Duration and Difference; Clinical Operators, CalculateAgeAt). With both
      // operands at least as precise as the unit it is the one value, a missing component read as its first value
      // (`years between @1980 and @2024-06-01` is 44, `years between @1980-07-15 and @2024` is 43). Otherwise each
      // operand is taken at the unit's precision, a finer one cut to it and a coarser one at its first or last value
      // there. Each count grows with its second operand and shrinks with its first, so the low end is at (last first,
      // first second) and the high end at (first first, last second): `months between @1980 and @2024-06-01` is 522
      // to 533. This is what the reference computes. A value is an ISO string whose length is its
      // precision, read with any offset stripped; the cast to TIMESTAMP reads it in the session time zone.
      // Native only, so it also lowers inside a higher-order function's lambda.
      case UncertainEnd(n, high) =>
        // Duration: the whole periods of the unit from `a` to `b`. Difference: the unit boundaries crossed, the whole
        // periods between the two truncated to the unit (Jan 31 to Feb 1 is 1 month). Age: completed years.
        def unitOf(p: String): (String, Int) = p match {
          case "Week" => ("WEEK", DateTimePrecision.Day.rank)
          case other  => (other.toUpperCase, precRank(other))
        }
        def ts(s: SqlExpr): SqlExpr = Cast(s, "TIMESTAMP")
        def duration(unit: String)(x: SqlExpr, y: SqlExpr): SqlExpr =
          Cast(Call("timestampdiff", Seq(Lit(unit), ts(x), ts(y))), "INT")
        def difference(unit: String)(x: SqlExpr, y: SqlExpr): SqlExpr =
          Cast(Call("timestampdiff", Seq(Lit(unit), Call("date_trunc", Seq(str(unit), ts(x))),
            Call("date_trunc", Seq(str(unit), ts(y))))), "INT")
        // EMIT-SQL-TEMPORAL-UDF-OPAQUE (opaque): one call folds the tsOf/year/month/day age tower.
        def age(bs: SqlExpr, as_ : SqlExpr): SqlExpr =
          if (temporalUdf) Call(SqlNames.AgeAt, Seq(bs, as_))
          else {
            val bt = hoist(tsOf(bs)); val at = hoist(tsOf(as_))
            val notYet = (Call("month", Seq(at)) < Call("month", Seq(bt))) ||
              (Call("month", Seq(at)) === Call("month", Seq(bt)) && Call("dayofmonth", Seq(at)) < Call("dayofmonth", Seq(bt)))
            ifc(bs.isNull || as_.isNull, Cast(Null, "INT"),
              (Call("year", Seq(at)) - Call("year", Seq(bt)) - ifc(notYet, int(1), int(0))).cast("int"))
          }
        def ageOperand(e0: Expr): SqlExpr = e0 match {
          case _: Property => fhirTemporal(go(e0), DateTimePrecision.Day.rank, hoist)
          case _           => go(e0)
        }
        val (a, b, rank, count, operand): (Expr, Expr, Int, (SqlExpr, SqlExpr) => SqlExpr, Expr => SqlExpr) = n match {
          case DurationBetween(x, y, p) =>
            val (unit, r) = unitOf(p); (x, y, r, duration(unit) _, go _)
          case DifferenceBetween(x, y, p) =>
            if (p == "Week") throw UnsupportedNode("DifferenceBetween", "a difference in weeks is not modeled")
            val (unit, r) = unitOf(p); (x, y, r, difference(unit) _, go _)
          case CalculateAgeAt(birth, asOf, p) if p.contains("Year") =>
            (birth, asOf, DateTimePrecision.Year.rank, age _, ageOperand _)
          // CQL Reference, Clinical Operators, CalculateAgeAt: an age at any other precision is the duration in that
          // unit between the birth date and the date given (`AgeInMonthsAt(d)` is `months between birthDate and d`),
          // so it is the duration's uncertainty interval when the birth date is less precise than the unit.
          case CalculateAgeAt(birth, asOf, Some(p)) =>
            val (unit, r) = unitOf(p); (birth, asOf, r, duration(unit) _, ageOperand _)
          case CalculateAgeAt(_, _, None) =>
            throw UnsupportedNode("CalculateAgeAt", "an age with no precision is not modeled")
          case other => throw UnsupportedNode("UncertainEnd", s"no uncertainty interval of ${other.elmType}")
        }
        // The operands are bound only for an end, which reads each several times. The one value reads each twice at
        // most, and a bound value inside a lambda is one more nested carrier (EMIT-SQL-LAMBDA-CSE).
        val bind: Hoister = if (high.isDefined && rank != DateTimePrecision.Year.rank) hoist else noHoist
        val (ca, cb) = (bind(operand(a)), bind(operand(b)))
        def length(s: SqlExpr): SqlExpr =
          Call("length", Seq(Call("regexp_replace", Seq(s, str("(Z|[+-][0-9]{2}:[0-9]{2})$"), str("")))))
        // ARCH-SQL-CSE: only the operands and each end are bound. Inside a lambda each bound value is one more nested
        // carrier (EMIT-SQL-LAMBDA-CSE), and the boundary branch is the rare one, so it stays inline.
        val (la, lb) = (length(ca), length(cb))
        val need = int(lenOfRank(rank))
        // An operand at the unit's precision: a finer one cut to it, a coarser one its first or last value at it.
        def atUnit(s: SqlExpr, len: SqlExpr, last: Boolean): SqlExpr =
          ifc(len >= need, s.substr(int(1), need), temporalBoundary(s, rank, last, noHoist, noHoist))
        val precise = Call("least", Seq(la, lb)) >= need
        // Every value is at least as precise as a year, so a count in years is always the one value. The one value
        // of a finer count is null when an operand is coarser than the unit. An end of a finer count is built once,
        // as a comparison reads each end twice (ARCH-SQL-CSE).
        high match {
          case _ if rank == DateTimePrecision.Year.rank => count(ca, cb)
          case None       => ifc(precise, count(ca, cb), Cast(Null, "INT"))
          case Some(last) =>
            val atBounds =
              if (last) count(atUnit(ca, la, last = false), atUnit(cb, lb, last = true))
              else count(atUnit(ca, la, last = true), atUnit(cb, lb, last = false))
            hoist(ifc(precise, count(ca, cb), atBounds))
        }

      // --- Allen interval relations (LANG-INTERVAL). ---
      // LANG-INTERVAL-PRECISION: `atPrecision` truncates BOTH operands when the relation names a precision
      // (`before day of`, `on or after day of`, `overlaps day of`, `during day of`, `starts day of`); a no-op when it
      // does not. HL7 CQL 1.5.3 Reference, Interval Operators and Comparison Operators: the comparison is performed
      // at the named precision.
      case Before(a, b, p) if isInterval(a) => ivGuard(a, b){ val (_, ah) = atPrecision(p)(ivOperand(a)); val (bl, _) = atPrecision(p)(ivOperand(b)); cmpB(ah, bl, ivIsDate(a))(Lt) }
      case After(a, b, p)  if isInterval(a) => ivGuard(a, b){ val (al, _) = atPrecision(p)(ivOperand(a)); val (_, bh) = atPrecision(p)(ivOperand(b)); cmpB(al, bh, ivIsDate(a))(Gt) }
      case Before(a, b, p) => pointCmp(a, b, isDate(a), p)(Lt)
      case After(a, b, p)  => pointCmp(a, b, isDate(a), p)(Gt)
      case SameOrBefore(a, b, p) if isInterval(a) => ivGuard(a, b){ val (_, ah) = atPrecision(p)(ivOperand(a)); val (bl, _) = atPrecision(p)(ivOperand(b)); cmpB(ah, bl, ivIsDate(a))(Le) }
      case SameOrAfter(a, b, p)  if isInterval(a) => ivGuard(a, b){ val (al, _) = atPrecision(p)(ivOperand(a)); val (_, bh) = atPrecision(p)(ivOperand(b)); cmpB(al, bh, ivIsDate(a))(Ge) }
      case SameOrBefore(a, b, p) => pointCmp(a, b, isDate(a), p)(Le)
      case SameOrAfter(a, b, p)  => pointCmp(a, b, isDate(a), p)(Ge)
      case Overlaps(a, b, p) => ivGuard(a, b){ val dm = ivIsDate(a)
        val (al, ah) = atPrecision(p)(ivOperand(a)); val (bl, bh) = atPrecision(p)(ivOperand(b))
        cmpB(al, bh, dm)(Le) && cmpB(bl, ah, dm)(Le) }
      case Includes(a, b, p) => ivGuard(a, b){ val dm = ivIsDate(a)
        val (al, ah) = atPrecision(p)(ivOperand(a)); val (bl, bh) = atPrecision(p)(ivOperand(b))
        cmpB(al, bl, dm)(Le) && cmpB(bh, ah, dm)(Le) }
      case IncludedIn(a, b, p) => ivGuard(a, b){ val dm = ivIsDate(a)
        val (al, ah) = atPrecision(p)(ivOperand(a)); val (bl, bh) = atPrecision(p)(ivOperand(b))
        cmpB(bl, al, dm)(Le) && cmpB(ah, bh, dm)(Le) }
      case Starts(a, b, p) => ivGuard(a, b){ val dm = ivIsDate(a)
        val (al, ah) = atPrecision(p)(ivOperand(a)); val (bl, bh) = atPrecision(p)(ivOperand(b))
        cmpB(al, bl, dm)(Eq) && cmpB(ah, bh, dm)(Le) }
      case Ends(a, b, p) => ivGuard(a, b){ val dm = ivIsDate(a)
        val (al, ah) = atPrecision(p)(ivOperand(a)); val (bl, bh) = atPrecision(p)(ivOperand(b))
        cmpB(ah, bh, dm)(Eq) && cmpB(al, bl, dm)(Ge) }

      case other =>
        val detail = other match { case FunctionRef(n, lib, _, _) => s" ('${lib.map(_ + ".").getOrElse("")}$n')"; case _ => "" }
        throw UnsupportedNode(other.elmType, s"SqlColumnLowering does not yet handle this node$detail")
    }
    go(expr)
  }

  // =============================================================================================
  // Companion helpers (copied from ColumnLowering, re-targeted to SqlExpr).
  // =============================================================================================

  private[lower] def choiceTag(t: CqlType): String = t match {
    case _: QuantityType => "Quantity"
    case _: DateType     => "Date"
    case _: DateTimeType => "DateTime"
    case _: TimeType     => "Time"
    // A FHIR resource member's tag is CANONICALIZED to its local type name (`FHIR.Encounter`), so the
    // define-build side (union arms typed by their `{url}Type` retrieve) and the consume side (a Choice
    // member typed by the short name) agree on the discriminated slot — a het-union navigation dispatches
    // to `asFHIR_Encounter` regardless of which type-name form each side carries (LANG-CHOICE-RESOURCE).
    case NamedType(n)    => "FHIR." + FhirModel.localName(n)
    // A tuple member is tagged by its element names: the arm that builds it types its elements from their values,
    // and the choice that reads it from the cast's tuple type, which may type an element more precisely.
    case TupleType(es)   => es.map(_._1).mkString("Tuple<", ",", ">")
    case other           => other.show
  }
  private[lower] def choiceSlot(t: CqlType): String = "as" + choiceTag(t).replaceAll("[^A-Za-z0-9]", "_")

  /** Collapse a DEGENERATE `Choice` whose members all share ONE [[choiceTag]] to its representative member
    * (LANG-CHOICE-RESOURCE). This is the `Choice<Condition, Condition>` case: a union of two
    * QI-Core PROFILES of the SAME FHIR resource (`ConditionProblemsHealthConcerns` union
    * `ConditionEncounterDiagnosis`) is typed as a two-member Choice by the profile NAMES, but both localize
    * to `Condition` — so at the physical FHIR-resource grain the union is HOMOGENEOUS and must
    * realize/navigate as the plain resource, NOT a discriminated struct (whose slots would both be
    * `asFHIR_Condition` — a duplicate-field struct, and whose `__choice` tag `Choice<Condition, Condition>`
    * matches no member slot). A genuine multi-tag Choice / any other type is returned unchanged. */
  private[lower] def collapseChoice(t: CqlType): CqlType = t match {
    case ChoiceType(ms) if ms.map(choiceTag).distinct.sizeIs == 1 => ms.head
    case other                                                    => other
  }

  /** The distinct resource/choice members BY [[choiceTag]] (each degenerate member first collapsed), so two
    * profiles of one FHIR resource count as ONE member — the shared home for every het-union member-count
    * and slot-layout decision ([[SqlQueryLowering]]/[[SqlFrameLowering]]). Preserves first-seen order. */
  private[lower] def dedupByTag(ms: Seq[CqlType]): Seq[CqlType] =
    ms.map(collapseChoice).distinctBy(choiceTag)

  /** The SQL slot type a scalar Choice member is cast to (the package-visible face of [[sparkType]]) —
    * so the resource-aware relation tagger ([[SqlFrameLowering.choiceTagArm]]) casts scalar member slots
    * identically to [[choiceStructOf]]. */
  private[lower] def slotType(t: CqlType): String = sparkType(t)

  /** Wrap an arm's realized element `armVal` into the discriminated Choice struct `{__choice, as<M1>, …}`
    * (LANG-CHOICE-RESOURCE), resource-aware: the active member's slot is a resource BODY → the
    * demand-pruned HANDLE ([[handleBody]]); a tuple → the struct as-is; a scalar → cast to its slot type.
    * Every other slot is NULL — a scalar null is cast (a single arm stays well-typed), a resource/tuple
    * null is bare (SQL UNION ALL coerces it to the sibling arm's type, so no model Spark DataType is
    * spelled — the Spark-free encoding). Shared by the union-define, conditional-union, and inline
    * het-union-source paths (PROC-DRY). */
  private[lower] def choiceTagArm(armVal: SqlExpr, member: CqlType, members: Seq[CqlType],
                                  demand: Set[String], flat: Boolean = false): SqlExpr = {
    val tag = choiceTag(member)
    if (flat && members.forall(_.isInstanceOf[NamedType])) {
      // ONE resource-union carrier builder ([[choiceCarrierArm]]) — the demand-pruned native flat carrier
      // (EMIT-SQL-FLAT-CHOICE), the sole het-Choice encoding.
      choiceCarrierArm(armVal, member, members, demand)
    }
    else Struct(("__choice" -> str(tag)) +: members.map { m =>
      val active = choiceTag(m) == tag
      val v: SqlExpr = m match {
        case NamedType(_) => if (active) handleBody(armVal, m, demand) else Null
        case TupleType(_) => if (active) armVal else Null
        case scalar       => if (active) Cast(armVal, sparkType(scalar)) else Cast(Null, sparkType(scalar))
      }
      choiceSlot(m) -> v
    })
  }

  /** The physical slot(s) a demanded top-level field `d` expands to on FHIR resource `rt`: a `value[x]`
    * base to its typed slots (`onset` -> `onsetDateTime`/`onsetPeriod`/…), a plain element to itself, a
    * field this resource lacks to nothing. Shared by [[handleBody]] and the flat construction so the
    * demand-pruned slot set is computed ONE way (and matches the navigation's `vxSlot`/plain-path slots). */
  private[lower] def physSlots(rt: String, d: String): Seq[String] = {
    val slots = ViewSlots.choiceSlots(rt, d)
    if (slots.nonEmpty)                          slots
    else if (FhirModel.navType(rt, d).isDefined) Seq(d)
    else                                         Seq.empty
  }

  /** The ONE het-Choice resource-union carrier builder (EMIT-SQL-FLAT-CHOICE): `struct(__choice,
    * __resource_type, __resource_id, <demand-pruned physical slots>)`. Every arm emits the SAME field
    * set/order (the UNION of demand slots across all members), filling only the slots THIS member carries
    * and nulling the rest — so UNION-ALL aligns by position and a navigation reads a shallow top-level
    * `alias.<slot>` (one extraction per field, no per-arm nesting), collapsing the `NestedColumnAliasing`
    * O(N²). The demand slots are NATIVE top-level fields (the flat encoding is the sole het-Choice carrier). */
  private[lower] def choiceCarrierArm(armVal: SqlExpr, member: CqlType, members: Seq[CqlType],
                                      demand: Set[String]): SqlExpr = {
    def rtOf(m: CqlType): Option[String] = m match { case NamedType(n) => Some(FhirModel.localName(n)); case _ => None }
    val ds = demand.toSeq.sorted
    // The global slot set — deterministic (sorted demand, member order), distinct — so every arm's row has
    // an identical schema (required for UNION ALL positional alignment).
    val globalSlots = ds.flatMap(d => members.flatMap(m => rtOf(m).toSeq.flatMap(rt => physSlots(rt, d)))).distinct
    val thisSlots   = rtOf(member).toSeq.flatMap(rt => ds.flatMap(d => physSlots(rt, d))).toSet
    val identity = Seq(
      "__choice"                 -> str(choiceTag(member)),
      // DATA-EXPORT: the engine's own handle carries the identity; the type is the arm's, the id the resource's own.
      SystemColumns.ResourceType -> str(rtOf(member).getOrElse(choiceTag(member))),
      SystemColumns.ResourceId   -> Cast(Field(armVal, "id"), "STRING"))
    val slots = globalSlots.map(s => s -> (if (thisSlots(s)) Field(armVal, s) else Null))
    Struct(identity ++ slots)
  }

  /** The demand-pruned resource HANDLE (ARCH-RESOURCE-HANDLE): `{__resource_type, __resource_id, <demand
    * slots>}` off the arm's resource `__val` body. Identity is promoted, the type from the member and the id from
    * the resource's own `id`, so a whole export renders by identity (`JsonNormalize.isResourceHandle`); each demanded top-level field expands to its physical
    * slot(s) (a value[x] base to its typed slots, a plain element to itself); a field this member lacks
    * contributes nothing. The SQL twin of `ColumnLowering.choiceHandleOf` (no model Spark DataType — SQL
    * UNION ALL coerces the sibling arms' null slots). */
  private[lower] def handleBody(body: SqlExpr, member: CqlType, demand: Set[String]): SqlExpr = {
    val rt = member match { case NamedType(n) => FhirModel.localName(n); case _ => "" }
    val identity = Seq(
      // DATA-EXPORT: the type is the member's, the id the resource's own; the resource carries no lineage.
      SystemColumns.ResourceType -> str(rt),
      SystemColumns.ResourceId   -> Cast(Field(body, "id"), "STRING"))
    val fields = demand.toSeq.sorted.flatMap(d => physSlots(rt, d).map(s => s -> Field(body, s)))
    Struct(identity ++ fields)
  }

  /** LANG-TERMINOLOGY: a value-set or `~` test reads the codings of a Concept (`{coding: [...]}`). A System.Code is
    * the Code struct, which is a Concept of its one coding (CQL Reference, Terminology Operators, In and Equivalent),
    * so a Code, or a list of them, is wrapped as one here. `t` is the operand's CQL type. */
  private[lower] def asConcept(col: SqlExpr, t: CqlType): SqlExpr = t match {
    case NamedType("Code") => Struct(Seq("coding" -> Call("array", Seq(col))))
    case ListType(NamedType("Code")) =>
      Call("transform", Seq(col, Lambda(Seq("__code"), Struct(Seq("coding" -> Call("array", Seq(Col("__code"))))))))
    case _ => col
  }

  /** LANG-LIST, LANG-CHOICE: a value of type `from` encoded as a value of the joined type `to`, as a union of lists
    * whose elements have those types holds it: a tuple element by element, and a choice with every member of `to`,
    * the members `from` lacks null. Any other value is unchanged. */
  private[lower] def coerceTo(e: SqlExpr, from: CqlType, to: CqlType): SqlExpr = (from, to) match {
    case _ if from == to => e
    case (TupleType(fs), TupleType(ts)) if fs.map(_._1) == ts.map(_._1) =>
      Struct(fs.zip(ts).map { case ((n, f), (_, t)) => n -> coerceTo(Field(e, n), f, t) })
    case (ChoiceType(fms), ChoiceType(tms)) =>
      val have = fms.map(choiceTag).toSet
      Struct(("__choice" -> Field(e, "__choice")) +: tms.map { m =>
        choiceSlot(m) -> (if (have(choiceTag(m))) Field(e, choiceSlot(m)) else Cast(Null, sparkType(m)))
      })
    case (x, ChoiceType(tms)) if tms.exists(m => choiceTag(m) == choiceTag(x)) => choiceStructOf(e, choiceTag(x), tms)
    case _ => e
  }

  private[lower] def choiceStructOf(value: SqlExpr, tag: String, members: Seq[CqlType]): SqlExpr =
    Struct(("__choice" -> str(tag)) +: members.map { m =>
      val slot = if (choiceTag(m) == tag) value else Null
      choiceSlot(m) -> slot.cast(sparkType(m))
    })

  private def intervalStruct(iv: IntervalExpr, go: Expr => SqlExpr, typeOf: Expr => CqlType,
                             hoist: Hoister, hoistT: Hoister, temporalUdf: Boolean = false): SqlExpr = {
    val point = typeOf(iv) match { case IntervalType(p) => p; case _ => AnyType }
    def s(fields: (String, SqlExpr)*): SqlExpr = Struct(fields)
    // EMIT-SQL-TEMPORAL-UDF-OPAQUE (opaque): close an OPEN temporal bound with the step UDF (successor for a low
    // bound, predecessor for a high one) rather than the inline strStep tower; `low` picks the direction
    // (closeTemporal steps `minus = !low`).
    def closeBound(c: SqlExpr, low: Boolean): SqlExpr =
      if (temporalUdf) hoistT(Call(SqlNames.TemporalStep, Seq(c, bool(!low))))
      else hoistT(closeTemporal(c, low, hoistT))
    // ARCH-SQL-CSE: hoist each interval BOUND value through the caller's hoister. A closed bound was
    // previously inlined verbatim into BOTH slots, so a POINT interval `Interval[x, x]` — the QICore
    // `onsetSpan` DateTime case — spelled its choice-dispatch tower `x` twice; the
    // structural dedup collapses the two identical bounds (and a bound shared across sibling intervals) to
    // ONE column, so `Start`/`End`/`.low`/`.high` reads become a scalar column ref instead of re-inlining
    // (and re-exploding, via Catalyst `GetStructField` pushdown through the nested `CASE`) the whole tower.
    // A no-op where the hoister is `noHoist` (a define body or a `where`, whose repeated values [[SqlCse]] binds).
    // `boundH` hoists the bound FIRST, then closes it if the bound is open.
    // Hoist each interval BOUND via `hoistT` (the fine-temporal-tower hoister), NOT `hoist`. In the normal
    // define-body path `hoist eq hoistT`, so this is byte-identical. It matters ONLY for the `such that`
    // two-sided carrier (EMIT-SQL-LET-CARRIER, [[SqlQueryLowering.combined]]): a bound is a date/scalar
    // tower that may sit inside an onset/abatement choice `CASE` arm (a birthDate+age arm whose
    // `CAST(… AS DECIMAL)` errors on a Period's date string), so it must stay INLINE-inside-its-guard when
    // two-sided — `hoistT` leaves it inline there, while the WHOLE interval struct is bound once by the
    // outer `ivOperand`/`ivGuard` `hoist`. Hoisting a bound with `hoist` would lift the guarded arm to the
    // eager carrier struct and evaluate it UNCONDITIONALLY (CORE-NO-SILENT-MISLOWER).
    def boundH(o: Option[Expr], low: Boolean, closed: Boolean, wrap: SqlExpr => SqlExpr): SqlExpr =
      o.map(e => hoistT(go(e))).map(c => if (closed) c else wrap(c)).getOrElse(Null)
    point match {
      case IntegerType | LongType | AnyType =>
        val low  = boundH(iv.low,  low = true,  iv.lowClosed,  c => Infix("+", c, int(1)))
        val high = boundH(iv.high, low = false, iv.highClosed, c => Infix("-", c, int(1)))
        s("low" -> low, "high" -> high)
      case _: DateType | _: DateTimeType =>
        val low  = boundH(iv.low,  low = true,  iv.lowClosed,  c => closeBound(c, low = true))
        val high = boundH(iv.high, low = false, iv.highClosed, c => closeBound(c, low = false))
        s("low" -> low, "high" -> high)
      case _: QuantityType =>
        s("low" -> iv.low.map(e => hoistT(go(e))).getOrElse(Null), "high" -> iv.high.map(e => hoistT(go(e))).getOrElse(Null))
      case ChoiceType(ms) if ms.exists { case _: DateType | _: DateTimeType => true; case _ => false } =>
        val tName = ms.collectFirst { case _: DateTimeType => "DateTime"; case _: DateType => "Date" }.get
        def bound(o: Option[Expr], low: Boolean, closed: Boolean): SqlExpr =
          o.map(e => hoistT(go(As(e, tName, strict = false, Nil))))
            .map(c => if (closed) c else closeBound(c, low)).getOrElse(Null)
        s("low" -> bound(iv.low, low = true, iv.lowClosed), "high" -> bound(iv.high, low = false, iv.highClosed))
      case other => throw UnsupportedNode("Interval",
        s"interval over ${other.show} points (continuous boundary algebra) arrives in a later phase")
    }
  }

  /** The precision rank and `make_interval` slot (years, months, weeks, days, hours, minutes, seconds) of each unit a
    * DateTime `collapse ... per 1 <unit>` supports (LANG-INTERVAL). */
  private val collapseDateTimeUnit: Map[String, (Int, Int)] = Map(
    "year" -> (0, 0), "years" -> (0, 0), "month" -> (1, 1), "months" -> (1, 1), "day" -> (2, 3), "days" -> (2, 3),
    "hour" -> (3, 4), "hours" -> (3, 4), "minute" -> (4, 5), "minutes" -> (4, 5), "second" -> (5, 6),
    "seconds" -> (5, 6))

  private val PrecLen = Vector(4, 7, 10, 13, 16, 19, 23)
  private def lenOfRank(r: Int): Int = if (r >= 6) 23 else PrecLen(r)
  private val FullTemplate = "0000-01-01T00:00:00.000"

  private def rankOfLen(len: SqlExpr): SqlExpr =
    whenChain(Seq(
      Infix("<=", len, int(4))  -> int(0), Infix("<=", len, int(7))  -> int(1),
      Infix("<=", len, int(10)) -> int(2), Infix("<=", len, int(13)) -> int(3),
      Infix("<=", len, int(16)) -> int(4), Infix("<=", len, int(19)) -> int(5)),
      int(6))

  private def lenOfRankCol(rank: SqlExpr): SqlExpr =
    (0 to 6).foldRight(int(23): SqlExpr) { (r, acc) => ifc(Infix("=", rank, int(r)), int(lenOfRank(r)), acc) }

  private def tsOf(s: SqlExpr): SqlExpr =
    Cast(Call("concat", Seq(s, Call("substr", Seq(str(FullTemplate), Infix("+", Call("length", Seq(s)), int(1)), int(23))))), "TIMESTAMP_NTZ")

  // Format a timestamp back to the canonical ISO string, then truncate to the operand's precision.
  // The pattern carries NO quote-escaped literal (EMIT-SQL-EXECUTE): a `date_format` mask of
  // `yyyy-MM-dd'T'HH:mm:ss.SSS` renders as the SQL literal `'yyyy-MM-dd''T''HH:mm:ss.SSS'`, whose doubled
  // quotes are collapsed to a bare `T` when Spark re-parses the statement's stored text (temp-view text is
  // re-analyzed on reference) — the pattern then reaches `date_format` as the invalid `yyyy-MM-ddTHH:mm:ss.SSS`
  // (`INVALID_DATETIME_PATTERN`). So format with a SPACE separator (a valid UNQUOTED literal that needs no
  // escaping) and `replace` the sole space with `T` — byte-identical output, no fragile `''` in the emitted SQL.
  private def fmtTrunc(ts: SqlExpr, len: SqlExpr): SqlExpr =
    Call("substr", Seq(
      Call("replace", Seq(Call("date_format", Seq(ts, str("yyyy-MM-dd HH:mm:ss.SSS"))), str(" "), str("T"))),
      int(1), len))

  // ARCH-TEMPORAL-CSE: add/subtract ONE calendar unit at the operand's own precision. The old shape was a
  // 7-way `CASE WHEN rankCol = <r> THEN CAST(ts + make_interval(…)) …` — every arm re-inlined `ts` (a
  // `concat`/`substr`/`CAST` tower) AND re-inlined `rankCol` (itself a 6-way `rankOfLen` CASE when the
  // caller does not pass a hoisted column), so one `closeTemporal` carried 7 copies of `ts` and 7 copies
  // of the precision ladder. Build instead a SINGLE `make_interval` whose components each pick the ±1 at
  // their own slot: `ts` and the interval add appear exactly ONCE, and `rankCol` is referenced per slot
  // (cheap when the caller hoists it to a `__h<N>` column). The `-0.001s` millisecond fallback moves into
  // the seconds slot's own CASE. Byte-different SQL, identical arithmetic.
  private def addUnit(ts: SqlExpr, rankCol: SqlExpr, minus: Boolean): SqlExpr = {
    import CqlType.DateTimePrecision._
    val one = int(if (minus) -1 else 1); val z = int(0)
    val ms = decimal(BigDecimal(if (minus) "-0.001" else "0.001"))
    def slot(r: Int): SqlExpr = ifc(Infix("=", rankCol, int(r)), one, z)
    val secs = whenChain(Seq(
      Infix("=", rankCol, int(Second.rank)) -> one,
      Infix("<", rankCol, int(Second.rank)) -> z),
      ms) // rank > Second.rank == Millisecond: step the sub-second slot
    val iv = Call("make_interval", Seq(
      slot(Year.rank), slot(Month.rank), z, slot(Day.rank), slot(Hour.rank), slot(Minute.rank), secs))
    Cast(Infix("+", ts, iv), "TIMESTAMP_NTZ")
  }

  // ARCH-SQL-CSE: `hoist` (defaulted to `noHoist`) lifts the precision ladder `rankOfLen(length(s))` to a
  // single `__h<N>` column so `addUnit` references it by name instead of re-expanding the 6-way CASE at
  // each interval slot. `s` and its `length` are already alias-rooted (a prior `__h<N>` or a struct
  // column), so `tsOf`/`fmtTrunc` need no further hoisting.
  private def strStep(s: SqlExpr, rankCol: SqlExpr, minus: Boolean, hoist: Hoister = noHoist): SqlExpr =
    fmtTrunc(addUnit(tsOf(s), hoist(rankCol), minus), Call("length", Seq(s)))

  private def closeTemporal(b: SqlExpr, low: Boolean, hoist: Hoister = noHoist): SqlExpr =
    strStep(b, rankOfLen(Call("length", Seq(b))), minus = !low, hoist)

  /** A FHIR date or dateTime string as the engine's temporal value, at most `nominalRank` precision. A value read at
    * day precision or coarser keeps its own calendar date. One read finer is in the evaluation offset
    * ([[toEvaluationOffset]], LANG-DATETIME-OFFSET), the same rule as `CqlOps.fhirMs` (EXEC-SELFDIFF). */
  private def fhirTemporal(s: SqlExpr, nominalRank: Int, hoist: Hoister): SqlExpr = {
    // ARCH-SQL-CSE, EMIT-SQL-LAMBDA-CSE: the read of one FHIR value is bound once, so each use of it reads a column
    // or a carrier field instead of rebuilding the pattern match.
    def ms = hoist(toEvaluationOffset(s))
    if (nominalRank <= DateTimePrecision.Day.rank) Call("substr", Seq(s, int(1), int(lenOfRank(nominalRank))))
    else if (nominalRank >= DateTimePrecision.Millisecond.rank) ms
    else Call("substr", Seq(ms, int(1), int(lenOfRank(nominalRank))))
  }

  /** LANG-DATETIME-OFFSET: FHIR date or dateTime string `s` as the engine's value, at millisecond width when it has a
    * fraction of a second and second width when it has a time with none, in the evaluation offset (HL7 CQL 1.5.3
    * Reference, Types, DateTime: date-times with different offsets compare after normalizing to one offset). A date
    * reads as it is. A date-time is cast to a `TIMESTAMP` with its own offset, an instant, and formatted in the session
    * time zone, so `2024-07-01T23:30:00-05:00` reads as `2024-07-02T04:30:00` in UTC and a value with no offset reads
    * as it is. The cast takes a fraction of any length, so `.5` is `.500`. A string that is no date-time is null.
    *
    * The expression is small on purpose. The array lowering copies a read into every reader, so its size multiplies:
    * a first version that cut the prefix out with patterns grew the measures' SQL by 6 to 64 percent. In a session
    * time zone with daylight saving time, the format uses the offset in force at the value's date. */
  private def toEvaluationOffset(s: SqlExpr): SqlExpr = {
    val width = ifc(Infix("=", Call("substr", Seq(s, int(20), int(1))), str(".")), int(23), int(19))
    ifc(Infix("<=", Call("length", Seq(s)), int(10)), s,
      Call("substr", Seq(Call("date_format", Seq(TryCast(s, "TIMESTAMP"), str("yyyy-MM-dd'T'HH:mm:ss.SSS"))),
        int(1), width)))
  }


  private def dateStruct(parts: Seq[Expr], isDateTime: Boolean, go: Expr => SqlExpr): SqlExpr =
    literalIso(parts, isDateTime) match { case Some(s) => str(s); case None => dateStructDynamic(parts, isDateTime, go) }

  /** LANG-DATETIME-OFFSET: a date-time literal with an offset (`@2024-03-01T23:30:00.000-05:00`), read as a FHIR value
    * is ([[toEvaluationOffset]]): at hour precision or finer in the evaluation offset, at day precision or coarser its
    * own date. A literal's components are constants, so only its offset is new. */
  private def offsetDateTime(parts: Seq[Expr], hours: BigDecimal): SqlExpr = {
    val iso = literalIso(parts, isDateTime = true).getOrElse(throw UnsupportedNode("DateTime",
      "a date-time with a timezone offset whose components are not literals"))
    if (iso.length <= 10) str(iso)
    else {
      val full = literalIso(parts.padTo(7, Literal("{urn:hl7-org:elm-types:r1}Integer", Some("0"))), isDateTime = true).get
      val minutes = (hours * 60).toIntExact
      val offset = f"${if (minutes < 0) "-" else "+"}${math.abs(minutes) / 60}%02d:${math.abs(minutes) % 60}%02d"
      Call("substr", Seq(toEvaluationOffset(str(full + offset)), int(1), int(iso.length)))
    }
  }

  private def literalIso(parts: Seq[Expr], isDateTime: Boolean): Option[String] = {
    val opts = parts.map { case Literal(_, Some(raw)) => raw.toIntOption; case _ => None }
    if (opts.isEmpty || opts.exists(_.isEmpty)) None
    else {
      val v = opts.map(_.get)
      def at(i: Int, d: Int): Int = v.lift(i).getOrElse(d)
      val full = f"${v.head}%04d-${at(1, 1)}%02d-${at(2, 1)}%02dT${at(3, 0)}%02d:${at(4, 0)}%02d:${at(5, 0)}%02d.${at(6, 0)}%03d"
      val rank = if (!isDateTime) math.min(v.size - 1, 2) else math.min(v.size - 1, 6)
      Some(full.substring(0, lenOfRank(rank)))
    }
  }

  private def dateStructDynamic(parts: Seq[Expr], isDateTime: Boolean, go: Expr => SqlExpr): SqlExpr = {
    val cols = parts.map(go)
    def part(i: Int, default: Int, width: Int): SqlExpr =
      Call("lpad", Seq(Cast(Call("coalesce", Seq(cols.lift(i).getOrElse(int(default)), int(default))), "STRING"), int(width), str("0")))
    val full = Call("concat", Seq(part(0, 1, 4), str("-"), part(1, 1, 2), str("-"), part(2, 1, 2),
      str("T"), part(3, 0, 2), str(":"), part(4, 0, 2), str(":"), part(5, 0, 2), str("."), part(6, 0, 3)))
    val rankRaw = (1 until cols.size).foldRight(int(cols.size - 1): SqlExpr) { (i, acc) => ifc(cols(i).isNull, int(i - 1), acc) }
    val rank = if (isDateTime) rankRaw else Call("least", Seq(rankRaw, int(2)))
    val yearNull = cols.headOption.map(_.isNull).getOrElse(bool(false))
    ifc(yearNull, Cast(Null, "STRING"), Call("substr", Seq(full, int(1), lenOfRankCol(rank))))
  }

  private def timeStruct(parts: Seq[Expr], go: Expr => SqlExpr): SqlExpr = {
    val cols = parts.map(go)
    def part(i: Int, default: Int, width: Int): SqlExpr =
      Call("lpad", Seq(Cast(Call("coalesce", Seq(cols.lift(i).getOrElse(int(default)), int(default))), "STRING"), int(width), str("0")))
    val full = Call("concat", Seq(str("1970-01-01T"), part(0, 0, 2), str(":"), part(1, 0, 2), str(":"), part(2, 0, 2), str("."), part(3, 0, 3)))
    val rank = math.min(parts.size + 2, CqlType.DateTimePrecision.Millisecond.rank)
    Call("substr", Seq(full, int(1), int(lenOfRank(rank))))
  }

  /** FHIRHelpers 4.0.1, ToCalendarUnit: the UCUM duration codes and the calendar units ToQuantity gives them. */
  private[lower] val CalendarUnits: Seq[(String, String)] = Seq("ms" -> "millisecond", "s" -> "second", "min" -> "minute",
    "h" -> "hour", "d" -> "day", "wk" -> "week", "mo" -> "month", "a" -> "year")

  private def castScalar(col: SqlExpr, cqlType: String): SqlExpr = {
    val ty = cqlType.substring(cqlType.lastIndexOf('}') + 1)
    ty match {
      case "Boolean"  => col.cast("boolean")
      case "Integer"  => col.cast("int")
      case "Long"     => col.cast("long")
      case "Decimal"  => col.cast("decimal(28,8)")
      case "String"   => col.cast("string")
      case "Quantity" => Struct(Seq("value" -> col.cast("decimal(28,8)"), "unit" -> str("1")))
      case _          => col
    }
  }

  private def literal(l: Literal): SqlExpr = l.value match {
    case None => Null
    case Some(raw) =>
      val ty = l.valueType.substring(l.valueType.lastIndexOf('}') + 1)
      ty match {
        case "Boolean" => bool(raw.toBoolean)
        case "Integer" =>
          raw.toIntOption.map(i => int(i)).getOrElse(
            raw.toLongOption.map(n => int(n)).getOrElse(
              throw UnsupportedNode("Literal[Integer]", s"integer literal '$raw' exceeds the 64-bit range")))
        case "Long"    => int(raw.toLong)
        case "Decimal" => decimal(BigDecimal(raw))
        case "String"  => str(raw)
        case _ => throw UnsupportedNode(s"Literal[$ty]", s"scalar literal type not yet lowered: ${l.valueType}")
      }
  }

  private def precRank(name: String): Int =
    CqlType.DateTimePrecision.ordered.find(_.toString == name).map(_.rank).getOrElse(
      throw UnsupportedNode("SameAs", s"unsupported temporal precision '$name'"))

  /** The fields of a System.Code struct, in the order [[CodeValue]] and FHIRHelpers.ToCode build them. */
  private val codeFields: Seq[(String, String)] =
    Seq("system" -> "string", "version" -> "string", "code" -> "string", "display" -> "string", "userSelected" -> "boolean")
  private val codeSparkType: String = codeFields.map { case (n, t) => s"$n:$t" }.mkString("struct<", ",", ">")

  /** The System.Code of a FHIR Coding `c`, the struct a declared code lowers to ([[CodeValue]]), and null for a null
    * Coding (LANG-TERMINOLOGY). FHIRHelpers 4.0.1, ToCode keeps the code, system, version and display, so
    * `userSelected` is null, as the Java CQF reference returns it. */
  private def codeOfCoding(c: SqlExpr): SqlExpr =
    ifc(c.isNull, Null, Struct(codeFields.map {
      case ("userSelected", t) => "userSelected" -> Cast(Null, t.toUpperCase)
      case (n, _)              => n -> c.getField(n)
    }))

  /** CQL equality of two System.Code structs (LANG-TERMINOLOGY). HL7 CQL 1.5.3 Reference, Comparison Operators, Equal:
    * null if either argument is null, else true when "the values for all elements that have values, by name, are
    * equal". The code, system, version and display are compared. An element null on both sides is equal. An element
    * null on one side only makes the result null, as the Java CQF reference answers, even when another element
    * differs. */
  private def codeEq(a: SqlExpr, b: SqlExpr): SqlExpr = {
    val fields = Seq("code", "system", "version", "display")
    val oneSidedNull = fields.map { f =>
      val (x, y) = (a.getField(f), b.getField(f))
      (x.isNull && y.isNotNull) || (x.isNotNull && y.isNull)
    }.reduce(_ || _)
    ifc(a.isNull || b.isNull || oneSidedNull, Null, fields.map(f => a.getField(f) <=> b.getField(f)).reduce(_ && _))
  }

  /** LANG-STRING: the big-endian UTF-16 bytes of the string `s`. The CQF reference counts and indexes strings by UTF-16
    * code units and Spark by code points, so the string operators that count or index work on these bytes. */
  private def utf16(s: SqlExpr): SqlExpr = Call("encode", Seq(s, str("UTF-16BE")))

  /** LANG-STRING: the number of code units in the UTF-16 bytes `bytes`, as a 32-bit Integer. */
  private def unitCount(bytes: SqlExpr): SqlExpr = Cast(Infix("div", Call("octet_length", Seq(bytes)), int(2)), "INT")

  /** True when some element of `list` satisfies `test`, false for a null or empty list (List Operators, In). `test`
    * must not answer null. */
  private def listHas(list: SqlExpr, test: SqlExpr => SqlExpr): SqlExpr =
    Call("coalesce", Seq(Call("exists", Seq(list, Lambda(Seq("__in"), test(Col("__in"))))), bool(false)))

  private def sparkType(t: CqlType): String = t match {
    case CqlType.IntegerType => "int"
    case CqlType.LongType    => "long"
    case CqlType.DecimalType => "decimal(28,8)"
    case CqlType.BooleanType => "boolean"
    case CqlType.StringType  => "string"
    case _: CqlType.DateType | _: CqlType.DateTimeType | _: CqlType.TimeType => "string"
    case _: CqlType.QuantityType => "struct<value:decimal(28,8),unit:string>"
    case CqlType.IntervalType(p) => s"struct<low:${sparkType(p)},high:${sparkType(p)}>"
    case NamedType("Code")   => codeSparkType
    case _                   => "string"
  }

  /** The Spark type of a primitive CQL value (the cases [[sparkType]] knows), or `None` for any other type, whose
    * Spark type comes from the data model rather than from the CQL type alone. */
  private def primitiveSparkType(t: CqlType): Option[String] = t match {
    case CqlType.IntegerType | CqlType.LongType | CqlType.DecimalType | CqlType.BooleanType | CqlType.StringType |
         _: CqlType.DateType | _: CqlType.DateTimeType | _: CqlType.TimeType | _: CqlType.QuantityType =>
      Some(sparkType(t))
    case CqlType.IntervalType(p) => primitiveSparkType(p).map(_ => sparkType(t))
    case _ => None
  }
}
