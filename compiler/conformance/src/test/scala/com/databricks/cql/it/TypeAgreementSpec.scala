package com.databricks.cql.it

import com.databricks.cql.ir._
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.passes.TypeEncoding
import com.databricks.cql.sema.FhirModel
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import scala.collection.mutable

/** ARCH-TYPE-DIRECTED-LOWER: whether the IR typer agrees with the translator's result type, over every expression of
  * every corpus library after Normalize. Each node is compared in its own scope: the type the typer inferred for it
  * while typing its whole define, or, for a node that typing does not reach, the node typed alone with each outside
  * binder at its translator type.
  *
  * The translator's type is first read the way the compiler reads FHIR data: a FHIR primitive is its value's type
  * (`dateTime` is a DateTime), and a choice of equal members is that member (two profiles of `Condition`). Each node
  * then gets one verdict, position by position: the types agree, the typer knows less (`Any` at some position), the
  * translator's type says nothing the compiler can check (`Any`, or a FHIR type outside the compiler's model such as
  * a profile or a code binding), or they differ. A translator choice of tuples compares each member with the typer's
  * one joined tuple. The counts and every differing pair go to `build/type-agreement.txt`. The gate: no node differs. */
@RunWith(classOf[JUnitRunner])
final class TypeAgreementSpec extends AnyFunSuite {

  /** The marker of a FHIR type the compiler's model does not hold (a profile, a code binding). */
  private val Outside = "outside-model:"

  /** The translator's type as the compiler reads FHIR data. */
  private def translated(s: TypeSpecifier): CqlType = s match {
    case TypeSpecifier.Named(n) if n.startsWith("{http://hl7.org/fhir") =>
      FhirModel.primitiveType(n).getOrElse(
        if (FhirModel.isModeled(n)) CqlType.parse(n) else NamedType(Outside + FhirModel.localName(n)))
    case TypeSpecifier.Named(n)      => CqlType.parse(n) match { case NamedType("Any") => AnyType; case t => t }
    case TypeSpecifier.ListOf(e)     => ListType(translated(e))
    case TypeSpecifier.IntervalOf(p) => IntervalType(translated(p))
    case TypeSpecifier.ChoiceOf(ms)  => ms.map(translated).distinctBy(norm) match {
      case Seq(one) => one
      case members  => ChoiceType(members)
    }
    case TypeSpecifier.TupleOf(es)   => TupleType(es.map { case (n, t) => n -> translated(t) })
  }

  /** A type for display and equality: precision, a quantity's unit and model prefixes dropped. */
  private def norm(t: CqlType): String = t match {
    case _: DateType            => "Date"
    case _: DateTimeType        => "DateTime"
    case _: QuantityType        => "Quantity" // the typer may know the unit, the translator's type has none
    case NamedType(n)           => n.substring(math.max(n.lastIndexOf('}'), n.lastIndexOf('.')) + 1)
    case ListType(e)            => s"List<${norm(e)}>"
    case IntervalType(p)        => s"Interval<${norm(p)}>"
    case ChoiceType(ms)         => ms.map(norm).distinct.sorted match {
      case Seq(one) => one
      case names    => names.mkString("Choice<", ",", ">")
    }
    case TupleType(es)          => es.map { case (n, x) => s"$n:${norm(x)}" }.sorted.mkString("Tuple{", ",", "}")
    case other                  => other.show
  }

  private val Agree = 0
  private val TyperKnowsLess = 1
  private val TranslatorSaysNothing = 2
  private val Differ = 3

  /** The verdict of translator type `w` against typer type `g`, position by position. The worst position decides. */
  private def verdict(w: CqlType, g: CqlType): Int = (w, g) match {
    case _ if norm(w) == norm(g)                                        => Agree
    case (AnyType, _)                                                   => TranslatorSaysNothing
    case (w, _) if outside(w)                                           => TranslatorSaysNothing
    case (_, AnyType)                                                   => TyperKnowsLess
    case (ListType(a), ListType(b))                                     => verdict(a, b)
    case (IntervalType(a), IntervalType(b))                             => verdict(a, b)
    case (TupleType(as), TupleType(bs)) if as.map(_._1).toSet == bs.map(_._1).toSet =>
      val byName = bs.toMap
      as.map { case (n, t) => verdict(t, byName(n)) }.max
    case (ChoiceType(as), ChoiceType(bs)) if as.size == bs.size         =>
      as.sortBy(norm).zip(bs.sortBy(norm)).map { case (a, b) => verdict(a, b) }.max
    case (ChoiceType(as), _) if as.exists(outside)                      => TranslatorSaysNothing
    // A union of tuples of one shape: the translator keeps each arm's tuple type, the typer joins them into one.
    case (ChoiceType(as), t: TupleType) if as.forall(_.isInstanceOf[TupleType]) => as.map(verdict(_, t)).max
    case _                                                              => Differ
  }

  private def outside(t: CqlType): Boolean = t match {
    case NamedType(n) => n.startsWith(Outside)
    case _            => false
  }

  test("the IR typer against the translator's result types, over the corpus (ARCH-TYPE-DIRECTED-LOWER)") {
    val total = Array.fill(4)(0)
    var errors = 0
    val pairs = mutable.Map.empty[(String, String, String), Int].withDefaultValue(0)
    val examples = mutable.Map.empty[(String, String, String), List[String]].withDefaultValue(Nil)
    val perLibrary = mutable.ArrayBuffer.empty[String]
    Corpus.all.foreach { e =>
      val c = e.mk()
      val lib = RunTimeLimit.withinJvm(s"normalizing ${c.library}")(Differential.buildLibrary(c))
      val ctx = TypeEncoding.ctxOf(lib)
      val roots = lib.statements.collect { case d: ExpressionDef => d.expression }
      val scoped = TypeEncoding.typer(ctx)
      roots.foreach(r => scala.util.Try(scoped(r)))
      val inScope = scoped.typedInScope
      val alone = TypeEncoding.typer(ctx).withRule { (x, _) =>
        x match {
          case _: AliasRef | _: QueryLetRef | _: OperandRef => x.elmResultType.map(translated)
          case _                                           => None
        }
      }
      val counts = Array.fill(4)(0)
      roots.foreach(_.collectOnce { case x: Expr => x }.filter(_.elmResultType.isDefined).foreach { x =>
        val want = translated(x.elmResultType.get)
        val v = Option(inScope.get(x)).map(scala.util.Success(_)).getOrElse(scala.util.Try(alone(x))) match {
          case scala.util.Success(got) =>
            val v = verdict(want, got)
            if (v == Differ) {
              val k = (x.elmType, norm(want), norm(got))
              pairs(k) += 1
              if (examples(k).size < 2) examples(k) = examples(k) :+ s"${c.library}: ${x.toString.take(240)}"
            }
            v
          case scala.util.Failure(_) => errors += 1; TyperKnowsLess
        }
        counts(v) += 1
      })
      counts.indices.foreach(i => total(i) += counts(i))
      perLibrary += f"${c.library}%-40s typed=${counts.sum}%-6d agree=${counts(Agree)}%-6d " +
        f"typer-less=${counts(TyperKnowsLess)}%-6d translator-nothing=${counts(TranslatorSaysNothing)}%-6d " +
        f"differ=${counts(Differ)}"
    }
    val out = new java.io.File("build", "type-agreement.txt")
    Option(out.getParentFile).foreach(_.mkdirs())
    val ranked = pairs.toSeq.sortBy { case ((node, want, got), n) => (-n, node, want, got) }
    val lines = Seq(
      f"corpus: typed=${total.sum} agree=${total(Agree)} typer-less=${total(TyperKnowsLess)} " +
        f"(typer errors $errors) translator-nothing=${total(TranslatorSaysNothing)} differ=${total(Differ)}",
      "differences (count, node, translator, IR typer):") ++
      ranked.map { case ((node, want, got), n) => f"  $n%6d  $node%-22s $want  vs  $got" } ++
      Seq("examples:") ++ ranked.flatMap { case (k, _) => s"  ${k._1} ${k._2} vs ${k._3}" +: examples(k).map("    " + _) } ++
      Seq("per library:") ++ perLibrary
    val w = new java.io.FileWriter(out, false); try lines.foreach(l => w.write(l + "\n")) finally w.close()
    lines.take(42).foreach(info(_))
    assert(total(Differ) == 0, s"the IR typer differs from the translator on ${total(Differ)} nodes:\n" +
      ranked.map { case ((node, want, got), n) => s"  $n $node $want vs $got" }.mkString("\n"))
  }
}
