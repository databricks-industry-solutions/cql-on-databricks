package com.databricks.cql.codegen

import java.io.{ByteArrayInputStream, File}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.{Element => DomElement, NodeList}

import scala.collection.mutable

/** Build-time generator of the extension values a CQL model declares (`BUILD-MODEL-EXTENSIONS`,
  * `compiler/docs/data-contract.md`). A model info (QICore 6.0.0) surfaces FHIR extensions as elements: `Patient.race`
  * is the us-core-race extension, and its `ombCategory` is the sub-extension of that url. Each element's `target`
  * names the extension url and how its `value[x]` is read; its type is the value's System or FHIR type. This emits
  * those facts as data (`sema.generated.ModelExtensions`); `sema.ExtensionModel` maps a value type to its slots.
  *
  * An absolute extension url identifies one extension definition, so its value type is the same in every model: the
  * table is keyed by url, and a sub-extension's relative url by its parent extension's url. Two models that disagree
  * on a key fail the build. Output is sorted (`TECH-DETERMINISM`).
  *
  * It also emits the model types based on System.DateTime, System.Concept or System.String
  * (`sema.generated.ModelValueTypes`, BUILD-MODEL-VALUE-TYPES): QICore's `NotDoneRecorded` is a DateTime, its
  * `DoNotPerformReason` a Concept and its `ServiceRequestStatus` a String.
  *
  * Args: `<outDir> <Model>:<version>:<classpath resource>...`, each resource a model info XML on this generator's
  * classpath (the translator's own `quick` jar), so the table always matches the model the ELM was translated with. */
object ModelExtensionGenerator {

  /** How a target reads the extension's value: `value.value`, a FHIR primitive unwrapped to a System value, or
    * `value` through a FHIRHelpers conversion (`ToCode`) or none. */
  private final case class Value(valueType: String, primitive: Boolean)

  private val Target =
    """^(?:FHIRHelpers\.\w+\()?%parent\.extension\[url='([^']+)'\]\.value(\.value)?\)?$""".r

  def main(args: Array[String]): Unit = {
    require(args.length >= 2, "usage: ModelExtensionGenerator <outDir> <Model>:<version>:<resource>...")
    val outDir = new File(args(0))
    val table = mutable.TreeMap.empty[(String, String), (Value, String)]
    val dateTimes = mutable.TreeSet.empty[String]
    val concepts = mutable.TreeSet.empty[String]
    val strings = mutable.TreeSet.empty[String]
    args.drop(1).foreach { spec =>
      val Array(model, version, resource) = spec.split(":", 3)
      val bytes = Option(getClass.getClassLoader.getResourceAsStream(resource))
        .getOrElse(sys.error(s"model info $resource for $model $version is not on the generator's classpath"))
        .readAllBytes()
      extensions(new ByteArrayInputStream(bytes)).foreach { case (key, v) =>
        table.get(key) match {
          case Some((other, from)) if other != v =>
            sys.error(s"extension $key is $v in $model $version but $other in $from")
          case _ => table(key) = (v, s"$model $version")
        }
      }
      dateTimes ++= systemBasedTypes(new ByteArrayInputStream(bytes), "System.DateTime")
      concepts ++= systemBasedTypes(new ByteArrayInputStream(bytes), "System.Concept")
      strings ++= systemBasedTypes(new ByteArrayInputStream(bytes), "System.String")
    }
    val pkgDir = new File(outDir, "com/databricks/cql/sema/generated")
    pkgDir.mkdirs()
    val target = new File(pkgDir, "ModelExtensions.scala")
    Files.write(target.toPath, render(table.toSeq.map { case (k, (v, _)) => k -> v }).getBytes(StandardCharsets.UTF_8))
    println(s"[generateModelExtensions] wrote ${table.size} extension values -> $target")
    val valueTypes = new File(pkgDir, "ModelValueTypes.scala")
    Files.write(valueTypes.toPath, renderValueTypes(dateTimes.toSeq, concepts.toSeq, strings.toSeq).getBytes(StandardCharsets.UTF_8))
    println(s"[generateModelExtensions] wrote ${dateTimes.size} dateTime, ${concepts.size} concept and ${strings.size} string " +
      s"value types -> $valueTypes")
  }

  /** BUILD-MODEL-VALUE-TYPES: the model types a model info bases on System type `system` (`QICore.NotDoneRecorded`,
    * whose base is `System.DateTime`), keyed by the translator's type name `{<target url>}<name>`. */
  private def systemBasedTypes(xml: java.io.InputStream, system: String): Seq[String] = {
    val dbf = DocumentBuilderFactory.newInstance()
    dbf.setNamespaceAware(true)
    dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    val doc = dbf.newDocumentBuilder().parse(xml)
    // The translator names a model's types in its target namespace: QICore's `Procedure` and `NotDoneRecorded` are
    // `{http://hl7.org/fhir}`, as the ELM has them, not under the QI-Core url.
    val url = doc.getDocumentElement.getAttribute("targetUrl")
    require(url.nonEmpty, "a model info with no targetUrl")
    val types = elements(doc.getDocumentElement.getChildNodes).filter(_.getLocalName == "typeInfo")
    val byName = types.map(t => s"${t.getAttribute("namespace")}.${t.getAttribute("name")}" -> t).toMap
    def baseOf(name: String): Option[String] =
      if (name.startsWith("System.") || name.startsWith("FHIR.")) Some(name)
      else byName.get(name).map(_.getAttribute("baseType")).filter(_.nonEmpty).flatMap(baseOf)
    for {
      t    <- types
      base  = t.getAttribute("baseType")
      if base.nonEmpty && baseOf(base).contains(system)
    } yield s"{$url}${t.getAttribute("name")}"
  }

  /** Each extension value the model info declares, keyed by `(parent url, url)`: the parent is "" for an absolute url,
    * and the declaring extension's own url (its type's `identifier`) for a relative one. */
  private def extensions(xml: java.io.InputStream): Seq[((String, String), Value)] = {
    val dbf = DocumentBuilderFactory.newInstance()
    dbf.setNamespaceAware(true)
    dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    val doc = dbf.newDocumentBuilder().parse(xml)
    val types = elements(doc.getDocumentElement.getChildNodes).filter(_.getLocalName == "typeInfo")
    // Targets that name an extension in another shape (one on a nested element, or a target with a type per member)
    // are not a plain extension value read; a read of one stays unmodeled and fails loudly in the compiler.
    val other = for {
      t <- types; e <- elements(t.getChildNodes) if e.getLocalName == "element"
      target = e.getAttribute("target") if target.contains(".extension[url=") && Target.findFirstMatchIn(target).isEmpty
    } yield s"${t.getAttribute("name")}.${e.getAttribute("name")}"
    if (other.nonEmpty) println(s"[generateModelExtensions] not a plain extension value, left out: ${other.distinct.sorted.mkString(", ")}")
    val byName = types.map(t => s"${t.getAttribute("namespace")}.${t.getAttribute("name")}" -> t).toMap
    // A model type that stands for a simple extension's value names its System type as its base (`NotDoneRecorded`).
    def valueType(name: String): Option[String] =
      if (name.startsWith("System.") || name.startsWith("FHIR.")) Some(name)
      else byName.get(name).map(_.getAttribute("baseType")).filter(_.nonEmpty).flatMap(valueType)
    for {
      t      <- types
      e      <- elements(t.getChildNodes) if e.getLocalName == "element"
      m      <- Target.findFirstMatchIn(e.getAttribute("target")).toSeq
      declared = Option(e.getAttribute("elementType")).filter(_.nonEmpty)
        .orElse(elements(e.getChildNodes).find(_.getLocalName == "elementTypeSpecifier")
          .map(_.getAttribute("elementType")).filter(_.nonEmpty))
      vt     <- declared.flatMap(valueType).toSeq
    } yield {
      val url = m.group(1)
      val parent = if (url.contains("://")) "" else {
        val id = t.getAttribute("identifier")
        require(id.nonEmpty, s"relative extension url '$url' on ${t.getAttribute("name")}, which has no identifier")
        id
      }
      (parent, url) -> Value(vt, primitive = m.group(2) != null)
    }
  }

  private def elements(ns: NodeList): Seq[DomElement] =
    (0 until ns.getLength).map(ns.item).collect { case d: DomElement => d }

  private def quote(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

  private def renderValueTypes(dateTimes: Seq[String], concepts: Seq[String], strings: Seq[String]): String = {
    def body(names: Seq[String]) = names.map(n => s"    ${quote(n)}").mkString(",\n")
    s"""// GENERATED by com.databricks.cql.codegen.ModelExtensionGenerator — DO NOT EDIT.
       |// Source: the model infos listed in compiler/core/build.gradle (generateModelExtensions, BUILD-MODEL-VALUE-TYPES).
       |package com.databricks.cql.sema.generated
       |
       |/** The model types the supported CQL models base on a System.DateTime, a System.Concept or a System.String (pure
       |  * data). `sema.TranslatorType` reads it: a value of such a type is a DateTime, a Concept or a String. */
       |object ModelValueTypes {
       |
       |  /** The translator's type names (`{<target url>}<name>`) of the model types based on System.DateTime. */
       |  val dateTimes: Set[String] = Set(
       |${body(dateTimes)})
       |
       |  /** The translator's type names (`{<target url>}<name>`) of the model types based on System.Concept. */
       |  val concepts: Set[String] = Set(
       |${body(concepts)})
       |
       |  /** The translator's type names (`{<target url>}<name>`) of the model types based on System.String. */
       |  val strings: Set[String] = Set(
       |${body(strings)})
       |}
       |""".stripMargin
  }

  private def render(rows: Seq[((String, String), Value)]): String = {
    val body = rows.map { case ((parent, url), v) =>
      s"    (${quote(parent)}, ${quote(url)}) -> Value(${quote(v.valueType)}, primitive = ${v.primitive})"
    }.mkString(",\n")
    s"""// GENERATED by com.databricks.cql.codegen.ModelExtensionGenerator — DO NOT EDIT.
       |// Source: the model infos listed in compiler/core/build.gradle (generateModelExtensions, BUILD-MODEL-EXTENSIONS).
       |package com.databricks.cql.sema.generated
       |
       |/** The extension values the supported CQL models declare (pure data). `sema.ExtensionModel` reads it. */
       |object ModelExtensions {
       |
       |  /** How an extension's `value[x]` is read: its System or FHIR type, and whether the model unwraps a FHIR
       |    * primitive (`value.value`) rather than reading the value whole. */
       |  final case class Value(valueType: String, primitive: Boolean)
       |
       |  /** Keyed by `(parent url, url)`: the parent is "" for an absolute url, the declaring extension's url for a
       |    * relative sub-extension url (`ombCategory` under us-core-race). */
       |  val values: Map[(String, String), Value] = Map(
       |$body)
       |}
       |""".stripMargin
  }
}
