package com.databricks.cql.service

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** RUN-CLIENT-RESULT-IDENTITY, PIPE-DURABLE-IDENTITY — synthetic CQL proves definition-grained, default-inert
  * fingerprints. */
@RunWith(classOf[JUnitRunner])
final class DurablePlanSpec extends AnyFunSuite {
  private val source = """library DurableExample version '1.0.0'
                         |define Base: 7
                         |define Output: Base + 3
                         |""".stripMargin

  /** EMIT-SQL-LOWERING-KEY: each case runs under both lowerings. */
  Seq("arrays", "relational").foreach(cases)

  test("[relational] RUN-CLIENT-TARGET-CLOSURE: a define no target reads, which the lowering refuses, fails no target") {
    val refused = source + "define Refused: 'b' in Interval['a', 'c')\n"
    def request(targets: Option[Seq[String]]) = CompileRequest(cql = Some(refused), durable = true,
      overrides = Map("materialize.mode" -> "all", "lowering" -> "relational"), targets = targets)
    val error = intercept[com.databricks.cql.error.UnsupportedNode](CompileService.compilePipeline(request(None)))
    // CORE-NO-SILENT-MISLOWER: the refusal names the define it came from.
    assert(error.getMessage.contains("(in define 'DurableExample.Refused')"), error.getMessage)
    val pruned = CompileService.compilePipeline(request(Some(Seq("Output"))))
    assert(pruned.datasets.map(_.define).toSet == Set("Base", "Output"))
  }

  private def cases(lowering: String): Unit = {
    /** `r` compiled to a pipeline plan under `lowering`. */
    def pipeline(r: CompileRequest): PipelinePlan =
      CompileService.compilePipeline(r.copy(overrides = r.overrides + ("lowering" -> lowering)))

    def compile(cql: String = source, durable: Boolean = true): PipelinePlan =
      pipeline(CompileRequest(cql = Some(cql), durable = durable,
        overrides = Map("materialize.mode" -> "all")))

    def recipe(plan: PipelinePlan, define: String): DatasetRecipe =
      plan.datasets.find(_.define == define).getOrElse(fail(s"missing $define"))

    test(s"[$lowering] PIPE-DURABLE-IDENTITY: opt-in preserves every existing recipe field and SQL") {
      val ordinary = compile(durable = false)
      val durable = compile()
      assert(ordinary.datasets.nonEmpty)
      assert(ordinary.datasets.forall(_.durable.isEmpty))
      assert(durable.datasets.map(_.copy(durable = None)) == ordinary.datasets)
      assert(durable.datasets.forall(_.durable.exists(_.reusable)))
      assert(durable.datasets.forall(_.durable.get.fingerprint.matches("[0-9a-f]{64}")))
      assert(durable.datasets.forall(_.durable.get.format == "cql-result-identity-v1"))
    }

    test(s"[$lowering] RUN-CLIENT-RESULT-IDENTITY: the same calculation compiles to the same fingerprints") {
      assert(compile().datasets.map(_.durable) == compile().datasets.map(_.durable))
    }

    test(s"[$lowering] PIPE-DURABLE-IDENTITY: adding a downstream definition preserves upstream identities") {
      val initial = compile()
      val extended = compile(source + "define Added: Output + 5\n")
      Seq("Base", "Output").foreach { name =>
        assert(recipe(initial, name).durable == recipe(extended, name).durable)
      }
      assert(recipe(extended, "Added").reads.contains(recipe(extended, "Output").name))
    }

    test(s"[$lowering] RUN-CLIENT-TARGET-CLOSURE: a compile pruned to targets gives each define they read the whole library's recipe") {
      val extended = source + "define Added: Output + 5\n"
      val whole = compile(extended)
      val pruned = pipeline(CompileRequest(cql = Some(extended), durable = true,
        overrides = Map("materialize.mode" -> "all"), targets = Some(Seq("Output"))))
      assert(pruned.datasets.map(_.define).toSet == Set("Base", "Output"))
      Seq("Base", "Output").foreach(name => assert(recipe(pruned, name) == recipe(whole, name)))
    }

    test(s"[$lowering] RUN-CLIENT-RESULT-IDENTITY: an upstream change invalidates its dependent even across a cut") {
      val initial = compile()
      val changed = compile(source.replace("Base: 7", "Base: 8"))
      assert(recipe(initial, "Output").query == recipe(changed, "Output").query)
      Seq("Base", "Output").foreach { name =>
        assert(recipe(initial, name).durable.get.fingerprint != recipe(changed, name).durable.get.fingerprint)
      }
    }

    test(s"[$lowering] PIPE-DURABLE-IDENTITY: inlined function changes and parameter overrides affect claims") {
      val functions = """library Functions version '1.0.0'
                        |parameter Amount Integer default 7
                        |define function Add(value Integer): value + 1
                        |define Base: Add(Amount)
                        |define Output: Base + 3
                        |""".stripMargin
      val original = compile(functions)
      val changed = compile(functions.replace("value + 1", "value + 2"))
      assert(recipe(original, "Base").durable != recipe(changed, "Base").durable)
      val parameterized = pipeline(CompileRequest(cql = Some(functions), durable = true,
        parameters = Map("Amount" -> "9"), overrides = Map("materialize.mode" -> "all")))
      assert(recipe(original, "Output").durable != recipe(parameterized, "Output").durable)
    }

    test(s"[$lowering] RUN-CLIENT-RESULT-IDENTITY: reuse eligibility propagates to readers") {
      val plan = compile(durable = false)
      val annotated = DurablePlan.annotate(plan, Set(recipe(plan, "Base").name))
      assert(annotated.datasets.forall(_.durable.exists(!_.reusable)))
    }

    test(s"[$lowering] PIPE-DURABLE-IDENTITY: default durable seams and typed parameter claims survive extensions") {
      val cql = """library Parameters version '1'
                  |parameter Amount Integer default 7
                  |define Base: Amount
                  |define Output: Base + 3
                  |""".stripMargin
      val initial = pipeline(CompileRequest(cql = Some(cql), durable = true))
      val extended = pipeline(CompileRequest(
        cql = Some(cql.replace("define Base:", "parameter Unrelated Integer default 2\ndefine Base:") +
          "define Added: Output + Unrelated\n"),
        durable = true, parameters = Map("Unrelated" -> "4")))
      Seq("Base", "Output").foreach { name =>
        assert(recipe(initial, name).name == recipe(extended, name).name)
        assert(recipe(initial, name).durable == recipe(extended, name).durable)
        assert(recipe(initial, name).durable.get.parameters.obj.keySet == Set("Amount"))
      }
      val claim = recipe(initial, "Base").durable.get.parameters("Amount")
      assert(claim("type").str.endsWith("Integer"))
      assert(claim("value")("value").str == "7")
    }

    test(s"[$lowering] PIPE-DURABLE-IDENTITY: unsupported clock expressions fail rather than receive reusable claims") {
      val error = intercept[com.databricks.cql.error.VerifierError] {
        compile("""library Clock version '1'
                            |define Clock: Today()
                            |define Output: Clock
                            |""".stripMargin)
      }
      assert(error.getMessage.contains("Today"))
    }

    test(s"[$lowering] PIPE-DURABLE-IDENTITY: reject missing dependencies and cycles rather than mint claims") {
      val plan = compile(durable = false)
      val base = recipe(plan, "Base")
      intercept[IllegalArgumentException] {
        DurablePlan.annotate(PipelinePlan(Seq(base.copy(reads = Seq("absent")))), Set.empty)
      }
      intercept[IllegalArgumentException] {
        DurablePlan.annotate(PipelinePlan(Seq(base.copy(reads = Seq(base.name)))), Set.empty)
      }
    }

    val fhirSource = """library DurableFhir version '1.0.0'
                               |using FHIR version '4.0.1'
                               |include FHIRHelpers version '4.0.1' called FHIRHelpers
                               |context Patient
                               |define Female: Patient.gender = 'female'
                               |define Output: Female
                               |""".stripMargin

    /** BIND-CALL-SITE: `fhirSource` bound by rule to the views of `schema`, with that schema as its identity. */
    def bound(schema: String, identity: Option[String] = None): CompileRequest =
      CompileRequest(cql = Some(fhirSource), depCql = Seq(FhirHelpersCql.text), durable = true,
        data = Some(com.databricks.cql.env.DataBinding(
          Some(com.databricks.cql.env.DataBinding.Rule(schema, identity.orElse(Some(schema)))), Map.empty,
          TestBindings.StockShapes)))

    test(s"[$lowering] CLIENT-RESOLVER-IDENTITY: a different data resolver changes every fingerprint") {
      val first = pipeline(bound("synthetic.source_a"))
      val again = pipeline(bound("synthetic.source_a"))
      val other = pipeline(bound("synthetic.source_a", Some("another resolver")))
      Seq("Female", "Output").foreach { name =>
        assert(recipe(first, name).durable == recipe(again, name).durable)
        assert(recipe(first, name).durable.get.fingerprint != recipe(other, name).durable.get.fingerprint)
      }
    }

    test(s"[$lowering] DATA-MODEL-SUBSET, CLIENT-RESOLVER-IDENTITY: a retrieved type's shape is in the fingerprint; another type's is not") {
      def withShapes(shapes: Map[String, com.databricks.cql.sema.ResourceShape.Checked]): CompileRequest = {
        val req = bound("synthetic.source_a")
        req.copy(data = req.data.map(_.copy(shapes = shapes)))
      }
      def parse(t: String, ddl: String) = t -> com.databricks.cql.sema.ResourceShape.parse(t, s"struct<resource:$ddl>")
      val stock = pipeline(withShapes(TestBindings.StockShapes))
      val narrowPatient = pipeline(withShapes(TestBindings.StockShapes +
        parse("Patient", "struct<id:string,gender:string>")))
      val reordered = pipeline(withShapes(TestBindings.StockShapes +
        parse("Patient", "struct<gender:string,id:string>")))
      val narrowCondition = pipeline(withShapes(TestBindings.StockShapes +
        parse("Condition", "struct<id:string>")))
      Seq("Female", "Output").foreach { name =>
        val fp = (p: PipelinePlan) => recipe(p, name).durable.get.fingerprint
        assert(fp(stock) != fp(narrowPatient), name)
        assert(fp(narrowPatient) == fp(reordered), s"$name: field order is not part of a shape")
        assert(fp(stock) == fp(narrowCondition), s"$name: the CQL retrieves no Condition")
      }
    }

    test(s"[$lowering] CLIENT-RESOLVER-IDENTITY: provider identities are hashed even where the SQL is identical") {
      val plan = compile(durable = false)
      def fingerprints(data: Seq[String], terminology: Seq[String]) =
        DurablePlan.annotate(plan, Set.empty, boundTo = DurablePlan.Providers(data, terminology))
          .datasets.map(_.durable.get.fingerprint)
      val base = fingerprints(Seq("synthetic.source_a"), Seq("synthetic.terminology"))
      assert(base == fingerprints(Seq("synthetic.source_a"), Seq("synthetic.terminology")))
      assert(base != fingerprints(Seq("synthetic.source_b"), Seq("synthetic.terminology")))
      assert(base != fingerprints(Seq("synthetic.source_a"), Seq("synthetic.other_terminology")))
    }

    test(s"[$lowering] BIND-CALL-SITE, CLIENT-RESOLVER-IDENTITY: a durable compile that retrieves needs data, each relation an identity") {
      val unbound = bound("synthetic.source_a").copy(data = None)
      val bare = intercept[com.databricks.cql.error.UnsupportedNode] { pipeline(unbound) }
      assert(bare.getMessage.contains("needs data"))
      val anonymous = unbound.copy(data = Some(com.databricks.cql.env.DataBinding(
        Some(com.databricks.cql.env.DataBinding.Rule("synthetic.source_a")), Map.empty, TestBindings.StockShapes)))
      val err = intercept[IllegalArgumentException] { pipeline(anonymous) }
      assert(err.getMessage.contains("has no identity"))
      val ordinary = anonymous.copy(durable = false, overrides = Map("materialize.mode" -> "all"))
      assert(pipeline(ordinary).datasets.nonEmpty)
    }

    test(s"[$lowering] PIPE-DURABLE-IDENTITY: durable is an explicit request field with an inert default") {
      assert(!CompileRequest.fromJson("{}").durable)
      assert(CompileRequest.fromJson("{\"durable\":true}").durable)
    }

    test(s"[$lowering] EMIT-SQL-CUT-RECIPE: a statement cut below a define is a recipe its define reads") {
      val nested = """library Nested version '1.0.0'
                     |define Pairs: exists (({1, 2, 3}) E with ({2, 3, 4}) C such that exists (({3, 4, 5}) P where P > E and P > C))
                     |define Output: Pairs
                     |""".stripMargin
      val plan = compile(nested)
      val cuts = plan.datasets.filter(_.kind == DefineShape.Cut)
      val pairs = recipe(plan, "Pairs")
      if (lowering == "arrays") assert(cuts.isEmpty)
      else {
        assert(cuts.size == 2, cuts.map(_.name))
        assert(cuts.forall(c => c.name.startsWith("nested_1_0_0__pairs__") && c.define.isEmpty && c.library == "Nested"))
        assert(cuts.forall(_.durable.exists(_.reusable)))
        assert(cuts.exists(c => pairs.reads.contains(c.name)), pairs.reads)
        assert(!pairs.statements.exists(s => cuts.exists(_.target == s.name)), pairs.statements.map(_.name))
        assert(plan.datasets.indexWhere(_.kind == DefineShape.Cut) < plan.datasets.indexOf(pairs))
      }
    }

    test(s"[$lowering] PIPE-SQL-DAG-REUSE: each stored define is its own recipe, and a reader reads it by its published name") {
      val plan = compile()
      val (base, output) = (recipe(plan, "Base"), recipe(plan, "Output"))
      assert(output.reads == Seq(base.name))
      assert(output.query.contains(base.name), output.query)
      assert(!output.statements.exists(_.name == base.target), output.statements.map(_.name))
    }
  }
}
