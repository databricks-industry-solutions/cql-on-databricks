"""DEPLOY-SCRIPTS-PARSE — every deploy shell script parses, so a quoting slip fails here and not mid-deploy.

`stage-app.sh` embeds Python in single-quoted `python3 -c '...'` blocks: an apostrophe in a comment inside one
ends the quote, and bash then fails at that line only when the deploy reaches it.
"""
from __future__ import annotations

import subprocess
from pathlib import Path

import pytest

_DEPLOY = Path(__file__).resolve().parents[1]


@pytest.mark.parametrize("script", sorted(p.name for p in _DEPLOY.glob("*.sh")))
def test_the_script_parses(script):
    result = subprocess.run(["bash", "-n", str(_DEPLOY / script)], capture_output=True, text=True)
    assert result.returncode == 0, result.stderr
