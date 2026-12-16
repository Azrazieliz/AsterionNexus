package com.asterion.nexus

/** Mirrors the 100-entry provider metadata boundary, not the local
 * presentation window. Never admit a pending page or one for another cursor. */
internal object NexusDevicePaging{
    const val CLOUD_PAGE=100
    fun ready(offset:Int,number:Int,size:Int,ready:Boolean,loading:Boolean):Boolean{
        require(offset>=0&&offset%CLOUD_PAGE==0)
        check(number==offset/CLOUD_PAGE+1&&size==CLOUD_PAGE){"Provider returned the wrong directory page."}
        return ready&&!loading
    }
}
