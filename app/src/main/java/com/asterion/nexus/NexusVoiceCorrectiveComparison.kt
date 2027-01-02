package com.asterion.nexus
import org.json.JSONObject
/** Actual delivered target gains, not observer guesses. Existing unrelated
 * nonregression and independent qualification remain mandatory. */
internal object NexusVoiceCorrectiveComparison {
    private val p=NexusCorpusProtocol
    data class Scope(val required:Set<String>,val unresolved:Set<String> = emptySet())
    fun admit(profile:String,report:JSONObject):Scope?{
        val row=report.optJSONObject(NexusVoiceCorrectivePlan.FIELD)?:return null
        require(profile=="E06"&&row.getString("policy") in setOf(NexusVoiceCorrectivePlan.LEGACY,NexusVoiceCorrectivePlan.ADAPTIVE)&&
            row.keys().asSequence().toSet()==setOf("policy","group","parentRequest","parentCheckpoint","producer","witnessId","witnessReceipt","witnessWave","deficiencies"))
        require(listOf("parentRequest","parentCheckpoint","producer","witnessReceipt","witnessWave").all{p.sha.matches(row.getString(it))}&&p.uuid.matches(row.getString("witnessId")))
        require(report.getString("baseline")==row.getString("producer")&&report.getString("parentCheckpoint")==row.getString("parentCheckpoint"))
        val d=row.getJSONObject("deficiencies");val group=row.getString("group")
        val policy=row.getString("policy")
        return Scope(NexusVoiceCorrectivePlan.required(group,d,policy),if(policy==NexusVoiceCorrectivePlan.ADAPTIVE)NexusVoiceCorrectivePlan.remaining(group,d,policy)else emptySet())
    }
    fun improved(scope:Scope,case:JSONObject,lower:Map<String,Double>):Set<String>{
        if(!case.has(NexusDevelopmentAudio.FIELD))return emptySet()
        return scope.required.filter{when(it){
            "pitched-centre"->case.getJSONArray("notes").length()>0&&(lower["noteCents"]?:0.0)>=25.0
            "relative-dynamics"->(lower["energyContour"]?:0.0)>=0.012||(lower["sectionDynamics"]?:0.0)>=0.002
            "saturation"->(lower["clippedFraction"]?:0.0)>0.0
            else->false
        }}.toSet()
    }
}
