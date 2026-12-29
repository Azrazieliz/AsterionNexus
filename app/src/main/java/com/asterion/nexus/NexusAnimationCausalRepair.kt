package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Exact causal projection/continuation evidence, not a visual similarity
 * score. A camera edit is not evidence that the underlying actor improved.
 * A protected continuation may not retain pictures derived from a different
 * source-plane tail or observed appearance history. */
internal object NexusAnimationCausalRepair {
    const val SCHEMA="e04.exact-causal-retake/1"
    private val digest=Regex("[0-9a-f]{64}")
    enum class Edge { MATCHED, MISMATCHED, MISSING_INCOMING, UNMEASURED;
        val defect get()=this==MISMATCHED||this==MISSING_INCOMING
    }
    fun edge(previous:JSONObject,current:JSONObject):Edge{
        val terminal=previous.optJSONObject("terminalSourcePlane")?:return Edge.UNMEASURED
        if(terminal.optString("schema")!="e04.causal-source-plane-cuts/1"||
            terminal.optString("shot")!=previous.optString("id")||terminal.optInt("frames")!=2||
            terminal.optLong("bytes")<=0||!digest.matches(terminal.optString("sha256"))||
            !digest.matches(terminal.optString("producer"))||!digest.matches(terminal.optString("layout")))return Edge.UNMEASURED
        val consumed=current.optString("precedingSourcePlaneSha256")
        return when{
            consumed.isEmpty()->Edge.MISSING_INCOMING
            !digest.matches(consumed)->Edge.UNMEASURED
            consumed==terminal.getString("sha256")->Edge.MATCHED
            else->Edge.MISMATCHED
        }
    }
    private fun equal(a:JSONObject,b:JSONObject,key:String)=NexusCorpusProtocol.canonical(a.opt(key))==NexusCorpusProtocol.canonical(b.opt(key))
    fun sound(before:JSONObject,after:JSONObject,hasSound:Boolean):Boolean{
        val a=before.optJSONObject("movie");val b=after.optJSONObject("movie")
        if(!hasSound)return a==null&&b==null
        if(a==null||b==null||!digest.matches(a.optString("pcmSha256")))return false
        return listOf("format","rate","channels","audioFrames","pcmSha256","placements").all{a.has(it)&&b.has(it)&&equal(a,b,it)}
    }
    fun compare(before:JSONObject,after:JSONObject,index:Int,continuations:Set<String>,hasSound:Boolean,reason:String):JSONObject{
        val old=before.getJSONArray("shotEvidence");val next=after.getJSONArray("shotEvidence")
        val failures=mutableListOf<String>()
        val rows=JSONArray()
        fun reject(problem:String){failures.add(problem)}
        if(old.length()!=next.length()||index !in 0 until old.length())reject("shot-roster-changed")
        if(!before.optBoolean("exactTiming")||!after.optBoolean("exactTiming")||
            !listOf("frames","fps","layout","identityReference","knowledge","knowledgeCharacterAppearanceAnchors").all{equal(before,after,it)})reject("clock-or-identity-closure-changed")
        if(!sound(before,after,hasSound))reject("sound-changed-or-unverified")
        if(failures.isNotEmpty())return JSONObject().put("schema",SCHEMA).put("selected",false).put("failures",JSONArray(failures))
        for(i in 0 until old.length()){
            val a=old.getJSONObject(i);val b=next.getJSONObject(i)
            if(!equal(a,b,"id")||!equal(a,b,"frames"))reject("shot-clock-changed/$i")
            if(i!=index&&!NexusCorpusProtocol.same(a,b))reject("protected-shot-changed/$i")
            if(i==index){
                if(b.getLong("coverageGaps")>a.getLong("coverageGaps"))reject("coverage-regression")
                if(!equal(a,b,"nativeConstructionDigest"))reject("native-construction-changed")
                if(reason=="coverage"&&!equal(a,b,"plateSha256"))reject("underlying-plate-changed")
                // A later protected shot's pixels were derived from the exact
                // previous tail and appearance memory. We cannot change that
                // closure until that later shot itself can be replayed.
                if(i+1<old.length()&&old.getJSONObject(i+1).getString("id") in continuations&&
                    (!equal(a,b,"terminalSourcePlane")||!equal(a,b,"terminalAppearanceHistory")))reject("protected-outgoing-closure-changed")
            }
        }
        var improvedEdge=false
        for(i in 1 until old.length())if(old.getJSONObject(i).getString("id") in continuations){
            val a=edge(old.getJSONObject(i-1),old.getJSONObject(i))
            val b=edge(next.getJSONObject(i-1),next.getJSONObject(i))
            rows.put(JSONObject().put("shot",old.getJSONObject(i).getString("id")).put("before",a.name).put("after",b.name))
            if(i==index&&a.defect&&b==Edge.MATCHED)improvedEdge=true
            if(a==Edge.MATCHED&&b!=Edge.MATCHED||a.defect&&!b.defect&&b!=Edge.MATCHED||a==Edge.UNMEASURED&&b.defect)
                reject("causal-edge-regression/$i")
            if(i!=index&&a!=b)reject("protected-causal-edge-changed/$i")
        }
        val a=old.getJSONObject(index);val b=next.getJSONObject(index)
        val improved=when(reason){
            "coverage"->b.getLong("coverageGaps")<a.getLong("coverageGaps")&&a.getString("rgbaSha256")!=b.getString("rgbaSha256")
            "causal-edge"->improvedEdge
            else->false
        }
        if(!improved)reject("no-observed-improvement")
        return JSONObject().put("schema",SCHEMA).put("reason",reason).put("selected",failures.isEmpty())
            .put("failures",JSONArray(failures)).put("edges",rows).put("soundPreserved",true)
            .put("independentQualityAccepted",false)
    }
}
