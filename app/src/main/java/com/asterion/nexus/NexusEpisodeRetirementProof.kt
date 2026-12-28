package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Complete incorporation, not a filename/episode number guess. Every
 * omitted time interval needs an independently retained A/V witness. */
internal object NexusEpisodeRetirementProof {
    data class Source(val sha:String,val durationUs:Long,val audioTrack:Int,val allTracks:Boolean)
    data class Span(val sha:String,val from:Long,val until:Long?,val outputFrom:Long,val outputUntil:Long,val audioTrack:Int)
    data class Repeat(val sha:String,val from:Long,val until:Long,val witness:String,val witnessFrom:Long,val witnessUntil:Long,val track:Int,val witnessTrack:Int)
    private fun ranges(s:Source,spans:List<Span>)=spans.filter{it.sha==s.sha}.map{it.from to (it.until?:s.durationUs)}
    private fun contains(ranges:List<Pair<Long,Long>>,start:Long,end:Long)=ranges.any{it.first<=start&&it.second>=end}
    private fun merged(ranges:List<Pair<Long,Long>>):List<Pair<Long,Long>>{val out=ArrayList<Pair<Long,Long>>();for(r in ranges.sortedBy{it.first}){
        require(r.first>=0&&r.second>r.first)
        val prior=out.lastOrNull();if(prior!=null&&prior.second>=r.first){require(prior.second==r.first);out[out.lastIndex]=prior.first to r.second}else out+=r
    };return out}
    fun exactComplete(sources:List<Source>,spans:List<Span>,repeats:List<Repeat>):Boolean{
        if(sources.size<2||sources.map{it.sha}.distinct().size!=sources.size||spans.map{it.sha}.distinct()!=sources.map{it.sha})return false
        val by=sources.associateBy{it.sha};var clock=0L
        for(s in spans){if(s.outputFrom!=clock||s.outputUntil<=clock||s.from<0)return false;clock=s.outputUntil}
        return runCatching{
            for(r in repeats){
                val source=by.getValue(r.sha);val witness=by.getValue(r.witness)
                require(r.sha!=r.witness&&r.track==source.audioTrack&&r.witnessTrack==witness.audioTrack&&r.track>=0&&r.witnessTrack>=0)
                require(r.from>=0&&r.until<=source.durationUs&&r.witnessFrom>=0&&r.witnessUntil<=witness.durationUs&&r.until-r.from==r.witnessUntil-r.witnessFrom&&r.until-r.from in 8_000_000L..180_000_000L)
                require(contains(ranges(witness,spans),r.witnessFrom,r.witnessUntil))
            }
            for(source in sources){
                val retained=ranges(source,spans);require(source.durationUs>0&&retained.isNotEmpty()&&retained.all{it.first>=0&&it.second<=source.durationUs})
                val actual=spans.filter{it.sha==source.sha};require(actual.all{it.audioTrack==source.audioTrack})
                val gaps=repeats.filter{it.sha==source.sha}.map{it.from to it.until}
                require(merged(retained+gaps)==listOf(0L to source.durationUs))
            };true
        }.getOrDefault(false)
    }
    fun repeats(row:JSONArray):List<Repeat> = (0 until row.length()).map{i->row.getJSONObject(i).let{r->
        require(r.getString("method")==NexusEpisodeProofReceipt.METHOD&&r.getString("decision")=="VERIFIED_REPEAT")
        Repeat(r.getString("source_sha"),r.getLong("source_start_us"),r.getLong("source_end_us"),r.getString("retained_source_sha"),
            r.getLong("retained_start_us"),r.getLong("retained_end_us"),r.getInt("source_audio_track"),r.getInt("retained_audio_track"))}}
    /** Automatic and reviewed-automatic EDLs must be the exact complement
     * of their retained original-repeat evidence. No manual omission can
     * acquire source retirement authority. */
    fun encodedComplete(sources:List<Source>,spans:List<Span>,evidence:JSONArray,muted:Boolean):Boolean=runCatching{
        require(sources.size>=2&&sources.map{it.sha}.distinct().size==sources.size&&spans.map{it.sha}.distinct()==sources.map{it.sha})
        val durations=sources.associate{it.sha to it.durationUs/1000L};require(durations.values.all{it>0})
        val ids=sources.associateBy{it.sha};val normalized=JSONArray();val exact=JSONArray();val decoded=JSONArray();var clock=0L
        val clips=spans.map{s->require(s.from%1000L==0L&&s.until!=null&&s.until%1000L==0L&&s.outputFrom==clock&&s.outputUntil-s.outputFrom==s.until-s.from)
            clock=s.outputUntil;require(s.audioTrack==ids.getValue(s.sha).audioTrack);NexusVideoExport.Clip(s.sha,s.from/1000L,s.until/1000L,s.audioTrack)}
        for(i in 0 until evidence.length()){
            val row=JSONObject(evidence.getJSONObject(i).toString())
            when(row.optString("method")){
                NexusEpisodeProofReceipt.METHOD,"editor-retained-exact-av/1"->{row.put("method",NexusEpisodeProofReceipt.METHOD);exact.put(row);normalized.put(row)}
                NexusSceneCutReceipt.DECODED_METHOD->{decoded.put(row);normalized.put(row)}
                NexusSceneCutReceipt.OWNER_METHOD->error("Manual trim cannot certify retirement")
            }
        }
        NexusEpisodeProofReceipt.requireValid(clips,durations,normalized,muted,false)
        val baseline=NexusEpisodeProofReceipt.exact(exact,durations)
        val expected=NexusCombinedEpisodeTimeline.combined(baseline,NexusSceneCutReceipt.decode(decoded),durations)
        require(expected==clips.map{NexusSceneCutPolicy.Range(it.sha,it.startMs,it.endMs)})
        true
    }.getOrDefault(false)
    fun json(span:Span)=JSONObject().put("sha",span.sha).put("fromUs",span.from).put("untilUs",span.until?:JSONObject.NULL)
        .put("outputFromUs",span.outputFrom).put("outputUntilUs",span.outputUntil).put("track",span.audioTrack)
}
