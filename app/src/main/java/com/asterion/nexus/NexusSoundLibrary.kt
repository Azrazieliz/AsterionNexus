package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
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
        return Delivered(item,runCatching{NexusCloudPublication.enqueueIfConnected(c,item)}.getOrDefault(false))
    }
    fun enqueue(c:Context,saved:NexusIntegratedResults.Saved){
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
