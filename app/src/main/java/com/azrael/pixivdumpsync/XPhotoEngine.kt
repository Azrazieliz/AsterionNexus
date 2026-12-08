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
        XPhotoQueue(context).use{it.retry(id)}
        start(context)
    }
    fun isScanning(source:String)=source in scanningSources
    fun stopSource(context:Context,source:String){
        stoppedSources.add(source)
        // Stops historical pagination only. Existing live Sync stays unchanged.
        XPhotoQueue(context).use{it.setMode(source,"backfill_enabled",false)}
    }
    fun startSourceBackfill(context:Context,source:String){
        stoppedSources.remove(source)
        XPhotoQueue(context).use{it.backfill(source)}
        start(context,false,source)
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
    private fun enqueuePhotos(db:XPhotoQueue,source:String,entry:JSONObject,modes:Int):Int {
        if(modes==0)return 0
        val photos=entry.optJSONObject("media")?.optJSONArray("photos")?:return 0
        val id=entry.optString("id")
        var total=0
        for(i in 0 until photos.length()) {
            val photo=photos.optJSONObject(i)?:continue
            val url=photo.optString("url")
            if(!url.startsWith("https://"))continue
            if(db.addPhoto(source,id,url,modes))total++
        }
        return total
    }
    private fun scan(context:Context,db:XPhotoQueue,source:String,handle:String,
                     initialCursor:String?,live:Boolean,backfill:Boolean,
                     historyComplete:Boolean,automatic:Boolean){
        scanningSources.add(source)
        try{
        fun liveAllowed()=live && db.allSources().any{it.url==source&&it.enabled&&it.liveEnabled} &&
            (!automatic || context.getSharedPreferences("asterion_x_live",0).getBoolean(source,true))
        fun backfillAllowed()=backfill && !historyComplete && !stoppedSources.contains(source) && db.wantsBackfill(source)
        fun newestModes()=(if(liveAllowed())1 else 0) or (if(backfillAllowed())2 else 0)
        val path=runCatching{URI(source).path.orEmpty()}.getOrDefault("")
        val id=Regex("/status/([0-9]+)").find(path)?.groupValues?.get(1)
        if(id!=null){
            val root=json("https://api.fxtwitter.com/2/status/$id")
            val post=root.optJSONObject("status")?:root.optJSONObject("tweet")
                ?:error("Post metadata not returned")
            enqueuePhotos(db,source,post,newestModes())
            return
        }
        val visited=HashSet<String>()
        fun getPage(cursor:String?):JSONObject{
            val target="https://api.fxtwitter.com/2/profile/$handle/media?count=100"+
                (if(cursor.isNullOrBlank())"" else
                    "&cursor="+URLEncoder.encode(cursor,"UTF-8"))
            // FxEmbed /media may return upstream HTTP 500 intermittently.
            // Its documented /statuses timeline has the same results/cursor format,
            // and enqueuePhotos filters entries to photos only.
            return try { json(target) } catch(mediaError:Exception) {
                val fallback="https://api.fxtwitter.com/2/profile/$handle/statuses?count=100"+
                    (if(cursor.isNullOrBlank())"" else
                        "&cursor="+URLEncoder.encode(cursor,"UTF-8"))
                try { json(fallback) } catch(other:Exception) {
                    throw IllegalStateException(
                        "X media and timeline both failed: "+mediaError.message+
                        " | "+other.message,other)
                }
            }
        }
        // Always examine the newest posts first. The saved cursor is exclusively
        // the older-content backfill position and must not suppress live sync.
        if(newestModes()==0)return
        val latest=getPage(null)
        val newest=latest.optJSONArray("results")
        if(newest!=null){
            for(i in 0 until newest.length()){
                val post=newest.optJSONObject(i)?:continue
                enqueuePhotos(db,source,post,newestModes())
            }
        }
        if(!backfillAllowed())return
        var cursor=initialCursor?:latest.optJSONObject("cursor")
            ?.optString("bottom")?.takeIf{it.isNotBlank()}
        if(cursor.isNullOrBlank()){
            db.cursor(source,handle,null)
            return
        }
        while(AppPower.enabled(context) && !stoppedSources.contains(source) &&
            db.wantsBackfill(source) &&
            !Thread.currentThread().isInterrupted){
            if(cursor.isNullOrBlank()||!visited.add(cursor))break
            val root=getPage(cursor)
            if(!backfillAllowed() || !AppPower.enabled(context))break
            val list=root.optJSONArray("results")?:error("X media list missing")
            for(i in 0 until list.length()){
                val post=list.optJSONObject(i)?:continue
                enqueuePhotos(db,source,post,2)
            }
            val next=root.optJSONObject("cursor")?.optString("bottom")
                ?.takeIf{it.isNotBlank()}
            db.cursor(source,handle,next)
            cursor=next
        }
        }finally{scanningSources.remove(source)}
    }
    fun notice(context:Context,description:String):Notification {
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(
                CHANNEL,"Asterion X photo downloads",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(context,0,
            Intent(context,AsterionHomeActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(context,CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Asterion · X Images")
            .setContentText(description.take(100)).setContentIntent(open)
            .setOngoing(true).build()
    }
    fun start(context:Context,automatic:Boolean=false,targetSource:String?=null,
              allowJobFallback:Boolean=true):Boolean {
        if(!AppPower.enabled(context))return false
        val intent=Intent(context,XPhotoService::class.java)
            .putExtra("asterion_auto_sync",automatic)
            .putExtra("asterion_target_source",targetSource)
        return try{
            if(Build.VERSION.SDK_INT>=26)context.startForegroundService(intent)
            else context.startService(intent)
            true
        }catch(_:Exception){
            if(allowJobFallback)XPhotoScheduler.requestImmediate(
                context,automatic,targetSource)
            false
        }
    }
    fun submit(context:Context,automatic:Boolean=false,targetSource:String?=null,
               onStatus:(String)->Unit={})=executor.submit{
        if(!AppPower.enabled(context))return@submit
        if(!working.compareAndSet(false,true))return@submit
        try{
            XPhotoQueue(context).use{db->
                db.recover()
                db.retryDueFailures()
                // Drain existing downloads FIRST: the previous order scanned
                // hundreds of remote accounts before touching 2,300+ queued photos.
                var processed=0
                var publicationDeferred=false
                val deadline=android.os.SystemClock.elapsedRealtime()+90000L
                fun drainQueued(max:Int){
                    while(AppPower.enabled(context) && processed<max &&
                        android.os.SystemClock.elapsedRealtime()<deadline){
                        val photo=db.next(targetSource,automatic)?:break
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
                                if(pausedPhotos.contains(photo.id))throw java.util.concurrent.CancellationException("Photo paused")
                                val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256).toString()
                                db.commitPublication(photo.id,uri,uploadScope,automatic,attempt,submit)
                            }
                            val saved=fetchPhoto(context,photo.photo,uploadScope,gate){
                                pausedPhotos.contains(photo.id) ||
                                !db.isRunning(photo.id,attempt) ||
                                !AppPower.enabled(context) || !db.sourceAllowsTransfer(photo.source,automatic,photo.id)
                            }
                            if(pausedPhotos.contains(photo.id) || !AppPower.enabled(context) || !db.sourceAllowsTransfer(photo.source,automatic,photo.id))
                                throw java.util.concurrent.CancellationException("Photo paused or authorization changed")
                            db.reconcilePublications()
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
                val watchers=db.allSources().filter{source->
                    val liveAllowed=source.liveEnabled &&
                        (!automatic || context.getSharedPreferences("asterion_x_live",0)
                            .getBoolean(source.url,true))
                    source.enabled && (liveAllowed ||
                        (source.backfillEnabled && !source.historyComplete)) &&
                    (targetSource==null || source.url==targetSource)
                }
                val tasks=(if(targetSource==null)
                    XPhotoScheduler.selectBatch(context,watchers,8) else watchers).map{source->
                    BackfillAgents.submit(context,"xphotos:"+source.url){
                        if(AppPower.enabled(context)){
                            XPhotoQueue(context).use{worker->
                                onStatus("Scanning X @"+source.handle)
                                runCatching{scan(context,worker,source.url,source.handle,
                                    source.cursor,source.liveEnabled &&
                                        (!automatic ||
                                            context.getSharedPreferences("asterion_x_live",0)
                                                .getBoolean(source.url,true)),
                                    source.backfillEnabled,source.historyComplete,automatic)}
                                    .onFailure{worker.markSourceError(source.url,
                                        it.message?:"X scan failed")}
                            }
                        }
                    }
                }
                for(task in tasks){
                    if(!AppPower.enabled(context))break
                    runCatching{task.get()}
                }
                drainQueued(60)
                // Continue in a later durable worker pass, not as an endless
                // foreground freeze when thousands of media jobs are pending.
                if(!publicationDeferred && AppPower.enabled(context) && db.next(targetSource,automatic)!=null)
                    XPhotoScheduler.requestImmediate(context,true,targetSource)

            }
        }finally{working.set(false)}
    }
    private fun fetchPhoto(context:Context,source:String,uploadScope:String,
                           publicationGate:(com.asterion.nexus.NexusRegistry.Item,()->Unit)->Unit,
                           stop:()->Boolean={false}):String {
        val remote=URI(source)
        require(remote.scheme=="https" && remote.host=="pbs.twimg.com" &&
            remote.path.startsWith("/media/")){"Only X original photo CDN links can be downloaded"}
        val address=Uri.parse(source)
        val fileBase=address.lastPathSegment.orEmpty()
            .substringBefore('?').substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9_-]"),"_")
            .take(90).ifBlank{"x_photo"}
        val original=address.getQueryParameter("format")
        val ext=original?.takeIf{it in listOf("jpg","jpeg","png","webp")}
            ?:address.lastPathSegment.orEmpty().substringAfterLast('.',"jpg")
                .lowercase().takeIf{it in listOf("jpg","jpeg","png","webp")}?: "jpg"
        val mime=when(ext){"png"->"image/png";"webp"->"image/webp";else->"image/jpeg"}
        com.asterion.nexus.NexusCloudPublication.resumeStaged(context,"x",source,uploadScope,"$fileBase.$ext",mime,stop,publicationGate)?.let{
            return com.asterion.nexus.NexusLibraryProvider.uriFor(context,it.sha256).toString()
        }
        var last:Exception?=null
        repeat(4){attempt->
            if(stop())throw java.util.concurrent.CancellationException("Photo paused")
            try{
                val connection=com.asterion.videoflow.NetworkRoute.acquisitionConnection(context,"https://x.com/",source)
                try{
                    connection.connectTimeout=30000
                    connection.readTimeout=45000
                    connection.setRequestProperty("User-Agent","Mozilla/5.0")
                    val mime=connection.contentType.orEmpty().substringBefore(';').trim()
                    require(mime.startsWith("image/")){"X server returned an invalid image response"}
                    val length=connection.contentLengthLong
                    connection.inputStream.buffered().use{input->
                        input.mark(129)
                        val header=input.readNBytes(129)
                        require(header.size==129){"X image truncated"}
                        input.reset()
                        val checked=object:java.io.FilterInputStream(input){
                            override fun read(buffer:ByteArray,offset:Int,length:Int):Int{
                                if(stop())throw java.util.concurrent.CancellationException("Photo paused")
                                return super.read(buffer,offset,length)
                            }
                        }
                        val item=com.asterion.nexus.NexusCloudPublication.stage(
                            context,checked,"$fileBase.$ext",mime,"x",source,length.coerceAtLeast(-1L),requestedUploadScope=uploadScope,stop=stop,publicationGate=publicationGate)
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
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        try{
            startForeground(25823,XPhotoEngine.notice(this,"Checking images"))
        }catch(denied:android.app.ForegroundServiceStartNotAllowedException){
            // Android 15/17 exhausts a daily dataSync service budget.
            // A forced redelivery used to crash ActivityThread repeatedly
            // after that quota expired. Keep the durable X queue intact.
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val automatic=intent?.getBooleanExtra("asterion_auto_sync",false)==true
        val target=intent?.getStringExtra("asterion_target_source")
        val future=XPhotoEngine.submit(applicationContext,automatic,target){message->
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
        active?.cancel(true)
        active=null
        stopSelf()
    }
}
