package com.azrael.pixivdumpsync

import android.app.*
import android.content.*
import android.net.Uri
import android.os.*
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** X/Twitter image archiver. Ignores videos; no media URL is routed to VideoFlow. */
object XPhotoEngine {
    private val working=AtomicBoolean(false)
    private val executor=Executors.newSingleThreadExecutor()
    private val pausedPhotos=java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val stoppedSources=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val scanningSources=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun pause(context:Context,id:Long){
        pausedPhotos.add(id)
        XPhotoQueue(context).use{it.change(id,"paused")}
    }
    fun resume(context:Context,id:Long){
        pausedPhotos.remove(id)
        if(XPhotoQueue(context).use{it.retry(id)})start(context,selection=XPhotoRun.retry(id))
    }
    fun isScanning(source:String)=source in scanningSources
    fun stopSource(context:Context,source:String){
        stoppedSources.add(source)
        // Stops historical pagination only. Existing live Sync stays unchanged.
        XPhotoQueue(context).use{it.setMode(source,"backfill_enabled",false)}
    }
    internal fun startSelectedProfile(context:Context,source:String,history:Boolean,live:Boolean=true){
        require(live||history)
        if(history)stoppedSources.remove(source)
        start(context,false,source,selection=if(live&&history)XPhotoRun.ALL else if(history)XPhotoRun.HISTORY else XPhotoRun.LIVE)
    }
    fun startSourceBackfill(context:Context,source:String){
        stoppedSources.remove(source)
        XPhotoQueue(context).use{it.backfill(source)}
        start(context,false,source,selection=XPhotoRun.HISTORY)
    }
    private const val CHANNEL="asterion_x_images"
    private fun json(url:String):JSONObject {
        var last:Exception?=null
        repeat(3){attempt->
            try{
                val response=Jsoup.connect(url).ignoreContentType(true).ignoreHttpErrors(true)
                    .userAgent("Mozilla/5.0 (Linux; Android 17; Mobile) AppleWebKit/537.36")
                    .header("Accept","application/json")
                    .timeout(30000).maxBodySize(12_000_000).execute()
                val value=runCatching{JSONObject(response.body())}.getOrNull()
                val status=response.statusCode()
                val code=value?.optInt("code",status)?:status
                if(status==404 && value?.optJSONArray("results")!=null)return value
                if(status in 200..299 && code in 200..299 &&
                    value!=null)return value
                val error=IllegalStateException("X metadata upstream HTTP $status / code $code")
                if(status !in setOf(408,429,500,502,503,504) &&
                    code !in setOf(429,500,502,503,504))throw error
                last=error
            }catch(t:Exception){
                last=t
                if(t is IllegalStateException &&
                    !t.message.orEmpty().contains("upstream HTTP"))throw t
            }
            if(attempt<2)Thread.sleep(750L*(attempt+1))
        }
        throw last?:IllegalStateException("X metadata service unavailable")
    }
    internal fun observeProfile(handle:String):XFollowedIdentity{
        require(XFollowingImportPolicy.isFollowedAccount(handle,true))
        val profile=json("https://api.fxtwitter.com/2/profile/"+handle).getJSONObject("user")
        val id=profile.getString("id")
        val actual=profile.getString("screen_name")
        require(XFollowIdentityStore.validId(id)&&actual.equals(handle,true)){
            "X profile identity unavailable or changed"
        }
        return XFollowedIdentity(id,actual.lowercase(java.util.Locale.ROOT))
    }
    private fun enqueuePhotos(db:XPhotoQueue,source:String,entry:JSONObject,modes:Int):Int {
        if(modes==0)return 0
        val photos=entry.optJSONObject("media")?.optJSONArray("photos")?:return 0
        val id=entry.optString("id")
        var total=0
        for(i in 0 until photos.length()) {
            val photo=photos.optJSONObject(i)?:continue
            val url=XOriginalPhotoSelection.original(photo.getString("url"))
            if(db.addPhoto(source,id,url,modes))total++
        }
        return total
    }
    private data class TimelinePage(val route:String,val next:String?,val observations:List<XFollowIdentityStore.Observation>)
    private fun timelinePage(root:JSONObject,route:String,identity:String):TimelinePage{
        val list=root.optJSONArray("results")?:error("X media list missing")
        val cursors=root.optJSONObject("cursor")?:error("X timeline continuation evidence missing")
        require(cursors.has("bottom")){"X timeline bottom cursor missing"}
        val next=if(cursors.isNull("bottom"))null else cursors.getString("bottom").takeIf{it.isNotBlank()}
        val items=ArrayList<XFollowIdentityStore.Observation>()
        for(i in 0 until list.length()){
            val post=list.getJSONObject(i)
            val photos=post.optJSONObject("media")?.optJSONArray("photos")?:continue
            if(photos.length()==0)continue
            val author=post.optJSONObject("author")?.optString("id").orEmpty()
            require(XFollowIdentityStore.validId(author)){"X artwork author identity unavailable"}
            if(author!=identity)continue // actual other-author repost, not this account's work
            val id=post.getString("id")
            require(id.matches(Regex("[0-9]+"))){"X artwork post identity unavailable"}
            for(k in 0 until photos.length()){
                val raw=photos.getJSONObject(k).getString("url")
                val original=XOriginalPhotoSelection.original(raw)
                items.add(XFollowIdentityStore.Observation(id,original,author))
            }
        }
        return TimelinePage(route,next,items)
    }
    private fun scan(context:Context,db:XPhotoQueue,source:String,handle:String,
                     live:Boolean,backfill:Boolean,
                     historyComplete:Boolean,automatic:Boolean,stop:()->Boolean):Boolean{
        if(stop())return false
        if(!scanningSources.add(source))return true
        try{
            fun liveAllowed()=!stop()&&live && db.liveEnabled(source) &&
                (!automatic||context.getSharedPreferences("asterion_x_live",0).getBoolean(source,true))
            fun backfillAllowed()=!stop()&&backfill&&!historyComplete&&!stoppedSources.contains(source)&&db.wantsBackfill(source)
            fun newestModes()=(if(liveAllowed())1 else 0) or (if(backfillAllowed())2 else 0)
            val path=runCatching{URI(source).path.orEmpty()}.getOrDefault("")
            val postId=Regex("/status/([0-9]+)").find(path)?.groupValues?.get(1)
            if(postId!=null){
                val root=json("https://api.fxtwitter.com/2/status/$postId")
                val post=root.optJSONObject("status")?:root.optJSONObject("tweet")?:error("Post metadata not returned")
                require(post.optString("id")==postId){"X post identity changed"}
                if(!stop())enqueuePhotos(db,source,post,newestModes())
                return false
            }
            if(newestModes()==0)return false
            val identity=db.identity(source)?:run{
                val (id,actual)=observeProfile(handle)
                if(stop())return false
                db.bindProfile(source,id,actual)
                id
            }
            // The documented numeric endpoint prevents a renamed or recycled
            // handle from redirecting this subscription. Never send account
            // cookies or Following credentials to the public metadata service.
            val endpoint="https://api.fxtwitter.com/2/profile/id:"+identity
            fun getPage(route:String,cursor:String?):TimelinePage{
                val url=endpoint+"/"+route+"?count=100"+(if(cursor==null)"" else "&cursor="+URLEncoder.encode(cursor,"UTF-8"))
                if(stop())throw java.util.concurrent.CancellationException("X source scan interrupted")
                val page=timelinePage(json(url),route,identity)
                if(stop())throw java.util.concurrent.CancellationException("X source scan interrupted")
                return page
            }
            fun newest():TimelinePage=try{getPage("media",null)}catch(problem:Exception){
                if(stop()||Thread.currentThread().isInterrupted)throw problem
                getPage("statuses",null)
            }
            var frontier=db.frontier(source)
            // A new exact route starts only when no durable route exists.
            // Legacy unknown-route cursor is retained as history evidence.
            // A history-only continuation goes straight to the retained
            // provider route/cursor. Only Live or a new history needs the head.
            if(liveAllowed()||frontier==null&&backfillAllowed()){
                val latest=newest()
                val modes=newestModes()
                if(modes==0)return false
                val starting=backfillAllowed()&&frontier==null
                db.commitTimelinePage(source,identity,latest.route,null,latest.next,starting,modes,latest.observations)
            }
            if(!backfillAllowed())return false
            frontier=db.frontier(source)
            val deadline=android.os.SystemClock.elapsedRealtime()+45_000L
            var pages=0
            while(frontier!=null&&pages<4&&android.os.SystemClock.elapsedRealtime()<deadline&&
                AppPower.enabled(context)&&backfillAllowed()&&!Thread.currentThread().isInterrupted){
                val pinned=frontier
                require(pinned.userId==identity){"X history belongs to another identity"}
                val page=getPage(pinned.route,pinned.next)
                if(!backfillAllowed()||!AppPower.enabled(context))break
                // No /statuses substitution for a /media cursor or vice versa.
                db.commitTimelinePage(source,identity,pinned.route,pinned.next,page.next,true,2,page.observations)
                frontier=db.frontier(source);pages++
            }
            return frontier!=null&&backfillAllowed()&&AppPower.enabled(context)
        }finally{scanningSources.remove(source)}
    }
    fun notice(context:Context,description:String):Notification {
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(
                CHANNEL,"Nexus X photo downloads",NotificationManager.IMPORTANCE_LOW))
        val open = com.asterion.nexus.NexusDownloadNotice.source(context,com.asterion.nexus.NexusNoticeSource.X)
        return Notification.Builder(context,CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Nexus · X images")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
            .setContentText(description.take(100)).setContentIntent(open)
            .setOngoing(true).build()
    }
    fun start(context:Context,automatic:Boolean=false,targetSource:String?=null,
              allowJobFallback:Boolean=true,selection:XPhotoRun=XPhotoRun.ALL):Boolean {
        if(!AppPower.enabled(context))return false
        val intent=Intent(context,XPhotoService::class.java)
            .putExtra("asterion_auto_sync",automatic)
            .putExtra("asterion_target_source",targetSource)
        selection.write(intent)
        return try{
            checkNotNull(if(Build.VERSION.SDK_INT>=26)context.startForegroundService(intent)
                else context.startService(intent))
            true
        }catch(_:Exception){
            allowJobFallback&&XPhotoScheduler.requestImmediate(context,automatic,targetSource,selection)
        }
    }
    fun submit(context:Context,automatic:Boolean=false,targetSource:String?=null,
               selection:XPhotoRun=XPhotoRun.ALL,cancelled:()->Boolean={false},onStatus:(String)->Unit={})=executor.submit{
        fun stopped()=cancelled()||Thread.currentThread().isInterrupted||!AppPower.enabled(context)
        if(stopped())return@submit
        if(!working.compareAndSet(false,true))return@submit
        try{
            XPhotoQueue(context).use{db->
                db.recover()
                if(selection==XPhotoRun.ALL&&targetSource==null)db.retryDueFailures()
                // Drain existing downloads FIRST: the previous order scanned
                // hundreds of remote accounts before touching 2,300+ queued photos.
                var processed=0
                var publicationDeferred=false
                val deadline=android.os.SystemClock.elapsedRealtime()+90000L
                fun drainQueued(max:Int){
                    while(!stopped() && processed<max &&
                        android.os.SystemClock.elapsedRealtime()<deadline){
                        val photo=db.next(targetSource,automatic,selection)?:break
                        val uploadScope=try{
                            com.asterion.nexus.NexusCloudPublication.artworkIngressScope(context,"x",photo.photo)
                        }catch(deferred:com.asterion.nexus.ArtworkIngressDeferred){
                            publicationDeferred=true
                            onStatus(deferred.message.orEmpty())
                            break
                        }
                        if(!db.claim(photo.id,photo.attempts))continue
                        val attempt=photo.attempts+1
                        try{
                            val gate:(com.asterion.nexus.NexusRegistry.Item,()->Unit)->Unit={item,submit->
                                if(stopped()||pausedPhotos.contains(photo.id))throw java.util.concurrent.CancellationException("Photo paused")
                                val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256).toString()
                                db.commitPublication(photo.id,uri,uploadScope,automatic,attempt,selection,submit)
                            }
                            val saved=fetchPhoto(context,photo.photo,uploadScope,gate){
                                pausedPhotos.contains(photo.id) ||
                                !db.isRunning(photo.id,attempt) ||
                                stopped() || !db.sourceAllowsTransfer(photo.source,automatic,photo.id,selection)
                            }
                            if(pausedPhotos.contains(photo.id) || stopped() || !db.sourceAllowsTransfer(photo.source,automatic,photo.id,selection))
                                throw java.util.concurrent.CancellationException("Photo paused or authorization changed")
                            db.markPublished(saved,uploadScope)
                            onStatus("X original received · TeraBox publication pending")
                        }catch(t:Exception){
                            if(t is com.asterion.nexus.ArtworkIngressDeferred){
                                db.finishAttempt(photo.id,attempt,"queued",t.message)
                                publicationDeferred=true
                                onStatus(t.message.orEmpty())
                                break
                            }
                            if(pausedPhotos.remove(photo.id)){
                                db.finishAttempt(photo.id,attempt,"paused",
                                    "Paused; restart this file from Downloads")
                                onStatus("Paused X image")
                            }else if(t is java.util.concurrent.CancellationException){
                                db.deferAuthorization(photo.id,attempt)
                                onStatus("X image waiting for source authorization")
                            }else{
                                db.finishAttempt(photo.id,attempt,"error",t.message)
                                onStatus("X download failed: "+
                                    (t.message?:"unknown").take(80))
                            }
                        }
                        processed++
                    }
                }
                if(targetSource==null)drainQueued(30)
                val unfinishedHistory=AtomicBoolean(false)
                val sweep=if(targetSource==null&&!selection.transfersOnly)
                    XPhotoScheduler.selectSweep(context,db,automatic,8,selection)else null
                val watchers=sweep?.sources?:db.scanBatch("",targetSource,automatic,selection,1)
                val tasks=watchers.map{source->
                    BackfillAgents.submit(context,"xphotos:"+source.url){
                        if(!stopped()){
                            XPhotoQueue(context).use{worker->
                                onStatus("Scanning X @"+source.handle)
                                runCatching{scan(context,worker,source.url,source.handle,
                                    selection.live&&source.liveEnabled &&
                                        (!automatic ||
                                            context.getSharedPreferences("asterion_x_live",0)
                                                .getBoolean(source.url,true)),
                                    selection.history&&source.backfillEnabled,source.historyComplete,automatic,::stopped)}
                                    .onSuccess{if(it)unfinishedHistory.set(true)}
                                    .onFailure{if(!stopped())worker.markSourceError(source.url,
                                        it.message?:"X scan failed")}
                            }
                        }
                    }
                }
                for(task in tasks){
                    if(stopped())break
                    try{task.get()}catch(interrupted:InterruptedException){
                        Thread.currentThread().interrupt()
                        throw interrupted
                    }
                }
                if(stopped())return@submit
                val more=sweep?.let{XPhotoScheduler.commitSweep(context,it,unfinishedHistory.get())}
                    ?:unfinishedHistory.get()
                drainQueued(60)
                // Continue the entire selected sweep, not just the first
                // eight sources. Persist separate exact continuation tickets.
                if(!stopped()&&(more||
                    !publicationDeferred&&db.next(targetSource,automatic,selection)!=null))
                    XPhotoScheduler.requestImmediate(context,automatic,targetSource,selection)

            }
        }finally{working.set(false)}
    }
    private fun fetchPhoto(context:Context,source:String,uploadScope:String,
                           publicationGate:(com.asterion.nexus.NexusRegistry.Item,()->Unit)->Unit,
                           stop:()->Boolean={false}):String {
        val original=XOriginalPhotoSelection.original(source)
        val address=Uri.parse(original)
        val fileBase=address.lastPathSegment.orEmpty()
            .substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9_-]"),"_")
            .take(90).ifBlank{"x_photo"}
        val expectedMime=XOriginalPhotoSelection.mime(XOriginalPhotoSelection.format(original))
        if(expectedMime!=null){
            val ext=XOriginalPhotoSelection.extension(expectedMime)
            com.asterion.nexus.NexusCloudPublication.resumeStaged(context,"x",original,uploadScope,"$fileBase.$ext",expectedMime,stop,publicationGate)?.let{
                return com.asterion.nexus.NexusLibraryProvider.uriFor(context,it.sha256).toString()
            }
        }
        var last:Exception?=null
        repeat(4){attempt->
            if(stop())throw java.util.concurrent.CancellationException("Photo paused")
            try{
                val connection=com.asterion.videoflow.NetworkRoute.acquisitionConnection(context,"https://x.com/",original)
                try{
                    connection.connectTimeout=30000
                    connection.readTimeout=45000
                    connection.setRequestProperty("User-Agent","Mozilla/5.0")
                    require(connection.responseCode in 200..299){"X original HTTP "+connection.responseCode}
                    val actualAddress=connection.url.toString()
                    require(XOriginalPhotoSelection.original(actualAddress)==original&&
                        Uri.parse(actualAddress).getQueryParameter("name")=="orig"){"X redirected away from the selected original"}
                    val declaredMime=connection.contentType.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
                    require(declaredMime.startsWith("image/")){"X server returned an invalid image response"}
                    val length=connection.contentLengthLong
                    connection.inputStream.buffered().use{input->
                        val window=com.azrael.galleryflow.OriginalPayloadVerifier.PREFIX_BYTES
                        input.mark(window+1)
                        val header=input.readNBytes(window)
                        input.reset()
                        com.azrael.galleryflow.OriginalPayloadVerifier.verify(com.azrael.galleryflow.MediaKind.IMAGE,
                            length.takeIf{it>0}?:header.size.toLong(),header,header.size)
                        val mime=checkNotNull(com.azrael.galleryflow.OriginalPayloadVerifier.detectedMime(
                            header,length.takeIf{it>0}?:header.size.toLong()))
                        require(declaredMime==mime&&(expectedMime==null||mime==expectedMime)){"X original response format differs from the selected photo"}
                        val ext=XOriginalPhotoSelection.extension(mime)
                        val checked=object:java.io.FilterInputStream(input){
                            override fun read(buffer:ByteArray,offset:Int,length:Int):Int{
                                if(stop())throw java.util.concurrent.CancellationException("Photo paused")
                                return super.read(buffer,offset,length)
                            }
                        }
                        val item=com.asterion.nexus.NexusCloudPublication.stage(
                            context,checked,"$fileBase.$ext",mime,"x",original,length.coerceAtLeast(-1L),requestedUploadScope=uploadScope,stop=stop,publicationGate=publicationGate)
                        return com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256).toString()
                    }
                }finally{connection.disconnect()}
            }catch(t:Exception){
                if(t is java.util.concurrent.CancellationException || t is com.asterion.nexus.ArtworkIngressDeferred)throw t
                last=t;if(attempt<3)Thread.sleep(1000L*(attempt+1))
            }
        }
        throw last?:IllegalStateException("X photo download failed")
    }
}
class XPhotoService:Service(){
    @Volatile private var active:java.util.concurrent.Future<*>?=null
    private val cancelled=AtomicBoolean(false)
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        val selection=runCatching{XPhotoRun.read(intent)}.getOrElse{
            stopSelfResult(startId);return START_NOT_STICKY
        }
        try{
            startForeground(25823,XPhotoEngine.notice(this,"Checking images"))
        }catch(denied:RuntimeException){
            // Keep the exact request even when Android rejects promotion.
            XPhotoScheduler.requestImmediate(applicationContext,
                intent?.getBooleanExtra("asterion_auto_sync",false)==true,
                intent?.getStringExtra("asterion_target_source"),selection)
            if(active==null)stopSelf()
            return START_NOT_STICKY
        }
        val automatic=intent?.getBooleanExtra("asterion_auto_sync",false)==true
        val target=intent?.getStringExtra("asterion_target_source")
        val future=XPhotoEngine.submit(applicationContext,automatic,target,selection,cancelled={cancelled.get()}){message->
            getSystemService(NotificationManager::class.java)
                .notify(25823,XPhotoEngine.notice(this,message))
        }
        active=future
        Thread{
            runCatching{future.get()}
            if(active===future)active=null
            stopSelfResult(startId)
        }.start()
        // The persisted X queue is recovered at the next permitted user or
        // scheduler launch. Never repeatedly auto-redeliver while quota is
        // exhausted, particularly following process death.
        return START_NOT_STICKY
    }
    override fun onTimeout(startId:Int,fgsType:Int){
        cancelled.set(true)
        active?.cancel(true)
        active=null
        stopSelf()
    }
    override fun onDestroy(){
        cancelled.set(true)
        super.onDestroy()
    }
}
