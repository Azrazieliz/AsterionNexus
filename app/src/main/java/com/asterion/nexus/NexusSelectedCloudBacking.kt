package com.asterion.nexus

/** The selected Library row and its surviving cloud receipt are distinct
 * from a legacy content address. Equal bytes do not grant another object. */
internal object NexusSelectedCloudBacking {
    data class Witness(val account:String,val objectId:Long,val path:String,
                       val bytes:Long,val sha:String,val providerChecksum:String)

    fun <T> recorded(cloudRow:Boolean,registered:()->T?,eviction:()->T?):T? =
        if(cloudRow)registered() else eviction()
}
