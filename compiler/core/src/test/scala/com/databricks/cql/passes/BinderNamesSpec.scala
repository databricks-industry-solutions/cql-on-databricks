package com.databricks.cql.passes

import com.databricks.cql.TestFixtures._
import com.databricks.cql.error.VerifierError
import com.databricks.cql.ir._
import com.databricks.cql.verify.Verifier
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-RESOLVED-NAMES: binder names unique within a define, references following their binder, inlining that cannot
  * capture an argument's alias, and the verifier that checks it after Normalize. */
@RunWith(classOf[JUnitRunner])
class BinderNamesSpec extends AnyFunSuite {

  private val ints = ListExpr(Seq(int("1"), int("2")))
  private val three = ListExpr(Seq(int("3")))
  private def over(alias: String, src: Expr, ret: Expr): Query = Query(Seq(QuerySource(alias, src)), None, Some(ret))
  private def named(e: Expr): Expr = BinderNames.rename(e, new BinderNames.Namer(Set.empty))

  test("a second binder of a used name takes <name>_2, and its references follow it (ARCH-RESOLVED-NAMES)") {
    val siblings = Union(over("E", ints, AliasRef("E")), over("E", three, AliasRef("E")))
    assert(named(siblings) == Union(over("E", ints, AliasRef("E")), over("E_2", three, AliasRef("E_2"))))
  }

  test("two equal queries in one scope are one value and keep equal names (ARCH-RESOLVED-NAMES)") {
    val copies = Union(over("E", ints, AliasRef("E")), over("E", ints, AliasRef("E")))
    assert(named(copies) == copies)
  }

  test("an inner binder that hides an outer one is renamed, and each reference resolves by scope (ARCH-RESOLVED-NAMES)") {
    // [1, 2] E return Tuple { outer: E, inner: [1, 2] E return E }
    val inner = over("E", ints, AliasRef("E"))
    val outer = over("E", ints, TupleExpr(Seq(TupleElement("outer", AliasRef("E")), TupleElement("inner", inner))))
    val expected = over("E", ints,
      TupleExpr(Seq(TupleElement("outer", AliasRef("E")), TupleElement("inner", over("E_2", ints, AliasRef("E_2"))))))
    assert(named(outer) == expected)
  }

  test("a scope-rooted property, a let, a related source and an accumulator follow their binders (ARCH-RESOLVED-NAMES)") {
    def q(a: String, l: String, r: String, acc: String, src: Expr = ints) = Query(
      Seq(QuerySource(a, src)), None, None,
      aggregate = Some(AggregateClause(acc, int("0"), Add(QueryLetRef(acc), QueryLetRef(l)))),
      relationships = Seq(RelationshipClause(r, ints, Equal(AliasRef(r), Property(None, Some(a), "value")), negated = false)),
      lets = Seq(LetClause(l, AliasRef(a))))
    assert(named(Union(q("A", "L", "R", "S"), q("A", "L", "R", "S", three))) ==
      Union(q("A", "L", "R", "S"), q("A_2", "L_2", "R_2", "S_2", three)))
  }

  test("a generated name avoids every binder name of the library (ARCH-RESOLVED-NAMES)") {
    val namer = new BinderNames.Namer(Set("E", "E_2"))
    assert(namer.fresh("E") == "E")
    assert(namer.fresh("E") == "E_3")
  }

  test("renaming keeps each node's translator type (ARCH-RESOLVED-NAMES, ARCH-TYPE-DIRECTED-LOWER)") {
    val ref = AliasRef("E")
    ref.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer"))
    val q = Union(over("E", ints, AliasRef("E")), over("E", three, ref))
    val renamed = named(q).asInstanceOf[Union]
    val ret = renamed.right.asInstanceOf[Query].returnExpr.get
    assert(ret == AliasRef("E_2"))
    assert(ret.elmResultType == ref.elmResultType)
  }

  test("an inlined body that binds the caller's alias name does not capture the argument (ARCH-RESOLVED-NAMES, LANG-FUNCTION)") {
    // define function Later(e): [1, 2] E where E > e
    // define D: [1, 2] E return Count(Later(E))
    val body = Query(Seq(QuerySource("E", ints)), Some(Greater(AliasRef("E"), OperandRef("e"))), None)
    val fn = FunctionDef("Later", Some("Unfiltered"), Seq(OperandDef("e", None)), body, fluent = false, external = false)
    val d = edef("D", over("E", ints, Count(FunctionRef("Later", None, Seq(AliasRef("E")), Nil))))
    val out = FunctionInliner.normalize(BinderNames.normalize(lib(fn, d)))
    val inlined = out.statements.collect { case e: ExpressionDef => e.expression }.head
    val expected = over("E", ints,
      Count(Query(Seq(QuerySource("E_2", ints)), Some(Greater(AliasRef("E_2"), AliasRef("E"))), None)))
    assert(inlined == expected)
    Verifier.ResolvedNames.verify(out)
  }

  test("calls with equal arguments inline to equal expansions, and other calls to distinct names (ARCH-RESOLVED-NAMES)") {
    val body = Query(Seq(QuerySource("X", ints)), Some(Greater(AliasRef("X"), OperandRef("v"))), None)
    val fn = FunctionDef("Above", Some("Unfiltered"), Seq(OperandDef("v", None)), body, fluent = false, external = false)
    def call(v: Expr) = Count(FunctionRef("Above", None, Seq(v), Nil))
    val d = edef("D", Add(Add(call(int("1")), call(int("1"))), call(int("2"))))
    val out = FunctionInliner.normalize(BinderNames.normalize(lib(fn, d)))
    def expansion(alias: String, v: Expr) =
      Count(Query(Seq(QuerySource(alias, ints)), Some(Greater(AliasRef(alias), v)), None))
    assert(out.statements.collect { case e: ExpressionDef => e.expression }.head ==
      Add(Add(expansion("X", int("1")), expansion("X", int("1"))), expansion("X_2", int("2"))))
    Verifier.ResolvedNames.verify(out)
  }

  test("calls in two queries' sort keys that read each query's own element inline to distinct names (ARCH-RESOLVED-NAMES, LANG-QUERY-SORT)") {
    // define function Above(v): [1, 2] X where X > v
    // define D: ([Observation] O sort by Count(Above(value))) union ([Condition] O sort by Count(Above(value)))
    // Each bare `value` is its own query's element's (HL7 CQL 1.5.3 Author's Guide, Queries, Sorting), so the two calls
    // read different values and their bodies are different queries.
    val body = Query(Seq(QuerySource("X", ints)), Some(Greater(AliasRef("X"), OperandRef("v"))), None)
    val fn = FunctionDef("Above", Some("Unfiltered"), Seq(OperandDef("v", None)), body, fluent = false, external = false)
    def sorted(resource: String) = Query(Seq(QuerySource("O", Retrieve(resource, None, None, None, None, None))), None,
      None, sort = Seq(SortItem("asc", expr = Some(Count(FunctionRef("Above", None, Seq(IdentifierRef("value")), Nil))))))
    val out = Pipeline().runNormalize(lib(fn, edef("D", Union(sorted("Observation"), sorted("Condition")))))
    Verifier.ResolvedNames.verify(out)
    val bodies = out.collect { case q: Query if q.sources.exists(_.expr == ints) => q }.distinct
    assert(bodies.map(_.sources.head.alias).toSet == Set("X", "X_2"))
    assert(bodies.flatMap(_.where).toSet == Set(Greater(AliasRef("X"), Property(None, Some("O"), "value")),
      Greater(AliasRef("X_2"), Property(None, Some("O_2"), "value"))))
  }

  test("the verifier rejects a hidden binder and two different binders of one name, and accepts copies (ARCH-RESOLVED-NAMES)") {
    val hides = over("E", ints, over("E", ints, AliasRef("E")))
    val e1 = intercept[VerifierError](Verifier.ResolvedNames.verify(lib(edef("D", hides))))
    assert(e1.getMessage.contains("hides"))
    val twoBinders = Union(over("E", ints, AliasRef("E")), over("E", ListExpr(Seq(int("3"))), AliasRef("E")))
    val e2 = intercept[VerifierError](Verifier.ResolvedNames.verify(lib(edef("D", twoBinders))))
    assert(e2.getMessage.contains("two different binders"))
    val copy = over("E", ints, AliasRef("E"))
    Verifier.ResolvedNames.verify(lib(edef("D", Union(copy, copy))))
  }
}
