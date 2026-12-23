package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import com.azrael.galleryflow.OriginalPayloadVerifier
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.zip.ZipException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.CancellationException
import java.util.Locale

/**
 * Verify the actual bytes downloaded by Android DownloadManager before a job
 * becomes a durable completed original. STATUS_SUCCESSFUL only means the
 * system HTTP transfer ended, not that the response is the requested file.
 *
 * The validator reads a small header and ZIP trailer through the downloaded
 * file descriptor; never loads a large video, model or archive into memory.
 */
internal object OriginalFileReceipt {
    data class Check(val valid:Boolean,val reason:String,val bytes:Long=0L,val retryRead:Boolean=false,val accessPage:Boolean=false)
    private fun unavailable(why:String)=Check(false,why,retryRead=true)
    private fun failed(why:String,n:Long=0L)=Check(false,why,n)
    private fun first(bytes:ByteArray,vararg values:Int):Boolean =
        bytes.size>=values.size && values.indices.all{
            (bytes[it].toInt() and 255)==values[it]
        }
    private fun ascii(bytes:ByteArray,offset:Int,text:String):Boolean =
        bytes.size>=offset+text.length &&
            text.indices.all{(bytes[offset+it].toInt() and 255)==text[it].code}
    private fun zipFooter(bytes:ByteArray):Boolean {
        // EOCD can have a maximum 65535-byte comment. A local ZIP header alone
        // accepts truncated or HTML-wrapped archives; the trailer is required.
        if(bytes.size<22)return false
        for(i in bytes.size-22 downTo 0){
            if((bytes[i].toInt() and 255)!=0x50 ||
                (bytes[i+1].toInt() and 255)!=0x4b ||
                (bytes[i+2].toInt() and 255)!=0x05 ||
                (bytes[i+3].toInt() and 255)!=0x06)continue
            val comment=(bytes[i+20].toInt() and 255) or
                ((bytes[i+21].toInt() and 255) shl 8)
            if(i+22+comment==bytes.size)return true
        }
        return false
    }
    /** A complete simple WebP can be below the generic 64-byte floor.
     * Permit only a fully present RIFF with one complete image chunk here.
     * The staged-original path still performs normal Android image decode. */
    private fun shortWebp(head:ByteArray,total:Long):Boolean{
        if(total !in 26L..63L||head.size.toLong()!=total||
            !ascii(head,0,"RIFF")||!ascii(head,8,"WEBP"))return false
        fun little(offset:Int,count:Int):Long=(0 until count).fold(0L){n,i->
            n or ((head[offset+i].toLong() and 255L) shl (8*i))
        }
        val chunk=little(16,4)
        if(8L+little(4,4)!=total||20L+chunk+(chunk and 1L)!=total||
            (chunk and 1L)!=0L&&head.last()!=0.toByte())return false
        return when{
            ascii(head,12,"VP8L")->chunk>5L&&head[20]==0x2f.toByte()&&(little(21,4) shr 29)==0L
            ascii(head,12,"VP8 ")->{
                if(chunk<=10L)return false
                val frame=little(20,3)
                val firstPartition=frame shr 5
                (frame and 1L)==0L&&firstPartition>0L&&10L+firstPartition<=chunk&&
                    little(23,3)==0x2a019dL&&(little(26,2) and 0x3fffL)>0L&&
                    (little(28,2) and 0x3fffL)>0L
            }
            else->false
        }
    }
    internal fun inspect(filename:String,head:ByteArray,
                         tail:ByteArray,total:Long):Check {
        val prefix=String(head.take(300).toByteArray(),Charsets.UTF_8)
            .trimStart('\uFEFF',' ','\r','\n','\t').lowercase(Locale.ROOT)
        if(prefix.startsWith("<!doctype html") || prefix.startsWith("<html") ||
            prefix.startsWith("<head") || prefix.startsWith("<?xml") ||
            prefix.startsWith("<error") || prefix.startsWith("{\"error\"") ||
            prefix.startsWith("{\"message\"") ||
            prefix.startsWith("access denied") ||
            prefix.startsWith("forbidden")){
            return Check(false,"Provider returned an HTML/XML error or access page",total,accessPage=true)
        }
        val ext=filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if(total<64L){
            if(ext=="webp"&&shortWebp(head,total))
                return Check(true,"Verified downloaded original signature",total)
            return failed("Empty or truncated original",total)
        }
        if(head.size<8)return failed("Empty or truncated original",total)
        val ok=when(ext){
            "zip","cbz","epub","apk" ->
                (first(head,0x50,0x4b,0x03,0x04) ||
                    first(head,0x50,0x4b,0x05,0x06)) && zipFooter(tail)
            "unitypackage" -> com.azrael.galleryflow.UnityPackageOriginal.matchesPrefix(head)
            "7z" -> first(head,0x37,0x7a,0xbc,0xaf,0x27,0x1c)
            "rar" -> first(head,0x52,0x61,0x72,0x21,0x1a,0x07)
            "png" -> first(head,0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a)
            "jpg","jpeg" -> first(head,0xff,0xd8,0xff)
            "gif" -> ascii(head,0,"GIF87a") || ascii(head,0,"GIF89a")
            "webp" -> ascii(head,0,"RIFF") && ascii(head,8,"WEBP")
            "avif" -> OriginalPayloadVerifier.avif(head,head.size,total)
            "mp4","m4a","m4v","mov" -> OriginalPayloadVerifier.bmffSignature(head,head.size,total)=="mp4"
            "webm","mkv" -> first(head,0x1a,0x45,0xdf,0xa3)
            "avi" -> ascii(head,0,"RIFF") && ascii(head,8,"AVI ")
            "mp3" -> ascii(head,0,"ID3") ||
                (head.size>=2 && (head[0].toInt() and 255)==0xff &&
                    (head[1].toInt() and 0xe0)==0xe0)
            "flac" -> ascii(head,0,"fLaC")
            "ogg","opus" -> ascii(head,0,"OggS")
            "wav" -> ascii(head,0,"RIFF") && ascii(head,8,"WAVE")
            "pdf" -> ascii(head,0,"%PDF-")
            "psd" -> ascii(head,0,"8BPS")
            "blend" -> ascii(head,0,"BLENDER")
            "glb" -> ascii(head,0,"glTF")
            "fbx" -> ascii(head,0,"Kaydara FBX Binary  ") ||
                prefix.startsWith("; fbx ")
            "pmx" -> ascii(head,0,"PMX ")
            "pmd" -> ascii(head,0,"Pmd")
            "vrm" -> ascii(head,0,"glTF")
            "gltf","obj","stl" -> com.azrael.galleryflow.AdaptiveFileFormat.fromName(filename)
                ?.matchesPrefix(head)==true
            "json","vmd","vpd","moc3","kra","clip",
            "rpa","rpy","pak","xp3","bin","torrent","model3.json",
            "motion3.json","physics3.json" -> !prefix.startsWith("<")
            else -> !prefix.startsWith("<") && total>=1024L
        }
        return if(ok)Check(true,"Verified downloaded original signature",total)
        else failed("Downloaded bytes do not match the requested original format",total)
    }
    /** Independently compare the persisted file's length to the HTTP transfer
     * size when Android reports it. A plausible header is not a complete file.
     */
    internal fun expectedSize(check:Check,declared:Long):Check=
        if(check.valid && declared>0L && check.bytes!=declared)
            failed("Original is incomplete: saved bytes differ from expected transfer size",
                check.bytes)
        else check

    /** Stopping an inspection says nothing about the retained file's content. */
    internal fun verifyStructure(receipt:Check,inspect:()->Unit):Check {
        if(!receipt.valid)return receipt
        fun interrupted()=Check(false,"Original verification interrupted",receipt.bytes,retryRead=true)
        if(Thread.currentThread().isInterrupted)return interrupted()
        return try{
            inspect()
            if(Thread.currentThread().isInterrupted)interrupted() else receipt
        }catch(failure:Exception){
            val causes=generateSequence<Throwable>(failure){it.cause}.take(8).toList()
            if(causes.any{it is InterruptedException})Thread.currentThread().interrupt()
            if(Thread.currentThread().isInterrupted||causes.any{it is InterruptedIOException||
                it is ClosedByInterruptException||it is CancellationException})interrupted()
            else if(causes.none{it is ZipException||it is EOFException}&&
                causes.any{it is IOException||it is SecurityException}){
                // Local storage/open failures do not disprove the retained
                // original. Retry this descriptor, not the publisher.
                Check(false,"Staged specialist original could not be read",receipt.bytes,retryRead=true)
            }else failed("Invalid specialist original: "+
                (failure.message?:failure.javaClass.simpleName).take(160),receipt.bytes)
        }
    }

    fun verify(context:Context,manager:DownloadManager,id:Long,
               filename:String,expectedBytes:Long=-1L):Check {
        return withDownloadedFile(manager,id,filename,expectedBytes,
            DirectRetryVault.find(context,id)?.staged==true){_,_->}
    }

    /** DownloadProvider already exposes an owned, seekable descriptor. Use
     * that same file for the receipt and the handoff so provider URI reopening
     * cannot strand a completed transfer or select a different staging object. */
    internal fun withDownloadedFile(manager:DownloadManager,id:Long,filename:String,
                                    expectedBytes:Long,verifySpecialist:Boolean,
                                    accept:(ParcelFileDescriptor,Long)->Unit):Check {
        val descriptor=try{manager.openDownloadedFile(id)}
            catch(_:IOException){return unavailable("DownloadManager original unavailable")}
            catch(_:SecurityException){return unavailable("DownloadManager original unavailable")}
        return descriptor.use{
            val base=expectedSize(verifyDescriptor(it,filename),expectedBytes)
            val format=com.azrael.galleryflow.AdaptiveFileFormat.fromName(filename)
            val receipt=if(base.valid&&verifySpecialist&&format!=null){
                val file=java.io.File("/proc/self/fd/"+it.fd)
                val extent=try{Files.size(file.toPath())}
                    catch(_:IOException){return@use unavailable("Staged specialist extent unavailable")}
                    catch(_:SecurityException){return@use unavailable("Staged specialist extent unavailable")}
                if(extent!=base.bytes)return@use failed("Staged original length changed",base.bytes)
                verifyStructure(base){format.verifyFile(file)}
            }else base
            if(receipt.valid)accept(it,receipt.bytes)
            receipt
        }
    }

    /** Also validate already-persisted MediaStore originals before passing
     * them to Rounder. No queued request or cloud-upload receipt is implied.
     */
    fun verifyUri(context:Context,uri:android.net.Uri,filename:String):Check {
        if(uri.scheme!="content")return failed("Untrusted original URI")
        return runCatching {
            context.contentResolver.openFileDescriptor(uri,"r")?.use{
                verifyDescriptor(it,filename)
            }?:unavailable("Saved original not accessible")
        }.getOrElse{unavailable("Saved-file verification unavailable: "+
            (it.javaClass.simpleName))}
    }

    private fun verifyDescriptor(descriptor:ParcelFileDescriptor,filename:String):Check{
        val length=descriptor.statSize
        if(length<0L)return unavailable("Original extent unavailable")
        if(length==0L)return failed("Missing or unreadable saved bytes",length)
        fun readAt(offset:Long,size:Int):ByteArray {
            val bytes=ByteArray(size)
            var cursor=0
            while(cursor<size){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
                val count=Os.pread(descriptor.fileDescriptor,bytes,cursor,size-cursor,offset+cursor)
                if(count<=0)throw EOFException("Retained original extent changed")
                cursor+=count
            }
            return bytes
        }
        return try{
            val probe=if(com.azrael.galleryflow.AdaptiveFileFormat.fromName(filename)!=null)
                192L*1024 else 512L
            val header=readAt(0,minOf(probe,length).toInt())
            val ext=filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val tail=if(ext in setOf("zip","cbz","epub","apk")){
                val count=minOf(length,65557L).toInt()
                readAt(length-count,count)
            }else ByteArray(0)
            if(descriptor.statSize!=length)unavailable("Retained original extent changed")
            else inspect(filename,header,tail,length)
        }catch(_:android.system.ErrnoException){unavailable("Saved original could not be read")}
        catch(_:IOException){unavailable("Saved original could not be read")}
        catch(_:SecurityException){unavailable("Saved original could not be read")}
    }
}
