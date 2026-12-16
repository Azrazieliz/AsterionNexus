package com.asterion.nexus

import android.app.Instrumentation
import android.content.Context
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduRemoteReceipt
import com.azrael.pixivdumpsync.NduSettings
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real Android filesystem interruption/recovery and simultaneous admission. */
object NexusArtworkStorageSimulation {
    /** Called with the acquisition fixture's isolated database and files,
     * never the device owner's account or actual upload scheduler. */
    internal fun phoneStageOwnership(context:Context){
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
        val epoch=NduSettings.policyEpoch(context)
        val scopes=mapOf(upload to browser)
        val uri=NexusLibraryProvider.uriFor(context,sha)
        NduCloudQueue(context).use{queue->
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch))
            queue.approvePhoneUpload(upload,uri,"Note.txt","/Drafts",19L,epoch)
        }
        NduCloudQueue(context).use{queue->
            check(NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch))
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch+1))
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,mapOf(upload to upload),epoch))
            queue.enqueueScoped(NexusPhoneUpload.CATEGORY,"Note.txt",uri,upload,"/Drafts",19L)
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch))
            val row=checkNotNull(queue.phonePublication(uri.toString(),upload,"Note.txt",19L))
            check(queue.command(row,NduCloudQueue.PublicationAction.CANCEL))
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch))
            check(queue.waitingScoped(upload,true,epoch).count==0)
        }
        registry.markGalleryRouteQueued(route,item.locationId)
        check(registry.phoneOwnedStage(sha,browser,upload))
        check(!registry.phoneOwnedStage(sha,upload,browser))
        // A new name can share private storage, never the first request,
        // its receipt, or its now-cancelled permission.
        check(registry.phoneStageSizeHint(browser,upload,item.length))
        check(registry.reusablePhoneStage(browser,upload,sha,item.length))
        check(!registry.reusablePhoneStage(upload,browser,sha,item.length))
        check(!registry.reusablePhoneStage(browser,upload,sha,item.length+1))
        val alternate="Other.txt"
        val key=NexusPhoneUpload.source(browser,upload,"/Drafts",19L,alternate,item.length,sha)
        registry.reservePhoneUpload(key,browser,upload,"/Drafts",19L)
        check(runCatching{
            registry.reusePhoneStage(browser,upload,"/Drafts",20L,alternate,item.mime,item.length,sha,{error("No approval")}){}
        }.isFailure)
        check(runCatching{
            registry.reusePhoneStage(browser,upload,"/Drafts",19L,alternate,item.mime,item.length,sha,{error("No approval")}){
                throw InterruptedIOException()
            }
        }.exceptionOrNull() is InterruptedIOException)
        check(registry.findSourceIdentity(NexusPhoneUpload.KIND,upload,key)==null)
        NduCloudQueue(context).use{queue->
            check(!queue.approvedIntake(upload,uri,alternate,"/Drafts",19L,epoch))
            check(queue.phonePublication(uri.toString(),upload,alternate,19L)==null)
            var seen=0L
            val copy=registry.reusePhoneStage(browser,upload,"/Drafts",19L,alternate,item.mime,item.length,sha,{
                check(seen==item.length)
                queue.approvePhoneUpload(upload,uri,alternate,"/Drafts",19L,epoch){}
            }){seen=it}
            check(seen==item.length&&copy.locationId!=item.locationId&&registry.original(copy)==registry.original(item))
            val next=checkNotNull(registry.galleryRouteForLocation(copy.locationId))
            check(registry.phoneUploadFolder(next,browser)==19L)
            check(NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch))
            check(!registry.reusablePhoneStage(browser,upload,sha,item.length))
            queue.enqueueScoped(NexusPhoneUpload.CATEGORY,alternate,uri,upload,"/Drafts",19L)
            registry.markGalleryRouteQueued(next,copy.locationId)
            check(registry.reusablePhoneStage(browser,upload,sha,item.length))
            val row=checkNotNull(queue.phonePublication(uri.toString(),upload,alternate,19L))
            check(row.state!="CANCELLED"&&queue.phonePublication(uri.toString(),upload,"Note.txt",19L)?.state=="CANCELLED")
            check(queue.command(row,NduCloudQueue.PublicationAction.CANCEL))
        }
        // A separate edition holding the same bytes is not a second
        // phone file. Its staging cannot be released by a phone receipt.
        registry.ingestForPublication(bytes.inputStream(),"Edition.txt","text/plain",
            "nexus-derivative","device",UUID.randomUUID().toString(),bytes.size.toLong(),sha)
        check(registry.isPublicationStaging(sha)&&!registry.phoneOwnedStage(sha,browser,upload))
        check(!registry.reusablePhoneStage(browser,upload,sha,item.length))
        latePhoneIntake(context)
    }

    /** Simulate a lost wake, a later approved original and reopening the
     * worker DB between two overflow pages. No network or provider client. */
    private fun latePhoneIntake(context:Context){
        val browser=UUID.randomUUID().toString()
        val upload=UUID.randomUUID().toString()
        val host="www.terabox.com"
        val lease=NduSettings.UploadAccount(browser,upload,"not used",host,"fixture only")
        val prefs=context.getSharedPreferences("nocturne_ndus_cloud",0)
        check(prefs.edit().putBoolean("enabled",false).remove("confirmed-phone-wake").commit())
        check(context.getSharedPreferences("fg_terabox_secure",0).edit().putString("preview_scope",browser)
            .putString("ndus","not used").putString("iv","not used").commit())
        check(context.getSharedPreferences("nexus_upload_account_vault",0).edit()
            .putString("$browser:scope",upload).putString("$browser:domain",host)
            .putString("$browser:cipher",lease.cipherIdentity).commit())
        check(NduSettings.stillAuthorized(context,lease))
        val scopes=NduSettings.phoneWakeScopes(context)
        check(scopes==mapOf(upload to browser))
        val registry=NexusRegistry(context)
        val source="Interrupted phone fixtures "+UUID.randomUUID()
        val bytes=source.toByteArray()
        val sha=NexusOriginalStore.sourceKey(source)
        val uri=NexusLibraryProvider.uriFor(context,sha)
        val path="/Selected"
        val id=401L
        val staleEpoch=NduSettings.policyEpoch(context)
        val epoch=staleEpoch+1
        val cap=NexusPhoneUpload.INTAKE_PAGE
        val stale=cap*2+5
        val kind=NduCloudQueue.RecoveryKind.GALLERY
        fun stage(name:String):NexusRegistry.Item {
            val key=NexusPhoneUpload.source(browser,upload,path,id,name,bytes.size.toLong(),sha)
            registry.reservePhoneUpload(key,browser,upload,path,id)
            return registry.ingestForPublication(bytes.inputStream(),name,"application/octet-stream",
                NexusPhoneUpload.KIND,upload,key,bytes.size.toLong(),sha)
        }
        val last="Fresh approval.bin"
        val staleIds=NduCloudQueue(context).use{queue->
            val ids=(0 until stale).map{i->
                val name="Revoked-$i.bin"
                queue.approvePhoneUpload(upload,uri,name,path,id,staleEpoch)
                stage(name).locationId
            }
            // Same account and bytes; only the last exact name was approved
            // after revocation. None of the stale copies may be acknowledged.
            check(prefs.edit().putLong("publication-epoch",epoch).remove("confirmed-phone-wake").commit())
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch))
            val older=checkNotNull(queue.sweep(kind,"phone-intake"){registry.publicationCeiling(true)})
            check(older.ceiling==ids.last()&&older.visited==0L)
            queue.approvePhoneUpload(upload,uri,last,path,id,epoch)
            stage(last)
            check(registry.pendingPhoneIntakes(upload,browser,0L,Long.MAX_VALUE,cap+1).map{it.locationId}==ids.take(cap+1))
            check(queue.waitingScoped(upload,true,epoch).count==0)
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,mapOf(upload to upload),epoch))
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,staleEpoch))
            check(NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch))
            ids
        }
        // The first pass has an older ceiling; the next must cover the
        // newly committed tail. Both passes keep their cursor on reopen.
        repeat(2){pass->
            repeat(2){page->
                NduCloudQueue(context).use{queue->
                    check(NexusCloudPublication.recoverUnassigned(context,queue,kind,listOf(lease),epoch,stop={false}))
                    val mark=checkNotNull(queue.sweep(kind,"phone-intake"){error("Lost durable intake cursor")})
                    check(mark.visited==staleIds[(page+1)*cap-1])
                    check(queue.waitingScoped(upload,true,epoch).count==0)
                }
            }
            if(pass==0)NduCloudQueue(context).use{queue->
                check(NexusCloudPublication.recoverUnassigned(context,queue,kind,listOf(lease),epoch,stop={false}))
                check(queue.waitingScoped(upload,true,epoch).count==0)
            }
        }
        NduCloudQueue(context).use{queue->
            check(!NexusCloudPublication.recoverUnassigned(context,queue,kind,listOf(lease),epoch,stop={false}))
            check(queue.nextBatchScoped(upload,10,true,epoch).single().name==last)
            check(!NexusPhoneUpload.needsIntakeSweep(context,queue,scopes,epoch))
            check(registry.pendingPhoneIntakes(upload,browser,0L,Long.MAX_VALUE,100).map{it.locationId}==staleIds)
            check(prefs.edit().putBoolean("enabled",true).commit())
            var pages=0
            while(NexusCloudPublication.recoverUnassigned(context,queue,kind,listOf(lease),stop={false})){
                check(++pages<10)
            }
            check(queue.nexusPublications().count{it.scope==upload}==1)
            check(queue.nextBatchScoped(upload,10,true).single().name==last)
            check(registry.pendingPhoneIntakes(upload,browser,0L,Long.MAX_VALUE,100).map{it.locationId}==staleIds)
            val job=queue.nextBatchScoped(upload,10,true).single()
            check(NexusPhoneUpload.pickerSource(registry,job,browser,sha))
            check(!NexusPhoneUpload.pickerSource(registry,job.copy(destinationFolderId=id+1),browser,sha))
            check(!NexusPhoneUpload.pickerSource(registry,job.copy(name="Different.bin"),browser,sha))
            check(NexusPhoneUpload.pickerSource(registry,job.copy(destination="/Renamed"),browser,sha))
        }
        registeredApproval(context,lease)
        cleanupRevocation(context,lease)
    }

    /** No provider, scheduler or account access. Stop after the writes,
     * reopen the ledger and ensure both halves rolled back. Then retain
     * only the reviewed location even when an identical alias exists. */
    private fun registeredApproval(context:Context,lease:NduSettings.UploadAccount){
        val registry=NexusRegistry(context)
        val text="Registered phone "+UUID.randomUUID()
        val sha=NexusOriginalStore.sourceKey(text)
        val uri=NexusLibraryProvider.uriFor(context,sha)
        val bytes=text.toByteArray()
        val epoch=NduSettings.policyEpoch(context)
        val scope=lease.scope
        val name="Selected.bin"
        val path="/Review"
        val folder=781L
        fun copy()=registry.ingest(bytes.inputStream(),name,"application/octet-stream","document","device",
            UUID.randomUUID().toString(),bytes.size.toLong(),sha)
        val selected=copy()
        val other=copy()
        check(selected.locationId!=other.locationId&&registry.phoneUploadSource(selected))
        NduCloudQueue(context).use{queue->
            var calls=0
            val stopped=runCatching{queue.enqueueRegisteredPhone(lease,uri,name,path,folder,epoch,selected.locationId){
                ++calls==2
            }}
            check(stopped.exceptionOrNull() is InterruptedIOException&&calls==2)
        }
        NduCloudQueue(context).use{queue->
            check(queue.phonePublication(uri.toString(),scope,name,folder)==null)
            check(!queue.approvedIntake(scope,uri,name,path,folder,epoch))
            val saved=queue.enqueueRegisteredPhone(lease,uri,name,path,folder,epoch,selected.locationId){false}
            check(saved.editionLocation==selected.locationId&&saved.oneOffEpoch==epoch)
        }
        NduCloudQueue(context).use{queue->
            val row=checkNotNull(queue.phonePublication(uri.toString(),scope,name,folder))
            check(!queue.approvedIntake(scope,uri,name,path,folder,epoch))
            check(runCatching{queue.approvePhoneUpload(scope,uri,name,path,folder,epoch)}.isFailure)
            check(runCatching{
                queue.enqueueRegisteredPhone(lease,uri,name,path,folder,epoch,other.locationId){false}
            }.isFailure)
            val job=queue.nextBatchScoped(scope,10,true).single{it.name==name&&it.uri==uri.toString()}
            check(job.editionLocation==selected.locationId&&queue.isRunnable(job))
            // A pre-upgrade grant without a retained source cannot pick
            // either present same-byte Library copy on the owner's behalf.
            val legacy=job.copy(editionLocation=null)
            check(!checkNotNull(NexusCloudPublication.editionLease(context,legacy,lease)).current(true))
            check(!queue.isRunnable(job.copy(editionLocation=other.locationId)))
            val guard=checkNotNull(NexusCloudPublication.editionLease(context,job,lease))
            check(guard.current(true))
            check(!queue.holdPhoneName(job.copy(editionLocation=other.locationId),0L))
            check(queue.holdPhoneName(job,0L))
            val held=checkNotNull(queue.publication(row.ledgerId))
            check(held.error==NduCloudQueue.PHONE_NAME_HOLD&&!held.receiptValid)
            check(!queue.isRunnable(job)&&queue.nextBatchScoped(scope,10,true).none{it.uri==job.uri})
            check(queue.nextBatchScoped(scope,10,true).any{it.uri!=job.uri})
            val subject=NduCloudQueue.PhoneSubject(name,job.uri,selected.locationId)
            val unrelated=mapOf(subject.copy(location=null) to 0,subject.copy(location=other.locationId) to 1,
                subject.copy(name="Another.bin") to 2,subject.copy(uri="different") to 3)
            fun match(rows:Map<NduCloudQueue.PhoneSubject,Int>,target:String=path,id:Long=folder)=
                queue.firstHeldPhoneName(scope,target,id,rows){false}
            val selection=unrelated+(subject to 4)
            check(match(selection)==4&&match(unrelated)==-1&&match(selection,"/Other")==-1&&match(selection,path,folder+1)==-1)
            check(!queue.command(held,NduCloudQueue.PublicationAction.PAUSE))
            check(!queue.command(row,NduCloudQueue.PublicationAction.RETRY,epoch))
            check(queue.command(held,NduCloudQueue.PublicationAction.RETRY,epoch))
            val retried=checkNotNull(queue.publication(row.ledgerId))
            check(retried.error==null&&match(selection)==-1&&!queue.holdPhoneName(job,0L))
            check(retried.authorityGeneration>job.authority&&!queue.isRunnable(job))
            registry.retainedResultIndex().use{helper->
                check(helper.writableDatabase.delete("locations","id=?",arrayOf(selected.locationId.toString()))==1)
            }
            check(!guard.current(true)&&registry.phoneUploadSource(other))
            check(queue.publication(row.ledgerId)==retried)
            check(queue.command(retried,NduCloudQueue.PublicationAction.CANCEL))
        }
    }

    /** Local fixture only. Inject the receipt, withdraw its exact approval
     * after PREPARED and assert both unlink and journal completion refuse. */
    private fun cleanupRevocation(context:Context,lease:NduSettings.UploadAccount){
        val registry=NexusRegistry(context)
        val text="Cleanup revocation fixture "+UUID.randomUUID()
        val bytes=text.toByteArray()
        val sha=NexusOriginalStore.sourceKey(text)
        val uri=NexusLibraryProvider.uriFor(context,sha)
        val upload=lease.scope
        val browser=lease.browserScope
        val name="Cleanup fixture.bin"
        val path="/Review"
        val folder=729L
        val remoteId=812L
        val epoch=NduSettings.policyEpoch(context)
        val source=NexusPhoneUpload.source(browser,upload,path,folder,name,bytes.size.toLong(),sha)
        registry.reservePhoneUpload(source,browser,upload,path,folder)
        val item=registry.ingestForPublication(bytes.inputStream(),name,"application/octet-stream",
            NexusPhoneUpload.KIND,upload,source,bytes.size.toLong(),sha)
        val route=checkNotNull(registry.galleryRouteForLocation(item.locationId))
        val at=System.currentTimeMillis()
        val hash="a".repeat(32)
        val remotePath="$path/$name"
        registry.bindReadbackRemote(item,browser,remoteId,remotePath,item.length,hash,at)
        NduCloudQueue(context).use{queue->
            check(registry.cleanupCandidate(sha,browser,remoteId)==null)
            queue.approvePhoneUpload(upload,uri,name,path,folder,epoch)
            queue.enqueueScoped(NexusPhoneUpload.CATEGORY,name,uri,upload,path,folder)
            registry.markGalleryRouteQueued(route,item.locationId)
            val job=queue.nextBatchScoped(upload,10,true).single{it.uri==uri.toString()}
            check(queue.completed(job,NduRemoteReceipt(remotePath,item.length,remoteId,hash,at).withReadback(sha,at)))
            val remote=checkNotNull(registry.cleanupCandidate(sha,browser,remoteId))
            val prefs=context.getSharedPreferences("nocturne_ndus_cloud",0)
            var checks=0
            fun grant(expected:Long,before:()->Unit={})=NexusRegistry.StagingAuthorization(remote,upload){phoneOwned,required->
                check(phoneOwned&&required==setOf(upload))
                before()
                NduSettings.uploadBindingCurrent(context,lease)&&NduSettings.policyEpoch(context)==expected&&
                    queue.exactStagingReceipt(uri.toString(),upload,remote,phoneOwned)
            }
            val old=grant(epoch){
                if(++checks==3)check(prefs.edit().putLong("publication-epoch",epoch+1L).remove("confirmed-phone-wake").commit())
            }
            check(registry.canReleaseStaging(remote,old))
            val denial=runCatching{NexusCloudPublication.withArtworkIntakeLock(context){
                registry.evictAfterReadback(item,remote,at,old){true}
            }}.exceptionOrNull()
            check(denial is InterruptedIOException&&checks==3&&registry.verifyOriginal(item))
            check(!registry.canReleaseStaging(remote,old))
            check(!queue.exactStagingReceipt(uri.toString(),upload,remote,true))
            check(queue.receiptForScoped(uri.toString(),upload)?.fullReadbackVerified==true)
            // Simulate death after unlink but before updating the journal,
            // on this fixture's bytes only. A stale approval can't finish it.
            check(registry.original(item).delete())
            fun stillPrepared()=registry.stagedLocations(browser,remoteId-1L,remoteId,1).singleOrNull()?.fsId==remoteId
            check(stillPrepared())
            check(runCatching{registry.completeInterruptedEviction(item,remote,at,old){true}}.exceptionOrNull() is InterruptedIOException)
            check(stillPrepared())
            val saved=checkNotNull(queue.phonePublication(uri.toString(),upload,name,folder))
            check(queue.renewPhoneCleanup(saved,epoch+1))
            registry.completeInterruptedEviction(item,remote,System.currentTimeMillis(),grant(epoch+1)){true}
            check(!stillPrepared()&&queue.phonePublication(uri.toString(),upload,name,folder)?.receiptValid==true)
        }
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
