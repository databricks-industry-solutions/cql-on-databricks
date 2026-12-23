package com.databricks.cql.it

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.passes.Optimize
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlRender, SqlStmt}
import com.databricks.cql.transpiler.lower.{SqlEvalEnv, Lowering}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-GATE-STRUCTURE: the shape of every corpus fixture's and measure's emitted SQL, lowered and not run: stored
  * statements, views, bytes, the largest statement, lambdas, higher-order function calls and `cql_` UDF calls. One line
  * per entry goes to `build/structure-census.txt`.
  *
  * The census reports and does not assert, because the array lowering is built on lambdas and UDFs. The relational
  * lowering's gate asserts no UDF call, and no lambda or higher-order function but the two folds it may write
  * ([[StructureCensus.isFold]]); `-Dcqldatabricks.structureGate=true` turns that assertion on. Under either lowering, an
  * entry whose SQL calls a regular expression function but the `split` of a CQL Split fails (EMIT-SQL-NO-REGEX). Two
  * stored statements
  * with the same SQL are a report, not a gate (ARCH-OPT-EQUAL-CUTS is an optimization): each entry that has them gets a
  * line in `build/structure-duplicates.txt`. */
@RunWith(classOf[JUnitRunner])
final class StructureCensusSpec extends AnyFunSuite {

  private val gate = sys.props.get("cqldatabricks.structureGate").contains("true")
  new java.io.File("build", "structure-census.txt").delete() // each run writes its own census
  private val duplicatesReport = new java.io.File("build", "structure-duplicates.txt")
  duplicatesReport.delete()

  test("two stored statements equal but for numbered names and the statements they read are one (ARCH-STMT-CUT)") {
    import com.databricks.cql.transpiler.emit.{SqlExpr, SqlRel}
    def sel(col: String, from: String): SqlRel =
      SqlRel.Select(Seq(SqlRel.Proj(SqlExpr.Col(col))), SqlRel.TableRef(from))
    val stmts = Seq(SqlStmt.Table("s.A_in_1a2b3c4d", sel("__c0", "base")), SqlStmt.Table("s.B_in_9f8e7d6c", sel("__c1", "base")),
      SqlStmt.Table("s.A", sel("__val", "s.A_in_1a2b3c4d")), SqlStmt.Table("s.B", sel("__val", "s.B_in_9f8e7d6c")),
      SqlStmt.Table("s.C", sel("__val", "other")))
    assert(StructureCensus.duplicates(stmts) == Seq(Seq("A_in_1a2b3c4d", "B_in_9f8e7d6c"), Seq("A", "B")))
    // Each statement names two columns and reads one. Reading the other is another statement, and the same read
    // under other numbers is the same statement.
    def reads(read: String, first: String, second: String): SqlRel =
      SqlRel.Select(Seq(SqlRel.Proj(SqlExpr.Col(read))), SqlRel.AliasRel(SqlRel.Select(Seq(
        SqlRel.Proj(SqlExpr.Col("a"), first), SqlRel.Proj(SqlExpr.Col("b"), second)), SqlRel.TableRef("base")), "__l1"))
    assert(StructureCensus.duplicates(Seq(SqlStmt.Table("s.X", reads("__c1", "__c0", "__c1")),
      SqlStmt.Table("s.Y", reads("__c0", "__c0", "__c1")))).isEmpty)
    assert(StructureCensus.duplicates(Seq(SqlStmt.Table("s.X", reads("__c1", "__c0", "__c1")),
      SqlStmt.Table("s.Z", reads("__c6", "__c5", "__c6")))) == Seq(Seq("X", "Z")))
    // A column named after a query binder folds whatever its case and number: an inlined function binds `Controller`
    // and `Controller_2`, or `MR` and `MR_2`.
    assert(StructureCensus.duplicates(Seq(SqlStmt.Table("s.P", reads("__k_Controller_2", "__k_Controller_2", "__v_Controller_2")),
      SqlStmt.Table("s.Q", reads("__k_Controller_5", "__k_Controller_5", "__v_Controller_5")))) == Seq(Seq("P", "Q")))
    assert(StructureCensus.duplicates(Seq(SqlStmt.Table("s.P", reads("__k_MR", "__k_MR", "__v_MR")),
      SqlStmt.Table("s.Q", reads("__k_MR_2", "__k_MR_2", "__v_MR_2")))) == Seq(Seq("P", "Q")))
    // Two binders' columns read in other places are other statements.
    assert(StructureCensus.duplicates(Seq(SqlStmt.Table("s.P", reads("__k_MR", "__k_MR", "__v_MR")),
      SqlStmt.Table("s.Q", reads("__v_MR_2", "__k_MR_2", "__v_MR_2")))).isEmpty)
  }

  test("a regular expression call is counted, and a Split's split at its quoted separator is not (EMIT-SQL-NO-REGEX)") {
    import com.databricks.cql.transpiler.emit.SqlRel
    def stmt(e: SqlExpr): SqlStmt = SqlStmt.Table("s.T", SqlRel.Select(Seq(SqlRel.Proj(e, "x")), SqlRel.TableRef("base")))
    val col = SqlExpr.Col("c")
    val split = SqlExpr.Call("split", Seq(col, SqlExpr.str(java.util.regex.Pattern.quote("/"))))
    val census = StructureCensus.of(Seq(stmt(split)))
    assert(census.regexCalls == 0 && census.splits == 1)
    Seq(SqlExpr.Call("split", Seq(col, SqlExpr.str("/"))), SqlExpr.Call("regexp_replace", Seq(col, SqlExpr.str("a"), SqlExpr.str(""))),
      SqlExpr.Call("RLIKE", Seq(col, SqlExpr.str("a")))).foreach { e =>
      assert(StructureCensus.of(Seq(stmt(e))).regexCalls == 1, e)
    }
    // A regex call written twice through one shared node counts twice, as the SQL writes it twice.
    val shared = SqlExpr.Call("regexp_extract", Seq(col, SqlExpr.str("a"), SqlExpr.Lit("0")))
    assert(StructureCensus.of(Seq(stmt(SqlExpr.Call("concat", Seq(shared, shared))))).regexCalls == 2)
  }

  private def reportDuplicates(line: String): Unit = synchronized {
    Option(duplicatesReport.getParentFile).foreach(_.mkdirs())
    val w = new java.io.FileWriter(duplicatesReport, true)
    try w.write(line + "\n") finally w.close()
  }

  Corpus.all.foreach { e =>
    test(s"census: ${e.label.takeWhile(_ != ':')} (CONF-GATE-STRUCTURE)") {
      val c = e.mk()
      val line = try {
        val config = Differential.evalConfig(c.library)
        val optimized = Optimize.run(Differential.buildLibrary(c), config)
        val env = SqlDifferential.providerEnv(SparkConnect.session(), c, optimized, SqlEvalEnv(c.context, config))
        val lowered = RunTimeLimit.withinJvm(s"lowering ${c.library}")(Lowering.lower(optimized, env))
        val census = StructureCensus.of(lowered.script.statements)
        if (gate) assert(census.lambdas == census.folds && census.higherOrder == census.folds && census.udfCalls == 0,
          s"[${c.library}] emitted $census")
        // EMIT-SQL-NO-REGEX holds under both lowerings, so it is asserted with or without the gate.
        assert(census.regexCalls == 0, s"[${c.library}] calls a regular expression function: $census")
        // CONF-GATE-STRUCTURE: statements stored twice are reported (ARCH-OPT-EQUAL-CUTS).
        val dups = StructureCensus.duplicates(lowered.script.statements)
        if (dups.nonEmpty) reportDuplicates(s"${c.library}: " + dups.map(_.mkString(" = ")).mkString("; "))
        census.line(c.library)
      } catch {
        case u: UnsupportedNode => f"${c.library}%-40s not lowered: ${u.getMessage.take(160)}"
      }
      info(line)
      StructureCensus.append(line)
    }
  }
}

/** The counts the structure census reports for one script. */
final case class StructureCensus(stored: Int, views: Int, bytes: Long, maxStatementBytes: Long, lambdas: Int,
                                 higherOrder: Int, udfCalls: Int, folds: Int, regexCalls: Int, splits: Int) {
  def line(library: String): String =
    f"$library%-40s stored=$stored%-4d views=$views%-4d bytes=$bytes%-9d max=$maxStatementBytes%-8d " +
      f"lambdas=$lambdas%-5d hof=$higherOrder%-5d udf=$udfCalls%-5d folds=$folds%-5d regex=$regexCalls%-5d split=$splits"
}

object StructureCensus {

  /** Spark SQL's functions that take a lambda. `array_sort` counts only with a comparator. */
  private val HigherOrder = Seq("transform", "filter", "aggregate", "exists", "forall", "zip_with", "map_filter",
    "map_zip_with", "transform_keys", "transform_values", "reduce")

  def of(statements: Seq[SqlStmt]): StructureCensus = {
    val kept = statements.filterNot(_.isInstanceOf[SqlStmt.DropTable])
    val rendered = kept.map(SqlRender.render)
    val sql = rendered.mkString(";\n\n")
    def count(re: String): Int = re.r.findAllMatchIn(sql).size
    StructureCensus(
      stored = kept.count { case _: SqlStmt.CreateView => false; case _ => true },
      views = kept.count(_.isInstanceOf[SqlStmt.CreateView]),
      bytes = rendered.map(_.length.toLong).sum,
      maxStatementBytes = if (rendered.isEmpty) 0 else rendered.map(_.length.toLong).max,
      lambdas = count("->"),
      higherOrder = HigherOrder.map(fn => count(s"""\\b$fn\\(""")).sum + sortsWithComparator(sql),
      udfCalls = count("""\bcql_[a-z_]+\s*\("""),
      folds = kept.map(foldsIn).sum,
      regexCalls = kept.map(callsIn(_, isRegexCall)).sum,
      splits = kept.map(callsIn(_, isSplit)).sum)
  }

  /** EMIT-SQL-NO-REGEX: Spark SQL's functions that read a regular expression. */
  private val RegexFunctions = Set("rlike", "regexp", "regexp_like", "regexp_extract", "regexp_extract_all",
    "regexp_replace", "regexp_count", "regexp_instr", "regexp_substr", "split", "str_to_map")

  /** EMIT-SQL-NO-REGEX: the one regular expression the SQL may hold, a CQL Split's `split` at its quoted separator. */
  def isSplit(e: SqlExpr): Boolean = e match {
    case SqlExpr.Call(fn, Seq(_, SqlExpr.Lit(token))) if fn.equalsIgnoreCase("split") =>
      SqlExpr.unquote(token).exists(p => p.startsWith("\\Q") && p.endsWith("\\E"))
    case _ => false
  }

  /** EMIT-SQL-NO-REGEX: a call of a function [[RegexFunctions]] names, but a Split's [[isSplit]]. */
  def isRegexCall(e: SqlExpr): Boolean = e match {
    case SqlExpr.Call(fn, _) => RegexFunctions.contains(fn.toLowerCase) && !isSplit(e)
    case _                   => false
  }

  /** The expressions of a statement that `p` holds for, each as many times as the SQL writes it. A value the lowering
    * shares is one node read in several places, so each node's count is computed once. */
  private def callsIn(stmt: SqlStmt, p: SqlExpr => Boolean): Int = {
    val memo = new java.util.IdentityHashMap[AnyRef, Integer]()
    def count(x: Any): Int = x match {
      case e: SqlExpr =>
        val hit = memo.get(e)
        if (hit != null) hit.intValue
        else { val n = (if (p(e)) 1 else 0) + e.productIterator.map(count).sum; memo.put(e, n); n }
      case _: String      => 0
      case i: Iterable[_] => i.iterator.map(count).sum
      case q: Product     => q.productIterator.map(count).sum
      case _              => 0
    }
    count(stmt)
  }

  /** CONF-GATE-STRUCTURE: the two folds the relational lowering may write (HL7 CQL 1.5.3 Reference, Aggregate Functions),
    * each an `aggregate` over the values in list order (`sort_array(collect_list(named_struct('o', ordinal, 'v',
    * value))).v`) with a lambda of the running value and the next one:
    *  - Min and Max of Dates or DateTimes whose precision can vary: from a typed null, whose body reads only those two
    *    and holds no lambda, window, higher-order function or UDF call. Its answer depends on the order and its uncertain
    *    comparison is no total order.
    *  - Product: from one of the operand's type, whose body is exactly the running value times the next, cast to that
    *    type. Each item is one type, the operand's or for a Decimal the narrower DECIMAL(17,8). Spark SQL has no exact
    *    product aggregate.
    * Each is a leaf over scalars, so it adds no nesting and no plan growth. */
  def isFold(e: SqlExpr): Boolean = {
    import SqlExpr._
    e match {
      case Call("aggregate", Seq(Field(Call("sort_array", Seq(Call("collect_list", Seq(Struct(Seq(("o", Col(_)), ("v", _))))))), "v"),
          Cast(Lit("NULL"), _), Lambda(Seq(acc, next), body))) =>
        body.colRefs.subsetOf(Set(acc, next)) && !exprsOf(body).exists {
          case _: Lambda | _: Over     => true
          case Call(fn, _)             => HigherOrder.contains(fn) || fn.startsWith("cql_")
          case _                       => false
        }
      case Call("aggregate", Seq(Field(Call("sort_array", Seq(Call("collect_list", Seq(Struct(Seq(("o", Col(_)),
          ("v", Call("coalesce", Seq(Cast(_, t0), Cast(Lit("1"), t1)))))))))), "v"),
          Cast(Lit("1"), t), Lambda(Seq(acc, next), Cast(Infix("*", Col(a), Col(x)), t2)))) =>
        a == acc && x == next && t0 == t1 && t2 == t
      case _ => false
    }
  }

  /** The folds ([[isFold]]) of a statement, each as many times as the SQL writes it. */
  private def foldsIn(stmt: SqlStmt): Int = callsIn(stmt, isFold)

  /** Every expression node of `e`, `e` first. */
  private def exprsOf(e: SqlExpr): Iterator[SqlExpr] = Iterator(e) ++ e.productIterator.flatMap {
    case c: SqlExpr     => exprsOf(c)
    case i: Iterable[_] => i.iterator.flatMap { case c: SqlExpr => exprsOf(c); case (_, c: SqlExpr) => exprsOf(c); case _ => Iterator.empty }
    case o: Option[_]   => o.iterator.flatMap { case c: SqlExpr => exprsOf(c); case _ => Iterator.empty }
    case _              => Iterator.empty
  }

  /** The stored statements of `statements` that compute the same relation, as groups of names. Two are the same when
    * their SQL is equal once the names the emitter numbers (`__c3`, `__r0`, `__q_…`, in any case), the columns it
    * names after query binders (`__k_Controller_2`, `__v_MR`) and the schema are folded, and each statement they read
    * is read by the name of the first statement equal to it. */
  def duplicates(statements: Seq[SqlStmt]): Seq[Seq[String]] = {
    val stored = statements.collect {
      case t: SqlStmt.Table     => t.name -> t.rel
      case t: SqlStmt.TempTable => t.name -> t.rel
    }
    def bare(n: String): String = n.split('.').last
    val first = scala.collection.mutable.LinkedHashMap[String, String]()   // folded text -> first name
    val sameAs = scala.collection.mutable.HashMap[String, String]()        // name -> first equal name
    val groups = scala.collection.mutable.LinkedHashMap[String, Seq[String]]()
    stored.foreach { case (name, rel) =>
      val text = SqlRender.renderRel(rel, 0)
      val refs = """\b(?:[A-Za-z_][A-Za-z0-9_]*\.)?([A-Za-z_][A-Za-z0-9_]*)\b""".r
      val folded = refs.replaceAllIn(text, m => {
        val n = m.group(1)
        java.util.regex.Matcher.quoteReplacement(sameAs.get(n).map("S." + _).getOrElse(
          if (stored.exists(s => bare(s._1) == n)) "S." + n else m.matched))
      })
      // A numbered name, and a column named after a query binder, is renamed by the order it first appears in, so two
      // statements match only when each reads the same columns in the same places, whatever their numbers and binders.
      val order = scala.collection.mutable.LinkedHashMap[String, String]()
      val canonical = """(?i)\b(__[kv])_[a-z0-9_]+\b|\b(__[a-z_]*?[a-z])_?[0-9a-f]*\d[0-9a-f]*\b""".r.replaceAllIn(folded,
        m => order.getOrElseUpdate(m.matched, s"${Option(m.group(1)).getOrElse(m.group(2))}N${order.size}"))
      first.get(canonical) match {
        case Some(f) => sameAs(bare(name)) = f; groups(f) = groups.getOrElse(f, Seq(f)) :+ bare(name)
        case None    => first(canonical) = bare(name)
      }
    }
    groups.values.toSeq
  }

  /** The `array_sort` calls whose arguments hold a lambda: `array_sort(x)` sorts natively and is allowed. */
  private def sortsWithComparator(sql: String): Int =
    """\barray_sort\(""".r.findAllMatchIn(sql).count { m =>
      var depth = 1; var i = m.end
      while (i < sql.length && depth > 0) { sql(i) match { case '(' => depth += 1; case ')' => depth -= 1; case _ => () }; i += 1 }
      sql.substring(m.end, i).contains("->")
    }

  def append(line: String): Unit = synchronized {
    val out = new java.io.File("build", "structure-census.txt")
    Option(out.getParentFile).foreach(_.mkdirs())
    val w = new java.io.FileWriter(out, true)
    try w.write(line + "\n") finally w.close()
  }
}
