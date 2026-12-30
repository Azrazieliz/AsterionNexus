package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** An owner-confirmed creative ambition is neither a command nor an
 * appetite score. Only explicitly ongoing, Nexus-directed confirmations
 * at distinct genuine occasions support an evidence-led creative interest.
 * Later activity needs new applicable evidence, not a guessed schedule. */
internal object NexusAmbitionInterests {
    const val MODE="ongoing-interest"
    const val PREFIX="creative-ambition:"
    const val DOMAIN="ambitions"
    val profiles=setOf("E01","E02","E03","E04","E05","E06","E07")
    data class Spec(val profile:String,val direction:String,val project:String?){
        init{require(profile in profiles&&direction.isNotBlank()&&direction.length<=512&&direction.none{it.code<32})
            if(project!=null)require(UUID.fromString(project).toString()==project)}
        fun context():Map<String,String> = buildMap{put("recipient","nexus");put("purpose","creation");put("horizon","ongoing");put("profile",profile.lowercase(java.util.Locale.ROOT));project?.let{put("project",it)}}.toSortedMap()
        fun wire()=JSONObject().put("profile",profile).put("direction",direction).apply{project?.let{put("project",it)}}
        fun id()=NexusCorpusProtocol.digest(wire())
    }
    fun parse(row:JSONObject)=Spec(row.getString("profile"),row.getString("direction"),row.optString("project").takeIf{it.isNotBlank()})
    data class Confirmation(val event:String,val occasion:String?,val stamp:Long,val affirmed:Boolean,val typed:Boolean)
    /** Input contains only current applicable facts for this exact scope.
     * Generic affirmations do not count; applicable denials do. Never mine
     * superseded/inactive history for additional confirmations. */
    fun support(spec:Spec,observations:List<Confirmation>):JSONObject? {
        if(observations.any{!it.affirmed})return null
        val independent=observations.filter{it.typed&&it.occasion!=null&&it.stamp>0L&&it.event.startsWith("control:")&&
            runCatching{UUID.fromString(it.occasion).toString()==it.occasion}.getOrDefault(false)}
            .distinctBy{it.occasion}.distinctBy{it.stamp}.sortedBy{it.stamp}
        if(independent.size<2)return null
        val conclusion=JSONObject().put("role","ambition").put("key","original-creative-interest").put("value",spec.direction)
            .put("kind","owner-confirmed-ongoing-ambition").put("context",JSONObject(spec.context())).put("relationships",JSONArray())
            .put("numericPreference",false).put("affirmed",true)
        return JSONObject().put("kind","ongoing-ambition").put("ambition",spec.id()).put("definition",spec.wire())
            .put("domain",DOMAIN).put("conclusion",conclusion).put("references",JSONArray(independent.map{it.event}))
            .put("occasions",JSONArray(independent.map{JSONObject().put("id",it.occasion).put("observedAt",it.stamp)}))
    }
    fun newOpportunity(prior:JSONObject,next:JSONObject,after:Long):Boolean {
        if(after<=0||prior.optString("kind")!="ongoing-ambition"||next.optString("kind")!="ongoing-ambition"||
            prior.optString("ambition")!=next.optString("ambition")||prior.optString("knowledgeAuthority").isBlank()||
            prior.optString("knowledgeAuthority")!=next.optString("knowledgeAuthority")||next.optLong("revision",-1)<=prior.optLong("revision",-1)||
            !NexusCorpusProtocol.same(prior.getJSONObject("definition"),next.getJSONObject("definition")))return false
        val old=prior.getJSONArray("occasions");val ids=(0 until old.length()).map{old.getJSONObject(it).getString("id")}.toSet()
        val current=next.getJSONArray("occasions")
        return (0 until current.length()).any{i->val row=current.getJSONObject(i);row.getString("id") !in ids&&row.getLong("observedAt")>after}
    }
    fun mayContinue(row:JSONObject,next:JSONObject):Boolean=row.optString("kind")=="creative"&&row.optString("mode")==MODE&&
        row.optString("origin")=="inferred"&&row.optString("desired")=="waiting-evidence"&&row.optString("phase")=="verified"&&
        row.optJSONObject("evidence")?.let{newOpportunity(it,next,row.optLong("waitingSince",0))}==true
    /** No duplicate user-authored scope. A concurrently active explicit or
     * inferred creative task in the same profile/project is respected;
     * exact owner-authored direction remains their task even after completion. */
    fun blocks(candidate:Spec,existing:JSONObject):Boolean{
        if(existing.optString("kind")!="creative")return false
        val scope=existing.optJSONObject("definition")?.optJSONObject("scope")?:return false
        if(scope.optString("profile")!=candidate.profile)return false
        val other=scope.optString("project").takeIf{it.isNotBlank()}
        if(other!=candidate.project)return false
        if(existing.optString("desired")=="active"&&(candidate.project!=null||scope.optString("brief").trim()==candidate.direction.trim()))return true
        return existing.optString("origin")=="explicit"&&scope.optString("brief").trim()==candidate.direction.trim()
    }
}
