package com.asterion.nexus

import android.content.Context
import android.content.SharedPreferences
import com.openlocal.office.core.FgFilenameSearch
import org.json.JSONArray
import org.json.JSONObject
import java.util.TreeSet
import java.util.UUID

/** Same editor store and ordered keys as automatic admission. Clips are NOT
 * an input manifest: the owner can split, reorder or remove any original. */
internal object NexusTimelineHistory {
    const val STORE="nexus-video-drafts"
    private const val HEADER="timeline:"
    private const val SOURCES="source_order_v1"
    private const val CHANGED="This timeline changed. Reopen it from Saved timelines."
    private const val MISSING="A saved video copy changed or is unavailable. Restore that copy or select the originals again."
    private const val LIMIT=24

    data class Original(val sha:String,val location:Long,val witness:String,val remote:String){
        init{
            require(NexusAssemblyRequest.HEX.matches(sha) && location>0 && NexusAssemblyRequest.HEX.matches(witness))
            require(remote.isEmpty() || NexusAssemblyRequest.HEX.matches(remote))
        }
        fun live(registry:NexusRegistry):NexusRegistry.Item{
            val item=registry.findLocation(location,sha)?:error(MISSING)
            check(item.mime.startsWith("video/") && capture(registry,item)==this){MISSING}
            if(remote.isEmpty())check(registry.localPresent(item) && !registry.isPublicationStaging(sha)){MISSING}
            return item
        }
        companion object{
            fun capture(registry:NexusRegistry,item:NexusRegistry.Item):Original{
                val remote=if(item.sourceKind!="cloud-verified")"" else {
                    val row=registry.exactVerifiedCloudLocation(item)?:error(MISSING)
                    // No account, provider path or document URI in the saved project.
                    NexusOriginalStore.sourceKey("${row.account}:${row.fsId}:${row.length}:${row.md5}:${row.path}")
                }
                return Original(item.sha256,item.locationId,NexusOriginalStore.sourceKey(item.registeredSelectionKey()),remote)
            }
        }
    }

    data class Selection(val automatic:Boolean,val originals:List<Original>){
        init{
            require(originals.size in 1..100 && originals.distinctBy{it.location}.size==originals.size &&
                originals.distinctBy{it.sha}.size==originals.size)
        }
        val key=NexusTimelineDrafts.key(originals.map{it.sha},automatic)
        fun encode()=JSONObject().put("automatic",automatic).put("items",JSONArray(originals.map{
            JSONObject().put("sha",it.sha).put("location",it.location).put("witness",it.witness).put("remote",it.remote)
        }))
        companion object{
            fun read(key:String,body:JSONObject):Selection?{
                if(!body.has(SOURCES))return null
                val saved=body.getJSONObject(SOURCES)
                val array=saved.getJSONArray("items")
                require(array.length() in 1..100)
                return Selection(saved.getBoolean("automatic"),List(array.length()){i->
                    val item=array.getJSONObject(i)
                    Original(item.getString("sha"),item.getLong("location"),item.getString("witness"),item.getString("remote"))
                }).also{require(it.key==key)}
            }
        }
    }

    data class Header(val key:String,val revision:String,val whenMs:Long,val title:String,
                      val automatic:Boolean,val originals:Int,val clips:Int,val cloud:Int){
        init{
            require(NexusAssemblyRequest.HEX.matches(key) && UUID.fromString(revision).toString()==revision)
            require(whenMs>0 && title.length<=151 && originals in 1..100 && clips in 1..300 && cloud in 0..originals)
        }
        val cursor=whenMs.toString().padStart(19,'0')+":"+key
        fun encode():String=JSONObject().put("revision",revision).put("time",whenMs).put("title",title)
            .put("automatic",automatic).put("originals",originals).put("clips",clips).put("cloud",cloud).toString()
        companion object{
            fun from(selection:Selection,body:JSONObject):Header{
                val title=body.getString("title").take(151).dropLastWhile{it.isHighSurrogate()}.trim()
                    .ifBlank{"Untitled timeline"}
                return Header(selection.key,body.getString("saved_revision"),body.getLong("saved_time"),title,
                    selection.automatic,selection.originals.size,body.getJSONArray("clips").length(),
                    selection.originals.count{it.remote.isNotEmpty()})
            }
            fun decode(key:String,raw:String):Header{
                require(raw.length<=2048)
                val row=JSONObject(raw)
                return Header(key,row.getString("revision"),row.getLong("time"),row.getString("title"),
                    row.getBoolean("automatic"),row.getInt("originals"),row.getInt("clips"),row.getInt("cloud"))
            }
        }
    }

    data class Page(val rows:List<Header>,val newer:Boolean,val older:Boolean,val legacy:Boolean)
    /** Only parse bounded summaries. SharedPreferences.all is a shallow
     * snapshot of the existing map, not a second parse of all saved cuts. */
    fun page(all:Map<String,*>,query:String,anchor:String,newer:Boolean):Page{
        val search=FgFilenameSearch.Prepared(query)
        val rows=TreeSet(compareByDescending<Header>{it.cursor})
        var legacy=false
        var hasOlder=false
        var hasNewer=false
        for((key,value) in all){
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            if(!NexusAssemblyRequest.HEX.matches(key) || value !is String)continue
            val raw=all[HEADER+key]
            if(raw !is String){legacy=true;continue}
            val row=try{Header.decode(key,raw)}catch(_:Exception){legacy=true;continue}
            if(search.rank(row.title)<0)continue
            if(anchor.isNotEmpty() && (if(newer)row.cursor<=anchor else row.cursor>=anchor)){
                if(newer)hasOlder=true else hasNewer=true
                continue
            }
            rows.add(row)
            if(rows.size>LIMIT){
                if(newer){rows.pollFirst();hasNewer=true}else{rows.pollLast();hasOlder=true}
            }
        }
        return Page(rows.toList(),hasNewer,hasOlder,legacy)
    }

    fun preferences(context:Context):SharedPreferences=context.getSharedPreferences(STORE,Context.MODE_PRIVATE)
    enum class Write { SAVED, CONFLICT, FAILED }
    class Session(private val store:SharedPreferences,val key:String){
        var expected:String?=store.getString(key,null)
            private set
        var lastRevision:String?=null
            private set
        fun current()=store.getString(key,null)==expected
        fun replace(selection:Selection,draft:JSONObject,synchronous:Boolean):Write=synchronized(NexusTimelineHistory){
            require(selection.key==key)
            if(!current())return@synchronized Write.CONFLICT
            draft.put(SOURCES,selection.encode()).put("saved_time",System.currentTimeMillis())
                .put("saved_revision",UUID.randomUUID().toString())
            val raw=draft.toString()
            val header=Header.from(selection,draft)
            val editor=store.edit().putString(key,raw).putString(HEADER+key,header.encode())
            val ok=if(synchronous)editor.commit() else{editor.apply();true}
            // Android can publish a failed commit to process memory before the disk error.
            if(store.getString(key,null)==raw){expected=raw;lastRevision=header.revision}
            if(ok && expected==raw)Write.SAVED else Write.FAILED
        }
    }

    data class Reopen(val selection:Selection,val session:Session)
    /** Only history re-entry uses this. Never reconstruct a missing order
     * from surviving clips, infer locations by SHA, or scan for alternatives. */
    fun reopen(context:Context,key:String,revision:String):Reopen{
        require(NexusAssemblyRequest.HEX.matches(key))
        val store=preferences(context)
        val session=Session(store,key)
        val body=JSONObject(session.expected?:error(CHANGED))
        val selection=Selection.read(key,body)?:error(CHANGED)
        val header=Header.decode(key,store.getString(HEADER+key,null)?:error(CHANGED))
        check(header==Header.from(selection,body) && header.revision==revision && session.current()){CHANGED}
        val registry=NexusRegistry(context)
        for(original in selection.originals){
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            original.live(registry)
        }
        check(session.current()){CHANGED}
        return Reopen(selection,session)
    }
}
