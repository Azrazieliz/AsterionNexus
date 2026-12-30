package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.LruCache
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.KoikatsuCards
import com.openlocal.office.core.KoikatsuCardData
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

/** Only original bytes can identify the appended donor payload. Artwork,
 * thumbnails, paths, extensions and text labels are not identity evidence.
 * Nothing in the private trailer is executed, extracted or sent here. */
internal object NexusCardMarker {
    const val ACTION="Inspect PNG and character data"
    fun possible(mime:String,name:String)=mime.equals("image/png",true)||
        name.endsWith(".png",true)&&mime.substringBefore('/')=="image"
    internal data class Reading(val evidence:KoikatsuCards.Evidence?,val bytes:Long,val uri:Uri,
                               val observation:NexusObservedDeviceImage?=null,
                               val card:KoikatsuCardData.Card?=null,val decodeError:String?=null)
    private data class Inspection(val evidence:KoikatsuCards.Evidence?,
                                  val card:KoikatsuCardData.Card?=null,val failure:String?=null)
    private fun inspectRanges(size:Long,source:KoikatsuCards.OriginalRange,automatic:Boolean):Inspection{
        val evidence=KoikatsuCards.inspect(size,source)
        if(automatic||evidence==null)return Inspection(evidence)
        return try{
            Inspection(evidence,KoikatsuCardData.read(size,source,evidence))
        }catch(e:IOException){
            if(e is InterruptedIOException)throw e
            Inspection(evidence,failure=e.message?:"Unsupported character payload")
        }
    }
    private val markers=LruCache<String,Reading>(512)
    private val visible=Dispatchers.IO.limitedParallelism(2)
    private fun checkActive(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Inspection stopped")
    }

    private fun ranges(context:Context,uri:Uri,size:Long,automatic:Boolean):Inspection{
        if(size<0){
            check(!automatic)
            return Inspection(KoikatsuCards.inspect(context,uri),failure="Original must expose exact seekable character data")
        }
        try{
            val source=context.contentResolver.openAssetFileDescriptor(uri,"r")?:throw IOException("Original unavailable")
            source.use{fd->
                check(fd.length<0L||fd.length==size)
                return inspectRanges(size,KoikatsuCards.OriginalRange{offset,count->
                    require(offset>=0&&count>0&&offset<=size-count)
                    val buffer=ByteArray(count)
                    var used=0
                    while(used<count){
                        checkActive()
                        val n=Os.pread(fd.fileDescriptor,buffer,used,count-used,
                            Math.addExact(fd.startOffset,offset+used))
                        if(n<=0)throw EOFException("Original range unavailable")
                        used+=n
                    }
                    buffer
                },automatic)
            }
        }catch(failure:Exception){
            // Do not turn a scrolling thumbnail into a full pipe transfer.
            if(automatic||((failure as? ErrnoException)?:failure.cause as? ErrnoException)?.errno!=OsConstants.ESPIPE)throw failure
            return Inspection(KoikatsuCards.inspect(context,uri),failure="Original must expose exact seekable character data")
        }
    }

    internal fun inspect(c:Context,uri:Uri,listing:NexusObservedDeviceImage?,
                        automatic:Boolean,expected:NexusCloudOperations.Remote?=null):Reading{
        checkActive()
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            val client=FgTeraboxClient.forScope(c,file.scope)
            client.requireScope(file.scope)
            val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
            if(automatic&&(requested==null||requested.md5.isNullOrBlank()))
                throw IOException("A checksum-pinned original is needed")
            val key="cloud:"+NexusOriginalStore.sourceKey(uri.toString())
            if(automatic)markers.get(key)?.let{return it}
            val pin=NexusViewerOriginalPin()
            fun refresh():NexusViewerOriginalPin.Bound{
                checkActive()
                client.requireScope(file.scope)
                val bound=pin.bind(file.scope,file.path,file.size,requested,client.fileDetails(file.path))
                if(expected!=null)check(expected==NexusCloudOperations.Remote(file.scope,bound.revision.objectId,
                    file.path,bound.revision.size,bound.md5))
                return bound
            }
            val selected=if(automatic)requireNotNull(requested) else refresh().qualifiedRevision()
            val inspected=inspectRanges(file.size,KoikatsuCards.OriginalRange{offset,count->
                checkActive()
                client.requireScope(file.scope)
                client.readRange(file.path,offset,count,file.size,selected)
            },automatic)
            if(!automatic)refresh()
            client.requireScope(file.scope)
            val uriPin=FgTeraboxDocumentsProvider.uriForAccountSelection(file.scope,selected)
            return Reading(inspected.evidence,file.size,uriPin,card=inspected.card,decodeError=inspected.failure).also{
                if(!selected.md5.isNullOrBlank()){
                    markers.put("cloud:"+NexusOriginalStore.sourceKey(uriPin.toString()),it)
                    // Never attach an exact result to a weaker original
                    // address: a reused object clock must not hide a card.
                    if(!requested?.md5.isNullOrBlank()&&requested?.md5==selected.md5)markers.put(key,it)
                }
            }
        }
        if(uri.authority==c.packageName+".library"){
            val item=NexusLibraryProvider.selectedOriginal(c,uri)
            // A registered cloud URI is not necessarily seekable and must
            // not force a full private spool just to read card offsets.
            // Rebind explicit opens to the authenticated exact object's
            // original range route; never escape a retained-local selection
            // or send remote probes for ordinary Gallery tile rendering.
            if(!automatic&&item.sourceKind=="cloud-verified"&&!NexusLibraryProvider.retainedPin(c,uri)){
                val remote=NexusRegistry(c).exactVerifiedCloudLocation(item)
                    ?:throw IOException("Verified character location unavailable")
                val client=FgTeraboxClient.forScope(c,remote.account)
                val details=NexusCloudOperations.exactFileDetails(client,remote.account,remote.path)
                val bound=NexusViewerOriginalPin().bind(remote.account,remote.path,remote.length,null,details)
                bound.requireRetained(remote.account,remote.path,remote.fsId,remote.length,remote.md5)
                val exact=FgTeraboxDocumentsProvider.uriForAccountVersion(remote.account,remote.path,remote.length,
                    remote.fsId.toString(),bound.revision.modified,remote.md5)
                val selected=inspect(c,exact,listing,false,NexusCloudOperations.Remote(remote.account,remote.fsId,
                    remote.path,remote.length,remote.md5))
                val current=NexusLibraryProvider.selectedOriginal(c,uri)
                check(current.locationId==item.locationId&&current.sha256==item.sha256&&current.length==item.length&&
                    current.accountKey==item.accountKey){"Selected card location changed"}
                return selected
            }
            val key="library:"+item.locationId+":"+item.sha256+":"+NexusLibraryProvider.retainedPin(c,uri)
            if(automatic){
                // A provider-backed registration must never silently stage its
                // original or escape a local-only selection to classify a tile.
                if(item.sourceKind=="cloud-verified"&&uri.getQueryParameter("localPin")!="1"||
                    !NexusRegistry(c).localPresent(item))throw IOException("Use explicit inspection")
                markers.get(key)?.let{return it}
            }
            val inspected=ranges(c,uri,item.length,automatic)
            val after=NexusLibraryProvider.selectedOriginal(c,uri)
            check(after.locationId==item.locationId&&after.accountKey==item.accountKey&&after.sha256==item.sha256&&
                after.length==item.length)
            val exact=if(uri.getQueryParameter("location")==null)NexusLibraryProvider.uriForItem(c,item) else uri
            return Reading(inspected.evidence,item.length,exact,card=inspected.card,decodeError=inspected.failure).also{markers.put(key,it)}
        }
        val observed=NexusDeviceRevision.observe(c,uri)
        val revision=observed?.revision(uri)
        val pin=NexusDeviceDisplayPin(listing)
        check(pin.admit(observed?.size(),observed?.modified()))
        val key=revision?.identity()?.let{"device:"+it}
        if(automatic){
            if(key==null||NexusDeviceOrganization.treeFor(c,uri)==null)throw IOException("Use explicit inspection")
            markers.get(key)?.let{return it}
        }
        val size=observed?.size()?:-1L
        val inspected=ranges(c,uri,size,automatic)
        val after=NexusDeviceRevision.observe(c,uri)
        check(pin.admit(after?.size(),after?.modified()))
        if(automatic)check(NexusDeviceOrganization.treeFor(c,uri)!=null)
        return Reading(inspected.evidence,size,uri,observed?.let{NexusObservedDeviceImage(it.size()?:-1L,it.modified()?:0L)},inspected.card,inspected.failure).also{if(key!=null)markers.put(key,it)}
    }

    /** Failure is not evidence of an ordinary image. No registration when
     * the original cannot be checked against the selected source. */
    fun requireArtwork(c:Context,uri:Uri,expected:NexusCloudOperations.Remote?){
        val checked=inspect(c,uri,null,false,expected)
        require(checked.evidence==null){"Character data follows the PNG. Open the character from Gallery."}
    }

    /** Reopening a prepared Gallery must not initiate an original/network
     * request merely to classify a tile. An exact remembered revision is
     * useful display evidence, absence is not evidence of an ordinary PNG. */
    internal fun cachedCard(uri:Uri):Boolean{
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return false
        return markers.get("cloud:"+NexusOriginalStore.sourceKey(uri.toString()))?.evidence!=null
    }

    @Composable fun present(uri:Uri,listing:NexusObservedDeviceImage?=null):Boolean{
        val app=LocalContext.current.applicationContext
        var present by remember(uri,listing){mutableStateOf(cachedCard(uri))}
        LaunchedEffect(app,uri,listing){
            if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
                present=cachedCard(uri)
                return@LaunchedEffect
            }
            delay(750)
            present=try{
                runInterruptible(visible){inspect(app,uri,listing,true).evidence!=null}
            }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){false}
        }
        return present
    }

    @Composable fun badge(uri:Uri,modifier:Modifier,listing:NexusObservedDeviceImage?=null){
        if(present(uri,listing))Surface(modifier,shape=RoundedCornerShape(6.dp),color=NexusVisual.panel){
            Text("Card marker",Modifier.padding(horizontal=7.dp,vertical=3.dp),fontSize=11.sp,
                color=NexusVisual.silver,maxLines=1)
        }
    }

    fun show(a:Activity,uri:Uri,title:String,listing:NexusObservedDeviceImage?){
        val open=android.content.Intent(a,NexusCardOpenActivity::class.java)
            .setDataAndType(uri,"image/png").putExtra("title",title)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        listing?.let{open.putExtra("observed_bytes",it.bytes).putExtra("observed_modified",it.modified)}
        a.startActivity(open)
    }
}
