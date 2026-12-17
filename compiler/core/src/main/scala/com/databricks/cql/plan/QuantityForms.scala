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
