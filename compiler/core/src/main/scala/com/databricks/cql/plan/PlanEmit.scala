package com.databricks.cql.plan

import com.databricks.cql.env.Config
import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir.{CodeRef, CqlType, ExpressionDef, Library, Retrieve, ToList, ValueSetRef}
import com.databricks.cql.sema.{FhirModel, ViewSlots}
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.plan.Scalar._
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlNames, SqlRel, SqlScript, SqlStmt}
import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.lower.{SqlEvalEnv, SqlMaterialization, SqlScalarForms, SqlSites}
import com.databricks.cql.transpiler.lower.SqlFrameLowering
import com.databricks.cql.transpiler.lower.SqlFrameLowering.SqlLoweredLibrary
import com.databricks.cql.transpiler.lower.SqlScalarForms._

import scala.collection.mutable

/** ARCH-PLAN-DAG: writes the SQL of a finished [[LibraryPlan]]. The subjects are the base view, as for every
  * lowering. Each define is a view of one row per subject: its value as `__val`. A list define's value is its array.
  *
  * Every statement computes values over the rows of one input (a [[Frame]]): the base view, or a relation's rows. The
  * input is joined flat, on the subject, to each define value and each reduction the values read. A value a form reads
  * several times is a column one level below its readers, and the columns of one dependency level are bound in one
  * `SELECT`. A relation is a statement of rows `(__subject_id, __ordinal, __val)` (DATA-LIST-ENCODING), and a
  * reduction groups such rows by subject. The result has the encoding every reader expects (`SqlLoweredLibrary`). */
object PlanEmit {

  private val Subject = SystemColumns.SubjectId
  private val Ordinal = SystemColumns.Ordinal
  private val Value   = SystemColumns.Val
  /** ARCH-STMT-CUT, depth: the most analyzer iterations a frame's levels may stack before the levels below are stored.
    * Spark analyses N nested levels in about N + 3 iterations, and the bound is 25, so a statement holds about 22
    * levels. The 6 left over are for what the statement's readers add on top. */
  private val MaxDepth = 16

  /** ARCH-OPTIMIZATION-OPTIONAL: whether the run applies optimization `o`. */
  private def on(o: Config.Optimization)(implicit env: SqlEvalEnv): Boolean = env.config.optimizations.contains(o)

  def emit(plan: LibraryPlan, lib: Library, env: SqlEvalEnv, target: Option[String]): SqlLoweredLibrary = {
    implicit val runEnv: SqlEvalEnv = env
    val prefix = env.config.objectPrefix
    val base = SqlSites.baseView(prefix)
    val stmts = mutable.ArrayBuffer[SqlStmt](SqlStmt.CreateView(base, SqlSites.baseRel(env, lib)))
    val decisions = mutable.ArrayBuffer(SqlMaterialization.Decision(base, "view", "base"))
    // DATA-MATERIALIZE-POLICY: each define is a view or a stored barrier, as the policy decides for either lowering.
    // DATA-MATERIALIZE-STORAGE: a define stored as a `table` is `<schema>.<object>`, the name its readers read, and the
    // result reports it (`storedObjects`) so a consumer reads it there too.
    val storedDefines = mutable.LinkedHashSet.empty[String]
    val storedObjects = mutable.LinkedHashMap.empty[String, String]
    val bodies = lib.statements.collect { case d: ExpressionDef => d.name -> d.expression }.toMap
    val relDefs = plan.defines.collect { case RowsDefine(n, _) => n }.toSet
    // PIPE-SQL-DAG-REUSE: on the pipeline cut a reader reads a stored define by its published dataset, so each stored
    // define is its own recipe and its readers' recipes read it, as under the array lowering.
    def ref(define: String, obj: String): String =
      if (env.cutSiblings.isDefined && storedDefines.contains(define))
        SqlNames.datasetName(define, env.datasetNameCtx.getOrElse(throw new IllegalStateException(
          "a pipeline cut has a dataset naming context")))
      else storedObjects.getOrElse(obj, obj)
    implicit val intervals: Intervals = plan.intervals
    val emitter = new Emitter(prefix, base, lib, env, ref)
    // ARCH-STMT-CUT: one computation is one statement. A define whose relation is an earlier define's (two spellings
    // of one expression) reads that define's rows.
    val emitted = mutable.HashMap[SqlRel, (String, String)]()
    plan.defines.foreach { d =>
      emitter.define = d.name
      emitter.shared = shared(d)
      val (obj, computed) = d match {
        case ValueDefine(name, v) =>
          val f = emitter.overBase
          val value = f.sql(v)
          SqlNames.obj(name, prefix) -> SqlRel.Select(Seq(SqlRel.Proj(Col(Subject)), SqlRel.Proj(value, Some(Value))),
            f.fromFor(Some(Set(Subject) ++ value.colRefs)))
        // A list of resources is stored as its rows, `(__subject_id, __ordinal, __val)`, as the array lowering stores it.
        case RowsDefine(name, rows) => SqlNames.rel(name, prefix) -> emitter.relation(rows)
      }
      val (materialize, reason) =
        bodies.get(d.name).fold((false, "scalar"))(SqlMaterialization.decide(d.name, _, relDefs, env))
      val cols = d match { case _: RowsDefine => Seq(Subject, Ordinal, Value); case _ => Seq(Subject, Value) }
      val rel = emitted.get(computed).filter(_ => on(Config.Optimization.EqualDefines)) match {
        // A define equal to earlier ones reads the latest of them, so no two read the same statement as their whole
        // body: one computation, and one read of it per define (CONF-GATE-STRUCTURE).
        case Some((last, lastObj)) =>
          emitted(computed) = (d.name, obj)
          SqlRel.Select(cols.map(c => SqlRel.Proj(Col(c))), SqlRel.TableRef(ref(last, lastObj)))
        case None =>
          emitted(computed) = (d.name, obj)
          // ARCH-STMT-CUT: a let chain an aggregate reads is stored first. A rows define that is not stored is read by
          // its readers' aggregates.
          val own = emitter.cutChains(emitter.readingDeepInputs(computed),
            underAggregate = d.isInstanceOf[RowsDefine] && !materialize)
          // A stored define whose relation an earlier cut stores reads that cut.
          emitter.storedAs(own).filter(_ => materialize && on(Config.Optimization.EqualDefines))
            .fold(own)(n => SqlRel.Select(cols.map(c => SqlRel.Proj(Col(c))), SqlRel.TableRef(n)))
      }
      val (out, kind) = SqlMaterialization.stored(obj, rel, materialize, env)
      // ARCH-STMT-CUT: the statements cut below this define come first, in the order their readers need them.
      stmts ++= emitter.takeCuts()
      stmts ++= out
      decisions += SqlMaterialization.Decision(obj, kind, reason)
      if (materialize) storedDefines += d.name
      out.collect { case SqlStmt.Table(n, _) if env.qualifiesTables => storedObjects(obj) = n }
      // A later cut whose relation this stored define's is reads the define.
      if (materialize) emitter.stores(rel, ref(d.name, obj))
    }
    val tgtObj = target.orElse(plan.defines.lastOption.map(_.name))
      .map(n => if (relDefs.contains(n)) SqlNames.rel(n, prefix) else SqlNames.obj(n, prefix)).getOrElse(base)
    val rowsDefines = relDefs
    SqlLoweredLibrary(SqlScript(stmts.toSeq, storedObjects.getOrElse(tgtObj, tgtObj)), plan.defines.map(_.name),
      relationDefines = rowsDefines, listDefines = rowsDefines.map(_ -> false).toMap, objectPrefix = prefix,
      decisions = decisions.toSeq, materializedDefines = storedDefines.toSet, storedObjects = storedObjects.toMap,
      evaluationOffset = env.config.evaluationOffset, cuts = emitter.cutList,
      // A rows define's value type is its element's (`SqlLoweredLibrary.valueTypes`).
      valueTypes = plan.defines.map {
        case RowsDefine(n, rows) => n -> rows.elem
        case d                   => d.name -> d.tpe
      }.toMap)
  }

  /** Whether reduction `r` is a Min or Max of Dates or DateTimes whose precision can vary, which folds the values in order
    * (HL7 CQL 1.5.3 Reference, Aggregate Functions, Min and Max). A type of one precision compares with certainty. */
  private def foldsMinMax(r: Reduce): Boolean = (r.kind == Reduction.Min || r.kind == Reduction.Max) && (r.tpe match {
    case DateType(None) | DateTimeType(None) => true
    case _                                   => false
  })

  /** The parameters of the Min and Max fold and of the Product fold: the running value and the next one. */
  private val FoldAcc = "__acc"
  private val FoldNext = "__x"

  /** ARCH-PLAN-DAG (plan section 5, part 2): the scalar nodes of define `d`'s plan with two or more readers there. A
    * frame binds each such value as one column below its readers, so a value read several times is computed once and
    * its SQL is written once. Each define is its own statement, so a value two defines read once each is no column:
    * it is computed once in each, and a column of its own would only add a level. */
  private def shared(d: DefinePlan): Set[Scalar] = {
    val readers = mutable.HashMap[Scalar, Int]().withDefaultValue(0)
    val seenS = mutable.HashSet[Scalar]()
    val seenR = mutable.HashSet[Rel]()
    def child(c: Scalar): Unit = { readers(c) += 1; scalar(c) }
    def scalar(x: Scalar): Unit = if (seenS.add(x)) x match {
      case Op(_, args, _)        => args.foreach(child)
      case MakeList(es, _)       => es.foreach(child)
      case Reduce(_, r, args, _) => args.foreach(child); rel(r)
      case _                     => ()
    }
    def rel(r: Rel): Unit = if (seenR.add(r)) r match {
      case Rel.Unnest(l, _)          => child(l)
      case Rel.Filter(in, _, p)      => rel(in); child(p)
      case Rel.Map(in, _, v, _)      => rel(in); child(v)
      case Rel.Sort(in, _, ks)       => rel(in); ks.foreach(k => child(k.key))
      case Rel.Distinct(in)          => rel(in)
      case Rel.Concat(l, x, _)       => rel(l); rel(x)
      case Rel.InValueSet(in, _)     => rel(in)
      case Rel.Flatten(in, _)        => rel(in)
      case Rel.Collapse(in, _)       => rel(in)
      case Rel.Follow(_, ref)        => child(ref)
      case Rel.Except(l, x)          => rel(l); rel(x)
      case Rel.Intersect(l, x)       => rel(l); rel(x)
      case Rel.Product(srcs, _)      => srcs.foreach { case (_, x) => rel(x) }
      case Rel.Fold(in, _, _, start, step, _, _) => rel(in); child(start); child(step)
      case _: Rel.Scan | _: Rel.Rows => ()
    }
    d match {
      case ValueDefine(_, v) => scalar(v)
      case RowsDefine(_, r)  => rel(r)
    }
    readers.collect { case (n, k) if k > 1 => n }.toSet
  }

  /** Whether the plan knows the Spark SQL type of a value of type `t`: not a resource, nor a value that holds one. */
  private def typed(t: CqlType): Boolean = t match {
    case TupleType(es)   => es.forall { case (_, et) => typed(et) }
    case ListType(e)     => typed(e)
    case IntervalType(p) => typed(p)
    case t if Planner.isCode(t) => true
    case NamedType(_) | AnyType | _: ChoiceType => false
    case _               => true
  }

  /** The column a define read is joined as. */
  private def column(define: String): String = "__d_" + SqlNames.sanitize(define)

  /** The Spark SQL type of a value of CQL type `t`. */
  private[plan] def sqlType(t: CqlType)(implicit iv: Intervals): String = t match {
    case BooleanType => "BOOLEAN"
    case IntegerType => "INT"
    case LongType    => "BIGINT"
    case DecimalType => "DECIMAL(28,8)"
    case ListType(e) => s"ARRAY<${sqlType(e)}>"
    case t if Planner.isTemporal(t) => TemporalForms.SqlType
    // LANG-INTERVAL: the bounds as given, then as they count, or only as they count ([[Intervals]]).
    case IntervalType(p) if iv.asGiven => s"STRUCT<low: ${sqlType(p)}, high: ${sqlType(p)}, start: ${sqlType(p)}, end: ${sqlType(p)}>"
    case IntervalType(p) => s"STRUCT<low: ${sqlType(p)}, high: ${sqlType(p)}>"
    case TupleType(es)   => es.map { case (n, et) => s"$n: ${sqlType(et)}" }.mkString("STRUCT<", ", ", ">")
    case _: QuantityType => QuantityForms.SqlType
    case RatioType => QuantityForms.RatioSqlType
    case t if Planner.isCode(t) => SqlScalarForms.codeSparkType
    case _           => "STRING" // a value of unknown type is null
  }

  private def proj(e: SqlExpr, as: String): SqlRel.Proj = SqlRel.Proj(e, Some(as))

  /** The Spark SQL type of a value of CQL type `t` in the result encoding: a Date or DateTime as its text. */
  private def storedType(t: CqlType)(implicit iv: Intervals): String = t match {
    // A tagged choice: its tag and one field per member, each in its stored type.
    case c @ ChoiceType(_) if Planner.isTaggedChoice(c) =>
      (s"${SystemColumns.Choice}: STRING" +: Planner.choiceMemberTypes(c).map(m =>
        s"${SqlScalarForms.choiceSlotOf(Planner.tagOf(m))}: ${storedType(m)}")).mkString("STRUCT<", ", ", ">")
    case _ if Planner.isTemporal(t) => "STRING"
    case IntervalType(p)            => s"STRUCT<low: ${storedType(p)}, high: ${storedType(p)}>"
    case TupleType(es)              => es.map { case (n, et) => s"$n: ${storedType(et)}" }.mkString("STRUCT<", ", ", ">")
    case ListType(e)                => s"ARRAY<${storedType(e)}>"
    case other                      => sqlType(other)
  }

  /** EXEC-CANON-TYPE: value `v` of type `t` in the result encoding, a date-time in the evaluation offset (`offset`
    * minutes, LANG-EVALUATION-OFFSET). `bind` makes an expression read several times one column. A list of temporal
    * values inside a value has no form without a lambda. */
  private def toStored(t: CqlType, v0: SqlExpr, k: TemporalForms.Known, offset: Int,
                       bind: SqlExpr => SqlExpr)(implicit iv: Intervals): SqlExpr = t match {
    case _ if !Planner.published(t, iv) => v0
    case _ if Planner.isTemporal(t)     => TemporalForms.toStored(v0, k, offset, bind)
    // LANG-INTERVAL: an interval is published as its bounds as they count.
    case IntervalType(p) =>
      val v = bind(v0)
      def point(x: SqlExpr) = if (Planner.isTemporal(p)) TemporalForms.toStored(x, TemporalForms.Unknown, offset, bind) else x
      SqlExpr.Case(Seq(v.isNull -> Null), Some(Struct(Seq(
        "low" -> point(Field(v, iv.counted(high = false))), "high" -> point(Field(v, iv.counted(high = true)))))))
    case TupleType(es) =>
      val v = bind(v0)
      SqlExpr.Case(Seq(v.isNull -> Null), Some(Struct(es.map { case (n, et) =>
        n -> toStored(et, Field(v, n), TemporalForms.Unknown, offset, bind) })))
    // A tagged choice: its tag, and each member in its stored form.
    case c @ ChoiceType(_) if Planner.isTaggedChoice(c) =>
      val v = bind(v0)
      SqlExpr.Case(Seq(v.isNull -> Null), Some(Struct((SystemColumns.Choice -> Field(v, SystemColumns.Choice)) +:
        Planner.choiceMemberTypes(c).map(m => SqlScalarForms.choiceSlotOf(Planner.tagOf(m)) ->
          toStored(m, Field(v, SqlScalarForms.choiceSlotOf(Planner.tagOf(m))), TemporalForms.Unknown, offset, bind)))))
    case other => throw UnsupportedNode("List", s"a ${other.show} of Date or DateTime values inside a value")
  }

  /** EXEC-CANON-TYPE: value `v`, read from a define's result, typed again as a value of type `t`. */
  private def fromStored(t: CqlType, v0: SqlExpr, bind: SqlExpr => SqlExpr)(implicit iv: Intervals): SqlExpr = t match {
    case _ if !Planner.published(t, iv) => v0
    case _ if Planner.isTemporal(t)     => TemporalForms.fromStored(v0, bind)
    // A published interval holds its bounds as they count, read back as its bounds as given too.
    case IntervalType(p) =>
      val v = bind(v0)
      def point(x: SqlExpr) = if (Planner.isTemporal(p)) bind(TemporalForms.fromStored(x, bind)) else x
      val (lo, hi) = (point(Field(v, "low")), point(Field(v, "high")))
      val bounds = Seq("low" -> lo, "high" -> hi) ++ (if (iv.asGiven) Seq("start" -> lo, "end" -> hi) else Nil)
      SqlExpr.Case(Seq(v.isNull -> Null), Some(Struct(bounds)))
    case TupleType(es) =>
      val v = bind(v0)
      SqlExpr.Case(Seq(v.isNull -> Null), Some(Struct(es.map { case (n, et) => n -> fromStored(et, Field(v, n), bind) })))
    // A tagged choice: its tag, and each member read back from its field.
    case c @ ChoiceType(_) if Planner.isTaggedChoice(c) =>
      val v = bind(v0)
      SqlExpr.Case(Seq(v.isNull -> Null), Some(Struct((SystemColumns.Choice -> Field(v, SystemColumns.Choice)) +:
        Planner.choiceMemberTypes(c).map(m => SqlScalarForms.choiceSlotOf(Planner.tagOf(m)) ->
          fromStored(m, Field(v, SqlScalarForms.choiceSlotOf(Planner.tagOf(m))), bind)))))
    case other => throw UnsupportedNode("List", s"a ${other.show} of Date or DateTime values inside a value")
  }

  /** What the compiler knows of temporal value `s` before it runs (`TemporalForms.Known`). A literal has a fixed
    * precision, and a Date or a value read from a define's result has no offset. */
  private def known(s: Scalar): TemporalForms.Known = s match {
    case Const(Struct(fs), _) =>
      TemporalForms.Known(fs.collectFirst { case ("p", Lit(n)) => n.toInt },
        fs.exists { case ("off", Cast(Null, _)) => true; case _ => false })
    case DefineValue(_, _) | Op(ScalarOp.DateFrom, _, _) => TemporalForms.Known(None, noOffset = true)
    case _ if s.tpe.isInstanceOf[DateType] || s.tpe.isInstanceOf[TimeType] => TemporalForms.Known(None, noOffset = true)
    case _                                               => TemporalForms.Unknown
  }

  private def outcome(op: ScalarOp): TemporalForms.Outcome = op match {
    case ScalarOp.Less           => TemporalForms.Less
    case ScalarOp.LessOrEqual    => TemporalForms.LessOrEqual
    case ScalarOp.Greater        => TemporalForms.Greater
    case ScalarOp.GreaterOrEqual => TemporalForms.GreaterOrEqual
    case ScalarOp.Equal          => TemporalForms.Equal
    case ScalarOp.NotEqual       => TemporalForms.NotEqual
    case other                   => throw new IllegalArgumentException(s"$other is no comparison")
  }
  private val subjectCol = SqlRel.Proj(Col(Subject))
  private val ordinalCol = SqlRel.Proj(Col(Ordinal))
  private val valueCol   = SqlRel.Proj(Col(Value))

  /** The bound columns of one frame. A value bound twice is one column. A column's level is one above the highest
    * level of the bound columns it reads, so each level reads only the levels below it. */
  private final class Columns(tag: String) {
    private val bound = mutable.LinkedHashMap[SqlExpr, (String, Int)]()
    private val levelOf = mutable.HashMap[String, Int]()
    /** Columns an input already has: those an earlier frame over the same rows bound. */
    private val inherited = mutable.HashMap[SqlExpr, String]()

    /** The columns `earlier` bound are columns of this frame's input. */
    def inherit(earlier: Columns): Unit = {
      inherited ++= earlier.inherited
      earlier.bound.foreach { case (e, (n, _)) => inherited(e) = n }
    }

    def bind(e: SqlExpr): SqlExpr = e match {
      case _: Col | _: Lit => e
      case _ if inherited.contains(e) => Col(inherited(e))
      case _ =>
        val (name, _) = bound.getOrElseUpdate(e, {
          val n = s"__c$tag${bound.size}"
          val level = 1 + e.colRefs.iterator.map(levelOf.getOrElse(_, 0)).foldLeft(0)(math.max)
          levelOf(n) = level
          (n, level)
        })
        Col(name)
    }

    /** The bound columns by level, lowest first. */
    def levels: Seq[Seq[(String, SqlExpr)]] =
      bound.toSeq.groupBy(_._2._2).toSeq.sortBy(_._1).map(_._2.map { case (e, (n, _)) => n -> e })
  }

  /** The key column of the rows of query binder `b` a relation depends on: its ordinal there. */
  private def keyOf(b: String): String = "__k_" + SqlNames.sanitize(b)
  /** The column that carries the value query binder `b` is bound to. */
  private def valueOf(b: String): String = "__v_" + SqlNames.sanitize(b)

  /** ARCH-PLAN-DAG (plan section 3.4, decorrelation into joins): the enclosing query binders a relation depends on, in
    * order. Its rows are keyed by the subject and one key column per binder, the ordinal of the enclosing row, and
    * carry each binder's value as a column. `lift` holds those keys and values for every enclosing row; a relation
    * that depends on none of them is joined to it on the subject. An empty scope is a relation per subject. */
  private final case class Scope(binders: Seq[String], lift: Option[SqlRel]) {
    def keys: Seq[String] = Subject +: binders.map(keyOf)
    def carried: Seq[String] = binders.map(valueOf)
    def columns: Seq[SqlRel.Proj] = (keys ++ carried).map(c => SqlRel.Proj(Col(c)))
  }
  private val NoScope = Scope(Nil, None)

  /** The query binders that decide which value each ordinal of `rel`'s rows stands for. A scan, a define's rows and a
    * retrieve's resources number their rows once for all enclosing rows, and a follow's rows take the ordinal of the
    * resource they follow, so none depends on an enclosing row. A filter and a value-set test keep the ordinals of their
    * input, a map keeps them with the value it computes, and an unnest numbers its list's elements. Any other relation
    * numbers its rows
    * within each enclosing row, so it depends on every binder it reads. */
  private def ordinalReads(rel: Rel): Set[String] = rel match {
    case Rel.Scan(_, _) | Rel.Rows(_, _) | Rel.Follow(_, _) => Set.empty
    case Rel.Filter(in, _, _)                               => ordinalReads(in)
    case Rel.InValueSet(in, _)                              => ordinalReads(in)
    case Rel.Map(in, a, value, _)                           => ordinalReads(in) ++ (value.free - a)
    case Rel.Unnest(list, _)                                => list.free
    case other                                              => other.free
  }

  /** `ref(define, object)` is the name a reader reads define `define`'s object by. */
  private final class Emitter(prefix: String, base: String, lib: Library, env: SqlEvalEnv,
                              ref: (String, String) => String)(implicit iv: Intervals) {
    private implicit val runEnv: SqlEvalEnv = env
    /** LANG-EVALUATION-OFFSET: the run's evaluation offset in minutes, a literal in the SQL. */
    private val offset = env.config.evaluationOffset.minutes
    /** The define being emitted, which names the statements cut below it. */
    var define: String = ""
    /** BIND-CALL-SITE, BIND-RETRIEVE-REQUEST: the env a site of [[define]] is recorded under, so the site names its
      * define and library and carries the parameters the define reads, as under the array lowering. */
    private def siteEnv: SqlEvalEnv = env.copy(currentDefine = Some(define))
    /** The values of [[define]]'s plan with two or more readers there ([[PlanEmit.shared]]). */
    var shared: Set[Scalar] = Set.empty
    private val cuts = mutable.ArrayBuffer[SqlStmt]()
    private val cutsMade = mutable.ArrayBuffer[SqlFrameLowering.Cut]()
    /** Every statement cut, in dependency order. */
    def cutList: Seq[SqlFrameLowering.Cut] = cutsMade.toList
    private val cutNames = mutable.HashMap[SqlRel, SqlRel]()
    /** Each frame input written as a common table expression, by name, in the order they were named. */
    private val cteInputs = mutable.LinkedHashMap[String, SqlRel]()
    /** The columns of each table a frame can read by name: the base, and each cut, by the name its readers read. */
    private val tableColumns = mutable.HashMap[String, Seq[String]]()
    tableColumns(base) = columnsOf(SqlSites.baseRel(env, lib))

    /** The columns relation `rel` gives, by name, with `local` the common table expressions in scope. Every relation
      * the plan writes names its columns, so a level of bound columns lists them, never `*`: Spark's analyzer resolves
      * a `*` of a nested select in an iteration of its own, and a level per bound value reaches its bound. */
    private def columnsOf(rel: SqlRel, local: Map[String, SqlRel] = Map.empty): Seq[String] = rel match {
      case SqlRel.Select(projs, from, _, _, _, _, _, _) => projs.flatMap {
        case SqlRel.Proj(Col("*"), None)      => columnsOf(from, local)
        case SqlRel.Proj(_, Some(n))          => Seq(n)
        case SqlRel.Proj(Col(n), None)        => Seq(n)
        case SqlRel.Proj(Field(_, n), None)   => Seq(n)
        case p => throw new IllegalStateException(s"a projection whose column name is not known: $p")
      }
      case SqlRel.AliasRel(r, _) => columnsOf(r, local)
      case SqlRel.Join(l, r, kind, _, using) => kind match {
        case SqlRel.JoinKind.LeftSemi | SqlRel.JoinKind.LeftAnti => columnsOf(l, local)
        case _ => (columnsOf(l, local) ++ columnsOf(r, local)).distinct
      }
      case SqlRel.LateralView(in, _, _, cols, _) => columnsOf(in, local) ++ cols
      case SqlRel.With(ctes, body)               => columnsOf(body, local ++ ctes)
      // The recursive relation's columns are the ones it names.
      case SqlRel.Recursive(ins, n, cs, _, _, _, body) =>
        columnsOf(body, local ++ ins + (n -> SqlRel.Select(cs.map(c => SqlRel.Proj(Col(c))), SqlRel.OneRow)))
      case SqlRel.UnionAll(parts)                => columnsOf(parts.head, local)
      case SqlRel.OneRow                         => Nil
      case SqlRel.TableRef(n) => local.get(n).orElse(cteInputs.get(n)).map(columnsOf(_, local))
        .orElse(tableColumns.get(n)).getOrElse(throw new IllegalStateException(s"a table whose columns are not known: $n"))
    }

    /** The first 4 bytes of the SHA-256 of `rel`'s text, in hex. */
    private def contentHash(rel: SqlRel): String =
      java.security.MessageDigest.getInstance("SHA-256")
        .digest(com.databricks.cql.transpiler.emit.SqlRender.renderRel(rel, 0).getBytes("UTF-8"))
        .take(4).map(b => f"${b & 0xff}%02x").mkString

    /** ARCH-STMT-CUT: `rel` as a stored statement of its own, named by its define and its content, and the relation its
      * reader reads it by. Equal relations are one statement. */
    private def cut(kind: String, original: SqlRel): SqlRel = {
      // ARCH-STMT-CUT, depth: a frame input a deep cut reads as a common table expression is stored first,
      // `<define>_in_<hash>`, as for a let chain. The levels a define cuts deep read their input in several statements,
      // and each would compute it again. The define's own statement reads it stored too ([[readingDeepInputs]]).
      val read =
        if (kind == "deep") { storeInputs(original, deepInputs); readingStored(original, deepInputs) } else original
      // A relation is stored under binder columns named by its content, so equal relations under other binder names
      // are one statement, and each reader reads it back under its own names.
      val (rel0, renamed) = BinderColumns.canonical(cutChains(read, underAggregate = false))
      BinderColumns.readBack(storedCut(kind, rel0), columnsOf(original), renamed)
    }

    /** The frame inputs the deep cuts of [[define]] store, by name. */
    private val deepInputs = mutable.LinkedHashMap[String, SqlRel]()

    /** `rel`, a relation of [[define]], reading each frame input a deep cut of it stores by its stored name. */
    def readingDeepInputs(rel: SqlRel): SqlRel = if (deepInputs.isEmpty) rel else readingStored(rel, deepInputs)

    /** Each relation a statement stores, by the name its readers read: the cuts, and the stored defines. */
    private val storedRels = mutable.HashMap[SqlRel, String]()
    /** The name of the stored statement that stores `rel`, if one does. */
    def storedAs(rel: SqlRel): Option[String] = storedRels.get(rel)
    /** Records that the statement its readers read as `name` stores `rel`. */
    def stores(rel: SqlRel, name: String): Unit = if (!storedRels.contains(rel)) {
      storedRels(rel) = name
      tableColumns.getOrElseUpdate(name, columnsOf(rel))
    }

    private def storedCut(kind: String, rel0: SqlRel): SqlRel =
      if (on(Config.Optimization.EqualCuts)) cutNames.getOrElseUpdate(rel0, storeCut(kind, rel0)) else storeCut(kind, rel0)

    private def storeCut(kind: String, rel0: SqlRel): SqlRel = {
      // A cut statement holds the common table expressions it reads, so it stands alone.
      def closure(names: Set[String]): Set[String] = {
        val next = names ++ names.flatMap(n => cteInputs.get(n).toSeq.flatMap(com.databricks.cql.transpiler.emit.SqlRender.tableRefs))
          .filter(cteInputs.contains)
        if (next == names) names else closure(next)
      }
      val needed = closure(com.databricks.cql.transpiler.emit.SqlRender.tableRefs(rel0).filter(cteInputs.contains))
      val rel = if (needed.isEmpty) rel0
        else SqlRel.With(cteInputs.toSeq.filter(c => needed(c._1)), SqlRel.Select(Seq(SqlRel.Proj(Col("*"))), rel0))
      // A relation a stored define already stores is read from it: one computation is one statement.
      storedRels.get(rel).filter(_ => on(Config.Optimization.EqualDefines)).map(SqlRel.TableRef).getOrElse(newCut(kind, rel))
    }

    private def newCut(kind: String, rel: SqlRel): SqlRel = {
      // Without ARCH-OPT-EQUAL-CUTS two cuts may have equal SQL, so each is numbered too.
      val hash = contentHash(rel) + (if (on(Config.Optimization.EqualCuts)) "" else s"_${cutsMade.size}")
      val name = (if (prefix.isEmpty) "" else prefix + "__") + s"${SqlNames.sanitize(define)}_${kind}_$hash"
      val (out, _) = SqlMaterialization.stored(name, rel, materialize = true, env)
      cuts ++= out
      // EMIT-SQL-CUT-RECIPE: on the pipeline cut a reader reads the cut by the name of its own recipe, the owning
      // define's dataset name and the cut's, so the cut is stored before its readers run and never folded into them.
      val published = env.datasetNameCtx.filter(_ => env.cutSiblings.isDefined)
        .map(ctx => SqlNames.datasetName(define, ctx) + s"__${kind}_$hash")
      cutsMade += SqlFrameLowering.Cut(name, published, define)
      val readAs = published.getOrElse(if (env.qualifiesTables) env.storedName(name) else name)
      tableColumns(readAs) = columnsOf(rel)
      storedRels(rel) = readAs
      SqlRel.TableRef(readAs)
    }

    /** ARCH-STMT-CUT, rule 3: `from` with the predicate `p` as column `__keep`, read through a generator. A `WHERE __keep`
      * over it is not pushed down: Spark pushes a predicate through projections by copying each column's expression
      * into it, so a predicate on a value made in the statement grows with the statement.
      *
      * `p` is a column of a select below the generator, and the generator reads that one column. Spark 4.1 loses a
      * column above a generator that reads two fields of one struct beside another column: nested schema pruning puts a
      * projection of the fields below the generator, and the generator keeps its list of the child columns it does not
      * give, which then names the wrong ones (INTERNAL_ERROR_ATTRIBUTE_NOT_FOUND once rows exist). */
    private def kept(from: SqlRel, p: SqlExpr): SqlRel =
      SqlRel.LateralView(
        SqlRel.AliasRel(SqlRel.Select(columnsOf(from).map(c => SqlRel.Proj(Col(c))) :+ proj(p, "__pred"), from), "__kp"),
        Call("explode", Seq(Call("array", Seq(Col("__pred"))))), "__k", Seq("__keep"))

    /** ARCH-STMT-CUT, depth: the analyzer iterations `rel` costs, by the weights measured on Spark. A
      * nested SELECT costs 1, a posexplode or explode 2 and another generator 3. A join in a flat FROM costs nothing more
      * than its deeper side, and a common table expression costs what its body costs. */
    private def depthOf(rel: SqlRel): Int = {
      val known = depths.get(rel)
      if (known != null) known.intValue
      else {
        val d = rel match {
          case s: SqlRel.Select           => 1 + depthOf(s.from)
          case SqlRel.AliasRel(r, _)      => depthOf(r)
          case SqlRel.Join(l, r, _, _, _) => math.max(depthOf(l), depthOf(r))
          case SqlRel.UnionAll(parts)     => parts.map(depthOf).max
          case lv: SqlRel.LateralView =>
            depthOf(lv.input) + (lv.generator match {
              case Call("posexplode" | "explode" | "posexplode_outer" | "explode_outer", _) => 2
              case _                                                                         => 3
            })
          case SqlRel.With(ctes, body) => (body +: ctes.map(_._2)).map(depthOf).max
          case SqlRel.Recursive(ins, _, _, _, a, st, body) => 1 + (Seq(a, st, body) ++ ins.map(_._2)).map(depthOf).max
          case SqlRel.TableRef(n)      => cteInputs.get(n).fold(0)(depthOf)
          case SqlRel.OneRow           => 0
        }
        depths.put(rel, d)
        d
      }
    }
    private val depths = new java.util.IdentityHashMap[SqlRel, Integer]()

    /** The statements cut since the last call, in dependency order. */
    def takeCuts(): Seq[SqlStmt] = { val out = cuts.toList; cuts.clear(); deepInputs.clear(); out }

    /** ARCH-STMT-CUT, a change of grain: `rel` with each let chain an aggregate reads stored first, the aggregate
      * reading the stored rows. A chain is two or more levels in a row that each read a column the level below computes
      * more than once ([[chainDepth]]). An optimizer that inlines such a chain into its aggregate copies each level once
      * per read, so its work grows with the product of the reads, though the plan it ends with stays small. A GROUP BY
      * or DISTINCT is an aggregate. `underAggregate` is true when `rel` is read by one: a rows define that is not
      * stored is, since its readers collect its rows per subject. */
    def cutChains(rel: SqlRel, underAggregate: Boolean): SqlRel = {
      // A frame input a cut chain reads as a common table expression would have readers in two statements, the cut and
      // `rel`, so it is a stored statement too, `<define>_in_<hash>`, and both read it.
      val inputs = mutable.LinkedHashMap[String, SqlRel]()
      val out = chains(rel, underAggregate, inputs)
      if (inputs.isEmpty) out else readingStored(out, inputs)
    }

    private def chains(rel: SqlRel, underAggregate: Boolean, inputs: mutable.LinkedHashMap[String, SqlRel]): SqlRel =
      rel match {
        case s: SqlRel.Select =>
          val aggregate = s.groupBy.nonEmpty || s.distinct
          if (underAggregate && !aggregate && chainDepth(s) >= 2) {
            storeInputs(s, inputs)
            cut("let", readingStored(s, inputs))
          } else s.copy(from = chains(s.from, underAggregate || aggregate, inputs))
        case SqlRel.AliasRel(r, a)              => SqlRel.AliasRel(chains(r, underAggregate, inputs), a)
        case SqlRel.Join(l, r, kind, on, using) =>
          SqlRel.Join(chains(l, underAggregate, inputs), chains(r, underAggregate, inputs), kind, on, using)
        case SqlRel.UnionAll(parts)             => SqlRel.UnionAll(parts.map(chains(_, underAggregate, inputs)))
        case lv: SqlRel.LateralView             => lv.copy(input = chains(lv.input, underAggregate, inputs))
        case SqlRel.With(ctes, body)            => SqlRel.With(ctes, chains(body, underAggregate, inputs))
        // A recursive step reads the rows of the step before it, so no part of it is a statement of its own.
        case r: SqlRel.Recursive                => r
        case other                              => other
      }

    /** Stores each frame input `rel` reads as a common table expression, and each one those read, the inputs first. */
    private def storeInputs(rel: SqlRel, inputs: mutable.LinkedHashMap[String, SqlRel]): Unit =
      com.databricks.cql.transpiler.emit.SqlRender.tableRefs(rel).filter(n => cteInputs.contains(n) && !inputs.contains(n))
        .toSeq.sorted.foreach { n =>
          val body = cteInputs(n)
          storeInputs(body, inputs)
          if (!inputs.contains(n)) inputs(n) = storedCut("in", readingStored(body, inputs))
        }

    /** `rel` reading each stored input by its stored name, with no common table expression of its own for it. */
    private def readingStored(rel: SqlRel, inputs: collection.Map[String, SqlRel]): SqlRel = {
      def go(r: SqlRel): SqlRel = r match {
        case SqlRel.TableRef(n)                 => inputs.getOrElse(n, r)
        case s: SqlRel.Select                   => s.copy(from = go(s.from))
        case SqlRel.AliasRel(x, a)              => SqlRel.AliasRel(go(x), a)
        case SqlRel.Join(l, x, kind, on, using) => SqlRel.Join(go(l), go(x), kind, on, using)
        case SqlRel.UnionAll(parts)             => SqlRel.UnionAll(parts.map(go))
        case lv: SqlRel.LateralView             => lv.copy(input = go(lv.input))
        case SqlRel.With(ctes, body) =>
          val kept = ctes.filterNot(c => inputs.contains(c._1)).map { case (n, x) => n -> go(x) }
          if (kept.isEmpty) go(body) else SqlRel.With(kept, go(body))
        case SqlRel.Recursive(ins, n, cs, level, a, st, body) =>
          SqlRel.Recursive(ins.map { case (m, x) => m -> go(x) }, n, cs, level, go(a), go(st), go(body))
        case SqlRel.OneRow                      => r
      }
      go(rel)
    }

    /** The number of levels in a row, from `s` down, that each read a column the level below computes more than once.
      * An aggregate ends the chain. */
    private def chainDepth(s: SqlRel.Select): Int = {
      val below = s.from match {
        case SqlRel.AliasRel(c: SqlRel.Select, _) => Some(c)
        case c: SqlRel.Select                    => Some(c)
        case _                                   => None
      }
      below.filter(c => c.groupBy.isEmpty && !c.distinct) match {
        case Some(c) =>
          val computed = c.projections.collect { case SqlRel.Proj(e, Some(n)) if e != Col(n) => n }.toSet
          val reads = mutable.HashMap[String, Int]().withDefaultValue(0)
          def count(x: Any): Unit = x match {
            case Col(n)         => reads(n) += 1
            case _: String      => ()
            case i: Iterable[_] => i.foreach(count)
            case p: Product     => p.productIterator.foreach(count)
            case _              => ()
          }
          s.projections.foreach(p => count(p.expr)); s.where.foreach(count)
          if (computed.exists(reads(_) > 1)) 1 + chainDepth(c) else 0
        case None => 0
      }
    }

    def overBase: Frame = new Frame(SqlRel.TableRef(base), onBase = true, None, NoScope, Set.empty)
    def over(rel: SqlRel, own: Option[String], scope: Scope, reads: Set[String]): Frame =
      new Frame(rel, onBase = false, own, scope, reads)
    /** LANG-QUERY-AGGREGATE: a frame over the rows of a fold's anchor or recursive step, where `locals` binds the
      * running value to its column. A recursive step reads the rows of the step before it once, and its rows are no
      * statement of their own, so a reduction here is an array function of a value of the row, any other reduction
      * fails, and so does a step too deep for one statement ([[Frame]]). */
    def overStep(rel: SqlRel, own: Option[String], scope: Scope, locals: Map[String, SqlExpr]): Frame =
      new Frame(rel, onBase = false, own, scope, Set.empty, tag = "f", locals = locals, inlineOnly = true)

    /** Values computed per row of `input`, which has the columns of `scope` and, for a relation, an ordinal and a
      * value. `own` is the query binder a row's value is bound to. Call [[sql]] for each value, then [[from]].
      * `onBase` is true when the input is the base view, which holds the context resource. `reads` are the query
      * binders that decide the value each ordinal of the input stands for ([[ordinalReads]]). */
    final class Frame(input: SqlRel, onBase: Boolean, own: Option[String], scope: Scope, reads: Set[String],
                      tag: String = "", deferred: Option[Option[Set[String]] => SqlRel] = None,
                      locals: Map[String, SqlExpr] = Map.empty, inlineOnly: Boolean = false) {
      /** The input with every column it has. A frame over another frame's kept rows reads them by the columns it needs
        * ([[keptWhere]]). */
      private lazy val fullInput: SqlRel = deferred.fold(input)(_(None))
      private val joins = mutable.LinkedHashMap[String, (SqlRel, Seq[String])]()
      /** The input as a common table expression, once a correlated reduction reads it too, so its SQL is written once. */
      private var named: Option[String] = None
      /** ARCH-STMT-CUT: the input as a stored statement, once a reduction cut below this frame reads it. */
      private var storedInput: Option[SqlRel] = None
      private def inputRef(needed: Option[Set[String]]): SqlRel = storedInput
        .orElse(named.map(n => BinderColumns.readBack(SqlRel.TableRef(n),
          needed.fold(columnsOf(fullInput))(k => columnsOf(fullInput).filter(k)), namedRenamed, all = needed.isEmpty)))
        .getOrElse(deferred.fold(input)(_(needed)))
      /** The renaming of the input's binder columns in its common table expression ([[BinderColumns]]). */
      private var namedRenamed: Map[String, String] = Map.empty
      private val reductions = mutable.LinkedHashMap[Reduce, String]()
      private val cols = new Columns(tag)

      /** The input joined to what the values read, with the bound levels: a relation to select from. */
      def from: SqlRel = fromFor(None)

      /** The relation to select from, giving at least the columns `needed` (every column when `None`). Each level lists
        * by name only the columns below it that a level above it or the reader still reads, and adds its own, so a
        * level's text is the size of what it passes on, not of everything below it. */
      def fromFor(needed: Option[Set[String]]): SqlRel = {
        val levels = cols.levels
        // What each level gives, from the top level down: the reader's columns, then what each level reads.
        val gives = levels.reverse.scanLeft(needed) { case (above, level) =>
          above.map(a => (a -- level.map(_._1)) ++ level.flatMap(_._2.colRefs))
        }.reverse
        val joinKeys = joins.values.flatMap(_._2).toSet
        val start: SqlRel = SqlRel.AliasRel(inputRef(gives.head.map(_ ++ joinKeys)), if (onBase) "__b" else "__i")
        val joined = joins.foldLeft(start) { case (acc, (alias, (r, using))) =>
          SqlRel.Join(acc, SqlRel.AliasRel(r, alias), SqlRel.JoinKind.LeftOuter, using = using)
        }
        val leveled =
          if (levels.isEmpty) joined
          else SqlRel.AliasRel(levels.zipWithIndex.foldLeft((joined, columnsOf(joined))) { case ((rel, below), (level, k)) =>
            // ARCH-STMT-CUT, depth: a level that would take the relation past `MaxDepth` reads the levels below it
            // stored. The first level reads the input's joins by their aliases, so the cut starts at the second.
            // A fold's frames read the rows of its recursive common table expression, which a statement of its own
            // cannot read, so they are never cut (LANG-QUERY-AGGREGATE).
            val in = if (k == 0) rel else SqlRel.AliasRel(if (depthOf(rel) >= MaxDepth) {
              if (inlineOnly) throw UnsupportedNode("Query", "an aggregate clause whose step is deeper than one statement holds")
              cut("deep", rel)
            } else rel, s"__l$k")
            val passed = gives(k + 1).fold(below)(g => below.filter(g.contains))
            (SqlRel.Select(passed.map(c => SqlRel.Proj(Col(c))) ++ level.map { case (n, e) => proj(e, n) }, in),
              passed ++ level.map(_._1))
          }._1, s"__l${levels.size}")
        named.fold(leveled)(n => SqlRel.AliasRel(SqlRel.With(Seq(n -> cteInputs(n)), SqlRel.Select(Seq(SqlRel.Proj(Col("*"))), leveled)), "__w"))
      }

      /** ARCH-PLAN-DAG: the SQL of each plan node this frame has written, by node. A plan is a DAG whose tree can be far
        * larger than it (a `let` read by the two lets after it), so each node is written once per frame. */
      private val written = new java.util.IdentityHashMap[Scalar, SqlExpr]()

      /** ARCH-STMT-CUT, fusion: the rows of this frame where `p` holds, as a frame that reads this frame's columns.
        * A value both frames read is one column, written here once. A reduction the new frame reads is computed over
        * the kept rows only, so a correlated reduction in a `return` runs for the rows its `where` keeps. */
      def keptWhere(p: SqlExpr): Frame = {
        // The kept rows are written when the new frame is, with only the columns it reads.
        val rows = (needed: Option[Set[String]]) => {
          val full = fromFor(needed.map(_ ++ p.colRefs))
          val listed = needed.fold(Seq(SqlRel.Proj(Col("*"))))(n => columnsOf(full).filter(n.contains).map(c => SqlRel.Proj(Col(c))))
          SqlRel.Select(listed, kept(full, p), where = Some(Col("__keep")))
        }
        val next = new Frame(SqlRel.OneRow, onBase = false, own, scope, reads, tag + "k", deferred = Some(rows), locals,
          inlineOnly)
        next.written.putAll(written)
        next.cols.inherit(cols)
        next
      }

      /** The SQL of `s` in this frame. Each operator's form follows the HL7 CQL 1.5.3 Reference, through the forms
        * every lowering shares (`SqlScalarForms`). */
      /** `e` as one column below its readers. */
      def bind(e: SqlExpr): SqlExpr = cols.bind(e)

      def sql(s: Scalar): SqlExpr = {
        val hit = written.get(s)
        if (hit != null) hit else { val e = sqlOnce(s); written.put(s, e); e }
      }

      private def sqlOnce(s: Scalar): SqlExpr = s match {
        case Const(c, _)       => c
        case Element(a, _) if locals.contains(a)         => locals(a)
        case Element(a, _) if own.contains(a)            => Col(Value)
        case Element(a, _) if scope.binders.contains(a)  => Col(valueOf(a))
        case Element(a, _) => throw new IllegalStateException(s"the query binder $a is not bound where it is read")
        case DefineValue(n, _) =>
          joins.getOrElseUpdate("__j_" + SqlNames.sanitize(n), (SqlRel.Select(Seq(subjectCol, proj(Col(Value), column(n))),
            SqlRel.TableRef(ref(n, SqlNames.obj(n, prefix)))), Seq(Subject)))
          // EXEC-CANON-TYPE: a define publishes a Date or DateTime as its text, so a reader types it again.
          s.tpe match {
            case ListType(_) => Col(column(n))
            case t           => fromStored(t, Col(column(n)), cols.bind)
          }
        case Context(n, _) if onBase => Col(n)
        case Context(n, _)     =>
          val c = "__ctx_" + SqlNames.sanitize(n)
          joins.getOrElseUpdate("__j" + c, (SqlRel.Select(Seq(subjectCol, proj(Col(n), c)), SqlRel.TableRef(base)), Seq(Subject)))
          Col(c)
        case MakeList(Nil, t)  => Cast(Call("array", Nil), sqlType(t))
        case MakeList(es, _)   => Call("array", es.map(sql))
        // ARCH-PLAN-DAG: a reduction of the elements of an array this frame can read is an array function of it, with
        // no rows to unnest, group and join back.
        case r @ Reduce(_, Rel.Unnest(list, elem), _, _)
            if (inlineOnly || on(Config.Optimization.ArrayReduction)) && onArray(r.kind, elem) => reduced(r, overArray(r, list, elem))
        case r: Reduce if inlineOnly =>
          throw UnsupportedNode("Query", s"a ${r.kind} of a list inside an aggregate clause's step, which a recursive step has no form for")
        case r: Reduce         =>
          val name = reductions.getOrElseUpdate(r, {
            val n = s"__r$tag${reductions.size}"
            joins(s"__rj$tag${reductions.size}") = correlated(r, n)
            n
          })
          reduced(r, Col(name))
        // A value with several readers is one column below them.
        // A field of a computed value that two readers share is one column, so the computation is written once.
        case Op(op: ScalarOp.Field, args, _) if on(Config.Optimization.SharedField) && shared.contains(s) && !isPath(sql(args(0))) => cols.bind(this.op(s, op, args))
        case Op(op, args, _) if shared.contains(s) && bindable(op) => cols.bind(this.op(s, op, args))
        case Op(op, args, _)   => this.op(s, op, args)
      }

      /** A value worth one column: an operator with a form of its own, not a field read or a choice. */
      private def bindable(op: ScalarOp): Boolean = op match {
        case _: ScalarOp.Field | _: ScalarOp.Bound | _: ScalarOp.Choice | ScalarOp.ChoiceCase => false
        case _                                                                            => true
      }

      private def op(s: Scalar, op: ScalarOp, args: Seq[Scalar]): SqlExpr = {
        val go = (x: Scalar) => sql(x)
        lazy val a = go(args(0))
        lazy val b = go(args(1))
        val temporal = args.nonEmpty && Planner.isTemporal(args(0).tpe)
        op match {
          case ScalarOp.Equal | ScalarOp.NotEqual | ScalarOp.Less | ScalarOp.Greater | ScalarOp.LessOrEqual |
               ScalarOp.GreaterOrEqual => compared(op, None, args, a, b)
          case ScalarOp.Equivalent if temporal => TemporalForms.equivalent(a, known(args(0)), b, known(args(1)), offset, cols.bind)
          case ScalarOp.Equivalent if args.exists(_.tpe.isInstanceOf[QuantityType]) => QuantityForms.equivalent(a, b, cols.bind)
          case ScalarOp.AtPrecision(o, p) => compared(o, p, args, a, b)
          // A given bound the bound as it counts reads too is one column, so its SQL is written once.
          case ScalarOp.MakeInterval if args.size == 2 => Struct(Seq("low" -> a, "high" -> b))
          case ScalarOp.MakeInterval      =>
            val Seq(gl, gh, el, eh) = args
            def asGiven(g: Scalar, counts: Scalar): SqlExpr = go(g) match {
              case v if (counts eq g) || v.isInstanceOf[Lit] => v
              case v @ Cast(_: Lit, _)                       => v
              case v                                         => val c = cols.bind(v); written.put(g, c); c
            }
            val (lo, hi) = (asGiven(gl, el), asGiven(gh, eh))
            Struct(Seq("low" -> lo, "high" -> hi, "start" -> go(el), "end" -> go(eh)))
          case ScalarOp.MakeTuple(names)  => Struct(names.zip(args.map(go)))
          // LANG-CHOICE-RESOURCE: a field per member, each null but the value's own. A null field takes the type of the
          // other arms' field where `UNION ALL` aligns them.
          case ScalarOp.ToChoice(members) =>
            val choice = Planner.isTaggedChoice(args(0).tpe)
            val from = Planner.choiceTags(args(0).tpe)
            val a = if (choice) cols.bind(go(args(0))) else go(args(0))
            val slot = (m: CqlType) => SqlScalarForms.choiceSlotOf(Planner.tagOf(m))
            val tag = if (choice) Field(a, SystemColumns.Choice) else str(from.head)
            // A plain member's null is typed, so the arms of a list or a `UNION ALL` have one struct type.
            val fields = members.map { m =>
              slot(m) -> (if (!from.contains(Planner.tagOf(m))) { if (typed(m)) Cast(Null, sqlType(m)) else Null }
                else if (choice) Field(a, slot(m)) else a)
            }
            val struct = Struct((SystemColumns.Choice -> tag) +: fields)
            // A plain value may be null, and a null is of no member type. A row of resources is never null.
            val neverNull = args(0) match { case Const(c, _) => c != Null; case _ => false }
            if (choice || neverNull || Planner.isResource(args(0).tpe)) struct else SqlExpr.Case(Seq(a.isNull -> Null), Some(struct))
          case ScalarOp.ChoiceCase        =>
            throw UnsupportedNode("Choice", "a choice read as a value, which the relational lowering does not lower")
          case ScalarOp.Choice(t, base)   =>
            throw UnsupportedNode("Choice", s"the choice $t.$base read as a value, which the relational lowering does not lower")
          case ScalarOp.Bound(high)       => Field(cols.bind(go(args(0))), iv.counted(high))
          case ScalarOp.Predecessor | ScalarOp.Successor if temporal =>
            TemporalForms.step(a, op == ScalarOp.Predecessor, cols.bind)
          case ScalarOp.FromText          => TemporalForms.fromText(a, cols.bind)
          case ScalarOp.Stored            => stored(args(0), a)
          case ScalarOp.Restored          => fromStored(s.tpe, a, cols.bind)
          case ScalarOp.DateFrom          => TemporalForms.dateFrom(a, cols.bind)
          case ScalarOp.MakeTemporal(off) => TemporalForms.fromComponents(args.map(go), off, cols.bind)
          case ScalarOp.Component(rank)   => TemporalForms.component(cols.bind(a), rank)
          case ScalarOp.CodeOfCoding => SqlScalarForms.codeOfCoding(a)
          case ScalarOp.FhirCodeOfCoding => SqlScalarForms.codeOfCoding(a, ViewSlots.holds("Coding", _))
          case ScalarOp.ExpandPoints(date) =>
            val (start, end) = (iv.counted(high = false), iv.counted(high = true))
            val x = cols.bind(a)
            val (lo, hi) = if (date) (Cast(Field(Field(x, start), "ts"), "DATE"), Cast(Field(Field(x, end), "ts"), "DATE"))
              else (Field(x, start), Field(x, end))
            val unbounded = Call("raise_error", Seq(str("expand of an interval with a null bound: it has no end to expand to")))
            val points = if (date) Call("sequence", Seq(lo, hi, Call("make_interval", Seq(int(0), int(0), int(0), int(1), int(0), int(0), int(0))))) else Call("sequence", Seq(lo, hi))
            SqlExpr.Case(Seq(x.isNull -> Null, (Field(x, start).isNull || Field(x, end).isNull) -> unbounded,
              (lo > hi) -> Cast(Call("array", Nil), if (date) "ARRAY<DATE>" else "ARRAY<INT>")), Some(points))
          case ScalarOp.DayValue => TemporalForms.value(Cast(a, "TIMESTAMP_NTZ"), int(2), Cast(Null, "INT"))
          case ScalarOp.Codings(concept, list) =>
            if (concept) { val c = Field(a, "coding"); if (list) Call("flatten", Seq(c)) else c }
            else if (list) a else Call("array", Seq(a))
          case ScalarOp.ConceptHas(codes) =>
            val c = cols.bind(a)
            val pairs = Call("arrays_zip", Seq(Field(Field(c, "coding"), "system"), Field(Field(c, "coding"), "code")))
            Call("coalesce", Seq(codes.map { case (sy, co) =>
              Call("array_contains", Seq(pairs, Struct(Seq("system" -> str(sy), "code" -> str(co))))): SqlExpr }
              .reduce(_ || _), bool(false)))
          // Concepts are equivalent when a coding of one has the system and code of a coding of the other. Two nulls are
          // equivalent, and one null is not (LANG-EQUIV).
          case ScalarOp.ConceptOverlap =>
            val (x, y) = (cols.bind(a), cols.bind(b))
            def pairs(c: SqlExpr): SqlExpr =
              Call("arrays_zip", Seq(Field(Field(c, "coding"), "system"), Field(Field(c, "coding"), "code")))
            SqlExpr.Case(Seq((x.isNull && y.isNull) -> bool(true), (x.isNull || y.isNull) -> bool(false)),
              Some(Call("coalesce", Seq(Call("arrays_overlap", Seq(pairs(x), pairs(y))), bool(false)))))
          // EMIT-SQL-NO-REGEX: Spark's `split` takes a regular expression, and the separator is quoted so it matches as
          // text. It is the one regular expression the emitted SQL holds: Spark SQL has no other function that splits a
          // string into an array, and the lambda over `split_part` that could build one is no form this lowering writes
          // (EMIT-SQL-RELATIONAL). A Split read only for its last part is `LastPart`.
          case ScalarOp.Split(sep)        => Call("split", Seq(a, str(java.util.regex.Pattern.quote(sep))))
          case ScalarOp.LastPart(sep)     => SqlScalarForms.lastPart(a, sep)
          case ScalarOp.FhirQuantity      => QuantityForms.fhirQuantity(a, cols.bind)
          case ScalarOp.ConvertUnit(unit) => QuantityForms.convert(a, unit, cols.bind)
          case ScalarOp.AddQuantity(minus) => TemporalForms.addQuantity(a, b, minus, cols.bind)
          case ScalarOp.AddCalendar(unit, minus) =>
            TemporalForms.add(a, if (minus) Prefix("-", b) else b, unit, cols.bind)
          case ScalarOp.Between(difference, unit, rank, high) =>
            TemporalForms.between(difference, unit, rank, high, a, known(args(0)), b, known(args(1)), offset, cols.bind)
          case ScalarOp.TemporalStep(minus) =>
            TemporalForms.checkedStep(a, minus, args(0).tpe.isInstanceOf[TimeType], cols.bind)
          case ScalarOp.TemporalPrecision(time)      => TemporalForms.precision(cols.bind(a), time)
          case ScalarOp.TemporalBoundary(high, rank) => TemporalForms.boundary(a, high, rank, cols.bind)
          // Both operands are narrowed to DECIMAL(28,8) before the sum, so it keeps the 8th place (EXEC-SQL-DECIMAL-STEP).
          case ScalarOp.DecimalBoundary(padding) => a.cast("decimal(28,8)") + decimal(padding).cast("decimal(28,8)")
          case ScalarOp.And             => a && b
          case ScalarOp.Or              => a || b
          case ScalarOp.Not             => !a
          case ScalarOp.Xor             => xor(a, b)
          case ScalarOp.Implies         => !a || b
          case ScalarOp.IsTrue          => a <=> bool(true)
          case ScalarOp.IsFalse         => a <=> bool(false)
          case ScalarOp.IsNull          => a.isNull
          // LANG-EQUIV: String case and whitespace insensitive, Decimal to 2 places, never null.
          case ScalarOp.Equivalent if iv.asGiven && args.exists(_.tpe.isInstanceOf[IntervalType]) => counted(a) <=> counted(b)
          case ScalarOp.Equivalent      => equivAt(equivalenceType(args(0).tpe, args(1).tpe))(a, b)
          case ScalarOp.Add | ScalarOp.Subtract | ScalarOp.Multiply | ScalarOp.Divide | ScalarOp.Modulo |
               ScalarOp.TruncatedDivide if s.tpe.isInstanceOf[QuantityType] =>
            QuantityForms.arithmetic(op match {
              case ScalarOp.Add => "+"; case ScalarOp.Subtract => "-"; case ScalarOp.Multiply => "*"
              case ScalarOp.Divide => "/"; case ScalarOp.Modulo => "mod"; case _ => "div"
            }, a, b, cols.bind)
          case ScalarOp.Negate if s.tpe.isInstanceOf[QuantityType] => QuantityForms.ofValue(Prefix("-", _), a, cols.bind)
          case ScalarOp.Abs if s.tpe.isInstanceOf[QuantityType]    => QuantityForms.ofValue(v => Call("abs", Seq(v)), a, cols.bind)
          case ScalarOp.Predecessor | ScalarOp.Successor if s.tpe.isInstanceOf[QuantityType] =>
            QuantityForms.ofValue(decimalStepped(_, op == ScalarOp.Predecessor), a, cols.bind)
          case ScalarOp.Convert(_) if s.tpe.isInstanceOf[QuantityType] => QuantityForms.ofNumber(a, cols.bind)
          case ScalarOp.Add             => a + b
          case ScalarOp.Subtract        => a - b
          case ScalarOp.Multiply        => a * b
          case ScalarOp.Divide          => divide(a, b)
          case ScalarOp.Modulo          => modulo(a, b)
          case ScalarOp.TruncatedDivide => truncatedDivide(a, b)
          case ScalarOp.Negate          => Prefix("-", a)
          case ScalarOp.Abs             => Call("abs", Seq(a))
          case ScalarOp.Coalesce        => Call("coalesce", args.map(go))
          case ScalarOp.CaseWhen        =>
            val parts = args.map(go)
            val whens = parts.init.grouped(2).map(p => p(0) -> p(1)).toSeq
            // A typed null branch is a bare NULL when another branch is a value: Spark types the CASE by that branch.
            def isNull(v: SqlExpr) = v match { case Null | Cast(Null, _) => true; case _ => false }
            val typedElsewhere = (whens.map(_._2) :+ parts.last).exists(v => !isNull(v))
            def bare(v: SqlExpr) = v match { case Cast(Null, _) if typedElsewhere => Null; case other => other }
            SqlExpr.Case(whens.map { case (c, v) => c -> bare(v) }, Some(bare(parts.last)))
          case ScalarOp.Power           => power(a, b)
          case ScalarOp.Floor           => floor(a)
          case ScalarOp.Ceiling         => ceiling(a)
          case ScalarOp.Truncate        => truncate(a)
          case ScalarOp.Round(scale)    => round(a, scale)
          case ScalarOp.Exp             => exp(a)
          case ScalarOp.Ln              => ln(a)
          case ScalarOp.Log             => log(a, b)
          case ScalarOp.Predecessor | ScalarOp.Successor =>
            val minus = op == ScalarOp.Predecessor
            if (s.tpe == IntegerType) integerStep(a, minus) else decimalStepped(a, minus)
          case ScalarOp.Upper           => upper(a)
          case ScalarOp.Lower           => lower(a)
          case ScalarOp.Length          => length(a)
          case ScalarOp.StartsWith      => startsWith(a, b)
          case ScalarOp.EndsWith        => endsWith(a, b)
          case ScalarOp.Substring       => substring[Scalar](args(0), args(1), args.lift(2), go, cols.bind)
          case ScalarOp.PositionOf      => positionOf[Scalar](args(0), args(1), go, cols.bind)
          case ScalarOp.Concatenate     => concatenate(args.map(go))
          case ScalarOp.Convert(to)     => SqlScalarForms.castScalar(a, to)
          case ScalarOp.Field(path)     => SqlSites.navPath(a, path)
        }
      }

      /** A column, or a field of one. */
      private def isPath(e: SqlExpr): Boolean = e match {
        case _: Col | _: Lit   => true
        case Field(base, _)    => isPath(base)
        case _                 => false
      }

      /** Whether a reduction of kind `k` over an array of `elem` values has a native array form. `In` compares by the
        * array's own equality, which is the Reference's only for a plain value. */
      private def onArray(k: Reduction, elem: CqlType): Boolean = k match {
        case Reduction.Exists | Reduction.Count | Reduction.First | Reduction.Last | Reduction.At | Reduction.Singleton => true
        case Reduction.Contains => Planner.isPlain(elem)
        case _                  => false
      }

      /** Reduction `r` over the elements of array `list`. HL7 CQL 1.5.3 Reference, List Operators: `exists` and `Count`
        * ignore null elements, `First`, `Last`, the indexer and `singleton from` do not, an index out of range gives
        * null, and `In` of a null is true when an element is null. A null list has no elements. Several elements give
        * `singleton from` null, as its rows form does (LANG-RUNTIME-COND). */
      private def overArray(r: Reduce, list: Scalar, elem: CqlType): SqlExpr = {
        // ARCH-PLAN-DAG: a value a form reads twice is a column one level below it, unless it is a column or a field of
        // one. A form that reads it once writes it in place, so it adds no level.
        val twice = r.kind match {
          case Reduction.Count | Reduction.Last | Reduction.Singleton | Reduction.Contains => true
          case _                                                                              => false
        }
        def read(e: SqlExpr): SqlExpr = if (twice && !isPath(e)) cols.bind(e) else e
        val a = read(sql(list))
        val present = Call("array_compact", Seq(a))
        // EXEC-CANON-TYPE: a define's list of Date or DateTime values holds their text, so an element is typed again.
        def element(i: SqlExpr): SqlExpr = list match {
          case DefineValue(_, _) => fromStored(elem, Call("get", Seq(a, i)), cols.bind)
          case _                 => Call("get", Seq(a, i))
        }
        r.kind match {
          case Reduction.Exists    => Call("size", Seq(present)) > int(0)
          case Reduction.Count     => SqlExpr.Case(Seq(a.isNull -> int(0)), Some(Call("size", Seq(present))))
          case Reduction.First     => element(int(0))
          case Reduction.Last      => element(Call("size", Seq(a)) - int(1))
          case Reduction.At        => element(sql(r.args(0)))
          case Reduction.Singleton => SqlExpr.Case(Seq((Call("size", Seq(a)) > int(1)) -> Null), Some(element(int(0))))
          case Reduction.Contains  =>
            val v = read(sql(r.args(0)))
            SqlExpr.Case(Seq(a.isNull -> bool(false), v.isNull -> (Call("size", Seq(a)) =!= Call("size", Seq(present)))),
              Some(Call("coalesce", Seq(Call("array_contains", Seq(a, v)), bool(false)))))
          case other => throw new IllegalStateException(s"$other has no form over an array")
        }
      }

      /** The value of reduction `r` for a subject, from its column `c`: the value when the subject has no rows. */
      private def reduced(r: Reduce, c: SqlExpr): SqlExpr = r.kind match {
        case Reduction.Exists | Reduction.Contains | Reduction.AnyTrue => Call("coalesce", Seq(c, bool(false)))
        case Reduction.AllTrue => Call("coalesce", Seq(c, bool(true)))
        case Reduction.Count   => Call("coalesce", Seq(c, int(0)))
        // A define's list of Date or DateTime values nests their text (`ScalarOp.Stored`).
        case Reduction.Nest if !typed(r.rel.elem) => c
        case Reduction.Nest    =>
          val elemType = r.rel match {
            case Rel.Map(_, _, Op(ScalarOp.Stored, _, _), e) => storedType(e)
            case other                                     => sqlType(other.elem)
          }
          Call("coalesce", Seq(c, Cast(Call("array", Nil), s"ARRAY<$elemType>")))
        case _                 => c
      }

      /** LANG-INTERVAL: interval `x` as its bounds as they count, which equality and equivalence compare. */
      private def counted(x: SqlExpr): SqlExpr = {
        val v = cols.bind(x)
        SqlExpr.Case(Seq(v.isNull -> Null), Some(Struct(Seq("start" -> Field(v, "start"), "end" -> Field(v, "end")))))
      }

      /** Comparison `o` of `args`, whose SQL is `a` and `b`, at precision `p` for temporal points. A null operand, a
        * null bound (unknown, LANG-INTERVAL) among them, gives null. */
      private def compared(o: ScalarOp, p: Option[Int], args: Seq[Scalar], a: => SqlExpr, b: => SqlExpr): SqlExpr = {
        def plain(x: SqlExpr, y: SqlExpr): SqlExpr = o match {
          case ScalarOp.Equal          => x === y
          case ScalarOp.NotEqual       => x =!= y
          case ScalarOp.Less           => x < y
          case ScalarOp.Greater        => x > y
          case ScalarOp.LessOrEqual    => x <= y
          case ScalarOp.GreaterOrEqual => x >= y
          case other                   => throw new IllegalArgumentException(s"$other is no comparison")
        }
        val core =
          if (Planner.isTemporal(args(0).tpe) || Planner.isTemporal(args(1).tpe))
            TemporalForms.compare(outcome(o), a, known(args(0)), b, known(args(1)), p, offset, cols.bind)
          else if (args(0).tpe.isInstanceOf[QuantityType] || args(1).tpe.isInstanceOf[QuantityType])
            QuantityForms.compare(o, plain, a, b, cols.bind)
          else if (iv.asGiven && (args(0).tpe.isInstanceOf[IntervalType] || args(1).tpe.isInstanceOf[IntervalType]))
            plain(counted(a), counted(b))
          // LANG-TERMINOLOGY: two System.Codes are equal by their code, system, version and display.
          else if (Planner.isCode(args(0).tpe) || Planner.isCode(args(1).tpe)) o match {
            case ScalarOp.Equal    => SqlScalarForms.codeEq(a, b)
            case ScalarOp.NotEqual => !SqlScalarForms.codeEq(a, b)
            case other             => throw new IllegalArgumentException(s"$other of System.Code values")
          }
          else o match {
            case ScalarOp.Equal          => a === b
            case ScalarOp.NotEqual       => a =!= b
            case ScalarOp.Less           => a < b
            case ScalarOp.Greater        => a > b
            case ScalarOp.LessOrEqual    => a <= b
            case ScalarOp.GreaterOrEqual => a >= b
            case other                   => throw new IllegalArgumentException(s"$other is no comparison")
          }
        core
      }

      /** Value `s`, whose SQL is `v`, in the result encoding (EXEC-CANON-TYPE): a Date or DateTime as its text, an
        * interval of them as a struct of their texts. */
      private def stored(s: Scalar, v: SqlExpr): SqlExpr = toStored(s.tpe, v, known(s), offset, cols.bind)

      /** Reduction `r` as a relation to join to this frame's rows, and the columns it joins on. A reduction that reads
        * none of the query binders here is one value per subject. One that reads this frame's own binder is one value
        * per row of this frame: its relation is keyed by this frame's keys and this row's ordinal, the reduction
        * groups by them, and it joins on them (decorrelation into joins). */
      private def correlated(r: Reduce, name: String): (SqlRel, Seq[String]) = {
        val free = r.rel.free ++ r.args.iterator.flatMap(_.free)
        val reachable = scope.binders.toSet ++ own
        if (!free.subsetOf(reachable))
          throw new IllegalStateException(s"a reduction reads ${(free -- reachable).mkString(", ")}, which no row binds here")
        if (free.isEmpty) (reduction(r, name, NoScope, None), Seq(Subject))
        else own.filter(free.contains) match {
          case Some(b) =>
            // ARCH-STMT-CUT: in a frame already keyed by an enclosing row this is a second key change, so the reduction
            // and the input it reads are each a statement of their own. Otherwise the input is a common table expression.
            if (secondKeyChange) { if (storedInput.isEmpty) storedInput = Some(cut("in", fullInput)) }
            else if (named.isEmpty) {
              // An input is named by its content, so equal inputs are one name in any statement and a cut that reads
              // one is the same text below every define that reads it.
              val (body, renamed) = BinderColumns.canonical(fullInput)
              val n = s"__q_${contentHash(body)}"
              named = Some(n); namedRenamed = renamed; cteInputs(n) = body
            }
            // The enclosing binders the lift keeps: those the reduction reads (its nested reductions included) and those
            // that decide which value each ordinal of this frame's input stands for ([[ordinalReads]]). The others are
            // dropped. The input's rows are the same under each value of a dropped binder, so the lift keeps each row once
            // (DISTINCT). A kept binder stays a key, or the lift would join rows of different enclosing rows that share an
            // ordinal (ARCH-PLAN-DAG).
            val relevant = if (!on(Config.Optimization.LiftReadBinders)) scope.binders
              else scope.binders.filter(m => free.contains(m) || reads.contains(m))
            val dropped = relevant.size < scope.binders.size
            val keys = Subject +: relevant.map(keyOf)
            val relevantCols = keys.map(c => SqlRel.Proj(Col(c))) ++ relevant.map(v => SqlRel.Proj(Col(valueOf(v))))
            val lift = SqlRel.Select(relevantCols ++ Seq(proj(Col(Ordinal), keyOf(b)), proj(Col(Value), valueOf(b))),
              SqlRel.AliasRel(inputRef(None), "__o"), distinct = dropped)
            val inner = Scope(relevant :+ b, Some(lift))
            (cutIf(name, n => reduction(r, n, inner, Some(keyOf(b))), keys :+ Ordinal), keys :+ Ordinal)
          case None => (cutIf(name, n => reduction(r, n, scope, None), scope.keys), scope.keys)
        }
      }

      /** ARCH-STMT-CUT: whether a reduction here changes the key a second time: this frame's rows are already keyed by
        * an enclosing row. */
      private def secondKeyChange: Boolean = scope.binders.nonEmpty
      /** ARCH-STMT-CUT: a cut reduction names its column `__red`, so it is the same statement under
        * every reader of it, and its reader reads it by the name it gives it. */
      private def cutIf(name: String, reduce: String => SqlRel, keys: Seq[String]): SqlRel =
        if (!secondKeyChange) reduce(name)
        else SqlRel.Select(keys.map(k => SqlRel.Proj(Col(k))) :+ proj(Col("__red"), name),
          SqlRel.AliasRel(cut("red", reduce("__red")), "__cr"))

      /** The order of value `s`, as SQL sort keys: a Date or DateTime by its instant (`TemporalForms.orderKey`), a
        * Quantity by its unit's kind, then its value in that kind's base unit (`QuantityForms.orderKeys`). */
      def orderKeys(s: Scalar): Seq[SqlExpr] =
        if (Planner.isTemporal(s.tpe)) Seq(TemporalForms.orderKey(cols.bind(sql(s)), known(s), offset))
        else if (s.tpe.isInstanceOf[QuantityType]) QuantityForms.orderKeys(cols.bind(sql(s)))
        else Seq(sql(s))
    }

    /** The rows of `r` in `scope`: its keys and carried values, then `__ordinal` and `__val`. Without a scope the keys
      * are the subject (`(__subject_id, __ordinal, __val)`, DATA-LIST-ENCODING). A relation that reads none of the
      * scope's binders is planned alone and joined to the scope's rows on the subject. */
    def relation(r: Rel, scope: Scope = NoScope): SqlRel =
      if (scope.binders.nonEmpty && (r.free & scope.binders.toSet).isEmpty) {
        val plain = relation(r)
        SqlRel.Select(scope.columns ++ Seq(ordinalCol, valueCol),
          SqlRel.Join(SqlRel.AliasRel(scope.lift.get, "__s"), SqlRel.AliasRel(plain, "__p"), SqlRel.JoinKind.Inner,
            using = Seq(Subject)))
      } else rows(r, scope)

    /** List Operators, Except and Intersect: the rows of `l` whose value is in no row of `rr` (`LeftAnti`) or in one
      * (`LeftSemi`), nulls equal, a resource by its identity. */
    private def membership(l: Rel, rr: Rel, kind: SqlRel.JoinKind, scope: Scope): SqlRel = {
      def same(x: SqlExpr, y: SqlExpr): SqlExpr =
        sameness(x, l.elem).zip(sameness(y, l.elem)).map { case (a, b) => a <=> b }.reduce(_ && _)
      val on = scope.keys.map(k => Field(Col("__l"), k) === Field(Col("__r"), k)).reduce(_ && _) &&
        same(Field(Col("__l"), Value), Field(Col("__r"), Value))
      SqlRel.Select((scope.keys ++ scope.carried ++ Seq(Ordinal, Value)).map(c => proj(Field(Col("__l"), c), c)),
        SqlRel.Join(SqlRel.AliasRel(relation(l, scope), "__l"), SqlRel.AliasRel(relation(rr, scope), "__r"),
          kind, on = Some(on)))
    }

    /** LANG-QUERY-AGGREGATE, HL7 CQL 1.5.3 Reference, Query Evaluation, Aggregate: fold `f` in `scope`, as a recursive
      * common table expression. Its input's rows are numbered from 1 in order, per key of the scope, and stored
      * (ARCH-STMT-CUT), since every step of the recursion reads them. The anchor holds the starting value for each key
      * that has rows, as step 0, and step `n` joins the row the step before gave to the input's row `n`. The recursion
      * has one level per row of the longest list, and its rows are not limited (`SqlRel.Recursive`).
      *
      * A fold that appends carries the elements its list holds as their keys (`sameness`), and a step's value is added
      * when no element has its key: List Operators, Union keeps the first of equal elements, null equal to null. An
      * interval with an unknown bound is equal to no interval, as for Distinct. */
    private def fold(f: Rel.Fold, scope: Scope): SqlRel = {
      val Rel.Fold(in, alias, acc, start, step, append, elem) = f
      val accType = if (append) elem else elem match {
        case TupleType(Seq(("v", t))) => t
        case other => throw new IllegalStateException(s"a fold to one value of rows of ${other.show}")
      }
      val t = sqlType(accType)
      val n = Col("__n")
      val keyCols = scope.keys ++ scope.carried
      val numbered = SqlRel.Select(scope.columns ++ Seq(proj(Over(Call("row_number", Nil), scope.keys.map(Col(_)),
        Seq(SqlRel.SortKey(Col(Ordinal)))), "__n"), valueCol), SqlRel.AliasRel(relation(in, scope), "__i"))
      val stored = cut("fold", numbered)
      val hash = contentHash(numbered)
      val (input, rec) = (s"__fin_$hash", s"__fold_$hash")
      // The key of an element: what makes it equal to another (`sameness`), and a step's own number when it is an
      // interval with an unknown bound.
      def key(v: SqlExpr, step: SqlExpr): SqlExpr = {
        val unknown = elem match {
          case IntervalType(_) => Seq(SqlExpr.Case(Seq((v.isNotNull && (Field(v, iv.counted(high = false)).isNull ||
            Field(v, iv.counted(high = true)).isNull)) -> step), None))
          case _ => Nil
        }
        Struct((sameness(v, elem) ++ unknown).zipWithIndex.map { case (k, i) => s"k$i" -> k })
      }
      val firstRows = SqlRel.Select(scope.columns, SqlRel.TableRef(input), where = Some(n === int(1)))
      val sf = overStep(firstRows, None, scope, Map.empty)
      val startValue = Cast(sf.sql(start), t)
      val anchorExtra = if (append) Seq(proj(Call("slice", Seq(Call("array", Seq(key(Cast(Null, t), int(0)))), int(1), int(0))),
        "__seen"), proj(Cast(Null, t), "__out"), proj(bool(false), "__new")) else Nil
      val anchor = SqlRel.Select(scope.columns ++ Seq(proj(int(0), "__n"), proj(startValue, "__acc")) ++ anchorExtra,
        sf.fromFor(Some(keyCols.toSet ++ startValue.colRefs)))
      val (fr, ir) = (Col("__f"), Col("__i"))
      val joinOn = (scope.keys.map(k => Field(fr, k) === Field(ir, k)) :+ (Field(ir, "__n") === Field(fr, "__n") + int(1)))
        .reduce(_ && _)
      val carriedState = Seq("__acc") ++ (if (append) Seq("__seen") else Nil)
      val stepInput = SqlRel.Select(keyCols.map(c => proj(Field(ir, c), c)) ++ Seq(proj(Field(ir, "__n"), "__n"),
        proj(Field(ir, Value), Value)) ++ carriedState.map(c => proj(Field(fr, c), c)),
        SqlRel.Join(SqlRel.AliasRel(SqlRel.TableRef(rec), "__f"), SqlRel.AliasRel(SqlRel.TableRef(input), "__i"),
          SqlRel.JoinKind.Inner, on = Some(joinOn)))
      val st = overStep(stepInput, Some(alias), scope, Map(acc -> Col("__acc")))
      val value = st.bind(Cast(st.sql(step), t))
      val (outs, reads) = if (append) {
        val k = st.bind(key(value, n))
        val isNew = st.bind(!Call("array_contains", Seq(Col("__seen"), k)))
        (Seq(proj(SqlExpr.Case(Seq(isNew -> value), Some(Col("__acc"))), "__acc"),
          proj(SqlExpr.Case(Seq(isNew -> Call("array_append", Seq(Col("__seen"), k))), Some(Col("__seen"))), "__seen"),
          proj(value, "__out"), proj(isNew, "__new")), Set("__acc", "__seen") ++ value.colRefs ++ k.colRefs ++ isNew.colRefs)
      } else (Seq(proj(value, "__acc")), value.colRefs)
      val stepRel = SqlRel.Select(scope.columns ++ Seq(SqlRel.Proj(n)) ++ outs,
        st.fromFor(Some(keyCols.toSet + "__n" ++ reads)))
      val columns = keyCols ++ Seq("__n", "__acc") ++ (if (append) Seq("__seen", "__out", "__new") else Nil)
      val body =
        if (append) SqlRel.Select(scope.columns ++ Seq(proj(Over(Call("row_number", Nil), scope.keys.map(Col(_)),
          Seq(SqlRel.SortKey(n))), Ordinal), proj(Col("__out"), Value)), SqlRel.TableRef(rec),
          where = Some(n > int(0) && Col("__new")))
        else SqlRel.Select(scope.columns ++ Seq(proj(n, Ordinal), proj(Struct(Seq("v" -> Col("__acc"))), Value)),
          SqlRel.TableRef(rec), where = Some(n > int(0)))
      SqlRel.Recursive(Seq(input -> stored), rec, columns, Int.MaxValue, anchor, stepRel, body)
    }

    /** HL7 CQL 1.5.3 Reference, List Operators, Distinct, Union and Except: what makes two elements one, with nulls
      * equal. A Date or DateTime is its instant and precision, a resource its identity, and an interval or a tuple
      * each of its parts so. */
    private def sameness(x: SqlExpr, t: CqlType): Seq[SqlExpr] = t match {
      case _ if Planner.isTemporal(t) =>
        Seq(TemporalForms.orderKey(x, TemporalForms.Unknown, offset), Call("least", Seq(Field(x, "p"), int(5))))
      // A CodeableConcept or Concept is its struct, not a resource with an id (LANG-LIST).
      case _ if Planner.isCodeable(t) || Planner.isConcept(t) => Seq(x)
      // HL7 CQL 1.5.3 Reference, Comparison Operators, Equal: quantities equal in a common unit are the same (LANG-QUANTITY).
      case _: QuantityType => QuantityForms.canonical(x)
      // A FHIR element type held as its struct (a Reference) is that struct; a resource is its identity.
      case NamedType(n) if Planner.isResource(t) && !FhirModel.resourceTypes.contains(FhirModel.localName(n)) => Seq(x)
      case _ if Planner.isResource(t) => Seq(SqlSites.resourceIdOf(x))
      // LANG-CHOICE-RESOURCE: a value of a tagged choice is its member's tag and that member's identity or value.
      case _ if Planner.isTaggedChoice(t) => (Field(x, SystemColumns.Choice): SqlExpr) +: Planner.choiceMemberTypes(t).flatMap { m =>
        sameness(Field(x, SqlScalarForms.choiceSlotOf(Planner.tagOf(m))), m)
      }
      // LANG-INTERVAL: two intervals are the same by their bounds as they count.
      case IntervalType(p) if iv.asGiven || Planner.isTemporal(p) =>
        Seq(x.isNull) ++ sameness(Field(x, iv.counted(high = false)), p) ++ sameness(Field(x, iv.counted(high = true)), p)
      case TupleType(es)              => Seq(x.isNull) ++ es.flatMap { case (n, et) => sameness(Field(x, n), et) }
      case _                          => Seq(x)
    }

    private def rows(r: Rel, scope: Scope): SqlRel = {
      val keys = scope.columns
      // The columns each row carries: its keys and the enclosing rows' values.
      val rowKeys = (scope.keys ++ scope.carried).toSet
      val partition = scope.keys.map(Col(_))
      r match {
      case Rel.Scan(retrieve, _) =>
        val rt = FhirModel.localName(retrieve.dataType)
        if (FhirModel.isModeled(rt) && !FhirModel.isPatientContext(rt))
          throw UnsupportedNode("Retrieve", s"a retrieve of $rt, which belongs to no patient, read other than by its id")
        scan(retrieve)
      // LANG-REFERENCE-FOLLOW: each row of the scope (each subject, or each row of the enclosing queries) with the id it
      // follows, joined to the resources by id. The join reads two input columns, so Spark copies no expression into it.
      case Rel.Follow(s, ref) =>
        val f = scope.lift.fold(overBase)(l => over(l, None, scope, ref.free))
        val read = f.sql(ref)
        val refs = SqlRel.Select(scope.columns :+ proj(read, "__ref"), f.fromFor(Some(rowKeys ++ read.colRefs)))
        val target = SqlRel.Select(Seq(proj(SqlSites.resourceIdOf(Col(Value)), "__rid"), ordinalCol, valueCol),
          SqlRel.AliasRel(scan(s.retrieve), "__t"))
        SqlRel.Select((scope.keys ++ scope.carried).map(c => proj(Field(Col("__f"), c), c)) ++
          Seq(proj(Field(Col("__t"), Ordinal), Ordinal), proj(Field(Col("__t"), Value), Value)),
          SqlRel.Join(SqlRel.AliasRel(refs, "__f"), SqlRel.AliasRel(target, "__t"), SqlRel.JoinKind.Inner,
            on = Some(Field(Col("__f"), "__ref") === Field(Col("__t"), "__rid"))))
      case Rel.Rows(define, _) =>
        SqlRel.Select(Seq(subjectCol, ordinalCol, valueCol), SqlRel.TableRef(ref(define, SqlNames.rel(define, prefix))))
      case Rel.Unnest(list, elem) =>
        val f = scope.lift.fold(overBase)(l => over(l, None, scope, list.free))
        val array = f.sql(list)
        // EXEC-CANON-TYPE: a define's list of Date or DateTime values holds their text, so each is typed again.
        val v = list match {
          case DefineValue(_, _) => fromStored(elem, Col("__v"), identity)
          case _                 => Col("__v")
        }
        SqlRel.Select(keys ++ Seq(proj(Col("__o"), Ordinal), proj(v, Value)),
          SqlRel.LateralView(f.fromFor(Some(rowKeys ++ array.colRefs)), Call("posexplode", Seq(array)), "__u", Seq("__o", "__v")))
      // The predicate is the one value a generator gives, and the filter reads only that value. Spark does not push a
      // filter on a generated column below its generator, so the filter does not copy the bound columns it reads
      // into itself at each level below.
      case Rel.Filter(in, a, pred) =>
        val f = over(relation(in, scope), Some(a), scope, ordinalReads(in))
        val p = f.sql(pred)
        SqlRel.Select(keys ++ Seq(ordinalCol, valueCol),
          kept(f.fromFor(Some(rowKeys + Ordinal + Value ++ p.colRefs)), p), where = Some(Col("__keep")))
      // ARCH-STMT-CUT, fusion: a return over a where of the same binder is one frame, so a value both read (a call
      // of one function on the row in each) is one bound column, computed once per row.
      case Rel.Map(Rel.Filter(in, fa, pred), a, value, _) if fa == a =>
        val f = over(relation(in, scope), Some(a), scope, ordinalReads(in))
        val rows = f.keptWhere(f.sql(pred))
        val v = rows.sql(value)
        SqlRel.Select(keys ++ Seq(ordinalCol, proj(v, Value)), rows.fromFor(Some(rowKeys + Ordinal ++ v.colRefs)))
      case Rel.Map(in, a, value, _) =>
        val f = over(relation(in, scope), Some(a), scope, ordinalReads(in))
        val v = f.sql(value)
        SqlRel.Select(keys ++ Seq(ordinalCol, proj(v, Value)), f.fromFor(Some(rowKeys + Ordinal ++ v.colRefs)))
      // HL7 CQL 1.5.3 Reference, Query Evaluation, Sort: a null sorts lowest. Ties keep the input order.
      case Rel.Sort(in, a, sortKeys) =>
        val f = over(relation(in, scope), Some(a), scope, ordinalReads(in))
        val ks = sortKeys.flatMap(k => f.orderKeys(k.key).map(SqlRel.SortKey(_, k.ascending, Some(k.ascending)))) :+
          SqlRel.SortKey(Col(Ordinal))
        SqlRel.Select(keys ++ Seq(proj(Over(Call("row_number", Nil), partition, ks), Ordinal), valueCol),
          f.fromFor(Some(rowKeys + Ordinal + Value ++ ks.flatMap(_.expr.colRefs))))
      case d: Rel.Distinct if scope.binders.isEmpty && retrieveUnion(d).isDefined => unionOfScans(retrieveUnion(d).get)
      // The first of equal values is kept.
      case Rel.Distinct(in) =>
        val v = Col(Value)
        // LANG-INTERVAL: an interval with an unknown bound, whose start or end is null, is equal to no interval (HL7 CQL
        // 1.5.3 Reference, Comparison Operators, Equal, is null), so each such row is kept by its own ordinal.
        val unknown = in.elem match {
          case IntervalType(_) => Seq(SqlExpr.Case(Seq((v.isNotNull && (Field(v, iv.counted(high = false)).isNull ||
            Field(v, iv.counted(high = true)).isNull)) -> Col(Ordinal)), None))
          case _ => Nil
        }
        val by = sameness(v, in.elem) ++ unknown
        val value = if (by == Seq(v)) valueCol else proj(Call("min_by", Seq(v, Col(Ordinal))), Value)
        SqlRel.Select(keys ++ Seq(proj(Call("min", Seq(Col(Ordinal))), Ordinal), value),
          SqlRel.AliasRel(relation(in, scope), "__i"), groupBy = partition ++ scope.carried.map(Col(_)) ++ by)
      case Rel.Concat(l, rr, t) =>
        def arm(x: Rel, branch: Int) = SqlRel.Select(keys ++ Seq(proj(int(branch), "__branch"), ordinalCol,
          proj(if (Planner.isResource(t) || Planner.isConcept(t) || t.isInstanceOf[TupleType] || Planner.isTaggedChoice(t)) Col(Value)
            else Cast(Col(Value), sqlType(t)), Value)),
          SqlRel.AliasRel(relation(x, scope), "__i"))
        val order = Seq(SqlRel.SortKey(Col("__branch")), SqlRel.SortKey(Col(Ordinal)))
        SqlRel.Select(keys ++ Seq(proj(Over(Call("row_number", Nil), partition, order), Ordinal), valueCol),
          SqlRel.AliasRel(SqlRel.UnionAll(Seq(arm(l, 0), arm(rr, 1))), "__c"))
      case Rel.Product(srcs, _) =>
        val arms = srcs.zipWithIndex.map { case ((_, x), i) =>
          SqlRel.AliasRel(SqlRel.Select(keys ++ Seq(proj(Col(Ordinal), s"__po$i"), proj(Col(Value), s"__pv$i")),
            SqlRel.AliasRel(relation(x, scope), "__i")), s"__p$i")
        }
        val joined = arms.reduceLeft[SqlRel]((acc, arm) =>
          SqlRel.Join(acc, arm, SqlRel.JoinKind.Inner, using = scope.keys ++ scope.carried))
        val order = srcs.indices.map(i => SqlRel.SortKey(Col(s"__po$i")))
        SqlRel.Select(keys ++ Seq(proj(Over(Call("row_number", Nil), partition, order), Ordinal),
          proj(Struct(srcs.zipWithIndex.map { case ((a, _), i) => a -> Col(s"__pv$i") }), Value)), joined)
      case f: Rel.Fold => fold(f, scope)
      case Rel.Except(l, rr)    => membership(l, rr, SqlRel.JoinKind.LeftAnti, scope)
      case Rel.Intersect(l, rr) => membership(l, rr, SqlRel.JoinKind.LeftSemi, scope)
      case Rel.Flatten(in, _) =>
        val order = Seq(SqlRel.SortKey(Col(Ordinal)), SqlRel.SortKey(Col("__fo")))
        SqlRel.Select(keys ++ Seq(proj(Over(Call("row_number", Nil), partition, order), Ordinal), proj(Col("__fv"), Value)),
          SqlRel.LateralView(SqlRel.AliasRel(relation(in, scope), "__i"), Call("posexplode", Seq(Col(Value))), "__f",
            Seq("__fo", "__fv")))
      // EVAL-COLLAPSE-ISLANDS, HL7 CQL 1.5.3 Reference, Interval Operators, Collapse: gaps and islands. The intervals,
      // nulls dropped, in order of their starts. An interval starts an island when it starts after the successor of
      // the latest end before it. Each island is one interval, from its least start to its greatest end. An interval
      // with an unknown bound (a null, an open null bound) stays as it is: whether it overlaps another is unknown
      // (Interval Operators, Overlaps). The result is in order of the starts, an unknown start first.
      case Rel.Collapse(in, per) =>
        val point = in.elem match { case IntervalType(p) => p; case other => throw new IllegalStateException(other.show) }
        val temporal = Planner.isTemporal(point)
        val (lo, hi) = (Col("__lo"), Col("__hi"))
        def key(v: SqlExpr): SqlExpr = if (temporal) TemporalForms.orderKey(v, TemporalForms.Unknown, offset) else v
        // The input is read once: an interval with an unknown bound is in a window partition of its own (`__unk`),
        // where each row starts an island.
        val unk = Col("__unk")
        val rows = SqlRel.Select(keys ++ Seq(ordinalCol, proj(Field(Col(Value), iv.counted(high = false)), "__lo"),
          proj(Field(Col(Value), iv.counted(high = true)), "__hi")), kept(SqlRel.AliasRel(relation(in, scope), "__i"), Col(Value).isNotNull),
          where = Some(Col("__keep")))
        val bounded = SqlRel.Select(Seq(SqlRel.Proj(Col("*")), proj(lo.isNull || hi.isNull, "__unk")),
          SqlRel.AliasRel(rows, "__k"))
        val within = partition :+ unk
        // The order is unique, so each window below runs over the rows up to and including the current one.
        val order = Seq(SqlRel.SortKey(key(lo)), SqlRel.SortKey(Col(Ordinal)))
        // The latest end so far, by instant.
        val latest = Struct(Seq("at" -> key(hi), "v" -> hi))
        val running = SqlRel.Select(Seq(SqlRel.Proj(Col("*")), proj(Over(Call("max", Seq(latest)), within, order), "__run"),
          proj(Over(Call("row_number", Nil), within, order), "__rn")), SqlRel.AliasRel(bounded, "__b"))
        val before = SqlRel.Select(Seq(SqlRel.Proj(Col("*")), proj(Over(Call("lag", Seq(Col("__run"), int(1))), within, order), "__prev")),
          SqlRel.AliasRel(running, "__r"))
        val pe = Field(Col("__prev"), "v")
        val reaches: SqlExpr = (point, per) match {
          // The maximum Integer, a closed null high, has no successor in INT: the step is taken in BIGINT.
          case (IntegerType, _) => Cast(lo, "BIGINT") <= Cast(pe, "BIGINT") + int(1)
          case (_, None)        =>
            TemporalForms.compare(TemporalForms.LessOrEqual, lo, TemporalForms.Unknown,
              TemporalForms.step(pe, minus = false, identity), TemporalForms.Unknown, None, offset, identity)
          case (_, Some(rank))  =>
            TemporalForms.withinOneUnit(lo, pe, Seq("year", "month", "day", "hour", "minute", "second")(rank), offset,
              identity)
        }
        val starts = unk || (Col("__rn") === int(1)) || !Call("coalesce", Seq(reaches, bool(false)))
        val numbered = SqlRel.Select(Seq(SqlRel.Proj(Col("*")),
          proj(Over(Call("sum", Seq(Cast(starts, "INT"))), within, order), "__isl")), SqlRel.AliasRel(before, "__p"))
        val low = Field(Call("min", Seq(Struct(Seq("at" -> key(lo), "v" -> lo)))), "v")
        val high = Field(Call("max", Seq(latest)), "v")
        val islands = SqlRel.Select(keys ++ Seq(proj(low, "__lo"), proj(high, "__hi")), SqlRel.AliasRel(numbered, "__n"),
          groupBy = partition ++ scope.carried.map(Col(_)) :+ unk :+ Col("__isl"))
        val ordinal = Over(Call("row_number", Nil), partition,
          Seq(SqlRel.SortKey(lo.isNotNull), SqlRel.SortKey(key(lo)), SqlRel.SortKey(key(hi))))
        SqlRel.Select(keys ++ Seq(proj(ordinal, Ordinal), proj(Struct(Seq("low" -> lo, "high" -> hi) ++ (if (iv.asGiven) Seq("start" -> lo, "end" -> hi) else Nil)), Value)),
          SqlRel.AliasRel(islands, "__m"))
      case Rel.InValueSet(in, vsId) =>
        SqlRel.Select(keys ++ Seq(ordinalCol, valueCol), SqlRel.Join(SqlRel.AliasRel(relation(in, scope), "__i"),
          SqlRel.AliasRel(SqlSites.valueSetMount(vsId, lib, siteEnv), "__vs"), SqlRel.JoinKind.LeftSemi,
          on = Some((Field(Col(Value), "system") === Field(Col("__vs"), "system")) && (Field(Col(Value), "code") === Field(Col("__vs"), "code")))))
      }
    }

    /** DATA-RETRIEVER: the resources of retrieve `r`, from its mount (BIND-CALL-SITE), filtered by its codes and
      * profile. The ordinal numbers each subject's resources by id, so the order does not depend on the data's. */
    private def scan(r: Retrieve): SqlRel = {
      val (from, filters) = scanFrom(r)
      val order = Seq(SqlRel.SortKey(SqlSites.resourceIdOf(Col(SystemColumns.Resource))))
      SqlRel.Select(Seq(subjectCol, proj(Over(Call("row_number", Nil), Seq(Col(Subject)), order), Ordinal),
        proj(Col(SystemColumns.Resource), Value)), from, where = filters)
    }

    /** The rows a retrieve reads, `__subject_id` and `__resource`, and the test each must pass: its codes and profile.
      * LANG-TERMINOLOGY: a value set is the codings' `(system, code)` pairs overlapping its codes, one array function
      * per row against the value set's one row of codes, so the rows are read once and not joined back by id. */
    private def scanFrom(r: Retrieve): (SqlRel, Option[SqlExpr]) = {
      val rt = FhirModel.localName(r.dataType)
      val mount = SqlRel.AliasRel(SqlSites.retrieveMount(Some(r), rt, lib, siteEnv), "__m")
      val resource = Col(SystemColumns.Resource)
      def codings: SqlExpr = {
        val cp = SqlSites.resolveCodeSlot(rt, r.codeProperty.getOrElse(
          throw UnsupportedNode("Retrieve", s"code-filtered retrieve [$rt] has no codeProperty to test membership on")))
        SqlSites.codingsOf(resource, Some(rt), cp, FhirModel.isListElement(rt, cp))
      }
      // LANG-TERMINOLOGY: one code is a pair the codings contain. A value set is the equi-semi-join both lowerings
      // share.
      // DATA-MODEL-SUBSET: a code property whose codings, system or code the bound data leaves out holds no code a
      // retrieve matches: no row passes the test.
      val codedHeld = ViewSlots.holds("CodeableConcept", "coding") && ViewSlots.holds("Coding", "system") &&
        ViewSlots.holds("Coding", "code")
      def hasCode(system: String, code: String): SqlExpr =
        if (!codedHeld) bool(false) else {
          val c = codings
          Call("array_contains", Seq(Call("arrays_zip", Seq(Field(c, "system"), Field(c, "code"))),
            Struct(Seq("system" -> str(system), "code" -> str(code)))))
        }
      val codes = r.codes.map {
        case ToList(c) => c
        case c         => c
      }
      val (from, codeFilter) = codes match {
        case None => (mount, None)
        // DATA-MODEL-SUBSET: with no codings the bound data holds, no row has a code in the value set.
        case Some(ValueSetRef(_, _)) if !codedHeld => (mount, Some(bool(false)))
        case Some(ValueSetRef(n, _)) =>
          val c = codings
          val codes = SqlRel.AliasRel(SqlSites.valueSetCodes(SqlSites.valueSetId(lib, n), lib, siteEnv), "__vsc")
          (SqlRel.Join(mount, codes, SqlRel.JoinKind.Cross), Some(Call("arrays_overlap", Seq(
            Call("arrays_zip", Seq(Field(c, "system"), Field(c, "code"))), Field(Col("__vsc"), "__codes")))))
        case Some(CodeRef(n, _)) =>
          val (system, code) = SqlSites.codePair(lib, n)
          (mount, Some(hasCode(system, code)))
        case Some(other) => throw UnsupportedNode(other.elmType, s"retrieve [$rt] code filter must be a value set or a code")
      }
      (from, (codeFilter.toSeq ++ SqlSites.profileScanFilter(r)).reduceOption(_ && _))
    }

    /** The retrieves a union of retrieves of one type reads, operands in order: `Distinct(Concat(..))` over scans and
      * over such unions. None for any other relation. */
    private def retrieveUnion(r: Rel): Option[Seq[Retrieve]] = {
      def leaves(x: Rel): Option[Seq[Retrieve]] = x match {
        case Rel.Scan(retrieve, _)                => Some(Seq(retrieve))
        case Rel.Distinct(Rel.Concat(l, rr, _))   => for (a <- leaves(l); b <- leaves(rr)) yield a ++ b
        case _                                    => None
      }
      r match {
        case Rel.Distinct(Rel.Concat(_, _, _)) =>
          leaves(r).filter(rs => rs.size > 1 && rs.map(_.dataType).distinct.size == 1)
        case _ => None
      }
    }

    /** HL7 CQL 1.5.3 Reference, List Operators, Union, of retrieves of one type: each operand's rows read once with
      * their operand's position, one dedup by resource and one ordinal, not one of each per binary union. A resource
      * keeps its first place: the first operand that holds it, and its id there, as the binary unions order it. */
    private def unionOfScans(retrieves: Seq[Retrieve]): SqlRel = {
      val resource = Col(SystemColumns.Resource)
      val arms = retrieves.zipWithIndex.map { case (r, i) =>
        val rt = FhirModel.localName(r.dataType)
        if (FhirModel.isModeled(rt) && !FhirModel.isPatientContext(rt))
          throw UnsupportedNode("Retrieve", s"a retrieve of $rt, which belongs to no patient, read other than by its id")
        val (from, filters) = scanFrom(r)
        SqlRel.Select(Seq(subjectCol, proj(int(i), "__branch"), proj(SqlSites.resourceIdOf(resource), "__id"),
          proj(resource, Value)), from, where = filters)
      }
      val place = Struct(Seq("b" -> Col("__branch"), "id" -> Col("__id")))
      val firstPlaces = SqlRel.Select(Seq(subjectCol, proj(Call("min", Seq(place)), "__first"),
        proj(Call("min_by", Seq(Col(Value), place)), Value)), SqlRel.AliasRel(SqlRel.UnionAll(arms), "__u"),
        groupBy = Seq(Col(Subject), Col("__id")))
      val order = Seq(SqlRel.SortKey(Field(Col("__first"), "b")), SqlRel.SortKey(Field(Col("__first"), "id")))
      SqlRel.Select(Seq(subjectCol, proj(Over(Call("row_number", Nil), Seq(Col(Subject)), order), Ordinal), valueCol),
        SqlRel.AliasRel(firstPlaces, "__d"))
    }

    /** One row per subject with rows in `r.rel`: the reduction as column `name`. HL7 CQL 1.5.3 Reference, List
      * Operators and Aggregate Functions: each ignores null values except First, Last, Singleton, the indexer and
      * In. */
    def reduction(r: Reduce, name: String, scope: Scope, rowKey: Option[String]): SqlRel = {
      // A list of values whose SQL type the plan does not know (resources) has no typed empty array, so its rows are
      // joined from every key row: `collect_list` of none of them is an empty array of the right type.
      val rows =
        if (r.kind != Reduction.Nest || typed(r.rel.elem)) relation(r.rel, scope)
        else {
          val keyRows = SqlRel.Select(scope.keys.map(k => SqlRel.Proj(Col(k))), SqlRel.AliasRel(scope.lift.getOrElse(SqlRel.TableRef(base)), "__s"))
          SqlRel.Select(scope.keys.map(k => SqlRel.Proj(Col(k))) ++ Seq(proj(Field(Col("__r"), Ordinal), Ordinal),
            proj(Field(Col("__r"), Value), Value)), SqlRel.Join(SqlRel.AliasRel(keyRows, "__s"),
            SqlRel.AliasRel(relation(r.rel, scope), "__r"), SqlRel.JoinKind.LeftOuter, using = scope.keys))
        }
      val partition = scope.keys.map(Col(_))
      // The indexer counts positions in order, so the rows are numbered from 0 first.
      val input = r.kind match {
        case Reduction.At =>
          SqlRel.Select(Seq(SqlRel.Proj(Col("*")), proj(Over(Call("row_number", Nil), partition,
            Seq(SqlRel.SortKey(Col(Ordinal)))) - int(1), "__pos")), SqlRel.AliasRel(rows, "__n"))
        // Aggregate Functions, Mode: each value that is not null once, with how often it occurs.
        case Reduction.Mode =>
          SqlRel.Select(scope.keys.map(k => SqlRel.Proj(Col(k))) ++ Seq(valueCol, proj(Call("count", Seq(int(1))), "__cnt")),
            kept(SqlRel.AliasRel(rows, "__m"), Col(Value).isNotNull), where = Some(Col("__keep")), groupBy = partition :+ Col(Value))
        // Aggregate Functions, Min and Max, of Dates and DateTimes: the least or greatest by instant, beside every
        // value, so each value's order with it can be tested. A fold reads the values in order instead.
        case Reduction.Min | Reduction.Max if Planner.isTemporal(r.tpe) && !foldsMinMax(r) =>
          val pick = if (r.kind == Reduction.Min) "min_by" else "max_by"
          SqlRel.Select(Seq(SqlRel.Proj(Col("*")), proj(Over(Call(pick, Seq(Col(Value),
            TemporalForms.orderKey(Col(Value), TemporalForms.Unknown, offset))), partition, Nil), "__mm")),
            SqlRel.AliasRel(rows, "__n"))
        case _ => rows
      }
      val f = over(input, None, scope, ordinalReads(r.rel))
      val args = r.args.map(f.sql)
      val (v, o) = (Col(Value), Col(Ordinal))
      def first(at: SqlExpr): SqlExpr = Call("min_by", Seq(v, at))
      val agg = r.kind match {
        // LANG-AGGREGATE-FUNCTIONS: an aggregate of quantities.
        case k if r.rel.elem.isInstanceOf[QuantityType] && r.tpe.isInstanceOf[QuantityType] && k != Reduction.First &&
            k != Reduction.Last && k != Reduction.Singleton && k != Reduction.At && k != Reduction.FirstNotNull =>
          QuantityForms.aggregate(k.toString, v)
        case Reduction.Exists       => Call("count", Seq(v)) > int(0)
        case Reduction.Count        => Cast(Call("count", Seq(v)), "INT")
        case Reduction.First        => first(o)
        case Reduction.Last         => Call("max_by", Seq(v, o))
        // LANG-RUNTIME-COND: several values give null.
        case Reduction.Singleton    => SqlExpr.Case(Seq((Call("count", Seq(int(1))) > int(1)) -> Null), Some(first(o)))
        case Reduction.At           => first(SqlExpr.Case(Seq((Col("__pos") === args(0)) -> int(0)), None))
        // A resource is in a list of resources when it is one of them.
        case Reduction.Contains if Planner.isResource(r.rel.elem) =>
          Call("bool_or", Seq(SqlSites.resourceIdOf(v) <=> SqlSites.resourceIdOf(args(0))))
        // List Operators, In: a System.Code is in a list when it equals an element, nulls equal.
        case Reduction.Contains if Planner.isCode(r.rel.elem) =>
          Call("bool_or", Seq((v.isNull && args(0).isNull) || Call("coalesce", Seq(SqlScalarForms.codeEq(v, args(0)), bool(false)))))
        case Reduction.Contains     => Call("bool_or", Seq(v <=> args(0)))
        case Reduction.FirstNotNull => first(SqlExpr.Case(Seq(v.isNotNull -> o), None))
        case Reduction.Nest if !typed(r.rel.elem) =>
          Field(Call("sort_array", Seq(Call("collect_list", Seq(SqlExpr.Case(Seq(o.isNotNull -> Struct(Seq("o" -> o, "v" -> v))), None))))), "v")
        case Reduction.Nest         => Field(Call("sort_array", Seq(Call("collect_list", Seq(Struct(Seq("o" -> o, "v" -> v)))))), "v")
        case Reduction.Sum          => Cast(Call("sum", Seq(v)), sqlType(r.tpe))
        // HL7 CQL 1.5.3 Reference, Aggregate Functions, Min and Max, of Dates or DateTimes whose precision can vary:
        // the CQF reference folds the list from the left and takes the next value only when it is certainly greater
        // (less, for Min), so an uncertain order (`@2012` against `@2012-05-01`) keeps the running value. That answer
        // depends on the order, and an uncertain comparison is no total order, so no aggregate without a lambda gives
        // it. The fold is one of the two lambdas the relational lowering writes, beside Product (CONF-GATE-STRUCTURE):
        // a leaf over two scalars, the running value and the next one, over the values in list order.
        case Reduction.Min | Reduction.Max if foldsMinMax(r) =>
          val values = Field(Call("sort_array", Seq(Call("collect_list", Seq(Struct(Seq("o" -> o, "v" -> v)))))), "v")
          val (acc, x) = (Col(FoldAcc), Col(FoldNext))
          val wins = TemporalForms.compare(outcome(if (r.kind == Reduction.Max) ScalarOp.Greater else ScalarOp.Less),
            x, TemporalForms.Unknown, acc, TemporalForms.Unknown, None, offset, identity)
          // Spark's `aggregate` needs the lambda's type to be the start's, and a value read from data may type its
          // fields' nullability otherwise, so the lambda's value is cast to the one stored type.
          val t = sqlType(r.tpe)
          Call("aggregate", Seq(values, Cast(Null, t), Lambda(Seq(FoldAcc, FoldNext),
            Cast(SqlExpr.Case(Seq(x.isNull -> acc, acc.isNull -> x, (wins <=> bool(true)) -> x), Some(acc)), t))))
        // A Date or DateTime of one precision, or a Time, orders by its instant (`TemporalForms.orderKey`). The least
        // or greatest by instant is the fold's value when no other value's order with it is uncertain, and an
        // uncertain one fails.
        case Reduction.Min | Reduction.Max if Planner.isTemporal(r.tpe) =>
          val uncertain = TemporalForms.compare(outcome(ScalarOp.Greater), v, TemporalForms.Unknown, Col("__mm"),
            TemporalForms.Unknown, None, offset, identity).isNull && v.isNotNull
          SqlExpr.Case(Seq(Call("bool_or", Seq(uncertain)) -> Call("raise_error", Seq(str(
            s"${r.kind} of dates or date-times whose order is uncertain has no form without a lambda")))),
            Some(Call(if (r.kind == Reduction.Min) "min_by" else "max_by",
              Seq(v, TemporalForms.orderKey(v, TemporalForms.Unknown, offset)))))
        case Reduction.Min          => Call("min", Seq(v))
        case Reduction.Max          => Call("max", Seq(v))
        case Reduction.Avg          => Cast(Call("avg", Seq(v)), sqlType(r.tpe))
        case Reduction.AllTrue      => Call("bool_and", Seq(v))
        case Reduction.AnyTrue      => Call("bool_or", Seq(v))
        // HL7 CQL 1.5.3 Reference, Aggregate Functions. Each ignores nulls and is null when no value is left.
        case Reduction.Median       =>
          val sorted = Call("array_sort", Seq(Call("collect_list", Seq(Cast(v, sqlType(r.tpe))))))
          val n = Call("size", Seq(sorted))
          Cast(SqlExpr.Case(Seq((n === int(0)) -> Null), Some(
            (Call("get", Seq(sorted, Infix("div", n - int(1), int(2)))) + Call("get", Seq(sorted, Infix("div", n, int(2))))) /
              int(2))), sqlType(r.tpe))
        // The least of the most frequent values: the count descending, then the value.
        case Reduction.Mode         =>
          val order = if (Planner.isTemporal(r.tpe)) TemporalForms.orderKey(v, TemporalForms.Unknown, offset) else v
          Call("min_by", Seq(v, Struct(Seq("n" -> Prefix("-", Col("__cnt")), "v" -> order))))
        case Reduction.Variance           => Cast(Call("var_samp", Seq(v)), sqlType(r.tpe))
        // The root of the variance at the type's 8 places, as the reference takes it.
        case Reduction.StdDev             => Cast(Call("sqrt", Seq(Call("round", Seq(Call("var_samp", Seq(v)), int(8))))), sqlType(r.tpe))
        case Reduction.PopulationVariance => Cast(Call("var_pop", Seq(v)), sqlType(r.tpe))
        case Reduction.PopulationStdDev   => Cast(Call("sqrt", Seq(Call("round", Seq(Call("var_pop", Seq(v)), int(8))))), sqlType(r.tpe))
        // HL7 CQL 1.5.3 Reference, Aggregate Functions, Product: the exact product of the values, nulls ignored, and
        // null when no value is left. Spark SQL has no exact product aggregate, so it is a left fold in the operand's
        // exact type (Integer, Long or Decimal) over the values in list order, a null item a factor of one. It is the
        // second fold the relational lowering writes beside Min and Max (CONF-GATE-STRUCTURE).
        // Spark keeps at most 6 places of a DECIMAL(28,8) times a DECIMAL(28,8). A Decimal item is held as
        // DECIMAL(17,8), so the running DECIMAL(28,8) times it is a DECIMAL(38,8) and keeps all 8 places. An item of
        // 10^9 or more raises an error before the cast (CORE-NO-SILENT-MISLOWER). The cast alone would give null with
        // ANSI mode off, and the null would count as a factor of one.
        case Reduction.Product            =>
          val t = sqlType(r.tpe)
          val item = if (r.tpe == DecimalType) "DECIMAL(17,8)" else t
          val held = if (r.tpe != DecimalType) v else SqlExpr.Case(Seq((Call("abs", Seq(v)) >= Lit("1000000000")) ->
            Call("raise_error", Seq(str("Product of a Decimal of 10^9 or more: its exact form holds a value under 10^9")))),
            Some(v))
          val values = Field(Call("sort_array", Seq(Call("collect_list", Seq(Struct(Seq("o" -> o,
            "v" -> Call("coalesce", Seq(Cast(held, item), Cast(int(1), item))))))))), "v")
          val (acc, x) = (Col(FoldAcc), Col(FoldNext))
          SqlExpr.Case(Seq((Call("count", Seq(v)) === int(0)) -> Cast(Null, t)), Some(
            Call("aggregate", Seq(values, Cast(int(1), t), Lambda(Seq(FoldAcc, FoldNext), Cast(acc * x, t))))))
        // The product to the power of one over the count: the exponent of the mean logarithm.
        case Reduction.GeometricMean      =>
          Cast(Call("round", Seq(Call("exp", Seq(Call("avg", Seq(Call("ln", Seq(Cast(v, "DOUBLE"))))))), int(8))),
            sqlType(r.tpe))
      }
      // A reduction per enclosing row names that row's key as the row's ordinal, the column it joins on.
      val keys = scope.keys.map(k => if (rowKey.contains(k)) proj(Col(k), Ordinal) else SqlRel.Proj(Col(k)))
      SqlRel.Select(keys :+ proj(agg, name), f.fromFor(Some(scope.keys.toSet ++ agg.colRefs)), groupBy = partition)
    }
  }

  private def equivalenceType(a: CqlType, b: CqlType): CqlType =
    if (a == StringType && b == StringType) StringType
    else if (a == DecimalType || b == DecimalType) DecimalType
    else a
}
