package com.asterion.nexus

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.asterion.videoflow.DirectTransferIndex
import com.azrael.pixivdumpsync.DirectRetryVault
import com.azrael.pixivdumpsync.NduBoundUpload
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduRemoteReceipt
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NexusDownloadStaging
import com.azrael.pixivdumpsync.OriginalFileReceipt
import com.azrael.pixivdumpsync.OriginalReceiptState
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** No provider, service or network. Android's completed descriptor and
 * the final TeraBox stream are files under a disposable isolated root.
 * The application owns the format/byte checks, intake, outbox, projection,
 * exact Library open, release proof and interrupted-cleanup recovery. */
internal object NexusDirectBookReceiptFixture {
    fun run(isolated:Context){
        val context=object:ContextWrapper(isolated){
            override fun getApplicationContext():Context=this
            override fun getSystemService(name:String):Any?=
                if(name==Context.JOB_SCHEDULER_SERVICE)null else super.getSystemService(name)
        }
        check(!NduSettings.enabled(context)&&NduSettings.oneOffEpoch(context)==0L)
        val root=UUID.randomUUID()
        val upload=UUID.randomUUID().toString()
        val browser=UUID.randomUUID().toString()
        val folder="/My comics"
        val name="One page.zip"
        val request=DirectRetryVault.Request(301L,"https://example.invalid/one.zip","COMICS",
            name,null,0,0L,true,upload,root.toString(),folder)
        val temporary=File(context.noBackupFilesDir,"android-transfer")
        val color=0xff4a83c0.toInt()
        ZipOutputStream(temporary.outputStream()).use{zip->
            zip.putNextEntry(ZipEntry("001.png"))
            val page=Bitmap.createBitmap(32,48,Bitmap.Config.ARGB_8888)
            try{
                page.eraseColor(color)
                check(page.compress(Bitmap.CompressFormat.PNG,100,zip))
            }finally{page.recycle()}
            zip.closeEntry()
        }
        val payload=temporary.readBytes()
        val size=payload.size.toLong()
        check(OriginalFileReceipt.inspect(name,payload,payload,size).valid)
        val manifest=payload.inputStream().use{NduBoundUpload.scan(it,size,128,{false})}
        fun commit(length:Long)=ParcelFileDescriptor.open(temporary,ParcelFileDescriptor.MODE_READ_ONLY).use{
            NexusDownloadStaging.commitDescriptor(context,request,it,length)
        }
        check(runCatching{commit(size+1)}.isFailure)
        val observed=commit(size)
        check(observed.sha==manifest.sha256&&observed.length==size&&observed.sourceSha==observed.sha)
        OriginalReceiptState.recordStaged(context,request.id,observed)
        val handoff=checkNotNull(OriginalReceiptState.staged(context,request.id))
        val item=handoff.verifyRetained(context,request)
        check(item.displayName==name&&item.sourceKind=="downloader/comics"&&item.accountKey==upload)
        check(runCatching{handoff.verifyRetained(context,request.copy(destination="/Another folder"))}.isFailure)
        check(runCatching{handoff.verifyRetained(context,request.copy(selection=UUID.randomUUID().toString()))}.isFailure)
        val registry=NexusRegistry(context)
        val route=checkNotNull(registry.galleryRouteForLocation(item.locationId))
        check(route.destination==folder&&route.accountScope==upload&&route.category=="comics")
        val uri=NexusLibraryProvider.uriFor(context,item.sha256)
        val job=NduCloudQueue(context).use{queue->
            check(queue.receiptForPublication(uri.toString(),upload)==null)
            queue.nextBatchScoped(upload,5,true).single()
        }
        check(job.category=="comics"&&job.uri==uri.toString()&&job.name==name&&job.destination==folder)
        DirectTransferIndex(context).use{it.libraryHandoff(root,item)}
        val row=DirectTransferIndex(context).use{checkNotNull(it.exact(root))}
        check(row.phase=="DONE"&&row.received==size&&row.mime=="application/vnd.comicbook+zip")
        // Open the exact selected location through the production provider.
        val selected=Uri.parse(checkNotNull(row.uri))
        check(selected==NexusLibraryProvider.uriForItem(context,item))
        val provider=NexusLibraryProvider()
        provider.attachInfo(context,ProviderInfo().apply{authority=context.packageName+".library"})
        fun reopen()=ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(selected,"r"))
        reopen().use{NduBoundUpload.verifyStream(it,manifest){false}}
        ZipInputStream(reopen()).use{zip->
            check(zip.nextEntry.name=="001.png")
            val image=checkNotNull(BitmapFactory.decodeStream(zip))
            try{check(image.width==32&&image.height==48&&image.getPixel(7,11)==color)}finally{image.recycle()}
            check(zip.nextEntry==null)
        }
        // Model a fast publication before the OS cleanup retry. Nothing
        // below grants network access or invokes a TeraBox client.
        val target=File(context.noBackupFilesDir,"remote-copy")
        target.writeBytes(payload.copyOf().also{it[0]=0})
        check(runCatching{target.inputStream().use{NduBoundUpload.verifyStream(it,manifest){false}}}.isFailure)
        temporary.copyTo(target,overwrite=true)
        target.inputStream().use{NduBoundUpload.verifyStream(it,manifest){false}}
        val now=System.currentTimeMillis()
        val proof=NduRemoteReceipt("$folder/$name",size,5001L,manifest.md5,now,
            readbackSha256=manifest.sha256,readbackAt=now)
        registry.bindReadbackRemote(item,browser,proof.fsId,proof.path,size,manifest.md5,now)
        NduCloudQueue(context).use{queue->
            check(runCatching{queue.completed(job,proof.copy(path="/Elsewhere/$name"))}.isFailure)
            check(queue.completed(job,proof))
        }
        val remote=checkNotNull(registry.remote(browser,proof.fsId))
        registry.evictAfterReadback(item,remote,now,true)
        check(!registry.localPresent(item)&&temporary.isFile)
        check(runCatching{handoff.verifyRetained(context,request)}.isFailure)
        // The only account's opaque upload ID is not the browser slot.
        check(context.getSharedPreferences("fg_terabox_secure",0).edit().putString("preview_scope",browser)
            .putString("ndus","unused fixture marker").putString("iv","unused fixture marker").commit())
        val pair=context.getSharedPreferences("nexus_upload_account_vault",0)
        check(pair.edit().putString("$browser:scope",upload).commit())
        check(NduSettings.browserForReceipt(context,upload)==browser)
        check(registry.remote(upload,proof.fsId)==null)
        check(handoff.verifyRetained(context,request).locationId==item.locationId)
        registry.noteRemoteMove(browser,proof.fsId,proof.path,"/Another/$name",size,manifest.md5)
        check(runCatching{handoff.verifyRetained(context,request)}.isFailure)
        check(temporary.readBytes().contentEquals(payload))
    }
}
