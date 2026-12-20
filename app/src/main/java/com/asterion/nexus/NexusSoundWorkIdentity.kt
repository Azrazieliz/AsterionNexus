package com.asterion.nexus

import org.json.JSONObject

/** The render describes sound; an attempt's current storage ceiling is not
 * a musical input, a seed, or part of the authority over a saved WAV. */
internal object NexusSoundWorkIdentity {
    const val DEFAULT_MAX_WAVE=256L shl 20
    private val p=NexusCorpusProtocol
    const val POLICY="asterion.sound-arranged-pcm/1"

    fun lookup(inputs:JSONObject,project:String?,search:Boolean):String {
        require(!inputs.has("maximumWaveBytes"))
        return p.digest(JSONObject().put("schema","nexus.sound-selection/2").put("inputs",inputs)
            .put("project",project.orEmpty()).put("search",search))
    }

    /** Exact compatibility for existing locator files only. No scan or
     * cross-request adoption when an earlier ceiling is unknown. */
    fun legacyLookup(inputs:JSONObject,project:String?,search:Boolean,maximum:Long):String=
        p.digest(JSONObject().put("inputs",inputs).put("project",project.orEmpty())
            .put("search",search).put("maximumWaveBytes",maximum))

    data class Candidates(val stable:String,val legacySeed:String,val legacyMetered:String)
    data class Journal(val work:String,val legacySeed:Boolean)

    fun candidates(plan:JSONObject,maximum:Long):Candidates{
        require(!plan.has("maximumWaveBytes")&&!plan.has("streamPolicy"))
        val stable=p.digest(p.copy(plan).put("streamPolicy",POLICY))
        val prior=p.copy(plan)
        if(maximum!=DEFAULT_MAX_WAVE)prior.put("maximumWaveBytes",maximum)
        val seed=p.digest(prior)
        val metered=p.digest(prior.put("streamPolicy",POLICY))
        return Candidates(stable,seed,metered)
    }

    fun select(ids:Candidates,allowLegacySeed:Boolean,retained:(String)->Boolean):Journal=when{
        retained(ids.stable)->Journal(ids.stable,false)
        allowLegacySeed&&retained(ids.legacySeed)->Journal(ids.legacySeed,true)
        ids.legacyMetered!=ids.stable&&retained(ids.legacyMetered)->Journal(ids.legacyMetered,false)
        else->Journal(ids.stable,false)
    }

    /** Signature, exact producer and WAV byte hash verification belong to
     * NexusAudioPublication. This additionally checks the current request
     * and allowance before either recovering or reopening that result. */
    fun checkPublication(inputs:JSONObject,result:JSONObject,length:Long,maximum:Long){
        require(length in 1..maximum){"The exact saved arrangement exceeds the current WAV allowance. Increase the limit to reopen it."}
        require(!result.has("nativeSoundRetake")&&inputs.keys().asSequence().all{
            result.has(it)&&p.canonical(result.get(it)) == p.canonical(inputs.get(it))
        }){"The retained arrangement does not match these exact inputs."}
    }
}
