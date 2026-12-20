package com.asterion.nexus

/** Selection references the observed location and version, never its position.
 * A partial page or failed refresh cannot prove that a selected entry is absent. */
internal object NexusFolderSelectionPolicy {
    enum class RowTap { IGNORE, TOGGLE, OPEN_FOLDER, OPEN_FILE }

    // A disk-backed selection temporarily has no keys. This is not the
    // browsing state and cannot authorize leaving the physical folder.
    fun rowTap(restoring:Boolean,hasSelection:Boolean,current:Boolean,folder:Boolean):RowTap=when{
        restoring||!current->RowTap.IGNORE
        hasSelection->RowTap.TOGGLE
        folder->RowTap.OPEN_FOLDER
        else->RowTap.OPEN_FILE
    }

    fun retain(selected:List<String>,loaded:Collection<String>,complete:Boolean):List<String>{
        if(!complete||selected.isEmpty())return selected
        val available=if(loaded is Set<*>)loaded else loaded.toHashSet()
        return selected.filter{it in available}
    }
    /** Saved-state Bundle space is shared with the rest of the Activity.
     * This only chooses its metadata encoding, never an operation size. */
    fun fitsParcel(selected:List<String>):Boolean{
        var bytes=32L
        for(value in selected){
            bytes+=16L+value.length.toLong()*2L
            // Six prior cloud folders, six device folders and registered
            // originals may all share this Activity's saved-state parcel.
            if(bytes>8L*1024L)return false
        }
        return true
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


/** Same-process Activity recreation can keep the existing immutable vector
 * without putting it in Binder. Process loss never reconstructs selection
 * from a different folder, provider scope or ordering. */
internal class NexusFolderSelectionMemory:androidx.lifecycle.ViewModel(){
    private val retained=LinkedHashMap<String,Pair<String,List<String>>>(4,.75f,true)
    fun keep(token:String,scope:String,keys:List<String>){
        retained[token]=scope to keys
        while(retained.size>4)retained.remove(retained.keys.first())
    }
    fun recover(token:String,scope:String)=retained[token]?.takeIf{it.first==scope}?.second
    fun discard(token:String){retained.remove(token)}
}
