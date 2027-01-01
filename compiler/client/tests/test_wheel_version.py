"""SVC-WHEEL-VERSION — a build of a checkout stamps every wheel with a hash of the sources the Apps' wheels come from.

An App keeps its venv across deployments and pip skips a wheel whose version is already installed, so a
package that changed under the same version never reached the App (the agent App crashed on an import the
installed 0.1.1 lacked). Every App's code arrives as wheels at that one version, so the hash covers all of them.
"""
import importlib.util
import re
import subprocess
from pathlib import Path

import pytest

_ROOT = Path(__file__).parents[3]
spec = importlib.util.spec_from_file_location(
    'client_wheel_version', _ROOT / 'scripts/lib/client_wheel_version.py')
wheel_version_module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(wheel_version_module)

#: PEP 440 public version + local label, in the form pip writes into the wheel filename unchanged.
_STAMPED = re.compile(r'^\d+(\.\d+)*\+src[0-9a-f]{12}$')


def _checkout(tmp_path):
    root = tmp_path / 'checkout'
    (root / 'compiler/client/src/cql_databricks/compiler').mkdir(parents=True)
    (root / 'compiler/client/pyproject.toml').write_text('[project]\nname = "cql-databricks"\nversion = "0.1.1"\n')
    (root / 'compiler/client/src/cql_databricks/compiler/config.py').write_text('X = 1\n')
    (root / 'explorer/server/src/cql_databricks_explorer').mkdir(parents=True)
    (root / 'explorer/server/src/cql_databricks_explorer/app.py').write_text('A = 1\n')
    (root / 'compiler/core/src/main/scala').mkdir(parents=True)
    (root / 'compiler/core/src/main/scala/Compile.scala').write_text('object Compile\n')
    (root / 'build.gradle').write_text('plugins {}\n')
    return root


def test_version_is_the_release_plus_a_content_label(tmp_path):
    """SVC-WHEEL-VERSION — `src` keeps the label from being an all-digit one PEP 440 would renormalize."""
    version = wheel_version_module.wheel_version(_checkout(tmp_path))
    assert version.startswith('0.1.1+src')
    assert _STAMPED.match(version)


@pytest.mark.parametrize('source', [
    'compiler/client/src/cql_databricks/compiler/config.py',  # the client wheel
    'explorer/server/src/cql_databricks_explorer/app.py',      # the Explorer App's wheel
    'compiler/core/src/main/scala/Compile.scala',              # a jar in the compiler App's wheel
    'build.gradle',                                            # how those jars are built
])
def test_a_changed_source_of_any_app_wheel_changes_the_version(tmp_path, source):
    """SVC-WHEEL-VERSION — the failure: new code under an unchanged version, in whichever App's wheel it ships."""
    root = _checkout(tmp_path)
    before = wheel_version_module.wheel_version(root)
    (root / source).write_text((root / source).read_text() + '// changed\n')
    assert wheel_version_module.wheel_version(root) != before


def test_added_file_changes_the_version(tmp_path):
    """SVC-WHEEL-VERSION — an uncommitted new module counts too."""
    root = _checkout(tmp_path)
    before = wheel_version_module.wheel_version(root)
    (root / 'compiler/client/src/cql_databricks/compiler/new_module.py').write_text('Y = 2\n')
    assert wheel_version_module.wheel_version(root) != before


def test_build_and_cache_output_do_not_change_the_version(tmp_path):
    """SVC-WHEEL-VERSION — running the tests, a local build or an npm install must not force a reinstall."""
    root = _checkout(tmp_path)
    before = wheel_version_module.wheel_version(root)
    package = root / 'compiler/client/src/cql_databricks/compiler'
    (package / '__pycache__').mkdir()
    (package / '__pycache__/config.cpython-312.pyc').write_bytes(b'\0')
    (root / 'compiler/client/src/cql_databricks.egg-info').mkdir()
    (root / 'compiler/client/src/cql_databricks.egg-info/PKG-INFO').write_text('synthetic\n')
    (root / 'compiler/core/build/libs').mkdir(parents=True)
    (root / 'compiler/core/build/libs/core.jar').write_bytes(b'\0')
    (root / 'explorer/web/node_modules/react').mkdir(parents=True)
    (root / 'explorer/web/node_modules/react/index.js').write_text('x\n')
    (root / 'explorer/server/src/cql_databricks_explorer/dist').mkdir()
    (root / 'explorer/server/src/cql_databricks_explorer/dist/index.html').write_text('<html></html>\n')
    assert wheel_version_module.wheel_version(root) == before


def test_the_real_checkout_stamps_and_the_shell_helper_agrees():
    """SVC-WHEEL-VERSION — the release build and the deploy's later steps both read the shell helper."""
    version = wheel_version_module.wheel_version(_ROOT)
    assert _STAMPED.match(version)
    shell = subprocess.run(
        ['bash', '-c', f'. "{_ROOT}/scripts/lib/client-wheel-version.sh"; unset CQL_CLIENT_WHEEL_VERSION; '
                       'client_wheel_version'], capture_output=True, text=True, check=True)
    assert shell.stdout.strip() == version


def test_the_build_and_the_deploy_use_the_stamped_version():
    """SVC-WHEEL-VERSION — neither may fall back to a plain pyproject release."""
    assert 'version="${CQL_RELEASE_VERSION:-$(client_wheel_version)}"' in (
        _ROOT / 'scripts/release/build.sh').read_text()
    text = (_ROOT / 'scripts/deploy/deploy-runtime-artifacts.sh').read_text()
    assert 'client-wheel-version.sh' in text and '--version "$(client_wheel_version)"' in text
    assert 'export CQL_CLIENT_WHEEL_VERSION' in (_ROOT / 'scripts/deploy/deploy.sh').read_text()
