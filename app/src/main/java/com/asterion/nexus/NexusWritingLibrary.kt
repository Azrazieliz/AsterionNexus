package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import java.io.File
import java.io.FilterInputStream
import java.io.RandomAccessFile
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
    internal fun readingEdition(kind:NexusWritingCreative.Kind,complete:Boolean,autonomous:Boolean,
                                existingLegacy:Boolean,existingBook:Boolean):Boolean=
        kind==NexusWritingCreative.Kind.NOVEL&&complete&&(autonomous||!existingLegacy||existingBook)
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
    fun publish(c:Context,value:Pending,signal:CancellationSignal):NexusRegistry.Item?{
        val path=File(root(c),value.id+".publication.lock")
        require(path.canonicalFile==path)
        // Serialize only an identical immutable manuscript delivery, not
        // unrelated novels, songs, or other creative projects.
        RandomAccessFile(path,"rw").use{handle->
            var lock:java.nio.channels.FileLock?=null
            while(lock==null){signal.throwIfCanceled()
                lock=try{handle.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null}
                if(lock==null)Thread.sleep(25L)
            }
            checkNotNull(lock).use{return publishLocked(c,value,signal)}
        }
    }
    private fun publishLocked(c:Context,value:Pending,signal:CancellationSignal):NexusRegistry.Item?{
        val (saved,source)=resolve(c,value.id)
        require(saved.sha==value.sha)
        val receipt=File(source.parentFile,"receipt.json");require(receipt.isFile&&receipt.canonicalFile==receipt&&NexusJournalWire.admitLocal(receipt.length(),12))
        val record=JSONObject(receipt.readText());require(pending(record)==value)
        val native=record.getJSONObject("nativeResult")
        val index=NexusAnimationWriting.index(native,saved)
        val registry=NexusRegistry(c)
        val request=NexusWritingCreative.Request.read(native.getJSONObject("creative"))
        val kind=request.kind
        // An ordinary complete novel and an independently created complete
        // novel share the same actual reader-edition production. A private
        // editable manuscript is retained in both cases.
        val work=NexusOriginalInitiative.manuscriptWork(c,saved,native)
        val autonomous=work!=null
        fun bookWork()=File(root(c),saved.id+".book-work").also{require(it.canonicalFile==it)}
        if(work!=null&&NexusOriginalInitiative.manuscriptWithdrawn(c,work)){
            File(root(c),saved.id+".epub.part").delete();bookWork().deleteRecursively();file(c,value.id).delete();return null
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
        val legacyKey="writing/1/"+saved.locator+"/"+saved.sha
        val bookKey="writing/book/1/"+saved.locator+"/"+saved.sha
        // A pre-upgrade owner manuscript may already have an exact Gallery
        // TXT delivery. Preserve it as-is instead of creating a duplicate
        // automatically on a pending-worker replay. New complete ordinary
        // novels follow the same EPUB route as autonomous novels.
        val existingLegacy=if(!autonomous)registry.findSourceIdentity(KIND,"device",legacyKey)else null
        val existingBook=kind==NexusWritingCreative.Kind.NOVEL&&existingLegacy!=null&&
            (registry.findSourceIdentity(KIND,"device",bookKey)!=null||
                NexusPhoneReview.load(AtomicFile(File(root(c),saved.id+".book")))!=null)
        // Newly authored incomplete manuscripts remain private and
        // editable; they must never be labelled a completed reading edition.
        if(request.creation!=null&&!native.getBoolean("complete")&&existingLegacy==null&&existingBook.not()){
            file(c,value.id).delete();return null
        }
        val isNovel=readingEdition(kind,native.getBoolean("complete"),autonomous,existingLegacy!=null,existingBook)
        val stopping={signal.isCanceled||Thread.currentThread().isInterrupted}
        val key=if(isNovel)bookKey else legacyKey
        var verifiedOutput=false
        val item=if(isNovel){
            val rows=index.getJSONArray("sections")
            val chapters=List(rows.length()){i->
                val section=E04Writing.Passage.read(rows.getJSONObject(i));require(section.complete)
                NexusAuthoredBookEdition.Chapter(section.offset,section.bytes,section.sha)
            }
            require(chapters.size==request.sections)
            // Use an immutable authored direction for an ordinary work's
            // title. Renaming a project must not change its in-flight EPUB
            // identity. Never prescribe the creative language.
            val title=if(autonomous)NexusOriginalInitiative.bookTitle(c,saved,native)
                else request.authoredTitle?:request.idea.lineSequence().firstOrNull{it.isNotBlank()}?.trim()?.take(80)?:kind.title
            val mark=AtomicFile(File(root(c),saved.id+".book"))
            val prior=NexusPhoneReview.load(mark)
            val already=registry.findSourceIdentity(KIND,"device",key)
            val stage=File(root(c),saved.id+".epub.part")
            require(stage.canonicalFile==stage)
            if(prior!=null&&already!=null)require(prior.getString("source")==saved.sha&&prior.getString("index")==p.digest(index)&&
                prior.getString("sha")==already.sha256&&prior.getLong("bytes")==already.length&&already.mime=="application/epub+zip")
            if(prior!=null&&already!=null&&registry.retainedOutput(already)){
                // Actual verified Gallery receipt already represents this
                // exact complete manuscript and chapter index. Do not
                // restart a large source hash solely to settle the worker.
                verifiedOutput=true
                stage.delete();bookWork().deleteRecursively();already
            }else{
                val directory=bookWork();require(directory.mkdirs()||directory.isDirectory)
                val manuscriptProof=NexusPrivateResumableHash.measure(source,File(directory,"authored-manuscript.sha.json"),
                    "nexus.authored-manuscript/1:${saved.id}:${saved.sha}",stopping).also{
                    require(it.bytes==saved.bytes&&it.requireCurrent()==saved.sha){"Retained generated content changed"}
                }
                val legacy=prior!=null&&!prior.has("format")
                if(prior?.has("format")==true)require(prior.getString("format")==NexusAuthoredEpubAssembly.FORMAT)
                run{
                    val indexSha=p.digest(index)
                    if(prior!=null)require(prior.getString("source")==saved.sha&&prior.getString("index")==indexSha)
                    // Keep newly produced, verified bytes in the same
                    // app-private generator file through ingest. Moving the
                    // file into another directory would change its custody
                    // stamp and unnecessarily force another full digest.
                    val generated=File(bookWork(),"generated.edition.assembling").also{require(it.canonicalFile==it)}
                    val retainedFile=if(!legacy&&prior?.optString("archiveStorage")=="generated"&&generated.isFile)generated
                        else if(stage.isFile)stage else if(!legacy&&generated.isFile)generated else null
                    val priorScope=prior?.optString("archiveRevision")?.takeIf{p.sha.matches(it)}?.let{
                        NexusAuthoredEpubAssembly.archiveScope(saved.sha,it)
                    }?:prior?.let{"nexus.authored-delivery/1:${saved.id}:${it.getString("sha")}"}
                    var verifiedFile:File?=null
                    var verifiedHash:NexusPrivateResumableHash.Measurement?=null
                    if(prior!=null&&retainedFile!=null&&priorScope!=null&&retainedFile.length()==prior.getLong("bytes")){
                        val measurement=NexusAuthoredEpubAssembly.measureArchive(retainedFile,bookWork(),priorScope,stopping)
                        if(measurement.bytes==prior.getLong("bytes")&&measurement.requireCurrent()==prior.getString("sha")){
                            verifiedFile=retainedFile;verifiedHash=measurement
                        }
                    }
                    val proof=if(verifiedFile!=null){
                        // The earlier complete member and Reader receipts
                        // are bound to these exact unchanged bytes.
                        checkNotNull(prior)
                    }else{
                        // Historical signed EPUBs retain their exact old
                        // encoding. New work uses the shared resumable ZIP64
                        // writer and streamed OPF/NAV.
                        val capacity=com.openlocal.office.core.BookArchive.PREFERRED_CHAPTER_SECTION_BYTES
                        val built=if(legacy)NexusAuthoredEpubAssembly.Candidate(stage,
                            NexusAuthoredBookEdition.build(source,stage,chapters,title,saved.sha,saved.created,capacity,
                                {NexusPhoneBudget.spendable(root(c))},signal::throwIfCanceled))
                        else NexusAuthoredEpubAssembly.build(c,source,bookWork(),stage,chapters,title,saved.sha,saved.created,
                            capacity,stopping,signal::throwIfCanceled)
                        val edition=built.edition
                        if(!legacy)NexusAuthoredEpubAssembly.verifyReader(c,bookWork(),built,signal::throwIfCanceled)
                        else com.openlocal.office.core.BookArchive(c,Uri.fromFile(built.file),true,null,
                            com.openlocal.office.core.BookArchive.DescriptorSource{android.os.ParcelFileDescriptor.open(built.file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)}).use{book->
                            require(book.chapterCount()==edition.parts.size)
                            edition.parts.forEachIndexed{i,part->signal.throwIfCanceled();require(book.chapterMember(i)==part.path);book.chapter(i)}
                        }
                        signal.throwIfCanceled()
                        val scope=if(!legacy)NexusAuthoredEpubAssembly.archiveScope(saved.sha,checkNotNull(built.revision))
                            else "nexus.authored-delivery/1:${saved.id}:${edition.sha}"
                        val measured=built.measurement?:NexusAuthoredEpubAssembly.measureArchive(built.file,bookWork(),scope,stopping)
                        require(measured.bytes==edition.bytes&&measured.requireCurrent()==edition.sha)
                        verifiedFile=built.file;verifiedHash=measured
                        val next=JSONObject().put("source",saved.sha).put("index",indexSha).put("sha",edition.sha).put("bytes",edition.bytes)
                            .apply{if(!legacy){
                                put("format",NexusAuthoredEpubAssembly.FORMAT)
                                // Do not redefine an older signed mark.
                                if(prior==null||prior.has("archiveRevision"))put("archiveRevision",built.revision)
                                if(prior==null||prior.has("archiveStorage"))put("archiveStorage",if(built.file==generated)"generated"else "stage")
                            }}
                        if(prior!=null){
                            require(prior.getString("source")==next.getString("source")&&prior.getString("index")==next.getString("index")&&
                                prior.getString("sha")==next.getString("sha")&&prior.getLong("bytes")==next.getLong("bytes")&&
                                prior.optString("format")==next.optString("format")&&
                                (!prior.has("archiveRevision")||prior.getString("archiveRevision")==next.getString("archiveRevision")))
                            // A previously missing derived stage may have been
                            // reconstructed in the generator work directory.
                            // This changes only its private location hint,
                            // never the retained archive or Reader identity.
                            if(prior.has("archiveStorage")&&prior.getString("archiveStorage")!=next.getString("archiveStorage"))
                                NexusPhoneReview.save(mark,next)
                            else require(p.same(prior,next))
                        }else NexusPhoneReview.save(mark,next)
                        next
                    }
                    val name=title.replace(Regex("[\\p{Cntrl}/\\\\:*?\"<>|]")," ").trim().ifBlank{"Original novel"}
                    work?.let{NexusOriginalInitiative.checkInitiative(c,it,signal)}
                    val bytes=proof.getLong("bytes");val sha=proof.getString("sha")
                    val exact=checkNotNull(verifiedFile);val measured=checkNotNull(verifiedHash)
                    require(manuscriptProof.requireCurrent()==saved.sha&&measured.bytes==bytes&&measured.requireCurrent()==sha)
                    val retained=already?.takeIf{registry.retainedOutput(it)}?:exact.inputStream().use{stream->
                        val checked=object:FilterInputStream(stream){override fun read():Int{signal.throwIfCanceled();return super.read()};override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}}
                        registry.ingest(checked,name+"-"+saved.sha.take(12)+".epub","application/epub+zip",KIND,"device",key,bytes,sha)
                    }
                    require(retained.sha256==sha&&retained.length==bytes&&registry.retainedOutput(retained))
                    verifiedOutput=true
                    stage.delete();bookWork().deleteRecursively();retained
                }
                // Failed or paused final SHA verification retains only the
                // exact private derived staging file and hash frontier.
                // Historical source/result artifacts are never removed.
            }
        }else{
            val existing=registry.findSourceIdentity(KIND,"device",key)
            if(existing!=null)require(existing.sha256==saved.sha&&existing.length==saved.bytes&&existing.mime=="text/plain")
            if(existing!=null&&registry.retainedOutput(existing)){verifiedOutput=true;existing}
            else{
                NexusIntegratedResults.verify(source,saved,signal)
                source.inputStream().use{stream->
                    val checked=object:FilterInputStream(stream){override fun read():Int{signal.throwIfCanceled();return super.read()};override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}}
                    registry.ingest(checked,"${kind.title.replace(" / ","-")}-${saved.sha.take(12)}.txt","text/plain",KIND,"device",key,saved.bytes,saved.sha)
                }
            }
        }
        if(!isNovel)require(item.sha256==saved.sha&&item.length==saved.bytes&&item.mime=="text/plain"&&(verifiedOutput||registry.retainedOutput(item)))
        else require(item.mime=="application/epub+zip"&&(verifiedOutput||registry.retainedOutput(item)))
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
