"""Future exact-clock regression for the retained Ugoira export entry."""
import unittest

from asterion.store import Fault
from asterion.knowledge_providers import C, I, Program, R
from asterion.knowledge_motion import _constructed_fraction, _rational
from asterion.owned.animation_exports import exact_ugoira_clock
import test_knowledge_portable as portable_fixtures


class RetainedUgoiraClock(unittest.TestCase):
    _seed = portable_fixtures.PortableKnowledgeTests._seed
    _public = portable_fixtures.PortableKnowledgeTests._public
    setUp = portable_fixtures.PortableKnowledgeTests.setUp
    invoke = portable_fixtures.PortableKnowledgeTests.invoke
    write_fixture = portable_fixtures.PortableKnowledgeTests.write_fixture

    def test_constructed_clock_fractions_reduce_without_loosening_input_admission(self):
        program = Program(R(time=_rational(C({"numerator":3,"denominator":1}),
            scale=_constructed_fraction(I("/numerator"), I("/denominator")))), {})
        for n,d,expected in ((0,6,(0,1)),(2,4,(3,2)),(4,6,(2,1)),(-2,4,(-3,2)),
                (7540113804746346429,12200160415121876738,(22620341414239039287,12200160415121876738))):
            if n > 2**61:
                # The product deliberately exceeds the native i64 rational
                # numerator, so this must fault rather than silently round.
                with self.assertRaises(Fault):
                    self.invoke(program, {"numerator":n,"denominator":d}, ["time"])
                continue
            with self.subTest(n=n,d=d):
                result = self.invoke(program, {"numerator":n,"denominator":d}, ["time"])["time"]
                self.assertEqual((result["numerator"],result["denominator"]), expected)
        with self.assertRaises(Fault):
            self.invoke(program, {"numerator":1,"denominator":0}, ["time"])

    def test_exact_millisecond_schedule_has_no_rounding_fallback(self):
        program = Program(R(exact=exact_ugoira_clock(I("/delay"))), {})
        def check(n, d):
            return self.invoke(program, {"delay": {"numerator": n, "denominator": d}}, ["exact"])["exact"]
        self.assertTrue(check(1, 25))
        self.assertTrue(check(3, 25))
        # The portable rational contract requires canonical reduced clocks.
        # Equivalent unreduced input must not silently bypass that admission.
        with self.assertRaises(Fault):
            check(2, 50)
        self.assertFalse(check(1, 30))
        self.assertFalse(check(1001, 30000))
