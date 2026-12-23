"""One host grant for durable E09 enumeration and concurrent workers.

Reservations precede JSON/SQLite copies and worker creation. A worker owns a
bounded memory slice; all workers debit the same actual work/output counters.
This is accounting inside the existing File Creator, not a second scheduler.
"""
from __future__ import annotations

from contextlib import contextmanager
from pathlib import Path
import math
import sys
import threading
import weakref

from .contracts import Budget, OwnedFault, canonical


class CollectionResources:
    def __init__(self, budget, journal, *, maximum_record, maximum_journal,
                 maximum_entries, cancelled):
        if not isinstance(budget, Budget) or any(type(n) is not int or n <= 0
                for n in (maximum_record, maximum_journal, maximum_entries)):
            raise OwnedFault("invalid_budget", "Collection requires an actual aggregate host grant")
        self.budget, self.journal = budget, Path(journal)
        self.maximum_record, self.maximum_journal = maximum_record, maximum_journal
        self.maximum_entries, self.cancelled = maximum_entries, cancelled
        self.lock = threading.RLock()
        self.pending_work = self.pending_output = 0

    def charge(self, *, work=0, reserve=0, output=0):
        with self.lock:
            if self.cancelled():
                raise OwnedFault("cancelled", "Collection grant was cancelled")
            if self.budget.work+self.pending_work+work>self.budget.max_work or self.budget.output_bytes+self.pending_output+output>self.budget.max_outputs:
                raise OwnedFault("resource_exhausted", "Collection work/output is reserved by active native calls")
            self.budget.charge(work=work, reserve=reserve, output=output)

    @contextmanager
    def native_call(self, limits, *, worker=None):
        """Reserve effectful native work before starting it; settle afterward.

        An interrupted call without an authenticated debit spends its complete
        admitted slice. Cancellation does not erase work already performed.
        """
        with self.lock:
            self.charge()
            work=min(limits["work"],self.budget.max_work-self.budget.work-self.pending_work)
            output=min(limits["output_bytes"],self.budget.max_outputs-self.budget.output_bytes-self.pending_output)
            if worker is not None:
                worker.charge()
                work=min(work,worker.max_work-worker.work-worker._native_work)
                output=min(output,worker.max_outputs-worker.output_bytes-worker._native_output)
            if work<=0 or output<=0:
                raise OwnedFault("resource_exhausted", "Collection native grant is exhausted or reserved")
            self.pending_work+=work;self.pending_output+=output
            if worker is not None:
                worker._native_work+=work;worker._native_output+=output
        debit={"limits":{**limits,"work":work,"output_bytes":output},"work":work,"output":output}
        try:
            yield debit
        finally:
            with self.lock:
                spent_work,spent_output=debit["work"],debit["output"]
                valid=type(spent_work) is int and type(spent_output) is int and 0<=spent_work<=work and 0<=spent_output<=output
                self.pending_work-=work;self.pending_output-=output
                self.budget.work+=spent_work if valid else work
                self.budget.output_bytes+=spent_output if valid else output
                if worker is not None:
                    worker._native_work-=work;worker._native_output-=output
                    worker.work+=spent_work if valid else work
                    worker.output_bytes+=spent_output if valid else output
                if not valid:
                    raise OwnedFault("invalid_receipt", "Native call returned a debit outside its reserved grant")

    @contextmanager
    def hold(self, size):
        self.charge(reserve=size)
        try:
            yield
        finally:
            with self.lock:
                self.budget.release(size)

    def release(self,size):
        with self.lock:
            self.budget.release(size)

    @contextmanager
    def retained(self,size):
        """Admit construction first, then transfer its lifetime to a WorkItem."""
        self.charge(reserve=size)
        transferred=False
        def attach(value):
            nonlocal transferred
            if transferred:raise OwnedFault("invalid_scope","Collection allocation was transferred twice")
            weakref.finalize(value,self.release,size)
            transferred=True
            return value
        try:
            yield attach
        finally:
            if not transferred:self.release(size)

    def capacity(self, additional=0):
        if type(additional) is not int or additional < 0:
            raise OwnedFault("invalid_budget", "Invalid collection journal reservation")
        with self.lock:
            total = sum(path.stat().st_size for path in (self.journal,
                Path(str(self.journal)+"-wal"), Path(str(self.journal)+"-shm")) if path.exists())
            if total+additional > self.maximum_journal:
                raise OwnedFault("resource_exhausted", "Collection journal exceeds its storage grant",
                                 bytes=total, additional=additional)

    def extent(self, value, depth=0):
        """Conservative retained-tree and encoding bounds, without serializing.

        Repeated references are counted repeatedly. No unbounded visited set
        or speculative full copy is needed to admit an actual queue record.
        """
        self.charge(work=1)
        if depth > 128:
            raise OwnedFault("resource_exhausted", "Collection record nesting exceeds its native boundary")
        memory = sys.getsizeof(value)+64
        if value is None or type(value) is bool:
            return memory, 5
        if type(value) is int:
            return memory, max(2, (value.bit_length()+2)//3+2)
        if type(value) is float:
            if not math.isfinite(value):
                raise OwnedFault("invalid_native_record", "Collection cannot retain a nonfinite value")
            return memory, 32
        if type(value) is str:
            self.charge(work=len(value))
            return memory, 6*len(value)+2
        if type(value) in (list, tuple):
            encoded = 2+len(value)
            for child in value:
                child_memory, child_encoded = self.extent(child, depth+1)
                memory += child_memory; encoded += child_encoded
                if memory > self.budget.max_bytes:
                    raise OwnedFault("resource_exhausted", "Retained collection record exceeds aggregate memory")
            return memory, encoded
        if type(value) is dict:
            encoded = 2+2*len(value)
            for key, child in value.items():
                if type(key) is not str:
                    raise OwnedFault("invalid_native_record", "Collection record keys must be exact text")
                for part in (key, child):
                    child_memory, child_encoded = self.extent(part, depth+1)
                    memory += child_memory; encoded += child_encoded
                    if memory > self.budget.max_bytes:
                        raise OwnedFault("resource_exhausted", "Retained collection record exceeds aggregate memory")
            return memory, encoded
        raise OwnedFault("invalid_native_record", "Queue state has no canonical native JSON projection")

    @contextmanager
    def record(self, value, *, output=False):
        memory, encoded = self.extent(value)
        # Encoder text, UTF-8 bytes, SQLite binding and its page/journal copy
        # coexist. The input tree remains live until the database call returns.
        with self.hold(memory+encoded*8+65536):
            raw = canonical(value)
            if len(raw) > self.maximum_record:
                raise OwnedFault("resource_exhausted", "Collection record exceeds its admitted journal extent")
            self.charge(work=len(raw), output=len(raw) if output else 0)
            yield raw.decode("utf-8")

    @contextmanager
    def decoded(self, encoded):
        import json
        # A text SQL binding has at most four UTF-8 bytes per code point.
        # Admit that bound before making a second byte representation.
        bound = 4*len(encoded) if isinstance(encoded,str) else len(encoded)
        if len(encoded) > self.maximum_record:
            raise OwnedFault("resource_exhausted", "Retained collection row exceeds its read grant")
        with self.hold(bound*80+65536):
            size=len(encoded.encode("utf-8")) if isinstance(encoded,str) else len(encoded)
            if size>self.maximum_record:
                raise OwnedFault("resource_exhausted", "Retained collection row exceeds its UTF-8 read grant")
            self.charge(work=size)
            yield json.loads(encoded)

    def worker(self, limits, native_memory):
        if set(limits) != {"max_bytes", "max_work", "max_outputs"} or any(
                type(n) is not int or n <= 0 for n in (*limits.values(), native_memory)):
            raise OwnedFault("invalid_budget", "Collection worker needs complete explicit resource bounds")
        reserved = limits["max_bytes"]+native_memory+65536
        self.charge(reserve=reserved)
        return WorkerBudget(self, limits, reserved)


class WorkerBudget(Budget):
    def __init__(self, owner, limits, reserved):
        super().__init__(**limits, cancelled=lambda: owner.cancelled() or owner.budget.cancelled())
        self._owner, self._reserved, self._closed = owner, reserved, False
        self._native_work=self._native_output=0

    def charge(self, work=0, reserve=0, output=0):
        with self._owner.lock:
            if self._closed:
                raise OwnedFault("stale_receipt", "Collection worker grant has been released")
            if self.cancelled():
                raise OwnedFault("cancelled", "Collection worker promotion was cancelled")
            if any(type(n) is not int or n < 0 for n in (work, reserve, output)):
                raise OwnedFault("invalid_budget", "Invalid collection worker charge")
            if self.work+self._native_work+work > self.max_work or self.reservations+reserve > self.max_bytes or self.output_bytes+self._native_output+output > self.max_outputs:
                raise OwnedFault("resource_exhausted", "Collection worker exceeded its admitted slice")
            # Parent debit and local debit are one critical section. Denial
            # cannot spend one counter but leave the other unchanged.
            self._owner.charge(work=work, output=output)
            self.work += work; self.reservations += reserve; self.output_bytes += output

    def native_call(self, limits):
        return self._owner.native_call(limits,worker=self)

    def transfer_memory(self,size):
        """Transfer an actual retained value from this scope to its caller."""
        with self._owner.lock:
            if self._closed or type(size) is not int or not 0<=size<=self.max_bytes or size>self._reserved:
                raise OwnedFault("resource_exhausted","Retained collection value exceeds its admitted worker memory")
            self._reserved-=size
            return size

    def release(self, size):
        with self._owner.lock:
            super().release(size)

    def close(self):
        with self._owner.lock:
            if not self._closed:
                if self._native_work or self._native_output:
                    raise OwnedFault("invalid_scope", "An active native call still owns the collection worker grant")
                self._owner.budget.release(self._reserved)
                self._closed = True

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


class CollectionPage(dict):
    """A bounded page retains its allocation through actual row consumption."""
    def __init__(self,value,owner,memory):
        super().__init__(value)
        self.owner,self.memory=owner,memory

    def close(self):
        if self.memory:
            self.owner.release(self.memory)
            self.memory=0

    def __del__(self):
        self.close()
