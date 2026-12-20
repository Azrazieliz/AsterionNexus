package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** Integrates Android DownloadManager jobs into Asterion's native Downloads tab. */
object DirectDownloadTracker {
    private const val PREF="asterion_direct_downloads"
    private const val KEY="jobs"
    private val observationLock=Any()
    data class Tracked(val id:Long,val filename:String,val folder:String,
                       val sourceHost:String,val created:Long,
                       val requiresPublication:Boolean=false,val recoveredZeroSince:Long=0L)
    data class State(val job:Tracked,val status:Int,val bytes:Long,
                     val total:Long,val reason:Int,val localUri:String?)
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,0)
    @Synchronized internal fun read(c:Context):List<Tracked> = runCatching{
        val a=JSONArray(prefs(c).getString(KEY,"[]"))
        (0 until a.length()).mapNotNull{i->
            val o=a.optJSONObject(i)?:return@mapNotNull null
            Tracked(o.optLong("id"),o.optString("filename"),o.optString("folder"),
                o.optString("host"),o.optLong("created"),o.optBoolean("requires_publication"),
                o.optLong("recovered_zero_since"))
        }.filter{it.id>0}
    }.getOrDefault(emptyList())
    @Synchronized fun record(c:Context,id:Long,filename:String,folder:String,url:String,
                             requiresPublication:Boolean=false){
        if(id<=0)return
        val host=runCatching{Uri.parse(url).host.orEmpty()}.getOrDefault("")
        val saved=read(c).filter{it.id!=id}.toMutableList()
        saved.add(0,Tracked(id,filename.take(180),folder.take(64),host.take(80),
            System.currentTimeMillis(),requiresPublication))
        // A presentation window is not a retention policy. Pending and
        // failed jobs must remain available until their actual resolution.
        write(c,saved)
    }
    @Synchronized fun forget(c:Context,id:Long){
        write(c,read(c).filter{it.id!=id})
    }
    private fun write(c:Context,jobs:List<Tracked>){
        val arr=JSONArray()
        for(job in jobs)arr.put(JSONObject().apply{
            put("id",job.id);put("filename",job.filename)
            put("folder",job.folder);put("host",job.sourceHost)
            put("created",job.created);put("requires_publication",job.requiresPublication)
            if(job.recoveredZeroSince>0L)put("recovered_zero_since",job.recoveredZeroSince)
        })
        check(prefs(c).edit().putString(KEY,arr.toString()).commit()){"Transfer record could not be saved"}
    }
    /** Recover older tracked jobs whose encrypted retry record survived the
     * historical 500-row presentation truncation. No download is started. */
    @Synchronized internal fun recoverRetained(c:Context,requests:List<DirectRetryVault.Request>){
        val saved=read(c)
        val known=saved.mapTo(hashSetOf()){it.id}
        val recovered=requests.filter{it.id !in known&&
            OriginalReceiptState.get(c,it.id) !in setOf("DISMISSED","STAGED","VERIFIED")
        }.map{record->
            Tracked(record.id,record.name,record.folder,
                runCatching{Uri.parse(record.url).host.orEmpty()}.getOrDefault(""),
                0L,record.staged)
        }
        if(recovered.isNotEmpty())write(c,(saved+recovered).distinctBy{it.id})
    }
    /** Only actual cursor rows count; synthetic pending/missing UI rows
     * are added later. Commit changes once per query without overwriting a
     * tracker row that another attempt changed while Android was read. */
    @Synchronized internal fun observeRecoveredZeros(c:Context,saved:List<Tracked>,
                            observed:Map<Long,State>,now:Long):Map<Long,Tracked>{
        val changes=hashMapOf<Long,Pair<Tracked,Long>>()
        for(job in saved){
            if(job.created!=0L)continue
            val sample=observed[job.id]?.takeIf{it.job==job}
            val active=sample?.status==DownloadManager.STATUS_PENDING||sample?.status==DownloadManager.STATUS_RUNNING
            val since=DirectTransferStallPolicy.recoveredZeroSince(active,sample?.bytes?:-1L,
                job.recoveredZeroSince,now)
            if(since!=job.recoveredZeroSince)changes[job.id]=job to since
        }
        if(changes.isEmpty())return emptyMap()
        val accepted=hashMapOf<Long,Tracked>()
        val current=read(c).map{job->
            val update=changes[job.id]
            if(update!=null&&update.first==job)job.copy(recoveredZeroSince=update.second).also{accepted[job.id]=it}
            else job
        }
        if(accepted.isNotEmpty())write(c,current)
        return accepted
    }

    private fun visibleJobs(c:Context)=read(c).filter{
        OriginalReceiptState.get(c,it.id) !in setOf("DISMISSED","STAGED")
    }
    fun states(c:Context,limit:Int=50):List<State> =
        queryStates(c){visibleJobs(c).take(limit.coerceAtLeast(1))}
    internal fun allStates(c:Context):List<State> = queryStates(c){visibleJobs(c)}
    internal fun state(c:Context,id:Long):State?=
        queryStates(c){visibleJobs(c).filter{it.id==id}}.firstOrNull()
    internal fun observedState(c:Context,id:Long):State?=
        queryStates(c,fillMissing=false){visibleJobs(c).filter{it.id==id}}.firstOrNull()
    // Select the current tracker snapshot under the same lock as its OS
    // sample so a later progress read cannot leave an older zero sample.
    private fun queryStates(c:Context,fillMissing:Boolean=true,selection:()->List<Tracked>):List<State> = synchronized(observationLock){
        val saved=selection()
        if(saved.isEmpty())return@synchronized emptyList()
        val manager=c.getSystemService(DownloadManager::class.java)
        val byId=HashMap<Long,State>()
        try{
        for(batch in saved.chunked(200)){
        val query=DownloadManager.Query().setFilterById(*batch.map{it.id}.toLongArray())
        val response=manager.query(query)
            ?:throw java.io.IOException("Android download records are temporarily unavailable")
        response.use{cursor->
            fun long(name:String,absent:Long=0L):Long{
                val i=cursor.getColumnIndex(name)
                return if(i>=0&&!cursor.isNull(i))cursor.getLong(i) else absent
            }
            fun str(name:String):String?{
                val i=cursor.getColumnIndex(name)
                return if(i>=0&&!cursor.isNull(i))cursor.getString(i) else null
            }
            val lookup=batch.associateBy{it.id}
            while(cursor.moveToNext()){
                val id=long(DownloadManager.COLUMN_ID)
                val job=lookup[id]?:continue
                byId[id]=State(job,long(DownloadManager.COLUMN_STATUS).toInt(),
                    long(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,-1L),
                    long(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
                    long(DownloadManager.COLUMN_REASON).toInt(),
                    str(DownloadManager.COLUMN_LOCAL_URI))
            }
        }
        }
        }catch(failure:Exception){
            // A failed observation is not missing-file evidence, but it
            // cannot extend a recovered zero-progress clock.
            runCatching{observeRecoveredZeros(c,saved,emptyMap(),System.currentTimeMillis())}
                .exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
        // The OS request was deliberately stopped after a verified
        // zero-byte timeout. Keep the original in the native Downloads list,
        // as a FAILED row rather than an invisible, forever-queued entry.
        // Its encrypted metadata and dedup claim survive for manual retry.
        val now=System.currentTimeMillis()
        val observed=observeRecoveredZeros(c,saved,byId,now)
        saved.mapNotNull{job->
            byId[job.id]?.let{state->observed[job.id]?.let{state.copy(job=it)}?:state} ?: if(!fillMissing)null else run {
                val previous=OriginalReceiptState.get(c,job.id)
                // Preserve verified receipts even if Android purges its
                // DownloadManager record. Saved files appear in native Files.
                if(previous in setOf("VERIFIED","STAGED","DISMISSED"))return@mapNotNull null
                // The system provider may need a moment to expose a newly
                // enqueued request. After that, an absent OS row must remain
                // visible and manually recoverable, not vanish from Downloads.
                val newlyEnqueued=job.created>0L && now>=job.created &&
                    now-job.created<60_000L
                if(newlyEnqueued && previous!="STALLED" && previous!="MISSING" &&
                    !DirectRetryPolicy.retainsReceivedOriginal(previous))
                    State(job,DownloadManager.STATUS_PENDING,0L,-1L,0,null)
                else {
                    OriginalReceiptState.markMissing(c,job.id,previous)
                    State(job,DownloadManager.STATUS_FAILED,0L,-1L,
                        DownloadManager.ERROR_UNKNOWN,null)
                }
            }
        }
    }
    fun render(a:Activity,body:LinearLayout){
        val data=states(a,35)
        if(data.isEmpty())return
        val ui=NocturneDesign
        body.addView(ui.text(a,"Direct downloads",18f,ui.white,true),ui.lp(a,18))
        val active=data.count{it.status==DownloadManager.STATUS_RUNNING ||
            it.status==DownloadManager.STATUS_PENDING}
        body.addView(ui.text(a,active.toString()+" active · "+data.size+
            " recent · Books / Assets / Originals",12f,ui.secondary),ui.lp(a,4))
        for(item in data.take(20)){
            val card=ui.card(a,12)
            card.addView(ui.text(a,item.job.filename,14f,ui.white,true))
            val progress=if(item.total>0)
                " · "+(100L*item.bytes/item.total).toInt().coerceIn(0,100)+"%"
                else ""
            val receipt=OriginalReceiptState.get(a,item.job.id)
            val retainedOriginal=DirectRetryPolicy.retainsReceivedOriginal(receipt)
            val label=if(retainedOriginal){
                if(receipt=="READ_RETRY")"Android file unavailable · retry verification"
                else "Original received and verified · retry saving"
            }else when(item.status){
                DownloadManager.STATUS_SUCCESSFUL->when{
                    receipt=="INVALID"->"Invalid file · check source and retry"
                    item.job.requiresPublication->"Original received · awaiting TeraBox publication"
                    receipt=="VERIFIED"->"Saved original"
                    else->"Transfer finished · verifying original"
                }
                DownloadManager.STATUS_RUNNING->"Downloading"+progress
                DownloadManager.STATUS_PENDING->"Queued"
                DownloadManager.STATUS_PAUSED->"Paused"+progress
                DownloadManager.STATUS_FAILED->when(receipt){
                    "NEEDS_GALLERY"->"Old standalone JPEG blocked · "+
                        "select its original album in Cosplay"
                    "MISSING"->"Android transfer record missing · manual retry"
                    else->"Failed · system reason "+item.reason
                }
                else->"Waiting"
            }
            card.addView(ui.text(a,item.job.folder+" · "+item.job.sourceHost+
                " · "+label,12f,if(item.status==DownloadManager.STATUS_FAILED ||
                    receipt=="INVALID") ui.danger else ui.secondary),ui.lp(a,5))
            // The encrypted retry vault already retains the original URL,
            // referer and dedup claim. Expose its real recovery operation in
            // Downloads instead of leaving failed/stalled rows as dead ends.
            if(receipt!="NEEDS_GALLERY" &&
                (retainedOriginal||item.status==DownloadManager.STATUS_FAILED ||
                 (item.status==DownloadManager.STATUS_SUCCESSFUL &&
                    receipt in setOf("INVALID","CLEANUP_RETRY")))) {
                card.addView(ui.action(a,if(retainedOriginal)"RECHECK ORIGINAL" else "RETRY DOWNLOAD",false){
                    val scheduled=DirectDownloadRetry.retryNow(a,item.job.id,localOnly=retainedOriginal)
                    Toast.makeText(a,if(scheduled)
                        "Retry requested · original will be rechecked"
                    else "Retry unavailable · check account or source access",
                        Toast.LENGTH_LONG).show()
                },ui.lp(a,7))
            }
            if(item.status==DownloadManager.STATUS_PENDING ||
                item.status==DownloadManager.STATUS_RUNNING ||
                item.status==DownloadManager.STATUS_PAUSED) {
                card.addView(ui.action(a,"CANCEL DOWNLOAD",false){
                    val stopped=DirectDownloadRetry.cancel(a,item.job.id)
                    Toast.makeText(a,if(stopped)
                        "Transfer cancelled · you can add this source again"
                    else "Transfer already changed · refresh Downloads",
                        Toast.LENGTH_LONG).show()
                    if(stopped){
                        // Invalidate the visible row immediately; the next
                        // Downloads render will query Android DownloadManager.
                        card.visibility=android.view.View.GONE
                    }
                },ui.lp(a,7))
            }
            if(item.status==DownloadManager.STATUS_SUCCESSFUL && !item.job.requiresPublication){
                card.addView(ui.action(a,"OPEN FILE",false){
                    val manager=a.getSystemService(DownloadManager::class.java)
                    val checked=OriginalFileReceipt.verify(
                        a,manager,item.job.id,item.job.filename,item.total)
                    OriginalReceiptState.set(a,item.job.id,
                        if(checked.valid)"VERIFIED" else if(checked.retryRead)"READ_RETRY" else "INVALID")
                    val file=if(checked.valid)
                        manager.getUriForDownloadedFile(item.job.id) else null
                    if(file==null)Toast.makeText(a,
                        if(checked.valid)"Downloaded file is unavailable"
                        else "Original rejected: "+checked.reason,
                        Toast.LENGTH_LONG).show()
                    else runCatching{
                        a.startActivity(Intent(Intent.ACTION_VIEW).apply{
                            setDataAndType(file,a.contentResolver.getType(file)?:"*/*")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        })
                    }.onFailure{
                        Toast.makeText(a,"No suitable file viewer installed",
                            Toast.LENGTH_LONG).show()
                    }
                },ui.lp(a,7))
            }
            body.addView(card,ui.lp(a,7))
        }
    }
}
