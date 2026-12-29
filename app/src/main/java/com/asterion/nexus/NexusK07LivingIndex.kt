package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File

/** Owner's existing signed working K07 is the sole canonical writer. This
 * retains document access once, not E09, a new runtime or another database. */
internal object NexusK07LivingIndex {
    private val p=NexusCorpusProtocol
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-k07-living-writer-v1",Context.MODE_PRIVATE)
    data class Opening(val file:File,val grant:NexusNativeMigration.Grant,val key:Uri,val identity:String)
    fun retained(c:Context):JSONObject?=prefs(c).getString("writer",null)?.let(::JSONObject)?:NexusK07IntakeQueue.current(c)
    fun retain(c:Context,file:File,g:NexusNativeMigration.Grant,grantUri:Uri,key:Uri,s:CancellationSignal){
        val raw=NexusNativeMigration.readText(c,grantUri,s)
        val actual=NexusNativeMigration.parse(raw)
        require(actual.namespace==g.namespace&&actual.baseline==g.baseline&&p.same(actual.source,g.source)&&
            p.same(actual.trust.trust,g.trust.trust)){"Selected K07 owner grant changed"}
        // Reopening the exact live writer and reading its families proves
        // this is the current indexed authority rather than a legacy mirror.
        NexusK07Transfer.living(c,file,actual,key,JSONObject().put("operation","families"),s)
        NexusRetainedRead.retain(c,grantUri);NexusRetainedRead.retain(c,key)
        val row=JSONObject().put("grant",grantUri.toString()).put("key",key.toString()).put("grantHash",p.digest(raw))
            .put("namespace",actual.namespace).put("baseline",actual.baseline).put("file",file.name)
        check(prefs(c).edit().putString("writer",row.toString()).commit())
        NexusK07IntakeQueue.retainedWriter(c,file,grantUri,key,actual,row.getString("grantHash"))
    }
    fun opening(c:Context,s:CancellationSignal):Opening{
        val row=checkNotNull(retained(c)){"Connect the active K07 writer once in Identification"}
        val grantUri=Uri.parse(row.getString("grant"));val key=Uri.parse(row.getString("key"))
        require(NexusRetainedRead.has(c,grantUri)&&NexusRetainedRead.has(c,key)){"Renew K07 writer document access"}
        val raw=NexusNativeMigration.readText(c,grantUri,s)
        require(p.digest(raw)==row.getString("grantHash")){"Retained K07 owner grant changed"}
        val grant=NexusNativeMigration.parse(raw)
        require(grant.namespace==row.getString("namespace")&&grant.baseline==row.getString("baseline"))
        require(row.getString("file")==NexusNativeMigration.exactWorkingName("K07",grant.baseline))
        val file=File(File(c.filesDir,"asterion-documents").canonicalFile,row.getString("file"))
        val identity=p.digest(JSONObject().put("namespace",grant.namespace).put("baseline",grant.baseline).put("grant",row.getString("grantHash")))
        return Opening(file,grant,key,identity)
    }
    fun request(c:Context,opening:Opening,action:JSONObject,s:CancellationSignal)=
        NexusK07Transfer.living(c,opening.file,opening.grant,opening.key,action,s)
    fun conflictCharacter(c:Context,row:JSONObject,witness:JSONObject,s:CancellationSignal):Boolean{
        val opening=opening(c,s)
        val canonical=row.getString("directReferenceIdentity")
        val reply=request(c,opening,JSONObject().put("operation","get-character").put("canonicalId",canonical),s)
        val entries=reply.getJSONArray("entries")
        if(entries.length()!=1)return false
        val entry=entries.getJSONObject(0)
        if(entry.optString("associationStatus")=="conflicted"&&entry.optString("status")=="owner-source-correction-unresolved"&&
            entry.isNull("character"))return true
        val source=entry.optJSONObject("character")?:return false
        val pin=NexusKnowledgeFiles.binding(row)
        if(entry.optString("associationStatus")!="associated"||source.optString("namespace")!=pin.namespace||
            source.optString("revision")!=pin.revision||source.optString("manifestChunk")!=row.optString("manifestChunk"))return false
        val selected=JSONObject(source.toString()).put("sha256",pin.sha)
        val action=JSONObject().put("operation","conflict-character-association").put("canonicalId",canonical)
            .put("expectedCatalogRevision",reply.getString("revision")).put("expectedEntryDigest",entry.getString("entryDigest"))
            .put("source",selected).put("correction",witness)
        return request(c,opening,action,s).optBoolean("published")
    }
    fun families(c:Context,s:CancellationSignal):List<JSONObject>{
        val answer=request(c,opening(c,s),JSONObject().put("operation","families"),s).getJSONArray("entries")
        return (0 until answer.length()).map{answer.getJSONObject(it)}
            .filter{it.optString("state")=="active"&&it.optJSONObject("definition")?.optString("kind")=="tag"}
    }
    fun getTag(c:Context,family:String,id:String,s:CancellationSignal):JSONObject?{
        val entries=request(c,opening(c,s),JSONObject().put("operation","get-tag").put("family",family).put("canonicalId",id),s).getJSONArray("entries")
        return entries.optJSONObject(0)?.takeIf{entries.length()==1&&it.optString("kind")=="tag"&&it.optString("lifecycle")=="active"}
    }
    fun refineTagRelationships(c:Context,family:String,id:String,expected:String,broader:List<String>,s:CancellationSignal):JSONObject=
        request(c,opening(c,s),JSONObject().put("operation","refine-tag-relationships").put("family",family)
            .put("canonicalId",id).put("expectedEntryDigest",expected).put("broader",org.json.JSONArray(broader)),s)
    fun setCharacterAttribute(c:Context,id:String,family:String,values:List<String>,clear:Boolean,s:CancellationSignal):JSONObject=
        request(c,opening(c,s),JSONObject().put("operation","set-character-attribute").put("canonicalId",id)
            .put("family",family).put("values",org.json.JSONArray(values)).put("clear",clear),s)
    fun addTag(c:Context,family:String,name:String,definition:String,aliases:List<String>,s:CancellationSignal,broader:List<String> = emptyList()):JSONObject=
        request(c,opening(c,s),JSONObject().put("operation","add-tag").put("family",family).put("name",name)
            .put("definition",definition).put("aliases",org.json.JSONArray(aliases)).put("broader",org.json.JSONArray(broader)),s)
}
