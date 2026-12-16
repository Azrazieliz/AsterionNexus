package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusEpisodeStoragePhasesTest {
    private val id="b".repeat(64)
    private fun source(duration:Long,fps:Double=24.0)=NexusVideoExport.Source(
        NexusRegistry.Item(16L,id,"episode.mp4","video/mp4","device","one",4096L),
        java.io.File("never-opened"),duration,0,
        listOf(NexusVideoExport.AudioTrack(1,"ja","audio/mp4a-latm",true,48000,2),
            NexusVideoExport.AudioTrack(2,"ko","audio/mp4a-latm",false,96000,6)),0,fps)
    private val profile=NexusVideoExport.Profile(1280,720,4000000,false,false)
    @Test fun longTimelinesUseThePlayerClockAndOnlyTheChosenSoundtrack(){
        val episode=24L*60*1000
        val clips=List(100){NexusVideoExport.Clip(id,0,episode)}
        val inputs=List(100){source(episode)}
        val duration=NexusVideoExport.timelineDuration(clips,inputs)
        assertEquals(40L*60*60*1000,duration)
        val silent=NexusVideoExport.encodeBudget(clips,inputs,List(100){-1},profile.copy(mute=true))
        val stereo=NexusVideoExport.encodeBudget(clips,inputs,List(100){1},profile)
        val multi=NexusVideoExport.encodeBudget(clips,inputs,List(100){if(it==1)2 else -1},profile)
        assertEquals(4000000L*duration/8000L,silent.payload)
        assertEquals(4512000L*duration/8000L,stereo.payload)
        assertTrue(multi.payload>stereo.payload)
        assertTrue(silent.tables>(1L shl 20))
        assertTrue(multi.tables>stereo.tables&&stereo.tables>silent.tables)
        assertTrue(multi.liveWrites>stereo.liveWrites&&stereo.liveWrites>silent.liveWrites)
        val fast=NexusVideoExport.encodeBudget(clips,inputs.map{it.copy(framesPerSecond=60.0)},List(100){1},profile)
        assertTrue(fast.tables>stereo.tables)
        val trimmed=NexusVideoExport.encodeBudget(clips.map{it.copy(startMs=episode/2)},inputs,List(100){1},profile)
        assertEquals(stereo.payload/2L,trimmed.payload)
        assertTrue(trimmed.tables<stereo.tables)
        assertThrows(IllegalStateException::class.java){
            NexusVideoExport.encodeBudget(clips,inputs,List(100){7},profile)
        }
    }
    @Test fun refusesUnrepresentableSourceOrPlayerClocksAndWrappedReadback(){
        val max=Int.MAX_VALUE.toLong()
        val clip=NexusVideoExport.Clip(id,0L,max)
        assertEquals(max,NexusVideoExport.timelineDuration(listOf(clip),listOf(source(max))))
        assertThrows(IllegalArgumentException::class.java){
            NexusVideoExport.timelineDuration(listOf(clip,clip.copy(endMs=1)),listOf(source(max),source(1)))
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusVideoExport.timelineDuration(listOf(clip.copy(startMs=Long.MAX_VALUE-1,endMs=Long.MAX_VALUE)),
                listOf(source(Long.MAX_VALUE)))
        }
        val fortyHours=40L*60*60*1000
        NexusVideoExport.requireDuration(fortyHours,fortyHours-10)
        assertThrows(IllegalStateException::class.java){
            NexusVideoExport.requireDuration(fortyHours,(fortyHours*90 and 0xffffffffL)/90)
        }
        assertThrows(IllegalStateException::class.java){NexusVideoExport.requireDuration(1L,0L)}
    }
    @Test fun selectedTracksDoNotInflatePublicationOrIntroduceTheFormerEightGiBLimit(){
        val video=5L shl 30
        val selected=12L shl 30
        val index=1L shl 20
        assertEquals(video+selected+index,NexusVideoExport.phaseBytes(video,selected,index))
        assertEquals(video+index,NexusVideoExport.phaseBytes(video,0L,index))
        assertThrows(ArithmeticException::class.java){NexusVideoExport.phaseBytes(Long.MAX_VALUE,1L)}
        assertThrows(IllegalArgumentException::class.java){NexusVideoExport.phaseBytes(0L,-1L)}
    }
    @Test fun identicalVideoBytesDoNotTransferAnExactLocationHold(){
        val sha="a".repeat(64)
        val left=NexusRegistry.Item(16L,sha,"episode.mp4","video/mp4","device","one",4096L)
        val right=NexusRegistry.Item(28L,sha,"episode.mp4","video/mp4","device","two",4096L)
        val a=NexusVideoExport.locationPin(left,null)
        val b=NexusVideoExport.locationPin(right,null)
        assertEquals(sha,a.getString("sha256"))
        assertEquals(sha,b.getString("sha256"))
        assertNotEquals(NexusCorpusProtocol.digest(a),NexusCorpusProtocol.digest(b))
        assertFalse(a.toString().contains("episode.mp4"))
    }
    @Test fun untouchedLegacyManifestRetainsItsKeyAndExactAliasesGetDistinctKeys(){
        val ids=listOf("a".repeat(64),"b".repeat(64))
        val old=NexusEpisodeAssembly.identity("Season",ids,null)
        val first=org.json.JSONArray().put(org.json.JSONObject().put("sha256",ids[0]).put("location",2L))
        val other=org.json.JSONArray().put(org.json.JSONObject().put("sha256",ids[0]).put("location",3L))
        assertEquals("assembly-v2:Season:"+ids.joinToString(","),old)
        assertNotEquals(old,NexusEpisodeAssembly.identity("Season",ids,first))
        assertNotEquals(NexusEpisodeAssembly.identity("Season",ids,first),NexusEpisodeAssembly.identity("Season",ids,other))
    }
}
