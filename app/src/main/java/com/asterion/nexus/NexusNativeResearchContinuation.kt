package com.asterion.nexus

import org.json.JSONObject
import java.io.IOException

/** Adapter to the existing signed E09 research journal. There is deliberately
 * no host inference, roster generation, submission, admission or learning. */
internal object NexusNativeResearchContinuation {
    data class Objective(val mode:String,val reference:String,val locale:String){
        init{
            require(mode in setOf("add-series","update-characters"))
            require(reference.isNotBlank()&&reference.toByteArray(Charsets.UTF_8).size<=2048&&reference.none{it.isISOControl()})
            if(mode=="update-characters")require(reference.toByteArray(Charsets.UTF_8).size<=128)
            require(locale.isNotBlank()&&locale.toByteArray(Charsets.UTF_8).size<=64&&locale.none{it.isISOControl()})
        }
        fun json()=JSONObject().put("mode",mode).put("reference",reference).put("locale",locale)
        companion object {
            fun parse(value:JSONObject):Objective {
                require(value.keys().asSequence().toSet()==setOf("mode","reference","locale"))
                return Objective(value.getString("mode"),value.getString("reference"),value.getString("locale"))
            }
        }
    }
    data class Scope(val run:String,val namespace:String,val revision:String,val objective:Objective){
        fun check(report:JSONObject){
            require(report.getString("protocol")=="asterion.native-research/1"&&report.getString("run")==run&&
                report.getString("producer")==namespace&&report.getString("producerRevision")==revision&&report.getLong("sequence")>=0){
                "Native research report differs from the exact retained opening"
            }
            val actual=report.getJSONObject("objective")
            require(actual.getString("mode")==objective.mode&&actual.getString("locale")==objective.locale&&
                if(objective.mode=="add-series")actual.getString("reference")==objective.reference
                else actual.getString("seriesScope")==objective.reference){"Native research objective changed"}
            require(report.getString("phase") in setOf("investigating","awaiting-host","review","submitted","approved","admitting","admitted","complete","cancelled"))
            for(field in listOf("researchComplete","canonicalWrite","externalCanonicalWrite"))require(report.get(field) is Boolean)
            require(report.has("submission"))
        }
        fun request(operation:String,prior:JSONObject?=null):JSONObject{
            val q=JSONObject().put("method","nativeResearch").put("operation",operation)
                .put("run",run).put("namespace",namespace).put("consumerRevision",revision)
            when(operation){
                "start"->{
                    q.put("mode",objective.mode).put("reference",objective.reference).put("locale",objective.locale)
                    if(objective.mode=="update-characters")q.put("series",objective.reference)
                }
                "inspect"->require(prior==null)
                "advance","cancel"->{
                    check(checkNotNull(prior))
                    q.put("expectedSequence",prior.getLong("sequence")).put("proposalDigest",prior.opt("proposalDigest")?:JSONObject.NULL)
                }
                else->error("Unsupported autonomous research operation")
            }
            return q
        }
    }
    fun continues(value:JSONObject):Boolean=value.optString("phase") in setOf("investigating","awaiting-host")&&
        value.optBoolean("canonicalWrite")==false&&value.optBoolean("externalCanonicalWrite")==false&&value.isNull("submission")
    fun reviewReady(value:JSONObject):Boolean=value.optString("phase")=="review"&&
        value.optJSONObject("proposal")!=null&&!value.optBoolean("recoveryRequiresReplan")
    fun summary(value:JSONObject):JSONObject{
        val result=JSONObject().put("protocol",value.getString("protocol")).put("run",value.getString("run"))
            .put("producer",value.getString("producer")).put("producerRevision",value.getString("producerRevision"))
            .put("sequence",value.getLong("sequence")).put("phase",value.getString("phase"))
            .put("objective",value.getJSONObject("objective"))
            .put("reviewReady",reviewReady(value)).put("boundedFrontierExhausted",value.optBoolean("boundedFrontierExhausted"))
            .put("researchComplete",value.getBoolean("researchComplete")).put("canonicalWrite",value.getBoolean("canonicalWrite"))
            .put("externalCanonicalWrite",value.getBoolean("externalCanonicalWrite"))
            .put("authoritativeLiveState",false)
        value.optJSONObject("proposal")?.optJSONArray("candidates")?.let{result.put("candidateCount",it.length())}
        return result
    }
    fun startOrInspect(scope:Scope,attempted:Boolean,invoke:(JSONObject)->JSONObject):JSONObject{
        if(attempted)try{return invoke(scope.request("inspect")).also(scope::check)}
        catch(e:IOException){
            // The pinned native runtime uses this exact absence error. Other
            // failures are not permission to create or replace a checkpoint.
            if(e.message?.startsWith("E_UNAVAILABLE: actual research checkpoint")!=true)throw e
        }
        return invoke(scope.request("start")).also(scope::check)
    }
    fun run(scope:Scope,cancel:Boolean,hasTime:()->Boolean,invoke:(JSONObject)->JSONObject,
            persist:(JSONObject)->Boolean):NexusNativeContinuation.Outcome{
        var latest=invoke(scope.request("inspect")).also(scope::check)
        fun finish(end:NexusNativeContinuation.End)=NexusNativeContinuation.Outcome(end,summary(latest))
        if(!persist(summary(latest)))return finish(NexusNativeContinuation.End.PAUSED)
        if(cancel){
            if(latest.getString("phase")=="cancelled")return finish(NexusNativeContinuation.End.CANCELLED)
            require(latest.getString("phase") in setOf("investigating","awaiting-host","review")&&latest.isNull("submission")){
                "Submitted research cannot be cancelled by background continuation"
            }
            latest=invoke(scope.request("cancel",latest)).also(scope::check)
            if(!persist(summary(latest)))return finish(NexusNativeContinuation.End.PAUSED)
            return finish(if(latest.getString("phase")=="cancelled")NexusNativeContinuation.End.CANCELLED else NexusNativeContinuation.End.BOUNDARY)
        }
        var steps=0
        while(continues(latest)&&hasTime()&&steps++<16){
            val next=invoke(scope.request("advance",latest)).also(scope::check)
            val previousSequence=latest.getLong("sequence")
            require(next.getLong("sequence")>=previousSequence){"Research journal sequence regressed"}
            latest=next
            if(!persist(summary(latest)))return finish(NexusNativeContinuation.End.PAUSED)
            if(continues(latest)&&latest.getLong("sequence")==previousSequence)return finish(NexusNativeContinuation.End.WAITING)
        }
        return finish(if(continues(latest))NexusNativeContinuation.End.CONTINUE else NexusNativeContinuation.End.BOUNDARY)
    }
}
