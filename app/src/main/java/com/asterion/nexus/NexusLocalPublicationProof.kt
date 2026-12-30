package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduBoundUpload
import com.azrael.pixivdumpsync.NduTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Local immutable content proof only, never a permission to publish,
 * evict, adopt a different source alias or claim remote verification.
 * Preserve complete source manifests and aligned digest progress across
 * worker interruption only for precisely unchanged app-private files. */
internal object NexusLocalPublicationProof {
    private fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Local publication proof stopped")
    }
    private fun hex(b:ByteArray)=b.joinToString(""){"%02x".format(it)}
    private fun hash(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b)
    private fun stampText(s:NexusPrivateFileStamp)=listOf(s.device,s.inode,s.bytes,s.mode.toLong(),s.links,
        s.modified,s.modifiedNs,s.changed,s.changedNs).joinToString(":")
    private fun precise(s:NexusPrivateFileStamp)=s.modifiedNs in 1L..999999999L&&s.changedNs in 1L..999999999L
    private fun file(c:Context,item:NexusRegistry.Item):File{
        require(item.sha256.matches(Regex("[0-9a-f]{64}"))&&item.length>0)
        val root=File(c.filesDir,"nexus-library/originals").canonicalFile
        return File(root,item.sha256)
    }
    private fun stat(file:File):NexusPrivateFileStamp?=try{NexusPrivateFileStamp(Os.lstat(file.path))}
        catch(e:ErrnoException){if(e.errno==OsConstants.ENOENT)null else throw IOException("Local original identity unavailable",e)}
    private fun open(file:File):FileInputStream{
        val raw=Os.open(file.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC,0)
        val held=try{ParcelFileDescriptor.dup(raw)}finally{Os.close(raw)}
        return ParcelFileDescriptor.AutoCloseInputStream(held)
    }
    private fun checkpoint(c:Context,sha:String,suffix:String):File{
        require(sha.matches(Regex("[0-9a-f]{64}"))&&suffix in setOf("manifest","digest"))
        val root=File(c.noBackupFilesDir,"nexus-local-publication-proof-v1/"+sha.take(2)).canonicalFile
        require(root.path.startsWith(c.noBackupFilesDir.canonicalPath+"/"))
        return File(root,sha+"."+suffix).also{require(it.canonicalFile==it)}
    }
    class Witness internal constructor(private val location:Long,private val sha:String,private val bytes:Long,
        private val name:String,private val mime:String,private val kind:String,private val account:String,
        private val path:String,private val md5:String,private val stamp:NexusPrivateFileStamp?){
        val absent get()=stamp==null
        /** No byte scan inside Registry's final write transaction. The
         * complete digest has already been proved for this held identity;
         * validate the selected location and actual current inode again.
         * A missing original is only true lstat ENOENT, never an IO failure. */
        fun requireCurrent(item:NexusRegistry.Item,file:File,checksum:String){
            require(location==item.locationId&&sha==item.sha256&&bytes==item.length&&name==item.displayName&&
                mime==item.mime&&kind==item.sourceKind&&account==item.accountKey&&md5==checksum&&
                file.canonicalPath==path){"Selected local publication source changed"}
            val actual=stat(file)
            if(stamp==null){require(actual==null){"Previously absent original reappeared"};return}
            require(actual==stamp&&OsConstants.S_ISREG(stamp.mode)&&stamp.bytes==bytes){"Local original changed after full proof"}
            open(file).use{input->require(stamp.current(input,file)){"Local original changed before admission"}}
        }
        internal fun mayReuse(item:NexusRegistry.Item,file:File,checksum:String):Boolean=
            stamp!=null&&precise(stamp)&&runCatching{requireCurrent(item,file,checksum);true}.getOrDefault(false)
    }
    private fun witness(item:NexusRegistry.Item,file:File,md5:String,stamp:NexusPrivateFileStamp?)=
        Witness(item.locationId,item.sha256,item.length,item.displayName,item.mime,item.sourceKind,item.accountKey,file.canonicalPath,md5,stamp)
    data class Prepared(val plan:NduBoundUpload.Plan,val witness:Witness)
    private fun readManifest(c:Context,item:NexusRegistry.Item,stamp:NexusPrivateFileStamp,chunk:Int):NduBoundUpload.Plan?{
        if(!stamp.reusable(System.currentTimeMillis()/1000L))return null
        return runCatching{
            val source=AtomicFile(checkpoint(c,item.sha256,"manifest"))
            val bytes=source.openRead().use{input->
                require(input.channel.size() in 1L..(2L*NduBoundUpload.MAX_JOURNAL_BYTES))
                input.readBytes()
            }
            val envelope=JSONObject(bytes.toString(Charsets.UTF_8))
            val payload=envelope.getString("payload")
            require(hex(hash(payload.toByteArray(Charsets.UTF_8)))==envelope.getString("seal"))
            val row=JSONObject(payload)
            require(row.getString("schema")=="nexus-local-publication-manifest/1"&&row.getString("stamp")==stampText(stamp)&&
                row.getString("sha256")==item.sha256&&row.getLong("bytes")==item.length&&row.getInt("chunk")==chunk)
            val parts=row.getJSONArray("parts")
            require(parts.length().toLong()==1L+(item.length-1L)/chunk)
            val roster=(0 until parts.length()).map{i->
                val p=parts.getJSONObject(i);val n=p.getInt("bytes");val md5=p.getString("md5");val sha=p.getString("sha256")
                require(n==minOf(chunk.toLong(),item.length-i.toLong()*chunk).toInt()&&n>0&&
                    md5.matches(Regex("[0-9a-f]{32}"))&&sha.matches(Regex("[0-9a-f]{64}")))
                NduBoundUpload.Part(n,md5,sha)
            }
            NduBoundUpload.Plan(item.length,row.getString("md5"),item.sha256,roster)
        }.getOrNull()
    }
    private fun saveManifest(c:Context,item:NexusRegistry.Item,stamp:NexusPrivateFileStamp,chunk:Int,plan:NduBoundUpload.Plan){
        if(!stamp.reusable(System.currentTimeMillis()/1000L))return
        val row=JSONObject().put("schema","nexus-local-publication-manifest/1").put("stamp",stampText(stamp))
            .put("sha256",plan.sha256).put("bytes",plan.bytes).put("chunk",chunk).put("md5",plan.md5)
            .put("parts",JSONArray(plan.parts.map{JSONObject().put("bytes",it.bytes).put("md5",it.md5).put("sha256",it.sha256)}))
        val payload=row.toString();val encoded=payload.toByteArray(Charsets.UTF_8)
        require(encoded.size<=NduBoundUpload.MAX_JOURNAL_BYTES)
        val bytes=JSONObject().put("payload",payload).put("seal",hex(hash(encoded))).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=2L*NduBoundUpload.MAX_JOURNAL_BYTES)
        val path=checkpoint(c,item.sha256,"manifest");val dir=checkNotNull(path.parentFile)
        require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val outbox=AtomicFile(path);val out=outbox.startWrite()
        try{out.write(bytes);out.fd.sync();outbox.finishWrite(out)}
        catch(t:Throwable){outbox.failWrite(out);throw t}
    }
    /** Current normal upload manifest = one complete local source study.
     * Reuse only its verified unchanged private inode and exact chunk roster.
     * Every subsequently transmitted part is still checked independently. */
    fun manifest(c:Context,item:NexusRegistry.Item,stop:()->Boolean,observe:(Long)->Unit):Prepared=
        NexusPublicationLock.withObjectLock(c.filesDir,"local-publication-proof",item.sha256,{stop()}){
            active(stop)
            val file=file(c,item)
            val chunk=NduTeraboxClient.chunkSizeFor(item.length)
            open(file).use{input->
                val stamp=NexusPrivateFileStamp(Os.fstat(input.fd))
                require(OsConstants.S_ISREG(stamp.mode)&&stamp.bytes==item.length&&stamp.current(input,file)){"Local original changed"}
                val cached=readManifest(c,item,stamp,chunk)
                active(stop)
                val plan=if(cached!=null){observe(item.length);cached}
                    else NduBoundUpload.scan(input.buffered(),item.length,chunk,stop,item.sha256,observe)
                active(stop);require(stamp.current(input,file)){"Local original changed during exact manifest"}
                if(cached==null)saveManifest(c,item,stamp,chunk,plan)
                Prepared(plan,witness(item,file,plan.md5,stamp))
            }
        }
    private class Binding(item:NexusRegistry.Item,md5:String,stamp:NexusPrivateFileStamp,file:File):NexusV11Readback.DigestBinding{
        private val sha=item.sha256
        private val checksum=md5
        override val extent=item.length
        override val binding=hash(("nexus-local-publication-digest/1\n"+sha+"\n"+md5+"\n"+file.canonicalPath+"\n"+stampText(stamp)).toByteArray(Charsets.UTF_8))
        override fun matches(digests:ByteArray)=digests.size==48&&hex(digests.copyOfRange(0,32))==sha&&hex(digests.copyOfRange(32,48))==checksum
    }
    /** Final source integrity evidence. Existing exact manifest proof can
     * eliminate the second scan. Otherwise resume the actual SHA+MD5 over
     * the same precise local file with no original bytes in the journal. */
    fun prepare(c:Context,item:NexusRegistry.Item,md5:String,prior:Witness?,stop:()->Boolean):Witness=
        NexusPublicationLock.withObjectLock(c.filesDir,"local-publication-proof",item.sha256,{stop()}){
            active(stop);require(md5.matches(Regex("[0-9a-f]{32}")))
            val file=file(c,item)
            val observed=stat(file)
            if(observed==null)return@withObjectLock witness(item,file,md5,null)
            require(OsConstants.S_ISREG(observed.mode)&&observed.bytes==item.length){"Damaged local original is not an absent file"}
            if(prior?.mayReuse(item,file,md5)==true)return@withObjectLock prior
            open(file).use{input->
                val stamp=NexusPrivateFileStamp(Os.fstat(input.fd))
                require(stamp==observed&&stamp.current(input,file)){"Local original changed"}
                val manifest=if(item.length<=NduBoundUpload.MAX_SOURCE_BYTES)
                    readManifest(c,item,stamp,NduTeraboxClient.chunkSizeFor(item.length)) else null
                if(manifest!=null&&manifest.md5==md5&&stamp.current(input,file))
                    return@use witness(item,file,md5,stamp)
                val journal=NexusV11Readback.Journal(checkpoint(c,item.sha256,"digest"),
                    Binding(item,md5,stamp,file),stamp.reusable(System.currentTimeMillis()/1000L))
                fun confirm(){active(stop);require(stamp.current(input,file)){"Local original changed during readback"}}
                journal.verify(stop,::confirm){offset->
                    confirm();input.channel.position(offset)
                    // Journal owns the logical stream lifetime, but the
                    // exact inode remains open for its final confirmation.
                    object:FilterInputStream(input){override fun close()=Unit}
                }
                confirm();witness(item,file,md5,stamp)
            }
        }
    /** Best-effort cleanup of derived digest/manifest records only, after
     * the ordinary publication receipt is durably committed. */
    fun forget(c:Context,sha:String){
        runCatching{
            val start=System.nanoTime()
            NexusPublicationLock.withObjectLock(c.filesDir,"local-publication-proof",sha,{
                Thread.currentThread().isInterrupted||System.nanoTime()-start>=1_000_000_000L
            }){
                AtomicFile(checkpoint(c,sha,"manifest")).delete()
                val digest=checkpoint(c,sha,"digest")
                if(digest.isFile)digest.delete()
                val next=File(digest.parentFile,digest.name+".new")
                if(next.canonicalFile==next&&next.isFile)next.delete()
                Unit
            }
        }
    }
}
