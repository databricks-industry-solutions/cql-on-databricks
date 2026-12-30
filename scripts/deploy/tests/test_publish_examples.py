"""SVC-EXAMPLE-KNOWLEDGE, SVC-EXAMPLE-NOTEBOOKS — what `scripts/deploy/publish_examples.py` writes beside the notebooks.

The step runs against a stand-in workspace that records every call and reports a `measures` folder an earlier publish
left files in, and a published root an earlier layout left notebooks and folders in. No live workspace.
"""
from __future__ import annotations

import importlib.util
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("publish_examples", ROOT / "scripts/deploy/publish_examples.py")
publish_examples = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(publish_examples)
EXAMPLES = ROOT / "examples"
ROOT_FOLDER = "/Shared/cql_databricks/examples"
MEASURES = f"{ROOT_FOLDER}/measures"
#: What an earlier publish left in the folder: one library, its measure, and a file that is neither.
LEFT = ["ColorectalScreening.cql", "ColorectalScreening.measure.json", "ColorectalScreening.synth.json"]
#: What an earlier publish left at the top: a notebook and the masthead this one writes again, the `measures` folder, an
#: index and a notebook under names since retired, and the group folders of an earlier layout.
LEFT_AT_ROOT = [("01_getting_started", "NOTEBOOK"), ("start-here-hero.png", "FILE"), ("measures", "DIRECTORY"),
                ("start_here", "NOTEBOOK"), ("01_overview", "NOTEBOOK"),
                ("getting_started", "DIRECTORY"), ("scenarios", "DIRECTORY")]


class _Workspace:
    """Records each call as the CLI form the earlier script used, so the assertions read the same."""

    def __init__(self):
        from databricks.sdk.service.workspace import ObjectType
        self.calls = []
        left = {MEASURES: [(n, "FILE") for n in LEFT], ROOT_FOLDER: LEFT_AT_ROOT}
        listing = lambda folder: [SimpleNamespace(path=f"{folder}/{n}", object_type=ObjectType(t))  # noqa: E731
                                  for n, t in left.get(folder, [])]
        self.workspace = SimpleNamespace(
            mkdirs=lambda path: self.calls.append(["workspace", "mkdirs", path]),
            import_=lambda path, **kw: self.calls.append(["workspace", "import", path, kw["format"].value]),
            list=listing,
            delete=lambda path, recursive=False: self.calls.append(
                ["workspace", "delete", path] + (["--recursive"] if recursive else [])))


@pytest.fixture(scope="module")
def calls():
    workspace = _Workspace()
    publish_examples.publish(workspace, EXAMPLES, log=lambda _: None)
    return workspace.calls


def test_the_published_root_is_the_one_the_welcome_tour_links_to():
    """SVC-EXAMPLE-NOTEBOOKS: EXAMPLES_PATH in the welcome tour links under the root this step publishes to."""
    model = (ROOT / "explorer/web/src/welcome/steps.ts").read_text()
    assert publish_examples.ROOT_FOLDER == ROOT_FOLDER
    assert f'NOTEBOOKS_PATH = "{ROOT_FOLDER}"' in model


def _imported_under(calls, folder):
    return sorted(c[2][len(folder) + 1:] for c in calls if c[:2] == ["workspace", "import"] and c[2].startswith(f"{folder}/"))


def test_beside_the_notebooks_are_the_libraries_the_knowledge_volume_holds_and_their_measures(calls):
    """SVC-EXAMPLE-KNOWLEDGE: the same `.cql` files as the default environment's knowledge volume, `libraries/`, and
    each example measure's `.measure.json`, a FHIR `Measure` naming its library."""
    from shipped_sources.examples import volume_files

    in_volume = sorted(p[len("libraries/"):] for p in volume_files(EXAMPLES)["knowledge"] if p.startswith("libraries/"))
    measures = sorted(p.name for p in (EXAMPLES / "measures").glob("*.measure.json"))
    assert in_volume, "the knowledge volume holds no libraries"
    assert measures, "examples/measures holds no Measure resource"
    assert _imported_under(calls, MEASURES) == sorted(in_volume + measures)
    assert not any(c[:2] == ["workspace", "import-dir"] for c in calls), "a whole directory would bring its other files"


def test_each_published_measure_names_a_published_library():
    """SVC-EXAMPLE-KNOWLEDGE, DOC-OPEN-SAVE: the folder reader opens a library as a measure when a `Measure` beside it
    names it, so each published `Measure` names a library published beside it."""
    import json

    published = {path.rsplit("/", 1)[-1] for path, *_ in publish_examples.plan(EXAMPLES) if path.startswith(f"{MEASURES}/")}
    for name in (n for n in published if n.endswith(".measure.json")):
        measure = json.loads((EXAMPLES / "measures" / name).read_text())
        assert measure["resourceType"] == "Measure", name
        (library,) = measure["library"]
        assert f"{library.rsplit('/', 1)[-1]}.cql" in published, name


def _deleted(calls):
    return sorted((c[2], "--recursive" in c) for c in calls if c[:2] == ["workspace", "delete"])


def test_a_file_an_earlier_publish_left_that_is_neither_a_library_nor_a_measure_is_removed(calls):
    deleted = [d for d in _deleted(calls) if d[0].startswith(f"{MEASURES}/")]
    assert deleted == [(f"{MEASURES}/ColorectalScreening.synth.json", False)]


def test_a_notebook_or_folder_an_earlier_layout_left_at_the_top_is_removed(calls):
    """SVC-EXAMPLE-NOTEBOOKS: the published root holds the index, the notebooks, the masthead and `measures`, and
    nothing an earlier publish left; a folder goes with everything in it."""
    deleted = [d for d in _deleted(calls) if not d[0].startswith(f"{MEASURES}/")]
    assert deleted == [(f"{ROOT_FOLDER}/01_overview", False), (f"{ROOT_FOLDER}/getting_started", True),
                       (f"{ROOT_FOLDER}/scenarios", True), (f"{ROOT_FOLDER}/start_here", False)]


def test_every_notebook_is_published_at_the_top_under_its_own_name(calls):
    """SVC-EXAMPLE-NOTEBOOKS, SVC-EXAMPLE-INDEX: the index and every example, at the top of the published folder."""
    examples = sorted(p.stem for p in EXAMPLES.glob("*.ipynb"))
    assert examples, "no example notebook at the top of examples/"
    published = _imported_under(calls, ROOT_FOLDER)
    assert set(examples) | {"00_start_here"} <= set(published)
    assert not [p for p in published if "/" in p and not p.startswith("measures/")], published
