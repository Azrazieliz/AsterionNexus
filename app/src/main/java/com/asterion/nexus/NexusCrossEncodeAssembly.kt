package com.asterion.nexus

import android.content.Context
import android.media.MediaMetadataRetriever
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException

/** Shared decoded comparison for assembly and explicit timeline review. A coarse visual candidate is not a
 * cut: independently decode its complete guarded audio and dense visual
 * samples, then retain the exact continuous matching source interval.
 * Unique, ambiguous, unsupported and unverified footage stays in output. */
internal object NexusCrossEncodeAssembly {
    data class Plan(val bounds:List<List<LongArray>>,val evidence:JSONArray)
    private fun checkpoint(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Assembly cancelled")
    }
    private fun uncertain(failure:Exception){
        if(failure is InterruptedIOException||failure is InterruptedException||Thread.currentThread().isInterrupted)
            throw InterruptedIOException("Assembly cancelled")
    }
    private fun pixels(retriever:MediaMetadataRetriever,time:Long):IntArray?{
        val bitmap=retriever.getScaledFrameAtTime(Math.multiplyExact(time,1000L),MediaMetadataRetriever.OPTION_CLOSEST,32,18)?:return null
        try{
            val scaled=android.graphics.Bitmap.createScaledBitmap(bitmap,32,18,true)
            try{return IntArray(32*18).also{scaled.getPixels(it,0,32,0,0,32,18)}}
            finally{if(scaled!==bitmap)scaled.recycle()}
        }finally{bitmap.recycle()}
    }
    private fun verify(left:NexusVideoExport.Source,right:NexusVideoExport.Source,
        target:NexusSceneReview.Span,witness:NexusSceneReview.Span,
        leftTrack:Int=left.audioTracks.firstOrNull()?.index?:-1,
        rightTrack:Int=right.audioTracks.firstOrNull()?.index?:-1):JSONObject?{
        checkpoint()
        if(left.audioTracks.none{it.index==leftTrack} || right.audioTracks.none{it.index==rightTrack})return null
        val audioA=NexusEpisodePcm.read(left.file,leftTrack,target.start,target.end){Thread.currentThread().isInterrupted}
        val audioB=NexusEpisodePcm.read(right.file,rightTrack,witness.start,witness.end){Thread.currentThread().isInterrupted}
        val sound=NexusDecodedSceneAgreement.audio(audioA,audioB)?:return null
        val l=MediaMetadataRetriever();val r=MediaMetadataRetriever()
        try{
            l.setDataSource(left.file.absolutePath);r.setDataSource(right.file.absolutePath)
            val guard=NexusDecodedSceneAgreement.GUARD_MS
            val length=target.end-target.start
            var time=guard;var count=0;var total=0.0;var maximum=0.0;var varied=0
            var previous:IntArray?=null
            while(time<=length-guard){
                checkpoint()
                // Phase independent of the two-second candidate scan, with
                // additional near-boundary and interstitial samples.
                val a=pixels(l,target.start+time)?:return null
                val b=pixels(r,witness.start+time)?:return null
                val proof=NexusDecodedSceneAgreement.visual(a,b)?:return null
                previous?.let{old->if(NexusDecodedSceneAgreement.visual(old,a)==null)varied++}
                previous=a
                total+=proof.mean;maximum=maxOf(maximum,proof.mean);count++
                time+=NexusDecodedSceneAgreement.FRAME_STEP_MS
            }
            if(count<25||varied<maxOf(6,count/8)||total/count>6.0)return null
            return JSONObject().put("decision","VERIFIED_REPEAT")
                .put("matched_visual_frames",count).put("visual_step_ms",NexusDecodedSceneAgreement.FRAME_STEP_MS)
                .put("visual_mean_error",total/count).put("visual_maximum_error",maximum)
                .put("audio_rate",NexusDecodedSceneAgreement.RATE).put("audio_active_blocks",sound.activeBlocks)
                .put("audio_lag_samples",sound.lagSamples).put("audio_mean_correlation",sound.mean)
                .put("audio_minimum_correlation",sound.minimum).put("source_audio_track",leftTrack)
                .put("retained_audio_track",rightTrack).put("guard_ms",guard)
                .put("source_candidate_start_ms",target.start).put("source_candidate_end_ms",target.end)
                .put("retained_candidate_start_ms",witness.start).put("retained_candidate_end_ms",witness.end)
        }finally{try{l.release()}finally{r.release()}}
    }
    data class Checked(val cut:NexusSceneCutPolicy.Cut,val proof:JSONObject)
    /** The owner may compare the two actual selected dubs rather than the
     * automatic default pair. Report only the checked interior. Never apply
     * it here, and never bless a failed comparison as a visual shortcut. */
    fun inspect(context:Context,left:NexusVideoExport.Source,right:NexusVideoExport.Source,
                target:NexusSceneReview.Span,witness:NexusSceneReview.Span,
                leftTrack:Int,rightTrack:Int):Checked?{
        val guard=NexusDecodedSceneAgreement.GUARD_MS
        require(left.item.sha256!=right.item.sha256 && target.start>=0 && witness.start>=0 &&
            target.end<=left.duration && witness.end<=right.duration &&
            target.end-target.start==witness.end-witness.start &&
            target.end-target.start in (2L*guard+12_000L)..180_000L)
        fun checkOriginal(source:NexusVideoExport.Source){
            checkpoint()
            val item=NexusVideoInputs.selected(context,source.item.sha256,source.item.locationId)
            check(item.locationId==source.item.locationId && item.length==source.item.length &&
                NexusOriginalStore.matches(source.file,item.length,item.sha256)){
                "Original changed during repeat inspection."
            }
            checkpoint()
        }
        checkOriginal(left);checkOriginal(right)
        val result=verify(left,right,target,witness,leftTrack,rightTrack)?:return null
        checkOriginal(left);checkOriginal(right)
        fun range(source:NexusVideoExport.Source,span:NexusSceneReview.Span)=NexusSceneCutPolicy.Range(
            source.item.sha256,span.start+guard,span.end-guard)
        val cut=NexusSceneCutPolicy.Cut(range(left,target),range(right,witness))
        val proof=NexusSceneCutReceipt.bind(result,cut,NexusSceneCutReceipt.DECODED_METHOD)
        check(NexusSceneCutReceipt.decode(JSONArray().put(proof)).single()==cut)
        return Checked(cut,proof)
    }

    fun plan(context:Context,sources:List<NexusVideoExport.Source>,progress:NexusEpisodeAssembly.ProgressListener,
        exact:NexusCombinedEpisodeTimeline.Exact):Plan?{
        checkpoint()
        val groups=try{NexusSceneReview.scan(context,sources,{Thread.currentThread().isInterrupted},false){i,n->
            progress.report("decoded_scene_scan",i,n,0)
        }}catch(failure:Exception){uncertain(failure);return null}
        if(groups.isEmpty())return null
        val durations=sources.associate{it.item.sha256 to it.duration}
        var timeline=exact.timeline
        val cuts=ArrayList<NexusSceneCutPolicy.Cut>()
        val evidence=JSONArray()
        val guard=NexusDecodedSceneAgreement.GUARD_MS
        fun range(span:NexusSceneReview.Span)=NexusSceneCutPolicy.Range(sources[span.index].item.sha256,
            span.start+guard,span.end-guard)
        val protected=NexusSceneReview.protected(groups)
        for(group in groups){
            checkpoint()
            val witness=group.spans.singleOrNull{it.index==group.retainedIndex}?:continue
            if(witness.end-witness.start<2*guard+12000L)continue
            for(target in group.spans){
                checkpoint()
                if(target.index==witness.index||target.end-target.start!=witness.end-witness.start)continue
                val cut=NexusSceneCutPolicy.Cut(range(target),range(witness))
                // Protect every other group's potential surviving copy,
                // even if its own proof has not been evaluated yet.
                val protectedTarget=protected.any{span->span.index==target.index&&
                    span.start<cut.removed.end&&cut.removed.start<span.end}
                if(protectedTarget||exact.bindings.any{NexusSceneCutPolicy.overlaps(it.witness,cut.removed)}||
                    !NexusSceneCutPolicy.canRemove(timeline,cut,cuts))continue
                val next=timeline.flatMap{r->
                    if(r.sha!=cut.removed.sha)listOf(r)
                    else NexusSceneReview.subtract(r.start,r.end,listOf(cut.removed.start to cut.removed.end))
                        .map{NexusSceneCutPolicy.Range(r.sha,it.first,it.second)}
                }
                val kept=next.filter{it.sha==cut.removed.sha}
                if(kept.size !in 1..3||kept.sumOf{it.end-it.start}<sources[target.index].duration/2||
                    !NexusSceneCutPolicy.valid(next,cuts+cut))continue
                progress.report("decoded_scene_verify",target.index+1,sources.size,cut.removed.start*1000)
                val proof=try{verify(sources[target.index],sources[witness.index],target,witness)}
                    catch(failure:Exception){uncertain(failure);null}?:continue
                checkpoint()
                timeline=next;cuts.add(cut)
                evidence.put(NexusSceneCutReceipt.bind(proof,cut,NexusSceneCutReceipt.DECODED_METHOD)
                    .put("candidate",group.label))
            }
        }
        if(cuts.isEmpty())return null
        val used=cuts.flatMap{listOf(it.removed.sha,it.witness.sha)}.toSet()
        sources.filter{it.item.sha256 in used}.forEach{
            checkpoint();check(NexusOriginalStore.matches(it.file,it.item.length,it.item.sha256)){"Original changed during decoded scene verification"}
        }
        check(NexusCombinedEpisodeTimeline.combined(exact,cuts,durations)==timeline)
        return Plan(NexusCombinedEpisodeTimeline.bounds(timeline,sources.map{it.item.sha256}),evidence)
    }
}
