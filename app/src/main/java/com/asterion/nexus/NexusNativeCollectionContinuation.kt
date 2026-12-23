package com.asterion.nexus

import org.json.JSONObject

/** The native journal owns construction, independent acceptance, publication,
 * association and the final exact census. This is only a bounded dispatcher. */
internal object NexusNativeCollectionContinuation {
    private const val PROTOCOL="asterion.native-collection/1"
    data class Scope(val run:String,val producer:String,val revision:String,val taxonomy:JSONObject,val count:Int){
        fun request(operation:String)=JSONObject().put("method","nativeCollection").put("operation",operation).put("run",run)
        fun check(value:JSONObject){
            require(value.getString("protocol")==PROTOCOL&&value.getString("run")==run){"Native collection receipt changed scope"}
            require(!value.optBoolean("populationComplete")){"A roster subset cannot certify the entire Character database"}
        }
        fun inspect(value:JSONObject):JSONObject{
            check(value)
            require(value.getString("producer")==producer&&value.getString("producerRevision")==revision&&
                NexusCorpusProtocol.same(value.getJSONObject("taxonomy"),taxonomy)){"Native collection opening changed"}
            require(value.getString("status") in setOf("active","paused","cancelled"))
            val entries=value.getLong("entries")
            require(entries in 0..count.toLong()&&(!value.getBoolean("enumerated")||entries==count.toLong()))
            if(!value.isNull("expected"))require(value.getLong("expected")==count.toLong())
            require(value.get("approvedSubsetComplete") is Boolean)
            val counts=value.getJSONObject("counts")
            var total=0L
            for(key in counts.keys()){
                val n=counts.getLong(key);require(n>=0);total=Math.addExact(total,n)
            }
            require(total==entries)
            return value
        }
    }
    private const val PAGE_SIZE=16
    private fun ordinal(raw:Any?):Long?=when(raw){
        null,JSONObject.NULL->null
        is Int->raw.toLong()
        is Long->raw
        else->error("Invalid native collection ordinal")
    }
    class VisiblePage internal constructor(val raw:JSONObject,val start:Long?,val next:Long?,val pin:String){
        fun retryable(identity:String):Boolean{
            val rows=raw.getJSONArray("entries")
            return (0 until rows.length()).any{i->
                val row=rows.getJSONObject(i)
                row.getString("identity")==identity&&row.getString("status") in setOf("unavailable","conflict","paused")
            }
        }
    }
    private fun visiblePage(run:String,count:Long,start:Long?,page:JSONObject):VisiblePage{
        require(page.getString("protocol")==PROTOCOL&&page.getString("run")==run&&!page.optBoolean("populationComplete"))
        require(count in 0..4096&&(start==null||start>=0&&start<count))
        val first=(start?:-1L)+1
        val rows=page.getJSONArray("entries")
        require(rows.length().toLong()==minOf(PAGE_SIZE.toLong(),count-first)){"Incomplete native entry page"}
        val seen=HashSet<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            val identity=row.getString("identity")
            require(identity.isNotBlank()&&seen.add(identity)&&ordinal(row.get("ordinal"))==first+i&&
                row.getString("status").isNotBlank()){"Native entry page changed roster"}
        }
        val tail=ordinal(page.get("after"))
        require(tail==(first+rows.length()-1).takeIf{rows.length()>0})
        val complete=page.get("complete") as Boolean
        require(complete==(first+rows.length()==count)){"Native entry cursor changed boundary"}
        val pin=NexusCorpusProtocol.digest(JSONObject().put("start",start?:JSONObject.NULL).put("page",page))
        return VisiblePage(page,start,tail.takeUnless{complete},pin)
    }
    fun reviewedPage(job:JSONObject):VisiblePage{
        require(job.getString("kind")=="collection"&&job.getString("state")=="blocked"&&job.getString("mode")=="advance")
        val receipt=job.getJSONObject("receipt")
        require(receipt.getString("protocol")==PROTOCOL&&receipt.getString("run")==job.getString("job")&&
            receipt.getBoolean("incomplete")&&receipt.getBoolean("enumerated")&&!receipt.getBoolean("approvedSubsetComplete"))
        return visiblePage(job.getString("job"),receipt.getLong("entries"),ordinal(receipt.opt("entryPageStartAfter")),
            receipt.getJSONObject("entryPage"))
    }
    private fun list(scope:Scope,after:Long?,invoke:(JSONObject)->JSONObject):VisiblePage{
        val query=scope.request("list").put("limit",PAGE_SIZE)
        after?.let{query.put("after",it)}
        return visiblePage(scope.run,scope.count.toLong(),after,invoke(query).also(scope::check))
    }
    /** Page discovery is inspection only. No resume, advance, sweep or retry
     * is permitted merely because an owner asked to see the next entries. */
    fun readPage(scope:Scope,after:Long?,invoke:(JSONObject)->JSONObject):VisiblePage{
        fun blocked()=scope.inspect(invoke(scope.request("inspect"))).also{
            require(it.getBoolean("enumerated")&&!it.getBoolean("approvedSubsetComplete")&&it.getString("status")!="cancelled"){
                "This exact retained collection no longer has a reviewable incomplete roster."
            }
        }
        val before=blocked()
        val page=list(scope,after,invoke)
        val current=blocked()
        require(current.getString("status")==before.getString("status")&&
            NexusCorpusProtocol.same(current.getJSONObject("counts"),before.getJSONObject("counts"))){
            "The native Collection changed; reopen its current entries."
        }
        return page
    }

    /** After native canonical admission, retain each exact published K01 in
     * the existing Knowledge index. The cursor is bound to the actual final
     * census; restart on a changed census instead of skipping a new revision.
     * Inspection is read-only and never advances or constructs another file. */
    fun retainPublished(scope:Scope,latest:JSONObject,prior:JSONObject?,hasTime:()->Boolean,
        invoke:(JSONObject)->JSONObject,retain:(JSONObject)->Unit,persist:(JSONObject)->Boolean):NexusNativeContinuation.Outcome{
        val result=scope.inspect(latest)
        if(!result.getBoolean("approvedSubsetComplete"))return NexusNativeContinuation.Outcome(NexusNativeContinuation.End.BOUNDARY,result)
        val revision=result.getString("sweepRevision");val identities=result.getString("approvedResearchIdentities")
        require(NexusCorpusProtocol.sha.matches(revision)&&NexusCorpusProtocol.sha.matches(identities))
        val resumed=prior!=null&&prior.optString("retentionSweepRevision")==revision&&prior.optString("retentionIdentityPin")==identities&&
            !prior.optBoolean("publishedKnowledgeRetained")
        if(resumed)require(scope.inspect(checkNotNull(prior)).getBoolean("approvedSubsetComplete"))
        var after:Long?=if(resumed)ordinal(prior?.opt("retainedAfter"))else null
        var retained=if(resumed)ordinal(prior?.opt("retainedCharacterFiles"))?:0L else 0L
        require(retained>=0&&retained<=(after?:-1L)+1L&&retained<=scope.count&&
            (after?.let{it in 0L until scope.count.toLong()}?:true))
        // The ordinary one-Character job should reopen its exact result,
        // not force the owner to find it again in the complete library.
        // Persist only the immutable file address after successful retention.
        var singleFile=if(resumed&&scope.count==1)prior?.optJSONObject("retainedCharacterFile")?.let(NexusCorpusProtocol::copy) else null
        result.put("publishedKnowledgeRetained",false)
        fun checkpoint():JSONObject{
            result.put("retentionSweepRevision",revision).put("retentionIdentityPin",identities).put("retainedCharacterFiles",retained)
            if(singleFile==null)result.remove("retainedCharacterFile")else result.put("retainedCharacterFile",singleFile)
            if(after==null)result.remove("retainedAfter")else result.put("retainedAfter",after)
            return result
        }
        fun finish(end:NexusNativeContinuation.End)=NexusNativeContinuation.Outcome(end,checkpoint())
        if(!persist(checkpoint()))return finish(NexusNativeContinuation.End.PAUSED)
        while((after?:-1L)+1<scope.count){
            if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
            val page=list(scope,after,invoke)
            val entries=page.raw.getJSONArray("entries")
            for(i in 0 until entries.length()){
                if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
                val item=entries.getJSONObject(i);val identity=item.getString("identity")
                when(item.getString("status")){
                    "associated","unchanged"->{
                        val exact=invoke(scope.request("inspectEntry").put("identity",identity)).also(scope::check)
                        require(exact.getString("identity")==identity&&exact.getBoolean("independentlyAdmitted"))
                        retain(exact);retained++
                        if(scope.count==1){
                            val target=exact.getJSONObject("targetFile")
                            val namespace=target.getString("namespace");val revision=target.getString("revision")
                            val sha=exact.getString("candidateSha256")
                            require(NexusCorpusProtocol.uuid.matches(namespace)&&NexusCorpusProtocol.sha.matches(revision)&&
                                NexusCorpusProtocol.sha.matches(sha)&&target.getString("verifiedCharacterIdentity")==identity)
                            singleFile=JSONObject().put("namespace",namespace).put("revision",revision)
                                .put("sha256",sha).put("identity",identity)
                        }
                    }
                    "retired"->Unit // An actual retired identity has no current associated file to import.
                    else->error("The native final roster changed before Knowledge retention")
                }
                after=ordinal(item.get("ordinal"))
                if(!persist(checkpoint()))return finish(NexusNativeContinuation.End.PAUSED)
            }
        }
        val current=scope.inspect(invoke(scope.request("inspect")))
        require(current.getBoolean("approvedSubsetComplete")&&current.getString("sweepRevision")==revision&&
            current.getString("approvedResearchIdentities")==identities){"Canonical association changed during Knowledge retention"}
        result.put("publishedKnowledgeRetained",true)
        return if(persist(checkpoint()))finish(NexusNativeContinuation.End.BOUNDARY)else finish(NexusNativeContinuation.End.PAUSED)
    }

    fun run(scope:Scope,cancel:Boolean,hasTime:()->Boolean,invoke:(JSONObject)->JSONObject,
            persist:(JSONObject)->Boolean,retryIdentity:String?=null,prior:JSONObject?=null):NexusNativeContinuation.Outcome{
        fun call(op:String,configure:(JSONObject)->Unit={}):JSONObject=
            invoke(scope.request(op).also(configure)).also(scope::check)
        var latest=scope.inspect(call("inspect"))
        // The native frontier is ordered by roster ordinal. A new inspection does
        // not echo this host traversal cursor. Keep it through the very first
        // checkpoint too: a deadline or process death can occur before recover().
        var cursor:Long?=if(!cancel&&latest.getString("status")!="cancelled"&&
            !latest.getBoolean("approvedSubsetComplete")&&prior!=null&&prior.has("recoveryAfter")){
            val previous=scope.inspect(prior)
            checkNotNull(ordinal(previous.get("recoveryAfter"))).also{after->
                require(after in 0L until minOf(previous.getLong("entries"),latest.getLong("entries"))){
                    "Native recovery cursor is outside this exact roster"
                }
            }
        }else null
        fun checkpoint():JSONObject{
            if(cursor==null)latest.remove("recoveryAfter") else latest.put("recoveryAfter",cursor)
            return latest
        }
        fun finish(end:NexusNativeContinuation.End)=NexusNativeContinuation.Outcome(end,checkpoint())
        fun save()=persist(checkpoint())
        if(!save())return finish(NexusNativeContinuation.End.PAUSED)
        if(cancel){
            if(latest.getString("status")!="cancelled")latest=scope.inspect(call("cancel"))
            if(!save())return finish(NexusNativeContinuation.End.PAUSED)
            return finish(if(latest.getString("status")=="cancelled")NexusNativeContinuation.End.CANCELLED else NexusNativeContinuation.End.BOUNDARY)
        }
        if(latest.getString("status")=="cancelled")return finish(NexusNativeContinuation.End.CANCELLED)
        if(latest.getBoolean("approvedSubsetComplete"))return finish(NexusNativeContinuation.End.BOUNDARY)
        if(latest.getString("status")=="paused"){
            latest=scope.inspect(call("resume"))
            if(!save())return finish(NexusNativeContinuation.End.PAUSED)
        }
        if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
        if(retryIdentity!=null){
            // Only an explicit owner-selected identity can request a native
            // retry. Retained grants and native retry limits remain binding.
            val result=call("retry"){it.put("identity",retryIdentity)}
            latest=scope.inspect(call("inspect")).put("lastRetry",result)
            if(!save())return finish(NexusNativeContinuation.End.PAUSED)
        }
        // Recover interrupted native tasks in bounded native pages. The
        // host retains only a traversal cursor, never a second task state.
        if(latest.getJSONObject("counts").optLong("active")>0||latest.getJSONObject("counts").optLong("conflict")>0){
            var recoveredAll=false
            for(page in 0 until 4){
                if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
                val recovery=call("recover"){q->q.put("limit",1);cursor?.let{q.put("after",it)}}
                latest=scope.inspect(call("inspect"))
                if(recovery.getBoolean("complete")){
                    cursor=null;recoveredAll=true
                    if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                    break
                }
                val next=checkNotNull(ordinal(recovery.get("after")))
                require(next in 0L until latest.getLong("entries")&&next>(cursor?:-1L)){"Invalid native collection recovery cursor"}
                cursor=next
                if(!save())return finish(NexusNativeContinuation.End.PAUSED)
            }
            if(!recoveredAll)return finish(NexusNativeContinuation.End.CONTINUE)
        }else cursor=null
        repeat(12){
            if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
            if(!latest.getBoolean("enumerated")){
                val previous=latest.getLong("entries")
                latest=scope.inspect(call("enumerate"))
                require(latest.getLong("entries")>=previous)
                if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                if(!latest.getBoolean("enumerated")&&latest.getLong("entries")==previous)
                    return finish(NexusNativeContinuation.End.WAITING)
            }else{
                val counts=latest.getJSONObject("counts")
                if(counts.optLong("pending")>0||counts.optLong("active")>0){
                    val advanced=call("advance")
                    latest=scope.inspect(call("inspect"))
                    advanced.optString("reason").takeIf{it.isNotBlank()}?.let{latest.put("lastNativeReason",it)}
                    advanced.optString("identity").takeIf{it.isNotBlank()}?.let{latest.put("lastNativeIdentity",it)}
                    if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                    if(!advanced.getBoolean("advanced")){
                        // Preserve the actual blocked entry details, rather
                        // than retry indefinitely when no work is admissible.
                        val remaining=latest.getJSONObject("counts")
                        if(remaining.optLong("active")>0||remaining.optLong("pending")>0)
                            return finish(NexusNativeContinuation.End.WAITING)
                        return finish(NexusNativeContinuation.End.CONTINUE)
                    }
                }else{
                    val sweep=call("sweep")
                    latest=scope.inspect(call("inspect"))
                    sweep.optJSONObject("sweep")?.let{latest.put("sweep",it)}
                    if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                    if(latest.getBoolean("approvedSubsetComplete"))return finish(NexusNativeContinuation.End.BOUNDARY)
                    if(sweep.optString("status")=="maintenance-required"||sweep.optBoolean("maintenanceRequired")){
                        latest.put("incomplete",true).put("lastNativeReason",sweep.optString("reason","Native final sweep did not verify every approved identity"))
                        val page=list(scope,null,invoke)
                        latest.put("entryPage",page.raw)
                        if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                        return finish(NexusNativeContinuation.End.BOUNDARY)
                    }
                    // If the canonical source changed during inspection the
                    // native sweep must re-establish its current census. Do
                    // not interpret a traversed stale sweep as completion.
                    if(sweep.optJSONObject("sweep")?.let{it.optBoolean("traversed")&&!it.optBoolean("current")}==true)
                        return finish(NexusNativeContinuation.End.WAITING)
                }
            }
        }
        return finish(NexusNativeContinuation.End.CONTINUE)
    }
}
