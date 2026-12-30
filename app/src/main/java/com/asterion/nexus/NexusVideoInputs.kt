package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/** Reuse the same verified temporary source throughout an active editing or
 * assembly session. No additional permanent local original is created. */
object NexusVideoInputs{
    // Retained for older caller compatibility only. Available working space,
    // not this historical ceiling, determines whether a source can be read.
    const val LIMIT=8L*1024*1024*1024
    @Volatile private var leases=0
    private var generation=0L
    private var working:NexusPortableStage.Lease?=null
    private val staging=ReentrantLock(true)
    private data class Proof(val length:Long,val modified:Long,val device:Long,val inode:Long)
    private val prepared=ConcurrentHashMap<String,Proof>()
    private fun root(context:Context)=File(context.cacheDir.canonicalFile,"nexus-video-inputs").also{
        require(it==it.canonicalFile&&(it.isDirectory||it.mkdirs()||it.isDirectory)){"Temporary staging unavailable"}
    }
    @Suppress("UNUSED_PARAMETER")
    @JvmStatic @Synchronized fun begin(context:Context){
        // Starting another process never deletes a codec's working inputs.
        // The private stage is leased lazily on the existing I/O path.
        if(leases==0){prepared.clear();generation=Math.addExact(generation,1L)}
        leases=Math.addExact(leases,1)
    }
    @Suppress("UNUSED_PARAMETER")
    @JvmStatic fun end(context:Context){
        val prior=synchronized(this){
            if(leases<=0)return
            leases--
            if(leases!=0)return
            prepared.clear()
            working.also{working=null}
        }
        // The working handle owns its exact private path. Do not use
        // the currently supplied Context to guess a directory to delete.
        prior?.close()
    }
    /** Preserve transient transport failure and the exact selected Library
     * location across the Kotlin editor and Java packet-assembly paths. */
    internal class CloudReadInterrupted(val sha:String,val location:Long,cause:Exception):
        IOException("TeraBox interrupted the selected video read",cause)
    private inline fun <T> readCloud(item:NexusRegistry.Item,read:()->T):T=try{read()}
    catch(failure:Exception){
        if(!Thread.currentThread().isInterrupted&&
            com.openlocal.office.core.FgCloudTransportFault.interrupted(failure))
            throw CloudReadInterrupted(item.sha256,item.locationId,failure)
        throw failure
    }
    fun interface InputProgress{fun report(stage:String,bytes:Long)}
    private fun <T> locked(action:()->T):T{
        staging.lockInterruptibly()
        try{return action()}finally{staging.unlock()}
    }
    private fun folder(context:Context):File{
        val token=synchronized(this){
            check(leases>0){"Cloud media requires an active editor session"}
            working?.let{return it.directory}
            generation
        }
        val candidate=NexusPortableStage.open(root(context),::cancelled)
        var adopted=false
        try{
            synchronized(this){
                check(leases>0&&token==generation){"The selected editor session has ended"}
                val active=working
                if(active!=null)return active.directory
                working=candidate;adopted=true;return candidate.directory
            }
        }finally{if(!adopted)candidate.close()}
    }
    private fun room(folder:File,length:Long){
        require(length>0){"Empty original"}
        val free=folder.usableSpace
        check(length<=free&&free-length>=256L*1024*1024){"Insufficient working space for selected original"}
    }
    private fun cancelled(){if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Staging cancelled")}
    private fun digest(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun remember(target:File,sha:String,length:Long):File{
        check(target.isFile&&target.length()==length&&target.name==sha+".media"&&target==target.canonicalFile){"Temporary source extent changed"}
        val stat=android.system.Os.stat(target.path)
        require(stat.st_size==length)
        prepared[target.path]=Proof(length,target.lastModified(),stat.st_dev,stat.st_ino)
        return target
    }
    private fun retained(target:File,item:NexusRegistry.Item,progress:InputProgress?):File?{
        if(!target.isFile)return null
        val proof=prepared[target.path]
        if(proof!=null&&proof.length==item.length&&target.length()==item.length&&
            target.lastModified()==proof.modified){
            val id=android.system.Os.stat(target.path)
            if(id.st_dev==proof.device&&id.st_ino==proof.inode&&id.st_size==proof.length)return target
        }
        val report=java.util.function.LongConsumer{bytes->progress?.report("checking_bytes",bytes)}
        if(NexusOriginalStore.matches(target,item.length,item.sha256,report))
            return remember(target,item.sha256,item.length)
        prepared.remove(target.path)
        check(target.delete()){"Damaged temporary source could not be removed"}
        return null
    }
    /** Reuse an already verified active editor original for a separate
     * durable temporary job. Never open a remote stream here. The caller
     * holds begin/end while adopting; only a same-volume hardlink or an
     * independently verified bounded local copy may become the new stage. */
    internal fun adoptCached(context:Context,item:NexusRegistry.Item,target:File,stop:()->Boolean):Boolean=locked{
        cancelled()
        check(!target.exists()&&target.canonicalFile==target.absoluteFile)
        val active=synchronized(this){working?.directory}
        val registry=NexusRegistry(context)
        val source=active?.let{retained(File(it,item.sha256+".media"),item,null)}
            ?:(if(registry.localPresent(item)&&!registry.isPublicationStaging(item.sha256))
                registry.original(item).takeIf{NexusOriginalStore.matches(it,item.length,item.sha256)} else null)
            ?:return@locked false
        if(stop())throw InterruptedIOException("Private source adoption interrupted")
        val exact=android.system.Os.lstat(source.path)
        try{
            if(exact.st_dev==android.system.Os.stat(checkNotNull(target.parentFile).path).st_dev)
                android.system.Os.link(source.path,target.path)
        }catch(_:android.system.ErrnoException){/* fallback to bounded local copy */}
        try{
            if(!target.exists()){
                check(item.length<=NexusPhoneBudget.spendable(checkNotNull(target.parentFile))){"Insufficient private space for selected source"}
                source.inputStream().use{input->FileOutputStream(target).use{output->
                    val bytes=ByteArray(256*1024);var length=0L
                    while(true){
                        cancelled();if(stop())throw InterruptedIOException("Private source adoption interrupted")
                        val n=input.read(bytes);if(n<0)break;if(n==0)continue
                        length=Math.addExact(length,n.toLong());check(length<=item.length)
                        output.write(bytes,0,n)
                    }
                    check(length==item.length);output.fd.sync()
                }}
            }
            check(NexusOriginalStore.matches(target,item.length,item.sha256)){"Adopted source differs from exact original"}
            true
        }catch(t:Throwable){target.delete();throw t}
    }
    /** Confirm what was selected, not what now occupies an old path.
     * This preflight does not contact TeraBox or allocate a working file. */
    internal fun selectedCloudUri(uri:Uri,identity:String):Uri {
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val version=FgTeraboxDocumentsProvider.revisionForUri(uri)
        if(version==null){
            check(identity!=uri.toString()){
                "Refresh the TeraBox folder and choose this video again. The selection has no exact revision."
            }
            return NexusPlaybackHistory.boundCloudUri(uri,NexusPlaybackHistory.Binding("cloud",identity))
        }
        NexusPlaybackHistory.selectedCloud(file.scope,file.path,file.size,version,uri.toString(),identity,null)
        return uri
    }

    /** Intake the selected cloud revision directly into the editor working
     * session. The former verify/discard/download/hash sequence read every
     * episode twice over the network and then again from storage. */
    internal fun prepareCloud(context:Context,uri:Uri,title:String,mime:String,identity:String,
        stop:()->Boolean,progress:(Long,Long)->Unit):NexusRegistry.Item=locked{
        cancelled()
        check(!stop()&&mime.startsWith("video/")){"Video preparation cancelled"}
        val selected=selectedCloudUri(uri,identity)
        val remote=NexusCloudIdentity.selected(context,selected)
        fun checkSelection(){
            check(!stop()&&NexusCloudIdentity.selected(context,selected)==remote){"Selected episode changed"}
        }
        val registry=NexusRegistry(context)
        val folder=folder(context)
        val previous=registry.findSourceIdentity("cloud-verified",remote.account,"terabox:"+remote.account+":"+remote.fsId)
        if(previous!=null&&registry.exactVerifiedCloudLocation(previous)?.let{
            it.account==remote.account&&it.fsId==remote.fsId&&it.path==remote.path&&it.length==remote.bytes&&it.md5==remote.md5
        }==true){
            val target=File(folder,previous.sha256+".media")
            if(retained(target,previous,InputProgress{_,bytes->progress(bytes,remote.bytes)})!=null){
                checkSelection()
                progress(remote.bytes,remote.bytes);return@locked previous
            }
        }
        room(folder,remote.bytes)
        val part=File.createTempFile("source-",".part",folder)
        try{
            progress(0,remote.bytes)
            val item=FileOutputStream(part).use{output->
                NexusCloudIdentity.verifySelectedTo(context,selected,title,mime,remote,output,stop,progress)
                    .also{output.fd.sync()}
            }
            cancelled();checkSelection()
            check(part.length()==item.length){"Incomplete temporary original"}
            val target=File(folder,item.sha256+".media")
            if(retained(target,item,null)==null){
                check(part.renameTo(target)){"Temporary original could not be committed"}
                remember(target,item.sha256,item.length)
            }
            item
        }finally{part.delete()}
    }

    /** SHA identifies the bytes, not the chosen location or its authority.
     * A restored location must not be silently replaced with another account
     * that happens to have the same video. Legacy callers select by SHA. */
    @JvmStatic fun selected(context:Context,sha:String,location:Long):NexusRegistry.Item {
        cancelled()
        require(location>=0)
        val registry=NexusRegistry(context)
        val item=if(location==0L)registry.find(sha) else registry.findLocation(location,sha)
        check(item!=null && item.mime.startsWith("video/") && item.sha256==sha) {
            "A selected video location is no longer available. Reopen the original."
        }
        if(item.sourceKind==NexusDeviceEpisodes.KIND)
            NexusDeviceEpisodes.requireLocal(item,registry.localPresent(item),registry.isPublicationStaging(sha))
        else if(location>0 && (item.sourceKind=="cloud-verified" || !registry.localPresent(item)))
            readCloud(item){NexusCloudRetention.requireProcessingSource(context,item)}
        cancelled()
        return item
    }
    @JvmStatic fun recheck(context:Context,locations:Map<String,Long>){
        for((sha,location) in locations){require(location>0);selected(context,sha,location)}
    }

    @JvmStatic @JvmOverloads fun file(context:Context,item:NexusRegistry.Item,progress:InputProgress?=null,
                                     strictLocal:Boolean=false):File=locked{
        cancelled()
        val registry=NexusRegistry(context)
        val hashProgress=java.util.function.LongConsumer{bytes->progress?.report("checking_bytes",bytes)}
        if(strictLocal || item.sourceKind==NexusDeviceEpisodes.KIND){
            // This selection grants a private copy only. Neither a cached
            // cloud stage nor a same-SHA remote location can replace it.
            val exact=registry.findLocation(item.locationId,item.sha256)?:error("The selected copy is unavailable.")
            check(exact.registeredSelectionKey()==item.registeredSelectionKey() && exact.sourceKind!="cloud-verified")
            if(exact.sourceKind==NexusDeviceEpisodes.KIND)
                NexusDeviceEpisodes.requireLocal(exact,registry.localPresent(exact),registry.isPublicationStaging(exact.sha256))
            else check(registry.localPresent(exact) && !registry.isPublicationStaging(exact.sha256)){
                "Restore the selected Library copy, then reopen this timeline."
            }
            val original=registry.original(exact)
            check(NexusOriginalStore.matches(original,exact.length,exact.sha256,hashProgress)){
                "The selected copy changed. Restore that original before editing."
            }
            return@locked original
        }
        val existing=synchronized(this){working?.directory}
        if(existing!=null){
            val target=File(existing,item.sha256+".media")
            retained(target,item,progress)?.let{return@locked it}
        }
        if(registry.localPresent(item)&&!registry.isPublicationStaging(item.sha256)){
            val original=registry.original(item)
            check(NexusOriginalStore.matches(original,item.length,item.sha256,hashProgress)){"Local original failed verification"}
            return@locked original
        }
        require(item.sha256.matches(Regex("[0-9a-f]{64}"))){"Original identity unavailable"}
        val folder=folder(context);room(folder,item.length)
        val target=File(folder,item.sha256+".media")
        val part=File.createTempFile("source-",".part",folder)
        try{
            val sha=MessageDigest.getInstance("SHA-256")
            // Calling the internal exact-location reader keeps the typed
            // failure which the Android ContentProvider boundary discards.
            val remote=readCloud(item){NexusCloudRetention.openExactRemote(context,item)}
            android.os.ParcelFileDescriptor.AutoCloseInputStream(remote).use{input->
                FileOutputStream(part).use{output->
                    val bytes=ByteArray(262144);var count=0L;var reported=0L
                    progress?.report("staging_bytes",0)
                    while(true){
                        cancelled()
                        val n=readCloud(item){input.read(bytes)}
                        if(n<0)break
                        if(n==0)continue
                        if(n>item.length-count)throw IOException("Cloud stream exceeded expected size")
                        output.write(bytes,0,n);sha.update(bytes,0,n);count+=n
                        if(count-reported>=4L*1024*1024){progress?.report("staging_bytes",count);reported=count}
                    }
                    check(count==item.length&&digest(sha.digest())==item.sha256){"Cloud original failed integrity verification"}
                    output.fd.sync()
                    progress?.report("staging_bytes",count)
                }
            }
            cancelled()
            check(part.renameTo(target)){"Temporary original could not be committed"}
            remember(target,item.sha256,item.length)
        }finally{part.delete()}
    }
}
