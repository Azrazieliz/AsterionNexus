package com.asterion.nexus

import org.json.JSONObject

/** Full navigation snapshot; never includes session secrets or file bytes. */
internal data class NexusNavigationFrame(
    val section:String,val category:String,val query:String,val cloud:Boolean,
    val account:String,val search:Boolean
){
    fun encode():String=JSONObject().put("section",section).put("category",category)
        .put("query",query).put("cloud",cloud).put("account",account).put("search",search).toString()
    companion object{
        fun resumeDestination(requested:NexusNavigationFrame,saved:NexusNavigationFrame?):NexusNavigationFrame=
            saved?.takeIf{destination(it.section)==destination(requested.section)}?:requested

        fun destination(section:String):String=when{
            section.startsWith("Astra:")->"Astra"
            section in setOf("Activity","Organize","Intelligence","Taxonomy","Review","Review:files","Asterion Bridges")->"Organising"
            section in setOf("Modules","Search","Suggestions","Transfers","Creators","Indexed sources")||
                section.startsWith("Indexed sources:")||section.startsWith("Acquire:")->"Downloading"
            section.startsWith("Core:")->if(section.substringAfter(":") in setOf("LibraryBrowser","FolderBrowser","Search","AdvancedSearch","SemanticSearch","CharacterPage","SeriesPage","ImageViewer","Collections"))"Library" else "Organising"
            else->"Library"
        }

        /** Aggregate scope remains aggregate; an explicit account must follow the selected real folder. */
        fun folderAccount(current:String,target:String):String=if(current.isEmpty())current else target

        fun encodeTrail(frames:List<NexusNavigationFrame>):String=
            org.json.JSONArray(frames.takeLast(40).map{it.encode()}).toString()
        fun decodeTrail(raw:String):List<NexusNavigationFrame> = runCatching{
            val rows=org.json.JSONArray(raw)
            ((rows.length()-40).coerceAtLeast(0) until rows.length()).mapNotNull{decode(rows.optString(it))}
        }.getOrDefault(emptyList())
        fun decode(raw:String):NexusNavigationFrame?=runCatching{
            val row=JSONObject(raw)
            NexusNavigationFrame(row.getString("section"),row.optString("category","All"),
                row.optString("query",""),row.optBoolean("cloud",true),row.optString("account",""),row.optBoolean("search",false))
        }.getOrNull()
    }
}
