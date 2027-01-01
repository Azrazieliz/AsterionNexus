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
    /** A provider cooldown or confirmed connection fault leaves Core's
     * current artwork pending. A failed integrity or identity check still
     * follows the ordinary per-original path. */
    private inline fun <T> analysisRead(block: () -> T): T = try {
        block()
    } catch (throttle: com.openlocal.office.core.FgProviderRateGate.RateLimitedException) {
        throw com.ailm.android.runtime.ArtworkOriginalCooldownException(throttle.retryAtMs, throttle)
    } catch (failure:IOException) {
        if(failure is NexusCloudReadback.Incomplete || failure is NexusCloudReadback.ChecksumMismatch ||
            failure is com.openlocal.office.core.FgCloudRevision.IncompleteInitialRange ||
            failure is com.openlocal.office.core.FgCloudRevision.RepresentationMismatch)
            throw com.ailm.android.runtime.ArtworkOriginalIntegrityException(failure)
        if (!Thread.currentThread().isInterrupted &&
            failure !is com.ailm.android.runtime.ArtworkOriginalIntegrityException &&
            com.openlocal.office.core.FgCloudTransportFault.interrupted(failure))
            throw com.ailm.android.runtime.ArtworkOriginalConnectionException(failure)
        throw failure
    }

    private fun analysisStream(input:java.io.InputStream):java.io.InputStream =
        object : java.io.FilterInputStream(input) {
            override fun read():Int = analysisRead { super.read() }
            override fun read(bytes:ByteArray):Int = read(bytes,0,bytes.size)
            override fun read(bytes:ByteArray,offset:Int,length:Int):Int =
                analysisRead { super.read(bytes,offset,length) }
        }

    internal fun openForAnalysis(context:Context,imageId:Int,uri:Uri,parts:Boolean=false):java.io.InputStream{
        // Resolve legacy SAF documents with the same pinned primary scope as
        // Rounder. A disconnected account must fail before any original read.
        val actualUri=FgTeraboxDocumentsProvider.currentExactReadUri(context,uri)
        val client=FgTeraboxDocumentsProvider.clientForUri(context,actualUri)
        val scope=client.metadataScope()
        val path=FgTeraboxDocumentsProvider.cloudPath(actualUri)
        val requested=FgTeraboxDocumentsProvider.revisionForUri(actualUri)
        val hinted=FgTeraboxDocumentsProvider.sizeHint(actualUri)
        if(hinted<0L&&!android.provider.DocumentsContract.getDocumentId(actualUri).startsWith("tb:/"))
            throw IOException("Selected cloud document is not a file")
        val pin=NexusViewerOriginalPin()
        fun current():NexusViewerOriginalPin.Bound{
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Analysis interrupted")
            client.requireScope(scope)
            val row=analysisRead { client.selectedFileMetadata(path) }
            client.requireScope(scope)
            return pin.bind(scope,path,hinted,requested,row)
        }
        val bound=current()
        val revision=bound.revision
        val remote=NexusCloudOperations.Remote(scope,revision.objectId,path,revision.size,bound.md5)
        check(remote.bytes > 0){"Original is empty"}
        val store=com.ailm.android.runtime.StandaloneRuntime.nexusArtworkCatalogStore()
        fun checkBinding(){
            check(!store.hasSourceConflict(imageId)&&store.matchesOriginal(imageId,scope,path,remote.fsId,remote.md5)){
                "Catalogue original changed"
            }
        }
        checkBinding()
        // The worker writes to a new disposable stage and consumes it only
        // after successful EOF. A fresh complete response avoids sharing a
        // truncated range route with the gallery. Never append a retry to
        // this stream or misreport an integrity error as a network outage.
        val whole=bound.hasChecksum
        if(parts){
            check(whole&&store.matchesVerifiedBoundOriginal(imageId,actualUri.toString(),scope,path,remote.fsId,
                remote.bytes,remote.md5)){"Exact bounded recovery is unavailable for this selection"}
        }
        val registry=NexusRegistry(context)
        val prior=registry.remote(scope,remote.fsId)
        val needsReceipt=whole&&(prior==null||prior.path!=path||prior.length!=remote.bytes||prior.md5!=remote.md5||
            !registry.hasVerifiedCloudLocation(prior))
        val retainSha:((String)->Unit)?=if(needsReceipt) { sha->
            try{
                // NexusVerifiedImageSource already checked the provider MD5,
                // complete extent, actual stream SHA and same live selection.
                // The bytes are not staged in Registry and no new download is
                // needed. Retain the exact positive cloud-only content proof.
                client.requireScope(scope)
                checkBinding()
                registry.registerVerifiedRemote(sha,scope,remote.fsId,path,remote.bytes,remote.md5,
                    android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT))?:"application/octet-stream",path.substringAfterLast('/'))
                registry.resolveCloudObjectRating(scope,remote.fsId,remote.bytes,revision.modified,remote.md5,sha)
            }catch(e:Exception){
                if(Thread.currentThread().isInterrupted||e is InterruptedIOException||e is java.util.concurrent.CancellationException)throw e
                android.util.Log.w("NexusCloudIdentity","Exact original read verified; Registry receipt deferred",e)
            }
        }else null
        val stream = analysisRead {
            NexusVerifiedImageSource(context,client,bound).open(whole&&!parts,byParts=parts,analysis=true,verifiedRemoteSha=retainSha){
                current()
                checkBinding()
            }
        }
        // Opening can succeed and the final exact metadata read can still
        // hit a cooldown. Carry the same typed result across the lazy stream.
        return analysisStream(stream)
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
        val retained=registry.exactVerifiedCloudLocation(item)?:return null
        val proof=if(retained.path!=remote.path&&retained.account==remote.account&&retained.fsId==remote.fsId&&
            retained.length==remote.bytes&&retained.md5==remote.md5)
            NexusCloudRegisteredRelocation.recovered(context,registry,retained,remote.path) else retained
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
        val retained=registry.remote(remote.account,remote.fsId)?:return null
        if(retained.length!=remote.bytes||retained.md5!=remote.md5)return null
        val binding=if(retained.path!=remote.path)
            NexusCloudRegisteredRelocation.recovered(context,registry,retained,remote.path) else retained
        if(binding.path!=remote.path)return null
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

    /** Ordinary background intake needs a durable full-byte proof, not
     * an offline copy. A cancelled large book resumes at an authenticated
     * aligned range with the existing dual-digest journal. Sharing the
     * exact object lock with preference intake avoids duplicate reads. */
    internal fun verifySelectedResumable(context:Context,uri:Uri,title:String,mime:String,
        expected:NexusCloudOperations.Remote?,stop:()->Boolean,requireFresh:Boolean=false,progress:(Long,Long)->Unit):NexusRegistry.Item{
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val client=FgTeraboxClient.forScope(context,file.scope)
        val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
        val pin=NexusViewerOriginalPin()
        fun active(){
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            client.requireScope(file.scope)
        }
        fun current():NexusViewerOriginalPin.Bound{
            active();val row=client.selectedFileMetadata(file.path);active()
            return pin.bind(file.scope,file.path,file.size,requested,row)
        }
        val selection=current();val revision=selection.qualifiedRevision()
        check(selection.hasChecksum){"Cloud checksum unavailable"}
        val remote=NexusCloudOperations.Remote(file.scope,revision.objectId,file.path,revision.size,selection.md5)
        check(expected==null||expected==remote){"Selected cloud original changed"}
        fun confirm(){current();active()}
        val key=NexusV11Readback.objectKey("nexus-background-original-intake/1:"+remote.account,remote.fsId,"observed")
        return NexusPublicationLock.withObjectLock(context.filesDir,"verified-background-original",key,stop){
            // This general Registry binding proves content identity, not
            // the selected modification clock. A destructive duplicate
            // study that rejected its exact prior readback must actually
            // obtain the new revision's full digest, not claim this older
            // binding was read again. An exact resumable digest journal
            // below remains valid for the same selected revision.
            val existing=if(requireFresh)null else verifiedRegistration(context,remote)
            if(existing!=null){confirm();progress(remote.bytes,remote.bytes);return@withObjectLock existing}
            val lease=com.openlocal.office.core.FgActiveOriginalUse.read(context,remote.account,remote.path,remote.fsId)
            try{
                val identity=NexusV11Readback.UnknownOriginalIdentity(remote.account,remote.path,remote.fsId,
                    revision.modified,remote.bytes,remote.md5)
                val journal=NexusV11Readback.Journal(NexusV11Readback.file(context.noBackupFilesDir,key),identity)
                val measured=NexusCloudReadback.recoverBoundedOriginal(stop,::confirm){complete,parts->
                    journal.verifyDigests({active();false},::confirm,{count->progress(count,remote.bytes)}){offset->
                        active()
                        when{
                            parts||complete&&offset>0L->NexusImageRead.ranges(remote.bytes-offset,::active){position,length->
                                client.readOriginalVerificationRange(revision,offset+position,length)
                            }
                            complete->client.openCompleteVerificationStream(remote.path,revision)
                            offset==0L->client.openVerificationStream(remote.path,remote.bytes,revision)
                            else->client.openRangeStream(remote.path,offset,remote.bytes,revision)
                        }
                    }
                }
                val fingerprint=measured.second.copyOfRange(0,32).joinToString(""){"%02x".format(it.toInt()and 255)}
                confirm()
                val registry=NexusRegistry(context)
                val item=registry.registerVerifiedRemoteFromReadback(fingerprint,remote.account,remote.fsId,remote.path,
                    remote.bytes,remote.md5,mime,title,measured.first)
                try{registry.resolveCloudObjectRating(remote.account,remote.fsId,remote.bytes,revision.modified,remote.md5,fingerprint)}
                catch(failure:RuntimeException){android.util.Log.w("NexusCloudIdentity","Deferred rating reconciliation",failure)}
                runCatching{journal.forget()}
                progress(remote.bytes,remote.bytes)
                item
            }finally{lease.close()}
        }
    }

    // An editor already needs these exact verified bytes. Retain them in
    // its private temporary working file during the same integrity pass.
    // Other callers continue to verify without retaining the original.
    internal fun verifySelectedTo(context:Context,uri:Uri,title:String,mime:String,
        expected:NexusCloudOperations.Remote?,destination:java.io.FileOutputStream?,
        stop:()->Boolean,progress:(Long,Long)->Unit):NexusRegistry.Item{
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val client=FgTeraboxClient.forScope(context,file.scope)
        val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
        val pin=NexusViewerOriginalPin()
        fun current():NexusViewerOriginalPin.Bound{
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            client.requireScope(file.scope)
            val row=client.selectedFileMetadata(file.path)
            client.requireScope(file.scope)
            return pin.bind(file.scope,file.path,file.size,requested,row)
        }
        val selected=current()
        val revision=selected.qualifiedRevision()
        check(selected.hasChecksum){"Cloud checksum unavailable"}
        val remote=NexusCloudOperations.Remote(file.scope,revision.objectId,file.path,revision.size,selected.md5)
        check(expected==null||expected==remote){"Selected cloud file changed; reopen its details"}
        val activeUse=com.openlocal.office.core.FgActiveOriginalUse.read(context,remote.account,remote.path,remote.fsId)
        try{
        val key="nexus-cloud-identity:"+remote.account+":"+remote.fsId
        val registry=NexusRegistry(context)
        registry.job(key,"QUEUED",0,null)
        var count=0L
        try{
            registry.job(key,"RECEIVING",0,null)
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            fun open(complete:Boolean)=if(complete)client.openCompleteVerificationStream(remote.path,revision)
                else client.openVerificationStream(remote.path,remote.bytes,revision)
            fun consume(input:java.io.InputStream,restarting:Boolean):String {
                if(restarting){count=0L;progress(0L,remote.bytes)}
                var last=0L
                return NexusCloudReadback.read(input,remote.bytes,remote.md5,destination,stop){received->
                    count=received
                    if(count-last>=4L*1024*1024){
                        client.requireScope(remote.account)
                        progress(count,remote.bytes)
                        last=count
                    }
                }
            }
            val fingerprint=NexusCloudReadback.recoverStagedOriginal(destination,stop,{current()}){complete,parts->
                val input=if(parts)NexusImageRead.ranges(remote.bytes,{
                    if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
                    client.requireScope(remote.account)
                }){offset,length->client.readOriginalVerificationRange(revision,offset,length)}
                else open(complete)
                input.use{consume(it,complete||parts)}
            }
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            current()
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            client.requireScope(remote.account)
            registry.job(key,"BYTES_COMPLETE",count,null)
            val item=registry.registerVerifiedRemote(fingerprint,remote.account,remote.fsId,remote.path,count,remote.md5,mime,title)
            try{registry.resolveCloudObjectRating(remote.account,remote.fsId,remote.bytes,revision.modified,remote.md5,fingerprint)}catch(failure:RuntimeException){
                android.util.Log.w("NexusCloudIdentity","Deferred rating reconciliation",failure)
            }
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
        }finally{activeUse.close()}
    }
}
