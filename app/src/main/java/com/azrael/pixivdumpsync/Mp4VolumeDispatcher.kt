package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.azrael.pixivdumpsync.RounderInventoryIndex.Presence
import kotlin.concurrent.thread

/**
 * Explicitly ordered releases: only one volume of a given work may transfer
 * at a time. Completion of an Android download *request* is not completion of
 * a usable EPUB/ZIP. Unrelated works proceed independently.
 *
 * Do not apply this scheduler to photo albums, artwork or loose images.
 */
internal object Mp4VolumeDispatcher {
    private const val JOB_ID=49898

    private val workers=java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /** Only a checked, exact Library receipt is terminal. An OS transfer,
     * staging retry, dedup claim, or imported v1 flag cannot advance order. */
    internal fun mayAdvance(presence:Presence,active:Boolean)=!active&&presence==Presence.VERIFIED

    private fun hold(db:Mp4SeriesStore,work:Mp4Follow,row:Mp4OrderedCandidate):Boolean{
        db.mark(row.url,"FAILED",row.downloadId)
        db.notice(work.id,"Volume "+row.volume+" needs review. Check Downloads or retry this volume.")
        return false
    }

    private fun activeRequest(context:Context,work:Mp4Follow,row:Mp4OrderedCandidate,claim:CrossSourceDedup.Claim?):Long?{
        val id=claim?.managerId?.takeIf{it>0}?:return null
        if(claim.state!="active")return null
        val record=DirectRetryVault.find(context,id)?:return null
        val folder=if(work.type=="EPUB")"Books" else "Comics"
        return id.takeIf{record.staged&&record.url==row.url&&record.folder==folder}
    }

    /** Poll just the in-flight request, not the entire series every 30s.
     * DirectDownloadRetry owns verification, handoff and id replacements. */
    private fun pending(context:Context,db:Mp4SeriesStore,work:Mp4Follow,row:Mp4OrderedCandidate):Boolean{
        val claim=CrossSourceDedup(context).use{it.claim(row.url)}
        val id=activeRequest(context,work,row,claim)
        if(id==null){
            if(claim?.state!="active"&&RounderInventoryIndex.published(context,work,row)==Presence.VERIFIED){
                db.mark(row.url,"PRESENT",claim?.managerId?:row.downloadId)
                db.consume(work.id,row.volume)
                return false
            }
            hold(db,work,row)
            return true
        }
        if(row.downloadId!=id)db.mark(row.url,"QUEUED",id)
        val status=DirectDownloadTracker.state(context,id)?.status
        val receipt=OriginalReceiptState.get(context,id)
        if(receipt in setOf("STORAGE_RETRY","INVALID","STALLED","DISMISSED","MISSING","NEEDS_GALLERY")||
            status==DownloadManager.STATUS_FAILED){
            hold(db,work,row.copy(downloadId=id))
            return true
        }
        if(status==DownloadManager.STATUS_SUCCESSFUL||receipt=="STAGED")
            DirectDownloadRetry.scheduleCompleted(context,id)
        if(status==null&&receipt!="STAGED"){
            // Handoff can finish between reading the claim and polling Android.
            if(CrossSourceDedup(context).use{it.claim(row.url)}==claim)hold(db,work,row.copy(downloadId=id))
        }
        schedule(context)
        return true
    }

    fun dispatch(context:Context,db:Mp4SeriesStore,work:Mp4Follow):Boolean {
        if(!AppPower.enabled(context)||!workers.add(work.id))return false
        try{
            val ledger=Mp4CatalogLedger(db)
            val receipt=ledger.run(work.id)
            val result=runOrdered(context,db,work)
            if(receipt?.status==Mp4CatalogLedger.READY&&AppPower.enabled(context)&&!Thread.currentThread().isInterrupted)
                ledger.acknowledge(work.id,receipt)
            return result
        }finally{workers.remove(work.id)}
    }

    private fun runOrdered(context:Context,db:Mp4SeriesStore,work:Mp4Follow):Boolean{
        while(true){
            val current=db.transferring(work)?:break
            if(pending(context,db,work,current))return true
        }
        val catalog=Mp4CatalogLedger(db)
        val snapshot=catalog.run(work.id)
        if(snapshot!=null&&snapshot.status!=Mp4CatalogLedger.READY){
            db.notice(work.id,"Finish the saved catalog review before requesting later volumes.")
            return false
        }
        val last=db.lastNumber(work)
        for(number in work.firstVolume..last){
            if(!AppPower.enabled(context)||Thread.currentThread().isInterrupted)return false
            val linked=Mp4VolumeLink.find(db.readableDatabase,work,number)
            if(linked!=null){
                if(!Mp4VolumeLink.verified(context,db.readableDatabase,work,number,linked)){
                    db.notice(work.id,"The linked copy for volume "+number+" changed or is unavailable. Review its Library match.")
                    return false
                }
                db.consume(work.id,number)
                continue
            }
            var options=db.volumePage(work,number)
            if(options.rows.isEmpty()){
                db.notice(work.id,"Volume "+number+" is missing. Later volumes are held in order.")
                return false
            }
            var verified=false
            var uncertain:Mp4OrderedCandidate?=null
            var earliest:Mp4OrderedCandidate?=null
            var chosen:Mp4OrderedCandidate?=null
            pages@while(true){
                for(row in options.rows){
                    if(!AppPower.enabled(context)||Thread.currentThread().isInterrupted)return false
                    val claim=CrossSourceDedup(context).use{it.claim(row.url)}?.takeUnless{
                        it.state=="active"&&!it.activeAt(System.currentTimeMillis())
                    }
                    val active=claim?.state=="active"
                    if(active){
                        val id=activeRequest(context,work,row,claim)?:return hold(db,work,row)
                        db.mark(row.url,"QUEUED",id)
                        schedule(context)
                        return true
                    }
                    val proof=RounderInventoryIndex.published(context,work,row)
                    if(mayAdvance(proof,active)){
                        if(row.state!="PRESENT")db.mark(row.url,"PRESENT",claim?.managerId?:row.downloadId)
                        verified=true
                        break@pages
                    }
                    if(proof==Presence.UNAVAILABLE||claim!=null||row.state=="FAILED"||
                        (row.state=="PRESENT"&&row.downloadId!=null)){
                        uncertain=row
                    }else if(row.state=="READY"||row.state=="PRESENT"){
                        // Legacy title-only PRESENT claims have no download id.
                        if(row.state=="PRESENT")db.mark(row.url,"READY")
                        if(earliest==null&&catalog.source(work,row)!=null)earliest=row
                        if(chosen==null && db.scanAllowed(work.id,row.url))chosen=row
                    }
                }
                val next=options.next?:break
                options=db.volumePage(work,number,next)
            }
            if(verified){
                db.consume(work.id,number)
                continue
            }
            if(uncertain!=null)return hold(db,work,uncertain)
            // Recheck the exact subscription after any remote or digest I/O.
            val fresh=db.find(work.id)?:return false
            if(fresh.family!=work.family||fresh.name!=work.name||fresh.aliases!=work.aliases||
                fresh.firstVolume!=work.firstVolume||fresh.type!=work.type||!AppPower.enabled(context))return false
            val ready=chosen?.takeIf{db.scanAllowed(work.id,it.url)}
                ?:earliest?.takeIf{fresh.sync}
            if(ready==null){
                db.notice(work.id,"Volume "+number+" needs a matching source or an explicit backfill.")
                return false
            }
            val actual=db.candidate(fresh,number,ready.url)?:return false
            if(actual.rowId!=ready.rowId || actual.state!="READY" || catalog.run(work.id)!=snapshot)return false
            val source=catalog.source(work,ready)?:ready.url.takeIf{db.scanAllowed(work.id,it)}?:return false
            val link=Mp4SeriesLink(ready.url,ready.title,ready.volume,work.type=="EPUB",false,work.type=="ZIP")
            val id=Mp4SeriesSync.enqueue(context,fresh,link,source)?.takeIf{it>0}
                ?:activeRequest(context,work,ready,CrossSourceDedup(context).use{it.claim(ready.url)})
                ?:return hold(db,work,ready)
            db.mark(ready.url,"QUEUED",id)
            db.notice(work.id,null)
            schedule(context)
            return true
        }
        db.notice(work.id,null)
        return false
    }

    /** An explicit edition change has no network side effect besides reading
     * the chosen original. Checking the order is a separate owner action. */
    fun changeMatch(ctx:Context,work:Mp4Follow,number:Int,shown:Mp4VolumeLink?,
                    selected:com.asterion.nexus.NexusBookChoice?){
        check(workers.add(work.id)){"This series is being checked. Try again shortly."}
        try{Mp4SeriesStore(ctx).use{Mp4VolumeLink.change(ctx,it,work,number,shown,selected)}}
        finally{workers.remove(work.id)}
    }
    fun checkOrder(ctx:Context,work:Mp4Follow){
        check(AppPower.enabled(ctx)){"Resume transfers to check the series"}
        check(workers.add(work.id)){"This series is being checked. Try again shortly."}
        try{
            Mp4SeriesStore(ctx).use{db->
                check(db.find(work.id)==work){"Refresh this series first"}
                runOrdered(ctx,db,work)
            }
        }finally{workers.remove(work.id)}
    }

    /** The UI calls this for precisely one displayed failed row. Never erase
     * another transfer's claim or restart unrelated paused subscriptions. */
    fun retry(context:Context,shown:Mp4Follow,hit:Mp4Candidate):Boolean{
        if(!AppPower.enabled(context)||hit.state!="FAILED"||hit.workId!=shown.id||hit.type!=shown.type)return false
        val number=hit.volume?:return false
        if(!workers.add(shown.id))return false
        try{
            Mp4SeriesStore(context).use{db->
                val work=db.find(shown.id)?:return false
                if(work!=shown||db.transferring(work)!=null||Mp4VolumeLink.find(db.readableDatabase,work,number)!=null)return false
                val row=db.candidate(work,number,hit.url)?.takeIf{it.state=="FAILED"&&it.title==hit.title}
                    ?:return false
                CrossSourceDedup(context).use{dedup->
                    val claim=dedup.claim(row.url)?.takeUnless{it.state=="active"&&!it.activeAt(System.currentTimeMillis())}
                    if(claim?.state=="active"){
                        val id=activeRequest(context,work,row,claim)?:return false
                        if(!DirectDownloadRetry.retryNow(context,id))return false
                        db.mark(row.url,"QUEUED",id)
                        schedule(context)
                        return true
                    }
                    when(RounderInventoryIndex.published(context,work,row)){
                        Presence.VERIFIED->db.mark(row.url,"PRESENT",claim?.managerId?:row.downloadId)
                        Presence.UNAVAILABLE->return false
                        Presence.NOT_LINKED->{
                            if(claim!=null&&!dedup.retryMissing(row.url,claim))return false
                            db.authorizeRetry(work,row.url)
                            db.mark(row.url,"READY")
                        }
                    }
                }
                runOrdered(context,db,work)
                return true
            }
        }finally{workers.remove(shown.id)}
    }

    private fun hasActive(context:Context):Boolean =
        Mp4SeriesStore(context).use{db->db.hasActive()}

    private fun schedule(context:Context,force:Boolean=false){
        if(!AppPower.enabled(context))return
        val manager=context.getSystemService(JobScheduler::class.java)
        if(!force && manager.allPendingJobs.any{it.id==JOB_ID})return
        manager.schedule(JobInfo.Builder(JOB_ID,
            ComponentName(context,Mp4VolumeJob::class.java))
            .setPersisted(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(30_000L)
            .setOverrideDeadline(120_000L).build())
    }

    fun advance(context:Context){
        if(!AppPower.enabled(context))return
        Mp4SeriesStore(context).use{db->
            var after=0L
            val ceiling=db.lastWorkId()
            while(AppPower.enabled(context)&&!Thread.currentThread().isInterrupted){
                val batch=db.batch(after,ceiling,transfers=true)
                if(batch.isEmpty())break
                for(work in batch){
                    if(!AppPower.enabled(context)||Thread.currentThread().isInterrupted)return
                    try{dispatch(context,db,work)}
                    catch(_:Exception){db.notice(work.id,"Volume verification could not finish. Recheck the Library and Downloads.")}
                }
                after=batch.last().id
            }
        }
    }
    fun afterJob(context:Context){
        if(hasActive(context))schedule(context,true)
    }
}

class Mp4VolumeJob:JobService(){
    override fun onStartJob(params:JobParameters):Boolean{
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        thread(name="asterion-ordered-volume-check"){
            try{Mp4VolumeDispatcher.advance(applicationContext)}
            finally{
                jobFinished(params,false)
                Mp4VolumeDispatcher.afterJob(applicationContext)
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters)=true
}
