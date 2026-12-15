package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.function.BooleanSupplier

/** Only an independently read-back remote SHA-256 can authorize removal
 * of a staged local acquisition. Remote path, account, fsId and checksum
 * are checked again at confirmation and every subsequent remote reopen. */
object NexusCloudRetention{
    data class Proof internal constructor(val sha:String,val remote:NexusRegistry.RemoteLocation,val verifiedAt:Long)
    class SourceUnavailable(cause:Throwable?=null):IOException("Verified TeraBox original is temporarily unavailable",cause)
    class ProcessingFile internal constructor(val file:File,private val temporary:Boolean):Closeable{
        override fun close(){if(temporary)file.delete()}
    }
    fun candidates(context:Context,sha:String):List<NexusRegistry.RemoteLocation>{
        val registry=NexusRegistry(context)
        val item=registry.find(sha)?:return emptyList()
        if(!registry.localPresent(item))return emptyList()
        val authorized=FgTeraboxClient.accounts(context).map{it.scope}.toSet()
        return registry.cleanupCandidates(sha).filter{it.account in authorized}
    }
    private fun requireRemote(context:Context,remote:NexusRegistry.RemoteLocation):FgTeraboxClient{
        val client=FgTeraboxClient.forScope(context,remote.account)
        client.requireScope(remote.account)
        val current=NexusCloudOperations.inspect(context,remote.account,remote.path)
        check(current.fsId==remote.fsId&&current.bytes==remote.length&&current.md5==remote.md5&&remote.md5.matches(Regex("[0-9a-f]{32}"))){"Cloud object changed or checksum unavailable"}
        client.requireScope(remote.account)
        return client
    }
    fun verify(context:Context,sha:String,account:String,fsId:Long,stop:()->Boolean={false}):Proof=
        verify(context,sha,account,fsId,stop,false)
    private fun verify(context:Context,sha:String,account:String,fsId:Long,stop:()->Boolean,interrupted:Boolean):Proof{
        val registry=NexusRegistry(context)
        val item=registry.find(sha)?:error("Original not registered")
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Verification cancelled")
        check(FgTeraboxClient.scopeActive(context,account)&&FgTeraboxClient.accounts(context).any{it.scope==account}){
            "Original account unavailable"
        }
        val missing=!registry.localPresent(item)
        val remote=if(interrupted&&missing)
            checkNotNull(registry.evictedLocation(item)?.takeIf{it.account==account&&it.fsId==fsId})
        else{
            check(!missing&&registry.verifyOriginal(item)){"Local original changed"}
            checkNotNull(registry.cleanupCandidate(sha,account,fsId)){"No authorized cleanup candidate"}
        }
        val client=requireRemote(context,remote)
        val digest=MessageDigest.getInstance("SHA-256")
        val md5=MessageDigest.getInstance("MD5")
        var count=0L
        client.open(remote.path).use{input->
            val buffer=ByteArray(262144)
            while(true){
                if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Verification cancelled")
                val n=input.read(buffer);if(n<0)break;if(n==0)throw IOException("No cloud readback progress")
                if(n>remote.length-count)throw IOException("Cloud stream exceeded expected length")
                digest.update(buffer,0,n);md5.update(buffer,0,n);count+=n
                client.requireScope(remote.account)
            }
        }
        fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
        check(count==item.length&&hex(digest.digest())==item.sha256&&hex(md5.digest())==remote.md5){"Complete remote bytes do not match the local original"}
        requireRemote(context,remote)
        return Proof(sha,remote,System.currentTimeMillis())
    }
    fun evict(context:Context,proof:Proof)=evict(context,proof,false)

    private fun evict(context:Context,proof:Proof,stagingOnly:Boolean,stop:()->Boolean={false}){
        val registry=NexusRegistry(context)
        val item=registry.find(proof.sha)?:error("Original not registered")
        check(registry.localPresent(item)&&FgTeraboxClient.scopeActive(context,proof.remote.account)&&
            FgTeraboxClient.accounts(context).any{it.scope==proof.remote.account})
        val candidate=registry.cleanupCandidate(proof.sha,proof.remote.account,proof.remote.fsId)
            ?:error("Cleanup eligibility changed")
        check(candidate.path==proof.remote.path&&candidate.md5==proof.remote.md5&&candidate.length==proof.remote.length){"Remote binding changed"}
        requireRemote(context,candidate)
        registry.evictAfterReadback(item,candidate,proof.verifiedAt,stagingOnly,BooleanSupplier{
            !stop()&&FgTeraboxClient.scopeActive(context,candidate.account)
        })
    }
    internal fun releaseStaging(context:Context,location:NexusRegistry.RemoteLocation,stop:()->Boolean,canRelease:()->Boolean={true}){
        if(stop()||!NexusRegistry(context).isPublicationStaging(location.sha256))return
        val registry=NexusRegistry(context)
        val item=registry.find(location.sha256)?:error("Original not registered")
        val interrupted=!registry.localPresent(item)
        val proof=verify(context,location.sha256,location.account,location.fsId,stop,interrupted)
        NexusCloudPublication.withArtworkIntakeLock(context){
            if(!stop()&&canRelease()){
                if(interrupted)registry.completeInterruptedEviction(item,proof.remote,proof.verifiedAt)
                else evict(context,proof,true,stop)
            }
        }
    }
    private fun locations(registry:NexusRegistry,item:NexusRegistry.Item)=
        (listOfNotNull(registry.evictedLocation(item))+registry.verifiedCloudLocations(item.sha256))
            .distinctBy{it.account to it.fsId}
    private fun uri(remote:NexusRegistry.RemoteLocation)=
        FgTeraboxDocumentsProvider.uriForAccount(remote.account,remote.path,remote.length)

    @JvmStatic fun requireProcessingSource(context:Context,item:NexusRegistry.Item){
        val registry=NexusRegistry(context)
        if(item.sourceKind=="cloud-verified"){
            val exact=registry.exactVerifiedCloudLocation(item)?:throw SourceUnavailable()
            val client=requireRemote(context,exact)
            val count=minOf(4096L,item.length).toInt()
            check(count>0&&client.readRange(exact.path,0,count).size==count){"Cloud original returned incomplete bytes"}
            client.requireScope(exact.account)
            return
        }
        if(registry.localPresent(item)){
            if(registry.verifyOriginal(item))return
            if(registry.localPresent(item))throw IOException("Local original failed integrity verification")
        }
        val recorded=locations(registry,item)
        if(recorded.isEmpty())throw IOException("Verified original unavailable")
        var failure:Exception?=null
        for(remote in recorded)try{
            val client=requireRemote(context,remote)
            val count=minOf(4096L,item.length).toInt()
            check(count>0&&client.readRange(remote.path,0,count).size==count){"Cloud original returned incomplete bytes"}
            return
        }catch(error:Exception){failure=error}
        throw SourceUnavailable(failure)
    }

    @JvmStatic fun openRar(context:Context,item:NexusRegistry.Item):NexusRarBook=openRar(context,item,false)
    internal fun openRar(context:Context,item:NexusRegistry.Item,cover:Boolean):NexusRarBook{
        fun openCloud(remote:NexusRegistry.RemoteLocation)=if(cover)NexusRarBook.scopedCloudCover(context,uri(remote))
            else NexusRarBook.scopedCloud(context,uri(remote))
        val registry=NexusRegistry(context)
        if(item.sourceKind=="cloud-verified"){
            val exact=registry.exactVerifiedCloudLocation(item)?:throw SourceUnavailable()
            requireRemote(context,exact)
            return openCloud(exact)
        }
        if(registry.localPresent(item))try{
            check(registry.verifyOriginal(item)){"CBR source verification failed"}
            return NexusRarBook(registry.original(item))
        }catch(error:Exception){if(registry.localPresent(item))throw error}
        val recorded=locations(registry,item)
        if(recorded.isEmpty())throw IOException("Verified CBR original unavailable")
        var failure:Exception?=null
        var archiveError:Exception?=null
        for(remote in recorded){
            try{requireRemote(context,remote)}
            catch(error:Exception){failure=error;continue}
            try{return openCloud(remote)}
            catch(error:Exception){archiveError=error}
        }
        archiveError?.let{throw IOException("Could not read the verified TeraBox CBR original",it)}
        throw SourceUnavailable(failure)
    }

    /** File-based adapters get a short-lived verified input. The original can
     * finish publication and release its own staging file while they work. */
    @JvmStatic fun processingFile(context:Context,item:NexusRegistry.Item,stop:BooleanSupplier):ProcessingFile{
        val registry=NexusRegistry(context)
        if(item.sourceKind!="cloud-verified"&&registry.localPresent(item)&&!registry.isPublicationStaging(item.sha256)){
            check(registry.verifyOriginal(item)){"Local original failed integrity verification"}
            return ProcessingFile(registry.original(item),false)
        }
        if(stop.asBoolean||Thread.currentThread().isInterrupted)throw InterruptedIOException("Original intake cancelled")
        val cache=context.cacheDir
        require(item.length>0&&item.length<=cache.usableSpace-64L*1024*1024){"Insufficient temporary storage for the selected original"}
        val temp=File.createTempFile("nexus-processing-",".part",cache)
        try {
            val original=NexusLibraryProvider.uriForItem(context,item)
            context.contentResolver.openInputStream(original)?.use{input->
                temp.outputStream().use{output->
                    val buffer=ByteArray(256*1024)
                    var received=0L
                    while(true){
                        if(stop.asBoolean||Thread.currentThread().isInterrupted)throw InterruptedIOException("Original intake cancelled")
                        val count=input.read(buffer)
                        if(count<0)break
                        if(count==0)throw IOException("Incomplete zero-length original read")
                        if(count>item.length-received)throw IOException("Original size changed")
                        output.write(buffer,0,count)
                        received+=count
                    }
                    check(received==item.length){"Could not read the complete original"}
                }
            }?:throw IOException("Verified original stream unavailable")
            check(NexusOriginalStore.matches(temp,item.length,item.sha256)){"Temporary original hash mismatch"}
            return ProcessingFile(temp,true)
        }catch(error:Exception){temp.delete();throw error}
    }

    internal fun archiveLocation(registry:NexusRegistry,item:NexusRegistry.Item):NexusRegistry.RemoteLocation? {
        val remote=(if(item.sourceKind=="cloud-verified")registry.exactVerifiedCloudLocation(item)
            else registry.evictedLocation(item))?:return null
        if(remote.length!=item.length||remote.sha256!=item.sha256||remote.fsId<=0||
            !remote.md5.matches(Regex("[0-9a-f]{32}")))return null
        return remote
    }

    /** A preflighted format adapter may reopen one range of exactly this
     * registry-backed copy. Do not substitute a different account or copy.
     * The consumer still has to prove the member bytes, not just the path. */
    internal fun <T> readSelectedRange(context:Context,item:NexusRegistry.Item,
                                      expected:NexusRegistry.RemoteLocation,
                                      block:(ParcelFileDescriptor)->T):T {
        val registry=NexusRegistry(context)
        fun current():NexusRegistry.RemoteLocation {
            val selected=registry.findLocation(item.locationId,item.sha256)?:throw SourceUnavailable()
            val actual=if(selected.sourceKind=="cloud-verified")registry.exactVerifiedCloudLocation(selected)
                else registry.evictedLocation(selected)
            if(actual==null||selected.length!=item.length||selected.sourceKind!=item.sourceKind||
                selected.accountKey!=item.accountKey||actual.account!=expected.account||actual.fsId!=expected.fsId||
                actual.path!=expected.path||actual.length!=item.length||actual.sha256!=item.sha256||
                actual.md5!=expected.md5||expected.sha256!=item.sha256||expected.length!=item.length)
                throw SourceUnavailable()
            return actual
        }
        val client=requireRemote(context,current())
        val result=(context.contentResolver.openFileDescriptor(uri(expected),"r")?:throw SourceUnavailable()).use {
            client.requireScope(expected.account)
            block(it)
        }
        requireRemote(context,current()).requireScope(expected.account)
        return result
    }

    @JvmStatic fun openExactRemote(context:Context,item:NexusRegistry.Item):ParcelFileDescriptor{
        val remote=NexusRegistry(context).exactVerifiedCloudLocation(item)
            ?:throw SourceUnavailable()
        val client=requireRemote(context,remote)
        val descriptor=context.contentResolver.openFileDescriptor(uri(remote),"r")
            ?:throw SourceUnavailable()
        try{
            client.requireScope(remote.account)
            return descriptor
        }catch(error:Exception){descriptor.close();throw error}
    }

    @JvmStatic fun openEvicted(context:Context,item:NexusRegistry.Item):ParcelFileDescriptor{
        val registry=NexusRegistry(context)
        for(remote in locations(registry,item)){
            val opened=runCatching{
                requireRemote(context,remote)
                context.contentResolver.openFileDescriptor(uri(remote),"r")
            }.getOrNull()
            if(opened!=null)return opened
        }
        throw SourceUnavailable()
    }
    fun restore(context:Context,item:NexusRegistry.Item):NexusRegistry.Item{
        val registry=NexusRegistry(context)
        val remote=(listOfNotNull(registry.evictedLocation(item))+registry.verifiedCloudLocations(item.sha256))
            .distinctBy{it.account to it.fsId}.firstOrNull{runCatching{requireRemote(context,it)}.isSuccess}
            ?:error("No accessible verified cloud-only location")
        return NexusCloudOperations.pin(context,remote.account,remote.path,item.displayName,item.mime,item.length).also{check(it.sha256==item.sha256){"Restored identity mismatch"}}
    }
}
