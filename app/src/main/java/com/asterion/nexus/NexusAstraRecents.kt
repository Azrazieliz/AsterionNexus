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
    fun read(c:Context):List<Entry> = runCatching{
        val rows=JSONArray(prefs(c).getString("opened","[]"))
        (0 until rows.length()).mapNotNull{index->runCatching{
            val r=rows.getJSONObject(index)
            Entry(Uri.parse(r.getString("uri")),r.getString("specialist"),r.getString("mode"),r.getString("project"),
                r.getString("namespace"),r.getString("profile"),r.getString("revision"),r.getLong("opened"))
                .also{require(it.uri.scheme=="content"&&it.revision.matches(Regex("[a-f0-9]{64}"))&&
                    NexusAstraProfiles.modes(it.specialist).any{mode->mode.id==it.mode&&mode.profile==it.profile})}
        }.getOrNull()}.sortedByDescending{it.opened}.take(8)
    }.getOrDefault(emptyList())
    @Synchronized fun record(c:Context,uri:Uri,specialist:String,mode:String,project:String,inspection:JSONObject){
        val entry=Entry(uri,specialist,mode,project,inspection.getString("namespace"),inspection.getString("profile"),
            inspection.getString("revision"),System.currentTimeMillis())
        require(uri.scheme=="content"&&entry.revision.matches(Regex("[a-f0-9]{64}")))
        val rows=(listOf(entry)+read(c).filterNot{it.uri==uri&&it.project==project&&it.mode==mode}).take(8)
        val json=JSONArray(rows.map{r->JSONObject().put("uri",r.uri.toString()).put("specialist",r.specialist)
            .put("mode",r.mode).put("project",r.project).put("namespace",r.namespace).put("profile",r.profile)
            .put("revision",r.revision).put("opened",r.opened)})
        prefs(c).edit().putString("opened",json.toString()).apply()
    }
    fun activate(c:Context,entry:Entry){
        require(entry in read(c)){"The retained workspace changed"}
        prefs(c).edit().putString("mode:"+entry.specialist,entry.mode).putString("project",entry.project)
            .putString("file:${entry.specialist}:${entry.mode}:${entry.project}",entry.uri.toString())
            .putString("restoreSpecialist",entry.specialist).putString("restoreMode",entry.mode)
            .putString("restoreProject",entry.project).putString("restoreFile",entry.uri.toString()).apply()
    }
}
