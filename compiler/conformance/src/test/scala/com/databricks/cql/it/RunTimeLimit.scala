package com.databricks.cql.it

import org.apache.spark.sql.SparkSession
import org.scalatest.exceptions.TestFailedException

import java.util.concurrent.{Executors, ScheduledExecutorService, ThreadFactory, TimeUnit}
import java.util.concurrent.atomic.AtomicReference

/** CONF-RUN-TIME-LIMIT: no one statement and no one run of the conformance harness takes longer than five minutes.
  *
  * [[bounded]] runs a block under the limit. When the limit passes, a timer interrupts every operation of the Spark
  * Connect session (`interruptAll`) and the thread running the block, and the block's failure is turned into a
  * [[RunTimeLimit.Exceeded]] that names what ran, how long it ran, and how the cancellation was confirmed. A block
  * that returns after the limit fails the same way. The limit is a result, never a retry, so nothing here raises it:
  * `-Dcqldatabricks.runTimeLimitMs` may only lower it, which the limit's own test uses. */
object RunTimeLimit {

  /** The limit, five minutes. */
  val MaxMs: Long = 5L * 60 * 1000

  /** The limit in force: [[MaxMs]], or a lower `-Dcqldatabricks.runTimeLimitMs`. A higher value is ignored. */
  def limitMs: Long =
    sys.props.get("cqldatabricks.runTimeLimitMs").flatMap(_.toLongOption).filter(_ > 0).map(math.min(_, MaxMs))
      .getOrElse(MaxMs)

  /** A statement or run that reached the limit. `confirmed` is the cancelled operation's own error, or the ids the
    * session interrupted, so the report shows the work was stopped and not left running. */
  final class Exceeded(val what: String, val elapsedMs: Long, val limit: Long, val confirmed: String)
      extends TestFailedException(
        _ => Some(s"$what ran $elapsedMs ms, over the $limit ms limit (CONF-RUN-TIME-LIMIT). Cancelled: $confirmed. " +
          "A limit hit is a result: record the shape and size, find the cause. Do not raise the limit."),
        None, Right((_: org.scalatest.exceptions.StackDepthException) => 0), None, Vector.empty)

  /** A session whose statement hit the limit and may still run on the server. The cancel reaches the Connect operation,
    * but Spark's planner does not check for interrupts, so a statement still planning keeps its server thread after the
    * cancel. No client call proves it stopped, so every later statement on that session fails at once. */
  private val unusable: java.util.Set[SparkSession] = java.util.Collections.synchronizedSet(
    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap[SparkSession, java.lang.Boolean]()))

  /** A statement that did not run because its session hit the limit earlier. */
  final class Unusable(msg: String) extends TestFailedException(
    _ => Some(msg), None, Right((_: org.scalatest.exceptions.StackDepthException) => 0), None, Vector.empty)

  private def requireUsable(spark: SparkSession, what: => String): Unit =
    if (unusable.contains(spark)) throw new Unusable(
      s"$what not run: an earlier statement on this session hit the run time limit and may still run on the server " +
        "(CONF-RUN-TIME-LIMIT). Stop this run and start a fresh server.")

  private val timers: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(new ThreadFactory {
    def newThread(r: Runnable): Thread = { val t = new Thread(r, "run-time-limit"); t.setDaemon(true); t }
  })

  private def messages(e: Throwable): String =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).map(x => String.valueOf(x.getMessage)).mkString(" | ")
      .take(400)

  /** A step that runs no Spark (translating, lowering) under the limit. It runs on a thread of its own, so the caller
    * can stop waiting at the limit: the thread is then interrupted and left, and the step fails as a limit hit. */
  def withinJvm[T](what: => String, limit: Long = limitMs)(body: => T): T = {
    val result = new java.util.concurrent.atomic.AtomicReference[Either[Throwable, T]]()
    val worker = new Thread(new Runnable {
      def run(): Unit = result.set(try Right(body) catch { case e: Throwable => Left(e) })
    }, "run-time-limit-step")
    worker.setDaemon(true)
    val t0 = System.nanoTime()
    worker.start()
    worker.join(limit)
    Option(result.get) match {
      case Some(Right(v)) => v
      case Some(Left(e))  => throw e
      case None =>
        worker.interrupt()
        throw new Exceeded(what, (System.nanoTime() - t0) / 1000000L, limit,
          "no Spark operation; the step's thread was interrupted and left")
    }
  }

  /** One run under the limit, after checking that the Connect server answers. A server that does not answer fails
    * the run before it starts. This harness never starts or stops the server, because it did not start it. */
  def run[T](spark: SparkSession, what: => String)(body: => T): T = {
    requireUsable(spark, what)
    try bounded(spark, s"health check before $what", limit = math.min(limitMs, 60000L)) {
      spark.range(0, 1).count()
    } catch {
      case e: Exceeded => throw e
      case e: Throwable =>
        throw new TestFailedException(s"the Spark Connect server is not healthy before $what: ${messages(e)}", e, 0)
    }
    bounded(spark, what)(body)
  }

  /** Run `body` under the limit (`limitMs` by default). `what` names the statement or run for the report. Nested
    * calls are allowed: the inner limit fires first and its [[Exceeded]] passes through the outer one. A limit hit
    * marks the session unusable, and a session already marked fails at once with [[Unusable]]. */
  def bounded[T](spark: SparkSession, what: => String, limit: Long = limitMs)(body: => T): T = {
    requireUsable(spark, what)
    val caller = Thread.currentThread()
    val interrupted = new AtomicReference[Option[String]](None)
    val t0 = System.nanoTime()
    val timer = timers.schedule(new Runnable {
      def run(): Unit = {
        val ids = try spark.interruptAll().mkString(", ") catch { case e: Throwable => s"interruptAll failed: $e" }
        interrupted.set(Some(if (ids.isEmpty) "no Spark operation was running" else s"operations $ids"))
        caller.interrupt()
      }
    }, limit, TimeUnit.MILLISECONDS)
    def elapsed: Long = (System.nanoTime() - t0) / 1000000L
    def exceeded(confirmed: String): Exceeded = {
      Thread.interrupted() // clear the flag the timer set, so the next statement runs normally
      unusable.add(spark)
      new Exceeded(what, elapsed, limit, s"$confirmed. The server may still run it, so this session is now unusable")
    }
    val out = try body catch {
      case e: Exceeded => timer.cancel(false); Thread.interrupted(); throw e
      case e: Throwable if interrupted.get.isDefined => throw exceeded(s"${interrupted.get.get}; error: ${messages(e)}")
    } finally timer.cancel(false)
    interrupted.get match {
      case Some(how)               => throw exceeded(s"$how; the block returned after the limit")
      case None if elapsed > limit => throw exceeded("the block returned after the limit")
      case None                    => out
    }
  }
}
