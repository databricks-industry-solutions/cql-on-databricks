package com.databricks.cql.transpiler.lower

import com.databricks.cql.ir.CqlType
import com.databricks.cql.ir.CqlType.{DateTimeType, IntervalType, ListType, TupleType}
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.emit.SqlExpr._

/** LANG-DATETIME-OFFSET: the read projection of a define's value. A date-time is stored with no offset, and a define
  * that reads another reads that plain value. HL7 CQL 1.5.3 Reference, Types, DateTime: a date-time with no offset
  * takes the offset of the evaluation request. So a reader of a define's result reads its value through this
  * projection, which appends that offset to every millisecond-precision date-time in the value, as the Java CQF
  * reference renders one. A coarser date-time renders with no offset in the reference, and keeps none here.
  *
  * The projection follows the value's CQL type: a date-time, an interval's bounds, a list's elements and a tuple's
  * elements. A value whose type holds no date-time reads as it is. A date-time inside a Choice value, or inside a
  * value of a type the compiler does not know, reads with no offset (`compiler/docs/known-limitations.md`). */
object SqlValueRead {

  /** The evaluation request's offset: the session time zone's offset now, as `+hh:mm` (`+00:00` in UTC). */
  val evaluationOffset: SqlExpr = Call("date_format", Seq(Call("current_timestamp", Nil), str("xxx")))

  /** The length of a millisecond-precision date-time, `yyyy-MM-ddTHH:mm:ss.SSS`. */
  private val MillisecondLength = 23

  /** `value`, of CQL type `t`, with the evaluation offset appended to each millisecond-precision date-time in it. */
  def of(t: CqlType, value: SqlExpr): SqlExpr = project(t, value, 0)

  private def project(t: CqlType, v: SqlExpr, depth: Int): SqlExpr =
    if (!holdsDateTime(t)) v
    else t match {
      case _: DateTimeType =>
        Case(Seq(Infix("=", Call("length", Seq(v)), int(MillisecondLength)) -> Call("concat", Seq(v, evaluationOffset))),
          Some(v))
      case IntervalType(p) =>
        nullSafe(v, Struct(Seq("low" -> project(p, Field(v, "low"), depth), "high" -> project(p, Field(v, "high"), depth))))
      case ListType(e) =>
        val x = s"__read$depth"
        Call("transform", Seq(v, Lambda(Seq(x), project(e, Col(x), depth + 1))))
      case TupleType(es) =>
        nullSafe(v, Struct(es.map { case (n, et) => n -> project(et, Field(v, n), depth) }))
      case _ => v
    }

  /** A struct rebuilt from a null struct is a struct of nulls, so a null value stays null. */
  private def nullSafe(v: SqlExpr, rebuilt: SqlExpr): SqlExpr = Case(Seq(Postfix(v, "IS NULL") -> Null), Some(rebuilt))

  /** True when a value of type `t` can hold a date-time this projection reaches. */
  private[lower] def holdsDateTime(t: CqlType): Boolean = t match {
    case _: DateTimeType => true
    case IntervalType(p) => holdsDateTime(p)
    case ListType(e)     => holdsDateTime(e)
    case TupleType(es)   => es.exists { case (_, et) => holdsDateTime(et) }
    case _               => false
  }
}
