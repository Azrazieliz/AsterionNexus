package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import org.json.JSONObject

/** Revisit *archived* recurring unknowns when the actual admitted Character
 * roster changes. Ordinary Review-pending recognition already has a separate
 * reschedule path. A cohort only selects a representative for expensive
 * native comparison; its identity is never projected to other members. */
internal object NexusUnknownSubjectReconsideration {
    private val p=NexusCorpusProtocol
    private data class Work(val image:Int,val proof:String,val group:String?)
    private data class Checked(val ref:CoreOwnerArtworkAnalysis.Ref,val k07:Long,val at:Long)
    private var idle:Checked?=null
    private fun idle(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref):Boolean{
        val state=idle?:return false
        if(state.ref!=ref||state.k07!=NexusPhoneBudget.generation("K07")||System.currentTimeMillis()-state.at !in 0..10L*60*1000)return false
        val now=System.currentTimeMillis().toString()
        return !db.rawQuery("SELECT 1 FROM nx_unknown_reconsider_pending WHERE due<=? UNION ALL SELECT 1 FROM nx_unknown_group_eligible WHERE due<=? LIMIT 1",arrayOf(now,now)).use{it.moveToFirst()}
    }
    internal fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_reconsider_cursor(
            slot INTEGER PRIMARY KEY CHECK(slot=1),scope TEXT NOT NULL,after_group TEXT NOT NULL,complete INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_reconsider_pending(
            image INTEGER PRIMARY KEY,proof TEXT NOT NULL,group_id TEXT,scope TEXT NOT NULL,due INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_reconsider_due ON nx_unknown_reconsider_pending(scope,due,image)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_reconsider_view_sha ON nx_unknown_view(sha)")
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='fusion_e08_review_source_links'",null).use{it.moveToFirst()})
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_review_source_family ON fusion_e08_review_source_links(edition,authority,location_key,source_sha)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_reconsider_attempt(
            image INTEGER NOT NULL,scope TEXT NOT NULL,prior_proof TEXT NOT NULL,result_proof TEXT,state TEXT NOT NULL,
            PRIMARY KEY(image,scope,prior_proof)) WITHOUT ROWID""")
    }
    internal fun changed(e:JSONObject,roster:NexusCoreRecognitionNative.RecognitionRoster):Boolean{
        val old=e.optString("recognitionRosterDigest")
        val character=e.optString("recognitionCharacterRosterDigest")
        return roster.characterCount>0&&p.sha.matches(old)&&old!=roster.full&&
            (!p.sha.matches(character)||character!=roster.characters)
    }
    /** A current working K01's fit sources are excluded from independent
     * reobservation even when they happen to be the native winner. Known
     * exact decoded rasters also exclude byte-different identical originals. */
    private data class Depiction(val lineage:NexusDepictionIndependence.Lineage,val signature:String)
    private data class Basis(val originals:Set<String>,val rasters:Set<String>,val attributed:List<Depiction>?){
        fun overlaps(sha:String,raster:String?)=sha in originals||raster!=null&&raster in rasters
    }
    private fun basis(c:Context,db:SQLiteDatabase,pin:CoreOwnerArtworkAnalysis.KnowledgePin,signal:CancellationSignal):Basis?{
        val row=NexusKnowledgeFiles.current(c,pin.namespace)?:return null
        if(row.optString("profile")!="K01"||row.optString("revision")!=pin.revision||row.optString("sha256")!=pin.sha||
            !(row.optBoolean("autonomousPublicRosterSource")||row.optBoolean("autonomousLibrarySource"))||
            NexusKnowledgeAutonomy.contradicted(c,row,signal))return null
        val roots=row.optJSONArray("sourceOriginals")?:return null
        val originals=(0 until roots.length()).map(roots::getString)
        if(originals.size<2||originals.distinct().size!=originals.size||!originals.all(p.sha::matches))return null
        val rasters=linkedSetOf<String>()
        val publicProof=row.optJSONObject("publicRosterProof")
        val public=publicProof?.optJSONArray("sources")
        for(i in 0 until (public?.length()?:0)){
            val source=public!!.getJSONObject(i)
            val raster=source.optString("raster")
            if(source.optString("sha256") in originals&&raster.startsWith("decoded-rgba16/1:")&&p.sha.matches(raster.substringAfter(':')))
                rasters.add(raster)
        }
        // Reuse already measured exact decoded witnesses, never decode a
        // working K01's own originals merely to seek a holdout.
        for(original in originals){
            signal.throwIfCanceled()
            db.rawQuery("SELECT DISTINCT raster FROM nx_unknown_view WHERE sha=?",arrayOf(original)).use{r->
                while(r.moveToNext()){
                    val raster=r.getString(0)
                    if(raster.startsWith("decoded-rgba16/1:")&&p.sha.matches(raster.substringAfter(':')))rasters.add(raster)
                }
            }
        }
        val attributed=if(publicProof?.optString("referenceRoute")=="independent-publisher-library"){
            if(!NexusPublicCharacterEvidence.attributedLibraryPair(publicProof))emptyList()else
                (0 until checkNotNull(public).length()).mapNotNull{i->
                    val source=public.getJSONObject(i)
                    val lineage=NexusDepictionIndependence.parse(JSONObject().put(NexusDepictionIndependence.FIELD,source.optJSONObject("lineage")))
                    val signature=source.optString("depictionSignature").takeIf{it.matches(Regex("[a-f0-9]{8192}"))}
                    if(lineage==null||signature==null)null else Depiction(lineage,signature)
                }.takeIf{it.size==originals.size}.orEmpty()
        }else null
        return Basis(originals.toSet(),rasters,attributed)
    }
    /** The staged held-out original is the same authenticated file that E08
     * used. No second cloud acquisition, and no inferred lineage from its
     * potential identity. Unresolved attribution/visual overlap abstains. */
    private fun depictionSeparated(c:Context,basis:Basis,source:StandaloneRuntime.E08SemanticOriginal,
                                  file:java.io.File,s:CancellationSignal):Boolean{
        val references=basis.attributed?:return true
        if(references.size<2)return false
        val lineage=NexusDownloadV11Store(c).use{catalogue->
            catalogue.publicDepictionLineage(source.sha,source.bytes)
        }?:return false
        if(references.any{!NexusDepictionIndependence.different(it.lineage,lineage)})return false
        s.throwIfCanceled()
        val signature=NexusDepictionIndependence.signature(NexusVisualKnowledge.sample(file,source.sha,s,true,false,null,null,c).getString("detailRgba"))
        return references.all{reference->s.throwIfCanceled();NexusDepictionIndependence.separated(reference.signature,signature)}
    }
    /** Core's reviewed-source groups connect different bytes through actual
     * source-locator/raster links. Traverse only the queried connected set,
     * not the Library or all reviewed evidence. This is negative evidence
     * for independence, never a proof of artistic identity. */
    internal fun knownSharedSource(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,a:String,b:String,s:CancellationSignal):Boolean{
        if(a==b)return true
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='fusion_e08_review_source_links'",null).use{it.moveToFirst()})return false
        return db.rawQuery("""WITH RECURSIVE linked(sha) AS(
            SELECT ? UNION SELECT second.source_sha FROM linked
            JOIN fusion_e08_review_source_links first ON first.source_sha=linked.sha AND first.edition=? AND first.authority=?
            JOIN fusion_e08_review_source_links second ON second.location_key=first.location_key AND second.edition=first.edition AND second.authority=first.authority
            ) SELECT 1 FROM linked WHERE sha=? LIMIT 1""",arrayOf(a,ref.edition,ref.authority.toString(),b),s).use{it.moveToFirst()}
    }
    private fun memberCurrent(db:SQLiteDatabase,work:Work):Boolean{
        val group=work.group?:return true
        return db.rawQuery("""SELECT 1 FROM nx_unknown_group g JOIN nx_unknown_group_member m ON m.group_id=g.id
            JOIN nx_unknown_view v ON v.image=m.image AND v.proof=m.proof AND v.scope=g.scope AND v.sha=m.sha AND v.raster=m.raster
            WHERE g.id=? AND m.image=? AND m.proof=? AND g.member_count>=3""",
            arrayOf(group,work.image.toString(),work.proof)).use{it.moveToFirst()}
    }
    /** A native winner on a fit original is not an independent result. Use
     * its exact retained construction authority to choose a different,
     * previously unseen original from the same recurrent hypothesis. No
     * winner/identity is assigned to that original: it must run E08 itself. */
    private fun alternate(c:Context,db:SQLiteDatabase,work:Work,scope:String,ref:CoreOwnerArtworkAnalysis.Ref,
                          roster:NexusCoreRecognitionNative.RecognitionRoster,basis:Basis):Work?{
        val group=work.group?:return null
        if(!memberCurrent(db,work))return null
        return db.rawQuery("""SELECT m.image,m.proof,m.sha,m.raster,n.evidence
            FROM nx_unknown_group g JOIN nx_unknown_group_member m ON m.group_id=g.id
            JOIN nx_unknown_view v ON v.image=m.image AND v.proof=m.proof AND v.scope=g.scope AND v.sha=m.sha AND v.raster=m.raster
            JOIN fusion_native_recognition_evidence n ON n.image_id=m.image AND n.proof=m.proof AND n.edition=? AND n.authority=?
            JOIN fusion_automation_state a ON a.image_id=m.image AND a.state='complete' AND a.organization_complete=1
            WHERE g.id=? AND g.member_count>=3 AND m.image<>?
            AND NOT EXISTS(SELECT 1 FROM nx_unknown_reconsider_attempt r WHERE r.image=m.image AND r.scope=? AND r.prior_proof=m.proof)
            AND NOT EXISTS(SELECT 1 FROM nx_unknown_reconsider_pending r WHERE r.image=m.image)
            ORDER BY m.anchor_cosine DESC,m.image""",
            arrayOf(ref.edition,ref.authority.toString(),group,work.image.toString(),scope)).use{r->
            while(r.moveToNext()){
                if(basis.overlaps(r.getString(2),r.getString(3)))continue
                val proof=r.getString(1)
                val evidence=runCatching{JSONObject(r.getString(4))}.getOrNull()?:continue
                if(!p.sha.matches(proof)||p.digest(evidence)!=proof||!changed(evidence,roster)||!NexusUnknownSubjectDiscovery.candidateUnknown(evidence))continue
                if(basis.attributed!=null){
                    if(basis.attributed.size<2)continue
                    val lineage=NexusDownloadV11Store(c).use{it.publicDepictionLineage(r.getString(2),evidence.getJSONObject("original").getLong("size"))}
                    if(lineage==null||basis.attributed.any{!NexusDepictionIndependence.different(it.lineage,lineage)})continue
                }
                return@use Work(r.getInt(0),proof,group)
            }
            null
        }
    }
    /** Threshold events may arrive behind the keyset (or after it finishes).
     * Drain only a bounded page, with the same prior-proof/current-roster
     * admission as the ordinary keyset. A conflicting pending proof keeps
     * the event temporarily held; it cannot silently disappear. */
    internal fun advanceEligibility(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,scope:String,roster:NexusCoreRecognitionNative.RecognitionRoster):Boolean{
        val now=System.currentTimeMillis()
        val rows=db.rawQuery("""SELECT group_id,anchor,proof FROM nx_unknown_group_eligible
            WHERE due<=? ORDER BY due,group_id LIMIT 32""",arrayOf(now.toString())).use{r->buildList{
            while(r.moveToNext())add(Work(r.getInt(1),r.getString(2),r.getString(0)))
        }}
        if(rows.isEmpty())return false
        var progressed=false
        db.beginTransactionNonExclusive();try{
            for(work in rows){
                val group=checkNotNull(work.group)
                val args=arrayOf(group,work.image.toString(),work.proof)
                val evidence=db.rawQuery("""SELECT n.evidence,a.state,a.organization_complete
                    FROM nx_unknown_group g JOIN nx_unknown_view v ON v.image=g.anchor AND v.proof=g.anchor_proof AND v.scope=g.scope
                    JOIN fusion_native_recognition_evidence n ON n.image_id=v.image AND n.proof=v.proof AND n.edition=? AND n.authority=?
                    LEFT JOIN fusion_automation_state a ON a.image_id=v.image
                    WHERE g.id=? AND g.anchor=? AND g.anchor_proof=? AND g.member_count>=3""",
                    arrayOf(ref.edition,ref.authority.toString(),*args)).use{r->
                    if(!r.moveToFirst())null else Triple(runCatching{JSONObject(r.getString(0))}.getOrNull(),r.getString(1),r.getInt(2))
                }
                val current=evidence?.first
                val eligible=current!=null&&changed(current,roster)&&NexusUnknownSubjectDiscovery.candidateUnknown(current)&&p.digest(current)==work.proof
                var hold=false
                if(eligible){
                    // Review-pending observations already have an ordinary recognition route.
                    // Retain the event until archived organization actually completes.
                    if(evidence?.second!="complete"||evidence?.third!=1)hold=true
                    else{
                        enqueue(db,work,scope)
                        // A different pending proof is not a receipt for this event.
                        hold=!db.rawQuery("""SELECT 1 FROM nx_unknown_reconsider_attempt WHERE image=? AND scope=? AND prior_proof=?
                            UNION ALL SELECT 1 FROM nx_unknown_reconsider_pending WHERE image=? AND scope=? AND proof=? LIMIT 1""",
                            arrayOf(work.image.toString(),scope,work.proof,work.image.toString(),scope,work.proof)).use{it.moveToFirst()}
                    }
                }
                if(hold)db.execSQL("UPDATE nx_unknown_group_eligible SET due=? WHERE group_id=? AND anchor=? AND proof=?",
                    arrayOf(now+30L*60*1000,group,work.image,work.proof))
                else{db.delete("nx_unknown_group_eligible","group_id=? AND anchor=? AND proof=?",args);progressed=true}
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return progressed
    }
    private fun enqueue(db:SQLiteDatabase,work:Work,scope:String){
        db.execSQL("""INSERT OR IGNORE INTO nx_unknown_reconsider_pending(image,proof,group_id,scope,due)
            SELECT ?,?,?,?,0 WHERE NOT EXISTS(SELECT 1 FROM nx_unknown_reconsider_attempt WHERE image=? AND scope=? AND prior_proof=?)""",
            arrayOf(work.image,work.proof,work.group,scope,work.image,scope,work.proof))
    }
    @Synchronized fun runSlice(c:Context,db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,s:CancellationSignal):Boolean{
        s.throwIfCanceled();if(StandaloneRuntime.automationPauseRequested())return false
        install(db)
        // No unresolved records means no expensive real roster opening.
        if(!db.rawQuery("SELECT 1 FROM nx_unknown_group WHERE member_count>=3 UNION ALL SELECT 1 FROM nx_unknown_reconsider_pending UNION ALL SELECT 1 FROM nx_unknown_group_eligible LIMIT 1",null).use{it.moveToFirst()})return false
        if(idle(db,ref))return false
        val roster=NexusCoreRecognitionNative(c).recognitionRosterSnapshot(ref,s)?:return false
        if(roster.characterCount==0)return false
        val scope=p.digest(ref.edition+":"+ref.authority+":"+roster.characters)
        db.beginTransactionNonExclusive();try{
            val cursor=db.rawQuery("SELECT scope FROM nx_unknown_reconsider_cursor WHERE slot=1",null).use{r->if(r.moveToFirst())r.getString(0)else null}
            if(cursor!=scope){
                db.execSQL("INSERT OR REPLACE INTO nx_unknown_reconsider_cursor VALUES(1,?,'',0)",arrayOf(scope))
                // Previously selected cohort members remain separate exact
                // originals even if another Character arrives before work
                // completes; never discard unfinished independent comparisons.
                db.execSQL("UPDATE nx_unknown_reconsider_pending SET scope=?,due=0",arrayOf(scope))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        val work=db.rawQuery("""SELECT image,proof,group_id FROM nx_unknown_reconsider_pending
            WHERE scope=? AND due<=? ORDER BY due,image LIMIT 1""",arrayOf(scope,System.currentTimeMillis().toString())).use{r->
            if(r.moveToFirst())Work(r.getInt(0),r.getString(1),r.getString(2))else null
        }
        if(work==null){
            if(advanceEligibility(db,ref,scope,roster))return true
            val cursor=db.rawQuery("SELECT after_group,complete FROM nx_unknown_reconsider_cursor WHERE slot=1 AND scope=?",arrayOf(scope)).use{r->
                if(r.moveToFirst())r.getString(0) to (r.getInt(1)!=0)else null
            }?:return false
            if(cursor.second){
                idle=Checked(ref,NexusPhoneBudget.generation("K07"),System.currentTimeMillis());return false
            }
            val rows=db.rawQuery("""SELECT g.id,g.anchor,g.anchor_proof,n.evidence
                FROM nx_unknown_group g JOIN nx_unknown_view v ON v.image=g.anchor AND v.proof=g.anchor_proof AND v.scope=g.scope
                JOIN fusion_native_recognition_evidence n ON n.image_id=v.image AND n.proof=v.proof AND n.edition=? AND n.authority=?
                JOIN fusion_automation_state a ON a.image_id=v.image AND a.state='complete' AND a.organization_complete=1
                WHERE g.id>? AND g.member_count>=3 ORDER BY g.id LIMIT 32""",arrayOf(ref.edition,ref.authority.toString(),cursor.first)).use{r->buildList{
                    while(r.moveToNext())add(Work(r.getInt(1),r.getString(2),r.getString(0)) to JSONObject(r.getString(3)))
                }}
            db.beginTransactionNonExclusive();try{
                for((next,evidence) in rows){
                    if(!changed(evidence,roster)||!NexusUnknownSubjectDiscovery.candidateUnknown(evidence))continue
                    enqueue(db,next,scope)
                }
                db.execSQL("UPDATE nx_unknown_reconsider_cursor SET after_group=?,complete=? WHERE slot=1 AND scope=?",
                    arrayOf(rows.lastOrNull()?.first?.group?:cursor.first,if(rows.size<32)1 else 0,scope))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            // Advance beyond stale entries rather than repeatedly selecting
            // the first group. An actual changed roster restarts the bounded
            // index walk, never an exhaustive original Library scan.
            return rows.isNotEmpty()
        }
        // A withdrawn cohort cannot justify its representative. Do not stamp
        // an obsolete attempt: the same exact proof may qualify again later.
        if(!memberCurrent(db,work)){
            db.delete("nx_unknown_reconsider_pending","image=? AND scope=? AND proof=?",arrayOf(work.image.toString(),scope,work.proof));return true
        }
        val e=db.rawQuery("""SELECT evidence,source_revision FROM fusion_native_recognition_evidence WHERE image_id=? AND proof=? AND edition=? AND authority=?""",
            arrayOf(work.image.toString(),work.proof,ref.edition,ref.authority.toString())).use{r->
            if(r.moveToFirst())JSONObject(r.getString(0)) to r.getString(1)else null
        }
        fun complete(state:String,proof:String?=null,overlap:Basis?=null){
            db.beginTransactionNonExclusive();try{
                db.execSQL("INSERT OR REPLACE INTO nx_unknown_reconsider_attempt VALUES(?,?,?,?,?)",arrayOf(work.image,scope,work.proof,proof.orEmpty(),state))
                db.delete("nx_unknown_reconsider_pending","image=? AND scope=? AND proof=?",arrayOf(work.image.toString(),scope,work.proof))
                if(overlap!=null)alternate(c,db,work,scope,ref,roster,overlap)?.let{enqueue(db,it,scope)}
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        if(e==null||!changed(e.first,roster)||!NexusUnknownSubjectDiscovery.candidateUnknown(e.first)||p.digest(e.first)!=work.proof){
            complete("obsolete");return true
        }
        val sha=e.first.getJSONObject("original").getString("sha256")
        val original=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)
        if(original?.imageId!=work.image||exactReviewSourceRevision(work.image,StandaloneRuntime.nexusRatingSource(work.image))!=e.second){
            complete("obsolete");return true
        }
        try{
            val raster=com.ailm.android.runtime.CoreE08RasterWitness.key(e.first.optJSONObject("decodedRasterWitness"),sha)
            var overlap:Basis?=null
            val result=StandaloneRuntime.reconsiderArchivedUnknown(original,work.proof,e.second,ref,roster.full,roster.characters,s,
                independent={pin,staged->val b=basis(c,db,pin,s)
                    if(b!=null&&(b.overlaps(sha,raster)||b.originals.any{knownSharedSource(db,ref,it,sha,s)}||
                        !depictionSeparated(c,b,original,staged,s))){overlap=b;false}else b!=null},beforeAccepted={writer,resultProof->
                    // The anchor won an actual calibrated native comparison;
                    // retain other exact member *tasks*, never its identity.
                    // Ordinary projection invalidates the historical cohort.
                    require(memberCurrent(writer,work))
                    writer.execSQL("INSERT OR REPLACE INTO nx_unknown_reconsider_attempt VALUES(?,?,?,?,?)",
                        arrayOf(work.image,scope,work.proof,resultProof,"accepted"))
                    writer.delete("nx_unknown_reconsider_pending","image=? AND scope=? AND proof=?",arrayOf(work.image.toString(),scope,work.proof))
                    work.group?.let{group->
                        writer.execSQL("""INSERT OR IGNORE INTO nx_unknown_reconsider_pending(image,proof,group_id,scope,due)
                            SELECT m.image,m.proof,NULL,?,0 FROM nx_unknown_group_member m
                            JOIN nx_unknown_group g ON g.id=m.group_id
                            JOIN nx_unknown_group_member selected ON selected.group_id=g.id AND selected.image=? AND selected.proof=?
                            JOIN nx_unknown_view v ON v.image=m.image AND v.proof=m.proof AND v.scope=g.scope
                            WHERE g.id=? AND m.image<>? AND NOT EXISTS(SELECT 1 FROM nx_unknown_reconsider_attempt a
                                WHERE a.image=m.image AND a.scope=? AND a.prior_proof=m.proof)""",
                            arrayOf(scope,work.image,work.proof,group,work.image,scope))
                    }
                })
            if(result.state=="deferred")return defer(db,work,scope)
            // Only a genuinely observed, source-overlapping native winner
            // justifies prioritizing a held-out peer, not an ordinary failure.
            val held=overlap?.takeIf{result.state=="attempted"}
            complete(if(held==null)result.state else "source-overlap",result.proof,held);return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){s.throwIfCanceled();return defer(db,work,scope)}
    }
    private fun defer(db:SQLiteDatabase,work:Work,scope:String):Boolean{
        db.execSQL("UPDATE nx_unknown_reconsider_pending SET due=? WHERE image=? AND scope=? AND proof=?",
            arrayOf(System.currentTimeMillis()+30L*60*1000,work.image,scope,work.proof))
        return false
    }
}
