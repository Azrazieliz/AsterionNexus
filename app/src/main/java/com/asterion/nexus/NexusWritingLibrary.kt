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
    @Synchronized fun publish(c:Context,value:Pending,signal:CancellationSignal):NexusRegistry.Item?{
        val (saved,source)=resolve(c,value.id)
        require(saved.sha==value.sha)
        val receipt=File(source.parentFile,"receipt.json");require(receipt.isFile&&receipt.canonicalFile==receipt&&NexusJournalWire.admitLocal(receipt.length(),12))
        val record=JSONObject(receipt.readText());require(pending(record)==value)
        val native=record.getJSONObject("nativeResult")
        val index=NexusAnimationWriting.index(native,saved)
        NexusIntegratedResults.verify(source,saved,signal)
        val registry=NexusRegistry(c)
        val kind=NexusWritingCreative.Request.read(record.getJSONObject("nativeResult").getJSONObject("creative")).kind
        // Preserve the old owner's ordinary text workflow; original autonomous
        // books are delivered as reader editions only when the exact work is finished.
        val work=NexusOriginalInitiative.manuscriptWork(c,saved,native)
        val autonomous=work!=null
        if(work!=null&&NexusOriginalInitiative.manuscriptWithdrawn(c,work)){
            File(root(c),saved.id+".epub.part").delete();file(c,value.id).delete();return null
        }
        if(work!=null&&(!native.getBoolean("complete")||!NexusOriginalInitiative.manuscriptSelected(c,work,saved.sha))){
            // Exact draft or candidate remains retained in Writer. The
            // original coordinator explicitly selects and publishes the
            // final revision; ordinary background delivery must not race it.
            file(c,value.id).delete();return null
        }
        val guard=work?.let{NexusOriginalInitiative.powerWatch(c,signal,it)}
        guard.use{
        work?.let{NexusOriginalInitiative.checkInitiative(c,it,signal)}
        val key=if(autonomous&&kind==NexusWritingCreative.Kind.NOVEL)"writing/book/1/"+saved.locator+"/"+saved.sha
            else "writing/1/"+saved.locator+"/"+saved.sha
        val item=if(autonomous&&kind==NexusWritingCreative.Kind.NOVEL){
            val rows=index.getJSONArray("sections")
            val chapters=List(rows.length()){i->
                val section=E04Writing.Passage.read(rows.getJSONObject(i));require(section.complete)
                NexusAuthoredBookEdition.Chapter(section.offset,section.bytes,section.sha)
            }
            require(chapters.size==NexusWritingCreative.Request.read(native.getJSONObject("creative")).sections)
            val title=NexusOriginalInitiative.bookTitle(c,saved,native)
            val mark=AtomicFile(File(root(c),saved.id+".book"))
            val prior=NexusPhoneReview.load(mark)
            val already=registry.findSourceIdentity(KIND,"device",key)
            val stage=File(root(c),saved.id+".epub.part")
            require(stage.canonicalFile==stage)
            if(prior!=null&&already!=null){
                require(prior.getString("source")==saved.sha&&prior.getString("index")==p.digest(index)&&
                    prior.getString("sha")==already.sha256&&prior.getLong("bytes")==already.length&&
                    already.mime=="application/epub+zip"&&registry.retainedOutput(already))
                stage.delete();already
            }else{
                var verified=false
                try{
                    val proof=if(prior!=null&&prior.getString("source")==saved.sha&&prior.getString("index")==p.digest(index)&&stage.isFile&&
                        NexusOriginalStore.matches(stage,prior.getLong("bytes"),prior.getString("sha")){signal.throwIfCanceled()}){
                        // This exact EPUB was already independently opened by
                        // the ordinary Reader. Reuse it after interrupted ingest.
                        prior
                    }else{
                        val edition=NexusAuthoredBookEdition.build(source,stage,chapters,title,saved.sha,saved.created,
                            com.openlocal.office.core.BookArchive.PREFERRED_CHAPTER_SECTION_BYTES,{NexusPhoneBudget.spendable(root(c))},signal::throwIfCanceled)
                        com.openlocal.office.core.BookArchive(c,Uri.fromFile(stage),true,null,
                            com.openlocal.office.core.BookArchive.DescriptorSource{android.os.ParcelFileDescriptor.open(stage,android.os.ParcelFileDescriptor.MODE_READ_ONLY)}).use{book->
                            require(book.chapterCount()==edition.parts.size)
                            edition.parts.forEachIndexed{i,part->signal.throwIfCanceled();require(book.chapterMember(i)==part.path);book.chapter(i)}
                        }
                        val next=JSONObject().put("source",saved.sha).put("index",p.digest(index)).put("sha",edition.sha).put("bytes",edition.bytes)
                        if(prior!=null)require(p.same(prior,next))else NexusPhoneReview.save(mark,next)
                        next
                    }
                    verified=true
                    val name=title.replace(Regex("[\\p{Cntrl}/\\\\:*?\"<>|]")," ").trim().ifBlank{"Original novel"}
                    work?.let{NexusOriginalInitiative.checkInitiative(c,it,signal)}
                    val bytes=proof.getLong("bytes");val sha=proof.getString("sha")
                    val retained=already?:stage.inputStream().use{stream->
                        val checked=object:FilterInputStream(stream){override fun read():Int{signal.throwIfCanceled();return super.read()};override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}}
                        registry.ingest(checked,name+"-"+saved.sha.take(12)+".epub","application/epub+zip",KIND,"device",key,bytes,sha)
                    }
                    require(retained.sha256==sha&&retained.length==bytes&&registry.retainedOutput(retained))
                    stage.delete();retained
                }finally{
                    // Only a fully verified, recoverable temporary edition
                    // survives interrupted ingestion, never an offline mirror.
                    if(!verified)stage.delete()
                }
            }
        }else registry.findSourceIdentity(KIND,"device",key)?:source.inputStream().use{stream->
            val checked=object:FilterInputStream(stream){override fun read():Int{signal.throwIfCanceled();return super.read()};override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}}
            registry.ingest(checked,"${kind.title.replace(" / ","-")}-${saved.sha.take(12)}.txt","text/plain",KIND,"device",key,saved.bytes,saved.sha)
        }
        if(!autonomous||kind!=NexusWritingCreative.Kind.NOVEL)require(item.sha256==saved.sha&&item.length==saved.bytes&&item.mime=="text/plain"&&registry.retainedOutput(item))
        else require(item.mime=="application/epub+zip"&&registry.retainedOutput(item))
        work?.let{NexusOriginalInitiative.checkInitiative(c,it,signal)}
        signal.throwIfCanceled();NexusCloudPublication.enqueueIfConnected(c,item)
        file(c,value.id).delete();return item
        }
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
