package com.databricks.cql.service

import com.databricks.cql.ir._
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.passes.TypeEncoding

/** BUILD-CLIENT-OBSERVATION — the define the compiler builds when a target names a measure observation function.

  * A continuous-variable measure's Measure Observation is a function, which no define materializes. When a `target`
  * or `targets` entry names a function of the root library, this builds an [[ExpressionDef]] of the same name that
  * applies it to each member of the Measure Population less the Measure Population Exclusions:
  *
  *   - patient-based (no operand): `"<fn>"()`;
  *   - episode-based (one operand): `("Measure Population" except "Measure Population Exclusions") M return all
  *     "<fn>"(M)`, or `"Measure Population" M return all "<fn>"(M)` when the library declares no exclusions.
  *
  * The query returns `all`, so two members with the same value keep both (a plain `return` would dedupe them). The
  * function keeps its body under an internal name, and every call to it in the library is pointed there, so the define
  * graph holds the define and the function as two nodes. Any other function as a target is refused: one with more than
  * one operand, an overloaded or external one, an episode function with no Measure Population, and one whose operand
  * type is not the Measure Population's element type. It works on IR after load, never on CQL text. */
object MeasureObservation {

  val MeasurePopulation = "Measure Population"
  val MeasurePopulationExclusions = "Measure Population Exclusions"
  private val Member = "__member"

  /** The name the function's body is kept under once its name holds the built define. */
  def internalName(function: String): String = s"__observation__$function"

  /** `root` with one built define for each name in `targets` that names a root function and no define. Returns the
    * library and the names it built. */
  def build(root: Library, targets: Set[String]): (Library, Seq[String]) = {
    val defines = root.statements.collect { case e: ExpressionDef => e.name }.toSet
    val functions = root.statements.collect { case f: FunctionDef => f }.groupBy(_.name)
    val named = targets.toSeq.sorted.filter(t => !defines.contains(t) && functions.contains(t))
    val built = named.foldLeft(root)((lib, name) => buildOne(lib, functions(name), defines))
    (built, named)
  }

  /** Check each built episode define's operand type against the Measure Population's element type, on `linked`, the
    * library with its includes merged, where a cross-library population types. */
  def verifyOperandTypes(linked: Library, built: Seq[String]): Unit = {
    if (built.nonEmpty) {
      val ctx = TypeEncoding.ctxOf(linked)
      val functions = linked.statements.collect { case f: FunctionDef => f.name -> f }.toMap
      built.flatMap(name => functions.get(internalName(name)).map(name -> _)).foreach {
        case (name, f) if f.operands.size == 1 =>
          val element = TypeEncoding.typeOf(ExpressionRef(MeasurePopulation, None), ctx) match {
            case ListType(t) => t
            case other => refuse(name, s"the $MeasurePopulation is a ${other.show}, not a list of members")
          }
          val operand = f.operands.head.operandType
          if (!operand.exists(sameType(element, _)))
            refuse(name, s"its operand is ${operand.fold("untyped")(showSpec)}, and the $MeasurePopulation's members " +
              s"are ${element.show}")
        case _ => ()
      }
    }
  }

  private def buildOne(lib: Library, overloads: Seq[FunctionDef], defines: Set[String]): Library = {
    val f = overloads match {
      case Seq(one) => one
      case _ => refuse(overloads.head.name, s"it has ${overloads.size} overloads")
    }
    if (f.external) refuse(f.name, "it is external")
    val internal = internalName(f.name)
    val call: Seq[Expr] => FunctionRef =
      args => FunctionRef(internal, None, args, f.operands.flatMap(_.operandType))
    val body: Expr = f.operands.size match {
      case 0 => call(Nil)
      case 1 =>
        if (!defines.contains(MeasurePopulation))
          refuse(f.name, s"it takes a member, and the library declares no $MeasurePopulation")
        val population = ExpressionRef(MeasurePopulation, None)
        val members =
          if (defines.contains(MeasurePopulationExclusions))
            Except(population, ExpressionRef(MeasurePopulationExclusions, None))
          else population
        Query(sources = Seq(QuerySource(Member, members)), where = None,
          returnExpr = Some(call(Seq(AliasRef(Member)))), returnDistinct = false)
      case n => refuse(f.name, s"it takes $n operands; an observation takes none or one member")
    }
    val renamed = lib.statements.map {
      case `f` => f.copy(name = internal)
      case s => s.transformUp { case r: FunctionRef if r.libraryName.isEmpty && r.name == f.name =>
        r.copy(name = internal) }.asInstanceOf[Statement]
    }
    lib.copy(statements = renamed :+ ExpressionDef(f.name, f.context, body))
  }

  private def sameType(element: CqlType, spec: TypeSpecifier): Boolean = (element, spec) match {
    case (NamedType(n), TypeSpecifier.Named(m)) => n == m
    case (t, TypeSpecifier.Named(m)) => t != AnyType && CqlType.parse(m) == t
    case _ => false
  }

  private def showSpec(spec: TypeSpecifier): String = spec match {
    case TypeSpecifier.Named(n) => n
    case other => other.toString
  }

  private def refuse(name: String, why: String): Nothing =
    throw new IllegalArgumentException(
      s"target '$name' names a function the compiler cannot run as a measure observation: $why (BUILD-CLIENT-OBSERVATION)")
}
