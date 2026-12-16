package com.asterion.nexus

/** Match all the visible facts of an observed file. An opaque document ID
 * can survive a rename or a change of kind. Without size and modification
 * time there is no stable revision to carry into a different observation. */
internal object NexusDeviceChoice {
    private const val STABLE="device-choice:2:"
    private const val OBSERVATION="device-view:2:"
    fun key(uri:String,name:String,mime:String,size:Long,modified:Long):String {
        if(size<=0||modified<=0)return OBSERVATION+java.util.UUID.randomUUID()
        val record="$size:$modified:"+uri.length+":"+uri+name.length+":"+name+mime.length+":"+mime
        return STABLE+NexusOriginalStore.sourceKey(record)
    }
    fun recoverable(key:String)=key.startsWith(STABLE)
}
