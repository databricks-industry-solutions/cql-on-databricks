"""DATA-ENVIRONMENT-LAYOUT — where one environment's knowledge is.

An environment's knowledge is its ``library`` and ``measure`` tables, found by their role tag (`CLIENT-ENVIRONMENT`).
:class:`TaggedSchema` names the schema that holds ``library``, the kind of content it holds and the environment it
belongs to, so a library read from it can say where it came from, and each table where it sits, which may be another
schema.
"""
from __future__ import annotations

from dataclasses import dataclass

#: The kinds of content schema: an environment's knowledge (``layout.KNOWLEDGE``) and terminology
#: (``layout.TERMINOLOGY``).
KNOWLEDGE_TAG = "cql_databricks_knowledge"
TERMINOLOGY_TAG = "cql_databricks_terminology"


@dataclass(frozen=True)
class TaggedSchema:
    """One content schema: its kind (``tag``), the environment's name, and where it is."""
    tag: str
    name: str
    catalog: str
    schema: str
    position: int = 0
    #: ``(name, (catalog, schema, table))`` for each table that sits elsewhere than ``schema``, or has another name.
    tables: tuple[tuple[str, tuple[str, str, str]], ...] = ()

    @property
    def fqn(self) -> str:
        return f"`{self.catalog}`.`{self.schema}`"

    def table(self, name: str) -> str:
        """The table ``name`` (``library`` or ``measure``), quoted."""
        where = dict(self.tables).get(name)
        if where is not None:
            return ".".join("`" + part.replace("`", "``") + "`" for part in where)
        return f"{self.fqn}.`{name}`"

    def to_dict(self) -> dict[str, str]:
        return {"tag": self.tag, "name": self.name, "catalog": self.catalog, "schema": self.schema}
