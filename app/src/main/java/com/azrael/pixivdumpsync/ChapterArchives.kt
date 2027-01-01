package com.azrael.pixivdumpsync

import android.app.*
import android.content.*
import android.os.*
import com.asterion.nexus.NexusComicIntake
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.net.HttpURLConnection
import com.asterion.videoflow.NetworkRoute
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryOriginalUrl
import com.azrael.galleryflow.SiteSession
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Each page is cached on disk before ZIP assembly; never marks partial ZIP as complete. */
object ChapterArchives {
    private val executor=Executors.newSingleThreadExecutor()
    private val busy=AtomicBoolean(false)
    internal fun active()=busy.get()
    fun pause(context:Context,id:Long,expected:ChapterTask?=null){
        ChapterQueue(context).use{it.pause(id,expected)}
    }
    fun resume(context:Context,id:Long,expected:ChapterTask?=null){
        if(!ChapterQueue(context).use{it.retry(id,expected)})return
        start(context)
    }
    private const val CHANNEL="asterion_chapter_transfers"
    fun start(context:Context){
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredDirectWorker()){
            com.asterion.nexus.NexusDownloadV11Runtime.kick(context);return
        }
        if(!AppPower.enabled(context))return
        val intent=Intent(context,ChapterArchiveService::class.java)
        try{
            checkNotNull(if(Build.VERSION.SDK_INT>=26)context.startForegroundService(intent)
                else context.startService(intent))
        }catch(_:Exception){
            schedule(context)
        }
    }
    /** The OS may prohibit foreground-service starts from backfill callbacks.
     * Keep the already-persisted chapter queue alive through JobScheduler.
     */
    fun schedule(context:Context):Boolean{
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredDirectWorker()){
            com.asterion.nexus.NexusDownloadV11Runtime.kick(context);return false
        }
        if(!AppPower.enabled(context))return false
        val scheduler=context.getSystemService(android.app.job.JobScheduler::class.java)
        val job=android.app.job.JobInfo.Builder(26482,
            android.content.ComponentName(context,ChapterArchiveJobService::class.java))
            .setRequiredNetworkType(android.app.job.JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(1500L).setOverrideDeadline(15000L)
            .build()
        return runCatching{scheduler.schedule(job)>0}.getOrDefault(false)
    }
    fun notification(context:Context,message:String):Notification{
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL,"Chapter downloads",NotificationManager.IMPORTANCE_LOW))
        val open=com.asterion.nexus.NexusDownloadNotice.source(context,com.asterion.nexus.NexusNoticeSource.COMICS)
        return Notification.Builder(context,CHANNEL)
            .setContentTitle("Nexus · Comics")
            .setContentText(message.take(95))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(open).setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null,"Power off Nexus",
                EmergencyBackfillStopReceiver.action(context)).build())
            .build()
    }
    fun run(context:Context,onStatus:(String)->Unit)=executor.submit{
        if(!AppPower.enabled(context))return@submit
        if(!busy.compareAndSet(false,true))return@submit
        val agents=Executors.newFixedThreadPool(2){r->
            Thread(r,"asterion-comics-zip-original-agent").apply{isDaemon=true}
        }
        try{
            ChapterQueue(context).use{db->
                db.recover()
                db.retryDueFailures()
            }
            val jobs=(0 until 2).map{
                agents.submit {
                    ChapterQueue(context).use{db->
                        var completedThisPass=0
                        val deadline=android.os.SystemClock.elapsedRealtime()+5L*60_000L
                        while(AppPower.enabled(context) &&
                            !Thread.currentThread().isInterrupted &&
                            completedThisPass<2 &&
                            android.os.SystemClock.elapsedRealtime()<deadline){
                            completedThisPass++
                            val job=db.claimNext()?:break
                            try{
                                fun stopped()=!AppPower.enabled(context)||Thread.currentThread().isInterrupted||
                                    !db.stillWorking(job)
                                com.asterion.nexus.NexusPublicationLock.withFolderLock(
                                    context.noBackupFilesDir,"comic-owner","/${job.id}",::stopped){
                                    val edition=ChapterPublication.target(db,job)
                                    val cache=context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                                        ?.let{File(it,"chapter-cache/${job.id}")}
                                    // A kill after sealing the archive, or after Registry
                                    // intake, must not cause another publisher download.
                                    val item=ChapterPublication.retained(context,db,job,edition,
                                        cache?.let{File(it,"complete.cbz.part")},::stopped)
                                        ?:run{
                                            val target=ChapterPublication.bindDestination(context,db,job,edition)
                                            if(stopped())throw java.util.concurrent.CancellationException("Archive paused")
                                            val chapters=ChapterScraper.chapters(job.url,context,::stopped)
                                            val digest=MessageDigest.getInstance("SHA-256")
                                            for(chapter in chapters){
                                                for(value in listOf(chapter.url,chapter.title)){
                                                    val raw=value.toByteArray(Charsets.UTF_8)
                                                    digest.update(java.nio.ByteBuffer.allocate(4).putInt(raw.size).array())
                                                    digest.update(raw)
                                                }
                                            }
                                            val signature=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
                                            // Listing equality is not proof of page identity.
                                            val archive=runCatching{
                                                val prior=ChapterPublication.previous(context,db,job)?:return@runCatching null
                                                java.util.zip.ZipFile(com.asterion.nexus.NexusRegistry(context).original(prior))
                                            }.getOrNull()
                                            archive.use{previous->
                                                build(context,db,job,target,signature,chapters,previous,::stopped){pct->
                                                    if(!db.setProgress(job,pct))
                                                        throw java.util.concurrent.CancellationException("Archive claim changed")
                                                    onStatus("${job.title}: $pct%")
                                                }
                                            }
                                        }
                                    if(stopped())throw java.util.concurrent.CancellationException("Archive paused")
                                    if(ChapterPublication.commit(context,db,job,item)){
                                        // The queue now has an exact pointer into Registry.
                                        // Retain private page evidence for future editions.
                                        runCatching{NexusComicIntake.candidate(context,edition).delete()}
                                        if(cache!=null&&cache.isDirectory)runCatching{
                                            java.nio.file.Files.newDirectoryStream(cache.toPath()).use{entries->
                                                for(entry in entries)java.nio.file.Files.deleteIfExists(entry)
                                            }
                                            cache.delete()
                                        }
                                        onStatus("Archive verified · check Downloads for TeraBox confirmation")
                                    }
                                    Unit
                                }
                            }catch(t:Exception){
                                if(t is java.util.concurrent.CancellationException){
                                    if(db.stopClaim(job,true,"Archive paused; bound pages retained"))
                                        onStatus("Paused archive "+job.title)
                                }else{
                                    val reason=t.message.orEmpty().replace(Regex("""(?i)https?://\S+"""),"[source]")
                                        .ifBlank{"Unable to verify this comic. Check access and retry."}
                                    if(db.stopClaim(job,false,reason))onStatus("Failed "+job.title)
                                }
                            }
                        }
                    }
                }
            }
            for(job in jobs)runCatching{job.get()}
        }finally{
            agents.shutdownNow()
            busy.set(false)
        }
    }
    private fun safeName(value:String):String=value.replace(
        Regex("[^\\p{L}\\p{N} ._-]"),"_").replace(Regex("[.]{2,}"),"_").take(85).trim().trim('.').ifBlank{"Archive"}
    private fun download(context:Context,publisher:String,url:String,referer:String,target:File,
                         prior:ChapterPageBinding?,previous:java.util.zip.ZipFile?,
                         stop:()->Boolean):String{
        val selected=checkNotNull(AdaptiveProviderUrl.parse(url)){"Comic page must have a valid HTTPS original"}
        val binding=NetworkRoute.bindAcquisition(context,publisher,url)
        val allowsBrowser=binding.extractorProxy()==null
        val partial=File(target.parentFile,target.name+".part")
        fun active(){
            if(stop())throw java.util.concurrent.CancellationException("Archive paused")
            binding.checkCurrent()
            check(!SiteSession.explicitlyDisconnected(context,publisher)&&
                !SiteSession.explicitlyDisconnected(context,referer)){
                "Reconnect the selected source to resume this archive"
            }
        }
        var condition=prior
        var cause:Exception?=null
        for(attempt in 0 until 4){
            active()
            var open:HttpURLConnection?=null
            try{
                val candidate=condition
                var address=url
                val seen=hashSetOf<String>()
                val conn:HttpURLConnection
                val status:Int
                while(true){
                    active()
                    check(seen.size<=5&&seen.add(address)){"Comic image redirect repeated or exceeded its limit"}
                    check(!SiteSession.explicitlyDisconnected(context,address)){
                        "Reconnect the selected source to resume this archive"
                    }
                    val response=binding.open(address)
                    open=response
                    response.apply{
                        instanceFollowRedirects=false
                        useCaches=false
                        setRequestProperty("Accept-Encoding","identity")
                        connectTimeout=25000;readTimeout=45000
                        setRequestProperty("User-Agent",
                            runCatching{android.webkit.WebSettings.getDefaultUserAgent(context)}
                                .getOrDefault("Mozilla/5.0 (Linux; Android 17; Mobile) AppleWebKit/537.36"))
                        if(AdaptiveProviderUrl.parse(address)?.host==selected.host){
                            setRequestProperty("Referer",referer)
                            SiteSession.cookie(context,address)?.let{setRequestProperty("Cookie",it)}
                        }else GalleryOriginalUrl.redirectReferer(referer)?.let{
                            setRequestProperty("Referer",it)
                        }
                        if(address==url)candidate?.let{setRequestProperty("If-None-Match",it.strongTag)}
                    }
                    val code=response.responseCode
                    if(candidate==null&&code in setOf(301,302,303,307,308)){
                        address=GalleryOriginalUrl.redirect(address,response.headerFields.entries
                            .filter{it.key?.equals("Location",true)==true}.flatMap{it.value})
                            ?:error("Comic image redirect has no unique HTTPS destination")
                        response.disconnect()
                        open=null
                        continue
                    }
                    status=code
                    conn=response
                    break
                }
                active()
                if(candidate!=null && status in 300..399){
                    condition=null
                    val confirmed=status==304 && conn.url.toString()==url &&
                        conn.getHeaderField("ETag")?.trim()==candidate.strongTag
                    if(confirmed && candidate.materialize(target,previous,stop))
                        return candidate.strongTag
                    // No current validator or exact local bytes: fresh GET.
                    continue
                }
                when(status){
                    401,403->throw IllegalStateException(
                        "Image host HTTP "+conn.responseCode+
                            ": authorized account session or native parser required")
                    404,410->throw IllegalStateException(
                        "Image unavailable HTTP "+conn.responseCode+
                            ": missing chapter image")
                    429->throw IllegalStateException(
                        "Image host HTTP 429: temporarily rate-limited")
                }
                check(status==200){"Image source did not return a complete page (HTTP $status)"}
                val mediaType=conn.contentType.orEmpty().substringBefore(';').lowercase()
                require(mediaType.startsWith("image/") ||
                    mediaType=="application/octet-stream"){
                    "Image URL did not return an image: ${conn.contentType}"}
                conn.getInputStream().buffered().use{input->
                    ChapterEditionIntegrity.output(partial,stop).use{output->
                        val buffer=ByteArray(128*1024)
                        while(true){
                            if(stop())throw java.util.concurrent.CancellationException(
                                "Archive paused")
                            val n=input.read(buffer)
                            if(n<0)break
                            output.write(buffer,0,n)
                        }
                    }
                }
                require(partial.length()>128){"Image response was empty or truncated"}
                val expected=conn.contentLengthLong
                require(expected<=0 || expected==partial.length()){
                    "Image response was truncated: "+partial.length()+" / "+expected
                }
                val options=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                android.graphics.BitmapFactory.decodeFile(partial.absolutePath,options)
                require(options.outWidth>0 && options.outHeight>0){
                    "Image response contained non-image content"
                }
                active()
                require(partial.renameTo(target)){"Cannot commit cached page"}
                return conn.getHeaderField("ETag")?.trim()?.takeIf{
                    conn.url.toString()==url && com.asterion.videoflow.DirectRangeJournal.strong(it)
                }.orEmpty()
            }catch(t:Exception){
                if(t is java.util.concurrent.CancellationException)throw t
                cause=t;partial.delete()
                if(t is com.asterion.nexus.NexusDownloadBlocked)throw t
                if(allowsBrowser&&t.message.orEmpty().contains("403")&&SiteSession.bound(context,referer)){
                    try {
                        active()
                        BrowserImageFetch.download(context,url,referer,partial)
                        active()
                        val bounds=android.graphics.BitmapFactory.Options().apply{
                            inJustDecodeBounds=true
                        }
                        android.graphics.BitmapFactory.decodeFile(partial.absolutePath,bounds)
                        require(bounds.outWidth>0&&bounds.outHeight>0) {
                            "Browser delivered an invalid image"
                        }
                        require(partial.renameTo(target)) {
                            "Unable to save verified browser image"
                        }
                        return ""
                    }catch(browserError:Exception){
                        partial.delete()
                        if(com.asterion.nexus.NexusDownloadRecovery.requirement(browserError)!=null)throw browserError
                        throw IllegalStateException(
                            "Browser image retrieval failed: "+browserError.message,browserError)
                    }
                }
                val terminal=t.message.orEmpty().let{message->
                    Regex("(?i)\\b(?:401|403|404|410|429)\\b|"+
                        "did not return an image|non-image|invalid image|free storage")
                        .containsMatchIn(message)
                }
                if(terminal)break
                if(attempt<3)Thread.sleep((attempt+1)*750L)
            }finally{open?.disconnect()}
        }
        throw cause?:IllegalStateException("Unable to retrieve image")
    }
    private fun build(context:Context,db:ChapterQueue,task:ChapterTask,target:ChapterPublication.Edition,
                      signature:String,chapters:List<ChapterLink>,previous:java.util.zip.ZipFile?,
                      stopped:()->Boolean,onProgress:(Int)->Unit):com.asterion.nexus.NexusRegistry.Item{
        val base=context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?:error("External app storage is unavailable")
        val cache=File(base,"chapter-cache/${task.id}")
        require(cache.isDirectory||cache.mkdirs()){"Unable to create page cache"}
        require(chapters.isNotEmpty()){"No chapters discovered"}
        val evidence=File(context.noBackupFilesDir,"comic-page-bindings/${task.id}")
        check(evidence.isDirectory || evidence.mkdirs()){"Unable to retain comic page identity"}
        val out=NexusComicIntake.candidate(context,target)
        val manifest=File(out.parentFile,out.name+".manifest")
        var isSealed=false
        try{
            var expectedPages=0
            var expectedBytes=0L
            val manifestHash=ZipOutputStream(ChapterEditionIntegrity.output(out,stopped)).use{zip->
                // Write the portable index incrementally. Holding every chapter
                // and all page JSON objects until the final entry exhausted RAM.
                android.util.JsonWriter(ChapterEditionIntegrity.output(manifest,stopped).bufferedWriter(Charsets.UTF_8)).use{index->
                    index.beginObject().name("version").value(1L).name("title").value(task.title)
                        .name("series_source_id").value(com.asterion.nexus.NexusOriginalStore.sourceKey(task.url))
                        .name("chapters").beginArray()
                    for((chapterIndex,chapter) in chapters.withIndex()){
                        if(stopped())
                            throw java.util.concurrent.CancellationException("Archive paused")
                        val images=ChapterScraper.pageImages(chapter.url,context,stopped)
                        require(images.isNotEmpty()){"No complete pages for "+chapter.title}
                        require(chapter.declaredPages==null||images.size==chapter.declaredPages){
                            "The publisher chapter inventory changed. Retry to verify the current edition."
                        }
                        index.beginObject().name("chapter").value(chapterIndex+1L).name("title").value(chapter.title)
                            .name("source_id").value(com.asterion.nexus.NexusOriginalStore.sourceKey(chapter.url))
                            .name("pages").beginArray()
                        for((pageIndex,image) in images.withIndex()){
                            if(stopped())
                                throw java.util.concurrent.CancellationException("Archive paused")
                            val selected=ChapterPageBinding.selection(task.url,chapter.url,chapterIndex,image,pageIndex)
                            val page=File(cache,"$selected.image")
                            val receipt=File(evidence,"${chapterIndex}_${pageIndex}.page")
                            val prior=ChapterPageBinding.read(receipt,selected)
                            val tag=download(context,task.url,image,chapter.url,page,prior,previous,stopped)
                            val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                            android.graphics.BitmapFactory.decodeFile(page.absolutePath,bounds)
                            require(bounds.outWidth>0&&bounds.outHeight>0){"Invalid cached comic page"}
                            val actualExt=when(bounds.outMimeType){
                                "image/png"->"png";"image/jpeg"->"jpg";"image/webp"->"webp"
                                "image/gif"->"gif";"image/avif"->"avif"
                                else->throw IllegalStateException("Unsupported comic image format")
                            }
                            // Flat natural page ordering; actual image format is retained.
                            val name="%05d_%s_%05d.%s".format(java.util.Locale.ROOT,chapterIndex+1,
                                safeName(chapter.title),pageIndex+1,actualExt)
                            val bytes=page.length()
                            val digest=ChapterPageBinding.sha256(page,stopped)
                            val binding=ChapterPageBinding(selected,name,bytes,digest,tag)
                            if(tag.isNotEmpty())binding.save(receipt)
                            else java.nio.file.Files.deleteIfExists(receipt.toPath())
                            // Stable timestamps make unchanged ordered editions deduplicate.
                            zip.putNextEntry(ZipEntry(name).apply{time=315576000000L})
                            val copied=page.inputStream().use{ChapterPageBinding.copyDigest(it,zip,bytes,stopped)}
                            check(copied==digest){"Comic page changed during assembly"}
                            zip.closeEntry()
                            expectedPages=Math.addExact(expectedPages,1)
                            expectedBytes=Math.addExact(expectedBytes,bytes)
                            index.beginObject().name("page").value(pageIndex+1L).name("entry").value(name)
                                .name("source_id").value(com.asterion.nexus.NexusOriginalStore.sourceKey(image))
                                .name("selection_sha256").value(selected).name("bytes").value(bytes)
                                .name("sha256").value(digest).endObject()
                        }
                        index.endArray().endObject()
                        onProgress(((chapterIndex+1L)*90/chapters.size).toInt())
                    }
                    index.endArray().name("page_count").value(expectedPages.toLong()).endObject()
                }
                zip.putNextEntry(ZipEntry(ChapterEditionIntegrity.MANIFEST).apply{time=315576000000L})
                val digest=manifest.inputStream().use{ChapterPageBinding.copyDigest(it,zip,manifest.length(),stopped)}
                zip.closeEntry()
                digest
            }
            FileOutputStream(out,true).use{it.fd.sync()}
            require(out.length()>100){"Incomplete ZIP archive"}
            ChapterEditionIntegrity.verify(out,task,chapters,expectedPages,expectedBytes,
                manifest.length(),manifestHash,stopped)
            val hash=ChapterPageBinding.sha256(out,stopped)
            if(stopped())throw java.util.concurrent.CancellationException("Archive paused")
            val saved=ChapterPublication.seal(db,task,target,out,hash,signature,safeName(task.title)+"-"+hash.take(12)+".cbz")
            isSealed=true
            return checkNotNull(ChapterPublication.retained(context,db,task,saved,null,stopped)){
                "The sealed comic edition could not be reopened"
            }
        }catch(t:Exception){
            if(!isSealed)out.delete() // Retain complete page files and sealed candidates.
            throw t
        }finally{
            manifest.delete()
        }
    }
}

class ChapterArchiveService:Service(){
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredDirectWorker()){
            stopSelf(startId);return START_NOT_STICKY
        }

        try {
            startForeground(25481,ChapterArchives.notification(this,"Preparing archive"))
        }catch(t:RuntimeException){
            android.util.Log.e("AsterionChapters",
                "Foreground promotion denied; chapter ZIP queue remains saved",t)
            runCatching{ChapterArchives.schedule(applicationContext)}
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val running=try{
            ChapterArchives.run(applicationContext){message->
                runCatching{getSystemService(NotificationManager::class.java)
                    .notify(25481,ChapterArchives.notification(this,message))}
            }
        }catch(t:RuntimeException){
            android.util.Log.e("AsterionChapters",
                "Archive worker could not start; saved chapters unchanged",t)
            runCatching{ChapterArchives.schedule(applicationContext)}
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val app=applicationContext
        Thread({
            try{
                runCatching{running.get()}
                runCatching{
                    if(AppPower.enabled(app)&&ChapterQueue(app).use{it.next()!=null})ChapterArchives.schedule(app)
                }
            }finally{stopSelfResult(startId)}
        },"nexus-comic-next-window").start()
        return START_REDELIVER_INTENT
    }
}
