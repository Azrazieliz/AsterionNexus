package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor

/** Automatic Episode Assembly keeps the selected main audio. Resampling and
 * mono-to-stereo conversion are exact format negotiations, not permission to
 * remove a track. A genuinely video-only sequence remains video-only. */
internal object NexusEpisodeFallbackPolicy {
    data class Layout(val width:Double,val height:Double,val bitrate:Long,
                      val channels:Int,val rate:Int,val stageable:Boolean)
    fun profile(layouts:List<Layout>):NexusVideoExport.Profile?{
        if(layouts.isEmpty()||layouts.any{!it.width.isFinite()||!it.height.isFinite()||
                it.width<=0||it.height<=0||it.bitrate<=0})return null
        // Use the largest displayed source canvas within the existing
        // encoder envelope. Presentation.LAYOUT_SCALE_TO_FIT retains
        // each episode's aspect rather than cropping its narrative frame.
        val largest=layouts.maxByOrNull{it.width*it.height}!!
        val scale=minOf(1.0,3840.0/largest.width,2160.0/largest.height)
        val width=(floor(largest.width*scale/2).toInt()*2).coerceIn(320,3840)
        val height=(floor(largest.height*scale/2).toInt()*2).coerceIn(240,2160)
        val silent=layouts.all{it.channels==0&&it.rate==0}
        if(!silent&&layouts.any{!it.stageable||it.channels !in 1..2||it.rate !in setOf(44100,48000)})return null
        val rate=if(silent)0 else layouts.map{it.rate}.distinct().singleOrNull()?:48000
        val channels=if(silent)0 else layouts.maxOf{it.channels}
        return NexusVideoExport.Profile(width,height,layouts.maxOf{it.bitrate}.coerceIn(500_000L,50_000_000L).toInt(),
            hevc=false,mute=silent,omitOtherTracks=true,requiredAudioChannels=channels,requiredAudioRate=rate)
    }
}

/** Durable EDL for the existing transcode engine, not another renderer or
 * a second acquisition path. Bound to the ordered original SHA-256 list.
 * A restart reuses the exact cut/profile decisions and the existing export
 * proof journal. No source bytes are duplicated by this receipt. */
internal object NexusEpisodeFallback {
    data class Plan(val clips:List<NexusVideoExport.Clip>,val profile:NexusVideoExport.Profile,val evidence:String)
    private fun identity(title:String,ids:List<String>)="assembly-v2:"+title.trim()+":"+ids.joinToString(",")
    private fun receipt(context:Context,title:String,ids:List<String>):AtomicFile{
        require(title.trim().length in 1..150&&title.none{it=='/'||it=='\\'||it.isISOControl()}&&
            ids.size>=2&&ids.distinct().size==ids.size&&ids.all{it.matches(Regex("[a-f0-9]{64}"))})
        val dir=File(context.filesDir,"nexus-assemblies").canonicalFile
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        return AtomicFile(File(dir,NexusOriginalStore.sourceKey(identity(title,ids))+".transcode.json"))
    }
    internal fun decode(raw:JSONObject,title:String,ids:List<String>):Plan{
        val schema=raw.getString("schema")
        require(schema in setOf("nexus-episode-transcode/1","nexus-episode-transcode/2","nexus-episode-transcode/3","nexus-episode-transcode/4")&&raw.getString("identity")==identity(title,ids))
        val profile=raw.getJSONObject("profile")
        val p=NexusVideoExport.Profile(profile.getInt("width"),profile.getInt("height"),profile.getInt("bitrate"),
            false,profile.getBoolean("mute"),true,profile.getInt("channels"),profile.getInt("rate"))
        require(p.width in 320..3840&&p.height in 240..2160&&p.width%2==0&&p.height%2==0&&p.bitrate in 500_000..50_000_000)
        require(if(p.mute)p.requiredAudioChannels==0&&p.requiredAudioRate==0 else p.requiredAudioChannels in 1..2&&p.requiredAudioRate in setOf(44100,48000))
        val rows=raw.getJSONArray("clips")
        require(rows.length()==ids.size)
        val evidence=JSONArray()
        val clips=ids.flatMapIndexed{i,id->
            val row=rows.getJSONObject(i)
            val duration=row.getLong("duration_ms")
            val track=row.getInt("audio_track")
            require(row.getString("sha256")==id&&duration>0)
            require(if(p.mute)track==-1 else track>=0)
            val ranges=if(schema=="nexus-episode-transcode/1")
                listOf(row.getLong("start_ms") to row.getLong("end_ms"))
            else{
                val kept=row.getJSONArray("keep")
                require(kept.length() in 1..3)
                (0 until kept.length()).map{k->kept.getJSONObject(k).let{it.getLong("start_ms") to it.getLong("end_ms")}}
            }
            var previous=-1L;var total=0L
            val retained=ranges.map{(start,end)->
                require(start>=0&&start>=previous&&start<end&&end<=duration)
                previous=end;total=Math.addExact(total,end-start)
                NexusVideoExport.Clip(id,start,end,track)
            }
            require(total>=duration/2)
            val cut=total<duration
            require(row.getString("decision")==if(cut){
                when(schema){
                    "nexus-episode-transcode/1"->"exact_repeated_edge"
                    "nexus-episode-transcode/3"->"decoded_av_repeat"
                    "nexus-episode-transcode/4"->"proved_repeated_segments"
                    else->"exact_repeated_segments"
                }
            }else "keep_unproven")
            evidence.put(JSONObject(row.toString()).put("policy",
                when(schema){
                    "nexus-episode-transcode/1"->"exact-av-packet-edge/1"
                    "nexus-episode-transcode/3"->"decoded-av-guarded-repeat/1"
                    "nexus-episode-transcode/4"->"combined-exact-decoded-repeat/1"
                    else->"exact-av-multiple-retained-intervals/1"
                })
                .put("audio_policy",if(p.mute)"mute" else "main"))
            retained
        }
        if(schema=="nexus-episode-transcode/3"||schema=="nexus-episode-transcode/4"){
            val decoded=raw.optJSONArray("decoded_cuts")?:JSONArray()
            require(schema!="nexus-episode-transcode/3"||decoded.length()>0)
            require(decoded.length()==0||!p.mute)
            for(i in 0 until decoded.length())require(decoded.getJSONObject(i).getString("method")==NexusSceneCutReceipt.DECODED_METHOD)
            val cuts=NexusSceneCutReceipt.decode(decoded)
            require(cuts.size==decoded.length())
            val durations=ids.mapIndexed{i,id->id to rows.getJSONObject(i).getLong("duration_ms")}.toMap()
            require(cuts.all{cut->cut.removed.sha in durations&&cut.witness.sha in durations&&
                Math.addExact(cut.removed.end,NexusDecodedSceneAgreement.GUARD_MS)<=durations.getValue(cut.removed.sha)&&
                Math.addExact(cut.witness.end,NexusDecodedSceneAgreement.GUARD_MS)<=durations.getValue(cut.witness.sha)})
            NexusSceneCutReceipt.requireValid(clips,decoded,p.mute)
            val exact=if(schema=="nexus-episode-transcode/4")raw.getJSONArray("exact_cuts") else JSONArray()
            require(schema!="nexus-episode-transcode/4"||exact.length()>0)
            val baseline=NexusEpisodeProofReceipt.exact(exact,durations)
            val expected=NexusCombinedEpisodeTimeline.combined(baseline,cuts,durations)
            require(expected==clips.map{NexusSceneCutPolicy.Range(it.sha,it.startMs,it.endMs)}){"Episode plan contains unexplained omissions"}
            for(i in 0 until exact.length())evidence.put(exact.getJSONObject(i))
            for(i in 0 until decoded.length())evidence.put(decoded.getJSONObject(i))
            NexusEpisodeProofReceipt.requireValid(clips,durations,evidence,p.mute)
        }
        return Plan(clips,p,evidence.toString())
    }
    fun load(context:Context,title:String,ids:List<String>):Plan?{
        val file=receipt(context,title,ids)
        val bytes=try{file.openRead().use{input->
            NexusEpisodeResources.readReceipt(input,"Retained automatic assembly plan")
        }}catch(_:FileNotFoundException){return null}
        return decode(JSONObject(bytes.toString(Charsets.UTF_8)),title,ids)
    }
    @Synchronized fun prepare(context:Context,title:String,ids:List<String>,
        sources:List<NexusVideoExport.Source>,profile:NexusVideoExport.Profile,
        progress:NexusEpisodeAssembly.ProgressListener):Plan{
        load(context,title,ids)?.let{return it}
        require(sources.map{it.item.sha256}==ids)
        val main=sources.map{it.audioTracks.firstOrNull()?.index?:-1}
        if(!profile.mute)NexusEpisodeLanguage.requireCoherent(sources,main)
        val scanned=NexusEpisodeAssembly.exactPlanForSources(sources,main,progress)
        val durations=sources.associate{it.item.sha256 to it.duration}
        var proofs=scanned.proofs
        val exact=try{NexusEpisodeProofReceipt.exact(proofs,durations)}
            catch(_:IllegalArgumentException){
                // Duration/timebase mismatch cannot certify the packet cut
                // in the millisecond editing route. Preserve those originals.
                proofs=JSONArray();NexusEpisodeProofReceipt.exact(proofs,durations)
            }
        val decoded=if(!profile.mute)NexusCrossEncodeAssembly.plan(context,sources,progress,exact)else null
        return writePlan(context,title,ids,sources,profile,
            decoded?.bounds?:NexusCombinedEpisodeTimeline.bounds(exact.timeline,ids),decoded?.evidence,proofs)
    }
    @Synchronized private fun prepareDecoded(context:Context,title:String,ids:List<String>,sources:List<NexusVideoExport.Source>,
        profile:NexusVideoExport.Profile,progress:NexusEpisodeAssembly.ProgressListener,proofs:JSONArray):Boolean{
        load(context,title,ids)?.let{return true}
        if(profile.mute)return false
        val exact=try{NexusEpisodeProofReceipt.exact(proofs,sources.associate{it.item.sha256 to it.duration})}
            catch(_:IllegalArgumentException){return false}
        val decoded=NexusCrossEncodeAssembly.plan(context,sources,progress,exact)?:return false
        writePlan(context,title,ids,sources,profile,decoded.bounds,decoded.evidence,proofs)
        return true
    }
    private fun writePlan(context:Context,title:String,ids:List<String>,sources:List<NexusVideoExport.Source>,
        profile:NexusVideoExport.Profile,bounds:List<List<LongArray>>,decoded:JSONArray?,exact:JSONArray):Plan{
        require(sources.map{it.item.sha256}==ids&&bounds.size==ids.size)
        val main=sources.map{it.audioTracks.firstOrNull()?.index?:-1}
        val clips=JSONArray()
        sources.forEachIndexed{i,source->
            val ranges=bounds[i]
            val keep=JSONArray()
            ranges.forEach{range->keep.put(JSONObject().put("start_ms",range[0]).put("end_ms",range[1]))}
            clips.put(JSONObject().put("sha256",ids[i]).put("duration_ms",source.duration)
                .put("keep",keep).put("audio_track",if(profile.mute)-1 else main[i])
                .put("decision",if(ranges.sumOf{it[1]-it[0]}<source.duration){
                    if(exact.length()>0)"proved_repeated_segments" else if(decoded!=null)"decoded_av_repeat" else "exact_repeated_segments"
                }else "keep_unproven"))
        }
        val schema=if(exact.length()>0)"nexus-episode-transcode/4" else if(decoded==null)"nexus-episode-transcode/2" else "nexus-episode-transcode/3"
        val value=JSONObject().put("schema",schema).put("identity",identity(title,ids))
            .put("profile",JSONObject().put("width",profile.width).put("height",profile.height)
                .put("bitrate",profile.bitrate).put("mute",profile.mute)
                .put("channels",profile.requiredAudioChannels).put("rate",profile.requiredAudioRate))
            .put("clips",clips)
        if(exact.length()>0)value.put("exact_cuts",exact)
        if(decoded!=null)value.put("decoded_cuts",decoded)
        val plan=decode(value,title,ids)
        NexusEpisodeResources.requireHeap(Math.multiplyExact(plan.evidence.length.toLong(),12L),"Automatic assembly evidence")
        val encoded=value.toString()
        NexusEpisodeResources.requireHeap(Math.multiplyExact(encoded.length.toLong(),6L),"Automatic assembly manifest")
        val bytes=encoded.toByteArray(Charsets.UTF_8)
        require(bytes.size.toLong()<=NexusPhoneBudget.spendable(context.filesDir)){"Not enough private space to retain the complete assembly plan"}
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Assembly cancelled")
        val file=receipt(context,title,ids);val stream=file.startWrite()
        try{stream.write(bytes);file.finishWrite(stream)}
        catch(e:Exception){file.failWrite(stream);throw e}
        return plan
    }
    /** Earlier plans remain readable but stored only the words "exact
     * repeat", not the surviving packet interval. Do not replay omissions
     * from those legacy rows as if they had today's proof. */
    internal fun requireAutomaticProof(plan:Plan) {
        val log=JSONArray(plan.evidence)
        for(i in 0 until log.length()) {
            val row=log.getJSONObject(i)
            if(row.optString("decision") in setOf("exact_repeated_edge","exact_repeated_segments"))
                throw ProfileReviewRequired("This earlier cut plan has no surviving-scene bounds. Review the original episodes before exporting.")
        }
    }
    fun export(context:Context,title:String,plan:Plan,locations:Map<String,Long>,onJournal:(String)->Unit,onProgress:(Int)->Unit):NexusRegistry.Item {
        requireAutomaticProof(plan)
        return NexusVideoExport.export(context,title,plan.clips,plan.profile,AtomicBoolean(false),
            reviewEvidence=plan.evidence,locations=locations,onJournal=onJournal,onProgress=onProgress)
    }

    class ProfileReviewRequired(message:String):Exception(message)

    /** Both the registered Library worker and the selected-cloud entry point
     * use exactly the same retained automatic project. The caller holds its
     * input lease until this function returns; cancellation propagates on
     * the worker thread and the codec keeps its own lease while draining. */
    fun assemble(context:Context,title:String,ids:List<String>,locations:Map<String,Long>,
                 progress:NexusEpisodeAssembly.ProgressListener,onJournal:(String)->Unit,onPercent:(Int)->Unit):NexusRegistry.Item{
        // The current MP4 remux/transcode pipeline does not yet carry
        // external subtitle clocks into the output. Do not silently publish
        // an assembled episode which drops those distinct companion works.
        val registry=NexusRegistry(context)
        ids.forEach { sha->
            val location=locations[sha]?:0L
            val remote=registry.findLocation(location,sha)?.let(registry::exactVerifiedCloudLocation)
            if(remote!=null){
                val companions=try{
                    com.openlocal.office.core.FgVideoSubtitles.unresolvedAssemblyCompanions(context,remote.account,remote.path)
                }catch(failure:java.io.IOException){
                    if(Thread.currentThread().isInterrupted)throw failure
                    throw ProfileReviewRequired("Subtitle inventory is not yet reconciled; original episodes retained.")
                }
                if(companions)throw ProfileReviewRequired("External subtitle timeline preservation is not available for this assembly; original episodes retained.")
            }
        }
        var admitted:List<NexusVideoExport.Source>?=null
        fun sources():List<NexusVideoExport.Source>{
            admitted?.let{return it}
            return ids.mapIndexed{index,sha->
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Assembly cancelled")
                progress.report("transcode_preparing",index+1,ids.size,0)
                try{NexusVideoExport.sourceAt(context,sha,locations[sha]?:0L)}
                catch(failure:IllegalArgumentException){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Assembly cancelled")
                    throw ProfileReviewRequired("Episode "+(index+1)+" cannot be mapped: "+failure.message.orEmpty().take(180))
                }
            }.also{loaded->
                if(loaded.any{it.otherTracks!=0||it.audioTracks.size>1})throw ProfileReviewRequired(
                    "Automatic assembly cannot preserve every embedded subtitle or alternate audio track; original episodes retained.")
                admitted=loaded
            }
        }
        fun retained():Plan?=load(context,title,ids)?.also{plan->
            // Earlier automatic profiles could mute every clip merely because
            // rates, channels or stageability disagreed. Keep those outputs and
            // receipts, but never silently replay the loss on a new run.
            val current=sources()
            if(plan.profile.mute&&current.any{it.audio})throw ProfileReviewRequired(
                "This older timeline removed source audio. Review the tracks before exporting again.")
        }
        retained()?.let{return export(context,title,it,locations,onJournal,onPercent)}
        return try{
            NexusEpisodeAssembly.assemble(context,title,ids,progress,locations){proofs->
                val sourceFiles=try{sources()}catch(_:ProfileReviewRequired){null}
                val profile=sourceFiles?.let{NexusVideoExport.automaticAssemblyProfile(it)}
                sourceFiles!=null&&profile!=null&&prepareDecoded(context,title,ids,sourceFiles,profile,progress,proofs)
            }
        }catch(mismatch:NexusEpisodeAssembly.TranscodingRequiredException){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Assembly cancelled")
            retained()?.let{return export(context,title,it,locations,onJournal,onPercent)}
            val sourceFiles=sources()
            val profile=NexusVideoExport.automaticAssemblyProfile(sourceFiles)
                ?:throw ProfileReviewRequired(
                    "The display or audio tracks cannot be combined automatically without losing content. Review the tracks and timeline.")
            val plan=prepare(context,title,ids,sourceFiles,profile,progress)
            onPercent(0)
            export(context,title,plan,locations,onJournal,onPercent)
        }
    }
}
