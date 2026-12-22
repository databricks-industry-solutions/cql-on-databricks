package com.databricks.cql.it

import com.databricks.cql.env.Config
import org.scalatest.exceptions.TestCanceledException

import java.io.{File, FileWriter}

/** CONF-RELATIONAL-RATCHET: under `lowering = relational` the differential, operator, measure-score, included-reuse and pipeline gates read
  * `relational-ratchet.txt`, the gate cases expected to fail there. A listed case that passes fails the run, so the
  * list only shrinks, and an unlisted case that fails fails it. A construct the lowering refuses is a failure there,
  * not a skip. Each case that fails is appended to `build/relational-ratchet-observed.txt`, the list a run would check
  * in. Under `arrays` every case runs as it always has. */
object Ratchet {

  /** Whether the gates run under the relational lowering. */
  val active: Boolean = Differential.harnessDefaults.lowering == Config.Lowering.Relational

  /** Whether a construct `lowering` refuses (`UnsupportedNode`) skips the case: under `arrays` it does, since the array
    * lowering does not cover that construct yet. Under `relational` it is a failure. The differential and the emit
    * invariant ([[TemporalLoweringInvariantSpec]]) share this rule. */
  def refusalSkips(lowering: Config.Lowering): Boolean = lowering != Config.Lowering.Relational

  /** The checked-in list: one case key per line, `#` comments and blank lines ignored. */
  lazy val listed: Set[String] = {
    val in = getClass.getResourceAsStream("/relational-ratchet.txt")
    require(in != null, "relational-ratchet.txt is missing from the conformance test resources")
    try scala.io.Source.fromInputStream(in, "UTF-8").getLines().map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("#")).toSet
    finally in.close()
  }

  private val observed = new File("build", "relational-ratchet-observed.txt")

  private def record(key: String): Unit = synchronized {
    Option(observed.getParentFile).foreach(_.mkdirs())
    val w = new FileWriter(observed, true); try w.write(key + "\n") finally w.close()
  }

  /** Run gate case `key`. Under `arrays`, `body` as it is. Under `relational`, a listed case must fail and an unlisted
    * one must pass. A cancellation (a filter or a missing server) passes through unchanged. */
  def check(key: String)(body: => Unit): Unit =
    if (!active) body
    else {
      val failure =
        try { body; None }
        catch {
          case c: TestCanceledException => throw c
          case t: Throwable             => Some(t)
        }
      failure.foreach(_ => record(key))
      (listed.contains(key), failure) match {
        case (true, None)     =>
          throw new AssertionError(s"$key passes under the relational lowering: remove it from relational-ratchet.txt")
        case (true, Some(t))  =>
          throw new TestCanceledException(s"$key is on the relational ratchet list and fails as expected: " +
            Option(t.getMessage).getOrElse(t.getClass.getSimpleName).take(200), 0)
        case (false, Some(t)) => throw t
        case (false, None)    => ()
      }
    }

  /** Whether case `key` is on the list, for a gate that checks its cases one at a time inside one test. */
  def expectsFailure(key: String): Boolean = active && listed.contains(key)

  /** Record that case `key` failed under the relational lowering, for such a gate. */
  def failed(key: String): Unit = if (active) record(key)
}
