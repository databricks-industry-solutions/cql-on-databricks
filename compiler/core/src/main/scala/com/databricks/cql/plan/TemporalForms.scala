package com.databricks.cql.plan

import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.lower.SqlScalarForms._

/** EXEC-CANON-TYPE: the relational lowering's SQL forms over a Date or DateTime value. A value is
  * `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>`:
  *
  *  - `ts` is the value's own wall-clock time, truncated to its precision. Missing components take their first value.
  *  - `p` is its precision, 0 for year to 6 for millisecond (`CqlType.DateTimePrecision.rank`).
  *  - `off` is its offset in minutes. Null means the evaluation request's offset: a Date, a literal with no offset,
  *    or a value read from a define's result, which holds no offset.
  *
  * A null value is a null struct, never a struct with a null `ts`. Every form reads only `TIMESTAMP_NTZ` functions
  * that do not read the session time zone, as measured on Spark: casts to and from text and dates, the component
  * functions, `timestampadd`. The evaluation offset is the run's (`evaluation.offset`, LANG-EVALUATION-OFFSET), a
  * literal in minutes, so no form reads the session time zone or the clock.
  *
  * HL7 CQL 1.5.3 Reference, Types, DateTime, and Date and Time Operators, as checked against the CQF reference by the
  * fixture `DateTimeOffsetPrecision`: a named precision below hour compares each value in its own offset, and any
  * other comparison moves a value of hour precision or finer to the evaluation offset first. */
object TemporalForms {

  val SqlType = "STRUCT<ts: TIMESTAMP_NTZ, p: INT, off: INT>"

  /** The text width of each precision in the result encoding, `yyyy-MM-ddTHH:mm:ss.SSS`. */
  private val Widths = Seq(4, 7, 10, 13, 16, 19, 23)
  private val Hour = 3
  private val Second = 5

  /** The first instant, whose suffix completes a partial value's text. */
  private val Template = "0001-01-01T00:00:00.000"

  /** A value of `ts`, `p` and `off`. */
  def value(ts: SqlExpr, p: SqlExpr, off: SqlExpr): SqlExpr = Struct(Seq("ts" -> ts, "p" -> p, "off" -> off))

  /** A literal: `parts` year first, `offsetMinutes` when the literal gives one. A Date takes no offset. */
  def literal(parts: Seq[Int], offsetMinutes: Option[Int]): SqlExpr = {
    def at(i: Int, d: Int) = parts.lift(i).getOrElse(d)
    val text = f"${parts.head}%04d-${at(1, 1)}%02d-${at(2, 1)}%02dT${at(3, 0)}%02d:${at(4, 0)}%02d:${at(5, 0)}%02d.${at(6, 0)}%03d"
    value(Cast(str(text), "TIMESTAMP_NTZ"), int(math.min(parts.size, Widths.size) - 1),
      offsetMinutes.fold[SqlExpr](Cast(Null, "INT"))(m => int(m)))
  }

  /** HL7 CQL 1.5.3 Reference, Date and Time Operators, Date and DateTime: a value built from Integer components `cs`, year
    * first, some computed per row. Its precision is the run of components that are not null, a null year makes it null,
    * and so does a component given after a null one or a date that does not exist (LANG-RUNTIME-COND: a per-row null,
    * not a failure). `offsetMinutes` is the offset it gives, if any. `bind` is as for [[fromStored]]. */
  def fromComponents(cs0: Seq[SqlExpr], offsetMinutes: Option[Int], bind: SqlExpr => SqlExpr): SqlExpr = {
    val cs = cs0.map(c => if (cheap(c)) c else bind(c))
    def known(c: SqlExpr): Option[Int] = c match { case Lit(t) => t.toIntOption; case _ => None }
    def mayBeNull(c: SqlExpr): Boolean = known(c).isEmpty
    val pads = Seq(4, 2, 2, 2, 2, 2, 3)
    val defaults = Seq(1, 1, 1, 0, 0, 0, 0)
    // Each component as its text, a missing one the first instant's: `2026`, `-01`, `-01`, `T00`, `:00`, `:00`, `.000`.
    val seps = Seq("", "-", "-", "T", ":", ":", ".")
    val pieces: Seq[Either[String, SqlExpr]] = cs.indices.flatMap { i =>
      known(cs(i)) match {
        case Some(n) => Seq(Left(seps(i) + s"%0${pads(i)}d".format(n)))
        case None    => Seq(Left(seps(i)), Right(Call("lpad", Seq(
          Cast(Call("coalesce", Seq(cs(i), int(defaults(i)))), "STRING"), int(pads(i)), str("0")))))
      }
    } :+ Left(Template.drop(Widths(cs.size - 1)))
    // Adjacent text is one literal, and empty text none.
    val merged = pieces.foldLeft(Vector.empty[Either[String, SqlExpr]]) {
      case (acc :+ Left(a), Left(b)) => acc :+ Left(a + b)
      case (acc, x)                  => acc :+ x
    }.collect { case Left(t) if t.nonEmpty => str(t); case Right(x) => x }
    val text = if (merged.size == 1) merged.head else Call("concat", merged)
    val ts = bind(TryCast(text, "TIMESTAMP_NTZ"))
    // The precision: the last component before the first null.
    val p = SqlExpr.Case((1 until cs.size).filter(i => mayBeNull(cs(i))).map(i => cs(i).isNull -> int(i - 1)),
      Some(int(cs.size - 1)))
    val p1 = if (p.whens.isEmpty) int(cs.size - 1) else p
    // A component given after a null one.
    val gap = (1 until cs.size - 1).filter(i => mayBeNull(cs(i))).flatMap { i =>
      val later = cs.drop(i + 1).filterNot(_ == Null)
      if (later.isEmpty) None
      else if (later.exists(c => known(c).isDefined)) Some(cs(i).isNull)
      else Some(cs(i).isNull && Call("coalesce", later).isNotNull)
    }.reduceOption(_ || _)
    val off = offsetMinutes.fold[SqlExpr](Cast(Null, "INT"))(m => int(m))
    SqlExpr.Case(Seq(cs.head).filter(mayBeNull).map(_.isNull -> Cast(Null, SqlType)) ++ gap.map(_ -> Cast(Null, SqlType)).toSeq ++
      Seq(ts.isNull -> Cast(Null, SqlType)), Some(value(ts, p1, off)))
  }

  /** A Time literal, `parts` hour first: a time of day on 1970-01-01, as the result encoding holds it, with no
    * offset. */
  def timeLiteral(parts: Seq[Int]): SqlExpr = {
    val c = parts.take(4)
    def at(i: Int) = c.lift(i).getOrElse(0)
    val text = f"1970-01-01T${at(0)}%02d:${at(1)}%02d:${at(2)}%02d.${at(3)}%03d"
    value(Cast(str(text), "TIMESTAMP_NTZ"), int(math.min(c.size + 2, 6)), Cast(Null, "INT"))
  }

  /** `+hh:mm` or `-hh:mm` text as minutes. */
  private def offsetMinutes(x: SqlExpr): SqlExpr =
    SqlExpr.Case(Seq((Call("substr", Seq(x, int(1), int(1))) === str("-")) -> int(-1)), Some(int(1))) *
      (Cast(Call("substr", Seq(x, int(2), int(2))), "INT") * int(60) + Cast(Call("substr", Seq(x, int(5), int(2))), "INT"))

  /** The `TIMESTAMP_NTZ` of `text`, a prefix of `yyyy-MM-ddTHH:mm:ss.SSS`: its missing suffix is the first instant's.
    * Null when it is no such prefix. */
  private def timestampOf(text: SqlExpr): SqlExpr =
    TryCast(Call("concat", Seq(text, Call("substr", Seq(str(Template), Call("length", Seq(text)) + int(1))))), "TIMESTAMP_NTZ")

  /** `ts` as a value, null when `ts` is null. */
  private def nullable(ts: SqlExpr, p: SqlExpr, off: SqlExpr): SqlExpr =
    SqlExpr.Case(Seq(ts.isNull -> Cast(Null, SqlType)), Some(value(ts, p, off)))

  /** A value read from a define's result: the result encoding's text, whose width is its precision, with no offset.
    * `bind` makes an expression read several times one column. */
  def fromStored(text: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    val s = bind(text)
    val ts = bind(timestampOf(s))
    nullable(ts, Infix("div", Call("length", Seq(s)) - int(4), int(3)), Cast(Null, "INT"))
  }

  /** A FHIR `date`, `dateTime` or `instant`, or CQL date-time text (`ToDateTime`): `yyyy`, `yyyy-MM`, `yyyy-MM-dd`,
    * or a date and a time with an optional fraction and an optional offset (`Z` or `+hh:mm`). The fraction is cut to
    * milliseconds. Null when the text is none of these. `bind` is as for [[fromStored]].
    *
    * EMIT-SQL-NO-REGEX: the offset and the local part are read with fixed-position string functions
    * ([[offsetSuffix]], [[withoutOffset]]). The offset is the last characters of the text, so text with a line
    * terminator after its offset has none, and is null unless its first 23 characters are a date-time. */
  def fromText(text: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    // A path or a column is read in place, and the offset and the local part are each read from the text alone, so the
    // parse is two levels (both parts, then the instant), not four (ARCH-PLAN-DAG).
    val s = if (cheap(text)) text else bind(text)
    val zone = bind(offsetSuffix(s))
    // The text without its offset, its fraction cut to milliseconds.
    val local = bind(Call("substr", Seq(withoutOffset(s), int(1), int(23))))
    val ts = bind(timestampOf(local))
    val width = Call("length", Seq(local))
    val p = SqlExpr.Case(Seq((width > int(19)) -> int(6)), Some(Infix("div", width - int(4), int(3))))
    val off = SqlExpr.Case(Seq((zone === str("")) -> Cast(Null, "INT"), (zone === str("Z")) -> int(0)),
      Some(offsetMinutes(zone)))
    nullable(ts, p, off)
  }

  /** What the compiler knows of a value before it runs: its precision when fixed, and whether it has no offset. */
  final case class Known(precision: Option[Int], noOffset: Boolean)
  val Unknown = Known(None, noOffset = false)

  /** The `ts` of `v`, moved to the evaluation offset (`offset` minutes) when `v` is of hour precision or finer and has
    * an offset. */
  private def normalized(v: SqlExpr, k: Known, offset: Int): SqlExpr =
    if (k.noOffset || k.precision.exists(_ < Hour)) Field(v, "ts")
    else SqlExpr.Case(Seq(((Field(v, "p") >= int(Hour)) && Field(v, "off").isNotNull) ->
      Call("timestampadd", Seq(Lit("MINUTE"), int(offset) - Field(v, "off"), Field(v, "ts")))),
      Some(Field(v, "ts")))

  /** The order of temporal values: their instants, a value with no time at its first instant (Reference, Comparison
    * Operators), `offset` the evaluation offset in minutes. */
  def orderKey(v: SqlExpr, k: Known, offset: Int): SqlExpr = normalized(v, k, offset)

  /** `v` in the result encoding: its text at its precision, in the evaluation offset (`offset` minutes) when it is of
    * hour precision or finer. The fraction always has three digits: a microsecond added before the cast keeps the cast from dropping
    * zeros, and `ts` holds no microseconds. `bind` is as for [[fromStored]]. */
  def toStored(v0: SqlExpr, k: Known, offset: Int, bind: SqlExpr => SqlExpr): SqlExpr = {
    val v = bind(v0)
    val text = Call("replace", Seq(Cast(Call("timestampadd", Seq(Lit("MICROSECOND"), int(1), normalized(v, k, offset))), "STRING"),
      str(" "), str("T")))
    val width = k.precision match {
      case Some(p) => int(Widths(p))
      case None    => SqlExpr.Case(Seq((Field(v, "p") === int(6)) -> int(23)), Some(int(4) + int(3) * Field(v, "p")))
    }
    Call("substr", Seq(text, int(1), width))
  }

  /** The comparison key of `ts` at precision `q`: its text cut to `q`. Seconds and milliseconds are one precision
    * (Reference, Comparison Operators), so at either the key is `ts` itself. */
  private def keyAt(ts: SqlExpr, q: Either[Int, SqlExpr]): SqlExpr = q match {
    case Left(n) if n >= Second => ts
    case Left(n)                => Call("substr", Seq(Cast(ts, "STRING"), int(1), int(Widths(n))))
    case Right(e)               =>
      Call("substr", Seq(Cast(ts, "STRING"), int(1), SqlExpr.Case(Seq((e >= int(Second)) -> int(26)), Some(int(4) + int(3) * e))))
  }

  /** The outcome of a comparison when the first value is less, greater or equal. */
  final case class Outcome(less: Boolean, greater: Boolean, equal: Boolean)
  val Less           = Outcome(less = true, greater = false, equal = false)
  val LessOrEqual    = Outcome(less = true, greater = false, equal = true)
  val Greater        = Outcome(less = false, greater = true, equal = false)
  val GreaterOrEqual = Outcome(less = false, greater = true, equal = true)
  val Equal          = Outcome(less = false, greater = false, equal = true)
  val NotEqual       = Outcome(less = true, greater = true, equal = false)

  /** Comparison Operators, and Date and Time Operators (`same as`, `before`, `after`, `same or before`, `same or
    * after`) at `precision` when one is named (LANG-INTERVAL-PRECISION). The values compare component by component to
    * the coarser of the named precision and both values' precisions. Equal there is uncertain, so null, when that is
    * coarser than the named precision, or than the finer value's when none is named. `offset` is the evaluation offset
    * in minutes, and `bind` is as for [[fromStored]]. */
  def compare(o: Outcome, a0: SqlExpr, ka: Known, b0: SqlExpr, kb: Known, precision: Option[Int], offset: Int,
              bind: SqlExpr => SqlExpr): SqlExpr = {
    val (a, b) = (bind(a0), bind(b0))
    val local = precision.exists(_ < Hour)
    def ts(v: SqlExpr, k: Known) = bind(if (local) Field(v, "ts") else normalized(v, k, offset))
    // Each value's precision, with seconds and milliseconds one.
    def prec(v: SqlExpr, k: Known): Either[Int, SqlExpr] =
      k.precision.map(p => Left(math.min(p, Second))).getOrElse(Right(Call("least", Seq(Field(v, "p"), int(Second)))))
    val named = precision.map(p => Left(math.min(p, Second)): Either[Int, SqlExpr])
    val ps = named.toSeq ++ Seq(prec(a, ka), prec(b, kb))
    def fold(f: Seq[Int] => Int, g: String): Either[Int, SqlExpr] =
      if (ps.forall(_.isLeft)) Left(f(ps.map(_.left.toOption.get)))
      else Right(Call(g, ps.map(_.fold(int(_), identity))))
    val q = fold(_.min, "least")
    // The precision equality is certain at: the named one, else the finer value's.
    val target = named.getOrElse(if (ps.forall(_.isLeft)) Left(ps.map(_.left.toOption.get).max)
      else Right(Call("greatest", ps.map(_.fold(int(_), identity)))))
    val qs = q match { case Left(n) => Left(n); case Right(e) => Right(bind(e)) }
    val (x, y) = (keyAt(ts(a, ka), qs), keyAt(ts(b, kb), qs))
    val uncertain: Option[SqlExpr] = (qs, target) match {
      case (Left(n), Left(t)) => if (n < t) Some(bool(true)) else None
      case _                  => Some(qs.fold(int(_), identity) < target.fold(int(_), identity))
    }
    SqlExpr.Case(Seq(
      (a.isNull || b.isNull) -> Null,
      (x < y) -> bool(o.less),
      (x > y) -> bool(o.greater)) ++ uncertain.map(_ -> Null).toSeq,
      Some(bool(o.equal)))
  }

  /** Comparison Operators, Equivalent: true when both are null, false when one is, and else true only when both have
    * one precision (seconds and milliseconds one) and are equal at it. Never null. `offset` is as for [[compare]]. */
  def equivalent(a0: SqlExpr, ka: Known, b0: SqlExpr, kb: Known, offset: Int, bind: SqlExpr => SqlExpr): SqlExpr = {
    val (a, b) = (bind(a0), bind(b0))
    def prec(v: SqlExpr, k: Known): SqlExpr =
      k.precision.map(p => int(math.min(p, Second))).getOrElse(Call("least", Seq(Field(v, "p"), int(Second))))
    SqlExpr.Case(Seq(
      (a.isNull && b.isNull) -> bool(true),
      (a.isNull || b.isNull) -> bool(false)),
      Some((prec(a, ka) === prec(b, kb)) <=> bool(true) && (normalized(a, ka, offset) === normalized(b, kb, offset))))
  }

  /** `ts` cut to precision `p`: the first instant of its span there. */
  private def truncated(ts: SqlExpr, p: Either[Int, SqlExpr]): SqlExpr = p match {
    case Left(n) if n >= 6 => ts
    case _ =>
      val width = p.fold(n => int(Widths(n)), e => SqlExpr.Case(Seq((e === int(6)) -> int(23)), Some(int(4) + int(3) * e)))
      timestampOf(Call("substr", Seq(Call("replace", Seq(Cast(ts, "STRING"), str(" "), str("T"))), int(1), width)))
  }

  /** The calendar units of a CQL quantity, as `make_interval` slots in order (years, months, weeks, days, hours,
    * minutes, seconds), each with its CQL names and UCUM code (FHIRHelpers 4.0.1, ToCalendarUnit). */
  private val UnitSlots: Seq[Seq[String]] = Seq(
    Seq("year", "years", "a"), Seq("month", "months", "mo"), Seq("week", "weeks", "wk"), Seq("day", "days", "d"),
    Seq("hour", "hours", "h"), Seq("minute", "minutes", "min"), Seq("second", "seconds", "s"))
  private val Milliseconds = Seq("millisecond", "milliseconds", "ms")

  /** Whether `unit` is a calendar unit [[add]] steps by. */
  def isCalendarUnit(unit: String): Boolean = UnitSlots.exists(_.contains(unit)) || Milliseconds.contains(unit)

  /** Date and Time Operators, Add and Subtract: `v` moved by `n` (an Integer) of calendar unit `unit`. A month or year
    * step clamps to the target month's last day. The result keeps the value's precision and offset: a unit finer than
    * it moves the value's first instant, and the result is cut back to the precision (`@2024 + 400 days` is `@2025`).
    * `bind` is as for [[fromStored]]. */
  def add(v0: SqlExpr, n: SqlExpr, unit: String, bind: SqlExpr => SqlExpr): SqlExpr = {
    val slot = UnitSlots.indexWhere(_.contains(unit))
    val zero = int(0)
    val interval =
      if (slot >= 0) Call("make_interval", UnitSlots.indices.map(i => if (i == slot) n else zero))
      else Call("make_interval", Seq.fill(6)(zero) :+ (Cast(n, "DECIMAL(28,3)") * decimal(BigDecimal("0.001"))))
    moved(if (cheap(v0)) v0 else bind(v0), interval, bind)
  }

  /** Whether `e` is cheap to read more than once: a column or a literal, a field of one, or a coalesce of those, whose
    * last value may be a constant. Such a value is read in place, as ARCH-PLAN-DAG reads a column or a field of one, so
    * a chain of moves binds one column a step. A bound as it counts is a coalesce with the point type's minimum or
    * maximum, a constant. A constant alone is one column, so a literal date is written once. */
  private def cheap(e: SqlExpr): Boolean = e match {
    case _: Col | _: Lit | Null => true
    case Field(base, _)         => cheap(base)
    case Call("coalesce", args) => args.init.forall(cheap) && (cheap(args.last) || constant(args.last))
    case _                      => false
  }

  /** Whether `e` is a constant: a literal or a null, a cast of one, or a struct of them. */
  private def constant(e: SqlExpr): Boolean = e match {
    case _: Lit | Null => true
    case Cast(x, _)    => constant(x)
    case Struct(fs)    => fs.forall { case (_, v) => constant(v) }
    case _             => false
  }

  /** `v` moved by `interval`, cut back to its precision, its offset kept. */
  private def moved(v: SqlExpr, interval: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    // The null test is on the value, not on the moved instant, so the instant is written once. It is null exactly when `v`
    // is: a non-null value moves to a valid instant.
    val ts = truncated(Cast(Field(v, "ts") + interval, "TIMESTAMP_NTZ"), Right(Field(v, "p")))
    SqlExpr.Case(Seq(v.isNull -> Cast(Null, SqlType)), Some(value(ts, Field(v, "p"), Field(v, "off"))))
  }

  /** EVAL-COLLAPSE-ISLANDS, Interval Operators, Collapse with `per 1 <unit>`: whether `start` is on or before `end` plus
    * one unit, both first cut to that unit (`unit` a calendar unit of [[add]], year to second). The points compare as
    * instants in the evaluation offset (`offset` minutes). A second cut drops the milliseconds, unlike a comparison at
    * second precision. `bind` is as for [[fromStored]]. */
  def withinOneUnit(start0: SqlExpr, end0: SqlExpr, unit: String, offset: Int, bind: SqlExpr => SqlExpr): SqlExpr = {
    val slot = UnitSlots.indexWhere(_.contains(unit))
    require(slot >= 0 && slot != 2, s"$unit is no unit collapse steps by")
    val rank = Seq(0, 1, -1, 2, 3, 4, 5)(slot)
    def cut(v0: SqlExpr): SqlExpr = { val v = bind(v0); bind(truncated(normalized(v, Unknown, offset), Left(rank))) }
    val step = Call("make_interval", UnitSlots.indices.map(i => if (i == slot) int(1) else int(0)))
    cut(start0) <= Cast(cut(end0) + step, "TIMESTAMP_NTZ")
  }

  /** Date and Time Operators, Add and Subtract, with a quantity whose unit is known only per row (a FHIR `Age`): as
    * [[add]], the count the quantity's value cut to an Integer, back when `minus`. A unit that is not a calendar unit
    * gives null. `bind` is as for [[fromStored]]. */
  def addQuantity(v0: SqlExpr, q0: SqlExpr, minus: Boolean, bind: SqlExpr => SqlExpr): SqlExpr = {
    val (v, q) = (bind(v0), bind(q0))
    val unit = Field(q, "unit")
    val count = bind(Cast(Field(q, "value"), "INT"))
    val n = if (minus) Prefix("-", count) else count
    def in(names: Seq[String]): SqlExpr = Call("array_contains", Seq(Call("array", names.map(str)), unit))
    val slots = UnitSlots.map(names => SqlExpr.Case(Seq(in(names) -> n), Some(int(0))))
    val seconds = SqlExpr.Case(Seq(in(UnitSlots.last) -> n,
      in(Milliseconds) -> (Cast(n, "DECIMAL(28,3)") * decimal(BigDecimal("0.001")))), Some(int(0)))
    val calendar = in(UnitSlots.flatten ++ Milliseconds)
    SqlExpr.Case(Seq((q.isNull || !calendar) -> Cast(Null, SqlType)),
      Some(moved(v, Call("make_interval", slots.init :+ seconds), bind)))
  }

  /** The `timestampdiff` unit and the precision rank of a duration unit (`Week` counts days' precision). */
  def countUnit(name: String): Option[(String, Int)] = name match {
    case "Week" => Some("WEEK" -> 2)
    case other  => Seq("Year", "Month", "Day", "Hour", "Minute", "Second", "Millisecond").indexOf(other) match {
      case -1 => None
      case r  => Some(other.toUpperCase -> r)
    }
  }

  /** LANG-INTERVAL-UNCERTAINTY, Date and Time Operators, Duration and Difference: the whole periods of `unit` from `a`
    * to `b` (`difference` false), or the unit boundaries crossed (`difference` true, the whole periods between the two
    * cut to the unit), each value at its instant. With both values at least as precise as the unit (`rank`) it is the
    * one value, a missing component read as its first. Otherwise `high` picks an end of the uncertainty interval: each
    * value is taken at the unit's precision, a coarser one at its first or last instant there, and the low end is at
    * (last of `a`, first of `b`), the high end at (first of `a`, last of `b`). `high` `None` is the one value, null
    * when there is more than one. A count in years is always the one value. `offset` is as for [[compare]], and `bind`
    * as for [[fromStored]]. */
  def between(difference: Boolean, unit: String, rank: Int, high: Option[Boolean], a0: SqlExpr, ka: Known,
              b0: SqlExpr, kb: Known, offset: Int, bind: SqlExpr => SqlExpr): SqlExpr = {
    val (a, b) = (bind(a0), bind(b0))
    val (ta, tb) = (bind(normalized(a, ka, offset)), bind(normalized(b, kb, offset)))
    def count(x: SqlExpr, y: SqlExpr): SqlExpr = {
      val (cx, cy) = if (difference) (truncated(x, Left(rank)), truncated(y, Left(rank))) else (x, y)
      // A count beyond the Integer range is null, as CQL's 32-bit overflow gives (Ir: Floor, Ceiling, Truncate).
      toInt32OrNull(Call("timestampdiff", Seq(Lit(unit), cx, cy)))
    }
    // A value at the unit's precision: a finer one cut to it, a coarser one its first or last instant there.
    def atUnit(v: SqlExpr, t: SqlExpr, last: Boolean): SqlExpr =
      if (!last) truncated(t, Left(rank))
      else SqlExpr.Case(Seq((Field(v, "p") >= int(rank)) -> truncated(t, Left(rank))), Some(lastAt(v, t, rank)))
    val precise = Call("least", Seq(Field(a, "p"), Field(b, "p"))) >= int(rank)
    high match {
      case _ if rank == 0 => count(ta, tb)
      case None           => SqlExpr.Case(Seq(precise -> count(ta, tb)), Some(Cast(Null, "INT")))
      case Some(last)     =>
        val ends = if (last) count(atUnit(a, ta, last = false), atUnit(b, tb, last = true))
          else count(atUnit(a, ta, last = true), atUnit(b, tb, last = false))
        SqlExpr.Case(Seq(precise -> count(ta, tb)), Some(ends))
    }
  }

  /** `t` moved one step of `v`'s precision: back when `minus`. A millisecond step is in the seconds slot. */
  private def stepped(v: SqlExpr, t: SqlExpr, minus: Boolean): SqlExpr = {
    val p = Field(v, "p")
    val one = int(if (minus) -1 else 1)
    def slot(r: Int): SqlExpr = SqlExpr.Case(Seq((p === int(r)) -> one), Some(int(0)))
    val seconds = SqlExpr.Case(Seq((p === int(5)) -> one, (p === int(6)) -> decimal(BigDecimal(if (minus) "-0.001" else "0.001"))),
      Some(int(0)))
    Cast(t + Call("make_interval", Seq(slot(0), slot(1), int(0), slot(2), slot(3), slot(4), seconds)), "TIMESTAMP_NTZ")
  }

  /** The last instant at precision `rank` of the span `t` stands for, `v`'s precision: one step of `v`'s precision on,
    * one step of `rank` back. */
  private def lastAt(v: SqlExpr, t: SqlExpr, rank: Int): SqlExpr = {
    val back = Seq("YEAR", "MONTH", "DAY", "HOUR", "MINUTE", "SECOND", "MILLISECOND")(rank)
    Call("timestampadd", Seq(Lit(back), int(-1), stepped(v, t, minus = false)))
  }

  /** Arithmetic Operators, Predecessor and Successor: `v` one step of its own precision back (`minus`) or on. An open
    * interval bound is closed with it (LANG-INTERVAL), and a collapse steps past the previous end. `bind` is as for
    * [[fromStored]]. */
  def step(v0: SqlExpr, minus: Boolean, bind: SqlExpr => SqlExpr): SqlExpr = {
    val v = bind(v0)
    nullable(bind(stepped(v, Field(v, "ts"), minus)), Field(v, "p"), Field(v, "off"))
  }

  /** The first and last instants of the range of a Date or DateTime, or of a Time on 1970-01-01 (HL7 CQL 1.5.3 Reference,
    * Types, Date and DateTime and Time). */
  private def range(time: Boolean): (SqlExpr, SqlExpr) = {
    def instant(text: String) = Cast(str(text), "TIMESTAMP_NTZ")
    if (time) (instant("1970-01-01T00:00:00.000"), instant("1970-01-01T23:59:59.999"))
    else (instant("0001-01-01T00:00:00.000"), instant("9999-12-31T23:59:59.999"))
  }

  /** HL7 CQL 1.5.3 Reference, Arithmetic Operators, Predecessor and Successor: [[step]] of a value of a point type, which
    * is an error when the result is past the type's range, as the reference reports it. `time` is for a Time. `bind`
    * is as for [[fromStored]]. */
  def checkedStep(v0: SqlExpr, minus: Boolean, time: Boolean, bind: SqlExpr => SqlExpr): SqlExpr = {
    val v = bind(v0)
    val ts = bind(stepped(v, Field(v, "ts"), minus))
    val (lo, hi) = range(time)
    val (outside, message) =
      if (minus) (ts < lo, "The result of the predecessor operation precedes the minimum value allowed for the type")
      else (ts > hi, "The result of the successor operation exceeds the maximum value allowed for the type")
    val checked = SqlExpr.Case(Seq(outside -> Call("raise_error", Seq(str(message)))), Some(ts))
    nullable(bind(checked), Field(v, "p"), Field(v, "off"))
  }

  /** Date and Time Operators, LowBoundary and HighBoundary (HL7 CQL 1.5.3 Reference): the first (`high` false) or the
    * last instant of `v`'s span at precision `rank`. A value finer than `rank` is cut to it, and a
    * coarser one takes its first or last instant there, as [[between]] does. A null value is null. The offset is the
    * value's own. `bind` is as for [[fromStored]]. */
  def boundary(v0: SqlExpr, high: Boolean, rank: Int, bind: SqlExpr => SqlExpr): SqlExpr = {
    val v = bind(v0)
    val ts = Field(v, "ts")
    val at = if (!high) truncated(ts, Left(rank))
      else SqlExpr.Case(Seq((Field(v, "p") >= int(rank)) -> truncated(ts, Left(rank))), Some(lastAt(v, ts, rank)))
    nullable(bind(at), int(rank), Field(v, "off"))
  }

  /** The precision rank of a boundary's digit count: a Date or DateTime's count is 4 for year to 17 for millisecond, a
    * Time's is 2 for hour to 9 (Reference, Date and Time Operators). `None` for another count. */
  def rankOfCount(count: Int, time: Boolean): Option[Int] =
    if (time) Map(2 -> 3, 4 -> 4, 6 -> 5, 9 -> 6).get(count)
    else Map(4 -> 0, 6 -> 1, 8 -> 2, 10 -> 3, 12 -> 4, 14 -> 5, 17 -> 6).get(count)

  /** Precision Operators, Precision (HL7 CQL 1.5.3 Reference): the digit count of `v`'s precision rank, the inverse of
    * [[rankOfCount]]. A Time's milliseconds are 9. `v` is bound by the caller. */
  def precision(v: SqlExpr, time: Boolean): SqlExpr = {
    val p = Field(v, "p")
    if (time) SqlExpr.Case(Seq((p === int(6)) -> int(9)), Some(int(2) * (p - int(2))))
    else SqlExpr.Case(Seq((p === int(6)) -> int(17)), Some(int(4) + int(2) * p))
  }

  /** Date and Time Operators, Date From: the date of `v` in its own offset, at most day precision. */
  def dateFrom(v0: SqlExpr, bind: SqlExpr => SqlExpr): SqlExpr = {
    val v = bind(v0)
    SqlExpr.Case(Seq(v.isNull -> Cast(Null, SqlType)), Some(value(Cast(Cast(Field(v, "ts"), "DATE"), "TIMESTAMP_NTZ"),
      Call("least", Seq(Field(v, "p"), int(2))), Cast(Null, "INT"))))
  }

  /** LANG-DATETIME-COMPONENT, Date and Time Operators, Component From: component `rank` of `v` in its own offset, null
    * when `v` is less precise. */
  def component(v: SqlExpr, rank: Int): SqlExpr = {
    val ts = Field(v, "ts")
    val c = rank match {
      case 0 => Call("year", Seq(ts))
      case 1 => Call("month", Seq(ts))
      case 2 => Call("day", Seq(ts))
      case 3 => Call("hour", Seq(ts))
      case 4 => Call("minute", Seq(ts))
      case 5 => Call("second", Seq(ts))
      case _ => Cast(Call("date_part", Seq(str("SECOND"), ts)) * int(1000), "INT") % int(1000)
    }
    SqlExpr.Case(Seq((Field(v, "p") >= int(rank)) -> c), None)
  }
}
