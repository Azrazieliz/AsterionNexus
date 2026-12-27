package com.asterion.nexus

import org.json.JSONObject

/** A controller change is a new signed producer, not a new optimizer result.
 * The exact old terminal journal stays authoritative for all learned data. */
internal object NexusVoiceControllerRefresh{
    const val FIELD="voiceControllerRefresh"
    const val POLICY="nexus.voice-controller-refresh/1"
    private val p=NexusCorpusProtocol
    private val pins=listOf("job","profile","requestSha256","checkpointSha256","approvalBinding")
    fun record(baseline:String,revision:String,prior:JSONObject,suite:JSONObject):JSONObject{
        require(prior.getString("profile")=="E06"&&prior.getBoolean("complete")&&prior.optBoolean("directVoiceOnly")&&prior.optBoolean("lineageComplete")&&
            prior.optJSONArray("acquiredRoots")?.length()?.let{it>0}==true&&
            suite.getString("baseline")==baseline&&suite.getBoolean("automatic")&&suite.getString("policy")==NexusPairedDecision.policy)
        val cases=suite.getJSONArray("cases")
        require(cases.length()>0&&(0 until cases.length()).all{cases.getJSONObject(it).has(NexusDevelopmentAudio.FIELD)}&&
            (0 until cases.length()).any{cases.getJSONObject(it).getJSONArray("argument").length()==0&&cases.getJSONObject(it).getJSONArray("notes").length()==0}){
            "Reserve complete independent Voice recordings, including automatic speech, for controller review."
        }
        val result=JSONObject().put("schema",POLICY).put("baseline",baseline).put("revision",revision)
            .put("comparison",p.digest(suite)).put("priorJournal",p.digest(prior))
        for(key in pins)result.put(key,prior.getString(key))
        require(listOf(baseline,revision,result.getString("comparison"),result.getString("requestSha256"),
            result.getString("checkpointSha256")).all{p.sha.matches(it)})
        return result
    }
    fun matches(journal:JSONObject,baseline:String,revision:String,prior:JSONObject,suite:JSONObject):Boolean{
        val marker=journal.optJSONObject(FIELD)?:return false
        return runCatching{
            p.same(marker,record(baseline,revision,prior,suite))&&
                p.same(p.copy(journal).apply{remove(FIELD)},p.copy(prior).apply{remove(FIELD)})
        }.getOrDefault(false)
    }
    fun comparison(journal:JSONObject)=journal.optJSONObject(FIELD)?.getString("comparison")?:journal.optString("comparison")
}
