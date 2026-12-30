"""CLIENT-ENVIRONMENT-CACHE, RUN-CLIENT-REQUEST-REOPEN — one lookup per key while it is in flight.

A page's reads reach an App together, and several of them need the same slow answer: the user's environments, or the
selection they all read. Each would otherwise run the same statements on the user's session. :class:`InFlight` lets
the first caller for a key run the lookup and every caller that arrives while it runs wait for that answer, or its
error. It keeps nothing once the lookup ends, so a caller after it runs the lookup again.
"""
from __future__ import annotations

import threading
from collections.abc import Callable, Hashable
from concurrent.futures import Future
from typing import Generic, TypeVar

V = TypeVar("V")


class InFlight(Generic[V]):
    """Each key's lookup while it runs, shared by every caller for that key."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._running: dict[Hashable, Future] = {}

    def run(self, key: Hashable, lookup: Callable[[], V]) -> V:
        """``lookup()``, or the answer of the one already running for ``key``. A failed lookup raises its error in
        every caller that waited on it."""
        with self._lock:
            running = self._running.get(key)
            leads = running is None
            if leads:
                running = self._running[key] = Future()
        if not leads:
            return running.result()
        try:
            value = lookup()
        except BaseException as error:
            running.set_exception(error)
            raise
        finally:
            with self._lock:
                self._running.pop(key, None)
        running.set_result(value)
        return value
