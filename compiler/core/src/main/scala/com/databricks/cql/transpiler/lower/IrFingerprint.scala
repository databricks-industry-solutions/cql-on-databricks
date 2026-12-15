package com.databricks.cql.transpiler.lower

import com.databricks.cql.ir.IrNode

/** EMIT-SQL-EXECUTE: a short structural key of an IR node, equal for equal nodes. A `let` or an inlined argument is one
  * node at every use, so an expression is a graph whose text, as a tree, can be exponentially larger than it; the key
  * hashes each node once (per instance of this class) from its own fields and its parts' keys. */
private[lower] final class IrFingerprint {
  private val memo = new java.util.IdentityHashMap[AnyRef, String]()

  def of(x: Any): String = x match {
    case r: AnyRef if memo.containsKey(r) => memo.get(r)
    case p: Product with AnyRef =>
      val parts = p.productIterator.map(of).mkString(",")
      val k = sha(p.productPrefix + "(" + parts + ")")
      memo.put(p, k); k
    case s: Iterable[_] => s.map(of).mkString("[", ",", "]")
    case other          => String.valueOf(other)
  }

  private def sha(s: String): String = {
    val d = java.security.MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"))
    d.take(12).map(b => f"${b & 0xff}%02x").mkString
  }
}
