package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** A selected K02's signed source-owned procedure is evaluated against
 * observed task facts, not copied as an inactive description. Its named
 * semantic steps are not native operation handles; no one claims execution. */
internal object NexusMethodologyProduction {
    private val p=NexusCorpusProtocol
    const val OPERATION="methodology.plan-procedure"

    fun input(profile:String,selected:List<JSONObject>,context:JSONObject):JSONObject {
        require(profile in setOf("E01","E02","E03","E04","E05","E06","E07"))
        // Only facts actually known before the constructor runs. Missing
        // actor, lighting, action, geometry or material facts stay unknown.
        val facts=JSONObject().put("executable",profile).put("phase","production")
            .put("knowledgeProfiles",JSONArray(selected.map{it.getString("profile")}.distinct().sorted()))
            .put("selectedCharacterCount",selected.count{it.getString("profile")=="K01"})
        context.optString("themeVersion").takeIf{it.isNotBlank()}?.let{facts.put("themeVersion",it)}
        return JSONObject().put("facts",facts).put("completed",JSONArray())
    }

    fun context(native:JSONObject,authority:JSONObject,input:JSONObject,digest:String):JSONObject {
        require(native.getString("schema")=="asterion.methodology-procedure-plan/1"&&
            native.getString("sourceSha256")==digest&&native.getString("scope")=="task-state"&&
            !native.getBoolean("receiverModified")&&!native.getBoolean("canonicalTruth")&&
            !native.getBoolean("independentlyAccepted"))
        val rows=native.getJSONArray("procedures")
        val procedures=JSONArray()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            require(!row.getBoolean("executionEstablished"))
            // Source-derived edges, current ready actions and unresolved
            // guards feed the real learned construction context. These are
            // conditional relations; never treat scheduling as execution.
            val projected=JSONObject()
            for(key in listOf("procedure","procedureSourceSpan","strictEdges","scheduleFrontiers",
                "readyUnderKnownFacts","blockedByUnconfirmedPredecessors","conditionStates",
                "unresolvedConditions","cycleOrDependentSteps","conditionalScheduleComplete","executionEstablished")){
                projected.put(key,row.get(key))
            }
            row.optJSONArray("reportedCompletionConflicts")?.let{projected.put("reportedCompletionConflicts",it)}
            procedures.put(projected)
        }
        return JSONObject().put("schema","nexus.production-methodology-procedure/1")
            .put("operation",OPERATION).put("authority",authority).put("sourceSha256",digest)
            .put("observedTaskFacts",input.getJSONObject("facts"))
            .put("nativePlanDigest",p.digest(native)).put("procedures",procedures)
            .put("executionEstablished",false).put("canonicalTruth",false)
    }

    /** Bind only completed native stage identifiers. A ready arbitrary
     * semantic task remains pending rather than being marked complete by
     * similarity to a rendering phase. Conditional branches are recomputed
     * over the actual stage measurements before the next learned pass. */
    class VisualExecution(private val source:JSONObject,private val initial:JSONObject){
        private var facts=p.copy(source.getJSONObject("input").getJSONObject("facts"))
        private var completed=JSONArray()
        private var factRoles=JSONObject()
        private val bindings=JSONArray()
        private val rows=JSONArray()
        private var plan=p.copy(initial)
        /** Control state for an owner-signed private checkpoint. No caller
         * supplied completion is admitted directly to a receiver: restore is
         * only used after the local journal signature has been checked.
         * The exact source, initial task facts, and initial plan must match. */
        fun checkpoint():JSONObject=JSONObject().put("schema","nexus.methodology-checkpoint/1")
            .put("sourceDigest",p.digest(source)).put("initialPlanDigest",p.digest(initial))
            .put("facts",p.copy(facts)).put("completed",JSONArray(completed.toString()))
            .put("factRoles",p.copy(factRoles)).put("bindings",JSONArray(bindings.toString()))
            .put("stages",JSONArray(rows.toString())).put("plan",p.copy(plan))
        fun restore(checkpoint:JSONObject){
            require(checkpoint.getString("schema")=="nexus.methodology-checkpoint/1"&&
                checkpoint.getString("sourceDigest")==p.digest(source)&&
                checkpoint.getString("initialPlanDigest")==p.digest(initial)&&
                completed.length()==0&&bindings.length()==0&&rows.length()==0)
            val restoredFacts=p.copy(checkpoint.getJSONObject("facts"))
            val restoredCompleted=JSONArray(checkpoint.getJSONArray("completed").toString())
            val restoredRoles=p.copy(checkpoint.getJSONObject("factRoles"))
            val restoredPlan=p.copy(checkpoint.getJSONObject("plan"))
            require(restoredPlan.getString("schema")=="nexus.production-methodology-procedure/1"&&
                restoredPlan.getString("sourceSha256")==p.digest(source.getString("source"))&&
                p.same(restoredPlan.getJSONObject("authority"),source.getJSONObject("authority"))&&
                p.same(restoredPlan.getJSONObject("observedTaskFacts"),restoredFacts)&&
                !restoredPlan.getBoolean("executionEstablished")&&!restoredPlan.getBoolean("canonicalTruth"))
            val restoredBindings=checkpoint.getJSONArray("bindings")
            val restoredStages=checkpoint.getJSONArray("stages")
            facts=restoredFacts;completed=restoredCompleted;factRoles=restoredRoles;plan=restoredPlan
            for(i in 0 until restoredBindings.length())bindings.put(restoredBindings.getJSONObject(i))
            for(i in 0 until restoredStages.length())rows.put(restoredStages.getJSONObject(i))
        }
        fun advance(stage:String,raster:String,width:Int,height:Int,native:(JSONObject)->JSONObject):JSONObject{
            require(p.sha.matches(raster)&&width>0&&height>0)
            return advanceObserved(stage,JSONObject().put("winnerRasterSha256",raster),
                JSONObject().put("width",width).put("height",height).put("pixels",width.toLong()*height),native)
        }
        fun guidance()=p.copy(plan)
        fun completedCount()=completed.length()
        fun hasBinding(anchor:JSONArray,step:String):Boolean{
            val procedures=source.getJSONObject("intent").optJSONArray("procedures")?:JSONArray()
            return (0 until procedures.length()).map(procedures::getJSONObject).any{procedure->
                p.canonical(procedure.getJSONArray("procedureSourceSpan"))==p.canonical(anchor)&&
                    procedure.optJSONArray("operationBindings")?.let{ops->(0 until ops.length()).any{ops.getJSONObject(it).optString("step")==step}}==true
            }
        }
        /** Actual receiver dispatches, not a mapping guessed from labels.
         * Use the exact source and current task state; signed receiver
         * contracts and explicit completion predicates are verified natively. */
        fun hasBoundOperations():Boolean{
            val procedures=source.getJSONObject("intent").optJSONArray("procedures")?:JSONArray()
            return (0 until procedures.length()).any{(procedures.getJSONObject(it).optJSONArray("operationBindings")?.length()?:0)>0}
        }
        fun runBindings(native:(JSONObject)->JSONObject):JSONObject{
            if(!hasBoundOperations())return guidance()
            val wire=p.copy(source).apply{
                remove("authority");remove("input");put("mode","execute-bound-step")
                put("facts",p.copy(facts));put("completed",JSONArray(completed.toString()));put("factRoles",p.copy(factRoles))
            }
            val result=native(wire)
            require(result.getString("schema")=="asterion.methodology-bound-execution/1"&&
                result.getString("sourceSha256")==p.digest(source.getString("source"))&&
                !result.getBoolean("canonicalTruth")&&!result.getBoolean("independentlyAccepted"))
            val nextFacts=p.copy(result.getJSONObject("facts"))
            val nextCompleted=JSONArray(result.getJSONArray("completed").toString())
            val nextRoles=p.copy(result.getJSONObject("factRoles"))
            val steps=result.getJSONArray("steps")
            for(i in 0 until steps.length())steps.getJSONObject(i)
            val input=JSONObject().put("facts",nextFacts).put("completed",nextCompleted)
            val nextPlan=context(result.getJSONObject("plan"),source.getJSONObject("authority"),input,p.digest(source.getString("source")))
            facts=nextFacts;completed=nextCompleted;factRoles=nextRoles;plan=nextPlan
            for(i in 0 until steps.length())bindings.put(steps.getJSONObject(i))
            return guidance()
        }

        fun advanceObserved(stage:String,evidence:JSONObject,actualFacts:JSONObject,native:(JSONObject)->JSONObject):JSONObject{
            val before=plan.getJSONArray("procedures")
            val observed=JSONArray()
            val nextCompleted=JSONArray(completed.toString())
            val nextFacts=p.copy(facts)
            val nextRoles=p.copy(factRoles)
            for(i in 0 until before.length()){
                val row=before.getJSONObject(i)
                val ready=row.getJSONArray("readyUnderKnownFacts")
                if((0 until ready.length()).any{ready.getString(it)==stage}&&!hasBinding(row.getJSONArray("procedureSourceSpan"),stage)&&
                    row.getJSONArray("cycleOrDependentSteps").length()==0&&
                    (row.optJSONArray("reportedCompletionConflicts")?.length()?:0)==0){
                    val match=JSONObject().put("procedureSourceSpan",row.getJSONArray("procedureSourceSpan")).put("step",stage)
                    nextCompleted.put(match);observed.put(match)
                }
            }
            nextFacts.put("completedPhase",stage);nextRoles.remove("completedPhase")
            actualFacts.keys().forEach{key->nextFacts.put(key,actualFacts.get(key));nextRoles.remove(key)}
            val input=JSONObject().put("facts",nextFacts).put("completed",nextCompleted)
            val actual=native(p.copy(source).apply{remove("authority");remove("input");put("facts",input.getJSONObject("facts"));put("completed",input.getJSONArray("completed"))})
            val nextPlan=context(actual,source.getJSONObject("authority"),input,p.digest(source.getString("source")))
            facts=nextFacts;completed=nextCompleted;factRoles=nextRoles;plan=nextPlan
            rows.put(JSONObject().put("phase",stage).put("actualEvidence",p.copy(evidence)).put("observedCompletions",observed)
                .put("reevaluatedPlan",p.copy(plan)).put("reportedCompletionConflicts",JSONArray().apply{
                    val procedures=actual.getJSONArray("procedures");for(i in 0 until procedures.length()){
                        val row=procedures.getJSONObject(i);if(row.getJSONArray("reportedCompletionConflicts").length()>0)
                            put(JSONObject().put("procedureSourceSpan",row.getJSONArray("procedureSourceSpan")).put("conflicts",row.getJSONArray("reportedCompletionConflicts")))
                    }
                }))
            return runBindings(native)
        }
        fun receipt()=JSONObject().put("schema","nexus.visual-methodology-execution/1").put("authority",source.getJSONObject("authority"))
            .put("stages",rows).apply{
                val procedures=source.getJSONObject("intent").optJSONArray("procedures")?:JSONArray()
                if((0 until procedures.length()).any{(procedures.getJSONObject(it).optJSONArray("operationBindings")?.length()?:0)>0})
                    put("boundOperations",bindings)
            }.put("executionEstablished",false).put("independentlyAccepted",false)
    }
}
