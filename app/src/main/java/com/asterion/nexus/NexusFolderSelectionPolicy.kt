package com.asterion.nexus

/** Selection references the observed location and version, never its position.
 * A partial page or failed refresh cannot prove that a selected entry is absent. */
internal object NexusFolderSelectionPolicy {
    fun retain(selected:List<String>,loaded:List<String>,complete:Boolean):List<String>{
        if(!complete)return selected
        val available=loaded.toHashSet()
        return selected.filter{it in available}
    }
}
