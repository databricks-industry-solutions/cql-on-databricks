package com.databricks.cql.transpiler.lower

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.sema.FhirModel
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlNames, SqlRel}

/** The call sites a lowering reads data through (BIND-CALL-SITE, BIND-RETRIEVE-REQUEST): a retrieve's request and
  * mount, a value set's mount, the context's per-subject relation, and the names they resolve. Every lowering uses
  * them. */
object SqlSites {

  /** EMIT-SQL-OBJECT-PREFIX: the base view is a SESSION object like any define view, so it must be
    * namespaced too. It is the one object EVERY library emits under the SAME name, which makes it the
    * FIRST thing two libraries in one session collide on — a bare `__frame_base` from the second compile
    * silently rebinds the subject universe the first one's lazy DataFrames still read through. */
  private[cql] def baseView(prefix: String): String = SqlNames.qualify("__frame_base", prefix)

  /** The relation of the subjects a library is evaluated for (ARCH-SET-EVAL): the context's per-subject resource
    * ([[contextRel]]), or for an ungrouped context one synthetic subject, read from no data. */
  private[cql] def baseRel(env: SqlEvalEnv, lib: Library): SqlRel =
    contextRel(env, lib).getOrElse(
      SqlRel.Select(Seq(SqlRel.Proj(str(SystemColumns.UnfilteredSubject), SystemColumns.SubjectId)),
        from = SqlRel.AliasRel(SqlRel.OneRow, "__one")))

  /** The per-subject context resource as a relation exposing `__subject_id` + a struct column named for
    * the context (`Patient`) — the SQL twin of `FrameLowering.contextFrame`, over the context retrieve
    * mount. `None` for an ungrouped context.
    *
    * The context base has NO retrieve predicates, but it is still passed the compilation-global
    * arguments (`library`, `parameters`) — those do not depend on a retrieve, and a binding for the
    * context type deserves the same evaluation metadata as any other, so a `Patient`
    * binding sees the library and parameters. */
  private[cql] def contextRel(env: SqlEvalEnv, lib: Library): Option[SqlRel] =
    if (env.context.hasSubjectGrouping)
      Some(SqlRel.Select(
        projections = Seq(SqlRel.Proj(Col(SystemColumns.SubjectId)), SqlRel.Proj(Col(SystemColumns.Resource), env.context.name)),
        from = retrieveMount(None, env.context.name, lib, env)))
    else None

  /** Resolve a `ValueSetRef` name to the value set's canonical id declared in the library (mirrors
    * `QueryLowering.valueSetId`). */
  private[cql] def valueSetId(lib: Library, name: String): String =
    lib.valueSets.find(_.name == name).map(_.id).getOrElse(
      throw UnsupportedNode("ValueSetRef", s"unresolved value set '$name'"))

  private[cql] def codePair(lib: Library, name: String): (String, String) = {
    val cd = lib.codes.find(_.name == name).getOrElse(throw UnsupportedNode("CodeRef", s"unresolved code '$name'"))
    (cd.codeSystem.flatMap(cs => lib.codeSystems.find(_.name == cs).map(_.id)).getOrElse(""), cd.id)
  }

  /** BIND-CALL-SITE: the mount for one retrieve call site. The context's own retrieve (`r` is `None`) belongs to
    * no define, so its site names no library; every other site names the define being lowered and its library
    * ([[SqlEvalEnv.siteOwner]]). */
  private[cql] def retrieveMount(r: Option[Retrieve], rt: String, lib: Library, env: SqlEvalEnv): SqlRel = {
    val call = retrieveCall(r, rt, lib, env)
    env.retrieveMount(call, CallSite.retrieve(call, if (r.isEmpty) None else env.siteOwner(lib)))
  }

  /** BIND-CALL-SITE: the value-set site for a membership test on `vsId` in the define being lowered, carrying the
    * version the library's declaration pins (LANG-VALUESET-VERSION). Declarations of one value set that pin
    * different versions, or one pinned and one not, fail: one membership reads one expansion, and picking a
    * declaration would silently read the wrong one (CORE-NO-SILENT-MISLOWER). */
  private[cql] def valueSetMount(vsId: String, lib: Library, env: SqlEvalEnv): SqlRel =
    env.valueSetMount(vsId, valueSetSite(vsId, lib, env))

  /** LANG-VALUESET-VERSION: the codes of value set `vsId` as one row, `__codes` ([[SqlEvalEnv.valueSetCodes]]), for the
    * same site [[valueSetMount]] reads. */
  private[cql] def valueSetCodes(vsId: String, lib: Library, env: SqlEvalEnv): SqlRel =
    env.valueSetCodes(vsId, valueSetSite(vsId, lib, env))

  private def valueSetSite(vsId: String, lib: Library, env: SqlEvalEnv): CallSite = {
    val versions = lib.valueSets.filter(_.id == vsId).map(_.version).distinct
    if (versions.size > 1)
      throw UnsupportedNode("InValueSet", s"value set '$vsId' is declared with different versions " +
        s"(${versions.map(_.getOrElse("none")).mkString(", ")}) in library ${lib.id}: " +
        "declare it once (LANG-VALUESET-VERSION)")
    CallSite.valueSet(vsId, versions.headOption.flatten, env.siteOwner(lib))
  }

  /** BIND-RETRIEVE-REQUEST: what one retrieve call site asks its data binding for, as [[RetrieveCall]] holds it.
    * A relation takes no arguments. The compiled plan re-applies every filter above it (BIND-CAPABILITY), so a
    * binding that ignores the request still returns a correct superset. An absent value is NULL or an empty array
    * or map, never a guessed literal (CORE-NO-SILENT-MISLOWER).
    *
    * EMIT-ROOT-INDEPENDENT: no request field names a library. The retrieve's rows may depend only on its request
    * and its data source, so a define's SQL, and its stored result, is the same whichever library is being
    * compiled (`DEC-RESULT-IDENTITY`).
    *
    * `r` is `None` for the CONTEXT BASE read (the per-subject `Patient` scan, [[contextRel]]): it has no
    * predicates and belongs to no define, so its `parameters` map is empty. */
  private[lower] def retrieveCall(r: Option[Retrieve], rt: String, lib: Library, env: SqlEvalEnv): RetrieveCall = {
    val valueSet = r.flatMap(_.codes).collect {
      case ValueSetRef(name, _)         => valueSetId(lib, name)
      case ToList(ValueSetRef(name, _)) => valueSetId(lib, name)
    }
    val codes = r.flatMap(_.codes).toSeq.collect {
      case CodeRef(name, _)         => codePair(lib, name)
      case ToList(CodeRef(name, _)) => codePair(lib, name)
    }
    val (dateLow, dateHigh) = r.flatMap(_.dateRange) match {
      case Some(IntervalExpr(Some(lo), Some(hi), true, true)) => (literalString(lo), literalString(hi))
      case _                                                  => (None, None)
    }
    RetrieveCall(
      fhirType = rt,
      valueSet = valueSet,
      codes = codes,
      dateProperty = r.flatMap(_.dateProperty),
      dateLow = dateLow,
      dateHigh = dateHigh,
      parameters = parameterValues(env.currentDefine.flatMap(env.defineParameters.get).getOrElse(Seq.empty)))
  }

  /** The request's `parameters` (BIND-RETRIEVE-REQUEST): every parameter whose resolved default is a
    * compile-time literal, a literal INTERVAL with its closure flags, a scalar as its string. A parameter with
    * no literal default is OMITTED (the relation reads NULL for its key) rather than guessed at
    * (CORE-NO-SILENT-MISLOWER).
    *
    * The CLOSURE flags are carried, not assumed: the standard Measurement Period is
    * `Interval[@2026-01-01T00:00:00.0, @2027-01-01T00:00:00.0)` — HALF-OPEN — so a relation that read a bare
    * `high` as inclusive would over-select a whole instant at the boundary. */
  private def parameterValues(scope: Seq[(String, ParameterDef)]): Seq[(String, RetrieveCall.Value)] =
    scope.flatMap { case (key, p) =>
      p.default.flatMap {
        case IntervalExpr(Some(lo), Some(hi), lowClosed, highClosed) =>
          (literalString(lo), literalString(hi)) match {
            case (Some(l), Some(h)) => Some(key -> RetrieveCall.Interval(l, lowClosed, h, highClosed))
            case _                  => None
          }
        case other => literalString(other).map(v => key -> RetrieveCall.Scalar(v))
      }
    }

  /** The ISO/scalar string value of a compile-time-literal expression (a resolved parameter default, a
    * folded date-range bound), unwrapping the `As` cast and `To*` conversion the front end leaves around
    * a literal; `None` for any non-literal (so the argument is left ABSENT rather than guessed at,
    * CORE-NO-SILENT-MISLOWER).
    *
    * A `Date`/`DateTime` BOUND is an ELM CONSTRUCTOR node, not a string literal — authored
    * `@2023-06-01` reaches the IR as `DateTimeExpr(Literal(2023), Literal(6), Literal(1))` — so it is
    * rendered from its components ([[isoTemporal]]). Missing that case is why the retired
    * `context.measurementPeriod` / `parameters` envelope fields were always absent in the real corpus
    * even though every eCQM declares a Measurement Period. */
  private[lower] def literalString(e: Expr): Option[String] = e match {
    case Literal(_, v)                                  => v
    case As(inner, _, _, _)                             => literalString(inner)
    case FunctionRef(fn, _, Seq(inner), _) if fn.startsWith("To") => literalString(inner)
    case DateExpr(parts)                                => isoTemporal(parts, time = false)
    // LANG-DATETIME-OFFSET: a literal with an offset is given in UTC at hour precision or finer, the request having
    // no offset of its own, and as its own date when coarser. A zero offset reads as none (`offsetAtUtc`).
    case d @ DateTimeExpr(parts, _)                     =>
      isoTemporal(parts, time = true).map(iso => d.offsetAtUtc.fold(iso)(utc(iso, _)))
    case _                                              => None
  }

  /** `iso`, a date-time at its own precision in offset `hours`, as the same instant in UTC at the same precision. A
    * date or a coarser value is kept. */
  private def utc(iso: String, hours: BigDecimal): String =
    if (iso.length <= 10) iso
    else {
      val full = iso + "0000-01-01T00:00:00.000".substring(iso.length)
      val t = java.time.LocalDateTime.parse(full).minusMinutes((hours * 60).toLongExact)
      t.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS")).take(iso.length)
    }

  /** An ELM `Date`/`DateTime` constructor's literal components as an ISO-8601 string, at exactly the
    * PRECISION the components carry (`[2023]` → `"2023"`, `[2023, 6, 1]` → `"2023-06-01"`,
    * `[2023, 6, 1, 12, 30]` → `"2023-06-01T12:30"`). A PARTIAL value stays partial — padding it to a
    * full timestamp would widen the window the binding prunes on (CORE-NO-SILENT-MISLOWER). `None`
    * unless every present component is an integer literal. */
  private def isoTemporal(parts: Seq[Expr], time: Boolean): Option[String] = {
    val nums = parts.map(literalString).takeWhile(_.isDefined).flatten
    if (nums.isEmpty || nums.size != parts.size) None
    else {
      val date = nums.take(3).zipWithIndex.map { case (v, i) =>
        if (i == 0) f"${v.toInt}%04d" else f"${v.toInt}%02d"
      }.mkString("-")
      if (!time || nums.size <= 3) Some(date)
      else {
        val hms = nums.slice(3, 6).map(v => f"${v.toInt}%02d").mkString(":")
        val ms  = nums.drop(6).headOption.map(v => f".${v.toInt}%03d").getOrElse("")
        Some(s"${date}T$hms$ms")
      }
    }
  }

  /** A value[x]-CHOICE code property (`MedicationRequest.medication`) dispatches to the code-bearing
    * CodeableConcept slot for membership; a monomorphic property is returned unchanged (mirrors
    * `QueryLowering.resolveCodeSlot`). */
  private[cql] def resolveCodeSlot(rt: String, cp: String): String =
    if (FhirModel.isChoiceElement(cp)) FhirModel.choiceSlotForSubfield(rt, cp, "coding").getOrElse(cp) else cp

  /** A FHIR resource's identity, as a string. */
  private[cql] def resourceIdOf(resource: SqlExpr): SqlExpr = Cast(Field(resource, "id"), "STRING")

  /** `base` navigated by the dotted `path`. */
  private[cql] def navPath(base: SqlExpr, path: String): SqlExpr =
    path.split("\\.").filter(_.nonEmpty).foldLeft(base)((b, seg) => Field(b, seg))

  /** LANG-TERMINOLOGY: the codings of a resource's code property, as one array. */
  private[cql] def codingsOf(resourceExpr: SqlExpr, rt: Option[String], codeProperty: String, codeIsList: Boolean): SqlExpr =
    if (rt.exists(t => FhirModel.elementType(t, codeProperty).contains("Coding"))) {
      val c = navPath(resourceExpr, codeProperty)
      if (codeIsList) c else Call("array", Seq(c))
    } else {
      val c = navPath(resourceExpr, s"$codeProperty.coding")
      if (codeIsList) Call("flatten", Seq(c)) else c
    }

  /** LANG-TERMINOLOGY: the rows of `mount` with a coding in value set `vsId`, with no lambda. Each resource's codings
    * are exploded to `(id, system, code)` rows and equi-semi-joined to the expansion `USING (system, code)`. The
    * matching ids, made distinct, are equi-semi-joined back to the mount: two hash joins. */
  private[cql] def valueSetSemiJoin(mount: SqlRel, resourceExpr: SqlExpr, codings: SqlExpr, vsId: String,
                                    lib: Library, env: SqlEvalEnv): SqlRel = {
    val idExpr = resourceIdOf(resourceExpr) // stable resource identity
    val exploded = SqlRel.Select(
      projections = Seq(
        SqlRel.Proj(idExpr, "__mid"),
        SqlRel.Proj(Field(Col("__coding"), "system"), "system"),
        SqlRel.Proj(Field(Col("__coding"), "code"), "code")),
      from = SqlRel.LateralView(mount, Call("explode", Seq(codings)), "__cx", Seq("__coding")))
    val matched = SqlRel.Select(
      projections = Seq(SqlRel.Proj(Col("__mid"))), distinct = true,
      from = SqlRel.Join(SqlRel.AliasRel(exploded, "__ex"), SqlRel.AliasRel(valueSetMount(vsId, lib, env), "__vs"),
        SqlRel.JoinKind.LeftSemi, using = Seq("system", "code")))
    SqlRel.Join(mount, SqlRel.AliasRel(matched, "__mids"), SqlRel.JoinKind.LeftSemi,
      on = Some(Infix("=", idExpr, Col("__mid"))))
  }

  /** LANG-RETRIEVE-PROFILE: keep rows conforming to the retrieve's SPECIALISED profile
    * (`Retrieve.profileConstraint`), tested against `meta.profile`.
    *
    * Why a retrieve needs this at all: a PROFILE-ONLY retrieve — `[USCoreObservationOccupationProfile]`,
    * no code filter — is otherwise indistinguishable from `[Observation]`, so it returns every Observation
    * for the subject. A measure that does exactly that sends the over-matched rows into
    * `O.value in "<VS>"` where another profile's observation `value[x]` is a `Quantity`.
    *
    * A resource that claims NO profile is KEPT: `meta.profile` is a claim, not a guarantee, and real
    * (especially customer) FHIR data is frequently untagged — excluding untagged rows would silently
    * empty every QI-Core retrieve against such data. So the predicate is "if you declare profiles, you
    * must declare THIS one". Identical to the reference's rule
    * (`InMemoryFhirRetrieveProvider.profileMatches`) so the differential compares like with like.
    *
    * `size(...) < 1` covers the empty array in either mode (a NULL array is caught by the `IS NULL` arm
    * first, so `size(NULL)`'s mode-dependent −1-vs-NULL result is never reached). */
  private[cql] def profileScanFilter(r: Retrieve): Option[SqlExpr] =
    r.profileConstraint.map { profile =>
      val profiles = navPath(Col(SystemColumns.Resource), "meta.profile")
      Infix("OR",
        Infix("OR", Postfix(profiles, "IS NULL"), Infix("<", Call("size", Seq(profiles)), Lit("1"))),
        Call("array_contains", Seq(profiles, str(profile))))
    }
}
