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
    /** A noninvertible, scale-aware context sketch for selecting real
     * observation pairs. It is not a phoneme, note or speaker embedding. */
    data class Descriptor(val rms:Double,val prefixRoughness:Double,val suffixRoughness:Double,
                          val relativeEnergyChange:Double,val slowCorrelation:Double,val fastCorrelation:Double){
        fun wire()=JSONArray(listOf(rms,prefixRoughness,suffixRoughness,relativeEnergyChange,slowCorrelation,fastCorrelation))
        fun distance(other:Descriptor):Double{
            // Preserve weak/quiet acoustic regimes rather than ranking only
            // by amplitude. Logarithmic energy compresses loud sections.
            val level=(ln(1+32*rms)-ln(1+32*other.rms))/ln(33.0)
            val a=prefixRoughness-other.prefixRoughness
            val z=suffixRoughness-other.suffixRoughness
            val change=(relativeEnergyChange-other.relativeEnergyChange)*0.5
            val slow=(slowCorrelation-other.slowCorrelation)*0.5
            val fast=(fastCorrelation-other.fastCorrelation)*0.5
            return (level*level+a*a+z*z+change*change+slow*slow+fast*fast)/6.0
        }
    }
    data class DiverseChoice(val split:Long,val descriptor:Descriptor,val witness:JSONObject)
    /** One actual temporal stratum remains represented. Within it choose a
     * complementary acoustic observation, not simply the loudest waveform.
     * Dense samples are captured only for the selected pair. A modest
     * constant number of physical probes per candidate makes the same
     * budget useful on ordinary long recordings.
     */
    fun chooseDiverse(first:Long,span:Long,extent:Int,count:Int,index:Int,
                      prior:List<Descriptor>,check:()->Unit={},read:(Long)->Float):DiverseChoice{
        require(first>=extent&&span>=0&&extent>=12&&count>0&&index in 0 until count)
        val lower=first+fraction(span,index,count)
        val boundary=first+fraction(span,index+1,count)
        val upper=if(index<count-1&&boundary>lower)boundary-1 else boundary
        val points=if(count==1)33 else 9
        val positions=(0 until points).map{lower+fraction(upper-lower,it,points-1)}.distinct()
        data class Probe(val split:Long,val d:Descriptor,val variance:Double,val clipped:Double){
            fun wire()=JSONObject().put("split",split).put("descriptor",d.wire()).put("variance",variance).put("clippedFraction",clipped)
        }
        fun pick(at:Long):Double=read(at).toDouble().also{require(it.isFinite()&&it in -1.0..1.0)}
        val probes=positions.map{split->
            check()
            val n=min(32,extent-1);val stride=extent.toLong()-1
            var powerA=0.0;var powerZ=0.0;var roughA=0.0;var roughZ=0.0;var sum=0.0;var clipped=0
            var slowX=0.0;var slowY=0.0;var slowXY=0.0;var fastX=0.0;var fastY=0.0;var fastXY=0.0
            for(i in 0 until n){
                check()
                val off=fraction(stride-1,i,n).coerceIn(0L,extent-2L)
                val a=split-extent+off;val z=split+off
                val x=pick(a);val y=pick(z)
                val dx=pick(a+1)-x;val dy=pick(z+1)-y
                powerA+=x*x;powerZ+=y*y;roughA+=dx*dx;roughZ+=dy*dy;sum+=x+y
                if(abs(x)>=32767.0/32768.0)clipped++
                if(abs(y)>=32767.0/32768.0)clipped++
                // Time-lag correlation estimates local acoustic shape,
                // using actual distinct samples rather than inferred pitch.
                val slowLag=min(120L,extent-1L-off);val fastLag=min(12L,extent-1L-off)
                val sx=pick(a+slowLag);val sy=pick(z+slowLag)
                val fx=pick(a+fastLag);val fy=pick(z+fastLag)
                slowX+=x*x+y*y;slowY+=sx*sx+sy*sy;slowXY+=x*sx+y*sy
                fastX+=x*x+y*y;fastY+=fx*fx+fy*fy;fastXY+=x*fx+y*fy
            }
            val energy=(powerA+powerZ)/(2*n)
            val rms=sqrt(energy)
            fun relative(a:Double,b:Double)=if(a+b>0.0)(b-a)/(a+b)else 0.0
            fun rough(power:Double,delta:Double)=if(power>0.0)sqrt((delta/(4*power)).coerceIn(0.0,1.0))else 0.0
            fun correlation(x:Double,y:Double,xy:Double)=if(x*y>0.0)(xy/sqrt(x*y)).coerceIn(-1.0,1.0)else 0.0
            val d=Descriptor(rms,rough(powerA,roughA),rough(powerZ,roughZ),relative(sqrt(powerA),sqrt(powerZ)),
                correlation(slowX,slowY,slowXY),correlation(fastX,fastY,fastXY))
            Probe(split,d,max(0.0,energy-(sum/(2*n)).pow(2)),clipped.toDouble()/(2*n))
        }
        val candidates=probes.filter{it.variance>0.0}.ifEmpty{probes}
        val center=lower+(upper-lower)/2
        fun novelty(item:Probe)=prior.minOfOrNull{item.d.distance(it)}?:0.0
        val best=candidates.maxWith(compareBy<Probe>{novelty(it)}
            .thenBy{-it.clipped}.thenBy{it.variance}.thenBy{-abs(it.split-center)})
        return DiverseChoice(best.split,best.d,JSONObject().put("schema","nexus.acoustic-diverse-window-selection/1")
            .put("stratum",index).put("strata",count).put("lowerSplit",lower).put("upperSplit",upper)
            .put("selectedSplit",best.split).put("selectedNovelty",novelty(best)).put("priorSelectedCount",prior.size)
            .put("selectedDescriptor",best.d.wire()).put("candidates",JSONArray(probes.map{it.wire()}))
            .put("allSilence",probes.all{it.d.rms==0.0}).put("claimsPhoneme",false))
    }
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
