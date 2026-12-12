package com.azrael.pixivdumpsync

/** Strict recovery of already owner-selected, explicitly deferred torrents.
 * No source discovery, no manifest re-download and no selection guessing.
 */
internal object TorrentDeferredSelection {
    private val jobId=Regex("[a-f0-9]{24}")
    private val allowed=setOf("Games","Books","Videos","Assets")
    data class Selection(val folder:String,val indices:String)

    /** The in-memory wait list is only an ordering hint. A consumed slot
     * is not authority to start a second worker after an explicit Resume.
     * Explicit resumes also need the exact owner-selected destination. */
    fun read(id:String,values:Map<String,*>,deferred:Boolean):Selection? {
        if(!jobId.matches(id))return null
        if((values["job_cancelled_$id"]?:false)!=false)return null
        if(deferred && (values["job_deferred_$id"]!=true ||
                (values["job_paused_$id"]?:false)!=false))return null
        val folder=values["job_folder_$id"] as? String ?:return null
        val raw=values["job_indices_$id"] as? String ?:return null
        if(folder !in allowed || raw.length !in 1..130_000)return null
        // Match the chooser's canonical ascending, unique manifest indices.
        var last=-1
        for(token in raw.split(',')){
            val index=token.toIntOrNull()?:return null
            if(index<=last || index>=20_000 || token!=index.toString())return null
            last=index
        }
        return Selection(folder,raw)
    }

    fun recover(values:Map<String,*>):List<String> =
        values.keys.asSequence().filter{it.startsWith("job_deferred_")}
            .map{it.removePrefix("job_deferred_")}
            .filter{read(it,values,deferred=true)!=null}
            .sorted().toList()
}
