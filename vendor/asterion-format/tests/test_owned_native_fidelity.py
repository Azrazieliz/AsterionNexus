"""Future exact representation and retained-lifetime checks; never executed here."""
from dataclasses import dataclass
from io import BytesIO
from pathlib import Path
import struct
import unittest
import zipfile

import numpy as np
import torch

from asterion.owned.bundle import OwnedBundle
from asterion.owned.contracts import Budget,OwnedFault
from asterion.owned.data import numeric_archive
from asterion.owned.native_backend import native_value,tensor_values
from asterion.owned.ownership import MemoryOwner


class NativeFidelity(unittest.TestCase):
    def test_exact_wide_integer_and_binary64_arrays_survive_native_transport(self):
        values={"ids":np.asarray([2**64-1,2**64-2],dtype=np.uint64),
            "controls":np.asarray([1.,1.+2.**-50,-0.],dtype=np.float64)}
        encoded=native_value(values)
        self.assertNotEqual(encoded["ids"]["values"][0],encoded["ids"]["values"][1])
        decoded=tensor_values(encoded)
        for key in values:
            self.assertEqual(decoded[key].dtype,values[key].dtype)
            self.assertEqual(decoded[key].tobytes(),values[key].tobytes())

    def test_dataclass_nonleaf_tensor_is_serialized_without_deepcopy_or_dtype_change(self):
        @dataclass
        class Candidate:
            state:object
        source=torch.tensor([1.+2.**-50],dtype=torch.float64,requires_grad=True)
        actual=source*2
        encoded=native_value(Candidate(actual))
        self.assertEqual(encoded["state"]["dtype"],"float64")
        self.assertEqual(encoded["state"]["values"],[2.+2.**-49])
        self.assertTrue(actual.requires_grad)

    def test_parameter_identity_detects_sub_float32_changes_and_shape(self):
        model=torch.nn.Module()
        model.register_buffer("native",torch.tensor([1.,1.+2.**-50],dtype=torch.float64))
        bundle=OwnedBundle(model,{},Path("."),"unaccepted-test-state")
        before=bundle.parameter_digest(maximum_block_bytes=8)
        model.native[1]=1.+2.**-49
        self.assertNotEqual(before,bundle.parameter_digest(maximum_block_bytes=8))
        before=bundle.parameter_digest(maximum_block_bytes=8)
        model.native=model.native.reshape(1,2)
        self.assertNotEqual(before,bundle.parameter_digest(maximum_block_bytes=8))

    def test_retained_aliases_and_mutable_growth_remain_charged_until_last_owner(self):
        budget=Budget(1<<24,1<<24,1<<24)
        first,second=MemoryOwner(budget),MemoryOwner(budget)
        data=np.arange(1024,dtype=np.float64)
        record={"data":data,"receipts":[]}
        first.claim(record)
        before=budget.reservations
        second.claim(record)
        self.assertEqual(before,budget.reservations)
        record["receipts"].extend({"actual":index} for index in range(100))
        first.claim(record)
        self.assertGreater(budget.reservations,before)
        second.claim(record)
        shared=budget.reservations
        first.close()
        self.assertEqual(shared,budget.reservations)
        second.close()
        self.assertEqual(budget.reservations,0)

    def test_numeric_archive_rejects_declared_allocation_before_array_decode(self):
        description=b"{'descr': '<f8', 'fortran_order': False, 'shape': (100000000000,)}\n"
        member=b"\x93NUMPY\x01\x00"+struct.pack("<H",len(description))+description
        raw=BytesIO()
        with zipfile.ZipFile(raw,"w",compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("actual.npy",member)
        with self.assertRaises(OwnedFault) as failure:
            numeric_archive(raw.getvalue(),maximum_bytes=4096)
        self.assertEqual(failure.exception.code,"resource_exhausted")

    def test_ordinary_numeric_archive_preserves_integer_dtype_and_no_pickle(self):
        raw=BytesIO()
        expected=np.asarray([2**64-1,7],dtype=np.uint64)
        np.savez(raw,identity=expected)
        result=numeric_archive(raw.getvalue(),maximum_bytes=4096)
        self.assertEqual(result["identity"].dtype,expected.dtype)
        self.assertEqual(result["identity"].tolist(),expected.tolist())
