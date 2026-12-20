package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.content.Context
import java.io.EOFException
import java.io.FileInputStream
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
    private fun avif(head:ByteArray,total:Long):Boolean{
        if(head.size<16||!ascii(head,4,"ftyp"))return false
        val extent=(0..3).fold(0L){n,i->(n shl 8) or (head[i].toLong() and 255L)}
        if(extent<16L||extent>total||(extent-16L)%4L!=0L)return false
        fun brand(offset:Int)=ascii(head,offset,"avif")||ascii(head,offset,"avis")
        if(brand(8))return true
        val visible=minOf(extent,head.size.toLong()).toInt()
        return (16..(visible-4) step 4).any(::brand)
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
            "zip","cbz","epub","apk","unitypackage" ->
                (first(head,0x50,0x4b,0x03,0x04) ||
                    first(head,0x50,0x4b,0x05,0x06)) && zipFooter(tail)
            "7z" -> first(head,0x37,0x7a,0xbc,0xaf,0x27,0x1c)
            "rar" -> first(head,0x52,0x61,0x72,0x21,0x1a,0x07)
            "png" -> first(head,0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a)
            "jpg","jpeg" -> first(head,0xff,0xd8,0xff)
            "gif" -> ascii(head,0,"GIF87a") || ascii(head,0,"GIF89a")
            "webp" -> ascii(head,0,"RIFF") && ascii(head,8,"WEBP")
            "avif" -> avif(head,total)
            "mp4","m4a","m4v","mov" -> ascii(head,4,"ftyp")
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
        val uri=runCatching{manager.getUriForDownloadedFile(id)}.getOrNull()
            ?:return unavailable("DownloadManager returned no saved original")
        val receipt=expectedSize(verifyUri(context,uri,filename),expectedBytes)
        if(!receipt.valid)return receipt
        val format=com.azrael.galleryflow.AdaptiveFileFormat.fromName(filename)?:return receipt
        if(DirectRetryVault.find(context,id)?.staged!=true)return receipt
        // New specialist originals acquired by Android's resumable downloader
        // must pass the same structural checks as GalleryFlow before the
        // durable cloud outbox sees them. The file is already privately
        // staged; never make a second huge temporary copy.
        val descriptor=try{context.contentResolver.openFileDescriptor(uri,"r")}
            catch(_:java.io.IOException){null}
            catch(_:SecurityException){null}
            ?:return unavailable("Staged specialist original unavailable")
        return descriptor.use{
            val file=java.io.File("/proc/self/fd/"+it.fd)
            val extent=it.statSize
            if(extent<0L)return@use unavailable("Staged specialist extent unavailable")
            if(extent!=receipt.bytes)return@use failed("Staged original length changed",receipt.bytes)
            // File.length() returns zero on stat errors; that is not proof
            // that a completed Android download was truncated.
            val fileExtent=try{Files.size(file.toPath())}
                catch(_:IOException){return@use unavailable("Staged specialist extent unavailable")}
                catch(_:SecurityException){return@use unavailable("Staged specialist extent unavailable")}
            if(fileExtent!=receipt.bytes)return@use failed("Staged original length changed",receipt.bytes)
            verifyStructure(receipt){format.verifyFile(file)}
        }
    }
    /** Also validate already-persisted MediaStore originals before passing
     * them to Rounder. No queued request or cloud-upload receipt is implied.
     */
    fun verifyUri(context:Context,uri:android.net.Uri,filename:String):Check {
        if(uri.scheme!="content")return failed("Untrusted original URI")
        return runCatching {
            context.contentResolver.openFileDescriptor(uri,"r")?.use{descriptor->
                val length=descriptor.statSize
                if(length<0L)return@use unavailable("Original extent unavailable")
                if(length==0L)return@use failed("Missing or unreadable saved bytes",length)
                FileInputStream(descriptor.fileDescriptor).use{input->
                    val probe=if(com.azrael.galleryflow.AdaptiveFileFormat.fromName(filename)!=null)
                        192L*1024 else 512L
                    val head=ByteArray(minOf(probe,length).toInt())
                    var got=0
                    while(got<head.size){
                        val n=input.read(head,got,head.size-got)
                        if(n<0)break
                        got+=n
                    }
                    val ext=filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val zip=ext in setOf("zip","cbz","epub","apk","unitypackage")
                    val trailer=if(zip){
                        // Android DownloadManager's descriptor is a seekable
                        // persisted file. Fail closed for ZIPs if seeking fails.
                        val n=minOf(length,65557L).toInt()
                        input.channel.position(length-n)
                        val tail=ByteArray(n)
                        var index=0
                        while(index<n){
                            val count=input.read(tail,index,n-index)
                            if(count<0)break
                            index+=count
                        }
                        tail.copyOf(index)
                    }else ByteArray(0)
                    inspect(filename,head.copyOf(got),trailer,length)
                }
            }?:unavailable("Saved original not accessible")
        }.getOrElse{unavailable("Saved-file verification unavailable: "+
            (it.javaClass.simpleName))}
    }
}
