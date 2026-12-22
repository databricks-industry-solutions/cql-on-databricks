package com.databricks.cql.passes

import com.databricks.cql.ir._

/** Normalize step (LANG-INTERVAL-UNCERTAINTY): durations, differences and ages over imprecise values.
  *
  * A date or time known only to some precision stands for every instant in that span. So a duration, a difference
  * or an age whose operand is LESS precise than its unit is a range of whole numbers, an uncertainty interval (HL7 CQL
  * 1.5.3 Reference, Date and Time Operators, Duration and Difference; Clinical Operators, CalculateAgeAt): `hours
  * between @2024-01-01 and @2024-01-02T10:00` is 11 to 34. Operands at least as precise as the unit give one value
  * (`years between @1980 and @2024-06-01` is 44). Each node becomes its two [[UncertainEnd]]s, which lowering
  * computes from the operands' precision at run time.
  *
  * The range is kept inside an expression and decided where it is read:
  *   - a comparison with it (`<`, `<=`, `>`, `>=`, `=`) is true or false when every value in the range gives that
  *     answer, and null otherwise, as a comparison of imprecise dates is;
  *   - `in` an interval literal is both of its bound comparisons;
  *   - `+` and `-` move both ends;
  *   - any other use reads the value when the range is one value, and null otherwise.
  * So a result type never changes: an uncertain duration a define returns is null, where the reference returns the
  * interval. The decision is DEC-UNCERTAIN-INTEGER. */
object UncertaintyResolver {

  private sealed trait Value
  private final case class One(e: Expr) extends Value
  /** `one` is the value read where one value is wanted: null when an operand is coarser than the unit. */
  private final case class Range(low: Expr, high: Expr, one: Expr) extends Value

  /** Each node's value, by node. */
  private type Done = java.util.IdentityHashMap[Expr, Value]

  def normalize(lib: Library): Library = {
    // ARCH-IR: a node read in several places is one node (an inlined function's argument read in several places of
    // its body). A node's value is a function of the node alone, so each node is evaluated once and every place that
    // reads it reads that one value. Evaluating each place apart would copy the node once per path to it.
    implicit val done: Done = new java.util.IdentityHashMap[Expr, Value]()
    lib.copy(statements = lib.statements.map {
      case e: ExpressionDef => e.copy(expression = plain(e.expression))
      case other            => other
    })
  }

  private val True: Expr  = Literal("{urn:hl7-org:elm-types:r1}Boolean", Some("true"))
  private val False: Expr = Literal("{urn:hl7-org:elm-types:r1}Boolean", Some("false"))

  /** The range of a duration, difference or age: its two [[UncertainEnd]]s, which lowering makes one value when the
    * operands are precise enough for the unit. */
  private def range(n: Expr): Value = unit(n) match {
    // Every date and time is at least as precise as a year, so a count in years is always one value.
    case Some("Year") => One(UncertainEnd(n, high = None))
    case _            => Range(UncertainEnd(n, high = Some(false)), UncertainEnd(n, high = Some(true)), UncertainEnd(n, high = None))
  }

  private def unit(n: Expr): Option[String] = n match {
    case DurationBetween(_, _, p)   => Some(p)
    case DifferenceBetween(_, _, p) => Some(p)
    case CalculateAgeAt(_, _, p)    => p
    case _                          => None
  }

  private def plain(e: Expr)(implicit done: Done): Expr = collapse(eval(e))

  /** A value read by an operator that takes one value: the one value when the operands are precise enough for the
    * unit, and null otherwise. A range moved by `+` or `-` moves its one value too, so its ends are never built here. */
  private def collapse(v: Value): Expr = v match {
    case One(e)          => e
    case Range(_, _, one) => one
  }

  private def ends(v: Value): (Expr, Expr) = v match {
    case One(e)        => (e, e)
    case Range(lo, hi, _) => (lo, hi)
  }

  /** True where `t` holds, false where `f` does, null otherwise (a null test falls through to null). */
  private def decide(t: Expr, f: Expr): Expr = If(t, True, If(f, False, NullExpr()))

  private def compare(a: Value, b: Value, op: String): Expr = {
    val ((al, ah), (bl, bh)) = (ends(a), ends(b))
    op match {
      case "<"  => decide(Less(ah, bl), GreaterOrEqual(al, bh))
      case "<=" => decide(LessOrEqual(ah, bl), Greater(al, bh))
      case ">"  => decide(Greater(al, bh), LessOrEqual(ah, bl))
      case ">=" => decide(GreaterOrEqual(al, bh), Less(ah, bl))
      case _    => decide(And(And(Equal(al, ah), Equal(bl, bh)), Equal(al, bl)), Or(Less(ah, bl), Less(bh, al)))
    }
  }

  private def uncertain(v: Value): Boolean = v.isInstanceOf[Range]

  private def eval(e: Expr)(implicit done: Done): Value = {
    val hit = done.get(e)
    if (hit != null) hit else { val out = evalNode(e); done.put(e, out); out }
  }

  private def evalNode(e: Expr)(implicit done: Done): Value = e match {
    // Already an end: a library normalized again keeps it as it is (the step is idempotent).
    case u: UncertainEnd                => One(u)
    case DurationBetween(a, b, p)       => range(DurationBetween(plain(a), plain(b), p))
    case DifferenceBetween(a, b, p)     => range(DifferenceBetween(plain(a), plain(b), p))
    case CalculateAgeAt(birth, asOf, p) => range(CalculateAgeAt(plain(birth), plain(asOf), p))

    case Less(a, b)           => comparison(a, b, "<")(Less(_, _))
    case LessOrEqual(a, b)    => comparison(a, b, "<=")(LessOrEqual(_, _))
    case Greater(a, b)        => comparison(a, b, ">")(Greater(_, _))
    case GreaterOrEqual(a, b) => comparison(a, b, ">=")(GreaterOrEqual(_, _))
    case Equal(a, b)          => comparison(a, b, "=")(Equal(_, _))

    case In(x, iv: IntervalExpr) =>
      val v = eval(x)
      if (!uncertain(v)) One(In(collapse(v), plain(iv)))
      else {
        val bounds = plain(iv)
        One(And(compare(v, One(Start(bounds)), ">="), compare(v, One(End(bounds)), "<=")))
      }

    case Add(a, b) =>
      (eval(a), eval(b)) match {
        case (x, y) if uncertain(x) || uncertain(y) =>
          val ((xl, xh), (yl, yh)) = (ends(x), ends(y))
          Range(Add(xl, yl), Add(xh, yh), Add(collapse(x), collapse(y)))
        case (x, y) => One(Add(collapse(x), collapse(y)))
      }
    case Subtract(a, b) =>
      (eval(a), eval(b)) match {
        case (x, y) if uncertain(x) || uncertain(y) =>
          val ((xl, xh), (yl, yh)) = (ends(x), ends(y))
          Range(Subtract(xl, yh), Subtract(xh, yl), Subtract(collapse(x), collapse(y)))
        case (x, y) => One(Subtract(collapse(x), collapse(y)))
      }

    case other =>
      One(other.withNewChildren(other.children.map { case c: Expr => plain(c); case c => c }).asInstanceOf[Expr])
  }

  private def comparison(a: Expr, b: Expr, op: String)(rebuild: (Expr, Expr) => Expr)(implicit done: Done): Value = {
    val (x, y) = (eval(a), eval(b))
    if (uncertain(x) || uncertain(y)) One(compare(x, y, op)) else One(rebuild(collapse(x), collapse(y)))
  }
}
