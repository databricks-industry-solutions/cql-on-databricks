"""DEPLOY-FIRST-RUN — end the deploy on a result: run one example measure over the default environment, as the
deployer, on the warehouse, then print its counts, how long it took, and the link to the Visualizer's welcome page.

The run is the agent's ``run_cql`` path (``run_inline``, ``CLIENT-INLINE-WAREHOUSE``): temporary views, nothing kept.
It reaches the compiler App as the deployer, by the one sign-in its caller names. From a laptop (``profile``) that is the
deployer's own sign-in from the CLI profile, sent as the bearer the App accepts, as ``scripts/test.sh integration``
does: a local profile's token is not one the notebook path's token exchange accepts. From a Databricks notebook
(``notebook``, the workspace installer, `DEPLOY-WORKSPACE-INSTALLER`) it is the notebook path's token exchange
(`SVC-DISCOVERY-PLUGIN`). So it also proves the Apps and the runtime functions work for the deployer. Any failure exits non-zero,
which fails the deploy.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/first_run.py --catalog <uc_catalog> --runtime-schema <s> \\
        --warehouse <id> --compiler-app <name> --visualizer-app <name>
"""
from __future__ import annotations

import argparse
import sys
import time
from pathlib import Path

# At module level, so loading this module, as its test does, fails on a name the client no longer has.
from cql_databricks.compiler import RemoteProvider
from cql_databricks.compiler.providers import CredentialProvider
from cql_databricks.resolvers import EnvironmentResolver
from cql_databricks.result import run_inline
from cql_databricks_common.warehouse import user_session

#: APP-DEFAULT-EXAMPLE — the example measure the first run and the welcome page open.
MEASURE = "HypertensionBPControl"
#: The measurement period, inside the example patients' validity (provision-examples.py).
PERIOD = ("2026-01-01", "2026-12-31")
#: The populations the deploy prints, in the order a reader expects them.
POPULATIONS = ("Initial Population", "Denominator", "Denominator Exclusions", "Numerator")
#: APP-WELCOME — the Visualizer path an install links to.
WELCOME_PATH = "/welcome"

EXAMPLES = Path(__file__).resolve().parents[2] / "examples" / "measures"


def welcome_url(app_url: str) -> str:
    """APP-WELCOME — the welcome page of the Visualizer at ``app_url``."""
    if not app_url:
        raise ValueError("the Visualizer App has no URL yet; it may still be starting")
    return app_url.rstrip("/") + WELCOME_PATH


def summary(counts: dict[str, int], seconds: float) -> list[str]:
    """The lines the deploy ends on: the measure, its populations as written, and the time."""
    shown = [f"{name} {counts[name]:,}" for name in POPULATIONS if name in counts]
    if not shown:
        raise ValueError(f"{MEASURE} returned none of {', '.join(POPULATIONS)}; it returned {sorted(counts)}")
    return [f"==> {MEASURE} ran over the example patients in {seconds:.0f} s (DEPLOY-FIRST-RUN):",
            "    " + ", ".join(shown)]


def deployer_sign_in(workspace):
    """The deployer's own sign-in as request headers, from the SDK's config for the CLI profile, fresh per request."""
    class _DeployerSignIn(CredentialProvider):
        def auth_headers(self) -> dict[str, str]:
            return dict(workspace.config.authenticate())

    return _DeployerSignIn()


#: DEPLOY-FIRST-RUN — how the run reaches the compiler App: from a laptop's CLI profile, or from a Databricks notebook.
SIGN_INS = ("profile", "notebook")


def compiler_endpoint(workspace, compiler_app: str, sign_in: str):
    """The compiler App's URL and the credentials the run reaches it with, by ``sign_in`` (one of ``SIGN_INS``)."""
    if sign_in == "profile":
        url = workspace.apps.get(compiler_app).url
        if not url:
            raise ValueError(f"the compiler App {compiler_app} has no URL yet; it may still be starting")
        return url, deployer_sign_in(workspace)
    if sign_in == "notebook":
        from cql_databricks.compiler.provider import app_credentials
        return app_credentials(compiler_app, conf_hint="the compiler App's name")
    raise ValueError(f"sign_in must be one of {', '.join(SIGN_INS)}, not {sign_in!r}")


def run_measure(workspace, *, catalog: str, runtime_schema: str, warehouse: str,
                compiler_app: str, sign_in: str = "profile") -> tuple[dict[str, int], float]:
    """The example measure's population counts in the default environment, and the seconds the run took."""
    url, credentials = compiler_endpoint(workspace, compiler_app, sign_in)
    started = time.monotonic()
    session = user_session(warehouse)
    environments = EnvironmentResolver(session)
    env = environments.default()
    compiler = RemoteProvider(url, credentials, timeout=300.0)
    with run_inline(content=environments.content(env), run=session, compiler=compiler,
                    resolvers=environments.resolvers(env), cql=(EXAMPLES / f"{MEASURE}.cql").read_text(),
                    runtime_catalog=catalog, runtime_schema=runtime_schema, period=PERIOD) as run:
        counts = run.counts()
    return counts, time.monotonic() - started


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--catalog", required=True, help="uc_catalog, which holds the runtime functions")
    parser.add_argument("--runtime-schema", required=True,
                        help="uc_schema, the runtime functions' schema, prefixed in a sandbox (DEPLOY-SANDBOX)")
    parser.add_argument("--warehouse", required=True)
    parser.add_argument("--compiler-app", required=True)
    parser.add_argument("--visualizer-app", required=True)
    args = parser.parse_args(argv)

    from databricks.sdk import WorkspaceClient

    workspace = WorkspaceClient()
    counts, seconds = run_measure(workspace, catalog=args.catalog, runtime_schema=args.runtime_schema,
                                  warehouse=args.warehouse,
                                  compiler_app=args.compiler_app)
    for line in summary(counts, seconds):
        print(line)
    url = welcome_url(workspace.apps.get(args.visualizer_app).url or "")
    print(f"==> Open the Visualizer's welcome page: {url}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
