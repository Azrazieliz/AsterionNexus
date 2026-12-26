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
    private fun errors(row:JSONObject,keys:List<String>):Double=keys.sumOf{k->row.getDouble(k).also{require(it.isFinite()&&it>=0&&it<=if(k.contains("Temporal",true)||k.startsWith("temporal"))2.0 else 1.0)}}
    fun focusedRole(comparison:JSONObject):String? {
        require(comparison.getString("schema")=="nexus.e04-matched-temporal-observation/1"&&comparison.get("sealedEvidenceUsedForTeaching")==false&&comparison.get("candidateAutomaticallyPromoted")==false&&comparison.get("semanticQualityVerified")==false)
        val old=comparison.getJSONObject("incumbent");val now=comparison.getJSONObject("candidate")
        require(old.getInt("observedIntervals")>0&&old.getInt("observedIntervals")==now.getInt("observedIntervals"))
        val appearance=listOf("appearanceMae","alphaMae");val motion=listOf("temporalDeltaMae","alphaTemporalDeltaMae")
        val a=errors(now,appearance);val m=errors(now,motion);val oldA=errors(old,appearance);val oldM=errors(old,motion)
        // If both deteriorate or both stagnate there is no evidence for a
        // particular independently teachable role. Never guess a cause.
        return when{
            m>0&&m>=oldM&&a<=oldA&&(m>oldM||a<oldA)->"motion"
            a>0&&a>=oldA&&m<=oldM&&(a>oldA||m<oldM)->"appearance"
            else->null
        }
    }
    fun retainedFocusedImprovement(comparison:JSONObject,group:String):Boolean {
        val old=comparison.getJSONObject("incumbent");val now=comparison.getJSONObject("candidate")
        val selected=when(group){"motion"->listOf("temporalDeltaMae","alphaTemporalDeltaMae");"appearance"->listOf("appearanceMae","alphaMae");else->error("Unknown Animation replay role")}
        val all=listOf("temporalDeltaMae","alphaTemporalDeltaMae","appearanceMae","alphaMae")
        require(old.getInt("observedIntervals")>0&&old.getInt("observedIntervals")==now.getInt("observedIntervals"))
        // A retained numerical successor must improve its measured focus,
        // without trading away any previously observed competence.
        return all.all{key->errors(now,listOf(key))<=errors(old,listOf(key))}&&errors(now,selected)<errors(old,selected)
    }
}
