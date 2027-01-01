"""SVC-PACKAGING — an App runs only what its wheels carry, so each package's wheel holds every file of the package that
git tracks, its data files as well as its modules. A file the wheel leaves out is an App that fails at import or at
its first read, after a green build. Builds each wheel from the checkout, as scripts/release/build.sh does."""
from __future__ import annotations

import subprocess
import sys
import zipfile
from pathlib import Path

import pytest

_ROOT = Path(__file__).resolve().parents[3]

#: project -> (the folder its packages sit in, the packages the wheel must carry in full).
PROJECTS = {
    "common": ("common/src", ("cql_databricks_common",)),
    "explorer/server": ("explorer/server/src", ("cql_databricks_explorer",)),
    "agent/service": ("agent/service/src", ("cql_databricks",)),
    "agent/server": ("agent/server/src", ("cql_databricks",)),
    "compiler/server/app": ("compiler/server/app/src", ("cql_databricks_compiler_app",)),
}


def _tracked(folder: str, packages: tuple[str, ...]) -> set[str]:
    listed = subprocess.run(["git", "-C", str(_ROOT / folder), "ls-files", "--", *packages], capture_output=True,
                            text=True, check=True).stdout.split()
    return {name for name in listed if "tests" not in Path(name).parts}


@pytest.mark.parametrize("project", sorted(PROJECTS))
def test_every_tracked_file_of_an_app_package_is_in_its_wheel(project, tmp_path):
    folder, packages = PROJECTS[project]
    subprocess.run([sys.executable, "-m", "pip", "wheel", "-q", "--no-build-isolation", "--no-deps", "-w",
                    str(tmp_path), str(_ROOT / project)], check=True, capture_output=True)
    [wheel] = tmp_path.glob("*.whl")
    held = set(zipfile.ZipFile(wheel).namelist())
    missing = sorted(_tracked(folder, packages) - held)
    assert not missing, f"the {project} wheel leaves out {missing}"
