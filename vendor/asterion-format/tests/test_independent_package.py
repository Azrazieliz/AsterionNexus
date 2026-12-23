"""Future adversarial wire-profile observations. No tests run in code-only.

Vectors are literal representation cases, not product media, learned weights,
operational sample files or evidence of any domain intelligence.
"""
import math
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.independent_package import CborDocument, Limits, crc32c, zstd_frame_extent
from asterion.owned.package_observation import compare_readers, exact_json_integer, observe_three_readers


def budget():
    return Budget(32 << 20, 10_000_000, 1 << 20)


class IndependentCanonicalWire(unittest.TestCase):
    def test_integer_float_tag_and_byte_key_distinctions_survive(self):
        grant = budget()
        # uint64 max, -1-uint64 max, float -0, integer zero, and tag 1(0).
        raw = bytes.fromhex("851bffffffffffffffff3bfffffffffffffffff9800000c100")
        with CborDocument(raw, grant) as document:
            values = document.root.value
            self.assertEqual([(node.kind, node.value) for node in values[:2]], [("uint", (1 << 64) - 1), ("negative", (1 << 64) - 1)])
            self.assertEqual(values[2].kind, "float")
            self.assertEqual(math.copysign(1, values[2].value), -1)
            self.assertEqual(values[3].kind, "uint")
            self.assertEqual((values[4].kind, values[4].value[0]), ("tag", 1))
            self.assertGreater(grant.reservations, 0)
        self.assertEqual(grant.reservations, 0)

    def test_key_order_is_encoded_lexicographic_not_length_first(self):
        # uint(100) begins 0x18; negative(-1) begins 0x20.
        with CborDocument(bytes.fromhex("a21864002001"), budget()) as document:
            self.assertEqual([key.kind for key, _ in document.root.value], ["uint", "negative"])
        with self.assertRaises(OwnedFault):
            CborDocument(bytes.fromhex("a22001186400"), budget())

    def test_nonpreferred_and_ambiguous_values_are_rejected_without_retention(self):
        for encoded in ("1800", "9f00ff", "fa3f800000", "fb3ff0000000000000", "f97e01", "a201000101", "6365cc81", "62ffff", "0000"):
            with self.subTest(encoded=encoded):
                grant = budget()
                with self.assertRaises(OwnedFault):
                    CborDocument(bytes.fromhex(encoded), grant)
                self.assertEqual(grant.reservations, 0)

    def test_bom_is_actual_text_and_not_removed_by_a_decoder(self):
        with CborDocument(bytes.fromhex("63efbbbf"), budget()) as document:
            self.assertEqual(document.root.value, "\ufeff")

    def test_resource_exhaustion_and_cancellation_happen_before_collection_growth(self):
        grant = Budget(256, 100000, 4096)
        with self.assertRaises(OwnedFault) as failure:
            CborDocument(bytes.fromhex("83000102"), grant)
        self.assertEqual(failure.exception.code, "resource_exhausted")
        self.assertEqual(grant.reservations, 0)
        grant = Budget(1 << 20, 100000, 4096, lambda: True)
        with self.assertRaises(OwnedFault) as failure:
            CborDocument(b"\0", grant)
        self.assertEqual(failure.exception.code, "cancelled")
        self.assertEqual(grant.reservations, 0)

    def test_crc32c_standard_check_value(self):
        self.assertEqual(crc32c(b"123456789"), 0xE3069283)

    def test_zstandard_exact_frame_boundary_dictionary_and_window(self):
        one = bytes.fromhex("28b52ffd2001090000") + b"x"
        self.assertEqual(zstd_frame_extent(one, 1, 1 << 25, budget()), 1)
        self.assertEqual(zstd_frame_extent(bytes.fromhex("28b52ffd2000010000"), 0, 1 << 25, budget()), 0)
        for encoded, raw in ((one + one, 1), (one + b"\0", 1), (one, 2),
                             (bytes.fromhex("28b52ffd210101090000") + b"x", 1), (bytes.fromhex("28b52ffd00ff"), 1)):
            with self.subTest(encoded=encoded):
                with self.assertRaises(OwnedFault):
                    zstd_frame_extent(encoded, raw, 1 << 25, budget())

    def test_missing_independent_observation_cannot_be_a_passing_gate(self):
        with self.assertRaises(OwnedFault) as failure:
            compare_readers([])
        self.assertEqual(failure.exception.code, "incomplete_validation")

    def test_integer_observation_does_not_round_through_javascript_number(self):
        self.assertEqual(exact_json_integer({"nativeInteger": "18446744073709551615"}), (1 << 64) - 1)
        for value in ("01", "-1", "1.0", "184467440737095516150"):
            with self.assertRaises(OwnedFault):
                exact_json_integer({"nativeInteger": value})

    def test_no_reader_or_product_execution_without_later_phase_grant(self):
        with self.assertRaises(OwnedFault) as failure:
            observe_three_readers("unopened-source", native_library=None, javascript_binary="unopened-runtime",
                worker_path="unopened-code", worker_digest="", reader_digest="", grants={}, phase_grants=())
        self.assertEqual(failure.exception.code, "execution_not_authorized")
