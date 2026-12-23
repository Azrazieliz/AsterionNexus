"""Future native repeat-gate source checks for placed physical planar results."""
from copy import deepcopy
import unittest

from asterion.knowledge_providers import Call, I, Program, R
from test_artwork_motion_native import reachable_functions
import test_knowledge_portable


class TestPlanarPhysicalCutGate(unittest.TestCase):
    _seed = test_knowledge_portable.PortableKnowledgeTests._seed
    _public = test_knowledge_portable.PortableKnowledgeTests._public
    setUp = test_knowledge_portable.PortableKnowledgeTests.setUp
    invoke = test_knowledge_portable.PortableKnowledgeTests.invoke
    write_fixture = test_knowledge_portable.PortableKnowledgeTests.write_fixture

    def eligible(self,motion):
        name = "artwork.placed-physical-seam"
        result = self.invoke(Program(R(result=Call(name,I("/motion"))),reachable_functions(name)),
            {"motion":motion},["result"])
        return result["result"]

    def test_exact_receiver_endpoint_alone_does_not_close_source_laws(self):
        coalesced = {"coordinates":[1.5,4.0],"velocity":[0.5,0.0]}
        motion = {"sampled":{"externalForcePlacement":True,"softTrajectoryPlacement":True},
            "solved":{"frames":[deepcopy(coalesced),deepcopy(coalesced)]}}
        assert self.eligible(motion) is False
        motion["solved"]["continuousPhysicalSourceLawEnvelope"] = {"sourceLawSeam":{
            "state":"proved","oneSidedValueAndFirstDerivativeEqual":True,"visibleRepeatAuthorized":False}}
        assert self.eligible(motion) is True
        broken = deepcopy(motion)
        broken["solved"]["frames"][1]["velocity"][0] += 1e-12
        assert self.eligible(broken) is False
        corrected = deepcopy(motion)
        corrected["solved"]["physicalCorrection"] = {"loads":{"values":[[0.,3.]]}}
        assert self.eligible(corrected) is False

    def test_nonphysical_playback_keeps_its_existing_independent_gate(self):
        assert self.eligible({"sampled":{},"solved":{}}) is True
