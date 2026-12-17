package com.databricks.cql.it

import com.databricks.cql.ir._
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.passes.TypeEncoding
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import scala.collection.mutable

/** ARCH-TYPE-DIRECTED-LOWER: how often the IR typer agrees with the translator's result type, over every expression of
  * every corpus library after Normalize. Each expression with a translator type is typed on its own, so one that reads
  * a query alias types as unknown; those are counted apart from real disagreements. The counts and the most frequent
  * disagreeing pairs go to `build/type-agreement.txt`. It reports and does not assert. */
@RunWith(classOf[JUnitRunner])
final class TypeAgreementSpec extends AnyFunSuite {

  /** A type for comparison: precision, a quantity's unit and model prefixes dropped, a FHIR element named by its
    * local name. */
  private def norm(t: CqlType): String = t match {
    case _: DateType            => "Date"
    case _: DateTimeType        => "DateTime"
    case _: QuantityType        => "Quantity" // the typer may know the unit, the translator's type has none
    case NamedType(n)           => n.substring(math.max(n.lastIndexOf('}'), n.lastIndexOf('.')) + 1)
    case ListType(e)            => s"List<${norm(e)}>"
    case IntervalType(p)        => s"Interval<${norm(p)}>"
    case ChoiceType(ms)         => ms.map(norm).sorted.mkString("Choice<", ",", ">")
    case TupleType(es)          => es.map { case (n, x) => s"$n:${norm(x)}" }.sorted.mkString("Tuple{", ",", "}")
    case other                  => other.show
  }

  test("the IR typer against the translator's result types, over the corpus (ARCH-TYPE-DIRECTED-LOWER)") {
    var (typed, agree, unknown) = (0, 0, 0)
    val pairs = mutable.Map.empty[(String, String, String), Int].withDefaultValue(0)
    val perLibrary = mutable.ArrayBuffer.empty[String]
    Corpus.all.foreach { e =>
      val c = e.mk()
      val lib = RunTimeLimit.withinJvm(s"normalizing ${c.library}")(Differential.buildLibrary(c))
      val typer = TypeEncoding.typer(TypeEncoding.ctxOf(lib))
      var (t, a, u) = (0, 0, 0)
      lib.statements.collect { case d: ExpressionDef => d.expression }.foreach(_.collectOnce { case x: Expr => x }
        .filter(_.elmResultType.isDefined).foreach { x =>
          t += 1
          val want = norm(CqlType.of(x.elmResultType.get))
          val got = scala.util.Try(typer(x)).map(norm).getOrElse("error")
          if (got == want) a += 1
          else if (got == "Any" || got == "error") u += 1
          else pairs((x.elmType, want, got)) += 1
        })
      typed += t; agree += a; unknown += u
      perLibrary += f"${c.library}%-40s typed=$t%-6d agree=$a%-6d unknown=$u%-6d differ=${t - a - u}"
    }
    val out = new java.io.File("build", "type-agreement.txt")
    Option(out.getParentFile).foreach(_.mkdirs())
    val lines = Seq(f"corpus: typed=$typed agree=$agree unknown=$unknown differ=${typed - agree - unknown}",
      "most frequent disagreements (node, translator, IR typer, count):") ++
      pairs.toSeq.sortBy(-_._2).take(40).map { case ((node, want, got), n) => f"  $n%6d  $node%-22s $want  vs  $got" } ++
      Seq("per library:") ++ perLibrary
    val w = new java.io.FileWriter(out, false); try lines.foreach(l => w.write(l + "\n")) finally w.close()
    lines.take(42).foreach(info(_))
  }
}
