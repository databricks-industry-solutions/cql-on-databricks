"""SVC-PACKAGING — the compiler App runs from its wheel: the launcher starts the JVM on the jars the wheel carries,
with Java from the pinned jdk4py, and refuses to start when the wheel was built without them."""
from __future__ import annotations

import importlib.util
import sys
from pathlib import Path
from types import SimpleNamespace as NS

import pytest
import yaml

_ROOT = Path(__file__).resolve().parents[3]
_PACKAGE = _ROOT / "compiler/server/app/src/cql_databricks_compiler_app"
_spec = importlib.util.spec_from_file_location("cql_databricks_compiler_app", _PACKAGE / "__init__.py")
launcher = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(launcher)


def test_the_jvm_runs_the_compiler_on_the_jars_the_wheel_carries(monkeypatch, tmp_path):
    (tmp_path / "lib").mkdir()
    (tmp_path / "lib" / "compiler.jar").write_bytes(b"jar")
    monkeypatch.setattr(launcher, "LIB", tmp_path / "lib")
    java, argv, env = launcher.command("/opt/java", "8123")
    assert java == "/opt/java/bin/java"
    assert argv[0] == java and argv[-3:] == ["-cp", str(tmp_path / "lib" / "*"), launcher.MAIN_CLASS]
    assert (env["JAVA_HOME"], env["PORT"]) == ("/opt/java", "8123")


def test_a_wheel_built_without_the_jars_refuses_to_start(monkeypatch, tmp_path):
    (tmp_path / "lib").mkdir()
    monkeypatch.setattr(launcher, "LIB", tmp_path / "lib")
    with pytest.raises(RuntimeError, match="holds no jars.*scripts/release/build.sh"):
        launcher.command("/opt/java", "8080")


def test_the_compiler_app_takes_java_from_jdk4py(monkeypatch, tmp_path):
    java = tmp_path / "java-runtime" / "bin" / "java"
    java.parent.mkdir(parents=True)
    java.write_text("")
    monkeypatch.setitem(sys.modules, "jdk4py", NS(JAVA=java, JAVA_HOME=tmp_path / "java-runtime",
                                                  JAVA_VERSION=(21, 0, 13)))
    assert launcher.java_home() == str(tmp_path / "java-runtime")


def test_the_app_runs_the_launcher_from_its_wheel_beside_a_pinned_jdk4py():
    deploy = _ROOT / "compiler/server/deploy"
    assert yaml.safe_load((deploy / "app.yaml").read_text())["command"] == ["python", "-m", "cql_databricks_compiler_app"]
    requirements = [l for l in (deploy / "requirements.txt").read_text().splitlines() if l and not l.startswith("#")]
    assert requirements[0] == "jdk4py==21.0.13.1"
    assert (_PACKAGE / "__main__.py").read_text().strip().endswith("main()")
