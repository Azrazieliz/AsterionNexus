package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.LocalDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reconcile a previously measured, unnamed local recurrence against actual
 * ordinary localized publisher annotations. Source labels are a candidate
 * explanation of the repeated patch, not semantic training or an acceptance.
 * The third original was not used to select the patch or the candidate name.
 */
internal object NexusPublicRegionHypothesis {
    private val p=NexusCorpusProtocol
    private fun array(a:JSONArray)=List(a.length(),a::getJSONObject)
    private fun exists(db:SQLiteDatabase,name:String)=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",arrayOf(name)).use{it.moveToFirst()}
    private fun install(db:SQLiteDatabase){
        if(exists(db,"nx_e08_public_region_hypothesis"))return
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_public_region_hypothesis(
                key TEXT PRIMARY KEY,due INTEGER NOT NULL DEFAULT 0,receipt TEXT,concept_uri TEXT,name TEXT)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_public_region_due ON nx_e08_public_region_hypothesis(due,key)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_public_region_name ON nx_e08_public_region_hypothesis(name)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_public_region_concept ON nx_e08_public_region_hypothesis(concept_uri)")
            // One-time backfill of actual successful recurrence rows;
            // subsequent activation follows exact member insertions.
            db.execSQL("""INSERT OR IGNORE INTO nx_e08_public_region_hypothesis(key)
                SELECT DISTINCT key FROM nx_e08_unlabeled_member""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_public_region_new AFTER INSERT ON nx_e08_unlabeled_member
                BEGIN INSERT OR IGNORE INTO nx_e08_public_region_hypothesis(key) VALUES(new.key); END""")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private data class Member(val pin:JSONObject,val cell:JSONObject,val claims:List<NexusDownloadV11Store.PublicLocalRegionClaim>){
        val sha get()=pin.getString("source")
        val held get()=cell.getBoolean("held")
        val group get()=pin.getString("group")
        fun evidence()=JSONObject().put("source",sha).put("bytes",pin.getLong("bytes"))
            .put("qualificationGroup",group).put("raster",pin.getString("raster")).put("lineage",pin.getJSONObject("lineage"))
            .put("sourceExtent",cell.getJSONArray("sourceExtent")).put("recurrentCellBounds",cell.getJSONArray("sourceBounds"))
            .put("heldOutFromVisualAndLabelSelection",held).put("localizedSourceClaims",JSONArray(claims.map{it.wire()}))
    }
    private fun separated(a:NexusDownloadV11Store.PublicLocalRegionClaim,b:NexusDownloadV11Store.PublicLocalRegionClaim)=
        a.publisher!=b.publisher&&a.publication!=b.publication&&a.source.annotation!=b.source.annotation&&a.source.creator!=b.source.creator&&
            NexusDepictionIndependence.different(a.lineage,b.lineage)
    private data class Explanation(val concept:String,val name:String,val definition:String?,val sources:List<NexusDownloadV11Store.PublicLocalRegionClaim>)
    private fun choose(discovery:List<Member>):Explanation?{
        require(discovery.size==2&&discovery.none{it.held})
        val a=discovery[0].claims.filter{it.source.positive}
        val b=discovery[1].claims.filter{it.source.positive}
        val shared=a.map{it.source.concept}.toSet().intersect(b.map{it.source.concept}.toSet())
        // A held source may not disambiguate multiple concepts selected from
        // the discovery pair. Distinct co-occurring properties remain unknown.
        val concept=shared.singleOrNull()?:return null
        val named=(a+b).filter{it.source.concept==concept}
        val name=named.map{it.source.name}.distinct().singleOrNull()?:return null
        val definitions=named.mapNotNull{it.source.wire.optString("definition").takeIf{d->d.isNotBlank()&&d!="null"}}.distinct()
        if(definitions.size>1)return null
        if(discovery.any{m->m.claims.any{!it.source.positive&&it.source.concept==concept}})return null
        val pair=a.asSequence().filter{it.source.concept==concept}.flatMap{x->
            b.asSequence().filter{it.source.concept==concept&&separated(x,it)}.map{y->listOf(x,y)}
        }.firstOrNull()?:return null
        return Explanation(concept,name,definitions.singleOrNull(),pair)
    }
    /** Source-localized claims fully contain the selected native cell and
     * agree with the exact original extent. Partial overlap is not positive
     * or negative evidence for the entire cell. Missing labels stay unknown. */
    private fun reconcile(c:Context,key:String,study:JSONObject,signal:CancellationSignal):JSONObject{
        val hypothesis=study.getJSONObject("nativeResult").getJSONObject("hypothesis")
        val cells=array(hypothesis.getJSONArray("members"));val pins=array(study.getJSONArray("sourcePins"))
        require(cells.size==3&&pins.size==3&&cells.count{it.getBoolean("held")}==1&&
            cells.map{it.getString("source")}.distinct().size==3&&pins.map{it.getString("group")}.distinct().size==3&&
            pins.map{it.getString("raster")}.distinct().size==3&&hypothesis.get("heldParticipatedInSelection")==false)
        val members=NexusDownloadV11Store(c).use{store->
            cells.map{cell->
                signal.throwIfCanceled();val pin=pins.single{it.getString("source")==cell.getString("source")}
                require(pin.getString("group")==cell.getString("qualificationGroup")&&cell.getBoolean("wholeCellInsideReviewedSupport"))
                val claims=store.publicLocalRegionClaims(pin.getString("source"),pin.getLong("bytes"),cell.getJSONArray("sourceExtent"))
                    .filter{claim->p.same(claim.lineage.wire(),pin.getJSONObject("lineage"))&&
                        NexusPublicRegionAnnotation.contains(claim.source.bounds,cell.getJSONArray("sourceBounds"))}
                Member(pin,cell,claims.sortedBy{it.source.digest})
            }
        }
        val discovery=members.filterNot{it.held};val held=members.single{it.held}
        val lead=choose(discovery)
        val selected=if(lead==null)JSONObject.NULL else {
            val actual=held.claims.filter{it.source.concept==lead.concept}
            val negatives=actual.filterNot{it.source.positive}
            val conflicting=actual.filter{it.source.name!=lead.name||it.source.wire.optString("definition").takeIf{d->d.isNotBlank()&&d!="null"}?.let{d->
                lead.definition!=null&&lead.definition!=d
            }==true}
            val confirming=actual.filter{row->row.source.positive&&row !in conflicting&&lead.sources.all{separated(it,row)}}
            val state=when{
                negatives.isNotEmpty()||conflicting.isNotEmpty()->"contradictory-held-local-source"
                confirming.isNotEmpty()->"third-independent-publisher-source-corroboration"
                else->"held-local-semantic-assertion-unknown"
            }
            JSONObject().put("concept",lead.concept).put("name",lead.name).put("definition",lead.definition?:JSONObject.NULL)
                .put("state",state).put("discoverySources",JSONArray(lead.sources.map{it.wire()}))
                .put("heldSourceConfirmations",JSONArray(confirming.map{it.wire()}))
                .put("heldExplicitNegatives",JSONArray(negatives.map{it.wire()}))
                .put("heldContradictoryStatements",JSONArray(conflicting.map{it.wire()}))
                .put("heldLabelUsedForSelection",false)
        }
        val evidence=JSONArray(members.map{it.evidence()})
        return JSONObject().put("schema","nexus.k07-public-region-label-hypothesis/1").put("studyKey",key)
            .put("nativeRecurrenceDigest",study.getString("nativeResultDigest")).put("contextFamily",study.getString("contextFamily"))
            .put("sourceEvidence",evidence).put("sourceEvidenceDigest",p.digest(JSONObject().put("evidence",evidence)))
            .put("candidate",selected).put("unsignedPublisherClaims",true).put("semanticRecognitionQualified",false)
            .put("semanticLabelEstablished",false).put("familyAttributionEstablished",false).put("independentlyAccepted",false)
            .put("independentAuthorshipEstablished",false)
            .put("canonicalWrite",false).put("automaticFilingAuthority",false).put("learningEvidence",false).put("ownerConfirmed",false)
    }
    @Synchronized fun runSlice(c:Context,signal:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val db=local.writableDatabase
        if(!exists(db,"nx_e08_unlabeled_member"))return@use false
        install(db)
        val due=db.rawQuery("""SELECT q.key,s.study,q.receipt FROM nx_e08_public_region_hypothesis q
            JOIN nx_e08_unlabeled_study s ON s.key=q.key WHERE q.due<=? ORDER BY q.due,q.key LIMIT 1""",
            arrayOf(System.currentTimeMillis().toString()),signal).use{r->
            if(r.moveToFirst())Triple(r.getString(0),JSONObject(r.getString(1)),if(r.isNull(2))null else JSONObject(r.getString(2)))else null
        }?:return@use false
        val (key,study,previous)=due
        fun save(receipt:JSONObject?,delay:Long){
            val candidate=receipt?.optJSONObject("candidate")
            db.execSQL("UPDATE nx_e08_public_region_hypothesis SET due=?,receipt=?,concept_uri=?,name=? WHERE key=?",
                arrayOf<Any?>(System.currentTimeMillis()+delay,receipt?.toString(),candidate?.optString("concept"),
                    candidate?.optString("name")?.let(NexusK07Wikidata::normalized),key))
        }
        try{
            if(!NexusE08RawApertures.currentUnlabeledStudy(c,db,study,signal)){save(null,24*60*60*1000L);return@use false}
            val candidate=reconcile(c,key,study,signal)
            require(NexusE08RawApertures.currentUnlabeledStudy(c,db,study,signal))
            save(candidate,24*60*60*1000L)
            previous==null||!p.same(previous,candidate)
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();save(null,30*60*1000L);false}
    }
    /** Exact name/URI lookup in the existing Identification read-only
     * question surface, explicitly separate from canonical catalog facts.
     * A stale source/recurrence never becomes a retrieved named hypothesis. */
    fun exactQuestions(c:Context,text:String,signal:CancellationSignal):List<NexusKnowledgeQuestionSearch.Fact> = LocalDatabase(c).use{local->
        val db=local.readableDatabase
        if(!exists(db,"nx_e08_public_region_hypothesis"))return@use emptyList()
        val out=mutableListOf<NexusKnowledgeQuestionSearch.Fact>()
        val normalized=NexusK07Wikidata.normalized(text)
        val overview=normalized in setOf("source concept hypotheses","unfamiliar concept hypotheses")
        val where=if(overview)"q.concept_uri IS NOT NULL" else "(q.concept_uri=? OR q.name=?)"
        db.rawQuery("""SELECT q.key,s.study FROM nx_e08_public_region_hypothesis q JOIN nx_e08_unlabeled_study s ON s.key=q.key
            WHERE q.receipt IS NOT NULL AND $where ORDER BY q.key""",
            if(overview)emptyArray()else arrayOf(text.trim(),normalized),signal).use{r->
            while(r.moveToNext()){
                signal.throwIfCanceled();val key=r.getString(0);val study=JSONObject(r.getString(1))
                if(!NexusE08RawApertures.currentUnlabeledStudy(c,db,study,signal))continue
                val current=context(c,db,key,study,signal)?.optJSONObject("candidate")?:continue
                val publishers=array(current.getJSONArray("discoverySources")).map{it.getString("publisher")}
                val held=array(current.getJSONArray("heldSourceConfirmations")).map{it.getString("publisher")}
                val negatives=current.getJSONArray("heldExplicitNegatives").length()
                val status=when(current.getString("state")){
                    "third-independent-publisher-source-corroboration"->"Third independent publisher also marks the local region"
                    "contradictory-held-local-source"->"Held source contradicts or disagrees with the proposed concept"
                    else->"Third source has no independently matching local statement"
                }
                val heldText=if(held.isEmpty())"; held confirmations: none; explicit held negatives: "+negatives
                    else "; held confirmation: "+held.joinToString()+"; explicit held negatives: "+negatives
                out.add(NexusKnowledgeQuestionSearch.Fact("Unaccepted public-source concept hypothesis",
                    current.getString("name")+" · "+current.getString("concept")+" · "+status+
                        " · discovery: "+publishers.joinToString()+heldText,
                    key,"/publicSourceLabelHypothesis"))
            }
        }
        out
    }
    /** Only the actual current source hypothesis can inform the already
     * existing E09 taxonomy proposal; all signed-learning gates untouched. */
    fun context(c:Context,db:SQLiteDatabase,key:String,study:JSONObject,signal:CancellationSignal):JSONObject?{
        if(!exists(db,"nx_e08_public_region_hypothesis"))return null
        val old=db.rawQuery("SELECT receipt FROM nx_e08_public_region_hypothesis WHERE key=?",arrayOf(key),signal).use{
            if(it.moveToFirst()&&!it.isNull(0))JSONObject(it.getString(0))else null
        }?:return null
        if(old.optJSONObject("candidate")==null||old.opt("learningEvidence")!=false)return null
        val now=reconcile(c,key,study,signal)
        return old.takeIf{p.same(it,now)}
    }
}
