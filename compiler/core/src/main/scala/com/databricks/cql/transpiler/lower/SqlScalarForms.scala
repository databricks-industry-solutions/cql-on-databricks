package com.databricks.cql.transpiler.lower

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.emit.SqlExpr._

/** Scalar SQL forms every lowering shares, so each CQL operator has one SQL form: literals, casts, decimal division
  * and equivalence. Each is native Spark SQL, with no lambda and no function call outside Spark. */
object SqlScalarForms {

  // A tiny operator DSL so the port reads like the Column original. Every binary infix is parenthesized
  // by the renderer, so precedence is always explicit.
  private[cql] implicit class Ops(private val e: SqlExpr) extends AnyVal {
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

  /** The Spark SQL type name of a short type name (`int`, `long`, `decimal(28,8)`, a struct type kept as written). */
  private[cql] def sqlType(ddl: String): String = ddl.trim.toLowerCase match {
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

  /** A CQL literal in the encoding values have: a Decimal is `DECIMAL(38,8)`, a null untyped. */
  private[cql] def literal(l: Literal): SqlExpr = l.value match {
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

  /** A scalar cast to CQL type `cqlType` (`{urn:hl7-org:elm-types:r1}Decimal`), in the encoding values have. */
  private[cql] def castScalar(col: SqlExpr, cqlType: String): SqlExpr = {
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

  /** CQL Decimal division (HL7 CQL 1.5.3 Reference, Arithmetic Operators, Divide): to 8 decimal places. The caller
    * makes a zero divisor null. */
  private[cql] def decimalDivide(n: SqlExpr, d: SqlExpr): SqlExpr =
    Call("round", Seq(Cast(n, "DECIMAL(28,8)") / Cast(d, "DECIMAL(28,8)"), int(8)))

  private def ifZero(d: SqlExpr, orElse: SqlExpr): SqlExpr = SqlExpr.Case(Seq((d === int(0)) -> Null), Some(orElse))

  /** CQL `/` (Reference, Arithmetic Operators, Divide): Decimal to 8 places, null for a zero divisor
    * (LANG-RUNTIME-COND). */
  private[cql] def divide(n: SqlExpr, d: SqlExpr): SqlExpr = ifZero(d, decimalDivide(n, d))

  /** CQL `mod` (Reference, Arithmetic Operators, Modulo): null for a zero divisor. */
  private[cql] def modulo(n: SqlExpr, d: SqlExpr): SqlExpr = ifZero(d, n % d)

  /** CQL `div` (Reference, Arithmetic Operators, TruncatedDivide): the quotient truncated toward zero, null for a
    * zero divisor. */
  private[cql] def truncatedDivide(n: SqlExpr, d: SqlExpr): SqlExpr = {
    val q = n / d
    ifZero(d, SqlExpr.Case(Seq((q < int(0)) -> Call("ceil", Seq(q))), Some(Call("floor", Seq(q)))))
  }

  /** CQL `xor` (Reference, Logical Operators, Xor): null when either operand is null (LANG-3VL). */
  private[cql] def xor(a: SqlExpr, b: SqlExpr): SqlExpr =
    SqlExpr.Case(Seq((a.isNull || b.isNull) -> Null), Some(a =!= b))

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
  private[cql] def normalizeString(e: SqlExpr): SqlExpr =
    Call("regexp_replace", Seq(Call("lower", Seq(e)), str("[ \\t\\r\\n]"), str(" ")))

  /** Equivalence at a CQL type, as a reusable two-argument comparison — the ONE place a type's
    * equivalence rule lives, so the `~` arms cannot drift apart. Total by construction (`<=>`):
    * equivalence NEVER returns null. Types whose equivalence needs the operand IR (precision-aware
    * temporals, dimensional quantities, Code/Concept) keep their dedicated `Equivalent` arms in
    * `SqlColumnLowering.lower` and reach here only as `<=>` on the already canonical struct/string encoding. */
  private[cql] def equivAt(t: CqlType): (SqlExpr, SqlExpr) => SqlExpr = t match {
    case StringType  => (a, b) => normalizeString(a) <=> normalizeString(b)
    case DecimalType => (a, b) => Call("round", Seq(a, int(2))) <=> Call("round", Seq(b, int(2)))
    case _           => (a, b) => a <=> b
  }
}
