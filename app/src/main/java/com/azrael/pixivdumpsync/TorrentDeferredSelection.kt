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

    /** The verified descriptor's actual member roster, not its historical
     * count, binds an upgrade. Zero-byte/unknown members are not silently
     * removed: a damaged or unsupported selection stays unresolved. */
    fun retainedOrdinals(raw:String,sizes:List<Long>):List<Int>?{
        if(raw.isBlank())return null
        val selected=ArrayList<Int>()
        var last=-1
        for(token in raw.split(',')){
            val index=token.toIntOrNull()?:return null
            if(token!=index.toString()||index<=last||index !in sizes.indices||sizes[index]<=0L)return null
            selected.add(index);last=index
        }
        return selected.takeIf{it.isNotEmpty()}
    }

    /** Cold starts must also account for slots that cannot run. Silently
     * dropping those from the in-memory queue leaves ADD permanently blocked.
     * Retire only the wait marker, never the owner's selection or tombstone. */
    data class Recovery(val ready:List<String>,val damaged:List<String>,val inactive:List<String>)
    fun recovery(values:Map<String,*>):Recovery {
        val ready=mutableListOf<String>()
        val damaged=mutableListOf<String>()
        val inactive=mutableListOf<String>()
        for((key,flag) in values){
            if(!key.startsWith("job_deferred_")||flag==false)continue
            val id=key.removePrefix("job_deferred_")
            if(!jobId.matches(id))continue
            when{
                (values["job_paused_$id"]?:false)!=false ||
                    (values["job_cancelled_$id"]?:false)!=false -> inactive.add(id)
                read(id,values,deferred=true)!=null -> ready.add(id)
                else -> damaged.add(id)
            }
        }
        return Recovery(ready.sorted(),damaged.sorted(),inactive.sorted())
    }
    fun recover(values:Map<String,*>):List<String> = recovery(values).ready
}
