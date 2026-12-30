"""SVC-EXAMPLE-NOTEBOOKS, SVC-EXAMPLE-INDEX, SVC-EXAMPLE-KNOWLEDGE — publish the example notebooks, their masthead, the
measure libraries they read and the measures' FHIR ``Measure`` resources to ``/Shared/cql_databricks/examples``, the
every-user copy, and remove what an earlier publish left there.

The index (``00_start_here.py``, a source notebook) and every ``.ipynb`` go to the top of the folder under their own
names, each ``.png`` beside them, and each ``examples/measures/*.cql`` and ``*.measure.json`` into ``measures/``, file
by file, so no other file in ``examples/measures`` is published. A ``Measure`` beside the library it names makes the
Explorer open that library from the folder as a measure (`DOC-OPEN-SAVE`). A file that holds a ``__CQL_*__`` placeholder
stops the step: nothing fills one in. Each publish overwrites in place, so a deploy restores the published copy to what
the release says it is. The laptop deploy (``publish-examples.sh``) and the workspace installer
(`DEPLOY-WORKSPACE-INSTALLER`) run this one step.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/publish_examples.py [--examples examples]
"""
from __future__ import annotations

import argparse
import base64
import re
import sys
from pathlib import Path

ROOT_FOLDER = "/Shared/cql_databricks/examples"
MEASURES = f"{ROOT_FOLDER}/measures"
EXAMPLES = Path(__file__).resolve().parents[2] / "examples"
_PLACEHOLDER = re.compile(rb"__CQL_[A-Z_]*__")


def plan(examples: Path) -> list[tuple[str, Path, str, str | None]]:
    """Each object to publish: ``(workspace path, file, format, language)``, in order."""
    notebooks = sorted(examples.glob("*.py")) + sorted(examples.glob("*.ipynb"))
    libraries = sorted((examples / "measures").glob("*.cql"))
    if not libraries:
        raise ValueError(f"no CQL library in {examples / 'measures'}: the notebooks cannot run without them")
    measures = sorted((examples / "measures").glob("*.measure.json"))
    out = []
    for f in notebooks:
        if _PLACEHOLDER.search(f.read_bytes()):
            raise ValueError(f"{f.name} holds a placeholder, which nothing fills in")
        out.append((f"{ROOT_FOLDER}/{f.stem}", f, "SOURCE" if f.suffix == ".py" else "JUPYTER",
                    "PYTHON" if f.suffix == ".py" else None))
    out += [(f"{ROOT_FOLDER}/{f.name}", f, "AUTO", None) for f in sorted(examples.glob("*.png"))]
    out += [(f"{MEASURES}/{f.name}", f, "AUTO", None) for f in libraries + measures]
    return out


def _import(workspace, path: str, file: Path, fmt: str, language: str | None) -> None:
    from databricks.sdk.service.workspace import ImportFormat, Language

    workspace.workspace.import_(path, content=base64.b64encode(file.read_bytes()).decode(),
                                format=ImportFormat(fmt), language=Language(language) if language else None,
                                overwrite=True)


def _remove_others(workspace, folder: str, keep: set[str], log) -> None:
    """Delete each object in ``folder`` whose name is not in ``keep``; a folder goes with everything in it."""
    from databricks.sdk.service.workspace import ObjectType

    for entry in workspace.workspace.list(folder):
        if entry.path.rsplit("/", 1)[-1] not in keep:
            log(f"    x  {entry.path}")
            workspace.workspace.delete(entry.path, recursive=entry.object_type == ObjectType.DIRECTORY)


def publish(workspace, examples: Path = EXAMPLES, log=print) -> int:
    """SVC-EXAMPLE-NOTEBOOKS — publish every example and remove what an earlier publish left. Returns how many."""
    planned = plan(examples)
    workspace.workspace.mkdirs(ROOT_FOLDER)
    workspace.workspace.mkdirs(MEASURES)
    for path, file, fmt, language in planned:
        log(f"    -> {path}")
        _import(workspace, path, file, fmt, language)
    _remove_others(workspace, MEASURES, {p.rsplit("/", 1)[-1] for p, *_ in planned if p.startswith(f"{MEASURES}/")}, log)
    _remove_others(workspace, ROOT_FOLDER,
                   {p.rsplit("/", 1)[-1] for p, *_ in planned if not p.startswith(f"{MEASURES}/")} | {"measures"}, log)
    return len(planned)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--examples", type=Path, default=EXAMPLES)
    args = parser.parse_args(argv)
    from databricks.sdk import WorkspaceClient
    try:
        n = publish(WorkspaceClient(), args.examples)
    except ValueError as error:
        print(f"!!! {error}", file=sys.stderr)
        return 1
    print(f"==> done. {n} examples published at {ROOT_FOLDER} (readable + runnable by every workspace user).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
