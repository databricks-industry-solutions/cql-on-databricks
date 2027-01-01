"""The compiler App's launcher (SVC-PACKAGING, SVC-COMPILE-ENDPOINT): start the JVM on the jars this package carries.

A Databricks App runs Python, not Java. The compiler App's ``requirements.txt`` installs this package from the runtime
Volume, with every jar the compiler runs on in ``lib/``, and pins ``jdk4py``, the Java runtime. ``python -m
cql_databricks_compiler_app`` then replaces itself with the JVM, so signals reach it. The compiler is Spark-free at run
time (EXEC-SQL-BACKEND): it compiles CQL and ELM to SQL text and holds no SparkSession.
"""
from __future__ import annotations

import os
from pathlib import Path

MAIN_CLASS = "com.databricks.cql.platform.compiler.CompilerServiceApp"
# Spark-on-JDK opens (build.gradle applicationDefaultJvmArgs). Inert while Spark-free, kept for safety.
JVM_OPENS = [f"--add-opens=java.base/{p}=ALL-UNNAMED"
             for p in ("java.nio", "sun.nio.ch", "java.lang", "java.util", "java.lang.invoke")]
#: The compiler's jars, which the release build copies into this package from the Gradle installDist.
LIB = Path(__file__).resolve().parent / "lib"


def java_home() -> str:
    """The Java runtime the ``jdk4py`` package installed beside this App (SVC-PACKAGING)."""
    import jdk4py
    if not jdk4py.JAVA.exists():
        raise RuntimeError(f"jdk4py installed no java at {jdk4py.JAVA}; check requirements.txt")
    print(f"[launcher] Java {'.'.join(map(str, jdk4py.JAVA_VERSION))} from jdk4py at {jdk4py.JAVA_HOME}", flush=True)
    return str(jdk4py.JAVA_HOME)


def command(home: str, port: str) -> tuple[str, list[str], dict[str, str]]:
    """The JVM's executable, arguments and environment: the compiler's main class on a classpath of ``lib/``."""
    if not any(LIB.glob("*.jar")):
        raise RuntimeError(f"{LIB} holds no jars: this package was built without the compiler's lib/ "
                           f"(scripts/release/build.sh builds it)")
    java = os.path.join(home, "bin", "java")
    return java, [java, *JVM_OPENS, "-cp", str(LIB / "*"), MAIN_CLASS], dict(os.environ, JAVA_HOME=home, PORT=port)


def main() -> None:
    port = os.environ.get("DATABRICKS_APP_PORT") or os.environ.get("PORT") or "8080"
    java, argv, env = command(java_home(), port)
    print(f"[launcher] exec {java} -cp {LIB}/* {MAIN_CLASS} on port {port}", flush=True)
    os.execve(java, argv, env)
