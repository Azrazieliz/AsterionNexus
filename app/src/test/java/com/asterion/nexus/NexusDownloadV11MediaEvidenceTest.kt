package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11MediaEvidenceTest {
    private val video=NexusDownloadV11MediaEvidence.Track(1,"vide","video/avc","und",10_000_000,"geometry+edit-list","codec","all-video-packets",300,0,9_966_666,false)
    private val audio=NexusDownloadV11MediaEvidence.Track(2,"soun","audio/mp4a-latm","jpn",10_000_000,"audio-table","aac","all-audio-packets",469,0,9_984_000,false)
    private val subtitle=NexusDownloadV11MediaEvidence.Track(3,"sbtl","text/3gpp","eng",9_500_000,"timed-text-table","tx3g","all-cues",12,100_000,9_000_000,true)
    private fun proof(vararg t:NexusDownloadV11MediaEvidence.Track)=NexusDownloadV11MediaEvidence.Proof("source-metadata",t.toList())
    private fun ints(vararg n:Int)=java.nio.ByteBuffer.allocate(n.size*4).apply{n.forEach{putInt(it)}}.array()
    private fun box(type:String,vararg payload:ByteArray):ByteArray{
        val data=payload.fold(ByteArray(0)){a,b->a+b}
        return ints(data.size+8)+type.toByteArray(Charsets.US_ASCII)+data
    }
    private fun fakeContainer(extraNonzero:Boolean,sampleCount:Int=1):ByteArray{
        val ftyp=box("ftyp","isom".toByteArray(),ints(0),"isom".toByteArray())
        val media=if(extraNonzero)byteArrayOf(1,2,3,4,9)else byteArrayOf(1,2,3,4)
        val mdat=box("mdat",media);val start=ftyp.size+8
        val tkhd=ByteArray(84).apply{java.nio.ByteBuffer.wrap(this).putInt(12,1)}
        val hdlr=ByteArray(12).apply{"vide".toByteArray().copyInto(this,8)}
        val stbl=box("stbl",box("stsd",ints(0,1),box("avc1",byteArrayOf(0,0,0,0,0,0,0,1))),box("stsc",ints(0,1,1,1,1)),
            box("stsz",ints(0,4,sampleCount)),box("stco",ints(0,1,start)))
        val moov=box("moov",box("mvhd",ByteArray(100)),box("trak",box("tkhd",tkhd),box("mdia",box("mdhd",ByteArray(24)),box("hdlr",hdlr),box("minf",box("dinf",box("dref",ints(0,1),box("url ",ints(1)))),stbl))))
        return ftyp+mdat+moov
    }
    @Test fun actualMp4ChunkCoverageRejectsHiddenDataAndIncompleteSampleRoster(){
        val f=java.io.File.createTempFile("native-media-structure-", ".mp4")
        val parse=NexusDownloadV11MediaEvidence::class.java.getDeclaredMethod("structure",java.io.File::class.java,kotlin.jvm.functions.Function0::class.java,Boolean::class.javaPrimitiveType,Boolean::class.javaPrimitiveType).apply{isAccessible=true}
        try{
            f.writeBytes(fakeContainer(false));val accepted=parse.invoke(NexusDownloadV11MediaEvidence,f,{false},false,false);assertNotNull(accepted)
            val changed=fakeContainer(false).apply{this[28]=7};f.writeBytes(changed)
            assertNotEquals(accepted,parse.invoke(NexusDownloadV11MediaEvidence,f,{false},false,false))
            for(bad in listOf(fakeContainer(true),fakeContainer(false,2))){
                f.writeBytes(bad)
                try{parse.invoke(NexusDownloadV11MediaEvidence,f,{false},false,false);fail("Malformed or unaccounted source media admitted")}
                catch(e:java.lang.reflect.InvocationTargetException){assertTrue(e.cause is IllegalArgumentException)}
            }
        }finally{f.delete()}
    }
    @Test fun exactOriginalWithRealAdditionalTextIsImprovement(){assertTrue(NexusDownloadV11MediaEvidence.improves(proof(video,audio),proof(video,audio,subtitle)))}
    @Test fun samplesClocksMetadataAndOldTrackRosterCannotChange(){
        val old=proof(video,audio)
        for(candidate in listOf(proof(video.copy(samples="different"),audio,subtitle),proof(video.copy(clockUs=10_000_001),audio,subtitle),
            proof(video,subtitle),proof(audio,video,subtitle),proof(video,audio,subtitle).copy(metadata="changed"),
            proof(video,audio.copy(structure="different edit"),subtitle),proof(video,audio,subtitle.copy(validEnglishText=false)),
            proof(video,audio,subtitle.copy(first=-1)),proof(video,audio,subtitle.copy(last=10_000_000))))
            assertFalse(NexusDownloadV11MediaEvidence.improves(old,candidate))
    }
    @Test fun aSecondExistingEnglishTrackDoesNotJustifyReplacingOriginal(){
        assertFalse(NexusDownloadV11MediaEvidence.improves(proof(video,audio,subtitle),proof(video,audio,subtitle,subtitle.copy(id=4))))
    }
    @Test fun exactOriginalWithSmallerContainerIsStorageImprovementOnly(){
        val original=proof(video,audio)
        assertEquals("same-publisher-exact-packets-smaller-original-container/1",NexusDownloadV11MediaEvidence.improvementKind(original,original,1000,900))
        assertNull(NexusDownloadV11MediaEvidence.improvementKind(original,original,900,1000))
        assertNull(NexusDownloadV11MediaEvidence.improvementKind(original,proof(video.copy(samples="different"),audio),1000,900))
    }
    @Test fun metadataFlagAloneCannotReplaceAnOriginal(){
        assertFalse(NexusDownloadV11MediaEvidence.improves(proof(video,audio),proof(video,audio,subtitle.copy(count=0))))
    }
}
