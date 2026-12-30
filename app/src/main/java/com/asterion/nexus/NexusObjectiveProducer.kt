package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Adopt an exact, already-authorized producer operation. These are point
 * consultations and controls on existing independent producer journals,
 * never a central dispatcher, replacement Download engine, or a new
 * grant to acquire material, train a model or approve canonical Knowledge. */
internal object NexusObjectiveProducer {
    val kinds=setOf("learning","research","acquisition")
    private val p=NexusCorpusProtocol
    fun downloadPin(o:NexusDownloadV11Store.Objective)=p.digest(JSONObject().put("id",o.id)
        .put("module",o.module).put("subject",o.subject).put("aliases",JSONArray(o.aliases))
        .put("scope",o.scope).put("action",o.action).put("metadata",o.metadata))
    fun nativePin(row:JSONObject):String{
        val identity=JSONObject()
        for(key in listOf("id","kind","job","namespace","revision","grantPin","targetDerivative","researchObjective")){
            row.opt(key)?.let{identity.put(key,it)}
        }
        return p.digest(identity)
    }
    fun localPin(row:JSONObject)=p.digest(JSONObject().put("id",NexusSelfTraining.courseRoot(row))
        .put("profile",row.getString("profile")).put("requestedAt",row.getLong("requestedAt")))
    data class Status(val phase:String,val observation:JSONObject,val completed:Boolean=false)
    private fun download(c:Context,scope:JSONObject,action:String?,allowed:()->Boolean):Status=NexusDownloadV11Store(c).use{store->
        val snapshot=store.objectiveControlSnapshot(scope.getString("target"))?:return@use Status("source-unavailable",JSONObject())
        val (row,stamp)=snapshot
        if(row.module!=scope.getString("module")||downloadPin(row)!=scope.getString("pin"))
            return@use Status("producer-scope-changed",JSONObject())
        if(action!=null){
            check(allowed()){"OBJECTIVE_CONTROL_STALE"}
            val enabled=action=="resume"
            // Even a no-op must compare the exact monotonic row revision;
            // otherwise direct edits could ABA while this intent is pending.
            if(!store.setObjectiveEnabled(row,enabled,stamp))
                return@use Status("control-unavailable",JSONObject())
        }
        val latest=store.objectiveControlSnapshot(row.id)?.takeIf{downloadPin(it.first)==scope.getString("pin")}
            ?:return@use Status("producer-scope-changed",JSONObject())
        val actual=latest.first
        if(action!=null&&actual.enabled!=(action=="resume"))return@use Status("control-unavailable",JSONObject())
        // A disabled acquisition goal does not prove any original was
        // acquired, verified or published. Actual module agents own those
        // independent outcomes.
        Status(if(actual.enabled)"working" else "producer-paused",JSONObject()
            .put("target",actual.id).put("module",actual.module).put("enabled",actual.enabled)
            .put("scopePin",downloadPin(actual)).put("controlRevision",latest.second).put("acquisitionCompletionVerified",false))
    }
    private fun local(c:Context,scope:JSONObject,action:String?,allowed:()->Boolean):Status=synchronized(NexusSelfTraining){
        val profile=scope.getString("profile");val target=scope.getString("target")
        val row=NexusSelfTraining.courseStatus(c,profile,target)?:return@synchronized Status("source-unavailable",JSONObject())
        if(localPin(row)!=scope.getString("pin"))return@synchronized Status("producer-scope-changed",JSONObject())
        val phase=row.getString("phase")
        if(action!=null){
            check(allowed()){"OBJECTIVE_CONTROL_STALE"}
            val live=NexusSelfTraining.status(c,profile)?.takeIf{NexusSelfTraining.courseRoot(it)==target&&localPin(it)==scope.getString("pin")}
            if(live==null&&phase!="complete")return@synchronized Status("producer-scope-changed",JSONObject())
            if(action in setOf("pause","cancel")&&phase in setOf("queued","preparing","learning","testing","blocked"))
                NexusSelfTraining.pauseCourse(c,profile,target)
            else if(action=="resume"&&phase in setOf("paused","blocked"))NexusSelfTraining.resumeCourse(c,profile,target)
        }
        val actual=NexusSelfTraining.courseStatus(c,profile,target)?.takeIf{localPin(it)==scope.getString("pin")}
            ?:return@synchronized Status("producer-scope-changed",JSONObject())
        val current=actual.getString("phase")
        // Signed course root follows the real retained successive native
        // rounds; a completed experiment may still have learned nothing.
        Status(when(current){"complete"->"completed-study";"paused"->"producer-paused";"blocked"->"producer-blocked";else->"working"},
            JSONObject().put("target",target).put("currentLab",actual.getString("id")).put("profile",profile).put("scopePin",localPin(actual))
                .put("localPhase",current).put("measuredLocalGain",actual.opt("retainedMeasured")?:JSONObject.NULL)
                .put("professionalQualityVerified",false),current=="complete")
    }
    private fun native(c:Context,kind:String,scope:JSONObject,action:String?,allowed:()->Boolean):Status=synchronized(NexusNativeAcquisitionJobs){
        val id=scope.getString("target")
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return@synchronized Status("source-unavailable",JSONObject())
        if(nativePin(row)!=scope.getString("pin")||kind=="research"&&row.optString("kind")!="research"||
            kind=="learning"&&(row.optString("kind") !in setOf("acquisition","creator")||row.optString("targetDerivative")!=scope.getString("profile")))
            return@synchronized Status("producer-scope-changed",JSONObject())
        val phase=row.getString("state")
        if(action!=null)check(allowed()){"OBJECTIVE_CONTROL_STALE"}
        when(action){
            "pause"->if(phase in setOf("queued","running","waiting"))NexusNativeAcquisitionJobs.pause(c,id)
            "resume"->if(phase in setOf("paused","blocked","waiting"))NexusNativeAcquisitionJobs.resume(c,id)
            "cancel"->{
                if(kind=="research"&&(row.has("researchReviewedAction")||row.optJSONObject("receipt")?.has("submissionPin")==true))
                    return@synchronized Status("control-unavailable",JSONObject().put("reason","Exact reviewed submission cannot be cancelled by this producer"))
                if(phase !in setOf("cancelled","withdrawn"))NexusNativeAcquisitionJobs.stop(c,id)
            }
        }
        val actual=NexusNativeAcquisitionJobs.read(c,id)?.takeIf{nativePin(it)==scope.getString("pin")}
            ?:return@synchronized Status("producer-scope-changed",JSONObject())
        val state=actual.getString("state")
        val receipt=actual.optJSONObject("receipt")
        val observed=JSONObject().put("target",id).put("scopePin",nativePin(actual)).put("nativeState",state)
            .put("nativeGeneration",actual.getLong("generation")).put("professionalQualityVerified",false)
        if(kind=="research"){
            NexusNativeResearchContinuation.retainedSummary(actual)?.let{
                // The native worker owns admission, canonical mutation and
                // source grants. A historical host report never turns a
                // boundary into an independently accepted Knowledge file.
                observed.put("lastNativeResearch",it).put("canonicalKnowledgeAccepted",false)
            }
        }else receipt?.let{observed.put("nativeReceiptPhase",it.optString("phase"))
            .put("signedCandidateReopened",it.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")==true)}
        val complete=kind=="learning"&&state=="boundary"&&receipt?.optString("phase")=="complete"&&
            receipt?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")==true
        val visible=when{
            complete->"completed-study"
            state=="cancelled"||state=="withdrawn"->"producer-cancelled"
            state=="paused"->"producer-paused"
            state=="blocked"||state=="failed"->"producer-blocked"
            state=="boundary"->"producer-boundary"
            actual.optString("mode")=="cancel"->"cancellation-pending"
            else->"working"
        }
        Status(visible,observed,complete)
    }
    fun inspect(c:Context,kind:String,scope:JSONObject,action:String?=null,allowed:()->Boolean={true}):Status{
        require(kind in kinds&&(action==null||action in setOf("pause","resume","cancel")))
        return when(kind){
            "acquisition"->download(c,scope,action,allowed)
            "learning"->if(scope.getString("source")=="local")local(c,scope,action,allowed)else native(c,kind,scope,action,allowed)
            else->native(c,kind,scope,action,allowed)
        }
    }
}
