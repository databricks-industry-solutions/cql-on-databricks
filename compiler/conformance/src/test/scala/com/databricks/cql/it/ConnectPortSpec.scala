package com.databricks.cql.it

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-CONNECT-PORT: `-Dcqldatabricks.connectPort` sets the port the local server binds and the tests' default
  * endpoint together, so a session on its own port reaches its own server. Server-free. */
@RunWith(classOf[JUnitRunner])
final class ConnectPortSpec extends AnyFunSuite {

  test("the default endpoint is the local server on the configured port (CONF-CONNECT-PORT)") {
    val port = sys.props.getOrElse("cqldatabricks.connectPort", fail("the build forwards cqldatabricks.connectPort"))
    assert(port.toIntOption.exists(p => p > 0 && p < 65536), s"not a port: $port")
    assume(sys.props.get("cqldatabricks.sparkRemoteSet").contains("false"),
      "-Dcqldatabricks.sparkRemote names the endpoint explicitly")
    assert(SparkConnect.remote == s"sc://localhost:$port")
  }
}
