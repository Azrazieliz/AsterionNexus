"""Deferred actual-object study/score/component interaction regressions.

Only the separately authorized execution phase may construct these mathematical
PCM counterexamples or open the native runtime. These tests are not musical
quality evidence and acquire no model, corpus or owner judgments.
"""
from hashlib import sha256
from copy import deepcopy
import io
import struct
import unittest
import wave

from asterion.knowledge_providers import ordinary_contract, Call, I, Program, R
from asterion.owned.music_study_native import _honest_score, _paired_audio
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.resolver import selected_native_catalog
from test_knowledge_portable import PortableKnowledgeTests


class NativeStudyMusic(unittest.TestCase):
    _seed = PortableKnowledgeTests._seed
    _public = PortableKnowledgeTests._public
    setUp = PortableKnowledgeTests.setUp
    write_fixture = PortableKnowledgeTests.write_fixture

    def audio(self, name, *, samples=32000, **native):
        buffer = io.BytesIO()
        with wave.open(buffer, "wb") as stream:
            stream.setnchannels(1)
            stream.setsampwidth(2)
            stream.setframerate(16000)
            stream.writeframes(b"".join(struct.pack("<h", 1200 if index % 32 < 16 else -1200) for index in range(samples)))
        raw = buffer.getvalue()
        return self.assembly.asset(name, {"bytesData": list(raw), "sha256": sha256(raw).hexdigest(),
            "mime": "audio/wav", "native": {"title": name, **native}})

    def fixture(self, *, aligned=True):
        part = self.audio("actual-part")
        score = {"events": [{"id": "event", "start": {"numerator": 1, "denominator": 4},
            "duration": {"numerator": 1, "denominator": 2}, "frequency_hz": 220, "source": "actual-part", "kind": "note"}]}
        mix = self.audio("actual-mix", score=score, stems=[{"id": "actual-part", "object": part}], sameTimeOrigin=True)
        other = self.audio("actual-comparison", samples=48000)
        pair = {"reference": mix, "generated": other}
        if aligned:
            pair["alignment"] = {"offsetSeconds": {"numerator": 1, "denominator": 2}}
        study = self.assembly.object("actual-study", "artist:study", {"title": "Actual pair", "comparisons": [pair],
            "demonstrations": [], "examples": [part]})
        self.assembly.object("asterion.profile", "asterion:profile", {"content": {"artist.studies": [study],
            "artist.examples": [mix], "artist.demonstrations": [part]}, "data": {}, "operations": {}})
        native = self.assembly.finish()
        exports = {**native["exports"], "asterion.profile": {"object": self.profile_id,
            "contract": ordinary_contract("regression", "profile", [], ["native"]), "policy": {},
            "closureRoots": [{"table": "objects", "id": self.profile_id}]}}
        path = self.root / "native-musical-counterexample.asterion"
        trust = {self.namespace: [self._public]}
        self.library.construct({"construct": True, "edit": True, "path": str(path), "namespace": self.namespace,
            "profile": "K05", "signingKeyFile": str(self.key), "trustedKeys": trust, "records": native["records"],
            "chunks": native["chunks"], "exports": exports, "ownedRoots": native["ownedRoots"],
            "evidenceRoots": [], "validationReceipts": []})
        return path, trust, study, mix, part, other, score

    def test_study_opens_actual_examples_and_switches_at_declared_audio_correspondence(self):
        path, trust, study, mix, part, other, _ = self.fixture()
        with self.library.open(path, trustedKeys=trust) as session:
            selected = session.request({"method": "viewStudy", "object": study, "index": 1})
            self.assertEqual(selected["reference"], part)
            self.assertEqual(selected["count"], 2)
            session.request({"method": "mediaSelect", "object": mix, "playing": True})
            session.request({"method": "mediaSeek", "object": mix, "milliseconds": 250})
            paired = session.request({"method": "mediaCompare", "object": study, "index": 0,
                "side": "candidate", "matchTime": True})
            self.assertEqual((paired["object"], paired["timeMs"]), (other, 750))
            returned = session.request({"method": "mediaCompare", "object": study, "index": 0,
                "side": "reference", "matchTime": True})
            self.assertEqual((returned["object"], returned["timeMs"]), (mix, 250))
            with self.assertRaises(Exception):
                session.request({"method": "viewStudy", "object": study, "index": 2})

    def test_missing_alignment_is_explicit_and_cannot_move_playback(self):
        path, trust, study, mix, _, _, _ = self.fixture(aligned=False)
        with self.library.open(path, trustedKeys=trust) as session:
            session.request({"method": "mediaSelect", "object": mix, "playing": True})
            before = session.request({"method": "viewState"})
            with self.assertRaises(Exception):
                session.request({"method": "mediaCompare", "object": study, "index": 0, "side": "candidate", "matchTime": True})
            self.assertEqual(session.request({"method": "viewState"}), before)

    def test_actual_event_selection_and_isolated_component_share_the_produced_clock(self):
        path, trust, _, mix, part, _, score = self.fixture()
        with self.library.open(path, trustedKeys=trust) as session:
            event = session.request({"method": "viewScore", "operation": "select", "object": mix, "event": 0, "seek": True})
            self.assertEqual(event["event"], score["events"][0])
            self.assertEqual(event["selection"]["nativePath"], "/score/events/0")
            isolated = session.request({"method": "mediaStem", "object": mix, "stem": 0})
            self.assertEqual((isolated["object"], isolated["timeMs"]), (part, 250))
            complete = session.request({"method": "mediaStem", "object": mix, "stem": None})
            self.assertEqual((complete["object"], complete["timeMs"]), (mix, 250))
            with self.assertRaises(Exception):
                session.request({"method": "viewScore", "operation": "select", "object": mix, "event": 1})

    def test_matched_artist_study_derives_exact_caller_material_not_a_label(self):
        source = {"namespace": "fixture-k05", "revision": "fixture-k05-pin"}
        note = {"degree": -1, "pitch": 59, "startTick": 1, "durationTicks": 1, "anchor": True}
        caller = {"degree": -1, "startTick": 2, "durationTicks": 2, "anchor": True}
        metre = {"beatUnit": [1, 4], "beatsPerBar": 4}
        settings = {"era": "test"}
        score = {"authority": source["namespace"], "source": {**source, "era": settings["era"]},
            "clock": {"tempoBeatsPerMinute": 96, "ticksPerBeat": 4},
            "score": {"metre": metre, "arrangement": {"motifs": [{"relation": {
                "sourceKind": "caller-supplied-motif", "sourceEvents": [note]}}]}}}
        brief = {"metre": metre, "tempoBeatsPerMinute": 96, "ticksPerBeat": 4, "motif": {
            "ticksPerBeat": 8, "events": [caller]}}
        program = Program(R(witness=Call("study.material", I("/score"), I("/source"), I("/settings"), I("/brief"))),
                          {"study.material": _honest_score()})
        arguments = {"score": score, "source": source, "settings": settings, "brief": brief}
        result = PortableKnowledgeTests.invoke(self, program, arguments, ["witness"])
        self.assertEqual(result["witness"], [{"pitch": 59, "startTick": 1, "durationTicks": 1, "anchor": True}])
        for field, altered in (("startTick", 2), ("durationTicks", 3), ("anchor", False), ("degree", 2)):
            with self.subTest(field=field), self.assertRaisesRegex(Exception, "Artist-source-notes-match"):
                tampered = deepcopy(arguments)
                tampered["score"]["score"]["arrangement"]["motifs"][0]["relation"]["sourceEvents"][0][field] = altered
                PortableKnowledgeTests.invoke(self, program, tampered, ["witness"])

    def test_matched_study_rejects_an_unaligned_or_different_native_sound_take(self):
        producer = {"namespace": "e05-fixture", "revision": "e05-pinned", "mechanism": "e05-render"}
        score = {"actual-artist-construction": True}
        wave_bytes = b"fixture-media-digest-only"
        resource = {"id": "test-wave", "mime": "audio/wav", "sha256": sha256(wave_bytes).hexdigest()}
        sound = {"id": "test-sound", "type": "media:audio", "payload": {"resource": "test-wave",
            "sameTimeOrigin": True, "nativeScore": score, "sampleRate": 48000, "samples": 144000, "stems": []}}
        envelope = {**producer, "result": {"outputs": ["test-sound"], "objects": [sound], "artifacts": [resource]},
            "receipt": {"policy": "fixture-observable"}}
        program = Program(R(witness=Call("study.mix", I("/envelope"), I("/score"), I("/revision"), I("/namespace"), I("/mechanism"))),
                          {"study.mix": _paired_audio()})
        arguments = {**producer, "envelope": envelope, "score": score}
        result = PortableKnowledgeTests.invoke(self, program, arguments, ["witness"])
        self.assertEqual(result["witness"]["object"], sound["id"])
        self.assertEqual(result["witness"]["sha256"], resource["sha256"])
        self.assertEqual(result["witness"]["executionReceipt"], envelope["receipt"])
        for field, altered in (("sameTimeOrigin", False), ("nativeScore", {"unrelated": True})):
            with self.subTest(field=field), self.assertRaisesRegex(Exception, "actual-playable-common-origin"):
                tampered = deepcopy(arguments)
                tampered["envelope"]["result"]["objects"][0]["payload"][field] = altered
                PortableKnowledgeTests.invoke(self, program, tampered, ["witness"])


class ActualSelectedNativeCatalog(unittest.TestCase):
    def test_the_language_input_contains_the_actual_selected_event_without_edit_authority(self):
        actual = {"id": "owned:event-container", "type": "music:score", "payload": {"score": {"events": [
            {"pitch": 60, "evidenceState": "observed", "source": "retained-evidence"}]}}}
        catalog = {"namespace": "owned", "revision": "pinned", "records": {"objects": []}, "query_pointers": [""], "editable_fields": {}}
        context = {"selection": {"namespace": "owned", "revision": "pinned", "object": actual["id"], "selector": "/payload/score/events/0"}}
        calls = []

        def query(request, budget):
            calls.append(request)
            budget.charge(work=1)
            return {"records": [actual]}

        result = selected_native_catalog(context, catalog, query, Budget(1 << 20, 100000, 1 << 20))
        self.assertEqual(result["selected_native"]["value"], actual["payload"]["score"]["events"][0])
        self.assertEqual(result["editable_fields"], {})
        self.assertEqual(calls[0]["revision"], "pinned")
        for changed in ({"revision": "changed"}, {"selector": "/payload/score/events/1"}):
            with self.subTest(changed=changed), self.assertRaises(OwnedFault):
                selected_native_catalog({"selection": {**context["selection"], **changed}}, catalog, query, Budget(1 << 20, 100000, 1 << 20))
