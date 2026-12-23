"""Future native vocal fitting and evidence-bound construction counterexamples.

No source in this file was executed during the code-only phase. Controlled
acoustic signals are generated only by a separately authorized test run; they
do not establish Character identity, natural speech or singing acceptance.
The independent linear-algebra reference does not call the fitting compiler.
"""
from copy import deepcopy
from hashlib import sha256
import io
import math
import os
from pathlib import Path
import struct
import tempfile
from types import SimpleNamespace
import unittest
import uuid
import wave

from asterion.knowledge_providers import Assembly, C, I, R, Call, Program, ordinary_contract, character_voice_contract
from asterion.knowledge_vocal_acquisition import acquisition_policy, acquisition_contract, compile_vocal_acquisition, compile_vocal_identity, measurement_functions, fitting_functions
from asterion.knowledge_vocal_construction import _observed_recording, _partitions, acquire_character_voice
from asterion.knowledge_voice import vocal_plan, vocal_availability
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned.creator import WorkItem
from asterion.owned.package import native_dispatch_body


def policy():
    # These are explicit numerical test controls, never a production preset or
    # a fabricated real-world calibration witness.
    return {"sampleRate":1600,"frameSamples":128,"hopSamples":64,"predictionOrder":2,"harmonics":2,
        "maximumRecordings":8,"maximumFrames":64,"maximumSourceBytes":1<<20,"minimumFitGroups":1,"minimumHeldoutGroups":1,
        "minimumFitFrames":1,"minimumHeldoutFrames":1,"fitIterations":3,"maximumPerformanceFrames":64,"resampleSupport":8,
        "minimumPitchHz":40.0,"maximumPitchHz":300.0,"referencePitchHz":100.0,"minimumEnergy":1e-14,
        "ridge":1e-8,"lpcRidge":1e-8,"pivotTolerance":1e-12,"reflectionLimit":.999999,
        "referenceArea":1.0,"minimumArea":1e-8,"maximumArea":1e8,"propagationSpeed":340.0,
        "huberSigma":1.0,"maximumHeldoutRms":10.0,"maximumFitRms":10.0,"maximumControlDistance":2.0,
        "maximumSourceGain":100.0,"maximumNoiseGain":100.0,"maximumHarmonicCoefficient":100.0,
        "minimumAlignmentConfidence":.75,"voicingThreshold":.5,"preemphasis":0.0,"retention":.99,"voicingEpsilon":.01,
        "openQuotient":.5,"glottalReflection":.6,"lipReflection":-.8,"registers":["test-register"],
        "axes":{"phase":{"kind":"phase","semanticId":"authored:test/within-phone-phase","unit":"1","knots":[0,0,0,0,1,1,1,1]}},
        "terms":[[],[{"axis":"phase","index":0}],[{"axis":"phase","index":1}],[{"axis":"phase","index":2}],[{"axis":"phase","index":3}]],
        "calibration":{"independent":True,"revision":"authored-numerical-fixture-not-vocal-acceptance","evidence":["authored-equations"]}}


def controls():
    return {"sampleRate":1600,"sampleCount":256,"units":[{"symbol":"authored-unit","language":"authored", "features":["vowel"],
        "startSample":32,"endSample":224}], "pitch":[{"sample":32,"valueHz":100.0}],
        "voicing":[{"sample":32,"value":1.0}],"effort":[{"sample":32,"value":.5}],"register":[{"sample":32,"value":"test-register"}]}


def measured_model():
    p = policy()
    p["terms"] = [[]]
    return {"schema":"asterion.vocal-native-identity/1","canonicalIdentity":"CH000001","policy":p,
        "regimes":[{"state":"fitted-unaccepted-regime","register":"test-register",
            "coefficients":[[0.0,0.0,0.0,1.0,.2,math.log(.01),math.log(.001),math.log(99.0)]],
            "support":[{"coordinates":{"phase":0.0},"source":{"root":"authored-equations"}}]}],
        "acquisition":{"sourceRevision":"authored-fixture","evidence":["authored-equations"],"independentIdentityAccepted":False},
        "physicalScope":{"sectionLengths":[340/(2*1600)]*3,"anatomy":"equivalent-acoustic-tube-not-canonical-anatomy"}}


class VocalEvidenceBoundary(unittest.TestCase):
    def observed(self):
        original = "a"*64
        handle = {"namespace":str(uuid.uuid4()),"revision":"pinned","object":"actual-original","lease":"query",
            "lease_epoch":1,"generation":0,"selector":""}
        attribution = {"canonicalIdentity":"CH000001","status":"inferred","speaker":"observed-speaker",
            "releaseScope":"retained-source-release","evidence":[original]}
        alignment = {"schema":"asterion.aligned-vocal-evidence/1","sourceSha256":original,"sampleRate":1600,
            "epistemic":"inferred","uncertainty":[{"scope":"phone-attribution","confidence":.9}],"evidence":[original],
            "units":[{"symbol":"a","language":"actual-retained-label","features":["vowel"],"startSample":0,"endSample":128,
                "confidence":.9,"effort":.5,"register":"test-register"}]}
        observation = {"native":{"vocalEvidence":{"attribution":attribution,"alignment":alignment,"channel":0}},
            "source":{"sha256":original,"handle":handle},"selection":{"start":[0,0],"validExtent":[1,128],
                "coordinateSystem":"original-source-index","paddingIsObserved":False,"sampleRate":1600},
            "claimsCanonicalTruth":False,"epistemic":"owned-inferred-from-observed-source"}
        record = {"root":original,"sha256":original,"provenance":{"work_group":"work","source_group":"source"},
            "native":{"observations":[observation],"nativeResource":{"source":handle,"descriptor":{"sha256":original}}}}
        return record

    def test_selection_uses_actual_record_and_keeps_inferred_alignment(self):
        source = self.observed()
        row = _observed_recording(source,0,"CH000001",{source["root"]},name="voice-window")
        self.assertEqual(row["alignment"],source["native"]["observations"][0]["native"]["vocalEvidence"]["alignment"])
        self.assertEqual(row["resource"],source["native"]["nativeResource"]["source"])
        self.assertEqual(row["sampleInterval"],[0,128])
        self.assertEqual(row["evidence"],[source["root"]])
        self.assertEqual(row["attribution"]["canonicalIdentity"],"CH000001")

    def test_forged_source_padding_channel_or_unadmitted_evidence_fails(self):
        mutations = [lambda s:s["native"]["observations"][0]["source"].update(sha256="b"*64),
            lambda s:s["native"]["observations"][0]["selection"].update(paddingIsObserved=True),
            lambda s:s["native"]["observations"][0]["native"]["vocalEvidence"].update(channel=1),
            lambda s:s["native"]["observations"][0]["native"]["vocalEvidence"]["alignment"].update(evidence=["foreign"])]
        for mutation in mutations:
            source=self.observed();mutation(source)
            with self.assertRaises(OwnedFault):_observed_recording(source,0,"CH000001",{source["root"]},name="selected")

    def test_related_work_never_supplies_independent_fit_and_heldout_groups(self):
        source=self.observed();row=_observed_recording(source,0,"CH000001",{source["root"]},name="one",partition="fit")
        second={**deepcopy(row),"name":"other","sha256":"b"*64,"partition":"heldout"}
        with self.assertRaises(OwnedFault):_partitions([row,second],19)
        second["partition"]=None
        rows=_partitions([row,second],19)
        self.assertEqual([item["partition"] for item in rows],["fit","fit"])

    def test_invalid_construction_intent_and_missing_obligations_remain_rejected(self):
        source=self.observed();namespace=str(uuid.uuid4())
        for mode, obligations, reason in (
            ("reconstruct", ("profile_valid",), "Unknown derivative or construction intent"),
            ("reconstruction", (), "Canonical authority/grant/required obligations are mandatory"),
        ):
            with self.subTest(mode=mode, obligations=obligations):
                with self.assertRaisesRegex(OwnedFault, reason) as failure:
                    WorkItem("CH000001", "K01", mode, None, (source["root"],), namespace,
                             "authored", obligations, {}, 19)
                self.assertEqual(failure.exception.code, "invalid_work_item")

    def test_unavailable_acquisition_keeps_existing_content_without_false_completion(self):
        source=self.observed();namespace=str(uuid.uuid4())
        item=WorkItem("CH000001", "K01", "reconstruction", None, (source["root"],), namespace,
                      "authored", ("profile_valid",), {}, 19)
        voice={"samples":["previous-attributed-sample"],"mechanisms":[],"state":"partial"}
        actual=acquire_character_voice(SimpleNamespace(vocal_acquirer=None),None,voice,{},item,[source],None,Budget(1<<20,100_000,1<<20))
        self.assertEqual(actual["samples"],voice["samples"])
        self.assertNotIn("identityOperation",actual)
        self.assertEqual(actual["acquisitionStatus"]["state"],"unavailable-owned-vocal-acquisition")

    def test_missing_regime_stays_partial_even_with_playable_audio_and_scoped_identity(self):
        voice=vocal_plan({"samples":["actual"],"identityOperation":"identity","mechanisms":["identity"],
            "coverage":{"regimes":[{"register":"head","state":"missing-independent-aligned-evidence"}]}},"CH000001",())
        self.assertEqual(voice["state"],"partial")
        result=vocal_availability(voice,sample_objects=["actual-object"],mechanism_objects=["identity-object"],public_operation="identity-object",evidence_roots=())
        self.assertFalse(result["constructionComplete"])
        self.assertEqual(result["missingObligations"][0]["register"],"head")


class NativeVocalFit(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY",os.environ,"Authorized execution must supply the actual independently built native library.")
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup);self.root=Path(self.directory.name)
        self.namespace=str(uuid.uuid4());self.key=self.root/"authored-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}

    def assembly(self,profile="K01"):
        item=WorkItem("CH000001",profile,"original",None,("authored-equations",),self.namespace,"authored-numerical-fixture",(),
            {"export_policy":{},"maximum_input_bytes":64<<20},19)
        return Assembly(item,Budget(1<<30,10_000_000_000,1<<30),self.namespace)

    def invoke(self,assembly,name,inputs,*,profile="K01",inspect=False):
        native=assembly.finish();path=self.root/(str(uuid.uuid4())+".asterion")
        self.library.construct({"construct":True,"edit":True,"path":str(path),"namespace":self.namespace,"profile":profile,
            "signingKeyFile":str(self.key),"trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],
            "exports":native["exports"],"ownedRoots":native["ownedRoots"],"evidenceRoots":["authored-equations"],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=self.trust,compute=True) as session:
            if inspect:
                return session.request({"method":"derivativeValidate"})
            return session.request({"method":"nativeInvoke","operation":name,"inputs":inputs})["result"]

    def test_actual_acoustic_prediction_matches_independent_yule_walker_solution(self):
        import numpy as np
        p=policy();n=p["frameSamples"]
        # A controlled band-limited signal, not a purported natural speaker.
        samples=[.2*math.sin(math.tau*100*i/1600)+.07*math.sin(math.tau*230*i/1600+.3) for i in range(n)]
        assembly=self.assembly()
        assembly.program("measure",Program(R(measurement=Call("vocal.measure",I("/samples"))),measurement_functions(p)),
            ordinary_contract("regression","vocal-prediction",["samples"],["measurement"]))
        actual=self.invoke(assembly,"measure",{"samples":samples})["measurement"]
        values=np.asarray(samples,dtype=np.float64);values-=values.mean();window=values*np.hanning(n)
        correlation=np.array([np.dot(window[lag:],window[:n-lag]) for lag in range(3)])
        matrix=np.array([[correlation[0]*(1+p["lpcRidge"]),correlation[1]],[correlation[1],correlation[0]*(1+p["lpcRidge"])]])
        expected=np.linalg.solve(matrix,-correlation[1:])
        np.testing.assert_allclose(actual["prediction"]["coefficients"],[1,*expected],rtol=1e-9,atol=1e-10)
        self.assertFalse(actual["absoluteTractScaleIdentified"])
        self.assertEqual(len(actual["target"]),8)

    def test_actual_identity_retains_gaps_clock_and_explicit_unaccepted_scope(self):
        assembly=self.assembly();model=measured_model()
        assembly.program("identity",compile_vocal_identity(model),character_voice_contract())
        actual=self.invoke(assembly,"identity",{"performance":controls()})["vocalState"]
        self.assertEqual(actual["sampleCount"],256)
        self.assertEqual(actual["frames"][0]["sample"],0)
        self.assertEqual(actual["frames"][-1]["sample"],255)
        self.assertEqual(actual["frames"][0]["glottal"]["amplitude"],0)
        self.assertEqual(actual["frames"][-1]["noise"]["amplitude"],0)
        self.assertTrue(any(row["glottal"]["amplitude"]>0 for row in actual["frames"]))
        self.assertEqual(actual["identity"]["canonicalIdentity"],"CH000001")
        self.assertEqual(actual["coverage"]["independentVocalAcceptance"],"required")
        self.assertFalse(actual["receiverAdaptation"])
        malformed=controls();malformed["voicing"][0]["value"]=2
        with self.assertRaises(Exception):self.invoke(assembly,"identity",{"performance":malformed})

    def test_regression_uses_heldout_groups_and_does_not_claim_acceptance(self):
        p=policy();p["terms"]=[[]]
        frames=[{"basis":[1.0],"confidence":1.0,"measurement":{"target":[0.0,0.0,0.0,1.0,.2,-4.0,-6.0,3.0]},
            "control":{"phase":.5},"coordinates":{"phase":.5},"phone":{"symbol":"authored"},"source":{"root":"source-"+partition},
            "group":partition,"partition":partition} for partition in ("fit","heldout")]
        assembly=self.assembly()
        assembly.program("fit",Program(R(regime=Call("vocal.fit-register",I("/frames"),C("test-register"))),fitting_functions(p)),
            ordinary_contract("regression","vocal-regression",["frames"],["regime"]))
        actual=self.invoke(assembly,"fit",{"frames":frames})["regime"]
        self.assertEqual(actual["state"],"fitted-unaccepted-regime")
        self.assertEqual(actual["fitGroups"],["fit"])
        self.assertEqual(actual["heldoutGroups"],["heldout"])
        self.assertFalse(actual["independentlyAccepted"])
        incomplete=self.invoke(assembly,"fit",{"frames":frames[:1]})["regime"]
        self.assertEqual(incomplete["state"],"missing-independent-aligned-evidence")

    def test_native_structural_inspection_preserves_actual_missing_register(self):
        assembly=self.assembly()
        mechanism=assembly.program("character.voice",compile_vocal_identity(measured_model()),character_voice_contract())
        output=io.BytesIO()
        with wave.open(output,"wb") as writer:
            writer.setnchannels(1);writer.setsampwidth(2);writer.setframerate(1600);writer.writeframes(b"\x00\x00"*8)
        raw=output.getvalue()
        sample=assembly.asset("voice/sample",{"bytesData":list(raw),"sha256":sha256(raw).hexdigest(),"mime":"audio/wav",
            "evidence":["authored-equations"],"source":{"scope":"authored-fixture"},"attribution":{"canonicalIdentity":"CH000001"}},role="character.voice.samples")
        assembly.content["character.voice.mechanisms"]=[mechanism]
        voice=vocal_plan({"samples":["sample"],"identityOperation":"identity","mechanisms":["identity"],
            "coverage":{"regimes":[{"register":"unsupported-second-register","state":"missing-independent-aligned-evidence"}]}},"CH000001",("authored-equations",))
        voice["publicOperation"]=mechanism
        voice["availability"]=vocal_availability(voice,sample_objects=[sample],mechanism_objects=[mechanism],public_operation=mechanism,evidence_roots=["authored-equations"])
        identity=assembly.object("identity","character:identity",{"canonicalForm":"CH000001","voice":voice},role="character.identity")
        profile=assembly.object("asterion.profile","asterion:profile",{"content":assembly.content,"data":{"character":{"identity":identity}},"operations":assembly.operations})
        assembly.exports["asterion.profile"]={"object":profile,"contract":ordinary_contract("character","profile",[],["native"]),"policy":{},
            "closureRoots":[{"table":"objects","id":profile}]}
        actual=self.invoke(assembly,None,{},inspect=True)
        self.assertFalse(actual["vocalAvailability"]["constructionComplete"])
        self.assertEqual(actual["vocalAvailability"]["incompleteRegimes"],1)
        self.assertEqual(actual["vocalAvailability"]["independentVocalAcceptance"],"incomplete")

    def test_full_fitter_reads_original_wav_and_returns_playable_attributed_bytes(self):
        assembly=self.assembly("E09");p=policy();p["terms"]=[[]]
        profile=assembly.object("asterion.profile","asterion:profile",{"data":{"domain":"E09"}})
        decode=assembly.program("decode",{"schema":"asterion.codec/1","format":"audio","input":"bytes",
            "maximumFrames":1024,"maximumChannels":2,"maximumPacketFrames":4096},
            ordinary_contract("regression","audio-decode",["bytes","track"],["audio","sampleRate","sourceSha256","native"],nullable=["track"]),kernel="media.decode")
        encode=assembly.program("encode",{"schema":"asterion.codec/1","format":"wav","input":"media","layout":"NCT","sampleDomain":"signed-unit","sampleRate":1600,"bitDepth":24},
            ordinary_contract("regression","wav-encode",["media"],["bytes","mime","sha256","format"]))
        signal={"schema":"asterion.signal/1","operation":"resample","numericPolicy":"strict-reference-v1","support":8}
        program=assembly.object("resample/program","owned:signal-program",signal)
        body=native_dispatch_body(program,max_input_bytes=64<<20,kernel="signal.program")
        resample=assembly.record("mechanisms","resample/operation","owned:numerical-closure",{
            "contract":ordinary_contract("regression","resample",["signal","sourceRate","sampleRate"],["signal","sampleRate","clock","state","measurement"]),
            "program":program,"body":assembly.bytes(body),"bodySha256":sha256(body).hexdigest(),"abi":"asterion.native/1",
            "imports":["length","read","allocate","write","request"],"entry":"run","effects":[],"origin":"asterion-developed"})
        rows=[]
        for index,partition in enumerate(("fit","heldout")):
            output=io.BytesIO()
            pcm=[int(5000*math.sin(math.tau*100*i/1600)+1700*math.sin(math.tau*230*i/1600+.3+index*.1)) for i in range(512)]
            with wave.open(output,"wb") as writer:
                writer.setnchannels(1);writer.setsampwidth(2);writer.setframerate(1600);writer.writeframes(struct.pack("<"+"h"*len(pcm),*pcm))
            raw=output.getvalue();original=sha256(raw).hexdigest()
            resource=assembly.object("source/"+partition,"native:resource",{"mime":"audio/wav","size":len(raw),"sha256":original,"chunks":[assembly.bytes(raw)]})
            alignment={"schema":"asterion.aligned-vocal-evidence/1","sourceSha256":original,"sampleRate":1600,"evidence":["authored-equations"],
                "epistemic":"independently-observed","uncertainty":[],"units":[{"symbol":"controlled-tone","language":"authored","features":["test"],
                    "startSample":0,"endSample":512,"confidence":1.0,"effort":.5,"register":"test-register"}]}
            rows.append({"name":partition,"sourceRoot":"authored-equations","sha256":original,"resource":{"namespace":self.namespace,"revision":"self","object":resource},
                "provenance":{"source_group":partition,"work_group":partition},"attribution":{"canonicalIdentity":"CH000001","speaker":"authored-tone",
                    "releaseScope":"numerical-test","status":"supported","evidence":["authored-equations"]},"alignment":alignment,
                "partition":partition,"channel":0,"sampleInterval":[0,512],"evidence":["authored-equations"]})
        dependencies=[{"table":table,"id":identity} for table,records in assembly.records.items() for identity in records]
        assembly.program("acquire",compile_vocal_acquisition(self.namespace,profile,p,decode_operation=decode,resample_operation=resample,encode_operation=encode),
            acquisition_contract(),dependencies=dependencies)
        acquired=self.invoke(assembly,"acquire",{"canonicalIdentity":"CH000001","recordings":rows,"seed":19},profile="E09")
        self.assertEqual(len(acquired["samples"]),2)
        for sample in acquired["samples"]:
            raw=sample["bytes"];raw=bytes(raw["nativeBytes"] if isinstance(raw,dict) else raw)
            self.assertEqual(sha256(raw).hexdigest(),sample["sha256"])
            with wave.open(io.BytesIO(raw),"rb") as reader:
                self.assertEqual((reader.getnchannels(),reader.getframerate(),reader.getnframes()),(1,1600,512))
            self.assertEqual(sample["attribution"]["canonicalIdentity"],"CH000001")
        self.assertFalse(acquired["canonicalWrite"])
        self.assertEqual(acquired["coverage"]["independentVocalAcceptance"],"required")
        same_work=deepcopy(rows);same_work[1]["provenance"]["work_group"]="fit"
        with self.assertRaises(Exception):self.invoke(assembly,"acquire",{"canonicalIdentity":"CH000001","recordings":same_work,"seed":19},profile="E09")
