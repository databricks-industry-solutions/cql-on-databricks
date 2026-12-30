"""RUN-ADDRESS-LOCATION, DOC-OPEN-SAVE — the Explorer reads a library from a tagged store or a workspace folder.

The folder is held in memory, standing in for the Workspace API the App reads it through as the signed-in user."""
from __future__ import annotations

import json
from types import SimpleNamespace

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cql_databricks.compiler.libraries import LibraryFiles, glob_match
from cql_databricks.data_bindings import KNOWLEDGE_TAG, Corpus, Library, TaggedSchema
from cql_databricks_explorer.specification.document import document as specification_document
from cql_databricks_explorer.specification.routes import explorer, knowledge

MEASURE = "library Measure version '1.0.0'\ndefine X: 1\n"
FOLDER = "/Workspace/Users/a@example.org/ExamplePackage"


class _Files(LibraryFiles):
    def __init__(self, files):
        self.files = files

    def is_dir(self, path):
        return any(p.startswith(path.rstrip("/") + "/") for p in self.files)

    def glob(self, root, pattern):
        root = root.rstrip("/")
        return sorted(p for p in self.files if p.startswith(root + "/") and glob_match(p[len(root) + 1:], pattern))

    def read_text(self, path):
        return self.files.get(path)


FILES = _Files({
    f"{FOLDER}/cql/Measure-1.0.0.cql": MEASURE,
    f"{FOLDER}/resources/measure-Measure-1.0.0.json": json.dumps({
        "resourceType": "Measure", "title": "Folder measure", "version": "1.0.0",
        "description": "Adults with a reading.", "publisher": "Example Steward",
        "url": "https://example.org/Measure/Measure", "library": ["https://example.org/Library/Measure"]}),
    f"{FOLDER}/resources/library-Measure-1.0.0.json": json.dumps({
        "resourceType": "Library", "name": "Measure", "version": "1.0.0",
        "dataRequirement": [{"type": "Observation"}]}),
})


def _store(schema, position):
    return TaggedSchema(tag=KNOWLEDGE_TAG, name=schema, catalog="k", schema=schema, position=position)


class _Content:
    def __init__(self):
        self.stores = [_store("first", 0), _store("second", 1)]
        self._corpus = Corpus(lambda *a: [], self.stores, [
            Library(name="Measure", version="1.0.0", url="http://x/Library/Measure", fhir_version="1.0.0",
                    source=MEASURE + "// first\n", description="", title="", kind="library", model="",
                    data_requirements=[], knowledge=self.stores[0]),
            Library(name="Other", version="2.0.0", url="http://x/Library/Other", fhir_version="2.0.0",
                    source="library Other version '2.0.0'\n", description="", title="", kind="library", model="",
                    data_requirements=[{"type": "Patient"}], knowledge=self.stores[1]),
            Library(name="Other", version="10.0.0", url="http://x/Library/Other", fhir_version="10.0.0",
                    source="library Other version '10.0.0'\n", description="", title="", kind="library", model="",
                    data_requirements=[{"type": "Patient"}], knowledge=self.stores[1]),
        ])

    def corpus(self):
        return self._corpus


def _client(monkeypatch, comment: str | None = "Example measures"):
    monkeypatch.setattr(knowledge, "user_workspace_files", lambda: FILES)
    monkeypatch.setattr(knowledge, "files_for", lambda location: FILES)
    monkeypatch.setattr(specification_document, "files_for", lambda location: FILES)
    monkeypatch.setattr(knowledge, "forwarded_identity", lambda: ("token", "a@example.org"))
    app = FastAPI()
    content = _Content()
    contents = SimpleNamespace(get=lambda name: content, reload=lambda: None,
                               knowledge_schema=lambda name: ("k", "knowledge", comment))
    app.include_router(knowledge.router(contents=contents))
    app.include_router(explorer.router(contents=contents))
    return TestClient(app)


def test_locations_give_the_environments_knowledge_with_its_comment_and_the_users_folders(monkeypatch):
    body = _client(monkeypatch).get("/api/explorer/locations").json()
    assert body["knowledge"] == {"catalog": "k", "schema": "knowledge", "description": "Example measures"}
    assert "stores" not in body
    assert body["folders"][0] == {"location": "folder:/Workspace/Users/a@example.org", "label": "My folder"}


def test_locations_omit_the_description_of_knowledge_with_no_comment(monkeypatch):
    body = _client(monkeypatch, comment=None).get("/api/explorer/locations").json()
    assert body["knowledge"] == {"catalog": "k", "schema": "knowledge"}


def test_discover_at_a_folder_lists_its_libraries_with_their_kind(monkeypatch):
    (record,) = _client(monkeypatch).get("/api/explorer/libraries/discover", params={"location": f"folder:{FOLDER}"}).json()
    assert record["id"] == {"name": "Measure", "version": "1.0.0"}
    assert (record["kind"], record["title"], record["location"]) == ("measure", "Folder measure", f"folder:{FOLDER}")


def test_discover_at_a_store_lists_only_that_store(monkeypatch):
    client = _client(monkeypatch)
    every = client.get("/api/explorer/libraries/discover").json()
    assert {r["location"] for r in every} == {"store:k.first", "store:k.second"}
    only = client.get("/api/explorer/libraries/discover", params={"location": "store:k.second"}).json()
    assert {r["id"]["name"] for r in only} == {"Other"}


def test_source_is_read_from_the_location(monkeypatch):
    client = _client(monkeypatch)
    folder = client.get("/api/explorer/libraries/Measure/1.0.0/source", params={"location": f"folder:{FOLDER}"}).json()
    assert folder == {"source": MEASURE, "path": f"{FOLDER}/cql/Measure-1.0.0.cql"}
    assert client.get("/api/explorer/libraries/Measure/1.0.0/source").json()["source"].endswith("// first\n")
    missing = client.get("/api/explorer/libraries/Measure/1.0.0/source", params={"location": "store:k.second"})
    assert missing.status_code == 404


def test_a_folder_measures_specification_and_reads_come_from_its_package_files(monkeypatch):
    client = _client(monkeypatch)
    at = {"location": f"folder:{FOLDER}"}
    spec = client.get("/api/explorer/libraries/Measure/1.0.0/specification", params=at).json()
    assert spec["overview"]["description"]["text"] == "Adults with a reading."
    assert spec["overview"]["description"]["provenance"] == "authored"
    reads = client.get("/api/explorer/libraries/Measure/1.0.0/data-requirements", params=at).json()
    assert reads == {"dataRequirements": [{"type": "Observation"}]}


def test_folder_browses_one_level_and_lists_libraries_only_where_there_is_cql(monkeypatch):
    from databricks.sdk.service.workspace import ObjectType
    listing = {
        "/Workspace/Users/a@example.org": [SimpleNamespace(path=FOLDER, object_type=ObjectType.DIRECTORY)],
        FOLDER: [SimpleNamespace(path=f"{FOLDER}/cql", object_type=ObjectType.DIRECTORY),
                 SimpleNamespace(path=f"{FOLDER}/resources", object_type=ObjectType.DIRECTORY)],
    }
    workspace = SimpleNamespace(list=lambda path: listing[path])
    monkeypatch.setattr(knowledge, "user_client", lambda: SimpleNamespace(workspace=workspace))
    client = _client(monkeypatch)
    home = client.get("/api/explorer/folders", params={"path": "/Workspace/Users/a@example.org"}).json()
    assert home["folders"] == [{"name": "ExamplePackage", "path": FOLDER}] and home["libraries"] == []
    package = client.get("/api/explorer/folders", params={"path": FOLDER}).json()
    assert [lib["id"]["name"] for lib in package["libraries"]] == ["Measure"]


def test_a_failed_data_requirements_read_says_why_rather_than_reading_as_no_requirements(monkeypatch):
    """SPEC-DATA-REQUIREMENTS, KNOWLEDGE-FAIL-LOUD — an unreadable section answers an error with its reason.
    An empty list would say "this library reads nothing", which is a claim about the library, not a failure."""
    class _Unreadable(_Files):
        def glob(self, root, pattern):
            raise PermissionError("workspace folder not readable")

    client = _client(monkeypatch)
    monkeypatch.setattr(knowledge, "files_for", lambda location: _Unreadable({}))
    response = client.get("/api/explorer/libraries/Measure/1.0.0/data-requirements", params={"location": f"folder:{FOLDER}"})
    assert response.status_code == 500
    assert response.json() == {"error": "Measure@1.0.0: workspace folder not readable"}


def test_an_include_the_folder_lacks_reads_its_data_requirements_from_knowledge(monkeypatch):
    """Data requirements follow the include order: the folder first, then tagged knowledge."""
    client = _client(monkeypatch)
    at = {"location": f"folder:{FOLDER}"}
    assert client.get("/api/explorer/libraries/Other/2.0.0/data-requirements", params=at).json() == {
        "dataRequirements": [{"type": "Patient"}]}


def test_a_name_alone_opens_the_newest_version_at_the_location(monkeypatch):
    """KNOWLEDGE-LINK-IDENTIFIER — a link with no version opens the newest, compared as versions (10.0.0 after 2.0.0),
    in the environment's knowledge, a store, or a folder; an unknown name is a 404 that says what was asked."""
    client = _client(monkeypatch)
    assert client.get("/api/explorer/libraries/Other/current").json() == {"name": "Other", "version": "10.0.0"}
    assert client.get("/api/explorer/libraries/Other/current", params={"location": "store:k.second"}).json()["version"] == "10.0.0"
    assert client.get("/api/explorer/libraries/Measure/current",
                      params={"location": f"folder:{FOLDER}"}).json() == {"name": "Measure", "version": "1.0.0"}
    missing = client.get("/api/explorer/libraries/Other/current", params={"location": "store:k.first"})
    assert missing.status_code == 404 and missing.json()["error"] == "no library Other in k.first"
    assert client.get("/api/explorer/libraries/Nope/current").json()["error"] == "no library Nope in the default environment"
