package com.asterion.nexus

import android.app.Instrumentation
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real Android filesystem interruption/recovery and simultaneous admission. */
object NexusArtworkStorageSimulation {
    /** Called with the acquisition fixture's isolated database and files,
     * never the device owner's account or actual upload scheduler. */
    internal fun phoneStageOwnership(context:android.content.Context){
        val registry=NexusRegistry(context)
        val browser=UUID.randomUUID().toString()
        val upload=UUID.randomUUID().toString()
        val text="Phone intake "+UUID.randomUUID()
        val bytes=text.toByteArray()
        val sha=NexusOriginalStore.sourceKey(text)
        val source=NexusPhoneUpload.source(browser,upload,"/Drafts",19L,"Note.txt",bytes.size.toLong(),sha)
        registry.reservePhoneUpload(source,browser,upload,"/Drafts",19L)
        val item=registry.ingestForPublication(bytes.inputStream(),"Note.txt","text/plain",
            NexusPhoneUpload.KIND,upload,source,bytes.size.toLong(),sha)
        check(!registry.phoneOwnedStage(sha,browser,upload))
        val route=checkNotNull(registry.galleryRouteForLocation(item.locationId))
        check(registry.phoneUploadFolder(route,browser)==19L)
        val epoch=com.azrael.pixivdumpsync.NduSettings.policyEpoch(context)
        val scopes=mapOf(upload to browser)
        val uri=NexusLibraryProvider.uriFor(context,sha)
        com.azrael.pixivdumpsync.NduCloudQueue(context).use{queue->
            check(!NexusPhoneUpload.interruptedIntake(context,queue,scopes,epoch))
            queue.approvePhoneUpload(upload,uri,"Note.txt","/Drafts",19L,epoch)
        }
        com.azrael.pixivdumpsync.NduCloudQueue(context).use{queue->
            check(NexusPhoneUpload.interruptedIntake(context,queue,scopes,epoch))
            check(!NexusPhoneUpload.interruptedIntake(context,queue,scopes,epoch+1))
            check(!NexusPhoneUpload.interruptedIntake(context,queue,mapOf(upload to upload),epoch))
            queue.enqueueScoped(NexusPhoneUpload.CATEGORY,"Note.txt",uri,upload,"/Drafts",19L)
            check(!NexusPhoneUpload.interruptedIntake(context,queue,scopes,epoch))
            val row=checkNotNull(queue.phonePublication(uri.toString(),upload,"Note.txt",19L))
            check(queue.command(row,com.azrael.pixivdumpsync.NduCloudQueue.PublicationAction.CANCEL))
            check(!NexusPhoneUpload.interruptedIntake(context,queue,scopes,epoch))
            check(queue.waitingScoped(upload,true,epoch).count==0)
        }
        registry.markGalleryRouteQueued(route,item.locationId)
        check(registry.phoneOwnedStage(sha,browser,upload))
        check(!registry.phoneOwnedStage(sha,upload,browser))
        // A separate edition holding the same bytes is not a second
        // phone file. Its staging cannot be released by a phone receipt.
        registry.ingestForPublication(bytes.inputStream(),"Edition.txt","text/plain",
            "nexus-derivative","device",UUID.randomUUID().toString(),bytes.size.toLong(),sha)
        check(registry.isPublicationStaging(sha)&&!registry.phoneOwnedStage(sha,browser,upload))
    }

    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val root=File(instrumentation.targetContext.cacheDir,"staging-acceptance-"+UUID.randomUUID())
        check(root.mkdirs())
        val key=NexusOriginalStore.sourceKey("source/account")
        val source=byteArrayOf(1,2,3,4,5,6,7,8)
        val broken=object:InputStream(){
            var position=0
            override fun read():Int {if(position==4)throw IOException("fixture interruption");return source[position++].toInt()}
            override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
                if(position==4)throw IOException("fixture interruption")
                val count=minOf(length,4-position);source.copyInto(buffer,offset,position,position+count);position+=count;return count
            }
        }
        check(runCatching{NexusOriginalStore.ingestRecoverable(broken,root,-1,null,key,8)}.isFailure)
        check(NexusOriginalStore.retainedIntakeBytes(root,key)==4L)
        check(NexusOriginalStore.additionalStagingUsage(root,emptySet()).contentEquals(longArrayOf(1,4)))
        val result=NexusOriginalStore.ingestRecoverable(source.inputStream(),root,8,null,key,4)
        check(NexusOriginalStore.matches(result.file,8,result.sha256))
        val offline=object:InputStream(){override fun read():Int=error("A READY intake must not redownload")}
        check(NexusOriginalStore.ingestRecoverable(offline,root,8,result.sha256,key,0).sha256==result.sha256)
        val peers=Executors.newFixedThreadPool(2)
        val start=CountDownLatch(1)
        try{
            val receipts=(1..2).map{n->peers.submit<Boolean>{
                start.await()
                NexusPublicationLock.withLock(root){
                    val usage=NexusOriginalStore.additionalStagingUsage(root,emptySet())
                    if(usage[0]>=2||usage[1]>=12)false
                    else{
                        NexusOriginalStore.ingestRecoverable(ByteArrayInputStream(byteArrayOf(n.toByte(),8,7,6)),root,4,null,
                            NexusOriginalStore.sourceKey("peer-"+n),12-usage[1]);true
                    }
                }
            }}
            start.countDown()
            check(receipts.count{it.get(5,TimeUnit.SECONDS)}==1)
            check(NexusOriginalStore.additionalStagingUsage(root,emptySet()).contentEquals(longArrayOf(2,12)))
        }finally{peers.shutdownNow()}
        // This directory contains only this test's named fixtures.
        check(root.deleteRecursively())
        status("ARTWORK_STAGING_RECOVERY_OK interrupted unknown stream, retained prefix, READY recovery and simultaneous byte/item limits")
        // Metadata-only fixture in the isolated acceptance application.
        // Equal content in three locations must not alias identities, and
        // disconnected accounts may not display even a populated cache.
        val context=instrumentation.targetContext
        val registry=NexusRegistry(context)
        val sha=NexusOriginalStore.sourceKey("scoped-preview-"+UUID.randomUUID())
        val accountA=UUID.randomUUID().toString()
        val accountB=UUID.randomUUID().toString()
        val md5="a".repeat(32)
        val first=registry.registerVerifiedRemote(sha,accountA,1001,"/fixture/a.png",123L,md5,"image/png","a.png")
        val second=registry.registerVerifiedRemote(sha,accountA,1002,"/fixture/b.png",123L,md5,"image/png","b.png")
        val third=registry.registerVerifiedRemote(sha,accountB,1001,"/fixture/c.png",123L,md5,"image/png","c.png")
        check(listOf(first,second,third).map{it.locationId}.distinct().size==3)
        check(registry.exactVerifiedCloudLocation(first)?.path=="/fixture/a.png")
        check(registry.exactVerifiedCloudLocation(second)?.path=="/fixture/b.png")
        check(registry.exactVerifiedCloudLocation(third)?.account==accountB)
        for(item in listOf(first,second,third)){
            val uri=NexusLibraryProvider.uriForItem(context,item)
            check(uri.lastPathSegment==sha)
            context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)!!.use{
                check(it.moveToFirst()&&it.getString(0)==item.displayName)
            }
            val key=com.asterion.nexus.NexusContentThumbnail.identity(item)
            com.openlocal.office.core.FgDerivedPreviewCache.load(context,key){
                com.openlocal.office.core.FgDerivedPreviewCache.Produced(
                    android.graphics.Bitmap.createBitmap(64,64,android.graphics.Bitmap.Config.ARGB_8888),true)
            }
            check(com.openlocal.office.core.FgDerivedPreviewCache.hasCached(context,key))
            check(com.asterion.nexus.NexusContentThumbnail.load(context,item)==null){"Revoked account exposed a cached preview"}
            check(runCatching{context.contentResolver.openFileDescriptor(uri,"r")!!.close()}.isFailure){"Disconnected selected location opened another account"}
        }
        check(listOf(first,second,third).map{NexusContentThumbnail.identity(it)}.distinct().size==3)
        status("SCOPED_REGISTRY_PREVIEW_OK exact location metadata, distinct account/object cache identities and revoked access blocked")
    }
}
