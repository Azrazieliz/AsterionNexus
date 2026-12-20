package com.azrael.galleryflow

import android.content.Context
import android.util.AtomicFile
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusRegistry
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.security.MessageDigest

/** Private temporary acquisition checkpoint. It is not a second Library.
 * A receipt belongs to one exact admitted selection. The bytes are forced
 * before publication of the receipt; a failed handoff retains the original.
 * Successful registry recovery also cleans a checkpoint left by process death.
 */
internal class GalleryTransferJournal private constructor(
    private val dir:File, private val binding:String,
    private val handle:RandomAccessFile, private val lock:FileLock
):Closeable{
    data class Receipt(val name:String,val mime:String,val bytes:Long,val sha:String)
    val payload=File(dir,"original.part")
    // No receiver or range resume ever writes this name. Only a
    // completed, verified payload may be atomically renamed here, so a
    // crash with the Registry's hard link cannot expose its inode to a
    // future truncation or re-download of the same selection.
    private val sealed=File(dir,"verified-original")
    private val record=AtomicFile(File(dir,"verified.json"))
    private val partialRecord=AtomicFile(File(dir,"partial.json"))
    private val validationRecord=AtomicFile(File(dir,"validating.json"))
    private var committed=false
    data class Resume(val pin:GalleryRangePin,val chunks:MutableList<String>,
                      val digest:MessageDigest,val prefix:ByteArray,
                      val tailBytes:Long,val tailDigest:MessageDigest)
    // File.exists/isFile and AtomicFile's FileNotFoundException also cover
    // local read failures. Only an observed missing entry may become a miss.
    private fun attributes(file:File):BasicFileAttributes?=try{
        Files.readAttributes(file.toPath(),BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
    }catch(_:NoSuchFileException){null}
    private fun length(file:File):Long?=attributes(file)?.takeIf{it.isRegularFile}?.size()
    private fun backup(file:AtomicFile)=File(file.baseFile.path+".bak")
    private fun hasRecord(file:AtomicFile)=attributes(file.baseFile)!=null||attributes(backup(file))!=null
    private fun json(file:AtomicFile):JSONObject?{
        val bytes=try{file.readFully()}catch(e:FileNotFoundException){
            if(hasRecord(file))throw IOException("Saved Gallery checkpoint is not readable",e)
            return null
        }
        // A legacy backup still present after openRead was not restored.
        // Do not mistake the possibly stale base for the retained checkpoint.
        if(attributes(backup(file))!=null)throw IOException("Saved Gallery checkpoint backup was not restored")
        return try{JSONObject(bytes.toString(Charsets.UTF_8))}
        catch(_:org.json.JSONException){null}
    }
    private fun atomic(file:AtomicFile,data:JSONObject){
        val out=file.startWrite()
        try{out.write(data.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
    }
    /** Full chunks and, on interruption, at most one short suffix have
     * individual forced SHA-256 receipts. Bytes beyond them never resume.
     * Old records without a suffix retain their exact prior meaning. */
    fun partial(check:()->Unit):Resume?{
        check()
        val saved=json(partialRecord)?:run{complete();return null}
        val hashes=saved.optJSONArray("chunks")
        val tag=saved.optString("etag")
        val url=saved.optString("urlHash")
        val total=saved.optLong("total",-1)
        val count=hashes?.length()?:0
        val tail=saved.optLong("tailBytes",0L)
        val tailHash=saved.optString("tailSha")
        val offset=count.toLong()*CHUNK_BYTES+tail
        if(saved.optString("binding")!=binding||!GalleryRangePolicy.strong(tag)||
            !url.matches(Regex("[0-9a-f]{64}"))||hashes==null||count !in 0..MAX_CHUNKS||
            tail !in 0L until CHUNK_BYTES||
            (if(tail==0L)tailHash.isNotEmpty() else !tailHash.matches(Regex("[0-9a-f]{64}")))||
            offset<=0L||offset>=total||(length(payload)?:-1L)<offset){
            complete();return null
        }
        val chunks=ArrayList<String>(count)
        for(i in 0 until count){
            val hash=hashes.optString(i)
            if(!hash.matches(Regex("[0-9a-f]{64}"))){complete();return null}
            chunks.add(hash)
        }
        val digest=MessageDigest.getInstance("SHA-256")
        // MessageDigest.clone is not required on Android. Rebuild only
        // this last, bounded chunk's continuation while verifying its hash.
        val tailDigest=MessageDigest.getInstance("SHA-256")
        val prefix=ByteArray(OriginalPayloadVerifier.PREFIX_BYTES)
        var prefixSize=0
        val buf=ByteArray(128*1024)
        var valid=true
        RandomAccessFile(payload,"rw").use{input->
            val currentLength=input.length()
            if(currentLength<offset){valid=false;return@use}
            if(currentLength>offset){input.setLength(offset);input.fd.sync()}
            for(i in 0 until count+(if(tail>0)1 else 0)){
                val suffix=i==count
                val chunk=MessageDigest.getInstance("SHA-256")
                var remaining=if(suffix)tail else CHUNK_BYTES
                while(remaining>0){
                    check()
                    val n=input.read(buf,0,minOf(remaining,buf.size.toLong()).toInt())
                    if(n<=0){valid=false;break}
                    if(prefixSize<prefix.size){
                        val copied=minOf(n,prefix.size-prefixSize)
                        buf.copyInto(prefix,prefixSize,0,copied);prefixSize+=copied
                    }
                    if(suffix)tailDigest.update(buf,0,n)
                    chunk.update(buf,0,n);digest.update(buf,0,n);remaining-=n
                }
                if(!valid||hex(chunk.digest())!=(if(suffix)tailHash else chunks[i])){valid=false;break}
            }
        }
        if(!valid){complete();return null}
        check()
        return Resume(GalleryRangePin(offset,total,tag,url),chunks,digest,prefix,tail,tailDigest)
    }
    fun checkpoint(pin:GalleryRangePin,chunks:List<String>,tailBytes:Long=0,tailSha:String?=null){
        require(chunks.size<=MAX_CHUNKS&&tailBytes in 0L until CHUNK_BYTES)
        require(if(tailBytes==0L)tailSha==null else tailSha?.matches(Regex("[0-9a-f]{64}"))==true)
        val offset=chunks.size.toLong()*CHUNK_BYTES+tailBytes
        require(offset>pin.offset&&offset<pin.total&&payload.length()==offset&&GalleryRangePolicy.strong(pin.etag))
        atomic(partialRecord,JSONObject().put("binding",binding).put("total",pin.total)
            .put("etag",pin.etag).put("urlHash",pin.urlHash).put("chunks",JSONArray(chunks))
            .apply{if(tailBytes>0L){put("tailBytes",tailBytes);put("tailSha",tailSha)}})
    }
    private fun receipt(saved:JSONObject):Receipt?{
        val value=Receipt(saved.optString("name"),saved.optString("mime"),saved.optLong("bytes",-1),saved.optString("sha"))
        return value.takeIf{saved.optString("binding")==binding && it.bytes>0L &&
            it.sha.matches(Regex("[0-9a-f]{64}")) && it.name.isNotBlank() && it.mime.isNotBlank()}
    }

    /** Existing transport receipts remain readable after a process died
     * during the durable Library/outbox handoff. */
    fun verifiedFile():File=if(attributes(sealed)!=null)sealed else payload

    private fun matches(file:File,expected:Receipt,check:()->Unit):Boolean{
        if(length(file)!=expected.bytes)return false
        val digest=MessageDigest.getInstance("SHA-256")
        var read=0L
        var checked=0L
        Files.newInputStream(file.toPath(),LinkOption.NOFOLLOW_LINKS).use{input->
            val buffer=ByteArray(256*1024)
            while(true){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Original verification cancelled")
                val n=input.read(buffer);if(n<0)break;if(n==0)continue
                if(n>expected.bytes-read)return false
                digest.update(buffer,0,n);read+=n
                if(read-checked>=4L*1024*1024){check();checked=read}
            }
        }
        check()
        return read==expected.bytes&&length(file)==expected.bytes&&hex(digest.digest())==expected.sha
    }

    fun recover(check:()->Unit):Receipt?{
        check()
        val saved=json(record)?:run{
            // A ready inode with no authentic matching receipt cannot be
            // used as the new .part, even if a separate partial record exists.
            if(attributes(sealed)!=null)complete()
            return null
        }
        val expected=receipt(saved)
        val file=verifiedFile()
        if(expected==null||!matches(file,expected,check)){complete();return null}
        check()
        committed=true
        return expected
    }

    /** Forced transport bytes are not a completed book. Keep a separate
     * receipt so a resumed validation need not open the publisher again. */
    fun preserveForValidation(expected:Receipt){
        require(!committed&&attributes(sealed)==null&&length(payload)==expected.bytes&&expected.bytes>0&&
            expected.sha.matches(Regex("[0-9a-f]{64}")))
        val proof=JSONObject().put("binding",binding).put("name",expected.name).put("mime",expected.mime)
            .put("bytes",expected.bytes).put("sha",expected.sha)
        atomic(validationRecord,proof)
        if(json(validationRecord)?.let(::receipt)!=expected)
            throw IOException("Complete book validation receipt could not be retained")
    }

    fun pendingValidation(check:()->Unit):Receipt?{
        check()
        val saved=json(validationRecord)?:return null
        val expected=receipt(saved)
        if(expected==null||!matches(payload,expected,check)){
            // A separately verified strong range may still be useful.
            validationRecord.delete()
            return null
        }
        check()
        return expected
    }

    data class Seal(val key:String,val binding:String)

    fun seal(received:Receipt,route:NexusRegistry.GalleryRoute,source:String,check:()->Unit):Seal{
        check()
        require(committed&&route.originKey==NexusOriginalStore.sourceKey(source))
        val saved=checkNotNull(json(record))
        require(receipt(saved)==received)
        val admission=NexusOriginalStore.galleryIntakeBinding(route.originKey,route.category,route.accountScope,route.destination,route.folderObject)
        require(!saved.has("intake")||saved.optString("intake")==admission){"Retained download destination changed"}
        if(!saved.has("intake"))atomic(record,saved.put("intake",admission))
        check()
        if(verifiedFile()==payload){
            require(Files.isRegularFile(payload.toPath(),LinkOption.NOFOLLOW_LINKS)&&payload.length()==received.bytes)
            Files.move(payload.toPath(),sealed.toPath(),StandardCopyOption.ATOMIC_MOVE)
        }
        require(Files.isRegularFile(sealed.toPath(),LinkOption.NOFOLLOW_LINKS)&&sealed.length()==received.bytes)
        check()
        return Seal(dir.name,binding)
    }

    fun commit(receipt:Receipt){
        require(Files.notExists(sealed.toPath(),LinkOption.NOFOLLOW_LINKS)&&
            Files.isRegularFile(payload.toPath(),LinkOption.NOFOLLOW_LINKS)&&payload.length()==receipt.bytes&&receipt.bytes>0&&
            receipt.sha.matches(Regex("[0-9a-f]{64}")))
        val data=JSONObject().put("binding",binding).put("name",receipt.name).put("mime",receipt.mime)
            .put("bytes",receipt.bytes).put("sha",receipt.sha).toString().toByteArray(Charsets.UTF_8)
        atomic(record,JSONObject(data.toString(Charsets.UTF_8)))
        committed=true
        partialRecord.delete();validationRecord.delete()
    }
    fun discardUncommitted(){
        if(committed)return
        // Cleanup is optional; do not hide the original failure or delete
        // bytes when either completed or partial evidence may still exist.
        val absent=try{!hasRecord(record)&&!hasRecord(partialRecord)&&!hasRecord(validationRecord)}catch(_:IOException){false}
        if(absent){record.delete();payload.delete()}
    }
    fun replacementOpened(){
        check(!committed&&Files.notExists(sealed.toPath(),LinkOption.NOFOLLOW_LINKS)&&
            Files.isRegularFile(payload.toPath(),LinkOption.NOFOLLOW_LINKS)&&payload.length()==0L)
        partialRecord.delete()
    }
    fun complete(){
        record.delete();partialRecord.delete();validationRecord.delete()
        // Removing the private alias never unlinks the Registry's independent name.
        sealed.delete();payload.delete();committed=false
    }
    override fun close(){try{lock.release()}finally{handle.close()}}
    companion object{
        const val CHUNK_BYTES=8L*1024*1024
        private const val MAX_CHUNKS=65_536
        private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
        private fun hash(value:String)=hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
        internal fun identity(media:MediaRef):String=hash(JSONArray().put(media.source.wireName)
            .put(media.galleryStableId).put(media.stableId).put(media.normalizedUrl)
            .put(media.referer).put(media.kind.name).put(media.mimeHint)
            .put(media.provider).put(media.archivePassword).put(media.archiveVideosOnly)
            .put(media.expectedArchivePhotos).put(media.expectedOriginalWidth).put(media.expectedOriginalHeight)
            .put(media.expectedOriginalBytes).put(media.publicationArea).apply{
                // Preserve stable item/hold keys. A fresh selection may not
                // adopt unfinished or verified-but-unpublished bytes from
                // a different publisher revision at the same address.
                media.observedTag?.let{put(it)}
                if(media.illustratedPages.any{it.observedTag!=null})
                    put(JSONArray(media.illustratedPages.map{identity(it)}))
            }.toString())
        fun open(context:Context,media:MediaRef):GalleryTransferJournal{
            val root=File(context.noBackupFilesDir,"nexus-gallery-transfer-v1")
            val key=hash(JSONArray().put(media.source.wireName).put(media.galleryStableId).put(media.stableId).toString())
            val locks=File(root,"locks")
            require(locks.isDirectory||locks.mkdirs()){"Transfer checkpoint storage unavailable"}
            val handle=RandomAccessFile(File(locks,key.take(4)+".lock"),"rw")
            try{
                val lock=try{handle.channel.tryLock()}catch(_:OverlappingFileLockException){null}
                    ?:throw IOException("Selected transfer checkpoint is in use")
                try{
                    val dir=File(root,key)
                    require(dir.isDirectory||dir.mkdirs()){"Transfer checkpoint directory unavailable"}
                    return GalleryTransferJournal(dir,identity(media),handle,lock)
                }catch(e:Throwable){lock.release();throw e}
            }catch(e:Throwable){handle.close();throw e}
        }
    }
}
