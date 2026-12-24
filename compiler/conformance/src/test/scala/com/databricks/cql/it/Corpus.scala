package com.databricks.cql.it

import com.databricks.cql.env.{Config, Context}
import com.databricks.cql.harness.GroundTruthRunner
import com.databricks.cql.ir.Library
import com.databricks.cql.passes.Pipeline
import com.databricks.cql.spark.SystemColumns

import java.io.File

/** The single authoritative enumeration of differential fixtures — the "every measure" the
  * spec-faithfulness gate runs over (PROC-DRY): engine vs the Java reference on the OPTIMIZED plan
  * (CONF-GATE-MEASURE, [[SqlDifferentialSpec]]). Measures are DISCOVERED, never listed: every directory under
  * `data/measures/` with an `answer-key.json` is a measure, and adding one gates it with no code change
  * (CONF-MEASURE-DISCOVERY). The reference gate runs the optimized path.
  *
  * Each [[Entry]] carries a human label (with the requirement ids it exercises) and a THUNK that
  * builds the [[Differential.Case]] — deferred so `SparkConnect.session()` / file reads only happen
  * when a test actually runs, preserving the clean skip when no Connect server is reachable. */
object Corpus {

  /** A corpus fixture: the test label and a deferred [[Differential.Case]] builder. */
  final case class Entry(label: String, mk: () => Differential.Case)

  /** A measure the corpus discovered (CONF-MEASURE-DISCOVERY), shared by every measure gate (PROC-DRY): the
    * executable differential ([[entry]] -> [[Differential.Case]]), the hermetic link+normalize gate
    * ([[MeasureLinkSpec]]), and the answer-key gates ([[MeasureScoreSpec]], [[RefScoreSpec]]). Everything here
    * is read from the measure's own files, never written in code:
    *   - `library`, `version`, `measurementPeriod` and `populations` from `data/measures/<library>/answer-key.json`
    *     (`populations` maps each CQL population define to its measure-population code, in scoreboard order;
    *     the optional `supplemental` list adds defines reported beside them, and both are the prune roots);
    *   - `deps`, the FULL transitive `include` closure, FHIRHelpers included, from the translated ELM;
    *   - `resourceTypes`, one per `<Type>.ndjson` in the measure's data directory.
    * The value-set expansions are shared in `data/valuesets/` (`CONF-GATE-SCOREKEY`). */
  final case class MeasureDef(
      library: String,
      version: String,
      deps: Seq[String],
      dataSubdir: String,
      resourceTypes: Seq[String],
      populations: Seq[(String, String)],
      measurementPeriod: String,
      label: String,
      extraRoots: Seq[String] = Nil,
      deviations: Seq[Differential.Deviation] = Nil) {
    def roots: Set[String] = populations.map(_._1).toSet ++ extraRoots
    def dataDir: File = new File(measuresDataDir, dataSubdir)
    def entry: Entry = measure(this)
  }

  /** Where the measures' data lives, one directory per measure, named for its library. */
  def measuresDataDir: File = new File(Paths.dataDir.getParentFile, "measures")

  /** The value-set expansions the measures and QICore fixtures share, one `valueset-<lastUrlSegment>.ndjson` each. */
  def valueSetDir: File = new File(Paths.dataDir.getParentFile, "valuesets")

  /** The `(system, code)` expansion of a value set from [[valueSetDir]]. */
  def measureExpansion(valueSetId: String): Set[(String, String)] =
    Paths.read(new File(valueSetDir, s"valueset-${valueSetId.split("/").last}.ndjson"))
      .linesIterator.filter(_.trim.nonEmpty).map { l =>
        val o = ujson.read(l); (o("system").str, o("code").str)
      }.toSet

  /** A measure linked and pruned to its roots, with the measurement period bound, and NO data or
    * terminology provider: what every Spark-free measure spec lowers (`Differential.buildLibrary` on it gives
    * the normalized library). Loading the dependency ELM is the only I/O. */
  def offlineCase(md: MeasureDef): Differential.Case =
    Differential.Case(md.library, Context.Patient,
      link = Some(Differential.LinkSpec(md.deps.map(d => Pipeline().load(Paths.read(Paths.elm(d)))), md.roots)),
      parameters = Map("Measurement Period" -> md.measurementPeriod))

  /** The hand-written answer key (`CONF-GATE-SCOREKEY`): `patientId -> (populationCode -> 0|1)`. */
  def answerKey(md: MeasureDef): Map[String, Map[String, Int]] = {
    val patients = ujson.read(Paths.read(new File(md.dataDir, "answer-key.json")))("patients").obj
    patients.map { case (id, v) =>
      id -> md.populations.map { case (_, code) => code -> v(code).num.toInt }.toMap
    }.toMap
  }

  /** CONF-REF-DEVIATION: an age interval for a patient with no birth date has two null bounds. The array lowering keeps
    * it, and CQF and the relational lowering give null (LANG-INTERVAL). */
  private val noBirthDateSpan =
    "a5 has no birthDate, so both age bounds are null: " + "the array lowering keeps an interval of two null bounds, where CQF 4.8.0 and the relational lowering give null (LANG-INTERVAL)"

  /** A scalar/Unfiltered fixture: no data, no terminology, a single synthetic subject. */
  /** LANG-DATETIME-OFFSET: a date-time at hour precision or finer is normalized to the evaluation offset, so `date
    * from`, a component and a named precision below hour read the normalized date. The reference reads each value's
    * own calendar date. They differ only for a value whose offset moves it across midnight. */
  /** The ownCalendar deviations belong to the array lowering: the relational one reads each value in its own offset
    * (EXEC-CANON-TYPE). */
  private val arraysOnly = Some(Config.Lowering.Arrays)
  /** Deviations of the relational lowering alone, where it follows the HL7 CQL 1.5.3 Reference and the reference
    * engine does not: it reads a closed null bound as the point type's minimum or maximum (Interval Operators, Start and
    * End), and it compares seconds and milliseconds as one precision (Comparison Operators, Equal). */
  private val relationalOnly = Some(Config.Lowering.Relational)

  private val atUtcOnly = "the array lowering moves a date-time with an offset to the session time zone's offset and " +
    "reads a `Z` literal as a value with no offset (LANG-EVALUATION-OFFSET), so it is correct only at +00:00 in a UTC " +
    "session. It takes the run's offset only where a result is read."

  private val ownCalendar = "a date-time is read in the evaluation offset (LANG-DATETIME-OFFSET), so `date from`, a " +
    "component and a named precision below hour read the normalized date. The reference reads the value's own " +
    "calendar date. They differ only for a value whose offset moves it across midnight."

  private def scalar(library: String, label: String,
                     deviations: Seq[Differential.Deviation] = Nil,
                     knownFailure: Option[Differential.KnownFailure] = None): Entry =
    Entry(label, () => Differential.Case(library, Context.Unfiltered, deviations = deviations,
      refEnv = GroundTruthRunner.RefEnv(evaluationOffset = Differential.referenceOffset(library)),
      knownFailure = knownFailure))

  /** A FHIR Patient fixture: inject the sample-data `DataProvider` (+ optional terminology), and
    * the reference reads the SAME NDJSON resources + value-set expansions. */
  /** `shapes`: the types bound as views returning a subset of FHIR R4 (`DATA-MODEL-SUBSET`, [[NarrowedFhirData]]),
    * each the Spark type text of its `resource` struct. `access`: the root columns each type's view returns beside
    * `resource`, each as SQL over it (`DATA-SUBJECT-KEY`, `BIND-PREFILTER`). */
  private def fhir(library: String, withTerminology: Boolean, label: String,
                   deviations: Seq[Differential.Deviation] = Nil, shapes: Map[String, String] = Map.empty,
                   access: Map[String, Seq[(String, String)]] = Map.empty): Entry =
    Entry(label, () => fhirCase(library, withTerminology, deviations, shapes, access))

  /** The [[Differential.Case]] of FHIR fixture `library` over `data/fhir/`, as [[fhir]] builds it. */
  private[it] def fhirCase(library: String, withTerminology: Boolean, deviations: Seq[Differential.Deviation] = Nil,
                           shapes: Map[String, String] = Map.empty,
                           access: Map[String, Seq[(String, String)]] = Map.empty): Differential.Case = {
      val spark = SparkConnect.session()
      val dataDir = Paths.dataDir.getAbsolutePath
      val resources = Map(
        "Patient"           -> readLines("Patient.ndjson"),
        "Condition"         -> readLines("Condition.ndjson"),
        "Encounter"         -> readLines("Encounter.ndjson"),
        "Observation"       -> readLines("Observation.ndjson"),
        "MedicationRequest" -> readLines("MedicationRequest.ndjson"),
        // Context-less resource reached by a reference follow (FhirReferenceFollow, LANG-REFERENCE-FOLLOW).
        "Medication"        -> readLines("Medication.ndjson"))
      val expansions =
        if (withTerminology)
          Pipeline().normalize(Paths.read(Paths.elm(library))).valueSets
            .map(vs => vs.id -> readExpansion(vs.id, vs.version)).toMap
        else Map.empty[String, Set[(String, String)]]
      Differential.Case(
        library,
        Context.Patient,
        data = Some(new NarrowedFhirData(new SparkFhirData(spark, dataDir), shapes, access)),
        terminology = if (withTerminology) Some(new SparkTerminology(spark, dataDir)) else None,
        refEnv = GroundTruthRunner.RefEnv(resourcesByType = resources, expansions = expansions,
          extraLibrarySources = librarySources(library)),
        deviations = deviations)
  }

  /** A QICore fixture over `data/qicore/` (shared by the small QICore fixtures, kept apart from `data/fhir/`
    * so their rows cannot move another fixture's answers). Every resource file there feeds both sides; the
    * value sets come from [[valueSetDir]]. */
  private def qicore(library: String, label: String,
                     deviations: Seq[Differential.Deviation] = Nil,
                     observations: Map[String, String] = Map.empty,
                     observed: Map[String, com.databricks.cql.service.ObservedPopulation] = Map.empty,
                     deps: Seq[String] = Nil, dir: File = qicoreDataDir,
                     parameters: Map[String, String] = Map.empty,
                     knownFailure: Option[Differential.KnownFailure] = None): Entry =
    Entry(label, () => {
      val spark = SparkConnect.session()
      val resources = Option(dir.listFiles((_, n) => n.endsWith(".ndjson"))).getOrElse(Array.empty[File])
        .map(f => f.getName.stripSuffix(".ndjson") -> Paths.read(f).linesIterator.filter(_.trim.nonEmpty).toSeq)
        .toMap
      // The value sets of the fixture and of the libraries it includes: an included define's retrieve is filtered by
      // its own library's value set, on both sides.
      // Read off the loaded library, as a measure's are: normalizing needs every parameter bound.
      val expansions = (library +: deps).flatMap(l => Pipeline().load(Paths.read(Paths.elm(l))).valueSets)
        .map(vs => vs.id -> measureExpansion(vs.id)).toMap
      Differential.Case(
        library,
        Context.Patient,
        data = Some(new SparkFhirData(spark, dir.getAbsolutePath)),
        terminology = if (expansions.nonEmpty) Some(new SparkTerminology(spark, valueSetDir.getAbsolutePath)) else None,
        refEnv = GroundTruthRunner.RefEnv(resourcesByType = resources, expansions = expansions,
          extraLibrarySources = librarySources(library), parameters = parameters),
        link = fixtureLink(library, deps),
        deviations = deviations,
        observations = observations,
        observed = observed,
        parameters = parameters,
        knownFailure = knownFailure)
    })

  /** BUILD-COMPILE-LINK: a fixture that includes a library of its own (`deps`, FHIRHelpers aside) links it and prunes
    * to its own defines, as the compile service does for a measure. */
  private[it] def fixtureLink(library: String, deps: Seq[String]): Option[Differential.LinkSpec] =
    if (deps.isEmpty) None else {
      val root = Pipeline().load(Paths.read(Paths.elm(library)))
      Some(Differential.LinkSpec(deps.map(d => Pipeline().load(Paths.read(Paths.elm(d)))),
        root.statements.collect { case d: com.databricks.cql.ir.ExpressionDef => d.name }.toSet))
    }

  /** The libraries a fixture includes, FHIRHelpers aside, dependencies first. */
  private[it] def fixtureDeps(library: String): Seq[String] =
    includeClosure(library).filterNot(_ == com.databricks.cql.passes.LibraryLinker.FhirHelpers)

  /** The data the small QICore fixtures share. */
  def qicoreDataDir: File = new File(Paths.dataDir.getParentFile, "qicore")

  /** The data of the fixtures that pin a stress measure's shapes (`StressPatterns`), apart from the other QICore data
    * so their patients move no other fixture's answers. */
  def qicoreShapesDataDir: File = new File(Paths.dataDir.getParentFile, "qicore-shapes")

  /** The data the QICore construct fixtures share (fluent functions, unions, choices, Task, linking), kept apart
    * from [[qicoreDataDir]] so their patients cannot move another fixture's answers. */
  def qicoreConstructsDataDir: File = new File(Paths.dataDir.getParentFile, "qicore-constructs")

  /** The data of the fixtures that pin forms published QI-Core 6.0.0 measures use (correlated conditions, Quantity
    * sort keys and bounds, choices read as values), apart from the other QICore data so their patients move no other
    * fixture's answers. */
  def qicoreMeasureFormsDataDir: File = new File(Paths.dataDir.getParentFile, "qicore-measure-forms")

  /** The data of `FhirPrevalenceOrEffective`, apart from the other QICore construct data: its condition with a Range
    * onset makes CQF 4.8.0 raise in any fixture whose choice helper reads that onset (CONF-REF-EVERY-SUBJECT). */
  def qicorePrevalenceDataDir: File = new File(Paths.dataDir.getParentFile, "qicore-prevalence")

  /** The data of the union fixtures whose Concepts are compared, kept apart from the other QICore data. */
  def qicoreUnionDataDir: File = new File(Paths.dataDir.getParentFile, "qicore-union")

  /** The data of the FHIR fixtures that pin the relational lowering's coverage (choice values, date-times built from
    * components, unions of retrieves), apart from the other FHIR data. */
  def fhirCoverageDataDir: File = new File(Paths.dataDir.getParentFile, "fhir-coverage")

  /** The data of `PlainArgumentToChoice`, apart from the other FHIR coverage data so its resources move no other
    * fixture's answers. */
  def fhirPlainChoiceDataDir: File = new File(Paths.dataDir.getParentFile, "fhir-plain-choice")

  /** The measurement period a coverage fixture that declares one runs over, the period of the example measures. */
  private[it] val coveragePeriod: String = "Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]"

  /** A FHIR coverage fixture over [[fhirCoverageDataDir]]; `period`, for one that declares it, binds
    * [[coveragePeriod]]. */
  private def coverage(library: String, label: String, period: Boolean = false,
                       deviations: Seq[Differential.Deviation] = Nil,
                       knownFailure: Option[Differential.KnownFailure] = None): Entry =
    qicore(library, label, deviations = deviations, dir = fhirCoverageDataDir, knownFailure = knownFailure,
      parameters = if (period) Map("Measurement Period" -> coveragePeriod)
                   else Map.empty)

  /** A QICore construct fixture over [[qicoreConstructsDataDir]]. */
  private def construct(library: String, label: String, deviations: Seq[Differential.Deviation] = Nil,
                        deps: Seq[String] = Nil): Entry =
    qicore(library, label, deviations = deviations, deps = deps, dir = qicoreConstructsDataDir)

  /** The data of `FhirUsCoreChoiceInValueSet`: US Core pregnancy status observations only. An observation of no profile is
    * one of every profile, so another observation's value would reach the fixture's ToConcept, where CQF fails. */
  def qicoreUsCoreDataDir: File = new File(Paths.dataDir.getParentFile, "qicore-us-core")

  /** A QICore measure-form fixture over [[qicoreMeasureFormsDataDir]], or `dir`; `period` binds [[coveragePeriod]]. */
  private def measureForm(library: String, label: String, period: Boolean = false,
                          deviations: Seq[Differential.Deviation] = Nil, dir: File = qicoreMeasureFormsDataDir,
                          knownFailure: Option[Differential.KnownFailure] = None): Entry =
    qicore(library, label, deviations = deviations, dir = dir,
      parameters = if (period) Map("Measurement Period" -> coveragePeriod) else Map.empty, knownFailure = knownFailure)

  /** A multi-library measure (CONF-GATE-MEASURE): flatten `md.library` with its `deps` (linked + pruned to
    * `md.roots`) and run the SAME differential. The dependency CQL sources are registered on both sides so
    * the measure compiles, and the measurement period is passed to both as a run-time parameter. */
  private def measure(md: MeasureDef): Entry =
    Entry(md.label, () => {
      val spark = SparkConnect.session()
      def lines(file: String): Seq[String] =
        Paths.read(new File(md.dataDir, file)).linesIterator.filter(_.trim.nonEmpty).toSeq

      val resources = md.resourceTypes.map(t => t -> lines(s"$t.ndjson")).toMap
      val rootLib = Pipeline().load(Paths.read(Paths.elm(md.library)))
      val depLibs = md.deps.map(d => Pipeline().load(Paths.read(Paths.elm(d))))
      // Expand the value sets declared in the ROOT measure AND its dependency libraries: a dependency arm's
      // value-set retrieve must be filtered on the reference side too. The reference's retrieve provider
      // treats an expansion it doesn't hold as "no filter" (returns everything), so a missing dependency
      // value set would silently over-match and diverge from the engine.
      val expansions = (rootLib.valueSets ++ depLibs.flatMap(_.valueSets))
        .map(vs => vs.id -> measureExpansion(vs.id)).toMap
      val depSources = md.deps.map(d => Paths.read(Paths.cql(d)))
      val parameters = Map("Measurement Period" -> md.measurementPeriod)

      Differential.Case(
        md.library,
        Context.Patient,
        data = Some(new SparkFhirData(spark, md.dataDir.getAbsolutePath)),
        terminology = Some(new SparkTerminology(spark, valueSetDir.getAbsolutePath)),
        refEnv = GroundTruthRunner.RefEnv(
          resourcesByType = resources, expansions = expansions, extraLibrarySources = depSources,
          parameters = parameters),
        link = Some(Differential.LinkSpec(depLibs, md.roots)),
        deviations = md.deviations,
        parameters = parameters)
    })

  /** Every differential fixture, in suite order. Labels carry the realized requirement ids. */
  private val allFixtures: Seq[Entry] = Seq(
    // --- Scalar / Unfiltered (LANG-3VL, LANG-FUNCTION, LANG-LIST, LANG-QUERY, LANG-PARAMETER) ---
    scalar("Logic3VL", "Logic3VL: 3VL truth tables diff clean (LANG-3VL)"),
    scalar("Comparison", "Comparison: = vs ~ and 3VL comparisons diff clean (LANG-EQUIV)",
      // CONF-REF-DEVIATION: the reference's `EquivalentEvaluator` compares strings with a bare
      // `equalsIgnoreCase` and does NO whitespace normalization, so it answers false where the CQL
      // Reference ("all whitespace characters are treated as equivalent") says a tab and a space are
      // equivalent. We follow the SPEC and declare the divergence rather than match an upstream bug.
      // The sibling `RunNotCollapsed`/`NotTrimmed` defines are NOT declared: both sides say false
      // there, which is what pins that the fix normalizes per CHARACTER and not per run.
      Seq(Differential.ValueFor("StringEquivTabIsSpace", SystemColumns.UnfilteredSubject,
        "CQF 4.8.0 EquivalentEvaluator uses equalsIgnoreCase — no whitespace normalization (LANG-EQUIV)"))),
    scalar("Conditionals", "Conditionals: if/case with null-condition-goes-else diff clean (ARCH-CONDITIONAL)"),
    scalar("Nullological", "Nullological: Coalesce/IsNull diff clean"),
    scalar("CoalesceLists", "CoalesceLists: Coalesce over lists gives the first list that is not null, an empty list kept, and a count of it (LANG-LIST-NULL-STATE)"),
    scalar("Arithmetic", "Arithmetic: arithmetic incl. runtime conditions (÷0 → null) diff clean"),
    scalar("Functions", "Functions: user-defined functions inline and diff clean (LANG-FUNCTION)"),
    scalar("TrivialBoolean", "TrivialBoolean: scalar define DAG (ExpressionRef) diffs clean end-to-end"),
    scalar("Parameters", "Parameters: defaulted parameters bind as broadcast scalars and diff clean (LANG-PARAMETER)"),
    scalar("Lists", "Lists: ordered list operators diff clean (LANG-LIST)"),
    scalar("CodeEquality", "CodeEquality: equality, contains and in on System.Code values that differ in display or version, and list membership with nulls, diff clean (LANG-TERMINOLOGY/LANG-LIST)"),
    scalar("ToConceptEdges", "ToConceptEdges: ToConcept of a Code and of a list of Codes, the display and codes of the Concept, a null Code, and a Concept equivalent to a Code that differs only in display, diff clean (LANG-TERMINOLOGY)"),
    scalar("Strings", "Strings: Upper, Lower, Length, StartsWith, EndsWith, Substring and PositionOf on ordinary input, the empty string, null and Unicode edge cases diff clean (LANG-STRING)",
      // CONF-REF-DEVIATION: a Spark string cannot hold half of a character, so a Substring that splits a character
      // outside the Basic Multilingual Plane is null (LANG-RUNTIME-COND). The reference returns the half.
      Seq("SubstringStartSplitsCharacter", "SubstringEndSplitsCharacter").map(d =>
        Differential.ValueFor(d, SystemColumns.UnfilteredSubject,
          "a Spark string cannot hold half of a character, so the Substring is null. The reference returns the half")) ++
      // CONF-REF-DEVIATION: the reference adds the start and the length in 32 bits, so a length near the Integer
      // maximum wraps its end. The CQL Reference says nothing of a wrap, and for any shorter length past the end the
      // reference reads to the end, as the compiler does.
      Seq(Differential.ValueFor("SubstringLengthPastIntegerMaximum", SystemColumns.UnfilteredSubject,
        "CQF 4.8.0 adds the start and the length in 32 bits, so the end wraps and it returns ''. The compiler reads to the end"))),
    scalar("Queries", "Queries: single-source where/return queries diff clean (LANG-QUERY)"),
    scalar("LetQueryInline", "LetQueryInline: correlated singleton-source let-query inlines (body[a:=e]) in Normalize (LANG-QUERY/ARCH-TYPE-ATTR)"),
    scalar("QueryLet", "QueryLet: query `let` clause — iteration-scoped named bindings (source-alias + earlier-let deps) feeding where/return incl. a singleton conditional-return chain (LANG-QUERY-LET)"),
    // NOTE: ConceptResolution is a COMPILE-ONLY (Normalize-stage) fixture — a scalar concept value has no
    // lowering, so it is intentionally NOT in the executable Corpus; its transform is validated by the IR
    // assertion in TransformationCatalogSpec section 5 (LANG-TERMINOLOGY).
    scalar("SingletonSource", "SingletonSource: a single-valued query source binds the scalar (no posexplode/collect_list); a failing where -> null (LANG-QUERY)"),
    scalar("Intervals", "Intervals: interval construction + Allen-relation algebra diff clean (LANG-INTERVAL)"),
    scalar("IntervalUnbounded", "IntervalUnbounded: null interval bound reads as a +/-inf sentinel in the Allen algebra (LANG-INTERVAL)"),
    scalar("DecimalStep", "DecimalStep: Predecessor, Successor and HighBoundary over Decimal apply the 10^-8 step in the 8th decimal place (EXEC-SQL-DECIMAL-STEP)"),
    scalar("IntervalOpenClosed", "IntervalOpenClosed: open bounds normalize to closed via discrete successor/predecessor (LANG-INTERVAL)"),
    scalar("SetUnion", "SetUnion: list union has set semantics (dedup by identity), not UNION ALL (LANG-LIST)"),
    scalar("ListReductionsOverArrays", "ListReductionsOverArrays: exists, Count, First, Last, the indexer, In and singleton from over a null list, null elements, an index out of range, a define's Dates and DateTimes and each row's own list (LANG-LIST)",
      // CONF-REF-DEVIATION: HL7 CQL 1.5.3 Reference, List Operators, Exists: true when the list holds an element that is
      // not null, so a null list and a list of nulls give false, as CQF answers. The array lowering answers a null
      // list null and a list of nulls true. To be fixed on main.
      Seq("ExistsNullList" -> "null", "ExistsOnlyNulls" -> "true", "ExistsPerRow" -> "[true, null]").map { case (d, got) =>
        Differential.ValueFor(d, SystemColumns.UnfilteredSubject, s"the array lowering answers $got, CQF and the CQL " +
          "Reference false for a null list or a list of nulls (List Operators, Exists)", arraysOnly)
      }),
    scalar("AggregateFold", "AggregateFold: query aggregate is a left fold -> Spark aggregate HOF (LANG-QUERY-AGGREGATE)"),
    scalar("AggregateRollout", "AggregateRollout: an aggregate clause that is no running sum, to one value or to a list R union { e } read by Last(R) (CumulativeMedicationDuration rolloutIntervals), with gaps, overlaps, a null duration, null and repeated elements and an empty and a null list, diff clean (LANG-QUERY-AGGREGATE)"),
    scalar("AggregateFunctions", "AggregateFunctions: Sum/Min/Max/Avg/Median/Mode/Variance/StdDev/Product/GeometricMean/AllTrue/AnyTrue ignore nulls, are null over no non-null element, order dates precision-aware and convert quantity units (LANG-AGGREGATE-FUNCTIONS)",
      // CONF-REF-DEVIATION. The CQL Reference defines Product over the non-null elements; the reference's
      // ProductEvaluator returns null as soon as it meets a null element.
      Seq(Differential.ValueFor("ProductIgnoresNulls", SystemColumns.UnfilteredSubject,
        "CQF 4.8.0 ProductEvaluator returns null on a null element; the CQL Reference ignores nulls (Product)")) ++
      // The reference squares a quantity's unit through UCUM, which normalizes to SI base units (`0.0001 'm2'`);
      // the engine keeps the operands' unit (`1.0 'cm2'`), as its quantity Multiply does (`Multiply1CMBy2CM`).
      Seq(Differential.ValueFor("VarianceQuantity", SystemColumns.UnfilteredSubject,
        "CQF reference normalizes the squared unit to SI base (m2); the engine keeps cm2, as quantity Multiply does"))),
    scalar("AggregateEdges", "AggregateEdges: Min and Max of values whose order is uncertain match the reference (LANG-AGGREGATE-FUNCTIONS)"),
    scalar("AggregateProductEdges", "AggregateProductEdges: products wider than a DOUBLE match the reference (LANG-AGGREGATE-FUNCTIONS)"),
    scalar("Quantities", "Quantities: UCUM cross-unit comparison + arithmetic diff clean (LANG-QUANTITY)"),
    scalar("Temporal", "Temporal: precision-aware date comparison + Measurement-Period math diff clean (LANG-INTERVAL)"),
    scalar("TemporalPartialPrecision", "TemporalPartialPrecision: partial-precision DateTime comparison truth table vs a static bound — coarse prefix-equal -> NULL (alignment-moot), equal-precision decided (LANG-INTERVAL)"),
    scalar("UncertainDuration", "UncertainDuration: durations, differences and ages over values coarser than their unit compare as uncertainty intervals diff clean (LANG-INTERVAL-UNCERTAINTY)",
      // CONF-REF-DEVIATION: an uncertain value a define returns is null (DEC-UNCERTAIN-INTEGER); the reference returns
      // the uncertainty interval.
      Seq(Differential.ValueFor("MonthsReturned", SystemColumns.UnfilteredSubject,
        "an uncertain duration a define returns is null; the reference returns its uncertainty interval (DEC-UNCERTAIN-INTEGER)"),
        // CONF-REF-DEVIATION: every value of 522 to 533 is at most 533, so `> 533` is false (CQL Reference, Comparison
        // Operators, Greater, over an uncertainty); CQF 4.8.0 answers null when the interval's high equals the bound.
        Differential.ValueFor("MonthsOver533", SystemColumns.UnfilteredSubject,
          "CQF 4.8.0 answers null for `>` when an uncertainty interval's high equals the bound; every value is at most the bound, so it is false"))),
    scalar("TemporalNamedPrecision","TemporalNamedPrecision: before, after, on or before, on or after, starts, ends, includes and overlaps before or after at a named precision truncate both operands diff clean (LANG-INTERVAL-PRECISION)"),
    scalar("IntervalIsPointType", "IntervalIsPointType: is of an interval tests its point type, so an Interval<Quantity> is no Interval<DateTime> (LANG-CHOICE-MODEL/LANG-INTERVAL)",
      deviations = Seq(Differential.ValueFor("Range Kind", "*", "CQF 4.8.0 answers true for `is Interval<DateTime>` of an Interval<Quantity> (a FHIR Range), so a choice helper takes the Interval<DateTime> arm; HL7 CQL 1.5.3 Reference, Type Operators, Is, types an interval by its point type"))),
    scalar("ChoiceTypes","ChoiceTypes: heterogeneous if/case + as/is over a discriminated struct diff clean (LANG-CHOICE)"),
    scalar("SortDirectionWords", "SortDirectionWords: a sort by the element written asc, ascending, desc or descending, with nulls, diff clean (LANG-QUERY-SORT)"),
    scalar("QueryClauses", "QueryClauses: list set-ops + sort/distinct/aggregate diff clean (LANG-QUERY/LANG-LIST)"),
    scalar("MultiSource", "MultiSource: multi-source Cartesian queries + tuple encoding diff clean (LANG-QUERY-MULTISOURCE)"),
    scalar("MultiSourceSingleValue", "MultiSourceSingleValue: a query whose sources are all single values is one value, null when any source is null, with lets, where and return, diff clean (LANG-QUERY-MULTISOURCE)",
      // The array lowering maps each single-value source as an array, so its statement fails analysis.
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "DATATYPE_MISMATCH",
        "the array lowering reads a single-value source of a multi-source query as an array"))),
    // Operators the larger example measures use.
    scalar("IntervalNullBound", "IntervalNullBound: start and end of an interval with a null bound, and comparisons with them, diff clean (LANG-INTERVAL)",
      // CONF-REF-DEVIATION: the CQL Reference makes a closed null bound the point type's minimum or maximum value,
      // and the reference returns it. The array lowering returns null; the relational lowering returns the value.
      Seq("StartOfOpenEndedDates", "EndOfOpenEndedIntegers", "DaysFromUnboundedStart").map(d =>
        Differential.ValueFor(d, SystemColumns.UnfilteredSubject,
          "a closed null bound is returned as null, not the point type's minimum or maximum (LANG-INTERVAL)", arraysOnly))),
    scalar("DecimalDivision", "DecimalDivision: decimal division to eight places diff clean (LANG-3VL)",
      // CONF-REF-DEVIATION: the compiler rounds a quotient to 8 places; the reference floors. The CQL spec names no
      // rounding mode (Arithmetic Operators, Divide), so the 8th place can differ by 1.
      Seq("TwoThirds", "IntegersDivided", "DecimalsDivided").map(d =>
        Differential.ValueFor(d, SystemColumns.UnfilteredSubject,
          "the quotient is rounded to 8 places; CQF 4.8.0 floors it; the CQL spec names no rounding mode (Divide)"))),
    scalar("SingleValueQuery", "SingleValueQuery: a query over a single value returns one value of its return type diff clean (LANG-QUERY)"),
    scalar("DateTimeOffsetReturned", "DateTimeOffsetReturned: a date-time computed from an offset-less parameter is returned with the evaluation offset (LANG-DATETIME-OFFSET)"),
    scalar("QuantitySelectorUnit", "QuantitySelectorUnit: date-time arithmetic with a selector-built quantity of a literal unit inside a query diff clean (LANG-QUANTITY)"),
    scalar("ConvertQuantity", "ConvertQuantity: convert of a quantity to a commensurable unit, null for a null quantity, diff clean (LANG-QUANTITY)"),
    scalar("ConvertCalendarLiterals", "ConvertCalendarLiterals: a conversion from a calendar keyword is null, as CQF's UCUM service rejects the name; a calendar target is written as its UCUM symbol (LANG-QUANTITY)"),
    scalar("QuantityEquivalence", "QuantityEquivalence: equivalence of quantities in a common unit, never null, and time-valued units by the CQL rules for durations, with units known statically and per row, diff clean (LANG-QUANTITY/LANG-EQUIV)"),
    scalar("DurationOrdering", "DurationOrdering: an ordering of quantities in time-valued units of one magnitude compares them by count, diff clean (LANG-QUANTITY)"),
    scalar("QuantityArithmeticEdges", "QuantityArithmeticEdges: negation, absolute value, steps, mod and div of quantities, and a number as a quantity, with nulls and units known per row, diff clean (LANG-QUANTITY)",
      // CONF-REF-DEVIATION: the array lowering gives a null quantity's negation and absolute value, and a quantity
      // divided by a null Integer, as a quantity with no value, and the negation and absolute value of a quantity whose
      // unit is known per row in unit '1'. The reference gives null and keeps the unit.
      Seq("NegateNull", "AbsNull", "QuantityDividedByNullInteger").map(d => Differential.ValueFor(d, "*",
        "a null quantity's arithmetic is a quantity with no value, not null (LANG-QUANTITY)", arraysOnly)) ++
        Seq("NegateRowUnit", "AbsRowUnit").map(d => Differential.ValueFor(d, "*",
          "the negation or absolute value of a quantity whose unit is known per row loses its unit (LANG-QUANTITY)",
          arraysOnly))),
    scalar("UnionEquality", "UnionEquality: union removes duplicate Codes by code, system, version and display, quantities equal in a common unit, and tuples with a null or an empty list, diff clean (LANG-TERMINOLOGY/LANG-QUANTITY/LANG-LIST)",
      // CONF-REF-DEVIATION: the array lowering distincts by struct equality (array_distinct). It keeps 1 'g' and 1000 'mg'
      // apart, where quantities equal in a common unit are one (LANG-QUANTITY).
      Seq(Differential.ValueFor("Quantities Converted", "*",
        "the array lowering distincts quantities by their struct, so 1 'g' and 1000 'mg' are two values (LANG-QUANTITY)", arraysOnly))
      ++ Seq(Differential.ValueFor("Empty Versus Empty", "*",
        "CONF-REF-DEVIATION: CQL Reference, List Operators, Equal: lists are equal when they have the same elements in the same " +
        "order, so {} = {}. Tuple equality is true when every element is equal, and Distinct and Union remove duplicates by " +
        "equality, so the two tuples are one value (count 1). CQF 4.8.0 keeps both (count 2)"))),
    scalar("RatioEdges", "RatioEdges: Ratio equality and equivalence with a null ratio, a unit scaled between the parts, and ratios in a list read per row (LANG-QUANTITY/LANG-3VL)",
      // CONF-REF-DEVIATION: the array lowering compares a Ratio's parts as structs, so 1 'm' and 100 'cm' differ. The
      // relational lowering compares the parts as quantities, which convert their units (LANG-QUANTITY).
      Seq(Differential.ValueFor("Scaled Unit Equal", "*",
        "the array lowering compares ratio parts as structs, so a unit scaled between the parts is not converted (LANG-QUANTITY)",
        arraysOnly))),
    scalar("IntervalIntersect", "IntervalIntersect: the overlap of two intervals, null when apart or null, diff clean (LANG-INTERVAL)"),
    scalar("StringConcatenate", "StringConcatenate: `+` and `&` on strings, null operands included, diff clean (LANG-STRING)"),
    scalar("SplitLastPart", "SplitLastPart: Last of a Split at a single character, a word and an overlapping separator, per row, as a literal and null, diff clean (LANG-STRING, EMIT-SQL-NO-REGEX)"),
    scalar("DurationBetween", "DurationBetween: whole-unit duration between dates and date-times, and of an interval, diff clean (LANG-INTERVAL)"),
    scalar("DateTimeComponent", "DateTimeComponent: each component of a date, a date-time and a time, null when less precise or null, diff clean (LANG-DATETIME-COMPONENT)"),
    scalar("TemporalBoundaryEdges", "TemporalBoundaryEdges: boundaries, precision and steps of temporal values read per row and null, the extreme values, and a date-time with null components, diff clean (LANG-DATETIME-COMPONENT, LANG-INTERVAL, LANG-3VL)"),
    scalar("Collapse", "Collapse: overlapping and meeting intervals merge, nulls dropped, diff clean (LANG-INTERVAL)",
      // CONF-REF-DEVIATION: the reference returns a closed null bound as the point type's minimum or maximum value;
      // the array lowering keeps the null bound, the relational one returns the value.
      Seq("CollapseUnboundedHigh", "CollapseUnboundedLow").map(d =>
        Differential.ValueFor(d, SystemColumns.UnfilteredSubject,
          "a merged interval keeps its null bound, not the point type's minimum or maximum (LANG-INTERVAL)", arraysOnly))),
    scalar("Flatten", "Flatten: a list of lists becomes one list in order diff clean (LANG-LIST)"),
    scalar("IntervalContainsPoint", "IntervalContainsPoint: an interval contains or includes a point, open ends and null honored, diff clean (LANG-INTERVAL)"),
    scalar("FunctionOverloads", "FunctionOverloads: a call resolves to the overload whose operand types match diff clean (LANG-FUNCTION)"),
    scalar("DateTimeOffsetPrecision", "DateTimeOffsetPrecision: date-times in different offsets compare by instant, diff clean (LANG-DATETIME-OFFSET)",
      deviations = Seq(
        Differential.ValueFor("Before Day Across Offsets", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Same Day Across Offsets", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Same Day Same Local Date", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Same Or After Day Across Offsets", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Same Month Across Offsets", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Same Year Across Offsets", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Year Value Same Year", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Day Value Same Day", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Date From West", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Date From East", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Day From West", "*", ownCalendar, arraysOnly),
        Differential.ValueFor("Hour From West", "*", ownCalendar, arraysOnly))),
    scalar("DateTimeEvaluationOffset", "DateTimeEvaluationOffset: at an evaluation offset of +05:30, a date-time with no offset takes it and a result reads with it, diff clean (LANG-EVALUATION-OFFSET)",
      deviations = Seq(
        Differential.ValueFor("Day Value Before Fine", "*", atUtcOnly, arraysOnly),
        Differential.ValueFor("Day Value Equal Fine", "*", atUtcOnly, arraysOnly),
        Differential.ValueFor("Minutes Between No Offset And UTC", "*", atUtcOnly, arraysOnly),
        Differential.ValueFor("No Offset Before", "*", atUtcOnly, arraysOnly),
        Differential.ValueFor("No Offset Equals Its Instant", "*", atUtcOnly, arraysOnly),
        Differential.ValueFor("Parsed No Offset Equal", "*", atUtcOnly, arraysOnly),
        Differential.ValueFor("Returned Interval", "*", atUtcOnly, arraysOnly),
        Differential.ValueFor("Returned With Offset", "*", atUtcOnly, arraysOnly))),
    scalar("DateArithmeticPrecision", "DateArithmeticPrecision: month-end and leap-day clamping, and units finer than the value's precision, diff clean (LANG-INTERVAL)"),

    // --- FHIR Patient (DATA-RETRIEVER, LANG-TERMINOLOGY, LANG-QUERY, DATA-LIST-ENCODING) ---
    fhir("FhirRetrieve", withTerminology = false, "FhirRetrieve: exists [Condition] per patient diffs clean"),
    fhir("FhirSubsetShape", withTerminology = false,
      "FhirSubsetShape: views returning a subset of FHIR R4 diff clean; choice dispatch reads only the slots they hold (DATA-MODEL-SUBSET)",
      shapes = Map(
        "Patient" -> "struct<id:string,gender:string,birthDate:string>",
        "Observation" -> ("struct<id:string,status:string,subject:struct<reference:string>," +
          "valueQuantity:struct<value:double,unit:string,system:string,code:string>,valueString:string>")),
      // DATA-SUBJECT-KEY, BIND-PREFILTER: each view returns its patient_id, so no key is derived from a reference
      // or from `id`; the Patient dates cover the birth date, so the coarse filter keeps every patient the refine
      // step can keep.
      access = Map(
        "Observation" -> Seq("patient_id" -> "substring_index(resource.subject.reference, '/', -1)"),
        "Patient" -> Seq("patient_id" -> "resource.id", "min_date" -> "to_date(resource.birthDate)",
          "max_date" -> "to_date(resource.birthDate)"))),
    fhir("FhirHelpersFromContent", withTerminology = false, "FhirHelpersFromContent: an included FHIRHelpers resolves from the corpus beside the fixture, and its conversion diffs clean (LANG-FHIRHELPERS-FROM-CONTENT)"),
    fhir("FhirValueSet", withTerminology = true, "FhirValueSet: value-set-filtered retrieve diffs clean (LANG-TERMINOLOGY)"),
    fhir("FhirValueSetQuery", withTerminology = true, "FhirValueSetQuery: value-set-filtered retrieve as a general query source diffs clean (LANG-TERMINOLOGY/LANG-QUERY)"),
    fhir("FhirValueSetWhere", withTerminology = true, "FhirValueSetWhere: membership where conjunct + terminology pushdown self-diff clean (ARCH-PUSHDOWN/LANG-TERMINOLOGY)"),
    fhir("FhirTemporalWhere", withTerminology = false, "FhirTemporalWhere: precision-aware temporal where over a FHIR retrieve date diffs clean (LANG-INTERVAL)"),
    fhir("FhirNumerator", withTerminology = true, "FhirNumerator: combined value-set + date pushdown on one retrieve self-diffs clean (ARCH-PUSHDOWN)"),
    fhir("FhirWhere", withTerminology = false, "FhirWhere: where on a FHIR retrieve diffs clean (LANG-QUERY)"),
    fhir("FhirVsFunction", withTerminology = true, "FhirVsFunction: value set passed into a function carries through inlining (LANG-FUNCTION-TERMINOLOGY)"),
    fhir("FhirReturnList", withTerminology = false, "FhirReturnList: per-subject ordered return list diffs clean (DATA-LIST-ENCODING)"),
    fhir("FhirListWholeListOp", withTerminology = false, "FhirListWholeListOp: list define consumed by whole-list ops (in/Count) boxes back identically (DATA-LIST-ENCODING/DATA-DEFINE-DF)"),
    fhir("FhirResourceExport", withTerminology = false, "FhirResourceExport: raw-resource result exports by its type and id and diffs clean (DATA-EXPORT)"),
    fhir("FhirBareRetrieveList", withTerminology = false, "FhirBareRetrieveList: a bare unfiltered-retrieve define realizes as a Relation view and diffs clean (DATA-DEFINE-DF/DATA-SKIP-UNFILTERED)"),
    fhir("FhirListDefineConsumed", withTerminology = false, "FhirListDefineConsumed: a bare-retrieve list define consumed as a Relation source folds the where per-consumer and diffs clean (DATA-SKIP-UNFILTERED/DATA-DEFINE-DF)"),
    fhir("FhirListDefineVsFilter", withTerminology = true, "FhirListDefineVsFilter: value-set membership folds per-consumer over a Relation define source (ARCH-PUSHDOWN/LANG-TERMINOLOGY/DATA-SKIP-UNFILTERED)"),
    fhir("FhirExistsCompound", withTerminology = true, "FhirExistsCompound: a compound where with a membership conjunct inside exists lowers via the general path and self-diffs clean (ARCH-PUSHDOWN/LANG-TERMINOLOGY)"),
    fhir("FhirDisjunctiveMembership", withTerminology = true, "FhirDisjunctiveMembership: a value-set membership BURIED in an `or` (not a top-level conjunct) is lifted to a per-row boolean flag column and referenced by the residual predicate — the `reasonCode in \"VS\" or …` shape and the SQL-backend InValueSet blocker (EXEC-SELFDIFF/LANG-TERMINOLOGY)"),
    fhir("FhirRetrieveRelation", withTerminology = true, "FhirRetrieveRelation: each retrieve reads the relation bound to its call site, the map's entry over the rule (BIND-RELATION/BIND-CALL-SITE)"),
    fhir("FhirRetrieveParameters", withTerminology = false, "FhirRetrieveParameters: a retrieve's request carries the constant parameters its define uses, read before parameters are inlined (BIND-RETRIEVE-REQUEST)"),
    fhir("FhirTerminologyLayers", withTerminology = true, "FhirTerminologyLayers: a value set is read from the first terminology relation that holds it (BIND-CALL-SITE/CLIENT-RESOLVER-OVERLAY)"),
    fhir("FhirValueSetVersion", withTerminology = true, "FhirValueSetVersion: a declaration that pins a version reads only that version's codes (LANG-VALUESET-VERSION)"),
    fhir("FhirDatePushdown", withTerminology = false, "FhirDatePushdown: date-range pushdown over a FHIR date-typed property (ToDate) folds at Date precision and self-diffs clean (ARCH-PUSHDOWN/LANG-INTERVAL)"),
    fhir("FhirDateArithmetic", withTerminology = false, "FhirDateArithmetic: minimal isolation of a measure's temporal-arithmetic tower (birthDate + years / end-of-interval boundary) — the make_interval/date_format tower diffs clean (LANG-INTERVAL/ARCH-TEMPORAL-CSE)"),
    fhir("FhirPeriodWhere", withTerminology = false, "FhirPeriodWhere: a FHIR Period property in a temporal where (ToInterval -> Allen during) diffs clean (LANG-INTERVAL)"),
    fhir("Relationships", withTerminology = false, "Relationships: with/without semi-/anti-joins over retrieves diff clean (LANG-QUERY-WITH)"),
    fhir("FhirMultiSource", withTerminology = false, "FhirMultiSource: multi-source FHIR + correlated where/such-that + with/without lists diff clean (LANG-QUERY-MULTISOURCE)"),
    fhir("FhirRelationClauses", withTerminology = false, "FhirRelationClauses: sort + aggregate over Relation lists diff clean (LANG-QUERY-SORT/-AGGREGATE)"),
    fhir("FhirConditional", withTerminology = false, "FhirConditional: if/case over different-source retrieve branches diff clean (ARCH-CONDITIONAL)"),
    fhir("FhirConditionalUnion", withTerminology = false, "FhirConditionalUnion: list-valued if/case lowers to a relation UNION (no collect_list/posexplode) and diffs clean vs the boxed self + Java reference (ARCH-COND-UNION)"),
    fhir("FhirNullableList", withTerminology = false, "FhirNullableList: list-valued if with a NULL else branch keeps the null/empty/non-empty tri-state via the per-subject nullity sidecar (no collect to subject grain) and diffs clean vs the boxed self + Java reference (ARCH-LIST-NULL-SIDECAR/LANG-LIST-NULL-STATE)"),
    fhir("FhirAggregateMostRecent", withTerminology = false, "FhirAggregateMostRecent: Max over the date-times a query over a retrieve returns, inline and through a list define; a patient with none is null (LANG-AGGREGATE-FUNCTIONS)"),
    fhir("FhirListCount", withTerminology = false, "FhirListCount: a grain-first list define consumed by Count is reduced at SUBJECT GRAIN (countDistinct, no collect_list box) and diffs clean vs the Java reference (ARCH-RELATION-REDUCE)"),
    fhir("FhirConditionalUnionHet", withTerminology = false, "FhirConditionalUnionHet: HETEROGENEOUS list-valued if/case unions into a Choice-tagged relation (no boxing) and diffs clean vs the Java reference (ARCH-COND-UNION Phase B)"),
    fhir("FhirChoiceRetrieve", withTerminology = false, "FhirChoiceRetrieve: FHIR value[x] choice projection/test (as/is) diff clean (LANG-CHOICE)"),
    fhir("FhirChoiceGate", withTerminology = false, "FhirChoiceGate: as/is over a MONOMORPHIC FHIR element is navigation/presence-test, not value[x] slot projection (LANG-CHOICE-MODEL)"),
    fhir("FhirChoiceUnionResources", withTerminology = false, "FhirChoiceUnionResources: union of two DIFFERENT resource types ([Encounter] union [Condition]) aligns whole resource bodies into one Choice-tagged relation and diffs clean vs the Java reference (LANG-CHOICE-RESOURCE)"),
    fhir("FhirChoiceConditionalResources", withTerminology = false, "FhirChoiceConditionalResources: list-valued if/case over different resource-type branches (Encounter vs Condition) unions into a Choice-tagged relation and diffs clean vs the Java reference (LANG-CHOICE-RESOURCE/ARCH-COND-UNION)"),
    fhir("FhirChoiceResourcePrimitive", withTerminology = false, "FhirChoiceResourcePrimitive: list-valued if mixing a resource body with a primitive/tuple (Choice<Encounter,Integer|String|Tuple>) aligns a deep resource schema against a flat scalar and diffs clean vs the Java reference (LANG-CHOICE-RESOURCE)"),
    fhir("FhirChoiceUnionLabsMeds", withTerminology = false, "FhirChoiceUnionLabsMeds: union/conditional over a second resource-type pair (Observation/MedicationRequest) diffs clean vs the Java reference (LANG-CHOICE-RESOURCE)"),
    fhir("FhirChoiceUnionNav", withTerminology = false, "FhirChoiceUnionNav: PERF/plan-shape reproducer — NAVIGATING a field on a heterogeneous resource union (( [Observation] union [MedicationRequest] ) I where I.status) forces per-arm dispatch over the full-resource discriminated Choice struct (LANG-CHOICE-RESOURCE)"),
    fhir("FhirHetUnionValueX", withTerminology = false, "FhirHetUnionValueX: an INLINE heterogeneous union query source navigating a value[x] on ONLY ONE arm + a plain field on the other, Coalesced — exercises aliasedSource.hetUnionAlias (demand-pruned discriminated struct) + rewriteHetUnionNav (per-member value[x]/field dispatch); the Coalesce of a performed and an authored interval across the arms (LANG-CHOICE-RESOURCE)"),
    fhir("FhirDisjunctiveTemporalExists", withTerminology = false, "FhirDisjunctiveTemporalExists: a boolean define ORing several correlated temporal exists — the six-arm exclusion plan shape whose final barrier localCheckpoint once OOMed the server. Each exists stages as its own barrier leaf (FrameLowering.presenceRef); inspect with -Dcqldatabricks.barrierTrace"),
    fhir("FhirReferenceFollow", withTerminology = false, "FhirReferenceFollow: a `with [Medication] M such that M.id = <ref>` reference-follow join over a CONTEXT-LESS resource — correlates on the reference id, not the patient subject (LANG-REFERENCE-FOLLOW); a medication-reference arm isolated"),
    fhir("FhirReferenceFollowValue", withTerminology = false, "FhirReferenceFollowValue: a `singleton from ([Encounter] E where E.id = <ref>)` read for its VALUE (a followed resource's field navigated in a return/where) lowers as a correlated projecting LEFT JOIN — the value cousin of the with-join; an `encounterFor().class.code` shape isolated to a plain-field follow (LANG-REFERENCE-FOLLOW)"),
    fhir("FhirScalarDefInWhere", withTerminology = false, "FhirScalarDefInWhere: a RELATION query whose `where` references a per-subject SCALAR sibling define (`where \"ObsCount\" >= 2`) LEFT-joins that define's per-subject view and resolves the reference to its value column — the `… same day as \"Most Recent Day\"` shape (LANG-QUERY-WHERE over a define DAG)"),
    fhir("FhirFluentSingletonQuery", withTerminology = false, "FhirFluentSingletonQuery: a fluent function whose SINGLETON-resource param body is a QUERY, called on an outer query alias — the inner query's source is an AliasRef to the outer singleton alias; combined's scope-aware `typeOf` augmentation types it as a singleton source (not a list `transform`), a medication-request period helper's shape (LANG-CHOICE-MODEL)"),
    fhir("FhirCorrelatedScalarQuery", withTerminology = false, "FhirCorrelatedScalarQuery: a query correlated with an outer alias, used as one value through First or Count, over a define or a retrieve, diff clean (LANG-QUERY)"),
    fhir("FhirQueryOverCorrelatedQuery", withTerminology = false, "FhirQueryOverCorrelatedQuery: a query whose source is a query correlated with an outer alias diff clean (LANG-QUERY)"),
    fhir("FhirValueSetInCorrelatedValue", withTerminology = true, "FhirValueSetInCorrelatedValue: a value-set membership inside a correlated query used as one value diff clean (LANG-TERMINOLOGY/EMIT-SQL-CORRELATED-ARRAY)"),
    fhir("FhirDateTimeOffsetNoMillis", withTerminology = false, "FhirDateTimeOffsetNoMillis: a FHIR dateTime with an offset and no milliseconds reads at its own precision, diff clean (LANG-INTERVAL)"),
    fhir("FhirDateTimeOffsetData", withTerminology = false, "FhirDateTimeOffsetData: FHIR dateTime values with non-UTC offsets compare by instant, diff clean (LANG-DATETIME-OFFSET)",
      deviations = Seq(
        // CONF-REF-DEVIATION: HL7 CQL 1.5.3 Reference, Comparison Operators, Equal: seconds and milliseconds are one
        // precision, compared as a decimal. The reference answers null for a value to the second against one to the
        // millisecond with equal seconds. The relational lowering answers true, as the Reference says.
        Differential.ValueFor("Starts At 04:30 UTC", "p9", "seconds and milliseconds compare as one precision (HL7 CQL "
          + "1.5.3 Reference, Comparison Operators, Equal), so a start at 04:30:00 equals 04:30:00.000",
          relationalOnly),
        Differential.ValueFor("Start Dates", "p9", "a date-time read from data is normalized to the evaluation offset "
          + "(LANG-DATETIME-OFFSET), so `date from` reads the normalized date. The reference reads the value's own "
          + "calendar date. Each differs only for a value whose offset moves it across midnight.", arraysOnly),
        Differential.ValueFor("Starts Same Day As July 1", "p9", "`same day as` compares the normalized dates "
          + "(LANG-DATETIME-OFFSET). The reference compares each value's own calendar date below hour precision.", arraysOnly))),
    fhir("FhirSortKeyThis", withTerminology = false, "FhirSortKeyThis: a sort key that calls a fluent function on $this, and a sort by $this, diff clean (LANG-QUERY-SORT)"),
    fhir("FhirSortKeyReadsPatient", withTerminology = false, "FhirSortKeyReadsPatient: a sort key that reads the Patient diff clean (LANG-QUERY-SORT)"),
    fhir("FhirDeepNavigation", withTerminology = false, "FhirDeepNavigation: navigation the old depth cap dropped — a value in an extension nested inside a resource extension, a dose bound five levels down, and a read through the Identifier.assigner cut (DATA-MODEL-SCHEMA/DATA-MODEL-CUTS)"),
    fhir("FhirNestedChoiceValue", withTerminology = false, "FhirNestedChoiceValue: a value[x] choice reached through a `let`/nav CHAIN (`comp.value as Quantity` where `comp` = `singleton from R.component`) has no alias root — rewriteNestedChoiceValueX resolves the base type via the query scope and dispatches to the `valueQuantity` slot; the nested-value[x] shape of a medication-request period helper (LANG-CHOICE-MODEL)"),
    fhir("GuideWalkthrough", withTerminology = true, "GuideWalkthrough: the worked example of the CQL to SQL guide, one define per step of the transform (ARCH-PLAN-DAG)"),
    fhir("FhirComponentValueAsQuantity", withTerminology = false, "FhirComponentValueAsQuantity: a component's value `as Quantity` under the FHIR model, returned whole and compared with a System Quantity (LANG-CHOICE-MODEL/LANG-QUANTITY)"),
    fhir("FhirNestedQuantityValue", withTerminology = false, "FhirNestedQuantityValue: `( comp.value as Quantity ).value` (comp a let off R.component) — scope-aware body typing + `.value` reading a System.Quantity's numeric FIELD + `as Quantity` normalizing an already-quantity slot to {value,unit}; a medication-request period helper's `dose.value`/`quantity.value` shape (LANG-CHOICE-MODEL/LANG-QUANTITY)"),
    fhir("FhirCorrelatedExistsDisjunction", withTerminology = false, "FhirCorrelatedExistsDisjunction: a correlated `exists` in a DISJUNCTIVE where whose inner where repeats a value[x] Case referencing the inner alias; the outer CSE/hoist must not cross into the exists's alias scope (LANG-QUERY-WHERE)"),
    fhir("FhirPartialPrecision", withTerminology = false, "FhirPartialPrecision: a PARTIAL FHIR date compares at its own per-row precision; year vs day dates flip membership by the window's precision (LANG-INTERVAL)"),
    fhir("FhirFluentOverloads", withTerminology = false, "FhirFluentOverloads: fluent overloads by operand type, one calling another of the same name and arity, resolve by signature diff clean (LANG-FUNCTION)"),
    fhir("FhirLetInAggregate", withTerminology = false, "FhirLetInAggregate: a let in a query over a retrieve inside an aggregate diff clean (LANG-QUERY-LET)"),
    fhir("FhirRetrieveInRelationship", withTerminology = false, "FhirRetrieveInRelationship: a fluent function whose body runs a retrieve, called in a such that, diff clean (LANG-QUERY)"),
    fhir("FhirSingleValueSource", withTerminology = false, "FhirSingleValueSource: a query over First or Last of a retrieve, with and without a relationship, diff clean (LANG-QUERY)"),
    fhir("FhirNestedOuterAlias", withTerminology = false, "FhirNestedOuterAlias: an outer alias read two query levels down diff clean (LANG-QUERY)"),
    fhir("FhirSortKeyFunctionReadsPatient", withTerminology = false, "FhirSortKeyFunctionReadsPatient: a sort key calling a fluent function that reads Patient diff clean (LANG-QUERY-SORT)"),
    fhir("FhirInAtPrecisionFunction", withTerminology = false, "FhirInAtPrecisionFunction: a point during day of an interval a function returns diff clean (LANG-INTERVAL-PRECISION)"),
    fhir("FhirCodeAsValue", withTerminology = false, "FhirCodeAsValue: a code declaration returned as a value diff clean (LANG-TERMINOLOGY)"),
    fhir("FhirTemporalDynamic", withTerminology = false, "FhirTemporalDynamic: TWO runtime operands (Condition.recordedDate during Encounter.period) — precision-aware comparison with no static bound diffs clean vs the Java reference (LANG-INTERVAL)"),
    // --- QICore (`data/qicore/`) ---
    qicore("FhirProfileOnlyRetrieve", "FhirProfileOnlyRetrieve: a profile-only retrieve keeps the resources that claim the profile or claim none, and drops one that claims only another (LANG-RETRIEVE-PROFILE)"),
    qicore("FhirNegationRationale", "FhirNegationRationale: a procedure not done, with a reason in a value set and a QI-Core recorded time in the period (LANG-RETRIEVE-PROFILE/LANG-TERMINOLOGY)"),
    qicore("FhirUnionConceptEquality", "FhirUnionConceptEquality: union removes duplicate Concepts by equality, a Concept's coding display and the order of its codes, diff clean (LANG-TERMINOLOGY/LANG-LIST)", dir = qicoreUnionDataDir),
    qicore("FhirChoiceArgument", "FhirChoiceArgument: a FHIR choice element passed to a function whose parameter is a choice diff clean (LANG-CHOICE)"),
    qicore("FhirPeriodOpenBound", "FhirPeriodOpenBound: start of, end of and point comparisons on a Period with only an end, only a start, or none diff clean (LANG-INTERVAL)",
      // CONF-REF-DEVIATION: the end of a Period with no end is a closed null high, the maximum DateTime by the CQL
      // Reference, which the reference returns. The array lowering returns null; the relational lowering the value.
      deviations = Seq(Differential.ValueFor("Only Start End", "pb1",
        "a closed null bound is returned as null, not the maximum DateTime (LANG-INTERVAL)", arraysOnly))),
    qicore("FhirPeriodGivenBound", "FhirPeriodGivenBound: low and high of an interval as given, a Period's missing end null, and start of, end of and the comparisons by the bounds as they count, diff clean (LANG-INTERVAL)",
      // CONF-REF-DEVIATION: pb1's interval with two null closed bounds is null in CQF and the relational lowering. The
      // array lowering keeps it with null bounds and reads it as unbounded. The end of a Period with no end is the
      // maximum DateTime, which the reference returns and the array lowering returns as null.
      deviations = Seq("Both Null", "Both Null Contains").map(d => Differential.ValueFor(d, "pb1", "the array lowering keeps an interval of two null bounds, where CQF 4.8.0 and the relational lowering give null (LANG-INTERVAL)", arraysOnly)) ++
        Seq("Only Start End", "Only Start Period", "Stored End", "Day During Only End", "Only End Overlaps 2025").map(d =>
          Differential.ValueFor(d, "pb1", "a closed null bound is returned as null, not the maximum DateTime, and an " +
            "open null bound is read as unbounded, not unknown (LANG-INTERVAL)", arraysOnly))),
    qicore("FhirOpenPeriodEnd", "FhirOpenPeriodEnd: end of and a duration on a span from a Period with a start and no end (LANG-INTERVAL)",
      // CONF-REF-DEVIATION: the span's end is a closed null high, the maximum DateTime by the CQL Reference (Interval
      // Operators, End). The array lowering returns it as null, so the duration is null; the relational one does not.
      deviations = Seq(Differential.ValueFor("Span Over Ten Years", "op1",
        "a closed null bound is returned as null, not the maximum DateTime (LANG-INTERVAL)", arraysOnly)),
      dir = qicoreShapesDataDir),
    qicore("FhirUnknownStartCollapse", "FhirUnknownStartCollapse: collapse of spans from Periods, one with an end and no start that overlaps another (EVAL-COLLAPSE-ISLANDS)",
      // CONF-REF-DEVIATION: a Period with no start is an open null low, unknown (FHIRHelpers ToInterval), so whether it
      // overlaps is unknown and collapse keeps it apart (Interval Operators, Overlaps). The array lowering reads an
      // open null bound as unbounded, as it reads a closed one, and merges it.
      deviations = Seq(Differential.ValueFor("Merged Span Count", "us2",
        "an open null bound is read as unbounded, not unknown, so collapse merges it (LANG-INTERVAL)", arraysOnly)),
      dir = qicoreShapesDataDir),
    qicore("FhirCodeConceptTilde", "FhirCodeConceptTilde: a CodeableConcept ~ a Code in a query over a list of codes (LANG-EQUIV)",
      dir = qicoreShapesDataDir),
    qicore("FhirNestedChoiceDose", "FhirNestedChoiceDose: a dose[x] choice read through lets and cast to each of its types diff clean (LANG-CHOICE-MODEL)"),
    qicore("FhirDayPrecisionDuring", "FhirDayPrecisionDuring: `during day of` admits a visit (and a visit's start, a point) on a boundary day outside the window's time of day; plain `during` does not (LANG-INTERVAL-PRECISION)"),
    qicore("FhirChoiceValueOffDefine", "FhirChoiceValueOffDefine: `is T`, `is null` and `as T` on the value[x] of a define holding one resource dispatch to the typed slots; an absent value is a null quantity (LANG-CHOICE-MODEL)",
      // CONF-REF-DEVIATION: v4's and q3's results have no value. The CQL spec says `null is T` is false ("the
      // expression null is Integer returns false", CQL Reference, Types Operators, "Is"); the reference answers null.
      deviations = for (d <- Seq("Result Is Quantity", "Result Is String"); subject <- Seq("v4", "q3"))
        yield Differential.ValueFor(d, subject,
          "CQF 4.8.0 answers null for `is` on a null value; the CQL spec says false (Types Operators, Is)")),
    qicore("FhirSubjectReferenceFields", "FhirSubjectReferenceFields: Coverage keys by `beneficiary` and Immunization by `patient` in the Patient context; a list of Concepts renders alike on both sides (DATA-SUBJECT-KEY)"),
    qicore("FhirAgeIntervalBoundaries", "FhirAgeIntervalBoundaries: an age-coded onset is birthDate + the age, with the unit read from the data, and lands on the period boundaries (LANG-CHOICE-MODEL/LANG-QUANTITY)",
      deviations = Seq(
        Differential.ValueFor("Onset Spans", "a5", noBirthDateSpan, arraysOnly),
        Differential.ValueFor("Onset Overlaps Period", "a5",
          "Follows from the `Onset Spans` a5 deviation: we read the null bounds of the kept struct as unbounded, "
            + "so it overlaps the period; the reference has no interval at all, so it does not.", arraysOnly))),
    qicore("FhirChoiceIntervalBounds", "FhirChoiceIntervalBounds: `low` and `high` read off an uncast choice element in an `if` type-test chain come from the member present diff clean (LANG-CHOICE)",
      // CONF-REF-DEVIATION: CQF 4.8.0 answers `is Interval<T>` true for an interval of any point type. The CQL spec
      // says `is` is true only when the value is of the type (Types Operators, Is), so a Range's interval is not an
      // Interval<DateTime> and a Period's is not an Interval<Quantity>. The reference then takes the Interval<Quantity>
      // arm for ab4's Period, and its span is null.
      deviations = {
        val reason = "CQF 4.8.0 answers `is Interval<T>` true for an interval of any point type; the CQL spec says " +
          "`is` is true only when the value is of the type (Types Operators, Is)"
        Seq(Differential.ValueFor("Abatement Is Interval Of DateTime", "ab3", reason)) ++
          Seq("Abatement Is Interval Of Quantity", "Abatement Spans", "Either Abatement Spans", "Abatement Ends In Period")
            .map(d => Differential.ValueFor(d, "ab4", reason))
      }),
    qicore("FhirChoiceArgumentWide", "FhirChoiceArgumentWide: a choice element passed to a function whose parameter is a choice of date-times and quantities, tested with is, as and is null, passed on and returned whole, diff clean (LANG-CHOICE)",
      deviations = Seq("Onset Spans", "Onset Spans Passed On").map(d => Differential.ValueFor(d, "a5", noBirthDateSpan, arraysOnly)) ++
        // CONF-REF-DEVIATION: ab2 to ab4 and cm1 to cm3 have no onset. The CQL spec says `null is T` is false (Types
        // Operators, Is); the reference answers null.
        Seq("ab2", "ab3", "ab4", "cm1", "cm2", "cm3").map(s => Differential.ValueFor("Onset Returned Whole Is Quantity", s,
          "CQF 4.8.0 answers null for `is` on a null value; the CQL spec says false (Types Operators, Is)"))),
    qicore("FhirChoiceCaseDispatch", "FhirChoiceCaseDispatch: a case dispatch on a choice parameter reads low and high off the uncast choice, and a singleton query binds its interval, diff clean (LANG-CHOICE)",
      deviations = Seq(Differential.ValueFor("Onset Spans", "a5", noBirthDateSpan, arraysOnly))),
    qicore("FhirPartialBirthDate", "FhirPartialBirthDate: an age and a duration from a birth date known to the year or month diff clean (LANG-INTERVAL-UNCERTAINTY)"),
    qicore("FhirRaceEthnicity","FhirRaceEthnicity: QI-Core race and ethnicity read their sub-extensions' typed values diff clean (DATA-MODEL-SCHEMA, BUILD-MODEL-EXTENSIONS)"),
    qicore("FhirValueSetInRelationship","FhirValueSetInRelationship: value-set membership on a with or without source, for a coded value and an extension-backed element, diff clean (LANG-TERMINOLOGY)"),
    qicore("FhirCodingMembership", "FhirCodingMembership: a declared code tested with contains, in, = and ~ against the System.Code values of FHIR codings, one user-selected and one with no display, diff clean (LANG-TERMINOLOGY)"),
    qicore("FhirDateComponent", "FhirDateComponent: year, month, day and hour from FHIR dates and date-times, a partial birth date included, diff clean (LANG-DATETIME-COMPONENT)"),
    qicore("FhirAnyInValueSet", "FhirAnyInValueSet: a list of codes or concepts in a value set, from a define, a query returning a property, a list property, and a filtered query, diff clean (LANG-TERMINOLOGY)"),
    qicore("FhirAdverseEventCommunication", "FhirAdverseEventCommunication: QI-Core AdverseEvent, Communication and CommunicationNotDone retrieves filtered by value set, status and date diff clean (DATA-MODEL-SCHEMA/LANG-RETRIEVE-PROFILE)"),
    qicore("FhirFlattenLocations", "FhirFlattenLocations: flatten over the locations of each encounter, projected, filtered, counted and tested with exists, diff clean (LANG-LIST)"),
    qicore("FhirMeasureObservation", "FhirMeasureObservation: an episode and a patient measure observation function, run as targets, match the reference's value of the same expression written as a define (BUILD-CLIENT-OBSERVATION)",
      observations = Map("Visit Minutes" -> "Observed Minutes", "Visit Count" -> "Counted")),
    qicore("FhirRatioObservation", "FhirRatioObservation: a ratio measure's episode observations of its Denominator less the Denominator Exclusions and of its Numerator, run as targets, match the reference's value of the same expression written as a define (BUILD-CLIENT-OBSERVATION)",
      observations = Map("Stay Minutes" -> "Observed Stay Minutes", "Stay Hours" -> "Observed Stay Hours"),
      observed = Map(
        "Stay Minutes" -> com.databricks.cql.service.ObservedPopulation("Denominator", Some("Denominator Exclusions")),
        "Stay Hours" -> com.databricks.cql.service.ObservedPopulation("Numerator"))),
    construct("FhirFluentLetTimingPoint", "FhirFluentLetTimingPoint: a timing phrase with an hour quantity against a let point inside a fluent function written as a query over its one resource diff clean (LANG-QUERY-LET/LANG-INTERVAL)"),
    construct("FhirQueryOverFluentValue", "FhirQueryOverFluentValue: a query over the single value a fluent function returns diff clean (LANG-QUERY)"),
    construct("FhirLetListReturnQuery", "FhirLetListReturnQuery: a fluent function's return clause queries a let's list property and reads another let diff clean (LANG-QUERY-LET)"),
    construct("FhirRelatedElementFluentCall", "FhirRelatedElementFluentCall: inside such that, a query over the outer alias's list element reads the related alias and calls a fluent function on its element diff clean (LANG-QUERY/LANG-REFERENCE-FOLLOW)"),
    construct("FhirUnionRelatedSource", "FhirUnionRelatedSource: a union define, a union with a not-exists member and a define naming the union as the related source of with and without diff clean (LANG-QUERY-WITH)"),
    construct("FhirUnionProfileElement", "FhirUnionProfileElement: a list property read through an alias over a union of two Condition profiles' retrieves diff clean (LANG-QUERY/LANG-RETRIEVE-PROFILE)"),
    construct("FhirProfileElementInFluent", "FhirProfileElementInFluent: category and verificationStatus read in fluent functions of a choice of Condition profiles, on one profile and on a union diff clean (LANG-QUERY/LANG-CHOICE-MODEL)"),
    construct("FhirChoiceSortKey", "FhirChoiceSortKey: a choice element passed to a fluent function in sort by, such that and a query used as one value diff clean (LANG-QUERY-SORT/LANG-CHOICE)"),
    construct("FhirSortKeyCallBinders", "FhirSortKeyCallBinders: two queries in one define sorted by the same fluent call over their own element, the call's body a query, diff clean (ARCH-RESOLVED-NAMES/LANG-QUERY-SORT)"),
    construct("FhirDoseBoundsToInterval", "FhirDoseBoundsToInterval: Timing.repeat.bounds[x] as a Period, a Range, a Duration or absent, turned into an interval by a choice helper that reads low and high off the uncast choice, collapsed and the first taken, diff clean (LANG-CHOICE-MODEL/LANG-INTERVAL)",
      deviations = Seq(Differential.ValueFor("First Dose Periods", "db2", "CQF 4.8.0 answers true for `is Interval<DateTime>` of an Interval<Quantity> (a FHIR Range), so a choice helper takes the Interval<DateTime> arm; HL7 CQL 1.5.3 Reference, Type Operators, Is, types an interval by its point type")) ++
        // CONF-REF-DEVIATION: db3's and tb2's dosages are bounded by a Duration. The array lowering gives the helper's
        // Quantity arm, `birthDate + (choice as Quantity)`, null bounds, where CQF and the relational lowering add it.
        Seq("First Dose Periods" -> "db3", "Dose Overlaps After A Visit" -> "db3", "First Dose Periods" -> "tb2").map {
          case (d, subject) => Differential.ValueFor(d, subject,
            "the array lowering gives a choice helper's Quantity arm over a Duration bound null bounds", arraysOnly)
        }),
    qicore("FhirPrevalenceOrEffective", "FhirPrevalenceOrEffective: Coalesce of a condition's prevalence interval and an observation's effective interval over a union of both, every onset, abatement and effective member, diff clean (LANG-CHOICE-MODEL/LANG-CHOICE-RESOURCE)",
      deviations = Seq(Differential.ValueFor("Finding Starts", "pv2", "CQF 4.8.0 answers true for `is Interval<DateTime>` of an Interval<Quantity> (a FHIR Range), so a choice helper takes the Interval<DateTime> arm; HL7 CQL 1.5.3 Reference, Type Operators, Is, types an interval by its point type")),
      dir = qicorePrevalenceDataDir,
      // The array lowering reads `low` of a choice element over a union of resources (`X.onset.low`) as a field of
      // the union's flat struct, which holds the element's slots only, so its statement fails analysis. It fails the
      // same way before the relational fix of this shape.
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "FIELD_NOT_FOUND",
        "the array lowering reads low of a choice element over a union of resources as a field the union's struct does not hold"))),
    construct("FhirNotRequestedReasonTuple", "FhirNotRequestedReasonTuple: a QI-Core ServiceNotRequested retrieve returns a tuple of its reasonRefused read from an extension, diff clean (LANG-RETRIEVE-PROFILE/BUILD-MODEL-EXTENSIONS)"),
    qicore("FhirTupleUnionConceptList", "FhirTupleUnionConceptList: a union of two lists of tuples whose element names differ, one holding a list of Concepts and one a QI-Core DoNotPerformReason, diff clean (LANG-CHOICE/LANG-LIST/BUILD-MODEL-VALUE-TYPES)",
      dir = qicoreConstructsDataDir,
      // The array lowering reads a choice of tuples that holds a list of Concepts as a string where it reads the tuple's
      // field, so its statement fails analysis. It fails the same way before the relational fix of this shape.
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "INVALID_EXTRACT_BASE_FIELD_TYPE",
        "the array lowering reads a member of a choice of tuples that holds a list of Concepts as a string"))),
    construct("FhirConditionalConcept", "FhirConditionalConcept: a fluent function whose conditional gives a Concept, tested in a value set and for null, diff clean (LANG-FUNCTION/LANG-TERMINOLOGY)"),
    construct("FhirIntervalListUnion", "FhirIntervalListUnion: a union of lists of date intervals, duplicates counted once, diff clean (LANG-LIST/LANG-INTERVAL)"),
    construct("FhirEncounterNotEquivalent", "FhirEncounterNotEquivalent: not equivalent between two Encounter resources in a with relationship's such that, diff clean (LANG-EQUIV/LANG-QUERY-WITH)"),
    construct("FhirChoiceReasonCodeList", "FhirChoiceReasonCodeList: a where over a union of ServiceRequests and MedicationRequests reads a list of CodeableConcepts off the union element, diff clean (LANG-CHOICE-RESOURCE/LANG-TERMINOLOGY)"),
    construct("FhirTupleDefineWithSource", "FhirTupleDefineWithSource: a with relationship whose source is a define that gives one Tuple, diff clean (LANG-QUERY-WITH)"),
    construct("FhirPlainToChoiceParam", "FhirPlainToChoiceParam: a plain FHIR element passed to a choice parameter, on a retrieve and on a fluent function over it, diff clean (LANG-CHOICE)"),
    construct("FhirUnionListProperty", "FhirUnionListProperty: a property read off a union of two lists of resources is the flattened list of each element's property diff clean (LANG-LIST)"),
    construct("FhirUncertaintySingleValue", "FhirUncertaintySingleValue: an uncertain duration a define or a function returns is its one value or null (LANG-INTERVAL-UNCERTAINTY)",
      // CONF-REF-DEVIATION: DEC-UNCERTAIN-INTEGER keeps a result column one value; the reference returns the interval.
      // um1 and am3 have a birth year only.
      deviations = for { d <- Seq("Months Old", "Months Old Via Function"); s <- Seq("um1", "am3") } yield
        Differential.ValueFor(d, s,
          "an uncertain duration returned is null here (DEC-UNCERTAIN-INTEGER); the reference returns its uncertainty interval")),
    construct("FhirTaskRejected", "FhirTaskRejected: a QI-Core TaskRejected retrieve correlated to a request by focus, keyed by for, diff clean (DATA-MODEL-SCHEMA/LANG-RETRIEVE-PROFILE)"),
    construct("FhirOverloadPrune", "FhirOverloadPrune: pruning a linked library keeps every overload a kept define calls and the functions they call (BUILD-COMPILE-LINK)",
      deps = Seq("FhirOverloadPruneLib")),
    construct("FhirAgeInMonths", "FhirAgeInMonths: an age in months, weeks, days, hours and minutes, compared three-valued when the birth date is less precise (LANG-INTERVAL-UNCERTAINTY)",
      // CONF-REF-DEVIATION: am3 and um1 have a birth year only, so their age in months is an uncertainty interval.
      deviations = Seq("am3", "um1").map(s => Differential.ValueFor("Months At Start", s,
        "an uncertain age returned is null here (DEC-UNCERTAIN-INTEGER); the reference returns its uncertainty interval"))),
    construct("FhirSumDecimal", "FhirSumDecimal: Sum over a list of Decimals diff clean (LANG-AGGREGATE-FUNCTIONS)"),
    construct("FhirExpandPerDay", "FhirExpandPerDay: expand of a list of date and date-time intervals per day diff clean (LANG-INTERVAL)"),
    construct("FhirExpandNestedList", "FhirExpandNestedList: expand of one interval per row of a query, a list of lists of dates, diff clean (LANG-INTERVAL)"),
    construct("FhirEarliestDispenseEpisode", "FhirEarliestDispenseEpisode: an episode at the earliest dispense in a window, a diagnosis and visit near it, and days supplied from quantity and dosage diff clean (LANG-QUERY-LET/LANG-QUERY-SORT/LANG-INTERVAL)",
      // CONF-REF-DEVIATION: ep3 has no index date, so its window has two null closed bounds. CQF and the relational
      // lowering give null, so no supply day overlaps it. The array lowering keeps the window and reads it as unbounded.
      deviations = Seq(Differential.ValueFor("Acute Days", "ep3", "the array lowering keeps an interval of two null bounds, where CQF 4.8.0 and the relational lowering give null (LANG-INTERVAL)", arraysOnly))),
    construct("FhirClaimForStay", "FhirClaimForStay: a Claim linked to a stay through its items, and the diagnoses and procedures its items name by sequence diff clean (DATA-MODEL-SCHEMA/LANG-QUERY-LET)"),
    construct("FhirFunctionResultTiming", "FhirFunctionResultTiming: a timing phrase and hour arithmetic on a point read off a fluent function's result, directly, through a let and inside a let chain diff clean (LANG-QUERY-LET/LANG-INTERVAL/LANG-QUANTITY)"),
    construct("FhirChoiceIsInFluent", "FhirChoiceIsInFluent: is and as inside a fluent function over a choice, called with a plain dateTime and an instant, with overlaps day of and in sort by diff clean (LANG-CHOICE/LANG-QUERY-SORT)"),
    construct("FhirUnionTupleListField", "FhirUnionTupleListField: a query over a list field of a union of tuple-returning queries, one arm a list literal, diff clean (LANG-QUERY/LANG-LIST/LANG-TERMINOLOGY)"),
    construct("FhirCrossLibraryUnionField", "FhirCrossLibraryUnionField: a query over an included define's list field that unions one concept and a list diff clean (LANG-QUERY/LANG-LIST)",
      deps = Seq("FhirCodedAnswersLib")),
    construct("FhirChoiceParamProfiles", "FhirChoiceParamProfiles: a choice element read through a fluent parameter of a choice of two Condition profiles, on a union alias, diff clean (LANG-CHOICE-MODEL/LANG-FUNCTION)"),
    construct("FhirNonRelationRelatedSource", "FhirNonRelationRelatedSource: a define of one element and a query over a union of defines as related sources diff clean (LANG-QUERY-WITH)"),
    construct("FhirRelatedSourceOuterAlias", "FhirRelatedSourceOuterAlias: a related source and a nested let that read the enclosing alias diff clean (LANG-QUERY-WITH/LANG-QUERY-LET)"),
    construct("FhirFunctionArgumentCapture", "FhirFunctionArgumentCapture: two calls of one function whose body binds the caller's alias name diff clean (LANG-FUNCTION/ARCH-RESOLVED-NAMES)"),
    construct("FhirWithArrayList", "FhirWithArrayList: with and without over a filtered define and a list of dates, in a define, a fluent function and a nested query, diff clean (LANG-QUERY-WITH)"),
    construct("FhirAgeOnsetPrevalence", "FhirAgeOnsetPrevalence: a prevalence interval from age-coded onset and abatement added to the birth date diff clean (LANG-CHOICE/LANG-INTERVAL/LANG-QUANTITY)",
      // CONF-REF-DEVIATION: co2's prevalence has two null closed bounds. CQF and the relational lowering give null, so it
      // overlaps nothing. The array lowering keeps the interval and reads it as unbounded.
      deviations = Seq(Differential.ValueFor("Active In 2021", "co2", "the array lowering keeps an interval of two null bounds, where CQF 4.8.0 and the relational lowering give null (LANG-INTERVAL)", arraysOnly))),
    construct("FhirLastResourceValue", "FhirLastResourceValue: value of the resource Last or First picks compared with an Integer, and a choice interval in during day of and a sort key, diff clean (LANG-CHOICE-MODEL/LANG-QUERY-SORT)"),
    construct("FhirSingletonUnionCode", "FhirSingletonUnionCode: the code of a Condition picked by singleton from over a union of two profiles, beside a list of reason codes, in a value set diff clean (LANG-TERMINOLOGY/LANG-QUERY)"),
    construct("FhirHetUnionRelatedSource", "FhirHetUnionRelatedSource: a union of three resource types as a related source with Coalesce of their dates diff clean (LANG-QUERY-WITH/LANG-CHOICE-MODEL)"),
    construct("FhirValueQuantityMultiSource", "FhirValueQuantityMultiSource: value as Quantity in a multi-source query with a with clause, and value as Ratio in a return, diff clean (LANG-QUERY-MULTISOURCE/LANG-CHOICE-MODEL/LANG-QUANTITY)"),
    construct("FhirMessageNullBranch", "FhirMessageNullBranch: a helper's untyped Message null branch read for a field, and Sum over Decimals a fluent function returns, diff clean (LANG-QUANTITY/LANG-FUNCTION)"),
    construct("FhirIncludedFunctionResults", "FhirIncludedFunctionResults: timing phrases, a choice element and a value-set test on the results of fluent functions from an included library diff clean (LANG-FUNCTION/LANG-QUERY-LET/LANG-CHOICE-MODEL)",
      deps = Seq("FhirTimingHelpersLib")),
    coverage("ChoiceValues", "ChoiceValues: a Period and a Range read out of a FHIR choice, a FHIR choice passed as a choice of system types, and a conditional giving an interval of either point type, diff clean (LANG-CHOICE-MODEL/LANG-CHOICE-RESOURCE/LANG-INTERVAL)", period = true,
      // CONF-REF-DEVIATION: the translator types "Any Interval"'s `else if value is Quantity` branch Interval<Quantity> and
      // casts the inner choice to it. The CQL Reference (Type Operators, As) gives null for a value not of the type, so a
      // Period is null there. CQF 4.8.0 resolves every Interval type to its Interval class, so it keeps the Period.
      deviations = Seq("cv-onset-period", "cv-cb-per").map(s => Differential.ValueFor("Onset Any Interval Known, No Age", s,
        "CQF 4.8.0 casts an Interval<DateTime> as Interval<Quantity> to itself: its As checks the Interval class, not the point type")),
      // Fix on main (plan 9.1y): the array lowering's CASE over a FHIR choice holds a struct in one branch and text in
      // another, so its statement fails analysis.
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "DATATYPE_MISMATCH",
        "the array lowering's CASE over Condition.onset mixes a struct and text (plan 9.1y)"))),
    coverage("ChoiceValuesMore", "ChoiceValuesMore: a dateTime and a Period end read out of a FHIR choice, a Range's low and high, a Period read out of a Procedure, a choice passed to a function of fewer members, a choice read in a fluent function, a null choice, a choice a case builds tested for null, and `is FHIR.Age`, diff clean (LANG-CHOICE-MODEL/LANG-CHOICE-RESOURCE/LANG-INTERVAL)", period = true),
    coverage("ChoiceBounds", "ChoiceBounds: low and high of a choice of intervals read by `as` to a Quantity and by the interval constructor, and a Period's start as a DateTime, over a Period, a Range, an Age, a dateTime and no onset (LANG-CHOICE-MODEL/LANG-INTERVAL)", period = true,
      // CONF-REF-DEVIATION: the arrays lowering builds the interval of "Onset Rebuilt Known" as a struct of two null bounds,
      // and tests that struct for null. The struct is not null, so the lowering gives true where CQF gives null (a
      // declared deviation of the array lowering). The relational lowering gives null, as CQF does (LANG-CHOICE-MODEL).
      // cv-ub-str (UncastBounds' Condition with a string onset) is read here too, with no bounds, as no onset is. The
      // Conditions of NullSourceQuery and OverloadOnChoice (cv-ns-*, cv-oc-cond) hold a dateTime onset, as cv-cb-dt does.
      deviations = Seq("cv-onset-datetime", "cv-onset-age", "cv-onset-range", "cv-nothing", "cv-cb-dt", "cv-cb-age",
        "cv-cb-range", "cv-cb-none", "cv-ub-str", "cv-ns-none", "cv-ns-dt", "cv-ns-str", "cv-oc-cond").map(s =>
        Differential.ValueFor("Onset Rebuilt Known", s, "an interval of two null bounds is not null in the array lowering's " +
          "struct; CQF 4.8.0 gives null", Some(Config.Lowering.Arrays))) ++
      // Fix on main (plan 9.1y): the array lowering's `as Quantity` of a DateTime interval's bound is not null, so a
      // bound read off a Period, a dateTime, an Age or no onset is known there. CQF gives null, as the relational lowering does.
      (for {
        d <- Seq("Onset Lower Bound Known", "Onset Upper Bound Known")
        s <- Seq("cv-onset-datetime", "cv-onset-period", "cv-onset-age", "cv-onset-range", "cv-nothing", "cv-cb-dt", "cv-cb-per",
          "cv-cb-age", "cv-cb-range", "cv-cb-none", "cv-ub-str", "cv-ns-none", "cv-ns-dt", "cv-ns-str", "cv-oc-cond")
      } yield Differential.ValueFor(d, s, "the array lowering's `as Quantity` of a DateTime interval's bound is not null " +
        "(plan 9.1y)", Some(Config.Lowering.Arrays)))),
    coverage("ChoiceBoundsQICore", "ChoiceBoundsQICore: the fluent toInterval of QI-Core over Observation.effective, DiagnosticReport.effective and Condition.onset, and the low and high of Observation.effective and DiagnosticReport.effective read off the choice, diff clean (LANG-CHOICE-MODEL/LANG-INTERVAL)", period = true),
    coverage("NotDoneRecorded", "NotDoneRecorded: the QI-Core recorded of a ProcedureNotDone and a CommunicationNotDone, a model type based on dateTime, during a day of a visit, returned and compared, diff clean (BUILD-MODEL-VALUE-TYPES/LANG-INTERVAL-PRECISION)", period = true,
      // Fix on main (plan 9.1y): the array lowering returns a NotDoneRecorded as the extension's text with its offset
      // (2026-06-11T09:30:00+00:00); CQF and the relational lowering return the DateTime it holds (2026-06-11T09:30:00).
      deviations = Seq(
        "Counseling Not Done Recorded" -> Seq("cv-nd-same-day", "cv-nd-day-after", "cv-nd-next-year"),
        "Counseling Not Done Recorded In Period" -> Seq("cv-nd-same-day", "cv-nd-day-after"),
        "Communication Not Done Recorded" -> Seq("cv-nd-same-day", "cv-nd-day-after"),
        "Communication Not Done Recorded In Period" -> Seq("cv-nd-same-day", "cv-nd-day-after")).flatMap { case (d, ss) =>
        ss.map(s => Differential.ValueFor(d, s, "the array lowering returns a NotDoneRecorded as its text with the offset " +
          "(plan 9.1y)", Some(Config.Lowering.Arrays))) }),
    qicore("PlainArgumentToChoice", "PlainArgumentToChoice: a helper over a choice whose Interval<Quantity> branch reads the choice's bounds, called with a plain dateTime, a choice and a plain Period, beside the same helper with no such branch and one with a Timing branch, diff clean (LANG-CHOICE/LANG-INTERVAL)",
      dir = fhirPlainChoiceDataDir,
      parameters = Map("Measurement Period" -> coveragePeriod),
      // Fix on main (plan 9.1y): the array lowering never takes the helper's `is DateTime` branch for a plain dateTime,
      // so it gives an interval of null bounds and the `during` defines no rows. Over Observation.effective and
      // Encounter.period its statement fails analysis.
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "FIELD_NOT_FOUND",
        "the array lowering reads a plain dateTime passed to a choice helper as no member, and fails over a choice or Period (plan 9.1y)"))),
    coverage("UncastBounds", "UncastBounds: a conditional over Condition.onset whose interval branch rebuilds the interval from the choice's bounds with no cast, over one profile and a choice of two, its bounds and its overlap with the Measurement Period, beside the same with the bounds cast, diff clean (LANG-CHOICE-MODEL/LANG-INTERVAL)", period = true),
    coverage("ProfileSelfCast", "ProfileSelfCast: a QI-Core profile cast to its own type before its value is read, beside the same read with no cast, diff clean (LANG-RETRIEVE-PROFILE/LANG-CHOICE-RESOURCE)"),
    coverage("UsCoreProfile", "UsCoreProfile: the value, status and effective of a US Core vital-sign profile QI-Core uses, compared and in a fluent function, diff clean (DATA-MODEL-SCHEMA/LANG-FHIRHELPERS-FROM-CONTENT)", period = true),
    coverage("QuotedLiteral", "QuotedLiteral: string literals holding an apostrophe and the other CQL escapes, read by position and length, compared with a unit read off data, and reached through a code, a display, a parameter default and a tuple element name, diff clean (EMIT-SQL-LITERAL)"),
    coverage("NullSourceQuery", "NullSourceQuery: a query over a single value that is null, from data, in a function and inline, gives null without running its return, diff clean (LANG-QUERY)"),
    coverage("OverloadOnChoice", "OverloadOnChoice: an as to one member of a choice-typed value on a row of another member, a CodeableConcept read off it and ~ against a code, through an overload and written out, diff clean (LANG-CHOICE-MODEL/LANG-EQUIV)",
      deviations = Seq(Differential.ValueFor("Conditions With Status Via As", "cv-oc-cond", "the array lowering reads an " +
        "as to another member of a choice as the row itself, so a Condition's verificationStatus is read where the CQL " +
        "Reference's As gives null (plan 9.1y)", Some(Config.Lowering.Arrays)))),
    coverage("LetChainDepth", "LetChainDepth: lets that each read the let before them seven times, 8, 10, 12 and 16 deep, under a query's dedup and a `return all`, diff clean (ARCH-STMT-CUT/LANG-QUERY-LET)"),
    coverage("DateTimeFromComponents", "DateTimeFromComponents: a DateTime built from a component of another and from arithmetic on one, diff clean (LANG-DATETIME-COMPONENT/LANG-PARAMETER)", period = true),
    coverage("RetrieveUnion", "RetrieveUnion: one value-set retrieve and a union of six of one type, diff clean (DATA-RETRIEVER/LANG-LIST)",
      // Fix on main (plan 9.1y): CQF keeps a union's elements in the order of its operands; the array lowering's
      // union is in resource-id order.
      deviations = Seq(Differential.OrderOnly("Six Visit Types",
        "the array lowering orders a union of retrieves by resource id, not by operand (plan 9.1y)", arraysOnly))),
    construct("FhirLetChainSize", "FhirLetChainSize: hour arithmetic on let chains inside fluent functions and on a relation query, read several times, and a first-of-kind singleton read from several where and with predicates against a stay helper, diff clean (LANG-QUERY-LET/LANG-QUANTITY/ARCH-SQL-CSE)"),
    construct("FhirQuantityQuotient", "FhirQuantityQuotient: a product of quantities divided by a quantity, in the quotient's unit and compared with one, diff clean (LANG-QUANTITY)",
      // CONF-REF-DEVIATION: the CQL Reference gives a quotient of quantities the quotient of their units (Arithmetic
      // Operators, Divide); CQF 4.8.0 returns it in base units rounded to 8 places (10 mg/d as 1.1E-7 g.s-1).
      deviations = Seq("qq1", "qq2", "qq3").map(s => Differential.ValueFor("Daily Rates", s,
        "a quotient of quantities keeps the quotient of its units (CQL Reference, Divide); CQF 4.8.0 converts it to base units rounded to 8 places"))),
    construct("FhirChoiceTupleUnion", "FhirChoiceTupleUnion: is DateTime inside a fluent function on a tuple element filled from two resources' choice elements in a union of tuple queries diff clean (LANG-CHOICE/LANG-LIST)"),
    construct("ChoiceBranchCodings", "ChoiceBranchCodings: a fluent function over a choice of two resource types and a list of visits, called with a union of two retrieves of one type, whose branch for the other type tests a coding with is null or ~ and is never taken, diff clean (LANG-CHOICE-MODEL/LANG-FUNCTION)"),
    construct("FhirChoiceIsNarrow", "FhirChoiceIsNarrow: an element read off a choice-typed fluent parameter in the branch whose is test picks the type that has it, over a union and over one type, diff clean (LANG-CHOICE-MODEL/LANG-FUNCTION)"),
    construct("FhirTupleChoiceUnion", "FhirTupleChoiceUnion: a union of tuple lists of different shapes, and of strings with tuples, read for an element, diff clean (LANG-LIST/LANG-CHOICE)"),
    construct("FhirTupleUnionScalar", "FhirTupleUnionScalar: a union of two lists of tuples of scalars and dates whose arms overlap, a read of one element and the first sorted by two elements, diff clean (LANG-LIST/LANG-QUERY-SORT)"),
    construct("FhirUnionMissingChoice", "FhirUnionMissingChoice: a choice element read through a union of two resource types where one lacks it, and medication[x] read as a Reference through a union, diff clean (LANG-CHOICE-MODEL)"),
    construct("FhirTimingBounds", "FhirTimingBounds: Timing.repeat.bounds[x] read whole, turned into intervals by a choice helper and collapsed, diff clean (LANG-CHOICE-MODEL/LANG-INTERVAL)"),
    construct("FhirExceptSource", "FhirExceptSource: except of a union of defines and a define as a query source diff clean (LANG-QUERY/LANG-LIST)"),
    construct("FhirWithSingletonDefine", "FhirWithSingletonDefine: with over a define holding one element, inside exists, with a day-precision timing phrase, diff clean (LANG-QUERY-WITH)"),
    construct("FhirCodingInValueSet", "FhirCodingInValueSet: a value-set, code and code-field test on a Coding element diff clean (LANG-TERMINOLOGY)"),
    construct("FhirDateTimePropertyPrecision", "FhirDateTimePropertyPrecision: an instant element in an interval, during a period and plus hours keeps its time, diff clean (LANG-INTERVAL/LANG-INTERVAL-PRECISION)"),
    measureForm("FhirCorrelatedMultiTerm", "FhirCorrelatedMultiTerm: a correlated with, exists and Last whose condition has two or more terms that read one alias, in a define and a fluent function, diff clean (LANG-QUERY-WITH/LANG-QUERY)"),
    measureForm("FhirQuantitySortKey", "FhirQuantitySortKey: a sort key of type Quantity, a tuple element and an expression, ascending and descending, over values in units that convert, that do not, and no value, diff clean (LANG-QUERY-SORT/LANG-QUANTITY)",
      deviations = Seq(
          "Highest Result" -> Seq("qs1", "qs2", "qs4"),
          "Ids By Value" -> Seq("qs1", "qs2", "qs4", "qs5", "qs6", "qs7"),
          "Ids By Value Expression" -> Seq("qs7"),
          "Lowest Result" -> Seq("qs1", "qs2", "qs4"),
          "Values Ascending" -> Seq("qs1", "qs2", "qs4")).flatMap { case (d, ss) =>
          ss.map(s => Differential.ValueFor(d, s, "the array lowering sorts Quantity keys by their values alone, not in one unit", arraysOnly)) }),
    measureForm("FhirIntervalSameAs", "FhirIntervalSameAs: same day as and same hour as of two intervals a choice helper gives, in a multi-source query, beside a null interval, diff clean (LANG-INTERVAL-PRECISION)",
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "CANNOT_UP_CAST_DATATYPE", "the array lowering casts an interval to a string for same as on two intervals"))),
    measureForm("FhirQuantityOpenBound", "FhirQuantityOpenBound: membership in Quantity intervals with an open low, high or both bounds, and the start and end of one, diff clean (LANG-INTERVAL/LANG-QUANTITY)",
      deviations = Seq(
          "Above One" -> Seq("lr3"),
          "Low Reading" -> Seq("lr2"),
          "Open Both" -> Seq("lr2", "lr3"),
          "Reading Interval Ends" -> Seq("lr1", "lr2", "lr3", "lr4", "lr5", "lr6", "lr7")).flatMap { case (d, ss) =>
          ss.map(s => Differential.ValueFor(d, s, "the array lowering takes an open Quantity bound as the bound itself, not its successor or predecessor", arraysOnly)) }),
    measureForm("FhirMinUnionRelated", "FhirMinUnionRelated: Min over a union of two list defines as a with and a without source, diff clean (LANG-QUERY-WITH/LANG-AGGREGATE-FUNCTIONS)"),
    measureForm("FhirChoiceConceptValue", "FhirChoiceConceptValue: a choice whose CodeableConcept slot is read as a value, returned, counted distinct and tested by type, beside a Reference slot, diff clean (LANG-CHOICE-MODEL/LANG-EQUIV)",
      deviations = Seq(
          "Distinct Drugs" -> Seq("cc1", "cc3", "cc5"),
          "Drug Concepts" -> Seq("ad1", "ad2", "ad3", "ad4", "cc1", "cc2", "cc3", "cc5", "ch1", "ch2", "ch3", "md1", "md3", "md5", "md6")).flatMap { case (d, ss) =>
          ss.map(s => Differential.ValueFor(d, s, "the array lowering reads an absent CodeableConcept slot as a list of one null, and counts two distinct concepts as one", arraysOnly)) }),
    measureForm("FhirTupleChoiceElement", "FhirTupleChoiceElement: a tuple element whose type is a choice of a String and a Boolean, returned, read and tested by type, diff clean (LANG-CHOICE/LANG-QUERY-RETURN)"),
    measureForm("FhirChoiceInTuple", "FhirChoiceInTuple: FHIR choice elements of six resources, and a list element, returned in a tuple, over every slot they hold and none, diff clean (LANG-CHOICE-MODEL/LANG-QUERY-RETURN)",
      // CONF-REF-DEVIATION: FHIRHelpers 4.0.1 ToValue reads an instant's value, a System DateTime, which the engine
      // gives in the evaluation offset. CQF 4.8.0 returns the FHIR instant itself, as its text with its offset.
      deviations = Seq(Differential.ValueFor("Effective", "ch3",
        "CQF 4.8.0 returns a FHIR instant read through ToValue as the FHIR instant, not as its System DateTime value")),
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "FIELD_NOT_FOUND", "the array lowering reads a choice element returned in a tuple as a field the resource's struct does not hold"))),
    measureForm("FhirTupleIntervalList", "FhirTupleIntervalList: a list of tuples that hold DateTime intervals, stored in a tuple of a define and read by another, counted, filtered and its bounds read, diff clean (LANG-LIST/LANG-INTERVAL/EXEC-CANON-TYPE)",
      deviations = Seq(
          "Days During A Visit" -> Seq("ct1", "ct2", "ct3", "ct4", "ct5", "ct7", "md1"),
          "Second Day Starts" -> Seq("ad1", "ad2", "ad3", "ad4", "ct1", "ct2", "ct3", "ct4", "ct5", "ct6", "ct7", "fw1", "fw2", "fw3", "fw5", "md1", "md2", "md3", "md4", "md5", "md6", "ox1", "ox2", "ox3", "ox4", "ox5", "pw1", "pw2", "pw3", "pw4", "pw5", "pw6"),
          "Visit Days" -> Seq("ad1", "ad2", "ad3", "ad4", "ct1", "ct2", "ct3", "ct4", "ct5", "ct6", "ct7", "fw1", "fw2", "fw3", "fw5", "md1", "md2", "md3", "md4", "md5", "md6", "ox1", "ox2", "ox3", "ox4", "ox5", "pw1", "pw2", "pw3", "pw4", "pw5", "pw6")).flatMap { case (d, ss) =>
          ss.map(s => Differential.ValueFor(d, s, "the array lowering stores a list of tuples that hold intervals, inside a tuple, with null bounds", arraysOnly)) }),
    measureForm("FhirUsCoreChoiceInValueSet", "FhirUsCoreChoiceInValueSet: value-set membership of the choice value of the US Core pregnancy status profile, kept, tested and negated, diff clean (LANG-TERMINOLOGY/LANG-CHOICE-MODEL)",
      dir = qicoreUsCoreDataDir,
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "FIELD_NOT_FOUND", "the array lowering reads coding off the resource for a value-set test of a choice"))),
    measureForm("FhirStaticIsTiming", "FhirStaticIsTiming: a helper over a choice with a Timing member, called with a DateTime in a sort key of a First in a let, and with a function result typed Interval<DateTime>, diff clean (LANG-CHOICE/LANG-FUNCTION)"),
    measureForm("FhirStoredWindowBounds", "FhirStoredWindowBounds: the start and end of an interval define built from a First with a with and a sort, and a let, in during day of and occurs on or before day of, diff clean (LANG-INTERVAL/LANG-QUERY-DEFREF)"),
    measureForm("FhirLetDateTimeUnionSource", "FhirLetDateTimeUnionSource: a union of two queries that bind three lets over dosage timing and return a DateTime, as a query source with a with and a sort, diff clean (LANG-QUERY-LET/LANG-QUERY-DEFREF)",
      deviations = Seq(Differential.OrderOnly("Start Times", "the array lowering orders a union of DateTime lists otherwise than CQF", arraysOnly))),
    measureForm("FhirExistsTupleQuery", "FhirExistsTupleQuery: exists over a query that returns a tuple, inside a where, over a union of two retrieves whose where reads a fluent function of the outer alias twice, diff clean (LANG-QUERY/LANG-FUNCTION)",
      deviations = Seq(
          "With Oxygen" -> Seq("ox4"),
          "With Oxygen Order" -> Seq("ox4")).flatMap { case (d, ss) =>
          ss.map(s => Differential.ValueFor(d, s, "the array lowering keeps a row whose exists over a query that returns a tuple is false", arraysOnly)) }),
    measureForm("FhirMixedListSelector", "FhirMixedListSelector: list selectors of elements of different types, plain and FHIR complex, each element the tagged member it holds, diff clean (LANG-LIST/LANG-CHOICE)",
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "DATATYPE_MISMATCH", "the array lowering builds a list selector of mixed types as one Spark array"))),
    measureForm("FhirPrevalenceWindowChain", "FhirPrevalenceWindowChain: the end of an interval define built from a First whose visits a with keeps by condition intervals made by fluent functions over choices, in occurs on or before day of, diff clean (LANG-INTERVAL/LANG-FUNCTION)",
      knownFailure = Some(Differential.KnownFailure(Config.Lowering.Arrays, "INVALID_EXTRACT_BASE_FIELD_TYPE", "the array lowering reads a field off a string inside the condition interval chain"))))

  /** Every differential fixture the executing suites iterate (SqlDifferentialSpec, the primary gate): the
    * fixtures above, then every discovered measure ([[measureDefs]]).
    *
    * A run with no Connect server skips every executing fixture (the `requireConnect` pattern), the measures
    * included, so the no-server compiler runs stay green. Set `-Dcqldatabricks.skipMeasures=true` to drop the
    * measures for a fast focused iteration. */
  lazy val all: Seq[Entry] =
    if (skipMeasures) allFixtures else allFixtures ++ measureDefs.map(_.entry)

  /** True when `-Dcqldatabricks.skipMeasures=true` drops the measures from every measure gate. */
  def skipMeasures: Boolean = sys.props.get("cqldatabricks.skipMeasures").contains("true")

  /** Every measure under [[measuresDataDir]], in name order (CONF-MEASURE-DISCOVERY). An empty corpus is an
    * error, not a vacuous pass: every measure gate iterates this. */
  lazy val measureDefs: Seq[MeasureDef] = {
    val dirs = Option(measuresDataDir.listFiles(f => f.isDirectory && new File(f, "answer-key.json").isFile))
      .getOrElse(Array.empty[File]).sortBy(_.getName).toSeq
    require(dirs.nonEmpty, s"no measure under $measuresDataDir (a directory with an answer-key.json)")
    dirs.map(discover)
  }

  /** Every measure, for the HERMETIC link+prune+normalize gate ([[MeasureLinkSpec]]) and the other Spark-free
    * measure specs. The same set as [[measureDefs]]: every discovered measure has an answer key. */
  lazy val linkMeasures: Seq[MeasureDef] = measureDefs

  /** Library name -> [[MeasureDef]] for the parameterized scale harnesses ([[MeasureScaleSpec]] and the
    * others): every discovered measure is selectable by name via `-Dcqldatabricks.scaleMeasure=<library>`. */
  lazy val scaleMeasures: Map[String, MeasureDef] = measureDefs.map(md => md.library -> md).toMap

  /** The measure a single-measure harness runs when `-Dcqldatabricks.scaleMeasure` is unset: the first by name. */
  def defaultScaleMeasure: String = measureDefs.head.library

  /** One measure from its data directory. The directory is named for the library, and the answer key must
    * agree, so a rename that misses one of them fails here rather than gating the wrong library. */
  private def discover(dir: File): MeasureDef = {
    val key = ujson.read(Paths.read(new File(dir, "answer-key.json")))
    val library = key("measure").str
    require(library == dir.getName, s"${dir.getName}/answer-key.json names measure '$library'; the directory " +
      "must be named for the library")
    val populations = key("populations").obj.toSeq.map { case (define, code) => define -> code.str }
    val supplemental = key.obj.get("supplemental").map(_.arr.map(_.str).toSeq).getOrElse(Nil)
    val resourceTypes = Option(dir.listFiles((_, n) => n.endsWith(".ndjson"))).getOrElse(Array.empty[File])
      .map(_.getName.stripSuffix(".ndjson")).sorted.toSeq
    val patients = key("patients").obj.size
    // CONF-REF-DEVIATION: a known, intended difference from the reference, one `(define, subject)` pair each, with
    // its reason. As narrow as a fixture's declaration, and failing when it no longer fires. An optional `lowering`
    // (`arrays` or `relational`) scopes it to the gate run under that lowering; another value fails.
    val deviations = key.obj.get("deviations").map(_.arr.toSeq).getOrElse(Nil).flatMap { d =>
      val lowering = d.obj.get("lowering").map(v => Config.Lowering.fromKey(v.str).getOrElse(
        throw new IllegalArgumentException(s"$library answer key: deviation lowering '${v.str}' is not arrays or relational")))
      d("subjects").arr.map(subject => Differential.ValueFor(d("define").str, subject.str, d("reason").str, lowering))
    }
    MeasureDef(library,
      version = key("version").str,
      deps = includeClosure(library),
      dataSubdir = dir.getName,
      resourceTypes = resourceTypes,
      populations = populations,
      measurementPeriod = key("measurementPeriod").str,
      label = s"$library: ${populations.map(_._1).mkString(", ")} over $patients synthetic patients (CONF-GATE-MEASURE)",
      extraRoots = supplemental,
      deviations = deviations)
  }

  /** The CQL of every library `library` includes, transitively: the sources the reference is given so its
    * includes resolve, FHIRHelpers among them (LANG-FHIRHELPERS-FROM-CONTENT). */
  def librarySources(library: String): Seq[String] = includeClosure(library).map(d => Paths.read(Paths.cql(d)))

  /** The transitive `include` closure of a library, read from its translated ELM, FHIRHelpers included: it is
    * content like any other library (LANG-FHIRHELPERS-FROM-CONTENT). Dependencies come before the libraries
    * that include them. */
  private def includeClosure(library: String): Seq[String] = {
    val seen = scala.collection.mutable.LinkedHashSet.empty[String]
    def includes(name: String): Seq[String] =
      ujson.read(Paths.read(Paths.elm(name)))("library").obj.get("includes")
        .map(_("def").arr.map(_("path").str).toSeq).getOrElse(Nil)
    def visit(name: String): Unit = includes(name).foreach { dep =>
      if (!seen.contains(dep)) { visit(dep); seen += dep }
    }
    visit(library)
    seen.toSeq
  }

  private def readLines(file: String): Seq[String] =
    Paths.read(new File(Paths.dataDir, file)).linesIterator.filter(_.trim.nonEmpty).toSeq

  /** Read a value set's `(system, code)` expansion from `valueset-<lastUrlSegment>.ndjson`: the rows of the
    * `version` the declaration pins, or every row when it pins none (LANG-VALUESET-VERSION). A value set with
    * no file has no codes, as [[SparkTerminology]] reads it. */
  private def readExpansion(valueSetId: String, version: Option[String]): Set[(String, String)] = {
    val file = s"valueset-${valueSetId.split("/").last}.ndjson"
    if (!new File(Paths.dataDir, file).exists) Set.empty
    else readLines(file).map(ujson.read(_)).filter { o =>
      version.forall(v => o.obj.get("version").flatMap(_.strOpt).contains(v))
    }.map(o => (o("system").str, o("code").str)).toSet
  }
}
