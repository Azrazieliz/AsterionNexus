package com.azrael.pixivdumpsync

import android.app.job.*
import android.content.*
import com.asterion.videoflow.VideoDb
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Periodic and one-shot creator acquisitions use the same saved identity,
 * page proof and original-file queues. A saved creator is not consent for
 * either automatic updates or automatic history. Settings are not host-wide.
 */
object CreatorArchiveScheduler {
    private const val JOB=41082
    internal const val CATCHUP=41083
    private const val PAGE_BUDGET=8
    private val scanning=AtomicBoolean(false)
    private val lock=Any()
    private fun prefs(c:Context)=c.getSharedPreferences("asterion_creator_sync",Context.MODE_PRIVATE)
    internal fun key(creator:ArchiveCreator)="owner2:"+SiteControls.registrationKey(creator.url).also{
        require(it.isNotEmpty())
    }+":"
    private fun revision()=UUID.randomUUID().toString()
    private fun SharedPreferences.Editor.retain(){
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())apply()
        else check(commit()){"Unable to retain the selected creator action"}
    }

    /** Old 32-bit keys never identify a safe continuation, particularly
     * when past profiles were removed. Preserve them on disk, honor an old
     * explicit pause and re-check metadata against existing file receipts. */
    private fun permitsLegacy(p:SharedPreferences,c:ArchiveCreator):Boolean =
        p.contains(key(c)+"choice")||p.getBoolean("active_"+c.url.hashCode(),true)
    fun enabled(context:Context,creator:ArchiveCreator):Boolean=
        permitsLegacy(prefs(context),creator)&&SiteControls.sync(context,creator.url)
    fun older(context:Context,creator:ArchiveCreator):Boolean=
        permitsLegacy(prefs(context),creator)&&SiteControls.backfill(context,creator.url)
    internal fun membershipChanged(context:Context,creator:ArchiveCreator,persist:()->Unit)=synchronized(lock){
        VideoDb(context).use{CreatorTransferGrant.retire(it,creator)}
        val key=key(creator)
        prefs(context).edit().putString(key+"revision",revision()).putBoolean(key+"choice",true)
            .remove(key+"manualHistory").remove(key+"manualLatest")
            .remove(key+"latestPending").remove(key+"olderPending")
            .remove(key+"latestError").remove(key+"olderError")
            .remove(key+"reviewOffset").remove(key+"reviewPost").retain()
        SiteControls.recurring(context,creator.url,false,false)
        persist()
    }

    /** Site controls may be reached outside the creator panel. Keep the
     * same exact registration; never infer consent from a publisher host. */
    internal fun reconcile(context:Context,address:String){
        val creator=CreatorArchives.parseCreatorUrl(address)?:return
        if(!SiteControls.sameRegistration(creator.url,address))return
        val wake=synchronized(lock){
            if(!CreatorArchiveStore.isSaved(context,creator))return
            VideoDb(context).use{db->
                val live=enabled(context,creator)
                val history=older(context,creator)
                val first=CreatorTransferGrant.set(db,creator,false,live)
                val second=CreatorTransferGrant.set(db,creator,true,history)
                first&&live||second&&history
            }
        }
        if(wake)wakeTransfers(context)
        ensure(context)
    }
    private fun wakeTransfers(context:Context){
        if(!AppPower.enabled(context))return
        com.asterion.videoflow.Scheduling.requestImmediate(context,false)
        NduCloudScheduler.requestImmediate(context)
    }
    fun enable(context:Context,creator:ArchiveCreator,value:Boolean)=
        setRecurring(context,creator,false,value)
    fun enableOlder(context:Context,creator:ArchiveCreator,value:Boolean)=
        setRecurring(context,creator,true,value)
    private fun setRecurring(context:Context,creator:ArchiveCreator,history:Boolean,value:Boolean){
        val wake=synchronized(lock){
            if(!CreatorArchiveStore.isSaved(context,creator))return
            val key=key(creator)
            val p=prefs(context)
            VideoDb(context).use{db->
                // Fence existing worker leases before a pause. Conversely
                // never unpause one before durable permission exists.
                if(!value)CreatorTransferGrant.set(db,creator,history,false)
                if(!permitsLegacy(p,creator)){
                    CreatorTransferGrant.set(db,creator,!history,false)
                    SiteControls.recurring(context,creator.url,false,false)
                }
                SiteControls.recurring(context,creator.url,if(history)null else value,if(history)value else null)
                p.edit().putString(key+"revision",revision()).putBoolean(key+"choice",true)
                    .remove(key+if(history)"olderError" else "latestError").retain()
                value&&CreatorTransferGrant.set(db,creator,history,true)
            }
        }
        if(wake)wakeTransfers(context)
        ensure(context)
    }

    private fun manualKey(history:Boolean)=if(history)"manualHistory" else "manualLatest"
    fun requested(context:Context,creator:ArchiveCreator):Boolean{
        val p=prefs(context);val k=key(creator)
        return p.contains(k+"manualHistory")||p.contains(k+"manualLatest")
    }

    fun stopRequests(context:Context,creator:ArchiveCreator){
        synchronized(lock){
            val k=key(creator)
            val p=prefs(context)
            VideoDb(context).use{db->
                for(history in listOf(false,true))p.getString(k+manualKey(history),null)?.let{
                    CreatorTransferGrant.stop(db,creator,it)
                }
            }
            p.edit().putString(k+"revision",revision())
                .remove(k+"manualHistory").remove(k+"manualLatest").retain()
        }
        ensure(context)
    }

    private fun wanted(context:Context,c:ArchiveCreator)=
        enabled(context,c)||older(context,c)||requested(context,c)

    internal fun scheduleCatchup(context:Context,delayMs:Long=30_000L,force:Boolean=false){
        if(!AppPower.enabled(context))return
        val jobs=context.getSystemService(JobScheduler::class.java)
        if(!force && jobs.allPendingJobs.any{it.id==CATCHUP})return
        jobs.schedule(JobInfo.Builder(CATCHUP,
            ComponentName(context,CreatorArchiveJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setMinimumLatency(delayMs)
            .build())
    }
    fun ensure(context:Context){
        val jobs=context.getSystemService(JobScheduler::class.java)
        if(!AppPower.enabled(context)||CreatorArchiveStore.list(context).none{wanted(context,it)}){
            jobs.cancel(JOB);jobs.cancel(CATCHUP);return
        }
        if(jobs.allPendingJobs.none{it.id==JOB}){
            jobs.schedule(JobInfo.Builder(JOB,ComponentName(context,CreatorArchiveJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6L*60L*60L*1000L).setPersisted(true).build())
        }
        if(needsCatchup(context))scheduleCatchup(context)
    }

    internal fun shouldCatchup(complete:Boolean,deferred:Int,error:String):Boolean =
        (!complete||deferred>0)&&error.isBlank()
    private fun due(context:Context,c:ArchiveCreator,history:Boolean):Boolean{
        val p=prefs(context);val k=key(c)
        val manual=p.contains(k+manualKey(history))
        if(!manual&&!(if(history)older(context,c) else enabled(context,c)))return false
        val lane=k+if(history)"older" else "latest"
        return shouldCatchup(!manual&&(!history||p.getBoolean(k+"complete",false)),
            p.getInt(lane+"Pending",0),p.getString(lane+"Error","").orEmpty())
    }
    fun needsCatchup(context:Context):Boolean = AppPower.enabled(context)&&
        CreatorArchiveStore.list(context).any{due(context,it,true)||due(context,it,false)}

    fun scanNow(context:Context){
        if(!AppPower.enabled(context))return
        thread(name="asterion-creator-refresh"){scan(context.applicationContext)}
    }
    fun scanNow(context:Context,creator:ArchiveCreator,complete:(String)->Unit)=
        request(context,creator,false,complete)
    fun backfill(context:Context,creator:ArchiveCreator,complete:(String)->Unit={})=
        request(context,creator,true,complete)

    private fun request(context:Context,creator:ArchiveCreator,history:Boolean,complete:(String)->Unit):Boolean{
        val app=context.applicationContext
        val registered=synchronized(lock){
            if(!CreatorArchiveStore.isSaved(app,creator))false
            else{
                val k=key(creator)
                val ticket=prefs(app).getString(k+manualKey(history),null)?:revision()
                prefs(app).edit().putString(k+manualKey(history),ticket)
                    .remove(k+if(history)"olderError" else "latestError").retain()
                true
            }
        }
        if(!registered){complete("This creator is no longer saved");return false}
        ensure(app)
        thread(name="nexus-selected-creator"){
            val outcome=runCatching{scanSelected(app,creator.url,{false},onlyHistory=history)}
            complete(outcome.getOrElse{"Creator request retained. Review the source and retry."})
        }
        return true
    }

    internal fun selectedCreators(creators:List<ArchiveCreator>,url:String?):List<ArchiveCreator> =
        if(url==null)creators else creators.filter{it.url==url}

    fun scan(context:Context,shouldStop:()->Boolean={false}){
        scanSelected(context,null,shouldStop)
    }

    internal fun scanScheduled(context:Context,catchup:Boolean,stop:()->Boolean){
        scanSelected(context,null,stop,catchup=catchup)
    }

    private fun scanSelected(context:Context,creatorUrl:String?,shouldStop:()->Boolean,
                             onlyHistory:Boolean?=null,catchup:Boolean=false):String{
        if(!AppPower.enabled(context))return "Downloads are paused. Your request is saved."
        if(!scanning.compareAndSet(false,true))return "Another creator update is running. Your request is saved."
        try{
            BackfillPerformance.backgroundWorker()
            val creators=selectedCreators(CreatorArchiveStore.list(context),creatorUrl)
            if(creatorUrl!=null&&creators.isEmpty())return "This creator is no longer saved"
            for(creator in creators){
                for(history in listOf(false,true)){
                    if(shouldStop()||Thread.currentThread().isInterrupted||!AppPower.enabled(context))
                        return "Creator refresh interrupted. Progress saved."
                    if(onlyHistory!=null&&history!=onlyHistory)continue
                    if(catchup&&!due(context,creator,history))continue
                    runLane(context,creator,history,shouldStop,onlyHistory!=null)
                }
            }
            return if(creatorUrl==null)"Creator refresh finished" else status(context,creators.first())
        }finally{
            scanning.set(false)
            if(!shouldStop()&&needsCatchup(context))scheduleCatchup(context,2L*60_000L)
        }
    }

    /** A continuation is valid only behind the actual predecessor page.
     * If new posts moved an offset, start at the new head and rely on
     * accepted transfer IDs rather than skipping unknown originals. */
    internal fun pageIdentity(page:CreatorArchives.Page):String =
        com.azrael.galleryflow.GalleryHistory.identity(page.posts.flatMap{post->
            listOf(post.creator.url,post.id,post.files.size.toString())+post.files.map{it.url}
        })

    internal fun resumable(offset:Long,previous:String?,observed:String?):Boolean=
        offset==0L||(offset>0L&&offset%50L==0L&&!previous.isNullOrBlank()&&previous==observed)

    private fun runLane(context:Context,creator:ArchiveCreator,history:Boolean,
                        stopped:()->Boolean,manualOnly:Boolean){
        val p=prefs(context)
        val k=key(creator)
        val lane=k+if(history)"older" else "latest"
        val ticketKey=k+manualKey(history)
        val (generation,ticket)=synchronized(lock){
            if(!CreatorArchiveStore.isSaved(context,creator))return
            p.getString(k+"revision",null) to p.getString(ticketKey,null)
        }
        if(manualOnly&&ticket==null)return
        fun valid():Boolean{
            if(stopped()||Thread.currentThread().isInterrupted||!AppPower.enabled(context))return false
            if(p.getString(k+"revision",null)!=generation||p.getString(ticketKey,null)!=ticket)return false
            return ticket!=null||if(history)older(context,creator) else enabled(context,creator)
        }
        if(!valid())return
        if(history&&ticket==null&&p.getBoolean(k+"complete",false))return
        fun checkpoint(){if(!valid())throw InterruptedException("Creator operation stopped")}
        var queued=0
        var deferred=0
        var problem=""
        fun retain(finish:Boolean=false,change:SharedPreferences.Editor.()->Unit={}){
            synchronized(lock){
                checkpoint()
                val edit=p.edit()
                change(edit)
                edit.putLong(lane+"Last",System.currentTimeMillis())
                    .putInt(lane+"Queued",queued)
                    .putInt(lane+"Pending",deferred)
                    .putString(lane+"Error",problem)
                if(finish&&ticket!=null)edit.remove(ticketKey)
                check(edit.commit()){"The creator checkpoint could not be retained"}
            }
        }
        fun read(offset:Long):CreatorArchives.Page{
            checkpoint()
            val page=CreatorArchives.page(creator,offset)
            checkpoint()
            check(!page.incomplete){"Incomplete publisher page"}
            return page
        }
        val origin by lazy{
            synchronized(lock){
                checkpoint()
                check(CreatorArchiveStore.isSaved(context,creator))
                VideoDb(context).use{CreatorTransferGrant.issue(it,creator,history,ticket)}
            }
        }
        fun queue(rows:List<ArchivePost>,offset:Long=0L):Boolean{
            checkpoint()
            if(rows.none{it.files.isNotEmpty()})return true
            val result=CreatorArchiveDownloads.enqueue(context,rows,40,::valid,origin)
            checkpoint()
            queued+=result.queued
            deferred+=result.deferred
            val held=p.getString(k+"reviewPost",null)
            val review=result.manualPost
            if(review!=null&&(held==null||rows.any{it.id==held})){
                val page=if(offset==0L&&rows.indexOfFirst{it.id==review}>=50)50L else offset
                retain{putLong(k+"reviewOffset",page);putString(k+"reviewPost",review)}
            }else if(held!=null&&rows.any{it.id==held}&&result.failed==0&&result.deferred==0){
                retain{remove(k+"reviewOffset");remove(k+"reviewPost")}
            }
            if(result.failed>0)problem=result.reason?:"Some attachments were not accepted. Retry this page."
            return result.failed==0&&result.deferred==0
        }
        try{
            if(!history){
                val head=read(0)
                val boundary=p.getString(k+"live",null)
                val first=head.posts.firstOrNull()?.id
                // Recheck the latest page (including revisions) and, only
                // when it actually contains the prior boundary, its overlap.
                var fresh=head.posts
                if(boundary!=null&&head.posts.none{it.id==boundary}){
                    val overlap=if(head.more)read(50).posts else emptyList()
                    val reached=overlap.indexOfFirst{it.id==boundary}
                    if(reached<0){
                        problem="Previous post not found. Backfill this creator to reconcile older posts."
                        retain{putBoolean(k+"lostBoundary",true)}
                        return
                    }
                    fresh+=overlap.take(reached)
                }
                if(queue(fresh)){
                    retain(finish=true){
                        if(first!=null)putString(k+"live",first)
                        remove(k+"lostBoundary")
                    }
                    return
                }
            }else{
                var offset=p.getLong(k+"offset",0L)
                var prior=p.getString(k+"predecessor",null)
                var head=p.getString(k+"head",null)
                var firstDigest=p.getString(k+"firstPage",null)
                if(offset<0L||offset%50L!=0L)offset=0L
                if(ticket!=null&&p.getBoolean(k+"complete",false))offset=0L
                if(offset>0L){
                    val last=read(offset-50L)
                    if(!resumable(offset,prior,pageIdentity(last))||!last.more)
                        offset=0L
                }
                // A fresh explicit request after the end checks what the
                // publisher currently exposes, never just the old end flag.
                if(offset==0L){
                    prior=null
                    retain{putLong(k+"offset",0L);putBoolean(k+"complete",false)
                        remove(k+"predecessor");remove(k+"head");remove(k+"firstPage")}
                }
                repeat(PAGE_BUDGET){
                    val page=read(offset)
                    val fingerprint=pageIdentity(page)
                    if(offset==0L){
                        head=page.posts.firstOrNull()?.id
                        firstDigest=fingerprint
                    }else if(fingerprint==prior||fingerprint==firstDigest){
                        problem="The publisher repeated a page. History was not marked complete."
                        retain()
                        return
                    }
                    if(!queue(page.posts,offset)){retain();return}
                    val next=page.advance(offset)
                    val reached=next==null
                    val anchor=head
                    val latestBoundary=p.getString(k+"live",null)
                    retain(finish=reached){
                        putLong(k+"offset",next?:offset)
                        putBoolean(k+"complete",reached)
                        putString(k+"predecessor",fingerprint)
                        putString(k+"firstPage",firstDigest)
                        putString(k+"head",anchor)
                        // Do not silently reset an unrelated Live cursor.
                        // Repair only an explicitly diagnosed missing boundary.
                        if(reached&&anchor!=null&&latestBoundary!=null&&
                            p.getBoolean(k+"lostBoundary",false)){
                            putString(k+"live",anchor)
                            remove(k+"lostBoundary")
                            remove(k+"latestError")
                        }
                    }
                    if(reached)return
                    prior=fingerprint
                    offset=requireNotNull(next)
                }
            }
        }catch(_:InterruptedException){
            return // Existing request and last accepted page stay durable.
        }catch(_:Exception){
            if(!valid())return
            problem="Creator page unavailable or incomplete. Check provider access and retry."
        }
        if(valid())runCatching{retain()}
    }

    internal fun reviewOffset(context:Context,creator:ArchiveCreator)=
        prefs(context).getLong(key(creator)+"reviewOffset",-1L).takeIf{it>=0L&&it%50L==0L}
    fun status(context:Context,creator:ArchiveCreator):String{
        val p=prefs(context)
        val k=key(creator)
        val last=maxOf(p.getLong(k+"olderLast",0),p.getLong(k+"latestLast",0))
        val errors=listOf("latest","older").mapNotNull{
            p.getString(k+it+"Error",null)?.takeUnless(String::isBlank)
        }.distinct()
        val pending=p.getInt(k+"olderPending",0)+p.getInt(k+"latestPending",0)
        return buildList{
            if(errors.isNotEmpty())addAll(errors)
            if(reviewOffset(context,creator)!=null)add("Some attachment formats need individual review")
            if(requested(context,creator))add("Manual request retained")
            if(pending>0)add("$pending attachments deferred")
            if(last==0L)add("Not yet checked")else add("Last checked "+java.util.Date(last))
            when{
                p.getBoolean(k+"complete",false)->add("Pages checked. File transfers tracked separately.")
                p.contains(k+"offset")->add("Next history page "+(1+p.getLong(k+"offset",0)/50))
                !older(context,creator)->add("Older originals off")
            }
        }.joinToString(" · ")
    }
}

class CreatorArchiveJob:JobService(){
    private val leases=ConcurrentHashMap<Int,AtomicBoolean>()
    override fun onStartJob(params:JobParameters):Boolean{
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        val stopped=AtomicBoolean(false)
        leases.put(params.jobId,stopped)?.set(true)
        thread(name="asterion-archive-periodic"){
            try{
                if(!stopped.get())CreatorArchiveScheduler.scanScheduled(
                    applicationContext,params.jobId==CreatorArchiveScheduler.CATCHUP){stopped.get()}
            }finally{
                if(leases.remove(params.jobId,stopped)&&!stopped.get()){
                    jobFinished(params,false)
                    if(CreatorArchiveScheduler.needsCatchup(applicationContext))
                        CreatorArchiveScheduler.scheduleCatchup(applicationContext,2L*60_000L,force=true)
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        leases.remove(params.jobId)?.set(true)
        return true
    }
    override fun onDestroy(){
        leases.values.forEach{it.set(true)}
        leases.clear()
        super.onDestroy()
    }
}
