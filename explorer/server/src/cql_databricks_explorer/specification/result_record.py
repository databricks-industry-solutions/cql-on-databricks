"""APP-RESULT-RECORD — each user's last complete run of a request, kept in this App process's memory.

A record holds a completed selection, its counts and its steps. It is keyed by the user who ran it, the request's
identity (``request_key``: every define's fingerprint, the targets and the destination, `RUN-CLIENT-RESULT-SETS`) and
the run's reuse cutoff (`APP-CHANGE-LOG-CUTOFF`). A request that matches a record has nothing to compute that the
record does not already hold, so the run returns it after one check per schema that its tables still stand:
:func:`standing`. Each App instance keeps its own records and loses them on restart.
"""
from __future__ import annotations

from collections import OrderedDict
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from datetime import datetime
from threading import Lock

from cql_databricks.data_bindings import SqlRunner
from cql_databricks.result import MaterializedResults, StepRecord
from cql_databricks.result.store import standing as _standing

#: How many records one App instance keeps. The least recently used one goes first.
CAPACITY = 512


@dataclass(frozen=True)
class Record:
    """One completed run: its results (``MaterializedResults``, read later through a new request's session), the
    counts it returned, by target name, and the steps it took."""
    owner: str
    key: tuple
    results: MaterializedResults
    counted: Mapping[str, tuple[int, int | None]]
    steps: tuple[StepRecord, ...]

    @property
    def selection_id(self) -> str:
        return self.results.selection.selection_id


def record_key(request: str, cutoff: datetime | None) -> tuple:
    """A run matches a record only with the same request identity and the same reuse cutoff."""
    return request, cutoff.isoformat() if cutoff else None


class ResultRecords:
    """APP-RESULT-RECORD — the records of one App process, by user and key, and by user and selection."""

    def __init__(self, capacity: int = CAPACITY) -> None:
        if type(capacity) is not int or capacity < 1:
            raise ValueError("capacity must be a positive number of records")
        self._capacity = capacity
        self._records: OrderedDict[tuple[str, tuple], Record] = OrderedDict()
        self._selections: dict[tuple[str, str], tuple[str, tuple]] = {}
        self._lock = Lock()

    def put(self, record: Record) -> None:
        with self._lock:
            slot = (record.owner, record.key)
            if slot in self._records:
                self._drop(slot)
            self._records[slot] = record
            self._selections[(record.owner, record.selection_id)] = slot
            while len(self._records) > self._capacity:
                self._drop(next(iter(self._records)))

    def for_run(self, owner: str, key: tuple) -> Record | None:
        with self._lock:
            record = self._records.get((owner, key))
            if record is not None:
                self._records.move_to_end((owner, key))
            return record

    def has_selection(self, selection_id) -> bool:
        """Whether any user's record holds ``selection_id``: a request for no recorded selection sends no SQL."""
        with self._lock:
            return any(held == selection_id for _, held in self._selections)

    def for_selection(self, owner: str, selection_id: str) -> Record | None:
        with self._lock:
            slot = self._selections.get((owner, selection_id))
            return self._records.get(slot) if slot else None

    def forget(self, record: Record) -> None:
        with self._lock:
            if self._records.get((record.owner, record.key)) is record:
                self._drop((record.owner, record.key))

    def _drop(self, slot: tuple[str, tuple]) -> None:
        record = self._records.pop(slot)
        if self._selections.get((record.owner, record.selection_id)) == slot:
            del self._selections[(record.owner, record.selection_id)]


def standing(record: Record, run: SqlRunner, *, owner: str, destination: Sequence[str]) -> str | None:
    """APP-RESULT-RECORD — None when every recorded table still holds the result the record names, and ``owner`` owns
    each one in ``destination``; otherwise why not (``cql_databricks.result.store.standing``)."""
    return _standing(run, {tuple(o.result.artifact.table): (o.result.fingerprint, o.result.completed_at)
                           for o in record.results.outcomes}, owner=owner, destination=destination)
