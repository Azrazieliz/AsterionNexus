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
    private val specialists=setOf("Art","Sound","Writer","Foundry","Executables","Knowledge")
    internal fun workspaceKey(specialist:String,mode:String,project:String)="$specialist:$mode:$project"
    internal fun validProfile(specialist:String,mode:String,profile:String)=specialist in specialists&&
        NexusAstraProfiles.modes(specialist).any{it.id==mode&&it.profile==profile}
    internal fun sameWorkspace(key:String,specialist:String,mode:String,project:String,profile:String)=
        key==workspaceKey(specialist,mode,project)&&validProfile(specialist,mode,profile)
    internal fun validRevision(value:String?)=value!=null&&value.matches(Regex("[a-f0-9]{64}"))
    private fun entry(r:JSONObject)=Entry(Uri.parse(r.getString("uri")),r.getString("specialist"),r.getString("mode"),r.getString("project"),
        r.getString("namespace"),r.getString("profile"),r.getString("revision"),r.getLong("opened"))
        .also{require(it.uri.scheme=="content"&&it.namespace.isNotBlank()&&validRevision(it.revision)&&validProfile(it.specialist,it.mode,it.profile))}
    private fun json(r:Entry)=JSONObject().put("uri",r.uri.toString()).put("specialist",r.specialist)
        .put("mode",r.mode).put("project",r.project).put("namespace",r.namespace).put("profile",r.profile)
        .put("revision",r.revision).put("opened",r.opened)
    internal fun historyKey(uri:String,specialist:String,mode:String,project:String,namespace:String,revision:String)=
        NexusCorpusProtocol.digest(NexusCorpusProtocol.canonical(JSONArray().put(uri).put(specialist).put(mode).put(project).put(namespace).put(revision)))
    private fun historyKey(r:Entry)=historyKey(r.uri.toString(),r.specialist,r.mode,r.project,r.namespace,r.revision)
    internal fun matchesProjectQuery(query:String,vararg fields:String):Boolean =
        query.trim().split(Regex("\\s+")).filter{it.isNotBlank()}.all{word->
            fields.any{it.contains(word,ignoreCase=true)}
        }
    fun read(c:Context):List<Entry> = runCatching{
        val rows=JSONArray(prefs(c).getString("opened","[]"))
        (0 until rows.length()).mapNotNull{index->runCatching{entry(rows.getJSONObject(index))}.getOrNull()}
            .sortedByDescending{it.opened}.take(8)
    }.getOrDefault(emptyList())
    /** Actual inspected native references for one donor project. Recent Home
     * cards remain bounded, but project membership does not silently evict
     * older files or revisions merely because another file was opened. */
    @Synchronized fun projectFiles(c:Context,project:String):List<Entry>{
        require(project.isNotBlank())
        val raw=prefs(c).getString("projectFiles:$project",null)
        val rows=if(raw==null)emptyList() else JSONArray(raw).let{a->
            (0 until a.length()).map{entry(a.getJSONObject(it)).also{row->require(row.project==project)}}
        }
        // Older versions had only recent inspected references. Preserve the
        // actual available subset without pretending it is the entire history.
        return (rows+read(c).filter{it.project==project}).sortedByDescending{it.opened}.distinctBy(::historyKey)
    }
    @Synchronized fun record(c:Context,uri:Uri,specialist:String,mode:String,project:String,inspection:JSONObject){
        val entry=Entry(uri,specialist,mode,project,inspection.getString("namespace"),inspection.getString("profile"),
            inspection.getString("revision"),System.currentTimeMillis())
        require(uri.scheme=="content"&&validRevision(entry.revision)&&validProfile(specialist,mode,entry.profile))
        val rows=(listOf(entry)+read(c).filterNot{it.uri==uri&&it.project==project&&it.mode==mode&&it.specialist==specialist}).take(8)
        val recentJson=JSONArray(rows.map(::json))
        val settings=prefs(c);val workspace=workspaceKey(specialist,mode,project)
        val edit=settings.edit().putString("opened",recentJson.toString())
        if(project.isNotBlank()){
            val history=(listOf(entry)+projectFiles(c,project)).distinctBy(::historyKey)
            edit.putString("projectFiles:$project",JSONArray(history.map(::json)).toString())
        }
        if(settings.getString("file:$workspace",null)==uri.toString())edit.putString("revision:$workspace",entry.revision)
        edit.apply()
    }
    fun approveRecentOpen(c:Context,entry:Entry):()->Unit{
        require(entry in read(c)){"The retained workspace changed"}
        NexusRetainedRead.retain(c,entry.uri)
        return { persistSelection(c,entry) }
    }
    fun approveProjectOpen(c:Context,entry:Entry):()->Unit{
        require(entry.project.isNotBlank()&&entry in projectFiles(c,entry.project)){"The retained project reference changed"}
        NexusRetainedRead.retain(c,entry.uri)
        return { persistSelection(c,entry) }
    }
    private fun persistSelection(c:Context,entry:Entry){
        val workspace=workspaceKey(entry.specialist,entry.mode,entry.project)
        prefs(c).edit().putString("mode:"+entry.specialist,entry.mode).putString("project",entry.project)
            .putString("file:$workspace",entry.uri.toString()).putString("revision:$workspace",entry.revision)
            .putBoolean("exact:$workspace",true)
            .putString("restoreSpecialist",entry.specialist).putString("restoreMode",entry.mode)
            .putString("restoreProject",entry.project).putString("restoreFile",entry.uri.toString()).apply()
    }
}
