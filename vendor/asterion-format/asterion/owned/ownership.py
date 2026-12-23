"""Explicit retained native-value lifetimes under a shared host memory grant."""
from __future__ import annotations

from dataclasses import fields,is_dataclass
import sys

from .contracts import OwnedFault


def inventory(value):
    """Count actual storage once across tensor/array views and object aliases."""
    entries={}
    visited=set()
    def visit(item):
        identity=id(item)
        if identity in visited:return
        visited.add(identity)
        entries[("object",identity)]=sys.getsizeof(item)
        if hasattr(item,"detach") and hasattr(item,"untyped_storage"):
            if str(item.layout)!="torch.strided" or item.is_quantized:
                raise OwnedFault("unsupported_residency","An acquired sparse/quantized representation needs its actual storage inventory")
            storage=item.untyped_storage()
            entries[("tensor-storage",str(item.device),storage.data_ptr(),storage.nbytes())]=storage.nbytes()
            return
        if hasattr(item,"dtype") and hasattr(item,"__array_interface__"):
            import numpy as np
            array=np.asarray(item)
            if array.dtype.hasobject:
                raise OwnedFault("invalid_native_value","Object arrays cannot hide native retained storage")
            if array.base is not None:
                visit(array.base)
            else:
                # ndarray.__sizeof__ already includes an owned data buffer.
                # Record that allocation as a separate storage identity so
                # views and their root array cannot duplicate the payload.
                entries[("object",identity)]=max(0,sys.getsizeof(item)-array.nbytes)
                entries[("numpy-storage",array.__array_interface__["data"][0],array.nbytes)]=array.nbytes
            return
        if isinstance(item,dict):
            for key,child in item.items():visit(key);visit(child)
        elif isinstance(item,(list,tuple,set,frozenset)):
            for child in item:visit(child)
        elif is_dataclass(item):
            for field in fields(item):
                if not field.name.startswith("_"):visit(getattr(item,field.name))
        elif isinstance(item,memoryview):
            visit(item.obj)
    visit(value)
    return entries


class MemoryOwner:
    """Hold actual native objects until close; aliases share one reservation.

    This is storage ownership, not a garbage-collector estimate. Owners pin
    their roots and must be closed by the host/result consumer. An explicit
    `credit` transfers an already admitted allocation from a numerical scope;
    it never creates additional memory authority.
    """
    def __init__(self,budget):
        self.budget,self.roots,self.keys,self.closed=budget,[],set(),False
        if not hasattr(budget,"_owned_storage"):budget._owned_storage={}

    def claim(self,value,*,credit=0):
        if self.closed or type(credit) is not int or credit<0 or credit>self.budget.reservations:
            raise OwnedFault("invalid_budget","Retained native ownership/credit is no longer live")
        actual=inventory(value)
        registry=self.budget._owned_storage
        keys=set(actual)-self.keys
        # A retained list/dict may have grown between source operations. Its
        # identity is stable but its real allocation is not. Reconcile all
        # live inventoried keys, including ones this owner already holds.
        delta=sum(amount-(registry[key][0] if key in registry else 0) for key,amount in actual.items())
        if delta>credit:self.budget.charge(reserve=delta-credit)
        elif credit>delta:self.budget.release(credit-delta)
        for key,amount in actual.items():
            if key in registry:registry[key][0]=amount
        for key in keys:
            if key in registry:
                registry[key][1]+=1
            else:registry[key]=[actual[key],1]
        self.keys.update(keys)
        if not any(root is value for root in self.roots):self.roots.append(value)
        return value

    def close(self):
        if self.closed:return
        registry=self.budget._owned_storage
        release=0
        for key in self.keys:
            row=registry[key];row[1]-=1
            if row[1]==0:
                release+=row[0];del registry[key]
        self.keys.clear();self.roots.clear();self.closed=True
        self.budget.release(release)

    def __enter__(self):return self
    def __exit__(self,*failure):self.close()
