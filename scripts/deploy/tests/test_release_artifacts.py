"""DEPLOY-RELEASE-ARTIFACTS, SVC-PACKAGING — the release layout, its manifest, the fetch, the pinned Maven jars, and a
deploy that reads the release and builds nothing."""
from __future__ import annotations

import base64
import hashlib
import importlib.util
import io
import json
import sys
import tarfile
from pathlib import Path
from types import SimpleNamespace as NS

import pytest

_ROOT = Path(__file__).resolve().parents[3]


def _load(name: str, path: str):
    spec = importlib.util.spec_from_file_location(name, _ROOT / path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module  # dataclasses look their module up by name
    spec.loader.exec_module(module)
    return module


manifest = _load("manifest", "scripts/release/manifest.py")
fetch_mod = _load("fetch", "scripts/release/fetch.py")
maven = _load("maven_jars", "scripts/deploy/maven_jars.py")
channel_mod = _load("channel", "scripts/release/channel.py")
pack_mod = _load("pack", "scripts/release/pack.py")
bootstrap = _load("bootstrap", "compiler/server/deploy/bootstrap.py")


def _layout(root: Path, maven_dir: Path) -> None:
    """A release folder with one file per part, and the Maven jars bootstrap.py names in ``maven_dir``."""
    for rel in ("compiler-app/lib/compiler.jar", "runtime/cql-databricks-runtime-udf-1.jar",
                "wheels/cql_databricks-1.0-py3-none-any.whl", "visualizer-dist/index.html"):
        (root / rel).parent.mkdir(parents=True, exist_ok=True)
        (root / rel).write_bytes(rel.encode())
    maven_dir.mkdir(parents=True, exist_ok=True)
    for _, artifact, version in manifest.maven_jars():
        (maven_dir / f"{artifact}-{version}.jar").write_bytes(f"{artifact} {version}".encode())


@pytest.fixture
def release(tmp_path):
    root, maven_dir = tmp_path / "release", tmp_path / "maven-src"
    _layout(root, maven_dir)
    manifest.write(root, version="1.0", source="tag v1.0", compiler_version="1.0", maven_dir=maven_dir)
    return root, maven_dir


# ------------------------------------------------------------------ the manifest


def test_a_written_release_verifies_and_pins_each_maven_jar(release):
    root, maven_dir = release
    body = manifest.verify(root, version="1.0")
    assert set(body["files"]) == {"compiler-app/lib/compiler.jar", "runtime/cql-databricks-runtime-udf-1.jar",
                                  "wheels/cql_databricks-1.0-py3-none-any.whl", "visualizer-dist/index.html"}
    assert [m["artifact"] for m in body["maven"]] == [a for _, a, _ in manifest.maven_jars()]
    jar = body["maven"][0]
    assert jar["sha256"] == manifest.sha256(maven_dir / Path(jar["path"]).name)


@pytest.mark.parametrize("damage, message", [
    (lambda r: (r / "runtime/cql-databricks-runtime-udf-1.jar").write_bytes(b"other"), "changed runtime/"),
    (lambda r: (r / "visualizer-dist/index.html").unlink(), "missing visualizer-dist/index.html"),
    (lambda r: (r / "wheels/extra.whl").write_bytes(b"x"), "not in the manifest: wheels/extra.whl"),
])
def test_a_changed_missing_or_extra_file_fails(release, damage, message):
    root, _ = release
    damage(root)
    with pytest.raises(manifest.ReleaseError, match=message):
        manifest.verify(root)


def test_a_release_only_deploys_with_the_version_it_was_built_for(release):
    root, _ = release
    with pytest.raises(manifest.ReleaseError, match="version 1.0, and this checkout is 1.1"):
        manifest.verify(root, version="1.1")


def test_no_manifest_says_how_to_make_one(tmp_path):
    with pytest.raises(manifest.ReleaseError, match="scripts/release/build.sh"):
        manifest.verify(tmp_path)


def test_a_build_that_did_not_finish_writes_no_manifest(tmp_path):
    (tmp_path / "release" / "runtime").mkdir(parents=True)
    with pytest.raises(manifest.ReleaseError, match="did not finish"):
        manifest.write(tmp_path / "release", version="1", source="s", compiler_version="1", maven_dir=tmp_path)


# ------------------------------------------------------------------ the fetch


def _publish(release_root: Path, mirror: Path, tag: str, *, tamper: bool = False) -> None:
    """Lay out a GitHub-style release under ``mirror``: <tag>/<archive> and <tag>/SHA256SUMS."""
    folder = mirror / tag
    folder.mkdir(parents=True)
    name = fetch_mod.archive_name(tag[1:])
    with tarfile.open(folder / name, "w:gz") as archive:
        archive.add(release_root, arcname="release")
    digest = hashlib.sha256((folder / name).read_bytes()).hexdigest()
    (folder / "SHA256SUMS").write_text(f"{'0' * 64 if tamper else digest}  {name}\n")


def test_a_published_release_is_fetched_and_checked(release, tmp_path):
    root, _ = release
    _publish(root, tmp_path / "mirror", "v1.0")
    body = fetch_mod.fetch("v1.0", tmp_path / "out", base=(tmp_path / "mirror").as_uri())
    assert body["version"] == "1.0"
    manifest.verify(tmp_path / "out", version="1.0")


def test_an_archive_that_differs_from_its_checksum_is_refused_and_nothing_changes(release, tmp_path):
    root, _ = release
    _publish(root, tmp_path / "mirror", "v1.0", tamper=True)
    (tmp_path / "out").mkdir()
    (tmp_path / "out" / "kept").write_text("earlier release")
    with pytest.raises(manifest.ReleaseError, match="not the release"):
        fetch_mod.fetch("v1.0", tmp_path / "out", base=(tmp_path / "mirror").as_uri())
    assert (tmp_path / "out" / "kept").read_text() == "earlier release"


def test_a_tag_that_is_not_a_release_tag_is_refused():
    with pytest.raises(manifest.ReleaseError, match="v<version>"):
        fetch_mod.version_of("1.0")


@pytest.mark.parametrize("tag, kind", [("v0.4.0", "release"), ("v1.2.3.post1", "release"), ("v0.4.0rc1", "prerelease"),
                                       ("v0.4.0a2", "prerelease"), ("v0.4.0.dev1", "prerelease")])
def test_a_pre_release_tag_publishes_a_github_pre_release_and_any_other_tag_a_release(tag, kind):
    """DEPLOY-RELEASE-ARTIFACTS, DEPLOY-WORKSPACE-INSTALLER — the channel decides whether releases/latest/ may name it."""
    assert channel_mod.channel(tag) == kind


@pytest.mark.parametrize("tag, message", [("v0.4.0-rc.1", "normal PEP 440 form"), ("vnext", "PEP 440 version"),
                                           ("0.4.0", "v<version>")])
def test_a_tag_whose_version_no_wheel_can_carry_is_refused(tag, message):
    """DEPLOY-RELEASE-ARTIFACTS — the wheel's file name holds the normal form, so any other spelling stops the run."""
    with pytest.raises(manifest.ReleaseError, match=message):
        channel_mod.channel(tag)


def _code(path: str) -> str:
    """A script without its comment lines, so a test reads what it runs."""
    return "\n".join(l for l in (_ROOT / path).read_text().splitlines() if not l.lstrip().startswith("#"))


def test_the_release_workflow_publishes_with_the_script_a_laptop_runs():
    """DEPLOY-RELEASE-ARTIFACTS — one way to publish: the workflow runs publish.sh, then attests what it packed."""
    workflow = (_ROOT / ".github/workflows/release.yml").read_text()
    assert 'run: scripts/release/publish.sh "$GITHUB_REF_NAME"' in workflow
    assert "gh release create" not in workflow and "pypi" not in workflow.lower()
    assert workflow.index("scripts/release/publish.sh") < workflow.index("attest-build-provenance")
    assert "subject-path: build/dist/*.tar.gz" in workflow


def test_publish_checks_the_tag_and_the_checkout_before_it_builds_anything():
    """DEPLOY-RELEASE-ARTIFACTS — a release builds only from exactly its tag, as committed, and only once."""
    script = _code("scripts/release/publish.sh")
    build = script.index('"$here/scripts/release/build.sh"')
    for check in ('scripts/release/channel.py" "$tag"', "describe --tags --exact-match HEAD",
                  "status --porcelain --untracked-files=no", 'gh release view "$tag"'):
        assert script.index(check) < build, check


def test_publish_marks_a_pre_release_and_checks_what_it_published():
    """DEPLOY-RELEASE-ARTIFACTS, DEPLOY-WORKSPACE-INSTALLER — latest skips a pre-release, and the published release is
    fetched back."""
    script = _code("scripts/release/publish.sh")
    assert '[ "$kind" = prerelease ]; then flags=(--prerelease)' in script
    create = script.index('gh release create "$tag" "$dist"/*')
    assert script.index('scripts/release/pack.py"') < create < script.index('scripts/release/fetch.py" "$tag"')


@pytest.mark.parametrize("tag, message", [("vnext", "PEP 440 version"),
                                           ("v9.9.9", "this checkout is not the tag v9.9.9")])
def test_publish_refuses_a_tag_it_cannot_release_and_builds_nothing(tag, message):
    """DEPLOY-RELEASE-ARTIFACTS — the refusals come before any build, so a wrong call changes nothing."""
    import subprocess
    run = subprocess.run([str(_ROOT / "scripts/release/publish.sh"), tag], capture_output=True, text=True, timeout=60)
    assert run.returncode == 1 and message in run.stdout + run.stderr
    assert "==> release" not in run.stdout


def test_packed_files_are_what_a_deploy_of_the_tag_fetches_and_checks(release, tmp_path):
    """DEPLOY-RELEASE-ARTIFACTS — pack.py writes the archive and SHA256SUMS that fetch.py accepts, with no ._ files."""
    root, _ = release
    installer = tmp_path / "cql-databricks-installer.tar.gz"
    installer.write_bytes(b"installer")
    mirror = tmp_path / "mirror"
    files = pack_mod.pack(root, installer, mirror / "v1.0", "1.0")
    assert [f.name for f in files] == ["cql-on-databricks-1.0.tar.gz", "cql-databricks-installer.tar.gz", "SHA256SUMS"]
    with tarfile.open(files[0]) as archive:
        names = archive.getnames()
    assert all(n == "release" or n.startswith("release/") for n in names)
    assert not any(n.rsplit("/", 1)[-1].startswith("._") for n in names)
    sums = files[2].read_text()
    assert fetch_mod.expected_sum(sums, "cql-databricks-installer.tar.gz") == hashlib.sha256(b"installer").hexdigest()
    fetch_mod.fetch("v1.0", tmp_path / "out", base=mirror.as_uri())
    manifest.verify(tmp_path / "out", version="1.0")


def test_pack_refuses_a_release_of_another_version_or_a_missing_installer(release, tmp_path):
    root, _ = release
    installer = tmp_path / "cql-databricks-installer.tar.gz"
    with pytest.raises(manifest.ReleaseError, match="version 1.0"):
        pack_mod.pack(root, installer, tmp_path / "dist", "2.0")
    with pytest.raises(manifest.ReleaseError, match="installer/build.sh"):
        pack_mod.pack(root, installer, tmp_path / "dist", "1.0")


def test_each_release_attaches_the_installer_under_the_fixed_name_install_md_names():
    """DEPLOY-WORKSPACE-INSTALLER — releases/latest/download/<name> only works while the name never changes."""
    name = "cql-databricks-installer.tar.gz"
    assert f'archive="$out/{name}"' in (_ROOT / "installer/build.sh").read_text()
    assert pack_mod.INSTALLER == name
    assert f"/releases/latest/download/{name}" in (_ROOT / "INSTALL.md").read_text()


def test_a_download_that_fails_names_the_url_and_the_mirror_setting(tmp_path):
    with pytest.raises(manifest.ReleaseError, match="CQL_DATABRICKS_RELEASE_URL"):
        fetch_mod.fetch("v9.9", tmp_path / "out", base=(tmp_path / "nowhere").as_uri())


# ------------------------------------------------------------------ the Maven jars


class _Secrets:
    def __init__(self, value=None, error=None):
        self.value, self.error = value, error

    def get_secret(self, scope, key):
        assert (scope, key) == (maven.PACKAGE_SCOPE, maven.MAVEN_KEY)
        if self.error:
            raise self.error
        return NS(value=base64.b64encode(json.dumps(self.value).encode()).decode())


def _workspace(**kw):
    return NS(secrets=_Secrets(**kw))


def test_an_explicit_mirror_wins_over_the_workspace():
    repo = maven.repository(_workspace(value={"primary_repository": {"url": "https://ws"}}),
                            {"CQL_DATABRICKS_MAVEN_URL": "https://mine/"})
    assert (repo.url, repo.origin) == ("https://mine", "CQL_DATABRICKS_MAVEN_URL")


def test_the_workspaces_default_maven_repository_is_used_with_its_credentials():
    repo = maven.repository(_workspace(value={"primary_repository": {"url": "https://ws/maven/", "username": "u",
                                                                     "password": "p"}}), {})
    assert (repo.url, repo.username, repo.password) == ("https://ws/maven", "u", "p")


def test_no_workspace_repository_means_maven_central():
    from databricks.sdk.errors import NotFound
    assert maven.repository(_workspace(error=NotFound("no scope")), {}).url == maven.MAVEN_CENTRAL


def test_a_workspace_repository_the_deployer_cant_read_stops_the_deploy():
    from databricks.sdk.errors import PermissionDenied
    with pytest.raises(maven.ReleaseError, match="READ on that secret scope"):
        maven.repository(_workspace(error=PermissionDenied("no READ")), {})


def _mirror_with(tmp_path: Path, jar: dict, payload: bytes) -> maven.Repository:
    path = tmp_path / "repo" / jar["group_path"] / jar["artifact"] / jar["version"] / Path(jar["path"]).name
    path.parent.mkdir(parents=True)
    path.write_bytes(payload)
    return maven.Repository((tmp_path / "repo").as_uri(), "a test mirror")


def test_a_jar_matching_its_pin_is_fetched_and_reused(release, tmp_path):
    jar = manifest.read(release[0])["maven"][0]
    repo = _mirror_with(tmp_path, jar, f"{jar['artifact']} {jar['version']}".encode())
    [got], downloaded = maven.fetch([jar], tmp_path / "cache", repo)
    assert manifest.sha256(got) == jar["sha256"] and downloaded == 1
    gone = maven.Repository((tmp_path / "gone").as_uri(), "nowhere")
    assert maven.fetch([jar], tmp_path / "cache", gone) == ([got], 0)  # a matching copy needs no download


def test_a_jar_that_differs_from_its_pin_is_refused_and_removed(release, tmp_path):
    jar = manifest.read(release[0])["maven"][0]
    repo = _mirror_with(tmp_path, jar, b"a different jar")
    with pytest.raises(maven.ReleaseError, match="not the jar this release was built and tested with"):
        maven.fetch([jar], tmp_path / "cache", repo)
    assert not (tmp_path / "cache" / Path(jar["path"]).name).exists()


# ------------------------------------------------------------------ the JRE comes from pip


def test_the_compiler_app_takes_java_from_jdk4py(monkeypatch, tmp_path):
    java = tmp_path / "java-runtime" / "bin" / "java"
    java.parent.mkdir(parents=True)
    java.write_text("")
    monkeypatch.setitem(sys.modules, "jdk4py", NS(JAVA=java, JAVA_HOME=tmp_path / "java-runtime",
                                                  JAVA_VERSION=(21, 0, 13)))
    assert bootstrap.java_home() == str(tmp_path / "java-runtime")


def test_jdk4py_is_pinned_and_no_jre_is_downloaded_or_staged():
    requirements = (_ROOT / "compiler/server/deploy/requirements.txt").read_text()
    assert "jdk4py==21.0.13.1" in requirements
    assert all(rel.startswith("maven/") for _, rel in bootstrap.artifact_manifest())
    source = (_ROOT / "compiler/server/deploy/bootstrap.py").read_text()
    assert "CQL_DATABRICKS_JRE_URL" not in source and "temurin" not in source.lower()


# ------------------------------------------------------------------ the deploy builds nothing


@pytest.mark.parametrize("script", ["scripts/deploy/stage-compiler.sh", "scripts/deploy/stage-app.sh",
                                    "scripts/deploy/deploy-runtime-artifacts.sh"])
def test_the_staging_scripts_read_the_release_and_build_nothing(script):
    lines = [l for l in (_ROOT / script).read_text().splitlines() if not l.lstrip().startswith("#")]
    body = "\n".join(lines)
    assert 'release="$here/build/release"' in body and "manifest.py\" verify" in body
    for tool in ("gradlew", "npm ", "python3.11", "pip wheel", "curl "):
        assert tool not in body, f"{script} runs {tool}"


def test_the_function_ddl_comes_from_the_release_and_no_deploy_runs_gradle():
    """SVC-RUNTIME-UDF-UC, DEPLOY-RELEASE-ARTIFACTS — the release build writes the DDL template the deploy fills in."""
    build = (_ROOT / "scripts/release/build.sh").read_text()
    script = "\n".join(l for l in (_ROOT / "scripts/deploy/register-uc-udfs.sh").read_text().splitlines()
                       if not l.lstrip().startswith("#"))
    assert 'printUcDdl' in build and '"$out/runtime/uc-ddl.json"' in build
    assert "gradlew" not in script and '--release "$here/build/release"' in script


def test_the_deploy_prepares_the_release_before_it_stages():
    deploy = (_ROOT / "scripts/deploy/deploy.sh").read_text()
    assert deploy.index("scripts/release/prepare.sh") < deploy.index("stage-compiler.sh\"")


def test_a_release_tag_fetches_and_any_other_checkout_builds():
    prepare = (_ROOT / "scripts/release/prepare.sh").read_text()
    assert "git -C \"$here\" describe --tags --exact-match HEAD" in prepare
    assert "--untracked-files=no" in prepare
    assert prepare.index('"$here/scripts/release/fetch.py"') < prepare.index('"$here/scripts/release/build.sh"')


def test_a_source_build_leaves_the_maven_jars_in_the_deploys_cache_not_the_release():
    """DEPLOY-RELEASE-ARTIFACTS — the deploy reuses them by sha256, so a source build needs no second download."""
    build = (_ROOT / "scripts/release/build.sh").read_text()
    runtime = (_ROOT / "scripts/deploy/deploy-runtime-artifacts.sh").read_text()
    assert 'cache="$here/compiler/server/build/runtime-artifacts/maven"' in build and 'mv "$out/compiler-app/lib/$jar" "$cache/$jar"' in build
    module = (_ROOT / "scripts/deploy/runtime_artifacts.py").read_text()
    assert 'cache="$svc/build/runtime-artifacts"' in runtime and '--cache "$cache"' in runtime
    assert 'cache / "maven"' in module


def test_the_release_build_checks_the_sources_under_python_311():
    """SVC-PY311-SYNTAX — moved from staging into the one release build."""
    build = (_ROOT / "scripts/release/build.sh").read_text()
    assert 'python3.11 -m compileall -q "$here/compiler/client/src/cql_databricks"' in build
