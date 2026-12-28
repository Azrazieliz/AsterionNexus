package com.azrael.pixivdumpsync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

object XPhotoScheduler {
    private const val ID=28914
    internal const val IMMEDIATE=28915
    private const val JOURNAL="asterion_x_continuations_v1"
    internal data class Ticket(val id:String,val automatic:Boolean,val source:String?,val selection:XPhotoRun=XPhotoRun.ALL)
    private var active:Ticket?=null
    private fun load(c:Context):List<Ticket>{
        val rows=JSONArray(c.getSharedPreferences(JOURNAL,0).getString("pending","[]"))
        return (0 until rows.length()).map{
            val row=rows.getJSONObject(it)
            Ticket(row.getString("id"),row.getBoolean("automatic"),row.optString("source").takeIf{it.isNotEmpty()},XPhotoRun.read(row))
        }
    }
    private fun save(c:Context,rows:List<Ticket>){
        val a=JSONArray()
        rows.forEach{ticket->
            val row=JSONObject().put("id",ticket.id).put("automatic",ticket.automatic)
                .put("source",ticket.source.orEmpty())
            ticket.selection.write(row)
            a.put(row)
        }
        check(c.getSharedPreferences(JOURNAL,0).edit().putString("pending",a.toString()).commit()){"Cannot retain X continuation"}
    }
    /** A JobScheduler job is only a wake-up. Its extras must not overwrite
     * another exact source's request. The durable journal is authoritative. */
    @Synchronized fun requestImmediate(context:Context,automatic:Boolean=false,targetSource:String?=null,
                                       selection:XPhotoRun=XPhotoRun.ALL):Boolean{
        if(!AppPower.enabled(context))return false
        val rows=load(context)
        val existing=rows.firstOrNull{it.automatic==automatic&&it.source==targetSource&&it.selection==selection}
        if(existing==null||existing==active){
            val next=Ticket(UUID.randomUUID().toString(),automatic,targetSource,selection)
            save(context,rows.filterNot{it==existing}+next)
        }
        return active!=null||scheduleNext(context)
    }
    @Synchronized internal fun scheduleNext(c:Context,force:Boolean=false):Boolean{
        if(!AppPower.enabled(c)||active!=null||load(c).isEmpty())return false
        val scheduler=c.getSystemService(JobScheduler::class.java)
        // Do not repeatedly move the due time of an already retained wake.
        if(!force&&scheduler.getPendingJob(IMMEDIATE)!=null)return true
        return scheduler.schedule(JobInfo.Builder(IMMEDIATE,ComponentName(c,XPhotoJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(1000L).setPersisted(true).build())>0
    }
    @Synchronized internal fun claim(c:Context,legacy:JobParameters?):Ticket?{
        if(active!=null)return null
        var rows=load(c)
        // Old installed one-shot jobs can still carry an exact target.
        if(rows.isEmpty()&&legacy?.extras?.containsKey("automatic")==true){
            rows=listOf(Ticket(UUID.randomUUID().toString(),legacy.extras.getBoolean("automatic"),
                legacy.extras.getString("source")))
            save(c,rows)
        }
        return rows.firstOrNull()?.also{active=it}
    }
    @Synchronized internal fun finish(c:Context,ticket:Ticket,completed:Boolean){
        if(active!=ticket)return
        try{
            if(completed)save(c,load(c).filterNot{it.id==ticket.id})
        }finally{active=null}
    }

    /** Stable lexical order across source updates, separate Live/explicit
     * sweeps, with a frontier advanced only after the actual batch returns. */
    internal data class Sweep(val automatic:Boolean,val sources:List<XSourceRecord>,val more:Boolean,
                              val selection:XPhotoRun=XPhotoRun.ALL)
    internal fun selectSweep(context:Context,queue:XPhotoQueue,automatic:Boolean,batch:Int,selection:XPhotoRun):Sweep{
        require(batch in 1..128)
        val key=cursorKey(automatic,selection)
        val after=context.getSharedPreferences("asterion_x_batch_cursor",0).getString(key,"").orEmpty()
        val remaining=queue.scanBatch(after,null,automatic,selection,batch+1).ifEmpty{
            if(after.isNotBlank())queue.scanBatch("",null,automatic,selection,batch+1)else emptyList()
        }
        return Sweep(automatic,remaining.take(batch),remaining.size>batch,selection)
    }
    private fun cursorKey(automatic:Boolean,selection:XPhotoRun)=
        (if(automatic)"automatic-after" else "manual-after")+(if(selection.modes==3)"" else "-"+selection.modes)
    /** More work on the *first* batch is still owed after the final
     * batch returns. Persist that bit with, not ahead of, its frontier. */
    internal fun commitSweep(context:Context,sweep:Sweep,unfinished:Boolean):Boolean{
        val key=cursorKey(sweep.automatic,sweep.selection)
        val prefs=context.getSharedPreferences("asterion_x_batch_cursor",0)
        val edit=prefs.edit()
        val anotherPass=unfinished||prefs.getBoolean(key+"-unfinished",false)
        if(sweep.more&&sweep.sources.isNotEmpty()){
            edit.putString(key,sweep.sources.last().url)
            edit.putBoolean(key+"-unfinished",anotherPass)
        }else{
            edit.remove(key)
            edit.remove(key+"-unfinished")
        }
        check(edit.commit()){"Cannot retain X source scan frontier"}
        return sweep.more||anotherPass
    }
    fun cancel(context:Context){
        context.getSystemService(JobScheduler::class.java).cancel(ID)
        context.getSystemService(JobScheduler::class.java).cancel(IMMEDIATE)
        // Power pause retains exact pending requests for the next enabled run.
    }
    fun ensure(context:Context){
        if(!AppPower.enabled(context)){cancel(context);return}
        val scheduler=context.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(ID)==null)scheduler.schedule(JobInfo.Builder(ID,ComponentName(context,XPhotoJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true).setPeriodic(15*60*1000L).build())
        scheduleNext(context)
    }
}
class XPhotoJob:JobService(){
    private data class Run(val cancelled:AtomicBoolean,val ticket:XPhotoScheduler.Ticket?,val future:Future<*>)
    private val running=java.util.concurrent.ConcurrentHashMap<Int,Run>()
    override fun onStartJob(params:JobParameters?):Boolean{
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        val job=params?:return false
        if(!AppPower.enabled(this))return false
        val immediate=job.jobId==XPhotoScheduler.IMMEDIATE
        val ticket=if(immediate)XPhotoScheduler.claim(this,job)?:return false else null
        val cancelled=AtomicBoolean(false)
        val task=XPhotoEngine.submit(applicationContext,ticket?.automatic?:true,ticket?.source,
            selection=ticket?.selection?:XPhotoRun.ALL,cancelled={cancelled.get()})
        val run=Run(cancelled,ticket,task)
        running[job.jobId]=run
        Thread{
            val completed=runCatching{task.get()}.isSuccess&&!cancelled.get()&&AppPower.enabled(this)
            android.os.Handler(mainLooper).post{
                if(running.remove(job.jobId,run)){
                    val saved=runCatching{ticket?.let{XPhotoScheduler.finish(this,it,completed)}}.isSuccess
                    jobFinished(job,!completed||!saved)
                    if(completed&&saved)XPhotoScheduler.scheduleNext(this,force=immediate)
                }
            }
        }.start()
        return true
    }
    override fun onStopJob(params:JobParameters?):Boolean{
        val job=params?:return false
        running.remove(job.jobId)?.let{run->
            run.cancelled.set(true)
            run.future.cancel(true)
            run.ticket?.let{XPhotoScheduler.finish(this,it,false)}
        }
        return AppPower.enabled(this)
    }
    override fun onDestroy(){
        running.values.forEach{run->
            run.cancelled.set(true)
            run.future.cancel(true)
            run.ticket?.let{XPhotoScheduler.finish(this,it,false)}
        }
        running.clear()
        super.onDestroy()
    }
}
