"""DEPLOY-RELEASE-ARTIFACTS, SVC-PACKAGING — fetch the three public Maven jars the compiler App reads from the runtime
Volume, each checked against the sha256 the release's manifest pins.

The release holds no third-party binary, so the deploy fetches these itself, from the first repository configured:

1. ``CQL_DATABRICKS_MAVEN_URL``, when it is set on the machine that deploys;
2. the workspace's default Maven repository, when an admin configured one (Default package repositories: the
   ``maven-repositories`` key of the ``databricks-package-management`` secret scope), read as the deployer;
3. Maven Central.

A repository that is configured but can't be read, a failed download, or a jar whose sha256 differs from the
manifest's stops the deploy. Nothing falls through to the next repository.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/maven_jars.py --release build/release --dest <dir>
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import sys
import urllib.request
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts" / "release"))
from manifest import ReleaseError, read, sha256  # noqa: E402

MAVEN_CENTRAL = "https://repo1.maven.org/maven2"
#: Default package repositories: where a workspace admin keeps the default Maven repositories.
PACKAGE_SCOPE, MAVEN_KEY = "databricks-package-management", "maven-repositories"


@dataclass(frozen=True)
class Repository:
    url: str
    origin: str
    username: str = ""
    password: str = ""


def workspace_repository(workspace) -> Repository | None:
    """The workspace's default Maven repository, or None when none is configured. Raises when one may be configured
    but the deployer can't read it, since Maven Central would then quietly replace the admin's choice."""
    from databricks.sdk.errors import NotFound, PermissionDenied
    try:
        secret = workspace.secrets.get_secret(PACKAGE_SCOPE, MAVEN_KEY)
    except NotFound:
        return None
    except PermissionDenied as e:
        raise ReleaseError(f"you can't read the workspace's default Maven repository ({PACKAGE_SCOPE}/{MAVEN_KEY}): "
                           f"{e}. Ask a workspace admin for READ on that secret scope, or set "
                           "CQL_DATABRICKS_MAVEN_URL") from e
    config = json.loads(base64.b64decode(secret.value).decode())
    primary = config.get("primary_repository") or {}
    if not primary.get("url"):
        raise ReleaseError(f"{PACKAGE_SCOPE}/{MAVEN_KEY} names no primary_repository url")
    return Repository(primary["url"].rstrip("/"), "the workspace's default Maven repository",
                      primary.get("username") or "", primary.get("password") or "")


def repository(workspace, env: dict[str, str] | None = None) -> Repository:
    """The repository the jars come from, by the precedence in this module's docstring."""
    env = os.environ if env is None else env
    explicit = (env.get("CQL_DATABRICKS_MAVEN_URL") or "").rstrip("/")
    if explicit:
        return Repository(explicit, "CQL_DATABRICKS_MAVEN_URL")
    return workspace_repository(workspace) or Repository(MAVEN_CENTRAL, "Maven Central")


def _download(url: str, dest: Path, repo: Repository) -> None:
    request = urllib.request.Request(url)
    if repo.username:
        token = base64.b64encode(f"{repo.username}:{repo.password}".encode()).decode()
        request.add_header("Authorization", f"Basic {token}")
    try:
        with urllib.request.urlopen(request, timeout=300) as response, dest.open("wb") as f:
            while block := response.read(1 << 20):
                f.write(block)
    except Exception as e:  # noqa: BLE001 — a failed download stops the deploy, naming where it came from
        dest.unlink(missing_ok=True)
        raise ReleaseError(f"could not download {url} from {repo.origin}: {e}. Behind a proxy, set HTTPS_PROXY") from e


def fetch(jars: list[dict], dest: Path, repo: Repository) -> tuple[list[Path], int]:
    """Each jar into ``dest``, reusing a copy whose sha256 already matches. Returns the paths and how many were
    downloaded. Raises on any mismatch."""
    dest.mkdir(parents=True, exist_ok=True)
    out, downloaded = [], 0
    for jar in jars:
        name = Path(jar["path"]).name
        path = dest / name
        if not (path.is_file() and sha256(path) == jar["sha256"]):
            downloaded += 1
            url = f"{repo.url}/{jar['group_path']}/{jar['artifact']}/{jar['version']}/{name}"
            _download(url, path, repo)
            got = sha256(path)
            if got != jar["sha256"]:
                path.unlink()
                raise ReleaseError(f"{name} from {repo.origin} has sha256 {got}, and the release pins "
                                   f"{jar['sha256']}: not the jar this release was built and tested with")
        out.append(path)
    return out, downloaded


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--release", type=Path, default=ROOT / "build" / "release")
    parser.add_argument("--dest", type=Path, required=True)
    args = parser.parse_args(argv)

    from databricks.sdk import WorkspaceClient
    try:
        repo = repository(WorkspaceClient())
        paths, downloaded = fetch(read(args.release)["maven"], args.dest, repo)
    except ReleaseError as e:
        print(f"!!! {e}", file=sys.stderr)
        return 1
    print(f"==> {len(paths)} Maven jars, each matching the release's sha256: {downloaded} downloaded from "
          f"{repo.origin}, {len(paths) - downloaded} reused from the local cache", file=sys.stderr)
    for p in paths:
        print(p)
    return 0


if __name__ == "__main__":
    sys.exit(main())
