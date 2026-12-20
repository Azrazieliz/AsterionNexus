package com.asterion.videoflow

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/**
 * Crash-safe receipt for a completely finalized NATIVE staged media file.
 * Nonempty files from older releases or interrupted sessions are NOT proof
 * that all original bytes arrived. The receipt binds exact length and SHA256
 * to the finalized bytes and is never used as a web identity claim.
 */
internal object NativeMediaReceipt {
    /** Never buffer full originals. Compare the exact bytes published to
     * MediaStore against the bytes read from selected, validated staging.
     * A matching file length or HTTP 200 is not sufficient for a receipt.
     */
    internal fun copyAndDigest(input:InputStream,output:OutputStream):ByteArray {
        val hash=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(256*1024)
        while(true){
            val count=input.read(buffer)
            if(count<0)break
            if(count==0)continue
            output.write(buffer,0,count)
            hash.update(buffer,0,count)
        }
        output.flush()
        return hash.digest()
    }

    internal fun digestStream(input:InputStream):ByteArray {
        val hash=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(256*1024)
        while(true){
            val count=input.read(buffer)
            if(count<0)break
            if(count>0)hash.update(buffer,0,count)
        }
        return hash.digest()
    }

    internal fun matchesSavedCopy(input:InputStream,expected:ByteArray):Boolean =
        expected.size==32 && MessageDigest.isEqual(digestStream(input),expected)

    private fun digest(file:File,cancelled:()->Boolean):String {
        val d=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(131_072).use{input->
            val buffer=ByteArray(131_072)
            while(true){
                if(cancelled() || Thread.currentThread().isInterrupted)
                    throw CancellationException("Media readback paused")
                val size=input.read(buffer)
                if(size<0)break
                if(size>0)d.update(buffer,0,size)
            }
        }
        return d.digest().joinToString(""){"%02x".format(it)}
    }
    private fun payload(file:File,cancelled:()->Boolean):String =
        file.length().toString()+"|"+digest(file,cancelled)+"\n"

    private fun contentsMatch(media:File,receipt:File,mediaBytes:Long,receiptBytes:Long,
                              cancelled:()->Boolean):Boolean{
        if(mediaBytes<=0L||receiptBytes !in 67L..85L)return false
        val contents=receipt.readText(Charsets.US_ASCII)
        val parts=contents.trim().split('|')
        if(parts.size!=2||parts[0].toLongOrNull()!=mediaBytes||
            !parts[1].matches(Regex("[0-9a-f]{64}")))return false
        // The checksum is computed fresh: a resumed/stale/incomplete file
        // cannot impersonate the previous completed transfer.
        return contents==payload(media,cancelled)
    }

    fun matches(media:File,receipt:File,cancelled:()->Boolean={false}):Boolean=runCatching{
        media.isFile&&receipt.isFile&&contentsMatch(media,receipt,media.length(),receipt.length(),cancelled)
    }.getOrElse{if(it is CancellationException || it is Error)throw it else false}

    /** An unavailable provider-independent file read says nothing about
     * an accepted request's bytes. Only proven absence or mismatch can
     * trigger replacement; read failures must propagate to the same job. */
    private fun retainedLength(file:File):Long?=try{
        Files.readAttributes(file.toPath(),BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
            .takeIf{it.isRegularFile}?.size()
    }catch(_:NoSuchFileException){null}

    internal fun matchesRetainedSource(origin:File,expected:String):Boolean{
        val bytes=retainedLength(origin)?:return false
        if(bytes !in 64L..80L)return false
        return origin.readText(Charsets.US_ASCII).trim()==expected
    }

    internal fun matchesRetained(media:File,receipt:File,cancelled:()->Boolean={false}):Boolean{
        if(cancelled()||Thread.currentThread().isInterrupted)throw CancellationException("Media readback paused")
        val mediaBytes=retainedLength(media)?:return false
        val receiptBytes=retainedLength(receipt)?:return false
        return contentsMatch(media,receipt,mediaBytes,receiptBytes,cancelled)
    }

    /** Final byte ownership is recorded before renaming a completed part.
     * Only a matching, full transfer receipt may move a part on recovery;
     * the range ledger or the byte count alone is not a completion proof. */
    internal fun promote(part:File,destination:File,receipt:File,cancelled:()->Boolean={false}):Boolean{
        require(part.parentFile==destination.parentFile&&part.parentFile==receipt.parentFile)
        if(!matchesRetained(part,receipt,cancelled))return false
        if(cancelled())throw CancellationException("Media promotion paused")
        java.nio.file.Files.move(part.toPath(),destination.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        return true
    }

    fun write(media:File,receipt:File,cancelled:()->Boolean={false}){
        require(media.isFile && media.length()>0L){
            "Cannot attest an empty or missing original media file"
        }
        require(receipt.parentFile==media.parentFile){
            "Receipt must share the media staging directory"
        }
        val temporary=File(receipt.parentFile,receipt.name+".tmp")
        try {
            temporary.outputStream().use{
                it.write(payload(media,cancelled).toByteArray(Charsets.US_ASCII))
                it.fd.sync()
            }
            check(temporary.length()>0L){"Native media receipt was empty"}
            if(cancelled())throw CancellationException("Media receipt paused")
            java.nio.file.Files.move(temporary.toPath(),receipt.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }finally{temporary.delete()}
    }
}
