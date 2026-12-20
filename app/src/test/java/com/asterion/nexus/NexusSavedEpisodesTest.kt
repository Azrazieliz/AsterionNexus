package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NexusSavedEpisodesTest {
    private val ids=listOf("f".repeat(64),"a".repeat(64))
    private val pins=ids.mapIndexed{i,sha->
        JSONObject().put("location",12+i).put("sha256",sha).put("bytes",100)
            .put("source","local").put("accountDigest",NexusOriginalStore.sourceKey("device"))
    }
    private fun output(encoded:Boolean)=NexusRegistry.Item(90L,"4".repeat(64),"Series.mp4",
        "video/mp4",if(encoded)"nexus-video-edit" else "nexus-assembly","device",200L)
    private fun indexed(row:JSONObject,encoded:Boolean):JSONObject{
        val item=output(encoded)
        return NexusMediaOutputProof.bind(row.put("state","INDEXED"),
            NexusMediaOutputProof.Proof(item.sha256,item.length))
    }
    private fun fails(read:()->Any){assertTrue(runCatching{read()}.isFailure)}

    @Test fun savedViewWitnessDistinguishesLocationAndIssuedRenderEvenWithSameBytes(){
        val item=output(true)
        val saved=NexusSavedEpisodes.Saved(item,"1".repeat(64))
        fun row(id:Long=item.locationId,name:String=item.displayName,bytes:Long=item.length)=
            NexusRegistry.Item(id,item.sha256,name,item.mime,item.sourceKind,item.accountKey,bytes)
        assertEquals(item.locationId,NexusRegistry.Item.selectionLocation(saved.selection.substringBeforeLast('/')))
        assertEquals(saved.selection,saved.copy(item=row()).selection)
        assertTrue(saved.selection!=saved.copy(item=row(id=91L)).selection)
        assertTrue(saved.selection!=saved.copy(item=row(name="Renamed.mp4")).selection)
        assertTrue(saved.selection!=saved.copy(item=row(bytes=201L)).selection)
        assertTrue(saved.selection!=saved.copy(origin="2".repeat(64)).selection)
    }

    @Test fun exactProjectCannotBorrowAnotherLocationsCopyOrProof(){
        val locations=JSONArray(pins)
        val id=NexusOriginalStore.sourceKey(NexusEpisodeAssembly.identity("Series",ids,locations))
        val saved=NexusSavedEpisodes.Saved(output(false),id)
        val row=indexed(JSONObject().put("title","Series").put("project_id",id)
            .put("policy","exact_repeated_edges_only").put("validation","exact-packet-equality/1")
            .put("join_validation","exact-av-boundary-pts/1").put("duration_us",2000L)
            .put("sources",JSONArray(ids.mapIndexed{i,sha->
                val start=i*1000L
                JSONObject().put("sha256",sha).put("start_us",start).put("end_us",start+1000L)
                    .put("audio_track",1).put("source_keep_ranges_us",JSONArray().put(
                        JSONObject().put("from_us",0L).put("output_from_us",start)
                            .put("output_until_us",start+1000L).put("until_us",1000L)))
            })).put("source_locations",locations),false)
        fun inspect()=NexusSavedEpisodes.details(row,id,saved)
        assertEquals(12L,inspect().pins.getValue(ids.first()).first)
        row.put("state","VERIFIED")
        fails{inspect()}
        row.put("state","INDEXED").put("output_sha256",ids.last())
        fails{inspect()}
        row.put("output_sha256",saved.item.sha256)
        pins[0].put("location",300L)
        fails{inspect()}
    }

    private fun savedEdit(order:List<Int>):Triple<JSONObject,String,NexusSavedEpisodes.Saved>{
        val clips=JSONArray(order.mapIndexed{i,source->
            val start=if(i==0)7000L else 1000L
            JSONObject().put("sha256",ids[source]).put("start_ms",start).put("end_ms",start+1000L)
                .put("audio_track",if(i==0)2 else -1)
        })
        val row=JSONObject().put("version",2).put("title","Series").put("clips",clips)
            .put("width",720).put("height",480).put("bitrate",1800000).put("hevc",false)
            .put("mute",false).put("omit_other_tracks",true).put("duration_ms",1000L*order.size)
            .put("source_locations",JSONArray(order.distinct().sortedBy{ids[it]}.map{pins[it]}))
        val id=NexusOriginalStore.sourceKey(row.toString())
        indexed(row,true).put("validation","track, duration and representative decode")
        if(order.size>1)row.put("join_validation",NexusEpisodeJoinReadback.METHOD)
            .put("reopened_intervals",JSONArray(order.indices.map{i->
                val start=i*1_000_000L
                JSONObject().put("output_from_us",start).put("output_until_us",start+1_000_000L)
                    .put("first_frame_us",start).put("last_frame_us",start+950_000L)
            }))
        val saved=NexusSavedEpisodes.Saved(output(true),NexusOriginalStore.sourceKey("video-edl-v2:"+id))
        return Triple(row,id,saved)
    }

    @Test fun singleTrimHasNoJoinAndCannotBorrowAnUnboundReceipt(){
        val (row,id,saved)=savedEdit(listOf(0))
        fun inspect()=NexusSavedEpisodes.details(row,id,saved)
        val cut=inspect().spans.single()
        assertEquals(7_000_000L,cut.from)
        assertEquals(1_000_000L,cut.end)
        assertTrue(cut.firstFrame==null && cut.lastFrame==null)
        fails{NexusEpisodeJoinReview.intervals(row,true)}
        fails{NexusSavedEpisodes.details(row,id,saved.copy(origin=ids.last()))}
        row.put("reopened_intervals",JSONArray())
        fails{inspect()}
        row.remove("reopened_intervals")
        row.getJSONArray("clips").getJSONObject(0).put("start_ms",6000L).put("end_ms",7000L)
        fails{inspect()}
    }

    @Test fun repeatedClipsUseTheExactEditListWithoutRelaxingAutomaticOrder(){
        for(order in listOf(listOf(0,0),listOf(0,1,0,0))){
            val (row,id,saved)=savedEdit(order)
            fun inspect()=NexusSavedEpisodes.details(row,id,saved)
            val result=inspect()
            assertEquals(order.map{ids[it]},result.spans.map{it.sha})
            assertEquals(order.distinct().size,result.pins.size)
            assertEquals(listOf(2,-1),result.spans.take(2).map{it.track})
            fails{NexusEpisodeJoinReview.intervals(row,true)}
            row.getJSONArray("reopened_intervals").getJSONObject(1).put("output_from_us",1_000_001L)
            fails{inspect()}
            row.remove("reopened_intervals")
            fails{inspect()}
        }
    }

    @Test fun timelineReceiptMustBelongToExactlyThisEditAndAudioTrack(){
        val clips=JSONArray(ids.mapIndexed{i,sha->
            JSONObject().put("sha256",sha).put("start_ms",0L).put("end_ms",1000L)
                .put("audio_track",if(i==0)2 else -1)
        })
        val row=JSONObject().put("version",2).put("title","Series").put("clips",clips)
            .put("width",720).put("height",480).put("bitrate",1800000).put("hevc",false)
            .put("mute",false).put("omit_other_tracks",true).put("duration_ms",2000L)
            .put("required_audio_rate",48000).put("source_locations",JSONArray(pins.reversed()))
        val id=NexusOriginalStore.sourceKey(row.toString())
        val saved=NexusSavedEpisodes.Saved(output(true),NexusOriginalStore.sourceKey("video-edl-v2:"+id))
        indexed(row,true).put("validation","track, duration and representative decode")
            .put("join_validation",NexusEpisodeJoinReadback.METHOD)
            .put("reopened_intervals",JSONArray(ids.indices.map{i->
                val start=i*1_000_000L
                JSONObject().put("output_from_us",start).put("output_until_us",start+1_000_000L)
                    .put("first_frame_us",start).put("last_frame_us",start+950_000L)
            }))
        fun inspect()=NexusSavedEpisodes.details(row,id,saved)
        assertEquals(listOf(2,-1),inspect().spans.map{it.track})
        val dir=Files.createTempDirectory("saved-episode").toFile().canonicalFile
        try{
            val other=dir.resolve(saved.origin+".json")
            other.writeText("unrelated")
            fails{NexusSavedEpisodes.receipt(dir,saved)}
            val exact=dir.resolve(id+".json")
            exact.writeText(row.toString())
            assertEquals(exact,NexusSavedEpisodes.receipt(dir,saved))
        }finally{dir.deleteRecursively()}
        clips.getJSONObject(0).put("audio_track",3)
        fails{inspect()}
        clips.getJSONObject(0).put("audio_track",2)
        row.put("mute",true)
        fails{inspect()}
        row.remove("source_locations")
        fails{inspect()}
    }
}
