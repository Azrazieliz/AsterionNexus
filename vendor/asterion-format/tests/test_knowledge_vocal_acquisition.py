"""Future partial-Character acquisition regressions; never executed here.

All controlled native geometry and PCM counterexamples are created only by a
separately authorized test invocation. They establish byte/control behavior,
not artistic Character fidelity, learned identity or vocal quality acceptance.
"""
from copy import deepcopy
from hashlib import sha256
import io
import os
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
import uuid
import wave

from asterion.knowledge_providers import Assembly, FileEvidenceResolver, KnowledgeProvider, ordinary_contract, validate_native_candidate
from asterion.knowledge_voice import vocal_plan
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import WorkItem


def construction_budget():
    return Budget(512 << 20, 1_000_000_000, 512 << 20)


def character_source(voice=None):
    # Separate actual native representations are deliberate: voice acquisition
    # must not turn them into one image/reference or replace their identities.
    character = {"identity": {"canonicalForm": "CH000001", "name": "Authored structural counterexample"},
        "features": {"anchor": {"role": "authored-anchor", "native": {"position": [0.0, 0.0, 0.0]}}},
        "graph": {"nodes": {"anchor": {"type": "native-anchor", "role": "authored-anchor"}}, "relations": {}},
        "voice": {} if voice is None else deepcopy(voice), "correspondences": [], "detailRoles": ["anchor"],
        "articulation": {"quaternionLinearThreshold": 1e-8, "barycentricSumTolerance": 1e-9, "rules": {}}}
    descriptors = {"model": {"title": "Retained editable native geometry", "frame": "authored-native-frame", "units": "m",
        "native": {"vertices": [[0.0, 0.0, 0.0], [1.0, 0.0, 0.0], [0.0, 1.0, 0.0]], "faces": [[0, 1, 2]]}}}
    for index, role in enumerate(("canonical", "clinical", "detail/anchor")):
        descriptors[role] = {"title": role, "palette": {"foreground": [0.0, 0.0, 0.0]}, "legend": {"anchor": "Authored native structural role"},
            "native": {"width": 4, "height": 4, "paths": [{"id": role + "-independent-path", "points": [[0.0, float(index)], [3.0, float(index)]],
                "stroke": [0.0, 0.0, 0.0, 1.0], "width": 1.0}]}}
    return character, descriptors


def construct_character(voice=None, extra_descriptors=None, evidence=()):
    namespace = str(uuid.uuid4())
    item = WorkItem("CH000001", "K01", "original", None, tuple(evidence), namespace,
        "authored-local-construction-grant", ("profile_valid",), {"export_policy": {}, "maximum_input_bytes": 32 << 20}, 17)
    assembly = Assembly(item, construction_budget(), namespace)
    character, descriptors = character_source(voice)
    descriptors.update(extra_descriptors or {})
    KnowledgeProvider("K01", None)._character(assembly, character, descriptors, item, (), None, assembly.budget)
    assembly.data["character"] = character
    return assembly, character


class PartialCharacterAcquisitionTests(unittest.TestCase):
    def test_native_candidate_without_recordings_keeps_visual_knowledge_and_explicit_missing_state(self):
        character, _ = character_source()
        request = {"derivative": "K01", "identity": "CH000001", "mode": "original", "evidence": []}
        result = validate_native_candidate(request, {"derivative": "K01", "knowledge": character}, SimpleNamespace(budget=construction_budget()))
        self.assertTrue(result["complete"], "This is typed candidate admission, never full independent Character acceptance")
        actual = result["operational_native_state"]["knowledge"]
        self.assertEqual(actual["identity"], character["identity"])
        self.assertEqual(actual["features"], character["features"])
        self.assertEqual(actual["voice"]["canonicalIdentity"], "CH000001")
        self.assertEqual(actual["voice"]["state"], "missing-evidence")
        self.assertEqual(result["independentQualityAcceptance"], "required")

    def test_actual_provider_retains_independent_visual_objects_without_inventing_synthesis(self):
        assembly, character = construct_character()
        for role in ("character.model", "character.canonical", "character.clinical", "character.details"):
            self.assertTrue(assembly.content[role])
        self.assertNotEqual(assembly.content["character.canonical"], assembly.content["character.clinical"])
        self.assertIn("character.voice.status", assembly.exports)
        self.assertNotIn("character.voice", assembly.exports)
        self.assertEqual(character["voice"]["availability"]["sampleCount"], 0)
        self.assertFalse(character["voice"]["availability"]["constructionComplete"])
        self.assertEqual(len(character["voice"]["availability"]["missingObligations"]), 2)
        self.assertEqual(assembly.uncertainty[-1]["independentVocalAcceptance"], "incomplete")

    def test_attributed_recording_remains_playable_before_identity_mechanism_acquisition(self):
        output = io.BytesIO()
        pcm = b"\x00\x00\x10\x00\xf0\xff\x00\x00"
        with wave.open(output, "wb") as writer:
            writer.setnchannels(1); writer.setsampwidth(2); writer.setframerate(16000); writer.writeframes(pcm)
        raw = output.getvalue(); root = sha256(raw).hexdigest()
        descriptor = {"bytesData": list(raw), "sha256": root, "mime": "audio/wav", "evidence": [root],
            "source": {"asset": "authored-attribution-counterexample", "sha256": root},
            "attribution": {"canonicalIdentity": "CH000001", "speaker": "authored-test-source", "releaseScope": "local-test-fixture"}}
        assembly, character = construct_character({"samples": ["recording"]}, {"voice/recording": descriptor}, [root])
        sample = assembly.records["objects"][assembly.content["character.voice.samples"][0]]["payload"]
        resource = assembly.records["objects"][sample["resource"]]["payload"]
        chunk_hash = resource["chunks"][0]["chunk"]
        from asterion.owned.package import construct_digest
        retained = next(bytes(chunk["bytes"]) for chunk in assembly.chunks if construct_digest(chunk["kind"], bytes(chunk["bytes"])) == chunk_hash)
        self.assertEqual(sha256(retained).hexdigest(), root)
        with wave.open(io.BytesIO(retained), "rb") as reader:
            self.assertEqual(reader.readframes(reader.getnframes()), pcm)
        self.assertEqual(character["voice"]["availability"]["state"], "partial")
        self.assertTrue(character["voice"]["availability"]["playbackAvailable"])
        self.assertFalse(character["voice"]["availability"]["identityRealizationAvailable"])
        self.assertNotIn("character.voice", assembly.exports)
        self.assertEqual(character["representations"]["voice/recording"], assembly.content["character.voice.samples"][0])

    def test_missing_voice_cannot_be_fabricated_complete_or_allocated_another_character_identity(self):
        for voice in ({"state": "acquired"}, {"state": "inapplicable"}, {"canonicalIdentity": "CH000002"},
                      {"mechanisms": ["character.voice"]},
                      {"state": "unsupported", "reason": "Invented absence claim"}):
            with self.assertRaises(OwnedFault):
                vocal_plan(voice, "CH000001", ())
        state = vocal_plan({"state": "unsupported", "reason": "The authorized retained recording has no identifiable speaker.",
            "unsupportedEvidence": ["actual-scoped-recording"]}, "CH000001", ("actual-scoped-recording",))
        self.assertEqual(state["state"], "unsupported")
        self.assertNotIn("publicOperation", state)

    def test_independent_input_pins_exclude_local_cache_authority_but_preserve_semantics(self):
        calls = []
        manifest = {"sha256": "a" * 64, "bytes": 32, "mime": "image/png", "path": "/local/cache/original",
            "source": {"asset": "canonical-Nexus-source"}, "revision": "original-source-revision", "rights": {"scope": "knowledge-construction"},
            "role": "visual-evidence", "provenance": {"ownerCorrection": "retained-correction"}, "native": {"temporary": True},
            "schedule": {"clock": "original-clock"}, "kkbp_bundle": {"manifest_root": "actual-exported-bundle", "member": "existing-mesh"}}
        resolver = FileEvidenceResolver({"source": manifest}, lambda grant, record, purpose: calls.append((grant, purpose)), maximum_bytes=64)
        first = resolver.describe(("source",), "authorized-inputs", construction_budget())
        self.assertNotIn("path", first[0]["manifest"])
        self.assertNotIn("native", first[0]["manifest"])
        self.assertEqual(first[0]["manifest"]["kkbp_bundle"], manifest["kkbp_bundle"])
        self.assertTrue(first[0]["byteVerificationRequired"])
        manifest["path"] = "/another/authorized/cache"
        self.assertEqual(first, resolver.describe(("source",), "authorized-inputs", construction_budget()))
        manifest["provenance"]["ownerCorrection"] = "new-independent-correction"
        self.assertNotEqual(first[0]["revision"], resolver.describe(("source",), "authorized-inputs", construction_budget())[0]["revision"])
        self.assertEqual(calls, [("authorized-inputs", "knowledge-construction")] * 3)


class RetainedCharacterVoiceStatusTests(unittest.TestCase):
    def test_signed_native_file_reports_missing_voice_without_a_synthesis_fallback(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "Separately authorized execution must provide its actual built native library; an absent runtime is not a pass.")
        library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        assembly, character = construct_character()
        profile = assembly.object("asterion.profile", "asterion:profile", {"content": assembly.content, "data": assembly.data,
            "operations": assembly.operations})
        native = assembly.finish()
        exports = {**native["exports"], "asterion.profile": {"object": profile, "contract": ordinary_contract("character", "profile", [], ["native"]),
            "policy": {}, "closureRoots": [{"table": "objects", "id": profile}]}}
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            key = root / "authored-signing-key"
            key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
            trust = {assembly.namespace: ["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}
            path = root / "partial-Character-counterexample.asterion"
            library.construct({"construct": True, "edit": True, "path": str(path), "namespace": assembly.namespace, "profile": "K01",
                "signingKeyFile": str(key), "trustedKeys": trust, "records": native["records"], "chunks": native["chunks"],
                "exports": exports, "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": []})
            with library.open(path, trustedKeys=trust, compute=True) as session:
                availability = session.request({"method": "nativeInvoke", "operation": "character.voice.status", "inputs": {}})["result"]["availability"]
                self.assertEqual(availability, character["voice"]["availability"])
                self.assertEqual(availability["canonicalIdentity"], "CH000001")
                self.assertFalse(availability["constructionComplete"])
                report = session.request({"method": "derivativeValidate"})
                self.assertEqual(report["state"], "structurally-admissible")
                self.assertEqual(report["vocalAvailability"]["independentVocalAcceptance"], "incomplete")
                with self.assertRaises(Exception):
                    session.request({"method": "nativeInvoke", "operation": "character.voice", "inputs": {"performance": {}}})
