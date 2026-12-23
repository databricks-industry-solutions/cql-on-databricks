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

  /** LANG-CHOICE-RESOURCE: the tag of FHIR type `localName` as a member of a choice (`FHIR.Encounter`), the value of a
    * choice struct's `__choice` field. */
  private[cql] def resourceTag(localName: String): String = "FHIR." + localName

  /** LANG-CHOICE-RESOURCE: the field of a choice struct that holds its member of tag `tag` (`asFHIR_Encounter`). */
  private[cql] def choiceSlotOf(tag: String): String = "as" + tag.replaceAll("[^A-Za-z0-9]", "_")

  /** LANG-TERMINOLOGY: the fields of a System.Code struct, in the order a declared code and FHIRHelpers.ToCode build
    * them. */
  private[cql] val codeFields: Seq[(String, String)] =
    Seq("system" -> "string", "version" -> "string", "code" -> "string", "display" -> "string", "userSelected" -> "boolean")
  private[cql] val codeSparkType: String = codeFields.map { case (n, t) => s"$n:$t" }.mkString("struct<", ",", ">")

  /** LANG-TERMINOLOGY: a declared code as a value, the System.Code struct the reference returns (its code, its code
    * system's url and version, its display). */
  private[cql] def codeValue(system: String, code: String, display: Option[String], version: Option[String]): SqlExpr = {
    def opt(s: Option[String]): SqlExpr = s.map(str).getOrElse(Cast(Null, "STRING"))
    Struct(Seq("system" -> str(system), "version" -> opt(version), "code" -> str(code), "display" -> opt(display),
      "userSelected" -> Cast(Null, "BOOLEAN")))
  }

  /** The System.Code of a FHIR Coding `c`, the struct a declared code lowers to, and null for a null Coding
    * (LANG-TERMINOLOGY). FHIRHelpers 4.0.1, ToCode keeps the code, system, version and display, so `userSelected` is
    * null, as the Java CQF reference returns it. */
  private[cql] def codeOfCoding(c: SqlExpr, held: String => Boolean = _ => true): SqlExpr =
    SqlExpr.Case(Seq(c.isNull -> Null), Some(Struct(codeFields.map {
      case ("userSelected", t) => "userSelected" -> Cast(Null, t.toUpperCase)
      // DATA-MODEL-SUBSET: a Coding element the bound data leaves out is null on every row.
      case (n, t) if !held(n) => n -> Cast(Null, t.toUpperCase)
      case (n, _)              => n -> c.getField(n)
    })))

  /** CQL equality of two System.Code structs (LANG-TERMINOLOGY). HL7 CQL 1.5.3 Reference, Comparison Operators, Equal:
    * null if either argument is null, else true when "the values for all elements that have values, by name, are
    * equal". The code, system, version and display are compared. An element null on both sides is equal. An element
    * null on one side only makes the result null, as the Java CQF reference answers, even when another element
    * differs. */
  private[cql] def codeEq(a: SqlExpr, b: SqlExpr): SqlExpr = {
    val fields = Seq("code", "system", "version", "display")
    val oneSidedNull = fields.map { f =>
      val (x, y) = (a.getField(f), b.getField(f))
      (x.isNull && y.isNotNull) || (x.isNotNull && y.isNull)
    }.reduce(_ || _)
    SqlExpr.Case(Seq((a.isNull || b.isNull || oneSidedNull) -> Null), Some(fields.map(f => a.getField(f) <=> b.getField(f)).reduce(_ && _)))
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

  /** CQL `Floor`, `Ceiling` and `Truncate` (Reference, Arithmetic Operators) give an Integer, null when the result
    * does not fit one (LANG-RUNTIME-COND). `try_cast` reads its operand once, so a large operand is not copied into the
    * SQL again. A decimal cast to an integer truncates toward zero, which is `Truncate`. */
  private[cql] def toInt32OrNull(c: SqlExpr): SqlExpr = TryCast(c, "INT")
  private[cql] def floor(a: SqlExpr): SqlExpr = toInt32OrNull(Call("floor", Seq(a)))
  private[cql] def ceiling(a: SqlExpr): SqlExpr = toInt32OrNull(Call("ceil", Seq(a)))
  private[cql] def truncate(a: SqlExpr): SqlExpr = toInt32OrNull(a)

  /** CQL `Power` (Reference, Arithmetic Operators, Power). */
  private[cql] def power(a: SqlExpr, b: SqlExpr): SqlExpr = Call("power", Seq(a, b))

  /** CQL `Round` (Reference, Arithmetic Operators, Round) to `scale` places, known at compile time. */
  private[cql] def round(a: SqlExpr, scale: Int): SqlExpr = Call("round", Seq(a, int(scale)))

  /** CQL `Exp` (Reference, Arithmetic Operators, Exp). */
  private[cql] def exp(a: SqlExpr): SqlExpr = Call("exp", Seq(a))

  /** CQL `Ln` (Reference, Arithmetic Operators, Ln): null for a negative operand (LANG-RUNTIME-COND). */
  private[cql] def ln(a: SqlExpr): SqlExpr = SqlExpr.Case(Seq((a < int(0)) -> Null), Some(Call("ln", Seq(a))))

  /** CQL `Log` (Reference, Arithmetic Operators, Log): null for an operand or a base that is not positive, and for
    * base 1 (LANG-RUNTIME-COND). */
  private[cql] def log(x: SqlExpr, base: SqlExpr): SqlExpr = {
    val lb = Call("ln", Seq(base))
    SqlExpr.Case(Seq((x <= int(0) || base <= int(0) || lb === int(0)) -> Null), Some(Call("ln", Seq(x)) / lb))
  }

  /** CQL `Predecessor` and `Successor` of a number (Reference, Arithmetic Operators): one step of the type, `minus`
    * for the predecessor. EXEC-SQL-DECIMAL-STEP: the CQL decimal step is 1e-8, in the 8th decimal place. Decimal
    * literals lower to DECIMAL(38,8) (`decimal`), and Spark's sum of two (38,8) operands overflows precision 38 and,
    * under allowPrecisionLoss, rounds the result to scale 7, which erases the step (1.0 + 1e-8 gives 1.0000000).
    * Narrowing both operands to DECIMAL(28,8) keeps the sum at (29,8), so the 8th digit survives. */
  private[cql] def decimalStep(minus: Boolean): SqlExpr =
    decimal(BigDecimal("0.00000001") * (if (minus) -1 else 1)).cast("decimal(28,8)")
  private[cql] def integerStep(a: SqlExpr, minus: Boolean): SqlExpr = a + int(if (minus) -1 else 1)
  private[cql] def decimalStepped(a: SqlExpr, minus: Boolean): SqlExpr = a.cast("decimal(28,8)") + decimalStep(minus)

  /** CQL `MinValue` and `MaxValue` of a number (Reference, Arithmetic Operators), `None` for another type. */
  private[cql] def numberBound(valueType: String, min: Boolean): Option[SqlExpr] =
    valueType.substring(valueType.lastIndexOf('}') + 1) match {
      case "Integer" => Some(int(if (min) Int.MinValue else Int.MaxValue))
      case "Decimal" =>
        val mag = BigDecimal("99999999999999999999.99999999")
        Some(Cast(decimal(if (min) -mag else mag), "DECIMAL(28,8)"))
      case _ => None
    }

  /** CQL `xor` (Reference, Logical Operators, Xor): null when either operand is null (LANG-3VL). */
  private[cql] def xor(a: SqlExpr, b: SqlExpr): SqlExpr =
    SqlExpr.Case(Seq((a.isNull || b.isNull) -> Null), Some(a =!= b))

  /** LANG-STRING: the big-endian UTF-16 bytes of the string `s`. The CQF reference counts and indexes strings by UTF-16
    * code units and Spark by code points, so the string operators that count or index work on these bytes. */
  private def utf16(s: SqlExpr): SqlExpr = Call("encode", Seq(s, str("UTF-16BE")))

  /** LANG-STRING: the number of code units in the UTF-16 bytes `bytes`, as a 32-bit Integer. */
  private def unitCount(bytes: SqlExpr): SqlExpr = Cast(Infix("div", Call("octet_length", Seq(bytes)), int(2)), "INT")

  /** CQL `Upper` (Reference, String Operators, Upper). */
  private[cql] def upper(s: SqlExpr): SqlExpr = Call("upper", Seq(s))

  /** CQL `Lower` (Reference, String Operators, Lower). */
  private[cql] def lower(s: SqlExpr): SqlExpr = Call("lower", Seq(s))

  /** CQL `StartsWith` (Reference, String Operators, StartsWith). */
  private[cql] def startsWith(s: SqlExpr, prefix: SqlExpr): SqlExpr = Call("startswith", Seq(s, prefix))

  /** CQL `EndsWith` (Reference, String Operators, EndsWith). */
  private[cql] def endsWith(s: SqlExpr, suffix: SqlExpr): SqlExpr = Call("endswith", Seq(s, suffix))

  /** CQL `Concatenate` (Reference, String Operators, Concatenate): null if any operand is null, as Spark `concat` is. */
  private[cql] def concatenate(parts: Seq[SqlExpr]): SqlExpr = Call("concat", parts)

  /** CQL `Length` of a String (Reference, String Operators, Length). The Java CQF reference counts UTF-16 code units,
    * so a character outside the Basic Multilingual Plane counts 2. */
  private[cql] def length(s: SqlExpr): SqlExpr = unitCount(utf16(s))

  /** CQL `Substring` (Reference, String Operators, Substring): null when the string or the start is null, or the start
    * is outside the string. The CQF reference indexes UTF-16 code units, as Length counts them, so the slice is cut
    * from the string's UTF-16 bytes. A null length reads to the end, as in the reference, and a negative one gives ''.
    * The length is clamped to the string before it is doubled, so a large one cannot overflow. A non-empty slice that
    * starts or ends between the two code units of a character outside the Basic Multilingual Plane is null, since a
    * Spark string cannot hold half of one (LANG-RUNTIME-COND).
    *
    * `go` lowers an operand. `bind` makes a value read several times one value: the caller's binding, or the identity.
    * Each bound value is safe to compute on every row. The arithmetic on the start runs only once the start is inside
    * the string. */
  private[cql] def substring[A](s: A, start: A, length: Option[A], go: A => SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    val bytes = bind(utf16(go(s)))
    val units = bind(unitCount(bytes))
    val i     = bind(go(start))
    val take  = length.map(n =>
      bind(Call("least", Seq(Call("greatest", Seq(Call("coalesce", Seq(go(n), units)), int(0))), units))))
    // True when the code unit at index `at` has a high byte from `lo` to `hi`. DC to DF marks the second unit of a
    // pair, and D8 to DB the first.
    def unitIn(at: SqlExpr, lo: String, hi: String): SqlExpr = {
      val high = Call("substring", Seq(bytes, at * int(2) + int(1), int(1)))
      (high >= Lit(s"X'$lo'")) && (high <= Lit(s"X'$hi'"))
    }
    val splits = take match {
      case None    => unitIn(i, "DC", "DF")
      case Some(t) =>
        (t > int(0)) && (unitIn(i, "DC", "DF") || unitIn(Call("least", Seq(i + t, units)) - int(1), "D8", "DB"))
    }
    SqlExpr.Case(Seq(
      (i.isNull || units.isNull || (i < int(0)) || (i >= units)) -> Null,
      splits -> Null),
      Some(Call("decode", Seq(Call("substring", Seq(bytes, i * int(2) + int(1)) ++ take.map(_ * int(2))), str("UTF-16BE")))))
  }

  /** CQL `PositionOf` (Reference, String Operators, PositionOf): the zero-based index of the first `pattern`, -1 when
    * there is none. Spark `instr` gives the one-based code-point position, 0 when there is none. The index counts the
    * UTF-16 code units before it, as the CQF reference does. `go` and `bind` are as for [[substring]]. */
  private[cql] def positionOf[A](pattern: A, s: A, go: A => SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    val text = bind(go(s))
    val at   = bind(Call("instr", Seq(text, go(pattern))))
    SqlExpr.Case(Seq((at === int(0)) -> int(-1)),
      Some(unitCount(utf16(Call("substring", Seq(text, int(1), at - int(1)))))))
  }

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
    Call("translate", Seq(Call("lower", Seq(e)), escapedText("\t\r\n"), str("   ")))

  /** A SQL literal of `s` that writes each character as a `\uXXXX` escape, which Spark reads back as the character. A
    * line terminator written as itself may not reach Spark as itself: a warehouse reads a `\r` or a `\r\n` in SQL
    * text as a `\n`. */
  private def escapedText(s: String): SqlExpr = Lit(s.map(c => f"\\u${c.toInt}%04x").mkString("'", "", "'"))

  /** Whether `t` ends with `+hh:mm` or `-hh:mm`, `hh` and `mm` ASCII digits. `-` reads as `+` and each digit as `9`, so
    * one comparison checks the sign and the digits. */
  private def endsWithOffset(t: SqlExpr): SqlExpr =
    Call("translate", Seq(Call("right", Seq(t, int(6))), str("-0123456789"), str("+9999999999"))) === str("+99:99")

  /** EMIT-SQL-NO-REGEX: what `offset` makes of date-time text `s` and the length of the offset that ends it, 1 for `Z`
    * and 6 for `+hh:mm` or `-hh:mm`, or `noOffset` of `s` when none does. The offset is the last characters of the text,
    * so text with anything after it, a line terminator included, has none. */
  private def byOffset(s: SqlExpr, offset: Int => SqlExpr, noOffset: SqlExpr): SqlExpr =
    SqlExpr.Case(Seq(endsWith(s, str("Z")) -> offset(1), endsWithOffset(s) -> offset(6)), Some(noOffset))

  /** EMIT-SQL-NO-REGEX: the offset that ends date-time text `s` ([[byOffset]]), `Z`, `+hh:mm` or `-hh:mm`, and the empty
    * string when none does. */
  private[cql] def offsetSuffix(s: SqlExpr): SqlExpr =
    byOffset(s, n => if (n == 1) str("Z") else Call("right", Seq(s, int(n))), str(""))

  /** EMIT-SQL-NO-REGEX: date-time text `s` without the offset that ends it ([[byOffset]]). */
  private[cql] def withoutOffset(s: SqlExpr): SqlExpr =
    byOffset(s, n => Call("left", Seq(s, Call("length", Seq(s)) - int(n))), s)

  /** HL7 CQL 1.5.3 Reference, String Operators, Split, and List Operators, Last: whether `Last(Split(s, separator))` is
    * the text after the last `separator`, Spark `substring_index` at count -1. It is when no two occurrences of the
    * separator can overlap. Split cuts the string at each occurrence from the left and `substring_index` finds the last
    * one from the right, and then those are the same occurrence. At `::`, which overlaps itself, `a:::b` is `:b` by
    * Split and `b` by `substring_index`. Every single character qualifies, and the empty separator does not. */
  private[cql] def lastPartIsSubstringIndex(separator: String): Boolean =
    separator.nonEmpty && (1 until separator.length).forall(k => !separator.startsWith(separator.takeRight(k)))

  /** EMIT-SQL-NO-REGEX: `Last(Split(s, separator))` for a separator [[lastPartIsSubstringIndex]] accepts: the text
    * after the last separator. It is null for a null `s`, and `s` when the separator is not in it, as Split then gives
    * a list of `s` alone. */
  private[cql] def lastPart(s: SqlExpr, separator: String): SqlExpr =
    Call("substring_index", Seq(s, str(separator), int(-1)))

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
