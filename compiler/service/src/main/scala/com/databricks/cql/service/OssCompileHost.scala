package com.databricks.cql.service

import com.sun.net.httpserver.{HttpExchange, HttpHandler, HttpServer}
import com.databricks.cql.passes.BuildInfo

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

/** The local compile host, for development and tests (`BUILD-COMPILE-SERVICE`): a
  * ZERO-DEPENDENCY JDK [[com.sun.net.httpserver.HttpServer]] fronting a [[CompileService]].
  *
  * Endpoint paths are lowercase kebab-case (`BUILD-URL-KEBAB`); the in-code method names keep the
  * Scala idiom (`compileSql`/`compilePipeline`).
  *
  *   POST /compile-sql {elm, deps?, target?, boundaries?, context?, overrides?, grainFirst?}
  *                -> {"statements":[{"name","kind","sql"}], "target":"…", "defines":[...]}  (EMIT-SQL-EXECUTE)
  *   POST /compile-pipeline {elm, deps?, boundaries?, context?, overrides?, grainFirst?}
  *                -> {"compilerVersion":"…", "datasets":[{"name","target","reads":[…],"query","statements":[{"name","kind","sql"}]}]}  (PIPE-SQL-DAG-REUSE)
  *   POST /describe  {elm, deps?, context?, overrides?, grainFirst?}
  *                -> {"defines":[...], "dependencies":{...}, "boundaries":[...],
  *                    "materializedDefines":[...], "compilerVersion":"…", "terminologyVersion":…}
  *   POST /merge-cql {fragments:[cql, ...]} -> {"cql":"…", "defines":[...]}  (SVC-NOTEBOOK-SESSION-SCOPE)
  *   GET  /capabilities -> {"compilerVersion":"…"}
  *   GET  /health -> {"status":"ok"}
  *
  * OSS DECOUPLING: this is a plain HTTP endpoint with NO platform tie and NO auth (localhost default).
  * The client reaches it with the standard `Authorization: Bearer` header ONLY if a fronting host
  * requires one — auth is the host's concern, not the wire contract. The Databricks App is a SEPARATE
  * host of the SAME [[CompileService]] (in the accelerator repo) that adds OAuth (RFC 8693 token
  * exchange + RFC 6750 bearer); nothing here depends on it. Binding to 127.0.0.1 keeps the default host
  * local-only; a deployment fronts it with its own TLS/auth. */
final class OssCompileHost(service: CompileService, port: Int = 0) {
  private val server: HttpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0)
  server.createContext("/compile-sql", new HttpHandler {
    def handle(ex: HttpExchange): Unit = OssCompileHost.this.handleCompileSql(ex)
  })
  server.createContext("/compile-pipeline", new HttpHandler {
    def handle(ex: HttpExchange): Unit = OssCompileHost.this.handleCompilePipeline(ex)
  })
  server.createContext("/describe", new HttpHandler {
    def handle(ex: HttpExchange): Unit = OssCompileHost.this.handleDescribe(ex)
  })
  server.createContext("/merge-cql", new HttpHandler {
    def handle(ex: HttpExchange): Unit = OssCompileHost.this.handleMergeCql(ex)
  })
  server.createContext("/capabilities", new HttpHandler {
    def handle(ex: HttpExchange): Unit = OssCompileHost.this.handleCapabilities(ex)
  })
  server.createContext("/health", new HttpHandler {
    def handle(ex: HttpExchange): Unit = respond(ex, 200, """{"status":"ok"}""")
  })

  /** Start serving (idempotent per instance). Returns `this` for fluent use. */
  def start(): OssCompileHost = { server.start(); this }

  /** Stop serving immediately. */
  def stop(): Unit = server.stop(0)

  /** The actual bound port (useful when constructed with `port = 0` = ephemeral). */
  def boundPort: Int = server.getAddress.getPort

  /** The base URL a client points its remote provider at. */
  def endpoint: String = s"http://127.0.0.1:$boundPort"

  /** POST /compile-sql → the compiled SQL SCRIPT (EMIT-SQL-EXECUTE): `{statements:[{name,kind,sql}],
    * target, defines, shapes:[{define,object,kind,valueColumn,valueRead}]}`. The client runs each statement via
    * `spark.sql` in order and `SELECT`s `target`; `shapes` is the per-define read contract
    * (`EMIT-SQL-VALUE-COLUMN`) so a consumer never re-derives a column name or probes a schema.
    * A compile failure (unsupported node, bad ELM) is a loud 400 (CORE-NO-SILENT-MISLOWER). */
  private def handleCompileSql(ex: HttpExchange): Unit =
    try {
      if (ex.getRequestMethod != "POST") respond(ex, 405, """{"error":"POST only"}""")
      else {
        val body = new String(ex.getRequestBody.readAllBytes(), StandardCharsets.UTF_8)
        val res = service.compileSql(CompileRequest.fromJson(body))
        val out = ujson.Obj(
          "statements" -> ujson.Arr.from(res.statements.map(CompileWire.statementJson)),
          "target"  -> res.target,
          "defines" -> ujson.Arr.from(res.defines),
          "shapes"  -> ujson.Arr.from(res.shapes.map(CompileWire.shapeJson)))
        respond(ex, 200, ujson.write(out))
      }
    } catch {
      case t: Throwable =>
        respond(ex, 400, ujson.write(ujson.Obj("error" -> s"${t.getClass.getSimpleName}: ${Option(t.getMessage).getOrElse("")}")))
    }

  /** POST /compile-pipeline → the compile-once [[PipelinePlan]] as JSON (`PIPE-SQL-DAG-REUSE`): one dataset
    * recipe per materialized define — `{name, target, reads, statements}`. The reference pipeline turns
    * each recipe into one `@dp.materialized_view` (no per-node `cql()`). A failure is a loud 400. */
  private def handleCompilePipeline(ex: HttpExchange): Unit =
    try {
      if (ex.getRequestMethod != "POST") respond(ex, 405, """{"error":"POST only"}""")
      else {
        val body = new String(ex.getRequestBody.readAllBytes(), StandardCharsets.UTF_8)
        val plan = service.compilePipeline(CompileRequest.fromJson(body))
        val out = ujson.Obj(
          "compilerVersion" -> plan.compilerVersion,
          "batchProtocol" -> "cql-batch-v1",
          "datasets" -> ujson.Arr.from(plan.datasets.map(CompileWire.recipeJson)))
        respond(ex, 200, ujson.write(out))
      }
    } catch {
      case t: Throwable =>
        respond(ex, 400, ujson.write(ujson.Obj("error" -> s"${t.getClass.getSimpleName}: ${Option(t.getMessage).getOrElse("")}")))
    }

  /** POST /describe → the neutral [[com.databricks.cql.meta.LibraryGraph]] as JSON (the graph an
    * external pipeline reads to build its own dataset DAG). A failure is a loud 400, like /compile. */
  private def handleDescribe(ex: HttpExchange): Unit =
    try {
      if (ex.getRequestMethod != "POST") respond(ex, 405, """{"error":"POST only"}""")
      else {
        val body = new String(ex.getRequestBody.readAllBytes(), StandardCharsets.UTF_8)
        val out = CompileWire.graphJson(service.describe(CompileRequest.fromJson(body)))
        respond(ex, 200, ujson.write(out))
      }
    } catch {
      case t: Throwable =>
        respond(ex, 400, ujson.write(ujson.Obj("error" -> s"${t.getClass.getSimpleName}: ${Option(t.getMessage).getOrElse("")}")))
    }

  /** POST /merge-cql → header-less fragments merged into one library ([[MergeCql]],
    * SVC-NOTEBOOK-SESSION-SCOPE). A header or a syntax error is a loud 400. */
  private def handleMergeCql(ex: HttpExchange): Unit =
    try {
      if (ex.getRequestMethod != "POST") respond(ex, 405, """{"error":"POST only"}""")
      else respond(ex, 200, ujson.write(MergeCql.handle(
        new String(ex.getRequestBody.readAllBytes(), StandardCharsets.UTF_8))))
    } catch {
      case t: Throwable =>
        respond(ex, 400, ujson.write(ujson.Obj("error" -> s"${t.getClass.getSimpleName}: ${Option(t.getMessage).getOrElse("")}")))
    }

  /** GET /capabilities → static compiler capabilities. */
  private def handleCapabilities(ex: HttpExchange): Unit =
    try {
      val out = ujson.Obj("compilerVersion" -> BuildInfo.version)
      respond(ex, 200, ujson.write(out))
    } catch {
      case t: Throwable =>
        respond(ex, 500, ujson.write(ujson.Obj("error" -> s"${t.getClass.getSimpleName}: ${Option(t.getMessage).getOrElse("")}")))
    }

  private def respond(ex: HttpExchange, code: Int, body: String): Unit = {
    val bytes = body.getBytes(StandardCharsets.UTF_8)
    ex.getResponseHeaders.add("Content-Type", "application/json")
    ex.sendResponseHeaders(code, bytes.length.toLong)
    val os = ex.getResponseBody
    try os.write(bytes) finally os.close()
  }
}
