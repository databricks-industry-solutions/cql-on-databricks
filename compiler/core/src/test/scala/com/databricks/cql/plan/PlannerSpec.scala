package com.databricks.cql.plan

import com.databricks.cql.TestFixtures._
import com.databricks.cql.env.Context
import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.passes.Pipeline
import com.databricks.cql.translate.CqlToElmCli
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlNames, SqlRender}
import com.databricks.cql.transpiler.lower.{SqlEvalEnv, SqlScalarForms}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-PLAN-DAG: the planner is pure and memoized, plans each IR node once and refuses what it does not plan;
  * PlanEmit writes one view per define. */
@RunWith(classOf[JUnitRunner])
class PlannerSpec extends AnyFunSuite {

  /** The value of a define planned as one value per subject. */
  private implicit class ValueOf(d: DefinePlan) { def value: Scalar = d.asInstanceOf[ValueDefine].value }

  test("an IR node read twice is planned once and is one plan node (ARCH-PLAN-DAG)") {
    val shared = Add(int("1"), int("2"))
    val planner = new Planner(lib(edef("Twice", Multiply(shared, shared))))
    val plan = planner.library
    val Seq(ValueDefine("Twice", Scalar.Op(ScalarOp.Multiply, Seq(a, b), IntegerType))) = plan.defines
    assert(a eq b)
    assert(planner.timesPlanned.values().stream().allMatch(_.intValue == 1))
    assert(planner.timesPlanned.size == 4) // the multiply, the shared add and its two literals
  }

  test("a define read is a define value, and the reader's view joins it flat (ARCH-PLAN-DAG)") {
    val library = lib(edef("A", int("1")), edef("B", Add(ref("A"), int("1"))))
    val plan = Planner.plan(library)
    assert(plan.defines.map(_.name) == Seq("A", "B"))
    assert(plan.defines(1).value == Scalar.Op(ScalarOp.Add,
      Seq(Scalar.DefineValue("A", IntegerType), Scalar.Const(SqlExpr.Lit("1"), IntegerType)), IntegerType))
    val sql = SqlRender.render(PlanEmit.emit(plan, library, SqlEvalEnv(Context.Unfiltered), None).script)
    assert(sql.replaceAll("\\s+", " ").contains(
      "LEFT OUTER JOIN ( SELECT __subject_id, __val AS __d_A FROM A ) AS __j_A USING (__subject_id)"), sql)
    assert(sql.contains("(__d_A + 1) AS __val"), sql)
  }

  test("a null branch takes the conditional's type (ARCH-TYPE-DIRECTED-LOWER)") {
    val plan = Planner.plan(lib(edef("C", If(bool(true), NullExpr(), int("1")))))
    val Scalar.Op(ScalarOp.CaseWhen, Seq(_, nullBranch, _), IntegerType) = plan.defines.head.value
    assert(nullBranch == Scalar.Const(SqlExpr.Cast(SqlExpr.Null, "INT"), IntegerType))
  }

  test("a define of a type it does not lower yet fails, naming the define (CORE-NO-SILENT-MISLOWER)") {
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("L", ListExpr(Seq(ListExpr(Seq(ListExpr(Seq(int("1")))))))))))
    assert(e.elmType == "List")
    assert(e.getMessage.contains("define 'L'"))
  }

  private def text(v: String): Literal = Literal("{urn:hl7-org:elm-types:r1}String", Some(v))

  test("the string operators plan over String operands, and a null operand takes the type (LANG-STRING)") {
    val plan = Planner.plan(lib(
      edef("U", Upper(text("a"))),
      edef("N", Length(As(NullExpr(), "{urn:hl7-org:elm-types:r1}String", false, Nil))),
      edef("S", StartsWith(text("ab"), NullExpr()))))
    val byName = plan.defines.map(d => d.name -> d.value).toMap
    assert(Seq("U", "N", "S").map(byName(_).tpe) == Seq(StringType, IntegerType, BooleanType))
    val Scalar.Op(ScalarOp.StartsWith, Seq(_, nullPrefix), _) = byName("S")
    assert(nullPrefix == Scalar.Const(SqlExpr.Cast(SqlExpr.Null, "STRING"), StringType))
  }

  test("a value Substring reads several times is one column, one level below its reader (ARCH-PLAN-DAG)") {
    val library = lib(edef("S", Substring(text("id-123"), Add(PositionOf(text("-"), text("id-123")), int("1")), None)))
    val sql = SqlRender.render(PlanEmit.emit(Planner.plan(library), library, SqlEvalEnv(Context.Unfiltered), None).script)
    // Level 1 binds PositionOf's instr and Substring's bytes. Level 2 binds the count of the bytes and the start,
    // which reads the instr. A literal string is not bound.
    assert("encode\\('id-123'".r.findAllMatchIn(sql).size == 1, sql)
    assert(sql.contains("AS __l2"), sql)
    assert(!sql.contains("__l3"), sql)
  }

  test("Floor gives an Integer, and a Round precision that is not a literal fails, naming it (CORE-NO-SILENT-MISLOWER)") {
    val dec = Literal("{urn:hl7-org:elm-types:r1}Decimal", Some("1.5"))
    assert(Planner.plan(lib(edef("F", Floor(dec)))).defines.head.value.tpe == IntegerType)
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("R", Round(dec, Some(Add(int("1"), int("1"))))))))
    assert(e.getMessage.contains("Round precision"))
  }

  test("a query over a list is a relation, and a list define's value is its rows nested (ARCH-PLAN-DAG, LANG-QUERY)") {
    val q = Query(Seq(QuerySource("X", ListExpr(Seq(int("1"), int("2"))))), where = Some(Greater(AliasRef("X"), int("1"))),
      returnExpr = Some(Add(AliasRef("X"), int("1"))), returnDistinct = true)
    val plan = Planner.plan(lib(edef("Q", q), edef("N", Count(ref("Q")))))
    val byName = plan.defines.map(d => d.name -> d.value).toMap
    val Scalar.Reduce(Reduction.Nest, Rel.Distinct(Rel.Map(Rel.Filter(Rel.Unnest(_: Scalar.MakeList, IntegerType), "X", _),
      "X", _, IntegerType)), Nil, ListType(IntegerType)) = byName("Q")
    val Scalar.Reduce(Reduction.Count, Rel.Unnest(Scalar.DefineValue("Q", _), _), Nil, IntegerType) = byName("N")
  }

  test("a list that reads an enclosing query's binder is reduced per row of that query, joined on its keys (ARCH-PLAN-DAG)") {
    val inner = Query(Seq(QuerySource("Y", ListExpr(Seq(int("3"))))), where = Some(Equal(AliasRef("Y"), AliasRef("X"))),
      returnExpr = None)
    val outer = Query(Seq(QuerySource("X", ListExpr(Seq(int("1"))))), where = Some(Exists(inner)), returnExpr = None)
    val library = lib(edef("C", Exists(outer)))
    val Scalar.Reduce(_, Rel.Filter(_, "X", Scalar.Reduce(Reduction.Exists, correlated, Nil, _)), _, _) =
      Planner.plan(library).defines.head.value
    assert(correlated.free == Set("X"))
    val sql = sqlOf(library).replaceAll("\\s+", " ")
    // The inner rows carry the outer row's key and value, and the reduction joins back on the subject and the row.
    assert(sql.contains("__ordinal AS __k_X"), sql)
    assert(sql.contains("__val AS __v_X"), sql)
    assert(sql.contains("USING (__subject_id, __ordinal)"), sql)
  }

  test("a reduction whose frame input reads an enclosing row keeps that row's key, though it does not read it (ARCH-PLAN-DAG)") {
    // Q's rows are the elements of each X row's list, so each X row numbers its Q rows from 0 again. The reduction over Q
    // reads Q only, but its ordinal names a Q row of one X row, so it joins on that X row's key too.
    val inner = Query(Seq(QuerySource("Y", ListExpr(Seq(int("1"), int("2"))))), where = Some(Equal(AliasRef("Y"), AliasRef("Q"))),
      returnExpr = None)
    val rows = Query(Seq(QuerySource("Q", AliasRef("X"))), where = Some(Exists(inner)), returnExpr = None)
    val outer = Query(Seq(QuerySource("X", ListExpr(Seq(ListExpr(Seq(int("1"))), ListExpr(Seq(int("2"))))))),
      where = Some(Exists(rows)), returnExpr = None)
    val sql = sqlOf(lib(edef("C", Exists(outer)))).replaceAll("\\s+", " ")
    assert(sql.contains("USING (__subject_id, __k_X, __ordinal)"), sql)
    assert(!sql.contains("SELECT DISTINCT __subject_id, __ordinal AS __k_Q"), sql)
  }

  test("a reduction whose frame input reads no enclosing row drops that row's key, keeping each row once (ARCH-PLAN-DAG)") {
    // Q's rows are the same under each X row, and the where only selects them, so the lift keeps each (subject, ordinal)
    // row once, and the join is on the subject and the ordinal alone.
    val inner = Query(Seq(QuerySource("Y", ListExpr(Seq(int("1"), int("2"))))), where = Some(Equal(AliasRef("Y"), AliasRef("Q"))),
      returnExpr = None)
    val rows = Query(Seq(QuerySource("Q", ListExpr(Seq(int("1"), int("2"))))), where = Some(Equal(AliasRef("Q"), AliasRef("X"))),
      returnExpr = Some(Exists(inner)))
    val outer = Query(Seq(QuerySource("X", ListExpr(Seq(int("1"), int("2"))))), where = Some(Exists(rows)), returnExpr = None)
    val sql = sqlOf(lib(edef("C", Exists(outer)))).replaceAll("\\s+", " ")
    // The lift keeps the subject and Q's ordinal alone, each row once: a binder-named key, renamed by content in a cut.
    assert(sql.contains("SELECT DISTINCT __subject_id, __ordinal AS __k"), sql)
    assert(sql.contains("USING (__subject_id, __ordinal)"), sql)
  }

  test("a value bound by no query row in a list fails, naming it (CORE-NO-SILENT-MISLOWER)") {
    val inner = Query(Seq(QuerySource("Y", ListExpr(Seq(int("3"))))), where = Some(Equal(AliasRef("Y"), AliasRef("V"))),
      returnExpr = None)
    // `V` is bound to one value, by substitution, so the inner list reads no row binder of it.
    val outer = Query(Seq(QuerySource("V", int("1"))), where = None, returnExpr = Some(Exists(inner)))
    val Scalar.Reduce(Reduction.Exists, r, Nil, _) = Planner.plan(lib(edef("D", outer))).defines.head.value
    assert(r.free.isEmpty)
  }

  private def retrieve(t: String, dateRange: Option[Expr] = None): Retrieve =
    Retrieve(s"{http://hl7.org/fhir}$t", None, None, None, None, dateRange)

  test("a retrieve is a scan, and a list of resources is stored as its rows (DATA-RETRIEVER, ARCH-PLAN-DAG)") {
    val plan = Planner.plan(lib(edef("Encounters", retrieve("Encounter")), edef("Any", Exists(ref("Encounters")))))
    val byName = plan.defines.map(d => d.name -> d).toMap
    val RowsDefine("Encounters", Rel.Scan(_, _)) = byName("Encounters")
    val ValueDefine("Any", Scalar.Reduce(Reduction.Exists, Rel.Rows("Encounters", _), Nil, BooleanType)) = byName("Any")
  }

  test("a retrieve of a type outside the patient compartment is found by id, and any other read of it fails (LANG-REFERENCE-FOLLOW)") {
    val byId = Query(Seq(QuerySource("L", retrieve("Location"))), Some(Equal(Property(None, Some("L"), "id"), text("ward-1"))),
      None, false, Nil, None, Nil, Vector.empty)
    val Scalar.Reduce(Reduction.Exists, Rel.Follow(Rel.Scan(_, _), _), Nil, BooleanType) =
      Planner.plan(lib(edef("Ward", Exists(byId)))).defines.head.value
    val e = intercept[UnsupportedNode](sqlOf(lib(edef("All", Exists(retrieve("Location"))))))
    assert(e.getMessage.contains("belongs to no patient"), e.getMessage)
  }

  private def dateTime(parts: Int*): DateTimeExpr = DateTimeExpr(parts.map(p => int(p.toString)))
  private def date(parts: Int*): DateExpr = DateExpr(parts.map(p => int(p.toString)))
  private def interval(lo: Expr, hi: Expr, lowClosed: Boolean = true, highClosed: Boolean = true): IntervalExpr =
    IntervalExpr(Some(lo), Some(hi), lowClosed, highClosed)
  private def sqlOf(library: Library): String =
    SqlRender.render(PlanEmit.emit(Planner.plan(library), library, SqlEvalEnv(Context.Unfiltered), None).script)

  test("a retrieve with a date range is the range's `in` over the scan's rows, and the scan keeps the range (ARCH-PUSHDOWN, BIND-PREFILTER)") {
    val r = retrieve("Encounter", Some(interval(dateTime(2024, 1, 1), dateTime(2024, 12, 31))))
      .copy(dateProperty = Some("period.start"), datePointConverter = Some("ToDateTime"))
    val Scalar.Reduce(Reduction.Exists, Rel.Filter(Rel.Scan(scanned, _), "$date", _), Nil, BooleanType) =
      Planner.plan(lib(edef("E", Exists(r)))).defines.head.value
    // BIND-PREFILTER, BIND-RETRIEVE-REQUEST: the scan keeps the range and its property for the request and the coarse
    // filter; the `in` above is the exact test.
    assert(scanned.dateRange == r.dateRange && scanned.dateProperty.contains("period.start"))
    assert(scanned.datePointConverter.isEmpty)
  }

  test("a date-time literal is its time, precision and offset, and a define publishes its text (EXEC-CANON-TYPE)") {
    val library = lib(edef("D", DateTimeExpr(Seq(2024, 3, 1, 23, 30).map(p => int(p.toString)), Some(BigDecimal(-5)))))
    val Scalar.Op(ScalarOp.Stored, Seq(Scalar.Const(SqlExpr.Struct(fields), _)), DateTimeType(None)) =
      Planner.plan(library).defines.head.value
    assert(fields.map(_._1) == Seq("ts", "p", "off"))
    assert(fields(1)._2 == SqlExpr.Lit("4") && fields(2)._2 == SqlExpr.Lit("-300"))
    val sql = sqlOf(library)
    // The published text is moved to the evaluation offset, as the value has an offset.
    assert(sql.contains("timestampadd(MINUTE"), sql)
    assert(sql.contains("CAST('2024-03-01T23:30:00.000' AS TIMESTAMP_NTZ)"), sql)
  }

  test("a named precision below hour compares each value's own time, a plain comparison moves an offset (LANG-INTERVAL-PRECISION)") {
    val west = DateTimeExpr(Seq(2024, 3, 1, 23, 30).map(p => int(p.toString)), Some(BigDecimal(-5)))
    val utc  = DateTimeExpr(Seq(2024, 3, 2, 1, 0).map(p => int(p.toString)), Some(BigDecimal(0)))
    val sameDay = sqlOf(lib(edef("S", SameAs(west, utc, Some("Day")))))
    assert(!sameDay.contains("timestampadd(MINUTE"), sameDay)
    val before = sqlOf(lib(edef("B", Less(west, utc))))
    assert(before.contains("timestampadd(MINUTE"), before)
  }

  test("the evaluation offset is the run's, a literal in minutes, never the session time zone's (LANG-EVALUATION-OFFSET)") {
    val west = DateTimeExpr(Seq(2024, 3, 1, 23, 30).map(p => int(p.toString)), Some(BigDecimal(-5)))
    val library = lib(edef("D", west), edef("B", Less(west, DateTimeExpr(Seq(2024, 3, 2).map(p => int(p.toString)), None))))
    def sqlAt(offset: String) = SqlRender.render(PlanEmit.emit(Planner.plan(library), library,
      SqlEvalEnv(Context.Unfiltered, com.databricks.cql.env.Config.resolve(Map("evaluation.offset" -> offset))), None).script)
    val (utc, kolkata) = (sqlAt("+00:00"), sqlAt("+05:30"))
    assert(utc.contains("timestampadd(MINUTE, (0 - "), utc)
    assert(kolkata.contains("timestampadd(MINUTE, (330 - "), kolkata)
    Seq(utc, kolkata).foreach(sql => assert(!sql.contains("current_timestamp") && !sql.contains("date_format"), sql))
  }

  test("an open bound is closed at its successor, a closed null bound is the type's maximum, an open one unknown (LANG-INTERVAL)") {
    val plan = Planner.plan(lib(edef("I", interval(int("1"), int("10"), lowClosed = false))))
    // A library that reads no interval's low or high holds only the bounds as they count.
    val Scalar.Op(ScalarOp.MakeInterval, Seq(Scalar.Op(ScalarOp.Successor, _, IntegerType), _), _) = plan.defines.head.value
    val nullHigh = Some(As(NullExpr(), "{urn:hl7-org:elm-types:r1}Integer", false, Nil))
    // HL7 CQL 1.5.3 Reference, Interval Operators, End: a closed null high is the maximum Integer.
    val closed = sqlOf(lib(edef("G", Greater(End(IntervalExpr(Some(int("1")), nullHigh, lowClosed = true,
      highClosed = true)), int("5")))))
    assert(closed.contains("coalesce(CAST(NULL AS INT), CAST(2147483647 AS INT))"), closed)
    // An open null high is unknown: it stays null, and a comparison with it is null.
    val open = sqlOf(lib(edef("H", Greater(End(IntervalExpr(Some(int("1")), nullHigh, lowClosed = true,
      highClosed = false)), int("5")))))
    assert(!open.contains("2147483647") && !open.contains("IS NULL THEN true"), open)
  }

  test("a date moves by a calendar quantity, and another unit fails, naming it (LANG-INTERVAL, CORE-NO-SILENT-MISLOWER)") {
    val Scalar.Op(ScalarOp.AddCalendar("month", false), _, DateType(None)) =
      Planner.plan(lib(edef("M", Add(date(2024, 1, 31), QuantityExpr(BigDecimal(1), Some("month")))))).defines.head
        .value.asInstanceOf[Scalar.Op].args.head
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("G", Add(date(2024, 1, 31), QuantityExpr(BigDecimal(1), Some("g")))))))
    assert(e.getMessage.contains("date arithmetic in the unit 'g'"), e.getMessage)
  }

  private val dateTimeType = "{urn:hl7-org:elm-types:r1}DateTime"
  private def performedOf(alias: String): Property = Property(None, Some(alias), "performed")
  private def procedures(where: Expr, ret: Option[Expr] = None): Query =
    Query(Seq(QuerySource("P", retrieve("Procedure"))), Some(where), ret, false, Nil, None, Nil, Vector.empty)

  test("`is` and `as` over a FHIR choice read its typed slot, and a type it has no slot for is false (LANG-CHOICE-MODEL)") {
    val isDate = Planner.plan(lib(edef("D", Exists(procedures(Is(performedOf("P"), dateTimeType)))))).defines.head.value
    val Scalar.Reduce(_, Rel.Filter(_, _, Scalar.Op(ScalarOp.Not, Seq(Scalar.Op(ScalarOp.IsNull,
      Seq(Scalar.Op(ScalarOp.Field("performedDateTime"), _, _)), _)), _)), _, _) = isDate
    val isText = Planner.plan(lib(edef("S", Exists(procedures(Is(performedOf("P"), "{urn:hl7-org:elm-types:r1}Boolean"))))))
      .defines.head.value
    val Scalar.Reduce(_, Rel.Filter(_, _, Scalar.Const(SqlExpr.Lit("false"), BooleanType)), _, _) = isText
  }

  test("a choice a conditional builds answers `is` and `as` branch by branch (LANG-CHOICE)") {
    val built = If(Is(performedOf("P"), dateTimeType),
      As(As(performedOf("P"), dateTimeType, false), "", false, Seq(dateTimeType, "Interval<" + dateTimeType + ">")),
      NullExpr())
    val plan = Planner.plan(lib(edef("B", Exists(procedures(Is(built, dateTimeType))))))
    val Scalar.Reduce(_, Rel.Filter(_, _, Scalar.Op(ScalarOp.CaseWhen, Seq(_, Scalar.Op(ScalarOp.Not, _, _),
      Scalar.Const(SqlExpr.Lit("false"), _)), BooleanType)), _, _) = plan.defines.head.value
  }

  test("a filter reads its predicate as a generated value of a column below it, so Spark does not copy columns into it (ARCH-PLAN-DAG)") {
    val sql = sqlOf(lib(edef("W", Exists(Query(Seq(QuerySource("X", ListExpr(Seq(int("1"), int("2"))))),
      Some(Greater(AliasRef("X"), int("1"))), None, false, Nil, None, Nil, Vector.empty)))))
    // The predicate is a column of a select below the generator, which reads that one column: Spark 4.1 loses a column
    // above a generator that reads two fields of one struct beside another column.
    assert(sql.contains("(__val > 1) AS __pred"), sql)
    assert(sql.contains("LATERAL VIEW explode(array(__pred)) __k AS __keep"), sql)
    assert(sql.contains("WHERE __keep"), sql)
  }

  test("a tuple is a struct of its elements, and a query of two sources joins them into tuples (LANG-QUERY-MULTISOURCE)") {
    val tuple = TupleExpr(Seq(TupleElement("a", int("1")), TupleElement("b", text("x"))))
    val Scalar.Op(ScalarOp.MakeTuple(Seq("a", "b")), _, TupleType(Seq("a" -> IntegerType, "b" -> StringType))) =
      Planner.plan(lib(edef("T", tuple))).defines.head.value
    val two = Query(Seq(QuerySource("A", ListExpr(Seq(int("1"), int("2")))), QuerySource("B", ListExpr(Seq(int("3"))))),
      Some(Less(AliasRef("A"), AliasRef("B"))), None, false, Nil, None, Nil, Vector.empty)
    val Scalar.Reduce(Reduction.Count, Rel.Filter(Rel.Product(Seq(("A", _), ("B", _)), _), _, _), Nil, _) =
      Planner.plan(lib(edef("C", Count(two)))).defines.head.value
  }

  test("a System.Code is its struct, equal by its elements, and in a list by that equality with nulls equal (LANG-TERMINOLOGY)") {
    val a = CodeValue("http://example.org/cs", "a", Some("A"), None)
    val b = CodeValue("http://example.org/cs", "b", None, None)
    val Scalar.Reduce(Reduction.Contains, Rel.Unnest(_, NamedType("Code")), Seq(Scalar.Const(_, NamedType("Code"))), _) =
      Planner.plan(lib(edef("In", In(a, ListExpr(Seq(a, b)))))).defines.head.value
    val sql = sqlOf(lib(edef("Eq", Equal(a, b)), edef("In", In(a, ListExpr(Seq(a, b))))))
    // Equal is null when an element has a value on one side only, so `=` of the structs is not used.
    assert(sql.contains("version IS NULL"), sql)
    assert(sql.contains("'userSelected', CAST(NULL AS BOOLEAN)"), sql)
  }

  test("a union of lists of tuples is distinct by each element, a date by its instant and precision (LANG-LIST)") {
    def tuple(d: Int) = TupleExpr(Seq(TupleElement("kind", text("stay")), TupleElement("at", date(2026, 3, d))))
    val u = Union(ListExpr(Seq(tuple(1), tuple(2))), ListExpr(Seq(tuple(2))))
    val Scalar.Reduce(_, Rel.Distinct(Rel.Concat(_, _, TupleType(Seq("kind" -> StringType, "at" -> _)))), _, _) =
      Planner.plan(lib(edef("U", Count(u)))).defines.head.value
    val sql = sqlOf(lib(edef("U", u)))
    // The group key is each element, the date as its instant and precision, and the first of equal tuples is kept.
    assert(sql.contains("GROUP BY"), sql)
    assert(sql.contains("__val.kind"), sql)
    assert(sql.contains("least(__val.at.p, 5)"), sql)
    assert(sql.contains("min_by(__val, __ordinal)"), sql)
  }

  test("a define the policy stores is a table its readers and the result read by its stored name (DATA-MATERIALIZE-STORAGE)") {
    import com.databricks.cql.env.Config
    val config = Config.defaults.copy(materializeAs = Config.MaterializeAs.Table, materializeSchema = Some("s"),
      materializeMode = Config.MaterializeMode.All)
    val library = lib(edef("A", int("1")), edef("B", Add(ref("A"), int("1"))))
    val lowered = PlanEmit.emit(Planner.plan(library), library, SqlEvalEnv(Context.Unfiltered, config), None)
    assert(lowered.storedObjects == Map("A" -> "s.A", "B" -> "s.B"))
    assert(lowered.materializedDefines == Set("A", "B"))
    assert(lowered.script.target == "s.B")
    val sql = SqlRender.render(lowered.script)
    assert(sql.contains("FROM s.A"), sql)
  }

  test("a value read twice in one statement is one column, so its SQL is written once (ARCH-PLAN-DAG)") {
    val shared = Add(Multiply(int("6"), int("7")), int("1"))
    val sql = sqlOf(lib(edef("S", If(Greater(shared, int("3")), shared, int("0")))))
    assert(sql.split("\\(6 \\* 7\\)", -1).length == 2, sql)
  }

  test("each plan node is written once per statement, so a DAG whose tree is exponential emits in linear time (ARCH-PLAN-DAG)") {
    // 60 levels, each adding the level below to itself: the tree has 2^60 paths, the DAG 61 nodes. The planner's
    // define order visits each node once too (`Schedule.order`).
    val top = (1 to 60).foldLeft(int("1"): Expr)((e, _) => Add(e, e))
    val t0 = System.nanoTime()
    val sql = sqlOf(lib(edef("D", top)))
    assert((System.nanoTime() - t0) / 1000000L < 10000L)
    assert(sql.split("\\(1 \\+ 1\\)", -1).length == 2, sql)
    assert(sql.contains("AS __l59") && !sql.contains("__l60"), sql)
  }

  test("a return over a where of the same binder is one frame, so a value both read is written once (ARCH-STMT-CUT)") {
    // Two IR nodes of one value, as two calls of one function on the row give.
    def times7 = Multiply(AliasRef("X"), int("7"))
    val q = Query(Seq(QuerySource("X", ListExpr(Seq(int("1"), int("2"))))), where = Some(Greater(times7, int("5"))),
      returnExpr = Some(times7))
    val sql = sqlOf(lib(edef("Q", q)))
    assert("""\* 7\)""".r.findAllMatchIn(sql).size == 1, sql)
  }

  test("a correlated reduction in a return over a where reads only the rows the where keeps (ARCH-STMT-CUT)") {
    val items = ListExpr(Seq(int("1"), int("2"), int("3")))
    val inner = Query(Seq(QuerySource("Y", items)), where = Some(Greater(AliasRef("Y"), AliasRef("X"))), returnExpr = None)
    val q = Query(Seq(QuerySource("X", items)), where = Some(Greater(AliasRef("X"), int("1"))),
      returnExpr = Some(Count(inner)))
    val sql = sqlOf(lib(edef("Q", q)))
    // The reduction is joined in the frame over the kept rows (its names carry that frame's tag), and the rows it is
    // keyed by are those rows: the common table expression it reads holds the where's filter.
    assert(sql.contains("__rjk0"), sql)
    val input = "__q_[0-9a-f]{8}".r.findFirstIn(sql).getOrElse(fail(sql))
    val cte = sql.substring(sql.indexOf(s"$input AS ("), sql.indexOf(s"FROM $input AS __i"))
    assert(cte.contains("WHERE __keep"), sql)
  }

  test("collapse is gaps and islands over a window ordered by start, with no lambda (EVAL-COLLAPSE-ISLANDS)") {
    val list = ListExpr(Seq(interval(int("1"), int("5")), interval(int("3"), int("8")), interval(int("10"), int("12"))))
    val sql = sqlOf(lib(edef("C", Collapse(list, NullExpr()))))
    assert(!sql.contains("->"), sql)
    // The latest end before each interval, from a running max, then a running count of the islands started.
    assert(sql.contains("lag(__run, 1) OVER"), sql)
    assert(sql.contains("AS __isl"), sql)
    assert(sql.contains("GROUP BY"), sql)
  }

  test("collapse reads its input once, and filters a value it makes through a generator (EVAL-COLLAPSE-ISLANDS, ARCH-STMT-CUT)") {
    val list = ListExpr(Seq(interval(int("1"), int("5")), interval(int("3"), int("8"))))
    val sql = sqlOf(lib(edef("C", Collapse(list, NullExpr()))))
    // An interval with an unknown bound is in a window partition of its own, so no second read is unioned in.
    assert(!sql.contains("UNION ALL"), sql)
    assert(sql.contains("AS __unk"), sql)
    // Spark pushes a WHERE on a made value down through the projections that make it, copying their expressions.
    assert(!sql.contains("WHERE __val IS NOT NULL"), sql)
    assert(!sql.contains("WHERE (__lo IS NOT NULL"), sql)
  }

  test("with and without are an exists and a not exists per row of the query (LANG-QUERY-WITH)") {
    val q = Query(Seq(QuerySource("E", retrieve("Encounter"))), None, None, false, Nil, None,
      Seq(RelationshipClause("C", retrieve("Condition"), Equal(Property(None, Some("C"), "id"), Property(None, Some("E"), "id")), negated = false),
        RelationshipClause("P", retrieve("Procedure"), bool(true), negated = true)), Vector.empty)
    val Scalar.Reduce(_, Rel.Filter(_, "E", Scalar.Op(ScalarOp.And, Seq(
      Scalar.Reduce(Reduction.Exists, Rel.Filter(_, "C", _), _, _),
      Scalar.Op(ScalarOp.Not, Seq(Scalar.Reduce(Reduction.Exists, Rel.Filter(_, "P", _), _, _)), _)), _)), _, _) =
      Planner.plan(lib(edef("W", Exists(q)))).defines.head.value
  }

  test("a query over one value with a with clause is the value when the exists holds, else null (LANG-QUERY-WITH)") {
    val one = Query(Seq(QuerySource("F", First(retrieve("Encounter")))), None, Some(Property(None, Some("F"), "id")), false,
      Nil, None, Seq(RelationshipClause("C", retrieve("Condition"),
        Equal(Property(None, Some("C"), "id"), Property(None, Some("F"), "id")), negated = false)), Vector.empty)
    // The first encounter may be null, which gives null too.
    val Scalar.Op(ScalarOp.CaseWhen, Seq(Scalar.Op(ScalarOp.And, Seq(Scalar.Op(ScalarOp.Not, _, _),
      Scalar.Reduce(Reduction.Exists, Rel.Filter(_, "C", _), _, _)), _), _, _), _) =
      Planner.plan(lib(edef("W", one))).defines.head.value
  }

  test("a union of two resource types is one relation of a tagged struct, read per member (LANG-CHOICE-RESOURCE)") {
    val choice = TypeSpecifier.ChoiceOf(Seq(TypeSpecifier.Named("{http://hl7.org/fhir}Encounter"),
      TypeSpecifier.Named("{http://hl7.org/fhir}Condition")))
    def asChoice(e: Expr): Expr = {
      val a = As(e, "", false, Nil)
      a.elmResultType = Some(TypeSpecifier.ListOf(choice))
      a
    }
    val union = Union(asChoice(retrieve("Encounter")), asChoice(retrieve("Condition")))
    union.elmResultType = Some(TypeSpecifier.ListOf(choice))
    val isEncounter = Is(AliasRef("X"), "{http://hl7.org/fhir}Encounter")
    val ids = Query(Seq(QuerySource("X", ref("Both"))), None, Some(Property(None, Some("X"), "id")), false, Nil, None,
      Nil, Vector.empty)
    val library = lib(edef("Both", union), edef("Ids", ids),
      edef("Encounters", Count(Query(Seq(QuerySource("X", ref("Both"))), Some(isEncounter), None, false, Nil, None, Nil,
        Vector.empty))))
    val plan = Planner.plan(library)
    val byName = plan.defines.map(d => d.name -> d).toMap
    val RowsDefine(_, Rel.Distinct(Rel.Concat(Rel.Map(_, _, Scalar.Op(ScalarOp.ToChoice(members), _, _), _), _, _))) =
      byName("Both")
    assert(members == Seq(NamedType("Condition"), NamedType("Encounter")))
    // `X.id` reads each member's id where the value is that member, and `X is Encounter` reads the tag.
    val Scalar.Reduce(Reduction.Nest, Rel.Map(Rel.Rows("Both", _), "X", Scalar.Op(ScalarOp.CaseWhen, Seq(
      Scalar.Op(ScalarOp.Equal, Seq(Scalar.Op(ScalarOp.Field("__choice"), _, _), Scalar.Const(SqlExpr.Lit("'FHIR.Condition'"), _)), _),
      _, _, _, _), StringType), _), _, _) = byName("Ids").value
    val Scalar.Reduce(Reduction.Count, Rel.Filter(_, "X", Scalar.Op(ScalarOp.Coalesce, Seq(
      Scalar.Op(ScalarOp.Equal, Seq(_, Scalar.Const(SqlExpr.Lit("'FHIR.Encounter'"), _)), _), _), _)), _, _) =
      byName("Encounters").value
  }

  test("a conditional over lists is its branches' rows, each kept where it is the branch taken, and null with a null branch (ARCH-COND-UNION, ARCH-LIST-NULL-SIDECAR)") {
    val ints = ListExpr(Seq(int("1"), int("2")))
    val noInts = As(NullExpr(), "", false, Nil)
    noInts.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")))
    val plan = Planner.plan(lib(edef("C", If(bool(true), ints, noInts)), edef("N", IsNull(ref("C")))))
    val byName = plan.defines.map(d => d.name -> d).toMap
    val Scalar.Op(ScalarOp.CaseWhen, Seq(Scalar.Op(ScalarOp.IsNull, Seq(Scalar.Op(ScalarOp.CaseWhen, _, _)), _), _,
      Scalar.Reduce(Reduction.Nest, Rel.Concat(Rel.Filter(_, "$branch", Scalar.Op(ScalarOp.IsTrue, _, _)),
        Rel.Filter(_, "$branch", Scalar.Op(ScalarOp.Not, _, _)), IntegerType), _, _)), _) = byName("C").value
    val Scalar.Op(ScalarOp.IsNull, Seq(Scalar.DefineValue("C", _)), BooleanType) = byName("N").value
  }

  test("a query over one row that returns a list is that list, a list let is its rows, and an untyped list property takes the FHIR model's type (LANG-QUERY, LANG-QUERY-LET)") {
    // `E V let A: V.diagnosis return A`, the body of a fluent function on a row. The translator types no part of it.
    val body = Query(Seq(QuerySource("V", AliasRef("E"))), None, Some(QueryLetRef("A")), false, Nil, None, Nil,
      Vector(LetClause("A", Property(None, Some("V"), "diagnosis"))))
    body.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{http://hl7.org/fhir}Encounter.Diagnosis")))
    val q = Query(Seq(QuerySource("E", retrieve("Encounter"))), Some(Exists(body)), None, false, Nil, None, Nil, Vector.empty)
    val Scalar.Reduce(Reduction.Exists, Rel.Filter(_, "E", Scalar.Reduce(Reduction.Exists, rows, Nil, _)), _, _) =
      Planner.plan(lib(edef("D", Exists(q)))).defines.head.value
    val Rel.Unnest(Scalar.Op(ScalarOp.Field("diagnosis"), Seq(Scalar.Element("E", _)), ListType(_)), _) = rows
  }

  test("a choice as a Concept reads its CodeableConcept slot (LANG-CHOICE-MODEL, LANG-TERMINOLOGY)") {
    val concept = As(Property(None, Some("O"), "value"), "{urn:hl7-org:elm-types:r1}Concept", false, Nil)
    concept.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Concept"))
    val q = Query(Seq(QuerySource("O", retrieve("Observation"))), Some(Not(IsNull(concept))), None, false, Nil, None,
      Nil, Vector.empty)
    val plan = Planner.plan(lib(edef("D", Exists(q)))).defines.head.value.toString
    assert(plan.contains("valueCodeableConcept"), plan)
  }

  test("flatten of a null list, and a query over a null value, give null (List Operators, Flatten; LANG-QUERY)") {
    val noLists = As(NullExpr(), "", false, Nil)
    noLists.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer"))))
    val flat = Flatten(noLists)
    flat.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")))
    val one = Query(Seq(QuerySource("X", If(bool(true), int("1"), NullExpr()))), None, Some(Add(AliasRef("X"), int("1"))),
      false, Nil, None, Nil, Vector.empty)
    val byName = Planner.plan(lib(edef("F", flat), edef("Q", one))).defines.map(d => d.name -> d.value).toMap
    val Scalar.Op(ScalarOp.CaseWhen, Seq(Scalar.Op(ScalarOp.IsNull, _, _), _, _), _) = byName("F")
    val Scalar.Op(ScalarOp.CaseWhen, Seq(Scalar.Op(ScalarOp.Not, Seq(Scalar.Op(ScalarOp.IsNull, _, _)), _), _, _), _) =
      byName("Q")
  }

  test("a System.Code equivalent to a concept is the concept of its one code (LANG-TERMINOLOGY)") {
    val library = lib(edef("E", Equivalent(CodeValue("http://example.org/cs", "a", None, None),
      ConceptValue(Seq("http://example.org/cs" -> "a")))))
    val Scalar.Op(ScalarOp.ConceptHas(_), Seq(Scalar.Op(ScalarOp.MakeTuple(Seq("coding")), _, _)), BooleanType) =
      Planner.plan(library).defines.head.value
    val sql = sqlOf(library)
    assert(sql.contains("named_struct('coding', array("), sql)
  }

  test("a query over a null list is null where the list is a value, as a tuple element (LANG-QUERY, ARCH-LIST-NULL-SIDECAR)") {
    val noInts = As(NullExpr(), "", false, Nil)
    noInts.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")))
    val q = Query(Seq(QuerySource("X", noInts)), None, Some(Add(AliasRef("X"), int("1"))), false, Nil, None, Nil,
      Vector.empty)
    q.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")))
    val Scalar.Op(ScalarOp.MakeTuple(Seq("xs")), Seq(Scalar.Op(ScalarOp.CaseWhen,
      Seq(Scalar.Op(ScalarOp.IsNull, _, _), _, Scalar.Reduce(Reduction.Nest, _, _, _)), _)), _) =
      Planner.plan(lib(edef("T", TupleExpr(Seq(TupleElement("xs", q)))))).defines.head.value
  }

  test("low and high are an interval's bounds as given, start of and end of its bounds as they count (LANG-INTERVAL)") {
    val nullHigh = Some(As(NullExpr(), "{urn:hl7-org:elm-types:r1}Integer", false, Nil))
    def iv = IntervalExpr(Some(int("1")), nullHigh, lowClosed = true, highClosed = true)
    // HL7 CQL 1.5.3 Reference, Interval Operators: a closed null high is null as given and the maximum as it counts.
    val Scalar.Op(ScalarOp.IsNull, Seq(Scalar.Op(ScalarOp.Field("high"), _, IntegerType)), _) =
      Planner.plan(lib(edef("H", IsNull(Property(Some(iv), None, "high"))))).defines.head.value
    val withEnd = Planner.plan(lib(edef("H", IsNull(Property(Some(iv), None, "high"))), edef("E", End(iv))))
    assert(withEnd.intervals.asGiven)
    // The end of an interval built in place is the high bound it was built with as it counts: the maximum for a null.
    val Scalar.Op(ScalarOp.Coalesce, Seq(_, Scalar.Const(SqlExpr.Cast(SqlExpr.Lit("2147483647"), "INT"), _)), IntegerType) =
      withEnd.defines.find(_.name == "E").get.value
    // A library that reads no low or high holds only the bounds as they count.
    assert(!Planner.plan(lib(edef("E", End(iv)))).intervals.asGiven)
    // A define publishes an interval as its bounds as they count, so one read back has no bounds as given.
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("I", iv), edef("J", IsNull(Property(Some(ref("I")), None, "high"))))))
    assert(e.getMessage.contains("read from a stored define"), e.getMessage)
  }

  test("expand of a list of Integer intervals is the unit intervals of their points, once each and in order (LANG-INTERVAL)") {
    val ivs = ListExpr(Seq(interval(int("1"), int("3")), interval(int("2"), int("3"))))
    val library = lib(edef("U", Expand(ivs, NullExpr())))
    val Scalar.Reduce(Reduction.Nest, Rel.Map(Rel.Sort(Rel.Distinct(Rel.Flatten(_, IntegerType)), _, _), _, _,
      IntervalType(IntegerType)), _, _) = Planner.plan(library).defines.head.value
    val sql = sqlOf(library)
    assert(sql.contains("sequence(") && sql.contains("raise_error("), sql)
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("P", Expand(ivs, QuantityExpr(BigDecimal(2), None))))))
    assert(e.getMessage.contains("per other than 1"), e.getMessage)
  }

  test("a choice of plain values is a tagged struct, read by is and as, and a conditional that builds one publishes it (EMIT-SQL-FLAT-CHOICE)") {
    val choice = TypeSpecifier.ChoiceOf(Seq(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer"),
      TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}String")))
    val mixed = ListExpr(Seq(int("1"), text("a")))
    mixed.elmResultType = Some(TypeSpecifier.ListOf(choice))
    val isInt = Is(AliasRef("M"), "{urn:hl7-org:elm-types:r1}Integer")
    val asInt = As(AliasRef("M"), "{urn:hl7-org:elm-types:r1}Integer", false, Nil)
    asInt.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer"))
    val ints = Query(Seq(QuerySource("M", mixed)), Some(isInt), Some(asInt), false, Nil, None, Nil, Vector.empty)
    val het = If(bool(true), int("1"), text("x"))
    het.elmResultType = Some(choice)
    val sql = sqlOf(lib(edef("Ints", ints), edef("Het", het)))
    assert(sql.contains("named_struct('__choice', 'Integer', 'asInteger', 1, 'asString', CAST(NULL AS STRING))"), sql)
    assert(sql.contains("__choice = 'Integer'"), sql)
    assert(sql.contains(".asInteger"), sql)
    assert(sql.contains("ELSE 'String'") && !sql.contains("END.asInteger"), sql)
  }

  test("a list the translator types List<Any> whose elements are of two plain types is a list of their choice, which its readers read (LANG-CHOICE)") {
    val mixed = ListExpr(Seq(int("1"), text("a")))
    mixed.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Any")))
    val read = ref("Mixed")
    read.elmResultType = mixed.elmResultType
    val q = Query(Seq(QuerySource("M", read)), Some(Is(AliasRef("M"), "{urn:hl7-org:elm-types:r1}Integer")), None, false,
      Nil, None, Nil, Vector.empty)
    val byName = Planner.plan(lib(edef("Mixed", mixed), edef("Ints", Count(q)))).defines.map(d => d.name -> d.value).toMap
    val Scalar.MakeList(Seq(Scalar.Op(ScalarOp.ToChoice(_), _, _), _), ListType(ChoiceType(_))) = byName("Mixed")
    val Scalar.Reduce(Reduction.Count, Rel.Filter(Rel.Unnest(Scalar.DefineValue("Mixed", ListType(ChoiceType(_))), _), "M",
      Scalar.Op(ScalarOp.Coalesce, _, _)), _, _) = byName("Ints")
  }

  test("is a FHIR type that binds a primitive to a value set is false, and as it is null (TYPE-FHIR-MODEL)") {
    val status = Property(None, Some("E"), "status")
    val asStatus = As(status, "{http://hl7.org/fhir}EncounterStatus", false, Nil)
    asStatus.elmResultType = Some(TypeSpecifier.Named("{http://hl7.org/fhir}EncounterStatus"))
    val q = Query(Seq(QuerySource("E", retrieve("Encounter"))), Some(Is(status, "{http://hl7.org/fhir}EncounterStatus")),
      Some(asStatus), false, Nil, None, Nil, Vector.empty)
    val Scalar.Reduce(_, Rel.Map(Rel.Filter(_, "E", Scalar.Const(SqlExpr.Lit("false"), BooleanType)), "E",
      Scalar.Const(_, _), _), _, _) = Planner.plan(lib(edef("S", First(q)))).defines.head.value
  }

  test("a reduction of the elements of an array value is an array function of it, with no rows joined back (ARCH-PLAN-DAG)") {
    val values = ListExpr(Seq(int("1"), NullExpr(), int("3")))
    values.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")))
    val defs = Seq(edef("C", Count(values)), edef("E", Exists(values)), edef("F", First(values)), edef("L", Last(values)),
      edef("I", Indexer(values, int("5"))), edef("S", SingletonFrom(values)), edef("N", In(NullExpr(), values)))
    val sql = sqlOf(lib(defs: _*))
    assert(!sql.contains("posexplode") && !sql.contains("JOIN"), sql)
    assert(sql.contains("size(array_compact(") && sql.contains("get(") && sql.contains("array_contains("), sql)
  }

  test("a level of bound values lists by name only the columns still read above it, never *, so its text is what it passes on (ARCH-PLAN-DAG)") {
    // Each let reads the one before it twice, so each is a bound column one level above the last.
    val lets = (1 to 3).map { k =>
      val prev: Expr = if (k == 1) AliasRef("X") else QueryLetRef(s"L${k - 1}")
      LetClause(s"L$k", If(Greater(prev, int("100")), Subtract(prev, int("100")), Add(prev, int("1"))))
    }
    val q = Query(Seq(QuerySource("X", ListExpr(Seq(int("1"), int("2"))))), Some(Greater(QueryLetRef("L3"), int("3"))),
      None, false, Nil, None, Nil, lets.toVector)
    val sql = sqlOf(lib(edef("R", Count(q)))).replaceAll("\\s+", " ")
    assert(!sql.contains("SELECT *, CASE"), sql)
    // The level that computes L2 reads L1 below it and passes on only the row's columns.
    assert(sql.contains("SELECT __subject_id, __ordinal, __val, CASE WHEN (__c0 > 100)"), sql)
  }

  test("Product and Max of dates of varying precision are left folds over the values in list order (LANG-AGGREGATE-FUNCTIONS)") {
    val decimals = ListExpr(Seq(Literal("{urn:hl7-org:elm-types:r1}Decimal", Some("1.5")), Literal("{urn:hl7-org:elm-types:r1}Decimal", Some("2.0"))))
    val dates = ListExpr(Seq(date(2012), date(2012, 5, 1)))
    val product = AggregateFunction(AggregateOp.Product, decimals)
    product.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Decimal"))
    val sql = sqlOf(lib(edef("P", product), edef("M", AggregateFunction(AggregateOp.Max, dates))))
    // The exact product is a left fold in the Decimal type from one, a null item a factor of one, and null when no value
    // is left (CONF-GATE-STRUCTURE). An item is a DECIMAL(17,8), so the running value times it keeps 8 places, and an
    // item of 10^9 or more raises an error before that cast, whether or not ANSI mode would fail the cast.
    assert(sql.contains("aggregate(sort_array(collect_list(named_struct('o', __ordinal, 'v', coalesce(CAST(CASE WHEN " +
      "(abs(__val) >= 1000000000) THEN raise_error('Product of a Decimal of 10^9 or more: its exact form holds a value " +
      "under 10^9') ELSE __val END AS DECIMAL(17,8)), CAST(1 AS DECIMAL(17,8)))))).v, CAST(1 AS DECIMAL(28,8)), " +
      "(__acc, __x) -> CAST((__acc * __x) AS DECIMAL(28,8)))"), sql)
    assert(!sql.contains("exp("), sql)
    // Max of dates whose precision varies is CQF's left fold over the values in list order, a leaf over the running
    // value and the next (CONF-GATE-STRUCTURE).
    assert(sql.contains("aggregate(sort_array(collect_list(named_struct('o', __ordinal, 'v', __val))).v, CAST(NULL AS"), sql)
    assert("->".r.findAllMatchIn(sql).size == 2 && !sql.contains("AS __mm"), sql)
    // A Time keeps the greatest by instant, and fails on an uncertain order.
    val times = ListExpr(Seq(time(10), time(10, 30)))
    val timeSql = sqlOf(lib(edef("T", AggregateFunction(AggregateOp.Max, times))))
    assert(!timeSql.contains("aggregate(") && timeSql.contains("AS __mm") && timeSql.contains("max_by("), timeSql)
  }

  test("a conditional that gives a list of one type or of another is a list of the choice of their elements (LANG-CHOICE)") {
    val het = If(bool(true), retrieve("Encounter"), retrieve("Condition"))
    het.elmResultType = Some(TypeSpecifier.ChoiceOf(Seq(
      TypeSpecifier.ListOf(TypeSpecifier.Named("{http://hl7.org/fhir}Encounter")),
      TypeSpecifier.ListOf(TypeSpecifier.Named("{http://hl7.org/fhir}Condition")))))
    val RowsDefine(_, Rel.Concat(Rel.Filter(Rel.Map(_, _, Scalar.Op(ScalarOp.ToChoice(members), _, _), _), "$branch", _), _, _)) =
      Planner.plan(lib(edef("H", het))).defines.head
    assert(members == Seq(NamedType("Condition"), NamedType("Encounter")))
  }

  test("a running-sum aggregate is its start plus the sum of its step, null when a step is null, and any other fold is a recursive fold (LANG-QUERY-AGGREGATE)") {
    val items = ListExpr(Seq(int("1"), int("2")))
    def fold(body: Expr) = Query(Seq(QuerySource("N", items)), None, None, false, Nil,
      Some(AggregateClause("R", int("0"), body)), Nil, Vector.empty)
    val sum = fold(Add(QueryLetRef("R"), AliasRef("N")))
    sum.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer"))
    val Scalar.Op(ScalarOp.CaseWhen, Seq(Scalar.Reduce(Reduction.Exists, _, _, _), _,
      Scalar.Op(ScalarOp.Add, Seq(_, Scalar.Op(ScalarOp.Coalesce, Seq(Scalar.Reduce(Reduction.Sum, _, _, _), _), _)), _)), _) =
      Planner.plan(lib(edef("S", sum))).defines.head.value
    // A product is no running sum: the start when no row is folded, else the last running value.
    val times = Multiply(QueryLetRef("R"), AliasRef("N"))
    times.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer"))
    val product = fold(times)
    product.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer"))
    val Scalar.Op(ScalarOp.CaseWhen, Seq(_, _, Scalar.Op(ScalarOp.Field("v"), Seq(Scalar.Reduce(Reduction.Last,
      Rel.Fold(_, "N", "R", _, Scalar.Op(ScalarOp.Multiply, _, IntegerType), false, _), _, _)), IntegerType)), IntegerType) =
      Planner.plan(lib(edef("P", product))).defines.head.value
    val sql = sqlOf(lib(edef("P", product)))
    assert(sql.contains("WITH RECURSIVE") && sql.contains("MAX RECURSION LEVEL") && sql.contains("LIMIT ALL") &&
      !sql.contains("->"), sql)
  }

  test("an aggregate clause whose step is deeper than one statement holds fails, since its rows are no statement (LANG-QUERY-AGGREGATE, ARCH-STMT-CUT)") {
    // Each running maximum of the unrolled Max is read three times, so each is a column a level above the one before.
    val terms = ("R" +: "X" +: (1 to 20).map(i => s"X + $i")).mkString(", ")
    val library = normalizedCql(s"""library Deep version '1.0.0'
      |define "D": ({ 1, 2 }) X aggregate R starting 0: Max({ $terms })
      |""".stripMargin)
    val e = intercept[UnsupportedNode](sqlOf(library))
    assert(e.getMessage.contains("deeper than one statement holds"), e.getMessage)
  }

  /** Query `I aggregate R starting null: body` over a list of Integers, typed as the translator types it. */
  private def listFold(body: Expr): Query = {
    val q = Query(Seq(QuerySource("I", ListExpr(Seq(int("1"), int("2"))))), None, None, false, Nil,
      Some(AggregateClause("R", NullExpr(), body)), Nil, Vector.empty)
    q.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")))
    q
  }

  test("an aggregate R union { e } reads Last(R) as the last element it added, and any other list accumulator fails (LANG-QUERY-AGGREGATE)") {
    def last = { val l = Last(QueryLetRef("R")); l.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")); l }
    def plus(a: Expr, b: Expr) = { val x = Add(a, b); x.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")); x }
    val append = listFold(Union(QueryLetRef("R"), ListExpr(Seq(plus(Coalesce(Seq(last, int("0"))), AliasRef("I"))))))
    // The list is null when no row is folded, as its null start is.
    val ValueDefine(_, Scalar.Op(ScalarOp.CaseWhen, Seq(Scalar.Op(ScalarOp.IsNull, _, _), _,
      Scalar.Reduce(Reduction.Nest, Rel.Fold(_, "I", "R$last", _, _, true, IntegerType), _, _)), _)) =
      Planner.plan(lib(edef("A", append))).defines.head
    // A step that reads the list itself, or a list that grows other than by one element, has no recursive form.
    val counted = listFold(Union(QueryLetRef("R"), ListExpr(Seq(Count(QueryLetRef("R"))))))
    val e1 = intercept[UnsupportedNode](Planner.plan(lib(edef("C", counted))))
    assert(e1.getMessage.contains("reads its list other than as Last"), e1.getMessage)
    val two = listFold(Union(QueryLetRef("R"), ListExpr(Seq(AliasRef("I"), AliasRef("I")))))
    val e2 = intercept[UnsupportedNode](Planner.plan(lib(edef("T", two))))
    assert(e2.getMessage.contains("other than R union { e }"), e2.getMessage)
  }

  test("a query over several single values is one value, null when any source is, and a single value beside a list fails (LANG-QUERY-MULTISOURCE)") {
    def items = ListExpr(Seq(int("1"), int("2")))
    val integer = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")
    def typed[E <: Expr](x: E): E = { x.elmResultType = Some(integer); x }
    val change = typed(Query(Seq(QuerySource("A", First(items)), QuerySource("B", Last(items))), None,
      Some(typed(Subtract(AliasRef("A"), AliasRef("B"))))))
    val Scalar.Op(ScalarOp.CaseWhen, Seq(present, Scalar.Op(ScalarOp.Subtract, _, IntegerType), _), IntegerType) =
      Planner.plan(lib(edef("C", change))).defines.head.value
    assert(present.toString.split("IsNull").length - 1 == 2, present)
    val mixed = Query(Seq(QuerySource("A", items), QuerySource("B", First(items))), None,
      Some(typed(Add(AliasRef("A"), AliasRef("B")))))
    mixed.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")))
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("M", mixed))))
    assert(e.elmType == "Query" && e.getMessage.contains("a list not yet planned"), e.getMessage)
  }

  test("intersect is the distinct elements of the first list that are in the second, a semi join (LANG-LIST)") {
    val both = Intersect(ListExpr(Seq(int("1"), int("2"))), ListExpr(Seq(int("2"), int("3"))))
    both.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")))
    val sql = sqlOf(lib(edef("I", both)))
    assert(sql.contains("LEFT SEMI JOIN"), sql)
  }

  test("low of a choice that may be a Range or a Period is the Range's low or the Period's start, which as narrows (LANG-CHOICE-MODEL)") {
    val low = Property(Some(Property(None, Some("C"), "abatement")), None, "low")
    low.elmResultType = Some(TypeSpecifier.ChoiceOf(Seq(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Quantity"),
      TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}DateTime"))))
    val asDate = As(low, "{urn:hl7-org:elm-types:r1}DateTime", false, Nil)
    asDate.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}DateTime"))
    val q = Query(Seq(QuerySource("C", retrieve("Condition"))), None, Some(asDate), false, Nil, None, Nil, Vector.empty)
    val plan = Planner.plan(lib(edef("L", First(q)))).defines.head.value.toString
    // As a DateTime it is the Period's start, and null when the abatement is a Range.
    assert(plan.contains("abatementPeriod.start") && plan.contains("Field(abatementRange)") &&
      !plan.contains("abatementRange.low"), plan)
  }

  private val fhirPeriod = "{http://hl7.org/fhir}Period"
  private val fhirRange = "{http://hl7.org/fhir}Range"
  private val fhirAge = "{http://hl7.org/fhir}Age"
  private val fhirQuantity = "{http://hl7.org/fhir}Quantity"

  /** Every plan operator in `x`, the operator first, then the operators of its arguments (in order). */
  private def opsOf(x: Any): Seq[Scalar.Op] = x match {
    case o: Scalar.Op   => o +: o.args.flatMap(opsOf)
    case p: Product     => p.productIterator.toSeq.flatMap(opsOf)
    case s: Iterable[_] => s.toSeq.flatMap(opsOf)
    case _              => Nil
  }

  /** A FHIR-typed conversion of a choice read, `as` the FHIR type `t`, typed as `t` as the translator types it. */
  private def asFhir(of: Expr, t: String): As = {
    val a = As(of, t, false, Nil)
    a.elmResultType = Some(TypeSpecifier.Named(t))
    a
  }

  /** A conditional the translator gives no type (the implicit conversion of a choice to a choice of System types): an `if`
    * over each of `alternatives`, `is` the FHIR type and `as` it, else null. */
  private def untypedCase(alternatives: Seq[String]): Case = Case(None, alternatives.map { t =>
    CaseItem(Is(performedOf("P"), t), asFhir(performedOf("P"), t))
  }, NullExpr())

  test("ToInterval of an interval already read from a choice's Period is that interval (LANG-CHOICE-MODEL, LANG-INTERVAL)") {
    // `start of (O.effective as FHIR.Period)`: the `as` reads the Period as its interval, so ToInterval has an interval.
    val toInterval = FunctionRef("ToInterval", Some("FHIRHelpers"), Seq(asFhir(performedOf("P"), fhirPeriod)))
    toInterval.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.Named(dateTimeType)))
    val plan = Planner.plan(lib(edef("Span", First(Query(Seq(QuerySource("P", retrieve("Procedure"))), None,
      Some(toInterval), false, Nil, None, Nil, Vector.empty)))))
    // The Period's start and end, read as the interval, and no refusal.
    val text = plan.defines.head.toString
    assert(text.contains("Field(performedPeriod)") && text.contains("Field(start)") && text.contains("Field(end)"), plan.defines.head)
  }

  test("a conditional the translator types as a FHIR Range is the interval its Range branch reads (LANG-CHOICE-MODEL, LANG-INTERVAL)") {
    // `if P.performed is FHIR.Range then P.performed as FHIR.Range else null`, typed FHIR.Range by the translator.
    val cond = If(Is(performedOf("P"), fhirRange), asFhir(performedOf("P"), fhirRange), NullExpr())
    cond.elmResultType = Some(TypeSpecifier.Named(fhirRange))
    val plan = Planner.plan(lib(edef("RangeKnown", Exists(procedures(Not(IsNull(cond)))))))
    // The conditional is the interval of the Range's quantities, not a FHIR Range.
    assert(opsOf(plan.defines.head).exists(o => o.op == ScalarOp.CaseWhen && o.tpe == IntervalType(QuantityType())),
      plan.defines.head)
    assert(plan.defines.head.toString.contains("Field(performedRange)"), plan.defines.head)
  }

  test("a conditional with no translator type whose branches do not join is a choice of them, and `is` reads the member (LANG-CHOICE, LANG-CHOICE-MODEL)") {
    // The implicit conversion of a choice of Age, Period and dateTime: its Age is a Quantity, its dateTime a DateTime. The
    // IR typer would join them to the last branch's type, so the conditional is planned as a choice of its branches' types.
    val built = untypedCase(Seq(fhirAge, fhirPeriod, dateTimeType))
    val plan = Planner.plan(lib(edef("IsDateTime", Exists(procedures(Is(built, dateTimeType))))))
    assert(plan.defines.head.toString.contains("performedDateTime") && plan.defines.head.toString.contains("performedAge"),
      plan.defines.head)
  }

  test("`is` a FHIR Age over a choice a conditional built reads its Quantity member (LANG-CHOICE-MODEL, LANG-QUANTITY)") {
    val built = untypedCase(Seq(fhirAge, dateTimeType))
    val plan = Planner.plan(lib(edef("IsAge", Exists(procedures(Is(built, fhirAge))))))
    // An Age is a Quantity, the member the built choice holds for it, so the test reads that member.
    assert(plan.defines.head.toString.contains("FhirQuantity"), plan.defines.head)
  }

  test("low of a choice a conditional built is its Period's start or its Range's low, null for the rest (LANG-CHOICE-MODEL, CORE-NO-SILENT-MISLOWER)") {
    // The dispatch of `(case ... end).low` that used to fail with a MatchError: a built choice of a Period, a Range, an Age
    // and a dateTime. Its low is read from each member that has bounds, and the test of its null reads each branch.
    val built = Case(None, Seq(
      CaseItem(Is(performedOf("P"), fhirPeriod), asFhir(performedOf("P"), fhirPeriod)),
      CaseItem(Is(performedOf("P"), fhirRange), asFhir(performedOf("P"), fhirRange))), NullExpr())
    val plan = Planner.plan(lib(edef("LowKnown", Exists(procedures(Not(IsNull(Property(Some(built), None, "low"))))))))
    assert(opsOf(plan.defines.head).exists(_.op == ScalarOp.Field("low")), plan.defines.head)
  }

  test("a property of a choice a conditional built, other than low or high, is refused by name (CORE-NO-SILENT-MISLOWER, LANG-CHOICE-MODEL)") {
    val built = untypedCase(Seq(fhirPeriod, dateTimeType))
    val start = Property(Some(built), None, "start")
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("Start", Exists(procedures(Not(IsNull(start))))))))
    assert(e.getMessage.contains("a choice a conditional builds"), e.getMessage)
  }

  test("a null test of a choice a conditional builds that holds a choice is the test of that choice's slots (LANG-CHOICE-MODEL)") {
    // The else of the inner conditional is the outer one's member: one case, with each member tested by its own slots.
    val inner = untypedCase(Seq(fhirAge))
    val outer = Case(None, Seq(CaseItem(Is(performedOf("P"), fhirPeriod), asFhir(performedOf("P"), fhirPeriod))), inner)
    val plan = Planner.plan(lib(edef("Null", Exists(procedures(IsNull(outer))))))
    assert(plan.defines.head.toString.contains("performedPeriod") && plan.defines.head.toString.contains("performedAge"),
      plan.defines.head)
  }

  test("an interval of FHIR Quantities is an interval of Quantities, as `Interval[]` builds it (LANG-QUANTITY, LANG-INTERVAL)") {
    // The translator types `Interval[X, Y]` of FHIR Quantities as `Interval<FHIR.Quantity>`, which the planner reads as an
    // interval of its System Quantities.
    val iv = IntervalExpr(Some(QuantityExpr(BigDecimal(1), Some("a"))), Some(QuantityExpr(BigDecimal(2), Some("a"))), true, true)
    iv.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.Named(fhirQuantity)))
    val value = Planner.plan(lib(edef("Q", iv))).defines.head.value
    assert(value.tpe == IntervalType(QuantityType()), value)
  }

  private val systemQuantity = "{urn:hl7-org:elm-types:r1}Quantity"

  /** A conditional the translator builds a choice of intervals with (`if P is Period then P as Period else if P is Range
    * then P as Range else null`), typed as a choice of its branches. */
  private def builtIntervals: Case = Case(None, Seq(
    CaseItem(Is(performedOf("P"), fhirPeriod), asFhir(performedOf("P"), fhirPeriod)),
    CaseItem(Is(performedOf("P"), fhirRange), asFhir(performedOf("P"), fhirRange))), NullExpr())

  /** `x.low` or `x.high`, typed as the translator types a bound of a choice of point types. */
  private def boundOfChoice(x: Expr, path: String): Property = {
    val b = Property(Some(x), None, path)
    b.elmResultType = Some(TypeSpecifier.ChoiceOf(Seq(TypeSpecifier.Named(systemQuantity), TypeSpecifier.Named(dateTimeType))))
    b
  }

  test("`low` of a choice whose only bounded member is a Period is the Period's start, typed a DateTime (LANG-CHOICE-MODEL, LANG-INTERVAL)") {
    // `Observation.effective.low`: the effective choice has one Period and no Range, so the read is the Period's start, and
    // null for the dateTime, timing and instant members (which have no bounds).
    val low = Property(Some(Property(None, Some("O"), "effective")), None, "low")
    low.elmResultType = Some(TypeSpecifier.Named(dateTimeType))
    val q = Query(Seq(QuerySource("O", retrieve("Observation"))), None, Some(low), false, Nil, None, Nil, Vector.empty)
    val plan = Planner.plan(lib(edef("Start", First(q)))).defines.head.value.toString
    assert(plan.contains("effectivePeriod") && plan.contains("start"), plan)
  }

  test("`as Quantity` of the low of an interval of DateTimes is null, as the CQL Reference gives for another type (LANG-CHOICE-MODEL, LANG-INTERVAL)") {
    // The Period a choice reads as its interval has DateTime bounds. The translator types the bound a choice of
    // Quantity and DateTime, so `as Quantity` is a null, not a refusal.
    val iv = FunctionRef("ToInterval", Some("FHIRHelpers"), Seq(asFhir(performedOf("P"), fhirPeriod)))
    iv.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.Named(dateTimeType)))
    val asQuantity = As(boundOfChoice(iv, "low"), fhirQuantity, false, Nil)
    asQuantity.elmResultType = Some(TypeSpecifier.Named(fhirQuantity))
    val plan = Planner.plan(lib(edef("LowAsQuantity", Exists(procedures(Not(IsNull(asQuantity))))))).defines.head.value.toString
    assert(!plan.contains("Field(low)"), plan)
  }

  test("`low as Quantity` of a choice a conditional built reads the Quantity member's low, and the DateTime member is null (LANG-CHOICE-MODEL)") {
    val asQuantity = As(boundOfChoice(builtIntervals, "low"), fhirQuantity, false, Nil)
    asQuantity.elmResultType = Some(TypeSpecifier.Named(fhirQuantity))
    val plan = Planner.plan(lib(edef("RangeLow", Exists(procedures(Not(IsNull(asQuantity))))))).defines.head.value.toString
    // The Range's low is read from the Range member. The Period's start is no Quantity, so its member is a null.
    assert(plan.contains("performedRange") && plan.contains("Field(low)"), plan)
  }

  test("`Interval[x.low, x.high]` whose bounds are one point type is an interval of that type (LANG-INTERVAL, LANG-CHOICE-MODEL)") {
    // A Period read as its interval has DateTime bounds, so the interval the translator types a choice of Quantity and
    // DateTime is an interval of DateTime.
    val iv = FunctionRef("ToInterval", Some("FHIRHelpers"), Seq(asFhir(performedOf("P"), fhirPeriod)))
    iv.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.Named(dateTimeType)))
    val rebuilt = IntervalExpr(Some(boundOfChoice(iv, "low")), Some(boundOfChoice(iv, "high")), true, true)
    rebuilt.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.ChoiceOf(Seq(TypeSpecifier.Named(systemQuantity),
      TypeSpecifier.Named(dateTimeType)))))
    val plan = Planner.plan(lib(edef("Rebuilt", Exists(procedures(Not(IsNull(rebuilt))))))).defines.head.value
    assert(opsOf(plan).exists(o => o.op == ScalarOp.MakeInterval && (o.tpe match {
      case IntervalType(_: DateTimeType) => true
      case _                             => false
    })), plan)
  }

  test("`Interval[x.low, x.high]` over a choice a conditional built, whose bounds are a Quantity or a DateTime, is refused by name (CORE-NO-SILENT-MISLOWER, LANG-INTERVAL)") {
    val rebuilt = IntervalExpr(Some(boundOfChoice(builtIntervals, "low")), Some(boundOfChoice(builtIntervals, "high")), true, true)
    rebuilt.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.ChoiceOf(Seq(TypeSpecifier.Named(systemQuantity),
      TypeSpecifier.Named(dateTimeType)))))
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("Rebuilt", Exists(procedures(Not(IsNull(rebuilt))))))))
    assert(e.getMessage.contains("an interval of type") && e.getMessage.contains("no one point type"), e.getMessage)
  }

  test("an interval whose low and high are both null is null, decided from its bounds and not the translator type (LANG-INTERVAL, LANG-CHOICE-MODEL)") {
    // A null source gives two null bounds: the interval is null, as CQF gives. A pair of null literals is null too, a
    // null constant with no test.
    // The conditional that tests both bounds for null: its test is an And, and it gives an interval of DateTimes.
    def nullBoundsTests(p: Scalar): Int = opsOf(p).count(o => o.op == ScalarOp.CaseWhen && (o.tpe match {
      case IntervalType(_: DateTimeType) => true
      case _                             => false
    }) && (o.args.headOption match {
      case Some(Scalar.Op(ScalarOp.And, _, _)) => true
      case _                                   => false
    }))
    val iv = FunctionRef("ToInterval", Some("FHIRHelpers"), Seq(asFhir(performedOf("P"), fhirPeriod)))
    iv.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.Named(dateTimeType)))
    val rebuilt = IntervalExpr(Some(boundOfChoice(iv, "low")), Some(boundOfChoice(iv, "high")), true, true)
    rebuilt.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.ChoiceOf(Seq(TypeSpecifier.Named(systemQuantity),
      TypeSpecifier.Named(dateTimeType)))))
    val choiceValue = Planner.plan(lib(edef("Rebuilt", Exists(procedures(Not(IsNull(rebuilt))))))).defines.head.value
    assert(nullBoundsTests(choiceValue) == 1, choiceValue)
    val nullDateTime = As(NullExpr(), dateTimeType, false, Nil)
    nullDateTime.elmResultType = Some(TypeSpecifier.Named(dateTimeType))
    val literal = IntervalExpr(Some(nullDateTime), Some(nullDateTime), true, true)
    literal.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.Named(dateTimeType)))
    val literalValue = Planner.plan(lib(edef("Literal", Exists(procedures(Not(IsNull(literal))))))).defines.head.value
    assert(nullBoundsTests(literalValue) == 0, literalValue)
    val Scalar.Op(ScalarOp.Stored, Seq(Scalar.Const(nul, _)), _) = Planner.plan(lib(edef("L", literal))).defines.head.value
    assert(SqlRender.expr(nul).contains("NULL"), nul)
    // The same bounds typed DateTime, with no choice translator type, are tested the same way.
    def dateTimeBound(path: String) = { val b = Property(Some(iv), None, path); b.elmResultType = Some(TypeSpecifier.Named(dateTimeType)); b }
    val plain = IntervalExpr(Some(dateTimeBound("low")), Some(dateTimeBound("high")), true, true)
    plain.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.Named(dateTimeType)))
    val plainValue = Planner.plan(lib(edef("Plain", Exists(procedures(Not(IsNull(plain))))))).defines.head.value
    assert(nullBoundsTests(plainValue) == 1, plainValue)
  }

  test("coalesce of nulls only is null, and ToQuantity of a value already a System Quantity is that value (LANG-3VL, LANG-QUANTITY)") {
    val Scalar.Const(nul, AnyType) = Planner.plan(lib(edef("N", Coalesce(Seq(NullExpr(), NullExpr()))))).defines.head.value
    assert(SqlRender.expr(nul).contains("NULL"), nul)
    val asQuantity = As(Property(None, Some("O"), "value"), "{http://hl7.org/fhir}Quantity", false, Nil)
    asQuantity.elmResultType = Some(TypeSpecifier.Named("{http://hl7.org/fhir}Quantity"))
    val toQuantity = FunctionRef("ToQuantity", Some("FHIRHelpers"), Seq(asQuantity))
    toQuantity.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Quantity"))
    val q = Query(Seq(QuerySource("O", retrieve("Observation"))), None, Some(toQuantity), false, Nil, None, Nil, Vector.empty)
    val plan = Planner.plan(lib(edef("Q", First(q)))).defines.head.value.toString
    assert("FhirQuantity".r.findAllMatchIn(plan).size == 1, plan)
  }

  test("a sort by a path takes the element's type, a FHIR primitive as its value (LANG-QUERY-SORT)") {
    val q = Query(Seq(QuerySource("O", retrieve("Observation"))), None, None, false,
      Seq(SortItem("asc", None, Some("id"))), None, Nil, Vector.empty)
    val Scalar.Reduce(_, Rel.Sort(_, "O", Seq(SortKey(key, true))), _, _) =
      Planner.plan(lib(edef("F", First(q)))).defines.head.value
    assert(key.tpe == StringType, key)
  }

  test("Median, Mode, the variances and GeometricMean reduce with native aggregates, and Product with one fold (LANG-AGGREGATE-FUNCTIONS)") {
    val values = ListExpr(Seq(int("3"), int("1"), int("2")))
    val ops = Seq(AggregateOp.Median, AggregateOp.Mode, AggregateOp.Variance, AggregateOp.StdDev,
      AggregateOp.PopulationVariance, AggregateOp.PopulationStdDev, AggregateOp.Product, AggregateOp.GeometricMean)
    val library = lib(ops.map(op => edef(op.elmType, AggregateFunction(op, values))): _*)
    val kinds = Planner.plan(library).defines.map(_.value).collect { case Scalar.Reduce(k, _, _, _) => k }
    assert(kinds.toSet == Set(Reduction.Median, Reduction.Mode, Reduction.Variance, Reduction.StdDev,
      Reduction.PopulationVariance, Reduction.PopulationStdDev, Reduction.Product, Reduction.GeometricMean))
    val sql = sqlOf(library)
    // Spark SQL has no exact `product` aggregate: the product is the one fold, and nothing else writes a lambda.
    assert(sql.contains("array_sort(collect_list(") && sql.contains("var_samp(") && !sql.contains("exp(sum(ln(abs("), sql)
    assert(!sql.contains("product(") && "->".r.findAllMatchIn(sql).size == 1 && sql.contains("aggregate(sort_array("), sql)
  }

  test("quantities add in the coarser unit, convert by the UCUM table and aggregate in the coarsest unit (LANG-QUANTITY, LANG-AGGREGATE-FUNCTIONS)") {
    def qty(v: String, u: String): QuantityExpr = QuantityExpr(BigDecimal(v), Some(u))
    val library = lib(edef("Add", Add(qty("1", "kg"), qty("500", "g"))), edef("Days", ConvertQuantity(qty("36", "h"), "d")),
      edef("Sum", AggregateFunction(AggregateOp.Sum, ListExpr(Seq(qty("1", "g"), qty("500", "mg"))))),
      edef("Max", AggregateFunction(AggregateOp.Max, ListExpr(Seq(qty("2000", "mg"), qty("1", "g"))))))
    library.statements.collect { case d: ExpressionDef => d.expression }.foreach { e =>
      e.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Quantity"))
    }
    val sql = sqlOf(library)
    assert(sql.contains("'unit', 'kg'"), sql)
    assert(sql.contains("'unit', 'd'"), sql)
    assert(sql.contains("max_by(__val.unit"), sql)
    assert(sql.contains("max_by(__val, "), sql)
    assert(!sql.contains("->"), sql)
  }

  test("a quantity negates, takes its absolute value and steps, and two in one unit take mod and div (LANG-QUANTITY)") {
    def qty(v: String, u: String): QuantityExpr = QuantityExpr(BigDecimal(v), Some(u))
    val five = Convert(Literal("{urn:hl7-org:elm-types:r1}Integer", Some("5")), "{urn:hl7-org:elm-types:r1}Quantity")
    val library = lib(edef("Neg", Negate(qty("1", "cm"))), edef("Abs", Abs(qty("-2", "g"))),
      edef("Pred", Predecessor(qty("1", "cm"))), edef("Mod", Modulo(qty("10", "g"), qty("3", "g"))),
      edef("Div", TruncatedDivide(qty("10", "g"), qty("3", "g"))), edef("Five", five))
    library.statements.collect { case d: ExpressionDef => d.expression }.foreach { e =>
      e.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Quantity"))
    }
    five.operand.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer"))
    val sql = sqlOf(library).replaceAll("\\s+", " ")
    // A literal keeps its unit known: no per-row unit test.
    assert(sql.contains("'unit', 'cm'") && sql.contains("'unit', '1'") && !sql.contains(".unit ="), sql)
    assert(!sql.contains("->"), sql)
    // `mod` of two units fails: the reference takes it of the values whatever the units.
    val across = lib(edef("M", Modulo(qty("1", "g"), qty("300", "mg"))))
    across.statements.collect { case d: ExpressionDef => d.expression }.foreach { e =>
      e.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Quantity"))
    }
    val e = intercept[UnsupportedNode](sqlOf(across))
    assert(e.getMessage.contains("two units"), e.getMessage)
  }

  test("a correlated reduction in a relation keyed by an enclosing row is a statement of its own (ARCH-STMT-CUT)") {
    def id(a: String) = Property(None, Some(a), "id")
    val inner = Query(Seq(QuerySource("P", retrieve("Procedure"))), None,
      Some(And(Equal(id("P"), id("E")), Equal(id("P"), id("C")))), false, Nil, None, Nil, Vector.empty)
    val q = Query(Seq(QuerySource("E", retrieve("Encounter"))), None, None, false, Nil, None,
      Seq(RelationshipClause("C", retrieve("Condition"), Exists(inner), negated = false)), Vector.empty)
    val library = lib(edef("W", Exists(q)))
    val env = SqlEvalEnv(Context.Unfiltered, data = Some(com.databricks.cql.env.DataBinding(
      Some(com.databricks.cql.env.DataBinding.Rule("s.data")), Map.empty, com.databricks.cql.TestFixtures.stockShapes)))
    val stmts = PlanEmit.emit(Planner.plan(library), library, env, None).script.statements
    val names = stmts.map(_.name)
    // The `with` per encounter is one key change and stays in the define's statement. The `exists` per condition
    // inside it is a second, so it and the condition rows it reads are cut, before the define that reads them.
    assert(names.count(_.startsWith("W_red_")) == 1 && names.count(_.startsWith("W_in_")) == 1, names)
    assert(names.indexWhere(_.startsWith("W_in_")) < names.indexWhere(_.startsWith("W_red_")), names)
    assert(names.indexWhere(_.startsWith("W_red_")) < names.indexOf("W"), names)
    val define = SqlRender.render(stmts.find(_.name == "W").get)
    assert(define.contains(names.find(_.startsWith("W_red_")).get), define)
  }

  test("defines of one plan are one computation, each later define reading the one before it (CONF-GATE-STRUCTURE)") {
    val library = lib(edef("A", retrieve("Encounter")), edef("B", retrieve("Encounter")), edef("C", retrieve("Encounter")))
    val env = SqlEvalEnv(Context.Unfiltered, data = Some(com.databricks.cql.env.DataBinding(
      Some(com.databricks.cql.env.DataBinding.Rule("s.data")), Map.empty, com.databricks.cql.TestFixtures.stockShapes)))
    val stmts = PlanEmit.emit(Planner.plan(library), library, env, None).script.statements
    def sql(n: String) = SqlRender.render(stmts.find(_.name == n).getOrElse(fail(stmts.map(_.name).toString)))
    // B reads A and C reads B, so no two statements are one read of the same define.
    assert(sql("B").contains("FROM A") && sql("C").contains("FROM B"), stmts.map(SqlRender.render).mkString("\n\n"))
    assert(!sql("B").contains("s.data") && !sql("C").contains("s.data"), sql("C"))
  }

  test("a cut reduction is one statement under every define that reads it, and a define that is another reads its rows (ARCH-STMT-CUT)") {
    def id(a: String) = Property(None, Some(a), "id")
    def withCut(): Query = {
      val inner = Query(Seq(QuerySource("P", retrieve("Procedure"))), None,
        Some(And(Equal(id("P"), id("E")), Equal(id("P"), id("C")))), false, Nil, None, Nil, Vector.empty)
      Query(Seq(QuerySource("E", ref("Encounters"))), None, None, false, Nil, None,
        Seq(RelationshipClause("C", retrieve("Condition"), Exists(inner), negated = false)), Vector.empty)
    }
    val library = lib(edef("Encounters", retrieve("Encounter")), edef("Alias", ref("Encounters")),
      edef("W", Exists(withCut())), edef("V", Not(Exists(withCut()))))
    val env = SqlEvalEnv(Context.Unfiltered, data = Some(com.databricks.cql.env.DataBinding(
      Some(com.databricks.cql.env.DataBinding.Rule("s.data")), Map.empty, com.databricks.cql.TestFixtures.stockShapes)))
    val stmts = PlanEmit.emit(Planner.plan(library), library, env, None).script.statements
    val names = stmts.map(_.name)
    // `V` reads the cuts `W` stores: its correlated `exists` is the same relation.
    assert(names.count(_.contains("_red_")) == 1 && names.count(_.contains("_in_")) == 1, names)
    val v = SqlRender.render(stmts.find(_.name == "V").get)
    assert(v.contains(names.find(_.contains("_red_")).get), v)
    // A reader of `Alias` reads the rows of `Encounters`.
    val Rel.Rows("Encounters", _) = new Planner(lib(edef("Encounters", retrieve("Encounter")),
      edef("Alias", ref("Encounters")), edef("N", Exists(ref("Alias"))))).library.defines.last match {
      case ValueDefine(_, Scalar.Reduce(_, r, _, _)) => r
      case other => fail(other.toString)
    }
  }

  test("a define whose SQL is an earlier define's reads that define (ARCH-STMT-CUT)") {
    val library = lib(edef("A", Less(int("1"), int("2"))), edef("B", Less(int("1"), int("2"))))
    val sql = sqlOf(library).replaceAll("\\s+", " ")
    assert(sql.contains("SELECT __subject_id, __val FROM A"), sql)
  }

  test("a quantity compares in a literal's unit, a unit known per row scaled to it (LANG-QUANTITY)") {
    val sql = sqlOf(lib(edef("Q", Less(QuantityExpr(BigDecimal(1), Some("g")), QuantityExpr(BigDecimal(2000), Some("mg"))))))
    assert(sql.contains("1000"), sql)
    val e = intercept[UnsupportedNode](sqlOf(lib(edef("X", Less(QuantityExpr(BigDecimal(1), Some("g")), QuantityExpr(BigDecimal(2), Some("m")))))))
    assert(e.getMessage.contains("do not convert"), e.getMessage)
  }

  test("quantities in time-valued units compare by the duration rules, and quantity equivalence is never null (LANG-QUANTITY, LANG-EQUIV)") {
    def q(v: Int, u: String) = QuantityExpr(BigDecimal(v), Some(u))
    // A precise duration converts by its milliseconds: a day is 86400000.
    val day = sqlOf(lib(edef("D", Equal(q(1, "day"), q(24, "hours"))))).replaceAll("\\s+", " ")
    assert(day.contains("86400000") && day.contains("3600000"), day)
    // A calendar year and the UCUM year do not compare under `=`.
    val year = sqlOf(lib(edef("Y", Equal(q(1, "year"), q(1, "a"))))).replaceAll("\\s+", " ")
    assert(year.contains("CAST(NULL AS BOOLEAN)"), year)
    // Under `~` they are the nominal 365 days, and a year is 12 months.
    val months = sqlOf(lib(edef("M", Equivalent(q(1, "year"), q(12, "months"))))).replaceAll("\\s+", " ")
    assert(months.contains("* 12") && months.contains("<=>"), months)
    val e = intercept[UnsupportedNode](sqlOf(lib(edef("X", Less(q(1, "year"), q(13, "months"))))))
    assert(e.getMessage.contains("do not convert"), e.getMessage)
    val f = intercept[UnsupportedNode](sqlOf(lib(edef("Z", Equivalent(q(1, "g"), q(1, "m"))))))
    assert(f.getMessage.contains("do not convert"), f.getMessage)
  }

  test("a duration is a count between two values, with the end of its uncertainty interval (LANG-INTERVAL-UNCERTAINTY)") {
    val Scalar.Op(ScalarOp.Between(false, "DAY", 2, Some(true)), Seq(_, _), IntegerType) =
      Planner.plan(lib(edef("D", UncertainEnd(DurationBetween(date(2024), date(2024, 3, 1), "Day"), Some(true)))))
        .defines.head.value
  }
  private def ratio(n: Int, d: Int, unit: String = "cm"): RatioExpr =
    RatioExpr(QuantityExpr(BigDecimal(n), Some(unit)), QuantityExpr(BigDecimal(d), Some(unit)))

  test("a ratio is equal when its numerator and its denominator are, and not equal is the negation (LANG-QUANTITY, LANG-3VL)") {
    val plan = Planner.plan(lib(edef("E", Equal(ratio(1, 2), ratio(1, 2))), edef("N", NotEqual(ratio(1, 2), ratio(1, 3)))))
    val byName = plan.defines.map(d => d.name -> d.value).toMap
    // Each part is a quantity comparison, and the two are joined by `and`, as a tuple's equality is (three-valued).
    val Scalar.Op(ScalarOp.And, Seq(Scalar.Op(ScalarOp.Equal, Seq(_, _), BooleanType),
      Scalar.Op(ScalarOp.Equal, Seq(_, _), BooleanType)), BooleanType) = byName("E")
    val Scalar.Op(ScalarOp.Not, Seq(Scalar.Op(ScalarOp.And, _, BooleanType)), BooleanType) = byName("N")
    val sql = sqlOf(lib(edef("E", Equal(ratio(1, 2), ratio(1, 3))))).replaceAll("\\s+", " ")
    assert(sql.contains("'cm').value = named_struct(") && sql.contains(") AND "), sql)
  }

  test("a null ratio has null parts, and equivalent ratios are never null (LANG-QUANTITY, LANG-3VL)") {
    val nullRatio = As(NullExpr(), "{urn:hl7-org:elm-types:r1}Ratio", false, Nil)
    val plan = Planner.plan(lib(edef("V", Equivalent(nullRatio, ratio(1, 2)))))
    val Scalar.Op(ScalarOp.And, Seq(Scalar.Op(ScalarOp.Equivalent, Seq(Scalar.Const(_, _: QuantityType), _), BooleanType), _),
      BooleanType) = plan.defines.head.value
    val sql = sqlOf(lib(edef("V", Equivalent(nullRatio, ratio(1, 2))))).replaceAll("\\s+", " ")
    // Two null parts are equivalent and a null and a value are not, so the null test decides the part.
    assert(sql.contains("IS NULL"), sql)
  }

  test("a list instance of ratios is a list of their structs (LANG-QUANTITY, LANG-LIST)") {
    val Scalar.MakeList(Seq(Scalar.Op(ScalarOp.MakeTuple(Seq("numerator", "denominator")), _, RatioType), _), ListType(RatioType)) =
      Planner.plan(lib(edef("R", ListExpr(Seq(ratio(1, 2), ratio(3, 4)))))).defines.head.value
  }

  test("coalesce of lists is the first list that is not null, a null list typed by the others (LANG-LIST-NULL-STATE, EVAL-3VL-VIA-SQL)") {
    val coalesced = Coalesce(Seq(ListExpr(Seq(text("a"))), NullExpr(), NullExpr()))
    val Scalar.Op(ScalarOp.Coalesce, Seq(Scalar.MakeList(Seq(_), ListType(StringType)), nullA, nullB), ListType(StringType)) =
      Planner.plan(lib(edef("C", coalesced))).defines.head.value
    assert(nullA == Scalar.Const(SqlExpr.Cast(SqlExpr.Null, "ARRAY<STRING>"), ListType(StringType)) && nullA == nullB)
    // An empty list is a list, not a null: it is kept where it comes first.
    val empty = Coalesce(Seq(ListExpr(Nil), ListExpr(Seq(text("a")))))
    val sql = sqlOf(lib(edef("E", ListExpr(Nil)), edef("C", empty))).replaceAll("\\s+", " ")
    assert(sql.contains("coalesce(CAST(array() AS ARRAY<STRING>), array('a'))"), sql)
  }

  private def typed(e: Expr, t: String): Expr = { e.elmResultType = Some(TypeSpecifier.Named(t)); e }
  private def time(parts: Int*): TimeExpr = TimeExpr(parts.map(p => int(p.toString)))
  private val nullInt = As(NullExpr(), "{urn:hl7-org:elm-types:r1}Integer", false, Nil)
  private def decimal(v: String): Literal = Literal("{urn:hl7-org:elm-types:r1}Decimal", Some(v))

  /** A temporal define's value is published in the result encoding, a `Stored` of the value. */
  private def published(s: Scalar): Scalar = s match {
    case Scalar.Op(ScalarOp.Stored, Seq(x), _) => x
    case other                                 => other
  }

  test("predecessor and successor of a DateTime or a Time step by its precision, and past the range fail (LANG-INTERVAL)") {
    val library = lib(edef("Jan", typed(Predecessor(dateTime(2000, 1, 1)), "{urn:hl7-org:elm-types:r1}DateTime")),
      edef("Noon", typed(Predecessor(time(12, 0, 0, 0)), "{urn:hl7-org:elm-types:r1}Time")),
      edef("Next", typed(Successor(date(2014)), "{urn:hl7-org:elm-types:r1}Date")))
    val byName = Planner.plan(library).defines.map(d => d.name -> published(d.value)).toMap
    assert(byName("Jan").asInstanceOf[Scalar.Op].op == ScalarOp.TemporalStep(true))
    assert(byName("Noon").asInstanceOf[Scalar.Op].op == ScalarOp.TemporalStep(true))
    assert(byName("Next").asInstanceOf[Scalar.Op].op == ScalarOp.TemporalStep(false))
    val sql = sqlOf(library).replaceAll("\\s+", " ")
    // Past the range is an error that names the operation. A millisecond step is the seconds slot of -0.001.
    assert(sql.contains("The result of the predecessor operation precedes the minimum value allowed for the type"), sql)
    assert(sql.contains("The result of the successor operation exceeds the maximum value allowed for the type"), sql)
    assert(sql.contains("-0.001"), sql)
  }

  test("a Decimal boundary pads its places to the precision, a null precision is 8 places (EXEC-SQL-DECIMAL-STEP)") {
    val library = lib(edef("High", typed(HighBoundary(decimal("1.587"), int("8")), "{urn:hl7-org:elm-types:r1}Decimal")),
      edef("Low", typed(LowBoundary(decimal("1.587"), int("8")), "{urn:hl7-org:elm-types:r1}Decimal")),
      edef("Default", typed(HighBoundary(decimal("1.58888"), NullExpr()), "{urn:hl7-org:elm-types:r1}Decimal")),
      edef("Null", typed(HighBoundary(As(NullExpr(), "{urn:hl7-org:elm-types:r1}Decimal", false, Nil), int("8")),
        "{urn:hl7-org:elm-types:r1}Decimal")))
    val byName = Planner.plan(library).defines.map(d => d.name -> published(d.value)).toMap
    // 1.587 has 3 places: at 8 places the high boundary is 1.587 + 0.00099999.
    assert(byName("High").asInstanceOf[Scalar.Op].op == ScalarOp.DecimalBoundary(BigDecimal("0.00099999")))
    assert(byName("Low").asInstanceOf[Scalar.Op].op == ScalarOp.DecimalBoundary(BigDecimal(0)))
    // 1.58888 has 5 places, so at the default 8 places it pads by 0.00000999.
    assert(byName("Default").asInstanceOf[Scalar.Op].op == ScalarOp.DecimalBoundary(BigDecimal("0.00000999")))
    assert(byName("Null").asInstanceOf[Scalar.Op].op == ScalarOp.DecimalBoundary(BigDecimal(0)))
    // A Decimal that is not a literal has no known places, and a precision below its places fails.
    val e1 = intercept[UnsupportedNode](sqlOf(lib(edef("X", typed(HighBoundary(Add(decimal("1.5"), decimal("1.5")), int("8")),
      "{urn:hl7-org:elm-types:r1}Decimal")))))
    assert(e1.getMessage.contains("not a literal"), e1.getMessage)
    val e2 = intercept[UnsupportedNode](sqlOf(lib(edef("Y", typed(HighBoundary(decimal("1.587"), int("2")),
      "{urn:hl7-org:elm-types:r1}Decimal")))))
    assert(e2.getMessage.contains("3 places at 2 places"), e2.getMessage)
  }

  test("a temporal boundary fills its span at the precision, and a Date finer than a day or a null precision fails (LANG-DATETIME-COMPONENT)") {
    val library = lib(edef("Month", typed(HighBoundary(date(2014), int("6")), "{urn:hl7-org:elm-types:r1}Date")),
      edef("Millis", typed(LowBoundary(dateTime(2014, 1, 1, 8), int("17")), "{urn:hl7-org:elm-types:r1}DateTime")))
    val byName = Planner.plan(library).defines.map(d => d.name -> published(d.value)).toMap
    assert(byName("Month").asInstanceOf[Scalar.Op].op == ScalarOp.TemporalBoundary(true, 1))
    assert(byName("Millis").asInstanceOf[Scalar.Op].op == ScalarOp.TemporalBoundary(false, 6))
    // The last instant of a year at the month is one month back from the next year's start, by the month unit.
    assert(sqlOf(library).replaceAll("\\s+", " ").contains("timestampadd(MONTH, -1"), sqlOf(library))
    val fine = intercept[UnsupportedNode](sqlOf(lib(edef("F", typed(HighBoundary(date(2014), int("17")),
      "{urn:hl7-org:elm-types:r1}Date")))))
    assert(fine.getMessage.contains("finer than a day"), fine.getMessage)
    val nullPrecision = intercept[UnsupportedNode](sqlOf(lib(edef("N", typed(LowBoundary(date(2014), NullExpr()),
      "{urn:hl7-org:elm-types:r1}Date")))))
    assert(nullPrecision.getMessage.contains("needs a precision"), nullPrecision.getMessage)
  }

  test("precision of a temporal value is its digit count, and the minimum and maximum values are the first and last instants (LANG-DATETIME-COMPONENT, LANG-INTERVAL)") {
    val library = lib(edef("PYear", typed(Precision(date(2014)), "{urn:hl7-org:elm-types:r1}Integer")),
      edef("PMinutes", typed(Precision(time(10, 30)), "{urn:hl7-org:elm-types:r1}Integer")),
      edef("MinDate", typed(MinValue("{urn:hl7-org:elm-types:r1}Date"), "{urn:hl7-org:elm-types:r1}Date")),
      edef("MaxTime", typed(MaxValue("{urn:hl7-org:elm-types:r1}Time"), "{urn:hl7-org:elm-types:r1}Time")))
    val byName = Planner.plan(library).defines.map(d => d.name -> published(d.value)).toMap
    assert(byName("PYear").asInstanceOf[Scalar.Op].op == ScalarOp.TemporalPrecision(false))
    assert(byName("PMinutes").asInstanceOf[Scalar.Op].op == ScalarOp.TemporalPrecision(true))
    val sql = sqlOf(library)
    assert(sql.contains("'0001-01-01T00:00:00.000'") && sql.contains("'1970-01-01T23:59:59.999'"), sql)
  }

  test("a date-time with null components is null, or the precision of its given components (LANG-3VL, EXEC-CANON-TYPE)") {
    val byName = Planner.plan(lib(edef("Null", typed(DateTimeExpr(Seq(nullInt)), "{urn:hl7-org:elm-types:r1}DateTime")),
      edef("Day", typed(DateTimeExpr(Seq(int("2001"), int("1"), int("1"), nullInt)), "{urn:hl7-org:elm-types:r1}DateTime")),
      edef("Equal", Equal(DateTimeExpr(Seq(int("2001"), int("1"), int("1"), nullInt)),
        DateTimeExpr(Seq(int("2001"), int("1"), int("1"), nullInt, nullInt)))))).defines.map(d => d.name -> published(d.value)).toMap
    assert(byName("Null") == Scalar.Const(SqlExpr.Cast(SqlExpr.Null, TemporalForms.SqlType), DateTimeType()))
    // Given to the day, so the value's precision is 2.
    val Scalar.Const(SqlExpr.Struct(Seq(("ts", _), ("p", SqlExpr.Lit("2")), _)), _) = byName("Day")
    assert(byName("Equal").isInstanceOf[Scalar.Op])
    val e = intercept[UnsupportedNode](sqlOf(lib(edef("X", DateTimeExpr(Seq(int("2001"), nullInt, int("1")))))))
    assert(e.getMessage.contains("null component before a given one"), e.getMessage)
  }

  private def listOf(t: TypeSpecifier): TypeSpecifier = TypeSpecifier.ListOf(t)
  private val stringType = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}String")
  private val integerType = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")

  test("a list of lists is an array of arrays, a query returns one per row, and a tuple holds one (LANG-LIST, LANG-QUERY)") {
    val inner1 = ListExpr(Seq(text("ST-1"), text("ST-3"))); inner1.elmResultType = Some(listOf(stringType))
    val inner2 = ListExpr(Seq(text("ST-2"))); inner2.elmResultType = Some(listOf(stringType))
    val groups = ListExpr(Seq(inner1, inner2)); groups.elmResultType = Some(listOf(listOf(stringType)))
    val x = QuerySource("X", ListExpr(Seq(int("1"), int("2"))))
    val rows = Query(Seq(x), where = None, returnExpr = Some(ListExpr(Seq(AliasRef("X"), AliasRef("X")))))
    rows.elmResultType = Some(listOf(listOf(integerType)))
    val tuple = TupleExpr(Seq(TupleElement("codeGroups", groups), TupleElement("n", int("1"))))
    val library = lib(edef("Groups", groups), edef("Rows", rows), edef("Table", tuple))
    val byName = Planner.plan(library).defines.map(d => d.name -> d.value).toMap
    val Scalar.MakeList(Seq(_, _), ListType(ListType(StringType))) = byName("Groups")
    val Scalar.Reduce(Reduction.Nest, _, Nil, ListType(ListType(IntegerType))) = byName("Rows")
    val Scalar.Op(ScalarOp.MakeTuple(Seq("codeGroups", "n")), Seq(Scalar.MakeList(_, ListType(ListType(StringType))), _), _) =
      byName("Table")
    val sql = sqlOf(library).replaceAll("\\s+", " ")
    assert(!sql.contains("->") && !sql.contains("transform("), sql)
  }

  test("a list of lists of Date values is stored element by element, each inner list collected back into its own row (EXEC-CANON-TYPE, LANG-INTERVAL)") {
    val dateType = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Date")
    val inner = ListExpr(Seq(date(2026, 3, 1))); inner.elmResultType = Some(listOf(dateType))
    val outer = ListExpr(Seq(inner)); outer.elmResultType = Some(listOf(listOf(dateType)))
    val sql = sqlOf(lib(edef("Stay Points", outer))).replaceAll("\\s+", " ")
    // The inner list is one reduction per outer row, joined back on the subject and that row's ordinal. No lambda.
    assert(sql.contains("__k__outer") && sql.contains("USING (__subject_id, __ordinal)"), sql)
    assert(!sql.contains("->") && !sql.contains("transform("), sql)
  }

  test("a list of lists of Date values is collected in its stored form, its empty defaults too (EXEC-CANON-TYPE)") {
    val dateType = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Date")
    val inner = ListExpr(Seq(date(2026, 3, 1))); inner.elmResultType = Some(listOf(dateType))
    val outer = ListExpr(Seq(inner)); outer.elmResultType = Some(listOf(listOf(dateType)))
    val sql = sqlOf(lib(edef("Stay Points", outer))).replaceAll("\\s+", " ")
    // Each row and the outer list are typed by their text, so the empty defaults and the collected rows agree.
    assert(sql.contains("CAST(array() AS ARRAY<STRING>)") && sql.contains("CAST(array() AS ARRAY<ARRAY<STRING>>)"), sql)
    assert(!sql.contains("ARRAY<STRUCT<ts"), sql)
  }

  test("a list of lists of Date intervals is collected as its stored bounds, low and high as text (EXEC-CANON-TYPE, LANG-INTERVAL)") {
    val dateType = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Date")
    // One interval per row of a query, and each row's list of it: a list of lists of intervals.
    val span = interval(date(2026, 3, 1), date(2026, 3, 4)); span.elmResultType = Some(TypeSpecifier.IntervalOf(dateType))
    val spans = ListExpr(Seq(span)); spans.elmResultType = Some(listOf(TypeSpecifier.IntervalOf(dateType)))
    val row = ListExpr(Seq(AliasRef("I"))); row.elmResultType = Some(listOf(TypeSpecifier.IntervalOf(dateType)))
    val bounds = Query(Seq(QuerySource("I", spans)), None, Some(row))
    bounds.elmResultType = Some(listOf(listOf(TypeSpecifier.IntervalOf(dateType))))
    val sql = sqlOf(lib(edef("Bounds", bounds))).replaceAll("\\s+", " ")
    assert(sql.contains("CAST(array() AS ARRAY<STRUCT<low: STRING, high: STRING>>)"), sql)
    assert(sql.contains("CAST(array() AS ARRAY<ARRAY<STRUCT<low: STRING, high: STRING>>>)"), sql)
    assert(!sql.contains("ARRAY<STRUCT<low: STRUCT<"), sql)
  }

  /** The field names of every tagged choice's struct that `x` builds, in order (LANG-CHOICE-RESOURCE). */
  private def choiceLayouts(x: Any): Seq[Seq[String]] = x match {
    case Scalar.Op(ScalarOp.MakeTuple(names), args, _) if names.contains(SystemColumns.Choice) =>
      names +: args.flatMap(choiceLayouts)
    case p: Product     => p.productIterator.toSeq.flatMap(choiceLayouts)
    case s: Iterable[_] => s.toSeq.flatMap(choiceLayouts)
    case _              => Nil
  }

  test("a FHIR choice read as a value lays its fields out in tag order, as every tagged choice does (LANG-CHOICE-RESOURCE, LANG-CHOICE-MODEL)") {
    // Procedure.performed[x] has its slots in FHIR order, String before Quantity. Its tag order is the one a union's
    // arms must share, so a value read from a choice and a value of the joined choice have one struct.
    val performed = Query(Seq(QuerySource("P", retrieve("Procedure"))), None, Some(performedOf("P")), false, Nil, None, Nil,
      Vector.empty)
    val plan = Planner.plan(lib(edef("Performed", performed)))
    val layouts = choiceLayouts(plan.defines.head.value)
    val byTag = Seq(SystemColumns.Choice, "asDateTime", "asInterval_DateTime_", "asInterval_Quantity_", "asQuantity", "asString")
    assert(layouts.nonEmpty && layouts.forall(_ == byTag), layouts)
  }

  test("a Code is a Concept of that one code, and concepts are equivalent by a code of one equal to a code of the other (LANG-TERMINOLOGY)") {
    val concept = "{urn:hl7-org:elm-types:r1}Concept"
    val a = CodeValue("http://example.org/cs", "a", None, None)
    val b = CodeValue("http://example.org/cs", "b", None, None)
    def toConcept(c: Expr): Expr = { val t = ToConcept(c); t.elmResultType = Some(TypeSpecifier.Named(concept)); t }
    val library = lib(edef("Same", Equivalent(toConcept(a), toConcept(a))), edef("Other", Equivalent(toConcept(a), toConcept(b))))
    val byName = Planner.plan(library).defines.map(d => d.name -> published(d.value)).toMap
    assert(byName("Same").asInstanceOf[Scalar.Op].op == ScalarOp.ConceptOverlap)
    assert(byName("Other").asInstanceOf[Scalar.Op].op == ScalarOp.ConceptOverlap)
    val sql = sqlOf(library).replaceAll("\\s+", " ")
    assert(sql.contains("arrays_overlap(arrays_zip(") && !sql.contains("->"), sql)
    // ToConcept of a list of Codes is a Concept whose codes are the list's codes (Type Operators, ToConcept).
    val list = ListExpr(Seq(a, b)); list.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Code")))
    val fromList = Planner.plan(lib(edef("Lists", toConcept(list)))).defines.head.value
    assert(published(fromList).tpe == NamedType("Concept"), fromList.toString)
    // A single Code's concept has a null display, as the reference gives (CQF).
    val single = Planner.plan(lib(edef("Single", toConcept(a)))).defines.head.value
    assert(single.isInstanceOf[Scalar.Op] && sqlOf(lib(edef("Single", toConcept(a)))).contains("CAST(NULL AS STRING)"), single.toString)
  }
  test("a union of lists of tuples holding lists of Concepts is distinct by each element, a Concept by its struct (LANG-LIST)") {
    val concept = Literal("{urn:hl7-org:elm-types:r1}String", Some("x"))
    def row(id: String, tags: Expr): TupleExpr = TupleExpr(Seq(TupleElement("id", text(id)), TupleElement("tags", tags)))
    val u = Union(ListExpr(Seq(row("a", ListExpr(Seq(concept))))), ListExpr(Seq(row("b", ListExpr(Seq(text("y")))))))
    val Scalar.Reduce(Reduction.Nest, Rel.Distinct(Rel.Concat(_, _, TupleType(Seq(("id", StringType), ("tags", ListType(StringType)))))),
      Nil, _) = Planner.plan(lib(edef("U", u))).defines.head.value
  }
  test("a union of quantities is distinct by each one's value in the base unit of its dimension (LANG-QUANTITY)") {
    val sql = sqlOf(lib(edef("Q", Count(Union(ListExpr(Seq(QuantityExpr(BigDecimal(1), Some("g")))),
      ListExpr(Seq(QuantityExpr(BigDecimal(1000), Some("mg")))))))))
    // 1 'g' and 1000 'mg' are one value, the grouping key holds the value in grams.
    assert(sql.contains("try_element_at") && sql.contains("'g'"), sql)
  }
  test("a single resource named as a with source is a list of it, and a null one is empty (LANG-QUERY-WITH)") {
    // `with "One" X` where "One" is the first encounter: the value is promoted to a list, so the relation is its one row.
    val one = edef("One", First(retrieve("Encounter")))
    val rel = RelationshipClause("X", ExpressionRef("One", None), bool(true), false)
    val q = Query(Seq(QuerySource("E", retrieve("Encounter"))), None, None, relationships = Seq(rel))
    val Scalar.Reduce(Reduction.Exists, Rel.Filter(Rel.Scan(_, _), "E", related), Nil, _) =
      Planner.plan(lib(one, edef("Q", Exists(q)))).defines.last.value
    // The related rows are the one value, dropped when it is null (the ToList form), filtered by the `with`.
    val Scalar.Reduce(Reduction.Exists, Rel.Filter(Rel.Filter(Rel.Unnest(Scalar.MakeList(Seq(Scalar.DefineValue("One", _)), _), _),
      "$toList", _), "X", _), Nil, _) = related
  }

  test("a query over one value that returns a list is that value's list, null when the value is null (LANG-QUERY)") {
    // `(text) R return { R }` over the one string: a list of one element, null where the value is null.
    val q = Query(Seq(QuerySource("R", text("a"))), None, Some(ListExpr(Seq(AliasRef("R")))))
    q.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}String")))
    val Scalar.Op(ScalarOp.CaseWhen, Seq(Scalar.Op(ScalarOp.IsNull, Seq(_), BooleanType), _, _), ListType(StringType)) =
      Planner.plan(lib(edef("Q", q))).defines.head.value
  }

  test("a bare type name the FHIR model does not hold, with no string evidence, is refused naming it (TYPE-FHIR-MODEL)") {
    val unknown = text("x")
    unknown.elmResultType = Some(TypeSpecifier.Named("SomeUnknownCode"))
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("U", unknown))))
    assert(e.getMessage.contains("SomeUnknownCode"), e.getMessage)
  }

  test("a Message is its source, typed as the Message, and raises nothing (LANG-RUNTIME-COND)") {
    val sql = sqlOf(lib(edef("M", typed(Message(NullExpr()), "{urn:hl7-org:elm-types:r1}Integer")),
      edef("V", Message(int("3"))))).replaceAll("\\s+", " ")
    assert(!sql.contains("raise_error"), sql)
    val byName = Planner.plan(lib(edef("V", Message(int("3"))))).defines.map(d => d.name -> d.value).toMap
    assert(byName("V") == Planner.plan(lib(edef("V", int("3")))).defines.head.value)
  }

  test("a chain of date-time steps, each the coalesce of the two before plus an hour, binds one level per step (ARCH-PLAN-DAG)") {
    // The bound levels of a chain of n steps: each step's coalesce is read in place, so a step adds one level. The start is
    // an element of a query row, a column, as a field of a row is in the fixture.
    def levels(n: Int): Int = {
      val start: Expr = AliasRef("X")
      start.elmResultType = Some(TypeSpecifier.Named(dateTimeType))
      val hour = QuantityExpr(BigDecimal(1), Some("hour"))
      var prev2: Expr = start
      var prev1: Expr = Add(start, hour)
      for (_ <- 3 to n) {
        val c = Coalesce(Seq(prev1, prev2, start)); c.elmResultType = Some(TypeSpecifier.Named(dateTimeType))
        val next = Add(c, hour); next.elmResultType = Some(TypeSpecifier.Named(dateTimeType))
        prev2 = prev1; prev1 = next
      }
      val q = Query(Seq(QuerySource("X", ListExpr(Seq(dateTime(2000, 1, 1, 0))))), None, Some(prev1), false, Nil, None,
        Nil, Vector.empty)
      "AS __l\\d+".r.findAllIn(sqlOf(lib(edef("Chain", q)))).size
    }
    val (small, large) = (levels(8), levels(16))
    assert(large - small <= 8 + 1, s"$small levels for 8 steps, $large for 16")
  }

  test("a FHIR Quantity field the bound view leaves out reads as null, the others as they are (DATA-MODEL-SUBSET)") {
    // The view holds a valueQuantity of value, unit, system and code, and no comparator.
    val shape = com.databricks.cql.sema.ResourceShape.parse("Observation",
      "struct<resource:struct<id:string,valueQuantity:struct<value:double,unit:string,system:string,code:string>>,patient_id:string>")
    val declared = SqlRender.expr(com.databricks.cql.plan.QuantityForms.fhirQuantity(SqlExpr.Col("q"), identity))
    assert(declared.contains("q.comparator"), declared)
    val held = com.databricks.cql.sema.ViewSlots.withShapes(Some(Seq(shape)))(
      SqlRender.expr(com.databricks.cql.plan.QuantityForms.fhirQuantity(SqlExpr.Col("q"), identity)))
    // The comparator is null (it is not in the view), and the value and system are still read.
    assert(!held.contains("q.comparator") && held.contains("CAST(NULL AS STRING) IS NOT NULL"), held)
    assert(held.contains("q.value") && held.contains("q.system"), held)
  }

  test("a conversion from a calendar keyword is null, and the per-row factors hold no calendar name (LANG-QUANTITY)") {
    // CQF's UCUM service rejects `day` and `week`, so convertQuantity is null (QuantityForms.convert).
    val days = SqlExpr.Struct(Seq("value" -> SqlExpr.decimal(BigDecimal(30)), "unit" -> SqlExpr.str("days")))
    val known = SqlRender.expr(com.databricks.cql.plan.QuantityForms.convert(days, "d", identity))
    assert(known.contains("CAST(NULL AS STRUCT") && !known.contains("86400000"), known)
    val row = SqlRender.expr(com.databricks.cql.plan.QuantityForms.convert(SqlExpr.Col("q"), "d", identity))
    assert(row.contains("'wk'") && !row.contains("'day'") && !row.contains("'days'") && !row.contains("'week'"), row)
  }

  test("a System Code or Concept the planner builds reads its fields as they are, under a view with no Coding (DATA-MODEL-SUBSET)") {
    // ToConcept of a code is a planner value: its codes are the code it was given, not FHIR data the view holds.
    val concept = ToConcept(CodeValue("http://example.org/cs", "code-a", None, None))
    concept.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Concept"))
    val code = Property(Some(First(Property(Some(concept), None, "codes"))), None, "code")
    // A narrow view: Observation holds a valueQuantity and no Coding anywhere, so no Coding field is held.
    val shape = com.databricks.cql.sema.ResourceShape.parse("Observation",
      "struct<resource:struct<id:string,valueQuantity:struct<value:double>>,patient_id:string>")
    val sql = com.databricks.cql.sema.ViewSlots.withShapes(Some(Seq(shape)))(sqlOf(lib(edef("C", code)))).replaceAll("\\s+", " ")
    assert(sql.contains("'code', 'code-a'") && !sql.contains("'code', CAST(NULL AS STRING)"), sql)
  }

  test("a duration past the Integer range is null, not an error, as CQL's 32-bit overflow gives (LANG-INTERVAL-UNCERTAINTY)") {
    // Minutes from 2000 to 9999 are about 4.2e9, beyond an Integer.
    val sql = sqlOf(lib(edef("Long", UncertainEnd(DurationBetween(dateTime(2000, 1, 1, 0, 0, 0, 0),
      dateTime(9999, 12, 31, 23, 59, 59, 999), "Minute"), Some(true)))))
    assert(sql.contains("timestampdiff(MINUTE") && !sql.contains("CAST(timestampdiff(MINUTE"), sql)
  }

  test("a union of two tuple shapes, one holding a Concept, is a tagged choice of the tuples (LANG-CHOICE-RESOURCE, LANG-TERMINOLOGY)") {
    val concept = { val c = ToConcept(CodeValue("http://example.org/cs", "a", None, None)); c.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Concept")); c }
    val left = ListExpr(Seq(TupleExpr(Seq(TupleElement("encounter", text("e1")), TupleElement("medication", concept)))))
    val right = ListExpr(Seq(TupleExpr(Seq(TupleElement("encounter", text("e2")), TupleElement("procedure", concept),
      TupleElement("medication", concept)))))
    // The union's element is a choice of the two tuple shapes, as the translator types it.
    val conceptSpec = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Concept")
    val shape = TypeSpecifier.ListOf(TypeSpecifier.ChoiceOf(Seq(
      TypeSpecifier.TupleOf(Seq("encounter" -> TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}String"), "medication" -> conceptSpec)),
      TypeSpecifier.TupleOf(Seq("encounter" -> TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}String"), "procedure" -> conceptSpec,
        "medication" -> conceptSpec)))))
    val union = Union(left, right)
    union.elmResultType = Some(shape)
    val library = lib(edef("Both", union))
    val sql = sqlOf(library).replaceAll("\\s+", " ")
    assert(sql.contains("__choice") && !sql.contains("->"), sql)
  }

  test("a union of tuples with the same element names and other types fails, since their tag cannot tell them apart (LANG-CHOICE-RESOURCE)") {
    val strType = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}String")
    val intType = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")
    val left = ListExpr(Seq(TupleExpr(Seq(TupleElement("v", text("a"))))))
    val right = ListExpr(Seq(TupleExpr(Seq(TupleElement("v", int("1"))))))
    val union = Union(left, right)
    union.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.ChoiceOf(Seq(
      TypeSpecifier.TupleOf(Seq("v" -> strType)), TypeSpecifier.TupleOf(Seq("v" -> intType))))))
    val e = intercept[UnsupportedNode](sqlOf(lib(edef("Both", union))))
    assert(e.getMessage.contains("List<Choice<Tuple{v: String}, Tuple{v: Integer}>>"), e.getMessage)
  }

  test("a Timing is a tagged member held as its FHIR struct, a slot of its own beside the other members (LANG-CHOICE-MODEL)") {
    val timing = NamedType("{http://hl7.org/fhir}Timing")
    val choice = ChoiceType(Seq(timing, DateTimeType()))
    assert(Planner.isTaggedChoice(choice) && Planner.isTiming(timing))
    assert(Planner.choiceMemberTypes(choice).map(Planner.tagOf).toSet == Set(Planner.tagOf(timing), "DateTime"))
    assert(SqlScalarForms.choiceSlotOf(Planner.tagOf(timing)) != SqlScalarForms.choiceSlotOf("DateTime"))
  }

  test("a null cast to Concept is a typed null of the one Concept layout, which a CodeableConcept shares (LANG-TERMINOLOGY)") {
    val conceptSpec = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Concept")
    val nullConcept = As(NullExpr(), "{urn:hl7-org:elm-types:r1}Concept", false, Nil)
    nullConcept.elmResultType = Some(conceptSpec)
    val sql = sqlOf(lib(edef("N", nullConcept))).replaceAll("\\s+", " ")
    assert(sql.contains("CAST(NULL AS STRUCT<coding: ARRAY<struct<system:string,version:string,code:string,display:string,userSelected:boolean>>, text: STRING>)"), sql)
  }

  test("a chain of intervals, each built from the bounds of the one before, reads the bounds, not a built interval (ARCH-PLAN-DAG, LANG-INTERVAL)") {
    def hour = QuantityExpr(BigDecimal(1), Some("hour"))
    val chain = (1 to 6).foldLeft(interval(dateTime(2024, 1, 1, 0), dateTime(2024, 1, 2, 0)): Expr) { (iv, _) =>
      interval(Subtract(Start(iv), hour), Add(End(iv), hour)) }
    val sql = sqlOf(lib(edef("S", Start(chain))))
    // No interval of the chain is a struct of its own: each start and end is computed from the ones before.
    assert(!sql.contains("'low'") && !sql.contains("'high'"), sql)
  }

  test("a value two defines read once each is no column in either (ARCH-PLAN-DAG)") {
    def moved = Upper(text("a"))
    def other = IsNull(Coalesce(Seq(moved, text("b"))))
    val sql = sqlOf(lib(edef("A", IsNull(moved)), edef("B", other)))
    assert(!sql.contains(" AS __c"), sql)
    // Read twice in one define, it is one column there.
    val both = sqlOf(lib(edef("C", And(IsNull(moved), other))))
    assert(both.contains(" AS __c"), both)
  }

  test("date-time text is parsed in two levels with no regular expression: its offset and local part from the text, then the instant (ARCH-PLAN-DAG, LANG-DATETIME-OFFSET, EMIT-SQL-NO-REGEX)") {
    val sql = sqlOf(lib(edef("T", ToDateTimeExpr(text("2024-03-01T10:30:00.123+02:00")))))
    assert(!sql.toLowerCase.contains("regexp") && sql.contains("translate(") && sql.contains("endswith("), sql)
    // Two levels parse the text and a third holds the value its reader reads several times.
    assert(sql.contains("AS __l3") && !sql.contains("__l4"), sql)
    // The offset is read at the very end of the text: the parse reads no line terminator.
    assert(!sql.contains("\\u000d") && !sql.contains('\r'), sql)
  }

  test("Last of a Split at a separator that cannot overlap itself is the text after the last one, and any other Split splits (EMIT-SQL-NO-REGEX, LANG-STRING)") {
    val last = edef("L", Last(Split(text("Patient/1"), text("/"))))
    val overlapping = edef("O", Last(Split(text("a::b"), text("::"))))
    val byName = Planner.plan(lib(last, overlapping)).defines.map(d => d.name -> d.value).toMap
    val Scalar.Op(ScalarOp.LastPart("/"), Seq(_), StringType) = byName("L")
    assert(!byName("O").isInstanceOf[Scalar.Op])
    val lastSql = sqlOf(lib(last))
    assert(lastSql.contains("substring_index('Patient/1', '/', -1)") && !lastSql.contains("split("), lastSql)
    assert(sqlOf(lib(overlapping)).contains("split(") && sqlOf(lib(edef("P", Split(text("a/b"), text("/"))))).contains("split("))
  }

  test("a DateTime built from a computed component is read per row, its precision the run of non-null components (LANG-DATETIME-COMPONENT)") {
    val year = DateTimeComponentFrom(dateTime(2026, 3, 1), "Year")
    val plan = Planner.plan(lib(edef("Y", DateTimeExpr(Seq(year, int("1"), int("1"), int("0"), int("0"), int("0"), int("0")),
      Some(BigDecimal(0))))))
    val Scalar.Op(ScalarOp.Stored, Seq(Scalar.Op(ScalarOp.MakeTemporal(Some(0)), comps, DateTimeType(_))), _) =
      plan.defines.head.value
    assert(comps.size == 7)
    val sql = sqlOf(lib(edef("Y", DateTimeExpr(Seq(year, int("1"), int("1"), int("0"), int("0"), int("0"), int("0")),
      Some(BigDecimal(0)))))).replaceAll("\\s+", " ")
    // The given components are text; the year is padded to four digits and the instant is read with try_cast.
    assert(sql.contains("'-01-01T00:00:00.000'") && sql.contains("lpad(") && sql.contains("try_cast("), sql)
    // Every component a literal keeps the literal form.
    val Scalar.Op(ScalarOp.Stored, Seq(Scalar.Const(_, _)), _) = Planner.plan(lib(edef("L", dateTime(2026, 1, 1)))).defines.head.value
  }

  test("a computed component after a null one, or a null year, makes the DateTime null, not a failure (LANG-DATETIME-COMPONENT, LANG-RUNTIME-COND)") {
    val month = DateTimeComponentFrom(dateTime(2026, 3, 1), "Month")
    val sql = sqlOf(lib(edef("G", DateTimeExpr(Seq(int("2026"), month, int("5")))))).replaceAll("\\s+", " ")
    // A null month with a given day is null; a null month alone would leave the year.
    assert("WHEN __c\\d+ IS NULL THEN CAST\\(NULL".r.findAllMatchIn(sql).size >= 2, sql)
    assert(!sql.contains("raise_error"), sql)
  }

  test("a value-set retrieve reads its rows once, and a union of six of one type has one dedup and one ordinal (DATA-RETRIEVER, LANG-LIST, ARCH-STMT-CUT)") {
    def vs(x: String) = ValueSetDef(s"Visit $x", s"http://example.org/fhir/ValueSet/visit-$x", None)
    def visits(x: String): Expr = Retrieve("{http://hl7.org/fhir}Encounter", None, Some("type"), Some(ValueSetRef(s"Visit $x", None)), None, None)
    val xs = Seq("a", "b", "c", "d", "e", "f")
    def sqlIn(library: Library): String = SqlRender.render(PlanEmit.emit(Planner.plan(library), library,
      SqlEvalEnv(Context.Patient).describing, None).script).replaceAll("\\s+", " ")
    def count(sql: String, what: String): Int = java.util.regex.Pattern.quote(what).r.findAllMatchIn(sql).size
    val one = sqlIn(lib(edef("One", visits("a"), "Patient")).copy(valueSets = xs.take(1).map(vs)))
    // One scan: the codings tested in place against the value set's one row of codes, no join back by id.
    assert(count(one, "arrays_overlap(") == 1 && count(one, "LEFT SEMI JOIN") == 0 && count(one, "explode(") == 0 &&
      count(one, "row_number()") == 1, one)
    val six = sqlIn(lib(edef("Six", xs.map(visits).reduceLeft[Expr]((l, r) => Union(l, r)), "Patient")).copy(valueSets = xs.map(vs)))
    // Each operand is read once; the union has one GROUP BY and one window, not one of each per binary union.
    assert(count(six, "arrays_overlap(") == 6 && count(six, "LEFT SEMI JOIN") == 0 && count(six, "explode(") == 0, six)
    assert(count(six, "row_number()") == 1 && count(six, "GROUP BY") == 1 && count(six, "UNION ALL") == 5, six)
  }

  /** The FHIRHelpers the conformance corpus ships, which a library that includes it is translated with
    * (LANG-FHIRHELPERS-FROM-CONTENT). The compiler bundles none. */
  private lazy val fhirHelpers: String = {
    var dir = java.nio.file.Paths.get("").toAbsolutePath
    while (dir != null && !java.nio.file.Files.isRegularFile(dir.resolve("settings.gradle"))) dir = dir.getParent
    new String(java.nio.file.Files.readAllBytes(dir.resolve("compiler/conformance/src/test/resources/cql/fhir/FHIRHelpers.cql")),
      "UTF-8")
  }

  /** `cql`, a library that includes FHIRHelpers, translated and normalized as the engine loads a measure. */
  private def normalizedCql(cql: String): Library = {
    val translated = CqlToElmCli.translateText(cql, Seq(fhirHelpers))
    Pipeline().normalize(translated.elmJson.getOrElse(fail("no ELM: " + translated.errors.mkString("; "))))
  }

  private val notDoneLibrary: String =
    """library NotDone version '1.0.0'
      |using QICore version '6.0.0'
      |include FHIRHelpers version '4.0.1' called FHIRHelpers
      |valueset "Visit A": 'http://example.org/fhir/ValueSet/visit-a'
      |valueset "Counseling": 'http://example.org/fhir/ValueSet/counseling'
      |parameter "Measurement Period" Interval<DateTime>
      |  default Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]
      |context Patient
      |define "Procedure During Visit":
      |  [Encounter: "Visit A"] E
      |    with [ProcedureNotDone: "Counseling"] N
      |      such that N.recorded during day of E.period
      |define "Procedure Recorded":
      |  [ProcedureNotDone: "Counseling"] N
      |    return N.recorded
      |define "Procedure Recorded In Period":
      |  [ProcedureNotDone: "Counseling"] N
      |    where N.recorded <= end of "Measurement Period"
      |    return N.recorded
      |define "Communication During Visit":
      |  [Encounter: "Visit A"] E
      |    with [CommunicationNotDone: "Counseling"] C
      |      such that C.recorded during day of E.period
      |define "Communication Recorded":
      |  [CommunicationNotDone: "Counseling"] C
      |    return C.recorded
      |""".stripMargin

  test("a not-done profile's recorded is the dateTime it holds: during a day, returned and compared (BUILD-MODEL-VALUE-TYPES)") {
    val library = normalizedCql(notDoneLibrary)
    val plan = Planner.plan(library)
    // The list of recorded values is a list of DateTimes, for ProcedureNotDone and for CommunicationNotDone.
    val types = Seq("Procedure Recorded", "Procedure Recorded In Period", "Communication Recorded").map { n =>
      plan.defines.find(_.name == n).getOrElse(fail(s"no define $n")).tpe
    }
    assert(types.forall(_ == ListType(DateTimeType())), types.toString)
    // The value is read from the extension's dateTime slot, the one the data holds, and the model type's name is gone.
    val sql = SqlRender.render(PlanEmit.emit(plan, library, SqlEvalEnv(Context.Patient).describing, None).script)
      .replaceAll("\\s+", " ")
    assert(sql.contains("__val.valueDateTime"), sql)
    assert(!sql.contains("NotDoneRecorded"), sql)
    assert(!sql.contains("cql_") && !sql.contains("->"), sql)
  }

  test("a model type based on System.Concept, read as a list, is the CodeableConcept its extension holds (BUILD-MODEL-VALUE-TYPES)") {
    val lib = normalizedCql(
      """library NotDoneReasonList version '1.0.0'
        |using QICore version '6.0.0'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |context Patient
        |define "Reasons":
        |  [ObservationCancelled] O
        |    return O.notDoneReason
        |""".stripMargin)
    val sql = patientSql(lib)("Reasons")
    assert(sql.contains("valueCodeableConcept"), sql)
    assert(!sql.contains("NotDoneReason"), sql)
  }

  test("a model type based on another System type, read as a list, is refused by name (BUILD-MODEL-VALUE-TYPES, CORE-NO-SILENT-MISLOWER)") {
    val e = intercept[UnsupportedNode](Planner.plan(normalizedCql(
      """library ResolutionAgeList version '1.0.0'
        |using QICore version '6.0.0'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |context Patient
        |define "Ages":
        |  [AllergyIntolerance] A
        |    return A.resolutionAge
        |""".stripMargin)))
    assert(e.getMessage.contains("resolutionAge"), e.getMessage)
  }

  /** `body` as a QI-Core library's defines, normalized; `fhirHelpers` included. */
  private def qicoreLib(name: String, body: String): Library = normalizedCql(
    s"""library $name version '1.0.0'
       |using QICore version '6.0.0'
       |include FHIRHelpers version '4.0.1' called FHIRHelpers
       |context Patient
       |$body""".stripMargin)

  /** The statements of define `name` in `library`, as the engine runs it for each patient. */
  private def statementOfLib(library: Library, name: String): String = statementOf(patientSql(library), name)

  private val toIntervalHelper =
    """define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
      |  case
      |    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
      |    when choice is Interval<DateTime> then choice as Interval<DateTime>
      |    when choice is Quantity then Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
      |    when choice is Interval<Quantity> then
      |      Interval[Patient.birthDate + (choice.low as Quantity), Patient.birthDate + (choice.high as Quantity) + 1 year)
      |    else null as Interval<DateTime>
      |  end
      |""".stripMargin

  test("low and high of a FHIR choice read as a tagged value come from its interval member (LANG-CHOICE-MODEL)") {
    val sql = statementOfLib(qicoreLib("TaggedBound", toIntervalHelper +
      """define "Dose Periods":
        |  [MedicationRequest] M return collapse (M.dosageInstruction.timing.repeat.bounds B return B.toInterval())
        |""".stripMargin), "Dose Periods")
    assert(sql.contains("boundsRange") && sql.contains("boundsPeriod") && sql.contains("boundsDuration"), sql)
  }

  test("low of a FHIR choice element that is a branch of a built choice reads its Range or Period slot (LANG-CHOICE-MODEL)") {
    val sql = statementOfLib(qicoreLib("BuiltSlotBound", toIntervalHelper +
      """define "Starts":
        |  ([ObservationScreeningAssessment] union [ConditionProblemsHealthConcerns]) X
        |    return start of Coalesce(X.onset.toInterval(), X.effective.toInterval())
        |""".stripMargin), "Starts")
    assert(sql.contains("onsetRange") && sql.contains("effectivePeriod"), sql)
  }

  test("a conditional may give a Concept, its null of the Concept's struct (LANG-TERMINOLOGY)") {
    val sql = statementOfLib(qicoreLib("ConceptBranch",
      """define fluent function medicationCode(R MedicationRequest):
        |  if R.medication is Concept then R.medication as Concept else null as Concept
        |define "Codes": [MedicationRequest] M return M.medicationCode()
        |""".stripMargin), "Codes")
    assert(sql.contains("CASE"), sql)
  }

  test("a union of lists of date intervals keeps one of equal intervals, and each with an unknown bound (LANG-INTERVAL)") {
    val sql = statementOfLib(qicoreLib("IntervalUnion",
      """define "A": [MedicationRequest] M return Interval[date from M.authoredOn, (date from M.authoredOn) + 29 days]
        |define "B": [MedicationRequest] M return Interval[date from M.authoredOn, (date from M.authoredOn) + 30 days]
        |define "Both": "A" union "B"
        |""".stripMargin), "Both")
    assert(sql.contains("GROUP BY"), sql)
    assert(sql.contains(s"THEN ${SystemColumns.Ordinal} END"), sql)
  }

  test("two resources of one type are equivalent when they have one id, and not equal when either is null (LANG-EQUIV-RESOURCE)") {
    val lib = qicoreLib("ResourceEquiv",
      """define "Pairs": [Encounter] E with [Encounter] F such that E !~ F return E.id
        |define "Same": [Encounter] E with [Encounter] F such that E = F return E.id
        |""".stripMargin)
    assert(statementOfLib(lib, "Pairs").contains(".id"), statementOfLib(lib, "Pairs"))
    assert(statementOfLib(lib, "Same").contains(".id"), statementOfLib(lib, "Same"))
  }

  test("a resource choice member with no list element gives an untyped null list beside the one that has it (LANG-CHOICE-RESOURCE)") {
    val sql = statementOfLib(qicoreLib("ChoiceListNull",
      """define "Reasons": ([ServiceRequest] union [Encounter]) X return X.reasonCode
        |""".stripMargin), "Reasons")
    assert(sql.contains("reasonCode"), sql)
  }

  test("each element of a list of FHIR dateTimes is typed from its text, so it sorts as a DateTime (EXEC-CANON-TYPE, LANG-QUERY-SORT)") {
    val sql = statementOfLib(qicoreLib("TimingEvents",
      """define "Events":
        |  [MedicationRequest] M return (M.dosageInstruction.timing T return First(T.event E sort ascending))
        |""".stripMargin), "Events")
    assert(sql.contains("event"), sql)
    assert(sql.contains("ASC NULLS FIRST"), sql)
  }

  test("a define of one tuple named as a related source is the list of that tuple (LANG-QUERY-WITH)") {
    val sql = statementOfLib(qicoreLib("TupleWith",
      """define "Latest Visit": Last([Encounter] E sort by start of period)
        |define "Latest": Tuple { id: "Latest Visit".id, at: start of "Latest Visit".period }
        |define "Before Latest": [Encounter] E with "Latest" L such that start of E.period before L.at return E.id
        |""".stripMargin), "Before Latest")
    assert(sql.contains("Latest"), sql)
  }

  /** The statements `library` emits as the engine runs it for each patient, each by its name. */
  private def patientSql(library: Library): Map[String, String] =
    PlanEmit.emit(Planner.plan(library), library, SqlEvalEnv(Context.Patient).describing, None).script.statements
      .map(s => s.name -> SqlRender.render(s)).toMap

  /** The statements of the define `name`: its own and the cuts stored before it, in one text. */
  private def statementOf(sql: Map[String, String], name: String): String = {
    val n = SqlNames.sanitize(name)
    val own = sql.filter { case (k, _) => k == n || k.startsWith(n + "_") }
    if (!own.contains(n)) fail(s"no statement $name in ${sql.keys.mkString(", ")}")
    own.toSeq.sortBy(_._1).map(_._2).mkString("\n")
  }

  private val choiceHelperLibrary: String =
    """library PlainChoice version '1.0.0'
      |using FHIR version '4.0.1'
      |include FHIRHelpers version '4.0.1' called FHIRHelpers
      |parameter "Measurement Period" Interval<DateTime>
      |  default Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]
      |context Patient
      |define fluent function toPeriod(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
      |  case
      |    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
      |    when choice is Interval<DateTime> then choice as Interval<DateTime>
      |    when choice is Interval<Quantity> then
      |      Interval[@2000-01-01T00:00:00.0 + (choice.low as Quantity), @2000-01-01T00:00:00.0 + (choice.high as Quantity))
      |    else null as Interval<DateTime>
      |  end
      |define "Requests In Period":
      |  [DeviceRequest] R where R.authoredOn.toPeriod() during day of "Measurement Period"
      |define "Conditions Recorded In Period":
      |  [Condition] C where C.recordedDate.toPeriod() during day of "Measurement Period"
      |define "Results In Period":
      |  [Observation] O where O.effective.toPeriod() during day of "Measurement Period"
      |""".stripMargin

  test("a helper over a choice called with a plain dateTime plans no branch the dateTime never takes (LANG-CHOICE-MODEL, LANG-INTERVAL)") {
    val sql = patientSql(normalizedCql(choiceHelperLibrary))
    for (d <- Seq("Requests In Period", "Conditions Recorded In Period")) {
      val stmt = statementOf(sql, d)
      // The dateTime is never an Interval<Quantity>, so the branch that reads its bounds is not planned.
      assert(!stmt.contains("cql_") && !stmt.contains("->") && !stmt.contains("2000-01-01"), stmt)
    }
    // A choice may be a Quantity range, so the Observation keeps the branch, with no lambda and no UDF.
    val results = statementOf(sql, "Results In Period")
    assert(results.contains("2000-01-01") && !results.contains("cql_") && !results.contains("->"), results)
  }

  test("a helper whose Timing branch a plain dateTime never takes plans with no lambda and no UDF (LANG-CHOICE-MODEL, LANG-INTERVAL)") {
    val sql = patientSql(normalizedCql(
      """library TimingBranch version '1.0.0'
        |using FHIR version '4.0.1'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |parameter "Measurement Period" Interval<DateTime>
        |  default Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]
        |context Patient
        |define fluent function toPeriodWithTiming(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, Timing>):
        |  case
        |    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
        |    when choice is Interval<DateTime> then choice as Interval<DateTime>
        |    when choice is Timing then Message(null as Interval<DateTime>, true, 'NOT_IMPLEMENTED', 'Error', 'A Timing has no single interval')
        |    else null as Interval<DateTime>
        |  end
        |define "Requests": [DeviceRequest] R where R.authoredOn.toPeriodWithTiming() during day of "Measurement Period"
        |define "Results": [Observation] O where O.effective.toPeriodWithTiming() during day of "Measurement Period"
        |""".stripMargin))
    for (d <- Seq("Requests", "Results")) {
      val stmt = statementOf(sql, d)
      assert(!stmt.contains("cql_") && !stmt.contains("->"), stmt)
    }
    // The Observation's effective may be a Timing, so its branch is read.
    assert(statementOf(sql, "Results").contains("effectiveTiming"), statementOf(sql, "Results"))
  }

  test("a System value is of no FHIR type, and a FHIR element the plan reads as a System value is not taken for one (LANG-CHOICE-MODEL, CORE-NO-SILENT-MISLOWER)") {
    // A DateTime literal and a FHIRHelpers conversion are of System types: no FHIR type holds them.
    for (x <- Seq("@2026-01-01T00:00:00.000", "FHIRHelpers.ToDate(Patient.birthDate)"); t <- Seq("Timing", "Period", "Range", "Quantity")) {
      val Seq(d) = Planner.plan(patientDefine(s"$x is FHIR.$t")).defines
      assert(d.value == Scalar.Const(SqlExpr.bool(false), BooleanType), s"$x is FHIR.$t: $d")
    }
    // Patient.birthDate is a FHIR date the plan reads as a Date. Neither a Date nor a FHIR date is of a FHIR complex
    // datatype, so `is FHIR.Timing` is false. Its own type is FHIR's, so `is FHIR.dateTime`, a primitive, stays refused.
    val Seq(timing) = Planner.plan(patientDefine("Patient.birthDate is FHIR.Timing")).defines
    assert(timing.value == Scalar.Const(SqlExpr.bool(false), BooleanType), s"$timing")
    val e = intercept[UnsupportedNode](Planner.plan(patientDefine("Patient.birthDate is FHIR.dateTime")))
    assert(e.getMessage.contains("dateTime"), e.getMessage)
  }

  test("an element read off an as to another member of a choice is a typed null, and ~ of it is planned on typed codings (LANG-CHOICE-MODEL, LANG-EQUIV)") {
    val library = normalizedCql(
      """library OverloadOnChoice version '1.0.0'
        |using FHIR version '4.0.1'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |codesystem "AllergyVerification": 'http://terminology.hl7.org/CodeSystem/allergyintolerance-verification'
        |code "Allergy Confirmed": 'confirmed' from "AllergyVerification"
        |context Patient
        |define fluent function confirmedViaAs(Event Choice<AllergyIntolerance, Condition>):
        |  (Event as AllergyIntolerance).verificationStatus ~ "Allergy Confirmed"
        |define fluent function hasStatusViaAs(Event Choice<AllergyIntolerance, Condition>):
        |  (Event as AllergyIntolerance).verificationStatus is not null
        |define "Conditions Confirmed Via As": [Condition] C where C.confirmedViaAs()
        |define "Conditions With Status Via As": [Condition] C where C.hasStatusViaAs()
        |""".stripMargin)
    val sql = patientSql(library)
    for (d <- Seq("Conditions Confirmed Via As", "Conditions With Status Via As")) {
      val text = statementOf(sql, d).replaceAll("\\s+", " ")
      // A Condition is never an AllergyIntolerance: its verificationStatus there is a null of the codings' struct,
      // never a field read off a bare NULL, which Spark refuses to analyze.
      assert(!text.contains("NULL.") && !text.contains("arrays_zip(NULL"), s"$d: $text")
    }
    assert(statementOf(sql, "Conditions Confirmed Via As").contains("CAST(NULL AS STRUCT<coding: ARRAY<"))
  }

  /** A library of the one define `D`, over each Patient. */
  private def patientDefine(expression: String): Library = normalizedCql(
    s"""library Pruned version '1.0.0'
       |using FHIR version '4.0.1'
       |include FHIRHelpers version '4.0.1' called FHIRHelpers
       |context Patient
       |define "D": $expression
       |""".stripMargin)

  test("a branch whose condition is false for every value is not planned, and one that may be taken still is (LANG-CHOICE-MODEL, CORE-NO-SILENT-MISLOWER)") {
    // `'b' in Interval['a', 'c')` is refused: a String interval with an open bound.
    val refused = "('b' in Interval['a', 'c'))"
    // birthDate is a Date, never a DateTime: the branch is never taken, so `if` and `case` are their else.
    val Seq(ifDefine) = Planner.plan(patientDefine(s"if Patient.birthDate is DateTime then $refused else false")).defines
    assert(ifDefine.value == Scalar.Const(SqlExpr.bool(false), BooleanType), ifDefine)
    val Seq(caseDefine) = Planner.plan(patientDefine(
      s"case when Patient.birthDate is DateTime then $refused when Patient.birthDate is Time then true else false end")).defines
    assert(caseDefine.value == Scalar.Const(SqlExpr.bool(false), BooleanType), caseDefine)
    // A branch that may be taken is planned: an `is` true for every value, or one read off the data, refuses.
    for (cond <- Seq("Patient.birthDate is Date", "Patient.active")) {
      val library = patientDefine(s"if $cond then $refused else false")
      val e = intercept[UnsupportedNode](Planner.plan(library))
      assert(e.getMessage.contains("(in define 'D')"), e.getMessage)
    }
    // A conditional the translator types a choice keeps every branch, which are the choice's members.
    val Seq(choice) = Planner.plan(patientDefine("if false then 1 else 'x'")).defines
    assert(choice.value.tpe == ChoiceType(Seq(IntegerType, StringType)), choice)
    assert(choice.toString.contains("asInteger") && choice.toString.contains("asString"), choice)
    val library = patientDefine(s"case when Patient.birthDate is DateTime then true when Patient.active.value then $refused else false end")
    val e = intercept[UnsupportedNode](Planner.plan(library))
    assert(e.getMessage.contains("(in define 'D')"), e.getMessage)
  }

  test("a refusal in a function a define calls names the define (CORE-NO-SILENT-MISLOWER)") {
    val e = intercept[UnsupportedNode](Planner.plan(normalizedCql(
      """library Calls version '1.0.0'
        |using FHIR version '4.0.1'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |context Patient
        |define function "Open String"(s String): s in Interval['a', 'c')
        |define "Calls It": "Open String"('b')
        |""".stripMargin)))
    assert(e.getMessage.contains("(in define 'Calls It')"), e.getMessage)
  }

  private val uncastLibrary: String =
    """library Uncast version '1.0.0'
      |using QICore version '6.0.0'
      |include FHIRHelpers version '4.0.1' called FHIRHelpers
      |context Patient
      |define function "Onset As Period"(C ConditionProblemsHealthConcerns):
      |  if C.onset is DateTime then Interval[C.onset as DateTime, C.onset as DateTime]
      |  else if C.onset is Interval<DateTime> then Interval[C.onset.low, C.onset.high)
      |  else null as Interval<DateTime>
      |define "Onset Period Ends":
      |  [ConditionProblemsHealthConcerns] C return end of "Onset As Period"(C)
      |""".stripMargin

  test("an interval the translator promotes keeps its source's closedness (LANG-INTERVAL)") {
    val elm = CqlToElmCli.translateText(uncastLibrary, Seq(fhirHelpers)).elmJson.getOrElse(fail("no ELM"))
    assert(elm.contains("highClosedExpression"), "the translator gave no promotion")
    val library = Pipeline().normalize(elm)
    def promotions(x: com.databricks.cql.ir.IrNode): Int = x.collect { case p: IntervalPromotion => p }.size
    assert(promotions(library) > 0, library)
    // ELM out and back keeps the promotion's closedness.
    val emitted = com.databricks.cql.load.ElmCodec.emitString(library)
    assert(emitted.contains("highClosedExpression"), emitted)
    // The end of the promoted interval is the Period's end, as the Period holds it, with no lambda and no UDF.
    val stmt = statementOf(patientSql(library), "Onset Period Ends")
    assert(stmt.contains("onsetPeriod") && !stmt.contains("cql_") && !stmt.contains("->"), stmt)
  }

  test("an interval promotion whose bound is not read off its source is refused (LANG-INTERVAL, CORE-NO-SILENT-MISLOWER)") {
    val src = interval(dateTime(2026, 1, 1), dateTime(2026, 2, 1))
    val promoted = IntervalPromotion(src, interval(dateTime(2026, 1, 1), Property(Some(src), None, "high")))
    promoted.elmResultType = Some(TypeSpecifier.IntervalOf(TypeSpecifier.Named(dateTimeType)))
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("P", promoted))))
    assert(e.getMessage.contains("whose low is not its source's low"), e.getMessage)
  }

  test("a resource cast to the profile it already has is the resource itself (LANG-CHOICE-MODEL)") {
    val sql = patientSql(normalizedCql(
      """library SelfCast version '1.0.0'
        |using QICore version '6.0.0'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |context Patient
        |define "Cast": [ObservationScreeningAssessment] O where (O as ObservationScreeningAssessment).value is not null
        |define "Uncast": [ObservationScreeningAssessment] O where O.value is not null
        |""".stripMargin))
    // The cast define and the uncast define are one plan, so the uncast define reads the cast define's rows.
    val uncast = statementOf(sql, "Uncast")
    assert(uncast.contains("FROM `Cast`") && !uncast.contains("WHERE"), uncast)
    assert(statementOf(sql, "Cast").contains("__val.valueQuantity IS NULL"), statementOf(sql, "Cast"))
  }

  test("a US Core vital sign's value converts as the choice it is, with no FHIRHelpers call left (LANG-CHOICE-MODEL)") {
    val sql = patientSql(normalizedCql(
      """library Vitals version '1.0.0'
        |using QICore version '6.0.0'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |context Patient
        |define "Tall": [USCoreBodyHeightProfile] H where H.value > 165 'cm'
        |define "Values": [USCoreBodyHeightProfile] H return H.value
        |""".stripMargin))
    for (d <- Seq("Tall", "Values")) {
      val stmt = statementOf(sql, d)
      assert(stmt.contains("valueQuantity") && !stmt.contains("cql_") && !stmt.contains("->"), stmt)
    }
  }
}

/** ARCH-STMT-CUT: a let chain an aggregate reads is stored first. */
@RunWith(classOf[JUnitRunner])
class LetChainCutSpec extends AnyFunSuite {
  /** `depth` lets, each reading the one before three times, or once when `once`. */
  private def chained(depth: Int, distinct: Boolean, once: Boolean = false): Query = {
    val lets = (1 to depth).map { k =>
      val prev: Expr = if (k == 1) AliasRef("X") else QueryLetRef(s"L${k - 1}")
      LetClause(s"L$k", if (once) Add(prev, int("1")) else If(Greater(prev, int("5")), Subtract(prev, int("1")), Add(prev, int("1"))))
    }
    Query(Seq(QuerySource("X", ListExpr(Seq(int("3"), int("9"), int("9"))))), None, Some(QueryLetRef(s"L$depth")),
      returnDistinct = distinct, lets = lets)
  }
  private def statements(q: Query): Seq[String] = {
    val library = lib(edef("D", q))
    PlanEmit.emit(Planner.plan(library), library, SqlEvalEnv(Context.Unfiltered), None).script.statements
      .filterNot(_.isInstanceOf[com.databricks.cql.transpiler.emit.SqlStmt.DropTable]).map(s => s.name + "\n" + SqlRender.render(s))
  }

  test("a let chain whose levels read the level below more than once is stored before the dedup that reads it (ARCH-STMT-CUT)") {
    val cut = statements(chained(4, distinct = true))
    val chain = cut.filter(_.takeWhile(_ != '\n').contains("_let_"))
    assert(chain.size == 1, cut.mkString("\n\n"))
    // The chain's statement holds the lets and no aggregate. The define's statement groups the stored rows.
    assert(!chain.head.contains("GROUP BY") && chain.head.contains("__l3"), chain.head)
    val define = cut.find(_.startsWith("D\n")).getOrElse(fail(cut.mkString("\n\n")))
    assert(define.contains("GROUP BY") && define.contains("_let_") && !define.contains("__l3"), define)
    // The list a `return all` gives is collected per subject, an aggregate too.
    assert(statements(chained(4, distinct = false)).exists(_.takeWhile(_ != '\n').contains("_let_")))
  }

  test("a frame whose levels stack past the depth bound reads the levels below it stored (ARCH-STMT-CUT)") {
    def selects(s: String): Int = "SELECT".r.findAllMatchIn(s).size
    val deep = statements(chained(40, distinct = true))
    // Without the cut one statement holds all 40 levels. With it no statement holds more than the bound allows.
    assert(deep.count(_.takeWhile(_ != '\n').contains("_deep_")) >= 2, deep.mkString("\n\n"))
    assert(deep.forall(selects(_) <= 20), deep.map(s => s"${selects(s)} ${s.takeWhile(_ != '\n')}").mkString("\n"))
    assert(!statements(chained(8, distinct = true)).exists(_.contains("_deep_")))
  }

  test("one let under a dedup, or a chain whose lets read the one before once, is not cut (ARCH-STMT-CUT)") {
    assert(!statements(chained(1, distinct = true)).exists(_.contains("_let_")))
    assert(!statements(chained(4, distinct = true, once = true)).exists(_.contains("_let_")))
  }
}

/** ARCH-OPTIMIZATION-OPTIONAL: the optimization list. Without it the plan is the plain form: each define and each cut is
  * its own statement, named apart. */
@RunWith(classOf[JUnitRunner])
class OptimizationListSpec extends AnyFunSuite {
  private def chain: Query = {
    val lets = (1 to 4).map { k =>
      val prev: Expr = if (k == 1) AliasRef("X") else QueryLetRef(s"L${k - 1}")
      LetClause(s"L$k", If(Greater(prev, int("5")), Subtract(prev, int("1")), Add(prev, int("1"))))
    }
    Query(Seq(QuerySource("X", ListExpr(Seq(int("3"), int("9"), int("9"))))), None, Some(QueryLetRef("L4")),
      returnDistinct = true, lets = lets)
  }
  private def statements(optimizations: Set[com.databricks.cql.env.Config.Optimization]): Seq[(String, String)] = {
    val library = lib(edef("A", chain), edef("B", chain))
    val env = SqlEvalEnv(Context.Unfiltered, com.databricks.cql.env.Config.defaults.copy(optimizations = optimizations))
    PlanEmit.emit(Planner.plan(library), library, env, None).script.statements
      .filterNot(_.isInstanceOf[com.databricks.cql.transpiler.emit.SqlStmt.DropTable]).map(s => s.name -> SqlRender.render(s))
  }

  test("with every optimization one cut is stored and an equal define reads the first (ARCH-OPT-EQUAL-CUTS, ARCH-OPT-EQUAL-DEFINES)") {
    val all = statements(com.databricks.cql.env.Config.Optimization.all)
    assert(all.count(_._1.contains("_let_")) == 1, all.map(_._1))
    val b = all.find(_._1 == "B").getOrElse(fail(all.map(_._1).toString))._2
    assert(!b.contains("GROUP BY"), b)
  }

  test("with none each define computes its rows and stores its own cut under its own name (CONF-GATE-NO-OPTIMIZATIONS)") {
    val none = statements(Set.empty)
    val cuts = none.map(_._1).filter(_.contains("_let_"))
    assert(cuts.size == 2 && cuts.distinct.size == 2, none.map(_._1))
    val b = none.find(_._1 == "B").getOrElse(fail(none.map(_._1).toString))._2
    assert(b.contains("GROUP BY"), b)
  }
}
