package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Read acquisition for generated-content descriptor consumers. A metadata
 * row is not a byte proof. The verified descriptor owns the read lifetime;
 * callers either close it here or explicitly transfer ownership to the
 * framework. No pathname is lent out, and no authoritative generated
 * result is ever deleted or restored here. A missing local file may open
 * only through the independent exact remote-delivery descriptor route. */
internal class NexusGeneratedResultLease private constructor(
    val saved:NexusIntegratedResults.Saved,
    private var descriptor:ParcelFileDescriptor?,private val remote:Boolean=false
):Closeable{
    /** A same-process read-only random-access adapter for existing literal
     * verification code. The descriptor owns an already authenticated inode
     * (including an unlinked temporary cloud copy). Never return this path,
     * resolve its parent, pass it to another process, or use it for writes. */
    @Synchronized fun <T> inspect(c:Context,requested:Uri,signal:CancellationSignal?,
                                  block:(File,()->Unit)->T):T{
        require(requested==NexusIntegratedResults.uri(c,saved)){"Exact inspection locator required"}
        val held=checkNotNull(descriptor){"Generated result lease closed"}
        val before=NexusPrivateFileStamp(Os.fstat(held.fileDescriptor))
        val path=File("/proc/self/fd/"+held.fd)
        val master=NexusIntegratedResults.expectedLocalPath(c,saved)
        val receipt=File(master.parentFile,"receipt.json")
        val envelope=NexusPrivateFileStamp(Os.lstat(receipt.path))
        require(OsConstants.S_ISREG(envelope.mode)&&envelope.bytes>0)
        require(NexusGeneratedCloudResult.metadata(c,requested)==saved){"Generated result receipt changed"}
        fun current(){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Generated result inspection stopped")
            require(OsConstants.S_ISREG(before.mode)&&before.bytes==saved.bytes&&
                before==NexusPrivateFileStamp(Os.fstat(held.fileDescriptor))&&
                before==NexusPrivateFileStamp(Os.stat(path.path))){"Generated result inode changed"}
            require(NexusPrivateFileStamp(Os.lstat(receipt.path))==envelope){"Generated result receipt changed"}
            if(remote){
                val missing=try{Os.lstat(master.path);false}catch(e:android.system.ErrnoException){
                    if(e.errno==OsConstants.ENOENT)true else throw e
                }
                require(missing){"Local master reappeared"}
            }else require(before==NexusPrivateFileStamp(Os.lstat(master.path))){"Local generated original changed"}
        }
        current()
        val result=block(path,::current)
        require(NexusGeneratedCloudResult.metadata(c,requested)==saved){"Generated result receipt changed"}
        current()
        return result
    }

    @Synchronized fun transfer():ParcelFileDescriptor{
        val held=checkNotNull(descriptor){"Generated result lease closed"}
        descriptor=null
        return held
    }

    @Synchronized override fun close(){
        val held=descriptor
        descriptor=null
        held?.close()
    }

    companion object{
        private val verified=NexusGeneratedResultReadback<NexusPrivateFileStamp>()
        fun acquire(c:Context,requested:Uri,saved:NexusIntegratedResults.Saved,
                    signal:CancellationSignal?):NexusGeneratedResultLease{
            fun active(){
                signal?.throwIfCanceled()
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Result opening cancelled")
            }
            active()
            require(NexusGeneratedAudioPlayback.metadata(c,requested)==saved){"Generated result receipt changed"}
            if(NexusGeneratedCloudResult.missingLocal(c,saved))
                return NexusGeneratedResultLease(saved,NexusGeneratedCloudResult.open(c,requested,saved,signal),true)
            val file=NexusIntegratedResults.localFile(c,saved)
            // Refuse a replacement symlink or a FIFO between metadata
            // selection and descriptor acquisition. The actual held inode is
            // subsequently compared with lstat before and after readback.
            val raw=Os.open(file.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
                OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,0)
            val fd=try{ParcelFileDescriptor.dup(raw)}finally{Os.close(raw)}
            try{
                fun stamp():NexusPrivateFileStamp{
                    val held=NexusPrivateFileStamp(Os.fstat(fd.fileDescriptor))
                    require(OsConstants.S_ISREG(held.mode)&&held.bytes==saved.bytes&&
                        held==NexusPrivateFileStamp(Os.lstat(file.path))){"Retained result changed"}
                    return held
                }
                val before=stamp()
                val key="${saved.profile}/${saved.locator}/${saved.producer}/${saved.revision}/${saved.bytes}/${saved.sha}"
                verified.verify(key,before,before.reusable(System.currentTimeMillis()/1000L),{
                    require(NexusGeneratedAudioPlayback.metadata(c,requested)==saved&&
                        NexusIntegratedResults.localFile(c,saved)==file){"Retained result receipt changed"}
                    stamp()
                },{
                    val digest=MessageDigest.getInstance("SHA-256")
                    ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use{input->
                        val block=ByteArray(65536)
                        var bytes=0L
                        while(true){
                            active()
                            val size=input.read(block)
                            if(size<0)break
                            require(size>0&&size<=saved.bytes-bytes){"Retained result extent changed"}
                            digest.update(block,0,size);bytes+=size
                        }
                        require(bytes==saved.bytes&&NexusCorpusProtocol.hex(digest.digest())==saved.sha){"Retained result bytes changed"}
                    }
                },::active)
                Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_SET)
                active()
                return NexusGeneratedResultLease(saved,fd)
            }catch(failure:Throwable){
                try{fd.close()}catch(close:Exception){failure.addSuppressed(close)}
                throw failure
            }
        }
    }
}
