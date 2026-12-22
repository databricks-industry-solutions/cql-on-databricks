package com.databricks.cql.passes

import com.databricks.cql.TestFixtures._
import com.databricks.cql.ir._
import com.databricks.cql.sema.{FhirShape, ResourceShape}
import com.databricks.cql.sema.FhirShape.{Leaf, Shape, Struct}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-IR, DATA-PATH-IN-SCHEMA: the path check matches a scope by a key of names, paths and shape ids, made once per
  * scope, and gives each bound shape node one id. So its work is the nodes it checks, whatever the size of the shapes
  * the names in scope hold. Matching a scope by its shapes would hash the whole bound shape of each name in scope at
  * every node, a resource's hundreds of shape nodes each time.
  *
  * The define is N queries nested over `[Condition]`, each reading its own alias and holding every outer one in scope,
  * bound to the stock Condition shape: `[Condition] A1 where A1.code.coding.code return (... ([Condition] AN where
  * AN.code.coding.code return AN.subject.reference))`. Uses an injected `typeOf`, as `SchemaPathsSpec` does. */
@RunWith(classOf[JUnitRunner])
class SchemaPathsWorkSpec extends AnyFunSuite {

  private val typeOf: Expr => CqlType = {
    case Retrieve(t, _, _, _, _, _, _, _) => CqlType.ListType(CqlType.NamedType(t))
    case _                                => CqlType.AnyType
  }

  private def nested(n: Int): Library = {
    def level(k: Int): Expr = {
      val alias = s"A$k"
      val inner = if (k == n) Property(None, Some(alias), "subject.reference") else level(k + 1)
      Query(Seq(QuerySource(alias, Retrieve("Condition", None, None, None, None, None))),
        Some(Property(None, Some(alias), "code.coding.code")), Some(inner))
    }
    lib(edef("D", level(1)))
  }

  /** The stock Condition shape, parsed as a relation reports it, so each node is its own object. */
  private val condition: ResourceShape.Checked =
    ResourceShape.parse("Condition", s"struct<resource:${FhirShape.typeText("Condition")}>")

  /** The shape nodes of `s`, each object once. */
  private def nodes(s: Shape): Long = {
    val seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap[Shape, java.lang.Boolean]())
    def go(x: Shape): Unit = if (seen.add(x)) x match {
      case Struct(fields) => fields.foreach(f => go(f.shape))
      case Leaf(_)        => ()
    }
    go(s)
    seen.size.toLong
  }

  test("ARCH-IR, DATA-PATH-IN-SCHEMA: the check's work is linear in the nodes and ids each bound shape node once") {
    val shapeNodes = nodes(condition.struct)
    assert(shapeNodes > 500, s"the stock Condition shape has $shapeNodes nodes")
    val shapes = Some(Map("Condition" -> condition))
    Seq(1, 8, 64).foreach { n =>
      val work = SchemaPaths.check(nested(n), typeOf, shapes)
      // Each level is a query, its retrieve and its where's navigation, and the innermost return is one more node.
      assert(work.checks == 3L * n + 1, s"N = $n: ${work.checks} checks")
      assert(work.shapes == shapeNodes, s"N = $n: ${work.shapes} shape nodes given an id, of $shapeNodes")
    }
  }

  test("DATA-PATH-IN-SCHEMA: a scope's key keeps each name's shape, so a path the shape lacks still fails") {
    val lacking = ResourceShape.parse("Condition", "struct<resource:struct<id:string,code:struct<text:string>>>")
    val e = intercept[com.databricks.cql.error.UnsupportedNode](
      SchemaPaths.check(nested(8), typeOf, Some(Map("Condition" -> lacking))))
    assert(e.getMessage.contains("`Condition.code.coding` is not in this environment"), e.getMessage)
  }
}
