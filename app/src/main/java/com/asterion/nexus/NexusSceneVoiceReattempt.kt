package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** An unfinished scene can be retried only after the actual qualified actor
 * changed. Frozen script/utterance evidence and all unaffected actor pins
 * remain exact; completion and owner cancellation are not retry triggers. */
internal object NexusSceneVoiceReattempt {
    private val p=NexusCorpusProtocol
    fun changes(prior:JSONObject,next:JSONObject):List<Pair<JSONObject,JSONObject>>?{
        if(prior.optString("key")!=next.optString("key")||prior.optString("project")!=next.optString("project")||
            p.canonical(prior.getJSONArray("turns"))!=p.canonical(next.getJSONArray("turns")))return null
        fun actors(scene:JSONObject)=scene.getJSONArray("actors").let{a->(0 until a.length()).map(a::getJSONObject)}
            .associateBy{it.getJSONObject("definition").getString("identity")}
        val a=actors(prior);val b=actors(next);if(a.keys!=b.keys)return null
        val result=mutableListOf<Pair<JSONObject,JSONObject>>()
        for(id in a.keys.sorted()){
            val old=a.getValue(id);val replacement=b.getValue(id)
            if(p.same(old,replacement))continue
            if(!p.same(old.getJSONObject("definition"),replacement.getJSONObject("definition"))||old.getString("sha256")==replacement.getString("sha256"))return null
            result.add(old to replacement)
        }
        return result.takeIf{it.isNotEmpty()}
    }
    fun proof(priorWork:JSONObject,next:JSONObject,qualified:(JSONObject,JSONObject)->String?):JSONObject?{
        if(priorWork.optString("phase")!="unfinished"||priorWork.has("originalSceneQualification")||priorWork.has("explicitBrief"))return null
        val prior=priorWork.optJSONObject("projectSceneDialogue")?:return null
        val changes=changes(prior,next)?:return null
        val revisions=JSONArray()
        for((old,replacement) in changes){
            val comparison=qualified(old,replacement)?.takeIf(p.sha::matches)?:return null
            revisions.put(JSONObject().put("identity",old.getJSONObject("definition").getString("identity"))
                .put("before",old.getString("sha256")).put("after",replacement.getString("sha256")).put("comparison",comparison))
        }
        return JSONObject().put("schema","nexus.original-scene-corrective-reattempt/1").put("priorWork",priorWork.getString("id"))
            .put("priorScene",p.digest(prior)).put("actorRevisions",revisions)
    }
    fun valid(priorWork:JSONObject,next:JSONObject,proof:JSONObject):Boolean{
        val revisions=proof.getJSONArray("actorRevisions")
        val expected=this.proof(priorWork,next){a,b->
            (0 until revisions.length()).map(revisions::getJSONObject).singleOrNull{
                it.getString("identity")==a.getJSONObject("definition").getString("identity")&&
                it.getString("before")==a.getString("sha256")&&it.getString("after")==b.getString("sha256")
            }?.getString("comparison")
        }?:return false
        return p.same(proof,expected)
    }
}
