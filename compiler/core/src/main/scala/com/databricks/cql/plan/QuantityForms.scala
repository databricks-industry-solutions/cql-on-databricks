package com.databricks.cql.plan

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.sema.Ucum
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.lower.SqlScalarForms._

/** LANG-QUANTITY: the relational lowering's SQL forms over a System Quantity, `STRUCT<value DECIMAL(28,8), unit
  * STRING>`, the encoding results hold. Each form is native Spark SQL with no lambda. */
object QuantityForms {

  /** A System Quantity: its value and its unit. */
  val SqlType = "STRUCT<value: DECIMAL(28,8), unit: STRING>"

  /** A quantity literal. */
  def literal(value: BigDecimal, unit: String): SqlExpr =
    Struct(Seq("value" -> Cast(decimal(value), "DECIMAL(28,8)"), "unit" -> str(unit)))

  /** The unit of `q` when the compiler knows it: a literal's. */
  def staticUnit(q: SqlExpr): Option[String] = q match {
    case Struct(fs) => fs.collectFirst { case ("unit", Lit(t)) if t.startsWith("'") => t.drop(1).dropRight(1).replace("''", "'") }
    case _          => None
  }

  /** HL7 CQL 1.5.3 Reference, Comparison Operators, over quantities: `op` of the two values in a common unit. Two
    * known units convert by the UCUM table, and units that do not convert fail the compile. A unit known only per
    * row is scaled to the other's known unit, null when the two do not convert. With neither known, the values
    * compare when the units are equal, else null. `bind` makes an expression read several times one column. */
  def compare(op: (SqlExpr, SqlExpr) => SqlExpr, a0: SqlExpr, b0: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    def value(q: SqlExpr) = Field(q, "value")
    (staticUnit(a0), staticUnit(b0)) match {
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

  /** HL7 CQL 1.5.3 Reference, Quantity Operators, ConvertQuantity: `q` in unit `target`, its value times its unit's
    * factor over the target's (`Ucum.baseFactors`). A null quantity gives null, and so does a unit known only per row
    * that does not convert. A known unit that does not convert fails the compile. `bind` is as for [[compare]]. */
  def convert(q0: SqlExpr, target: String, bind: SqlExpr => SqlExpr): SqlExpr = {
    def in(v: SqlExpr): SqlExpr = Struct(Seq("value" -> Cast(v, "DECIMAL(28,8)"), "unit" -> str(target)))
    (staticUnit(q0), Ucum.baseFactors(target)) match {
      case (Some(u), _) if u == target => q0
      case (Some(u), Some((units, t))) if units.exists(_._1 == u) =>
        SqlExpr.Case(Seq(Field(q0, "value").isNull -> Cast(Null, SqlType)),
          Some(in(Field(q0, "value") * decimal(units.find(_._1 == u).get._2) / decimal(t))))
      case (Some(u), _) =>
        throw UnsupportedNode("ConvertQuantity", s"a conversion of a quantity in '$u' to '$target', which do not convert")
      case (None, Some(_)) =>
        val q = bind(q0)
        val v = bind(scaledTo(q, target))
        SqlExpr.Case(Seq((Field(q, "unit") === str(target)) -> q, v.isNull -> Cast(Null, SqlType)), Some(in(v)))
      case (None, None) =>
        val q = bind(q0)
        SqlExpr.Case(Seq((Field(q, "unit") === str(target)) -> q), Some(Cast(Null, SqlType)))
    }
  }

  /** HL7 CQL 1.5.3 Reference, Arithmetic Operators, over quantities. `+` and `-` convert both to the coarser of two
    * known units. `*` gives the UCUM product of the units and `/` their quotient, a dimensionless `'1'` leaving the
    * other, and `/` by zero is null. With a unit known only per row, `+` and `-` need equal units (else null) and the
    * product and quotient units are built per row. `op` is `+`, `-`, `*` or `/`. */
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
    SqlExpr.Case(Seq((a.isNull || b.isNull) -> nul), Some(out))
  }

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
    val code = bind(Call("coalesce", Seq(Field(q, "code"), Field(q, "unit"), str("1"))))
    val calendarUnit = SqlExpr.Case(Seq("ms" -> "millisecond", "s" -> "second", "min" -> "minute", "h" -> "hour",
      "d" -> "day", "wk" -> "week", "mo" -> "month", "a" -> "year").map { case (c, u) => (code === str(c)) -> str(u) },
      Some(code))
    val system = Field(q, "system")
    SqlExpr.Case(Seq(
      (q.isNull || Field(q, "value").isNull || Field(q, "comparator").isNotNull) -> Cast(Null, SqlType),
      (system.isNull || system === str("http://unitsofmeasure.org") ||
        system === str("http://hl7.org/fhirpath/CodeSystem/calendar-units")) ->
        Struct(Seq("value" -> Cast(Field(q, "value"), "DECIMAL(28,8)"), "unit" -> calendarUnit))),
      Some(Cast(Null, SqlType)))
  }


}
