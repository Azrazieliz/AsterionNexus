package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import java.io.File
import java.io.FilterInputStream
import org.json.JSONObject

/** Ordinary manuscripts become real Library originals without a separate
 * export operation. A durable obligation precedes the retained result rename. */
internal object NexusWritingLibrary {
    private val p=NexusCorpusProtocol
    private const val KIND="nexus-writing"
    data class Pending(val id:String,val sha:String){init{require(p.uuid.matches(id)&&p.sha.matches(sha))}}
    internal fun pending(row:JSONObject):Pending?{
        if(row.optString("schema")!="nexus.generated-content/1"||row.optString("profile")!="E07")return null
        val native=row.optJSONObject("nativeResult")?:return null
        if(native.optString("schema")!=NexusWritingSequence.SCHEMA||!native.has("creative")||native.has("measuredProduction")||native.has("signedTask"))return null
        NexusWritingCreative.Request.read(native.getJSONObject("creative"))
        val f=row.getJSONArray("files").also{require(it.length()==1)}.getJSONObject(0)
        require(f.getString("file")=="output-0.txt"&&f.getString("mime")=="text/plain"&&f.getLong("bytes")>0&&
            native.getString("literalSha256")==f.getString("sha256")&&native.getString("revision")==row.getString("revision")&&
            native.getString("executable")==row.getString("executableSha256")&&native.getString("project")==row.getString("project"))
        return Pending(row.getString("id"),f.getString("sha256"))
    }
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-writing-library-pending").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun file(c:Context,id:String):AtomicFile{require(p.uuid.matches(id));return AtomicFile(File(root(c),"$id.json"))}
    @Synchronized fun markPending(c:Context,row:JSONObject){
        val value=pending(row)?:return
        NexusPhoneReview.save(file(c,value.id),JSONObject().put("id",value.id).put("sha256",value.sha))
    }
    private fun resolve(c:Context,id:String):Pair<NexusIntegratedResults.Saved,File>{
        require(p.uuid.matches(id))
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07").appendPath(id).appendPath("output-0.txt").build()
        return NexusIntegratedResults.resolve(c,uri)
    }
    fun enqueue(c:Context,id:String){
        val marker=NexusPhoneReview.load(file(c,id))?:return
        val value=Pending(marker.getString("id"),marker.getString("sha256"));require(value.id==id)
        val work=OneTimeWorkRequestBuilder<NexusWritingLibraryWorker>().setInputData(workDataOf("id" to id,"sha" to value.sha))
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-writing-delivery-$id",ExistingWorkPolicy.KEEP,work)
    }
    fun recover(c:Context){
        for(f in root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")||it.name.endsWith(".json.bak")}){
            runCatching{enqueue(c,f.name.removeSuffix(".bak").removeSuffix(".json"))}
        }
    }
    @Synchronized fun publish(c:Context,value:Pending,signal:CancellationSignal){
        val (saved,source)=resolve(c,value.id)
        require(saved.sha==value.sha)
        val receipt=File(source.parentFile,"receipt.json");require(receipt.isFile&&receipt.canonicalFile==receipt&&receipt.length() in 1..8L*1024*1024)
        val record=JSONObject(receipt.readText());require(pending(record)==value)
        NexusAnimationWriting.index(record.getJSONObject("nativeResult"),saved)
        NexusIntegratedResults.verify(source,saved,signal)
        val registry=NexusRegistry(c);val key="writing/1/${saved.locator}/${saved.sha}"
        val kind=NexusWritingCreative.Request.read(record.getJSONObject("nativeResult").getJSONObject("creative")).kind
        val item=registry.findSourceIdentity(KIND,"device",key)?:source.inputStream().use{stream->
            val checked=object:FilterInputStream(stream){override fun read():Int{signal.throwIfCanceled();return super.read()};override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}}
            registry.ingest(checked,"${kind.title.replace(" / ","-")}-${saved.sha.take(12)}.txt","text/plain",KIND,"device",key,saved.bytes,saved.sha)
        }
        require(item.sha256==saved.sha&&item.length==saved.bytes&&item.mime=="text/plain"&&registry.verifyOriginal(item))
        signal.throwIfCanceled();NexusCloudPublication.enqueueIfConnected(c,item)
        file(c,value.id).delete()
    }
}
class NexusWritingLibraryWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("id")?:return Result.failure();val sha=inputData.getString("sha")?:return Result.failure()
        return try{NexusWritingLibrary.publish(applicationContext,NexusWritingLibrary.Pending(id,sha),signal);Result.success()}
        catch(e:IllegalArgumentException){Result.failure()}catch(e:Exception){if(isStopped)Result.failure()else Result.retry()}
    }
}
