package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal

/** Exact new teaching evidence can wake an already owner-enabled local
 * Creator campaign. No library scan, repeated old lesson, external model
 * or permission to rewrite Knowledge is implied by this queue. */
internal object NexusCreatorAutoStudy {
    private val p=NexusCorpusProtocol
    private data class Entry(val sha:String,val namespace:String,val revision:String,val profile:String,val family:String?,val term:String?)
    private class Queue(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-creator-new-verified-study.db",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE evidence(sha TEXT PRIMARY KEY, namespace TEXT NOT NULL, revision TEXT NOT NULL, profile TEXT NOT NULL, offered INTEGER NOT NULL, attempted INTEGER NOT NULL DEFAULT 0, family TEXT, term TEXT)")
            db.execSQL("CREATE INDEX evidence_pending ON evidence(attempted,offered,sha)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2)
            db.execSQL("ALTER TABLE evidence ADD COLUMN family TEXT")
            db.execSQL("ALTER TABLE evidence ADD COLUMN term TEXT")
        }
        fun offer(pin:NexusPrivateReviewSource.Binding,source:String=pin.sha,family:String?=null,term:String?=null){
            writableDatabase.insertWithOnConflict("evidence",null,ContentValues().apply{
                put("sha",source);put("namespace",pin.namespace);put("revision",pin.revision);put("profile",pin.profile);put("offered",System.currentTimeMillis());put("family",family);put("term",term)
            },SQLiteDatabase.CONFLICT_IGNORE)
        }
        fun next():Entry?=readableDatabase.rawQuery(
            "SELECT sha,namespace,revision,profile,family,term FROM evidence WHERE attempted=0 ORDER BY offered,sha LIMIT 1",null
        ).use{r->if(r.moveToFirst())Entry(r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5))else null}
        fun attempted(sha:String){
            require(p.sha.matches(sha))
            writableDatabase.execSQL("UPDATE evidence SET attempted=1 WHERE sha=?",arrayOf(sha))
        }
    }
    /** Called only after the existing verifier has checked the exact source
     * and confirmed it provides an independently admissible native lesson. */
    fun offer(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal){
        if(pin.kind!="knowledge"||!p.sha.matches(pin.sha)||!NexusSelfTraining.creatorFutureAllowed(c))return
        if(!NexusCreatorLabFeedback.eligibleExactTeaching(c,pin,s))return
        s.throwIfCanceled()
        Queue(c).use{it.offer(pin)}
        wake(c,s)
    }
    fun offerTaxonomy(c:Context,pin:NexusPrivateReviewSource.Binding,family:String,term:String,s:CancellationSignal){
        if(pin.kind!="first"||pin.profile!="K07"||!NexusSelfTraining.creatorFutureAllowed(c))return
        val pair=NexusCreatorTaxonomyLessons.exact(c,pin,family,term,s)?:return
        val source=pair.getString("sourceSha256")
        if(NexusSelfTraining.creatorAlreadyStudied(c,source))return
        if(NexusCreatorTaxonomyLessons.heldout(c,s,pair)==null)return
        s.throwIfCanceled()
        Queue(c).use{it.offer(pin,source,family,term)}
        wake(c,s)
    }
    @Synchronized fun wake(c:Context,s:CancellationSignal){
        if(!NexusSelfTraining.creatorFutureAllowed(c))return
        val status=NexusSelfTraining.status(c,"E09")?:return
        Queue(c).use{queue->
            // Fresh isolated source courses remain pending until actually
            // attempted to completion. A deferred parent is not evidence
            // consumed. Preserve historical course accounting.
            if(!status.has("creatorAutoCourseFocus")||status.optString("phase")=="complete"&&!status.optBoolean("creatorAutoCourseDeferred"))
                status.optString("creatorAutoEvidenceSha").takeIf(p.sha::matches)?.let(queue::attempted)
            if(status.optString("phase")!="complete"){
                NexusSelfTraining.recoverCreatorAutomatic(c)
                return
            }
            while(true){
                s.throwIfCanceled()
                val row=queue.next()?:return
                if(NexusSelfTraining.creatorAlreadyStudied(c,row.sha)){queue.attempted(row.sha);continue}
                if(row.profile=="K07"){
                    val family=checkNotNull(row.family);val term=checkNotNull(row.term)
                    val catalog=NexusK07Transfer.catalogs(c,s).singleOrNull{it.optString("namespace")==row.namespace}
                    if(catalog==null){queue.attempted(row.sha);continue}
                    val pin=NexusFirstFiles.binding(catalog)
                    val current=NexusCreatorTaxonomyLessons.exact(c,pin,family,term,s)
                    if(current?.optString("sourceSha256")!=row.sha){queue.attempted(row.sha);continue}
                    if(!NexusSelfTraining.creatorFutureAllowed(c))return
                    NexusSelfTraining.startCreatorFromEvidence(c,pin,row.sha,family,term,s)
                    return
                }
                val current=NexusKnowledgeFiles.current(c,row.namespace)
                if(current==null){queue.attempted(row.sha);continue}
                val pin=NexusKnowledgeFiles.binding(current)
                if(pin.sha!=row.sha||pin.revision!=row.revision||pin.profile!=row.profile){queue.attempted(row.sha);continue}
                if(!NexusSelfTraining.creatorFutureAllowed(c))return
                NexusSelfTraining.startCreatorFromEvidence(c,pin,signal=s)
                return
            }
        }
    }
}
