package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.function.BooleanSupplier

/**
 * Read-only generated artwork, model, movie poster, recording or manuscript
 * delivery. A native master is not replaceable by an arbitrary equal-hash
 * Library file; only its own ordinary byte-identical output and the certified
 * remote survivor of that output may reopen a positively absent local file.
 * Neither listing nor this descriptor path changes the receipt, republishes,
 * restores a master, deletes a master, or grants editing/learning authority.
 */
internal object NexusGeneratedCloudResult {
    private data class Origin(val kind:String,val key:String,val mime:String,val category:String)
    private fun origin(saved:NexusIntegratedResults.Saved):Origin?{
        val key=saved.locator+"/"+saved.sha
        return when {
            saved.profile in setOf("E01","E02")&&saved.mime=="image/png"&&saved.file.endsWith(".png")->
                Origin("nexus-artwork","artwork/1/"+key,"image/png","images")
            saved.profile=="E03"&&saved.mime==NexusGeometryRetained.MIME&&saved.file==NexusGeometryRetained.FILE->
                Origin("nexus-geometry","geometry/1/"+key,saved.mime,"originals")
            saved.profile=="E04"&&saved.mime=="image/apng"&&saved.file.endsWith(".apng")->
                Origin("nexus-animation","animation/1/"+key+"/APNG","image/apng","images")
            saved.profile in setOf("E05","E06")&&
                ((saved.file.endsWith(".wav")&&NexusSoundLibrary.audioMime(saved.mime)=="audio/wav")||
                 (saved.file.endsWith(".flac")&&NexusSoundLibrary.audioMime(saved.mime)=="audio/flac"))->
                Origin("nexus-sound",(if(saved.profile=="E06")"voice/1/" else "sound/1/")+key,
                    checkNotNull(NexusSoundLibrary.audioMime(saved.mime)),"audio")
            saved.profile=="E07"&&saved.mime=="text/plain"&&saved.file=="output-0.txt"->
                Origin("nexus-writing","writing/1/"+key,"text/plain","originals")
            else->null
        }
    }

    /** lstat, not File.exists(): an unreadable, malformed, nonregular or
     * dangling-symlink master must never grant remote substitution. */
    internal fun missingLocal(c:Context,saved:NexusIntegratedResults.Saved):Boolean{
        val path=NexusIntegratedResults.expectedLocalPath(c,saved)
        return try{Os.lstat(path.path);false}
        catch(e:ErrnoException){if(e.errno==OsConstants.ENOENT)true else throw e}
    }

    private data class Proof(val item:NexusRegistry.Item,val remote:NexusRegistry.RemoteLocation,
                             val upload:String,val ledger:Long,val obligation:String){
        fun same(other:Proof)=NexusRegistry.sameDeviceChoice(item,other.item)&&
            remote.account==other.remote.account&&remote.fsId==other.remote.fsId&&
            remote.path==other.remote.path&&remote.length==other.remote.length&&
            remote.sha256==other.remote.sha256&&remote.md5==other.remote.md5&&
            upload==other.upload&&ledger==other.ledger&&obligation==other.obligation
    }

    /** Metadata/custody only: no provider original read and no new job.
     * The selected origin excludes lossy/re-encoded/EPUB/rig alternatives.
     * An exact completed publication obligation must identify the same
     * independently verified cloud object as the recorded eviction receipt. */
    private fun proof(c:Context,saved:NexusIntegratedResults.Saved):Proof{
        require(missingLocal(c,saved)){"Generated pathname is no longer absent"}
        val o=origin(saved)?:throw IOException("This native result requires its local master")
        val registry=NexusRegistry(c)
        val item=registry.findSourceRevision(o.kind,"device",o.key,saved.sha)
            ?:throw IOException("The exact ordinary output was not published")
        require(item.sourceKind==o.kind&&item.accountKey=="device"&&item.sha256==saved.sha&&
            item.length==saved.bytes&&item.mime==o.mime){"Ordinary output identity changed"}
        val remote=registry.recordedEvictionReadSurvivor(item)
            ?:throw IOException("No certified remote survivor of this output")
        require(remote.sha256==saved.sha&&remote.length==saved.bytes&&remote.fsId>0&&
            remote.md5.matches(Regex("[0-9a-f]{32}")))
        // Both authorities come from the one current owner binding. An old
        // upload-account identity or a second historical scope cannot act
        // as an implicit permission to pick another copy.
        val upload=NduSettings.accountScope(c)
        require(upload.isNotBlank()&&NduSettings.browserForReceipt(c,upload)==remote.account&&
            FgTeraboxClient.scopeActive(c,remote.account)){"The remote output owner is unavailable"}
        val library=NexusLibraryProvider.uriFor(c,saved.sha).toString()
        return NduCloudQueue(c).use{queue->
            require(queue.publicationScopes(library,o.category,item.displayName)==listOf(upload)){"Output publication authority is ambiguous"}
            val job=queue.savedOriginalPublication(library,upload,o.category,item.displayName,null,null)
                ?:throw IOException("No unique publication obligation")
            require(job.state=="VERIFIED"&&job.receiptValid&&job.scope==upload&&job.name==item.displayName)
            val certificate=queue.receiptForPublication(library,upload,o.category,item.displayName)
                ?:throw IOException("The output publication is not fully verified")
            require(certificate.fullReadbackVerified&&certificate.path==remote.path&&
                certificate.fsId==remote.fsId&&certificate.size==saved.bytes&&
                certificate.remoteMd5==remote.md5&&certificate.readbackSha256==saved.sha){
                "The publication is not the certified remote survivor"
            }
            Proof(item,remote,upload,job.ledgerId,job.obligationKey)
        }
    }

    /** Read-only Results projection. It does not download a thumbnail or
     * original while browsing, and it never admits a missing native master
     * to other callers of NexusIntegratedResults.resolve(). */
    @JvmStatic fun metadata(c:Context,uri:Uri):NexusIntegratedResults.Saved{
        // Preserve the single exact receipt lookup for the ordinary local
        // path. A different local failure must not become cloud recovery.
        try{return NexusIntegratedResults.resolve(c,uri).first}
        catch(local:Exception){
            if(local is android.os.OperationCanceledException||local is InterruptedIOException)throw local
            val saved=NexusIntegratedResults.metadata(c,uri)
            if(!missingLocal(c,saved))throw local
            proof(c,saved)
            return saved
        }
    }

    /** Temporary descriptor acquisition. The existing processing gate keeps
     * the scratch lifetime exclusive across processes, the exact retained
     * remote revision is checked after the final byte, and the actual held
     * local inode is hashed before the private directory entry is released. */
    internal fun open(c:Context,requested:Uri,saved:NexusIntegratedResults.Saved,
                      signal:CancellationSignal?):ParcelFileDescriptor{
        fun active(){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Generated content opening cancelled")
        }
        fun reserve(bytes:Long){
            active()
            if(bytes>NexusPhoneBudget.spendable(c.cacheDir))throw IOException("Free temporary space to reopen this generated result")
        }
        active()
        require(NexusGeneratedAudioPlayback.metadata(c,requested)==saved)
        val selected=proof(c,saved)
        val stop=BooleanSupplier{signal?.isCanceled==true||Thread.currentThread().isInterrupted}
        var transferred:ParcelFileDescriptor?=null
        try{return NexusProcessingScratch.obtain(c,stop){reserve(saved.bytes)}.use{lease->
            val stage=lease.file
            val output=Os.open(stage.path,OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
                OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC,384)
            val out=try{ParcelFileDescriptor.dup(output)}finally{Os.close(output)}
            ParcelFileDescriptor.AutoCloseOutputStream(out).use{sink->
                NexusCloudRetention.readSelectedRange(c,selected.item,selected.remote){remote->
                    ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(remote.fileDescriptor)).use{input->
                        val buffer=ByteArray(256*1024)
                        var received=0L
                        var nextCheck=0L
                        while(true){
                            active()
                            if(received>=nextCheck){
                                reserve(saved.bytes-received)
                                nextCheck=received+minOf(8L*1024*1024,saved.bytes-received)
                            }
                            val n=input.read(buffer)
                            if(n<0)break
                            require(n>0&&n<=saved.bytes-received){"Remote generated output extent changed"}
                            sink.write(buffer,0,n);received+=n
                        }
                        require(received==saved.bytes){"Remote generated output was incomplete"}
                    }
                }
            }
            active()
            val raw=Os.open(stage.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
                OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,0)
            val fd=try{ParcelFileDescriptor.dup(raw)}finally{Os.close(raw)}
            try{
                fun stamp():NexusPrivateFileStamp{
                    val held=NexusPrivateFileStamp(Os.fstat(fd.fileDescriptor))
                    require(OsConstants.S_ISREG(held.mode)&&held.bytes==saved.bytes&&
                        held==NexusPrivateFileStamp(Os.lstat(stage.path))){"Temporary generated bytes changed"}
                    return held
                }
                val before=stamp()
                val digest=MessageDigest.getInstance("SHA-256")
                ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use{input->
                    val buffer=ByteArray(256*1024)
                    var read=0L
                    while(true){
                        active();val n=input.read(buffer);if(n<0)break
                        require(n>0&&n<=saved.bytes-read);digest.update(buffer,0,n);read+=n
                    }
                    require(read==saved.bytes&&NexusCorpusProtocol.hex(digest.digest())==saved.sha){
                        "Reopened generated output does not match its immutable receipt"
                    }
                }
                active()
                require(stamp()==before&&NexusGeneratedAudioPlayback.metadata(c,requested)==saved&&
                    selected.same(proof(c,saved))){"Generated result custody changed"}
                Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_SET)
                active()
                // A returned descriptor is the sole owner of these bytes.
                // Do not leave a local cache original attached to a pathname.
                Files.delete(stage.toPath())
                transferred=fd
                fd
            }catch(failure:Throwable){
                try{fd.close()}catch(close:Exception){failure.addSuppressed(close)}
                throw failure
            }
        }}catch(failure:Throwable){
            // A failure while releasing the scratch lock also revokes the
            // descriptor transfer, not only failures in the read body.
            try{transferred?.close()}catch(close:Exception){failure.addSuppressed(close)}
            throw failure
        }
    }
}
