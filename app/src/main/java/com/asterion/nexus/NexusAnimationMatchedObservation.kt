package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.abs

/** Actual visible appearance and time-ordered deviation. Invisible RGB is
 * deliberately not evidence. These are reconstruction diagnostics, not a
 * semantic action, aesthetic quality or learned-state acceptance judgement. */
internal object NexusAnimationMatchedObservation {
    fun metrics(source:List<ByteArray>,candidate:List<ByteArray>,w:Int,h:Int,support:IntArray):JSONObject {
        require(source.size==candidate.size&&source.size>=2&&support.size==2&&support[0] in 1..w&&support[1] in 1..h)
        val stride=Math.multiplyExact(Math.multiplyExact(w,h),4)
        require((source+candidate).all{it.size==stride})
        fun channel(a:ByteArray,i:Int,c:Int):Double {
            val alpha=(a[i+3].toInt() and 255)/255.0
            return if(c==3)alpha else (a[i+c].toInt() and 255)/255.0*alpha
        }
        var appearance=0.0;var temporal=0.0;var alpha=0.0;var alphaTemporal=0.0
        for(t in 1 until source.size)for(y in 0 until support[1])for(x in 0 until support[0]){
            val i=(y*w+x)*4
            for(ch in 0..3){
                val a=channel(source[t],i,ch);val b=channel(candidate[t],i,ch)
                val delta=abs((a-channel(source[t-1],i,ch))-(b-channel(candidate[t-1],i,ch)))
                if(ch==3){alpha+=abs(a-b);alphaTemporal+=delta}else{appearance+=abs(a-b);temporal+=delta}
            }
        }
        val n=support[0].toLong()*support[1]*(source.size-1)
        return JSONObject().put("appearanceMae",appearance/(3*n)).put("temporalDeltaMae",temporal/(3*n))
            .put("alphaMae",alpha/n).put("alphaTemporalDeltaMae",alphaTemporal/n).put("observedIntervals",source.size-1)
            .put("visibleRgbPremultiplied",true).put("semanticQualityVerified",false)
    }
    fun compare(incumbent:JSONObject,candidate:JSONObject):JSONObject {
        require(incumbent.getInt("observedIntervals")==candidate.getInt("observedIntervals"))
        val changes=JSONObject();val metrics=listOf("appearanceMae","temporalDeltaMae","alphaMae","alphaTemporalDeltaMae")
        for(key in metrics){val a=incumbent.getDouble(key);val b=candidate.getDouble(key);require(a.isFinite()&&b.isFinite()&&a>=0&&b>=0);changes.put(key,b-a)}
        return JSONObject().put("schema","nexus.e04-matched-temporal-observation/1").put("incumbent",incumbent).put("candidate",candidate).put("deltas",changes)
            .put("allMeasuredErrorsNonIncreasing",metrics.all{changes.getDouble(it)<=0}).put("temporalErrorReduced",changes.getDouble("temporalDeltaMae")<0)
            .put("sealedEvidenceUsedForTeaching",false).put("candidateAutomaticallyPromoted",false).put("semanticQualityVerified",false)
    }
}
