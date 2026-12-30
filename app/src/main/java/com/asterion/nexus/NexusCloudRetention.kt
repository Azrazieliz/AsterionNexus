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
import com.openlocal.office.core.FgCloudRevision
import java.util.function.BooleanSupplier

/** Only an independently read-back remote SHA-256 can authorize removal
 * of a staged local acquisition. Remote path, account, fsId and checksum
 * are checked again at confirmation and every subsequent remote reopen. */
object NexusCloudRetention{
    data class Proof internal constructor(val sha:String,val remote:NexusRegistry.RemoteLocation,val verifiedAt:Long,internal val revision:FgCloudRevision.Selection)
    class SourceUnavailable(cause:Throwable?=null):IOException("Verified TeraBox original is temporarily unavailable",cause)
    class ProcessingFile internal constructor(val file:File,private val storage:Closeable?=null):Closeable{
        override fun close(){storage?.close()}
    }
    internal data class Choices(val item:NexusRegistry.Item,val release:Boolean,val rows:List<NexusRegistry.RemoteLocation>,
        val previous:Boolean,val next:Boolean,val labels:Map<String,String>)

    internal fun choices(context:Context,uri:Uri,previous:Choices?=null,backwards:Boolean=false):Choices {
        val registry=NexusRegistry(context)
        val item=NexusLibraryProvider.selectedOriginal(context,uri)
        val release=registry.localPresent(item)
        val labels=FgTeraboxClient.accounts(context).filter { FgTeraboxClient.scopeActive(context,it.scope) }
            .associate { it.scope to it.label }
        if(item.sourceKind=="cloud-verified"){
            val exact=if(release)null else registry.exactVerifiedCloudLocation(item)?.takeIf{it.account in labels}
            return Choices(item,release,listOfNotNull(exact),false,false,labels)
        }
        val anchor=previous?.let {
            check(it.item.locationId==item.locationId && it.item.sha256==item.sha256 &&
                it.item.length==item.length && it.item.accountKey==item.accountKey &&
                it.release==release && it.labels.keys==labels.keys) { "Storage selection changed" }
            if(backwards) it.rows.first() else it.rows.last()
        }
        val found=registry.storageChoices(item,labels.keys,release,anchor,backwards,21)
        val page=found.take(20)
        check(previous==null || page.isNotEmpty()) { "Storage selection changed" }
        return if(backwards) Choices(item,release,page.reversed(),found.size>20,true,labels)
            else Choices(item,release,page,anchor!=null,found.size>20,labels)
    }
    /** Resolve once to the exact provider revision. Never preflight an
     * account/path and then give a path-only descriptor to a deferred reader. */
    private class ReadBinding(context:Context,private val remote:NexusRegistry.RemoteLocation,
                              private val requested:FgCloudRevision.Selection?=null){
        val client=FgTeraboxClient.forScope(context,remote.account)
        private val pin=NexusViewerOriginalPin()
        fun confirm():FgCloudRevision.Selection {
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Original read cancelled")
            client.requireScope(remote.account)
            val row=client.selectedFileMetadata(remote.path)
            client.requireScope(remote.account)
            val bound=pin.bind(remote.account,remote.path,remote.length,requested,row)
            bound.requireRetained(remote.account,remote.path,remote.fsId,remote.length,remote.md5)
            val observed=bound.revision
            return FgCloudRevision.Selection(observed.path,observed.objectId,observed.size,observed.modified,bound.md5)
        }
        val revision=confirm()
        fun uri():Uri=FgTeraboxDocumentsProvider.uriForAccountSelection(remote.account,revision)
        fun checkPrefix(){
            val count=minOf(4096L,revision.size).toInt()
            check(client.readRange(remote.path,0,count,revision.size,revision).size==count){
                "Cloud original returned incomplete bytes"
            }
            client.requireScope(remote.account)
        }
        fun open(context:Context):ParcelFileDescriptor {
            val descriptor=context.contentResolver.openFileDescriptor(uri(),"r")?:throw SourceUnavailable()
            try {
                client.requireScope(remote.account)
                return descriptor
            } catch(error:Exception){descriptor.close();throw error}
        }
    }
    internal fun verify(context:Context,expected:NexusRegistry.RemoteLocation,stop:()->Boolean):Proof=
        verify(context,expected,stop,false)
    private fun verify(context:Context,expected:NexusRegistry.RemoteLocation,stop:()->Boolean,interrupted:Boolean,approval:NexusRegistry.StagingAuthorization?=null):Proof{
        val sha=expected.sha256
        val account=expected.account
        val fsId=expected.fsId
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
            check(!missing){"Local original changed"}
            if(approval==null)check(registry.verifyOriginal(item)){"Local original changed"}
            else {
                // Unlike a synchronous registry hash, this exact private
                // source proof resumes after a bounded worker interruption.
                val local=NexusLocalPublicationProof.prepare(context,item,expected.md5,null,stop)
                check(!local.absent){"Local original changed"}
            }
            if(approval!=null&&registry.canReleaseStaging(expected,approval))expected
            else checkNotNull(registry.cleanupCandidate(sha,account,fsId)){"No authorized cleanup candidate"}
        }
        check(remote.path==expected.path&&remote.md5==expected.md5&&remote.length==expected.length&&
            remote.sha256==sha&&item.length==expected.length){"Selected surviving copy changed"}
        val binding=ReadBinding(context,remote)
        val client=binding.client
        val verifiedAt=if(approval==null){
            val digest=NexusCloudReadback.recoverStagedOriginal(null,stop,{binding.confirm()}){complete,parts->
                val source=when{
                    parts->NexusImageRead.ranges(remote.length,{
                        if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
                        client.requireScope(remote.account)
                    }){offset,length->client.readOriginalVerificationRange(binding.revision,offset,length)}
                    complete->client.openCompleteVerificationStream(remote.path,binding.revision)
                    else->client.openVerificationStream(remote.path,remote.length,binding.revision)
                }
                source.use{input->
                    NexusCloudReadback.read(input,remote.length,remote.md5,null,stop){client.requireScope(remote.account)}
                }
            }
            check(remote.length==item.length&&digest==item.sha256){"Complete remote bytes do not match the local original"}
            System.currentTimeMillis()
        }else stagingReadback(context,remote,binding,stop)
        binding.confirm()
        if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
        return Proof(sha,remote,verifiedAt,binding.revision)
    }
    /** Exact resumable readback for existing authorized temporary staging
     * recovery. This journal is independent of publication's short-lived
     * witness. No media is retained and no remote selection is substituted. */
    private fun stagingKey(remote:NexusRegistry.RemoteLocation)=
        NexusV11Readback.objectKey("nexus-temporary-release/1:"+remote.account,remote.fsId,remote.sha256)
    private fun stagingReadback(context:Context,remote:NexusRegistry.RemoteLocation,binding:ReadBinding,stop:()->Boolean):Long{
        val client=binding.client
        val revision=binding.revision
        val key=stagingKey(remote)
        val identity=NexusV11Readback.Identity(remote.account,remote.path,remote.fsId,revision.modified,
            remote.length,remote.sha256,remote.md5)
        fun active(){
            if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()
            client.requireScope(remote.account)
        }
        fun current(){active();binding.confirm();active()}
        return NexusPublicationLock.withObjectLock(context.filesDir,"temporary-release-readback",key,{stop()}){
            val journal=NexusV11Readback.Journal(NexusV11Readback.file(context.noBackupFilesDir,key),identity)
            // Preserve Registry's existing five-minute fresh-complete proof
            // requirement. Reserve one minute for final admission and never
            // turn a metadata check into a new full-readback timestamp.
            journal.expireCompleted(240_000L)
            NexusCloudReadback.recoverBoundedOriginal(stop,::current){complete,parts->
                journal.verify({active();false},::current){offset->
                    active()
                    when{
                        parts||complete&&offset>0L->NexusImageRead.ranges(remote.length-offset,::active){position,length->
                            client.readOriginalVerificationRange(revision,offset+position,length)
                        }
                        complete->client.openCompleteVerificationStream(remote.path,revision)
                        offset==0L->client.openVerificationStream(remote.path,remote.length,revision)
                        else->client.openRangeStream(remote.path,offset,remote.length,revision)
                    }
                }
            }
        }
    }
    private fun forgetStagingReadback(context:Context,remote:NexusRegistry.RemoteLocation){
        runCatching{
            val key=stagingKey(remote);val started=System.nanoTime()
            NexusPublicationLock.withObjectLock(context.filesDir,"temporary-release-readback",key,{
                Thread.currentThread().isInterrupted||System.nanoTime()-started>=1_000_000_000L
            }){
                val file=NexusV11Readback.file(context.noBackupFilesDir,key)
                val pending=File(file.parentFile,file.name+".new")
                if(file.isFile)file.delete()
                if(pending.isFile&&pending.canonicalFile==pending)pending.delete()
                Unit
            }
        }
    }
    /** Storage and Duplicate decisions share publication's folder → intake
     * lock order. A move begun while the confirmation sheet was open must
     * not race the final revision check or removal of the local copy. */
    fun evict(context:Context,proof:Proof){
        val remote=proof.remote
        val folder=remote.path.substringBeforeLast('/').ifEmpty{"/"}
        NexusPublicationLock.withFolderLock(context.filesDir,remote.account,folder,
            {Thread.currentThread().isInterrupted}){
            check(!NexusCloudTreeOrganization.conflicts(context,remote.account,listOf(remote.path)))
            NexusCloudPublication.withArtworkIntakeLock(context){
                evictLocked(context,proof){Thread.currentThread().isInterrupted}
            }
        }
    }

    internal fun evictLocked(context:Context,proof:Proof,stop:()->Boolean){
        if(stop())throw InterruptedIOException("Local cleanup stopped")
        evict(context,proof,null,stop)
    }

    private fun evict(context:Context,proof:Proof,approval:NexusRegistry.StagingAuthorization?,stop:()->Boolean){
        val registry=NexusRegistry(context)
        val item=registry.find(proof.sha)?:error("Original not registered")
        check(registry.localPresent(item)&&FgTeraboxClient.scopeActive(context,proof.remote.account)&&
            FgTeraboxClient.accounts(context).any{it.scope==proof.remote.account})
        val candidate=if(approval!=null&&registry.canReleaseStaging(proof.remote,approval))proof.remote else
            registry.cleanupCandidate(proof.sha,proof.remote.account,proof.remote.fsId)
                ?:error("Cleanup eligibility changed")
        check(candidate.path==proof.remote.path&&candidate.md5==proof.remote.md5&&candidate.length==proof.remote.length){"Remote binding changed"}
        ReadBinding(context,candidate,proof.revision)
        registry.evictAfterReadback(item,candidate,proof.verifiedAt,approval,BooleanSupplier{
            !stop()&&FgTeraboxClient.scopeActive(context,candidate.account)
        })
    }
    internal fun releaseStaging(context:Context,location:NexusRegistry.RemoteLocation,stop:()->Boolean,
                                approval:NexusRegistry.StagingAuthorization){
        if(stop())return
        val registry=NexusRegistry(context)
        // Probe eligibility before lengthy proof, without holding an
        // unrelated destination lane or the intake lock. No staging release
        // is authorized by this probe: recheck both exact obligations and
        // the same pinned remote clock after acquiring the normal locks.
        val folder=location.path.substringBeforeLast('/').ifEmpty{"/"}
        if(!registry.canReleaseStaging(location,approval)||
            NexusCloudTreeOrganization.conflicts(context,location.account,listOf(location.path)))return
        val item=registry.find(location.sha256)?:error("Original not registered")
        val interrupted=!registry.localPresent(item)
        val proof=verify(context,location,stop,interrupted,approval)
        val finished=NexusPublicationLock.withFolderLock(context.filesDir,location.account,folder,{stop()}){
            if(stop()||!registry.canReleaseStaging(location,approval)||
                NexusCloudTreeOrganization.conflicts(context,location.account,listOf(location.path)))return@withFolderLock false
            NexusCloudPublication.withArtworkIntakeLock(context){
                if(stop()||!registry.canReleaseStaging(proof.remote,approval))return@withArtworkIntakeLock false
                // Even interrupted recovery (no local original) requires
                // live validation of the exact selected remote revision at
                // final admission. Never rebind to a later same-sized object.
                ReadBinding(context,proof.remote,proof.revision)
                if(interrupted)registry.completeInterruptedEviction(item,proof.remote,proof.verifiedAt,approval,
                    BooleanSupplier{!stop()&&FgTeraboxClient.scopeActive(context,proof.remote.account)})
                else evict(context,proof,approval,stop)
                true
            }
        }
        if(finished){
            // Reclaim derived witnesses only after the existing transaction
            // succeeded; no new cleanup/eviction authorization was added.
            forgetStagingReadback(context,location)
            NexusLocalPublicationProof.forget(context,location.sha256)
        }
    }
    // Only the historic digest-only URI can try alternate verified copies.
    private fun legacyLocations(registry:NexusRegistry,item:NexusRegistry.Item)=
        (listOfNotNull(registry.evictedLocation(item))+registry.verifiedCloudLocations(item.sha256))
            .distinctBy{it.account to it.fsId}

    private fun selectedBacking(registry:NexusRegistry,item:NexusRegistry.Item)=
        NexusSelectedCloudBacking.recorded(item.sourceKind=="cloud-verified",
            {registry.exactVerifiedCloudLocation(item)},{registry.recordedEvictionReadSurvivor(item)})

    private fun NexusRegistry.RemoteLocation.witness()=
        NexusSelectedCloudBacking.Witness(account,fsId,path,length,sha256,md5)

    private class SelectedSource(context:Context,private val item:NexusRegistry.Item){
        private val registry=NexusRegistry(context)
        private fun current():NexusRegistry.RemoteLocation {
            val actual=registry.findLocation(item.locationId,item.sha256)?:throw SourceUnavailable()
            if(actual.length!=item.length||actual.sourceKind!=item.sourceKind||actual.accountKey!=item.accountKey||
                actual.mime!=item.mime)throw SourceUnavailable()
            return selectedBacking(registry,actual)?.takeIf{it.sha256==item.sha256&&it.length==item.length}
                ?:throw SourceUnavailable()
        }
        // Initial read only: allow independently confirmed relocation of
        // the same exact retained object. Subsequent confirmation freezes
        // this new path just as it would freeze an unchanged selection.
        val remote=current().let{if(item.sourceKind=="cloud-verified")NexusCloudRegisteredRelocation.recovered(context,registry,it) else it}
        private val selected=remote.witness()
        fun confirm(){if(current().witness()!=selected)throw SourceUnavailable()}
    }

    private fun <T:Closeable> openSelected(context:Context,item:NexusRegistry.Item,open:(ReadBinding)->T):T {
        val selected=SelectedSource(context,item)
        val result=open(ReadBinding(context,selected.remote))
        try{selected.confirm();return result}
        catch(error:Exception){
            try{result.close()}catch(cleanup:Exception){error.addSuppressed(cleanup)}
            throw error
        }
    }

    @JvmStatic fun requireProcessingSource(context:Context,item:NexusRegistry.Item){
        val registry=NexusRegistry(context)
        if(item.sourceKind!="cloud-verified"&&registry.localPresent(item)){
            if(registry.verifyOriginal(item))return
            if(registry.localPresent(item)&&registry.recordedEvictionReadSurvivor(item)==null)throw IOException("Local original failed integrity verification")
        }
        val selected=SelectedSource(context,item)
        ReadBinding(context,selected.remote).checkPrefix()
        selected.confirm()
    }

    @JvmStatic fun openRar(context:Context,item:NexusRegistry.Item):NexusRarBook=openRar(context,item,false)
    internal fun openRar(context:Context,item:NexusRegistry.Item,cover:Boolean):NexusRarBook{
        fun openCloud(binding:ReadBinding)=if(cover)NexusRarBook.scopedCloudCover(context,binding.uri())
            else NexusRarBook.scopedCloud(context,binding.uri())
        val registry=NexusRegistry(context)
        if(item.sourceKind!="cloud-verified"&&registry.localPresent(item))try{
            check(registry.verifyOriginal(item)){"CBR source verification failed"}
            return NexusRarBook(registry.original(item))
        }catch(error:Exception){if(registry.localPresent(item)&&registry.recordedEvictionReadSurvivor(item)==null)throw error}
        return openSelected(context,item,::openCloud)
    }

    /** Internal consumers need the typed transport failure to resume an exact
     * source. The public provider still redacts errors; its private staging and
     * device-only behavior is retained on the local branch. */
    @JvmStatic @Throws(IOException::class)
    fun openProcessingDescriptor(context:Context,item:NexusRegistry.Item):ParcelFileDescriptor{
        val registry=NexusRegistry(context)
        val remote=item.sourceKind=="cloud-verified" ||
            (item.sourceKind!=NexusDeviceEpisodes.KIND&&(!registry.localPresent(item)||registry.recordedEvictionReadSurvivor(item)!=null))
        if(remote)return openExactRemote(context,item)
        return context.contentResolver.openFileDescriptor(NexusLibraryProvider.uriForItem(context,item),"r")
            ?:throw IOException("Verified original unavailable")
    }

    /** File-based adapters get a short-lived verified input. The original can
     * finish publication and release its own staging file while they work. */
    @JvmStatic fun processingFile(context:Context,item:NexusRegistry.Item,stop:BooleanSupplier):ProcessingFile{
        val registry=NexusRegistry(context)
        fun active(){
            if(stop.asBoolean||Thread.currentThread().isInterrupted)throw InterruptedIOException("Original intake cancelled")
        }
        active()
        if(item.sourceKind!="cloud-verified"&&registry.localPresent(item)&&!registry.isPublicationStaging(item.sha256)){
            val file=try{registry.original(item)}catch(e:IOException){
                if(registry.recordedEvictionReadSurvivor(item)==null)throw e
                null
            }
            if(file!=null&&NexusOriginalStore.matches(file,item.length,item.sha256){active()}){
                active()
                return ProcessingFile(file)
            }
            if(registry.recordedEvictionReadSurvivor(item)==null)throw IOException("Local original failed integrity verification")
        }
        val cache=context.cacheDir
        fun reserve(remaining:Long){
            if(remaining>NexusPhoneBudget.spendable(cache))
                throw IOException("Free space to prepare this original without using the phone's storage reserve")
        }
        require(item.length>0){"Invalid original length"}
        val lease=NexusProcessingScratch.obtain(context,stop){active();reserve(item.length)}
        val temp=lease.file
        var admitted=false
        var activeUse:com.openlocal.office.core.FgActiveOriginalUse.Lease?=null
        try {
            val backing=selectedBacking(registry,item)
            if(backing!=null)activeUse=com.openlocal.office.core.FgActiveOriginalUse.read(context,backing.account,backing.path,backing.fsId)
            val opened=ParcelFileDescriptor.AutoCloseInputStream(openProcessingDescriptor(context,item))
            opened.use{input->
                temp.outputStream().use{output->
                    val buffer=ByteArray(256*1024)
                    var received=0L
                    var nextStorageCheck=0L
                    while(true){
                        active()
                        if(received>=nextStorageCheck){
                            reserve(item.length-received)
                            nextStorageCheck=received+minOf(8L*1024*1024,item.length-received)
                        }
                        val count=input.read(buffer)
                        if(count<0)break
                        if(count==0)throw IOException("Incomplete zero-length original read")
                        if(count>item.length-received)throw IOException("Original size changed")
                        active()
                        output.write(buffer,0,count)
                        received+=count
                    }
                    check(received==item.length){"Could not read the complete original"}
                }
            }
            active()
            check(NexusOriginalStore.matches(temp,item.length,item.sha256){active()}){"Temporary original hash mismatch"}
            active()
            admitted=true
            return ProcessingFile(temp,Closeable{try{lease.close()}finally{activeUse?.close()}})
        }finally{if(!admitted){try{lease.close()}finally{activeUse?.close()}}}
    }

    /** A generic ZIP may hold models or games. Automatic comic OCR is
     * limited to the exact original's known book location; explicit opening
     * and translation can still inspect an image archive anywhere. */
    @JvmStatic fun registeredBookArchive(context:Context,item:NexusRegistry.Item):Boolean{
        val remote=archiveLocation(NexusRegistry(context),item)?:return false
        return NexusFolderPolicy.bookLocation(remote.path.substringBeforeLast('/',"/"))
    }

    internal fun archiveLocation(registry:NexusRegistry,item:NexusRegistry.Item):NexusRegistry.RemoteLocation? {
        val remote=selectedBacking(registry,item)?:return null
        if(remote.length!=item.length||remote.sha256!=item.sha256||remote.fsId<=0||
            !remote.md5.matches(Regex("[0-9a-f]{32}")))return null
        return remote
    }

    /** Local metadata only. A cloud-only Reader may use a complete private
     * projection without reaching TeraBox, but not after account revocation
     * or replacement of the bound remote original. */
    @JvmStatic fun plainReaderCloudSource(context:Context,item:NexusRegistry.Item):NexusRegistry.RemoteLocation? =
        archiveLocation(NexusRegistry(context),item)?.takeIf{FgTeraboxClient.scopeActive(context,it.account)}

    /** A preflighted format adapter may reopen one range of exactly this
     * registry-backed copy. Do not substitute a different account or copy.
     * The consumer still has to prove the member bytes, not just the path. */
    internal fun <T> readSelectedRange(context:Context,item:NexusRegistry.Item,
                                      expected:NexusRegistry.RemoteLocation,
                                      block:(ParcelFileDescriptor)->T):T {
        val registry=NexusRegistry(context)
        fun current():NexusRegistry.RemoteLocation {
            val selected=registry.findLocation(item.locationId,item.sha256)?:throw SourceUnavailable()
            val actual=selectedBacking(registry,selected)
            if(actual==null||selected.length!=item.length||selected.sourceKind!=item.sourceKind||
                selected.accountKey!=item.accountKey||actual.account!=expected.account||actual.fsId!=expected.fsId||
                actual.path!=expected.path||actual.length!=item.length||actual.sha256!=item.sha256||
                actual.md5!=expected.md5||expected.sha256!=item.sha256||expected.length!=item.length)
                throw SourceUnavailable()
            return actual
        }
        val binding=ReadBinding(context,current())
        val result=binding.open(context).use(block)
        binding.confirm()
        current()
        return result
    }

    /** Resolve metadata on the join review's worker. VideoView can then
     * open only this revision through the existing read-only range proxy. */
    internal fun exactPreviewUri(context:Context,item:NexusRegistry.Item):Uri{
        if(item.sourceKind!="cloud-verified")throw SourceUnavailable()
        val registry=NexusRegistry(context)
        val remote=registry.exactVerifiedCloudLocation(item)?:throw SourceUnavailable()
        return ReadBinding(context,NexusCloudRegisteredRelocation.recovered(context,registry,remote)).uri()
    }

    @JvmStatic fun openExactRemote(context:Context,item:NexusRegistry.Item):ParcelFileDescriptor=
        openSelected(context,item){it.open(context)}

    @JvmStatic fun openEvicted(context:Context,item:NexusRegistry.Item):ParcelFileDescriptor{
        val registry=NexusRegistry(context)
        for(remote in legacyLocations(registry,item)){
            val opened=runCatching{ReadBinding(context,remote).open(context)}.getOrNull()
            if(opened!=null)return opened
        }
        throw SourceUnavailable()
    }

    /** Restore what the owner saw. A second verified alias is not a grant
     * to switch folders/accounts when a formerly available copy goes away. */
    internal fun restore(context:Context,item:NexusRegistry.Item,selected:NexusRegistry.RemoteLocation,
                         stop:()->Boolean={false}):NexusRegistry.Item{
        val registry=NexusRegistry(context)
        fun current():Boolean {
            if(stop() || Thread.currentThread().isInterrupted || !FgTeraboxClient.scopeActive(context,selected.account))return false
            val exact=registry.findLocation(item.locationId,item.sha256)?:return false
            if(exact.length!=item.length||exact.sourceKind!=item.sourceKind||exact.accountKey!=item.accountKey||
                registry.localPresent(exact))return false
            if(selected.sha256!=item.sha256 || selected.length!=item.length)return false
            fun same(remote:NexusRegistry.RemoteLocation?)=remote!=null && remote.account==selected.account &&
                remote.fsId==selected.fsId && remote.path==selected.path && remote.sha256==selected.sha256 &&
                remote.length==selected.length && remote.md5==selected.md5
            return if(item.sourceKind=="cloud-verified")same(registry.exactVerifiedCloudLocation(exact))
                else same(registry.evictedLocation(exact)) || registry.hasVerifiedCloudLocation(selected)
        }
        check(current()){"Selected cloud copy changed"}
        val ticket=com.azrael.pixivdumpsync.AppPower.ticket(context)
        return NexusCloudOperations.restoreDuplicate(context,item,selected,
            {!stop()&&com.azrael.pixivdumpsync.AppPower.current(context,ticket)},::current)
    }
}
