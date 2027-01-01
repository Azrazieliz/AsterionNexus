package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class NexusSpeechShapeTest{
    @get:Rule val folder=TemporaryFolder()
    @Test fun exactActorRetainsConstantArticulationAndClosesDuringOtherSpeakerCut(){
        val n=8000
        val sound=E04Sound("E06","00000000-0000-0000-0000-000000000001","output-0.wav","a".repeat(64),44+3L*n,
            "00000000-0000-0000-0000-000000000002","b".repeat(64),"c".repeat(64),8000,1,n)
        val cue=E04Cue(sound,0,gain=1.0)
        val wave=folder.newFile().also{it.writeBytes(NexusArrangement.header(n,8000,1)+ByteArray(n*3){i->if(i%3==2)32 else 0})}
        val inventory=listOf(E04PhoneWeight(1,"x","phone",0.0))
        val study=NexusSpeechShape.Study(cue,wave,"d".repeat(64),inventory,listOf(
            NexusSpeechShape.Span("A",1,0,4000),NexusSpeechShape.Span("B",1,4000,8000)))
        val mapping=inventory.map{it.copy(weight=0.75)}
        assertEquals(listOf(E04ShapeKey(0,0.75),E04ShapeKey(1,0.75)),NexusSpeechShape.speechKeys(study,"A",mapping,0,2,4,4,8000){})
        assertEquals(listOf(E04ShapeKey(0,0.0),E04ShapeKey(1,0.0)),NexusSpeechShape.speechKeys(study,"A",mapping,2,2,4,4,8000){})
        assertEquals(listOf(E04ShapeKey(0,0.75)),NexusSpeechShape.speechKeys(study,"B",mapping,3,1,4,4,8000){})
        assertThrows(IllegalArgumentException::class.java){NexusSpeechShape.speechKeys(study,"unknown",mapping,0,2,4,4,8000){}}
        val rig=E04Rig(1,"f".repeat(64),morph=E04Sculpt(2,0.125,listOf(0.0,0.05,0.0),listOf(E04ShapeKey(0,0.0))))
        val mesh=E04Surface(sound.result,"output-0.glb",1024,"e".repeat(64),sound.namespace,sound.producer,sound.revision,skin=rig)
        val established=NexusSpeechShape.applyRetained(study,mesh,checkNotNull(rig.morph),"A",mapping,0,2,4,4,48000){}
        val previous=mesh.copy(skin=rig.copy(morph=established))
        val take=E04Take("project",name="Scene",fps=4,shots=listOf(
            E04Shot(instruction="A speaks",frames=2,surface=previous),E04Shot(instruction="B speaks",frames=2)),cues=listOf(cue))
        val carried=NexusSpeechShape.carryRetained(take,1,previous,{}){study}
        val next=checkNotNull(checkNotNull(carried.skin).morph)
        assertEquals(established.speech?.geometry,next.speech?.geometry)
        assertEquals("A",next.speech?.speaker);assertEquals(2,next.speech?.first)
        assertEquals(2,next.speech?.frames);assertEquals(List(2){E04ShapeKey(it,0.0)},next.keys)
        assertEquals(carried,E04Surface.read(carried.json()))
        assertEquals(next,NexusSpeechShape.applyRetained(study,carried,next,"A",mapping,2,2,4,4,48000) {})
        assertThrows(IllegalStateException::class.java){NexusSpeechShape.carryRetained(take.copy(cues=emptyList()),1,previous,{}){study}}
    }
    @Test fun avatarVowelClockRetainsSilenceUnknownPhonesAndExactCuePlacement(){
        val n=8000
        val sound=E04Sound("E06","00000000-0000-0000-0000-000000000001","output-0.wav","a".repeat(64),44+3L*n,
            "00000000-0000-0000-0000-000000000002","b".repeat(64),"c".repeat(64),8000,1,n)
        val cue=E04Cue(sound,1,gain=1.0)
        val wave=folder.newFile().also{it.writeBytes(NexusArrangement.header(n,8000,1)+ByteArray(n*3){i->if(i/3<4000&&i%3==2)32 else 0})}
        val inventory=listOf(E04PhoneWeight(1,"x","ɑ",0.0),E04PhoneWeight(2,"x","unsupported",0.0),E04PhoneWeight(3,"x","u",0.0))
        val study=NexusSpeechShape.Study(cue,wave,"d".repeat(64),inventory,listOf(NexusSpeechShape.Span("Actor",1,0,2000),
            NexusSpeechShape.Span("Actor",2,2000,4000),NexusSpeechShape.Span("Actor",3,4000,8000)))
        val clock=checkNotNull(NexusAvatarSpeechClock.clock(study,"Actor",6,4,8000){})
        val runs=clock.getJSONArray("runs");assertEquals(3,runs.length());assertEquals(1,clock.getInt("unmappedPhoneIntervals"))
        assertEquals(0,runs.getJSONObject(0).getInt("first"));assertEquals(1,runs.getJSONObject(1).getInt("first"))
        assertEquals(1.0,runs.getJSONObject(1).getJSONArray("weights").getDouble(0),0.0)
        assertEquals(2,runs.getJSONObject(2).getInt("first"));assertEquals(6,runs.getJSONObject(2).getInt("end"))
        assertEquals(0.0,runs.getJSONObject(2).getJSONArray("weights").getDouble(2),0.0)
        val retry=study.copy(cue=cue.copy(id=java.util.UUID.randomUUID().toString()))
        assertEquals(NexusCorpusProtocol.digest(clock),NexusCorpusProtocol.digest(checkNotNull(NexusAvatarSpeechClock.clock(retry,"Actor",6,4,8000){})))
    }
    @Test fun exactDisjointCutsOfOnePerformanceRetainSpeechAndQuietGaps(){
        val n=8000
        val sound=E04Sound("E06","00000000-0000-0000-0000-000000000001","output-0.wav","a".repeat(64),44+3L*n,
            "00000000-0000-0000-0000-000000000002","b".repeat(64),"c".repeat(64),8000,1,n)
        val cue=E04Cue(sound,0,start=0,end=4000,gain=1.0)
        val wave=folder.newFile().also{it.writeBytes(NexusArrangement.header(n,8000,1)+ByteArray(n*3){i->if(i%3==2)32 else 0})}
        val inventory=listOf(E04PhoneWeight(1,"x","ɑ",0.0),E04PhoneWeight(2,"x","u",0.0))
        val study=NexusSpeechShape.Study(cue,wave,"d".repeat(64),inventory,listOf(NexusSpeechShape.Span("Actor",1,0,4000),NexusSpeechShape.Span("Actor",2,4000,8000)))
        val second=study.copy(cue=cue.copy(frame=3,start=4000,end=8000,id=java.util.UUID.randomUUID().toString()))
        val combined=checkNotNull(NexusAvatarSpeechClock.cutClock(listOf(second,study),6,4,8000){})
        val runs=combined.getJSONArray("runs")
        assertEquals(4,runs.length());assertEquals(2,combined.getInt("observedPhoneIntervals"))
        val actual=List(6){frame->
            val row=(0 until runs.length()).map(runs::getJSONObject).single{frame in it.getInt("first") until it.getInt("end")}
            List(5){row.getJSONArray("weights").getDouble(it)}
        }
        assertEquals(listOf(1.0,0.0,0.0,0.0,0.0),actual[0]);assertEquals(actual[0],actual[1])
        assertEquals(List(5){0.0},actual[2]);assertEquals(listOf(0.0,0.0,1.0,0.0,0.0),actual[3])
        assertEquals(actual[3],actual[4]);assertEquals(actual[2],actual[5])
        assertNull(NexusAvatarSpeechClock.cutClock(listOf(study,second.copy(cue=second.cue.copy(frame=1))),6,4,8000){})
        assertNull(NexusAvatarSpeechClock.cutClock(listOf(study,second.copy(spans=listOf(NexusSpeechShape.Span("Other",2,4000,8000)))),6,4,8000){})
    }
    @Test fun exactPhoneWeightsFollowSamplesAndActorRatherThanLoudness(){
        val sound=E04Sound("E06","00000000-0000-0000-0000-000000000001","output-0.wav","a".repeat(64),44+3L*8000,
            "00000000-0000-0000-0000-000000000002","b".repeat(64),"c".repeat(64),8000,1,8000)
        val cue=E04Cue(sound,1,start=1000,end=7000)
        val placement=cue.place(10,4,8000)
        val spans=listOf(NexusSpeechShape.Span("A",1,1000,3000),NexusSpeechShape.Span("A",2,3000,4000),
            NexusSpeechShape.Span("B",1,4000,5000),NexusSpeechShape.Span("A",1,5000,7000))
        val mapping=mapOf(1L to 1.0,2L to 0.0)
        val expected=doubleArrayOf(0.0,1.0,0.0,1.0,0.0)
        assertArrayEquals(expected,NexusSpeechShape.weights(spans,placement,"A",mapping,0,5,4,8000),1e-12)
        assertArrayEquals(doubleArrayOf(0.0,0.0,0.5,0.0,0.0),NexusSpeechShape.weights(spans,placement,"B",mapping,0,5,4,8000),1e-12)
        assertArrayEquals(expected.copyOfRange(2,4),NexusSpeechShape.weights(spans,placement,"A",mapping,2,2,4,8000),1e-12)
    }
}
