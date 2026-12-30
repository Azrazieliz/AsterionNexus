package com.asterion.nexus

/** One canonical timeline derived from exact packet evidence and separately
 * verified decoded repeats. Millisecond rounding can only retain additional
 * source pixels/audio, never remove a larger interval than was proved. */
internal object NexusCombinedEpisodeTimeline {
    data class Proof(val source:String,val startUs:Long,val endUs:Long,
        val witness:String,val witnessStartUs:Long,val witnessEndUs:Long){
        init{
            require(source!=witness&&source.matches(Regex("[a-f0-9]{64}"))&&witness.matches(Regex("[a-f0-9]{64}")))
            require(startUs>=0&&witnessStartUs>=0&&endUs>startUs&&witnessEndUs>witnessStartUs)
            require(endUs-startUs==witnessEndUs-witnessStartUs&&endUs-startUs in 8_000_000L..180_000_000L)
        }
    }
    data class Binding(val removed:NexusSceneCutPolicy.Range,val witness:NexusSceneCutPolicy.Range)
    data class Exact(val timeline:List<NexusSceneCutPolicy.Range>,val bindings:List<Binding>)
    private fun ceilMillis(us:Long)=Math.addExact(us,999L)/1000L
    fun bind(p:Proof,durations:Map<String,Long>):Binding{
        val sourceEnd=Math.multiplyExact(durations.getValue(p.source),1000L)
        val witnessEnd=Math.multiplyExact(durations.getValue(p.witness),1000L)
        require(p.endUs<=Math.addExact(sourceEnd,999L)&&p.witnessEndUs<=Math.addExact(witnessEnd,999L))
        val start=ceilMillis(p.startUs)
        // The source container may end within a fractional millisecond.
        // Remove only complete source milliseconds whose matching witness
        // is fully retained within the displayed source duration.
        val end=minOf(p.endUs/1000L,sourceEnd/1000L,
            Math.addExact(p.startUs,witnessEnd-p.witnessStartUs)/1000L)
        require(start<end)
        val left=Math.addExact(p.witnessStartUs,Math.multiplyExact(start,1000L)-p.startUs)
        val right=Math.addExact(p.witnessStartUs,Math.multiplyExact(end,1000L)-p.startUs)
        require(left>=p.witnessStartUs&&right<=p.witnessEndUs&&right<=witnessEnd)
        return Binding(NexusSceneCutPolicy.Range(p.source,start,end),
            NexusSceneCutPolicy.Range(p.witness,left/1000L,ceilMillis(right)))
    }
    private fun subtract(timeline:List<NexusSceneCutPolicy.Range>,cut:NexusSceneCutPolicy.Range):
        List<NexusSceneCutPolicy.Range>{
        require(NexusSceneCutPolicy.contains(timeline,cut)){"Cut is not wholly retained or overlaps an earlier removal"}
        return timeline.flatMap{r->
            if(!NexusSceneCutPolicy.overlaps(r,cut))listOf(r)
            else buildList{
                if(r.start<cut.start)add(NexusSceneCutPolicy.Range(r.sha,r.start,cut.start))
                if(cut.end<r.end)add(NexusSceneCutPolicy.Range(r.sha,cut.end,r.end))
            }
        }
    }
    fun coverage(timeline:List<NexusSceneCutPolicy.Range>,durations:Map<String,Long>):Boolean{
        if(timeline.any{it.sha !in durations||it.end>durations.getValue(it.sha)})return false
        val bySource=timeline.groupBy{it.sha}
        return durations.all{(id,duration)->
            val rows=bySource[id].orEmpty()
            rows.size in 1..3&&rows.zipWithNext().all{(a,b)->a.end<=b.start}&&
                rows.sumOf{it.end-it.start}>=duration/2
        }
    }
    fun exact(durations:Map<String,Long>,proofs:List<Proof>):Exact{
        require(durations.size>=2&&durations.values.all{it>0})
        NexusEpisodeResources.rows(durations.size,1024L,"Complete episode timeline")
        NexusEpisodeResources.rows(proofs.size,768L,"Exact repeat proofs")
        val bindings=proofs.map{bind(it,durations)}
        var timeline=durations.map{(id,d)->NexusSceneCutPolicy.Range(id,0,d)}
        for(b in bindings)timeline=subtract(timeline,b.removed)
        require(coverage(timeline,durations)&&bindings.all{NexusSceneCutPolicy.contains(timeline,it.witness)}){"Exact repeat witness lost"}
        return Exact(timeline,bindings)
    }
    fun combined(exact:Exact,decoded:List<NexusSceneCutPolicy.Cut>,durations:Map<String,Long>):
        List<NexusSceneCutPolicy.Range>{
        var timeline=exact.timeline
        val admitted=ArrayList<NexusSceneCutPolicy.Cut>()
        for(c in decoded){
            require(NexusSceneCutPolicy.canRemove(timeline,c,admitted)&&
                exact.bindings.none{NexusSceneCutPolicy.overlaps(it.witness,c.removed)}){"Decoded cut would remove an existing witness"}
            timeline=subtract(timeline,c.removed);admitted.add(c)
            require(coverage(timeline,durations)&&NexusSceneCutPolicy.valid(timeline,admitted)){"Decoded cut loses coverage"}
        }
        require(exact.bindings.all{NexusSceneCutPolicy.contains(timeline,it.witness)})
        return timeline
    }
    fun bounds(timeline:List<NexusSceneCutPolicy.Range>,ids:List<String>):List<List<LongArray>> {
        val bySource=timeline.groupBy{it.sha}
        return ids.map{id->bySource[id].orEmpty().map{longArrayOf(it.start,it.end)}}
    }
}
