package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/** Native living index watches are direct K07 operations, not queued E09
 * investigations. A watch scopes one selected writer and series; its approved
 * structured public source can be revisited without a new grant per entry. */
internal object NexusK07RosterWatch {
    private val p=NexusCorpusProtocol
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-k07-roster-watches-v1",Context.MODE_PRIVATE)
    private fun name(id:String)="nexus-k07-roster-watch:$id"
    private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
        .setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()
    @Synchronized fun rows(c:Context):List<JSONObject> = prefs(c).all.values.mapNotNull{raw->
        runCatching{JSONObject(raw as String)}.getOrNull()
    }.sortedBy{it.optString("series")}
    @Synchronized fun read(c:Context,id:String):JSONObject?=prefs(c).getString(id,null)?.let(::JSONObject)
    @Synchronized private fun save(c:Context,row:JSONObject){
        check(prefs(c).edit().putString(row.getString("id"),row.toString()).commit())
    }
    private fun autoPrefs(c:Context)=c.getSharedPreferences("nexus-k07-auto-roster-v1",Context.MODE_PRIVATE)
    private fun writerIdentity(c:Context):String?=NexusK07LivingIndex.retained(c)?.let{row->
        p.digest(JSONObject().put("namespace",row.getString("namespace")).put("baseline",row.getString("baseline")).put("grant",row.getString("grantHash")))
    }
    fun automatic(c:Context):Boolean=writerIdentity(c)?.let{autoPrefs(c).getBoolean(it,true)}==true
    fun automatic(c:Context,enable:Boolean,hours:Long){
        require(hours>=1)
        val writer=checkNotNull(writerIdentity(c)){"Connect the active K07 writer first"}
        check(autoPrefs(c).edit().putBoolean(writer,enable).putLong("$writer:hours",hours).commit())
    }
    /** A committed canonical series triggers an independently scheduled
     * lookup when the owner enabled this exact writer's public acquisition.
     * A private K01 declaration alone is never permission to disclose it.
     * Enrollment is durable before WorkManager scheduling, and never
     * restarts a deliberately paused series. */
    fun registered(c:Context,namespace:String,baseline:String,canonical:String,display:String?,source:String?){
        require(canonical.matches(Regex("SE[0-9]+(?:-[0-9]+)?")))
        val retained=NexusK07LivingIndex.retained(c)?:return
        if(retained.optString("namespace")!=namespace||retained.optString("baseline")!=baseline)return
        val writer=writerIdentity(c)?:return
        if(!autoPrefs(c).getBoolean(writer,true))return
        // A signed local-only K01 series never supplies a public lookup
        // target. The owner-entered Add series action already has its own
        // explicit durable watch; an exact public provider pin can enroll.
        if(source==null||!source.matches(Regex("Q[1-9][0-9]{0,19}")))return
        val hours=autoPrefs(c).getLong("$writer:hours",24)
        val name=display?.takeIf{it.isNotBlank()}?:canonical
        val row=synchronized(this){
            val existing=rows(c).firstOrNull{r->r.optString("writer")==writer&&
                (r.optString("canonicalSeries")==canonical||r.optString("series")==canonical||
                    (r.optString("canonicalSeries").isBlank()&&r.optString("sourceItem")==source))}
            // A shared translated display title does not identify a public
            // work. Only exact stable canonical scope or the same already
            // retained external work can suppress an interrupted enrollment.
            if(existing!=null){
                // Finish a previously interrupted explicit public watch
                // enrollment by the same exact external source; do not
                // enable a watch the owner deliberately paused.
                if(existing.optString("canonicalSeries").isBlank()&&existing.optString("sourceItem")==source)
                    save(c,existing.put("canonicalSeries",canonical))
                return
            }
            val id=p.digest("k07-living-canonical:$writer:$canonical")
            JSONObject().put("id",id).put("series",name).put("canonicalSeries",canonical)
                .put("locale","en").put("writer",writer).put("sourceItem",source.orEmpty())
                .put("hours",hours).put("enabled",true).put("state","scheduled").put("updated",System.currentTimeMillis())
                .also{save(c,it)}
        }
        schedule(c,row,false)
    }
    private fun intents(c:Context)=c.getSharedPreferences("nexus-k07-public-series-intents-v1",Context.MODE_PRIVATE)
    /** Persist only an already selected structured public work before a
     * signed add-series mutation. Local K01-derived names never enter this
     * journal. Process interruption can recover the exact committed source
     * via signed SE provenance, without doing another public name search. */
    fun stagePublicRegistration(c:Context,namespace:String,baseline:String,request:JSONObject){
        if(request.optString("operation")!="add-series")return
        val source=request.optJSONObject("source")?:return
        val work=source.optString("work");val sha=source.optString("responseSha256")
        if(source.optString("provider")!="wikidata"||!work.matches(Regex("Q[1-9][0-9]{0,19}"))||!p.sha.matches(sha))return
        val retained=NexusK07LivingIndex.retained(c)?:return
        if(retained.optString("namespace")!=namespace||retained.optString("baseline")!=baseline||!automatic(c))return
        val writer=writerIdentity(c)?:return
        val title=request.optString("name").takeIf{it.isNotBlank()}?:return
        // Explicit Add series already durably schedules a recurring watch
        // before any publication. Preserve that existing intent unchanged.
        if(rows(c).any{it.optString("writer")==writer&&
            (it.optString("sourceItem")==work||NexusK07Wikidata.normalized(it.optString("series"))==NexusK07Wikidata.normalized(title))})return
        val id=p.digest("k07-public-series-intent:$writer:$work:$sha:"+p.digest(title))
        val row=JSONObject().put("id",id).put("writer",writer).put("namespace",namespace).put("baseline",baseline)
            .put("name",title).put("work",work).put("response",sha)
        check(intents(c).edit().putString(id,row.toString()).commit())
        runCatching{scheduleIntent(c,id)}
    }
    private fun scheduleIntent(c:Context,id:String){
        val job=OneTimeWorkRequestBuilder<NexusK07RosterWatchWorker>().setInputData(workDataOf("registrationIntent" to id))
            .setConstraints(constraints()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("k07-public-series-intent:$id",ExistingWorkPolicy.KEEP,job)
    }
    fun reconcileIntent(c:Context,id:String,signal:CancellationSignal){
        require(p.sha.matches(id))
        val row=intents(c).getString(id,null)?.let(::JSONObject)?:return
        val writer=NexusK07LivingIndex.opening(c,signal)
        if(writer.identity!=row.getString("writer")||!automatic(c))return
        val entries=NexusK07LivingIndex.request(c,writer,JSONObject().put("operation","resolve-series").put("series",row.getString("name")),signal).getJSONArray("entries")
        val exact=entries.optJSONObject(0)?.takeIf{entries.length()==1&&it.optString("lifecycle")=="active"}?:return
        val proof=exact.optJSONObject("provenance")?.optJSONArray("evidence")?:return
        if(NexusK07Wikidata.signedWork(exact)!=row.getString("work")||
            (0 until proof.length()).none{proof.optString(it)=="sha256:"+row.getString("response")})return
        registered(c,row.getString("namespace"),row.getString("baseline"),exact.getString("canonicalId"),
            exact.getString("canonicalName"),row.getString("work"))
        check(intents(c).edit().remove(id).commit())
    }
    private fun schedule(c:Context,row:JSONObject,wait:Boolean){
        val id=row.getString("id")
        val request=PeriodicWorkRequestBuilder<NexusK07RosterWatchWorker>(row.getLong("hours"),TimeUnit.HOURS)
            .setInputData(workDataOf("watch" to id)).setConstraints(constraints()).build()
        val scheduled=WorkManager.getInstance(c).enqueueUniquePeriodicWork(name(id),ExistingPeriodicWorkPolicy.UPDATE,request)
        if(wait)scheduled.result.get(30,TimeUnit.SECONDS)
        runNow(c,id)
    }
    /** Resume only missing schedules, not every active check, on reconnect.
     * WorkManager's unique periodic key recovers committed enrollment after
     * process death between preference and scheduler writes. */
    fun recoverSchedules(c:Context){
        val writer=writerIdentity(c)?:return
        val manager=WorkManager.getInstance(c)
        for((id,raw) in intents(c).all){
            if(runCatching{JSONObject(raw as String).optString("writer")==writer}.getOrDefault(false))scheduleIntent(c,id)
        }
        for(row in rows(c).filter{it.optBoolean("enabled")&&it.optString("writer")==writer}){
            val id=row.getString("id")
            val jobs=manager.getWorkInfosForUniqueWork(name(id)).get(30,TimeUnit.SECONDS)
            if(jobs.none{!it.state.isFinished})schedule(c,row,false)
        }
    }
    fun start(c:Context,series:String,locale:String,hours:Long,sourceItem:String?=null):String{
        val selected=series.trim()
        require(hours>=1&&selected.isNotEmpty()&&selected.length<=2048)
        require(sourceItem.isNullOrBlank()||sourceItem.matches(Regex("Q[1-9][0-9]{0,19}")))
        val writer=NexusK07LivingIndex.opening(c,CancellationSignal())
        val resolved=NexusK07LivingIndex.request(c,writer,JSONObject().put("operation","resolve-series").put("series",selected),CancellationSignal()).getJSONArray("entries")
        val canonical=resolved.optJSONObject(0)?.takeIf{resolved.length()==1&&it.optString("lifecycle")!="retired"}
        val code=canonical?.optString("canonicalId").orEmpty()
        val row=synchronized(this){
            val old=rows(c).firstOrNull{it.optString("writer")==writer.identity&&
                ((code.isNotBlank()&&it.optString("canonicalSeries")==code)||
                    NexusK07Wikidata.normalized(it.optString("series"))==NexusK07Wikidata.normalized(selected))&&
                (sourceItem.isNullOrBlank()||it.optString("sourceItem").isBlank()||it.optString("sourceItem")==sourceItem)}
            val id=old?.getString("id")?:p.digest("k07-living:${writer.identity}:${code.ifBlank{NexusK07Wikidata.normalized(selected)}}:$locale:${sourceItem.orEmpty()}")
            val entry=old?:JSONObject().put("id",id).put("series",canonical?.optString("canonicalName")?.takeIf{it.isNotBlank()}?:selected)
                .put("locale",locale).put("writer",writer.identity).put("sourceItem",sourceItem.orEmpty())
            if(code.isNotBlank())entry.put("canonicalSeries",code)
            if(!sourceItem.isNullOrBlank())entry.put("sourceItem",sourceItem)
            entry.put("hours",hours).put("enabled",true).put("state","scheduled").put("updated",System.currentTimeMillis())
                .also{save(c,it)}
        }
        schedule(c,row,true)
        val id=row.getString("id")
        return id
    }
    // Older E09 research UI already supplies a setup ID. It is not consumed
    // or opened: the direct active K07 writer is sufficient.
    @Deprecated("Use the direct Identification watch")
    fun start(c:Context,setupId:String,series:String,locale:String,hours:Long):String=start(c,series,locale,hours)
    fun runNow(c:Context,id:String){
        require(p.sha.matches(id)&&read(c,id)?.optBoolean("enabled")==true)
        val work=OneTimeWorkRequestBuilder<NexusK07RosterWatchWorker>().setInputData(workDataOf("watch" to id))
            .setConstraints(constraints()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id)+":now",ExistingWorkPolicy.KEEP,work)
    }
    fun stop(c:Context,id:String){
        synchronized(this){read(c,id)?.let{save(c,it.put("enabled",false).put("state","paused"))}}
        val manager=WorkManager.getInstance(c);manager.cancelUniqueWork(name(id));manager.cancelUniqueWork(name(id)+":now")
    }
    @Synchronized fun state(c:Context,id:String,status:String,job:String?=null){
        val row=read(c,id)?:return
        // Legacy E09 receipts may arrive after an update: do not replace the
        // independent watch's state with a research job's outcome.
        if(!row.optBoolean("enabled")||(job!=null&&row.has("writer")))return
        row.put("state",status).put("updated",System.currentTimeMillis())
        if(job!=null)row.put("lastJob",job)
        save(c,row)
    }
    @Synchronized fun bind(c:Context,id:String,canonical:String,source:String){
        val row=read(c,id)?:return
        if(!row.optBoolean("enabled"))return
        val prior=row.optString("canonicalSeries");val work=row.optString("sourceItem")
        require((prior.isEmpty()||prior==canonical)&&(work.isEmpty()||work==source)){"Retained watch scope changed"}
        save(c,row.put("canonicalSeries",canonical).put("sourceItem",source))
    }
}
class NexusK07RosterWatchWorker(context:Context,parameters:WorkerParameters):Worker(context,parameters){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        inputData.getString("registrationIntent")?.let{id->
            return try{NexusK07RosterWatch.reconcileIntent(c,id,signal);Result.success()}
                catch(_:android.os.OperationCanceledException){Result.retry()}
                catch(_:Exception){Result.retry()}
        }
        val id=inputData.getString("watch")?:return Result.failure()
        val watch=NexusK07RosterWatch.read(c,id)?:return Result.success()
        if(!watch.optBoolean("enabled"))return Result.success()
        // Previous E09-specific watches do not silently acquire a new writer
        // scope. They can be restarted directly with the same series.
        if(!watch.has("writer")){
            NexusK07RosterWatch.state(c,id,"Restart this series in Identification to use its active K07 writer independently")
            return Result.success()
        }
        val lock=File(c.noBackupFilesDir.canonicalFile,"k07-roster-$id.lock")
        if(lock.canonicalFile!=lock||!NexusCorpusProtocol.sha.matches(id))return Result.failure()
        try{
            RandomAccessFile(lock,"rw").use{handle->
                val held=try{handle.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null}
                if(held==null)return Result.retry()
                held.use{
                    val opening=NexusK07LivingIndex.opening(c,signal)
                    require(opening.identity==watch.getString("writer")){"This watch belongs to the previous K07 writer"}
                    fun active(){
                        signal.throwIfCanceled()
                        require(!isStopped&&NexusK07RosterWatch.read(c,id)?.optBoolean("enabled")==true){"Watch paused"}
                    }
                    fun request(action:JSONObject):JSONObject{active();return NexusK07LivingIndex.request(c,opening,action,signal)}
                    val entered=watch.getString("series");val locale=watch.getString("locale")
                    val series=watch.optString("canonicalSeries").ifBlank{entered}
                    val answer=request(JSONObject().put("operation","resolve-series").put("series",series))
                    val candidates=answer.getJSONArray("entries")
                    if(candidates.length()>1){
                        NexusK07RosterWatch.state(c,id,"Series name is ambiguous; use its exact SE code")
                        return Result.success()
                    }
                    var canonical=candidates.optJSONObject(0)
                    if(canonical?.optString("lifecycle")=="retired"){
                        NexusK07RosterWatch.state(c,id,"Selected canonical series is retired")
                        return Result.success()
                    }
                    if(canonical==null&&(series.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))||watch.has("canonicalSeries"))){
                        NexusK07RosterWatch.state(c,id,"Selected canonical series is unavailable")
                        return Result.success()
                    }
                    val terms=linkedSetOf<String>()
                    terms.add(canonical?.optString("canonicalName")?.takeIf{it.isNotBlank()}?:entered)
                    canonical?.optJSONArray("aliases")?.let{a->for(i in 0 until a.length()){
                        val alias=a.opt(i);if(alias is String)terms.add(alias)else if(alias is JSONObject)terms.add(alias.optString("text"))
                    }}
                    NexusK07RosterWatch.state(c,id,"Looking up public series and roster")
                    val signedSource=canonical?.let(NexusK07Wikidata::signedWork).orEmpty()
                    val requestedSource=watch.optString("sourceItem")
                    if(signedSource.isNotEmpty()&&requestedSource.isNotEmpty()&&signedSource!=requestedSource){
                        NexusK07RosterWatch.state(c,id,"Watch source differs from signed series source")
                        return Result.success()
                    }
                    val work=NexusK07Wikidata.work(c,terms,locale,signedSource.ifBlank{requestedSource},signal)
                    active()
                    if(canonical==null){
                        request(JSONObject().put("operation","add-series").put("name",entered)
                            .put("aliases",JSONArray((listOf(work.name)+work.aliases).filter{it!=entered}.distinct()))
                            .put("source",work.evidence))
                        val registered=request(JSONObject().put("operation","resolve-series").put("series",entered)).getJSONArray("entries")
                        require(registered.length()==1&&registered.getJSONObject(0).optString("lifecycle")!="retired"){"New series registration needs review"}
                        canonical=registered.getJSONObject(0)
                    }
                    val code=checkNotNull(canonical).getString("canonicalId")
                    // Bind verified public Work identity/revision into the
                    // signed series itself, not merely this watch's prefs.
                    // New attributed labels can enrich the canonical alias
                    // index without replacing an owner-authored series name.
                    val refresh=request(JSONObject().put("operation","refresh-series-source")
                        .put("series",code).put("source",work.evidence)
                        .put("aliases",JSONArray(work.aliases)))
                    val sourceReceipt=refresh.optJSONObject("canonicalMaintenance")?:refresh
                    when(sourceReceipt.optString("state")){
                        "existing","updated","update"->Unit
                        "source-revision-stale"->{NexusK07RosterWatch.state(c,id,"Public work revision temporarily stale");return Result.retry()}
                        else->{NexusK07RosterWatch.state(c,id,"Selected public work conflicts with signed series; review source binding");return Result.success()}
                    }
                    NexusK07RosterWatch.bind(c,id,code,work.id)
                    NexusK07RosterLedger(c).use{ledger->
                        // Recover exact old source bindings from signed K07 once, including
                        // pre-index entries. This is a local paginated read, not a second crawler.
                        // A stale cursor aborts, and incomplete scans are retried.
                        if(!ledger.scanned(id,work.id)){
                            var cursor:JSONObject?=null
                            do{
                                val page=request(JSONObject().put("operation","roster-bindings-page")
                                    .put("work",work.id).put("cursor",cursor?:JSONObject.NULL))
                                val rows=page.getJSONArray("entries")
                                for(i in 0 until rows.length()){
                                    val row=rows.getJSONObject(i)
                                    val source=row.optJSONObject("sourceRecord")
                                    val keys=linkedSetOf<String>()
                                    if(source?.optString("provider")=="wikidata"&&source.optString("work")==work.id)
                                        keys.add(source.optString("character"))
                                    val evidence=row.optJSONArray("evidence")
                                    val prefix="wikidata-roster:${work.id}:"
                                    if(evidence!=null)for(j in 0 until evidence.length()){
                                        val key=evidence.optString(j)
                                        if(key.startsWith(prefix))keys.add(key.removePrefix(prefix))
                                    }
                                    for(external in keys.filter{it.matches(Regex("Q[1-9][0-9]{0,19}"))})
                                        ledger.observeBinding(id,work.id,external,row.getString("canonicalId"))
                                }
                                cursor=page.optJSONObject("next")
                                require(cursor!=null||page.optBoolean("complete")){"Incomplete signed roster recovery"}
                            }while(cursor!=null)
                            ledger.finishScan(id,work.id)
                        }
                        // The legacy full scan above remains one-time only.
                        // Every subsequent check uses the actual signed
                        // incoming exact-work prefix, not all Characters.
                        var reusePostings=false
                        var currentCursor:JSONObject?=null
                        var revision:String?=null
                        val prefix="wikidata-roster:${work.id}:"
                        do{
                            val page=request(JSONObject().put("operation","roster-postings-page")
                                .put("work",work.id).put("series",code).put("cursor",currentCursor?:JSONObject.NULL))
                            val current=page.getString("revision")
                            require(revision==null||revision==current){"Signed roster changed during its prefix scan"}
                            if(revision==null){
                                if(ledger.snapshotRevision(id,work.id)==current){revision=current;reusePostings=true;break}
                                ledger.beginPostings(id,work.id)
                            }
                            revision=current
                            val entries=page.getJSONArray("entries")
                            val staged=ArrayList<NexusK07RosterLedger.Posting>()
                            for(i in 0 until entries.length()){
                                val row=entries.getJSONObject(i)
                                val sources=row.getJSONArray("sourceBindings")
                                for(j in 0 until sources.length()){
                                    val source=sources.getString(j)
                                    require(source.startsWith(prefix))
                                    staged.add(NexusK07RosterLedger.Posting(source.removePrefix(prefix),row.getString("canonicalId"),row.getBoolean("admissible")))
                                }
                            }
                            ledger.stagePage(id,work.id,staged)
                            currentCursor=page.optJSONObject("next")
                            require(currentCursor!=null||page.optBoolean("complete")){"Incomplete signed roster prefix"}
                        }while(currentCursor!=null)
                        active()
                        if(!reusePostings)ledger.finishPostings(id,work.id,checkNotNull(revision))
                        for(batch in ledger.legacySeen(id,work.id).chunked(128)){
                            val checked=request(JSONObject().put("operation","roster-legacy-checks").put("work",work.id)
                                .put("series",code).put("canonicalIds",JSONArray(batch.map{it.canonical}.distinct())))
                            require(checked.getString("revision")==revision&&checked.optBoolean("complete")){"Signed roster changed during residual verification"}
                            val entries=checked.getJSONArray("entries")
                            val byIdentity=(0 until entries.length()).associate{entries.getJSONObject(it).getString("canonicalId") to entries.getJSONObject(it)}
                            val admitted=mutableListOf<Pair<String,String>>()
                            for(legacy in batch){
                                val row=byIdentity[legacy.canonical]
                                val bindings=row?.optJSONArray("sourceBindings")
                                if(row?.optBoolean("admissible")!=true||bindings==null||
                                    (0 until bindings.length()).none{bindings.getString(it)==prefix+legacy.external}){
                                    ledger.blockLegacy(id,work.id,legacy.external)
                                }else admitted.add(code to legacy.canonical)
                            }
                            NexusKnowledgeAutonomy.rosterRegistered(c,admitted)
                        }
                        // Previous installations already recorded many signed
                        // canonical roster rows. Queue their missing K01
                        // independently of visual Library recognition, once
                        // per exact committed roster snapshot and resumably.
                        val observedRevision=checkNotNull(revision)
                        while(true){
                            active()
                            val frontier=ledger.knowledgeFrontier(id,work.id,observedRevision)
                            if(frontier.complete)break
                            val page=ledger.knowledgePage(id,work.id,frontier,128)
                            NexusKnowledgeAutonomy.rosterRegistered(c,page.map{code to it})
                            ledger.knowledgeAdvance(id,work.id,frontier,page,128)
                        }
                        val roster=NexusK07Wikidata.roster(c,work,locale,signal,
                            blocked={external->ledger.blocked(id,work.id,external)}){external->
                            if(ledger.bindings(id,work.id,external).size>1)0L else ledger.seen(id,work.id,external)?.revision?:0L
                        }
                        var added=0;var known=roster.alreadyKnown;var ambiguous=roster.ambiguous+roster.unlabeled
                        for(batch in roster.members.chunked(32)){
                            active()
                            val actions=batch.map{member->JSONObject().put("operation","register-character").put("series",code)
                                .put("name",member.name).put("aliases",JSONArray(member.aliases)).put("source",member.source).apply{
                                    put("priorCandidates",JSONArray(ledger.bindings(id,work.id,member.id)))
                                }}
                            NexusK07Transfer.livingBatch(c,opening.file,opening.grant,opening.key,actions,signal){action,result->
                                val receipt=result.optJSONObject("canonicalMaintenance")?:result
                                val canonicalId=receipt.optString("canonicalId")
                                when(receipt.optString("state")){
                                    "added","existing","update"->{
                                        if(canonicalId.isBlank()){ambiguous++}
                                        else{
                                            ledger.remember(id,work.id,action.getJSONObject("source").getString("character"),canonicalId,action.getJSONObject("source").optLong("characterRevision"),
                                                indexed=receipt.optString("state")!="existing")
                                            if(receipt.optString("state")=="added")added++ else known++
                                        }
                                    }
                                    else->ambiguous++
                                }
                            }
                            NexusK07RosterWatch.state(c,id,"$added registered · $known known · $ambiguous unresolved")
                        }
                        val detail=if(roster.members.isEmpty()&&roster.alreadyKnown==0&&ambiguous==0)
                            "No structured roster found for this series; source coverage incomplete"
                            else "$added registered · $known known · $ambiguous unresolved"+if(!roster.reverseCoverageComplete)" · reverse-source coverage incomplete; next check will retry" else ""
                        NexusK07RosterWatch.state(c,id,detail)
                        // One downstream reconciliation per completed watch,
                        // including a resumed partial roster commit. Do not
                        // enqueue another K01 scan for each 32-row batch.
                        runCatching{NexusK07IntakeQueue.wake(c)}

                    }
                }
            }
            return Result.success()
        }catch(e:NexusK07Wikidata.Ambiguous){
            NexusK07RosterWatch.state(c,id,e.message.orEmpty());return Result.success()
        }catch(e:android.os.OperationCanceledException){return Result.retry()}
        catch(e:Exception){
            NexusK07RosterWatch.state(c,id,e.message?:"Direct roster update unavailable")
            return Result.retry()
        }
    }
}
