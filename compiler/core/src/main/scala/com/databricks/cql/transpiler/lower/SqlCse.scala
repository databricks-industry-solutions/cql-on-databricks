package com.databricks.cql.transpiler.lower

import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlRel, SqlRender}

import java.util.IdentityHashMap
import scala.collection.mutable

/** ARCH-SQL-CSE: a define statement's repeated row values are computed once.
  *
  * The lowering inlines a function at every call and a relation query's `let` at every reference, and it lowers a
  * value read twice (the list `Last` reads for its size and its element) twice. Each copy is the same SQL, so one
  * per-encounter define that reads a first-of-kind singleton from three predicates holds three copies of the
  * singleton's query, each holding every copy of the stay interval it compares with. The SQL grows with the product
  * of the reference counts. This pass binds each repeated subexpression once and every use reads the binding.
  *
  * The pass works on the statement's SQL tree, after lowering, when the statement is larger than [[TargetBytes]]:
  *   1. It names each lambda's parameters by its body, so copies the lowering named differently are equal, and
  *      interns the expressions, so every copy of one subexpression is one object.
  *   2. For each expression of each `SELECT` (its `WHERE`, each projection, each `ORDER BY` key), it counts each
  *      subexpression's uses. A subexpression used twice or more that reads no lambda variable is a value of the
  *      row; one that reads a lambda's variable is a value of that lambda. Its outermost such occurrences are bound
  *      once in a one-element carrier array, the `let` carrier's shape (EMIT-SQL-LET-CARRIER), at the expression or at
  *      the start of the lambda's body: `element_at(transform(array(named_struct('__sh0', <value>)), __shv0 ->
  *      <expression>), 1)`, and each use reads `__shv0.__sh0`. A value that reads another bound value is bound in a
  *      later `transform` of the carrier, which carries the earlier fields forward.
  *   3. It binds the values that save the most first, and stops once the statement is [[TargetBytes]] or less.
  *
  * The binding lives inside the expression, not in a projected column: Spark's optimizer substitutes a column's
  * definition into a filter it pushes below the projection, and adds a constraint per projected alias, so a column
  * per value would be copied back into every predicate that reads it and the constraint set would explode.
  *
  * A bound value is computed whenever its expression is, where its uses may have been guarded (a `CASE` branch, a
  * `coalesce` fallback, a lambda over an empty list). So a value that can raise an error (`raise_error`, a division,
  * an `element_at` that can be out of range, a numeric cast) is bound only when one of its uses is evaluated whenever
  * the expression is. A value holding an aggregate or a window is never bound, and a `SELECT` that groups binds
  * nothing. A value that reads an alias its own `SELECT` projects (a lateral column alias) is bound like any other:
  * the carrier sits in that same projection, where the alias is visible.
  *
  * EMIT-SQL-ANALYZER-PASSES: every statement, whatever its size, also has its filters folded into the projections
  * over them ([[Run.folded]]). */
private[lower] object SqlCse {

  /** The smallest value worth binding (estimated SQL bytes): a smaller one is cheaper to read again. */
  private val MinBytes = 64L

  /** A statement up to this size (estimated SQL bytes) binds nothing, and a larger one binds until it is at most this
    * size. A binding makes Spark's analyzer resolve the bound value before the expression that reads it, a pass or more
    * per carrier `transform`, where the inlined copies resolve side by side; so a statement binds only what its size
    * needs. */
  private val TargetBytes = 256000L

  /** The least saving (estimated SQL bytes over a value's uses) a binding must make, tried largest first: the first
    * that brings the statement to [[TargetBytes]] binds the fewest values. */
  private val Savings = Seq(65536L, 16384L, 4096L, 1024L, 512L)

  /** The most binding rounds in one scope. Each round's values read only later rounds', so the carrier has at most
    * this many `transform`s before the expression, and Spark's analyzer one pass per `transform`. */
  private val MaxRounds = 3

  private val Aggregates = Set("count", "sum", "avg", "mean", "min", "max", "collect_list", "collect_set",
    "array_agg", "first", "last", "first_value", "last_value", "any_value", "bool_and", "bool_or", "every", "some",
    "any", "max_by", "min_by", "count_if", "stddev", "stddev_pop", "stddev_samp", "variance", "var_pop", "var_samp",
    "percentile", "percentile_approx", "median", "mode", "approx_count_distinct", "listagg", "string_agg", "product",
    "try_sum", "try_avg", "grouping", "grouping_id", "kurtosis", "skewness", "corr", "covar_pop", "covar_samp",
    "bit_and", "bit_or", "bit_xor")

  /** The Spark types a cast to a number names. */
  private def NumericCast(ty: String): Boolean = {
    val t = ty.trim.toUpperCase
    Seq("INT", "BIGINT", "SMALLINT", "TINYINT", "DECIMAL", "DOUBLE", "FLOAT", "LONG").exists(t.startsWith)
  }

  /** Functions that can fail on a value their guard would have kept from them (Spark ANSI mode). */
  private val MayRaise = Set("raise_error", "assert_true", "make_date", "make_timestamp", "make_timestamp_ntz",
    "to_date", "to_timestamp", "to_timestamp_ntz", "to_number", "sequence")

  /** `rel` with its filters folded into the projections over them, and, when it is larger than [[TargetBytes]], the
    * repeated values of each expression bound. */
  def apply(rel: SqlRel): SqlRel = {
    val folded = new Run(None).rel(rel)
    if (SqlRender.sizeOf(folded) <= TargetBytes) folded
    else {
      val tries = Savings.iterator.map(s => new Run(Some(s)).rel(folded))
      var last = folded
      tries.find { r => last = r; SqlRender.sizeOf(r) <= TargetBytes }.getOrElse(last)
    }
  }

  private final class Ref(val e: SqlExpr) {
    override def hashCode: Int = System.identityHashCode(e)
    override def equals(o: Any): Boolean = o match { case r: Ref => r.e eq e; case _ => false }
  }

  private def kids(e: SqlExpr): Seq[SqlExpr] = e match {
    case Col(_) | Lit(_)  => Nil
    case Field(b, _)      => Seq(b)
    case Call(_, as)      => as
    case Infix(_, l, r)   => Seq(l, r)
    case Prefix(_, x)     => Seq(x)
    case Postfix(x, _)    => Seq(x)
    case Case(ws, o)      => ws.flatMap { case (c, v) => Seq(c, v) } ++ o.toSeq
    case Cast(x, _)       => Seq(x)
    case TryCast(x, _)    => Seq(x)
    case Lambda(_, b)     => Seq(b)
    case Struct(fs)       => fs.map(_._2)
    case Over(f, p, o)    => f +: (p ++ o.map(_.expr))
  }

  /** `e` with its children replaced by `ks`, in [[kids]] order. */
  private def withKids(e: SqlExpr, ks: Seq[SqlExpr]): SqlExpr = e match {
    case Col(_) | Lit(_)  => e
    case Field(_, n)      => Field(ks.head, n)
    case Call(f, _)       => Call(f, ks)
    case Infix(o, _, _)   => Infix(o, ks(0), ks(1))
    case Prefix(o, _)     => Prefix(o, ks.head)
    case Postfix(_, o)    => Postfix(ks.head, o)
    case Case(ws, o)      =>
      val pairs = ks.take(ws.size * 2).grouped(2).map(p => (p(0), p(1))).toSeq
      Case(pairs, if (o.isDefined) Some(ks.last) else None)
    case Cast(_, t)       => Cast(ks.head, t)
    case TryCast(_, t)    => TryCast(ks.head, t)
    case Lambda(ps, _)    => Lambda(ps, ks.head)
    case Struct(fs)       => Struct(fs.map(_._1).zip(ks))
    case Over(_, p, o)    =>
      val (pk, ok) = ks.tail.splitAt(p.size)
      Over(ks.head, pk, o.zip(ok).map { case (k, x) => k.copy(expr = x) })
  }

  /** The children of `e` evaluated whenever `e` is: a `CASE` evaluates its first condition, `coalesce` its first
    * argument, `AND`/`OR` their left operand, and a lambda none of its body. */
  private def strictKids(e: SqlExpr): Seq[SqlExpr] = e match {
    case Case(ws, _)                                                  => ws.headOption.map(_._1).toSeq
    case Call(f, as) if Set("coalesce", "ifnull", "nvl", "nvl2", "if")(f.toLowerCase) => as.take(1)
    case Infix(op, l, _) if op.equalsIgnoreCase("AND") || op.equalsIgnoreCase("OR") => Seq(l)
    case Lambda(_, _)                                                 => Nil
    case _                                                            => kids(e)
  }

  /** The node's own SQL bytes, as [[com.databricks.cql.transpiler.emit.SqlRender.sizeOf]] counts them. */
  private def ownBytes(e: SqlExpr): Long = e match {
    case Col(n)          => n.length + 2L
    case Field(_, n)     => n.length + 3L
    case Lit(t)          => t.length.toLong
    case Call(f, as)     => f.length + 2L + 2L * as.size
    case Infix(op, _, _) => op.length + 4L
    case Prefix(op, _)   => op.length + 2L
    case Postfix(_, op)  => op.length + 2L
    case Case(ws, _)     => 12L * ws.size + 10L
    case Cast(_, t)      => t.length + 10L
    case TryCast(_, t)   => t.length + 14L
    case Lambda(ps, _)   => ps.map(_.length + 2L).sum + 6L
    case Struct(fs)      => fs.map(_._1.length + 16L).sum + 14L
    case Over(_, _, o)   => 8L * o.size + 20L
  }

  private def saving(uses: Long, bytes: Long): Long =
    if (bytes > 0 && uses - 1 > Long.MaxValue / bytes) Long.MaxValue else (uses - 1) * bytes

  private def sat(a: Long, b: Long): Long = { val s = a + b; if (s < 0 || s < a) Long.MaxValue else s }

  /** One pass over a statement: `minSaving` is the least saving a binding makes, none binding nothing. */
  private final class Run(minSaving: Option[Long]) {
    private val interned = new IdentityHashMap[SqlExpr, SqlExpr]()
    private val table    = mutable.HashMap.empty[(SqlExpr, Seq[Ref]), SqlExpr]
    private val sizes    = new IdentityHashMap[SqlExpr, java.lang.Long]()
    private val frees    = new IdentityHashMap[SqlExpr, Set[String]]()
    private val flags    = new IdentityHashMap[SqlExpr, java.lang.Integer]() // 1 aggregate/window, 2 may raise
    private val lambdaVars = mutable.Set.empty[String]
    private var counter  = 0

    /** The lambda parameter names of the statement's expressions, before they are renamed by [[canon]]. */
    private val boundNames = mutable.Set.empty[String]
    private def collectBound(e: SqlExpr, seen: IdentityHashMap[SqlExpr, java.lang.Boolean]): Unit =
      if (!seen.containsKey(e)) {
        seen.put(e, true)
        e match { case Lambda(ps, _) => boundNames ++= ps; case _ => () }
        kids(e).foreach(collectBound(_, seen))
      }

    private val masks = new IdentityHashMap[SqlExpr, java.lang.Integer]()
    /** A hash of `e` that reads every lambda variable as the same name, so it is the same for two copies of a lambda
      * whose variables are named differently. */
    private def masked(e: SqlExpr): Int = {
      val hit = masks.get(e)
      if (hit != null) return hit
      val h = e match {
        case Col(n) if boundNames(n) || n.startsWith("__lv") => 0x5a17
        case Lambda(ps, b)                                   => (ps.size, masked(b)).hashCode
        case _ => (withKids(e, kids(e).map(_ => Lit(""))), kids(e).map(masked)).hashCode
      }
      masks.put(e, h); h
    }

    private val canons = new IdentityHashMap[SqlExpr, SqlExpr]()
    /** `e` with every lambda's parameters named by its body (`__lv<hash>_<i>`), so copies of one lambda the lowering
      * named differently are the same expression. A lambda's names differ from those of every lambda inside it, whose
      * bodies are smaller. */
    private def canon(e: SqlExpr): SqlExpr = {
      val hit = canons.get(e)
      if (hit != null) return hit
      val out = e match {
        case Lambda(ps, b) =>
          val b1 = canon(b)
          val h  = (ps.size, masked(b1)).hashCode
          val names = ps.indices.map(i => f"__lv${h & 0xffffffffL}%08x_$i")
          val ren = ps.zip(names).toMap
          val memo = new IdentityHashMap[SqlExpr, SqlExpr]()
          def rename(x: SqlExpr): SqlExpr = {
            val m = memo.get(x)
            if (m != null) return m
            val r = x match {
              case Col(n) if ren.contains(n)            => Col(ren(n))
              case Lambda(qs, _) if qs.exists(ren.contains) => x
              case _ =>
                val ks = kids(x); val nk = ks.map(rename)
                if (nk.corresponds(ks)(_ eq _)) x else withKids(x, nk)
            }
            memo.put(x, r); r
          }
          Lambda(names, rename(b1))
        case _ =>
          val ks = kids(e); val nk = ks.map(canon)
          if (nk.corresponds(ks)(_ eq _)) e else withKids(e, nk)
      }
      canons.put(e, out); out
    }

    /** One object per distinct subexpression. */
    def intern(e: SqlExpr): SqlExpr = {
      val hit = interned.get(e)
      if (hit != null) return hit
      val ks = kids(e).map(intern)
      e match { case Lambda(ps, _) => lambdaVars ++= ps; case _ => () }
      val shell = withKids(e, ks.map(_ => Lit(""))) // the node's own fields, children blanked
      val key = (shell, ks.map(new Ref(_)))
      val out = table.getOrElseUpdate(key, if (ks.corresponds(kids(e))(_ eq _)) e else withKids(e, ks))
      interned.put(e, out); interned.put(out, out)
      out
    }

    private def size(e: SqlExpr): Long = {
      val hit = sizes.get(e)
      if (hit != null) return hit
      val s = kids(e).foldLeft(ownBytes(e))((a, k) => sat(a, sat(size(k), 2L)))
      sizes.put(e, s); s
    }

    private def free(e: SqlExpr): Set[String] = {
      val hit = frees.get(e)
      if (hit != null) return hit
      val f = e match {
        case Col(n)        => Set(n)
        case Lambda(ps, b) => free(b) -- ps
        case _             => kids(e).foldLeft(Set.empty[String])(_ ++ free(_))
      }
      frees.put(e, f); f
    }

    private def flag(e: SqlExpr): Int = {
      val hit = flags.get(e)
      if (hit != null) return hit
      val own = e match {
        case _: Over                                       => 1
        case Call(f, _) if Aggregates(f.toLowerCase)       => 1
        case Call(f, _) if MayRaise(f.toLowerCase)         => 2
        case Call(f, Seq(a, Lit("1"))) if f.equalsIgnoreCase("element_at") && oneElement(a) => 0
        case Call(f, _) if f.equalsIgnoreCase("element_at") => 2
        case Infix(op, _, _) if op == "/" || op == "%" || op.equalsIgnoreCase("div") => 2
        // ANSI mode: a cast to a number fails on a value its guard would have kept from it (a dateTime string read
        // as an age); a cast of a literal does not.
        case Cast(x, ty) if NumericCast(ty) && !literal(x)  => 2
        case _                                             => 0
      }
      val f = kids(e).foldLeft(own)(_ | flag(_))
      flags.put(e, f); f
    }

    /** A constant: a literal, a cast of one, or a field of a struct of them (a quantity literal's `value`). */
    private def literal(x: SqlExpr): Boolean = x match {
      case Lit(_)       => true
      case Cast(y, _)   => literal(y)
      case Struct(fs)   => fs.forall(f => literal(f._2))
      case Field(b, _)  => literal(b)
      case _            => false
    }

    /** An array of one element: `array(x)`, through `transform`s of it (the carrier shape). */
    private def oneElement(a: SqlExpr): Boolean = a match {
      case Call(f, Seq(_)) if f.equalsIgnoreCase("array")              => true
      case Call(f, Seq(x, _: Lambda)) if f.equalsIgnoreCase("transform") => oneElement(x)
      case _                                                           => false
    }

    /** A column or a field path off one: cheaper to read again than to bind. */
    private def isPath(e: SqlExpr): Boolean = e match {
      case Col(_)      => true
      case Field(b, _) => isPath(b)
      case Lit(_)      => true
      case _           => false
    }

    /** `e` with every node of `reads` replaced by its read, not inside an `opaque` lambda. */
    private def replaced(e: SqlExpr, reads: IdentityHashMap[SqlExpr, SqlExpr], memo: IdentityHashMap[SqlExpr, SqlExpr],
                         opaque: SqlExpr => Boolean): SqlExpr = {
      val b = reads.get(e)
      if (b != null) return b
      if (opaque(e)) return e
      val hit = memo.get(e)
      if (hit != null) return hit
      val ks = kids(e)
      val nk = ks.map(replaced(_, reads, memo, opaque))
      val out = if (nk.corresponds(ks)(_ eq _)) e else withKids(e, nk)
      memo.put(e, out); out
    }

    /** The uses of each subexpression in `roots`, not counting inside a node of `stop` or an `opaque` lambda. */
    private def uses(roots: Seq[SqlExpr], stop: IdentityHashMap[SqlExpr, String],
                     opaque: SqlExpr => Boolean): IdentityHashMap[SqlExpr, java.lang.Long] = {
      def into(e: SqlExpr): Boolean = !stop.containsKey(e) && !opaque(e)
      val order = mutable.ArrayBuffer.empty[SqlExpr]
      val seen  = new IdentityHashMap[SqlExpr, java.lang.Boolean]()
      def visit(e: SqlExpr): Unit = if (!seen.containsKey(e)) {
        seen.put(e, true)
        if (into(e)) kids(e).foreach(visit)
        order += e
      }
      roots.foreach(visit)
      val occ = new IdentityHashMap[SqlExpr, java.lang.Long]()
      def add(e: SqlExpr, n: Long): Unit = { val o = occ.get(e); occ.put(e, sat(if (o == null) 0L else o, n)) }
      roots.foreach(add(_, 1L))
      order.reverseIterator.foreach { e =>
        val n = occ.get(e)
        if (n != null && into(e)) kids(e).foreach(add(_, n))
      }
      occ
    }

    /** The nodes evaluated whenever `root` is: reached from it through [[strictKids]] only. */
    private def strict(root: SqlExpr): IdentityHashMap[SqlExpr, java.lang.Boolean] = {
      val out = new IdentityHashMap[SqlExpr, java.lang.Boolean]()
      val stack = mutable.Stack(root)
      while (stack.nonEmpty) {
        val e = stack.pop()
        if (!out.containsKey(e)) { out.put(e, true); strictKids(e).foreach(stack.push) }
      }
      out
    }

    /** A value worth binding in the scope of a lambda over `params` (none: the row): it reads one of `params` and no
      * lambda variable but those and the `outer` ones bound around the lambda, or no lambda variable at all for the
      * row; it is not trivially cheap; it holds no aggregate; and when it can raise an error, the scope evaluates it
      * anyway. */
    private def candidate(e: SqlExpr, safe: IdentityHashMap[SqlExpr, java.lang.Boolean], params: Set[String],
                          outer: Set[String]): Boolean =
      !isPath(e) && !e.isInstanceOf[Lambda] && size(e) >= MinBytes && (flag(e) & 1) == 0 &&
        ((flag(e) & 2) == 0 || safe.containsKey(e)) && {
          val vars = free(e).filter(lambdaVars)
          if (params.isEmpty) vars.isEmpty else vars.exists(params) && vars.forall(v => params(v) || outer(v))
        }

    /** Choose the values of `root` to bind, outermost first: a value repeated inside a chosen one is chosen in a later
      * round. `binds` names every chosen node. */
    private def choose(root: SqlExpr, params: Set[String], outer: Set[String], opaque: SqlExpr => Boolean,
                       binds: IdentityHashMap[SqlExpr, String]): Seq[SqlExpr] = {
      val safe   = strict(root)
      val chosen = mutable.ArrayBuffer.empty[SqlExpr]
      var more   = true
      var round  = 0
      while (more && round < MaxRounds) {
        round += 1
        val scope = root +: chosen.toSeq.flatMap(kids)
        val occ = uses(scope, binds, opaque)
        val fresh = mutable.ArrayBuffer.empty[SqlExpr]
        val seen = new IdentityHashMap[SqlExpr, java.lang.Boolean]()
        def pick(e: SqlExpr): Unit = if (!seen.containsKey(e) && !binds.containsKey(e) && !opaque(e)) {
          seen.put(e, true)
          val n = occ.get(e)
          if (n != null && n >= 2L && candidate(e, safe, params, outer) && saving(n, size(e)) >= minSaving.get) fresh += e
          else kids(e).foreach(pick)
        }
        scope.foreach(pick)
        fresh.foreach { e => binds.put(e, s"__sh$counter"); counter += 1 }
        chosen ++= fresh
        more = fresh.nonEmpty
      }
      chosen.toSeq
    }

    /** `rel` with the repeated row values of each of its `SELECT`s bound. */
    def rel(r: SqlRel): SqlRel = r match {
      case s: SqlRel.Select       => select(s)
      case SqlRel.AliasRel(x, a)  => SqlRel.AliasRel(rel(x), a)
      case SqlRel.With(ctes, b)   => SqlRel.With(ctes.map { case (n, x) => n -> rel(x) }, rel(b))
      case SqlRel.UnionAll(ps)    => SqlRel.UnionAll(ps.map(rel))
      case j: SqlRel.Join         => j.copy(left = rel(j.left), right = rel(j.right))
      case lv: SqlRel.LateralView => lv.copy(input = rel(lv.input))
      case other                  => other
    }

    private def select(s0: SqlRel.Select): SqlRel = folded(select1(s0))

    /** EMIT-SQL-ANALYZER-PASSES: `SELECT *, <cols> FROM (SELECT * FROM <f> WHERE <p>)` as
      * `SELECT * FROM (SELECT *, <cols>, <p> AS __shw<N> FROM <f>) WHERE __shw<N>`. Spark's analyzer resolves a plan
      * node only after its child, so the columns over a filter wait for the predicate to resolve; in one projection
      * they resolve together. The optimizer pushes the filter back below the columns, so they are still computed for
      * the kept rows only. Columns that can raise an error are left above the filter, which guards them. */
    private def folded(r: SqlRel): SqlRel = r match {
      case SqlRel.Select(projs, SqlRel.AliasRel(SqlRel.Select(wp, f, Some(p), Nil, None, false, Nil, None), a),
          None, Nil, None, false, Nil, None)
          if (wp.isEmpty || wp == Seq(SqlRel.Proj.star)) && projs.headOption.contains(SqlRel.Proj.star) && projs.tail.nonEmpty &&
            projs.tail.forall(x => x.alias.isDefined && x.expr != Col("*") && (flag(intern(x.expr)) & 3) == 0) =>
        val n = s"__shw$counter"; counter += 1
        SqlRel.Select(Seq(SqlRel.Proj.star), from = SqlRel.AliasRel(
          SqlRel.Select(projs :+ SqlRel.Proj(p, n), from = f), a), where = Some(Col(n)))
      case other => other
    }

    private def select1(s0: SqlRel.Select): SqlRel = {
      val s = s0.copy(from = rel(s0.from))
      val exprs = s.projections.map(_.expr) ++ s.where.toSeq ++ s.orderBy.map(_.expr) ++ s.having.toSeq
      if (minSaving.isEmpty || s.groupBy.nonEmpty || s.having.isDefined || exprs.exists(e => hasAggregate(intern(e)))) s
      else s.copy(projections = s.projections.map(p => p.copy(expr = bound(p.expr))), where = s.where.map(bound),
        orderBy = s.orderBy.map(k => k.copy(expr = bound(k.expr))))
    }

    /** `e0` with the repeated values of the row, and of every lambda in it, bound. */
    private def bound(e0: SqlExpr): SqlExpr = {
      collectBound(e0, new IdentityHashMap[SqlExpr, java.lang.Boolean]())
      val e = intern(canon(e0))
      val out = lambdas(scoped(e, Set.empty, Set.empty))
      if (out eq e) e0 else out
    }

    private val doneLambdas = new IdentityHashMap[SqlExpr, SqlExpr]()

    /** `e` with the body of every lambda in it bound in that lambda's scope. A carrier's own lambda binds nothing. */
    private def lambdas(e: SqlExpr): SqlExpr = {
      val memo = new IdentityHashMap[SqlExpr, SqlExpr]()
      def go(x: SqlExpr): SqlExpr = {
        val hit = memo.get(x)
        if (hit != null) return hit
        val out = x match {
          case l @ Lambda(ps, b) =>
            val done = doneLambdas.get(l)
            if (done != null) done
            else {
              val nb = if (ps.exists(_.startsWith("__shv"))) go(b)
                else go(scoped(intern(b), ps.toSet, free(intern(l)).filter(lambdaVars)))
              val r = if (nb eq b) l else Lambda(ps, nb)
              doneLambdas.put(l, r); r
            }
          case _ =>
            val ks = kids(x); val nk = ks.map(go)
            if (nk.corresponds(ks)(_ eq _)) x else withKids(x, nk)
        }
        memo.put(x, out); out
      }
      go(e)
    }

    /** `e` with its repeated values of the scope of `params` (none: the row) bound in a carrier around it, `outer`
      * being the lambda variables bound around that scope. A lambda inside `e` that binds one of `params` again is a
      * scope of its own, opaque here. */
    private def scoped(e: SqlExpr, params: Set[String], outer: Set[String]): SqlExpr = {
      val opaque: SqlExpr => Boolean = {
        case Lambda(ps, _) => params.nonEmpty && ps.exists(params)
        case _             => false
      }
      val binds = new IdentityHashMap[SqlExpr, String]()
      val chosen = choose(e, params, outer, opaque, binds)
      if (chosen.isEmpty) return e
      val v = s"__shv$counter"; counter += 1
      val reads = new IdentityHashMap[SqlExpr, SqlExpr]()
      binds.forEach((k, n) => reads.put(k, Field(Col(v), n)))
      val memo = new IdentityHashMap[SqlExpr, SqlExpr]()
      def body(x: SqlExpr): SqlExpr = withKids(x, kids(x).map(replaced(_, reads, memo, opaque)))
      val layerOf = new IdentityHashMap[SqlExpr, java.lang.Integer]()
      def layer(x: SqlExpr): Int = {
        val hit = layerOf.get(x)
        if (hit != null) return hit
        var deps = -1
        val seen = new IdentityHashMap[SqlExpr, java.lang.Boolean]()
        def scan(y: SqlExpr): Unit = if (!seen.containsKey(y) && !opaque(y)) {
          seen.put(y, true)
          if (binds.containsKey(y)) deps = math.max(deps, layer(y)) else kids(y).foreach(scan)
        }
        kids(x).foreach(scan)
        layerOf.put(x, deps + 1); deps + 1
      }
      val layers = chosen.groupBy(layer).toSeq.sortBy(_._1).map(_._2)
      val first = Call("array", Seq(Struct(layers.head.map(x => binds.get(x) -> body(x)))))
      val carrier = layers.tail.foldLeft((first: SqlExpr, layers.head.map(binds.get))) { case ((arr, fields), xs) =>
        val prior = fields.map(n => n -> (Field(Col(v), n): SqlExpr))
        (Call("transform", Seq(arr, Lambda(Seq(v), Struct(prior ++ xs.map(x => binds.get(x) -> body(x)))))),
          fields ++ xs.map(binds.get))
      }._1
      Call("element_at", Seq(Call("transform", Seq(carrier, Lambda(Seq(v), replaced(e, reads, memo, opaque)))), int(1)))
    }

    private def hasAggregate(e: SqlExpr): Boolean = e match {
      case _: Over                                     => false
      case Call(f, _) if Aggregates(f.toLowerCase)     => true
      case _                                           => (flag(e) & 1) != 0 && kids(e).exists(hasAggregate)
    }
  }
}
