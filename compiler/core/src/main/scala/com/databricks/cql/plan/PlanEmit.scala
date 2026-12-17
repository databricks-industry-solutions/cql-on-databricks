package com.databricks.cql.plan

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir.{CodeRef, CqlType, Library, Retrieve, ToList, ValueSetRef}
import com.databricks.cql.sema.FhirModel
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.plan.Scalar._
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlNames, SqlRel, SqlScript, SqlStmt}
import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.lower.{SqlEvalEnv, SqlScalarForms, SqlSites}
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

  def emit(plan: LibraryPlan, lib: Library, env: SqlEvalEnv, target: Option[String]): SqlLoweredLibrary = {
    val prefix = env.config.objectPrefix
    val base = SqlSites.baseView(prefix)
    val stmts = mutable.ArrayBuffer[SqlStmt](SqlStmt.CreateView(base, SqlSites.baseRel(env, lib)))
    val emitter = new Emitter(prefix, base, lib, env)
    plan.defines.foreach {
      case ValueDefine(name, v) =>
        val f = emitter.overBase
        val value = f.sql(v)
        stmts += SqlStmt.CreateView(SqlNames.obj(name, prefix),
          SqlRel.Select(Seq(SqlRel.Proj(Col(Subject)), SqlRel.Proj(value, Some(Value))), f.from))
      // A list of resources is stored as its rows, `(__subject_id, __ordinal, __val)`, as the array lowering stores it.
      case RowsDefine(name, rows) =>
        stmts += SqlStmt.CreateView(SqlNames.rel(name, prefix), emitter.relation(rows))
    }
    val tgt = target.orElse(plan.defines.lastOption.map(_.name)).map(SqlNames.obj(_, prefix)).getOrElse(base)
    val rowsDefines = plan.defines.collect { case RowsDefine(n, _) => n }.toSet
    SqlLoweredLibrary(SqlScript(stmts.toSeq, tgt), plan.defines.map(_.name), relationDefines = rowsDefines,
      listDefines = rowsDefines.map(_ -> false).toMap, objectPrefix = prefix,
      // A rows define's value type is its element's (`SqlLoweredLibrary.valueTypes`).
      valueTypes = plan.defines.map {
        case RowsDefine(n, rows) => n -> rows.elem
        case d                   => d.name -> d.tpe
      }.toMap)
  }

  /** The column a define read is joined as. */
  private def column(define: String): String = "__d_" + SqlNames.sanitize(define)

  /** The Spark SQL type of a value of CQL type `t`. */
  private[plan] def sqlType(t: CqlType): String = t match {
    case BooleanType => "BOOLEAN"
    case IntegerType => "INT"
    case LongType    => "BIGINT"
    case DecimalType => "DECIMAL(28,8)"
    case ListType(e) => s"ARRAY<${sqlType(e)}>"
    case t if Planner.isTemporal(t) => TemporalForms.SqlType
    case IntervalType(p) => s"STRUCT<low: ${sqlType(p)}, high: ${sqlType(p)}>"
    case _: QuantityType => TemporalForms.QuantityType
    case _           => "STRING" // a value of unknown type is null
  }

  private def proj(e: SqlExpr, as: String): SqlRel.Proj = SqlRel.Proj(e, Some(as))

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
  private final class Columns {
    private val bound = mutable.LinkedHashMap[SqlExpr, (String, Int)]()
    private val levelOf = mutable.HashMap[String, Int]()

    def bind(e: SqlExpr): SqlExpr = e match {
      case _: Col | _: Lit => e
      case _ =>
        val (name, _) = bound.getOrElseUpdate(e, {
          val n = s"__c${bound.size}"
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

  private final class Emitter(prefix: String, base: String, lib: Library, env: SqlEvalEnv) {

    def overBase: Frame = new Frame(SqlRel.AliasRel(SqlRel.TableRef(base), "__b"), onBase = true)
    def over(rel: SqlRel): Frame = new Frame(SqlRel.AliasRel(rel, "__i"), onBase = false)

    /** Values computed per row of `input`, which has a subject column. Call [[sql]] for each value, then [[from]].
      * `onBase` is true when the input is the base view, which holds the context resource. */
    final class Frame(input: SqlRel, onBase: Boolean) {
      private val joins = mutable.LinkedHashMap[String, SqlRel]()
      private val reductions = mutable.LinkedHashMap[Reduce, String]()
      private val cols = new Columns

      /** The input joined to what the values read, with the bound levels: a relation to select from. */
      def from: SqlRel = {
        val joined = joins.foldLeft(input) { case (acc, (alias, r)) =>
          SqlRel.Join(acc, SqlRel.AliasRel(r, alias), SqlRel.JoinKind.LeftOuter, using = Seq(Subject))
        }
        val levels = cols.levels
        if (levels.isEmpty) joined
        else SqlRel.AliasRel(levels.zipWithIndex.foldLeft(joined) { case (rel, (level, k)) =>
          val in = if (k == 0) rel else SqlRel.AliasRel(rel, s"__l$k")
          SqlRel.Select(SqlRel.Proj(Col("*")) +: level.map { case (n, e) => proj(e, n) }, in)
        }, s"__l${levels.size}")
      }

      /** The SQL of `s` in this frame. Each operator's form follows the HL7 CQL 1.5.3 Reference, through the forms
        * every lowering shares (`SqlScalarForms`). */
      def sql(s: Scalar): SqlExpr = s match {
        case Const(c, _)       => c
        case Element(_, _)     => Col(Value)
        case DefineValue(n, _) =>
          joins.getOrElseUpdate("__j_" + SqlNames.sanitize(n), SqlRel.Select(Seq(subjectCol, proj(Col(Value), column(n))),
            SqlRel.TableRef(SqlNames.obj(n, prefix))))
          // EXEC-CANON-TYPE: a define publishes a Date or DateTime as its text, so a reader types it again.
          s.tpe match {
            case t if Planner.isTemporal(t) => TemporalForms.fromStored(Col(column(n)), cols.bind)
            case IntervalType(p) if Planner.isTemporal(p) =>
              val c = Col(column(n))
              SqlExpr.Case(Seq(c.isNull -> Cast(Null, sqlType(s.tpe))), Some(Struct(Seq(
                "low" -> TemporalForms.fromStored(Field(c, "low"), cols.bind),
                "high" -> TemporalForms.fromStored(Field(c, "high"), cols.bind)))))
            case _ => Col(column(n))
          }
        case Context(n, _) if onBase => Col(n)
        case Context(n, _)     =>
          val c = "__ctx_" + SqlNames.sanitize(n)
          joins.getOrElseUpdate("__j" + c, SqlRel.Select(Seq(subjectCol, proj(Col(n), c)), SqlRel.TableRef(base)))
          Col(c)
        case MakeList(Nil, t)  => Cast(Call("array", Nil), sqlType(t))
        case MakeList(es, _)   => Call("array", es.map(sql))
        case r: Reduce         =>
          val name = reductions.getOrElseUpdate(r, {
            val n = s"__r${reductions.size}"
            joins("__rj" + reductions.size) = reduction(r, n)
            n
          })
          reduced(r, Col(name))
        case Op(op, args, _)   => this.op(s, op, args)
      }

      private def op(s: Scalar, op: ScalarOp, args: Seq[Scalar]): SqlExpr = {
        val go = (x: Scalar) => sql(x)
        lazy val a = go(args(0))
        lazy val b = go(args(1))
        val temporal = args.nonEmpty && Planner.isTemporal(args(0).tpe)
        op match {
          case ScalarOp.Equal | ScalarOp.NotEqual | ScalarOp.Less | ScalarOp.Greater | ScalarOp.LessOrEqual |
               ScalarOp.GreaterOrEqual => compared(op, None, args, a, b)
          case ScalarOp.Equivalent if temporal => TemporalForms.equivalent(a, known(args(0)), b, known(args(1)), cols.bind)
          case ScalarOp.AtPrecision(o, p) => compared(o, p, args, a, b)
          case ScalarOp.MakeInterval      => Struct(Seq("low" -> a, "high" -> b))
          case ScalarOp.ChoiceCase        =>
            throw UnsupportedNode("Choice", "a choice read as a value, which the relational lowering does not lower")
          case ScalarOp.Choice(t, base)   =>
            throw UnsupportedNode("Choice", s"the choice $t.$base read as a value, which the relational lowering does not lower")
          case ScalarOp.Bound(high)       => Field(cols.bind(go(args(0))), if (high) "high" else "low")
          case ScalarOp.Predecessor | ScalarOp.Successor if temporal =>
            TemporalForms.step(a, op == ScalarOp.Predecessor, cols.bind)
          case ScalarOp.FromText          => TemporalForms.fromText(a, cols.bind)
          case ScalarOp.Stored            => stored(args(0), a)
          case ScalarOp.DateFrom          => TemporalForms.dateFrom(a, cols.bind)
          case ScalarOp.Component(rank)   => TemporalForms.component(cols.bind(a), rank)
          case ScalarOp.FhirQuantity      => TemporalForms.fhirQuantity(a, cols.bind)
          case ScalarOp.AddQuantity(minus) => TemporalForms.addQuantity(a, b, minus, cols.bind)
          case ScalarOp.AddCalendar(unit, minus) =>
            TemporalForms.add(a, if (minus) Prefix("-", b) else b, unit, cols.bind)
          case ScalarOp.Between(difference, unit, rank, high) =>
            TemporalForms.between(difference, unit, rank, high, a, known(args(0)), b, known(args(1)), cols.bind)
          case ScalarOp.And             => a && b
          case ScalarOp.Or              => a || b
          case ScalarOp.Not             => !a
          case ScalarOp.Xor             => xor(a, b)
          case ScalarOp.Implies         => !a || b
          case ScalarOp.IsTrue          => a <=> bool(true)
          case ScalarOp.IsFalse         => a <=> bool(false)
          case ScalarOp.IsNull          => a.isNull
          // LANG-EQUIV: String case and whitespace insensitive, Decimal to 2 places, never null.
          case ScalarOp.Equivalent      => equivAt(equivalenceType(args(0).tpe, args(1).tpe))(a, b)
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
            SqlExpr.Case(parts.init.grouped(2).map(p => p(0) -> p(1)).toSeq, Some(parts.last))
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

      /** The value of reduction `r` for a subject, from its column `c`: the value when the subject has no rows. */
      private def reduced(r: Reduce, c: SqlExpr): SqlExpr = r.kind match {
        case Reduction.Exists | Reduction.Contains | Reduction.AnyTrue => Call("coalesce", Seq(c, bool(false)))
        case Reduction.AllTrue => Call("coalesce", Seq(c, bool(true)))
        case Reduction.Count   => Call("coalesce", Seq(c, int(0)))
        // A define's list of Date or DateTime values nests their text (`ScalarOp.Stored`).
        case Reduction.Nest    =>
          val elemType = r.rel match {
            case Rel.Map(_, _, Op(ScalarOp.Stored, _, _), e) if Planner.isTemporal(e) => "STRING"
            case Rel.Map(_, _, Op(ScalarOp.Stored, _, _), _) => "STRUCT<low: STRING, high: STRING>"
            case other                                     => sqlType(other.elem)
          }
          Call("coalesce", Seq(c, Cast(Call("array", Nil), s"ARRAY<$elemType>")))
        case _                 => c
      }

      /** Comparison `o` of `args`, whose SQL is `a` and `b`, at precision `p` for temporal points. A bound of an
        * interval that is not null reads as an infinity when it is null: below every point for a low bound, above
        * for a high one (LANG-INTERVAL). A null interval gives null. */
      private def compared(o: ScalarOp, p: Option[Int], args: Seq[Scalar], a: => SqlExpr, b: => SqlExpr): SqlExpr = {
        val core =
          if (Planner.isTemporal(args(0).tpe) || Planner.isTemporal(args(1).tpe))
            TemporalForms.compare(outcome(o), a, known(args(0)), b, known(args(1)), p, cols.bind)
          else o match {
            case ScalarOp.Equal          => a === b
            case ScalarOp.NotEqual       => a =!= b
            case ScalarOp.Less           => a < b
            case ScalarOp.Greater        => a > b
            case ScalarOp.LessOrEqual    => a <= b
            case ScalarOp.GreaterOrEqual => a >= b
            case other                   => throw new IllegalArgumentException(s"$other is no comparison")
          }
        val bounds = args.take(2).map {
          case Op(ScalarOp.Bound(high), Seq(iv), _) => Some((cols.bind(sql(iv)), if (high) 1 else -1))
          case _                                    => None
        }
        if (bounds.forall(_.isEmpty)) core
        else {
          val out = outcome(o)
          def decide(x: Int, y: Int) = bool(if (x < y) out.less else if (x > y) out.greater else out.equal)
          val (sa, sb) = (bounds(0).fold(0)(_._2), bounds(1).fold(0)(_._2))
          val both = if (bounds.forall(_.isDefined)) Seq((a.isNull && b.isNull) -> decide(sa, sb)) else Nil
          SqlExpr.Case(Seq(bounds.flatten.map(_._1.isNull).reduce(_ || _) -> Null) ++ both ++
            bounds(0).map(_ => a.isNull -> decide(sa, 0)) ++ bounds(1).map(_ => b.isNull -> decide(0, sb)), Some(core))
        }
      }

      /** Value `s`, whose SQL is `v`, in the result encoding (EXEC-CANON-TYPE): a Date or DateTime as its text, an
        * interval of them as a struct of their texts. */
      private def stored(s: Scalar, v: SqlExpr): SqlExpr = s.tpe match {
        case IntervalType(_) =>
          val iv = cols.bind(v)
          SqlExpr.Case(Seq(iv.isNull -> Cast(Null, "STRUCT<low: STRING, high: STRING>")), Some(Struct(Seq(
            "low" -> TemporalForms.toStored(Field(iv, "low"), TemporalForms.Unknown, cols.bind),
            "high" -> TemporalForms.toStored(Field(iv, "high"), TemporalForms.Unknown, cols.bind)))))
        case _ => TemporalForms.toStored(v, known(s), cols.bind)
      }

      /** The order of value `s`: a Date or DateTime by its instant (`TemporalForms.orderKey`). */
      def orderKey(s: Scalar): SqlExpr =
        if (Planner.isTemporal(s.tpe)) TemporalForms.orderKey(cols.bind(sql(s)), known(s)) else sql(s)
    }

    /** The rows of `r`: `(__subject_id, __ordinal, __val)`. */
    def relation(r: Rel): SqlRel = r match {
      case Rel.Scan(retrieve, _) => scan(retrieve)
      case Rel.Rows(define, _) =>
        SqlRel.Select(Seq(subjectCol, ordinalCol, valueCol), SqlRel.TableRef(SqlNames.rel(define, prefix)))
      case Rel.Unnest(list, elem) =>
        val f = overBase
        val array = f.sql(list)
        // EXEC-CANON-TYPE: a define's list of Date or DateTime values holds their text, so each is typed again.
        val v = list match {
          case DefineValue(_, _) if Planner.isTemporal(elem) => TemporalForms.fromStored(Col("__v"), identity)
          case DefineValue(_, _) if Planner.holdsTemporal(elem) =>
            SqlExpr.Case(Seq(Col("__v").isNull -> Cast(Null, sqlType(elem))), Some(Struct(Seq(
              "low" -> TemporalForms.fromStored(Field(Col("__v"), "low"), identity),
              "high" -> TemporalForms.fromStored(Field(Col("__v"), "high"), identity)))))
          case _                                             => Col("__v")
        }
        SqlRel.Select(Seq(subjectCol, proj(Col("__o"), Ordinal), proj(v, Value)),
          SqlRel.LateralView(f.from, Call("posexplode", Seq(array)), "__u", Seq("__o", "__v")))
      // The predicate is the one value a generator gives, and the filter reads only that value. Spark does not push a
      // filter on a generated column below its generator, so the filter does not copy the bound columns it reads
      // into itself at each level below.
      case Rel.Filter(in, _, pred) =>
        val f = over(relation(in))
        val p = f.sql(pred)
        SqlRel.Select(Seq(subjectCol, ordinalCol, valueCol),
          SqlRel.LateralView(f.from, Call("explode", Seq(Call("array", Seq(p)))), "__k", Seq("__keep")),
          where = Some(Col("__keep")))
      case Rel.Map(in, _, value, _) =>
        val f = over(relation(in))
        val v = f.sql(value)
        SqlRel.Select(Seq(subjectCol, ordinalCol, proj(v, Value)), f.from)
      // HL7 CQL 1.5.3 Reference, Query Evaluation, Sort: a null sorts lowest. Ties keep the input order.
      case Rel.Sort(in, _, keys) =>
        val f = over(relation(in))
        val ks = keys.map(k => SqlRel.SortKey(f.orderKey(k.key), k.ascending, Some(k.ascending))) :+
          SqlRel.SortKey(Col(Ordinal))
        SqlRel.Select(Seq(subjectCol, proj(Over(Call("row_number", Nil), Seq(Col(Subject)), ks), Ordinal), valueCol),
          f.from)
      // A Date or DateTime is distinct by its instant and precision (List Operators, Distinct: equality), and the first
      // of equal values is kept.
      case Rel.Distinct(in) if Planner.isTemporal(in.elem) =>
        val v = Col(Value)
        SqlRel.Select(Seq(subjectCol, proj(Call("min", Seq(Col(Ordinal))), Ordinal),
          proj(Call("min_by", Seq(v, Col(Ordinal))), Value)), SqlRel.AliasRel(relation(in), "__i"),
          groupBy = Seq(Col(Subject), TemporalForms.orderKey(v, TemporalForms.Unknown),
            Call("least", Seq(Field(v, "p"), int(5)))))
      case Rel.Distinct(in) =>
        SqlRel.Select(Seq(subjectCol, proj(Call("min", Seq(Col(Ordinal))), Ordinal), valueCol),
          SqlRel.AliasRel(relation(in), "__i"), groupBy = Seq(Col(Subject), Col(Value)))
      case Rel.Concat(l, rr, t) =>
        def arm(x: Rel, branch: Int) = SqlRel.Select(Seq(subjectCol, proj(int(branch), "__branch"), ordinalCol,
          proj(Cast(Col(Value), sqlType(t)), Value)), SqlRel.AliasRel(relation(x), "__i"))
        val order = Seq(SqlRel.SortKey(Col("__branch")), SqlRel.SortKey(Col(Ordinal)))
        SqlRel.Select(Seq(subjectCol, proj(Over(Call("row_number", Nil), Seq(Col(Subject)), order), Ordinal), valueCol),
          SqlRel.AliasRel(SqlRel.UnionAll(Seq(arm(l, 0), arm(rr, 1))), "__c"))
    }

    /** DATA-RETRIEVER: the resources of retrieve `r`, from its mount (BIND-CALL-SITE), filtered by its codes and
      * profile. The ordinal numbers each subject's resources by id, so the order does not depend on the data's. */
    private def scan(r: Retrieve): SqlRel = {
      val rt = FhirModel.localName(r.dataType)
      val mount = SqlRel.AliasRel(SqlSites.retrieveMount(Some(r), rt, lib, env), "__m")
      val resource = Col(SystemColumns.Resource)
      def codings: SqlExpr = {
        val cp = SqlSites.resolveCodeSlot(rt, r.codeProperty.getOrElse(
          throw UnsupportedNode("Retrieve", s"code-filtered retrieve [$rt] has no codeProperty to test membership on")))
        SqlSites.codingsOf(resource, Some(rt), cp, FhirModel.isListElement(rt, cp))
      }
      // LANG-TERMINOLOGY: one code is a pair the codings contain. A value set is the equi-semi-join both lowerings
      // share.
      def hasCode(system: String, code: String): SqlExpr = {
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
        case Some(ValueSetRef(n, _)) =>
          (SqlSites.valueSetSemiJoin(mount, resource, codings, SqlSites.valueSetId(lib, n), lib, env), None)
        case Some(CodeRef(n, _)) =>
          val (system, code) = SqlSites.codePair(lib, n)
          (mount, Some(hasCode(system, code)))
        case Some(other) => throw UnsupportedNode(other.elmType, s"retrieve [$rt] code filter must be a value set or a code")
      }
      val filters = (codeFilter.toSeq ++ SqlSites.profileScanFilter(r)).reduceOption(_ && _)
      val order = Seq(SqlRel.SortKey(SqlSites.resourceIdOf(resource)))
      SqlRel.Select(Seq(subjectCol, proj(Over(Call("row_number", Nil), Seq(Col(Subject)), order), Ordinal),
        proj(resource, Value)), from, where = filters)
    }

    /** One row per subject with rows in `r.rel`: the reduction as column `name`. HL7 CQL 1.5.3 Reference, List
      * Operators and Aggregate Functions: each ignores null values except First, Last, Singleton, the indexer and
      * In. */
    def reduction(r: Reduce, name: String): SqlRel = {
      val rows = relation(r.rel)
      // The indexer counts positions in order, so the rows are numbered from 0 first.
      val input = if (r.kind != Reduction.At) rows
        else SqlRel.Select(Seq(SqlRel.Proj(Col("*")), proj(Over(Call("row_number", Nil), Seq(Col(Subject)),
          Seq(SqlRel.SortKey(Col(Ordinal)))) - int(1), "__pos")), SqlRel.AliasRel(rows, "__n"))
      val f = over(input)
      val args = r.args.map(f.sql)
      val (v, o) = (Col(Value), Col(Ordinal))
      def first(at: SqlExpr): SqlExpr = Call("min_by", Seq(v, at))
      val agg = r.kind match {
        case Reduction.Exists       => Call("count", Seq(v)) > int(0)
        case Reduction.Count        => Cast(Call("count", Seq(v)), "INT")
        case Reduction.First        => first(o)
        case Reduction.Last         => Call("max_by", Seq(v, o))
        // LANG-RUNTIME-COND: several values give null.
        case Reduction.Singleton    => SqlExpr.Case(Seq((Call("count", Seq(int(1))) > int(1)) -> Null), Some(first(o)))
        case Reduction.At           => first(SqlExpr.Case(Seq((Col("__pos") === args(0)) -> int(0)), None))
        case Reduction.Contains     => Call("bool_or", Seq(v <=> args(0)))
        case Reduction.FirstNotNull => first(SqlExpr.Case(Seq(v.isNotNull -> o), None))
        case Reduction.Nest         => Field(Call("sort_array", Seq(Call("collect_list", Seq(Struct(Seq("o" -> o, "v" -> v)))))), "v")
        case Reduction.Sum          => Cast(Call("sum", Seq(v)), sqlType(r.tpe))
        // A Date or DateTime orders by its instant (`TemporalForms.orderKey`).
        case Reduction.Min if Planner.isTemporal(r.tpe) => Call("min_by", Seq(v, TemporalForms.orderKey(v, TemporalForms.Unknown)))
        case Reduction.Max if Planner.isTemporal(r.tpe) => Call("max_by", Seq(v, TemporalForms.orderKey(v, TemporalForms.Unknown)))
        case Reduction.Min          => Call("min", Seq(v))
        case Reduction.Max          => Call("max", Seq(v))
        case Reduction.Avg          => Cast(Call("avg", Seq(v)), sqlType(r.tpe))
        case Reduction.AllTrue      => Call("bool_and", Seq(v))
        case Reduction.AnyTrue      => Call("bool_or", Seq(v))
      }
      SqlRel.Select(Seq(subjectCol, proj(agg, name)), f.from, groupBy = Seq(Col(Subject)))
    }
  }

  private def equivalenceType(a: CqlType, b: CqlType): CqlType =
    if (a == StringType && b == StringType) StringType
    else if (a == DecimalType || b == DecimalType) DecimalType
    else a
}
