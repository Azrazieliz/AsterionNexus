package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import com.ailm.android.runtime.PersonalRating
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException
import java.util.Locale

/** Gallery-wide assessment discovery is independent of browsing, preview
 * generation, accepted recognition, and whether an exact original was ever
 * registered. Catalogue metadata is not personal evidence. A failed proof
 * remains pending, while a known SHA is projected without reading bytes again.
 */
internal object NexusUniversalGalleryAssessment {
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_gallery_assessment.sqlite",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE pending(scope TEXT NOT NULL,path TEXT NOT NULL,id INTEGER NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,
                checksum TEXT NOT NULL,name TEXT NOT NULL,mime TEXT NOT NULL,attempt INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0,
                waiting_revision INTEGER NOT NULL DEFAULT -1,note TEXT NOT NULL DEFAULT '',PRIMARY KEY(scope,path))""")
            db.execSQL("CREATE INDEX assessment_pending_due ON pending(scope,retry_at,waiting_revision,path)")
            supportSchema(db)
        }
        private fun supportSchema(db:SQLiteDatabase){db.execSQL("CREATE TABLE IF NOT EXISTS support_frontier(scope TEXT PRIMARY KEY,epoch INTEGER NOT NULL,stamp TEXT NOT NULL)")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            check(oldVersion==1&&newVersion==2){"Unknown Gallery assessment schema"}
            supportSchema(db)
            // Only reschedule assessment work, never reset an owner rating.
            db.execSQL("UPDATE pending SET waiting_revision=-1 WHERE waiting_revision>=0")
        }
    }
    private data class Frontier(val generation:Int,val revision:Long,val path:String)
    private data class Task(val scope:String,val path:String,val id:Long,val bytes:Long,val modified:Long,val checksum:String,val name:String,val mime:String,val attempt:Int)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Gallery assessment paused")}
    private fun exactProof(db:SQLiteDatabase,scope:String,id:Long,path:String,bytes:Long,md5:String):String? {
        if(id<=0||bytes<=0||!md5.matches(Regex("[a-f0-9]{32}")))return null
        return db.rawQuery("""SELECT r.sha256 FROM remote_locations r JOIN remote_content_proofs p ON
            p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5
            WHERE r.account=? AND r.fs_id=? AND r.path=? AND r.bytes=? AND r.remote_md5=?""",arrayOf(scope,id.toString(),path,bytes.toString(),md5)).use{
            if(it.moveToFirst())it.getString(0)else null}
    }
    /** The lightweight evidence lane captures bounded metadata pages even
     * when another source cannot be verified or the phone is interactive. */
    fun capture(c:Context,stop:()->Boolean):Boolean {
        var progress=false
        val accounts=FgTeraboxClient.accounts(c).filter{FgTeraboxClient.retainedScopeActive(c,it.scope)}.distinctBy{it.scope}
        Store(c).use{h->
            val db=h.writableDatabase
            for(account in accounts){
                active(stop)
                try{
                    val client=FgTeraboxClient.forScope(c,account.scope)
                    FgTeraboxSearchIndex(c,client,account.scope,null).use indexUse@{index->
                        val inventory=index.previewFrontier();if(inventory.generation<=0)return@indexUse
                        val prior=db.rawQuery("SELECT generation,revision,path FROM frontier WHERE scope=?",arrayOf(account.scope)).use{r->
                            if(r.moveToFirst())Frontier(r.getInt(0),r.getLong(1),r.getString(2))else null}
                        val cursor=prior?.takeIf{it.generation==inventory.generation}?:Frontier(inventory.generation,-1L,"")
                        val rows=index.galleryAssessmentMetadataPage(inventory.generation,cursor.revision,cursor.path,128)
                        if(rows.isEmpty())return@indexUse
                        val known=linkedMapOf<String,String>()
                        NexusRegistry(c).corpusReadDatabase().use{registry->
                            for(entry in rows){active(stop);val row=entry.media
                                if(!row.name.endsWith(".asterion",true))exactProof(registry,row.scope,row.objectId.toLongOrNull()?:0L,row.path,row.size,row.checksum.orEmpty())?.let{known[row.path]=it}}
                        }
                        // A crash between these two databases causes harmless
                        // re-enqueue, never acknowledgement before projection.
                        if(known.isNotEmpty())NexusRegistry(c).retainedResultIndex().use{r->
                            val registry=r.writableDatabase
                            registry.beginTransactionNonExclusive()
                            try{
                                for(sha in known.values.distinct())registry.execSQL("""INSERT OR IGNORE INTO preference_library_dirty(sha)
                                    SELECT ? WHERE NOT EXISTS(SELECT 1 FROM preference_library_candidates WHERE sha=?)""",arrayOf(sha,sha))
                                registry.setTransactionSuccessful()
                            }finally{registry.endTransaction()}
                        }
                        db.beginTransactionNonExclusive()
                        try{
                            for(entry in rows){active(stop);val row=entry.media
                                if(row.path in known||row.name.endsWith(".asterion",true)){db.delete("pending","scope=? AND path=?",arrayOf(row.scope,row.path));continue}
                                val id=row.objectId.toLongOrNull()?:0L
                                db.execSQL("""INSERT INTO pending(scope,path,id,bytes,modified,checksum,name,mime) VALUES(?,?,?,?,?,?,?,?)
                                    ON CONFLICT(scope,path) DO UPDATE SET id=excluded.id,bytes=excluded.bytes,modified=excluded.modified,
                                    checksum=excluded.checksum,name=excluded.name,mime=excluded.mime,attempt=0,retry_at=0,waiting_revision=-1,note=''
                                    WHERE pending.id<>excluded.id OR pending.bytes<>excluded.bytes OR pending.modified<>excluded.modified
                                    OR pending.checksum<>excluded.checksum OR pending.name<>excluded.name OR pending.mime<>excluded.mime""",
                                    arrayOf(row.scope,row.path,id,row.size,FgCloudRevision.canonicalMillis(row.modified),row.checksum.orEmpty(),row.name,FgTeraboxClient.mime(row.name)))
                            }
                            val edge=rows.last()
                            db.execSQL("INSERT OR REPLACE INTO frontier VALUES(?,?,?,?)",arrayOf(account.scope,inventory.generation,edge.revision,edge.media.path))
                            db.setTransactionSuccessful();progress=true
                        }finally{db.endTransaction()}
                    }
                }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
                catch(failure:Exception){if(stop()||Thread.currentThread().isInterrupted)throw failure
                    android.util.Log.w("NexusGalleryAssessment","Incremental metadata pending for account",failure)}
            }
        }
        return progress
    }
    private fun domain(c:Context,t:Task):String {
        val known=NexusDownloadV11Store(c).use{it.destinationDomains(t.scope,t.path)}.distinct().singleOrNull()
        return known?:when{
            t.mime.startsWith("image/")->"Artworks"
            t.mime.startsWith("audio/")->"Audio"
            t.mime=="application/epub+zip"||t.mime.startsWith("application/vnd.comicbook")->"Books"
            t.mime.startsWith("model/")->"3D Assets"
            else->"Library"
        }
    }
    private fun where(t:Task)=arrayOf(t.scope,t.path,t.id.toString(),t.bytes.toString(),t.modified.toString(),t.checksum)
    private const val EXACT="scope=? AND path=? AND id=? AND bytes=? AND modified=? AND checksum=?"
    private fun retry(db:SQLiteDatabase,t:Task,note:String){
        val delay=(60_000L shl t.attempt.coerceAtMost(10)).coerceAtMost(24*60*60_000L)
        db.execSQL("UPDATE pending SET attempt=attempt+1,retry_at=?,note=? WHERE $EXACT",arrayOf<Any>(System.currentTimeMillis()+delay,note,*where(t)))
    }
    /** Existing genuine labels can become applicable after descriptor or
     * destination correction, with no new rating event. Wake only on changes
     * to actual independent support and current route facts, not every
     * descriptor/prediction computation. The monotonic epoch is durable. */
    private fun supportEpoch(c:Context,db:SQLiteDatabase,scope:String,support:NexusPersonalUnderstanding.GalleryRatingSupport):Long {
        val routes=NexusDownloadV11Store(c).use{it.galleryDestinationRevision(scope)}
        val stamp=org.json.JSONArray(listOf(support.revision,org.json.JSONObject(support.exactCohorts.toSortedMap()),routes)).toString()
        val old=db.rawQuery("SELECT epoch,stamp FROM support_frontier WHERE scope=?",arrayOf(scope)).use{r->
            if(r.moveToFirst())r.getLong(0) to r.getString(1)else null}
        if(old?.second==stamp)return old.first
        val epoch=Math.addExact(old?.first?:0L,1L)
        db.execSQL("INSERT OR REPLACE INTO support_frontier(scope,epoch,stamp) VALUES(?,?,?)",arrayOf(scope,epoch,stamp))
        return epoch
    }
    /** The heavy byte-proof path runs only during ordinary idle evidence
     * work. One candidate cannot starve the catalogue or unrelated learning.
     * If there is no genuine support yet, defer by evidence revision rather
     * than rereading the owner's entire cloud collection speculatively. */
    fun advance(c:Context,signal:CancellationSignal,stop:()->Boolean):Boolean {
        active(stop);signal.throwIfCanceled()
        val accounts=FgTeraboxClient.accounts(c).filter{FgTeraboxClient.retainedScopeActive(c,it.scope)}.distinctBy{it.scope}
        val genuine=NexusPersonalUnderstanding.galleryRatingSupport(c)
        var progress=false
        Store(c).use{h->
            val db=h.writableDatabase
            for(account in accounts){
                active(stop);signal.throwIfCanceled()
                val assessmentEpoch=supportEpoch(c,db,account.scope,genuine)
                val rows=db.rawQuery("""SELECT scope,path,id,bytes,modified,checksum,name,mime,attempt FROM pending
                    WHERE scope=? AND retry_at<=? AND waiting_revision<? ORDER BY retry_at,path LIMIT 24""",
                    arrayOf(account.scope,System.currentTimeMillis().toString(),assessmentEpoch.toString())).use{r->
                    buildList{while(r.moveToNext())add(Task(r.getString(0),r.getString(1),r.getLong(2),r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getString(7),r.getInt(8)))}}
                for(t in rows){
                    active(stop);signal.throwIfCanceled()
                    try{
                        val client=FgTeraboxClient.forScope(c,t.scope)
                        val current=FgTeraboxSearchIndex(c,client,t.scope,null).use{index->
                            val frontier=index.previewFrontier()
                            val matches=frontier.generation>0&&index.galleryAssessmentCurrent(frontier.generation,t.path,t.id,t.bytes,t.modified,t.checksum.ifEmpty{null})
                            matches to frontier.complete
                        }
                        if(!current.first){
                            if(current.second)db.delete("pending",EXACT,where(t)) else retry(db,t,"Inventory revision not yet complete")
                            progress=true;continue
                        }
                        if(t.id<=0||t.bytes<=0||t.modified<=0){retry(db,t,"Exact original extent or identity unavailable");progress=true;continue}
                        val remote=NexusCloudOperations.Remote(t.scope,t.id,t.path,t.bytes,t.checksum)
                        val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(t.scope,t.path,t.bytes,t.id.toString(),t.modified,t.checksum.ifEmpty{null})
                        val sha=NexusCloudIdentity.knownForSelected(c,uri,remote,allowLocalRead=false)
                        if(sha!=null){NexusLibraryPreferenceProjection.mark(c,sha,false);db.delete("pending",EXACT,where(t));progress=true;continue}
                        val explicit=NexusRegistry(c).selectedRatingDecisions(null,t.scope,t.id,t.bytes,t.modified,t.checksum)
                            .maxByOrNull{it.observedAt}?.score?.let(PersonalRating::isScore)==true
                        val d=domain(c,t)
                        val examples=genuine.exactCohorts[d.lowercase(Locale.ROOT)]?:0L
                        // Generic/extensionless containers may acquire a
                        // proper factual domain only after exact source
                        // admission. Do not indefinitely withhold that one
                        // original observation merely because the unproved
                        // fallback domain has no labels. The actual model
                        // still must support a prediction after observation.
                        val unresolvedDomain=d.equals("Library",true)&&genuine.exactCohorts.values.any{it>0L}
                        if(!explicit&&examples==0L&&!unresolvedDomain){
                            db.execSQL("UPDATE pending SET waiting_revision=?,note='Awaiting genuine owner evidence' WHERE $EXACT",arrayOf<Any>(assessmentEpoch,*where(t)))
                            progress=true;continue
                        }
                        // Exact streamed SHA+MD5+extent verification uses the
                        // existing source pin, fallback and cloud-only Registry
                        // admission. The original is never saved to local storage.
                        val item=NexusCloudIdentity.verifySelectedResumable(c,uri,t.name,t.mime,remote.takeIf{t.checksum.isNotEmpty()},
                            {stop()||signal.isCanceled}){_,_->}
                        NexusLibraryPreferenceProjection.mark(c,item.sha256,false)
                        db.delete("pending",EXACT,where(t));return true
                    }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
                    catch(failure:Exception){
                        active(stop);signal.throwIfCanceled();retry(db,t,"Exact assessment deferred: ${failure.javaClass.simpleName}");progress=true
                    }
                }
            }
        }
        return progress
    }
}
