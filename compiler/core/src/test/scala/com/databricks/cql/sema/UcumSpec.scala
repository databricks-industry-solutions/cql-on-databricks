package com.databricks.cql.sema

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** Operator-level conformance for UCUM unit conversion (LANG-QUANTITY, Gate 1 seed
  * CONF-GATE-OPERATOR). Pins the factors the lowering bakes into the plan; the property-based
  * differential (Gate 2) exercises the combinatorial unit space against the reference. */
@RunWith(classOf[JUnitRunner])
class UcumSpec extends AnyFunSuite {
  import Ucum._

  test("commensurability is by dimension; same unit is always commensurable") {
    assert(commensurable("kg", "g"))
    assert(commensurable("mg", "kg"))
    assert(commensurable("m", "cm"))
    assert(!commensurable("kg", "m"))   // mass vs length
    assert(!commensurable("g", "s"))    // mass vs time
    assert(commensurable("foo", "foo")) // identical unmodeled unit
    assert(!commensurable("foo", "g"))  // unmodeled vs modeled
  }

  test("base factors scale a duration in any precise unit, calendar keywords included, to the target (LANG-QUANTITY)") {
    val (units, t) = Ucum.baseFactors("d").get
    val f = units.toMap
    assert(f("day") / t == BigDecimal(1) && f("d") / t == BigDecimal(1))
    assert(f("week") / t == BigDecimal(7) && f("h") * 24 / t == BigDecimal(1))
    assert(Ucum.baseFactors("year").isEmpty)
    assert(Ucum.baseFactors("not-a-unit").isEmpty)
  }

  test("conversion factors are exact and round-trip") {
    assert(conversion("kg", "g").contains(BigDecimal(1000)))
    assert(conversion("g", "kg").contains(BigDecimal("0.001")))
    assert(conversion("mg", "g").contains(BigDecimal("0.001")))
    assert(conversion("cm", "m").contains(BigDecimal("0.01")))
    assert(conversion("m", "m").contains(BigDecimal(1)))       // identity
    assert(conversion("kg", "m").isEmpty)                       // incommensurable
    assert(conversion("foo", "foo").contains(BigDecimal(1)))    // identity even when unmodeled
    assert(conversion("foo", "g").isEmpty)
  }

  test("a mass or substance concentration converts within its kind, exactly, and not across kinds (LANG-QUANTITY)") {
    assert(conversion("g/L", "mg/dL").contains(BigDecimal(100)))
    assert(conversion("mg/dL", "g/L").contains(BigDecimal("0.01")))
    assert(conversion("ng/mL", "ug/L").contains(BigDecimal(1)))
    assert(conversion("mmol/L", "umol/L").contains(BigDecimal(1000)))
    assert(conversion("mg/dL", "mmol/L").isEmpty)
    assert(conversion("mg/dL", "mg").isEmpty)
    assert(dimensionBases.toMap.get("mg/dL").contains("g/L") && dimensionBases.toMap.get("mmol/L").contains("mol/L"))
  }

  test("cross-unit magnitudes match after normalizing to a common base") {
    // 1 kg = 1000 g : 1 * factor(kg→g) == 1000 * factor(g→g)
    assert(BigDecimal(1) * conversion("kg", "g").get == BigDecimal(1000))
    // 500 mg < 1 g
    assert(BigDecimal(500) * factor("mg").get < BigDecimal(1) * factor("g").get)
    // 2 m > 150 cm  (compare in base metre)
    assert(BigDecimal(2) * factor("m").get > BigDecimal(150) * factor("cm").get)
  }
}
