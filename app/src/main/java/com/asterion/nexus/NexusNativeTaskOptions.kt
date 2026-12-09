package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID

/** Host-only options for genuine native durable actions and cooperation.
 * Neither a package nor an incoming Intent may provide host paths or grants.
 * Upstream still owns all mechanism admission, resource use and execution. */
internal object NexusNativeTaskOptions {
    private const val MIB=1024L*1024
    private val fields=setOf("work","memory_bytes","read_bytes","output_bytes","wall_nanos","cpu_nanos")
    // Exact upstream Resources/Policy defaults, not a CPU/backend selection.
    fun defaultResources()=JSONObject().put("work",1_000_000_000L)
        .put("memory_bytes",256*MIB).put("read_bytes",1024*MIB).put("output_bytes",256*MIB)
        .put("wall_nanos",3_600_000_000_000L).put("cpu_nanos",3_600_000_000_000L)

    data class Admission(val trust:JSONObject,val resources:JSONObject,val maximumStoreBytes:Long,
                         val maximumScratchStorageBytes:Long=maximumStoreBytes,
                         val maximumScratchWriteBytes:Long=maximumStoreBytes)
    data class ScratchGrant(val storageBytes:Long,val writeBytes:Long)

    /** Numerical scratch is private and disposable, not the corpus, a
     * permanent model copy, or the durable task journal. Reserve at least
     * half the observed free volume for ordinary Nexus/device activity and
     * existing durable jobs. The owner ceilings are never enlarged. */
    fun scratchGrant(admission:Admission,usableBytes:Long):ScratchGrant?{
        val storage=minOf(admission.maximumScratchStorageBytes,usableBytes.coerceAtLeast(0L)/4)
        val writes=admission.maximumScratchWriteBytes
        return if(storage>=2*MIB&&writes>=MIB)ScratchGrant(storage,writes) else null
    }

    /** Map the four shared resource dimensions to the native opening ABI.
     * Depth and branch ceilings are the actual upstream Limits defaults;
     * wall/cpu limits remain in the native durable task policy. */
    fun sessionBudget(admission:Admission):JSONObject{
        val r=validateResources(admission.resources)
        return JSONObject().put("work",r.getLong("work")).put("read_bytes",r.getLong("read_bytes"))
            .put("output_bytes",r.getLong("output_bytes")).put("memory_bytes",r.getLong("memory_bytes"))
            .put("depth",128).put("branches",100_000L)
    }
    fun parse(raw:String):Admission{
        val value=JSONObject(raw)
        require(value.keys().asSequence().all{it in setOf("trustedKeys","revokedKeys","minimumEpochs","resources","maximumStoreBytes",
            "maximumScratchStorageBytes","maximumScratchWriteBytes")}){
            "Only public trust roots and finite native task resource ceilings are accepted"
        }
        val trust=JSONObject()
        for(key in listOf("trustedKeys","revokedKeys","minimumEpochs"))if(value.has(key))trust.put(key,value.get(key))
        val checked=NexusNativeDocumentSession.validatedTrust(trust.toString())
        val resources=if(value.has("resources"))validateResources(value.getJSONObject("resources")) else defaultResources()
        val maximum=if(value.has("maximumStoreBytes"))
            positiveInteger(value,"maximumStoreBytes") else 16L*1024*MIB
        require(maximum>=MIB){"The native journal requires at least one MiB"}
        val scratchStorage=if(value.has("maximumScratchStorageBytes"))
            positiveInteger(value,"maximumScratchStorageBytes") else maximum
        val scratchWrites=if(value.has("maximumScratchWriteBytes"))
            positiveInteger(value,"maximumScratchWriteBytes") else maximum
        return Admission(checked,resources,maximum,scratchStorage,scratchWrites)
    }
    private fun positiveInteger(j:JSONObject,key:String):Long{
        val value=j.get(key)
        require(value is Number){"Invalid native resource: "+key}
        val n=value.toLong()
        require(n>0&&value.toDouble()==n.toDouble()){"Invalid positive native resource: "+key}
        return n
    }
    private fun validateResources(j:JSONObject):JSONObject{
        require(j.keys().asSequence().toSet()==fields){"Supply all six upstream task resource fields"}
        return JSONObject().also{result->fields.sorted().forEach{key->result.put(key,positiveInteger(j,key))}}
    }
    fun durable(context:Context,revision:String,admission:Admission):JSONObject{
        require(revision.matches(Regex("[0-9a-f]{64}"))){"Exact inspected native revision required"}
        val root=File(context.noBackupFilesDir,"asterion-native-tasks").canonicalFile
        check(root.isDirectory||root.mkdirs()||root.isDirectory){"Native task journal directory unavailable"}
        val directory=File(root,revision).canonicalFile
        check(directory.parentFile==root&&(directory.isDirectory||directory.mkdirs()||directory.isDirectory)){
            "Native task journal directory unavailable"
        }
        val journal=File(directory,"journal.sqlite").canonicalFile
        check(journal.parentFile==directory){"Invalid private journal path"}
        val resources=validateResources(admission.resources)
        // Retaining the same path allows exact native task recovery after
        // reopening the same signed revision. Never delete retained work to
        // satisfy a later resource request.
        val existing=listOf(journal,File(directory,"journal.sqlite-wal"),File(directory,"journal.sqlite-shm"),
            File(directory,"journal.sqlite-journal")).sumOf{it.length()}
        val store=minOf(admission.maximumStoreBytes,Math.addExact(existing,directory.usableSpace/2))
        require(store>=MIB&&store>=existing){"Insufficient admitted native journal storage"}
        val policy=JSONObject().put("max_tasks",100_000L).put("max_running",16L)
            .put("queue_scan",128).put("max_dependencies",4096)
            .put("max_record_bytes",minOf(16*MIB,store)).put("max_store_bytes",store)
            .put("capacity",resources)
        return JSONObject().put("journal",journal.path).put("worker","nexus-"+UUID.randomUUID())
            .put("resources",resources).put("schedulerPolicy",policy)
            .put("taskGrant",true).put("executionAuthorized",true)
    }

    /** Hold exact selected dependency descriptors throughout native session
     * use. Native opens and verifies signed roots itself; no path supplied
     * by a computational package is used. */
    class DependencyPins private constructor(
        val bindings:JSONArray,private val descriptors:List<ParcelFileDescriptor>
    ):Closeable{
        override fun close(){
            var failure:IOException?=null
            for(fd in descriptors.asReversed())try{fd.close()}catch(e:IOException){
                if(failure==null)failure=e else failure.addSuppressed(e)
            }
            failure?.let{throw it}
        }
        companion object{
            fun open(context:Context,uris:List<Uri>,signal:CancellationSignal):DependencyPins{
                require(uris.size<=256&&uris.distinct().size==uris.size){"Select distinct compatible Knowledge or Executable files"}
                val descriptors=ArrayList<ParcelFileDescriptor>()
                val bindings=JSONArray()
                try{
                    for(uri in uris){
                        signal.throwIfCanceled()
                        require(uri.scheme=="content"){"A granted Android file URI is required"}
                        val fd=context.contentResolver.openFileDescriptor(uri,"r",signal)
                            ?:throw IOException("Selected dependency is unavailable")
                        descriptors.add(fd)
                        try{
                            val stat=Os.fstat(fd.fileDescriptor)
                            require(OsConstants.S_ISREG(stat.st_mode)&&stat.st_size>0){"A seekable native dependency is required"}
                            Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_CUR)
                        }catch(e:Exception){
                            throw IOException("The selected dependency provider cannot supply a seekable native file. No whole-file copy was made.",e)
                        }
                        bindings.put(JSONObject().put("path","/proc/self/fd/"+fd.fd))
                    }
                    return DependencyPins(bindings,descriptors)
                }catch(e:Throwable){
                    for(fd in descriptors.asReversed())try{fd.close()}catch(close:Throwable){e.addSuppressed(close)}
                    throw e
                }
            }
        }
    }
}
