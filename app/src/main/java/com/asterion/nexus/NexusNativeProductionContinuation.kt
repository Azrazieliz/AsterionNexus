package com.asterion.nexus

import org.json.JSONObject
import java.io.IOException

/** Host scheduling of existing authenticated derivative tasks. Neither the
 * task specification nor native stage implementation is replicated here. */
internal object NexusNativeProductionContinuation {
    private val active=setOf("running","pause_requested","cancel_requested","invalidate_requested")
    private val terminal=setOf("completed","failed","cancelled","invalidated")
    data class State(val id:String,val spec:String,val status:String,val stage:Long,val checkpoint:String)
    fun requireIdentity(id:String,spec:String){
        require(id.matches(Regex("[A-Za-z0-9_-]{1,160}"))&&spec.matches(Regex("[0-9a-f]{64}"))){"Invalid native task identity"}
    }
    fun state(report:JSONObject):State{
        require(report.getString("protocol")=="asterion.action-task/1"&&!report.getBoolean("canonicalPublication"))
        val row=report.getJSONObject("task")
        val value=State(row.getString("id"),row.getString("spec"),row.getString("status"),row.getLong("stage"),row.getString("checkpoint"))
        requireIdentity(value.id,value.spec)
        require(value.status in active+terminal+setOf("queued","paused")&&value.stage>=0&&value.checkpoint.matches(Regex("[0-9a-f]{64}"))){"Invalid native task state"}
        return value
    }
    fun run(id:String,spec:String,cancel:Boolean,hasTime:()->Boolean,invoke:(String)->JSONObject,
            persist:(JSONObject)->Boolean):NexusNativeContinuation.Outcome{
        requireIdentity(id,spec)
        var report=invoke("state")
        var observed=state(report)
        fun check(value:State){require(value.id==id&&value.spec==spec){"Native task specification changed"}}
        check(observed)
        fun result(end:NexusNativeContinuation.End)=NexusNativeContinuation.Outcome(end,report)
        fun inspect(operation:String):Boolean{
            val next=invoke(operation)
            val actual=state(next);check(actual)
            require(actual.stage>=observed.stage){"Native production checkpoint regressed"}
            if(actual.stage==observed.stage)require(actual.checkpoint==observed.checkpoint){"Native task checkpoint changed without advancing"}
            report=next;observed=actual
            return persist(next)
        }
        fun terminalResult()=result(if(observed.status=="cancelled")NexusNativeContinuation.End.CANCELLED else NexusNativeContinuation.End.BOUNDARY)
        if(!persist(report))return result(NexusNativeContinuation.End.PAUSED)
        if(observed.status in terminal)return terminalResult()
        // The native runtime alone may recover a lease proven absent.
        if(observed.status in active){
            if(!inspect("recover"))return result(NexusNativeContinuation.End.PAUSED)
        }
        if(observed.status in terminal)return terminalResult()
        if(cancel){
            if(!inspect("cancel"))return result(NexusNativeContinuation.End.PAUSED)
            return if(observed.status in terminal)terminalResult() else result(NexusNativeContinuation.End.WAITING)
        }
        if(observed.status in active)return result(NexusNativeContinuation.End.WAITING)
        if(observed.status=="paused"){
            if(!inspect("resume"))return result(NexusNativeContinuation.End.PAUSED)
        }
        repeat(16){
            if(observed.status in terminal)return terminalResult()
            if(observed.status=="paused")throw IOException("Native production paused at a durable checkpoint; inspect it before explicitly resuming.")
            if(observed.status in active)return result(NexusNativeContinuation.End.WAITING)
            require(observed.status=="queued")
            if(!hasTime())return result(NexusNativeContinuation.End.CONTINUE)
            val previous=observed
            invoke("run")
            // A returned run receipt is not a completion claim. Reopen
            // actual durable state and check the same immutable specification.
            if(!inspect("state"))return result(NexusNativeContinuation.End.PAUSED)
            if(observed.status=="queued"&&observed.stage==previous.stage)return result(NexusNativeContinuation.End.WAITING)
        }
        return if(observed.status in terminal)terminalResult() else result(NexusNativeContinuation.End.CONTINUE)
    }
}
