package com.azrael.pixivdumpsync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.azrael.galleryflow.HttpClient
import com.azrael.galleryflow.SiteSession
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** MP4Directs series-level discovery and acquisition through verified originals.
 * Existing local downloads and cloud files are not assumed absent; only an
 * exact, verified Library receipt can establish presence.
 */
object Mp4SeriesSync {
    private const val PERIODIC=49896
    private const val IMMEDIATE=49897
    private val busy=AtomicBoolean(false)
    internal const val CONTINUE=48269
    /** This is called on the selection worker, never during panel rendering. */
    internal fun startBackfill(context:Context,id:Long,shown:Mp4Follow):Boolean{
        if(!AppPower.enabled(context)||shown.id!=id)return false
        Mp4SeriesStore(context).use{db->
            if(Mp4CatalogLedger(db).start(shown,manual=true)==null)return false
        }
        return resume(context)
    }

    private fun resume(context:Context):Boolean{
        if(!AppPower.enabled(context))return false
        val jobs=context.getSystemService(JobScheduler::class.java)
        if(jobs.getPendingJob(CONTINUE)!=null)return true
        return jobs.schedule(JobInfo.Builder(CONTINUE,ComponentName(context,Mp4SeriesJob::class.java))
            .setPersisted(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(1000L)
            .setBackoffCriteria(30_000L,JobInfo.BACKOFF_POLICY_LINEAR)
            .build())==JobScheduler.RESULT_SUCCESS
    }
    fun ensure(context:Context){
        if(!AppPower.enabled(context))return
        val jobs=context.getSystemService(JobScheduler::class.java)
        if(jobs.allPendingJobs.none{it.id==PERIODIC})
            jobs.schedule(JobInfo.Builder(PERIODIC,
                ComponentName(context,Mp4SeriesJob::class.java))
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6L*60*60*1000).build())
        // Startup and power restoration also recover a queued one-shot while sync is off.
        resume(context)
    }
    internal fun resumeIfPending(context:Context) {
        if(AppPower.enabled(context)&&Mp4SeriesStore(context).use { Mp4CatalogLedger(it).unfinished() })resume(context)
    }
    fun scanNow(context:Context){
        if(!AppPower.enabled(context))return
        context.getSystemService(JobScheduler::class.java).schedule(
            JobInfo.Builder(IMMEDIATE,ComponentName(context,Mp4SeriesJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(1000L)
                .setOverrideDeadline(30_000L).build())
    }
    private fun page(context:Context,url:String,active:()->Boolean):Document{
        require(Mp4CatalogScope.sameListing(url,url))
        val runtime=Runtime.getRuntime()
        val headroom=(runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory()).coerceAtLeast(0L)
        // Reserve independent DOM and parser headroom for the two series workers.
        val budget=(headroom/64L).coerceAtMost(10_000_000L).toInt()
        check(budget>=64*1024)
        var current=url
        val visited=HashSet<String>()
        try{
            repeat(5){
                check(active())
                if(!visited.add(current))
                    error("MP4Directs redirected in a loop")
                val response=Jsoup.connect(current).userAgent(HttpClient.USER_AGENT)
                    .timeout(24000).maxBodySize(budget+1)
                    .followRedirects(false).ignoreHttpErrors(true)
                    .apply{SiteSession.cookie(current)?.let{header("Cookie",it)}}
                    .execute()
                val status=response.statusCode()
                if(status in 300..399){
                    val location=response.header("Location")
                        ?.takeIf{it.isNotBlank()}
                        ?:error("MP4Directs redirect omitted its destination")
                    val target=URI(current).resolve(location)
                    // Accept the site's www/canonical redirects, but do not
                    // forward an authenticated session to another provider.
                    require(Mp4CatalogScope.sameListing(url,target.toString())){
                        "MP4Directs redirected outside its authorized domain"
                    }
                    current=target.toString()
                }else{
                    if(status in setOf(401,403))
                        error("MP4Directs account sign-in required (HTTP "+status+")")
                    if(status==429)
                        error("MP4Directs HTTP 429: rate-limited, wait before retrying")
                    require(status in 200..299){
                        "MP4Directs HTTP "+status
                    }
                    check(active())
                    // Jsoup otherwise silently returns a prefix at maxBodySize.
                    check(response.bodyAsBytes().size<=budget)
                    return response.parse()
                }
            }
            error("MP4Directs exceeded 5 safe canonical redirects")
        }catch(problem:java.io.IOException){
            if(!active()||!SiteSession.bound(context,current))throw problem
            val html=BrowserPageFetch.html(context,current)
            check(active()&&html.length<=budget)
            return Jsoup.parse(html,current)
        }
    }
    private fun nameFor(url:String,work:Mp4Follow):String{
        val suffix=if(work.type=="ZIP")".zip" else ".epub"
        val digest=MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray()).take(6)
            .joinToString(""){"%02x".format(it.toInt() and 255)}
        return "mp4directs_"+digest+suffix
    }
    internal fun enqueue(context:Context,work:Mp4Follow,
                        candidate:Mp4SeriesLink,referer:String):Long? {
        if(candidate.isThread || candidate.volume==null ||
           !Mp4SeriesRules.eligible(candidate.volume,work.firstVolume) ||
           (work.type=="EPUB" && !candidate.isEpub) ||
           (work.type=="ZIP" && !candidate.isImageZip) ||
           !Mp4CatalogScope.durable(candidate.url)||!Mp4CatalogScope.durable(referer))return null
        return runCatching{
            val folder=if(work.type=="EPUB")"Books" else "Comics"
            NexusDownloadStaging.enqueue(context,candidate.url,folder,nameFor(candidate.url,work),referer)
        }.getOrNull()
    }
    private fun scanWork(context:Context,db:Mp4SeriesStore,work:Mp4Follow,resumeOnly:Boolean,stop:()->Boolean) {
        val ledger=Mp4CatalogLedger(db)
        val run=(if(resumeOnly)ledger.run(work.id) else ledger.start(work,manual=false))?:return
        if(run.status==Mp4CatalogLedger.BLOCKED)return
        fun active()=!stop()&&!Thread.currentThread().isInterrupted&&AppPower.enabled(context)
        fun selected()=active()&&ledger.run(work.id)==run
        try{
            // Time slices never discard siblings, nested threads or pagination.
            val started=android.os.SystemClock.elapsedRealtime()
            while(run.status==Mp4CatalogLedger.RUNNING&&selected()){
                val next=ledger.step(work.id)?:error("Missing scan page")
                db.requireSelection(work)
                val document=page(context,next.address,::selected)
                if(!selected())return
                val observations=Mp4CatalogScope.observations(document,work,next,run.manual)
                ledger.append(work,run,observations,::active)
                if(android.os.SystemClock.elapsedRealtime()-started>=18_000L)break
            }
            val ready=ledger.run(work.id)?:return
            if(active()&&ready.token==run.token&&ready.status==Mp4CatalogLedger.READY)
                Mp4VolumeDispatcher.dispatch(context,db,work)
        }catch(problem:Exception){
            if(!active())return
            val status=ledger.run(work.id)
            if(status==run&&run.status==Mp4CatalogLedger.RUNNING){
                val message=when{
                    problem.message?.contains("429")==true -> "Publisher requested a cooldown. Resume later."
                    problem.message?.contains("sign-in")==true -> "Check MP4Directs sign-in, then resume the same page."
                    else -> "Couldn’t verify the next page. Earlier pages are saved. Check access and storage, then resume."
                }
                ledger.block(work,run,message)
            }else if(status?.token==run.token)db.notice(work.id,"Catalog saved. Check volume order and Downloads.")
        }
    }

    /** Return true only to reschedule the same interrupted job. Continuation
     * never enrolls a new work or expands a one-shot into a live scan. */
    internal fun scan(context:Context,resumeOnly:Boolean,stop:()->Boolean):Boolean{
        if(!AppPower.enabled(context))return false
        if(!busy.compareAndSet(false,true))return true
        BackfillPerformance.backgroundWorker()
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2){r->
            Thread(r,"asterion-books-series-agent").apply{isDaemon=true}
        }
        try{
            Mp4SeriesStore(context).use{store->
                var after=0L
                val ceiling=store.lastWorkId()
                while(!stop()&&AppPower.enabled(context)&&after<ceiling){
                    val works=store.batch(after,ceiling,resume=resumeOnly)
                    if(works.isEmpty())break
                    // Retain at most one page rather than a task for every subscription.
                    val jobs=works.map{work->
                        pool.submit {
                            if(!stop()&&AppPower.enabled(context))Mp4SeriesStore(context).use{db->
                                try{scanWork(context,db,work,resumeOnly,stop)}
                                catch(_:Exception){
                                    if(!stop()&&db.find(work.id)==work)
                                        db.notice(work.id,"The series check was interrupted. Review access and retry.")
                                }
                            }
                        }
                    }
                    for(job in jobs)job.get()
                    after=works.last().id
                }
                if(stop()||!AppPower.enabled(context))return false
                if(!Mp4CatalogLedger(store).unfinished())return false
                return resumeOnly||!resume(context)
            }
        }finally{
            pool.shutdownNow()
            busy.set(false)
        }
    }
}

class Mp4SeriesJob:JobService(){
    private val active=java.util.concurrent.ConcurrentHashMap<Int,AtomicBoolean>()
    override fun onStartJob(params:JobParameters):Boolean{
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        val stopped=AtomicBoolean(false)
        active.put(params.jobId,stopped)?.set(true)
        thread(name="asterion-mp4-series"){
            var retry=true
            try{
                retry=Mp4SeriesSync.scan(applicationContext,params.jobId==Mp4SeriesSync.CONTINUE){stopped.get()}
            }catch(_:Exception){retry=AppPower.enabled(applicationContext)}
            finally{
                if(active.remove(params.jobId,stopped)&&!stopped.get()){
                    jobFinished(params,retry)
                    // A click arriving after the previous queue check may have
                    // observed this very job still registered.
                    if(!retry)runCatching{Mp4SeriesSync.resumeIfPending(applicationContext)}
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        active.remove(params.jobId)?.set(true)
        return AppPower.enabled(applicationContext)
    }
}
