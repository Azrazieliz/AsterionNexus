package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.abs

/** Actual delivered discrepancies are corrective evidence, not positive
 * targets or assertions of a speaker/linguistic truth. Only independent
 * owned numeric exercises can address raw acoustic deficiencies. */
internal object NexusVoiceLabFeedback {
    const val POLICY="nexus.voice-delivery-correction/1"
    internal class Accumulator{
        private val counts=linkedMapOf<String,Long>()
        private fun add(key:String,n:Long=1){counts[key]=Math.addExact(counts[key]?:0L,n)}
        fun observe(row:JSONObject){
            row.optJSONObject("scoreDynamicsFit")?.let{fit->
                if(fit.optString("policy")==NexusVoiceScoreDynamics.POLICY&&fit.optDouble("error",0.0)>0.0)add("relative-dynamics")
            }
            row.optJSONArray("noteObservations")?.let{notes->
                for(i in 0 until notes.length()){
                    val n=notes.getJSONObject(i);val cents=n.optDouble("errorCents",Double.NaN)
                    // Half a semitone is an explicit numerical mismatch
                    // against the requested center, not a quality verdict.
                    if(n.optString("state")=="periodic"&&cents.isFinite()&&abs(cents)>50.0)add("pitched-centre")
                }
            }
            row.optJSONObject("articulationFit")?.let{fit->
                if(fit.optString("policy")=="asterion.voice-acoustic-articulation-readback/1"&&fit.optLong("phoneEditDistance",0)>0)add("articulation-observer-disagreement")
            }
            row.optJSONObject("performanceFit")?.let{fit->
                if(fit.optString("policy")=="asterion.voice-measured-performance/1"&&fit.optLong("saturated",0)>0)add("saturation")
                val spectrum=fit.optJSONObject("prosody")?.optJSONObject("spectralEnvelope")
                // Acquired target disagreement is only a hypothesis for
                // another independent acoustic exercise, not known failure.
                if(spectrum!=null&&spectrum.optDouble("error",0.0)>0.04)add("spectral-observer-disagreement")
            }
        }
        fun result()=JSONObject().put("policy",POLICY).put("deficiencies",JSONObject(counts))
            .put("claimsCanonicalIdentity",false).put("claimsIndependentIntelligibility",false)
    }
    fun knownFailure(evidence:JSONObject):Boolean{
        val d=evidence.getJSONObject("deficiencies")
        return listOf("relative-dynamics","pitched-centre","saturation").any{d.optLong(it,0)>0}
    }
    fun acousticFocus(evidence:List<JSONObject>):String?{
        val votes=linkedMapOf<String,Int>()
        val mapping=mapOf("relative-dynamics" to "dynamic-envelope","pitched-centre" to "periodic-control",
            "saturation" to "dynamic-envelope","spectral-observer-disagreement" to "spectral-transition")
        for(row in evidence){
            require(row.getString("policy")==POLICY)
            val actual=row.getJSONObject("deficiencies")
            val roles=mapping.filterKeys{actual.optLong(it,0)>0}.values.toSet()
            for(role in roles)votes[role]=(votes[role]?:0)+1
        }
        val ordered=votes.entries.sortedByDescending{it.value}
        return ordered.firstOrNull()?.takeIf{ordered.size==1||it.value>ordered[1].value}?.key
    }
    fun roles(evidence:List<JSONObject>):JSONObject{
        val votes=linkedMapOf<String,Int>()
        for(row in evidence){
            val d=row.getJSONObject("deficiencies");val roles=mutableSetOf<String>()
            if(d.optLong("articulation-observer-disagreement",0)>0)roles+="phonology/acoustic-alignment"
            if(d.optLong("relative-dynamics",0)>0||d.optLong("pitched-centre",0)>0)roles+="performance"
            if(d.optLong("saturation",0)>0||d.optLong("spectral-observer-disagreement",0)>0)roles+="waveform-flow/codec"
            for(role in roles)votes[role]=(votes[role]?:0)+1
        }
        return JSONObject(votes)
    }
}
