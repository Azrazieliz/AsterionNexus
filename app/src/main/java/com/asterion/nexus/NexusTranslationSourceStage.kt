package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/** Temporary exact source custody for a cloud-only translation job.
 * No Library registration/offline pin is created. Only fully verified
 * immutable source bytes may run without network; incomplete transfer
 * progress is exact/revision-bound and resumes at its committed offset.
 * Release the bytes after the usable local reading result or cancellation.
 */
internal object NexusTranslationSourceStage {
    private const val SCHEMA="nexus.translation-source-stage/1"
    private const val RANGE=2*1024*1024
    private const val CHECKPOINT=8L*1024*1024
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-translation-source-stages").canonicalFile
    private fun key(item:NexusRegistry.Item)=NexusOriginalStore.sourceKey(item.accountKey+":"+item.locationId+":"+item.sha256)
    private fun directory(c:Context,item:NexusRegistry.Item)=File(root(c),key(item)).canonicalFile
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Translation source preparation paused")}
    private fun read(file:File):JSONObject?=try{AtomicFile(file).openRead().use{JSONObject(it.bufferedReader().use{r->r.readText()})}}catch(_:Exception){null}
    private fun write(file:File,row:JSONObject){
        val a=AtomicFile(file);val out=a.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));a.finishWrite(out)}
        catch(e:Throwable){a.failWrite(out);throw e}
    }
    private fun remote(c:Context,registry:NexusRegistry,item:NexusRegistry.Item):NexusRegistry.RemoteLocation?{
        if(item.sourceKind!="cloud-verified"||!FgTeraboxClient.retainedScopeActive(c,item.accountKey))return null
        val live=registry.findLocation(item.locationId,item.sha256)?:return null
        if(!NexusTranslationInput.same(live,item))return null
        return registry.exactVerifiedCloudLocation(live)
    }
    private fun binding(item:NexusRegistry.Item,remote:NexusRegistry.RemoteLocation)=JSONObject()
        .put("schema",SCHEMA).put("location",item.locationId).put("source",item.sha256).put("account",remote.account)
        .put("id",remote.fsId).put("bytes",item.length).put("md5",remote.md5).put("mime",item.mime)
    private fun equal(a:JSONObject?,b:JSONObject)=a!=null&&NexusCorpusProtocol.same(a,b)
    private fun ready(c:Context,registry:NexusRegistry,item:NexusRegistry.Item):Pair<File,JSONObject>?{
        val exact=remote(c,registry,item)?:return null
        val dir=directory(c,item);val file=File(dir,"original")
        val proof=read(File(dir,"ready.json"))?:return null
        if(!equal(proof.optJSONObject("binding"),binding(item,exact))||!proof.optBoolean("complete")||
            !file.isFile||file.length()!=item.length||file.canonicalFile!=file.absoluteFile)return null
        return file to proof
    }
    /** Availability is only a wake/adaptor hint. The active source
     * session independently verifies the private file and fences its fd. */
    fun retained(c:Context,registry:NexusRegistry,item:NexusRegistry.Item):File?=ready(c,registry,item)?.first
    private fun completeCandidate(c:Context,registry:NexusRegistry,item:NexusRegistry.Item):Pair<File,JSONObject>?{
        val exact=remote(c,registry,item)?:return null
        val dir=directory(c,item)
        val saved=read(File(dir,"partial.json"))?:return null
        val b=saved.optJSONObject("binding")?:return null
        if(!b.has("path")||!b.has("modified")||saved.optLong("committed",-1L)!=item.length)return null
        val base=JSONObject(b.toString()).apply{remove("path");remove("modified")}
        if(!equal(base,binding(item,exact)))return null
        val file=listOf(File(dir,"original"),File(dir,"partial")).firstOrNull{it.isFile&&it.length()==item.length&&it.canonicalFile==it.absoluteFile}?:return null
        return file to b
    }
    fun available(c:Context,registry:NexusRegistry,item:NexusRegistry.Item)=retained(c,registry,item)!=null||completeCandidate(c,registry,item)!=null
    private fun scope(item:NexusRegistry.Item)="translation-source:"+item.locationId+":"+item.sha256
    fun measure(c:Context,item:NexusRegistry.Item,file:File,stop:()->Boolean):NexusPrivateResumableHash.Measurement{
        val measured=NexusPrivateResumableHash.measure(file,File(directory(c,item),"source-hash.json"),scope(item),stop)
        check(measured.bytes==item.length&&measured.requireCurrent()==item.sha256){"Temporary translation source changed"}
        return measured
    }
    fun obtain(c:Context,registry:NexusRegistry,item:NexusRegistry.Item,stop:()->Boolean):File{
        val exact=remote(c,registry,item)?:throw NexusCloudRetention.SourceUnavailable()
        val dir=directory(c,item)
        check(dir.parentFile==root(c)&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        return NexusPublicationLock.withObjectLock(c.filesDir,"translation-source-stage",key(item),stop){
            active(stop)
            val source=File(dir,"original");val partial=File(dir,"partial");val journal=File(dir,"partial.json")
            val readyFile=File(dir,"ready.json");val hashFile=File(dir,"source-hash.json")
            fun discardBytes(){
                if(source.exists()&&!source.delete())throw IOException("Cannot reset invalid translation source stage")
                if(partial.exists()&&!partial.delete())throw IOException("Cannot reset invalid translation source partial")
                AtomicFile(journal).delete();AtomicFile(hashFile).delete();AtomicFile(readyFile).delete()
            }
            retained(c,registry,item)?.let{
                try{measure(c,item,it,stop);return@withObjectLock it}catch(_:IllegalStateException){discardBytes()}
            }
            val bound=binding(item,exact)
            fun finish(file:File,witness:JSONObject):File{
                val measured=measure(c,item,file,stop)
                if(file!=source){
                    java.nio.file.Files.move(file.toPath(),source.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    NexusPrivateResumableHash.rebindPromotion(measured,source,hashFile,scope(item),stop)
                }
                val proof=JSONObject().put("binding",bound).put("complete",true).put("path",witness.getString("path")).put("modified",witness.getLong("modified"))
                write(File(dir,"authority.json"),proof)
                write(readyFile,proof);AtomicFile(journal).delete()
                return source
            }
            completeCandidate(c,registry,item)?.let{(file,witness)->
                try{return@withObjectLock finish(file,witness)}catch(_:IllegalStateException){discardBytes()}
            }
            val client=FgTeraboxClient.forScope(c,exact.account)
            val pin=NexusViewerOriginalPin()
            fun current():com.openlocal.office.core.FgCloudRevision.Selection{
                active(stop)
                check(remote(c,registry,item)?.let{equal(binding(item,it),bound)&&it.path==exact.path}==true)
                client.requireScope(exact.account)
                val found=pin.bind(exact.account,exact.path,exact.length,null,client.selectedFileMetadata(exact.path))
                found.requireRetained(exact.account,exact.path,exact.fsId,exact.length,exact.md5)
                return found.qualifiedRevision()
            }
            val revision=current()
            val partialBinding=JSONObject(bound.toString()).put("path",revision.path).put("modified",revision.modified)
            val saved=read(journal)?.takeIf{equal(it.optJSONObject("binding"),partialBinding)}
            var cursor=saved?.optLong("committed",-1L)?.takeIf{it in 0..item.length&&partial.isFile&&partial.length()>=it}?:0L
            if(source.exists()&&!source.delete())throw IOException("Cannot reset invalid translation source stage")
            AtomicFile(readyFile).delete()
            val remaining=item.length-cursor
            if(remaining>NexusPhoneBudget.spendable(dir))throw NexusBookEnglishStaging.Pending("Waiting for private translation source storage")
            fun checkpoint(){write(journal,JSONObject().put("binding",partialBinding).put("committed",cursor))}
            val lease=com.openlocal.office.core.FgActiveOriginalUse.read(c,exact.account,exact.path,exact.fsId)
            try{
                RandomAccessFile(partial,"rw").use{out->
                    out.setLength(cursor);out.seek(cursor)
                    var committed=cursor
                    checkpoint()
                    val deadline=android.os.SystemClock.elapsedRealtime()+150_000L
                    try{
                        while(cursor<item.length){
                            active(stop)
                            if(android.os.SystemClock.elapsedRealtime()>=deadline)throw NexusBookEnglishStaging.Pending("Temporary source acquisition will resume")
                            val count=minOf(RANGE.toLong(),item.length-cursor).toInt()
                            if(count.toLong()>NexusPhoneBudget.spendable(dir))throw NexusBookEnglishStaging.Pending("Waiting for private source storage")
                            val bytes=client.readOriginalVerificationRange(revision,cursor,count)
                            if(bytes.size!=count)throw IOException("Incomplete translation source range")
                            active(stop);out.write(bytes);cursor+=count
                            if(cursor-committed>=CHECKPOINT||cursor==item.length){
                                out.fd.sync();checkpoint();committed=cursor
                            }
                        }
                    }finally{
                        if(cursor>committed){out.fd.sync();checkpoint()}
                    }
                }
                check(cursor==item.length&&partial.length()==item.length)
                try{finish(partial,partialBinding)}catch(e:IllegalStateException){
                    discardBytes();throw IOException("Complete staged source differs from the verified original",e)
                }
            }finally{lease.close()}
        }
    }
    /** Actual final cloud publication validates the observed original
     * revision once, not every display-time readiness or upload block. A
     * verified relocation of the same original preserves its exact identity. */
    fun confirmForPublication(c:Context,registry:NexusRegistry,item:NexusRegistry.Item){
        val dir=directory(c,item)
        val proof=read(File(dir,"authority.json"))?:read(File(dir,"ready.json"))?:return // pre-existing ordinary translation verified the original directly
        val remote=remote(c,registry,item)?:throw NexusCloudRetention.SourceUnavailable()
        check(equal(proof.optJSONObject("binding"),binding(item,remote))&&proof.optBoolean("complete"))
        val client=FgTeraboxClient.forScope(c,remote.account)
        client.requireScope(remote.account)
        val pin=NexusViewerOriginalPin().bind(remote.account,remote.path,remote.length,null,client.selectedFileMetadata(remote.path))
        pin.requireRetained(remote.account,remote.path,remote.fsId,remote.length,remote.md5)
        val revision=pin.qualifiedRevision()
        check(revision.path!=proof.getString("path")||revision.modified==proof.getLong("modified")){"Source original revision changed before publication"}
    }
    fun release(c:Context,item:NexusRegistry.Item){
        val dir=directory(c,item)
        if(!dir.isDirectory)return
        NexusPublicationLock.withObjectLock(c.filesDir,"translation-source-stage",key(item),{Thread.currentThread().isInterrupted}){
            for(name in listOf("original","partial","partial.json","partial.json.bak","source-hash.json","source-hash.json.bak"))
                File(dir,name).delete()
            // Keep the small positive source receipt for final remote
            // publication, not the original bytes or any Library pin.
            Unit
        }
    }
    fun cleanup(c:Context){
        for(dir in root(c).listFiles().orEmpty()){
            if(Thread.currentThread().isInterrupted)return
            if(!File(dir,"original").isFile&&!File(dir,"partial").isFile)continue
            val row=read(File(dir,"ready.json"))?:read(File(dir,"partial.json"))?:continue
            val b=row.optJSONObject("binding")?:continue
            val source=b.optString("source");val location=b.optLong("location")
            if(location<=0||!source.matches(Regex("[a-f0-9]{64}")))continue
            val item=NexusRegistry(c).findLocation(location,source)?:continue
            val done=NexusTranslationQueue.DB(c).use{h->h.readableDatabase.rawQuery("""SELECT 1 FROM jobs j WHERE j.sha=? AND j.source_location=? AND j.run_token IS NULL
                AND (j.state='cancelled' OR EXISTS(SELECT 1 FROM reading_readiness r WHERE r.source=j.sha AND r.source_location=j.source_location
                    AND r.revision=j.model AND r.draft=j.output AND r.state='ready'))""",arrayOf(source,location.toString())).use{it.moveToFirst()}}
            if(done)runCatching{release(c,item)}
        }
    }
}
