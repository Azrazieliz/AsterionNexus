package com.asterion.nexus

/** Selection references the observed location and version, never its position.
 * A partial page or failed refresh cannot prove that a selected entry is absent. */
internal object NexusFolderSelectionPolicy {
    fun retain(selected:List<String>,loaded:Collection<String>,complete:Boolean):List<String>{
        if(!complete)return selected
        val available=loaded.toHashSet()
        return selected.filter{it in available}
    }
    /** Index pages once, keeping the first exact observation as before.
     * Mutating the selected keys does not rescan or copy either page list. */
    fun <T:Any> index(folders:List<T>,files:List<T>,key:(T)->String):Map<String,T>{
        val byVersion=LinkedHashMap<String,T>()
        for(item in folders)byVersion.putIfAbsent(key(item),item)
        for(item in files)byVersion.putIfAbsent(key(item),item)
        return byVersion
    }
}
