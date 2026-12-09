package com.asterion.nexus

internal object NexusInventoryRefreshPolicy {
    enum class Action{WAIT,RETRY,PROMOTE,REPLACE}
    enum class Mode{RETAINED,FULL,DEVICE,DIRECTORY,CATALOGUE}
    // Pre-mode C140 pending records are retained-only, never full traversal.
    fun mode(value:String)=if(value.isBlank())Mode.RETAINED else Mode.valueOf(value)
    fun cloudCaptureMode(complete:Boolean,current:Boolean,advanced:Boolean):Mode?=
        if(!complete||current)null else if(advanced)Mode.RETAINED else Mode.CATALOGUE
    fun dispatchFailure(code:String):Action=if(code in setOf("RESOURCE","UNAVAILABLE"))Action.RETRY else Action.REPLACE
    fun matchesDeviceSelection(mode:Mode,target:String,folder:String?)=
        if(folder==null)mode==Mode.FULL else mode==Mode.DEVICE&&target==folder
    fun automaticReplacementAllowed(mode:Mode,cloudManaged:Boolean,registryManaged:Boolean):Boolean=
        mode==Mode.DIRECTORY||(cloudManaged&&mode in setOf(Mode.RETAINED,Mode.CATALOGUE))||
            (registryManaged&&mode==Mode.RETAINED)
    fun initialRequestNeedsReplacement(state:String,error:String)=action(state,error)==Action.REPLACE
    fun action(state:String,error:String):Action=when(state){
        "PENDING","SCANNING"->Action.WAIT
        "READY"->Action.PROMOTE
        "FAILED"->if(error in setOf("UNAVAILABLE","RESOURCE"))Action.RETRY else Action.REPLACE
        else->Action.REPLACE
    }
}
