package com.asterion.nexus

internal object NexusInventoryRefreshPolicy {
    enum class Action{WAIT,RETRY,PROMOTE,REPLACE}
    fun action(state:String,error:String):Action=when(state){
        "PENDING","SCANNING"->Action.WAIT
        "READY"->Action.PROMOTE
        "FAILED"->if(error in setOf("UNAVAILABLE","RESOURCE"))Action.RETRY else Action.REPLACE
        else->Action.REPLACE
    }
}
