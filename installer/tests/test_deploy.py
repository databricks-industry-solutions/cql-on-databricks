"""DEPLOY-WORKSPACE-INSTALLER, DEPLOY-INSTALLER — a missing answer comes back as data with its choices and changes
nothing; the install runs only in a notebook; INSTALL.md tells Genie Code the calls the package has. No live
workspace."""
from __future__ import annotations

import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "installer/src"))
from cql_databricks_installer import deploy  # noqa: E402

REPORT = SimpleNamespace(catalogs=["synthetic_catalog"], warehouses=[{"id": "0123456789abcdef", "name": "Starter"}])


def test_each_missing_answer_comes_back_with_the_choices_the_workspace_offers():
    missing = deploy.answers_missing(REPORT, catalog="", sandbox_name=None, warehouse="", suggested="pat_lee")
    assert [m["answer"] for m in missing] == list(deploy.ANSWERS)
    assert [m["choices"] for m in missing] == [["synthetic_catalog"], ["pat_lee", ""], ["0123456789abcdef"]]
    assert deploy.answers_missing(REPORT, catalog="c", sandbox_name="s", warehouse="w", suggested="pat_lee") == []


def test_the_sandbox_name_is_optional_and_its_question_says_what_it_is_for():
    """DEPLOY-SANDBOX, DEPLOY-WORKSPACE-INSTALLER — "" answers the question with no name; None leaves it unanswered."""
    assert deploy.answers_missing(REPORT, catalog="c", sandbox_name="", warehouse="w", suggested="pat_lee") == []
    (asked,) = [m for m in deploy.answers_missing(REPORT, catalog="c", sandbox_name=None, warehouse="w",
                                                 suggested="pat_lee")]
    assert asked["question"].startswith("Optional:")
    assert "apart from any other install" in asked["question"] and "plain schema names" in asked["question"]


def test_a_sandbox_with_no_name_keeps_its_files_where_no_name_can_collide():
    """DEPLOY-SANDBOX — a name starts with a letter, so ``_unnamed`` is never a named sandbox's folder."""
    assert deploy.install_folder("pat_lee") == "pat_lee"
    assert deploy.install_folder("") == "_unnamed"


def test_the_install_runs_only_in_a_databricks_notebook(monkeypatch):
    monkeypatch.delenv("DATABRICKS_RUNTIME_VERSION", raising=False)
    with pytest.raises(deploy.InstallError, match="run this in a Databricks notebook"):
        deploy.install()


class _ThrottlingWorkspace:
    """A workspace whose import API answers 429 for each file's first ``refusals`` uploads, as a per-user rate limit
    does."""

    def __init__(self, refusals: int, retry_after: int | None = 2):
        self.refusals, self.retry_after = refusals, retry_after
        self.attempts: dict[str, int] = {}
        self.uploaded: dict[str, bytes] = {}
        self.workspace = self

    def delete(self, path, recursive):
        from databricks.sdk.errors import NotFound
        raise NotFound(path)

    def mkdirs(self, path):
        pass

    def upload(self, path, content, *, format, overwrite):
        from databricks.sdk.errors import ResourceExhausted
        self.attempts[path] = self.attempts.get(path, 0) + 1
        if self.attempts[path] <= self.refusals:
            raise ResourceExhausted("Too many requests", retry_after_secs=self.retry_after)
        self.uploaded[path] = content


def _sources(tmp_path: Path) -> Path:
    (tmp_path / "app/static").mkdir(parents=True)
    (tmp_path / "app/app.yaml").write_text("command: []\n")
    (tmp_path / "app/static/index.html").write_text("<html></html>\n")
    return tmp_path / "app"


def test_a_rate_limited_upload_waits_as_asked_and_uploads_every_file(tmp_path):
    """DEPLOY-WORKSPACE-INSTALLER — the SDK sends an upload only once, so the installer retries a 429 itself after the
    wait its Retry-After asks for, rather than failing the install on the first throttled file."""
    workspace, waits = _ThrottlingWorkspace(refusals=2), []
    assert deploy._upload_tree(workspace, _sources(tmp_path), "/Users/u/files/app", sleep=waits.append) == 2
    assert workspace.uploaded == {"/Users/u/files/app/app.yaml": b"command: []\n",
                                  "/Users/u/files/app/static/index.html": b"<html></html>\n"}
    assert set(workspace.attempts.values()) == {3}
    assert len(waits) == 4 and all(2 <= w < 3 for w in waits)


def test_a_rate_limit_that_outlasts_the_wait_fails_the_install_with_the_file(tmp_path):
    """DEPLOY-WORKSPACE-INSTALLER — a 429 that doesn't clear stops the install with a typed error that includes the
    file, after waiting no more than THROTTLE_WAIT_SECONDS for it."""
    workspace, waits = _ThrottlingWorkspace(refusals=10**6, retry_after=None), []
    with pytest.raises(deploy.InstallError, match=r"refused to take /Users/u/files/app/\S+ .*too many requests"):
        deploy._upload_tree(workspace, _sources(tmp_path), "/Users/u/files/app", sleep=waits.append)
    assert workspace.uploaded == {}
    assert sum(waits) <= 2 * deploy.THROTTLE_WAIT_SECONDS


def test_install_md_gives_genie_code_the_calls_the_package_has():
    """DEPLOY-INSTALLER, DEPLOY-WORKSPACE-INSTALLER — the cells INSTALL.md lists install the newest release's installer from
    GitHub and name install()'s arguments."""
    guide = (ROOT / "INSTALL.md").read_text()
    section = guide.split("## In Databricks", 1)[1].split("\n## ", 1)[0]
    pip = next(l for l in section.splitlines() if l.startswith("%pip install "))
    assert pip == ("%pip install https://github.com/databricks-industry-solutions/cql-on-databricks/releases/latest/download/"
                   "cql-databricks-installer.tar.gz")
    assert "dbutils.library.restartPython()" in section
    assert "from cql_databricks_installer import install" in section
    for answer in deploy.ANSWERS:
        assert f"{answer}=" in section
    assert guide.index("## In Databricks") < guide.index("## Install")


def _fake_steps(monkeypatch, tmp_path, *, load, make_apps):
    """Every step of ``_deploy`` faked to record its order; ``load`` stands in for the example data and ``make_apps`` for
    making the Apps. Returns the recorded events and the call that runs the deploy."""
    import threading
    from types import ModuleType

    events, lock = [], threading.Lock()

    def note(what):
        with lock:
            events.append(what)

    def module(name, **functions):
        fake = ModuleType(name)
        for attr, fn in functions.items():
            setattr(fake, attr, fn)
        monkeypatch.setitem(sys.modules, name, fake)

    quiet = lambda *a, **k: None  # noqa: E731
    module("app_grants", run=lambda *a, **k: note("grants"))
    module("base_environment", publish=quiet)
    module("check_app_user_authorization", check=lambda *a, **k: [])
    module("publish_examples", publish=quiet)
    module("publish_skills", publish_own=lambda *a, **k: note("skills"))
    module("runtime_artifacts", populate=quiet)
    monkeypatch.setattr(deploy, "_stage", quiet)
    monkeypatch.setattr(deploy, "_upload_tree", lambda *a, **k: 2)
    monkeypatch.setattr(deploy, "_spark", lambda: "spark")
    monkeypatch.setattr(deploy.payload_mod, "load_script", lambda *a: SimpleNamespace(provision=load))
    for name in ("ensure_schema", "ensure_volume", "ensure_job"):
        monkeypatch.setattr(deploy.bundle_mod, name, quiet)
    monkeypatch.setattr(deploy.bundle_mod, "ensure_apps", make_apps)
    monkeypatch.setattr(deploy.bundle_mod, "start_and_deploy", lambda *a, **k: note("started"))
    first_run = SimpleNamespace(run_measure=lambda *a, **k: (note("first run"), ({"Numerator": 1}, 1.0))[1],
                                summary=lambda *a: [], welcome_url=lambda url: url + "/welcome")
    workspace = SimpleNamespace(files=None, apps=SimpleNamespace(get=lambda name: SimpleNamespace(url="https://x")))
    bundle = deploy.bundle_mod.load(ROOT)

    def run():
        return deploy._deploy(workspace, tmp_path, "0.4.4", bundle, user="pat@synthetic.example",
                              catalog="synthetic_catalog", sandbox_name="", warehouse="w", first_run=first_run)
    return events, note, run


def test_the_example_data_loads_beside_the_apps_steps(monkeypatch, tmp_path):
    """DEPLOY-WORKSPACE-INSTALLER, DEPLOY-DEFAULT-ENVIRONMENT — making the Apps waits for their compute, so the example
    data loads meanwhile, and the first run waits for both."""
    import threading
    loading = threading.Event()

    def load(*a, **k):
        note("load started")
        loading.set()
        return "synthetic-population", {"Patient": 10}

    def make_apps(workspace, specs):
        assert loading.wait(5), "the example data did not start loading beside the Apps' steps"
        note("apps made")
        return {key: f"sp-{key}" for key in specs}

    events, note, run = _fake_steps(monkeypatch, tmp_path, load=load, make_apps=make_apps)
    result = run()
    assert events.index("load started") < events.index("apps made") < events.index("first run")
    assert events.index("skills") < events.index("first run")
    assert result["environment"] == "synthetic-population" and result["counts"] == {"Numerator": 1}


def test_a_failed_step_waits_for_the_example_data_and_then_fails_the_install(monkeypatch, tmp_path):
    """DEPLOY-WORKSPACE-INSTALLER — the load is never left writing under a second attempt, and the step's error stands."""
    import time as clock

    def load(*a, **k):
        clock.sleep(0.2)
        note("load finished")
        return "synthetic-population", {}

    def make_apps(workspace, specs):
        raise RuntimeError("the App cql-databricks-compiler's compute failed: quota")

    events, note, run = _fake_steps(monkeypatch, tmp_path, load=load, make_apps=make_apps)
    with pytest.raises(RuntimeError, match="compute failed: quota"):
        run()
    assert events == ["load finished"]


def test_a_failed_example_data_load_fails_the_install_before_the_first_run(monkeypatch, tmp_path):
    """DEPLOY-DEFAULT-ENVIRONMENT — the load's own error is what the install raises."""
    def load(*a, **k):
        raise ValueError("a shared deploy needs users_group")

    events, note, run = _fake_steps(monkeypatch, tmp_path, load=load,
                                    make_apps=lambda workspace, specs: {key: "sp" for key in specs})
    with pytest.raises(ValueError, match="users_group"):
        run()
    assert "first run" not in events
