package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Choose useful real acoustic contexts within chronological strata instead
 * of always learning from the centre of a track (often a pause). This is
 * an evidence sampling policy, not a vocal/phonetic classifier. */
internal object NexusVoiceWindowSelection {
    data class Candidate(val split:Long,val variation:Double,val activity:Double,val clipped:Double){
        val score:Double get()=sqrt(variation)
        fun wire()=JSONObject().put("split",split).put("variation",variation).put("activity",activity)
            .put("clippedFraction",clipped).put("score",score)
    }
    data class Choice(val split:Long,val witness:JSONObject)
    private fun fraction(span:Long,n:Int,d:Int)=span/d*n+(span%d)*n/d
    fun choose(first:Long,span:Long,extent:Int,count:Int,index:Int,check:()->Unit={},read:(Long)->Float):Choice{
        require(first>=extent&&span>=0&&extent>=12&&count in 1..16&&index in 0 until count)
        val lower=first+fraction(span,index,count)
        val boundary=first+fraction(span,index+1,count)
        val upper=if(index<count-1&&boundary>lower)boundary-1 else boundary
        // Bounded work per original, distributed over its entire timeline.
        // Real original reads occur at every candidate and within adjacent
        // context/target windows. No synthesized, padded or substituted PCM.
        val points=if(count==1)33 else 9
        val positions=(0 until points).map{lower+fraction(upper-lower,it,points-1)}.distinct()
        val candidates=positions.map{split->
            check()
            val stride=max(1,extent/32)
            var mean=0.0;var squared=0.0;var clipped=0;var seen=0
            for(at in -extent until extent step stride){
                val sample=read(split+at).toDouble()
                require(sample.isFinite()&&sample in -1.0..1.0)
                mean+=sample;squared+=sample*sample;seen++
                if(abs(sample)>=32767.0/32768.0)clipped++
            }
            val energy=squared/seen
            Candidate(split,max(0.0,energy-(mean/seen).pow(2)),energy,clipped.toDouble()/seen)
        }
        // Variation is the primary useful learning signal. Clipped
        // observations remain eligible, but preference breaks ties toward
        // unsaturated originals and then the centre of this stratum.
        val middle=lower+(upper-lower)/2
        val best=candidates.maxWith(compareBy<Candidate>{it.score}.thenBy{-it.clipped}.thenBy{it.activity}.thenBy{-abs(it.split-middle)})
        val witness=JSONObject().put("schema","nexus.acoustic-window-selection/1")
            .put("stratum",index).put("strata",count).put("lowerSplit",lower).put("upperSplit",upper)
            .put("selectedSplit",best.split).put("candidates",JSONArray(candidates.map{it.wire()}))
            .put("allSilence",candidates.all{it.activity==0.0}).put("claimsPhoneme",false)
        return Choice(best.split,witness)
    }
}
