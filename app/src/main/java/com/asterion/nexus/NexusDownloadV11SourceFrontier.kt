package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Source
import org.json.JSONObject
import java.security.MessageDigest

/** Discovery positions are evidence about a particular persistent source
 * configuration, not merely its stable database key. */
internal object NexusDownloadV11SourceFrontier {
    fun registered(source:Source)=!runCatching{JSONObject(source.metadata).optBoolean("transient")}.getOrDefault(false)
    fun historyBinding(source:Source)=MessageDigest.getInstance("SHA-256")
        .digest((source.id+"\nHISTORY\n").toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    fun sameDiscovery(left:Source,right:Source):Boolean{
        // Newly established owner registration authority changes future
        // access eligibility, not already observed catalogue pagination.
        // Old removed entries are not re-enabled by this comparison.
        fun discovery(source:Source)=source.copy(title="",enabled=true,metadata=runCatching{
            NexusDownloadV11WebsitePolicy.discoveryMetadata(JSONObject(source.metadata)).apply{remove("ownerRegistered")}.toString()
        }.getOrDefault(source.metadata))
        return discovery(left)==discovery(right)
    }
    fun current(captured:Source,stored:Source?)=stored!=null&&stored.enabled&&
        captured.enabled&&sameDiscovery(captured,stored)

    /** Only an append to the exact existing section roster can reuse old
     * section proofs. Any method, URL, primary section or other configuration
     * edit requires a new discovery pass. Old aggregate terminal cursors
     * without per-section evidence are not reconstructed. */
    fun appendedSections(previous:Source,next:Source):Boolean{
        if(!registered(previous)||!registered(next))return false
        val a=JSONObject(previous.metadata);val b=JSONObject(next.metadata)
        fun roster(meta:JSONObject,source:Source):List<String>{
            val rows=meta.optJSONArray("entryUrls")
            return (listOf(meta.optString("entryUrl").ifBlank{source.url})+
                (0 until (rows?.length()?:0)).map{rows!!.getString(it)}).distinct()
        }
        val old=roster(a,previous);val updated=roster(b,next)
        a.remove("entryUrls");b.remove("entryUrls")
        return updated.size>old.size&&updated.take(old.size)==old&&
            sameDiscovery(previous.copy(metadata=a.toString()),next.copy(metadata=b.toString()))
    }

    fun retainedHistory(previous:Source,next:Source,cursor:String?,complete:Boolean):String?{
        if(cursor==null||!appendedSections(previous,next))return null
        val state=runCatching{JSONObject(cursor)}.getOrNull()?:return null
        if(state.optString("schema")=="nexus-web-sections/1"){
            // A wrapper explicitly records each completed section. The next
            // pass checks the binding and skips only exact section URLs.
            return cursor.takeIf{state.optJSONObject("sections")!=null&&state.optString("binding")==historyBinding(previous)}
        }
        // A pre-wrapper partial cursor is usable only for the sole original
        // section, never as evidence of completed history.
        if(previous.module=="Torrents"||previous.method !in setOf("adaptive","web","gallery","video","legacy-gallery"))return null
        val metadata=JSONObject(previous.metadata)
        val primary=metadata.optString("entryUrl").ifBlank{previous.url}
        val rows=metadata.optJSONArray("entryUrls")
        val single=(0 until (rows?.length()?:0)).all{rows!!.getString(it)==primary}
        return cursor.takeIf{!complete&&single&&state.optString("binding").isNotBlank()}
    }
}
