package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject

/** Recurrent unresolved depictions already present in the ordinary Library
 * can be developed as private, conditional native K01 working references.
 * Their exact visual cohort is NOT a named Character, identity admission or
 * K07 registration. Construction keeps actual reusable source-conditioned
 * appearance; uncertainty survives until genuinely new recognition evidence.
 */
internal object NexusUnknownCharacterKnowledge {
    const val SCHEMA="nexus.observed-unresolved-character/1"
    private val p=NexusCorpusProtocol
    fun identity(proof:JSONObject)="observed-subject:"+proof.getString("identityRoot").also{require(p.sha.matches(it))}
    fun series()="Observed unresolved Library subjects"
    fun title(proof:JSONObject)="Observed subject "+proof.getString("identityRoot").take(12)
    internal fun roots(proof:JSONObject):Set<String>{
        require(proof.getString("schema")==SCHEMA&&proof.getBoolean("identityEstablished")==false&&
            proof.getBoolean("canonicalWrite")==false&&proof.getBoolean("independentlyAccepted")==false)
        val a=proof.getJSONArray("sources")
        val list=(0 until a.length()).map(a::getJSONObject)
        require(list.size>=3&&list.map{it.getInt("imageId")}.distinct().size==list.size&&
            list.map{it.getString("raster")}.distinct().size==list.size&&
            list.all{p.sha.matches(it.getString("sha256"))&&p.sha.matches(it.getString("proof"))&&p.sha.matches(it.getString("sourceRevision"))&&
                it.getLong("bytes")>0&&it.getString("raster").let{r->r.startsWith("decoded-rgba16/1:")&&p.sha.matches(r.substringAfter(':'))}})
        val roots=list.map{it.getString("sha256")}.toSet()
        require(roots.size==list.size&&proof.getString("identityRoot")==roots.minOrNull()&&
            p.sha.matches(proof.getString("group"))&&proof.getDouble("withinCohortLowerBound")>proof.getDouble("observedOutsideAlternative"))
        return roots
    }
    private fun install(db:SQLiteDatabase):Boolean{
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_unknown_group'",null).use{it.moveToFirst()})return false
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_unknown_character_frontier'",null).use{it.moveToFirst()})return true
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_character_tasks(group_id TEXT PRIMARY KEY,
                due INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'candidate',namespace TEXT)""")
            db.execSQL("CREATE INDEX nx_unknown_character_due ON nx_unknown_character_tasks(due,state)")
            db.execSQL("""CREATE TABLE nx_unknown_character_roots(sha TEXT PRIMARY KEY,namespace TEXT NOT NULL) WITHOUT ROWID""")
            db.execSQL("CREATE TABLE nx_unknown_character_frontier(slot INTEGER PRIMARY KEY,last_group TEXT NOT NULL,complete INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO nx_unknown_character_frontier VALUES(1,'',0)")
            db.execSQL("""CREATE TRIGGER nx_unknown_character_cohort_added AFTER UPDATE OF member_count ON nx_unknown_group
                WHEN NEW.member_count>=3 BEGIN
                    INSERT OR IGNORE INTO nx_unknown_character_tasks(group_id) VALUES(NEW.id);
                    UPDATE nx_unknown_character_tasks SET due=0 WHERE group_id=NEW.id AND namespace IS NULL;
                END""")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun seed(db:SQLiteDatabase):Boolean{
        val cursor=db.rawQuery("SELECT last_group,complete FROM nx_unknown_character_frontier WHERE slot=1",null).use{r->r.moveToFirst();r.getString(0) to (r.getInt(1)!=0)}
        if(cursor.second)return false
        val rows=db.rawQuery("SELECT id FROM nx_unknown_group WHERE member_count>=3 AND id>? ORDER BY id LIMIT 64",arrayOf(cursor.first)).use{r->
            buildList{while(r.moveToNext())add(r.getString(0))}
        }
        db.beginTransactionNonExclusive()
        try{
            for(id in rows)db.execSQL("INSERT OR IGNORE INTO nx_unknown_character_tasks(group_id) VALUES(?)",arrayOf(id))
            db.execSQL("UPDATE nx_unknown_character_frontier SET last_group=?,complete=? WHERE slot=1",
                arrayOf(rows.lastOrNull()?:cursor.first,if(rows.size==64)0 else 1))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return rows.isNotEmpty()
    }
    private data class Work(val group:String,val scope:String,val size:Long,val lower:Double,val outside:Double)
    private fun group(db:SQLiteDatabase,id:String):Work?=db.rawQuery("""SELECT g.scope,g.member_count,
        (SELECT min(m.anchor_cosine) FROM nx_unknown_group_member m WHERE m.group_id=g.id),
        (SELECT max(m.alternative) FROM nx_unknown_group_member m WHERE m.group_id=g.id)
        FROM nx_unknown_group g WHERE g.id=? AND g.member_count>=3""",arrayOf(id)).use{r->
        if(!r.moveToFirst())null else Work(id,r.getString(0),r.getLong(1),NexusUnknownSubjectGroups.lowerBound(r.getDouble(2)),r.getDouble(3))
            .takeIf{it.lower>it.outside}
    }
    private data class Original(val image:Int,val sha:String,val bytes:Long,val raster:String,val proof:String,val revision:String,val uri:Uri){
        fun wire()=JSONObject().put("imageId",image).put("sha256",sha).put("bytes",bytes)
            .put("raster",raster).put("proof",proof).put("sourceRevision",revision).put("ownerConfirmed",false)
    }
    private fun source(c:Context,image:Int,sha:String,raster:String,proof:String,witness:JSONObject,actual:JSONObject):Original?{
        if(!p.sha.matches(sha)||!p.sha.matches(proof)||p.digest(actual)!=proof||!NexusUnknownSubjectDiscovery.unknown(actual))return null
        val taxonomy=witness.optJSONObject("filingTaxonomy")?:return null
        val namespace=taxonomy.optString("namespace").takeIf(p.uuid::matches)?:return null
        val active=NexusKnowledgeFiles.current(c,namespace)?:return null
        if(active.optString("revision")!=taxonomy.optString("revision")||active.optString("sha256")!=taxonomy.optString("sha"))return null
        val loc=StandaloneRuntime.nexusRatingSource(image)?:return null
        val revision=exactReviewSourceRevision(image,loc)?:return null
        val bytes=loc.bytes?.takeIf{it>0}?:return null
        if(witness.optString("sourceRevision")!=revision||witness.optString("proof")!=proof||witness.optString("raster")!=raster||
            witness.optJSONObject("source")?.optString("sha256")!=sha||loc.sha256!=sha||
            actual.optJSONObject("original")?.optString("sha256")!=sha||actual.optJSONObject("original")?.optLong("size")!=bytes||
            !StandaloneRuntime.e08SemanticOriginalCurrent(StandaloneRuntime.E08SemanticOriginal(image,sha,bytes)))return null
        val account=loc.account
        val uri=if(account==null)Uri.parse(loc.uri).takeUnless{it.authority==FgTeraboxDocumentsProvider.AUTHORITY}else{
            if(!NduSettings.hasAccount(c,account))return null
            FgTeraboxDocumentsProvider.uriForAccountVersion(account,loc.path?:return null,bytes,
                loc.remoteId?.toString()?:return null,loc.modified?.takeIf{it>0}?:return null,loc.checksum?:return null)
        }?:return null
        return Original(image,sha,bytes,raster,proof,revision,uri)
    }
    private fun candidates(c:Context,db:SQLiteDatabase,work:Work,ref:CoreOwnerArtworkAnalysis.Ref,s:CancellationSignal):List<Original>{
        return db.rawQuery("""SELECT m.image,m.sha,m.raster,m.proof,v.witness,n.evidence
            FROM nx_unknown_group_member m JOIN nx_unknown_view v ON v.image=m.image AND v.proof=m.proof AND v.scope=?
            AND v.sha=m.sha AND v.raster=m.raster
            JOIN fusion_native_recognition_evidence n ON n.image_id=m.image AND n.proof=m.proof AND n.edition=? AND n.authority=?
            WHERE m.group_id=? ORDER BY m.anchor_cosine,m.image""",arrayOf(work.scope,ref.edition,ref.authority.toString(),work.group),s).use{r->
            buildList{
                while(r.moveToNext()&&size<3){
                    s.throwIfCanceled()
                    val original=source(c,r.getInt(0),r.getString(1),r.getString(2),r.getString(3),JSONObject(r.getString(4)),JSONObject(r.getString(5)))?:continue
                    if(none{it.uri==original.uri||it.sha==original.sha||it.raster==original.raster||
                            NexusUnknownSubjectReconsideration.knownSharedSource(db,ref,it.sha,original.sha,s)})add(original)
                }
            }
        }
    }
    private fun exact(c:Context,db:SQLiteDatabase,work:Work,ref:CoreOwnerArtworkAnalysis.Ref,item:Original,s:CancellationSignal):Boolean=
        db.rawQuery("""SELECT v.witness,n.evidence FROM nx_unknown_group_member m JOIN nx_unknown_view v
            ON v.image=m.image AND v.proof=m.proof AND v.scope=? AND v.sha=m.sha AND v.raster=m.raster
            JOIN fusion_native_recognition_evidence n ON n.image_id=m.image AND n.proof=m.proof AND n.edition=? AND n.authority=?
            WHERE m.image=? AND m.sha=? AND m.raster=? AND m.proof=? AND m.group_id=?""",
            arrayOf(work.scope,ref.edition,ref.authority.toString(),item.image.toString(),item.sha,item.raster,item.proof,work.group),s).use{r->
            if(!r.moveToFirst())false else source(c,item.image,item.sha,item.raster,item.proof,JSONObject(r.getString(0)),JSONObject(r.getString(1)))==item
        }
    private fun prior(c:Context,db:SQLiteDatabase,roots:Set<String>,s:CancellationSignal):String?{
        val namespaces=mutableSetOf<String>()
        for(sha in roots){
            s.throwIfCanceled()
            db.rawQuery("SELECT namespace FROM nx_unknown_character_roots WHERE sha=?",arrayOf(sha)).use{r->if(r.moveToFirst())namespaces.add(r.getString(0))}
        }
        // A new retrieval cohort may include sources already represented by
        // multiple older local hypotheses. Never silently merge them.
        if(namespaces.size>1)return "conflict"
        val known=namespaces.singleOrNull()
        if(known!=null)return known
        // A crash between native publication and ledger acknowledgement
        // must not issue another private identity from the same exact roots.
        val key=roots.minOrNull()?:return null
        val filter=NexusResultIndex.Filter(profile="K01",knowledgeOnly=true,query="Observed subject "+key.take(12))
        var cursor:NexusResultIndex.Cursor?=null
        do{
            val page=NexusResultIndex.page(c,filter,cursor,16)
            for(item in page.items){
                val row=NexusKnowledgeFiles.current(c,item.ref.id)?:continue
                val proof=row.optJSONObject("unresolvedCharacterProof")?:continue
                val represented=NexusUnknownCharacterKnowledge.roots(proof)
                if(row.optBoolean("provisionalUnresolvedCharacter")&&represented.intersect(roots).isNotEmpty()){
                    val namespace=row.getString("namespace")
                    for(sha in represented)db.execSQL("INSERT OR IGNORE INTO nx_unknown_character_roots VALUES(?,?)",arrayOf(sha,namespace))
                    return namespace
                }
            }
            require(!page.incomplete){"Incomplete retained K01 result inventory"};cursor=page.next
        }while(cursor!=null)
        return null
    }
    /** Once disparate current exact owner/recognition outcomes emerge, a
     * historical working reference is no longer a safe unified subject.
     * Its exact original observations remain retained; never transfer the
     * guessed identity, overwrite it, or discard unrelated Knowledge. */
    fun contradicted(c:Context,row:JSONObject,s:CancellationSignal):Boolean{
        val proof=row.optJSONObject("unresolvedCharacterProof")?:return true
        val sources=proof.getJSONArray("sources")
        return LocalDatabase(c).use{local->
            val identities=mutableSetOf<String>()
            var explicitlyOriginal=false
            val db=local.readableDatabase
            val correctionTable=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nexus_exact_original_character_correction'",null).use{it.moveToFirst()}
            for(i in 0 until sources.length()){
                s.throwIfCanceled()
                val source=sources.getJSONObject(i);val id=source.getInt("imageId");val sha=source.getString("sha256")
                val rev=exactReviewSourceRevision(id,StandaloneRuntime.nexusRatingSource(id))?:continue
                db.rawQuery("""SELECT DISTINCT character_id FROM fusion_native_series_membership
                    WHERE image_id=? AND source_sha=? AND source_revision=?""",arrayOf(id.toString(),sha,rev),s).use{r->
                    while(r.moveToNext())identities.add(r.getString(0).substringBefore('-'))
                }
                if(correctionTable&&db.rawQuery("""SELECT 1 FROM nexus_exact_original_character_correction w
                    JOIN fusion_image_subjects u ON u.image_id=w.image_id AND u.subject_index=w.subject_index AND u.status='original_character'
                    WHERE w.image_id=? AND w.source_sha=? AND w.source_revision=? AND w.corrected_at=u.updated_at_ms""",
                    arrayOf(id.toString(),sha,rev),s).use{it.moveToFirst()})explicitlyOriginal=true
                if(identities.size>1||explicitlyOriginal&&identities.isNotEmpty())return@use true
            }
            false
        }
    }
    @Synchronized fun runSlice(c:Context,s:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val db=local.writableDatabase;if(!install(db))return@use false
        val seeded=seed(db)
        val ref=(NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return@use seeded
        val id=db.rawQuery("""SELECT t.group_id FROM nx_unknown_character_tasks t JOIN nx_unknown_group g ON g.id=t.group_id
            WHERE t.namespace IS NULL AND t.due<=? AND g.member_count>=3 AND
            EXISTS(SELECT 1 FROM fusion_native_recognition_evidence n WHERE n.image_id=g.anchor AND n.proof=g.anchor_proof AND n.edition=? AND n.authority=?)
            ORDER BY t.due,t.group_id LIMIT 1""",arrayOf(System.currentTimeMillis().toString(),ref.edition,ref.authority.toString())).use{r->
            if(r.moveToFirst())r.getString(0)else null
        }?:return@use seeded
        fun state(value:String,delay:Long,namespace:String?=null)=db.execSQL("UPDATE nx_unknown_character_tasks SET due=?,state=?,namespace=? WHERE group_id=?",
            arrayOf<Any?>(if(delay==Long.MAX_VALUE)Long.MAX_VALUE else System.currentTimeMillis()+delay,value,namespace,id))
        val work=group(db,id)?:run{state("cohort-unresolved",Long.MAX_VALUE);return@use seeded}
        try{
            val selected=candidates(c,db,work,ref,s)
            if(selected.size<3){state("awaiting-independent-views",Long.MAX_VALUE);return@use seeded}
            val sources=selected.map{it.sha}.toSet()
            val old=prior(c,db,sources,s)
            if(old!=null){
                // Even if that earlier file was deliberately removed,
                // overlapping observations do not silently recreate it.
                state(if(old=="conflict")"overlapping-hypotheses" else "already-represented",Long.MAX_VALUE,old.takeUnless{it=="conflict"})
                return@use true
            }
            val proof=JSONObject().put("schema",SCHEMA).put("group",work.group).put("scope",work.scope)
                .put("identityRoot",sources.minOrNull()).put("sources",JSONArray(selected.map{it.wire()}))
                .put("withinCohortLowerBound",work.lower).put("observedOutsideAlternative",work.outside)
                .put("identityEstablished",false).put("independentlyAccepted",false).put("canonicalWrite",false)
            require(roots(proof)==sources)
            fun recheck(){
                s.throwIfCanceled()
                val current=group(db,id)
                require(current!=null&&current.scope==work.scope&&selected.all{exact(c,db,current,ref,it,s)}&&
                    (NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref==ref){"Unresolved source cohort changed"}
            }
            recheck()
            val row=NexusDirectReferenceCreator.run(c,"K01",title(proof),
                "Conditional visual reference for recurring unresolved depictions. Preserve observed variants; withhold canonical identity, unseen appearance, and lore.",
                series(),identity(proof),selected.map{it.uri},null,null,"unresolved-library:"+proof.getString("identityRoot"),s,
                libraryRoots=selected.associate{it.uri to it.sha},unknownObservation=proof,recheck=::recheck)
            require(row.getString("profile")=="K01"&&row.optBoolean("provisionalUnresolvedCharacter")&&
                row.getString("directReferenceIdentity")==identity(proof)&&!row.optBoolean("independentCreatorAdmitted"))
            val namespace=row.getString("namespace")
            db.beginTransactionNonExclusive()
            try{
                for(sha in sources)db.execSQL("INSERT OR IGNORE INTO nx_unknown_character_roots VALUES(?,?)",arrayOf(sha,namespace))
                state("working-visual-reference",Long.MAX_VALUE,namespace)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){s.throwIfCanceled();state("source-or-creator-deferred",30L*60*1000);seeded}
    }
}
