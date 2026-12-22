"""The SQL run path of ``cql()`` (EMIT-SQL-EXECUTE).

Stdlib unittest with FAKES (no pyspark, no compile host), mirroring the rest of the client suite: a fake
provider returns a ``SqlCompileResult``, a fake session records the ``spark.sql`` calls, and we assert
the statements run in order and the target is read last. The live end-to-end diff is the conformance gate.
"""
import unittest

from cql_databricks.compiler.providers import (
    CompileProvider,
    CompileRequest,
    DefineShape,
    SqlCompileResult,
    SqlStatement,
)
from cql_databricks.compiler.cql import _run_statements, _select, cql


class _FakeDataFrame:
    def __init__(self, sql):
        self.sql = sql


class _FakeSpark:
    """Records every ``sql(text)`` call and returns a marker DataFrame carrying the text."""
    class conf:  # EMIT-SQL-ANSI-MODE: a run reads the session's ANSI mode first.
        @staticmethod
        def get(key, default=None):
            return "true" if key == "spark.sql.ansi.enabled" else default


    def __init__(self):
        self.calls = []

    def sql(self, text):
        self.calls.append(text)
        return _FakeDataFrame(text)


class _FakeProvider(CompileProvider):
    def __init__(self, result: SqlCompileResult):
        self._result = result
        self.seen = None

    def compile_sql(self, request: CompileRequest) -> SqlCompileResult:
        self.seen = request
        return self._result


class _FakeLibrary:
    def __init__(self, provider):
        self.elm = "{}"
        self.context = "Patient"
        self.overrides = {}
        self.provider = provider
        self.cql = None
        self.parameters = {}


def _result():
    return SqlCompileResult(
        statements=[
            SqlStatement("__frame_base", "view", "CREATE OR REPLACE TEMP VIEW __frame_base AS SELECT 1"),
            SqlStatement("AllEncounters", "view", "CREATE OR REPLACE TEMP VIEW AllEncounters AS SELECT 2"),
            SqlStatement("Numerator", "view", "CREATE OR REPLACE TEMP VIEW Numerator AS SELECT 3"),
        ],
        target="Numerator",
        defines=["AllEncounters", "Numerator"],
        shapes=[DefineShape("AllEncounters", "AllEncounters", "relation"), DefineShape("Numerator", "Numerator", "scalar")],
    )


class SqlRunTests(unittest.TestCase):
    def test_run_statements_executes_in_order_then_select_reads_target(self):
        spark = _FakeSpark()
        _run_statements(spark, _result())
        df = _select(spark, _result().target, None, _result().shape("Numerator"))
        # Every statement ran, in order, then a final SELECT over the (quoted) target.
        self.assertEqual(spark.calls[:3], [s.sql for s in _result().statements])
        self.assertEqual(spark.calls[-1], "SELECT * FROM `Numerator`")
        self.assertEqual(df.sql, "SELECT * FROM `Numerator`")

    def test_select_identifier_is_backtick_quoted(self):
        spark = _FakeSpark()
        _select(spark, "Initial Population", None, DefineShape("Initial Population", "Initial Population", "scalar"))
        self.assertEqual(spark.calls[-1], "SELECT * FROM `Initial Population`")

    def test_exec_single_target_compiles_and_selects(self):
        provider = _FakeProvider(_result())
        spark = _FakeSpark()
        df = cql(_FakeLibrary(provider), spark=spark).exec("Numerator")
        self.assertIsNotNone(provider.seen)                 # the SQL provider path was taken
        self.assertEqual(provider.seen.target, "Numerator")
        self.assertEqual(df.sql, "SELECT * FROM `Numerator`")

    def test_exec_of_an_observation_function_sends_it_as_a_target_and_returns_its_frame(self):
        """BUILD-CLIENT-OBSERVATION: the compiler builds the function's define, so exec names it like a define."""
        fn = "Minutes To First Glucose"
        result = SqlCompileResult(
            statements=[SqlStatement(fn, "view", f"CREATE OR REPLACE TEMP VIEW `{fn}` AS SELECT 1"),
                        SqlStatement("Initial Population", "view",
                                     "CREATE OR REPLACE TEMP VIEW `Initial Population` AS SELECT 2")],
            target=fn, defines=[fn, "Initial Population"],
            shapes=[DefineShape(fn, fn, "relation"),
                    DefineShape("Initial Population", "Initial Population", "relation")])
        provider = _FakeProvider(result)
        df = cql(_FakeLibrary(provider), spark=_FakeSpark()).exec(fn)
        self.assertEqual(provider.seen.target, fn)
        self.assertEqual(df.sql, f"SELECT * FROM `{fn}`")
        frames = cql(_FakeLibrary(provider), spark=_FakeSpark()).exec(fn, "Initial Population")
        self.assertEqual(tuple(provider.seen.targets), (fn, "Initial Population"))
        self.assertEqual(frames[fn].sql, f"SELECT * FROM `{fn}`")

    def test_script_property_joins_statements(self):
        script = _result().script
        self.assertIn("CREATE OR REPLACE TEMP VIEW Numerator AS SELECT 3;", script)
        self.assertEqual(script.count(";"), 3)


if __name__ == "__main__":
    unittest.main()


class AnsiModeTests(unittest.TestCase):
    """EMIT-SQL-ANSI-MODE: a run refuses a session without ANSI mode, before it runs anything."""

    def _spark(self, value):
        spark = _FakeSpark()
        spark.conf = type("Conf", (), {"get": staticmethod(lambda key, default=None: value)})
        return spark

    def test_ansi_off_is_refused_before_any_statement(self):
        for value in ("false", None):
            spark = self._spark(value)
            # Another test reloads the providers module, so the error is matched by its class name.
            with self.assertRaises(RuntimeError) as e:
                _run_statements(spark, _result())
            self.assertEqual(type(e.exception).__name__, "CompileError")
            self.assertIn("spark.sql.ansi.enabled", str(e.exception))
            self.assertEqual(spark.calls, [])

    def test_ansi_on_runs_the_script(self):
        spark = self._spark("TRUE")
        _run_statements(spark, _result())
        self.assertEqual(spark.calls, [s.sql for s in _result().statements])
