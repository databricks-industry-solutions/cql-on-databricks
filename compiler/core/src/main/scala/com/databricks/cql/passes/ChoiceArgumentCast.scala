package com.databricks.cql.passes

import com.databricks.cql.ir._

/** Normalize step (LANG-CHOICE): drop the choice cast the translator puts on an argument bound to a choice-typed
  * parameter, where the function body then tests or casts it to one of the choice's members.
  *
  * A FHIR choice element passed to `toInterval(choice Choice<DateTime, Interval<DateTime>>)` arrives, after
  * inlining, as `As(ToValue(P.performed), Choice<…>)` under the body's `is DateTime` and `as DateTime`. For a member
  * type `T` of the choice `c`, `Is(As(x, c), T)` is `Is(x, T)` and `As(As(x, c), T)` is `As(x, T)`: a value of a member
  * type passes the choice cast unchanged, and a value of any other type gives false and null either way (CQL
  * Reference, Type Operators, As and Is). Without the outer cast in the way, the value[x] dispatch resolves `x` to its
  * typed slot (`performedDateTime`, `performedPeriod`) as it does for an alias's own choice element.
  *
  * LANG-CHOICE-MODEL, LANG-RETRIEVE-PROFILE: a choice cast whose members are all one type is dropped. Two QI-Core
  * profiles of one resource (`Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>`, on a union of
  * their retrieves or on an argument bound to such a parameter) both read as that resource, so the choice is the
  * resource, the common base type of its members.
  *
  * An element read through a choice cast, `As(x, c).path`, reads `x.path`: the cast leaves a value of a member type
  * as it is, so its element is the value's own (an `is AllergyIntolerance` branch reading `P.lastOccurrence` where `P`
  * is bound to an AllergyIntolerance). A choice cast used any other way is left as it is. */
object ChoiceArgumentCast {

  def normalize(lib: Library): Library =
    lib.copy(statements = lib.statements.map {
      case e: ExpressionDef => e.copy(expression = rewrite(e.expression))
      case other            => other
    })

  private def member(t: String, choiceTypes: Seq[String]): Boolean =
    choiceTypes.exists(c => CqlType.parse(c) == CqlType.parse(t))

  private def rewrite(e: Expr): Expr = Expr.coerce(e.transformUp {
    case As(x, _, _, cts) if cts.nonEmpty && cts.map(CqlType.parse).distinct.sizeIs == 1 => x
    case Is(As(x, _, _, cts), t) if cts.nonEmpty && member(t, cts)                  => Is(x, t)
    case As(As(x, _, _, cts), t, strict, Nil) if cts.nonEmpty && member(t, cts)     => As(x, t, strict)
    case Property(Some(As(x, _, _, cts)), None, path) if cts.nonEmpty                => Property(Some(x), None, path)
  })
}
