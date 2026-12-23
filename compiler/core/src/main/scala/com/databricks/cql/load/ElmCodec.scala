package com.databricks.cql.load

import com.databricks.cql.error.ElmLoadError
import com.databricks.cql.ir._

/** Load (ELM JSON -> sealed-ADT IR) and its inverse Emit (IR -> ELM JSON).
  *
  * Load is the engine's first pass (ARCH-PIPELINE): lift ELM JSON straight into the IR
  * so every later pass enjoys pattern matching and exhaustiveness (ARCH-IR). Load is
  * TOTAL — any expression `type` we do not model is lifted into an explicit `UnknownExpr`
  * carrying the verbatim ELM JSON, never silently dropped (CORE-NO-SILENT-MISLOWER).
  *
  * Emit is the inverse used only for the ELM->IR->ELM round-trip:
  * its only consumer is our own Load, so it need not satisfy the JS reference. Together,
  * `Load(Emit(Load(elm))) == Load(elm)` is a fixed point — the round-trip invariant.
  *
  * NOTE on fidelity: Load deliberately drops non-semantic ELM annotations (`localId`,
  * `locator`, `annotation`, `resultType*`). Those are re-derivable (types are recomputed
  * in the Type/Encoding pass) and carry no kernel meaning, so dropping them keeps the IR
  * clean while preserving every semantic field.
  */
object ElmCodec {

  // ---- small ujson accessors -------------------------------------------------

  private def field(o: ujson.Value, k: String): Option[ujson.Value] =
    o.objOpt.flatMap(_.get(k))
  private def str(o: ujson.Value, k: String): Option[String] =
    field(o, k).flatMap(_.strOpt)
  /** LANG-QUERY-SORT: an ELM SortDirection (`asc`, `ascending`, `desc` or `descending`) as the IR's `asc` or `desc`. No
    * direction is ascending (HL7 CQL 1.5.3 Author's Guide, Queries, Sorting). Any other value fails the load. */
  private def sortDirection(d: Option[String]): String = d match {
    case None | Some("asc") | Some("ascending")   => "asc"
    case Some("desc") | Some("descending")        => "desc"
    case Some(other)                              => throw ElmLoadError(s"sort direction '$other' is not an ELM SortDirection")
  }

  private def boolField(o: ujson.Value, k: String, default: Boolean): Boolean =
    field(o, k).flatMap(_.boolOpt).getOrElse(default)
  private def arrField(o: ujson.Value, k: String): Seq[ujson.Value] =
    field(o, k).flatMap(_.arrOpt).map(_.toSeq).getOrElse(Nil)
  private def defs(o: ujson.Value, k: String): Seq[ujson.Value] =
    field(o, k).flatMap(ds => field(ds, "def")).flatMap(_.arrOpt).map(_.toSeq).getOrElse(Nil)

  /** Render a type specifier object to the IR's type-name string. A `NamedTypeSpecifier` is its
    * `name`; a composite `Interval`/`List` specifier renders to `Interval<…>`/`List<…>` (the form
    * `CqlType.parse` reads back) — the translator carries the point/element type ONLY in the nested
    * specifier (no `name`), so without this an `as/is Interval<DateTime>` would load untyped. A
    * `ChoiceTypeSpecifier` renders to "" (its members are carried separately, in `As.choiceTypes`). */
  private def typeSpecName(sp: ujson.Value): String = str(sp, "type") match {
    case Some("IntervalTypeSpecifier") =>
      "Interval<" + field(sp, "pointType").map(typeSpecName).getOrElse("") + ">"
    case Some("ListTypeSpecifier") =>
      "List<" + field(sp, "elementType").map(typeSpecName).getOrElse("") + ">"
    // LANG-LIST: a tuple type, as `CqlType.parse` reads it back (a union of tuple lists of different shapes casts each
    // arm to a choice of the tuple types).
    case Some("TupleTypeSpecifier") =>
      "Tuple{" + arrField(sp, "element").map(e =>
        str(e, "name").getOrElse("") + ":" + field(e, "elementType").map(typeSpecName).getOrElse("")).mkString(",") + "}"
    case _ => str(sp, "name").getOrElse("") // NamedTypeSpecifier (or a ChoiceTypeSpecifier → "")
  }

  /** An ELM type specifier as the IR's [[TypeSpecifier]] (LANG-FUNCTION). Fails loudly on a kind it does not
    * know, so an overload is never chosen on a type it cannot read. */
  private def loadTypeSpecifier(sp: ujson.Value): TypeSpecifier = {
    def sub(k: String): TypeSpecifier =
      field(sp, k).map(loadTypeSpecifier).getOrElse(throw ElmLoadError(s"type specifier missing '$k': ${ujson.write(sp)}"))
    str(sp, "type") match {
      case Some("NamedTypeSpecifier") =>
        TypeSpecifier.Named(str(sp, "name").getOrElse(throw ElmLoadError(s"NamedTypeSpecifier missing 'name'")))
      case Some("ListTypeSpecifier")     => TypeSpecifier.ListOf(sub("elementType"))
      case Some("IntervalTypeSpecifier") => TypeSpecifier.IntervalOf(sub("pointType"))
      case Some("ChoiceTypeSpecifier")   => TypeSpecifier.ChoiceOf(arrField(sp, "choice").map(loadTypeSpecifier))
      case Some("TupleTypeSpecifier") =>
        TypeSpecifier.TupleOf(arrField(sp, "element").map(e =>
          str(e, "name").getOrElse("") -> field(e, "elementType").map(loadTypeSpecifier).getOrElse(
            throw ElmLoadError(s"tuple element missing 'elementType': ${ujson.write(e)}"))))
      case other => throw ElmLoadError(s"type specifier '${other.getOrElse("?")}' is not modeled")
    }
  }

  private def emitTypeSpecifier(t: TypeSpecifier): ujson.Value = t match {
    case TypeSpecifier.Named(n)      => ujson.Obj("type" -> ujson.Str("NamedTypeSpecifier"), "name" -> ujson.Str(n))
    case TypeSpecifier.ListOf(e)     => ujson.Obj("type" -> ujson.Str("ListTypeSpecifier"), "elementType" -> emitTypeSpecifier(e))
    case TypeSpecifier.IntervalOf(p) => ujson.Obj("type" -> ujson.Str("IntervalTypeSpecifier"), "pointType" -> emitTypeSpecifier(p))
    case TypeSpecifier.ChoiceOf(ms)  =>
      ujson.Obj("type" -> ujson.Str("ChoiceTypeSpecifier"), "choice" -> ujson.Arr(ms.map(emitTypeSpecifier): _*))
    case TypeSpecifier.TupleOf(es)   =>
      ujson.Obj("type" -> ujson.Str("TupleTypeSpecifier"), "element" -> ujson.Arr(es.map { case (n, et) =>
        ujson.Obj("name" -> ujson.Str(n), "elementType" -> emitTypeSpecifier(et)) }: _*))
  }

  // ============================ LOAD =========================================

  /** Lift a full ELM JSON document (`{ "library": { ... } }`) into a `Library` IR. */
  def load(elm: ujson.Value): Library = {
    val lib = field(elm, "library").getOrElse(
      throw ElmLoadError("ELM JSON has no top-level 'library' object"))
    loadLibrary(lib)
  }

  def loadString(json: String): Library =
    try load(ujson.read(json))
    catch { case e: ElmLoadError => throw e; case e: Throwable => throw ElmLoadError("malformed ELM JSON", e) }

  private def loadLibrary(lib: ujson.Value): Library = {
    val identifier = field(lib, "identifier")
    val id = identifier.flatMap(i => str(i, "id")).getOrElse("")
    val version = identifier.flatMap(i => str(i, "version"))

    Library(
      id = id,
      version = version,
      usings = defs(lib, "usings").map(loadUsing),
      includes = defs(lib, "includes").map(loadInclude),
      parameters = defs(lib, "parameters").map(loadParameter),
      codeSystems = defs(lib, "codeSystems").map(loadCodeSystem),
      valueSets = defs(lib, "valueSets").map(loadValueSet),
      codes = defs(lib, "codes").map(loadCode),
      concepts = defs(lib, "concepts").map(loadConcept),
      contexts = defs(lib, "contexts").map(d => ContextDef(str(d, "name").getOrElse(""))),
      statements = defs(lib, "statements").map(loadStatement)
    )
  }

  private def loadUsing(d: ujson.Value): UsingDef =
    UsingDef(str(d, "localIdentifier"), str(d, "uri").getOrElse(""), str(d, "version"))
  private def loadInclude(d: ujson.Value): IncludeDef =
    IncludeDef(str(d, "localIdentifier").getOrElse(""), str(d, "path").getOrElse(""), str(d, "version"))
  private def loadParameter(d: ujson.Value): ParameterDef = {
    // LANG-PARAMETER: an interval or list parameter's type is a composite specifier with no name of its own.
    val typeName = field(d, "parameterTypeSpecifier").map(typeSpecName).filter(_.nonEmpty)
      .orElse(str(d, "parameterType"))
    ParameterDef(str(d, "name").getOrElse(""), typeName, field(d, "default").map(loadExpr))
  }
  private def loadCodeSystem(d: ujson.Value): CodeSystemDef =
    CodeSystemDef(str(d, "name").getOrElse(""), str(d, "id").getOrElse(""), str(d, "version"))
  private def loadValueSet(d: ujson.Value): ValueSetDef =
    ValueSetDef(str(d, "name").getOrElse(""), str(d, "id").getOrElse(""), str(d, "version"))
  private def loadCode(d: ujson.Value): CodeDef =
    CodeDef(str(d, "name").getOrElse(""), str(d, "id").getOrElse(""),
      field(d, "codeSystem").flatMap(cs => str(cs, "name")), str(d, "display"))
  private def loadConcept(d: ujson.Value): ConceptDef =
    ConceptDef(str(d, "name").getOrElse(""),
      arrField(d, "code").flatMap(c => str(c, "name")), str(d, "display"))

  private def loadStatement(d: ujson.Value): Statement = {
    val t = str(d, "type")
    t match {
      case Some("FunctionDef") =>
        FunctionDef(
          name = str(d, "name").getOrElse(""),
          context = str(d, "context"),
          operands = arrField(d, "operand").map(o =>
            OperandDef(str(o, "name").getOrElse(""),
              field(o, "operandTypeSpecifier").map(loadTypeSpecifier))),
          body = field(d, "expression").map(loadExpr).getOrElse(NullExpr()),
          fluent = boolField(d, "fluent", default = false),
          external = boolField(d, "external", default = false))
      case Some("ExpressionDef") | None if field(d, "expression").isDefined =>
        ExpressionDef(str(d, "name").getOrElse(""), str(d, "context"),
          field(d, "expression").map(loadExpr).getOrElse(NullExpr()))
      case other =>
        UnknownStatement(other.getOrElse("UnknownStatement"), str(d, "name"), ujson.write(d))
    }
  }

  // ---- expressions ----------------------------------------------------------

  private val binaryBuilders: Map[String, (Expr, Expr) => Expr] = Map(
    "And" -> (And(_, _)), "Or" -> (Or(_, _)), "Xor" -> (Xor(_, _)), "Implies" -> (Implies(_, _)),
    "Equal" -> (Equal(_, _)), "Equivalent" -> (Equivalent(_, _)), "NotEqual" -> (NotEqual(_, _)),
    "Less" -> (Less(_, _)), "Greater" -> (Greater(_, _)),
    "LessOrEqual" -> (LessOrEqual(_, _)), "GreaterOrEqual" -> (GreaterOrEqual(_, _)),
    "Add" -> (Add(_, _)), "Subtract" -> (Subtract(_, _)), "Multiply" -> (Multiply(_, _)),
    "Divide" -> (Divide(_, _)), "TruncatedDivide" -> (TruncatedDivide(_, _)),
    "Modulo" -> (Modulo(_, _)), "Power" -> (Power(_, _)), "Log" -> (Log(_, _)),
    "Indexer" -> (Indexer(_, _)),
    // String operators (LANG-STRING) — binary, `operand` array of [string, prefix or suffix].
    "StartsWith" -> (StartsWith(_, _)), "EndsWith" -> (EndsWith(_, _)),
    // List set operators (LANG-LIST) — binary, `operand` array of two lists.
    "Union" -> (Union(_, _)), "Intersect" -> (Intersect(_, _)), "Except" -> (Except(_, _)),
    // The Allen relations and the point comparisons that carry an optional `precision` NAME (`Overlaps`,
    // `IncludedIn`, `Before`, `After`, `SameOrBefore`, `SameOrAfter`, `Includes`, `Starts`, `Ends`) are decoded
    // explicitly below (LANG-INTERVAL-PRECISION), not through this arity-only table, which would drop the name.
    // Boundary operators (LANG-INTERVAL) — binary, `operand` array of [value, precision].
    "LowBoundary" -> (LowBoundary(_, _)), "HighBoundary" -> (HighBoundary(_, _))
  )

  // NB: ELM `First`/`Last` carry their list in a `source` field, not `operand`, so they
  // are handled explicitly below rather than via the generic unary `operand` path.
  private val unaryBuilders: Map[String, Expr => Expr] = Map(
    "Not" -> (Not(_)), "Exists" -> (Exists(_)), "IsNull" -> (IsNull(_)),
    "IsTrue" -> (IsTrue(_)), "IsFalse" -> (IsFalse(_)),
    "SingletonFrom" -> (SingletonFrom(_)), "ToList" -> (ToList(_)), "Negate" -> (Negate(_)),
    // `distinct X` — dedupe by EQUALITY (LANG-EQUIV); the query-clause `return distinct` is decoded
    // on `Query` instead.
    "Distinct" -> (Distinct(_)),
    // Unary numeric functions — single `operand`. Round is n-ary (optional
    // `precision`), so it is handled explicitly below, not here.
    "Abs" -> (Abs(_)), "Floor" -> (Floor(_)), "Ceiling" -> (Ceiling(_)), "Truncate" -> (Truncate(_)),
    "Predecessor" -> (Predecessor(_)), "Successor" -> (Successor(_)), "Ln" -> (Ln(_)), "Exp" -> (Exp(_)),
    "Precision" -> (Precision(_)),
    // String operators (LANG-STRING) — unary, single `operand`.
    "Upper" -> (Upper(_)), "Lower" -> (Lower(_)), "Length" -> (Length(_)),
    // Interval accessors (LANG-INTERVAL) — unary, `operand` carries the interval.
    "Start" -> (Start(_)), "End" -> (End(_)), "Width" -> (Width(_)),
    // Temporal conversions (LANG-INTERVAL) — unary, single `operand`.
    "DateFrom" -> (DateFrom(_)), "ToDateTime" -> (ToDateTimeExpr(_)),
    // Code -> Concept promotion; resolved to a literal ConceptValue at Normalize (LANG-TERMINOLOGY).
    "ToConcept" -> (ToConcept(_))
  )

  // Implicit conversion operators the translator inserts; all unary, all lower to a cast.
  // Mapped onto the single `Convert` IR node carrying the target CQL system type.
  private val conversionOps: Map[String, String] = Map(
    "ToBoolean" -> "Boolean", "ToInteger" -> "Integer", "ToLong" -> "Long",
    "ToDecimal" -> "Decimal", "ToString" -> "String", "ToQuantity" -> "Quantity"
  )

  /** ARCH-TYPE-DIRECTED-LOWER: an ELM expression and the result type the translator gave it. */
  def loadExpr(v: ujson.Value): Expr = {
    val e = loadExprNode(v)
    // An incomplete specifier is the marker this codec's own emit writes (an interval with no point type), not a
    // translator type, so it gives none.
    if (e.elmResultType.isEmpty) e.elmResultType = field(v, "resultTypeSpecifier")
      .flatMap(sp => scala.util.Try(loadTypeSpecifier(sp)).toOption)
      .orElse(str(v, "resultTypeName").map(TypeSpecifier.Named(_)))
    e
  }

  private def loadExprNode(v: ujson.Value): Expr = {
    val t = str(v, "type").getOrElse(
      throw ElmLoadError(s"expression node missing 'type': ${ujson.write(v)}"))

    def binary: Expr = {
      val ops = arrField(v, "operand")
      if (ops.size != 2) throw ElmLoadError(s"binary '$t' expects 2 operands, got ${ops.size}")
      binaryBuilders(t)(loadExpr(ops.head), loadExpr(ops(1)))
    }
    def unary: Expr =
      unaryBuilders(t)(field(v, "operand").map(loadExpr).getOrElse(
        throw ElmLoadError(s"unary '$t' missing 'operand'")))

    t match {
      case _ if binaryBuilders.contains(t) => binary
      case _ if unaryBuilders.contains(t)  => unary

      // minimum/maximum <T> carry the target type in `valueType`, no operand.
      case "MinValue" =>
        MinValue(str(v, "valueType").getOrElse(throw ElmLoadError("MinValue missing 'valueType'")))
      case "MaxValue" =>
        MaxValue(str(v, "valueType").getOrElse(throw ElmLoadError("MaxValue missing 'valueType'")))

      // Round: `operand` plus an optional `precision` (decimal places).
      case "Round" =>
        Round(
          field(v, "operand").map(loadExpr).getOrElse(throw ElmLoadError("Round missing 'operand'")),
          field(v, "precision").map(loadExpr))

      // SameAs: two `operand`s plus an optional `precision` NAME (Year…Millisecond), distinct from
      // Round's numeric precision. Precision-aware temporal equality (LANG-INTERVAL).
      case "SameAs" =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"binary 'SameAs' expects 2 operands, got ${ops.size}")
        SameAs(loadExpr(ops.head), loadExpr(ops(1)), str(v, "precision"))

      // Overlaps / IncludedIn: two `operand`s plus an optional `precision` NAME — `X during day of Y`
      // (LANG-INTERVAL-PRECISION). The name is a property of the COMPARISON: lowering truncates BOTH
      // operands to it, so operands at different precisions cannot tie into an UNCERTAIN null. Dropping
      // it here (as the arity-only table above would) silently reintroduces that defect.
      case t @ ("Overlaps" | "IncludedIn" | "Before" | "After" | "SameOrBefore" | "SameOrAfter" | "Includes" |
                "Starts" | "Ends") =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"binary '$t' expects 2 operands, got ${ops.size}")
        val (l, r, p) = (loadExpr(ops.head), loadExpr(ops(1)), str(v, "precision"))
        t match {
          case "Overlaps"     => Overlaps(l, r, p)
          case "IncludedIn"   => IncludedIn(l, r, p)
          case "Before"       => Before(l, r, p)
          case "After"        => After(l, r, p)
          case "SameOrBefore" => SameOrBefore(l, r, p)
          case "SameOrAfter"  => SameOrAfter(l, r, p)
          case "Includes"     => Includes(l, r, p)
          case "Starts"       => Starts(l, r, p)
          case _              => Ends(l, r, p)
        }
      // LANG-INTERVAL-PRECISION: HL7 CQL 1.5.3 Reference, Interval Operators, Overlaps Before: true if the first
      // interval starts before the second and overlaps it; Overlaps After: true if the first interval ends after the
      // second and overlaps it. Each is that conjunction, both halves at the named precision, so a null interval
      // gives null as each half does.
      case t @ ("OverlapsBefore" | "OverlapsAfter") =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"binary '$t' expects 2 operands, got ${ops.size}")
        val (l, r, p) = (loadExpr(ops.head), loadExpr(ops(1)), str(v, "precision"))
        val edge = if (t == "OverlapsBefore") Before(Start(l), Start(r), p) else After(End(l), End(r), p)
        And(edge, Overlaps(l, r, p))

      // In: two `operand`s plus an optional `precision` NAME. `point during day of X` translates to
      // `In(point, X, Day)` (LANG-INTERVAL-PRECISION), and dropping the name (as the arity-only table above
      // would) compares at full precision, so a day-precision point on the interval's first day reads as
      // uncertain. With a precision it loads as `InAtPrecision`, and Normalize, which types the container, makes it
      // the point's unit interval included in the interval at the precision (CQL spec, Interval Operators: In).
      case "In" =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"binary 'In' expects 2 operands, got ${ops.size}")
        loadIn(ops.head, ops(1), str(v, "precision"))
      // LANG-INTERVAL: `Contains` is `In` with its operands reversed. HL7 CQL 1.5.3 Reference, Interval Operators,
      // Contains: true if the point equals the interval's start or end, or lies between them, which is `In` for a
      // point and an interval; List Operators, Contains is likewise `In` for an element and a list. `includes` with
      // a point operand translates to `Contains`. An optional precision means what it means on `In`.
      case "Contains" =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"binary 'Contains' expects 2 operands, got ${ops.size}")
        loadIn(ops(1), ops.head, str(v, "precision"))

      // CalculateAgeAt: two `operand`s (birthDate, asOf) plus a calendar `precision` NAME. LANG-INTERVAL.
      case "CalculateAgeAt" =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"'CalculateAgeAt' expects 2 operands, got ${ops.size}")
        CalculateAgeAt(loadExpr(ops.head), loadExpr(ops(1)), str(v, "precision"))

      // DurationBetween: two `operand`s plus the unit's `precision` NAME, which CQL requires. LANG-INTERVAL.
      case "DurationBetween" =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"'DurationBetween' expects 2 operands, got ${ops.size}")
        DurationBetween(loadExpr(ops.head), loadExpr(ops(1)),
          str(v, "precision").getOrElse(throw ElmLoadError("'DurationBetween' missing 'precision'")))
      // DateTimeComponentFrom: one `operand` plus the component's `precision` NAME. LANG-DATETIME-COMPONENT.
      case "DateTimeComponentFrom" =>
        DateTimeComponentFrom(
          field(v, "operand").map(loadExpr).getOrElse(throw ElmLoadError("'DateTimeComponentFrom' missing 'operand'")),
          str(v, "precision").getOrElse(throw ElmLoadError("'DateTimeComponentFrom' missing 'precision'")))
      // DifferenceBetween: two `operand`s plus the unit's `precision` NAME, which CQL requires. LANG-INTERVAL.
      case "DifferenceBetween" =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"'DifferenceBetween' expects 2 operands, got ${ops.size}")
        DifferenceBetween(loadExpr(ops.head), loadExpr(ops(1)),
          str(v, "precision").getOrElse(throw ElmLoadError("'DifferenceBetween' missing 'precision'")))

      // Message: returns its `source`; condition/code/severity/message are logging-only (dropped).
      case "Message" =>
        Message(field(v, "source").map(loadExpr).getOrElse(throw ElmLoadError("Message missing 'source'")))

      case "First" =>
        First(field(v, "source").map(loadExpr).getOrElse(throw ElmLoadError("First missing 'source'")))
      case "Last" =>
        Last(field(v, "source").map(loadExpr).getOrElse(throw ElmLoadError("Last missing 'source'")))
      case "Count" =>
        Count(field(v, "source").map(loadExpr).getOrElse(throw ElmLoadError("Count missing 'source'")))
      // LANG-AGGREGATE-FUNCTIONS: the list is in `source`. An ELM `path` (aggregate a property of each element)
      // is never emitted for CQL source, so it is refused rather than dropped.
      case _ if AggregateOp.byElmType.contains(t) =>
        if (field(v, "path").isDefined) throw ElmLoadError(s"'$t' with a 'path' is not modeled")
        AggregateFunction(AggregateOp.byElmType(t),
          field(v, "source").map(loadExpr).getOrElse(throw ElmLoadError(s"$t missing 'source'")))
      case "Split" =>
        Split(field(v, "stringToSplit").map(loadExpr).getOrElse(throw ElmLoadError("Split missing 'stringToSplit'")),
              field(v, "separator").map(loadExpr).getOrElse(throw ElmLoadError("Split missing 'separator'")))
      // Substring and PositionOf carry named operands, and Substring's `length` is optional (LANG-STRING).
      case "Substring" =>
        Substring(
          field(v, "stringToSub").map(loadExpr).getOrElse(throw ElmLoadError("Substring missing 'stringToSub'")),
          field(v, "startIndex").map(loadExpr).getOrElse(throw ElmLoadError("Substring missing 'startIndex'")),
          field(v, "length").map(loadExpr))
      case "PositionOf" =>
        PositionOf(field(v, "pattern").map(loadExpr).getOrElse(throw ElmLoadError("PositionOf missing 'pattern'")),
                   field(v, "string").map(loadExpr).getOrElse(throw ElmLoadError("PositionOf missing 'string'")))

      case "Null"      => NullExpr()
      case "Literal"   => Literal(str(v, "valueType").getOrElse(""), str(v, "value"))
      case "Quantity"  =>
        val value = field(v, "value").flatMap(_.numOpt).map(BigDecimal(_)).getOrElse(BigDecimal(0))
        QuantityExpr(value, str(v, "unit"))
      // Date/DateTime components are named fields in significance order; precision is their count.
      case "Date" =>
        DateExpr(Seq("year", "month", "day").flatMap(k => field(v, k).map(loadExpr)))
      // LANG-DATETIME-OFFSET, LANG-EVALUATION-OFFSET: a literal offset (`-05:00` is the decimal literal -5.0, or its
      // negation) is kept, a zero one (`Z`) too: it differs from no offset when the run's evaluation offset is not
      // `+00:00`. A computed offset is not modeled: the node loads as unknown, so it fails the compile instead of
      // losing it.
      case "DateTime" =>
        val parts = Seq("year", "month", "day", "hour", "minute", "second", "millisecond")
          .flatMap(k => field(v, k).map(loadExpr))
        def hoursOf(e: Expr): Option[BigDecimal] = e match {
          case Literal(_, Some(raw)) => scala.util.Try(BigDecimal(raw)).toOption
          case Negate(o)             => hoursOf(o).map(-_)
          case Convert(o, _)         => hoursOf(o) // `DateTime(2014, 1, 5, 5, 0, 0, 0, 0)`: ToDecimal of an Integer
          case _                     => None
        }
        field(v, "timezoneOffset").map(loadExpr) match {
          case None    => DateTimeExpr(parts)
          case Some(o) => hoursOf(o).map(h => DateTimeExpr(parts, Some(h)))
            .getOrElse(UnknownExpr("DateTime", ujson.write(v)))
        }
      case "Time" =>
        TimeExpr(Seq("hour", "minute", "second", "millisecond").flatMap(k => field(v, k).map(loadExpr)))
      // ELM `Ratio` carries `numerator`/`denominator` as bare quantity objects ({value, unit}) with
      // NO `type` discriminator, so they are read directly as quantities (not via loadExpr).
      case "Ratio" =>
        def quantityOf(k: String): Expr = {
          val q = field(v, k).getOrElse(throw ElmLoadError(s"Ratio missing '$k'"))
          val value = q.objOpt.flatMap(_.get("value")).flatMap(_.numOpt).map(BigDecimal(_)).getOrElse(BigDecimal(0))
          QuantityExpr(value, q.objOpt.flatMap(_.get("unit")).flatMap(_.strOpt))
        }
        RatioExpr(quantityOf("numerator"), quantityOf("denominator"))

      case "ExpressionRef" => ExpressionRef(str(v, "name").getOrElse(""), str(v, "libraryName"))
      case "ParameterRef"  => ParameterRef(str(v, "name").getOrElse(""), str(v, "libraryName"))
      case "OperandRef"    => OperandRef(str(v, "name").getOrElse(""))
      case "AliasRef"      => AliasRef(str(v, "name").getOrElse(""))
      case "QueryLetRef"   => QueryLetRef(str(v, "name").getOrElse(""))
      case "ValueSetRef"   => ValueSetRef(str(v, "name").getOrElse(""), str(v, "libraryName"))
      case "CodeSystemRef" => CodeSystemRef(str(v, "name").getOrElse(""), str(v, "libraryName"))
      case "CodeRef"       => CodeRef(str(v, "name").getOrElse(""), str(v, "libraryName"))
      case "ConceptRef"    => ConceptRef(str(v, "name").getOrElse(""), str(v, "libraryName"))

      case "List"     => ListExpr(arrField(v, "element").map(loadExpr))
      case "Coalesce" => Coalesce(arrField(v, "operand").map(loadExpr))
      case "Concatenate" => Concatenate(arrField(v, "operand").map(loadExpr))
      // `collapse X [per Q]` (LANG-INTERVAL): the list, the `per` operand, and the point type the ELM result type names.
      case "Collapse" =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"'Collapse' expects 2 operands, got ${ops.size}")
        Collapse(loadExpr(ops.head), loadExpr(ops(1)),
          field(v, "resultTypeSpecifier").flatMap(t => field(t, "elementType")).flatMap(t => field(t, "pointType"))
            .flatMap(t => str(t, "name")))
      // `expand X [per Q]` (LANG-INTERVAL): the list or interval, the `per` operand, and the point type the ELM result
      // type names (`List<Interval<T>>` over a list, `List<T>` over one interval).
      case "Expand" =>
        val ops = arrField(v, "operand")
        if (ops.size != 2) throw ElmLoadError(s"'Expand' expects 2 operands, got ${ops.size}")
        val elem = field(v, "resultTypeSpecifier").flatMap(t => field(t, "elementType"))
        Expand(loadExpr(ops.head), loadExpr(ops(1)),
          elem.flatMap(t => field(t, "pointType")).orElse(elem).flatMap(t => str(t, "name")))
      // `flatten X` (LANG-LIST): the operand, and the element type its ELM result type names.
      case "Flatten" =>
        Flatten(field(v, "operand").map(loadExpr).getOrElse(throw ElmLoadError("Flatten missing 'operand'")),
          field(v, "resultTypeSpecifier").flatMap(t => field(t, "elementType")).flatMap(t => str(t, "name")))
      case "Interval" =>
        val iv = IntervalExpr(
          low = field(v, "low").map(loadExpr),
          high = field(v, "high").map(loadExpr),
          lowClosed = boolField(v, "lowClosed", default = true),
          highClosed = boolField(v, "highClosed", default = true))
        // CQL Interval selector with DYNAMIC closedness (`lowClosedExpression`/`highClosedExpression`
        // instead of the static `lowClosed`/`highClosed`): the CQL→ELM translator emits this form to
        // PROMOTE an interval (e.g. `Interval<Date>` → `Interval<DateTime>` for a mixed-precision
        // `overlaps`) — `low`/`high`/closedness all read the SOURCE interval `X` via `Property`
        // (`ToDateTime(X.low)`, `X.lowClosed`, …). A promotion of a NULL source must stay NULL: otherwise a
        // null source promotes to `Interval[null, null]`, which the Allen algebra reads as fully UNBOUNDED
        // (`[-inf, +inf]`) so `overlaps`/`includes` wrongly fire (a medication-request period
        // `overlaps …` over a dosage-less MedicationRequest — LANG-INTERVAL). Guard the interval on the
        // SOURCE being null (`X.lowClosed`'s `source` is `X`); our interval representation carries no
        // `lowClosed`/`highClosed` field, so we must NOT read the closedness itself — only detect the null
        // source. The non-null branch keeps the static closed flags (promotions are of CLOSED `[,]`
        // intervals; the IR carries no dynamic closedness).
        val closedSrcs = Seq("lowClosedExpression", "highClosedExpression").flatMap(k => field(v, k)).map(loadExpr)
          .collect { case Property(Some(src), _, p) if p == "lowClosed" || p == "highClosed" => src }
        // LANG-INTERVAL: with one source, the interval is the source's closedness over these bounds
        // ([[IntervalPromotion]]); the array lowering reads it as the closed interval this was before.
        if (closedSrcs.isEmpty) iv
        else If(closedSrcs.distinct.map(s => IsNull(s): Expr).reduce(Or(_, _)), NullExpr(),
          closedSrcs.distinct match { case Seq(src) => IntervalPromotion(src, iv); case _ => iv })

      case "Query" =>
        val ret = field(v, "return")
        Query(
          sources = arrField(v, "source").map(s =>
            QuerySource(str(s, "alias").getOrElse(""),
              field(s, "expression").map(loadExpr).getOrElse(NullExpr()))),
          where = field(v, "where").map(loadExpr),
          returnExpr = ret.flatMap(r => field(r, "expression")).map(loadExpr),
          // CQL `return` defaults to DISTINCT (ELM ReturnClause.distinct defaults true when omitted);
          // `return all` sets it false. (Verified by the property gate — a plain return dedups.)
          returnDistinct = ret.exists(r => boolField(r, "distinct", default = true)),
          // sort `by` items: ByDirection (element), ByColumn (a `path` field), ByExpression (a key). A ByColumn on
          // `$this` is the element itself (LANG-QUERY-SORT; CQL Author's Guide, Queries, Sorting), so it loads as a
          // sort by the element. ELM's SortDirection spells a direction `asc` or `ascending`, `desc` or
          // `descending` (`sort ascending` writes `ascending`), so it loads as `asc` or `desc`.
          sort = field(v, "sort").map(s => arrField(s, "by").map(b =>
            SortItem(sortDirection(str(b, "direction")),
              field(b, "expression").map(loadExpr), str(b, "path").filterNot(_ == "$this")))).getOrElse(Nil),
          aggregate = field(v, "aggregate").map(a => AggregateClause(
            identifier = str(a, "identifier").getOrElse("$this"),
            starting = field(a, "starting").map(loadExpr).getOrElse(NullExpr()),
            body = field(a, "expression").map(loadExpr).getOrElse(NullExpr()),
            distinct = boolField(a, "distinct", default = false))),
          // relationship clauses: With (semi-join) / Without (anti-join), with a `suchThat` predicate.
          relationships = arrField(v, "relationship").map(r => RelationshipClause(
            alias = str(r, "alias").getOrElse(""),
            expr = field(r, "expression").map(loadExpr).getOrElse(NullExpr()),
            suchThat = field(r, "suchThat").map(loadExpr).getOrElse(NullExpr()),
            negated = str(r, "type").contains("Without"))),
          // `let` bindings (LANG-QUERY-LET): query-iteration-scoped named values, in dependency order.
          lets = arrField(v, "let").map(l => LetClause(
            identifier = str(l, "identifier").getOrElse(""),
            expr = field(l, "expression").map(loadExpr).getOrElse(NullExpr()))))

      case "If" =>
        If(field(v, "condition").map(loadExpr).getOrElse(NullExpr()),
          field(v, "then").map(loadExpr).getOrElse(NullExpr()),
          field(v, "else").map(loadExpr).getOrElse(NullExpr()))
      case "Case" =>
        Case(field(v, "comparand").map(loadExpr),
          arrField(v, "caseItem").map(ci =>
            CaseItem(field(ci, "when").map(loadExpr).getOrElse(NullExpr()),
              field(ci, "then").map(loadExpr).getOrElse(NullExpr()))),
          field(v, "else").map(loadExpr).getOrElse(NullExpr()))

      case "FunctionRef" =>
        FunctionRef(str(v, "name").getOrElse(""), str(v, "libraryName"),
          arrField(v, "operand").map(loadExpr), arrField(v, "signature").map(loadTypeSpecifier))

      case "As" =>
        val spec = field(v, "asTypeSpecifier")
        // A choice-constructing cast carries its member types in a `ChoiceTypeSpecifier` — either
        // directly (scalar choice) or as the `elementType` of a `ListTypeSpecifier` (List<Choice>,
        // e.g. `union` of differently-typed lists). The list-vs-scalar case is recovered at
        // typing/lowering from the operand's own type, so only the member names are kept here.
        // Each choice member is rendered by `typeSpecName`, so Interval/List members (which carry no
        // `name`) are captured as `Interval<…>`/`List<…>` rather than dropped — the choice the FHIR
        // value[x] dispatch constructs (`Choice<DateTime, Quantity, Interval<DateTime>, …>`) needs
        // every member to tag/slot correctly.
        def members(sp: ujson.Value): Seq[String] = arrField(sp, "choice").map(typeSpecName)
        val choiceTypes = spec match {
          case Some(sp) if str(sp, "type").contains("ChoiceTypeSpecifier") => members(sp)
          case Some(sp) if str(sp, "type").contains("ListTypeSpecifier") =>
            field(sp, "elementType").filter(et => str(et, "type").contains("ChoiceTypeSpecifier"))
              .map(members).getOrElse(Nil)
          case _ => Nil
        }
        // A choice-CONSTRUCTING cast (choiceTypes non-empty) carries its semantics ENTIRELY in
        // `choiceTypes`; downstream always matches `As(_, _, _, cts) if cts.nonEmpty` and never reads
        // `asType` (LANG-CHOICE). So leave `asType` empty here rather than the degenerate name
        // `typeSpecName` yields for a `List<Choice>` specifier ("List<>", inner choice → ""). This also
        // restores the round-trip fixed point: Emit drops `asType` when choiceTypes is non-empty, so a
        // non-empty `asType` on such a node would reload as "" (which would make ELM->IR->ELM->IR unstable).
        val asType =
          if (choiceTypes.nonEmpty) ""
          else str(v, "asType").orElse(spec.map(typeSpecName).filter(_.nonEmpty)).getOrElse("")
        As(field(v, "operand").map(loadExpr).getOrElse(NullExpr()),
          asType, boolField(v, "strict", default = false), choiceTypes)
      case "Is" =>
        Is(field(v, "operand").map(loadExpr).getOrElse(NullExpr()),
          str(v, "isType").orElse(field(v, "isTypeSpecifier").map(typeSpecName).filter(_.nonEmpty)).getOrElse(""))

      case "Convert" =>
        Convert(field(v, "operand").map(loadExpr).getOrElse(NullExpr()),
          str(v, "toType").orElse(field(v, "toTypeSpecifier").flatMap(s => str(s, "name"))).getOrElse(""))
      case t2 if conversionOps.contains(t2) =>
        Convert(field(v, "operand").map(loadExpr).getOrElse(NullExpr()), conversionOps(t2))

      case "ConvertQuantity" =>
        // operand[0] = the quantity; operand[1] = a String Literal naming the target UCUM unit.
        val ops = arrField(v, "operand")
        ConvertQuantity(ops.headOption.map(loadExpr).getOrElse(NullExpr()),
          ops.lift(1).flatMap(u => str(u, "value")).getOrElse(""))

      case "Tuple" =>
        TupleExpr(arrField(v, "element").map(el =>
          TupleElement(str(el, "name").getOrElse(""),
            field(el, "value").map(loadExpr).getOrElse(NullExpr()))))

      case "Instance" =>
        InstanceExpr(str(v, "classType").getOrElse(""), arrField(v, "element").map(el =>
          TupleElement(str(el, "name").getOrElse(""),
            field(el, "value").map(loadExpr).getOrElse(NullExpr()))))

      case "IdentifierRef" => IdentifierRef(str(v, "name").getOrElse(""))

      case "Property" =>
        Property(field(v, "source").map(loadExpr), str(v, "scope"), str(v, "path").getOrElse(""))

      case "InValueSet" =>
        // The value set is a `valuesetExpression` (e.g. an OperandRef when a value set is passed as
        // a function argument — LANG-FUNCTION-TERMINOLOGY) OR a `valueset` reference. In a
        // `where`-position membership the `valueset` is an UNTYPED reference object
        // `{name, libraryName?}` (no ELM `type` tag, unlike a Retrieve's `codes` ValueSetRef), so
        // load it as a `ValueSetRef` by name rather than as a typed expression.
        val vs = field(v, "valuesetExpression").map(loadExpr)
          .orElse(field(v, "valueset").map {
            case s: ujson.Str                  => ValueSetRef(s.value, None)
            case o if str(o, "type").isDefined => loadExpr(o) // a TYPED expr (OperandRef, ValueSetRef, …)
            case o                             => ValueSetRef(str(o, "name").getOrElse(""), str(o, "libraryName"))
          })
          .getOrElse(ValueSetRef("", None))
        InValueSet(field(v, "code").map(loadExpr).getOrElse(NullExpr()), vs)

      case "AnyInValueSet" =>
        // List-valued value-set membership (LANG-TERMINOLOGY): true when ANY element of `codes` is in the set. HL7 CQL
        // 1.5.3 Reference, Clinical Operators, In (Valueset): a list of codes or concepts is in the value set when any
        // of its elements is.
        //
        // The QI-Core `<listProp> in "VS"` shape over a `List<CodeableConcept>` (`Encounter.type in "VS"`) arrives as
        // `Query{ source: <listProp> $this, return: FHIRHelpers.ToConcept($this) }`. That one shape, whose return is
        // the source element itself, loads as a list-valued [[InValueSet]] over the property: the membership lowering
        // explodes a list-valued code path (`FhirModel.isListElement`), reading `.coding` off each CodeableConcept.
        //
        // Every other shape (a define or a list of codes, a query with a `where`, a query whose return projects
        // another value, such as `[Condition] C return C.code`) loads as `exists (codes X where X in "VS")` over the
        // whole `codes` expression, so its `where` and `return` apply.
        val vs = field(v, "valuesetExpression").map(loadExpr)
          .orElse(field(v, "valueset").map {
            case s: ujson.Str                  => ValueSetRef(s.value, None)
            case o if str(o, "type").isDefined => loadExpr(o)
            case o                             => ValueSetRef(str(o, "name").getOrElse(""), str(o, "libraryName"))
          })
          .getOrElse(ValueSetRef("", None))
        val codes = field(v, "codes").getOrElse(throw ElmLoadError("'AnyInValueSet' missing 'codes'"))
        val srcs  = arrField(codes, "source")
        val alias = srcs.headOption.flatMap(str(_, "alias"))
        // The return is the source element itself: absent, the alias, or FHIRHelpers.ToConcept of the alias.
        val returnsElement = field(codes, "return").flatMap(field(_, "expression")).forall { r =>
          val isAlias = (x: ujson.Value) => str(x, "type").contains("AliasRef") && str(x, "name") == alias
          isAlias(r) || (str(r, "type").contains("FunctionRef") && str(r, "name").contains("ToConcept") &&
            str(r, "libraryName").contains("FHIRHelpers") && arrField(r, "operand").toSeq.map(isAlias) == Seq(true))
        }
        val bareQuery = Seq("where", "aggregate").forall(k => field(codes, k).isEmpty) &&
          Seq("let", "relationship").forall(k => arrField(codes, k).isEmpty) &&
          field(codes, "sort").isEmpty
        if (str(codes, "type").contains("Query") && srcs.size == 1 && bareQuery && returnsElement)
          InValueSet(field(srcs.head, "expression").map(loadExpr).getOrElse(NullExpr()), vs, anyOf = true)
        else
          Exists(Query(Seq(QuerySource("__anyInVs", loadExpr(codes))),
            where = Some(InValueSet(AliasRef("__anyInVs"), vs)), returnExpr = None))

      case "Retrieve" =>
        // `datePointConverter` is a pushdown artifact (set by Optimize), never present in source ELM.
        Retrieve(str(v, "dataType").getOrElse(""), str(v, "templateId"),
          str(v, "codeProperty"), field(v, "codes").map(loadExpr),
          str(v, "dateProperty"), field(v, "dateRange").map(loadExpr))

      // Not yet modeled — preserved verbatim, rejected loudly at Lower-time.
      case other => UnknownExpr(other, ujson.write(v))
    }
  }

  /** `element in container`, from ELM `In(element, container)` or `Contains(container, element)`. With a
    * precision, an [[InAtPrecision]] that keeps whether the ELM types the container as an interval
    * (LANG-INTERVAL-PRECISION); [[com.databricks.cql.passes.PrecisionInResolver]] decides it. */
  private def loadIn(element: ujson.Value, container: ujson.Value, precision: Option[String]): Expr = {
    val (l, r) = (loadExpr(element), loadExpr(container))
    precision match {
      case None => In(l, r)
      // The ELM types an interval container by its result type, or it is an `Interval` selector, which carries none.
      // Where it gives no type (a FHIRHelpers or user function call), Normalize types the container itself.
      case Some(p) =>
        val typedInterval =
          field(container, "resultTypeSpecifier").flatMap(t => str(t, "type")).contains("IntervalTypeSpecifier") ||
            str(container, "type").contains("Interval")
        InAtPrecision(l, r, p, typedInterval)
    }
  }

  // ============================ EMIT =========================================

  /** Emit a `Library` IR back to an ELM JSON document. Exhaustive over the sealed IR;
    * the compiler enforces totality (ARCH-ROBUSTNESS pillar 1). */
  def emit(lib: Library): ujson.Value = ujson.Obj("library" -> emitLibrary(lib))

  def emitString(lib: Library): String = ujson.write(emit(lib), indent = 2)

  private def defObj(items: Seq[ujson.Value]): ujson.Value = ujson.Obj("def" -> ujson.Arr(items: _*))

  private def emitLibrary(lib: Library): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap.empty[String, ujson.Value]
    val ident = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("id" -> ujson.Str(lib.id))
    lib.version.foreach(v => ident("version") = ujson.Str(v))
    o("identifier") = ujson.Obj.from(ident)
    if (lib.usings.nonEmpty)      o("usings")      = defObj(lib.usings.map(emitUsing))
    if (lib.includes.nonEmpty)    o("includes")    = defObj(lib.includes.map(emitInclude))
    if (lib.parameters.nonEmpty)  o("parameters")  = defObj(lib.parameters.map(emitParameter))
    if (lib.codeSystems.nonEmpty) o("codeSystems") = defObj(lib.codeSystems.map(emitCodeSystem))
    if (lib.valueSets.nonEmpty)   o("valueSets")   = defObj(lib.valueSets.map(emitValueSet))
    if (lib.codes.nonEmpty)       o("codes")       = defObj(lib.codes.map(emitCode))
    if (lib.concepts.nonEmpty)    o("concepts")    = defObj(lib.concepts.map(emitConcept))
    if (lib.contexts.nonEmpty)    o("contexts")    = defObj(lib.contexts.map(c => ujson.Obj("name" -> c.name)))
    if (lib.statements.nonEmpty)  o("statements")  = defObj(lib.statements.map(emitStatement))
    ujson.Obj.from(o)
  }

  private def optStr(o: scala.collection.mutable.LinkedHashMap[String, ujson.Value], k: String, v: Option[String]): Unit =
    v.foreach(s => o(k) = ujson.Str(s))

  private def emitUsing(u: UsingDef): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("uri" -> ujson.Str(u.uri))
    optStr(o, "localIdentifier", u.localIdentifier); optStr(o, "version", u.version)
    ujson.Obj.from(o)
  }
  private def emitInclude(i: IncludeDef): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
      "localIdentifier" -> ujson.Str(i.localIdentifier), "path" -> ujson.Str(i.path))
    optStr(o, "version", i.version); ujson.Obj.from(o)
  }
  private def emitParameter(p: ParameterDef): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("name" -> ujson.Str(p.name))
    p.parameterTypeName.foreach(t =>
      o("parameterTypeSpecifier") = ujson.Obj("type" -> ujson.Str("NamedTypeSpecifier"), "name" -> ujson.Str(t)))
    p.default.foreach(d => o("default") = emitExpr(d))
    ujson.Obj.from(o)
  }
  private def emitCodeSystem(c: CodeSystemDef): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
      "name" -> ujson.Str(c.name), "id" -> ujson.Str(c.id))
    optStr(o, "version", c.version); ujson.Obj.from(o)
  }
  private def emitValueSet(c: ValueSetDef): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
      "name" -> ujson.Str(c.name), "id" -> ujson.Str(c.id))
    optStr(o, "version", c.version); ujson.Obj.from(o)
  }
  private def emitCode(c: CodeDef): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
      "name" -> ujson.Str(c.name), "id" -> ujson.Str(c.id))
    c.codeSystem.foreach(cs => o("codeSystem") = ujson.Obj("name" -> ujson.Str(cs)))
    c.display.foreach(d => o("display") = ujson.Str(d))
    ujson.Obj.from(o)
  }
  private def emitConcept(c: ConceptDef): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("name" -> ujson.Str(c.name))
    if (c.codeNames.nonEmpty) o("code") = ujson.Arr(c.codeNames.map(n => ujson.Obj("name" -> ujson.Str(n)): ujson.Value): _*)
    optStr(o, "display", c.display); ujson.Obj.from(o)
  }

  private def emitStatement(s: Statement): ujson.Value = s match {
    case e: ExpressionDef =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("ExpressionDef"), "name" -> ujson.Str(e.name))
      optStr(o, "context", e.context)
      o("expression") = emitExpr(e.expression)
      ujson.Obj.from(o)
    case f: FunctionDef =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("FunctionDef"), "name" -> ujson.Str(f.name))
      optStr(o, "context", f.context)
      if (f.fluent) o("fluent") = ujson.Bool(true)
      if (f.external) o("external") = ujson.Bool(true)
      if (f.operands.nonEmpty) o("operand") = ujson.Arr(f.operands.map(emitOperand): _*)
      o("expression") = emitExpr(f.body)
      ujson.Obj.from(o)
    case u: UnknownStatement => ujson.read(u.rawJson)
  }

  private def emitOperand(op: OperandDef): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("name" -> ujson.Str(op.name))
    op.operandType.foreach(t => o("operandTypeSpecifier") = emitTypeSpecifier(t))
    ujson.Obj.from(o)
  }

  private def named(t: String, name: String, lib: Option[String]): ujson.Value = {
    val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
      "type" -> ujson.Str(t), "name" -> ujson.Str(name))
    lib.foreach(l => o("libraryName") = ujson.Str(l))
    ujson.Obj.from(o)
  }

  def emitExpr(e: Expr): ujson.Value = e match {
    // Specific unary nodes with extra fields MUST precede the generic unary case.
    case As(op, asType, strict, choiceTypes) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("As"), "operand" -> emitExpr(op))
      if (choiceTypes.nonEmpty)
        o("asTypeSpecifier") = ujson.Obj("type" -> ujson.Str("ChoiceTypeSpecifier"),
          "choice" -> ujson.Arr(choiceTypes.map(t =>
            ujson.Obj("type" -> ujson.Str("NamedTypeSpecifier"), "name" -> ujson.Str(t)): ujson.Value): _*))
      else o("asType") = ujson.Str(asType)
      if (strict) o("strict") = ujson.Bool(true)
      ujson.Obj.from(o)
    case Is(op, isType) =>
      ujson.Obj("type" -> ujson.Str("Is"), "operand" -> emitExpr(op), "isType" -> ujson.Str(isType))
    case Convert(op, toType) =>
      ujson.Obj("type" -> ujson.Str("Convert"), "operand" -> emitExpr(op), "toType" -> ujson.Str(toType))
    case ConvertQuantity(op, toUnit) =>
      ujson.Obj("type" -> ujson.Str("ConvertQuantity"), "operand" -> ujson.Arr(emitExpr(op),
        ujson.Obj("type" -> ujson.Str("Literal"),
          "valueType" -> ujson.Str("{urn:hl7-org:elm-types:r1}String"), "value" -> ujson.Str(toUnit))))

    // First/Last/Count and the aggregate functions carry their list in `source`, not `operand`.
    case First(source) => ujson.Obj("type" -> ujson.Str("First"), "source" -> emitExpr(source))
    case Last(source)  => ujson.Obj("type" -> ujson.Str("Last"), "source" -> emitExpr(source))
    case Count(source) => ujson.Obj("type" -> ujson.Str("Count"), "source" -> emitExpr(source))
    case AggregateFunction(op, source) => ujson.Obj("type" -> ujson.Str(op.elmType), "source" -> emitExpr(source))

    // SameAs carries an optional `precision` name; emit it before the generic binary case.
    case SameAs(left, right, precision) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("SameAs"), "operand" -> ujson.Arr(emitExpr(left), emitExpr(right)))
      precision.foreach(p => o("precision") = ujson.Str(p))
      ujson.Obj.from(o)

    // Overlaps/IncludedIn mirror SameAs (two operands + an optional precision name) —
    // LANG-INTERVAL-PRECISION. Emit before the generic binary case so the name survives a round trip;
    // an emit that dropped it would make `during day of` and bare `during` indistinguishable on reload.
    case Overlaps(left, right, precision) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Overlaps"), "operand" -> ujson.Arr(emitExpr(left), emitExpr(right)))
      precision.foreach(p => o("precision") = ujson.Str(p))
      ujson.Obj.from(o)
    case IncludedIn(left, right, precision) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("IncludedIn"), "operand" -> ujson.Arr(emitExpr(left), emitExpr(right)))
      precision.foreach(p => o("precision") = ujson.Str(p))
      ujson.Obj.from(o)
    // LANG-INTERVAL-PRECISION: emitted as the ELM `In` it loaded from; an interval the ELM typed keeps that type, so a
    // reload decides alike.
    case InAtPrecision(element, container, precision, typedInterval) =>
      val c = emitExpr(container)
      if (typedInterval && !str(c, "type").contains("Interval"))
        c.obj("resultTypeSpecifier") = ujson.Obj("type" -> ujson.Str("IntervalTypeSpecifier"))
      ujson.Obj("type" -> ujson.Str("In"), "operand" -> ujson.Arr(emitExpr(element), c),
        "precision" -> ujson.Str(precision))
    case b @ (Before(_, _, _) | After(_, _, _) | SameOrBefore(_, _, _) | SameOrAfter(_, _, _) | Includes(_, _, _) |
              Starts(_, _, _) | Ends(_, _, _)) =>
      val precision = b match {
        case Before(_, _, p) => p; case After(_, _, p) => p; case SameOrBefore(_, _, p) => p
        case SameOrAfter(_, _, p) => p; case Includes(_, _, p) => p; case Starts(_, _, p) => p
        case Ends(_, _, p) => p; case _ => None
      }
      val bin = b.asInstanceOf[BinaryExpr]
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str(bin.elmType), "operand" -> ujson.Arr(emitExpr(bin.left), emitExpr(bin.right)))
      precision.foreach(p => o("precision") = ujson.Str(p))
      ujson.Obj.from(o)

    // CalculateAgeAt mirrors SameAs (two operands + a precision name); emit before generic binary.
    case CalculateAgeAt(left, right, precision) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("CalculateAgeAt"), "operand" -> ujson.Arr(emitExpr(left), emitExpr(right)))
      precision.foreach(p => o("precision") = ujson.Str(p))
      ujson.Obj.from(o)

    case DurationBetween(left, right, precision) =>
      ujson.Obj("type" -> ujson.Str("DurationBetween"), "precision" -> ujson.Str(precision),
        "operand" -> ujson.Arr(emitExpr(left), emitExpr(right)))
    case DateTimeComponentFrom(operand, precision) =>
      ujson.Obj("type" -> ujson.Str("DateTimeComponentFrom"), "precision" -> ujson.Str(precision),
        "operand" -> emitExpr(operand))
    case DifferenceBetween(left, right, precision) =>
      ujson.Obj("type" -> ujson.Str("DifferenceBetween"), "precision" -> ujson.Str(precision),
        "operand" -> ujson.Arr(emitExpr(left), emitExpr(right)))
    // Synthesized at Normalize (UncertaintyResolver), emitted only for post-normalize IR dumps.
    case UncertainEnd(operand, high) =>
      ujson.Obj("type" -> ujson.Str("UncertainEnd"), "high" -> high.fold[ujson.Value](ujson.Null)(ujson.Bool(_)), "operand" -> emitExpr(operand))

    // Message carries its value in `source` (not `operand`); emit before the generic unary case.
    case Message(source) =>
      ujson.Obj("type" -> ujson.Str("Message"), "source" -> emitExpr(source))

    // Split carries NAMED operands (`stringToSplit`/`separator`), not the positional `operand[]` the
    // generic binary case emits — so `loadExpr` reads them back symmetrically. Emit before generic binary.
    case Split(stringToSplit, separator) =>
      ujson.Obj("type" -> ujson.Str("Split"),
        "stringToSplit" -> emitExpr(stringToSplit), "separator" -> emitExpr(separator))
    // Substring and PositionOf carry named operands too, so `loadExpr` reads them back the same way (LANG-STRING).
    // PositionOf is binary, so it is emitted before the generic binary case.
    case Substring(stringToSub, startIndex, length) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Substring"), "stringToSub" -> emitExpr(stringToSub), "startIndex" -> emitExpr(startIndex))
      length.foreach(n => o("length") = emitExpr(n))
      ujson.Obj.from(o)
    case PositionOf(pattern, string) =>
      ujson.Obj("type" -> ujson.Str("PositionOf"), "pattern" -> emitExpr(pattern), "string" -> emitExpr(string))

    // Expand carries its point type as an ELM result type; emit before the generic binary case. It is written as a list
    // of intervals, the shape a list argument gives, which the loader reads back the same way.
    case Expand(arg, per, pointType) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Expand"), "operand" -> ujson.Arr(emitExpr(arg), emitExpr(per)))
      pointType.foreach(n => o("resultTypeSpecifier") = ujson.Obj("type" -> ujson.Str("ListTypeSpecifier"),
        "elementType" -> ujson.Obj("type" -> ujson.Str("IntervalTypeSpecifier"),
          "pointType" -> ujson.Obj("type" -> ujson.Str("NamedTypeSpecifier"), "name" -> ujson.Str(n)))))
      ujson.Obj.from(o)

    // Collapse carries its point type as an ELM result type; emit before the generic binary case.
    case Collapse(list, per, pointType) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Collapse"), "operand" -> ujson.Arr(emitExpr(list), emitExpr(per)))
      pointType.foreach(n => o("resultTypeSpecifier") = ujson.Obj("type" -> ujson.Str("ListTypeSpecifier"),
        "elementType" -> ujson.Obj("type" -> ujson.Str("IntervalTypeSpecifier"),
          "pointType" -> ujson.Obj("type" -> ujson.Str("NamedTypeSpecifier"), "name" -> ujson.Str(n)))))
      ujson.Obj.from(o)

    // Flatten carries its element type as an ELM result type; emit before the generic unary case.
    case Flatten(operand, elementType) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Flatten"), "operand" -> emitExpr(operand))
      elementType.foreach(n => o("resultTypeSpecifier") = ujson.Obj("type" -> ujson.Str("ListTypeSpecifier"),
        "elementType" -> ujson.Obj("type" -> ujson.Str("NamedTypeSpecifier"), "name" -> ujson.Str(n))))
      ujson.Obj.from(o)

    case u: UnaryExpr  => ujson.Obj("type" -> ujson.Str(u.elmType), "operand" -> emitExpr(u.operand))
    case b: BinaryExpr =>
      ujson.Obj("type" -> ujson.Str(b.elmType),
        "operand" -> ujson.Arr(emitExpr(b.left), emitExpr(b.right)))

    case ListExpr(elements) =>
      ujson.Obj("type" -> ujson.Str("List"), "element" -> ujson.Arr(elements.map(emitExpr): _*))
    case Coalesce(operands) =>
      ujson.Obj("type" -> ujson.Str("Coalesce"), "operand" -> ujson.Arr(operands.map(emitExpr): _*))
    case Concatenate(operands) =>
      ujson.Obj("type" -> ujson.Str("Concatenate"), "operand" -> ujson.Arr(operands.map(emitExpr): _*))
    case Round(operand, precision) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Round"), "operand" -> emitExpr(operand))
      precision.foreach(p => o("precision") = emitExpr(p))
      ujson.Obj.from(o)
    case MinValue(valueType) => ujson.Obj("type" -> ujson.Str("MinValue"), "valueType" -> ujson.Str(valueType))
    case MaxValue(valueType) => ujson.Obj("type" -> ujson.Str("MaxValue"), "valueType" -> ujson.Str(valueType))
    case FunctionRef(name, libraryName, operands, signature) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("FunctionRef"), "name" -> ujson.Str(name))
      libraryName.foreach(l => o("libraryName") = ujson.Str(l))
      o("operand") = ujson.Arr(operands.map(emitExpr): _*)
      if (signature.nonEmpty) o("signature") = ujson.Arr(signature.map(emitTypeSpecifier): _*)
      ujson.Obj.from(o)

    case NullExpr()              => ujson.Obj("type" -> ujson.Str("Null"))
    case Literal(valueType, value) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Literal"), "valueType" -> ujson.Str(valueType))
      value.foreach(v => o("value") = ujson.Str(v))
      ujson.Obj.from(o)
    case QuantityExpr(value, unit) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Quantity"), "value" -> ujson.Num(value.toDouble))
      unit.foreach(u => o("unit") = ujson.Str(u))
      ujson.Obj.from(o)
    case DateExpr(parts) =>
      val keys = Seq("year", "month", "day")
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("type" -> ujson.Str("Date"))
      parts.zip(keys).foreach { case (p, k) => o(k) = emitExpr(p) }
      ujson.Obj.from(o)
    case DateTimeExpr(parts, offsetHours) =>
      val keys = Seq("year", "month", "day", "hour", "minute", "second", "millisecond")
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("type" -> ujson.Str("DateTime"))
      parts.zip(keys).foreach { case (p, k) => o(k) = emitExpr(p) }
      offsetHours.foreach(h => o("timezoneOffset") =
        emitExpr(Literal("{urn:hl7-org:elm-types:r1}Decimal", Some(h.toString))))
      ujson.Obj.from(o)
    case TimeExpr(parts) =>
      val keys = Seq("hour", "minute", "second", "millisecond")
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("type" -> ujson.Str("Time"))
      parts.zip(keys).foreach { case (p, k) => o(k) = emitExpr(p) }
      ujson.Obj.from(o)
    case RatioExpr(numerator, denominator) =>
      ujson.Obj("type" -> ujson.Str("Ratio"),
        "numerator" -> emitExpr(numerator), "denominator" -> emitExpr(denominator))

    case ExpressionRef(n, l) => named("ExpressionRef", n, l)
    case ParameterRef(n, l)  => named("ParameterRef", n, l)
    case OperandRef(n)       => ujson.Obj("type" -> ujson.Str("OperandRef"), "name" -> ujson.Str(n))
    case AliasRef(n)         => ujson.Obj("type" -> ujson.Str("AliasRef"), "name" -> ujson.Str(n))
    case QueryLetRef(n)      => ujson.Obj("type" -> ujson.Str("QueryLetRef"), "name" -> ujson.Str(n))
    case ValueSetRef(n, l)   => named("ValueSetRef", n, l)
    case CodeSystemRef(n, l) => named("CodeSystemRef", n, l)
    case CodeRef(n, l)       => named("CodeRef", n, l)
    case ConceptRef(n, l)    => named("ConceptRef", n, l)

    case IntervalExpr(low, high, lowClosed, highClosed) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("type" -> ujson.Str("Interval"))
      low.foreach(l => o("low") = emitExpr(l))
      high.foreach(h => o("high") = emitExpr(h))
      o("lowClosed") = ujson.Bool(lowClosed)
      o("highClosed") = ujson.Bool(highClosed)
      ujson.Obj.from(o)

    case IntervalPromotion(src, IntervalExpr(low, high, _, _)) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("type" -> ujson.Str("Interval"))
      low.foreach(l => o("low") = emitExpr(l))
      high.foreach(h => o("high") = emitExpr(h))
      o("lowClosedExpression") = emitExpr(Property(Some(src), None, "lowClosed"))
      o("highClosedExpression") = emitExpr(Property(Some(src), None, "highClosed"))
      ujson.Obj.from(o)
    case IntervalPromotion(_, iv) => emitExpr(iv)

    case Query(sources, where, returnExpr, returnDistinct, sort, aggregate, relationships, lets) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("type" -> ujson.Str("Query"))
      o("source") = ujson.Arr(sources.map(s =>
        ujson.Obj("alias" -> ujson.Str(s.alias), "expression" -> emitExpr(s.expr)): ujson.Value): _*)
      if (lets.nonEmpty)
        o("let") = ujson.Arr(lets.map(l =>
          ujson.Obj("identifier" -> ujson.Str(l.identifier), "expression" -> emitExpr(l.expr)): ujson.Value): _*)
      if (relationships.nonEmpty)
        o("relationship") = ujson.Arr(relationships.map(r => ujson.Obj(
          "type" -> ujson.Str(if (r.negated) "Without" else "With"),
          "alias" -> ujson.Str(r.alias),
          "expression" -> emitExpr(r.expr),
          "suchThat" -> emitExpr(r.suchThat)): ujson.Value): _*)
      where.foreach(w => o("where") = emitExpr(w))
      if (returnExpr.isDefined || returnDistinct) {
        val r = scala.collection.mutable.LinkedHashMap.empty[String, ujson.Value]
        // Always emit `distinct` explicitly: Load defaults an ABSENT flag to true (CQL's
        // "return defaults to distinct"), so `return all` (distinct=false) only round-trips if
        // the false is written out — otherwise it reloads as true.
        r("distinct") = ujson.Bool(returnDistinct)
        returnExpr.foreach(e => r("expression") = emitExpr(e))
        o("return") = ujson.Obj.from(r)
      }
      if (sort.nonEmpty)
        o("sort") = ujson.Obj("by" -> ujson.Arr(sort.map { s =>
          val kind = if (s.path.isDefined) "ByColumn" else if (s.expr.isDefined) "ByExpression" else "ByDirection"
          val b = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
            "type" -> ujson.Str(kind), "direction" -> ujson.Str(s.direction))
          s.expr.foreach(e => b("expression") = emitExpr(e))
          s.path.foreach(p => b("path") = ujson.Str(p))
          ujson.Obj.from(b): ujson.Value
        }: _*))
      aggregate.foreach { a =>
        val ag = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
          "identifier" -> ujson.Str(a.identifier), "starting" -> emitExpr(a.starting),
          "expression" -> emitExpr(a.body))
        if (a.distinct) ag("distinct") = ujson.Bool(true)
        o("aggregate") = ujson.Obj.from(ag)
      }
      ujson.Obj.from(o)

    // Load reads an Interval selector with closedness expressions over one source as this null guard around its
    // promotion, so the guard emits as that selector and loads back as itself.
    case If(IsNull(s), NullExpr(), p @ IntervalPromotion(src, _: IntervalExpr)) if s == src => emitExpr(p)
    case If(condition, thenExpr, elseExpr) =>
      ujson.Obj("type" -> ujson.Str("If"), "condition" -> emitExpr(condition),
        "then" -> emitExpr(thenExpr), "else" -> emitExpr(elseExpr))
    case Case(comparand, items, elseExpr) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value]("type" -> ujson.Str("Case"))
      comparand.foreach(c => o("comparand") = emitExpr(c))
      o("caseItem") = ujson.Arr(items.map(i =>
        ujson.Obj("when" -> emitExpr(i.when), "then" -> emitExpr(i.thenExpr)): ujson.Value): _*)
      o("else") = emitExpr(elseExpr)
      ujson.Obj.from(o)

    case TupleExpr(elements) =>
      ujson.Obj("type" -> ujson.Str("Tuple"), "element" -> ujson.Arr(elements.map(e =>
        ujson.Obj("name" -> ujson.Str(e.name), "value" -> emitExpr(e.value)): ujson.Value): _*))

    case InstanceExpr(classType, elements) =>
      ujson.Obj("type" -> ujson.Str("Instance"), "classType" -> ujson.Str(classType),
        "element" -> ujson.Arr(elements.map(e =>
          ujson.Obj("name" -> ujson.Str(e.name), "value" -> emitExpr(e.value)): ujson.Value): _*))

    case IdentifierRef(name) =>
      ujson.Obj("type" -> ujson.Str("IdentifierRef"), "name" -> ujson.Str(name))

    case Property(source, scope, path) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Property"), "path" -> ujson.Str(path))
      scope.foreach(s => o("scope") = ujson.Str(s))
      source.foreach(s => o("source") = emitExpr(s))
      ujson.Obj.from(o)

    case InValueSet(codes, valueset, true) =>
      ujson.Obj("type" -> ujson.Str("AnyInValueSet"), "valuesetExpression" -> emitExpr(valueset),
        "codes" -> ujson.Obj("type" -> ujson.Str("Query"),
          "source" -> ujson.Arr(ujson.Obj("alias" -> ujson.Str("$this"), "expression" -> emitExpr(codes)))))
    case InValueSet(code, valueset, false) =>
      ujson.Obj("type" -> ujson.Str("InValueSet"), "code" -> emitExpr(code), "valueset" -> emitExpr(valueset))

    case Retrieve(dataType, templateId, codeProperty, codes, dateProperty, dateRange, datePointConverter, _) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("Retrieve"), "dataType" -> ujson.Str(dataType))
      templateId.foreach(t => o("templateId") = ujson.Str(t))
      codeProperty.foreach(c => o("codeProperty") = ujson.Str(c))
      codes.foreach(c => o("codes") = emitExpr(c))
      dateProperty.foreach(d => o("dateProperty") = ujson.Str(d))
      dateRange.foreach(d => o("dateRange") = emitExpr(d))
      datePointConverter.foreach(c => o("datePointConverter") = ujson.Str(c))
      ujson.Obj.from(o)

    // Synthesized at Normalize (ConceptResolver), never present in loaded ELM; emitted only so
    // emitExpr stays total for post-normalize IR dumps. Not a real ELM node type.
    case ConceptValue(codes) =>
      ujson.Obj("type" -> ujson.Str("ConceptValue"),
        "codes" -> ujson.Arr(codes.map { case (sys, code) =>
          ujson.Obj("system" -> ujson.Str(sys), "code" -> ujson.Str(code)): ujson.Value }: _*))
    // Synthesized at Normalize (ConceptResolver) like ConceptValue, emitted only for post-normalize IR dumps.
    case CodeValue(system, code, display, version) =>
      val o = scala.collection.mutable.LinkedHashMap[String, ujson.Value](
        "type" -> ujson.Str("CodeValue"), "system" -> ujson.Str(system), "code" -> ujson.Str(code))
      display.foreach(d => o("display") = ujson.Str(d))
      version.foreach(v => o("version") = ujson.Str(v))
      ujson.Obj.from(o)

    case UnknownExpr(_, rawJson) => ujson.read(rawJson)
  }
}
