package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit per-original native preview recovery. Do not delete the original,
 * clear the entire cache, change accounts, or ask the provider for a thumbnail. */
internal object NexusPreviewRestoration {
    private val worker=Executors.newSingleThreadExecutor()
    private val revisions=mutableStateMapOf<String,Int>()
    fun version(uri:Uri):Int=revisions[uri.toString()]?:0
    fun supported(uri:Uri,mime:String,title:String):Boolean{
        if(NexusDevicePreviews.kind(title,mime)==null)return false
        return uri.authority==FgTeraboxDocumentsProvider.AUTHORITY ||
            uri.scheme=="content" || uri.scheme=="file"
    }
    private fun restore(c:Context,uri:Uri,mime:String,title:String){
        val kind=NexusDevicePreviews.kind(title,mime)?:throw IOException("No native preview decoder for this format")
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            val version=FgTeraboxDocumentsProvider.revisionForUri(uri)
                ?:throw IOException("Select the exact versioned cloud file in Library")
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            val client=FgTeraboxDocumentsProvider.clientForUri(c,uri)
            client.requireScope(file.scope)
            check(file.path==version.path&&file.size==version.size){"Selected cloud file changed"}
            val checksum=version.md5?:com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreviewMetadata(
                c,file.scope,version.path,version.size)?.takeIf{it.objectId==version.objectId.toString()&&
                    it.modified==version.modified}?.checksum
            val exact=version.withObservedChecksum(checksum)
            val source=NexusCloudPreviewSource(file.scope,exact.path,exact.path.substringAfterLast('/'),exact.size,exact.modified,
                exact.objectId.toString(),exact.md5,kind=="book")
            // Every format repairs through the same actual persistent
            // producer used by ordinary Gallery background preparation.
            // Never send an animation archive, audio or mesh to ImageDecoder.
            val pixels=source.produce(c,client,true)?:throw IOException("Original-derived preview unavailable")
            check(pixels.width>0&&pixels.height>0&&source.hasDurable(c)){"The persistent preview was not verified"}
            client.requireScope(file.scope)
        }else if(uri.authority==c.packageName+".library"){
            if(uri.getQueryParameter("location")==null)throw IOException("Select the exact registered original location in Library")
            val item=NexusLibraryProvider.selectedOriginal(c,uri)
            check(item.mime==mime){"Selected original type changed"}
            val pixels=NexusContentThumbnail.loadChecked(c,item,true)
                ?:throw IOException("Registered original has no preview")
            check(pixels.width>0&&pixels.height>0)
        }else{
            val revision=NexusDeviceRevision.read(c,uri)
                ?:throw IOException("No stable original revision is available for durable preview restoration")
            val pixels=NexusDevicePreviews.load(c,uri,title,mime,revision.size(),revision.modified(),true,true)
                ?:throw IOException("Original preview unavailable")
            check(pixels.width>0&&pixels.height>0&&NexusDeviceRevision.read(c,uri)==revision)
        }
    }
    fun show(a:Activity,uri:Uri,mime:String,title:String){
        if(!supported(uri,mime,title))return
        val stopped=AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle("Restore native preview")
            .setMessage("Reading the exact selected original. Existing files are retained.")
            .setCancelable(false).setNegativeButton("Cancel",null).show()
        val future=worker.submit{
            val result=runCatching{restore(a.applicationContext,uri,mime,title)}
            a.runOnUiThread{
                if(a.isFinishing||a.isDestroyed||stopped.get())return@runOnUiThread
                progress.dismiss()
                if(result.isSuccess){
                    val key=uri.toString()
                    revisions[key]=(revisions[key]?:0)+1
                    AlertDialog.Builder(a).setTitle("Preview restored")
                        .setMessage("The replacement was decoded from the selected original.")
                        .setPositiveButton("Close",null).show()
                }else{
                    val failure=result.exceptionOrNull()
                    val reason=when(failure){
                        is OutOfMemoryError->"The original exceeded available decoder memory."
                        is android.graphics.ImageDecoder.DecodeException->"The original could not be decoded in its format."
                        else->failure?.message?.take(180)?:"The original is unavailable."
                    }
                    AlertDialog.Builder(a).setTitle("Preview not restored").setMessage(reason)
                        .setPositiveButton("Close",null).show()
                }
            }
        }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            stopped.set(true);future.cancel(true);progress.dismiss()
        }
    }
}
