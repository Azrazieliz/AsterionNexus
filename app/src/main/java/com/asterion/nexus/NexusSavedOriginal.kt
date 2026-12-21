package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest

/** Observing an old receipt never opens a cloud stream, changes a queue, or
 * selects an account. Only an explicit check resolves its exact copy. */
internal object NexusSavedOriginal {
    enum class State { ON_DEVICE, CLOUD_RECEIPT, PENDING, UNAVAILABLE, MISSING }
    data class Binding(val upload:String,val browser:String)
    data class Local(val uri:Uri,val bytes:Long?,val verifySha:String?=null)
    data class Evidence(val state:State,val local:Local?=null,
                        val publication:NduCloudQueue.NexusPublication?=null,val binding:Binding?=null){
        val openable get()=state==State.ON_DEVICE||state==State.CLOUD_RECEIPT
        val detail get()=when(state){
            State.ON_DEVICE->"Saved on device"
            State.CLOUD_RECEIPT->"TeraBox receipt verified previously. Open checks the exact saved copy."
            State.PENDING->when(publication?.state){
                "PAUSED"->"TeraBox saving is paused. Receipt kept."
                "CANCELLED"->"TeraBox saving was cancelled. Receipt kept."
                else->"Waiting for verification of the saved TeraBox copy. Receipt kept."
            }
            State.UNAVAILABLE->if(binding!=null)"Saved receipt. Original access unavailable."
                else "Saved receipt. An exact accessible copy could not be established."
            State.MISSING->"Saved device original is missing. Receipt kept."
        }
    }
    data class Reservation(val scope:String?,val category:String,val destination:String?=null,val folder:Long?=null,
                           val sharedVideoLocation:Long?=null,val browserScope:String?=null)
    val unavailable=Evidence(State.UNAVAILABLE)
    fun localReceipt(context:Context,item:NexusRegistry.Item):Uri=NexusLibraryProvider.uriForLocalReceipt(context,item)

    private fun binding(context:Context,scope:String):Binding?=
        NduSettings.browserForReceipt(context,scope)?.let{Binding(scope,it)}

    fun registered(context:Context,registry:NexusRegistry,item:NexusRegistry.Item?,sha:String,
                   bytes:Long?,reservation:Reservation,preferLocal:Boolean=true,
                   outbox:(()->NduCloudQueue)?=null):Evidence{
        if(item==null||item.sha256!=sha||item.length<=0||bytes!=null&&item.length!=bytes)
            return Evidence(State.UNAVAILABLE,binding=reservation.scope?.let{binding(context,it)}
                ?.takeIf{reservation.browserScope==null||it.browser==reservation.browserScope})
        var exactBrowser=reservation.browserScope
        var exactVideoSelection=false
        if(reservation.sharedVideoLocation!=null){
            if(item.locationId!=reservation.sharedVideoLocation)return unavailable
            if(item.sourceKind==com.asterion.videoflow.VideoPublication.KIND){
                val pinned=registry.videoSelectionDestination(item)?:return unavailable
                if(reservation.category!="videos"||reservation.scope!=item.accountKey||
                    pinned.scope()!=reservation.scope||pinned.path()!=reservation.destination||
                    pinned.folder()!=reservation.folder||pinned.browser()!=exactBrowser)return unavailable
                exactVideoSelection=true
            }else{
                val route=registry.galleryRouteForLocation(item.locationId)
                if(route==null||route.accountScope!=reservation.scope||route.category!=reservation.category||
                    route.destination!=reservation.destination||route.folderObject==null||
                    route.folderObject!=reservation.folder)return unavailable
                val adaptiveBrowser=registry.adaptiveGalleryBrowser(route.originKey)
                if(exactBrowser!=null&&adaptiveBrowser!=null&&exactBrowser!=adaptiveBrowser)return unavailable
                exactBrowser=adaptiveBrowser?:exactBrowser
            }
        }
        // A valid local receipt does not depend on a working network, an
        // automatic-saving setting, or a temporarily unreadable outbox.
        val local=preferLocal&&registry.localPresent(item)&&try{Files.isReadable(registry.original(item).toPath())}
            catch(changed:IOException){
                // A damaged private staging file cannot shadow a matching
                // publication, or authorize a different TeraBox original.
                if(registry.localPresent(item)){
                    val route=registry.galleryRouteForLocation(item.locationId)
                    val bound=item.sourceKind=="downloader/"+reservation.category&&
                        !reservation.scope.isNullOrBlank()&&reservation.scope==item.accountKey&&
                        !reservation.destination.isNullOrBlank()&&route!=null&&
                        route.accountScope==reservation.scope&&route.category==reservation.category&&
                        route.destination==reservation.destination
                    if(!bound&&!exactVideoSelection)throw changed
                }
                false
            }
        if(local)
            return Evidence(State.ON_DEVICE,Local(localReceipt(context,item),item.length))
        val uri=NexusLibraryProvider.uriFor(context,sha).toString()
        fun publication(queue:NduCloudQueue)=queue.savedOriginalPublication(uri,reservation.scope,reservation.category,
            item.displayName,reservation.destination,reservation.folder,reservation.sharedVideoLocation)
        val row=if(outbox!=null)publication(outbox())else NduCloudQueue(context).use(::publication)
        val exact=(row?.scope?:reservation.scope)?.let{binding(context,it)}
            ?.takeIf{exactBrowser==null||it.browser==exactBrowser}
        if(row==null)return Evidence(State.UNAVAILABLE,binding=exact)
        val hasProof=row.state=="VERIFIED"&&row.receiptValid
        if(!hasProof)return Evidence(State.PENDING,publication=row,binding=exact)
        val confirmed=exact!=null&&row.sha256==sha&&row.size==item.length&&row.path!=null&&row.fsId!=null&&row.md5!=null&&
            registry.hasVerifiedCloudLocation(exact.browser,row.fsId,row.path,row.size,row.md5.lowercase(java.util.Locale.ROOT),sha)
        // Full NDU readback without its exact Registry proof or matching
        // account is historical evidence only. Never fall back by SHA/path.
        return Evidence(if(confirmed)State.CLOUD_RECEIPT else State.UNAVAILABLE,publication=row,binding=exact)
    }

    /** Legacy device receipts still work. Empty/filtered Android cursor rows
     * or inaccessible paths don't prove absence. No remote provider is queried. */
    fun device(context:Context,uri:Uri,bytes:Long?=null,sha:String?=null):Evidence{
        return when{
            uri.scheme=="file"->{
                val path=File(uri.path?:return unavailable).toPath()
                when{
                    Files.isRegularFile(path,NOFOLLOW_LINKS)&&Files.isReadable(path)->
                        localLength(uri,Files.size(path),bytes,sha)
                    Files.notExists(path,NOFOLLOW_LINKS)&&
                        path.parent?.let{Files.isDirectory(it)&&Files.isReadable(it)}==true->Evidence(State.MISSING)
                    else->unavailable
                }
            }
            uri.scheme=="content"&&uri.authority in setOf("media","downloads")->
                context.contentResolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null)?.use{c->
                    val column=c.getColumnIndex(OpenableColumns.SIZE)
                    if(column<0||!c.moveToFirst()||c.isNull(column))unavailable
                    else localLength(uri,c.getLong(column),bytes,sha)
                }?:unavailable
            else->unavailable
        }
    }

    internal fun classifyLength(reported:Long,expected:Long?):State=when{
        reported==0L->State.MISSING
        reported<0||expected!=null&&expected!=reported->State.UNAVAILABLE
        else->State.ON_DEVICE
    }
    private fun localLength(uri:Uri,reported:Long,expected:Long?,sha:String?):Evidence{
        val state=classifyLength(reported,expected)
        return Evidence(state,if(state==State.ON_DEVICE)Local(uri,reported,sha)else null)
    }

    class Changed:IOException("Saved original selection changed")

    /** Resolve at the point of use. No publisher request, alternate cloud
     * alias, outbox reconciliation or storage mutation is possible here. */
    fun checkedUri(context:Context,observed:Evidence,signal:CancellationSignal,current:()->Evidence):Uri{
        fun active(){
            signal.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Saved original check cancelled")
        }
        active()
        val uri=when(observed.state){
            State.ON_DEVICE->checkNotNull(observed.local).uri
            State.CLOUD_RECEIPT->NexusPublicationSelection.resolve(context,checkNotNull(observed.publication),
                checkNotNull(observed.binding).browser)
            else->throw IOException("Saved original is not accessible")
        }
        fun examine(input:InputStream,extent:Long){
            val expected=observed.local?.bytes?:observed.publication?.size
            val hash=observed.local?.verifySha
            if(extent>=0&&expected!=null&&extent!=expected)throw Changed()
            active()
            if(hash==null){
                // Verify actual provider byte access. A cloud proxy's stat
                // alone only reflects the retained length, not authorization.
                if(input.read()==-1)throw IOException("Saved original contains no accessible bytes")
            }else{
                // Legacy MediaStore files can be modified. Check their old
                // recorded SHA with bounded memory only on explicit Open.
                val size=checkNotNull(expected)
                val digest=MessageDigest.getInstance("SHA-256")
                val block=ByteArray(128*1024)
                var got=0L
                while(true){
                    active()
                    val count=input.read(block)
                    if(count==-1)break
                    if(count<=0||count>size-got)throw Changed()
                    digest.update(block,0,count);got+=count
                }
                if(got!=size||!hash.equals(NexusCorpusProtocol.hex(digest.digest()),true))throw Changed()
            }
        }
        active()
        if(uri.scheme=="file")FileInputStream(File(checkNotNull(uri.path))).use{examine(it,it.channel.size())}
        else{
            val descriptor=context.contentResolver.openFileDescriptor(uri,"r",signal)
                ?:throw IOException("No readable descriptor for the selected saved original")
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use{examine(it,descriptor.statSize)}
        }
        active()
        if(current()!=observed)throw Changed()
        return uri
    }
}
