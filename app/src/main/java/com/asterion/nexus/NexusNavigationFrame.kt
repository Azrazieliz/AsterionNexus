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

        /** Explicit shortcuts choose a screen. Only a destination switch resumes
         * its inner screen. Folders keeps Library's scope, not an old query. */
        fun explicitRoute(previous:NexusNavigationFrame,route:String,saved:NexusNavigationFrame?):NexusNavigationFrame{
            if(route=="Library"){
                val scope=saved?.takeIf{it.cloud&&destination(it.section)=="Library"}?:previous
                return scope.copy(section="Library",query="",search=false)
            }
            return saved?.takeIf{it.section==route}?:previous.copy(section=route,query="",search=false)
        }

        // Do not mark the last top-level choice as the currently visible screen.
        fun libraryChoice(section:String):String?=when(section){
            "Home"->"Home"
            "Library","CoreGallery"->"Folders"
            else->null
        }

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
