package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest

object NexusCloudIdentity{
    internal fun selected(context:Context,uri:Uri,requireChecksum:Boolean=true):NexusCloudOperations.Remote{
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val remote=NexusCloudOperations.inspectSelected(context,uri)
        check(remote.bytes==file.size){"Selected cloud file changed"}
        if(requireChecksum)check(remote.md5.matches(Regex("[0-9a-f]{32}"))){"Cloud checksum unavailable"}
        return remote
    }
    /** Accept either the versioned Gallery URI or the canonical intake URI
     * for the same just-inspected, provider-scoped original. */
    internal fun boundArtwork(context:Context,uri:Uri,remote:NexusCloudOperations.Remote):
            com.ailm.android.runtime.NexusArtworkCatalogStore.StoredSelection?{
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        check(file.scope==remote.account&&file.path==remote.path&&file.size==remote.bytes)
        val revision=FgTeraboxDocumentsProvider.revisionForUri(uri)
        check(revision==null||revision.objectId==remote.fsId){"Selected cloud file changed"}
        if(remote.md5.isEmpty())return null
        val client=FgTeraboxClient.forScope(context,remote.account)
        client.requireScope(remote.account)
        val canonical=FgTeraboxDocumentsProvider.uriForAccount(remote.account,remote.path,remote.bytes)
        val result=com.ailm.android.runtime.StandaloneRuntime.nexusStoredCloudArtwork(
            context,uri.toString(),canonical.toString(),remote.account,remote.path,remote.fsId,remote.bytes,remote.md5)
        client.requireScope(remote.account)
        return result
    }
    internal fun openForAnalysis(context:Context,imageId:Int,uri:Uri):java.io.InputStream{
        // Resolve legacy SAF documents with the same pinned primary scope as
        // Rounder. A disconnected account must fail before any original read.
        val client=FgTeraboxDocumentsProvider.clientForUri(context,uri)
        val scope=client.metadataScope()
        val path=FgTeraboxDocumentsProvider.cloudPath(uri)
        val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
        val hinted=FgTeraboxDocumentsProvider.sizeHint(uri)
        if(hinted<0L&&!android.provider.DocumentsContract.getDocumentId(uri).startsWith("tb:/"))
            throw IOException("Selected cloud document is not a file")
        val pin=NexusViewerOriginalPin()
        fun current():NexusViewerOriginalPin.Bound{
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Analysis interrupted")
            client.requireScope(scope)
            val row=client.selectedFileDetails(path)
            client.requireScope(scope)
            return pin.bind(scope,path,hinted,requested,row)
        }
        val bound=current()
        val revision=bound.deferredRevision()
        val remote=NexusCloudOperations.Remote(scope,revision.objectId,path,revision.size,bound.md5)
        // Staging admission belongs to the temporary-file owner. Duplicate
        // verification streams directly and does not need a temporary copy.
        check(remote.bytes>0L){"Original is empty"}
        val store=com.ailm.android.runtime.StandaloneRuntime.nexusArtworkCatalogStore()
        fun checkBinding(){
            check(!store.hasSourceConflict(imageId)&&store.matchesOriginal(imageId,scope,path,remote.fsId,remote.md5)){
                "Catalogue original changed"
            }
        }
        checkBinding()
        val digest=MessageDigest.getInstance("MD5")
        return object:java.io.FilterInputStream(client.openVerificationStream(path,remote.bytes,revision)){
            private var received=0L
            private var verified=false
            private val single=ByteArray(1)
            override fun read():Int=if(read(single,0,1)<0)-1 else single[0].toInt() and 255
            override fun read(bytes:ByteArray,offset:Int,length:Int):Int{
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Analysis interrupted")
                client.requireScope(scope)
                val n=super.read(bytes,offset,length)
                if(n==0&&length>0)throw IOException("Original analysis read stalled")
                if(n>0){
                    received+=n
                    if(received>remote.bytes)throw IOException("Original size changed")
                    digest.update(bytes,offset,n)
                }else if(n<0&&!verified){
                    if(received!=remote.bytes||(remote.md5.isNotEmpty()&&hex(digest.digest())!=remote.md5))
                        throw IOException("Original integrity mismatch")
                    current()
                    checkBinding()
                    verified=true
                }
                return n
            }
        }
    }

    fun known(context:Context,uri:Uri):String?=
        knownForSelected(context,uri,selected(context,uri,requireChecksum=false))

    /** A verified cloud operation must retain the actual selected account and
     * remote object, even when another catalogue row has the same SHA-256. */
    fun verifiedSelectedItem(context:Context,uri:Uri):NexusRegistry.Item?{
        return verifiedRegistration(context,selected(context,uri,requireChecksum=false))
    }
    internal fun verifiedRegistration(context:Context,remote:NexusCloudOperations.Remote):NexusRegistry.Item?{
        if(remote.md5.isEmpty())return null
        val registry=NexusRegistry(context)
        val item=registry.findSourceIdentity("cloud-verified",remote.account,
            "terabox:${remote.account}:${remote.fsId}")?:return null
        val proof=registry.exactVerifiedCloudLocation(item)?:return null
        if(proof.account!=remote.account||proof.fsId!=remote.fsId||proof.path!=remote.path||
            proof.length!=remote.bytes||proof.md5!=remote.md5)return null
        FgTeraboxClient.forScope(context,remote.account).requireScope(remote.account)
        return item
    }

    /** Reuse one live selection receipt. Do not repeat filemetas solely
     * to discover a previously verified SHA. A local-content comparison
     * still performs its existing independent final revision check. */
    internal fun knownForSelected(context:Context,uri:Uri,remote:NexusCloudOperations.Remote,
                                 allowLocalRead:Boolean=true):String?{
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        check(file.scope==remote.account&&file.path==remote.path&&file.size==remote.bytes)
        val revision=FgTeraboxDocumentsProvider.revisionForUri(uri)
        check(revision==null||revision.objectId==remote.fsId){"Selected cloud file changed"}
        FgTeraboxClient.forScope(context,remote.account).requireScope(remote.account)
        if(remote.md5.isEmpty())return null
        val registry=NexusRegistry(context)
        val binding=registry.remote(remote.account,remote.fsId)?:return null
        if(binding.length!=remote.bytes||binding.md5!=remote.md5||binding.path!=remote.path)return null
        if(registry.hasVerifiedCloudLocation(binding)){
            FgTeraboxClient.forScope(context,remote.account).requireScope(remote.account)
            return binding.sha256
        }
        val item=registry.find(binding.sha256)?:return null
        val evicted=registry.evictedLocation(item)
        if(evicted!=null&&evicted.account==remote.account&&evicted.fsId==remote.fsId&&evicted.md5==remote.md5)return item.sha256
        if(!allowLocalRead||!registry.localPresent(item))return null
        // A publication receipt alone is not always a full remote digest.
        // Confirm the exact local SHA and remote MD5 before reusing a binding.
        val md5=MessageDigest.getInstance("MD5");val sha=MessageDigest.getInstance("SHA-256")
        registry.original(item).inputStream().use{input->
            val b=ByteArray(131072);var emptyReads=0
            while(true){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
                val n=input.read(b);if(n<0)break
                if(n==0){if(++emptyReads>8)throw IOException("Local original made no progress");continue}
                emptyReads=0;sha.update(b,0,n);md5.update(b,0,n)
            }
        }
        return if(hex(sha.digest())==item.sha256&&hex(md5.digest())==remote.md5&&selected(context,uri)==remote)item.sha256 else null
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    fun verify(context:Context,uri:Uri,title:String,mime:String,stop:()->Boolean,progress:(Long,Long)->Unit):NexusRegistry.Item =
        verifySelected(context,uri,title,mime,null,stop,progress)

    /** Automatic rating verification must bind to the exact object the owner selected. */
    internal fun verifySelected(context:Context,uri:Uri,title:String,mime:String,
        expected:NexusCloudOperations.Remote?,stop:()->Boolean,progress:(Long,Long)->Unit):NexusRegistry.Item=
        verifySelectedTo(context,uri,title,mime,expected,null,stop,progress)

    // An editor already needs these exact verified bytes. Retain them in
    // its private temporary working file during the same integrity pass.
    // Other callers continue to verify without retaining the original.
    internal fun verifySelectedTo(context:Context,uri:Uri,title:String,mime:String,
        expected:NexusCloudOperations.Remote?,destination:java.io.OutputStream?,
        stop:()->Boolean,progress:(Long,Long)->Unit):NexusRegistry.Item{
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val client=FgTeraboxClient.forScope(context,file.scope)
        val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
        val pin=NexusViewerOriginalPin()
        fun current():NexusViewerOriginalPin.Bound{
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            client.requireScope(file.scope)
            val row=client.selectedFileDetails(file.path)
            client.requireScope(file.scope)
            return pin.bind(file.scope,file.path,file.size,requested,row)
        }
        val selected=current()
        val revision=selected.deferredRevision()
        check(selected.hasChecksum){"Cloud checksum unavailable"}
        val remote=NexusCloudOperations.Remote(file.scope,revision.objectId,file.path,revision.size,selected.md5)
        check(expected==null||expected==remote){"Selected cloud file changed; reopen its details"}
        val key="nexus-cloud-identity:"+remote.account+":"+remote.fsId
        val registry=NexusRegistry(context)
        registry.job(key,"QUEUED",0,null)
        var count=0L
        try{
            registry.job(key,"RECEIVING",0,null)
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            val fingerprint=NexusCloudReadback.retryFresh(
                allowed=destination==null&&remote.bytes<=com.openlocal.office.core.FgRounderOriginalPreviews.MAX_ORIGINAL_PREVIEW_BYTES,
                stop=stop,confirm={current()}){complete->
                if(complete){count=0L;progress(0L,remote.bytes)}
                val stream=if(complete)client.openCompleteVerificationStream(remote.path,revision)
                    else client.openVerificationStream(remote.path,remote.bytes,revision)
                stream.use{input->
                    var last=0L
                    NexusCloudReadback.read(input,remote.bytes,remote.md5,destination,stop){received->
                        count=received
                        if(count-last>=4L*1024*1024){
                            client.requireScope(remote.account)
                            progress(count,remote.bytes)
                            last=count
                        }
                    }
                }
            }
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            current()
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            client.requireScope(remote.account)
            registry.job(key,"BYTES_COMPLETE",count,null)
            val item=registry.registerVerifiedRemote(fingerprint,remote.account,remote.fsId,remote.path,count,remote.md5,mime,title)
            registry.job(key,"INDEXED",count,null)
            progress(count,count)
            return item
        }catch(e:Exception){
            val code=when(e){
                is NexusCloudReadback.Incomplete->"CLOUD_SHORT_READ"
                is NexusCloudReadback.ChecksumMismatch->"CLOUD_MD5_MISMATCH"
                is NexusCloudReadback.Stopped->"CLOUD_VERIFY_STOPPED"
                else->e.javaClass.simpleName
            }
            // A second failure writing the diagnostic must not hide the first.
            try{registry.job(key,"FAILED",count,code)}
            catch(logging:Exception){if(logging!==e)e.addSuppressed(logging)}
            throw e
        }
    }
}
