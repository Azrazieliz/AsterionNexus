package com.asterion.nexus

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Main-thread lifetime of a Library open request, including the second
 * asynchronous step where the existing player stores its queue. A resumed
 * Activity isn't sufficient: it may be back on Home after another viewer,
 * or already showing a different destination or an incoming share.
 */
internal class NexusHomeHandoff {
    private var current:Any?=null
    private var preparation:Job?=null
    fun begin():Any{
        cancel()
        return Any().also{current=it}
    }
    /** Stop an obsolete playlist scan, but keep the ticket live through
     * the existing player's later asynchronous persistence callback. */
    fun prepare(scope:CoroutineScope,block:suspend (Any)->Unit){
        val ticket=begin()
        val task=scope.launch(start=CoroutineStart.LAZY){
            try{block(ticket)}finally{if(accepts(ticket))preparation=null}
        }
        preparation=task
        task.start()
    }
    fun cancel(){
        current=null
        val task=preparation
        preparation=null
        task?.cancel()
    }
    fun accepts(ticket:Any):Boolean=current===ticket
}
