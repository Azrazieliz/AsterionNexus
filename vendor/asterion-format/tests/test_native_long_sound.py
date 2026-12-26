"""Future native temporal/continuity fixtures, not acquired musical evidence.

The actual native interpreter is required after separate execution approval.
Authored mathematical inputs test source authority and clocks; they establish
no artistic quality, training completion or full Sound release eligibility.
"""
from copy import deepcopy
from pathlib import Path
import os
import tempfile
import unittest
import uuid

from asterion.native_host import NativeLibrary
from asterion.knowledge_providers import Assembly,Program,ordinary_contract,C,R,Call
from asterion.owned.contracts import Budget
from asterion.owned.creator import WorkItem
from asterion.owned.sound_native import structural_functions
from asterion.owned.sound_continuation_native import temporal_functions,boundary_functions


PROFILE={"maximumSamples":256,"maximumBlocks":32,"maximumSources":4,"maximumEvents":32,"maximumSections":8,"maximumRecurrences":8,
    "maximumRelationEvents":16,"maximumContextEvents":32,"maximumLabelBytes":128,"prefixSamples":4,"boundarySamples":4,"formTokenCapacity":1024,
    "formDecodePolicy":"authored-temporal-fixture-only","boundaryTolerance":1e-6,"maximumBoundaryCorrection":.02,
    "maximumBoundaryEnergyRatio":1.,"minimumBoundaryReferenceEnergy":1e-6}
PLAN={"sample_rate":48,"samples":32,"maximum_output_samples":256,"channels":1}


def native_score():
    sources=[{"id":"lead","kind":"musical-source","description":"authored arithmetic source","position":[0,0,0],"pan":0,"gain":[{"time":0,"gain":1}]}]
    events=[{"id":str(i),"source":"lead","kind":"note","start":i*.5,"duration":.5,"frequency_hz":frequency,
        "amplitude":.1,"articulation":"continuous","causes":[],"harmonic_role":"lead","gesture":"test"} for i,frequency in enumerate([2.,3.,4.,6.])]
    sections=[{"id":name,"start":index,"duration":1,"purpose":"authored return","meter_numerator":4,"meter_denominator":4,
        "tempo_bpm":60,"tonal_context":"arithmetic pitches","motif_relations":[]} for index,name in enumerate(("a","b"))]
    graph={"schema":"asterion.signal-graph/2","sampleRate":48,"channelLayout":["M"],"nodes":[{"id":"out","channels":1,
        "inputs":[{"from":"lead","port":"signal","delaySamples":0,"matrix":[[1]],"gain":1}],"effect":{"kind":"sum"}}],
        "output":"out","feedbackWeights":[{"id":"out","weight":1}],"tailSamples":0}
    return {"sources":sources,"events":events,"sections":sections,"intent":"authored exact recurrence","signalGraph":graph,
        "recurrences":[{"id":"return","sourceSection":"a","targetSection":"b","sourceEvents":["0","1"],"targetEvents":["2","3"],
            "transposeSemitones":12,"inversion":False,"timeRatio":1,"pitchToleranceSemitones":1e-8,"timingToleranceSamples":0}]}


class NativeLongSound(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY",os.environ,"An explicitly authorized native build must be supplied separately.")
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"]);self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup)
        self.root=Path(self.directory.name);self.namespace=str(uuid.uuid4());self.key=self.root/"test-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}

    def evaluate(self,expression):
        item=WorkItem("authored-native-long-sound","K07","original",None,(),self.namespace,"test",("actual-temporal-arithmetic",),{"export_policy":{},"maximum_input_bytes":8<<20},1)
        assembly=Assembly(item,Budget(128<<20,100_000_000,128<<20),self.namespace)
        functions=structural_functions(PLAN);temporal_functions(functions,PROFILE,PLAN);boundary_functions(functions,PROFILE)
        assembly.program("regression",Program(R(value=expression),functions),ordinary_contract("regression","sound-clock",[],["value"]))
        # Sign the ordinary profile root as the writer requires; this is a
        # deliberately narrow native regression carrier, not an acquired
        # production edition or a substitute for one.
        profile=assembly.object("asterion.profile","asterion:profile",{"content":{},"data":{"taxonomy":{"families":{},"terms":{},"candidates":{}}},"operations":assembly.operations})
        native=assembly.finish();path=self.root/(str(uuid.uuid4())+".asterion")
        native["exports"]["asterion.profile"]={**native["profile_export"],"object":profile}
        self.library.construct({"construct":True,"edit":True,"path":str(path),"namespace":self.namespace,"profile":"K07","budget":{"work":1_000_000_000,"read_bytes":128<<20,"output_bytes":64<<20,"memory_bytes":512<<20,"depth":512,"branches":1_000_000},"signingKeyFile":str(self.key),
            "trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],"exports":native["exports"],"ownedRoots":native["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=self.trust,compute=True,budget={"work":1_000_000_000,"read_bytes":128<<20,"output_bytes":64<<20,"memory_bytes":512<<20,"depth":512,"branches":1_000_000}) as session:
            return session.request({"method":"nativeInvoke","operation":"regression","inputs":{},
                "budget":{"work":1_000_000_000,"read_bytes":128<<20,"memory_bytes":512<<20,"output_bytes":8<<20,"depth":512,"branches":1_000_000}})["result"]["value"]

    def test_long_span_return_is_checked_on_actual_event_values(self):
        score=native_score();result=self.evaluate(Call("long-sound.admit",C(score)))
        self.assertEqual(result["renderExtent"]["sampleCount"],96)
        self.assertTrue(result["recurrenceVerification"][0]["actualEventRelation"])
        score["events"][3]["frequency_hz"]=5.
        failed=self.evaluate({"op":"attempt","value":Call("long-sound.admit",C(score))})
        self.assertFalse(failed["accepted"])

    def test_window_keeps_original_event_authority_and_exact_offsets(self):
        score=native_score();actual=self.evaluate(Call("long-sound.window",C(score),C(12),C(24)))
        self.assertEqual(actual["renderExtent"]["sampleCount"],28)
        self.assertEqual(actual["events"][0]["globalEvent"],score["events"][0])
        self.assertEqual(actual["events"][0]["start"],{"numerator":0,"denominator":1})
        self.assertEqual(actual["events"][0]["duration"],{"numerator":1,"denominator":3})
        self.assertFalse(actual["continuationContext"]["canonicalScoreChanged"])

    def test_owned_boundary_changes_only_the_declared_prefix(self):
        previous={"shape":[1,1,4],"values":[0.,.001,.002,.003]}
        signal={"shape":[1,1,6],"values":[.0041,.0051,.006,.007,.008,.009]}
        actual=self.evaluate(Call("long-sound.boundary",C(signal),C(previous),C(False)))
        self.assertAlmostEqual(actual["signal"]["values"][0],.004,places=14)
        self.assertAlmostEqual(actual["signal"]["values"][1],.005,places=14)
        self.assertEqual(actual["signal"]["values"][2:],signal["values"][2:])

    def test_foreign_source_audio_is_never_repaired_by_receiver(self):
        previous={"shape":[1,1,4],"values":[0.,.001,.002,.003]}
        signal={"shape":[1,1,4],"values":[.004000001,.005000001,.006,.007]}
        actual=self.evaluate(Call("long-sound.boundary",C(signal),C(previous),C(True)))
        self.assertEqual(actual["signal"],signal)
        changed=deepcopy(signal);changed["values"][0]=.1
        self.assertFalse(self.evaluate({"op":"attempt","value":Call("long-sound.boundary",C(changed),C(previous),C(True))})["accepted"])

    def test_short_final_block_retains_real_prior_context(self):
        prior={"shape":[1,1,4],"values":[1.,2.,3.,4.]};last={"shape":[1,1,1],"values":[5.]}
        actual=self.evaluate(Call("long-sound.tail",C(last),C(prior)))
        self.assertEqual(actual["values"],[2.,3.,4.,5.])
