package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Independent, crash-released operating claim per objective stream. The
 * stream's own transaction owns completion: the scheduler never labels a
 * work or a Knowledge revision as accepted. A crash during a slice leaves a
 * receipt that the next invocation can identify and reconcile. */
internal class NexusInitiativeContinuation(private val directory:File, private val now:()->Long=System::currentTimeMillis){
    companion object {
        private val inProcess=ConcurrentHashMap.newKeySet<String>()
        val lanes=setOf("evidence","knowledge","creative","improvement","rating-removal","gallery-assessment")
    }
    private fun state(lane:String)=File(directory,"$lane.json")
    private fun ensure(lane:String){
        require(lane in lanes)
        check(directory.isDirectory||directory.mkdirs()||directory.isDirectory)
        require(directory.canonicalFile==directory.absoluteFile)
    }
    fun inspect(lane:String):JSONObject?{
        ensure(lane)
        val file=state(lane)
        if(!file.exists())return null
        require(file.canonicalFile==file.absoluteFile&&file.isFile)
        return JSONObject(file.readText())
    }
    private fun write(lane:String,record:JSONObject){
        val target=state(lane)
        require(!target.exists()||target.canonicalFile==target.absoluteFile)
        val stage=File(directory,"$lane-${UUID.randomUUID()}.pending")
        try{
            FileOutputStream(stage).use{it.write(record.toString().toByteArray(Charsets.UTF_8));it.fd.sync()}
            Files.move(stage.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
        }finally{stage.delete()}
    }
    /** A pause/retry stores bounded condition codes, not exception messages
     * containing paths, account secrets, or private creative information. */
    fun run(lane:String,stop:()->Boolean,attempt:()->Boolean):Boolean{
        ensure(lane)
        val lock=File(directory,"$lane.lock")
        val key=lock.absolutePath
        if(!inProcess.add(key))return false
        try{
            require(!lock.exists()||lock.canonicalFile==lock.absoluteFile)
            RandomAccessFile(lock,"rw").use{handle->
                val lease=try{handle.channel.tryLock()}catch(_:OverlappingFileLockException){null}?:return false
                lease.use{
                    // A terminated writer can leave only an uncommitted
                    // pending receipt. No producer files are touched.
                    directory.listFiles()?.filter{it.name.startsWith("$lane-")&&it.name.endsWith(".pending")}
                        ?.forEach{if(it.canonicalFile==it.absoluteFile&&it.isFile)it.delete()}
                    if(stop())return false
                    val previous=inspect(lane)
                    // A previous RUNNING record means interruption, not success.
                    val commenced=now()
                    val row=JSONObject().put("lane",lane).put("claim",UUID.randomUUID().toString())
                        .put("started",commenced).put("phase","running")
                        .put("attempts",Math.addExact(previous?.optLong("attempts")?:0,1L))
                        .put("progressSlices",previous?.optLong("progressSlices")?:0)
                        .put("interruptions",Math.addExact(previous?.optLong("interruptions")?:0,
                            if(previous?.optString("phase")=="running")1L else 0L))
                    write(lane,row)
                    try{
                        val changed=attempt()
                        if(changed)row.put("progressSlices",Math.addExact(row.getLong("progressSlices"),1L))
                        row.put("phase",if(stop())"yielded" else if(changed)"progress" else "idle").put("finished",now())
                        write(lane,row)
                        return changed
                    }catch(e:Exception){
                        row.put("phase",if(stop())"yielded" else "retry").put("finished",now())
                        write(lane,row)
                        throw e
                    }catch(e:LinkageError){
                        row.put("phase","unavailable").put("finished",now())
                        write(lane,row)
                        throw e
                    }
                }
            }
        }finally{inProcess.remove(key)}
    }
}
