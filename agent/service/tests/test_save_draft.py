"""AGENT-SAVE-DRAFT-LIBRARY, AGENT-EXPLORER-LINK — save_library writes a draft measure into the user's own folder,
refuses what it must, and links to the Explorer."""
from __future__ import annotations

import base64
import json
from urllib.parse import parse_qs, urlsplit

import pytest

from cql_databricks.agent.service import drafts
from cql_databricks.agent.service.drafts import DraftSaveError
from cql_databricks.compiler.folder_content import folder_libraries, folder_measure
from cql_databricks.compiler.libraries import LibraryFiles, glob_match
from cql_databricks.data_bindings import KNOWLEDGE_TAG, Corpus, Library, TaggedSchema

HOME = "/Workspace/Users/a@example.org"
EXPLORER = "https://explorer.example.org"
VS = "http://example.org/ValueSet/essential-hypertension"

BASE_CQL = f"""library BPControl version '1.0.0'
valueset "Essential Hypertension": '{VS}'
define "Initial Population": true
define "Numerator": true
"""
DRAFT_CQL = BASE_CQL.replace("library BPControl version '1.0.0'", "library BPControl130 version '0.1.0'")
BASE_MEASURE = {"resourceType": "Measure", "id": "bp", "meta": {"profile": ["x"]}, "identifier": [{"value": "CMS1"}],
                "url": "https://example.org/Measure/BPControl", "name": "BPControl", "version": "1.0.0",
                "title": "Blood pressure control", "status": "active",
                "library": ["https://example.org/Library/BPControl|1.0.0"],
                "scoring": {"coding": [{"code": "proportion"}]},
                "group": [{"population": [{"code": {"coding": [{"code": "numerator"}]},
                                           "criteria": {"language": "text/cql-identifier",
                                                        "expression": "Numerator"}}]}]}


class _Folder(LibraryFiles):
    """A workspace in memory: the reads a folder location makes, and the import's writes."""

    def __init__(self, files=None):
        self.files = dict(files or {})

    def is_dir(self, path):
        return any(p.startswith(path.rstrip("/") + "/") for p in self.files)

    def glob(self, root, pattern):
        root = root.rstrip("/")
        return sorted(p for p in self.files if p.startswith(root + "/") and glob_match(p[len(root) + 1:], pattern))

    def read_text(self, path):
        return self.files.get(path)

    def write_text(self, path, text):
        self.files[path] = text


def _corpus():
    store = TaggedSchema(tag=KNOWLEDGE_TAG, name="k", catalog="c", schema="knowledge", position=0)
    common = dict(fhir_version="4.0.1", description="", model="FHIR", data_requirements=[], knowledge=store)
    libraries = [
        Library(name="BPControl", version="1.0.0", url="https://example.org/Library/BPControl", source=BASE_CQL,
                title="Blood pressure control", kind="measure", measure=(BASE_MEASURE["url"], "1.0.0"), **common),
        Library(name="FHIRHelpers", version="4.0.1", url="https://example.org/Library/FHIRHelpers",
                source="library FHIRHelpers version '4.0.1'\n", title="", kind="library", **common),
    ]
    return Corpus(lambda sql, params: [{"resource": json.dumps(BASE_MEASURE)}], [store], libraries)


def _translate(ok=True, diagnostics=()):
    calls = []

    def translate(cql, location):
        calls.append(location)
        header = cql.split("\n", 1)[0].split()
        named = len(header) >= 4 and header[0] == "library"
        return {"library": header[1] if named else None, "version": header[3].strip("'") if named else None,
                "ok": ok, "diagnostics": list(diagnostics)}
    translate.calls = calls
    return translate


def _save(cql=DRAFT_CQL, base="BPControl", folder_files=None, translate=None, **kwargs):
    folder_files = folder_files if folder_files is not None else _Folder()
    out = drafts.save_library(cql, base, corpus=_corpus, translate=translate or _translate(),
                              files=lambda: folder_files, writer=lambda: folder_files, home=lambda: HOME,
                              explorer=lambda: EXPLORER, **kwargs)
    return out, folder_files


FOLDER = f"{HOME}/cql-drafts/BPControl130-0.1.0"


class TestSave:
    def test_a_draft_is_saved_as_a_measure_in_the_users_home(self):
        out, folder = _save()
        assert out["location"] == f"folder:{FOLDER}" and out["provenance"] == "draft"
        assert (out["library"], out["version"], out["base"]) == ("BPControl130", "0.1.0", "BPControl@1.0.0")
        assert set(out["files"]) == {f"{FOLDER}/libraries/BPControl130.cql",
                                     f"{FOLDER}/resources/library-BPControl130-0.1.0.json",
                                     f"{FOLDER}/resources/measure-BPControl130-0.1.0.json"}
        assert folder.files[f"{FOLDER}/libraries/BPControl130.cql"] == DRAFT_CQL

    def test_the_explorer_reads_the_saved_folder_as_a_measure(self):
        _, folder = _save()
        [lib] = folder_libraries(folder, FOLDER)
        assert (lib.name, lib.version, lib.kind) == ("BPControl130", "0.1.0", "measure")

    def test_the_measure_is_the_base_measure_under_the_drafts_name(self):
        _, folder = _save()
        _, measure = folder_measure(folder, FOLDER, "BPControl130", "0.1.0")
        assert measure["url"] == "https://example.org/Measure/BPControl130"
        assert (measure["name"], measure["version"], measure["status"], measure["experimental"]) == (
            "BPControl130", "0.1.0", "draft", True)
        assert measure["library"] == ["https://example.org/Library/BPControl130|0.1.0"]
        assert measure["scoring"] == BASE_MEASURE["scoring"] and measure["group"] == BASE_MEASURE["group"]
        assert measure["title"] == "Blood pressure control (draft)"
        assert {"type": "derived-from", "resource": "https://example.org/Measure/BPControl|1.0.0"} in (
            measure["relatedArtifact"])
        assert not {"id", "meta", "identifier"} & set(measure)

    def test_the_library_resource_carries_the_cql_and_its_base(self):
        _, folder = _save()
        library = json.loads(folder.files[f"{FOLDER}/resources/library-BPControl130-0.1.0.json"])
        assert base64.b64decode(library["content"][0]["data"]).decode() == DRAFT_CQL
        assert library["relatedArtifact"] == [{"type": "derived-from",
                                               "resource": "https://example.org/Library/BPControl|1.0.0"}]

    def test_a_dry_run_writes_nothing(self):
        out, folder = _save(dry_run=True)
        assert out["dryRun"] is True and "files" not in out and folder.files == {}
        assert out["link"].startswith(EXPLORER)

    def test_a_folder_the_user_names_is_used(self):
        out, folder = _save(folder=f"{HOME}/my/drafts/")
        assert out["location"] == f"folder:{HOME}/my/drafts"
        assert f"{HOME}/my/drafts/libraries/BPControl130.cql" in folder.files

    def test_an_existing_folder_translates_at_its_location(self):
        translate = _translate()
        _save(folder_files=_Folder({f"{FOLDER}/libraries/Other.cql": "library Other version '1'\n"}),
              translate=translate)
        assert translate.calls == [None, f"folder:{FOLDER}"]


class TestLink:
    def test_the_link_opens_the_draft_at_its_folder_in_the_specification(self):
        out, _ = _save(define="Numerator")
        url = urlsplit(out["link"])
        assert f"{url.scheme}://{url.netloc}{url.path}" == f"{EXPLORER}/explorer/define"
        assert parse_qs(url.query) == {"at": [f"folder:{FOLDER}"], "open": ["BPControl130@0.1.0"],
                                       "crit": ["Numerator"]}

    def test_the_link_names_no_environment(self):
        out, _ = _save()
        assert "env" not in parse_qs(urlsplit(out["link"]).query)


class TestRefusals:
    def test_a_base_not_in_the_knowledge_is_refused(self):
        with pytest.raises(DraftSaveError, match="no library 'Nope'"):
            _save(base="Nope")

    def test_a_base_that_is_not_a_measure_is_refused(self):
        with pytest.raises(DraftSaveError, match="is a library, not a measure"):
            _save(base="FHIRHelpers@4.0.1")

    def test_cql_without_a_header_is_refused(self):
        with pytest.raises(DraftSaveError, match="no library header"):
            _save(cql='define "X": true\n')

    def test_a_name_the_environment_holds_is_refused(self):
        with pytest.raises(DraftSaveError, match="holds a library named BPControl"):
            _save(cql=BASE_CQL.replace("'1.0.0'", "'2.0.0'"))

    @pytest.mark.parametrize("folder", ["/Volumes/c/s/v/drafts", "/Users/a/drafts", "drafts"])
    def test_a_folder_outside_workspace_is_refused(self, folder):
        with pytest.raises(DraftSaveError, match="not a /Workspace folder"):
            _save(folder=folder)

    def test_cql_that_does_not_translate_is_refused_naming_the_include(self):
        missing = 'Included library "MeasureCommon" version 1.0.0 is not in the environment\'s knowledge.'
        with pytest.raises(DraftSaveError, match="MeasureCommon"):
            _save(translate=_translate(ok=False, diagnostics=[missing]))

    def test_a_saved_name_and_version_is_not_replaced_unless_asked(self):
        _, folder = _save()
        with pytest.raises(DraftSaveError, match="already holds"):
            _save(folder_files=folder)
        out, folder = _save(folder_files=folder, cql=DRAFT_CQL + "// edited\n", overwrite=True)
        assert folder.files[f"{FOLDER}/libraries/BPControl130.cql"].endswith("// edited\n")

    def test_a_value_set_the_environment_does_not_use_is_refused(self):
        cql = DRAFT_CQL + "valueset \"New\": 'http://example.org/ValueSet/new'\n"
        with pytest.raises(DraftSaveError, match="ValueSet/new"):
            _save(cql=cql)
