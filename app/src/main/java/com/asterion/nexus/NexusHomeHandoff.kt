package com.asterion.nexus

/**
 * Main-thread lifetime of a Home open request, including the second
 * asynchronous step where the existing player stores its queue. A resumed
 * Activity isn't sufficient: it may be back on Home after another viewer,
 * or already showing a different destination or an incoming share.
 */
internal class NexusHomeHandoff {
    private var current:Any?=null
    fun begin():Any=Any().also{current=it}
    fun cancel(){current=null}
    fun accepts(ticket:Any):Boolean=current===ticket
}
