"""DEPLOY-RELEASE-ARTIFACTS, SVC-PACKAGING — the release layout, its manifest, the fetch, and a deploy that reads the
release and builds and fetches nothing."""
from __future__ import annotations

import hashlib
import importlib.util
import io
import sys
import tarfile
from pathlib import Path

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
channel_mod = _load("channel", "scripts/release/channel.py")
pack_mod = _load("pack", "scripts/release/pack.py")


def _layout(root: Path) -> None:
    """A release folder with one file per wheel the release holds."""
    for name in manifest.WHEELS:
        rel = f"wheels/{name}-1.0-py3-none-any.whl"
        (root / rel).parent.mkdir(parents=True, exist_ok=True)
        (root / rel).write_bytes(rel.encode())


@pytest.fixture
def release(tmp_path):
    root = tmp_path / "release"
    _layout(root)
    manifest.write(root, version="1.0", source="tag v1.0", compiler_version="1.0")
    return root


# ------------------------------------------------------------------ the manifest


def test_a_written_release_verifies_and_lists_every_wheel(release):
    body = manifest.verify(release, version="1.0")
    assert set(body["files"]) == {f"wheels/{name}-1.0-py3-none-any.whl" for name in manifest.WHEELS}
    assert "maven" not in body


@pytest.mark.parametrize("damage, message", [
    (lambda r: (r / "wheels/cql_databricks_compiler_app-1.0-py3-none-any.whl").write_bytes(b"other"),
     "changed wheels/cql_databricks_compiler_app"),
    (lambda r: (r / "wheels/cql_databricks_explorer-1.0-py3-none-any.whl").unlink(),
     "missing wheels/cql_databricks_explorer"),
    (lambda r: (r / "wheels/extra.whl").write_bytes(b"x"), "not in the manifest: wheels/extra.whl"),
])
def test_a_changed_missing_or_extra_file_fails(release, damage, message):
    root = release
    damage(root)
    with pytest.raises(manifest.ReleaseError, match=message):
        manifest.verify(root)


def test_a_release_only_deploys_with_the_version_it_was_built_for(release):
    root = release
    with pytest.raises(manifest.ReleaseError, match="version 1.0, and this checkout is 1.1"):
        manifest.verify(root, version="1.1")


def test_no_manifest_says_how_to_make_one(tmp_path):
    with pytest.raises(manifest.ReleaseError, match="scripts/release/build.sh"):
        manifest.verify(tmp_path)


def test_a_build_that_did_not_finish_writes_no_manifest(tmp_path):
    (tmp_path / "release").mkdir()
    with pytest.raises(manifest.ReleaseError, match="did not finish"):
        manifest.write(tmp_path / "release", version="1", source="s", compiler_version="1")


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
    root = release
    _publish(root, tmp_path / "mirror", "v1.0")
    body = fetch_mod.fetch("v1.0", tmp_path / "out", base=(tmp_path / "mirror").as_uri())
    assert body["version"] == "1.0"
    manifest.verify(tmp_path / "out", version="1.0")


def test_an_archive_that_differs_from_its_checksum_is_refused_and_nothing_changes(release, tmp_path):
    root = release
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
    root = release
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
    root = release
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


# ------------------------------------------------------------------ the deploy builds nothing


@pytest.mark.parametrize("script", ["scripts/deploy/stage-app.sh", "scripts/deploy/deploy-runtime-artifacts.sh"])
def test_the_staging_scripts_read_the_release_and_build_nothing(script):
    lines = [l for l in (_ROOT / script).read_text().splitlines() if not l.lstrip().startswith("#")]
    body = "\n".join(lines)
    assert 'release="$here/build/release"' in body and "manifest.py\" verify" in body
    for tool in ("gradlew", "npm ", "python3.11", "pip wheel", "-m pip install", "curl "):
        assert tool not in body, f"{script} runs {tool}"


def test_the_deploy_prepares_the_release_before_it_stages():
    deploy = (_ROOT / "scripts/deploy/deploy.sh").read_text()
    assert deploy.index("scripts/release/prepare.sh") < deploy.index('"$here/scripts/deploy/stage-app.sh"')


def test_a_release_tag_fetches_and_any_other_checkout_builds():
    prepare = (_ROOT / "scripts/release/prepare.sh").read_text()
    assert "git -C \"$here\" describe --tags --exact-match HEAD" in prepare
    assert "--untracked-files=no" in prepare
    assert prepare.index('"$here/scripts/release/fetch.py"') < prepare.index('"$here/scripts/release/build.sh"')


def test_the_release_carries_every_jar_and_the_deploy_fetches_none():
    """DEPLOY-RELEASE-ARTIFACTS, SVC-PACKAGING — the compiler App's wheel carries every jar the installDist makes, so
    nothing in the deploy reaches a Maven repository."""
    build = (_ROOT / "scripts/release/build.sh").read_text()
    assert ('cp "$here/compiler/server/build/install/compiler-app/lib/"*.jar '
            '"$compiler_app/src/cql_databricks_compiler_app/lib/"') in build
    assert 'lib/*.jar' in (_ROOT / "compiler/server/app/pyproject.toml").read_text()
    for path in ("scripts/deploy/runtime_artifacts.py", "scripts/deploy/deploy-runtime-artifacts.sh",
                 "scripts/deploy/deploy.sh", "installer/src/cql_databricks_installer/deploy.py"):
        text = (_ROOT / path).read_text()
        assert "maven" not in text.lower(), path


def test_the_release_build_checks_the_sources_under_python_311():
    """SVC-PY311-SYNTAX — moved from staging into the one release build."""
    build = (_ROOT / "scripts/release/build.sh").read_text()
    assert 'python3.11 -m compileall -q "$here/compiler/client/src/cql_databricks"' in build
