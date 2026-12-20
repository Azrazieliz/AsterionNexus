package com.asterion.nexus

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.asterion.videoflow.DirectTransferIndex
import com.azrael.galleryflow.DownloadResult
import com.azrael.pixivdumpsync.DirectRetryVault
import com.azrael.pixivdumpsync.ChapterQueue
import com.azrael.pixivdumpsync.ChapterPublication
import com.azrael.pixivdumpsync.NovelEpubParser
import com.azrael.pixivdumpsync.NovelEpubQueue
import com.azrael.pixivdumpsync.NovelPublication
import com.azrael.pixivdumpsync.NovelText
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
    /** The isolated provider is a file, but eviction still requires the
     * exact ledger proof and every other obligation for the same bytes. */
    private fun release(context:Context,registry:NexusRegistry,item:NexusRegistry.Item,upload:String,
                        remote:NexusRegistry.RemoteLocation,at:Long){
        val uri=NexusLibraryProvider.uriFor(context,item.sha256).toString()
        NduCloudQueue(context).use{queue->
            val approval=NexusRegistry.StagingAuthorization(remote,upload){phoneOwned,required->
                !phoneOwned&&required.all{it==upload}&&
                    queue.exactStagingReceipt(uri,upload,remote,phoneOwned)&&!queue.hasPendingPublication(uri)
            }
            check(registry.canReleaseStaging(remote,approval))
            registry.evictAfterReadback(item,remote,at,approval){!Thread.currentThread().isInterrupted}
        }
    }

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
        check(NexusDirectOriginal.evidence(context,row).local?.uri==NexusLibraryProvider.uriForLocalReceipt(context,item))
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
        val privateFile=registry.original(item)
        release(context,registry,item,upload,remote,now)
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
        val retained=NexusDirectOriginal.evidence(context,row)
        check(retained.state==NexusSavedOriginal.State.CLOUD_RECEIPT&&retained.publication?.fsId==proof.fsId)
        // A leftover partial private file cannot shadow the verified
        // publication, nor authorize a different scope/remote object.
        val partial=payload.copyOf(16)
        privateFile.writeBytes(partial)
        try{
            check(runCatching{registry.original(item)}.isFailure)
            check(NexusDirectOriginal.evidence(context,row)==retained)
            val reused=checkNotNull(NexusCloudPublication.retainedGalleryEvidence(context,"comics",request.origin(),route))
            check(reused.item.locationId==item.locationId&&reused.verifiedLocal==null)
            check(NexusCloudPublication.galleryReceiptRecorded(context,request.origin(),item.sha256,size)==true)
            check(handoff.verifyRetained(context,request).locationId==item.locationId)
            val sameLengthWrongBytes=payload.copyOf().apply{this[0]=(this[0].toInt() xor 1).toByte()}
            privateFile.writeBytes(sameLengthWrongBytes)
            check(registry.localPresent(item)&&!registry.verifyOriginal(item))
            check(handoff.verifyRetained(context,request).locationId==item.locationId)
            check(privateFile.readBytes().contentEquals(sameLengthWrongBytes))
            privateFile.writeBytes(partial)
            check(runCatching{NexusSavedOriginal.registered(context,registry,item,item.sha256,size,
                NexusSavedOriginal.Reservation(browser,"comics",folder))}.isFailure)
            check(privateFile.readBytes().contentEquals(partial))
            registry.noteRemoteMove(browser,proof.fsId,proof.path,"/Another/$name",size,manifest.md5)
            check(!NexusDirectOriginal.evidence(context,row).openable)
            check(runCatching{NexusCloudPublication.retainedGalleryEvidence(context,"comics",request.origin(),route)}.isFailure)
            check(NexusCloudPublication.galleryReceiptRecorded(context,request.origin(),item.sha256,size)==false)
            check(runCatching{handoff.verifyRetained(context,request)}.isFailure)
            check(privateFile.readBytes().contentEquals(partial)&&temporary.readBytes().contentEquals(payload))
        }finally{check(privateFile.delete())}
        check(runCatching{handoff.verifyRetained(context,request)}.isFailure)
        check(!NexusDirectOriginal.evidence(context,row).openable)
        check(temporary.readBytes().contentEquals(payload))
        val png=ZipInputStream(payload.inputStream()).use{zip->check(zip.nextEntry.name=="001.png");zip.readBytes()}
        novelEditions(context,upload,browser,provider)
        comicEdition(context,png,upload,browser,provider)
        repeatedBytes(context,png,provider)
    }

    /** Real generated EPUB, not an archive-shaped byte prefix. Folder
     * observation and successful remote copies are simulated offline. */
    private fun novelEditions(context:Context,upload:String,browser:String,provider:NexusLibraryProvider){
        val file=File(context.noBackupFilesDir,"fixture-book.epub")
        val title="静かな本".repeat(22)+".."
        val source="https://freewebnovel.com/novel/neutral-local"
        val remote="https://freewebnovel.com/novel/neutral-scoped"
        val registry=NexusRegistry(context)
        val signature=NexusOriginalStore.sourceKey("chapter one")
        fun create(url:String){
            file.outputStream().use{NovelEpubParser.writeEpub(it,title,url,
                listOf(NovelText("Chapter one",listOf("The morning light fell across an open book."))))}
        }
        fun read(local:NexusSavedOriginal.Local,item:NexusRegistry.Item){
            check(local.uri==NexusLibraryProvider.uriForLocalReceipt(context,item))
            ZipInputStream(ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(local.uri,"r"))).use{zip->
                var page:String?=null
                while(true){
                    val entry=zip.nextEntry?:break
                    if(entry.name=="OEBPS/chapter-1.xhtml")page=String(zip.readBytes(),Charsets.UTF_8)
                    zip.closeEntry()
                }
                check(checkNotNull(page).contains("The morning light fell across an open book."))
            }
        }
        NovelEpubQueue(context).use{db->
            check(NovelPublication.destination(context)==null)
            check(db.enqueue(source,title))
            val first=checkNotNull(db.claimNext())
            create(source)
            check(runCatching{NovelPublication.retain(context,first,file,title,signature,2){false}}.isFailure)
            val local=NovelPublication.retain(context,first,file,title,signature,1){false}
            check(local.displayName.toByteArray().size<=180&&local.displayName.endsWith(".epub"))
            check(db.interrupted(first))
            val second=checkNotNull(db.claimNext())
            check(!NovelPublication.commit(context,db,first,signature,local))
            check(NovelPublication.retained(context,second,signature)?.locationId==local.locationId)
            check(NovelPublication.commit(context,db,second,signature,local))
            val row=db.list().single()
            check(row.state=="DONE"&&row.scope==null&&!row.syncEnabled)
            val evidence=NovelPublication.evidence(context,db,row)
            read(checkNotNull(evidence.local),local)
            check(!NexusCloudPublication.enqueueIfConnected(context,local))
            check(!db.enqueue(source,title,upload to "/Books"))
            check(db.list().single().scope==null)
            check(db.requestedRefresh(source))
            check(runCatching{NovelPublication.evidence(context,db,row)}.isFailure)
            val current=checkNotNull(db.claimNext())
            check(db.unchanged(current,checkNotNull(db.previous(current))))
            check(db.list().single().savedUri==row.savedUri)
            check(db.enqueue(remote,title,upload to "/Books"))
            db.writableDatabase.execSQL("UPDATE novels SET folder_id=939 WHERE url=?",arrayOf(remote))
            val task=checkNotNull(db.claimNext())
            create(remote)
            val manifest=file.inputStream().use{NduBoundUpload.scan(it,file.length(),128,{false})}
            val staged=NovelPublication.retain(context,task,file,title,signature,1){false}
            check(!NexusCloudPublication.enqueueIfConnected(context,staged))
            check(NovelPublication.commit(context,db,task,signature,staged))
            check(db.list().single{it.url==remote}.state=="PUBLISHING")
            NovelPublication.repair(context,db)
            val now=System.currentTimeMillis()
            val proof=NduRemoteReceipt("/Books/"+staged.displayName,file.length(),9019L,manifest.md5,now,
                readbackSha256=manifest.sha256,readbackAt=now)
            NduCloudQueue(context).use{queue->
                val job=queue.nextBatchScoped(upload,10,true).single{it.category=="books"}
                check(job.destinationFolderId==939L&&job.destination=="/Books"&&job.name==staged.displayName)
                check(NovelPublication.allowed(db,job))
                check(db.pause(remote)&&!NovelPublication.allowed(db,job))
                check(db.resumePaused(remote)&&NovelPublication.allowed(db,job)&&db.claimNext()==null)
                file.inputStream().use{NduBoundUpload.verifyStream(it,manifest){false}}
                check(queue.completed(job,proof))
            }
            NovelPublication.repair(context,db)
            check(db.list().single{it.url==remote}.state=="PUBLISHING")
            registry.bindReadbackRemote(staged,browser,proof.fsId,proof.path,file.length(),manifest.md5,now)
            NovelPublication.repair(context,db)
            val saved=db.list().single{it.url==remote}
            check(saved.state=="DONE"&&saved.scope==upload&&saved.folder==939L&&saved.pending==null)
            read(checkNotNull(NovelPublication.evidence(context,db,saved).local),staged)
            release(context,registry,staged,upload,checkNotNull(registry.remote(browser,proof.fsId)),now)
            val released=NovelPublication.evidence(context,db,saved)
            check(released.state==NexusSavedOriginal.State.CLOUD_RECEIPT&&released.publication?.fsId==proof.fsId)
            registry.noteRemoteMove(browser,proof.fsId,proof.path,"/Other/"+staged.displayName,file.length(),manifest.md5)
            check(!NovelPublication.evidence(context,db,saved).openable)
            check(db.list().single{it.url==remote}.state=="DONE"&&db.claimNext()==null)
        }
    }

    private fun comicEdition(context:Context,png:ByteArray,upload:String,browser:String,provider:NexusLibraryProvider){
        val registry=NexusRegistry(context)
        val url="https://toonily.com/serie/isolated-neutral-title/"
        val destination="/Selected shelf"
        ChapterQueue(context).use{db->
            check(db.enqueue(url,"Selected title"))
            val task=checkNotNull(db.claimNext())
            // Stand in for the authorized provider folder observation, not
            // the queue, manifest, file adoption or publication readback.
            db.writableDatabase.execSQL("""UPDATE comic_editions
                SET upload_scope=?,destination=?,folder_id=720 WHERE request=?""",
                arrayOf(upload,destination,checkNotNull(task.edition)))
            val request=ChapterPublication.target(db,task)
            val file=NexusComicIntake.candidate(context,request)
            ZipOutputStream(file.outputStream()).use{zip->
                zip.putNextEntry(ZipEntry("chapter-01/001.png"))
                zip.write(png)
                zip.closeEntry()
            }
            val payload=file.readBytes()
            val extent=file.length()
            val manifest=file.inputStream().use{NduBoundUpload.scan(it,extent,128,{false})}
            val name="Neutral-"+manifest.sha256.take(12)+".cbz"
            val sealed=ChapterPublication.seal(db,task,request,file,manifest.sha256,
                NexusOriginalStore.sourceKey("fixture chapter"),name)
            val item=checkNotNull(ChapterPublication.retained(context,db,task,sealed,null){false})
            check(ChapterPublication.commit(context,db,task,item))
            check(db.list().single().state=="publication_pending")
            val now=System.currentTimeMillis()
            val proof=NduRemoteReceipt("$destination/$name",extent,7710L,manifest.md5,now,
                readbackSha256=manifest.sha256,readbackAt=now)
            NduCloudQueue(context).use{queue->
                val job=queue.nextBatchScoped(upload,8,true).single{it.name==name}
                check(job.destinationFolderId==720L&&job.destination==destination&&job.category=="comics")
                payload.inputStream().use{NduBoundUpload.verifyStream(it,manifest){false}}
                check(queue.completed(job,proof))
            }
            ChapterPublication.repair(context,db)
            check(db.list().single().state=="publication_pending")
            registry.bindReadbackRemote(item,browser,proof.fsId,proof.path,extent,manifest.md5,now)
            ChapterPublication.repair(context,db)
            val row=db.list().single()
            check(row.state=="done")
            val opened=checkNotNull(ChapterPublication.evidence(context,db,row).local)
            check(opened.uri==NexusLibraryProvider.uriForLocalReceipt(context,item))
            ZipInputStream(ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(opened.uri,"r"))).use{zip->
                check(zip.nextEntry.name=="chapter-01/001.png"&&zip.readBytes().contentEquals(png))
                check(zip.nextEntry==null)
            }
            release(context,registry,item,upload,checkNotNull(registry.remote(browser,proof.fsId)),now)
            val evidence=ChapterPublication.evidence(context,db,row)
            check(evidence.state==NexusSavedOriginal.State.CLOUD_RECEIPT&&evidence.publication?.folderId==720L)
            check(runCatching{ChapterPublication.evidence(context,db,row.copy(lease=row.lease+1))}.isFailure)
            registry.noteRemoteMove(browser,proof.fsId,proof.path,"/Other/$name",extent,manifest.md5)
            check(!ChapterPublication.evidence(context,db,row).openable&&db.list().single().state=="done")
        }
    }

    /** Equal bytes in different selected slots are not interchangeable.
     * Simulate WorkManager state edges only. Intake, name/account binding,
     * ordered retention, retry ownership and stream reads are production. */
    private fun repeatedBytes(context:Context,png:ByteArray,provider:NexusLibraryProvider){
        val registry=NexusRegistry(context)
        val account=UUID.randomUUID().toString()
        val root=UUID.randomUUID()
        val retry=UUID.randomUUID()
        val sources=listOf("adaptive:$root:first","adaptive:$root:second")
        val origins=sources.map{NexusOriginalStore.sourceKey(it)}
        val witness=NexusOriginalStore.sourceKey(origins.joinToString())
        val bytes=png.size.toLong()
        val manifest=png.inputStream().use{NduBoundUpload.scan(it,bytes,128,{false})}
        val items=sources.mapIndexed{index,source->
            val folder="/Album ${index+1}"
            val route=registry.reserveGalleryRoute(source,"images",account,folder)
            val item=png.inputStream().use{registry.ingestForPublication(it,"Page ${index+1}.png","image/png",
                "downloader/images",account,source,bytes,manifest.sha256)}
            val uri=NexusLibraryProvider.uriFor(context,item.sha256)
            NduCloudQueue(context).use{it.enqueueScoped("images",item.displayName,uri,account,route.destination)}
            val saved=DownloadResult(uri.toString(),item.displayName,item.mime,bytes,item.sha256,null)
            check(runCatching{NexusDirectOriginal.bind(context,source,account,saved.copy(bytes=bytes+1))}.isFailure)
            check(runCatching{NexusDirectOriginal.bind(context,source,UUID.randomUUID().toString(),saved)}.isFailure)
            NexusDirectOriginal.bind(context,source,account,saved)
        }
        check(items[0].contentUri!=items[1].contentUri&&items[0].sha256==items[1].sha256)
        DirectTransferIndex(context).use{history->
            history.offer(root,root,1000L,"Fixture album",null,true)
            history.pinMembers(root,root,witness,origins)
            check(runCatching{history.pinMembers(root,root,witness,origins.reversed())}.isFailure)
            check(runCatching{history.pinMembers(root,root,"b".repeat(64),origins)}.isFailure)
            check(runCatching{history.retainMember(root,root,witness,2,sources[1],items[0])}.isFailure)
            history.retainMember(root,root,witness,1,sources[0],items[0])
            history.writableDatabase.execSQL("UPDATE attempts SET listed=1,finished=1,phase='FAILED' WHERE job=?",
                arrayOf(root.toString()))
            val page=history.retainedPage("FAILED",null)
            check(page.selections[root]==DirectTransferIndex.Selection(2,1))
            val partial=page.rows.first{it.id==root}
            check(history.members(partial).map{it.uri}==listOf(items[0].contentUri,null))
            history.offer(retry,root,1001L,"Fixture album",root,true)
            check(runCatching{history.members(partial)}.isFailure)
            check(runCatching{history.retainMember(root,root,witness,2,sources[1],items[1])}.isFailure)
            history.writableDatabase.delete("attempts","job=?",arrayOf(root.toString()))
        }
        DirectTransferIndex(context).use{history->
            history.pinMembers(retry,root,witness,origins)
            items.forEachIndexed{i,saved->history.retainMember(retry,root,witness,i+1,sources[i],saved)}
            history.writableDatabase.execSQL("UPDATE attempts SET listed=1,finished=1,phase='DONE',uri=?,bytes=? WHERE job=?",
                arrayOf(items[0].contentUri,2L*bytes,retry.toString()))
            val page=history.retainedPage("DONE",null)
            check(page.selections[root]==DirectTransferIndex.Selection(2,2))
            val done=page.rows.first{it.id==retry}
            check(runCatching{history.members(done.copy(received=bytes))}.isFailure)
            check(runCatching{NexusDirectOriginal.evidence(context,done)}.isFailure)
            val members=history.members(done)
            check(members.map{it.uri}==items.map{it.contentUri})
            members.forEachIndexed{i,member->
                val local=checkNotNull(NexusDirectOriginal.evidence(context,done,member).local)
                val item=NexusLibraryProvider.selectedOriginal(context,local.uri)
                check(item.displayName==items[i].filename)
                check(registry.galleryRouteForLocation(item.locationId).destination=="/Album ${i+1}")
                ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(local.uri,"r")).use{
                    NduBoundUpload.verifyStream(it,manifest){false}
                }
            }
            history.forget(root)
            check(!history.hasMembers(root)&&runCatching{NexusDirectOriginal.evidence(context,done,members[0])}.isFailure)
            check(items.all{registry.verifyOriginal(NexusLibraryProvider.selectedOriginal(context,Uri.parse(it.contentUri)))})
        }
    }
}
