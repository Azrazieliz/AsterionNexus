"""Structural voice-package tests, not evidence of singer reconstruction."""
import io
import unittest
import uuid
import wave
from hashlib import sha256
from asterion.knowledge_providers import Assembly, KnowledgeProvider, Program, R, I, character_voice_contract
from asterion.knowledge_artist_voice import materialize_artist_voice
from asterion.owned.creator import WorkItem
from asterion.owned.contracts import Budget


class ArtistVoicePackage(unittest.TestCase):
    def fixture(self):
        output=io.BytesIO()
        with wave.open(output,"wb") as writer:
            writer.setnchannels(1);writer.setsampwidth(2);writer.setframerate(16000)
            writer.writeframes(b"\x00\x00\x10\x00\xf0\xff\x00\x00")
        raw=output.getvalue();root=sha256(raw).hexdigest();ns=str(uuid.uuid4())
        item=WorkItem("authored-musician","K05","original",None,(root,),ns,
            "test-grant",("profile_valid",),{"export_policy":{},"maximum_input_bytes":32<<20},7)
        assembly=Assembly(item,Budget(128<<20,500_000_000,128<<20),ns)
        descriptor={"bytesData":list(raw),"sha256":root,"mime":"audio/wav","evidence":[root],
            "source":{"asset":"authored-acoustic-fixture","sha256":root},
            "attribution":{"canonicalIdentity":item.identity,"speaker":"authored-test-source","releaseScope":"test-only"}}
        return assembly,item,descriptor

    def test_partial_voice_keeps_actual_playable_audio_without_false_realizer(self):
        assembly,item,descriptor=self.fixture()
        artist={"voice":{"samples":["take"]}}
        result=materialize_artist_voice(KnowledgeProvider("K05",None),assembly,artist,
            {"voice/take":descriptor},item,[],None,assembly.budget)
        self.assertEqual(result["availability"]["schema"],"asterion.artist-vocal-availability/1")
        self.assertEqual(result["availability"]["state"],"partial")
        sample=assembly.records["objects"][assembly.content["artist.voice.samples"][0]]["payload"]
        self.assertEqual(sample["sha256"],descriptor["sha256"])
        self.assertEqual(sample["attribution"]["canonicalIdentity"],item.identity)
        self.assertIn("artist.voice.status",assembly.exports)
        self.assertNotIn("artist.voice",assembly.exports)
        self.assertFalse(any(name.startswith("character.") for name in assembly.exports))

    def test_actual_owned_operation_binds_artist_voice_and_native_performance_study(self):
        assembly,item,descriptor=self.fixture()
        # This is an authored contract fixture, not a qualified vocal model.
        assembly.program("artist.voice.fixture-law",Program(R(vocalState=I("/performance"))),character_voice_contract())
        artist={"voice":{"samples":["take"],"identityOperation":"artist.voice.fixture-law",
            "studies":{"authored":{"evidence":[descriptor["sha256"]],"performance":{"sampleRate":16000,"sampleCount":4}}}}}
        result=materialize_artist_voice(KnowledgeProvider("K05",None),assembly,artist,
            {"voice/take":descriptor},item,[],None,assembly.budget)
        self.assertIn("artist.voice",assembly.exports)
        self.assertEqual(assembly.operation_contract("artist.voice"),character_voice_contract())
        self.assertEqual(result["availability"]["independentAcceptance"],"required")
        self.assertIn("artist.voice.audition/authored-task",assembly.exports)
        task=assembly.records["mechanisms"][assembly.operation("artist.voice.audition/authored-task")]["payload"]
        self.assertEqual(task["continuationProtocol"],"asterion.continuation/1")
        self.assertNotIn("character.voice",assembly.exports)

    def test_instrumental_artist_keeps_voice_availability_explicit(self):
        assembly,item,_=self.fixture()
        artist={}
        result=materialize_artist_voice(KnowledgeProvider("K05",None),assembly,artist,{},item,[],None,assembly.budget)
        self.assertEqual(result["availability"]["state"],"missing-evidence")
        self.assertFalse(result["availability"]["identityRealizationAvailable"])
        self.assertIn("artist.voice.status",assembly.exports)


if __name__=="__main__":
    unittest.main()
