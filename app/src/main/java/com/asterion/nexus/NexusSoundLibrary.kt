package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.RandomAccessFile

/** Deliver complete ordinary E05 results to the same Library the owner uses
 * for normal recordings. The immutable producer receipt stays available in
 * Results; publication verifies bytes and the real sample clock, not quality. */
internal object NexusSoundLibrary{
    private const val KIND="nexus-sound"
    data class Delivered(val item:NexusRegistry.Item,val cloudQueued:Boolean)
    private fun identity(saved:NexusIntegratedResults.Saved)="sound/1/"+saved.locator+"/"+saved.sha
    internal data class Pending(val id:String,val sha:String){
        init{require(NexusCorpusProtocol.uuid.matches(id)&&NexusCorpusProtocol.sha.matches(sha))}
        fun wire()=JSONObject().put("schema","nexus.sound-library-pending/1").put("id",id).put("sha",sha)
    }
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-sound-library-pending").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun pendingFile(c:Context,id:String):AtomicFile{
        require(NexusCorpusProtocol.uuid.matches(id))
        val f=File(root(c),"$id.json");require(f.canonicalFile==f)
        return AtomicFile(f)
    }
    internal fun pendingFromReceipt(row:JSONObject):Pending?{
        if(row.optString("profile")!="E05"||row.optString("schema")!="nexus.generated-content/1")return null
        val native=row.optJSONObject("nativeResult")?:return null
        if(native.optString("schema")!="nexus.sound-arrangement/3"||native.has("measuredProduction"))return null
        val files=row.getJSONArray("files");require(files.length()==1)
        val f=files.getJSONObject(0)
        require(f.getString("file")=="output-0.wav"&&f.getString("mime")=="audio/wav"&&f.getLong("bytes")>0&&
            native.getString("waveSha256")==f.getString("sha256")&&native.getString("revision")==row.getString("revision")&&
            native.getString("executable")==row.getString("executableSha256")&&native.optString("productionProject")==row.optString("project"))
        return Pending(row.getString("id"),f.getString("sha256"))
    }
    /** The sealed receipt establishes eligibility. Write the small pending
     * delivery marker BEFORE moving that result into its visible directory;
     * interruption after the rename cannot lose the Library obligation. */
    @Synchronized fun markPending(c:Context,row:JSONObject){
        pendingFromReceipt(row)?.let{remember(c,it)}
    }
    private fun remember(c:Context,value:Pending){
        val journal=pendingFile(c,value.id)
        val stream=journal.startWrite()
        try{stream.write(NexusCorpusProtocol.utf8(value.wire().toString()));journal.finishWrite(stream)}
        catch(e:Exception){journal.failWrite(stream);throw e}
    }
    private fun read(c:Context,id:String):Pending{
        val value=pendingFile(c,id).openRead().use{stream->
            val bytes=stream.readBytes();require(bytes.size in 1..4096);JSONObject(String(bytes,Charsets.UTF_8))
        }
        require(value.getString("schema")=="nexus.sound-library-pending/1"&&value.getString("id")==id)
        return Pending(id,value.getString("sha"))
    }
    private fun committed(c:Context,p:Pending):NexusIntegratedResults.Saved{
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath("E05").appendPath(p.id).appendPath("output-0.wav").build()
        return NexusIntegratedResults.resolve(c,uri).first.also{require(it.sha==p.sha)}
    }
    /** Startup checks only unresolved delivery markers, never enumerates the
     * owner Library or renders anything. The ordinary result recovery has
     * already restored sealed pending result directories. */
    fun recover(c:Context){
        for(f in root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")||it.name.endsWith(".json.bak")}){
            val id=f.name.removeSuffix(".bak").removeSuffix(".json")
            runCatching{
                val p=read(c,id)
                enqueue(c,committed(c,p))
            }
        }
    }
    private fun original(c:Context,saved:NexusIntegratedResults.Saved):Pair<File,JSONObject>{
        require(saved.profile=="E05"&&saved.mime=="audio/wav"&&saved.file=="output-0.wav")
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
        require(exact==saved)
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.isFile&&receipt.canonicalFile==receipt.absoluteFile&&receipt.length() in 1..8L*1024*1024)
        val native=JSONObject(receipt.readText()).getJSONObject("nativeResult")
        require(native.getString("schema")=="nexus.sound-arrangement/3"&&native.getString("waveSha256")==saved.sha&&
            native.getString("executable")==saved.producer&&native.getString("revision")==saved.revision&&
            native.optString("productionProject")==saved.project.orEmpty())
        require(!native.has("measuredProduction")){"A measured qualification take remains in Results."}
        return file to native
    }
    @Synchronized fun publish(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Delivered{
        val (file,native)=original(c,saved)
        signal.throwIfCanceled()
        val rate=native.getInt("sampleRate");val channels=native.getInt("channels");val frames=native.getLong("frames")
        require(frames in 1L..Int.MAX_VALUE.toLong())
        NexusIntegratedResults.verify(file,saved,signal)
        RandomAccessFile(file,"r").use{wave->
            NexusSoundWaveContainer.verify(wave,frames,channels,native.opt("wavePadBytes"),
                NexusArrangement.header(frames.toInt(),rate,channels))
        }
        signal.throwIfCanceled()
        val registry=NexusRegistry(c);val key=identity(saved)
        val existing=registry.findSourceIdentity(KIND,"device",key)
        val item=existing?:file.inputStream().use{stream->
            val checked=object:FilterInputStream(stream){
                override fun read():Int{signal.throwIfCanceled();return super.read()}
                override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}
            }
            registry.ingest(checked,"Sound-${saved.sha.take(12)}.wav","audio/wav",KIND,"device",key,saved.bytes,saved.sha)
        }
        require(item.sha256==saved.sha&&item.length==saved.bytes&&item.mime==saved.mime&&registry.verifyOriginal(item))
        signal.throwIfCanceled()
        val queued=runCatching{NexusCloudPublication.enqueueIfConnected(c,item)}.getOrDefault(false)
        // The normal Library file is durable before retiring this obligation.
        pendingFile(c,saved.id).delete()
        return Delivered(item,queued)
    }
    @Synchronized fun enqueue(c:Context,saved:NexusIntegratedResults.Saved){
        original(c,saved)
        val registry=NexusRegistry(c)
        val existing=registry.findSourceIdentity(KIND,"device",identity(saved))
        if(existing!=null&&existing.sha256==saved.sha&&existing.length==saved.bytes&&registry.verifyOriginal(existing)){
            pendingFile(c,saved.id).delete()
            return
        }
        remember(c,Pending(saved.id,saved.sha))
        schedule(c,saved)
    }
    private fun schedule(c:Context,saved:NexusIntegratedResults.Saved){
        require(saved.profile=="E05"&&saved.mime=="audio/wav")
        val work=OneTimeWorkRequestBuilder<NexusSoundLibraryWorker>().setInputData(
            workDataOf("id" to saved.id,"file" to saved.file,"sha" to saved.sha))
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("sound-library-${saved.id}",ExistingWorkPolicy.KEEP,work)
    }
}
class NexusSoundLibraryWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("id")?:return Result.failure()
        val file=inputData.getString("file")?:return Result.failure()
        val sha=inputData.getString("sha")?:return Result.failure()
        return try{
            require(NexusCorpusProtocol.uuid.matches(id)&&file=="output-0.wav"&&NexusCorpusProtocol.sha.matches(sha))
            val uri=Uri.Builder().scheme("content").authority(applicationContext.packageName+".generated-content")
                .appendPath("E05").appendPath(id).appendPath(file).build()
            val saved=NexusIntegratedResults.resolve(applicationContext,uri).first
            require(saved.sha==sha)
            NexusSoundLibrary.publish(applicationContext,saved,signal)
            Result.success()
        }catch(e:IllegalArgumentException){Result.failure()}
        catch(e:Exception){if(isStopped)Result.failure()else Result.retry()}
        catch(e:LinkageError){Result.failure()}
    }
}
