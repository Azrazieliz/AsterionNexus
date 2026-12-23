package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Reuse exact retained document selections, never infer authority from a target
 * name or collapse distinct grants/signers/calibration scopes. */
internal object NexusNativeResearchSetups {
    private val fields=listOf("grantUri","grantPin","workingName","namespace","revision",
        "keyUri","researchHostKeyUri","dependencies","researchCalibrationUri","researchCalibrationPin","workingSourcePin")
    private val idPattern=Regex("[0-9a-f]{64}")
    private fun identity(row:JSONObject)=NexusCorpusProtocol.canonical(JSONArray(fields.map{row.opt(it)?:JSONObject.NULL}))
    private fun key(row:JSONObject)=NexusCorpusProtocol.digest("research-setup:"+identity(row))
    private fun directory(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-research-setups").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    /** A configuration is not a native job. Retain only public grant pins
     * and already selected URI references, with no scheduled work or keys. */
    @Synchronized fun save(c:Context,row:JSONObject):String{
        require(row.optString("kind")=="research-setup"&&fields.take(7).all{row.optString(it).isNotBlank()}&&row.optJSONArray("dependencies")!=null)
        val id=key(row);val actual=JSONObject(row.toString()).put("id",id).put("updated",System.currentTimeMillis())
        val target=File(directory(c),id+".json");require(target.canonicalFile==target)
        val atomic=AtomicFile(target);val bytes=actual.toString().toByteArray(Charsets.UTF_8);require(bytes.size<=2*1024*1024)
        val out=atomic.startWrite()
        try{out.write(bytes);atomic.finishWrite(out)}catch(error:Throwable){atomic.failWrite(out);throw error}
        return id
    }
    @Synchronized fun read(c:Context,id:String):JSONObject?{
        require(idPattern.matches(id))
        val target=File(directory(c),id+".json");require(target.canonicalFile==target)
        val atomic=AtomicFile(target)
        return try{
            val row=atomic.openRead().use{input->
                require(input.channel.size() in 1..(2L*1024*1024));JSONObject(input.readBytes().toString(Charsets.UTF_8))
            }
            require(row.getString("id")==id&&row.getString("kind")=="research-setup"&&key(row)==id)
            row
        }catch(e:java.io.FileNotFoundException){if(target.exists())throw e else null}
    }
    @Synchronized fun records(c:Context):List<JSONObject> = directory(c).listFiles().orEmpty().asSequence()
        .map{it.name.removeSuffix(".bak").removeSuffix(".new").removeSuffix(".json")}
        .filter{idPattern.matches(it)}.distinct().mapNotNull{runCatching{read(c,it)}.getOrNull()}.toList()

    fun distinct(rows:List<JSONObject>):List<JSONObject> = rows.asSequence()
        .filter{it.optString("kind") in setOf("research","research-setup")&&idPattern.matches(it.optString("id"))}
        .filter{row->fields.take(7).all{row.optString(it).isNotBlank()}&&row.optJSONArray("dependencies")!=null}
        .sortedByDescending{it.optLong("updated")}
        .distinctBy(::identity)
        .toList()
}
