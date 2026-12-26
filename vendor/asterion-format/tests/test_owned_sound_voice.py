"""Deferred exact Sound/Voice authority checks, not musical quality evidence.

No fixture has been executed in the source-only phase. The native cases use
the actual portable interpreter after a separately authorized native build.
"""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import io
import os
import struct
import wave
import tempfile
import unittest
import uuid

from asterion.native_host import NativeLibrary
from asterion.knowledge_providers import Assembly, Program, ordinary_contract
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import WorkItem
from asterion.owned.resolver_native import call, const, record
from asterion.owned.sound_voice import prepare_passages, source_bindings
from asterion.owned.sound_voice_native import source_functions, binding_functions
from asterion.owned.sound_native import sound_mode_functions
from asterion.owned.sound_remix_native import functions as remix_functions
from asterion.owned.voice_native import identity_functions


LIMITS={"maximum_passages":4,"maximum_events":8,"maximum_text_bytes":128,"maximum_output_samples":19200}


def performance():
    passages=[{"id":"line","text":"雪a","instruction":"Perform the exact line.","mode":"singing","events":["n1","n2"],
        "lyrics":[{"event":"n1","text_start":0,"text_end":1,"effort":.4,"register":"head","dynamics":.5},
                  {"event":"n2","text_start":1,"text_end":2,"effort":.5,"register":"head","dynamics":.6}]}]
    source={"id":"lead","vocal":{"passages":passages}}
    events=[{"id":"n1","source":"lead","kind":"note","start":{"numerator":1,"denominator":10},
        "duration":{"numerator":1,"denominator":10},"frequency_hz":220},
        {"id":"n2","source":"lead","kind":"note","start":{"numerator":1,"denominator":5},
        "duration":{"numerator":1,"denominator":10},"frequency_hz":330},
        {"id":"gap","source":"lead","kind":"rest","start":0,"duration":{"numerator":1,"denominator":10}},
        {"id":"drum","source":"percussion","kind":"acoustic-event","start":0,"duration":{"numerator":1,"denominator":10}}]
    return {"source":source,"realization":{"sources":[source,{"id":"percussion"}],"events":events},
        "sampleRate":48000,"sampleCount":19200}


class SoundVoiceAuthority(unittest.TestCase):
    def prepare(self,value):
        return prepare_passages(value,**LIMITS,budget=Budget(1<<20,100_000,1<<20))

    def test_exact_native_notes_and_unicode_lyrics_remain_source_authority(self):
        value=performance();original=deepcopy(value);result=self.prepare(value)
        self.assertEqual(value,original)
        self.assertEqual((result[0]["startSample"],result[0]["endSample"]),(4800,14400))
        self.assertEqual(result[0]["text"],"雪a")
        self.assertEqual(result[0]["score"]["notes"][0]["start"],{"numerator":0,"denominator":1})
        self.assertEqual([note["frequency_hz"] for note in result[0]["score"]["notes"]],[220,330])
        self.assertEqual(result[0]["sourceEvents"],["n1","n2"])

    def test_omitted_duplicated_or_foreign_events_never_become_complete(self):
        changes=[lambda value:value["source"]["vocal"]["passages"][0].update(events=["n1"]),
            lambda value:value["source"]["vocal"]["passages"][0].update(events=["n1","n1"]),
            lambda value:value["source"]["vocal"]["passages"][0].update(events=["n1","drum"]),
            lambda value:value["realization"]["events"].append(deepcopy(value["realization"]["events"][0]))]
        for change in changes:
            value=performance();change(value)
            with self.assertRaises(OwnedFault):self.prepare(value)

    def test_foreign_source_substitution_and_fractional_sample_boundaries_fail(self):
        value=performance();value["source"]=deepcopy(value["source"]);value["source"]["vocal"]["passages"][0]["text"]="changed"
        with self.assertRaises(OwnedFault):self.prepare(value)
        value=performance();value["realization"]["events"][0]["start"]={"numerator":1,"denominator":7}
        with self.assertRaises(OwnedFault):self.prepare(value)

    def test_actual_artist_operator_is_never_silently_overwritten(self):
        prior={"namespace":"artist-source","revision":"original","operation":"perform","performanceRole":"performance","signalRole":"waveform"}
        voice={"namespace":"voice-file","revision":"selected","operation":"realize/sound/actual","constructionRole":"performance"}
        with self.assertRaises(OwnedFault):source_bindings(performance()["realization"],{"lead":prior},voice)
        result=source_bindings(performance()["realization"],{},voice)
        self.assertEqual(result["lead"]["performanceRole"],"performance")
        self.assertEqual(result["lead"]["revision"],"selected")
        self.assertNotIn("percussion",result)
        self.assertEqual(source_bindings(performance()["realization"],{"lead":prior},None),{"lead":prior})


class NativeSoundVoiceAuthority(SoundVoiceAuthority):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY",os.environ,
            "An explicitly authorized environment must supply the independently built native library.")
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup);self.root=Path(self.directory.name)
        self.namespace=str(uuid.uuid4());self.key=self.root/"test-key"
        # Published Ed25519 test vector, never an owner credential.
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}

    def evaluate(self,expression,*,extra_functions=None,audio_bytes=None):
        item=WorkItem("authored-sound-voice-authority","K07","original",None,(),self.namespace,"test",
            ("native-semantic-invariant",),{"export_policy":{},"maximum_input_bytes":32<<20},1)
        assembly=Assembly(item,Budget(512<<20,1_000_000_000,512<<20),self.namespace)
        dependencies=[]
        if audio_bytes is not None:
            digest=sha256(audio_bytes).hexdigest()
            resource=assembly.object("source/original-audio","native:resource",{"mime":"audio/wav","size":len(audio_bytes),
                "sha256":digest,"chunks":[assembly.bytes(audio_bytes)]})
            dependencies.append({"table":"objects","id":resource})
            expression=expression({"namespace":self.namespace,"revision":"self","object":resource,"sha256":digest})
        assembly.program("regression",Program(record(value=expression),{**source_functions(LIMITS),**binding_functions(),
            **sound_mode_functions(),**remix_functions(self.namespace,{"sample_rate":48000}),**(extra_functions or {})}),
            ordinary_contract("regression","sound-source",[],["value"]),dependencies=dependencies)
        # Sign the ordinary profile root as the writer requires; this is a
        # deliberately narrow native regression carrier, not an acquired
        # production edition or a substitute for one.
        profile=assembly.object("asterion.profile","asterion:profile",{"content":{},"data":{"taxonomy":{"families":{},"terms":{},"candidates":{}}},"operations":assembly.operations})
        native=assembly.finish();path=self.root/(str(uuid.uuid4())+".asterion")
        native["exports"]["asterion.profile"]={**native["profile_export"],"object":profile}
        self.library.construct({"construct":True,"edit":True,"path":str(path),"namespace":self.namespace,"profile":"K07","budget":{"work":1_000_000_000,"read_bytes":128<<20,"output_bytes":64<<20,"memory_bytes":512<<20,"depth":512,"branches":1_000_000},
            "signingKeyFile":str(self.key),"trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],
            "exports":native["exports"],"ownedRoots":native["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=self.trust,compute=True,budget={"work":1_000_000_000,"read_bytes":128<<20,"output_bytes":64<<20,"memory_bytes":512<<20,"depth":512,"branches":1_000_000}) as session:
            return session.request({"method":"nativeInvoke","operation":"regression","inputs":{}})["result"]["value"]

    def prepare(self,value):
        try:return self.evaluate(call("source.passages",const(value)))
        except Exception as error:raise OwnedFault("native_rejection",str(error)) from error

    def test_resource_character_voice_reopens_bounded_pcm_without_raw_decode_operation(self):
        original=io.BytesIO()
        with wave.open(original,"wb") as writer:
            writer.setnchannels(2);writer.setsampwidth(2);writer.setframerate(8_000)
            writer.writeframes(struct.pack("<6h",-32768,16384,0,-16384,16384,0))
        plan={"source_audio_limits":{"maximumFrames":16,"maximumChannels":4,"maximumPacketFrames":8},"maximum_source_bytes":512}
        f=identity_functions(self.namespace,plan,{"waveguide":"unused-in-this-fixture"})
        def run(**override):
            def expression(handle):
                state={"resource":handle,"sampleCount":3,"sampleRate":8_000,"channels":2}
                state.update({k:v for k,v in override.items() if k!="digest"})
                if "digest" in override:
                    state["resource"]={**handle,"sha256":override["digest"]}
                return call("voice.character-waveform",const(state))
            return self.evaluate(expression,extra_functions=f,audio_bytes=original.getvalue())
        actual=run()
        self.assertEqual(actual["shape"],[1,2,3])
        self.assertEqual(actual["values"],[-1.,0.,.5,.5,-.5,0.])
        for bad in ({"sampleRate":9_000},{"sampleCount":2},{"channels":1},{"digest":"0"*64}):
            with self.assertRaises(Exception):
                run(**bad)

    def test_actual_native_controller_matches_independent_clock_reference(self):
        value=performance()
        expected=prepare_passages(value,**LIMITS,budget=Budget(1<<20,100_000,1<<20))
        self.assertEqual(self.prepare(value),expected)
        passage=value["source"]["vocal"]["passages"][0]
        passage.update(locale="ja-JP",pronunciationContext=[{"text":"雪","reading":"ゆき"}])
        expected=prepare_passages(value,**LIMITS,budget=Budget(1<<20,100_000,1<<20))
        self.assertEqual(self.prepare(value),expected)
        for override in ({"locale":""},{"locale":123},{"pronunciationContext":"bad"}):
            changed=performance();changed["source"]["vocal"]["passages"][0].update(override)
            with self.assertRaises(OwnedFault):self.prepare(changed)
            with self.assertRaises(OwnedFault):prepare_passages(changed,**LIMITS,budget=Budget(1<<20,100_000,1<<20))

    def test_native_binding_preserves_artist_conflict_and_exact_voice_scope(self):
        score=performance()["realization"]
        voice={"namespace":"voice","revision":"pinned","operation":"realize/sound/actual","constructionRole":"performance"}
        actual=self.evaluate(call("sound.source-bindings",const(score),const({}),const(voice)))
        self.assertEqual(actual,source_bindings(score,{},voice))
        with self.assertRaises(Exception):
            self.evaluate(call("sound.source-bindings",const(score),const({"lead":{**voice,"revision":"different"}}),const(voice)))

    def test_explicit_sound_modes_cannot_use_rests_or_silence_as_an_acoustic_event(self):
        complete=performance()["realization"]
        music={**complete,"events":[event for event in complete["events"] if event["kind"]!="acoustic-event"]}
        self.assertTrue(self.evaluate(call("sound.mode-matches",const(complete),const("hybrid"))))
        self.assertTrue(self.evaluate(call("sound.mode-matches",const(music),const("music"))))
        self.assertFalse(self.evaluate(call("sound.mode-matches",const(music),const("hybrid"))))
        self.assertFalse(self.evaluate(call("sound.mode-matches",const({"events":[]}),const("acoustic"))))

    def test_remix_changes_only_selected_source_gain_not_performance_or_other_stems(self):
        left={"id":"lead","signal":{"shape":[1,1,2],"values":[0.2,-0.5]},
            "source":{"gain":[{"time":0,"gain":0.8},{"time":1,"gain":0.3}],"description":"untouched"}}
        right={"id":"drums","signal":{"shape":[1,1,2],"values":[0.1,0.2]},"source":{"gain":[{"time":0,"gain":0.6}]}}
        source={"body":{"stems":[left,right]},"sourceRole":"lead"}
        revised=self.evaluate(call("sound.adjust-stems",const(source),const(0.5)))
        self.assertEqual(revised[0],{**left,"source":{**left["source"],"gain":[{"time":0,"gain":0.4},{"time":1,"gain":0.15}]}})
        self.assertEqual(revised[1],right)
        with self.assertRaises(Exception):
            self.evaluate(call("sound.adjust-stems",const({**source,"sourceRole":"missing"}),const(0.5)))

    def test_exact_event_correction_preserves_unselected_and_protected_score_material(self):
        lead={"id":"chosen","source":"voice","kind":"note","amplitude":0.8,"start":1}
        other={"id":"keep","source":"strings","kind":"note","amplitude":0.6,"start":1}
        score={"events":[lead,other],"protectedArtistEventIds":["keep"]}
        result=self.evaluate(call("sound.adjust-event",const(score),const("chosen"),const(0.25)))
        self.assertEqual(result["score"]["events"],[{**lead,"amplitude":0.2},other])
        self.assertEqual(result["original"],lead)
        with self.assertRaises(Exception):
            self.evaluate(call("sound.adjust-event",const(score),const("keep"),const(0.25)))
