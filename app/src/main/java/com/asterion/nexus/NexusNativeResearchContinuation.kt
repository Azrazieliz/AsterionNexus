package com.asterion.nexus

import org.json.JSONObject
import java.io.IOException

/** Adapter to the existing signed E09 research journal. There is deliberately
 * no host inference, roster generation, submission, admission or learning. */
internal object NexusNativeResearchContinuation {
    const val CHARACTER_SUBJECT="character-subject"

    fun characterWebOnly(noLibrarySources:Boolean,policy:JSONObject):Boolean=
        noLibrarySources&&!policy.has("nexusOriginalCapture")&&
            (policy.optJSONObject("webOriginalCapture")?.optJSONArray("providers")?.length()?:0)>0

    data class Objective(val mode:String,val reference:String,val locale:String,val seriesHint:String?=null){
        init{
            require(mode in setOf("add-series","update-characters",CHARACTER_SUBJECT))
            require(reference.isNotBlank()&&reference.toByteArray(Charsets.UTF_8).size<=2048&&reference.none{it.isISOControl()})
            if(mode=="update-characters")require(reference.toByteArray(Charsets.UTF_8).size<=128)
            if(seriesHint!=null)require(mode==CHARACTER_SUBJECT&&seriesHint.isNotBlank()&&
                seriesHint.toByteArray(Charsets.UTF_8).size<=512&&seriesHint.none{it.isISOControl()})
            require(locale.isNotBlank()&&locale.toByteArray(Charsets.UTF_8).size<=64&&locale.none{it.isISOControl()})
        }
        val usesCharacterSubject get()=mode==CHARACTER_SUBJECT
        fun json()=JSONObject().put("mode",mode).put("reference",reference).put("locale",locale).apply{
            seriesHint?.let{put("seriesHint",it)}
        }
        companion object {
            fun parse(value:JSONObject):Objective {
                val required=setOf("mode","reference","locale")
                val keys=value.keys().asSequence().toSet()
                require(keys==required||keys==required+"seriesHint")
                return Objective(value.getString("mode"),value.getString("reference"),value.getString("locale"),
                    if(value.has("seriesHint"))value.get("seriesHint") as? String?:error("Invalid series hint") else null)
            }
        }
    }
    data class Scope(val run:String,val namespace:String,val revision:String,val objective:Objective){
        fun checkOrigin(report:JSONObject){
            val sequence=report.get("sequence")
            require(sequence is Int||sequence is Long)
            require(report.getString("protocol")=="asterion.native-research/1"&&report.getString("run")==run&&
                report.getString("producer")==namespace&&report.getString("producerRevision")==revision&&report.getLong("sequence")>=0){
                "Native research report differs from the exact retained opening"
            }
            val actual=report.getJSONObject("objective")
            require(actual.getString("mode")==objective.mode&&actual.getString("locale")==objective.locale&&
                actual.opt("seriesHint")==objective.seriesHint&&
                (if(objective.mode=="update-characters")actual.getString("seriesScope")==objective.reference
                else actual.getString("reference")==objective.reference)){"Native research objective changed"}
            require(report.getString("phase") in setOf("investigating","awaiting-host","review","submitted","approved","admitting","admitted","complete","cancelled"))
            for(field in listOf("researchComplete","canonicalWrite","externalCanonicalWrite"))require(report.get(field) is Boolean)
        }
        fun check(report:JSONObject){
            checkOrigin(report)
            require(report.has("submission"))
        }
        fun request(operation:String,prior:JSONObject?=null):JSONObject{
            val q=JSONObject().put("method","nativeResearch").put("operation",operation)
                .put("run",run).put("namespace",namespace).put("consumerRevision",revision)
            when(operation){
                "start"->{
                    q.put("mode",objective.mode).put("reference",objective.reference).put("locale",objective.locale)
                    if(objective.mode=="update-characters")q.put("series",objective.reference)
                    objective.seriesHint?.let{q.put("seriesHint",it)}
                }
                "inspect"->require(prior==null)
                "advance","cancel","admit"->{
                    check(checkNotNull(prior))
                    q.put("expectedSequence",prior.getLong("sequence")).put("proposalDigest",prior.opt("proposalDigest")?:JSONObject.NULL)
                }
                else->error("Unsupported autonomous research operation")
            }
            return q
        }
    }
    /** A host summary is only a historical pointer, never a new grant. Do not
     * surface a different run's roster or offer a continuation from it. The
     * signed journal is still reopened before acting, including for recovery. */
    fun retainedSummary(job:JSONObject):JSONObject?{
        if(job.optString("kind")!="research")return null
        val row=job.optJSONObject("receipt")?:return null
        return try{
            val run=job.getString("job")
            val pin=job.getString("grantPin")
            val family=NexusCorpusProtocol.digest("research:"+pin)
            require(NexusCorpusProtocol.sha.matches(pin)&&run.startsWith("research-")&&
                NexusCorpusProtocol.uuid.matches(run.removePrefix("research-"))&&
                job.getString("family")==family&&job.getString("id")==NexusCorpusProtocol.digest(family+":"+run))
            val scope=Scope(run,job.getString("namespace"),job.getString("revision"),
                Objective.parse(job.getJSONObject("researchObjective")))
            require(scope.namespace.isNotBlank()&&NexusCorpusProtocol.sha.matches(scope.revision))
            scope.checkOrigin(row)
            require(row.get("authoritativeLiveState")==false&&row.get("reviewReady") is Boolean)
            if(row.get("reviewReady")==true){
                val count=row.opt("candidateCount")
                require(row.getString("phase")=="review"&&!row.has("submissionPin")&&
                    row.get("canonicalWrite")==false&&row.get("externalCanonicalWrite")==false&&
                    (count is Int||count is Long)&&row.getLong("candidateCount")>=0L)
            }
            row
        }catch(_:Exception){null}
    }
    fun continues(value:JSONObject):Boolean=value.optString("phase") in setOf("investigating","awaiting-host")&&
        value.optBoolean("canonicalWrite")==false&&value.optBoolean("externalCanonicalWrite")==false&&value.isNull("submission")
    fun reviewReady(value:JSONObject):Boolean=value.optString("phase")=="review"&&
        value.optJSONObject("proposal")?.optJSONArray("candidates")!=null&&
        value.has("submission")&&value.isNull("submission")&&
        value.opt("canonicalWrite")==false&&value.opt("externalCanonicalWrite")==false&&
        (value.opt("recoveryRequiresReplan")?:false)==false&&
        value.optJSONArray("sourceRecovery")?.length()==0

    /** Only for a freshly inspected and scope-checked signed run. Do not count
     * historical candidates as undecided, or treat a missing decision as a
     * rejection. Stale choices can refer to removed candidates, so stay separate. */
    fun reviewAtOpening(report:JSONObject,ownerSubmission:Boolean):String{
        val header="At opening · signed checkpoint "+report.getLong("sequence")+" · "+report.getString("phase")
        if(report.getString("phase")!="review")return header
        val unknown=header+"\nReview counts unavailable. Inspect the native roster."
        val recovery=report.optJSONArray("sourceRecovery")?:return unknown
        val candidates=report.optJSONObject("proposal")?.optJSONArray("candidates")?:return unknown
        val decisions=report.optJSONObject("decisions")?:return unknown
        val stale=report.optJSONArray("staleSelections")?:return unknown
        if(!report.has("placementDecision"))return unknown
        var undecided=0
        val seen=HashSet<String>()
        for(i in 0 until candidates.length()){
            val key=candidates.optJSONObject(i)?.opt("key") as? String?:return unknown
            if(key.isBlank()||!seen.add(key))return unknown
            when(decisions.opt(key)){
                null,"undecided"->undecided++
                "include","exclude"->Unit
                else->return unknown
            }
        }
        return buildString{
            append(header)
            append("\n"+undecided+" of "+candidates.length()+" undecided · "+stale.length()+" stale choices")
            if(report.isNull("placementDecision"))append(" · placement pending")
            if(recovery.length()>0)append("\nRestore originals before review: "+recovery.length())
            if(report.optBoolean("identityGroupingReviewRequired"))append("\nSeparate Character identities need a fresh review.")
            else if(report.optBoolean("recoveryRequiresReplan"))append("\nOriginal evidence needs replanning.")
            if(!ownerSubmission)append("\nInspection only. Owner submission not granted.")
        }
    }
    fun submissionPin(value:JSONObject):String?{
        val submission=value.optJSONObject("submission")?:return null
        val body=submission.getJSONObject("body")
        require(body.getString("protocol")=="asterion.research-owner-submission/1"&&body.getBoolean("ownerAuthorized")&&
            body.getString("run")==value.getString("run")&&body.getString("producer")==value.getString("producer")&&
            body.getString("revision")==value.getString("producerRevision")&&submission.optJSONObject("proof")!=null){
            "Retained owner submission does not bind this native investigation"
        }
        // This is a host identity pin only. The actual native operation must
        // independently verify the signed submission and current authority.
        return NexusCorpusProtocol.digest(submission)
    }
    fun reviewedAction(value:JSONObject):String?=when(value.optString("phase")){
        "submitted"->"learn"
        "approved","admitting"->"admit"
        else->null
    }?.takeIf{(value.opt("submissionPin") as? String)?.matches(NexusCorpusProtocol.sha)==true}

    /** Freeze exactly what the owner saw. A new valid receipt can replace the
     * previous one under the same job ID, even without changing the action. */
    data class ReviewedRequest(val id:String,val generation:Long,val scope:Scope,val sequence:Long,
                               val phase:String,val action:String,val submissionPin:String){
        fun requireCurrent(job:JSONObject){
            require(reviewRequest(job)==this){
                "The signed submission or checkpoint changed. Reopen review and confirm the current roster."
            }
        }
    }
    private fun boundary(job:JSONObject):JSONObject?{
        if(job.opt("state")!="boundary")return null
        val generation=job.opt("generation")
        if((generation !is Int&&generation !is Long)||job.getLong("generation")<=0L)return null
        return retainedSummary(job)
    }
    /** Only identifiers survive the policy picker. The signed queue and
     * independent construction authority still have to reopen at execution. */
    data class ConstructionRequest(val id:String,val sequence:Long,val queuePin:String,val stamp:String){
        init{
            require(sequence>=0&&listOf(id,queuePin,stamp).all{NexusCorpusProtocol.sha.matches(it)})
        }
        fun save()="$id:$sequence:$queuePin:$stamp"
        companion object {
            fun restore(saved:String):ConstructionRequest?=runCatching{
                val fields=saved.split(':',limit=5)
                require(fields.size==4)
                ConstructionRequest(fields[0],fields[1].toLong(),fields[2],fields[3])
            }.getOrNull()
        }
        fun requireCurrent(job:JSONObject){
            require(constructionRequest(job)==this){"The approved queue changed. Reopen the signed admission before construction."}
        }
    }
    fun constructionRequest(job:JSONObject):ConstructionRequest?{
        val row=boundary(job)?:return null
        if(row.opt("phase")!="admitted"||row.opt("constructionQueueRetained")!=true)return null
        val pin=row.opt("constructionQueuePin") as? String?:return null
        if(!NexusCorpusProtocol.sha.matches(pin))return null
        val stamp=NexusCorpusProtocol.digest(job.getLong("generation").toString()+":"+NexusCorpusProtocol.digest(row))
        return ConstructionRequest(job.getString("id"),row.getLong("sequence"),pin,stamp)
    }
    fun reviewRequest(job:JSONObject):ReviewedRequest?{
        val row=boundary(job)?:return null
        val action=reviewedAction(row)?:return null
        val scope=Scope(job.getString("job"),job.getString("namespace"),job.getString("revision"),
            Objective.parse(job.getJSONObject("researchObjective")))
        return ReviewedRequest(job.getString("id"),job.getLong("generation"),scope,row.getLong("sequence"),
            row.getString("phase"),action,row.getString("submissionPin"))
    }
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
        value.optJSONObject("rosterWatchDelta")?.let{result.put("rosterWatchDelta",it)}
        submissionPin(value)?.let{result.put("submissionPin",it)}
        val admission=value.optJSONObject("admission")
        result.put("constructionQueueRetained",admission?.optJSONObject("constructionQueue")!=null)
        admission?.optJSONObject("constructionQueue")?.let{queue->
            result.put("constructionQueuePin",NexusCorpusProtocol.digest(queue))
        }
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
    /** This path is distinct from investigation. An explicit owner action
     * names the frozen signed submission and, separately, any K07 write.
     * The runtime verifies both and owns all learning and admission. */
    fun runReviewed(scope:Scope,action:String,pin:String,hasTime:()->Boolean,invoke:(JSONObject)->JSONObject,
                    persist:(JSONObject)->Boolean):NexusNativeContinuation.Outcome{
        require(action in setOf("learn","admit")&&pin.matches(Regex("[0-9a-f]{64}")))
        var latest=invoke(scope.request("inspect")).also(scope::check)
        fun checkPin(value:JSONObject){require(submissionPin(value)==pin){"The frozen owner submission changed"}}
        checkPin(latest)
        fun finish(end:NexusNativeContinuation.End)=NexusNativeContinuation.Outcome(end,summary(latest))
        if(!persist(summary(latest)))return finish(NexusNativeContinuation.End.PAUSED)
        if(action=="learn"){
            if(latest.getString("phase")=="approved")return finish(NexusNativeContinuation.End.BOUNDARY)
            require(latest.getString("phase")=="submitted"&&!latest.getBoolean("canonicalWrite")&&!latest.getBoolean("externalCanonicalWrite"))
            if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
            val next=invoke(scope.request("advance",latest)).also(scope::check)
            checkPin(next)
            require(next.getLong("sequence")>=latest.getLong("sequence")&&next.getString("phase")=="approved"&&
                !next.getBoolean("canonicalWrite")&&!next.getBoolean("externalCanonicalWrite")){"Native owner-submission learning did not establish the approved boundary"}
            latest=next
            return finish(if(persist(summary(latest)))NexusNativeContinuation.End.BOUNDARY else NexusNativeContinuation.End.PAUSED)
        }
        require(latest.getString("phase") in setOf("approved","admitting","admitted")){"Learn the exact submitted roster before separately admitting identities"}
        repeat(16){
            if(latest.getString("phase")=="admitted")return finish(NexusNativeContinuation.End.BOUNDARY)
            if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
            val next=invoke(scope.request("admit",latest)).also(scope::check)
            checkPin(next)
            val previous=latest.getLong("sequence")
            require(next.getLong("sequence")>=previous&&next.getString("phase") in setOf("admitting","admitted")){"Native K07 admission did not establish a valid continuation"}
            latest=next
            if(!persist(summary(latest)))return finish(NexusNativeContinuation.End.PAUSED)
            if(latest.getString("phase")=="admitted")return finish(NexusNativeContinuation.End.BOUNDARY)
            if(latest.getLong("sequence")==previous)return finish(NexusNativeContinuation.End.WAITING)
        }
        return finish(NexusNativeContinuation.End.CONTINUE)
    }

}
