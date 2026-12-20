package com.asterion.nexus

/** Owns one search read for one account. A callback is consumed once and
 * an offset can only continue the committed catalogue snapshot it came from. */
internal class NexusCloudSearchPageFence(private val account:String) {
    data class Snapshot(val generation:Int,val revision:Long)
    data class Ticket(val token:Int,val offset:Int,val snapshot:Snapshot?) {
        fun acceptsSnapshot(current:Snapshot):Boolean = current.generation>=0&&current.revision>=0&&
            (offset==0||snapshot==current&&current.generation>0)
    }
    private var latest:Ticket?=null
    private var pending:Ticket?=null
    private var failed:Ticket?=null

    /** The first continuation already pins a frontier. Keep that pin after
     * it returns or fails, until the owner updates/restarts this query. */
    val hasContinuation get()=(latest?.offset?:0)>0

    fun begin(token:Int,offset:Int,snapshot:Snapshot):Ticket {
        require(offset>=0)
        return Ticket(token,offset,snapshot.takeIf{offset>0}).also{latest=it;pending=it;failed=null}
    }
    fun receive(scope:String,token:Int,offset:Int):Ticket? {
        val ticket=pending?:return null
        if(scope!=account||ticket.token!=token||ticket.offset!=offset)return null
        pending=null
        return ticket
    }
    fun fail(ticket:Ticket){if(latest===ticket&&pending==null)failed=ticket}
    fun retryOffset(snapshot:Snapshot):Int?=failed?.takeIf{it.offset==0||it.acceptsSnapshot(snapshot)}?.offset
    fun clear(){latest=null;pending=null;failed=null}
}
