package com.azrael.pixivdumpsync

import com.asterion.videoflow.NetworkRoute
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRecovery
import com.asterion.nexus.NexusDownloadRequirement
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.azrael.galleryflow.SiteSession
import com.azrael.galleryflow.HttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Authorized chapter to EPUB3 acquisition. The browser may read title and
 * index links; only the selected acquisition route can supply chapter text.
 * Never exports a partial book: each discovered chapter must be accessible
 * and chapter-list pagination must be exhausted before the final EPUB commits.
 */
object NovelEpubService {
    private const val JOB=49874
    private const val PERIODIC=49875
    private val busy=AtomicBoolean(false)
    // Queue claims protect database mutations. Keep a stopped publisher
    // attempt from sharing an active write slot after Pause → Resume.
    private val cacheLocks=Array(32){Any()}
    private val scheduleEpoch=java.util.concurrent.atomic.AtomicLong()
    // Some series indexes need their normal browser renderer. Remember
    // that metadata observation only within this worker process. It is
    // not evidence that the publisher serves an original chapter.
    private val browserOnlyHosts=java.util.concurrent.ConcurrentHashMap
        .newKeySet<String>()
    private fun indexRoute(context:Context,address:String):NetworkRoute.Route = try{
        checkNotNull(NetworkRoute.configured(context,address))
    }catch(failure:Exception){throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE,failure)}

    private fun canRenderIndex(context:Context,address:String):Boolean =
        indexRoute(context,address).mode=="direct"&&
            !SiteSession.explicitlyDisconnected(context,address)&&
            (BrowserPageFetch.publicEligible(address)||SiteSession.bound(context,address))
    private fun renderedIndex(context:Context,address:String,stop:()->Boolean):Document {
        // Browser requests must honor the SAME per-host 429 cooldown and
        // serialization as Jsoup. This is index evidence only. A WebView
        // cannot supply original bytes or stand in for an explicit proxy.
        val html=NovelHttpPacing.serializedRequest(context,address){
            check(!stop()&&canRenderIndex(context,address)){"Novel index access changed; retry this novel"}
            BrowserPageFetch.html(context,address,null,null,exactAdaptivePage=true).also{
                check(!stop()&&canRenderIndex(context,address)){"Novel index access changed; retry this novel"}
            }
        }
        val document=Jsoup.parse(html,address)
        require(document.selectFirst(
            "h1,.chapter-list,#chapter-list,.reader-page-title")!=null){
            "Novel publisher browser returned no recognizable chapter index"
        }
        val host=URI(address).host.orEmpty().lowercase()
        if(host.isNotBlank())browserOnlyHosts.add(host)
        return document
    }
    fun enqueue(context:Context,url:String,title:String):Boolean {
        val destination=checkNotNull(NovelPublication.destination(context)){
            "Connect TeraBox before downloading a book."
        }
        val fresh=NovelEpubQueue(context).use{it.enqueue(url,title,destination)}
        ensure(context)
        schedule(context)
        return fresh
    }
    fun ensure(context:Context){
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredDirectWorker()){
            com.asterion.nexus.NexusDownloadV11Runtime.kick(context);return
        }
        if(!AppPower.enabled(context))return
        val jobs=context.getSystemService(JobScheduler::class.java)
        if(jobs.allPendingJobs.none{it.id==PERIODIC}){
            jobs.schedule(JobInfo.Builder(PERIODIC,
                ComponentName(context,NovelEpubJob::class.java))
                .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15*60_000L).build())
        }
    }
    internal fun scheduleTicket()=scheduleEpoch.get()
    @Synchronized fun schedule(context:Context,delayMs:Long=1000L,ticket:Long?=null){
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredDirectWorker()){
            com.asterion.nexus.NexusDownloadV11Runtime.kick(context);return
        }
        // Replacing the running JobScheduler id cancels its worker. It
        // checks for more due work again after dropping ownership. Don't
        // let a delayed tail wake replace an intervening immediate enqueue.
        if(busy.get() || !AppPower.enabled(context) ||
            (ticket!=null && ticket!=scheduleEpoch.get()))return
        scheduleEpoch.incrementAndGet()
        val delay=delayMs.coerceIn(1000L,6L*60*60_000L)
        context.getSystemService(JobScheduler::class.java).schedule(
            JobInfo.Builder(JOB,ComponentName(context,NovelEpubJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(delay).setOverrideDeadline(delay+60_000L).build())
    }
    internal fun indexPage(context:Context,address:String,source:String,stop:()->Boolean):Document {
        var url=address
        val visited=hashSetOf<String>()
        repeat(4){
            check(!stop()){"Novel index request paused"}
            require(NovelEpubParser.indexAddress(source,url)&&NovelEpubParser.sameReaderPage(address,url)&&visited.add(url)){
                "The publisher opened a different novel index or repeated a redirect"
            }
            val host=URI(url).host.orEmpty().lowercase()
            if(host in browserOnlyHosts && canRenderIndex(context,url)){
                return renderedIndex(context,url,stop)
            }
            // Serialize requests for the same novel host across both EPUB
            // workers. A server's 429 Retry-After survives subsequent jobs.
            val response=NovelHttpPacing.serializedRequest(context,url){
                check(!stop()){"Novel index request paused"}
                Jsoup.connect(url).userAgent(HttpClient.USER_AGENT)
                    .timeout(24000).maxBodySize(6_000_001)
                    .followRedirects(false).ignoreHttpErrors(true)
                    .apply{
                        val configured=indexRoute(context,url)
                        try{NetworkRoute.javaProxy(context,url)?.let{proxy(it)}}
                        catch(failure:Exception){
                            throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE,failure)
                        }
                        if(configured!=indexRoute(context,url))
                            throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
                        if(SiteSession.bound(context,url)&&!SiteSession.explicitlyDisconnected(context,url))
                            SiteSession.cookie(context,url)?.let{header("Cookie",it)}
                    }
                    .execute().also{received->
                        if(received.statusCode()==429 ||
                            (received.statusCode()==503 &&
                                received.header("Retry-After")!=null)){
                            val until=NovelHttpPacing.recordRateLimit(
                                context,url,received.header("Retry-After"))
                            throw NovelRateLimited(until)
                        }
                    }
            }
            check(!stop()){"Novel index request paused"}
            if(response.statusCode() in 300..399){
                url=com.azrael.galleryflow.GalleryOriginalUrl.redirect(url,response.headers("Location"))
                    ?:error("Novel index redirect has no unique publisher address")
            }else{
                if(response.statusCode() in setOf(401,403)){
                    // This fallback is for exact series metadata, never a
                    // chapter page or a way around an explicit site route.
                    if(canRenderIndex(context,url)){
                        return runCatching{renderedIndex(context,url,stop)}
                            .getOrElse{browserError->
                                // A blocked publisher session is NOT
                                // successfully downloaded novel content.
                                if(browserError is NovelRateLimited)
                                    throw browserError
                                if(NexusDownloadRecovery.requirement(browserError)?.needsNetwork==true)
                                    throw browserError
                                error("Novel HTTP "+response.statusCode()+"; open the series in its browser and retry")
                            }
                    }
                    error("Novel source HTTP "+response.statusCode()+": check website access and retry")
                }
                require(response.statusCode() in 200..299){
                    "Novel source unavailable: HTTP "+response.statusCode()
                }
                // A partial 206 or clipped 200 can still contain the chapter
                // heading and text but omit its Next link. Never admit it.
                val result=DiscoveryPageBody.checked(response,6_000_000).parse()
                if(result.title().contains("Just a moment",true) ||
                    result.title().contains("Access denied",true)){
                    if(canRenderIndex(context,url)){
                        return renderedIndex(context,url,stop)
                    }
                    error("Novel source requires interactive browser verification")
                }
                return result
            }
        }
        error("Novel source redirect limit exceeded")
    }
    private data class Discovery(val title:String,val chapters:List<NovelChapter>,
                                 val observed:String,val cacheReused:Boolean)
    private fun fingerprint(chapters:List<NovelChapter>):String {
        val bytes=chapters.joinToString("\n"){it.url+"\t"+it.number+"\t"+it.title}
            .toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun saveCatalog(directory:File,scan:Discovery){
        val items=JSONArray()
        scan.chapters.forEach{chapter->
            items.put(JSONObject().apply {
                put("url",chapter.url);put("title",chapter.title)
                put("number",chapter.number)
            })
        }
        val file=File(directory,"catalog-index.json")
        val temp=File(directory,"catalog-index.part")
        temp.writeText(JSONObject().apply{
            put("visible",scan.observed);put("chapters",items)
        }.toString())
        if(!temp.renameTo(file)){
            file.delete()
            check(temp.renameTo(file)){"Unable to record novel chapter catalogue"}
        }
    }
    /**
     * A FreeWebNovel book can contain thousands of chapters. A single Android
     * JobService run cannot walk every page reliably. Persist a verified
     * reader cursor after each successfully parsed/cache-written chapter.
     * No EPUB is published until the final Next Chapter link is exhausted.
     */
    private class ContinueNovel(val cached:Int):
        RuntimeException("Reader progress saved: $cached chapters; continuation scheduled")

    private data class ReaderWalk(
        val title:String,
        val visible:String,
        var expected:Int,
        val chapters:LinkedHashMap<String,NovelChapter>,
        var next:String?,
        var finished:Boolean
    )

    private fun walkFile(directory:File):File=File(directory,"reader-walk-v2.json")

    private fun readWalk(directory:File,url:String):ReaderWalk? = runCatching {
        val file=walkFile(directory)
        if(!file.isFile)return null
        val root=JSONObject(file.readText())
        if(root.optInt("schema")!=2 || root.optString("source")!=url)
            return null
        val entries=LinkedHashMap<String,NovelChapter>()
        val known=hashSetOf<String>()
        val items=root.getJSONArray("chapters")
        if(items.length()>10000)return null
        for(i in 0 until items.length()){
            val ch=items.getJSONObject(i)
            val address=ch.getString("url")
            if(!NovelEpubParser.chapterAddress(url,address)||
                !known.add(checkNotNull(NovelEpubParser.pageIdentity(address))))return null
            entries[address]=NovelChapter(ch.getDouble("number"),ch.getString("title"),address)
        }
        val next=root.optString("next").takeIf{it.isNotBlank()}
        if(next!=null&&!NovelEpubParser.chapterAddress(url,next))return null
        ReaderWalk(root.getString("title"),root.optString("visible"),
            root.optInt("expected").coerceAtLeast(0),entries,next,
            root.optBoolean("finished"))
    }.getOrNull()

    private fun saveWalk(directory:File,url:String,state:ReaderWalk) {
        val root=JSONObject().apply{
            put("schema",2);put("source",url)
            put("title",state.title);put("visible",state.visible)
            put("expected",state.expected)
            put("next",state.next?:"");put("finished",state.finished)
            put("chapters",JSONArray().apply {
                state.chapters.values.forEach { item ->
                    put(JSONObject().apply {
                        put("url",item.url);put("number",item.number)
                        put("title",item.title)
                    })
                }
            })
        }
        val file=walkFile(directory)
        val part=File(file.parentFile,"reader-walk-v2.part")
        part.writeText(root.toString())
        try{java.nio.file.Files.move(part.toPath(),file.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)}
        finally{part.delete()}
    }

    private fun discoverFreeWebNovel(context:Context,url:String,
                                     stop:()->Boolean,transport:NovelChapterTransport,
                                     cache:NovelRoutedChapters):Discovery {
        val landing=indexPage(context,url,url,stop)
        val indexed=NovelEpubParser.chapters(landing,url)
        val indexedByUrl=indexed.associateBy{checkNotNull(NovelEpubParser.pageIdentity(it.url))}
        val first=indexed.minWithOrNull(compareBy<NovelChapter>{it.number}
            .thenBy{it.url})
            ?:error("FreeWebNovel chapter list has no numbered starting chapter")
        val visible=fingerprint(indexed)
        val expected=NovelEpubParser.chapterCountHint(landing)
        val title=landing.selectFirst("h1")?.text()?.trim()?.take(180)
            ?.takeIf{it.isNotBlank()} ?: landing.title().take(180)
        val saved=readWalk(cache.directory,url)
        val state= saved ?: ReaderWalk(title,visible,expected,
            LinkedHashMap(),first.url,false)
        state.expected=maxOf(state.expected,expected,indexed.size)
        check(state.expected<=10000){"The index exceeds the EPUB writer’s chapter capacity"}
        val witnessed=state.chapters.values.associateByTo(LinkedHashMap<String,NovelChapter>()){
            checkNotNull(NovelEpubParser.pageIdentity(it.url))
        }
        fun requireComplete(){
            check(witnessed.size>=state.expected&&indexedByUrl.all{(key,chapter)->
                witnessed[key]?.number==chapter.number
            }){
                "The reader didn’t reach every listed chapter; previous progress was kept and no EPUB was saved."
            }
        }
        if(state.finished){
            // A fingerprint of the first listing page cannot prove that no
            // chapters were appended to the end of a long-running series.
            val last=state.chapters.values.maxWithOrNull(
                compareBy<NovelChapter>{it.number}.thenBy{it.url})
                ?:error("Completed novel catalogue has no reader chapters")
            val tail=transport.load(last.url)
            val fresh=NovelEpubParser.nextReader(tail,url,last.url)
            if(fresh!=null && checkNotNull(NovelEpubParser.pageIdentity(fresh)) !in witnessed){
                state.next=fresh
                state.finished=false
                saveWalk(cache.directory,url,state)
            }else if(fresh==null){
                requireComplete()
                // The verified linked roster and the staged bodies are
                // separate. Final assembly reads every record and repairs
                // only missing bodies over the authorized chapter route.
                return Discovery(title,state.chapters.values.sortedWith(
                    compareBy<NovelChapter>{it.number}.thenBy{it.url}),
                    visible,true)
            }else{
                error("FreeWebNovel reader navigation loops back into history")
            }
        }
        var next=state.next ?: first.url
        val started=android.os.SystemClock.elapsedRealtime()
        var processed=0
        while(!stop() && processed<64 &&
            android.os.SystemClock.elapsedRealtime()-started<100_000L){
            val key=checkNotNull(NovelEpubParser.pageIdentity(next))
            check(key !in witnessed){"Reader chapter cursor loops before end of series"}
            check(witnessed.size<10000){"The index exceeds the EPUB writer’s chapter capacity"}
            val page=transport.load(next)
            val listed=indexedByUrl[key]
            val chapter=NovelEpubParser.readerChapter(page,next,listed)
            check(listed==null||listed.number==chapter.number){"The reader no longer matches the selected chapter listing"}
            val text=NovelEpubParser.chapterText(page)
            val continuation=NovelEpubParser.nextReader(page,url,next)
            cache.keep(chapter,page.location(),text,transport::requireActive)
            state.chapters[next]=chapter
            witnessed[key]=chapter
            state.next=continuation
            state.finished=state.next==null
            saveWalk(cache.directory,url,state)
            processed++
            if(state.finished)break
            next=state.next!!
        }
        if(!state.finished){
            // A stopped/interrupted job keeps this exact cursor and cannot
            // create a false-complete EPUB or discard completed chapter text.
            throw ContinueNovel(state.chapters.size)
        }
        requireComplete()
        return Discovery(title,state.chapters.values.sortedWith(
            compareBy<NovelChapter>{it.number}.thenBy{it.url}),
            visible,false)
    }

    private fun discover(context:Context,url:String,stop:()->Boolean,
                         transport:NovelChapterTransport,cache:NovelRoutedChapters):Discovery {
        if(URI(url).host.orEmpty().removePrefix("www.")=="freewebnovel.com")
            return discoverFreeWebNovel(context,url,stop,transport,cache)

        val seen=HashSet<String>()
        val found=LinkedHashMap<String,NovelChapter>()
        var current:String?=url
        var title="Novel"
        var visible=""
        var minimumChapters=0
        while(current!=null && seen.size<500 && !stop()){
            if(!seen.add(current))break
            val doc=indexPage(context,current,url,stop)
            if(seen.size==1)title=doc.selectFirst("h1")?.text()?.take(180)
                ?.takeIf{it.isNotBlank()}?:doc.title().take(180)
            val onPage=NovelEpubParser.chapters(doc,url)
            minimumChapters=maxOf(minimumChapters,
                NovelEpubParser.chapterCountHint(doc))
            if(seen.size==1){
                visible=fingerprint(onPage)
            }
            val before=found.size
            for(item in onPage){
                val key=checkNotNull(NovelEpubParser.pageIdentity(item.url))
                val previous=found.putIfAbsent(key,item)
                check(previous==null||previous.number==item.number){"The index lists conflicting numbers for one chapter"}
                check(found.size<=10000){"The index exceeds the EPUB writer’s chapter capacity"}
            }
            check(found.size>before){"The novel index page didn’t add any new chapters; no EPUB was saved."}
            // Index links identify observed chapters, not a definitive total.
            current=NovelEpubParser.nextIndex(doc,url,seen)
        }
        check(!stop()){"EPUB job stopped before chapter discovery ended"}
        check(current==null){"Novel index pagination did not finish"}
        val chapters=found.values.sortedWith(compareBy<NovelChapter>{it.number}
            .thenBy{it.url})
        require(chapters.isNotEmpty()){"No accessible numbered chapters discovered"}
        require(minimumChapters==0 || chapters.size>=minimumChapters){
            "Incomplete provider chapter catalog: found ${chapters.size} of at least "+
                minimumChapters+" listed chapters; EPUB withheld"
        }
        return Discovery(title,chapters,visible,false)
    }
    /** Real count of completed chapter-cache records, never a guessed percentage. */
    fun cachedCount(context:Context,url:String,selection:String?):Int=
        NovelRoutedChapters.count(context,url,selection)

    private fun chapterText(chapter:NovelChapter,transport:NovelChapterTransport,
                            cache:NovelRoutedChapters):NovelText {
        cache.read(chapter)?.let{return it}
        val page=transport.load(chapter.url)
        val actual=NovelEpubParser.readerChapter(page,chapter.url,chapter)
        check(actual.number==chapter.number){"The reader no longer matches the selected chapter listing"}
        val text=NovelEpubParser.chapterText(page)
        cache.keep(chapter,page.location(),text,transport::requireActive)
        return NovelText(chapter.title,text.paragraphs)
    }
    private fun generate(context:Context,claim:NovelEpubTask,stopped:()->Boolean,db:NovelEpubQueue){
        val binding=NovelPublication.bind(context,db,claim,stopped)
        val task=binding.task
        val stop={
            binding.requireCurrent(context)
            stopped()
        }
        val transport=NovelChapterTransport(context,task.url,stop)
        val cache=NovelRoutedChapters(context,task.url,task.selection)
        val scan=discover(context,task.url,stop,transport,cache)
        val (title,chapters)=scan
        val signature=fingerprint(chapters)
        val cached=db.previous(task)
        if(cached!=null&&cached.second==signature){
            // A temporary storage problem is not a missing chapter.
            // Keep the receipt; Open will check the exact saved edition.
            if(!stop())db.unchanged(task,cached)
            return
        }
        fun accept(item:com.asterion.nexus.NexusRegistry.Item){
            if(stop())return
            if(!NovelPublication.commit(context,db,task,signature,item))return
            if(task.scope!=null){
                runCatching{NovelPublication.repair(context,db)}
                runCatching{NduCloudScheduler.requestImmediate(context)}
            }
            // Auxiliary catalogue caching must not turn a committed EPUB
            // into a failed publisher request, or queue its chapters again.
            if(!scan.cacheReused)runCatching{saveCatalog(cache.directory,scan)}
        }
        NovelPublication.retained(context,task,signature)?.let{accept(it);return}
        val part=File(cache.directory,"novel.epub.part")
        try{
            FileOutputStream(part).use{output->
                // This is private staging. It leaves no openable file or
                // publication receipt until every chapter and the output
                // archive have been checked.
                NovelEpubParser.writeEpubStreaming(output,title,task.url,
                    chapters.map{it.title}){index->
                    check(!stop()){"EPUB chapter retrieval was interrupted"}
                    chapterText(chapters[index],transport,cache)
                }
            }
            check(!stop()){"EPUB job paused or cancelled before saving"}
            accept(NovelPublication.retain(context,task,part,title,signature,chapters.size,stop))
        }finally{part.delete()}
    }
    fun run(context:Context,stop:()->Boolean={false}){
        val power=AppPower.ticket(context)
        fun stopped()=stop()||Thread.currentThread().isInterrupted||!AppPower.current(context,power)
        if(stopped()||!busy.compareAndSet(false,true))return
        try{
            BackfillPerformance.backgroundWorker()
            val pool=java.util.concurrent.Executors.newFixedThreadPool(2){r->
                Thread(r,"asterion-books-original-agent").apply{isDaemon=true}
            }
            try{
                NovelEpubQueue(context).use{db->
                    db.recover()
                    if(!stopped()&&NduSettings.enabled(context)){
                        runCatching{NovelPublication.repair(context,db)}
                        if(db.readableDatabase.rawQuery("SELECT 1 FROM novels WHERE state='PUBLISHING' LIMIT 1",
                                null).use{it.moveToFirst()})runCatching{NduCloudScheduler.requestImmediate(context)}
                    }
                    if(!stopped())db.refreshDue()
                }
                // Two true parallel EPUB download/generator lanes. Each has a
                // separate DB connection with a single transactional series claim.
                val jobs=(0 until 2).map{
                    pool.submit {
                        NovelEpubQueue(context).use{db->
                            repeat(2){
                                if(stopped())return@use
                                val task=db.claimNext()?:return@use
                                // An active book may be paused or cancelled from
                                // its own module without stopping unrelated books.
                                // Check SQLite between every chapter, including
                                // across process restarts.
                                val stopTask={stopped()||!db.working(task)}
                                try{
                                    val lock=cacheLocks[task.url.hashCode() and (cacheLocks.size-1)]
                                    synchronized(lock){
                                        if(!stopTask()){
                                            generate(context,task,stopTask,db)
                                        }
                                    }
                                }catch(t:ContinueNovel){
                                    if(!stopTask())db.continueLater(task)
                                }catch(t:NovelPublication.DestinationIssue){
                                    if(!stopTask())db.waitForDestination(task,t)
                                }catch(t:NexusDownloadBlocked){
                                    if(!stopTask())db.waitForRoute(task)
                                }catch(t:NovelRateLimited){
                                    if(!stopTask()){
                                        if(t.requestMade)db.failure(task,t.message?:"Novel source HTTP 429",t.retryAtEpochMs)
                                        else db.waitForPublisherCooldown(task,t.retryAtEpochMs)
                                    }
                                }catch(t:Exception){
                                    if(!stopTask())db.failure(task,t.message?:t.javaClass.simpleName)
                                }finally{
                                    // Compare-and-set only if still WORKING. No charge
                                    // for a stopped job and no overwrite after Resume.
                                    db.interrupted(task)
                                }
                            }
                        }
                    }
                }
                for(job in jobs){
                    try{job.get()}
                    catch(interrupted:InterruptedException){
                        Thread.currentThread().interrupt()
                        break
                    }catch(_:java.util.concurrent.ExecutionException){
                        // Unfinished claims are reclaimed by the next service run.
                    }
                }
            }finally{
                pool.shutdownNow()
            }
        }finally{
            busy.set(false)
        }
    }
}
class NovelEpubJob:JobService(){
    // Periodic and one-off jobs share a service, not a cancellation bit.
    // Keep ownership of each invocation until its own main-thread finish.
    private val runs=mutableMapOf<Int,AtomicBoolean>()
    override fun onStartJob(params:JobParameters):Boolean{
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        val stopped=AtomicBoolean(false)
        runs.put(params.jobId,stopped)?.set(true)
        thread(name="asterion-novel-epub"){
            try{NovelEpubService.run(applicationContext){stopped.get()}}
            finally{
                val ticket=NovelEpubService.scheduleTicket()
                val next=runCatching{NovelEpubQueue(applicationContext).use{
                    it.nextDueDelayMs()
                }}.getOrNull()
                android.os.Handler(mainLooper).post{
                    if(runs[params.jobId]===stopped){
                        runs.remove(params.jobId)
                        jobFinished(params,false)
                    }
                    // AppPower may have gone OFF and back ON as the previous
                    // run released its claim. Recheck power, not that old job.
                    if(next!=null)NovelEpubService.schedule(applicationContext,next,ticket)
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        runs.remove(params.jobId)?.set(true)
        return true
    }
}
