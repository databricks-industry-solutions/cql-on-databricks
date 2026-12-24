package com.databricks.cql.plan

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.sema.{Ucum, ViewSlots}
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.lower.SqlScalarForms._

/** LANG-QUANTITY: the relational lowering's SQL forms over a System Quantity, `STRUCT<value DECIMAL(28,8), unit
  * STRING>`, the encoding results hold. Each form is native Spark SQL with no lambda. */
object QuantityForms {

  /** A System Quantity: its value and its unit. */
  val SqlType = "STRUCT<value: DECIMAL(28,8), unit: STRING>"

  /** A System Ratio: its numerator and its denominator, each a System Quantity (HL7 CQL 1.5.3 Reference, Types, Ratio). */
  val RatioSqlType = s"STRUCT<numerator: $SqlType, denominator: $SqlType>"

  /** A quantity literal. */
  def literal(value: BigDecimal, unit: String): SqlExpr =
    Struct(Seq("value" -> Cast(decimal(value), "DECIMAL(28,8)"), "unit" -> str(unit)))

  /** The unit of `q` when the compiler knows it: a literal's. */
  def staticUnit(q: SqlExpr): Option[String] = q match {
    case Struct(fs) => fs.collectFirst { case ("unit", Lit(t)) if SqlExpr.unquote(t).isDefined => SqlExpr.unquote(t).get }
    case _          => None
  }

  /** HL7 CQL 1.5.3 Reference, Comparison Operators, over quantities: `op` of the two values in a common unit. Two
    * known units convert by the UCUM table, and units that do not convert fail the compile. A unit known only per
    * row is scaled to the other's known unit, null when the two do not convert. With neither known, the values
    * compare when the units are equal, else null. `bind` makes an expression read several times one column. */
  def compare(o: ScalarOp, op: (SqlExpr, SqlExpr) => SqlExpr, a0: SqlExpr, b0: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    def value(q: SqlExpr) = Field(q, "value")
    (staticUnit(a0), staticUnit(b0)) match {
      case (Some(ua), Some(ub)) if ua != ub && Ucum.isDurationUnit(ua) && Ucum.isDurationUnit(ub) &&
          (o == ScalarOp.Equal || o == ScalarOp.NotEqual || sameDuration(ua, ub)) =>
        // Comparing Quantities with Time-Valued Units: a precise duration converts by its milliseconds. A year or a
        // month compares by count only with a unit of its own field and kind (`years` and `year`), and under `=` and
        // `!=` with any other duration unit (`1 year = 1 'a'`) the result is null. An ordering across magnitudes
        // (`1 day < 25 hours`) takes the UCUM table below.
        (Ucum.durationPreciseMs(ua), Ucum.durationPreciseMs(ub)) match {
          case (Some(ma), Some(mb)) => op(value(a0) * decimal(ma), value(b0) * decimal(mb))
          case _ if sameDuration(ua, ub) => op(value(a0), value(b0))
          case _                         => Cast(Null, "BOOLEAN")
        }
      case (Some(ua), Some(ub)) =>
        if (ua == ub) op(value(a0), value(b0))
        else Ucum.conversion(ua, ub) match {
          case Some(f) => op(value(a0) * decimal(f), value(b0))
          case None    => throw UnsupportedNode("Quantity", s"a comparison of quantities in '$ua' and '$ub', which do not convert")
        }
      case (None, Some(ub)) if Ucum.baseFactors(ub).isDefined => op(scaledTo(bind(a0), ub), value(b0))
      case (Some(ua), None) if Ucum.baseFactors(ua).isDefined => op(value(a0), scaledTo(bind(b0), ua))
      case _ =>
        val (a, b) = (bind(a0), bind(b0))
        SqlExpr.Case(Seq((Field(a, "unit") === Field(b, "unit")) -> op(value(a), value(b))), Some(Null))
    }
  }

  /** HL7 CQL 1.5.3 Reference, Comparison Operators, Equivalent, over quantities: the values are equivalent in a
    * common unit, and the result is never null (two nulls are equivalent, a null and a value are not). Two known
    * units convert by the UCUM table, and a year or a month by the nominal relations of Comparing Quantities with
    * Time-Valued Units (`1 year ~ 12 months ~ 365 days`, `1 month ~ 30 days`, `1 year ~ 1 'a'`). A unit known only
    * per row is scaled to the other's known unit, and is not equivalent when the two do not convert. Known units
    * that do not convert, and two units both known only per row, fail the compile. `bind` is as for [[compare]]. */
  def equivalent(a0: SqlExpr, b0: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    def value(q: SqlExpr) = Field(q, "value")
    val dayMs = BigDecimal(86400000)
    /** A duration unit's milliseconds, a year's nominal 365 days or a month's 30 days, and its field. */
    def nominal(u: String): Option[(String, BigDecimal)] =
      Ucum.durationPreciseMs(u).map("precise" -> _).orElse(Ucum.durationImprecise(u).map {
        case ("year", _) => "year" -> BigDecimal(365) * dayMs
        case (f, _)      => f -> BigDecimal(30) * dayMs
      })
    (staticUnit(a0), staticUnit(b0)) match {
      case (Some(ua), Some(ub)) if ua == ub => value(a0) <=> value(b0)
      case (Some(ua), Some(ub)) if Ucum.isDurationUnit(ua) && Ucum.isDurationUnit(ub) =>
        (nominal(ua).get, nominal(ub).get) match {
          case ((fa, _), (fb, _)) if fa == fb && fa != "precise" => value(a0) <=> value(b0)
          case (("year", _), ("month", _))                       => (value(a0) * int(12)) <=> value(b0)
          case (("month", _), ("year", _))                       => value(a0) <=> (value(b0) * int(12))
          case ((_, ma), (_, mb))                                => (value(a0) * decimal(ma)) <=> (value(b0) * decimal(mb))
        }
      case (Some(ua), Some(ub)) =>
        Ucum.conversion(ua, ub) match {
          case Some(f) => (value(a0) * decimal(f)) <=> value(b0)
          case None    => throw UnsupportedNode("Quantity", s"an equivalence of quantities in '$ua' and '$ub', which do not convert")
        }
      case _ if isNull(a0) || isNull(b0)                      => a0.isNull && b0.isNull
      case (None, Some(ub)) if Ucum.baseFactors(ub).isDefined => unknownTo(bind(a0), b0, ub)
      case (Some(ua), None) if Ucum.baseFactors(ua).isDefined => unknownTo(bind(b0), a0, ua)
      case _ => throw UnsupportedNode("Quantity", "an equivalence of quantities whose units are not known")
    }
  }

  /** Do duration units `ua` and `ub` name one magnitude (`day`, `days` and `d`, or `years` and `year`)? */
  private def sameDuration(ua: String, ub: String): Boolean =
    Ucum.durationPreciseMs(ua).exists(Ucum.durationPreciseMs(ub).contains) ||
      Ucum.durationImprecise(ua).exists(Ucum.durationImprecise(ub).contains)

  /** Is `q` a null literal, typed or not? */
  private def isNull(q: SqlExpr): Boolean = q match {
    case Null | Cast(Null, _) => true
    case _                    => false
  }

  /** `q`, whose unit is known only per row, equivalent to `k` in its known unit `u`: never null. */
  private def unknownTo(q: SqlExpr, k: SqlExpr, u: String): SqlExpr =
    SqlExpr.Case(Seq((q.isNull || k.isNull) -> (q.isNull && k.isNull)),
      Some(Call("coalesce", Seq(scaledTo(q, u) === Field(k, "value"), bool(false)))))

  /** HL7 CQL 1.5.3 Reference, Quantity Operators, ConvertQuantity: `q` in unit `target`, its value times its unit's
    * factor over the target's (`Ucum.baseFactors`). A null quantity gives null, and so does a unit known only per row
    * that does not convert. A known unit that does not convert fails the compile. `bind` is as for [[compare]].
    *
    * A calendar keyword (`day`, `week`, ...) as the source is null, even the identity. CQF 4.8.0 gives null: FHIRHelpers'
    * ToQuantity reads a UCUM duration code as its calendar name (`d` is `day`), and the UCUM service CQF converts with
    * rejects a calendar name, so its convertQuantity returns null. The translator writes a calendar target as its UCUM
    * symbol, so no keyword target reaches here. The Reference does not decide this for ConvertQuantity (it equates
    * calendar and UCUM time units only for comparisons), so CQF decides. Comparisons, equivalence and arithmetic keep the
    * calendar keywords. */
  def convert(q0: SqlExpr, target: String, bind: SqlExpr => SqlExpr): SqlExpr = {
    def in(v: SqlExpr): SqlExpr = Struct(Seq("value" -> Cast(v, "DECIMAL(28,8)"), "unit" -> str(target)))
    // The target's convertible units without the calendar keywords, as CQF's UCUM service sees them.
    val convertible = Ucum.baseFactors(target).map { case (units, t) =>
      units.filterNot { case (u, _) => Ucum.isCalendarName(u) } -> t }
    (staticUnit(q0), convertible) match {
      case (Some(u), _) if Ucum.isCalendarName(u) => Cast(Null, SqlType)
      case (Some(u), _) if u == target => q0
      case (Some(u), Some((units, t))) if units.exists(_._1 == u) =>
        SqlExpr.Case(Seq(Field(q0, "value").isNull -> Cast(Null, SqlType)),
          Some(in(Field(q0, "value") * decimal(units.find(_._1 == u).get._2) / decimal(t))))
      case (Some(u), _) =>
        throw UnsupportedNode("ConvertQuantity", s"a conversion of a quantity in '$u' to '$target', which do not convert")
      case (None, Some((units, t))) =>
        val q = bind(q0)
        val v = bind(convertedValue(q, units, t))
        SqlExpr.Case(Seq((Field(q, "unit") === str(target)) -> q, v.isNull -> Cast(Null, SqlType)), Some(in(v)))
      case (None, None) =>
        val q = bind(q0)
        SqlExpr.Case(Seq((Field(q, "unit") === str(target)) -> q), Some(Cast(Null, SqlType)))
    }
  }

  /** The value of `q` in the target whose convertible units and factor are `units` and `t`: its value times the factor
    * of its unit among `units`, over `t`. Null for a unit `units` does not hold, which a calendar keyword is for `convert`. */
  private def convertedValue(q: SqlExpr, units: Seq[(String, BigDecimal)], t: BigDecimal): SqlExpr = {
    val factors = Call("map", units.flatMap { case (u, f) => Seq(str(u), decimal(f)) })
    Field(q, "value") * Call("try_element_at", Seq(factors, Field(q, "unit"))) / decimal(t)
  }

  /** HL7 CQL 1.5.3 Reference, Arithmetic Operators, over quantities. `+` and `-` convert both to the coarser of two
    * known units. `*` gives the UCUM product of the units and `/` their quotient, a dimensionless `'1'` leaving the
    * other, and `/` by zero is null. With a unit known only per row, `+` and `-` need equal units (else null) and the
    * product and quotient units are built per row. `mod` and `div` need one unit and give it, and a result with no
    * value, as for a zero divisor, is null. `op` is `+`, `-`, `*`, `/`, `mod` or `div`. */
  def arithmetic(op: String, a0: SqlExpr, b0: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    def q(v: SqlExpr, unit: SqlExpr): SqlExpr = Struct(Seq("value" -> Cast(v, "DECIMAL(28,8)"), "unit" -> unit))
    def value(x: SqlExpr) = Field(x, "value")
    val (a, b) = (bind(a0), bind(b0))
    val nul = Cast(Null, SqlType)
    def zero(body: SqlExpr): SqlExpr = SqlExpr.Case(Seq((value(b) === int(0)) -> nul), Some(body))
    val known = (staticUnit(a0), staticUnit(b0))
    val out = op match {
      case "+" | "-" =>
        def combine(x: SqlExpr, y: SqlExpr) = if (op == "+") x + y else x - y
        known match {
          case (Some(ua), Some(ub)) =>
            if (!Ucum.commensurable(ua, ub))
              throw UnsupportedNode("Quantity", s"arithmetic of quantities in '$ua' and '$ub', which do not convert")
            val target = if (ua == ub || Ucum.factor(ua).zip(Ucum.factor(ub)).exists { case (fa, fb) => fa >= fb }) ua else ub
            def to(u: String, v: SqlExpr) = if (u == target) v else v * decimal(Ucum.conversion(u, target).get)
            q(combine(to(ua, value(a)), to(ub, value(b))), str(target))
          case _ =>
            SqlExpr.Case(Seq((Field(a, "unit") === Field(b, "unit")) -> q(combine(value(a), value(b)), Field(a, "unit"))),
              Some(nul))
        }
      case "*" =>
        known match {
          case (Some(ua), Some(ub)) => q(value(a) * value(b), str(Ucum.product(Some(ua), Some(ub)).get))
          case _ =>
            val (ua, ub) = (Field(a, "unit"), Field(b, "unit"))
            q(value(a) * value(b), SqlExpr.Case(Seq((ub === str("1")) -> ua, (ua === str("1")) -> ub),
              Some(Call("concat", Seq(ua, str("."), ub)))))
        }
      // Modulo and TruncatedDivide of two quantities in one unit, in that unit.
      case "mod" | "div" =>
        def combine(x: SqlExpr, y: SqlExpr) = if (op == "mod") modulo(x, y) else truncatedDivide(x, y)
        known match {
          // The CQF reference takes `mod` and `div` of the values whatever the units (`1 'g' mod 300 'mg'` is `1 'g'`),
          // and the Reference does not say to convert, so two known units that differ fail the compile.
          case (Some(ua), Some(ub)) if ua != ub =>
            throw UnsupportedNode("Quantity", s"$op of quantities in '$ua' and '$ub', two units")
          case (Some(ua), Some(_)) => q(combine(value(a), value(b)), str(ua))
          case _ =>
            SqlExpr.Case(Seq((Field(a, "unit") === Field(b, "unit")) -> q(combine(value(a), value(b)), Field(a, "unit"))),
              Some(nul))
        }
      case "/" =>
        known match {
          case (Some(ua), Some(ub)) if ua != ub && ub != "1" && Ucum.commensurable(ua, ub) =>
            zero(q(decimalDivide(value(a) * decimal(Ucum.factor(ua).get), value(b) * decimal(Ucum.factor(ub).get)),
              str("1")))
          case (Some(ua), Some(ub)) => zero(q(decimalDivide(value(a), value(b)), str(Ucum.quotient(Some(ua), Some(ub)).get)))
          case _ =>
            val (ua, ub) = (Field(a, "unit"), Field(b, "unit"))
            zero(q(decimalDivide(value(a), value(b)), SqlExpr.Case(Seq((ub === str("1")) -> ua, (ua === ub) -> str("1")),
              Some(Call("concat", Seq(ua, str("/"), ub))))))
        }
    }
    // A quantity with no value is null: a null operand gives no value, and so does a zero divisor.
    val r = bind(out)
    SqlExpr.Case(Seq(Field(r, "value").isNull -> Null), Some(r))
  }

  /** HL7 CQL 1.5.3 Reference, Arithmetic Operators, Negate, Abs, Predecessor and Successor over a quantity: `f` of
    * its value, in its unit, and null for a null quantity. A literal keeps its unit known. `bind` is as for
    * [[compare]]. */
  def ofValue(f: SqlExpr => SqlExpr, q0: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = (q0, staticUnit(q0)) match {
    case (Struct(_), Some(u)) => literalOf(f(Field(q0, "value")), str(u))
    case _ =>
      val q = bind(q0)
      SqlExpr.Case(Seq(q.isNull -> Cast(Null, SqlType)), Some(literalOf(f(Field(q, "value")), Field(q, "unit"))))
  }

  /** HL7 CQL 1.5.3 Reference, Type Operators, ToQuantity of an Integer or a Decimal `n`: the number in unit `'1'`, and
    * null for a null. A literal keeps its unit known. */
  def ofNumber(n: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = n match {
    case Lit(_) if n != Null => literalOf(n, str("1"))
    case _ =>
      val v = bind(n)
      SqlExpr.Case(Seq(v.isNull -> Cast(Null, SqlType)), Some(literalOf(v, str("1"))))
  }

  private def literalOf(value: SqlExpr, unit: SqlExpr): SqlExpr =
    Struct(Seq("value" -> Cast(value, "DECIMAL(28,8)"), "unit" -> unit))

  /** HL7 CQL 1.5.3 Reference, Comparison Operators, Equal, over quantities: two quantities are equal when their values
    * are equal in a common unit. Each is read in the base unit of its dimension, its value times the unit's factor. A
    * unit the table does not hold is its own base, unscaled, so only equal units compare. Two values in this form are
    * equal exactly when the quantities are (distinct groups by them). */
  def canonical(q: SqlExpr): Seq[SqlExpr] = {
    val (v, u) = (Field(q, "value"), Field(q, "unit"))
    val base = Call("try_element_at", Seq(Call("map", Ucum.dimensionBases.flatMap { case (n, b) => Seq(str(n), str(b)) }), u))
    Seq(Call("coalesce", Seq(v * factorOf(u), v)), Call("coalesce", Seq(base, u)))
  }

  /** LANG-QUERY-SORT: the order of quantity `q`, as two sort keys: the base unit of its unit's dimension, then its value
    * in that unit ([[canonical]]). HL7 CQL 1.5.3 Reference, Comparison Operators: quantities compare by their values in
    * a common unit. Quantities whose units do not convert do not compare, and CQF fails the evaluation. One patient's
    * data never fails a run (LANG-RUNTIME-COND), so they order apart, by base unit, each kind by value. A unit the UCUM
    * table does not hold is its own base. */
  def orderKeys(q: SqlExpr): Seq[SqlExpr] = canonical(q).reverse

  /** The UCUM factor of unit `u` (`Ucum.factors`), null for a unit the table does not hold. */
  private def factorOf(u: SqlExpr): SqlExpr =
    Call("try_element_at", Seq(Call("map", Ucum.factors.flatMap { case (n, f) => Seq(str(n), decimal(f)) }), u))

  /** LANG-AGGREGATE-FUNCTIONS, HL7 CQL 1.5.3 Reference, Aggregate Functions, over the quantities `q` of one group:
    * `Sum`, `Avg`, `Median`, `Variance` and `StdDev` (and the population ones) in the coarsest unit among them, the
    * variances in its square. `Min` and `Max` give the least or greatest element in its own unit. Null quantities and
    * values are ignored, and no value gives null. A unit the UCUM table does not hold counts as a factor of 1, so
    * equal such units aggregate as they are. `kind` is the reduction's name. */
  def aggregate(kind: String, q: SqlExpr): SqlExpr = {
    val (v, u) = (Field(q, "value"), Field(q, "unit"))
    val f = SqlExpr.Case(Seq(v.isNotNull -> Call("coalesce", Seq(factorOf(u), decimal(1)))), None)
    val scaled = v * f
    val coarse = Call("max", Seq(f))
    val unit = Call("max_by", Seq(u, f))
    def in(value: SqlExpr, unit: SqlExpr): SqlExpr =
      SqlExpr.Case(Seq((Call("count", Seq(v)) === int(0)) -> Cast(Null, SqlType)),
        Some(Struct(Seq("value" -> Cast(value, "DECIMAL(28,8)"), "unit" -> unit))))
    val squared = SqlExpr.Case(Seq((unit === str("1")) -> str("1")), Some(Call("concat", Seq(unit, str("2")))))
    def double(x: SqlExpr): SqlExpr = Cast(x, "DOUBLE")
    kind match {
      case "Sum"                => in(Call("sum", Seq(scaled)) / coarse, unit)
      case "Avg"                => in(decimalDivide(Call("sum", Seq(scaled)), Call("count", Seq(v))) / coarse, unit)
      case "Min"                => Call("min_by", Seq(q, scaled))
      case "Max"                => Call("max_by", Seq(q, scaled))
      case "Median"             =>
        val sorted = Call("array_sort", Seq(Call("collect_list", Seq(Cast(scaled, "DECIMAL(38,12)")))))
        val n = Call("size", Seq(sorted))
        in((Call("get", Seq(sorted, Infix("div", n - int(1), int(2)))) + Call("get", Seq(sorted, Infix("div", n, int(2))))) /
          int(2) / coarse, unit)
      case "Variance"           => in(Call("var_samp", Seq(scaled)) / (double(coarse) * double(coarse)), squared)
      case "PopulationVariance" => in(Call("var_pop", Seq(scaled)) / (double(coarse) * double(coarse)), squared)
      case "StdDev"             =>
        in(Call("sqrt", Seq(Call("round", Seq(Call("var_samp", Seq(scaled)) / (double(coarse) * double(coarse)), int(8))))), unit)
      case "PopulationStdDev"   =>
        in(Call("sqrt", Seq(Call("round", Seq(Call("var_pop", Seq(scaled)) / (double(coarse) * double(coarse)), int(8))))), unit)
      case other                => throw UnsupportedNode(other, s"$other of quantities")
    }
  }

  /** The value of `q` in unit `target`: its value times its unit's factor over the target's, null for a unit that
    * does not convert. */
  private def scaledTo(q: SqlExpr, target: String): SqlExpr = {
    val (units, t) = Ucum.baseFactors(target).get
    val factors = Call("map", units.flatMap { case (u, f) => Seq(str(u), decimal(f)) })
    Field(q, "value") * Call("try_element_at", Seq(factors, Field(q, "unit"))) / decimal(t)
  }

  /** FHIRHelpers 4.0.1, ToQuantity: null for a null quantity or value and for a comparator (a runtime error there,
    * LANG-RUNTIME-COND), the value and its calendar unit (ToCalendarUnit of the code, else the unit, else `1`) for a
    * UCUM or calendar-unit system or none, and null for another system. `bind` is as for [[fromStored]]. */
  def fhirQuantity(q0: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    val q = bind(q0)
    // A field the bound data's view leaves out holds no value, so it is read as null (DATA-MODEL-SUBSET).
    val held = ViewSlots.heldFields("Quantity")
    def field(name: String, sqlType: String): SqlExpr =
      if (held.forall(_.contains(name))) Field(q, name) else Cast(Null, sqlType)
    val code = bind(Call("coalesce", Seq(field("code", "STRING"), field("unit", "STRING"), str("1"))))
    val calendarUnit = SqlExpr.Case(Seq("ms" -> "millisecond", "s" -> "second", "min" -> "minute", "h" -> "hour",
      "d" -> "day", "wk" -> "week", "mo" -> "month", "a" -> "year").map { case (c, u) => (code === str(c)) -> str(u) },
      Some(code))
    val system = field("system", "STRING")
    SqlExpr.Case(Seq(
      (q.isNull || field("value", "DECIMAL(28,8)").isNull || field("comparator", "STRING").isNotNull) -> Cast(Null, SqlType),
      (system.isNull || system === str("http://unitsofmeasure.org") ||
        system === str("http://hl7.org/fhirpath/CodeSystem/calendar-units")) ->
        Struct(Seq("value" -> Cast(field("value", "DECIMAL(28,8)"), "DECIMAL(28,8)"), "unit" -> calendarUnit))),
      Some(Cast(Null, SqlType)))
  }


}
