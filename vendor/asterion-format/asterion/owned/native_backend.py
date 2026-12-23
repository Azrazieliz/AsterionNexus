"""Concrete owned-production adapter to the existing native host C ABI.

No alternate store, process, network model or Library Engine is introduced.
All queries, clips, invocations and predicates run through the selected native
session, where exact source revisions and source-issued grants are checked.
"""
from __future__ import annotations

from dataclasses import fields, is_dataclass
from contextlib import contextmanager
from fractions import Fraction
from hashlib import sha256
import math

from .contracts import NativeHandle, NativeContext, Offer, OwnedFault, canonical


@contextmanager
def _native_grant(budget,limits):
    """Spend an effectful call's admitted slice before it can do any work.

    Collection workers share an atomic parent reservation. Ordinary invocation
    budgets reserve their own counters. A missing/invalid receipt never refunds
    work after cancellation or an interrupted native call.
    """
    if hasattr(budget,"native_call"):
        with budget.native_call(limits) as debit:
            yield debit
        return
    work,output=limits["work"],limits["output_bytes"]
    budget.charge(work=work,output=output)
    debit={"limits":dict(limits),"work":work,"output":output}
    try:
        yield debit
    finally:
        used_work,used_output=debit["work"],debit["output"]
        valid=type(used_work) is int and type(used_output) is int and 0<=used_work<=work and 0<=used_output<=output
        if not valid:
            raise OwnedFault("invalid_receipt","Native debit is outside the actual pre-admitted invocation grant")
        budget.work-=work-used_work
        budget.output_bytes-=output-used_output


def native_value(value, *, budget=None):
    """Preserve actual scalar types and tensor dtypes at the native boundary.

    A tensor is an explicitly typed record of exact represented scalar values.
    Float16/bfloat16 values are exactly representable in binary64; promotion
    for transport never changes the declared source dtype. Domain numerical
    kernels must validate or explicitly convert this representation themselves.
    When supplied, the budget retains transport allocations until its caller
    releases the request/result scope.
    """
    nested=lambda item:native_value(item,budget=budget)
    if isinstance(value, NativeHandle):
        return {"namespace": value.namespace, "revision": value.revision, "object": value.object_id,
                "native_type": value.representation, "lease": value.lease, "lease_epoch": value.lease_epoch,
                "generation": value.generation, "selector": value.selector}
    if isinstance(value, Fraction):
        return {"numerator": value.numerator, "denominator": value.denominator}
    if isinstance(value,(bytes,bytearray,memoryview)):
        extent=value.nbytes if isinstance(value,memoryview) else len(value)
        if budget is not None:budget.charge(work=extent,reserve=extent*9)
        return {"nativeBytes":list(bytes(value))}
    if is_dataclass(value):
        return {field.name:nested(getattr(value,field.name)) for field in fields(value) if not field.name.startswith("_")}
    if hasattr(value, "detach"):
        import torch
        if value.layout!=torch.strided or value.is_quantized or value.is_complex():
            raise OwnedFault("invalid_native_value","Sparse, quantized and complex values need their actual explicit native representation")
        dtype=str(value.dtype).removeprefix("torch.")
        admitted={"bool","uint8","uint16","uint32","uint64","int8","int16","int32","int64","float16","bfloat16","float32","float64"}
        if dtype not in admitted:
            raise OwnedFault("invalid_native_value","Actual tensor dtype has no exact scalar transport",dtype=dtype)
        if budget is not None:budget.charge(work=value.numel(),reserve=value.numel()*(48+value.element_size()))
        tensor=value.detach().to("cpu").contiguous()
        if tensor.is_floating_point() and not torch.isfinite(tensor).all():
            raise OwnedFault("invalid_native_value","Only finite native numerical fields may enter scalar transport")
        return {"shape":list(tensor.shape),"values":tensor.reshape(-1).tolist(),"dtype":dtype}
    if hasattr(value, "dtype") and hasattr(value, "shape"):
        import numpy as np
        array = np.asarray(value)
        if budget is not None:budget.charge(work=array.size,reserve=array.size*(48+array.dtype.itemsize))
        if array.dtype.kind not in "biuf" or array.dtype.fields is not None or array.dtype.itemsize>8 or not np.isfinite(array).all():
            raise OwnedFault("invalid_native_value", "Only actual finite numeric tensors may enter native invocation")
        return {"shape": list(array.shape), "values": array.reshape(-1).tolist(), "dtype": array.dtype.str}
    if isinstance(value, dict):
        if any(not isinstance(key, str) for key in value):
            raise OwnedFault("invalid_native_value", "Native record keys must be strings")
        if budget is not None:budget.charge(work=len(value),reserve=72*len(value))
        return {key: nested(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        if budget is not None:budget.charge(work=len(value),reserve=8*len(value))
        return [nested(item) for item in value]
    if isinstance(value, (set, frozenset)):
        if budget is not None:budget.charge(work=len(value),reserve=16*len(value))
        return sorted((nested(item) for item in value), key=canonical)
    if value is None or type(value) in (str, bool, int):
        return value
    if type(value) is float and math.isfinite(value):
        return value
    raise OwnedFault("invalid_native_value", "Value has no declared native serialization", type=type(value).__name__)


def tensor_values(value, *, budget=None):
    """Decode only explicit native tensor records, preserving other structures."""
    if isinstance(value, dict):
        if "shape" in value and "values" in value and set(value) <= {"shape", "values", "dtype"}:
            import numpy as np
            shape = value["shape"]
            if any(type(n) is not int or n < 0 for n in shape) or math.prod(shape) != len(value["values"]):
                raise OwnedFault("invalid_native_value", "Returned native tensor extent differs")
            dtype = value.get("dtype", "float32")
            if dtype=="bfloat16":
                import torch
                if budget is not None:budget.charge(work=len(value["values"]),reserve=len(value["values"])*10)
                exact=np.asarray(value["values"],dtype=np.float64)
                result=torch.tensor(value["values"],dtype=torch.bfloat16).reshape(shape)
                if not np.array_equal(result.to(torch.float64).numpy().reshape(-1),exact):
                    raise OwnedFault("invalid_native_value","Declared bfloat16 tensor contains unrepresentable values")
                return result
            dtype=np.dtype("float32" if dtype=="f32" else dtype)
            if dtype.kind not in "biuf" or dtype.fields is not None or dtype.itemsize>8:
                raise OwnedFault("invalid_native_value", "Returned native tensor dtype is unsupported")
            if budget is not None:budget.charge(work=len(value["values"]),reserve=len(value["values"])*(dtype.itemsize+8))
            if dtype.kind in "iu":
                bounds=np.iinfo(dtype)
                if any(type(item) is not int or not bounds.min<=item<=bounds.max for item in value["values"]):
                    raise OwnedFault("invalid_native_value","Exact integer values do not fit their declared native dtype")
            elif dtype.kind=="b":
                if any(type(item) is not bool for item in value["values"]):
                    raise OwnedFault("invalid_native_value","Native boolean tensor values are not actual booleans")
            result = np.asarray(value["values"], dtype=dtype).reshape(shape)
            if not np.isfinite(result).all():
                raise OwnedFault("invalid_native_value", "Returned native tensor is nonfinite")
            if dtype.kind=="f" and any(type(item) not in (int,float) or float(actual)!=item for actual,item in zip(result.reshape(-1),value["values"])):
                raise OwnedFault("invalid_native_value","Native numerical values are not exact in their declared tensor dtype")
            return result
        return {key: tensor_values(item,budget=budget) for key, item in value.items()}
    if isinstance(value, list):
        return [tensor_values(item,budget=budget) for item in value]
    return value


def metered_host_call(call,request,budget):
    """Use a real native host call inside its caller's current resource grant.

    Host-only publication/inspection calls use this same accounting boundary
    without fabricating a consumer namespace, clip or native operation offer.
    """
    budget.charge()
    limits={"work":budget.max_work-budget.work,"read_bytes":budget.max_bytes,
        "output_bytes":budget.max_outputs-budget.output_bytes,
        "memory_bytes":budget.max_bytes-budget.reservations,"depth":128,
        "branches":max(1,budget.max_work-budget.work)}
    supplied=request.get("budget",{})
    if set(supplied)-limits.keys() or any(type(value) is not int or value<=0 for value in supplied.values()):
        raise OwnedFault("invalid_budget","Native host call has an invalid explicit resource ceiling")
    limits={name:min(value,supplied.get(name,value)) for name,value in limits.items()}
    before=budget.reservations
    retained=0
    try:
        encoded=native_value({**request,"budget":limits},budget=budget)
        raw_size=len(canonical(encoded))
        budget.charge(work=raw_size,reserve=raw_size*3)
        limits["work"]=min(limits["work"],budget.max_work-budget.work)
        available=budget.max_bytes-budget.reservations
        reply_bytes=min(limits["output_bytes"],max(0,(available-65536)//160))
        if limits["work"]<=0 or reply_bytes<=0:
            raise OwnedFault("resource_exhausted","No admitted space/work remains for an actual native call and reply")
        budget.charge(reserve=reply_bytes*80+65536)
        limits["memory_bytes"]=min(limits["memory_bytes"],budget.max_bytes-budget.reservations)
        # Retained files/parameter spans spend the output grant without
        # becoming a JSON-sized host reply. Admit and enforce the actual wire
        # reply separately so a large bounded stream does not require an
        # eighty-fold in-memory copy of its retained bytes.
        encoded["maximumReplyBytes"]=reply_bytes
        limits["branches"]=min(limits["branches"],limits["work"])
        with _native_grant(budget,limits) as debit:
            encoded["budget"]=debit["limits"]
            if "maximumWork" in encoded:
                encoded["maximumWork"]=min(encoded["maximumWork"],debit["limits"]["work"])
            result=call(encoded)
            size=len(canonical(result))
            if size>reply_bytes:
                raise OwnedFault("invalid_receipt","Actual native reply exceeded its independently admitted transfer extent")
            # A host Budget receipt includes the wire/authority work around
            # the VM. The inner VM receipt remains its actual execution proof
            # but is not the complete resource debit for this host operation.
            receipt=result.get("budget",result.get("receipt",{}))
            if "work" in receipt:debit["work"]=receipt["work"]
            elif "fuel" in receipt and "hostWork" in receipt:
                debit["work"]=receipt["fuel"]+receipt["hostWork"]
            debit["output"]=max(size,receipt.get("outputBytes",size))
        budget.charge(work=size)
        # The returned value remains live after this call. Keep its bounded
        # decoded-tree allocation in the invoking scope; collection workers
        # release that scope only after using/journaling the actual result.
        retained=size*80+65536
        return result
    finally:
        budget.release(budget.reservations-before-retained)


class SessionBackend:
    def __init__(self, session, *, expected_namespace, expected_revision):
        if getattr(session, "native", False) is not True:
            raise OwnedFault("incompatible_host", "Owned production requires the actual neutral native host")
        self.session = session
        self.namespace, self.revision = expected_namespace, expected_revision
        info = session.request({"method": "capabilities"})
        if info.get("namespace") != expected_namespace or info.get("revision") != expected_revision:
            raise OwnedFault("stale_receipt", "Selected native consumer differs from its exact pin")

    def _request(self, request, budget):
        expected = self.revision if request.get("method") == "clipAttach" else request.get("revision", self.revision)
        return metered_host_call(self.session.request,{**request,"expected":expected,
            "consumerRevision":self.revision,"hostView":False},budget)

    def attach(self, *, namespace, revision, manifest_chunk, policy, budget, recipient=None):
        request = {"method": "clipAttach", "namespace": namespace, "revision": revision,
                   "manifestChunk": manifest_chunk, "policy": policy}
        if recipient is not None:
            if not isinstance(recipient, dict) or set(recipient) != {"namespace", "revision"}:
                raise OwnedFault("invalid_binding", "A reciprocal callback needs an exact already-pinned recipient")
            request["recipient"] = dict(recipient)
        result = self._request(request, budget)
        if result.get("attached") is not True or result.get("receiverUnchanged") is not True:
            raise OwnedFault("invalid_binding", "Native clip attachment did not preserve receiver state")
        return result

    def query(self, handle, selector, budget):
        if any(key in selector and selector[key] != expected for key, expected in
               (("namespace", handle.namespace), ("revision", handle.revision), ("id", handle.object_id))):
            raise OwnedFault("permission_denied", "Native query attempts to widen the supplied handle")
        request = {"operation": "get", "kind": "objects", "pointer": handle.selector,
                   **selector, "method": "nativeQuery", "namespace": handle.namespace,
                   "revision": handle.revision, "id": handle.object_id, "lease": handle.lease,
                   "lease_epoch": handle.lease_epoch, "generation": handle.generation, "selector": handle.selector}
        result = self._request(request, budget)
        return {**result, "status": "ok" if result.get("complete") else "incomplete",
                "receipt": result.get("budget"), "records": tensor_values(result.get("records", []))}

    def invoke(self, offer, inputs, budget):
        result = self._request({"method": "nativeInvoke", "namespace": offer.owner,
            "revision": offer.revision, "operation": offer.mechanism, "inputs": inputs,
            "maximumWork": budget.max_work - budget.work}, budget)
        value = result.get("result")
        if not isinstance(value, dict):
            raise OwnedFault("semantic_incompatibility", "Native producer returned no typed output role record")
        outputs = value["outputs"] if "outputs" in value else value
        if set(outputs) != set(offer.output_roles):
            raise OwnedFault("semantic_incompatibility", "Native producer output roles differ from the bound offer",
                             contract=offer.contract, expected=offer.output_roles, actual=sorted(outputs))
        return {"status": "ok", "revision": result.get("revision"), "outputs": tensor_values(outputs),
                "receipt": result.get("receipt"), "mechanism": result.get("mechanism")}

    def verify(self, predicates, state, budget):
        result = self._request({"method": "nativeVerify", "predicates": list(predicates), "state": state}, budget)
        return result["results"]

    def resource(self, handle, budget, *, maximum_bytes):
        """Read exact selected resource bytes; never reopen a clipped source."""
        query = self.query(handle, {"operation": "get", "kind": "objects", "pointer": ""}, budget)
        records = query["records"]
        if len(records) != 1:
            raise OwnedFault("unavailable_resource", "Selected native resource does not exist")
        metadata = records[0].get("payload", records[0].get("value", {}))
        size = metadata.get("size")
        if type(size) is not int or size < 0 or size > maximum_bytes:
            raise OwnedFault("resource_exhausted", "Selected native resource extent exceeds declared budget")
        budget.charge(reserve=size, work=size)
        try:
            raw = bytearray()
            if handle.namespace == self.namespace:
                if handle.revision != self.revision:
                    raise OwnedFault("stale_receipt", "Owned resource is from a different revision")
                for block in self.session.stream(handle.object_id, handle.revision):
                    budget.charge()
                    raw.extend(block)
            else:
                for start in range(0, size, 1 << 20):
                    result = self._request({"method": "nativeResourceRead", "namespace": handle.namespace,
                        "revision": handle.revision, "id": handle.object_id, "start": start,
                        "end": min(size, start + (1 << 20)), "lease": handle.lease, "lease_epoch": handle.lease_epoch,
                        "generation": handle.generation, "selector": handle.selector}, budget)
                    if result.get("revision") != handle.revision:
                        raise OwnedFault("stale_receipt", "Clipped resource range pin changed")
                    native_bytes = result["bytes"]
                    raw.extend(bytes(native_bytes["nativeBytes"] if isinstance(native_bytes, dict) else native_bytes))
            if len(raw) != size or metadata.get("sha256") and sha256(raw).hexdigest() != metadata["sha256"]:
                raise OwnedFault("corrupt_resource", "Native resource bytes differ from their exact descriptor")
            return {"bytes": bytes(raw), "metadata": metadata, "handle": handle, "sha256": sha256(raw).hexdigest()}
        finally:
            budget.release(size)

    def context(self, *, pins, handles, offers, grants, budget):
        context = NativeContext(self, dict(pins), tuple(handles), tuple(offers), frozenset(grants), budget)
        if not context.is_pinned(self.namespace, self.revision):
            raise OwnedFault("stale_receipt", "Native production context omits its exact consumer revision")
        return context
