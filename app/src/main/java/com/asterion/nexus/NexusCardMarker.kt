package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.text.format.Formatter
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
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Executors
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
    private data class Reading(val evidence:KoikatsuCards.Evidence?,val bytes:Long,val uri:Uri,
                               val observation:NexusObservedDeviceImage?=null)
    private val markers=LruCache<String,Reading>(512)
    private val worker=Executors.newSingleThreadExecutor()
    private val visible=Dispatchers.IO.limitedParallelism(2)
    private fun checkActive(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Inspection stopped")
    }

    private fun ranges(context:Context,uri:Uri,size:Long,automatic:Boolean):KoikatsuCards.Evidence?{
        if(size<0){
            check(!automatic)
            return KoikatsuCards.inspect(context,uri)
        }
        try{
            val source=context.contentResolver.openAssetFileDescriptor(uri,"r")?:throw IOException("Original unavailable")
            source.use{fd->
                check(fd.length<0L||fd.length==size)
                return KoikatsuCards.inspect(size){offset,count->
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
                }
            }
        }catch(failure:IOException){
            // Do not turn a scrolling thumbnail into a full pipe transfer.
            if(automatic||(failure.cause as? ErrnoException)?.errno!=OsConstants.ESPIPE)throw failure
            return KoikatsuCards.inspect(context,uri)
        }
    }

    private fun inspect(c:Context,uri:Uri,listing:NexusObservedDeviceImage?,
                        automatic:Boolean,expected:NexusCloudOperations.Remote?=null):Reading{
        checkActive()
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            val client=FgTeraboxClient.forScope(c,file.scope)
            client.requireScope(file.scope)
            val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
            if(automatic&&requested==null)throw IOException("A pinned original is needed")
            val key="cloud:"+NexusOriginalStore.sourceKey(uri.toString())
            if(automatic)markers.get(key)?.let{return it}
            val pin=NexusViewerOriginalPin()
            fun refresh():NexusViewerOriginalPin.Bound{
                checkActive()
                client.requireScope(file.scope)
                val bound=pin.bind(file.scope,file.path,file.size,requested,client.selectedFileDetails(file.path))
                if(expected!=null)check(expected==NexusCloudOperations.Remote(file.scope,bound.revision.objectId,
                    file.path,bound.revision.size,bound.md5))
                return bound
            }
            val selected=if(automatic)requireNotNull(requested) else refresh().deferredRevision()
            val evidence=KoikatsuCards.inspect(file.size){offset,count->
                checkActive()
                client.requireScope(file.scope)
                client.readRange(file.path,offset,count,file.size,selected)
            }
            if(!automatic)refresh()
            client.requireScope(file.scope)
            val uriPin=if(requested!=null)uri else FgTeraboxDocumentsProvider.uriForAccountVersion(
                file.scope,file.path,file.size,selected.objectId.toString(),selected.modified)
            return Reading(evidence,file.size,uriPin).also{if(requested!=null)markers.put(key,it)}
        }
        if(uri.authority==c.packageName+".library"){
            val item=NexusLibraryProvider.selectedOriginal(c,uri)
            val key="library:"+item.locationId+":"+item.sha256+":"+NexusLibraryProvider.retainedPin(c,uri)
            if(automatic){
                // A provider-backed registration must never silently stage its
                // original or escape a local-only selection to classify a tile.
                if(item.sourceKind=="cloud-verified"&&uri.getQueryParameter("localPin")!="1"||
                    !NexusRegistry(c).localPresent(item))throw IOException("Use explicit inspection")
                markers.get(key)?.let{return it}
            }
            val evidence=ranges(c,uri,item.length,automatic)
            val after=NexusLibraryProvider.selectedOriginal(c,uri)
            check(after.locationId==item.locationId&&after.accountKey==item.accountKey&&after.sha256==item.sha256&&
                after.length==item.length)
            val exact=if(uri.getQueryParameter("location")==null)NexusLibraryProvider.uriForItem(c,item) else uri
            return Reading(evidence,item.length,exact).also{markers.put(key,it)}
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
        val evidence=ranges(c,uri,size,automatic)
        val after=NexusDeviceRevision.observe(c,uri)
        check(pin.admit(after?.size(),after?.modified()))
        if(automatic)check(NexusDeviceOrganization.treeFor(c,uri)!=null)
        return Reading(evidence,size,uri,observed?.let{NexusObservedDeviceImage(it.size()?:-1L,it.modified()?:0L)}).also{if(key!=null)markers.put(key,it)}
    }

    /** Failure is not evidence of an ordinary image. No registration when
     * the original cannot be checked against the selected source. */
    fun requireArtwork(c:Context,uri:Uri,expected:NexusCloudOperations.Remote?){
        val checked=inspect(c,uri,null,false,expected)
        require(checked.evidence==null){"Character data follows the PNG. Use File actions → Inspect PNG and character data."}
    }

    @Composable fun present(uri:Uri,listing:NexusObservedDeviceImage?=null):Boolean{
        val app=LocalContext.current.applicationContext
        var present by remember(uri,listing){mutableStateOf(false)}
        LaunchedEffect(app,uri,listing){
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
        val dialog=AlertDialog.Builder(a).setTitle("Inspect original PNG").setMessage("Reading the PNG boundary and appended data…")
            .setNegativeButton("Cancel",null).create()
        dialog.show()
        val job=worker.submit{
            val result=runCatching{inspect(a.applicationContext,uri,listing,false)}
            a.runOnUiThread{
                if(!dialog.isShowing||a.isDestroyed||a.isFinishing)return@runOnUiThread
                dialog.dismiss()
                val reading=result.getOrNull()
                val info=reading?.evidence
                val review=AlertDialog.Builder(a).setTitle(when{
                    reading==null->"Could not verify this PNG"
                    info==null->"No character marker found"
                    else->"Koikatsu marker found"
                }).setNegativeButton("Close",null)
                when{
                    reading==null->review.setMessage("The original was unavailable, changed or could not be read within the inspection window. Check access and reopen the original.")
                    info==null->review.setMessage(title+"\n\nNo supported post-PNG character signature was found.")
                    else->{
                        val partner=NexusArchiveOperation.available(a,reading.uri)&&!NexusLibraryProvider.retainedPin(a,reading.uri)||
                            reading.uri.authority==FgTeraboxDocumentsProvider.AUTHORITY
                        review.setMessage(buildString{
                            append(title).append("\n\nPNG portrait · ").append(Formatter.formatFileSize(a,info.pngBytes))
                            if(reading.bytes>=info.pngBytes)append("\nAppended · ").append(Formatter.formatFileSize(a,reading.bytes-info.pngBytes))
                            append("\nMarker · ").append(info.marker)
                            append("\n\nThe preview is the original PNG, not a rendered mesh. A marker alone does not establish that a game can load it.")
                            if(!partner)append("\n\nSpecialist access requires a verified Library location or the connected cloud original.")
                        })
                        if(partner)review.setNeutralButton("Specialists"){_,_->
                            NexusPartnerActions.show(a,reading.uri,title,"image/png")
                        }
                    }
                }
                if(reading!=null)review.setPositiveButton("Open original"){_,_->
                    runCatching{
                        val original=android.content.Intent(a,NexusImageViewerActivity::class.java)
                            .setDataAndType(reading.uri,"image/png").putExtra("title",title)
                        reading.observation?.let{
                            original.putExtra("observed_bytes",it.bytes).putExtra("observed_modified",it.modified)
                        }
                        a.startActivity(original)
                    }.onFailure{
                        android.widget.Toast.makeText(a,"Reopen this original from its folder.",android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                review.show()
            }
        }
        dialog.setOnDismissListener{if(!job.isDone)job.cancel(true)}
    }
}
