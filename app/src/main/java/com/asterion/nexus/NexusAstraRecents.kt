package com.asterion.nexus

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Host navigation evidence only. Native files and their revisions remain the authority. */
internal object NexusAstraRecents {
    data class Entry(val uri:Uri,val specialist:String,val mode:String,val project:String,
                     val namespace:String,val profile:String,val revision:String,val opened:Long)
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_astra_workspaces",Context.MODE_PRIVATE)
    private val specialists=setOf("Art","Sound","Writer","Foundry")
    internal fun workspaceKey(specialist:String,mode:String,project:String)="$specialist:$mode:$project"
    internal fun validProfile(specialist:String,mode:String,profile:String)=specialist in specialists&&
        NexusAstraProfiles.modes(specialist).any{it.id==mode&&it.profile==profile}
    internal fun validRevision(value:String?)=value!=null&&value.matches(Regex("[a-f0-9]{64}"))
    fun read(c:Context):List<Entry> = runCatching{
        val rows=JSONArray(prefs(c).getString("opened","[]"))
        (0 until rows.length()).mapNotNull{index->runCatching{
            val r=rows.getJSONObject(index)
            Entry(Uri.parse(r.getString("uri")),r.getString("specialist"),r.getString("mode"),r.getString("project"),
                r.getString("namespace"),r.getString("profile"),r.getString("revision"),r.getLong("opened"))
                .also{require(it.uri.scheme=="content"&&validRevision(it.revision)&&validProfile(it.specialist,it.mode,it.profile))}
        }.getOrNull()}.sortedByDescending{it.opened}.take(8)
    }.getOrDefault(emptyList())
    @Synchronized fun record(c:Context,uri:Uri,specialist:String,mode:String,project:String,inspection:JSONObject){
        val entry=Entry(uri,specialist,mode,project,inspection.getString("namespace"),inspection.getString("profile"),
            inspection.getString("revision"),System.currentTimeMillis())
        require(uri.scheme=="content"&&validRevision(entry.revision)&&validProfile(specialist,mode,entry.profile))
        val rows=(listOf(entry)+read(c).filterNot{it.uri==uri&&it.project==project&&it.mode==mode&&it.specialist==specialist}).take(8)
        val json=JSONArray(rows.map{r->JSONObject().put("uri",r.uri.toString()).put("specialist",r.specialist)
            .put("mode",r.mode).put("project",r.project).put("namespace",r.namespace).put("profile",r.profile)
            .put("revision",r.revision).put("opened",r.opened)})
        val settings=prefs(c);val workspace=workspaceKey(specialist,mode,project)
        val edit=settings.edit().putString("opened",json.toString())
        if(settings.getString("file:$workspace",null)==uri.toString())edit.putString("revision:$workspace",entry.revision)
        edit.apply()
    }
    fun activate(c:Context,entry:Entry){
        require(entry in read(c)){"The retained workspace changed"}
        NexusRetainedRead.retain(c,entry.uri)
        val workspace=workspaceKey(entry.specialist,entry.mode,entry.project)
        prefs(c).edit().putString("mode:"+entry.specialist,entry.mode).putString("project",entry.project)
            .putString("file:$workspace",entry.uri.toString()).putString("revision:$workspace",entry.revision)
            .putString("restoreSpecialist",entry.specialist).putString("restoreMode",entry.mode)
            .putString("restoreProject",entry.project).putString("restoreFile",entry.uri.toString()).apply()
    }
}
