"""CQL on Databricks, installed from a Databricks notebook (DEPLOY-WORKSPACE-INSTALLER).

    %pip install cql-databricks-installer
    dbutils.library.restartPython()

    from cql_databricks_installer import install
    install()                     # lists each missing answer and its choices, and changes nothing
    install(catalog="...", sandbox_name="...", warehouse="...")

See ``deploy.install`` and ``deploy.uninstall``.
"""
from __future__ import annotations

from .deploy import InstallError, install, uninstall

__all__ = ["InstallError", "install", "uninstall"]
