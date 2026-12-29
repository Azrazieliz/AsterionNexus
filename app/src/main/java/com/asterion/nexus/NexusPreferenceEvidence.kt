package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.CorePreferenceEvidence
import com.ailm.android.runtime.StandaloneRuntime
import java.security.MessageDigest
import android.os.CancellationSignal
import android.os.PowerManager
import android.util.Log
import com.azrael.pixivdumpsync.AsterionContentSuggestions

/** Durable owner-event ingress. The outbox records the act of rating, not
 * ownership, external favourites, technical analysis, or previous predictions. */
internal object NexusPreferenceEvidence {
    private val digest=Regex("[0-9a-f]{64}")
    private val gate=Any()
    private fun hash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun facet(role:String,key:String,value:String)=NexusPersonalUnderstanding.Facet(role,key,value)
    private fun mimeDomain(mime:String?):String?=when{
        mime==null->null
        mime=="application/vnd.asterion"||mime.contains("asterion")->null
        mime.startsWith("image/")->"Artworks"
        mime.startsWith("audio/")->"Audio"
        mime=="application/epub+zip"||mime.startsWith("application/vnd.comicbook")->"Books"
        mime.startsWith("model/")->"3D Assets"
        // Generic video, ZIP and binary formats cannot establish acquisition
        // domain from their MIME alone. Preserve the judgement, not a guess.
        else->null
    }
    private fun descriptor(c:Context,sha:String,source:CorePreferenceEvidence.Work?=null):NexusPersonalUnderstanding.Work{
        val core=source?:StandaloneRuntime.retainedPreferenceWork(c,sha)
        val identity="sha:$sha"
        val contexts=NexusDownloadV11Store(c).use{it.workContextsForDigest(sha)}
        val selected=contexts.groupBy{it.module}.entries.singleOrNull()
        val facts=selected?.value.orEmpty().flatMap{NexusDownloadV11Preference.facets(it.metadata)+it.title.takeIf(String::isNotBlank)?.let{title->facet("observed","title",title)}.let{listOfNotNull(it)}}
        val domain=when(core?.category){"artwork"->"Artworks";"cosplay"->"Cosplays";else->null} ?: selected?.key ?: if(core!=null)"Artworks" else NexusRegistry(c).retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("SELECT mime FROM originals WHERE sha256=? UNION SELECT mime FROM device_content_proofs WHERE sha256=?",
                arrayOf(sha,sha)).use{r->buildSet{while(r.moveToNext())mimeDomain(r.getString(0))?.let(::add)}.singleOrNull()}
        } ?: "Library"
        val cohort=selected?.value.orEmpty().mapNotNull{it.cohort}.distinct().singleOrNull()?:identity
        // Canonical Core observations take priority over an obsolete publisher
        // identity, but source-provided creator/genre facts remain separate.
        val inherited=if(core?.identitiesReviewed==true)
            facts.filterNot{it.key=="character"||it.key=="series"} else facts
        return NexusPersonalUnderstanding.Work(domain,identity,cohort,
            (inherited+core?.facets.orEmpty().map{facet(it.role,it.key,it.value)}).distinct())
    }
    fun verifiedLibraryDescriptor(c:Context,sha:String):NexusPersonalUnderstanding.Work?{
        if(!digest.matches(sha))return null
        val registered=NexusRegistry(c).retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("""SELECT 1 FROM originals WHERE sha256=?
                UNION SELECT 1 FROM device_content_proofs WHERE sha256=? LIMIT 1""",arrayOf(sha,sha)).use{it.moveToFirst()}
        }
        if(!registered&&NexusDownloadV11Store(c).use{it.workContextsForDigest(sha).isEmpty()})return null
        return descriptor(c,sha)
    }
    fun markLibraryChanged(c:Context,sha:String){
        runCatching{NexusLibraryPreferenceProjection.mark(c,sha);nudge(c)}
    }
    private fun authorityWork(sha:String)=NexusPersonalUnderstanding.Work("Library","sha:$sha")
    private fun record(c:Context,sha:String,score:Int?,time:Long,dimension:String?=null,actual:NexusPersonalUnderstanding.Work?=null){
        require(digest.matches(sha)&&time>=0)
        // The immutable owner event must replay identically even if a newer
        // recognition correction changed its descriptors while the process
        // was offline. Facts are revised separately.
        val work=authorityWork(sha)
        val id="${if(time==0L)"legacy-owner-rating" else "owner-rating"}:$sha:$time:${dimension.orEmpty()}:${score?:-1}"
        if(dimension==null){
            if(time>0)NexusPreferencePredictionJournal.feedback(c,actual?:descriptor(c,sha),score,id,time)
            NexusPersonalUnderstanding.recordRating(c,work,score,id,time)
        }else NexusPersonalUnderstanding.recordFeatureRating(c,work,facet("owner-quality-dimension",dimension,dimension),score,id,time)
    }
    private fun correction(c:Context,work:NexusPersonalUnderstanding.Work,id:String,time:Long){
        NexusPersonalUnderstanding.correctDescriptor(c,work,id,time)
    }
    fun suggestion(c:Context,sha:String):String{
        if(!digest.matches(sha))return "Suggested rating: unknown"
        val work=descriptor(c,sha)
        val estimate=NexusLibraryPreferenceProjection.estimate(c,work)?:return "Suggested rating: unknown"
        NexusPreferencePredictionJournal.remember(c,work,estimate)
        return "Suggested personal rating: ${estimate.rating}/100 · ${estimate.support} independent examples · ${(estimate.confidence*100).toInt()}% confidence"
    }
    @JvmStatic fun nudge(c:Context){if(c.applicationContext is android.app.Application)runCatching{NexusInitiativeWorker.nudge(c,"evidence")}}
    fun install(context:Context){
        val c=context.applicationContext
        CorePreferenceEvidence.port=object:CorePreferenceEvidence.Port{
            override fun prediction(work:CorePreferenceEvidence.Work):CorePreferenceEvidence.Prediction?{
                val actual=descriptor(c,work.sha,work)
                val estimate=NexusPersonalUnderstanding.predict(c,actual)?:return null
                NexusPreferencePredictionJournal.remember(c,actual,estimate)
                return CorePreferenceEvidence.Prediction(estimate.rating,estimate.confidence,estimate.support,estimate.revision)
            }
            override fun projection(work:CorePreferenceEvidence.Work):CorePreferenceEvidence.Projection{
                val actual=descriptor(c,work.sha,work)
                val prediction=NexusPersonalUnderstanding.predict(c,actual)?.let{
                    CorePreferenceEvidence.Prediction(it.rating,it.confidence,it.support,it.revision)
                }
                return CorePreferenceEvidence.Projection(actual.domain.lowercase(java.util.Locale.ROOT),
                    NexusPersonalUnderstanding.dependencyTerms(c,actual),prediction)
            }
            override fun changed(domain:String,since:Long,after:String,limit:Int)=
                NexusPersonalUnderstanding.changedDependencies(c,domain,since,after,limit)
            override fun revision()=NexusPersonalUnderstanding.revision(c)
            override fun nudge()=NexusPreferenceEvidence.nudge(c)
            override fun record(event:CorePreferenceEvidence.OwnerEvent)=NexusPreferenceEvidence.record(c,event.work.sha,event.score,event.time,event.dimension,descriptor(c,event.work.sha))
            override fun correct(work:CorePreferenceEvidence.Work,revision:Long,observedAt:Long){
                val actual=descriptor(c,work.sha,work)
                correction(c,actual,"core-descriptor:${work.sha}:$revision:$observedAt:${hash(actual.toString())}",observedAt)
            }
        }
    }
    /** One bounded transaction-backed Library batch. No originals are opened. */
    private fun registrySlice(c:Context,stop:()->Boolean):Boolean {
        var progress=false
        NexusRegistry(c).retainedResultIndex().use{helper->
            val db=helper.writableDatabase
            data class Event(val id:Long,val sha:String,val score:Int,val time:Long)
            val events=db.rawQuery("SELECT id,sha256,score,observed_at FROM preference_owner_events WHERE retry_after<=? ORDER BY id LIMIT 48",arrayOf(System.currentTimeMillis().toString())).use{r->
                buildList{while(r.moveToNext())add(Event(r.getLong(0),r.getString(1),r.getInt(2),r.getLong(3)))}
            }
            for(e in events){
                if(stop())return progress
                try {
                val work=descriptor(c,e.sha)
                record(c,e.sha,e.score.takeIf{it>=0},e.time,actual=work)
                if(work.domain!="Library")correction(c,work,"registry-descriptor:${e.sha}:${e.time}:${hash(work.toString())}",e.time)
                if(work.domain=="Books"&&e.score>=0)NexusLiteraryStudy.request(c,e.sha)
                if(work.domain=="Audio"){
                    if(e.score>=0)queueAcoustic(db,e.sha,e.time)
                    else db.delete("preference_acoustic_pending","sha=? AND observed_at<=?",arrayOf(e.sha,e.time.toString()))
                }
                if(work.domain=="Library"&&e.score>=0){
                    db.execSQL("INSERT OR IGNORE INTO preference_unresolved_ratings(sha256,score,observed_at,retry_after) VALUES(?,?,?,?)",
                        arrayOf(e.sha,e.score,e.time,System.currentTimeMillis()+3600000))
                    db.execSQL("UPDATE preference_unresolved_ratings SET score=?,observed_at=? WHERE sha256=? AND observed_at<=?",
                        arrayOf(e.score,e.time,e.sha,e.time))
                }else db.delete("preference_unresolved_ratings","sha256=? AND observed_at<=?",arrayOf(e.sha,e.time.toString()))
                db.delete("preference_owner_events","id=?",arrayOf(e.id.toString()))
                progress=true
                }catch(error:Exception){
                    Log.w("NexusPreferenceEvidence","Owner event retained for retry",error)
                    db.execSQL("UPDATE preference_owner_events SET retry_after=? WHERE id=?",arrayOf(System.currentTimeMillis()+60000,e.id))
                }
            }
            if(stop())return progress
            data class Deferred(val sha:String,val time:Long,val retry:Long)
            val now=System.currentTimeMillis()
            val delayed=db.rawQuery("SELECT sha256,observed_at,retry_after FROM preference_unresolved_ratings WHERE retry_after<=? ORDER BY retry_after LIMIT 24",
                arrayOf(now.toString())).use{r->buildList{while(r.moveToNext())add(Deferred(r.getString(0),r.getLong(1),r.getLong(2)))}}
            for(e in delayed){
                if(stop())return progress
                val work=descriptor(c,e.sha)
                if(work.domain!="Library"){
                    correction(c,work,"registry-late-descriptor:${e.sha}:${e.retry}:${hash(work.toString())}",now)
                    if(work.domain=="Books")NexusLiteraryStudy.request(c,e.sha)
                    if(work.domain=="Audio")queueAcoustic(db,e.sha,e.time)
                    db.delete("preference_unresolved_ratings","sha256=? AND observed_at=?",arrayOf(e.sha,e.time.toString()))
                    progress=true
                }else db.execSQL("UPDATE preference_unresolved_ratings SET retry_after=? WHERE sha256=? AND observed_at=?",
                    arrayOf(now+3600000,e.sha,e.time))
            }
            if(stop())return progress
            data class Historical(val sha:String,val score:Int,val time:Long,val inherited:Boolean)
            val cursor=db.rawQuery("SELECT cursor FROM preference_rating_ingress_state WHERE name='history'",null).use{r->if(r.moveToFirst())r.getString(0) else ""}
            if(cursor=="DONE")return progress
            val rows=db.rawQuery("""SELECT r.sha256,r.score,r.updated_at,
                (EXISTS(SELECT 1 FROM content_relations x WHERE x.output_sha=r.sha256 AND x.kind IN ('book_append_supersedes','media_edition_supersedes')) OR EXISTS(SELECT 1 FROM preference_nonmedia_ratings n WHERE n.sha256=r.sha256))
                FROM file_ratings r WHERE r.sha256>? ORDER BY r.sha256 LIMIT 128""",arrayOf(cursor)).use{r->
                buildList{while(r.moveToNext())add(Historical(r.getString(0),r.getInt(1),r.getLong(2),r.getInt(3)==1))}
            }
            db.beginTransactionNonExclusive()
            try {
                for(e in rows)if(!e.inherited&&e.time>0)
                    db.execSQL("INSERT OR IGNORE INTO preference_owner_events(sha256,score,observed_at) VALUES(?,?,?)",
                        arrayOf(e.sha,e.score,e.time))
                db.execSQL("INSERT OR REPLACE INTO preference_rating_ingress_state(name,cursor) VALUES('history',?)",
                    arrayOf(rows.lastOrNull()?.sha?:"DONE"))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        return true
    }
    private fun queueAcoustic(db:android.database.sqlite.SQLiteDatabase,sha:String,observedAt:Long){
        db.execSQL("INSERT OR IGNORE INTO preference_acoustic_pending(sha,observed_at) VALUES(?,?)",arrayOf(sha,observedAt))
        db.execSQL("UPDATE preference_acoustic_pending SET observed_at=?,retry_after=0 WHERE sha=? AND observed_at<=?",
            arrayOf(observedAt,sha,observedAt))
    }
    private fun idle(c:Context)=((c.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive==false)
    /** Audio decode is not an interactive evidence task. One existing local
     * source at a time, never fetch a missing original, and cancel immediately
     * when foreground use resumes or the autonomous worker is stopped. */
    private fun idleWork(c:Context,stop:()->Boolean,run:(CancellationSignal)->Boolean):Boolean {
        if(stop()||!idle(c))return false
        val signal=CancellationSignal()
        val watch=Thread({
            try{while(!Thread.currentThread().isInterrupted&&!signal.isCanceled){
                if(stop()||!idle(c)){signal.cancel();break}
                Thread.sleep(250)
            }}catch(_:InterruptedException){}
        },"nexus-preference-idle-read").apply{isDaemon=true;start()}
        return try{run(signal)}finally{watch.interrupt()}
    }
    private fun advanceAcoustic(c:Context,stop:()->Boolean):Boolean=idleWork(c,stop){signal->
        NexusRegistry(c).retainedResultIndex().use{h->
            val db=h.writableDatabase
            val row=db.rawQuery("SELECT sha,observed_at FROM preference_acoustic_pending WHERE retry_after<=? ORDER BY observed_at LIMIT 1",
                arrayOf(System.currentTimeMillis().toString())).use{r->if(r.moveToFirst())r.getString(0) to r.getLong(1) else null}
                ?:return@idleWork false
            val (sha,time)=row
            val rating=NexusPersonalUnderstanding.ownerRating(c,NexusPersonalUnderstanding.Work("Audio","sha:$sha"))
            if(rating==null||NexusPersonalAcousticPreference.observeLocal(c,sha,signal)){
                db.delete("preference_acoustic_pending","sha=? AND observed_at=?",arrayOf(sha,time.toString()))
                true
            }else{
                db.execSQL("UPDATE preference_acoustic_pending SET retry_after=? WHERE sha=? AND observed_at=?",
                    arrayOf(System.currentTimeMillis()+86400000,sha,time))
                false
            }
        }
    }

    /** Used by ordinary autonomous evidence recovery. Independent sources
     * make progress even if one database or native representation is unavailable. */
    fun runSlice(c:Context,stop:()->Boolean):Boolean=synchronized(gate){
        if(stop())return@synchronized false
        var progressed=false
        if(CorePreferenceEvidence.port==null)install(c)
        progressed=runCatching{registrySlice(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Library evidence recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusLibraryPreferenceProjection.advance(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Library suggestion projection deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{AsterionContentSuggestions.advancePreferenceEvidence(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Explicit suggestion feedback deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{StandaloneRuntime.runCorePreferenceEvidence(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Core evidence recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusE08PersonalBridge.advance(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","E08 representation recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusArtworkPreference.syncPersonal(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Artwork representation recovery deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{advanceAcoustic(c,stop)}.onFailure{Log.w("NexusPreferenceEvidence","Acoustic observation deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{idleWork(c,stop){NexusLiteraryStudy.advance(c,it)}}.onFailure{Log.w("NexusPreferenceEvidence","Literary study deferred",it)}.getOrDefault(false)||progressed
        if(!stop())progressed=runCatching{NexusPersonalUnderstanding.materializePending(c,8)}.onFailure{Log.w("NexusPreferenceEvidence","Preference Knowledge projection deferred",it)}.getOrDefault(false)||progressed
        progressed
    }
}
