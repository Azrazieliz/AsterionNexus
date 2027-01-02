package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.*

/**
 * Private, revisioned owner Knowledge authority, not a specialist K-profile.
 * The underlying Work descriptors are factual observations, never votes. Only
 * explicit owner judgements enter the learning set. Existing specialist
 * extractors remain authoritative for their numerical representations.
 */
internal object NexusPersonalUnderstanding {
    // Not an owner evidence revision. A new qualifying implementation
    // changes derivative estimates even if the owner has not judged another
    // original; ordinary caches must recognize that change independently.
    const val PREDICTION_GENERATION="preference-model-signed-context-cohort-v5"
    const val PROVISIONAL_FAMILY="native-small-cohort-provisional"
    data class Facet(val role:String,val key:String,val value:String)
    data class Representation(val space:String,val revision:String,val sourceSha256:String,
        val values:List<Double>,val receipt:String)
    data class Work(val domain:String,val identity:String,val cohort:String=identity,
        val facets:List<Facet> = emptyList(),val context:Map<String,String> = emptyMap(),
        val representations:List<Representation> = emptyList())
    data class Estimate(val rating:Int,val confidence:Double,val revision:Long,val support:Int,
        val reason:String="",val evidenceReferences:List<String> = emptyList(),
        val familiarSubject:Boolean?=null,val familiarCreator:Boolean?=null,val familiarSeries:Boolean?=null,val family:String?=null)
    data class Familiarity(val subject:Boolean?,val creator:Boolean?,val series:Boolean?)
    internal data class Example(val work:Work,val score:Int,val event:String,val observedAt:Long=0L)
    internal data class OrdinalExample(val preferred:Work,val other:Work,val event:String,val context:Map<String,String> = emptyMap(),val equal:Boolean=false)
    internal data class FeatureConstraint(val facet:Facet,val score:Int,val event:String,
        val context:Map<String,String> = emptyMap(),val cohort:String?=null,val identity:String?=null,val observedAt:Long=0,
        val exactCount:Long=1,val scoreTotal:Long=score.toLong())
    private fun norm(s:String)=s.trim().lowercase(Locale.ROOT)
    private fun sha(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private val rawSha=Regex("[0-9a-f]{64}")
    private fun canonical(f:Facet)=Facet(norm(f.role),norm(f.key),norm(f.value)).also{
        require(it.role.isNotEmpty()&&it.key.isNotEmpty()&&it.value.isNotEmpty())
    }
    private fun canonicalContext(c:Map<String,String>)=c.entries.associate{norm(it.key) to norm(it.value)}.toSortedMap()
    private fun canonical(w:Work):Work {
        val id=w.identity.trim().let{if(it.startsWith("sha:",true)) "sha:"+norm(it.substring(4)) else it}
        require(id.isNotBlank()&&w.domain.isNotBlank()&&w.cohort.isNotBlank())
        if(id.startsWith("sha:")) require(rawSha.matches(id.substring(4)))
        val vectors=w.representations.map{r->
            require(id=="sha:"+norm(r.sourceSha256)&&r.space.isNotBlank()&&r.revision.isNotBlank()&&
                r.receipt.isNotBlank()&&r.values.isNotEmpty()&&r.values.all(Double::isFinite))
            r.copy(sourceSha256=norm(r.sourceSha256))
        }.distinctBy{it.space to it.revision}
        return w.copy(domain=norm(w.domain),identity=id,cohort=w.cohort.trim(),
            facets=w.facets.map(::canonical).distinct().sortedWith(compareBy({it.role},{it.key},{it.value})),
            context=canonicalContext(w.context),representations=vectors)
    }
    private fun workKey(w:Work)=if(w.identity.startsWith("sha:")) w.identity else sha(w.domain+"\u001f"+w.identity)
    private fun facetJson(f:Facet)=JSONObject().put("role",f.role).put("key",f.key).put("value",f.value)
    private fun facet(j:JSONObject)=Facet(j.getString("role"),j.getString("key"),j.getString("value"))
    private fun vectorJson(r:Representation)=JSONObject().put("space",r.space).put("revision",r.revision)
        .put("sourceSha256",r.sourceSha256).put("values",JSONArray(r.values)).put("receipt",r.receipt)
    private fun vector(j:JSONObject)=Representation(j.getString("space"),j.getString("revision"),j.getString("sourceSha256"),
        j.getJSONArray("values").let{a->(0 until a.length()).map(a::getDouble)},j.getString("receipt"))
    private fun workJson(w:Work)=JSONObject().put("domain",w.domain).put("identity",w.identity).put("cohort",w.cohort)
        .put("facets",JSONArray(w.facets.map(::facetJson))).put("context",JSONObject(w.context))
        .put("representations",JSONArray(w.representations.map(::vectorJson)))
    private fun work(j:JSONObject)=Work(j.getString("domain"),j.getString("identity"),j.getString("cohort"),
        j.getJSONArray("facets").let{a->(0 until a.length()).map{facet(a.getJSONObject(it))}},
        j.getJSONObject("context").let{c->c.keys().asSequence().associateWith{c.getString(it)}},
        j.getJSONArray("representations").let{a->(0 until a.length()).map{vector(a.getJSONObject(it))}})
    private fun term(f:Facet)=JSONArray(listOf(f.role,f.key,f.value)).toString()
    private fun parseTerm(s:String)=JSONArray(s).let{Facet(it.getString(0),it.getString(1),it.getString(2))}
    private fun vectorTerm(r:Representation)="representation:"+sha(r.space+"\u001f"+r.revision)
    private fun family(f:Facet)="family:"+JSONArray(listOf(f.role,f.key)).toString()
    /** These axes describe a specific observed treatment rather than all
     * unrelated tags in one multi-valued bag. A family becomes a sampling
     * dependency, not an implicit preference vote. */
    private fun contrastAxis(f:Facet):Boolean =
        f.role in setOf("treatment","composition","narrative","material","motion","acoustic") ||
        f.role=="observed"&&f.key in setOf("style","composition","material","form","narrativeperspective")
    // Catalogue discovery has measured treatment descriptors distinct from
    // identity, but not every such field is usable as a numeric predictor.
    // These axes are used only for the prospective information study, with
    // multi-valued observations abstaining rather than making an absence.
    private fun explorationTreatment(f:Facet)=contrastAxis(f)||f.role=="observed"&&f.key in
        setOf("genre","arrangement","situation","relationship","bookkind","theme")
    private fun explorationFacets(w:Work)=w.facets.filter{f->explorationTreatment(f)||
        f.role in setOf("identity","subject")&&f.key in setOf("character","series","subject","canonical-identity","identity")||
        f.role=="observed"&&f.key in setOf("artist","creator","author","performer","studio","franchise")}
        .groupBy(::family).values.mapNotNull{it.distinct().singleOrNull()}
    private fun explorationTerms(w:Work)=explorationFacets(w).map(::family).toSet()
    private fun contrastFacets(w:Work)=w.facets.filter(::contrastAxis).groupBy{family(it)}
        .values.mapNotNull{it.singleOrNull()}
    private val visualDomains=setOf("artworks","cosplays","3d assets")
    // Explicit measured narrative, motion and acoustic axes can be shared
    // across genuinely different media. A generic name/genre/style does
    // not imply the same measured concept (e.g. prose "lighting" versus
    // image lighting). Existing visual treatment remains visual-only.
    private fun typedCrossMedia(f:Facet)=f.role in setOf("narrative","motion","acoustic")
    private fun transferable(f:Facet)=contrastAxis(f)&&(
        typedCrossMedia(f)||f.role in setOf("treatment","composition","material")||
        f.role=="observed"&&f.key in setOf("style","composition","material","form"))
    private fun transferEligible(domain:String,f:Facet)=transferable(f)&&(domain in visualDomains||typedCrossMedia(f))
    private fun transferCompatible(a:String,b:String,f:Facet)=a!=b&&transferEligible(a,f)&&transferEligible(b,f)
    private fun transferDomains(db:SQLiteDatabase,domain:String,f:Facet):List<String>{
        if(!transferEligible(domain,f))return emptyList()
        if(!typedCrossMedia(f))return (visualDomains-domain).sorted()
        // Discover only domains retaining this exact typed family, never
        // map disparate or unknown label systems through a generic word.
        return db.rawQuery("SELECT DISTINCT domain FROM knowledge_terms WHERE family=? AND domain<>? ORDER BY domain",
            arrayOf(family(f),domain)).use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
    }
    private fun contrastTerm(f:Facet)="contrast:"+family(f)
    private fun transferTerm(f:Facet)="transfer:"+family(f)
    private fun sharedRepresentationTerm(key:String)="shared-native:"+key
    private fun modelTerms(w:Work):Set<String> = buildSet {
        w.representations.forEach{add(sharedRepresentationTerm(vectorTerm(it)))}
        for(f in contrastFacets(w)) {
            add(contrastTerm(f))
            if(transferEligible(w.domain,f))add(transferTerm(f))
        }
    }

    private const val PROPOSITION_PREFIX="qualitative-proposition:"
    private fun propositionFacet(f:Facet):Facet {
        require(f.role.isNotBlank()&&f.key.isNotBlank()&&f.value.isNotBlank()&&!norm(f.role).startsWith(PROPOSITION_PREFIX))
        require(listOf(f.role,f.key).all{v->v.none{it.code<32}}&&f.value.none{it.code<32&&it !in "\t\n\r"})
        return Facet(PROPOSITION_PREFIX+norm(f.role),norm(f.key),f.value.trim())
    }
    private fun isProposition(f:Facet)=f.role.startsWith(PROPOSITION_PREFIX)
    private fun keys(w:Work)=w.facets.map(::term)+w.representations.map(::vectorTerm)
    private fun contextApplies(scope:Map<String,String>,actual:Map<String,String>)=scope.all{actual[it.key]==it.value}
    private const val DATABASE_NAME="nexus-owner-knowledge.sqlite"
    // A process-lifetime helper reuses SQLite's connection pool for the
    // ordinary catalogue and review projections; never one connection per
    // original. WAL lets independent readers continue during short writes.
    private val databases=java.util.concurrent.ConcurrentHashMap<String,Db>()
    private fun Context.database():Db {
        val app=applicationContext
        val path=app.getDatabasePath(DATABASE_NAME).absolutePath
        return databases.computeIfAbsent(path){Db(app)}
    }
    private class Db(c:Context):SQLiteOpenHelper(c,DATABASE_NAME,null,11) {
        init {setWriteAheadLoggingEnabled(true)}
        override fun onCreate(db:SQLiteDatabase) {
            db.execSQL("CREATE TABLE state(revision INTEGER NOT NULL)")
            db.execSQL("INSERT INTO state VALUES(0)")
            createEvidenceIdentity(db)
            db.execSQL("CREATE TABLE works(id TEXT PRIMARY KEY,domain TEXT NOT NULL,cohort TEXT NOT NULL,descriptor TEXT NOT NULL,base_descriptor TEXT NOT NULL,changed INTEGER NOT NULL,stamp INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE facts(domain TEXT NOT NULL,term TEXT NOT NULL,work TEXT NOT NULL,PRIMARY KEY(domain,term,work))")
            db.execSQL("CREATE INDEX facts_work ON facts(work)")
            ensureSharedSpaceIndex(db)
            ensureContextIndex(db)
            db.execSQL("CREATE TABLE observed_facets(work TEXT NOT NULL,authority TEXT NOT NULL,domain TEXT NOT NULL,facets TEXT NOT NULL,receipt TEXT NOT NULL,PRIMARY KEY(work,authority))")
            db.execSQL("CREATE TABLE events(id TEXT PRIMARY KEY,revision INTEGER NOT NULL,stamp INTEGER NOT NULL,kind TEXT NOT NULL,slot TEXT NOT NULL,domain TEXT NOT NULL,work TEXT NOT NULL,score INTEGER,payload TEXT NOT NULL,active INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX event_slot ON events(slot,active,stamp)")
            ensureWithdrawalIndex(db)
            db.execSQL("CREATE TABLE slot_state(slot TEXT PRIMARY KEY,revision INTEGER NOT NULL,stamp INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE rating_aliases(alias TEXT PRIMARY KEY,exact_work TEXT NOT NULL,migration_event TEXT NOT NULL)")
            db.execSQL("CREATE INDEX event_work ON events(work,active,kind)")
            db.execSQL("CREATE INDEX event_domain ON events(domain,kind,active,revision)")
            db.execSQL("CREATE INDEX active_owner_ratings ON events(work,score,stamp) WHERE kind='rating' AND active=1 AND score IS NOT NULL")
            db.execSQL("CREATE INDEX active_owner_comparisons ON events(id) WHERE kind='comparison' AND active=1")
            db.execSQL("CREATE INDEX active_owner_comparison_relations ON events(id) WHERE kind IN ('comparison','comparison-equal') AND active=1")
            db.execSQL("CREATE INDEX active_owner_features ON events(id) WHERE kind IN ('statement','feature') AND active=1 AND score IS NOT NULL")
            db.execSQL("CREATE TABLE event_facts(term TEXT NOT NULL,event TEXT NOT NULL,PRIMARY KEY(term,event))")
            db.execSQL("CREATE TABLE comparison_works(work TEXT NOT NULL,event TEXT NOT NULL,PRIMARY KEY(work,event))")
            db.execSQL("CREATE INDEX comparison_event ON comparison_works(event)")
            db.execSQL("CREATE TABLE changed(domain TEXT NOT NULL,term TEXT NOT NULL,revision INTEGER NOT NULL,PRIMARY KEY(domain,term))")
            db.execSQL("CREATE INDEX changed_revision ON changed(domain,revision)")
            // Ordinary evidence and its exact dependency index stay here;
            // the concluded Knowledge authority is a different file.
            db.execSQL("CREATE TABLE knowledge_terms(domain TEXT NOT NULL,term TEXT NOT NULL,family TEXT NOT NULL,revision INTEGER NOT NULL,PRIMARY KEY(domain,term))")
            db.execSQL("CREATE INDEX knowledge_term_revision ON knowledge_terms(revision,domain,term)")
            ensureContrastIndex(db)
            NexusPreferenceTiers.install(db)

        }
        private fun ensureWithdrawalIndex(db:SQLiteDatabase){
            db.execSQL("CREATE INDEX IF NOT EXISTS exact_rating_withdrawals ON events(revision) WHERE kind='rating' AND score IS NULL AND substr(work,1,4)='sha:'")
        }
        private fun ensureSharedSpaceIndex(db:SQLiteDatabase){
            // Exact term first; discovering domains with a compatible native
            // producer space never scans unrelated Library observations.
            db.execSQL("CREATE INDEX IF NOT EXISTS facts_native_term_domain ON facts(term,domain,work) WHERE term LIKE 'representation:%'")
        }
        private fun ensureContextIndex(db:SQLiteDatabase){
            db.execSQL("CREATE INDEX IF NOT EXISTS work_changed_domain ON works(domain,changed,id)")
        }
        private fun ensureContrastIndex(db:SQLiteDatabase){
            db.execSQL("CREATE INDEX IF NOT EXISTS knowledge_term_family ON knowledge_terms(domain,family,revision DESC,term)")
            db.execSQL("CREATE INDEX IF NOT EXISTS knowledge_term_cross_family ON knowledge_terms(family,domain,term)")
        }
        private fun refreshContrastDependencies(db:SQLiteDatabase){
            val related=linkedSetOf<Pair<String,String>>()
            db.rawQuery("SELECT domain,term FROM knowledge_terms",null).use{q->
                while(q.moveToNext()){
                    val d=q.getString(0);val f=parseTerm(q.getString(1))
                    if(contrastAxis(f))related.add(d to contrastTerm(f))
                    for(other in transferDomains(db,d,f))related.add(other to transferTerm(f))
                }
            }
            if(related.isEmpty())return
            val rev=Math.addExact(db.rawQuery("SELECT revision FROM state",null).use{q->q.moveToFirst();q.getLong(0)},1L)
            for((d,k)in related)db.execSQL("INSERT OR REPLACE INTO changed(domain,term,revision) VALUES(?,?,?)",arrayOf<Any>(d,k,rev))
            db.execSQL("UPDATE state SET revision=?",arrayOf(rev))
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
            require(oldVersion in 1..10&&newVersion==11){"Unsupported preference evidence migration"}
            if(oldVersion<8)upgradeEvidenceV8(db,oldVersion)
            db.execSQL("CREATE INDEX IF NOT EXISTS active_owner_comparison_relations ON events(id) WHERE kind IN ('comparison','comparison-equal') AND active=1")
            NexusPreferenceTiers.install(db)
        }
        private fun upgradeEvidenceV8(db:SQLiteDatabase,oldVersion:Int) {
            ensureSharedSpaceIndex(db)
            ensureContextIndex(db)
            // v6 already performed the one authorized signed-scale reset.
            // New model dependencies must never reset ratings a second time.
            if(oldVersion>=6){ensureContrastIndex(db);return}
            ensureWithdrawalIndex(db)
            if(oldVersion>=3){ensureContrastIndex(db);refreshContrastDependencies(db);resetOldRatingEvidence(db);return}
            // Published v1 editions evolved before the schema version
            // advanced. Add only missing structures; never erase events,
            // source descriptors, learned observations or owner ratings.
            createEvidenceIdentity(db)
            db.execSQL("CREATE TABLE IF NOT EXISTS slot_state(slot TEXT PRIMARY KEY,revision INTEGER NOT NULL,stamp INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS rating_aliases(alias TEXT PRIMARY KEY,exact_work TEXT NOT NULL,migration_event TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS event_facts(term TEXT NOT NULL,event TEXT NOT NULL,PRIMARY KEY(term,event))")
            db.execSQL("CREATE TABLE IF NOT EXISTS comparison_works(work TEXT NOT NULL,event TEXT NOT NULL,PRIMARY KEY(work,event))")
            db.execSQL("CREATE INDEX IF NOT EXISTS comparison_event ON comparison_works(event)")
            db.execSQL("CREATE TABLE IF NOT EXISTS knowledge_terms(domain TEXT NOT NULL,term TEXT NOT NULL,family TEXT NOT NULL,revision INTEGER NOT NULL,PRIMARY KEY(domain,term))")
            db.execSQL("CREATE INDEX IF NOT EXISTS knowledge_term_revision ON knowledge_terms(revision,domain,term)")
            ensureContrastIndex(db)
            db.execSQL("CREATE INDEX IF NOT EXISTS active_owner_ratings ON events(work,score,stamp) WHERE kind='rating' AND active=1 AND score IS NOT NULL")
            db.execSQL("CREATE INDEX IF NOT EXISTS active_owner_comparisons ON events(id) WHERE kind='comparison' AND active=1")
            db.execSQL("CREATE INDEX IF NOT EXISTS active_owner_features ON events(id) WHERE kind IN ('statement','feature') AND active=1 AND score IS NOT NULL")
            // Reconstruct fences from actual stored event timestamps. Earlier
            // schemas did not retain a separate retraction timestamp: keep
            // the inactive bit, and use current revision as a conservative
            // synchronization fence (not a fabricated historical event).
            db.execSQL("CREATE INDEX IF NOT EXISTS event_slot_chronology ON events(slot,stamp DESC,revision DESC)")
            db.execSQL("""INSERT OR IGNORE INTO slot_state(slot,revision,stamp)
                SELECT e.slot,CASE WHEN e.active=1 THEN e.revision ELSE (SELECT revision FROM state) END,e.stamp
                FROM events e WHERE e.id=(SELECT x.id FROM events x WHERE x.slot=e.slot ORDER BY x.stamp DESC,x.revision DESC LIMIT 1)""")
            rebuildLegacyComparisons(db)
            // Direct source evidence and opaque revision bindings were
            // already genuine persisted events. Rebuild only missing index
            // links, never synthesize an active owner judgment.
            db.rawQuery("SELECT id,kind,payload,work FROM events WHERE kind IN ('statement','feature','proposition') OR (kind='rating' AND id LIKE 'cloud-alias-migration:%') ORDER BY revision",null).use{q->
                while(q.moveToNext()){
                    val id=q.getString(0);val kind=q.getString(1);val p=JSONObject(q.getString(2))
                    if(kind=="rating"){
                        val alias=p.optString("migratedFrom")
                        if(alias.isNotBlank()){
                            val exact=q.getString(3);require(exact.startsWith("sha:")&&rawSha.matches(exact.substring(4)))
                            db.execSQL("INSERT OR IGNORE INTO rating_aliases(alias,exact_work,migration_event) VALUES(?,?,?)",arrayOf(alias,exact,id))
                            db.rawQuery("SELECT exact_work FROM rating_aliases WHERE alias=?",arrayOf(alias)).use{r->require(r.moveToFirst()&&r.getString(0)==exact)}
                        }
                    }else {
                        val f=facet(p.getJSONObject("facet"))
                        db.execSQL("INSERT OR IGNORE INTO event_facts(term,event) VALUES(?,?)",arrayOf(term(if(kind=="proposition")propositionFacet(f)else f),id))
                    }
                }
            }
            // Existing changed terms are the actual persisted dependency
            // record. Reconstruct the effective family maxima from those,
            // not from Library ownership or an inferred score.
            val terms=db.rawQuery("SELECT domain,term,revision FROM changed WHERE term LIKE '[%'",null).use{q->
                buildList{while(q.moveToNext())add(Triple(q.getString(0),q.getString(1),q.getLong(2)))}
            }
            for((domain,k,rev) in terms){
                val f=parseTerm(k);val related=family(f)
                db.execSQL("INSERT OR IGNORE INTO knowledge_terms(domain,term,family,revision) VALUES(?,?,?,?)",arrayOf<Any>(domain,k,related,rev))
                db.execSQL("UPDATE knowledge_terms SET family=?,revision=? WHERE domain=? AND term=? AND revision<?",arrayOf<Any>(related,rev,domain,k,rev))
                db.execSQL("INSERT OR IGNORE INTO changed(domain,term,revision) VALUES(?,?,?)",arrayOf<Any>(domain,related,rev))
                db.execSQL("UPDATE changed SET revision=? WHERE domain=? AND term=? AND revision<?",arrayOf<Any>(rev,domain,related,rev))
            }
            refreshContrastDependencies(db)
            // The old concluded projection, if present, migrates separately
            // in prepareKnowledge only after the new file commits.
            resetOldRatingEvidence(db)
        }
        /** One intentional scale transition. Never convert an old overall
         * score, feature appreciation score or numeric owner opinion into
         * signed ratings. Keep qualitative assertions, ordinal choices,
         * consumption observations, observed facts and technical quality. */
        private fun resetOldRatingEvidence(db:SQLiteDatabase){
            val rev=Math.addExact(db.rawQuery("SELECT revision FROM state",null).use{q->q.moveToFirst();q.getLong(0)},1L)
            // Preserve explicit recommendation/presentation actions: these
            // are documented binary relevance statements, not media scores.
            // Their prior zero encoded the actual Dismiss action, not neutral.
            db.execSQL("UPDATE events SET score=-100 WHERE kind='statement' AND domain='recommendations' AND id LIKE 'suggestion-relevance:%' AND score=0")
            db.execSQL("CREATE TEMP TABLE rating_reset_event(id TEXT PRIMARY KEY,slot TEXT NOT NULL)")
            db.execSQL("""INSERT INTO rating_reset_event SELECT id,slot FROM events WHERE kind='rating' OR
                (kind='statement' AND NOT (domain='recommendations' AND (id LIKE 'suggestion-relevance:%' OR id LIKE 'local-interest:%' OR id LIKE 'legacy:local-interest:%')))""")
            db.rawQuery("SELECT id,slot,payload FROM events WHERE kind='feature'",null).use{q->
                while(q.moveToNext()){
                    val technical=runCatching{JSONObject(q.getString(2)).getJSONObject("facet").getString("role")=="owner-quality-dimension"}.getOrDefault(false)
                    if(!technical)db.execSQL("INSERT OR IGNORE INTO rating_reset_event VALUES(?,?)",arrayOf(q.getString(0),q.getString(1)))
                }
            }
            db.execSQL("DELETE FROM event_facts WHERE event IN (SELECT id FROM rating_reset_event)")
            db.execSQL("DELETE FROM comparison_works WHERE event IN (SELECT id FROM rating_reset_event)")
            db.execSQL("DELETE FROM events WHERE id IN (SELECT id FROM rating_reset_event)")
            db.execSQL("DELETE FROM slot_state WHERE slot IN (SELECT slot FROM rating_reset_event)")
            db.execSQL("DROP TABLE rating_reset_event")
            db.execSQL("DELETE FROM rating_aliases")
            // Reissue all concluded dependencies against the surviving
            // evidence. A native/SQLite Knowledge predecessor cannot serve
            // old numerical conclusions under the new evidence revision.
            db.execSQL("UPDATE changed SET revision=?",arrayOf(rev))
            db.execSQL("UPDATE knowledge_terms SET revision=?",arrayOf(rev))
            db.execSQL("UPDATE state SET revision=?",arrayOf(rev))
        }
        private fun createEvidenceIdentity(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS evidence_identity(id TEXT PRIMARY KEY NOT NULL)")
            if(!db.rawQuery("SELECT 1 FROM evidence_identity LIMIT 1",null).use{it.moveToFirst()})
                db.execSQL("INSERT INTO evidence_identity(id) VALUES(?)",arrayOf(java.util.UUID.randomUUID().toString()))
        }
        private data class LegacyPair(val id:String,val oldSlot:String,val slot:String,val a:String,val b:String,
            val revision:Long,val stamp:Long,val active:Boolean)
        private fun rebuildLegacyComparisons(db:SQLiteDatabase){
            val pairs=db.rawQuery("SELECT id,slot,payload,revision,stamp,active FROM events WHERE kind IN ('comparison','comparison-equal')",null).use{q->
                buildList{while(q.moveToNext()){
                    val p=JSONObject(q.getString(2));val a=workKey(work(p.getJSONObject("preferred")))
                    val b=workKey(work(p.getJSONObject("other")))
                    require(a!=b)
                    val scope=p.optJSONObject("context")?.let{j->canonicalContext(j.keys().asSequence().associateWith{j.getString(it)})}.orEmpty()
                    val slot="comparison:"+sha(listOf(a,b).sorted().joinToString(":")+JSONObject(scope))
                    add(LegacyPair(q.getString(0),q.getString(1),slot,a,b,q.getLong(3),q.getLong(4),q.getInt(5)!=0))
                }}
            }
            val changedWorks=linkedSetOf<String>()
            for((slot,history) in pairs.groupBy{it.slot}){
                if(history.any{it.oldSlot!=slot}){
                    val latest=history.maxWithOrNull(compareBy({it.stamp},{it.revision}))!!
                    val fences=(history.map{it.oldSlot}+slot).distinct().mapNotNull{old->
                        db.rawQuery("SELECT revision,stamp FROM slot_state WHERE slot=?",arrayOf(old)).use{q->
                            if(q.moveToFirst())q.getLong(0) to q.getLong(1)else null
                        }
                    }
                    val revision=max(latest.revision,fences.maxOfOrNull{it.first}?:0)
                    val stamp=max(latest.stamp,fences.maxOfOrNull{it.second}?:0)
                    db.execSQL("INSERT OR REPLACE INTO slot_state(slot,revision,stamp) VALUES(?,?,?)",arrayOf<Any>(slot,revision,stamp))
                    for(event in history){
                        // No previously inactive event is ever reactivated.
                        // A later actual event (even retracted) supersedes an
                        // older active event encoded under legacy pair slot.
                        if(event.active&&event.id!=latest.id){
                            db.execSQL("UPDATE events SET active=0 WHERE id=?",arrayOf(event.id))
                            changedWorks+=event.a;changedWorks+=event.b
                        }
                        if(event.oldSlot!=slot)db.execSQL("UPDATE events SET slot=? WHERE id=?",arrayOf(slot,event.id))
                    }
                }
                for(event in history){
                    // These are derived indexes. Rebuild exact pair links
                    // from the immutable payload and current descriptors,
                    // not any obsolete historical facet attribution.
                    db.execSQL("DELETE FROM comparison_works WHERE event=?",arrayOf(event.id))
                    db.execSQL("DELETE FROM event_facts WHERE event=?",arrayOf(event.id))
                    for(id in listOf(event.a,event.b)){
                        db.execSQL("INSERT OR IGNORE INTO comparison_works(work,event) VALUES(?,?)",arrayOf(id,event.id))
                        last(db,id)?.facets?.forEach{f->db.execSQL("INSERT OR IGNORE INTO event_facts(term,event) VALUES(?,?)",
                            arrayOf(term(f),event.id))}
                    }
                }
            }
            // A structural reconciliation may remove a duplicated *active*
            // ordinal contribution. Invalidate its genuine dependencies with
            // an internal storage revision only, without an owner event.
            if(changedWorks.isNotEmpty()){
                val r=Math.addExact(revision(db),1)
                changedWorks.forEach{id->last(db,id)?.let{changed(db,it,r)}}
                db.execSQL("UPDATE state SET revision=?",arrayOf(r))
            }
        }
    }
    private const val KNOWLEDGE_NAME="nexus-owner-conclusions.sqlite"
    private const val KNOWLEDGE_SCHEMA="asterion.owner-conclusions.sqlite/1"
    private val knowledgeDatabases=java.util.concurrent.ConcurrentHashMap<String,KnowledgeDb>()
    private fun Context.knowledgeDb():SQLiteDatabase {
        val app=applicationContext
        return knowledgeDatabases.computeIfAbsent(app.getDatabasePath(KNOWLEDGE_NAME).absolutePath){KnowledgeDb(app)}.writableDatabase
    }
    /** One private typed authority containing concluded knowledge only.
     * Raw originals, labels, embeddings, evidence events and facts do not
     * occur in this file. References resolve via the separate evidence store. */
    private class KnowledgeDb(c:Context):SQLiteOpenHelper(c,KNOWLEDGE_NAME,null,2){
        init{setWriteAheadLoggingEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE authority(id TEXT PRIMARY KEY NOT NULL,schema_name TEXT NOT NULL)")
            db.execSQL("CREATE TABLE conclusions(domain TEXT NOT NULL,scope TEXT NOT NULL,term TEXT NOT NULL,dependency INTEGER NOT NULL,issued_revision INTEGER NOT NULL,conclusion TEXT,PRIMARY KEY(domain,scope,term))")
            db.execSQL("CREATE INDEX conclusions_scope ON conclusions(domain,scope,dependency)")
            db.execSQL("CREATE TABLE development_cursor(singleton INTEGER PRIMARY KEY CHECK(singleton=1),dependency INTEGER NOT NULL,domain TEXT NOT NULL,term TEXT NOT NULL)")
            modeTable(db)
        }
        private fun modeTable(db:SQLiteDatabase){db.execSQL("CREATE TABLE storage_state(singleton INTEGER PRIMARY KEY CHECK(singleton=1),native INTEGER NOT NULL,native_revision TEXT,retry_after INTEGER NOT NULL)")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){require(oldVersion==1&&newVersion==2);modeTable(db)}
    }
    private fun evidenceIdentity(db:SQLiteDatabase)=db.rawQuery("SELECT id FROM evidence_identity",null).use{
        check(it.moveToFirst());it.getString(0)
    }
    private data class StorageState(val native:Boolean,val nativeRevision:String?,val retryAfter:Long)
    private fun storage(k:SQLiteDatabase,id:String):StorageState {
        if(knowledgeIdentity(k)!=id)return StorageState(false,null,0)
        return k.rawQuery("SELECT native,native_revision,retry_after FROM storage_state WHERE singleton=1",null).use{
            if(it.moveToFirst())StorageState(it.getInt(0)!=0,if(it.isNull(1))null else it.getString(1),it.getLong(2))else StorageState(false,null,0)
        }
    }
    private fun authorityState(c:Context,db:SQLiteDatabase):JSONObject {
        val id=evidenceIdentity(db);val mode=storage(c.knowledgeDb(),id)
        return JSONObject().put("knowledgeAuthority",id).put("knowledgeSchema",if(mode.native)NexusOwnerKnowledgeNative.SCHEMA else KNOWLEDGE_SCHEMA)
            .put("nativeKnowledgeRevision",if(mode.native)mode.nativeRevision else JSONObject.NULL).put("ratingScale",PersonalRating.SCHEMA).put("revision",revision(db))
    }
    fun authorityState(c:Context):JSONObject=read(c){authorityState(c,it)}
    private fun verifyAuthority(db:SQLiteDatabase,expected:String?){
        if(expected!=null&&expected!=evidenceIdentity(db))throw IllegalStateException("PREFERENCE_AUTHORITY_CONFLICT")
    }
    private fun knowledgeIdentity(db:SQLiteDatabase):String?=db.rawQuery("SELECT id,schema_name FROM authority",null).use{
        if(it.moveToFirst()){require(it.getString(1)==KNOWLEDGE_SCHEMA);it.getString(0)}else null
    }
    private fun bindKnowledge(db:SQLiteDatabase,id:String){
        if(knowledgeIdentity(db)==id)return
        // A replaced/restored evidence authority must never inherit a
        // coincidentally numbered conclusion from another owner/database.
        db.execSQL("DELETE FROM conclusions");db.execSQL("DELETE FROM development_cursor");db.execSQL("DELETE FROM storage_state");db.execSQL("DELETE FROM authority")
        db.execSQL("INSERT INTO authority(id,schema_name) VALUES(?,?)",arrayOf(id,KNOWLEDGE_SCHEMA))
    }
    private inline fun <T> knowledgeTransaction(db:SQLiteDatabase,block:()->T):T{
        db.beginTransactionNonExclusive()
        try{val result=block();db.setTransactionSuccessful();return result}finally{db.endTransaction()}
    }
    private fun prepareKnowledge(c:Context){
        // Migration order is intentionally evidence lock -> independent
        // Knowledge transaction -> old table removal. A crash before
        // removal repeats an idempotent copy; no evidence is lost.
        val k=c.knowledgeDb()
        val ready=read(c){e->knowledgeIdentity(k)==evidenceIdentity(e)&&
            !e.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='knowledge_projection'",null).use{it.moveToFirst()}}
        if(ready)return
        write(c){e->
            val id=evidenceIdentity(e)
            val legacy=e.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='knowledge_projection'",null).use{it.moveToFirst()}
            knowledgeTransaction(k){
                bindKnowledge(k,id)
                if(legacy)e.rawQuery("SELECT domain,scope,term,dependency,issued_revision,conclusion FROM knowledge_projection",null).use{q->
                    while(q.moveToNext()){
                        val domain=q.getString(0);val term=q.getString(2);val dependency=q.getLong(3);val issued=q.getLong(4)
                        if(dependency!=conclusionDependency(e,domain,term)||issued>revision(e))continue
                        val cv=ContentValues().apply{put("domain",domain);put("scope",q.getString(1));put("term",term)
                            put("dependency",dependency);put("issued_revision",issued)
                            if(q.isNull(5))putNull("conclusion")else put("conclusion",q.getString(5))}
                        k.insertWithOnConflict("conclusions",null,cv,SQLiteDatabase.CONFLICT_IGNORE)
                    }
                }
            }
            if(legacy)e.execSQL("DROP TABLE knowledge_projection")
        }
    }
    private inline fun <T> read(c:Context,block:(SQLiteDatabase)->T):T {
        val db=c.database().readableDatabase
        // Every returned page/estimate must be bound to one coherent
        // generation, not metadata from before a correction and a revision
        // from after it. Optimistically retry short reads; use a transaction
        // only if concurrent corrections repeatedly race the projection.
        repeat(3){
            val before=revision(db)
            val result=block(db)
            if(before==revision(db))return result
        }
        db.beginTransactionNonExclusive()
        try {
            val result=block(db);db.setTransactionSuccessful();return result
        }finally{db.endTransaction()}
    }
    private inline fun <T> write(c:Context,block:(SQLiteDatabase)->T):T {
        val db=c.database().writableDatabase
        db.beginTransactionNonExclusive()
        try { val result=block(db);db.setTransactionSuccessful();return result } finally {db.endTransaction()}
    }
    // Derived tier queries stay inside the existing owner evidence database
    // and share its consistency/transaction boundary. They never submit events.
    internal fun <T> tierRead(c:Context,block:(SQLiteDatabase)->T):T=read(c,block)
    internal fun <T> tierWrite(c:Context,block:(SQLiteDatabase)->T):T=write(c,block)
    private fun revision(db:SQLiteDatabase)=db.rawQuery("SELECT revision FROM state",null).use{it.moveToFirst();it.getLong(0)}
    fun revision(c:Context)=read(c,::revision)
    /** Numeric forecast support changes only on genuine owner rating
     * events, not descriptor reconciliation or previous predictions. */
    fun genuineRatingRevision(c:Context):Long=read(c){db->
        db.rawQuery("SELECT COALESCE(MAX(revision),0) FROM events WHERE kind='rating'",null).use{q->if(q.moveToFirst())q.getLong(0)else 0L}
    }
    /** Direct currently active exact owner ratings; no estimates or usage
     * inference. The cursor is an original identity, not a catalogue page. */
    internal data class ExactCurrentRating(val sha:String,val eventId:String,val score:Int,val observedAt:Long)
    internal fun exactCurrentRatings(c:Context,after:String,limit:Int):List<ExactCurrentRating> = read(c){db->
        require(limit>0)
        db.rawQuery("""SELECT work,id,score,stamp FROM events WHERE kind='rating' AND active=1
            AND score IS NOT NULL AND length(work)=68 AND substr(work,1,4)='sha:' AND work>?
            ORDER BY work LIMIT ?""",arrayOf("sha:"+after,limit.toString())).use{q->
            buildList{while(q.moveToNext()){
                val sha=q.getString(0).removePrefix("sha:")
                if(rawSha.matches(sha))add(ExactCurrentRating(sha,q.getString(1),q.getInt(2),q.getLong(3)))
            }}
        }
    }
    /** Exact active personal ratings for independently identified original
     * bytes. Query only the verified provenance frontier (not every Library
     * rating). Batches stay below SQLite's variable budget; no evidence or
     * rating is generated by a read. */
    internal fun exactCurrentRatings(c:Context,originals:Collection<String>):Map<String,ExactCurrentRating> = read(c){db->
        require(originals.all(rawSha::matches))
        buildMap{
            for(page in originals.distinct().chunked(400)){
                val placeholders=page.joinToString(","){"?"}
                db.rawQuery("""SELECT work,id,score,stamp FROM events WHERE kind='rating' AND active=1
                    AND score IS NOT NULL AND work IN ($placeholders) ORDER BY work,stamp DESC,id""",
                    page.map{"sha:$it"}.toTypedArray()).use{q->
                    while(q.moveToNext()){
                        val sha=q.getString(0).removePrefix("sha:")
                        if(sha !in this)put(sha,ExactCurrentRating(sha,q.getString(1),q.getInt(2),q.getLong(3)))
                    }
                }
            }
        }
    }
    data class GalleryRatingSupport(val revision:Long,val exactCohorts:Map<String,Long>,val genuineEvidence:Boolean=exactCohorts.values.any{it>0L})
    /** A descriptor correction can move existing genuine owner judgements
     * into a different domain without adding another rating event. Exclude
     * unresolved cloud aliases from cross-original support. */
    fun galleryRatingSupport(c:Context):GalleryRatingSupport=read(c){db->
        val revision=db.rawQuery("SELECT COALESCE(MAX(revision),0) FROM events WHERE kind IN ('rating','feature','comparison','comparison-equal','statement')",null).use{q->if(q.moveToFirst())q.getLong(0)else 0L}
        val genuine=db.rawQuery("""SELECT 1 FROM events WHERE active=1 AND
            ((kind IN ('rating','feature','statement') AND score BETWEEN -100 AND 100) OR kind='comparison') LIMIT 1""",null).use{it.moveToFirst()}
        val cohorts=db.rawQuery("""SELECT w.domain,COUNT(DISTINCT w.cohort) FROM works w
            JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1
            WHERE w.id LIKE 'sha:%' AND length(w.id)=68 AND e.score BETWEEN -100 AND 100
            GROUP BY w.domain ORDER BY w.domain""",null).use{q->buildMap{while(q.moveToNext())put(q.getString(0),q.getLong(1))}}
        GalleryRatingSupport(revision,cohorts,genuine)
    }


    private fun last(db:SQLiteDatabase,id:String):Work?=db.rawQuery("SELECT descriptor FROM works WHERE id=?",arrayOf(id)).use{
        if(it.moveToFirst())work(JSONObject(it.getString(0)))else null
    }
    internal fun affectedTerms(work:Work,ownerEvidence:Boolean):Set<String> {
        val w=canonical(work)
        return if(ownerEvidence)(keys(w)+listOf("work:"+workKey(w),"cohort:"+w.cohort)).toSet()
        else setOf("work:"+workKey(w))
    }
    private fun hasOwnerEvidence(db:SQLiteDatabase,id:String):Boolean {
        if(db.rawQuery("SELECT 1 FROM events WHERE work=? AND active=1 AND kind IN ('rating','feature') AND score IS NOT NULL LIMIT 1",arrayOf(id)).use{it.moveToFirst()})return true
        return db.rawQuery("""SELECT 1 FROM comparison_works cw JOIN events e ON cw.event=e.id
            WHERE cw.work=? AND e.kind='comparison' AND e.active=1 LIMIT 1""",arrayOf(id)).use{it.moveToFirst()}
    }
    private fun changed(db:SQLiteDatabase,w:Work,r:Long,ownerEvidence:Boolean=true) {
        affectedTerms(w,ownerEvidence).forEach{readTermChanged(db,w.domain,it,r)}
        if(ownerEvidence&&hasConsumption(db,workKey(w)))readTermChanged(db,w.domain,"consumption-calibration",r)
    }
    private fun changedFacet(db:SQLiteDatabase,domain:String,f:Facet,r:Long)=readTermChanged(db,domain,term(f),r)
    private fun readTermChanged(db:SQLiteDatabase,domain:String,k:String,r:Long) {
        db.execSQL("INSERT OR REPLACE INTO changed(domain,term,revision) VALUES(?,?,?)",arrayOf<Any>(domain,k,r))
        if(k.startsWith("representation:")){
            // A genuine owner judgment or corrected representation dirties
            // only other domains that actually retain this exact space.
            val peers=db.rawQuery("SELECT DISTINCT domain FROM facts WHERE term=? AND term LIKE 'representation:%' AND domain<>?",
                arrayOf(k,domain)).use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
            for(other in peers)db.execSQL("INSERT OR REPLACE INTO changed(domain,term,revision) VALUES(?,?,?)",
                arrayOf<Any>(other,sharedRepresentationTerm(k),r))
        }
        if(k.startsWith("[")){
            val observed=parseTerm(k)
            val related=family(observed)
            if(contrastAxis(observed))db.execSQL("INSERT OR REPLACE INTO changed(domain,term,revision) VALUES(?,?,?)",
                arrayOf<Any>(domain,contrastTerm(observed),r))
            for(other in transferDomains(db,domain,observed)){
                db.execSQL("INSERT OR REPLACE INTO changed(domain,term,revision) VALUES(?,?,?)",
                    arrayOf<Any>(other,transferTerm(observed),r))
            }
            db.execSQL("INSERT OR REPLACE INTO knowledge_terms(domain,term,family,revision) VALUES(?,?,?,?)",arrayOf<Any>(domain,k,related,r))
            // A new rated alternative on the same axis changes contrast
            // evidence for sibling values, including those absent from it.
            db.execSQL("INSERT OR REPLACE INTO changed(domain,term,revision) VALUES(?,?,?)",arrayOf<Any>(domain,related,r))
        }
    }
    internal fun preserveCohort(identity:String,prior:String?,incoming:String):String {
        // A verified group learned from an extractor must survive later
        // rating-only callbacks. A shared unknown group is conservative; a
        // default exact SHA never breaks that group into independent copies.
        fun unknown(value:String?)=value==null||value==identity||value=="visual:unlocalized"||value.startsWith("unknown:")
        if(!unknown(prior))return checkNotNull(prior)
        if(!unknown(incoming))return incoming
        if(prior!=null&&prior!=identity)return prior
        return incoming
    }
    private fun merge(db:SQLiteDatabase,w:Work,r:Long,stamp:Long,replace:Boolean=false,remove:Pair<String,String>?=null):Work {
        val id=workKey(w); val old=last(db,id)
        val oldStamp=db.rawQuery("SELECT stamp FROM works WHERE id=?",arrayOf(id)).use{if(it.moveToFirst())it.getLong(0)else Long.MIN_VALUE}
        val descriptive=!(w.domain=="library"&&old!=null&&old.domain!="library")
        val fresh=old==null||((stamp>=oldStamp||old.domain=="library")&&descriptive)
        val priorBase=db.rawQuery("SELECT base_descriptor FROM works WHERE id=?",arrayOf(id)).use{
            if(it.moveToFirst())work(JSONObject(it.getString(0)))else null
        }
        val promoted=priorBase?.domain=="library"&&w.domain!="library"
        val chosen=if(promoted&&!replace)priorBase!!.copy(domain=w.domain)
            else if(fresh&&replace||promoted) w else priorBase ?: w
        val base=chosen.copy(cohort=preserveCohort(chosen.identity,old?.cohort,w.cohort))
        val observed=db.rawQuery("SELECT facets FROM observed_facets WHERE work=? AND domain=?",arrayOf(id,base.domain)).use{q->
            buildList{while(q.moveToNext()){val a=JSONArray(q.getString(0));for(i in 0 until a.length())add(facet(a.getJSONObject(i)))}}
        }
        val vectors=((old?.representations.orEmpty()+w.representations).distinctByLatest{it.space to it.revision})
            .filterNot{remove!=null&&(it.space to it.revision)==remove}
        // Descriptor correction is separate from rating: retain exact native
        // vectors, and never let a late-delivered older rating undo the correction.
        val next=canonical(base.copy(facets=(base.facets+observed).distinct(),representations=vectors))
        if(old==next&&base.copy(representations=emptyList())==priorBase&&!(replace&&fresh&&stamp>oldStamp))return next
        // An unlabeled observation can change this work's estimate but
        // does not modify the trained neighbourhood of other candidates.
        // Broad term/model invalidation requires genuine active feedback.
        val labelled=hasOwnerEvidence(db,id)
        old?.let{changed(db,it,r,labelled)}
        if(old!=null&&labelled){
            // A feature judgment can name a manually chosen facet not
            // present among the original's extracted facts. Changes to its
            // source scope/cohort must still dirty that exact contribution.
            db.rawQuery("SELECT ef.term FROM event_facts ef JOIN events e ON ef.event=e.id WHERE e.work=? AND e.active=1 AND e.kind='feature' AND e.score IS NOT NULL",arrayOf(id)).use{q->
                while(q.moveToNext()){readTermChanged(db,old.domain,q.getString(0),r);readTermChanged(db,next.domain,q.getString(0),r)}
            }
        }
        changed(db,next,r,labelled)
        db.execSQL("INSERT OR REPLACE INTO works(id,domain,cohort,descriptor,base_descriptor,changed,stamp) VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any>(id,next.domain,next.cohort,workJson(next).toString(),workJson(base.copy(representations=emptyList())).toString(),r,if(replace&&fresh)stamp else if(old==null)stamp else oldStamp))
        db.execSQL("DELETE FROM facts WHERE work=?",arrayOf(id))
        keys(next).distinct().forEach{db.execSQL("INSERT INTO facts(domain,term,work) VALUES(?,?,?)",arrayOf(next.domain,it,id))}
        db.rawQuery("SELECT cw.event FROM comparison_works cw JOIN events e ON cw.event=e.id WHERE cw.work=? AND e.active=1",arrayOf(id)).use{q->
            while(q.moveToNext())refreshComparisonTerms(db,q.getString(0),r)
        }
        return next
    }
    private fun refreshComparisonTerms(db:SQLiteDatabase,event:String,r:Long){
        val pair=db.rawQuery("SELECT work FROM comparison_works WHERE event=?",arrayOf(event)).use{q->
            buildList{while(q.moveToNext())last(db,q.getString(0))?.let(::add)}
        }
        if(pair.size!=2)return
        db.execSQL("DELETE FROM event_facts WHERE event=?",arrayOf(event))
        pair.flatMap{w->w.facets.map{w.domain to it}}.distinct().forEach{(domain,f)->
            db.execSQL("INSERT OR IGNORE INTO event_facts(term,event) VALUES(?,?)",arrayOf(term(f),event))
            changedFacet(db,domain,f,r)
        }
    }
    private fun <T,K> List<T>.distinctByLatest(key:(T)->K)=asReversed().distinctBy(key).asReversed()
    private fun submit(c:Context,eventId:String,stamp:Long,kind:String,slot:String,domain:String,key:String,score:Int?,
        payload:JSONObject,expectedRevision:Long?=null,preferExistingOnTie:Boolean=false,expectedAuthority:String?=null,apply:(SQLiteDatabase,Long,Boolean)->Unit):Long {
        require(eventId.isNotBlank()&&(stamp>0||stamp==0L&&score!=null&&(kind in setOf("rating","feature")||kind=="statement"&&eventId.startsWith("legacy:")))&&(score==null||PersonalRating.isScore(score)))
        val encoded=payload.toString()
        return write(c){db->
            verifyAuthority(db,expectedAuthority)
            db.rawQuery("SELECT revision,payload,kind,slot,score,stamp FROM events WHERE id=?",arrayOf(eventId)).use{q->
                if(q.moveToFirst()){
                    require(q.getString(1)==encoded&&q.getString(2)==kind&&q.getString(3)==slot&&
                        (if(q.isNull(4))null else q.getInt(4))==score&&q.getLong(5)==stamp){"Preference event ID collision"}
                    return@write q.getLong(0)
                }
            }
            if(kind=="rating"&&db.rawQuery("SELECT 1 FROM rating_aliases WHERE alias=?",arrayOf(key)).use{it.moveToFirst()})
                throw IllegalStateException("PREFERENCE_ALIAS_BOUND")
            val latest=revision(db)
            val previous=db.rawQuery("SELECT revision,stamp FROM slot_state WHERE slot=?",arrayOf(slot)).use{
                if(it.moveToFirst())it.getLong(0) to it.getLong(1) else null
            }
            if(expectedRevision!=null&&(expectedRevision>latest||(previous?.first?:0)>expectedRevision))
                throw IllegalStateException("PREFERENCE_REVISION_CONFLICT")
            val r=Math.addExact(latest,1)
            val effective=previous==null||stamp>previous.second||stamp==previous.second&&!preferExistingOnTie
            if(effective){
                db.execSQL("UPDATE events SET active=0 WHERE slot=? AND active=1",arrayOf(slot))
                db.execSQL("INSERT OR REPLACE INTO slot_state(slot,revision,stamp) VALUES(?,?,?)",arrayOf<Any>(slot,r,stamp))
            }
            apply(db,r,effective)
            val cv=ContentValues().apply{put("id",eventId);put("revision",r);put("stamp",stamp);put("kind",kind);put("slot",slot)
                put("domain",domain);put("work",key);if(score==null)putNull("score")else put("score",score);put("payload",encoded);put("active",if(effective)1 else 0)}
            db.insertOrThrow("events",null,cv)
            if(kind in setOf("statement","feature","proposition")){
                val f=facet(payload.getJSONObject("facet"))
                db.execSQL("INSERT INTO event_facts(term,event) VALUES(?,?)",
                    arrayOf(term(if(kind=="proposition")propositionFacet(f)else f),eventId))
            }
            if(kind in setOf("comparison","comparison-equal")&&effective){
                listOf("preferred","other").forEach{k->db.execSQL("INSERT INTO comparison_works(work,event) VALUES(?,?)",
                    arrayOf(workKey(work(payload.getJSONObject(k))),eventId))}
                refreshComparisonTerms(db,eventId,r)
            }
            db.execSQL("UPDATE state SET revision=?",arrayOf(r))
            r
        }
    }
    /** A real earlier judgement may arrive after an asynchronous usage
     * sample. That sample cannot help train this or a later judgement.
     * Remove only the affected factual representation, preserving its
     * immutable event and the actual rating/descriptor correction. */
    private fun invalidatePostFeedbackUsage(db:SQLiteDatabase,id:String,revision:Long,feedbackAt:Long){
        val current=last(db,id)?:return
        for(v in current.representations.filter{it.space.startsWith("owner-usage-factual:")}){
            val slot="vector:"+id+":"+vectorTerm(v)
            val stamp=db.rawQuery("SELECT stamp FROM events WHERE slot=? AND kind='representation' AND active=1",arrayOf(slot)).use{q->if(q.moveToFirst())q.getLong(0)else null}
            if(stamp!=null&&feedbackAt>0&&stamp<feedbackAt)continue
            db.execSQL("UPDATE events SET active=0 WHERE slot=? AND kind='representation' AND active=1",arrayOf(slot))
            db.execSQL("UPDATE slot_state SET revision=? WHERE slot=?",arrayOf<Any>(revision,slot))
            merge(db,current.copy(representations=emptyList()),revision,feedbackAt,remove=v.space to v.revision)
            readTermChanged(db,current.domain,vectorTerm(v),revision)
        }
    }
    /** Defense for already retained work: old asynchronous receipts cannot
     * participate in an owner-rated cohort after the actual earlier feedback. */
    private fun preFeedbackWork(db:SQLiteDatabase,w:Work,ratingStamp:Long):Work{
        if(w.representations.none{it.space.startsWith("owner-usage-factual:")})return w
        val id=workKey(w)
        val earliest=db.rawQuery("""SELECT MIN(stamp) FROM events WHERE kind='rating' AND
            (work=? OR work IN (SELECT alias FROM rating_aliases WHERE exact_work=?))""",arrayOf(id,id)).use{q->
            if(q.moveToFirst()&&!q.isNull(0))minOf(ratingStamp,q.getLong(0))else ratingStamp}
        return w.copy(representations=w.representations.filter{v->
            if(!v.space.startsWith("owner-usage-factual:"))true else earliest>0&&db.rawQuery(
                "SELECT 1 FROM events WHERE slot=? AND kind='representation' AND active=1 AND stamp<? LIMIT 1",
                arrayOf("vector:"+id+":"+vectorTerm(v),earliest.toString())).use{it.moveToFirst()}
        })
    }
    fun recordRating(c:Context,work:Work,score:Int?,eventId:String,observedAt:Long):Long {
        val w=canonical(work.copy(representations=emptyList()));val id=workKey(w)
        return submit(c,eventId,observedAt,"rating","rating:"+id,w.domain,id,score,workJson(w)){db,r,effective->
            invalidatePostFeedbackUsage(db,id,r,observedAt)
            if(effective){val next=merge(db,w,r,observedAt,true);changed(db,next,r)}
        }
    }
    /** Rebind an actual owner vote once the existing registry has verified
     * that a formerly opaque cloud revision is this exact original. The
     * alias retirement and exact rating transition share one transaction.
     * An already newer exact judgment remains authoritative. */
    fun migrateCloudRating(c:Context,alias:Work,exact:Work,score:Int?,eventId:String,observedAt:Long):Long {
        val a=canonical(alias.copy(representations=emptyList()));val w=canonical(exact.copy(representations=emptyList()))
        require(a.identity.startsWith("cloud:")&&a.domain=="library"&&w.identity.startsWith("sha:")&&
            eventId.startsWith("cloud-alias-migration:"))
        val aliasId=workKey(a);val id=workKey(w);val oldSlot="rating:"+aliasId
        return submit(c,eventId,observedAt,"rating","rating:"+id,w.domain,id,score,
            workJson(w).put("migratedFrom",aliasId),preferExistingOnTie=true){db,r,effective->
            val bound=db.rawQuery("SELECT exact_work FROM rating_aliases WHERE alias=?",arrayOf(aliasId)).use{q->
                if(q.moveToFirst())q.getString(0)else null
            }
            if(bound!=null){
                require(bound==id){"Verified cloud revision already binds another exact original"}
                // A later/replayed genuine source event refers to that
                // same immutable revision. Route it directly to the exact
                // owner slot; never reactivate the opaque alias.
                invalidatePostFeedbackUsage(db,id,r,observedAt)
                if(effective){val next=merge(db,w,r,observedAt,true);changed(db,next,r)}
                return@submit
            }
            val source=db.rawQuery("SELECT stamp,score FROM events WHERE slot=? AND active=1",arrayOf(oldSlot)).use{q->
                if(q.moveToFirst())q.getLong(0) to (if(q.isNull(1))null else q.getInt(1))else null
            }
            if(source==null){
                // Registry may verify the source before the outbox had a
                // chance to project the opaque rating. An untouched alias
                // has no competing opinion; an inactive former alias may
                // instead have been explicitly withdrawn and cannot revive.
                val prior=db.rawQuery("SELECT 1 FROM slot_state WHERE slot=?",arrayOf(oldSlot)).use{it.moveToFirst()}
                if(prior)throw IllegalStateException("PREFERENCE_ALIAS_INACTIVE")
            }else if(source.first!=observedAt||source.second!=score)throw IllegalStateException("PREFERENCE_ALIAS_CHANGED")
            db.execSQL("INSERT INTO rating_aliases(alias,exact_work,migration_event) VALUES(?,?,?)",arrayOf(aliasId,id,eventId))
            db.execSQL("UPDATE events SET active=0 WHERE slot=? AND active=1",arrayOf(oldSlot))
            db.execSQL("UPDATE slot_state SET revision=? WHERE slot=?",arrayOf<Any>(r,oldSlot))
            last(db,aliasId)?.let{changed(db,it,r)}
            val earliest=db.rawQuery("SELECT MIN(stamp) FROM events WHERE work=? AND kind='rating'",arrayOf(aliasId)).use{q->
                if(q.moveToFirst()&&!q.isNull(0))minOf(observedAt,q.getLong(0))else observedAt}
            invalidatePostFeedbackUsage(db,id,r,earliest)
            if(effective){val next=merge(db,w,r,observedAt,true);changed(db,next,r)}
        }
    }
    fun correctDescriptor(c:Context,work:Work,eventId:String,observedAt:Long):Long {
        val w=canonical(work.copy(representations=emptyList()));val id=workKey(w)
        return submit(c,eventId,observedAt,"descriptor","descriptor:"+id,w.domain,id,null,workJson(w)){db,r,effective->
            if(effective)merge(db,w,r,observedAt,true)
        }
    }
    /** A source owns only its declared factual fields. This is shared by
     * the committed correction and read-only consultation; a raw publisher
     * alias must not become a second character after canonical correction. */
    internal fun replaceRetainedFields(prior:Work,incoming:Work,ownedFields:Set<Pair<String,String>>):Work {
        val w=canonical(incoming.copy(representations=emptyList()))
        val previous=canonical(prior.copy(representations=emptyList()))
        require(workKey(w)==workKey(previous)&&w.identity.startsWith("sha:"))
        if(w.domain=="library")return previous
        val fields=ownedFields.map{norm(it.first) to norm(it.second)}.toSet()
        val retainedFields=previous.facets.map{it.role to it.key}.toSet()
        val supported=w.facets.filter{(it.role to it.key) in fields||(it.role to it.key) !in retainedFields}
        return canonical(w.copy(facets=(previous.facets.filter{(it.role to it.key) !in fields}+supported),
            cohort=preserveCohort(w.identity,previous.cohort,w.cohort),context=previous.context+w.context))
    }
    internal data class RetainedDescriptorView(val work:Work,val correctionPending:Boolean)
    internal fun retainedDescriptorView(c:Context,work:Work,ownedFields:Set<Pair<String,String>>,
                                        hasCurrentAuthority:Boolean):RetainedDescriptorView {
        val w=canonical(work.copy(representations=emptyList()));val id=workKey(w)
        require(id.startsWith("sha:"))
        return read(c){db->
            val old=db.rawQuery("SELECT base_descriptor FROM works WHERE id=?",arrayOf(id)).use{r->
                if(r.moveToFirst())work(JSONObject(r.getString(0)))else null
            }
            if(old==null)return@read RetainedDescriptorView(w,false)
            // An unagreed individual image or unavailable source supplies
            // no new authoritative fact for an already corrected exact work.
            // The retained effective descriptor includes independent
            // observation authorities. They are never promoted to the base
            // replacement, but must remain visible for exact comparisons.
            val effective=checkNotNull(last(db,id)).copy(representations=emptyList())
            if(!hasCurrentAuthority)return@read RetainedDescriptorView(effective,false)
            val candidate=replaceRetainedFields(old,w,ownedFields)
            if(candidate==old)RetainedDescriptorView(effective,false)
            else RetainedDescriptorView(candidate,true)
        }
    }

    /** Reconcile only an already retained exact work when a current
     * factual source replaces its own descriptor fields. A projection does
     * not create a new work/evidence population or revive an owner rating.
     * Preserve unrelated fields, contextual judgments and independent
     * representations/observed authorities. Preflight reads avoid starting
     * write transactions for the millions of unlabelled catalogue items. */
    internal fun reconcileRetainedDescriptor(c:Context,work:Work,ownedFields:Set<Pair<String,String>>,
                                              receipt:String):Work? {
        val w=canonical(work.copy(representations=emptyList()));val id=workKey(w)
        require(id.startsWith("sha:")&&receipt.isNotBlank())
        if(w.domain=="library")return null // unresolved is not a contrary fact
        fun previous(db:SQLiteDatabase)=db.rawQuery("SELECT base_descriptor,changed,stamp FROM works WHERE id=?",arrayOf(id)).use{r->
            if(r.moveToFirst())Triple(work(JSONObject(r.getString(0))),r.getLong(1),r.getLong(2))else null
        }
        fun replacement(prior:Work)=replaceRetainedFields(prior,w,ownedFields)
        val checked=read(c,::previous)?:return null
        if(replacement(checked.first)==checked.first)return checked.first
        return write(c){db->
            val old=previous(db)?:return@write null
            val next=replacement(old.first)
            if(next==old.first)return@write old.first
            // A source observation made before another correction must be
            // reconsidered from actual current custody, not replayed with
            // a new wall-clock stamp on top of a newer retained base.
            check(old.first==checked.first){"PREFERENCE_DESCRIPTOR_RACE"}
            val slot="descriptor:"+id
            val descriptorStamp=db.rawQuery("SELECT stamp FROM slot_state WHERE slot=?",arrayOf(slot)).use{q->
                if(q.moveToFirst())q.getLong(0)else 0L
            }
            val stamp=maxOf(System.currentTimeMillis(),old.third,descriptorStamp)
            val payload=workJson(next)
            val event="retained-descriptor:"+sha(id+":"+old.second+":"+payload.toString()+":"+receipt)
            // Submit through the same revisioned correction mechanism. It
            // retracts old training dependencies and refreshes exact ordinal
            // and feature associations; no score is inserted.
            submit(c,event,stamp,"descriptor",slot,next.domain,id,null,payload.put("observedSource",receipt)){current,r,effective->
                if(effective)merge(current,next,r,stamp,true)
            }
            next
        }
    }
    /** Reviewed identity is source evidence, not an owner feature vote.
     * Preserve one exact receipt only for already retained judged originals;
     * publisher-only aliases never establish it. A changed/lost current Core
     * review invalidates the proof without assigning a negative preference. */
    fun reconcileReviewedSubject(c:Context,work:Work,ownedFields:Set<Pair<String,String>>,receipt:String){
        val w=canonical(work);val id=workKey(w)
        if(!id.startsWith("sha:")||w.domain !in visualDomains||!receipt.startsWith("core-consensus"))return
        val reviewing=("subject" to "character") in ownedFields
        val subjects=if(reviewing)w.facets.filter{it.role=="subject"&&it.key in setOf("character","series")}else emptyList()
        val slot="reviewed-subject-proof:"+id
        fun previous(db:SQLiteDatabase)=db.rawQuery("SELECT payload FROM events WHERE slot=? AND kind='reviewed-subject-proof' AND active=1",arrayOf(slot)).use{q->
            if(q.moveToFirst())JSONObject(q.getString(0)).getJSONArray("subjects").let{a->(0 until a.length()).map{facet(a.getJSONObject(it))}}else null}
        val eligible=read(c){db->val old=previous(db);old!=subjects&&(old!=null||subjects.isNotEmpty()&&hasOwnerEvidence(db,id))&&last(db,id)!=null}
        if(!eligible)return
        write(c){db->
            val current=last(db,id)?:return@write
            val old=previous(db);if(old==subjects||old==null&&(subjects.isEmpty()||!hasOwnerEvidence(db,id)))return@write
            if(subjects.isNotEmpty())check(current.facets.filter{it.role=="subject"&&it.key in setOf("character","series")}==subjects){"PREFERENCE_DESCRIPTOR_RACE"}
            val stamp=maxOf(System.currentTimeMillis(),db.rawQuery("SELECT stamp FROM slot_state WHERE slot=?",arrayOf(slot)).use{q->if(q.moveToFirst())q.getLong(0)else 0L})
            val payload=JSONObject().put("subjects",JSONArray(subjects.map(::facetJson))).put("sourceReceipt",receipt)
            submit(c,"reviewed-subject:"+sha(id+":"+revision(db)+":"+payload),stamp,"reviewed-subject-proof",slot,current.domain,id,null,payload){source,r,effective->
                if(effective)changed(source,current,r)
            }
        }
    }
    private fun reviewedSubject(db:SQLiteDatabase,w:Work):NexusCharacterDepictionContrast.Subject? {
        if(!w.identity.startsWith("sha:")||w.domain !in visualDomains)return null
        val actual=w.facets.filter{it.role=="subject"&&it.key in setOf("character","series")}
        val character=actual.filter{it.key=="character"}.singleOrNull()?:return null
        val series=actual.filter{it.key=="series"}.singleOrNull()?:return null
        return db.rawQuery("SELECT id,payload FROM events WHERE slot=? AND kind='reviewed-subject-proof' AND active=1",arrayOf("reviewed-subject-proof:"+workKey(w))).use{q->
            if(!q.moveToFirst())null else {
                val p=JSONObject(q.getString(1));val recorded=p.getJSONArray("subjects").let{a->(0 until a.length()).map{facet(a.getJSONObject(it))}}
                if(recorded!=actual)null else NexusCharacterDepictionContrast.Subject(character.value,series.value,q.getString(0))
            }
        }
    }
    fun recordObservedFacets(c:Context,workIdentity:String,domain:String,facets:List<Facet>,
        authority:String,receipt:String,eventId:String,observedAt:Long):Long {
        require(authority.isNotBlank()&&receipt.isNotBlank())
        val w=canonical(Work(domain,workIdentity,facets=facets));val id=workKey(w)
        val facts=JSONArray(w.facets.map(::facetJson))
        return submit(c,eventId,observedAt,"observed-facets","observed:"+id+":"+authority,w.domain,id,null,
            JSONObject().put("authority",authority).put("receipt",receipt).put("work",workJson(w))){db,r,effective->
            if(effective){
                db.execSQL("INSERT OR REPLACE INTO observed_facets(work,authority,domain,facets,receipt) VALUES(?,?,?,?,?)",
                    arrayOf(id,authority,w.domain,facts.toString(),receipt))
                val existing=last(db,id)
                // Never promote unverified observations to owner evidence.
                merge(db,w.copy(facets=emptyList()),r,observedAt,
                    replace=existing?.domain=="library")
            }
        }
    }
    fun recordRepresentation(c:Context,work:Work,representation:Representation,eventId:String,observedAt:Long):Long {
        val w=canonical(work.copy(representations=listOf(representation)));val id=workKey(w)
        val v=w.representations.single()
        val receipt=vectorJson(v).apply{remove("values");put("vectorDigest",sha(JSONArray(v.values).toString()))}
        return submit(c,eventId,observedAt,"representation","vector:"+id+":"+vectorTerm(v),w.domain,id,null,
            JSONObject().put("work",id).put("cohort",w.cohort).put("representation",receipt)){db,r,effective->
            if(effective)merge(db,w,r,observedAt)
        }
    }
    /** A pre-feedback factual behaviour sample: not a rating, vote, or
     * inferred reason. Freeze one compatible surface observation before any
     * genuine whole-work judgement, including withdrawals. The ordinary
     * measured-representation learner may use it only through independently
     * qualified owner-rated cohorts; confirmed purposes remain independent. */
    internal fun recordExactUsageRepresentation(c:Context,work:Work,representation:Representation,observedAt:Long):Boolean=write(c){db->
        val w=canonical(work.copy(representations=listOf(representation)));val id=workKey(w);val v=w.representations.single()
        require(id=="sha:"+v.sourceSha256&&v.space.startsWith("owner-usage-factual:")&&v.revision=="pre-feedback-v1"&&observedAt>0)
        // Ratings include resolved aliases so delayed media preparation cannot
        // turn a retrospective observation into pre-feedback evidence.
        if(hasRatingHistory(db,id)||db.rawQuery("SELECT 1 FROM rating_aliases a JOIN events e ON e.work=a.alias AND e.kind='rating' WHERE a.exact_work=? LIMIT 1",arrayOf(id)).use{it.moveToFirst()})return@write false
        if(last(db,id)?.representations?.any{it.space==v.space&&it.revision==v.revision}==true)return@write false
        // A custody retraction is not replaced by the same historical
        // observation. A subsequent actual visit may establish a new sample.
        val priorStamp=db.rawQuery("SELECT stamp FROM slot_state WHERE slot=?",arrayOf("vector:"+id+":"+vectorTerm(v))).use{q->if(q.moveToFirst())q.getLong(0)else null}
        if(priorStamp!=null&&observedAt<=priorStamp)return@write false
        val event="exact-usage:"+sha(id+"|"+v.space+"|"+v.revision+"|"+v.receipt)
        if(db.rawQuery("SELECT 1 FROM events WHERE id=?",arrayOf(event)).use{it.moveToFirst()})return@write false
        recordRepresentation(c,w,v,event,observedAt)
        true
    }
    fun retractRepresentation(c:Context,work:Work,space:String,revision:String,eventId:String,observedAt:Long,
        reasonReceipt:String?=null):Long {
        val w=canonical(work.copy(representations=emptyList()));val id=workKey(w)
        val vectorKey="representation:"+sha(space+"\u001f"+revision)
        return submit(c,eventId,observedAt,"vector-retraction","vector:"+id+":"+vectorKey,w.domain,id,null,
            JSONObject().put("space",space).put("revision",revision).put("work",id).apply{
                if(reasonReceipt!=null){require(reasonReceipt.isNotBlank());put("reasonReceipt",reasonReceipt)}
            }){db,r,effective->
            if(effective&&last(db,id)!=null)merge(db,w,r,observedAt,remove=space to revision)
        }
    }
    /** Revoke only actual currently retained native vectors for one exact
     * source and the affected representation namespace. Caller owns the
     * independent protected-holdout/conflict verification and supplies its
     * receipt. Rating, factual observations and other spaces stay intact. */
    fun retractRepresentationsForSource(c:Context,sha:String,spacePrefix:String,reasonReceipt:String,observedAt:Long,
        keep:Set<Pair<String,String>> = emptySet()):Long {
        val raw=norm(sha);require(rawSha.matches(raw)&&spacePrefix.isNotBlank()&&reasonReceipt.isNotBlank()&&observedAt>0)
        val current=read(c){db->last(db,"sha:"+raw)}
        if(current==null)return revision(c)
        val slots=current.representations.filter{it.sourceSha256==raw&&it.space.startsWith(spacePrefix)&&(it.space to it.revision) !in keep}
        // Each exact vector slot is independently transactional and replay
        // safe. If interrupted, the same receipt retries the remaining
        // slots; a newly verified later observation wins an older event.
        for(v in slots){
            val event="source-vector-retraction:"+NexusPersonalUnderstanding.sha(JSONArray(listOf(raw,v.space,v.revision,reasonReceipt,observedAt)).toString())
            retractRepresentation(c,current,v.space,v.revision,event,observedAt,reasonReceipt)
        }
        return revision(c)
    }
    fun recordFeatureRating(c:Context,work:Work,feature:Facet,score:Int?,eventId:String,observedAt:Long):Long {
        val w=canonical(work.copy(representations=emptyList()));val f=canonical(feature);val id=workKey(w)
        require(f.role!="owner-quality-dimension"||score==null||score in 0..100)
        return submit(c,eventId,observedAt,"feature","feature:"+id+":"+term(f),w.domain,id,score,
            JSONObject().put("work",workJson(w)).put("facet",facetJson(f))){db,r,effective->
            if(effective){val next=merge(db,w,r,observedAt,true);changedFacet(db,next.domain,f,r)}
            else changedFacet(db,last(db,id)?.domain?:w.domain,f,r)
        }
    }
    /** A personal feature judgement may describe a content label as an
     * owner-appreciation feature, but never changes the factual classification
     * or replaces a technical observation. */
    internal fun appreciationFeature(feature:Facet):Boolean {
        val role=norm(feature.role);val field=norm(feature.key)
        if(role !in setOf("observed","subject","narrative","treatment","composition","material","motion","acoustic"))return false
        return field !in setOf("rating","score","technical-quality","classification","content-rating","identification-confidence","reference-usefulness","methodology-compliance")
    }
    /** Signed, confirmed subjective judgement about one feature of an
     * already retained exact Library original. Unknown is an explicit
     * withdrawal of that same feature slot; zero is a genuine judgement.
     * An owner-described feature is evidence of the response, not a new
     * factual classifier result. A verified facet retains its source context. */
    fun recordExactLibraryFeatureRating(c:Context,domain:String,context:Map<String,String>,sourceSha:String,feature:Facet,
        featureSource:String,score:Int?,eventId:String,observedAt:Long,expectedRevision:Long,authority:String,resolve:(String)->Work?):Long {
        require((eventId.startsWith("control:")||eventId.startsWith("local-feature:"))&&rawSha.matches(sourceSha)&&observedAt>0&&(score==null||PersonalRating.isScore(score)))
        val f=canonical(feature);val d=norm(domain);val scope=canonicalContext(context);val id="sha:$sourceSha"
        require(featureSource in setOf("verified-facet","owner-described")&&d!="library")
        require(appreciationFeature(f))
        val slot="exact-feature:"+id+":"+term(f)+":"+sha(JSONObject(scope).toString())
        fun sameEvent(db:SQLiteDatabase):Long?=db.rawQuery("SELECT revision,stamp,kind,domain,score,payload,slot FROM events WHERE id=?",arrayOf(eventId)).use{q->
            if(!q.moveToFirst())null else {
                val p=JSONObject(q.getString(5))
                require(q.getLong(1)==observedAt&&q.getString(2)=="feature"&&q.getString(3)==d&&
                    (if(q.isNull(4))null else q.getInt(4))==score&&q.getString(6)==slot&&p.optBoolean("directExactLibraryFeature")&&
                    workKey(work(p.getJSONObject("work")))==id&&facet(p.getJSONObject("facet"))==f&&
                    p.getJSONObject("context").toString()==JSONObject(scope).toString()&&p.getString("featureSource")==featureSource){"Preference event ID collision"}
                q.getLong(0)
            }
        }
        // A replay of the actual same confirmed event must not need a
        // new source selection or resurrect a withdrawn observation.
        read(c){db->verifyAuthority(db,authority);sameEvent(db)}?.let{return it}
        val w=canonical(checkNotNull(resolve(sourceSha)){"Exact Library work unavailable"}.copy(representations=emptyList()))
        require(w.identity==id&&w.domain==d&&contextApplies(w.context,scope)){"Exact Library feature outside confirmed scope"}
        return write(c){db->
            verifyAuthority(db,authority);sameEvent(db)?.let{return@write it}
            val priorStamp=db.rawQuery("SELECT stamp FROM slot_state WHERE slot=?",arrayOf(slot)).use{q->
                if(q.moveToFirst())q.getLong(0)else 0L
            }
            check(observedAt>=priorStamp){"PREFERENCE_REVISION_CONFLICT"}
            val prior=db.rawQuery("SELECT payload,score FROM events WHERE slot=? AND kind='feature' AND active=1",
                arrayOf(slot)).use{q->if(q.moveToFirst())JSONObject(q.getString(0)) to (if(q.isNull(1))null else q.getInt(1))else null}
            val receipt=when{
                score==null->{
                    require(prior!=null&&prior.second!=null&&prior.first.optBoolean("directExactLibraryFeature")&&
                        prior.first.getString("featureSource")==featureSource){"No active exact feature judgement to withdraw"}
                    // Withdraw the active scope even after factual correction;
                    // a previously recognized feature needn't be recognized now.
                    prior.first.getString("featureReceipt")
                }
                featureSource=="owner-described"->if(eventId.startsWith("local-feature:"))"owner-confirmed-nexus" else "owner-confirmed-control"
                f in w.facets->"exact-current-descriptor:"+sha(workJson(w).toString())
                else->db.rawQuery("SELECT facets,receipt FROM observed_facets WHERE work=? AND domain=?",arrayOf(id,d)).use{q->
                    var proof:String?=null
                    while(q.moveToNext()&&proof==null){
                        val a=JSONArray(q.getString(0))
                        if((0 until a.length()).any{facet(a.getJSONObject(it))==f})proof=sha(q.getString(1))
                    }
                    proof?.let{"exact-observed-facet:"+it}?:throw IllegalArgumentException("Feature not established on this exact original")
                }
            }
            // The evidence payload retains whether this was a recognized
            // fact. If it is later corrected away, the historical judgement
            // remains inspectable but ceases to teach the wrong fact.
            val original=if(featureSource=="verified-facet"&&score!=null)w.copy(facets=(w.facets+f).distinct())else w
            val payload=JSONObject().put("work",workJson(original)).put("facet",facetJson(f)).put("context",JSONObject(scope))
                .put("directExactLibraryFeature",true).put("featureSource",featureSource).put("featureReceipt",receipt)
                .put("judgement","personal-appreciation")
            submit(c,eventId,observedAt,"feature",slot,d,id,score,payload,expectedRevision,expectedAuthority=authority){current,r,effective->
                if(effective){
                    val old=last(current,id)
                    val next=merge(current,w,r,observedAt,replace=old==null||old.domain=="library")
                    changedFacet(current,next.domain,f,r)
                }else changedFacet(current,last(current,id)?.domain?:d,f,r)
            }
        }
    }
    fun recordComparison(c:Context,preferred:Work,other:Work,eventId:String,observedAt:Long,
        expectedRevision:Long?=null,context:Map<String,String> = emptyMap()):Long=
        submitComparison(c,preferred,other,eventId,observedAt,expectedRevision,canonicalContext(context),null)
    private fun evidenceWork(db:SQLiteDatabase,domain:String,ctx:Map<String,String>,id:String):Work {
        return db.rawQuery("""SELECT w.descriptor FROM events e JOIN works w ON e.work=w.id
            WHERE e.id=? AND e.active=1 AND e.score IS NOT NULL AND e.kind IN ('rating','feature') AND w.domain=?""",
            arrayOf(id,domain)).use{q->
            require(q.moveToFirst()){"Preference example is no longer an active scoped owner observation"}
            val w=work(JSONObject(q.getString(0)))
            require(w.identity.startsWith("sha:")&&rawSha.matches(w.identity.substring(4))&&contextApplies(w.context,ctx))
            w
        }
    }
    /** Authenticated peer can submit an explicitly chosen pair by exact
     * retained evidence IDs, not arbitrary supplied Work JSON. Actual source
     * scope and identity are revalidated in the same authority transaction.
     * The choice is ordinal: neither work receives a synthetic 0–100 label. */
    fun recordEvidenceComparison(c:Context,domain:String,context:Map<String,String>,
        preferredEventId:String,otherEventId:String,eventId:String,observedAt:Long,expectedRevision:Long,expectedAuthority:String?=null,equal:Boolean=false):Long {
        require(eventId.startsWith("control:")&&preferredEventId!=otherEventId&&
            listOf(preferredEventId,otherEventId).all{it.isNotBlank()&&it.length<=256})
        val d=norm(domain);val ctx=canonicalContext(context)
        val pair=read(c){db->
            verifyAuthority(db,expectedAuthority)
            db.rawQuery("SELECT revision,stamp,kind,domain,payload FROM events WHERE id=?",arrayOf(eventId)).use{q->
                if(q.moveToFirst()){
                    val p=JSONObject(q.getString(4))
                    require(q.getLong(1)==observedAt&&q.getString(2)==(if(equal)"comparison-equal"else "comparison")&&q.getString(3)==d&&
                        p.optString("preferredEvidence")==preferredEventId&&p.optString("otherEvidence")==otherEventId&&
                        p.getJSONObject("context").toString()==JSONObject(ctx).toString()){"Preference event ID collision"}
                    return q.getLong(0)
                }
            }
            evidenceWork(db,d,ctx,preferredEventId) to evidenceWork(db,d,ctx,otherEventId)
        }
        return submitComparison(c,pair.first,pair.second,eventId,observedAt,expectedRevision,ctx,
            preferredEventId to otherEventId,expectedAuthority,equal=equal)
    }
    /** Direct exact-source comparisons need not be bootstrapped by prior
     * owner ratings. The signed peer resolves only existing independently
     * verified Library originals, and supplies no arbitrary facets or scores.
     * Replay keeps the original event even when its descriptor later changes. */
    fun recordExactLibraryComparison(c:Context,domain:String,context:Map<String,String>,preferredSha:String,otherSha:String,
        eventId:String,observedAt:Long,expectedRevision:Long,authority:String,equal:Boolean=false,resolve:(String)->Work?):Long {
        require((eventId.startsWith("control:")||eventId.startsWith("local-comparison:"))&&preferredSha!=otherSha&&rawSha.matches(preferredSha)&&rawSha.matches(otherSha))
        val d=norm(domain);val ctx=canonicalContext(context)
        val first="sha:$preferredSha";val other="sha:$otherSha"
        val kind=if(equal)"comparison-equal" else "comparison"
        val replay=read(c){db->
            verifyAuthority(db,authority)
            db.rawQuery("SELECT revision,stamp,kind,domain,payload FROM events WHERE id=?",arrayOf(eventId)).use{q->
                if(!q.moveToFirst())null else {
                    val payload=JSONObject(q.getString(4))
                    require(q.getLong(1)==observedAt&&q.getString(2)==kind&&q.getString(3)==d&&
                        payload.optBoolean("directExactLibraryPair")&&
                        workKey(work(payload.getJSONObject("preferred")))==first&&workKey(work(payload.getJSONObject("other")))==other&&
                        payload.getJSONObject("context").toString()==JSONObject(ctx).toString()){"Preference event ID collision"}
                    q.getLong(0)
                }
            }
        }
        if(replay!=null)return replay
        fun admitted(sha:String,id:String):Work {
            val row=canonical(checkNotNull(resolve(sha)){"Exact Library work unavailable"})
            require(row.identity==id&&row.domain==d&&contextApplies(row.context,ctx)){"Exact Library work outside confirmed comparison scope"}
            return row
        }
        return submitComparison(c,admitted(preferredSha,first),admitted(otherSha,other),eventId,observedAt,
            expectedRevision,ctx,null,authority,true,equal)
    }
    private fun submitComparison(c:Context,preferred:Work,other:Work,eventId:String,observedAt:Long,
        expectedRevision:Long?,scope:Map<String,String>,source:Pair<String,String>?,expectedAuthority:String?=null,directExact:Boolean=false,equal:Boolean=false):Long {
        val a=canonical(preferred.copy(representations=emptyList()));val b=canonical(other.copy(representations=emptyList()))
        require(a.domain==b.domain&&workKey(a)!=workKey(b)&&contextApplies(a.context,scope)&&contextApplies(b.context,scope))
        val slot="comparison:"+sha(listOf(workKey(a),workKey(b)).sorted().joinToString(":")+JSONObject(scope))
        val payload=JSONObject().put("preferred",workJson(a)).put("other",workJson(b)).put("context",JSONObject(scope))
        if(source!=null)payload.put("preferredEvidence",source.first).put("otherEvidence",source.second)
        if(directExact)payload.put("directExactLibraryPair",true)
        if(equal)payload.put("equal",true)
        return submit(c,eventId,observedAt,if(equal)"comparison-equal" else "comparison",slot,a.domain,workKey(a),null,payload,expectedRevision,expectedAuthority=expectedAuthority){db,r,effective->
            if(source!=null){
                // Even if an unrelated authority revision advanced, current
                // actual examples must still describe the same scoped works.
                require(workKey(evidenceWork(db,a.domain,scope,source.first))==workKey(a)&&
                    workKey(evidenceWork(db,b.domain,scope,source.second))==workKey(b))
            }
            if(effective){
                changed(db,merge(db,a,r,observedAt,false),r);changed(db,merge(db,b,r,observedAt,false),r)
            }
        }
    }
    fun recordStatement(c:Context,domain:String,facet:Facet,score:Int,context:Map<String,String>,
        eventId:String,observedAt:Long,expectedRevision:Long?=null,expectedAuthority:String?=null):Long {
        val d=norm(domain);val f=canonical(facet);val ctx=canonicalContext(context);require(d.isNotBlank()&&!isProposition(f))
        return submit(c,eventId,observedAt,"statement","statement:"+sha(d+term(f)+JSONObject(ctx)),d,"",score,
            JSONObject().put("facet",facetJson(f)).put("context",JSONObject(ctx)),expectedRevision,expectedAuthority=expectedAuthority){db,r,effective->
            changedFacet(db,d,f,r)
        }
    }
    /** Explicitly confirmed qualitative owner assertion or denial. No
     * media rating or numeric opinion is created. A different proposition
     * value is independent; only an explicit correction of this exact
     * proposition and scope replaces its prior assertion. */
    fun recordProposition(c:Context,domain:String,facet:Facet,affirmed:Boolean,context:Map<String,String>,
        eventId:String,observedAt:Long,expectedRevision:Long?=null,expectedAuthority:String?=null):Long {
        require(eventId.startsWith("control:")&&observedAt>0)
        val d=norm(domain);val f=propositionFacet(facet);val ctx=canonicalContext(context);require(d.isNotBlank())
        val original=Facet(facet.role.trim(),facet.key.trim(),facet.value.trim())
        return submit(c,eventId,observedAt,"proposition","proposition:"+sha(d+term(f)+JSONObject(ctx)),d,"",null,
            JSONObject().put("facet",facetJson(original)).put("context",JSONObject(ctx)).put("affirmed",affirmed)
                .put("provenance","owner-confirmed-control"),expectedRevision,expectedAuthority=expectedAuthority){db,r,_->
            changedFacet(db,d,f,r)
        }
    }
    /** Deliberate acquisition selection is an actual decision, not a
     * whole-work score, automatic intake, mere ownership, or a preference
     * label for the selected work's every characteristic. Stable outbox
     * events supersede repeated choices of the same scoped catalogue work. */
    internal fun recordAcquisitionChoice(c:Context,work:Work,eventId:String,observedAt:Long,expectedAuthority:String?=null):Long{
        require(eventId.matches(Regex("acquisition-choice:[a-f0-9]{64}"))&&observedAt>0)
        val w=canonical(work.copy(representations=emptyList()))
        val scope=canonicalContext(w.context+("purpose" to "acquisition"))
        val original=Facet("selection","catalogue-work",w.identity)
        val prop=propositionFacet(original)
        return submit(c,eventId,observedAt,"proposition","acquisition-choice:"+sha(w.domain+term(prop)+JSONObject(scope)),
            w.domain,"",null,JSONObject().put("facet",facetJson(original)).put("context",JSONObject(scope))
                .put("affirmed",true).put("provenance","owner-explicit-download-selection")
                .put("selectedWork",workJson(w)),expectedAuthority=expectedAuthority){db,r,effective->
            if(effective){
                changedFacet(db,w.domain,prop,r)
                // Distinct namespace, never admitted to numeric feature,
                // comparison, or complete-original model training.
                selectionTerms(w).forEach{key->db.execSQL("INSERT OR IGNORE INTO event_facts(term,event) VALUES(?,?)",arrayOf(key,eventId))}
            }
        }
    }
    private fun selectionTerms(w:Work):Set<String> = buildSet {
        add("acquisition-selection:"+sha(w.domain+"|"+w.identity))
        if(w.cohort.matches(Regex("download-group:[a-f0-9]{64}")))
            add("acquisition-selection-cohort:"+sha(w.domain+"|"+w.cohort))
        w.facets.filter{it.role in setOf("identity","subject","narrative","treatment","composition","material","motion","acoustic")||
            it.role=="observed"&&it.key in setOf("genre","artist","creator","author","performer","series","style","topic")}
            .mapTo(this){"acquisition-selection:"+term(it)}
    }
    /** Optional exact relevance consultation, not a numeric estimate or
     * authority to acquire another work. Related context-specific deliberate
     * selections are retained with their actual evidence references; no
     * nonselection, automatic download, absence or ownership is counted. */
    internal fun acquisitionChoiceSupport(c:Context,work:Work):JSONObject?=read(c){db->
        val w=canonical(work.copy(representations=emptyList()))
        val scope=canonicalContext(w.context+("purpose" to "acquisition"))
        val admitted=linkedMapOf<String,Pair<String,Long>>()
        var exact=false;var sameCohort=false
        for(key in selectionTerms(w)){
            if(admitted.size>=64)break
            db.rawQuery("""SELECT e.id,e.stamp,e.payload FROM event_facts f JOIN events e ON e.id=f.event
                WHERE f.term=? AND e.domain=? AND e.kind='proposition' AND e.active=1 AND e.score IS NULL
                ORDER BY e.stamp DESC,e.id""",arrayOf(key,w.domain)).use{q->
                while(q.moveToNext()){
                    val payload=JSONObject(q.getString(2))
                    if(payload.optString("provenance")!="owner-explicit-download-selection"||!payload.optBoolean("affirmed"))continue
                    val context=payload.optJSONObject("context")?:continue
                    val ctx=context.keys().asSequence().associateWith{context.getString(it)}
                    if(!contextApplies(ctx,scope))continue
                    val selected=payload.optJSONObject("selectedWork")?.let{NexusPersonalUnderstanding.work(it)}?:continue
                    if(selected.domain!=w.domain)continue
                    if(selected.identity==w.identity)exact=true
                    if(selected.cohort==w.cohort&&w.cohort.matches(Regex("download-group:[a-f0-9]{64}")))sameCohort=true
                    val prior=admitted[selected.cohort]
                    if(prior==null||q.getLong(1)>prior.second)admitted[selected.cohort]=q.getString(0) to q.getLong(1)
                    // Retain a bounded consultation page only. This neither
                    // limits genuine retained decisions nor creates votes.
                    if(admitted.size>=64)break
                }
            }
        }
        if(admitted.isEmpty())null else JSONObject().put("kind","owner-acquisition-relevance")
            .put("numericPreference",false).put("explicitExactSelection",exact).put("sameSelectionCohort",sameCohort)
            .put("sampledIndependentCohorts",admitted.size)
            .put("evidenceReferences",JSONArray(admitted.values.sortedByDescending{it.second}.map{it.first}))
    }
    /** Same native qualitative conclusion authority; a separate stable
     * occasion slot preserves independent current confirmations without
     * mistaking retracted/superseded generic assertions for new evidence. */
    fun recordCreativeAmbition(c:Context,spec:NexusAmbitionInterests.Spec,occasion:String,affirmed:Boolean,eventId:String,
        observedAt:Long,expectedRevision:Long,authority:String):Long {
        require(eventId.startsWith("control:")&&java.util.UUID.fromString(occasion).toString()==occasion&&eventId!="control:$occasion"&&observedAt>0)
        val original=Facet("ambition","original-creative-interest",spec.direction)
        val f=propositionFacet(original);val scope=spec.context();val key=spec.id()
        return submit(c,eventId,observedAt,"proposition",NexusAmbitionInterests.PREFIX+key+":"+occasion,
            NexusAmbitionInterests.DOMAIN,"",null,JSONObject().put("facet",facetJson(original)).put("context",JSONObject(scope))
                .put("affirmed",affirmed).put("provenance","owner-confirmed-control").put("ambition",spec.wire())
                .put("ambitionId",key).put("occasionId",occasion),expectedRevision,expectedAuthority=authority){db,r,_->
            changedFacet(db,NexusAmbitionInterests.DOMAIN,f,r)
        }
    }
    private fun ambitionProof(db:SQLiteDatabase,spec:NexusAmbitionInterests.Spec):JSONObject? {
        val k=term(propositionFacet(Facet("ambition","original-creative-interest",spec.direction)));val scope=spec.context()
        val rows=db.rawQuery("""SELECT e.id,e.stamp,e.payload FROM event_facts f JOIN events e ON e.id=f.event
            WHERE f.term=? AND e.domain='ambitions' AND e.kind='proposition' AND e.active=1""",arrayOf(k)).use{q->buildList{while(q.moveToNext()){
                val p=JSONObject(q.getString(2));val declared=p.getJSONObject("context").let{a->canonicalContext(a.keys().asSequence().associateWith{a.getString(it)})}
                if(!contextApplies(declared,scope))continue
                val typed=p.optString("ambitionId")==spec.id()&&declared==scope&&p.optJSONObject("ambition")?.let{NexusAmbitionInterests.parse(it)==spec}==true
                add(NexusAmbitionInterests.Confirmation(q.getString(0),p.optString("occasionId").takeIf{typed&&it.isNotBlank()},q.getLong(1),p.getBoolean("affirmed"),typed))
            }}}
        return NexusAmbitionInterests.support(spec,rows)?.put("knowledgeAuthority",evidenceIdentity(db))?.put("revision",revision(db))
    }
    fun creativeAmbitionProof(c:Context,spec:NexusAmbitionInterests.Spec):JSONObject?=read(c){db->ambitionProof(db,spec)}
    fun creativeAmbitions(c:Context,authority:String,expectedRevision:Long,offset:Int,limit:Int):JSONObject=read(c){db->
        verifyAuthority(db,authority);check(revision(db)==expectedRevision){"PREFERENCE_REVISION_CONFLICT"}
        val n=limit.coerceIn(1,32)
        val prefix=NexusAmbitionInterests.PREFIX
        val rows=db.rawQuery("""SELECT payload,MAX(revision) FROM events WHERE domain='ambitions' AND kind='proposition' AND active=1 AND slot LIKE ?
            GROUP BY substr(slot,?,64) ORDER BY substr(slot,?,64) LIMIT ? OFFSET ?""",
            arrayOf(prefix+"%",(prefix.length+1).toString(),(prefix.length+1).toString(),(n+1).toString(),offset.coerceAtLeast(0).toString())).use{q->
            buildList{while(q.moveToNext())add(NexusAmbitionInterests.parse(JSONObject(q.getString(0)).getJSONObject("ambition")))}}
        JSONObject().put("knowledgeAuthority",authority).put("revision",expectedRevision)
            .put("ambitions",JSONArray(rows.take(n).mapNotNull{ambitionProof(db,it)})).put("nextOffset",if(rows.size>n)offset+n else JSONObject.NULL)
    }
    /** Owner report about deliberate consumption of an already retained,
     * exact original. The reader's mutable offsets can be copied to revised
     * editions, so they are not reliable intent or consumption receipts.
     * Preserve testimony and separately verified original custody only. */
    fun recordExactConsumption(c:Context,domain:String,context:Map<String,String>,sourceSha:String,action:String,purpose:String,
        reason:String?,eventId:String,observedAt:Long,expectedRevision:Long,authority:String,resolve:(String)->Work?):Long {
        val local=eventId.startsWith("local-consumption:")&&runCatching{
            java.util.UUID.fromString(eventId.removePrefix("local-consumption:")).toString()==eventId.removePrefix("local-consumption:")
        }.getOrDefault(false)
        require((eventId.startsWith("control:")||local)&&rawSha.matches(sourceSha)&&observedAt>0&&action in NexusConsumptionPreference.actions&&purpose in NexusConsumptionPreference.purposes)
        val d=norm(domain);val scope=canonicalContext(context);val id="sha:$sourceSha"
        require(d!="library"&&d.isNotBlank()&&(reason==null||reason.none{it.code<32&&it !in "\t\n\r"}))
        val slot="consumption-purpose:"+id+":"+sha(JSONObject(scope).toString())
        fun replay(db:SQLiteDatabase):Long?=db.rawQuery("SELECT revision,stamp,kind,domain,slot,payload FROM events WHERE id=?",arrayOf(eventId)).use{q->
            if(!q.moveToFirst())null else {
                val p=JSONObject(q.getString(5))
                require(q.getLong(1)==observedAt&&q.getString(2)=="consumption-purpose"&&q.getString(3)==d&&q.getString(4)==slot&&
                    workKey(work(p.getJSONObject("work")))==id&&p.getJSONObject("context").toString()==JSONObject(scope).toString()&&
                    p.getString("action")==action&&p.getString("purpose")==purpose&&p.optString("reason","")==reason.orEmpty()){"Preference event ID collision"}
                q.getLong(0)
            }
        }
        read(c){db->verifyAuthority(db,authority);replay(db)}?.let{return it}
        val w=canonical(checkNotNull(resolve(sourceSha)){"Exact Library work unavailable"}.copy(representations=emptyList()))
        require(w.identity==id&&w.domain==d&&contextApplies(w.context,scope)){"Exact work outside confirmed scope"}
        val input=read(c){db->
            verifyAuthority(db,authority);check(revision(db)==expectedRevision){"PREFERENCE_REVISION_CONFLICT"}
            // No retrospective forecast after a rating or withdrawal. The
            // immutable baseline is computed before this report is stored.
            if(purpose!=NexusConsumptionPreference.APPRECIATION||hasRatingHistory(db,id))null
            else predictionInput(db,currentWork(db,w.copy(context=scope)),expectedRevision,includeConsumption=false)
        }
        val base=input?.let{predict(it)}?.takeIf{it.family!=null}
        val received=System.currentTimeMillis()
        return write(c){db->
            verifyAuthority(db,authority);replay(db)?.let{return@write it}
            check(revision(db)==expectedRevision){"PREFERENCE_REVISION_CONFLICT"}
            val payload=JSONObject().put("work",workJson(w)).put("context",JSONObject(scope)).put("action",action)
                .put("purpose",purpose).put("reason",reason?:"").put("provenance",if(local)"owner-confirmed-nexus" else "owner-confirmed-control")
                .put("sourceReceipt","verified-library-descriptor:$sourceSha:"+sha(workJson(w).toString())).put("consumptionCorroboration","owner-testimony-only")
                .put("receivedAt",received)
            if(base!=null)payload.put("forecastReceipt",JSONObject().put("at",received).put("revision",base.revision)
                .put("family",base.family).put("generation",PREDICTION_GENERATION).put("predicted",base.rating).put("confidence",base.confidence))
            submit(c,eventId,observedAt,"consumption-purpose",slot,d,id,null,payload,expectedRevision,expectedAuthority=authority){current,r,effective->
                if(effective){val prior=last(current,id);val next=merge(current,w,r,observedAt,replace=prior==null||prior.domain=="library")
                    changed(current,next,r,false);readTermChanged(current,next.domain,"consumption-calibration",r)}
            }
        }
    }
    private fun hasRatingHistory(db:SQLiteDatabase,id:String)=db.rawQuery("SELECT 1 FROM events WHERE work=? AND kind='rating' LIMIT 1",arrayOf(id)).use{it.moveToFirst()}
    fun hasConfirmedConsumption(c:Context,sourceSha:String):Boolean {
        require(rawSha.matches(sourceSha))
        return read(c){db->hasConsumption(db,"sha:$sourceSha")}
    }
    private fun hasConsumption(db:SQLiteDatabase,id:String)=db.rawQuery("SELECT 1 FROM events WHERE work=? AND kind='consumption-purpose' AND active=1 LIMIT 1",arrayOf(id)).use{it.moveToFirst()}
    fun retract(c:Context,eventId:String,expectedRevision:Long?=null,expectedAuthority:String?=null):Long=write(c){db->
        verifyAuthority(db,expectedAuthority)
        db.rawQuery("SELECT revision,kind,active,slot,domain,work,payload FROM events WHERE id=?",arrayOf(eventId)).use{q->
            require(q.moveToFirst()){"Unknown owner evidence"}
            require(q.getString(1) in setOf("rating","feature","comparison","comparison-equal","statement","proposition","consumption-purpose")){"Not retractable owner evidence"}
            if(q.getInt(2)==0)return@write revision(db)
            val slot=q.getString(3)
            val slotRev=db.rawQuery("SELECT revision FROM slot_state WHERE slot=?",arrayOf(slot)).use{if(it.moveToFirst())it.getLong(0)else q.getLong(0)}
            if(expectedRevision!=null&&(expectedRevision>revision(db)||slotRev>expectedRevision))
                throw IllegalStateException("PREFERENCE_REVISION_CONFLICT")
            val r=Math.addExact(revision(db),1)
            db.execSQL("UPDATE events SET active=0 WHERE id=?",arrayOf(eventId))
            db.execSQL("UPDATE slot_state SET revision=? WHERE slot=?",arrayOf<Any>(r,slot))
            val d=q.getString(4);val id=q.getString(5);last(db,id)?.let{changed(db,it,r,q.getString(1)!="consumption-purpose")}
            if(q.getString(1)=="consumption-purpose")readTermChanged(db,last(db,id)?.domain?:d,"consumption-calibration",r)
            if(q.getString(1) in setOf("statement","feature","proposition")){
                val f=facet(JSONObject(q.getString(6)).getJSONObject("facet"))
                changedFacet(db,last(db,id)?.domain?:d,if(q.getString(1)=="proposition")propositionFacet(f)else f,r)
            }
            if(q.getString(1) in setOf("comparison","comparison-equal")){val p=JSONObject(q.getString(6));listOf("preferred","other").forEach{k->
                last(db,workKey(work(p.getJSONObject(k))))?.let{changed(db,it,r)}
            }}
            db.execSQL("UPDATE state SET revision=?",arrayOf(r));r
        }
    }
    /** Actual rated independent population for a domain and, optionally,
     * a compatible observed representation bank. Used to prioritize useful
     * local observation of an unrated work, never to assign it a label. */
    fun ratedSupport(c:Context,domain:String,space:String?=null,revision:String?=null):Int=read(c){db->
        require((space==null)==(revision==null))
        val d=norm(domain)
        val query=if(space==null)"""SELECT COUNT(DISTINCT w.cohort) FROM works w
            JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
            WHERE w.domain=?""" else """SELECT COUNT(DISTINCT w.cohort) FROM facts f JOIN works w ON f.work=w.id
            JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
            WHERE f.domain=? AND f.term=?"""
        val args=if(space==null)arrayOf(d)else arrayOf(d,"representation:"+sha(space+"\u001f"+revision))
        db.rawQuery(query,args).use{q->q.moveToFirst();q.getLong(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()}
    }
    /** An evidence-driven study grant: a small population qualifies only
     * via fixed pre-fit representation choice and independent cross-fitted
     * genuine owner judgments. Ordinary full-population policy is unchanged.
     * This never observes an unrated original or creates a rating itself. */
    fun studyPopulationReady(c:Context,domain:String,space:String?=null,revision:String?=null):Boolean{
        val n=ratedSupport(c,domain,space,revision)
        if(n>=8)return true
        // Exact shared producer-space observations are useful before the
        // target domain receives its own rating. This is a grant for factual,
        // local study only, not for a suggested score or acquisition.
        if(n<3)return if(space==null)false else read(c){db->
            db.rawQuery("""SELECT COUNT(DISTINCT w.cohort) FROM facts f JOIN works w ON f.work=w.id
                JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
                WHERE f.term=? AND f.domain<>? AND substr(w.id,1,4)='sha:'""",
                arrayOf("representation:"+sha(space+"\u001f"+revision),norm(domain))).use{q->
                q.moveToFirst()&&q.getLong(0)>=2L
            }
        }
        val samples=read(c){db->
            val d=norm(domain)
            val sql=if(space==null)"""SELECT w.descriptor,e.score,MIN(e.id),e.stamp FROM works w
                JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
                WHERE w.domain=? AND EXISTS(SELECT 1 FROM facts f WHERE f.work=w.id AND f.term LIKE 'representation:%')
                GROUP BY w.cohort ORDER BY w.cohort""" else """SELECT w.descriptor,e.score,MIN(e.id),e.stamp FROM facts f JOIN works w ON f.work=w.id
                JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
                WHERE f.domain=? AND f.term=? GROUP BY w.cohort ORDER BY w.cohort"""
            val args=if(space==null)arrayOf(d)else arrayOf(d,"representation:"+sha(space+"\u001f"+revision))
            db.rawQuery(sql,args).use{q->
                // A cohort may own many copies/depictions. Only one exact
                // current representative rated work per cohort is needed for
                // this eligibility check; never walk its entire pixel set.
                val representative=linkedMapOf<String,Example>()
                while(q.moveToNext()){
                    val w=preFeedbackWork(db,work(JSONObject(q.getString(0))),q.getLong(3))
                    if(w.representations.isNotEmpty()&&w.context.isEmpty())representative.putIfAbsent(w.cohort,Example(w,q.getInt(1),q.getString(2),q.getLong(3)))
                }
                representative.values.toList()
            }
        }
        if(Transfer.canStudyEarly(samples,space,revision))return true
        // Sparse target study may also become justified by genuine shared
        // native measurements. Pick an exact retained representative only
        // for its producer space; its identity is not a forecast target.
        val sample=samples.firstOrNull{row->row.work.representations.any{r->
            space==null||r.space==space&&r.revision==revision}}?:return false
        val probe=sample.work.copy(identity="study-probe",cohort="study-unbound",
            representations=sample.work.representations.filter{space==null||it.space==space&&it.revision==revision})
        val evidence=read(c){db->sharedMediaExamples(db,probe) to ordinalExamples(db,probe)}
        return Transfer.canStudyOrdinal(probe,samples,evidence.second)||Transfer.canStudyShared(probe,samples,evidence.first)
    }
    /** Bounded current owner-rated complete-book representation population,
     * using retained observation receipts only. No book text, re-parsing,
     * invented labels or cross-revision comparison. Fit outside the DB. */
    fun literaryDirection(c:Context,context:Map<String,String>,authority:String,expectedRevision:Long,checkpoint:()->Unit={}):JSONObject? {
        val ctx=canonicalContext(context)
        val sources=read(c){db->
            verifyAuthority(db,authority);check(revision(db)==expectedRevision){"PREFERENCE_REVISION_CONFLICT"}
            db.rawQuery("""SELECT w.descriptor,r.score,r.id,r.stamp FROM events r JOIN works w ON w.id=r.work
                WHERE w.domain='books' AND r.kind='rating' AND r.active=1 AND r.score IS NOT NULL AND substr(w.id,1,4)='sha:'
                    AND EXISTS(SELECT 1 FROM events v WHERE v.work=w.id AND v.active=1 AND v.kind='representation')
                ORDER BY r.stamp DESC,w.cohort,w.id,r.id""",null).use{q->val admitted=hashSetOf<Triple<String,String,String>>();buildList{while(size<96&&q.moveToNext()){
                checkpoint()
                val w=work(JSONObject(q.getString(0)));if(!contextApplies(w.context,ctx))continue
                for(v in w.representations.filter{it.space.startsWith(NexusLiteraryRepresentation.PREFIX)}){
                    val vectorEvent=db.rawQuery("SELECT id,payload FROM events WHERE slot=? AND kind='representation' AND active=1",
                        arrayOf("vector:"+workKey(w)+":"+vectorTerm(v))).use{r->
                        if(!r.moveToFirst())null else {
                            val proof=JSONObject(r.getString(1)).getJSONObject("representation")
                            r.getString(0).takeIf{proof.getString("sourceSha256")==v.sourceSha256&&proof.getString("space")==v.space&&
                                proof.getString("revision")==v.revision&&proof.getString("receipt")==v.receipt&&proof.getString("vectorDigest")==sha(JSONArray(v.values).toString())}
                        }
                    }?:continue
                    if(size<96&&admitted.add(Triple(w.cohort,v.space,v.revision)))add(NexusWritingPreferenceDirections.Source(w.cohort,q.getString(2),vectorEvent,v.receipt,v.space,v.revision,v.values,q.getInt(1)))
                }
            }}}
        }
        val result=NexusWritingPreferenceDirections.learn(sources,checkpoint)?:return null
        val state=authorityState(c)
        if(state.getString("knowledgeAuthority")!=authority||state.getLong("revision")!=expectedRevision)return null
        return result.put("knowledgeAuthority",authority).put("revision",expectedRevision).put("context",JSONObject(ctx))
    }
    /** Reopening an already-authored premise preserves its real evidence
     * even after unrelated owner feedback. An exact rating withdrawal,
     * source/representation correction or newly merged cohort invalidates
     * the optional direction; it never rewrites the authored concept. */
    fun literaryDirectionCurrent(c:Context,receipt:JSONObject,checkpoint:()->Unit={}):Boolean=read(c){db->
        if(receipt.getString("schema")!="nexus.writer-literary-direction/1"||receipt.getString("knowledgeAuthority")!=evidenceIdentity(db)||receipt.getLong("revision")>revision(db))return@read false
        val ctx=receipt.getJSONObject("context").let{a->canonicalContext(a.keys().asSequence().associateWith{a.getString(it)})}
        val space=receipt.getString("space");val vectorRevision=receipt.getString("representationRevision")
        val used=hashSetOf<String>()
        for(key in listOf("calibrationComparisons","sealedComparisons")){
            val pairs=receipt.getJSONArray(key)
            if(pairs.length()==0)return@read false
            for(i in 0 until pairs.length())for(side in listOf("higherObservedCoordinate","lowerObservedCoordinate")){
                checkpoint();val witness=pairs.getJSONObject(i).getJSONObject(side)
                val current=db.rawQuery("""SELECT w.descriptor,v.payload FROM events r JOIN works w ON w.id=r.work
                    JOIN events v ON v.work=r.work AND v.id=? AND v.kind='representation' AND v.active=1
                    WHERE r.id=? AND r.kind='rating' AND r.active=1 AND r.score IS NOT NULL AND w.domain='books'""",
                    arrayOf(witness.getString("vectorEvent"),witness.getString("ratingEvent"))).use{q->
                    if(!q.moveToFirst())false else {
                        val w=work(JSONObject(q.getString(0)));val proof=JSONObject(q.getString(1)).getJSONObject("representation")
                        w.cohort==witness.getString("cohort")&&used.add(w.cohort)&&contextApplies(w.context,ctx)&&w.representations.any{v->
                            v.space==space&&v.revision==vectorRevision&&v.receipt==witness.getString("vectorReceipt")&&
                                proof.getString("sourceSha256")==v.sourceSha256&&proof.getString("space")==space&&proof.getString("revision")==vectorRevision&&
                                proof.getString("receipt")==v.receipt&&proof.getString("vectorDigest")==sha(JSONArray(v.values).toString())}
                    }
                }
                if(!current)return@read false
            }
        }
        true
    }
    /** Reuse one actual previously retained measured vector, never an owner
     * rating or inferred subject. The source consumer independently checks
     * current exact original custody and domain before use. */
    internal fun retainedMeasuredRepresentation(c:Context,sourceSha:String,space:String,revision:String):Representation?=read(c){db->
        require(rawSha.matches(sourceSha))
        val id="sha:"+sourceSha
        val descriptor=last(db,id)?:return@read null
        val value=descriptor.representations.singleOrNull{it.space==space&&it.revision==revision&&it.sourceSha256==sourceSha}?:return@read null
        val authorized=db.rawQuery("SELECT payload FROM events WHERE work=? AND kind='representation' AND active=1",arrayOf(id)).use{r->
            var found=false
            while(r.moveToNext()){
                val proof=JSONObject(r.getString(0)).optJSONObject("representation")?:continue
                if(proof.optString("sourceSha256")==sourceSha&&proof.optString("space")==space&&proof.optString("revision")==revision&&
                    proof.optString("receipt")==value.receipt&&proof.optString("vectorDigest")==sha(JSONArray(value.values).toString())){
                    found=true;break
                }
            }
            found
        }
        value.takeIf{authorized}
    }
    fun hasRepresentation(c:Context,work:Work,space:String,revision:String):Boolean=read(c){db->
        last(db,workKey(canonical(work)))?.representations?.any{it.space==space&&it.revision==revision}==true
    }
    data class ExactRatingWithdrawal(val identity:String,val eventId:String,val observedAt:Long,val revision:Long)
    fun firstExactRatingWithdrawal(c:Context,identity:String):ExactRatingWithdrawal?=read(c){db->
        if(!identity.startsWith("sha:")||!rawSha.matches(identity.substring(4)))null
        else db.rawQuery("""SELECT work,id,stamp,revision FROM events WHERE work=? AND kind='rating'
            AND score IS NULL ORDER BY stamp,revision LIMIT 1""",arrayOf(identity)).use{q->
            if(q.moveToFirst())ExactRatingWithdrawal(q.getString(0),q.getString(1),q.getLong(2),q.getLong(3))else null
        }
    }
    fun exactRatingWithdrawals(c:Context,after:Long):List<ExactRatingWithdrawal> = read(c){db->
        db.rawQuery("""SELECT work,id,stamp,revision FROM events WHERE revision>? AND kind='rating'
            AND score IS NULL AND substr(work,1,4)='sha:' ORDER BY revision LIMIT 64""",arrayOf(after.toString())).use{q->
            buildList{while(q.moveToNext())add(ExactRatingWithdrawal(q.getString(0),q.getString(1),q.getLong(2),q.getLong(3)))}
        }
    }
    data class ActiveRatingEvent(val eventId:String,val score:Int?,val observedAt:Long)
    fun activeRatingEvent(c:Context,work:Work):ActiveRatingEvent?=read(c){db->
        db.rawQuery("SELECT id,score,stamp FROM events WHERE slot=? AND active=1",
            arrayOf("rating:"+workKey(canonical(work)))).use{q->
            if(q.moveToFirst())ActiveRatingEvent(q.getString(0),if(q.isNull(1))null else q.getInt(1),q.getLong(2))else null
        }
    }
    fun boundCloudAlias(c:Context,alias:Work):String?=read(c){db->
        val a=canonical(alias);require(a.domain=="library"&&a.identity.startsWith("cloud:"))
        db.rawQuery("SELECT exact_work FROM rating_aliases WHERE alias=?",arrayOf(workKey(a))).use{q->
            if(q.moveToFirst())q.getString(0)else null
        }
    }
    /** A real active ordinal judgment is sufficient reason to inspect its
     * actual features, but is never a numerical rating. Recheck both exact
     * retained members and the current domain/context in this authority read. */
    fun hasActiveExactComparison(c:Context,candidate:Work):Boolean=read(c){db->
        val current=canonical(candidate);val id=workKey(current)
        if(!id.startsWith("sha:")||!rawSha.matches(id.substring(4)))return@read false
        db.rawQuery("""SELECT e.payload FROM comparison_works cw JOIN events e ON e.id=cw.event
            WHERE cw.work=? AND e.domain=? AND e.kind IN ('comparison','comparison-equal') AND e.active=1""",arrayOf(id,current.domain)).use{q->
            while(q.moveToNext()){
                val pair=JSONObject(q.getString(0));val scope=pair.getJSONObject("context").let{j->canonicalContext(j.keys().asSequence().associateWith{j.getString(it)})}
                val members=listOf("preferred","other").map{workKey(work(pair.getJSONObject(it)))}
                if(id !in members||members.distinct().size!=2||members.any{!it.startsWith("sha:")||!rawSha.matches(it.substring(4))})continue
                if(!contextApplies(current.context,scope))continue
                if(members.all{source->last(db,source)?.let{it.domain==current.domain&&contextApplies(it.context,scope)}==true})return@read true
            }
            false
        }
    }
    /** A confirmed direct feature judgement can justify studying this
     * exact original even if no whole-work rating exists. This admits
     * factual work only; never a synthetic rating or calibration outcome. */
    fun hasActiveExactFeature(c:Context,candidate:Work):Boolean=read(c){db->
        val w=canonical(candidate);val id=workKey(w)
        if(!id.startsWith("sha:")||!rawSha.matches(id.substring(4)))return@read false
        val current=last(db,id)?.takeIf{it.domain==w.domain}?:return@read false
        db.rawQuery("""SELECT payload FROM events WHERE work=? AND domain=? AND kind='feature' AND active=1 AND score IS NOT NULL""",
            arrayOf(id,w.domain)).use{q->
            while(q.moveToNext()){
                val p=JSONObject(q.getString(0))
                if(!p.optBoolean("directExactLibraryFeature")||featureEventScope(p,current)==null)continue
                val f=facet(p.getJSONObject("facet"));val observed=work(p.getJSONObject("work"))
                if(f in observed.facets&&f !in current.facets)continue
                return@read true
            }
            false
        }
    }
    fun ownerRating(c:Context,work:Work):Int?=read(c){db->
        db.rawQuery("SELECT score FROM events WHERE slot=? AND active=1",arrayOf("rating:"+workKey(canonical(work)))).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getInt(0)else null
        }
    }
    fun ratingHistory(c:Context,work:Work,offset:Int=0,limit:Int=50):JSONObject=read(c){db->
        val w=canonical(work);val id=workKey(w);val n=limit.coerceIn(1,100)
        val rows=db.rawQuery("""SELECT id,revision,stamp,score,active FROM events WHERE slot=?
            AND kind='rating' ORDER BY stamp DESC,revision DESC LIMIT ? OFFSET ?""",
            arrayOf("rating:"+id,(n+1).toString(),offset.coerceAtLeast(0).toString())).use{q->
            buildList{while(q.moveToNext())add(JSONObject().put("id",q.getString(0)).put("revision",q.getLong(1))
                .put("observedAt",if(q.getLong(2)>0)q.getLong(2)else JSONObject.NULL)
                .put("score",if(q.isNull(3))JSONObject.NULL else q.getInt(3)).put("active",q.getInt(4)!=0))}
        }
        JSONObject().put("revision",revision(db)).put("identity",w.identity).put("history",JSONArray(rows.take(n)))
            .put("nextOffset",if(rows.size>n)offset+n else JSONObject.NULL).put("predictionErrorsAreSeparate",true)
    }
    fun dependencyTerms(work:Work):Set<String>{
        val w=canonical(work);return (keys(w)+modelTerms(w)+listOf("work:"+workKey(w),"cohort:"+w.cohort)).toSet()
    }
    fun dependencyTerms(c:Context,work:Work,includeExploration:Boolean=false):Set<String> =read(c){db->
        val w=canonical(work);val stored=last(db,workKey(w))
        dependencyTerms(w)+stored?.let(::dependencyTerms).orEmpty()+
            (if(hasConsumption(db,workKey(w)))setOf("consumption-calibration")else emptySet())+
            if(includeExploration)(explorationTerms(w)+stored?.let(::explorationTerms).orEmpty())else emptySet()
    }
    fun dependencyRevision(c:Context,work:Work,includeExploration:Boolean=false):Long=read(c){db->
        val w=canonical(work);val stored=last(db,workKey(w));var r=0L
        val all=(keys(w)+stored?.let(::keys).orEmpty()+modelTerms(w)+stored?.let(::modelTerms).orEmpty()+listOf("work:"+workKey(w),"cohort:"+w.cohort,
            "cohort:"+(stored?.cohort?:w.cohort))+
            (if(hasConsumption(db,workKey(w)))setOf("consumption-calibration")else emptySet())+
            if(includeExploration)(explorationTerms(w)+stored?.let(::explorationTerms).orEmpty())else emptySet()).distinct()
        val domain=stored?.domain?:w.domain
        all.forEach{k->
            db.rawQuery("SELECT revision FROM changed WHERE domain=? AND term=?",arrayOf(domain,k)).use{
                if(it.moveToFirst())r=max(r,it.getLong(0))
            }
        };r
    }
    /** Read the exact persisted dependency frontier without reconstructing
     * or mutating source observations inside another component's transaction. */
    fun dependencyRevisionForTerms(c:Context,domain:String,terms:Set<String>):Long=read(c){db->
        var latest=0L
        for(term in terms)db.rawQuery("SELECT revision FROM changed WHERE domain=? AND term=?",arrayOf(norm(domain),term)).use{r->
            if(r.moveToFirst())latest=max(latest,r.getLong(0))}
        latest
    }
    fun changedDependencies(c:Context,domain:String,sinceRevision:Long,afterTerm:String="",limit:Int=200,throughRevision:Long=Long.MAX_VALUE):List<String> =read(c){db->
        require(throughRevision>=sinceRevision)
        db.rawQuery("SELECT term FROM changed WHERE domain=? AND revision>? AND revision<=? AND term>? ORDER BY term LIMIT ?",
            arrayOf(norm(domain),sinceRevision.toString(),throughRevision.toString(),afterTerm,limit.coerceIn(1,1000).toString())).use{q->
            buildList{while(q.moveToNext())add(q.getString(0))}
        }
    }

    /**
     * Non-parametric native (on-device) nonlinear regression. The model learns
     * only from actual rated cohort examples. Every mode competes on genuinely
     * unseen cohorts against an intercept-only baseline. Interaction kernels
     * use joint feature/representation similarity, not independent tag votes.
     * Absolute ratings never derive solely from relative comparisons.
     */
    internal object Transfer {
        private fun compatible(a:Work,b:Work)=a.domain==b.domain&&contextApplies(b.context,a.context)&&
            a.context.all{(k,v)->b.context[k]?.let{it==v}?:true}&&
            b.context.all{(k,v)->a.context[k]?.let{it==v}?:true}
        private data class Space(val id:String,val revision:String,val dim:Int)
        private fun space(r:Representation)=Space(r.space,r.revision,r.values.size)
        private data class Metric(val scale:DoubleArray,val deviation:DoubleArray,val relevance:DoubleArray)
        /**
         * Fit numerical feature scales and supervised relevance from
         * independent groups, not raw example counts. Learned relevance
         * competes against uniform standardized distance. Frequent but
         * uninformative acoustic energy channels, for example, no longer
         * swamp differences in dynamics. Every fold fits its own metric.
         */
        private fun metrics(rows:List<Example>):Map<Space,Metric> {
            val spaces=rows.flatMap{e->e.work.representations.map{r->space(r) to (e to r)}}
                .groupBy({it.first},{it.second})
            return spaces.mapNotNull{(key,items)->
                val groups=items.groupBy{it.first.work.cohort}
                if(groups.size<3)return@mapNotNull null
                val scale=DoubleArray(key.dim){i->items.maxOf{abs(it.second.values[i])}.takeIf{it>0}?:1.0}
                val vectors=groups.values.map{group->
                    val mean=DoubleArray(key.dim){i->group.map{it.second.values[i]/scale[i]}.average()}
                    mean to group.map{it.first.score.toDouble()}.average()
                }
                val scoreMean=vectors.map{it.second}.average()
                val scoreVar=vectors.map{(it.second-scoreMean).pow(2)}.average()
                val mean=DoubleArray(key.dim){i->vectors.map{it.first[i]}.average()}
                val dev=DoubleArray(key.dim){i->sqrt(vectors.map{(it.first[i]-mean[i]).pow(2)}.average())}
                val relevant=DoubleArray(key.dim){i->
                    if(dev[i]<=1e-12||scoreVar<=1e-12)0.0 else {
                        val covariance=vectors.map{(it.first[i]-mean[i])*(it.second-scoreMean)}.average()
                        (covariance/(dev[i]*sqrt(scoreVar))).coerceIn(-1.0,1.0).pow(2)
                    }
                }
                if(dev.none{it>1e-12})null else key to Metric(scale,dev,relevant)
            }.toMap()
        }
        private fun standardized(a:Representation,b:Representation,metric:Metric,supervised:Boolean):Double{
            var distance=0.0;var total=0.0;var unsupported=0
            for(i in a.values.indices){
                val sd=metric.deviation[i]
                if(sd<=1e-12){
                    // An unprecedented change on a constant training channel
                    // is uncertainty, not positive evidence of similarity.
                    if(abs(a.values[i]/metric.scale[i]-b.values[i]/metric.scale[i])>0.1)unsupported++
                    continue
                }
                val weight=if(supervised)0.10+0.90*metric.relevance[i]else 1.0
                val dx=(a.values[i]/metric.scale[i]-b.values[i]/metric.scale[i])/sd
                distance+=weight*dx.coerceIn(-20.0,20.0).pow(2);total+=weight
            }
            return if(total<=0.0)0.0 else exp(-1.5*distance/total-2.0*unsupported/a.values.size)
        }
        private fun similarity(a:Work,b:Work,mode:Int,metric:Map<Space,Metric> = emptyMap()):Double {
            if(!compatible(a,b))return 0.0
            // Explicitly separated roles: character identity can explain one
            // work without spreading its score to every depiction.
            val left=a.facets.groupBy{it.role};val right=b.facets.groupBy{it.role}
            val roles=left.keys.intersect(right.keys)
            val roleScores=roles.map{r->
                val x=left.getValue(r).toSet();val y=right.getValue(r).toSet()
                val j=x.intersect(y).size.toDouble()/x.union(y).size
                r to j
            }
            val identity=roleScores.filter{it.first=="identity"||it.first=="subject"}.map{it.second}
            val treatment=roleScores.filterNot{it.first=="identity"||it.first=="subject"}.map{it.second}
            val semantic=if(mode==1)treatment.averageOrZero()else roleScores.map{it.second}.averageOrZero()
            // Cosine is calibrated on correct model space/revision and shape.
            // A squared angular-distance kernel learns smooth transfer without
            // requiring the same subject, artist or tag.
            val visual=if(mode !in setOf(2,3,5,6))0.0 else a.representations.flatMap{x->b.representations.filter{
                space(it)==space(x)
            }.map{y->
                if(mode>=5)metric[space(x)]?.let{standardized(x,y,it,mode==6)}?:0.0 else {
                    val sx=x.values.maxOf{abs(it)};val sy=y.values.maxOf{abs(it)}
                    if(sx==0.0||sy==0.0)0.0 else {
                        val u=x.values.map{it/sx};val v=y.values.map{it/sy}
                        val cosine=(u.indices.sumOf{u[it]*v[it]}/sqrt(u.sumOf{it*it}*v.sumOf{it*it})).coerceIn(-1.0,1.0)
                        ((cosine-0.60)/0.40).coerceIn(0.0,1.0).pow(2)
                    }
                }
            }}.maxOrNull()?:0.0
            val contextual=if(a.context==b.context)1.0 else if(contextApplies(b.context,a.context))0.75 else 0.0
            return contextual*when(mode){
                0->semantic
                1->semantic.pow(2)
                2->visual
                3->max(0.70*visual,0.65*semantic.pow(2)+0.35*identity.averageOrZero()*treatment.averageOrZero())
                4->if(roleScores.size>=2) roleScores.map{it.second}.reduce{u,v->u*v} else 0.0
                5,6->visual
                else->0.0
            }
        }
        private fun List<Double>.averageOrZero()=if(isEmpty())0.0 else average()
        private data class Fitted(val rating:Double,val support:Int,val weight:Double,val variance:Double,val refs:List<String>,val conditionalReason:String?=null)
        private fun weighted(rows:List<Example>,weights:DoubleArray):Fitted? {
            // Each cohort contributes at most one unit, regardless of crops,
            // reposts, page count or repeated versions in the working set.
            val groups=rows.indices.groupBy{rows[it].work.cohort}
            var weight=0.0;var total=0.0;var square=0.0;var support=0
            val refs=mutableListOf<Pair<String,Double>>()
            groups.values.forEach{indices->
                val w=indices.sumOf{weights[it]}
                if(w>0.000001){
                    val cap=min(1.0,w)
                    val mean=indices.sumOf{weights[it]*rows[it].score}/w
                    weight+=cap;total+=cap*mean
                    square+=cap*indices.sumOf{weights[it]*rows[it].score.toDouble().pow(2)}/w
                    if(cap>=0.05){
                        support++
                        val best=indices.maxByOrNull{weights[it]}!!
                        refs+=rows[best].event to cap
                    }
                }
            }
            if(support<2||weight<=0.05)return null
            val mean=total/weight
            return Fitted(mean,support,weight,max(0.0,square/weight-mean*mean),refs.sortedByDescending{it.second}.take(12).map{it.first})
        }
        private const val CONDITIONAL_MODE=7
        private fun interactionAxes(w:Work):Map<NexusConditionalPreference.Axis,String> {
            // Identity is a local moderator only, not a transferable taste
            // across characters. Ambiguous multi-valued observations abstain.
            return (contrastFacets(w)+w.facets.filter{it.role in setOf("identity","subject")&&
                it.key in setOf("character","subject","canonical-identity","identity")})
                .groupBy(::family).values.mapNotNull{it.distinct().singleOrNull()}
                .associate{NexusConditionalPreference.Axis(family(it),contrastAxis(it)) to it.value}
        }
        internal fun explorationContrast(query:Work,rows:List<Example>):NexusPreferenceExplorationEvidence.Contrast? {
            val observed=rows.filter{it.work.cohort!=query.cohort&&it.work.identity!=query.identity&&compatible(query,it.work)}
            fun axes(w:Work)=explorationFacets(w).associate{NexusConditionalPreference.Axis(family(it),explorationTreatment(it)) to it.value}
            return NexusPreferenceExplorationEvidence.contrast(axes(query),observed.map{
                NexusConditionalPreference.Observation(it.work.cohort,it.event,it.score,axes(it.work))
            })
        }
        private fun conditionalFit(query:Work,rows:List<Example>):Fitted? {
            val available=rows.filter{it.work.cohort!=query.cohort&&it.work.identity!=query.identity&&compatible(query,it.work)}
            val fit=NexusConditionalPreference.estimate(interactionAxes(query),available.map{
                NexusConditionalPreference.Observation(it.work.cohort,it.event,it.score,interactionAxes(it.work))
            })?:return null
            val axes=interactionAxes(query)
            val pair=fit.axes.joinToString(" and "){axis->
                val roleKey=JSONArray(axis.key.removePrefix("family:"))
                roleKey.getString(1)+"="+axes.getValue(axis)
            }
            return Fitted(fit.score,fit.support,fit.weight,fit.variance,fit.references,
                "observed combination %s (%d-way independent factorial contrast %+.1f; noncausal)".format(Locale.ROOT,pair,fit.axes.size,fit.effect))
        }
        private fun predictionFit(query:Work,rows:List<Example>,mode:Int,metric:Map<Space,Metric>):Fitted? =
            if(mode==CONDITIONAL_MODE)conditionalFit(query,rows)
            else weighted(rows,DoubleArray(rows.size){i->similarity(query,rows[i].work,mode,metric)})

        private data class Qualification(val mode:Int,val error:Double,val baseline:Double,val groups:Int,
                                         val incumbentError:Double?=null,val fallback:Qualification?=null)

        // Small reusable model cache keyed by immutable evidence and actual
        // descriptor values; no persistent assumption of previous calibration.
        private val qualifications=object:LinkedHashMap<String,Qualification?>(16,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Qualification?>?)=size>48
        }
        private fun qualify(rows:List<Example>):Qualification? {
            val key=sha(rows.joinToString("\u001e"){it.event+":"+sha(workJson(it.work).toString())+":"+it.score})
            synchronized(qualifications){if(qualifications.containsKey(key))return qualifications[key]}
            val groups=rows.groupBy{it.work.cohort}
            // Model selection and final evaluation use disjoint groups.
            // Neither exact copies nor near-duplicate cohorts can leak
            // across this boundary; unstable small populations abstain.
            if(groups.size<8){synchronized(qualifications){qualifications[key]=null};return null}
            val ordered=groups.keys.sortedBy{sha("preference-validation-v1:"+it)}
            val holdout=ordered.filterIndexed{i,_->i%4==0}.toSet()
            val calibration=rows.filter{it.work.cohort !in holdout}
            val trainGroups=calibration.groupBy{it.work.cohort}
            val metricsByGroup=if(calibration.none{it.work.representations.isNotEmpty()})emptyMap() else
                trainGroups.keys.associateWith{group->metrics(calibration.filter{it.work.cohort!=group})}
            val candidates=(0..6).mapNotNull{mode->
                var error=0.0;var baseline=0.0;var tested=0
                val sims=Array(calibration.size){i->DoubleArray(calibration.size){j->
                    if(calibration[i].work.cohort==calibration[j].work.cohort)0.0
                    else similarity(calibration[i].work,calibration[j].work,mode,
                        if(mode>=5)metricsByGroup[calibration[i].work.cohort].orEmpty()else emptyMap())
                }}
                trainGroups.forEach{(group,held)->
                    val base=trainGroups.filterKeys{it!=group}.values.map{items->items.map{it.score}.average()}.average()
                    val comparisons=held.mapNotNull{item->
                        val i=calibration.indexOf(item)
                        weighted(calibration,sims[i])?.let{p->abs(p.rating-item.score) to abs(base-item.score)}
                    }
                    if(comparisons.isNotEmpty()){tested++;error+=comparisons.map{it.first}.average();baseline+=comparisons.map{it.second}.average()}
                }
                if(tested>=5&&tested*2>=trainGroups.size&&baseline>0.0&&error<baseline*0.95)
                    Qualification(mode,error/tested,baseline/tested,tested)else null
            }
            val winner=candidates.minByOrNull{it.error}
            val qualified=winner?.let{mode->
                val metric=if(mode.mode>=5)metrics(calibration)else emptyMap()
                val baseline=trainGroups.values.map{items->items.map{it.score}.average()}.average()
                val tests=holdout.mapNotNull{cohort->
                    val held=groups.getValue(cohort)
                    val errors=held.mapNotNull{item->
                        weighted(calibration,DoubleArray(calibration.size){i->similarity(item.work,calibration[i].work,mode.mode,metric)})
                            ?.let{prediction->abs(prediction.rating-item.score) to abs(baseline-item.score)}
                    }
                    if(errors.isEmpty())null else errors.map{it.first}.average() to errors.map{it.second}.average()
                }
                if(tests.size<2||tests.size*2<holdout.size)null else {
                    val error=tests.map{it.first}.average();val control=tests.map{it.second}.average()
                    if(control>0&&error<control*0.95)Qualification(mode.mode,error,control,tests.size)else null
                }
            }
            // The new interaction model is a separate challenger, not
            // another score blended into the incumbent. Select its eligibility
            // with leave-one-cohort-out calibration, then accept only if the
            // untouched held-out cohorts improve against BOTH the neutral
            // estimate and the unchanged incumbent on the same examples.
            data class ConditionalError(val candidate:Double,val neutral:Double,val incumbent:Double)
            fun conditionalErrors(train:List<Example>,test:List<Example>,neutral:Double,
                                  metric:Map<Space,Metric>):ConditionalError? {
                val errors=test.mapNotNull{item->
                    val candidate=conditionalFit(item.work,train)?:return@mapNotNull null
                    val existing=winner?.let{predictionFit(item.work,train,it.mode,metric)}?.rating?:neutral
                    ConditionalError(abs(candidate.rating-item.score),abs(neutral-item.score),abs(existing-item.score))
                }
                if(errors.isEmpty())return null
                return ConditionalError(errors.map{it.candidate}.average(),errors.map{it.neutral}.average(),
                    errors.map{it.incumbent}.average())
            }
            fun improved(errors:List<ConditionalError>,population:Int,minimum:Int)=
                errors.size>=minimum&&errors.size*2>=population&&
                    errors.sumOf{it.candidate}<0.95*errors.sumOf{it.neutral}&&
                    errors.sumOf{it.candidate}<0.95*errors.sumOf{it.incumbent}
            val trial=if(calibration.none{interactionAxes(it.work).size>=2})emptyList()else
                trainGroups.mapNotNull{(group,held)->
                    val training=calibration.filter{it.work.cohort!=group}
                    val neutral=trainGroups.filterKeys{it!=group}.values.map{items->items.map{it.score}.average()}.average()
                    conditionalErrors(training,held,neutral,metricsByGroup[group].orEmpty())
                }
            val conditional=if(improved(trial,trainGroups.size,5)){
                val neutral=trainGroups.values.map{items->items.map{it.score}.average()}.average()
                val metric=if(winner?.mode?.let{it in 5..6}==true)metrics(calibration)else emptyMap()
                val sealed=holdout.mapNotNull{group->conditionalErrors(calibration,groups.getValue(group),neutral,metric)}
                if(improved(sealed,holdout.size,3))Qualification(CONDITIONAL_MODE,sealed.map{it.candidate}.average(),
                    sealed.map{it.neutral}.average(),sealed.size,sealed.map{it.incumbent}.average())else null
            }else null
            val chosen=conditional?.copy(fallback=qualified)?:qualified
            synchronized(qualifications){qualifications[key]=chosen}
            return chosen
        }
        private data class OrdinalSignal(val direction:Double,val support:Int,val refs:List<String>,val explicit:Boolean=false)
        private fun ordinalSignal(query:Work,pairs:List<OrdinalExample>,mode:Int,metric:Map<Space,Metric>,
            excluded:Set<String>):OrdinalSignal? {
            // One comparison is ordinal evidence, not a 0–100 label.
            // Cap shared cohorts and require distinct supporting examples.
            val used=mutableSetOf<String>();var total=0.0;var signed=0.0
            val refs=mutableListOf<String>()
            val candidates=pairs.filter{p->contextApplies(p.context,query.context)&&
                p.preferred.cohort !in excluded&&p.other.cohort !in excluded&&
                p.preferred.identity!=query.identity&&p.other.identity!=query.identity&&
                compatible(query,p.preferred)&&compatible(query,p.other)
            }.map{p->
                val ordinalMode=if(mode==CONDITIONAL_MODE)1 else mode
                val a=similarity(query,p.preferred,ordinalMode,metric);val b=similarity(query,p.other,ordinalMode,metric)
                Triple(p,a,b)
            }.filter{it.second+it.third>=0.05}.sortedByDescending{it.second+it.third}
            for((p,a,b) in candidates){
                if(p.preferred.cohort in used||p.other.cohort in used)continue
                used.add(p.preferred.cohort);used.add(p.other.cohort)
                // Equal appreciation constrains directional difference
                // toward zero, without manufacturing an absolute rating.
                if(!p.equal)signed+=a-b
                total+=a+b;refs+=p.event
            }
            return if(refs.size<2||total<=0.05)null else OrdinalSignal((signed/total).coerceIn(-1.0,1.0),refs.size,refs.take(12))
        }
        private data class OrdinalFit(val coefficient:Double,val adjustedError:Double,val baseError:Double,val sealedGroups:Int)
        private val ordinalFits=object:LinkedHashMap<String,OrdinalFit?>(16,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,OrdinalFit?>?)=size>48
        }
        private fun fitOrdinal(rows:List<Example>,pairs:List<OrdinalExample>,q:Qualification):OrdinalFit? {
            if(pairs.size<3)return null
            val key=sha("ordinal:"+q.mode.toString()+rows.joinToString("\u001e"){it.event+":"+sha(workJson(it.work).toString())+":"+it.score}
                +pairs.joinToString("\u001e"){it.event+":"+sha(workJson(it.preferred).toString())+":"+sha(workJson(it.other).toString())+JSONObject(it.context)+":"+it.equal})
            return fitResidual(rows,q,key){work,metric,excluded->ordinalSignal(work,pairs,q.mode,metric,excluded)}
        }
        /** Feature/statement scores express a facet, never the whole work.
         * Select context-specific owner statements first for the exact facet;
         * otherwise use distinct genuine feature judgement cohorts. */
        private fun featureSignal(query:Work,facts:List<FeatureConstraint>,excluded:Set<String>):OrdinalSignal? {
            val actual=query.facets.toSet()
            val applicable=facts.filter{f->f.facet in actual&&f.facet.role!="owner-quality-dimension"&&
                contextApplies(f.context,query.context)&&f.cohort !in excluded&&f.identity!=query.identity}
            val values=mutableListOf<Double>();val refs=mutableListOf<String>();var explicit=false
            applicable.groupBy{it.facet}.values.forEach{group->
                val statements=group.filter{it.cohort==null}.groupBy{it.context}.values.flatMap{sameScope->
                    val latest=sameScope.maxOf{it.observedAt};sameScope.filter{it.observedAt==latest}
                }
                val maximal=statements.filter{candidate->statements.none{other->
                    other.context.size>candidate.context.size&&contextApplies(candidate.context,other.context)
                }}
                // Incomparable scopes OR truly simultaneous contradictory
                // statements in one scope are unresolved, not a global winner.
                if(maximal.map{it.score}.distinct().size>1)return@forEach
                val statement=maximal.maxWithOrNull(compareBy({it.context.size},{it.observedAt}))
                if(statement!=null){
                    values+=statement.score/100.0;refs+=statement.event;explicit=true
                }else {
                    val cohorts=group.filter{it.cohort!=null}.groupBy{it.cohort}.values
                    if(cohorts.size>=2){
                        values+=cohorts.map{items->
                            val total=items.fold(0L){n,item->Math.addExact(n,item.scoreTotal)}
                            val count=items.fold(0L){n,item->Math.addExact(n,item.exactCount)}
                            total.toDouble()/count/100.0
                        }.average()
                        refs+=cohorts.map{it.maxBy{f->f.observedAt}.event}
                    }
                }
            }
            return if(values.isEmpty())null else OrdinalSignal(values.average(),values.size,refs.distinct().take(12),explicit)
        }
        private fun fitFeature(rows:List<Example>,facts:List<FeatureConstraint>,q:Qualification):OrdinalFit? {
            if(facts.isEmpty())return null
            val key=sha("feature:"+q.mode+rows.joinToString("\u001e"){it.event+":"+sha(workJson(it.work).toString())+":"+it.score}
                +facts.joinToString("\u001e"){it.event+":"+term(it.facet)+":"+it.score+":"+it.exactCount+":"+it.scoreTotal+":"+it.observedAt+":"+it.cohort+":"+it.identity+JSONObject(it.context)})
            return fitResidual(rows,q,key,requireCoverage=false){work,_,excluded->featureSignal(work,facts,excluded)}
        }
        // Both actual ordinal and explicit-feature residuals learn their
        // scalar only against owner-rated calibration cohorts. Separate
        // sealed groups must improve on the unchanged predicted base.
        private fun fitResidual(rows:List<Example>,q:Qualification,key:String,requireCoverage:Boolean=true,
            signalFor:(Work,Map<Space,Metric>,Set<String>)->OrdinalSignal?):OrdinalFit? {
            synchronized(ordinalFits){if(ordinalFits.containsKey(key))return ordinalFits[key]}
            val groups=rows.groupBy{it.work.cohort}
            val held=groups.keys.sortedBy{sha("preference-validation-v1:"+it)}.filterIndexed{i,_->i%4==0}.toSet()
            val calibration=rows.filter{it.work.cohort !in held}
            var cross=0.0;var square=0.0;var support=0
            calibration.groupBy{it.work.cohort}.forEach{(group,items)->
                val train=calibration.filter{it.work.cohort!=group};val metric=if(q.mode in 5..6)metrics(train)else emptyMap()
                val values=items.mapNotNull{item->
                    val base=predictionFit(item.work,train,q.mode,metric)?:return@mapNotNull null
                    val signal=signalFor(item.work,metric,held+group)?:return@mapNotNull null
                    signal.direction to (item.score-base.rating)
                }
                if(values.isNotEmpty()){
                    cross+=values.map{it.first*it.second}.average()
                    square+=values.map{it.first*it.first}.average();support++
                }
            }
            val coefficient=if(support>=5&&cross>0&&square>0)cross/(square+1.0)else 0.0
            val accepted=if(coefficient<=0)null else {
                val metric=if(q.mode in 5..6)metrics(calibration)else emptyMap()
                val errors=held.mapNotNull{group->
                    val values=groups.getValue(group).mapNotNull{item->
                        val base=predictionFit(item.work,calibration,q.mode,metric)?:return@mapNotNull null
                        val signal=signalFor(item.work,metric,held)?:return@mapNotNull null
                        abs((base.rating+coefficient*signal.direction).coerceIn(-100.0,100.0)-item.score) to abs(base.rating-item.score)
                    }
                    if(values.isEmpty())null else values.map{it.first}.average() to values.map{it.second}.average()
                }
                if(errors.size<3||requireCoverage&&errors.size*2<held.size)null else {
                    val error=errors.map{it.first}.average();val base=errors.map{it.second}.average()
                    if(base>0&&error<base*0.95)OrdinalFit(coefficient,error,base,errors.size)else null
                }
            }
            synchronized(ordinalFits){ordinalFits[key]=accepted}
            return accepted
        }
        /** Cross-medium evidence is a centered contrast of one actual typed
         * axis measured in each source medium. Exact shared semantics only;
         * character, artist and generic tags never cross domain. Independent
         * target held-out ratings decide whether it transfers. */
        private fun crossMediaSignal(query:Work,source:List<Example>,excluded:Set<String>):OrdinalSignal? {
            val axes=contrastFacets(query).filter{transferEligible(query.domain,it)}
            if(axes.isEmpty())return null
            val available=source.filter{it.work.domain!=query.domain&&
                it.work.identity!=query.identity&&it.work.cohort!=query.cohort&&it.work.cohort !in excluded&&
                contextApplies(it.work.context,query.context)}
            val effects=mutableListOf<Double>();val refs=mutableListOf<String>()
            for((domain,medium) in available.groupBy{it.work.domain})for(axis in axes){
                if(!transferCompatible(query.domain,domain,axis))continue
                val positive=mutableMapOf<String,MutableList<Example>>()
                val alternate=mutableMapOf<String,MutableList<Example>>()
                for(e in medium){
                    val f=contrastFacets(e.work).singleOrNull{family(it)==family(axis)}?:continue
                    (if(f==axis)positive else alternate).getOrPut(e.work.cohort){mutableListOf()}.add(e)
                }
                // A related set in both cells is ambiguous, not two
                // independent examples. Separate each domain's score scale.
                val common=positive.keys.intersect(alternate.keys)
                common.forEach{positive.remove(it);alternate.remove(it)}
                if(positive.size<2||alternate.size<2)continue
                fun mean(cell:Map<String,List<Example>>)=cell.values.map{items->items.map{it.score}.average()}.average()
                effects+=(mean(positive)-mean(alternate))/200.0
                refs+=(positive.values+alternate.values).map{it.maxBy{row->row.observedAt}.event}
            }
            return if(effects.isEmpty())null else OrdinalSignal(effects.average(),effects.size,refs.distinct().take(12))
        }
        private fun fitCrossMedia(rows:List<Example>,source:List<Example>,q:Qualification):OrdinalFit? {
            if(source.isEmpty())return null
            val key=sha("cross-medium:"+q.mode+rows.joinToString("\u001e"){it.event+":"+sha(workJson(it.work).toString())+":"+it.score}
                +source.joinToString("\u001e"){it.event+":"+sha(workJson(it.work).toString())+":"+it.score})
            // Never use a source cohort that appears anywhere in target
            // qualification, including a different edition in a sealed fold.
            val safe=source.filter{candidate->rows.none{it.work.cohort==candidate.work.cohort||it.work.identity==candidate.work.identity}}
            return fitResidual(rows,q,key){work,_,excluded->crossMediaSignal(work,safe,excluded)}
        }
        private data class ChronologicalFit(val fraction:Double,val error:Double,val base:Double,val tested:Int)
        private val chronologyFits=object:LinkedHashMap<String,ChronologicalFit?>(16,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,ChronologicalFit?>?)=size>48
        }
        private fun temporalWeights(rows:List<Example>,fraction:Double,base:DoubleArray):DoubleArray {
            val dates=rows.map{it.observedAt}.filter{it>0}
            if(dates.isEmpty())return base
            val latest=dates.max();val span=(latest-dates.min()).toDouble()
            if(span<=0)return base
            return DoubleArray(base.size){i->
                // Unknown date is not a stale or new vote. Calibrated
                // relative decay uses observed history, no fixed expiration.
                if(rows[i].observedAt<=0)base[i]
                else base[i]*exp(-ln(2.0)*(latest-rows[i].observedAt).toDouble()/(span*fraction))
            }
        }
        /** Qualify adaptive recency only by forecasting genuine later
         * owner judgments with an entirely earlier model and evidence.
         * Cohorts crossing time boundaries never enter both sides; a
         * changed dated opinion is not fabricated from a previous forecast. */
        private fun fitChronology(rows:List<Example>):ChronologicalFit? {
            val groups=rows.groupBy{it.work.cohort}
            val dated=groups.filterValues{items->items.all{it.observedAt>0}}
            if(dated.size<14||dated.size*4<groups.size*3)return null
            val ordered=dated.keys.sortedWith(compareBy<String>({dated.getValue(it).minOf{row->row.observedAt}},{it}))
            val sealStart=ordered.size-maxOf(3,ordered.size/5)
            val trialStart=sealStart-maxOf(3,ordered.size/5)
            if(trialStart<8)return null
            // Cheap study trigger only. Avoid the chronological validation
            // workload for a stable population. Within-fact differences
            // also detect opposite shifts hidden by the overall average.
            val earlyGroups=ordered.take(ordered.size/2)
            val recentGroups=ordered.drop(ordered.size/2)
            fun period(keys:List<String>):Map<String,Double> {
                val cells=linkedMapOf<String,MutableList<Double>>()
                for(key in keys){
                    val items=dated.getValue(key)
                    cells.getOrPut("overall"){mutableListOf()}.add(items.map{it.score}.average())
                    val facts=items.flatMap{e->contrastFacets(e.work).map{term(it) to e.score}}.groupBy({it.first},{it.second})
                    for((f,values)in facts)cells.getOrPut(f){mutableListOf()}.add(values.average())
                }
                return cells.filterValues{it.size>=3}.mapValues{it.value.average()}
            }
            val earlier=period(earlyGroups);val later=period(recentGroups)
            if(earlier.keys.intersect(later.keys).none{abs(earlier.getValue(it)-later.getValue(it))>=5.0})return null
            val key=sha("temporal:"+rows.joinToString("\u001e"){it.event+":"+sha(workJson(it.work).toString())+":"+it.score+":"+it.observedAt})
            synchronized(chronologyFits){if(chronologyFits.containsKey(key))return chronologyFits[key]}
            val fractions=listOf(0.25,0.5,1.0)
            // Bound spent validation work by taking evenly spaced distinct
            // chronological groups, not a population or training ceiling.
            fun representatives(range:IntRange)=if(range.count()<=6)range.toList()
                else (0..5).map{range.first+it*(range.last-range.first)/5}.distinct()
            data class Errors(val base:Double,val candidates:List<Double>)
            fun outcomes(indices:List<Int>):List<Errors> = indices.mapNotNull{index->
                val held=dated.getValue(ordered[index]);val boundary=held.minOf{it.observedAt}
                val training=ordered.take(index).filter{k->dated.getValue(k).maxOf{it.observedAt}<boundary}
                    .flatMap{dated.getValue(it)}
                // Requalify model choice without any future observations.
                val q=qualify(training)?.takeUnless{it.mode==CONDITIONAL_MODE}?:return@mapNotNull null
                val metric=if(q.mode in 5..6)metrics(training)else emptyMap()
                val tests=held.mapNotNull{row->
                    val similarities=DoubleArray(training.size){i->similarity(row.work,training[i].work,q.mode,metric)}
                    val plain=weighted(training,similarities)?:return@mapNotNull null
                    val fits=fractions.map{fraction->weighted(training,temporalWeights(training,fraction,similarities))}
                    if(fits.any{it==null})return@mapNotNull null
                    Errors(abs(plain.rating-row.score),fits.map{abs(it!!.rating-row.score)})
                }
                if(tests.isEmpty())null else Errors(tests.map{it.base}.average(),
                    fractions.indices.map{i->tests.map{it.candidates[i]}.average()})
            }
            val trials=outcomes(representatives(trialStart until sealStart))
            val trialBase=trials.map{it.base}.average()
            val winner=if(trials.size>=3&&trialBase>0.0)fractions.indices.minByOrNull{i->trials.map{it.candidates[i]}.average()}
                ?.takeIf{i->trials.map{it.candidates[i]}.average()<trialBase*0.9}else null
            val accepted=winner?.let{i->
                val sealed=outcomes(representatives(sealStart until ordered.size))
                val plain=sealed.map{it.base}.average();val improved=sealed.map{it.candidates[i]}.average()
                if(sealed.size>=3&&plain>0.0&&improved<plain*0.9)ChronologicalFit(fractions[i],improved,plain,sealed.size)else null
            }
            synchronized(chronologyFits){chronologyFits[key]=accepted}
            return accepted
        }
        private data class ObservedFit(val model:NexusObservedPreferenceRegressor.Model,val error:Double,
                                       val neutral:Double,val incumbent:Double,val groups:Int)
        private val observedFits=object:LinkedHashMap<String,ObservedFit?>(16,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,ObservedFit?>?)=size>48
        }
        private fun representation(w:Work,key:Space)=w.representations.singleOrNull{space(it)==key}
        private fun observedModel(rows:List<Example>,key:Space)=NexusObservedPreferenceRegressor.Model.fit(rows.mapNotNull{row->
            representation(row.work,key)?.let{NexusObservedPreferenceRegressor.Observation(
                row.work.cohort,row.event,row.score,it.values)}
        })
        private data class ObservedError(val learned:Double,val neutral:Double,val alternatives:List<Double>)
        private fun observedErrors(training:List<Example>,testing:List<Example>,key:Space,modes:List<Int>):List<ObservedError>{
            val model=observedModel(training,key)?:return emptyList()
            val neutral=training.groupBy{it.work.cohort}.values.map{items->items.map{it.score}.average()}.average()
            val metric=if(modes.any{it in 5..6})metrics(training)else emptyMap()
            return testing.groupBy{it.work.cohort}.values.mapNotNull{group->
                val errors=group.mapNotNull{item->
                    val vector=representation(item.work,key)?:return@mapNotNull null
                    val predicted=model.predict(vector.values)?:return@mapNotNull null
                    ObservedError(abs(predicted.rating-item.score),abs(neutral-item.score),modes.map{mode->
                        abs((predictionFit(item.work,training,mode,metric)?.rating?:neutral)-item.score)
                    })
                }
                if(errors.isEmpty())null else ObservedError(errors.map{it.learned}.average(),errors.map{it.neutral}.average(),
                    modes.indices.map{i->errors.map{it.alternatives[i]}.average()})
            }
        }
        /** A competing signed continuous/nonlinear learner on a single exact
         * native observation space. Calibration chooses the incumbent model
         * using only the nonsealed cohorts; neither its choice, feature
         * scaling, learned coefficients nor coverage uses sealed ratings.
         * All comparisons are paired on the same supported held-out cohorts.
         * No cross-edition/domain representation equivalence is assumed. */
        private fun qualifyObserved(rows:List<Example>,key:Space):ObservedFit?{
            val samples=rows.filter{representation(it.work,key)!=null}
            val groups=samples.groupBy{it.work.cohort}
            // Need at least eight independent training cohorts in each
            // calibration fold, with additional separate sealed cohorts.
            if(groups.size<18)return null
            val cacheKey=sha("observed-kernel-ridge-v1:"+key.toString()+samples.joinToString("\u001e"){
                it.event+":"+sha(workJson(it.work).toString())+":"+it.score
            })
            synchronized(observedFits){if(observedFits.containsKey(cacheKey))return observedFits[cacheKey]}
            val order=groups.keys.sortedBy{sha("observed-regression-validation-v1:"+it)}
            val held=order.filterIndexed{i,_->i%4==0}.toSet()
            val calibration=order.filter{it !in held}
            val training=samples.filter{it.work.cohort !in held}
            // Three cohort-disjoint folds keep the cubic solve a small
            // bounded task on the existing indexed sample, not the Library.
            val modes=(0..CONDITIONAL_MODE).toList()
            val trial=(0..2).flatMap{fold->
                val withheld=calibration.filterIndexed{i,_->i%3==fold}.toSet()
                observedErrors(training.filter{it.work.cohort !in withheld},training.filter{it.work.cohort in withheld},key,modes)
            }
            val winner=modes.indices.minByOrNull{i->trial.sumOf{it.alternatives[i]}}!!
            fun beats(errors:List<ObservedError>,population:Int,minimum:Int,alternative:Int)=
                errors.size>=minimum&&errors.size*2>=population&&
                    errors.sumOf{it.learned}<0.95*errors.sumOf{it.neutral}&&
                    errors.sumOf{it.learned}<0.95*errors.sumOf{it.alternatives[alternative]}
            val fit=if(beats(trial,calibration.size,6,winner)){
                val sealed=observedErrors(training,samples.filter{it.work.cohort in held},key,listOf(modes[winner]))
                if(beats(sealed,held.size,3,0))observedModel(samples,key)?.let{model->
                    ObservedFit(model,sealed.map{it.learned}.average(),sealed.map{it.neutral}.average(),
                        sealed.map{it.alternatives[0]}.average(),sealed.size)
                }else null
            }else null
            synchronized(observedFits){observedFits[cacheKey]=fit}
            return fit
        }
        private data class SmallFit(val model:NexusObservedPreferenceRegressor.Model,val error:Double,
                                    val baseline:Double,val evaluated:Int,val seal:NexusSparsePreferenceSeal.Seal?)
        private val smallFits=object:LinkedHashMap<String,SmallFit?>(16,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,SmallFit?>?)=size>48
        }

        /** Before there are enough independent rated originals for nested
         * model selection, use one fixed regularized nonlinear model. Select
         * the representation by coverage BEFORE looking at the ratings;
         * each leave-one-cohort-out prediction fits only the other cohorts.
         * This is provisional evidence, never sealed qualification. */
        private fun smallFit(rows:List<Example>,key:Space):SmallFit?{
            val samples=rows.mapNotNull{row->representation(row.work,key)?.let{
                NexusObservedPreferenceRegressor.Observation(row.work.cohort,row.event,row.score,it.values)
            }}
            val groups=samples.distinctBy{it.event}.groupBy{it.cohort}
            // A compatible exact acquired representation can have its own
            // small population even when the Library contains much more
            // rated evidence in other spaces. Between the first three and
            // the eighteen-cohort nested test, fixed cross-fit remains
            // provisional; no evidence-count discontinuity at eight.
            if(groups.size !in 3..17)return null
            val stable=sha("small-native-regression/2:"+key.toString()+samples.joinToString("\u001e"){
                it.event+":"+it.score+":"+it.cohort+":"+JSONArray(it.values).toString()
            })
            synchronized(smallFits){if(smallFits.containsKey(stable))return smallFits[stable]}
            val errors=groups.mapNotNull{(withheld,held)->
                val others=groups.filterKeys{it!=withheld}
                val training=others.values.flatten()
                val model=NexusObservedPreferenceRegressor.Model.fitSmall(training)?:return@mapNotNull null
                val neutral=others.values.map{group->group.map{it.score}.average()}.average()
                val paired=held.mapNotNull{item->model.predict(item.values)?.let{predicted->
                    abs(predicted.rating-item.score) to abs(neutral-item.score)
                }}
                if(paired.isEmpty())null else paired.map{it.first}.average() to paired.map{it.second}.average()
            }
            val baseline=errors.sumOf{it.second}
            val error=errors.sumOf{it.first}
            val crossFit=errors.size>=3&&errors.size*2>=groups.size&&baseline>0.0&&error<baseline*0.95
            val seal=NexusSparsePreferenceSeal.qualify(samples)
            // An independently qualified seal need not be rejected merely
            // because leave-one-out edge cohorts went beyond the smaller
            // fold's observed support. Conversely cross-fit alone grants
            // study but never authorizes disposal.
            val accepted=if(crossFit||seal!=null)
                NexusObservedPreferenceRegressor.Model.fitSmall(samples)?.let{SmallFit(it,
                    if(crossFit)error/errors.size else seal!!.error,
                    if(crossFit)baseline/errors.size else seal!!.neutral,
                    if(crossFit)errors.size else seal!!.groups,seal)}
                else null
            synchronized(smallFits){smallFits[stable]=accepted}
            return accepted
        }
        private fun smallEstimate(query:Work,rows:List<Example>,revision:Long):Estimate?{
            if(rows.isEmpty()||query.representations.isEmpty())return null
            val contexts=rows.groupBy{it.work.context}.entries.filter{contextApplies(it.key,query.context)}.mapNotNull{entry->
                val ordered=query.representations.map{r->Triple(r,space(r),entry.value.filter{
                    representation(it.work,space(r))!=null
                }.map{it.work.cohort}.distinct().size)}.filter{it.third in 3..17}
                    .sortedWith(compareByDescending<Triple<Representation,Space,Int>>{it.third}
                        .thenBy{it.second.id}.thenBy{it.second.revision})
                // Choose only by exact representation coverage, not by
                // trying models until one happens to predict well.
                ordered.firstOrNull()?.let{entry to it}
            }.sortedWith(compareByDescending<Pair<Map.Entry<Map<String,String>,List<Example>>,Triple<Representation,Space,Int>>>{it.first.key.size}
                .thenByDescending{it.second.third}.thenBy{JSONObject(it.first.key.toSortedMap()).toString()})
            val chosen=contexts.firstOrNull()?:return null
            val scope=chosen.first.key
            if(contexts.any{other->other.first.key!=scope&&other.first.key.size==scope.size&&
                !contextApplies(other.first.key,scope)&&!contextApplies(scope,other.first.key)})return null
            val (r,key,_)=chosen.second
            val fit=smallFit(chosen.first.value,key)?:return null
            val predicted=fit.model.predict(r.values)?:return null
            // Independent sealed target evidence can now qualify an
            // ordinary operational suggestion even in a small population.
            // Cross-fit alone remains an internal study signal, not a
            // substitute for a supported rating.
            val seal=fit.seal
            val confidence=if(seal!=null)
                ((1.0-seal.signTail)*min(1.0,predicted.weight/3.0)*(1.0-seal.error/100.0).coerceIn(0.0,1.0)*
                    (if(scope==query.context)1.0 else 0.75)).coerceIn(0.0,0.99)
                else (fit.evaluated.toDouble()/(fit.evaluated+8.0)*
                    min(1.0,predicted.weight/3.0)*(1.0-fit.error/100.0).coerceIn(0.0,1.0)*
                    (if(scope==query.context)1.0 else 0.75)).coerceIn(0.0,0.49)
            return Estimate(predicted.rating.roundToInt().coerceIn(-100,100),confidence,revision,predicted.support,
                if(seal!=null)"Sparse native representation regression: %d independently sealed cohorts, mean error %.1f (neutral %.1f)".format(
                    Locale.ROOT,seal.groups,seal.error,seal.neutral)
                else "Provisional exact native representation regression: %d independent cross-fitted cohorts, mean error %.1f (neutral %.1f); not yet sealed qualification".format(
                    Locale.ROOT,fit.evaluated,fit.error,fit.baseline),predicted.references,
                family=if(seal!=null)"native-sparse-sealed-regression" else PROVISIONAL_FAMILY)
        }

        /** Only already rated and represented evidence is examined. When a
         * small model actually transfers across held-out cohorts, factual
         * local study of unrated originals can become useful before the
         * ordinary eight-cohort nested qualification. No source fetching. */
        internal fun canStudyEarly(rows:List<Example>,spaceId:String?,revision:String?):Boolean{
            if(rows.map{it.work.cohort}.distinct().size !in 3..7)return false
            val scope=rows.filter{it.work.context.isEmpty()}
            val bank=scope.flatMap{row->row.work.representations.filter{
                spaceId==null||it.space==spaceId&&it.revision==revision
            }.map{space(it) to row.work.cohort}}.groupBy({it.first},{it.second})
            // Do not try each bank until something passes. Choose coverage
            // from actual independent originals with no rating-based tuning.
            val key=bank.entries.sortedWith(compareByDescending<Map.Entry<Space,List<String>>>{it.value.distinct().size}
                .thenBy{it.key.id}.thenBy{it.key.revision}).firstOrNull{it.value.distinct().size>=3}?.key?:return false
            return smallFit(scope,key)!=null
        }

        private fun observedEstimate(query:Work,rows:List<Example>,revision:Long):Estimate?{
            // A richer query can match several independent owner scopes.
            // Never pool incomparable contexts into a new absolute score.
            // Prefer a supported narrower cell; broader same-cell learning
            // remains possible if the narrower scope has not been measured.
            val contexts=rows.groupBy{it.work.context}.entries.sortedWith(
                compareByDescending<Map.Entry<Map<String,String>,List<Example>>>{it.key.size}
                    .thenByDescending{it.value.map{e->e.work.cohort}.distinct().size}
                    .thenBy{JSONObject(it.key.toSortedMap()).toString()})
            if(contexts.isEmpty())return null
            for((scope,scoped) in contexts){
                if(!contextApplies(scope,query.context))continue
                // Two unrelated maximal contexts with adequate numerical
                // support cannot be ranked as if one were an owner priority.
                val incomparable=contexts.any{other->other.key!=scope&&other.key.size==scope.size&&
                    !contextApplies(other.key,scope)&&!contextApplies(scope,other.key)&&
                    other.value.any{e->query.representations.any{r->
                        representation(e.work,space(r))!=null}}&&other.value.map{e->e.work.cohort}.distinct().size>=18}
                if(incomparable)continue
                val spaces=query.representations.map{r->r to space(r)}.map{(r,key)->
                    Triple(r,key,scoped.filter{representation(it.work,key)!=null}.map{it.work.cohort}.distinct().size)
                }.sortedWith(compareByDescending<Triple<Representation,Space,Int>>{it.third}.thenBy{it.second.id}.thenBy{it.second.revision})
                for((r,key,_) in spaces){
                    val qualified=qualifyObserved(scoped,key)?:continue
                    val result=qualified.model.predict(r.values)?:continue
                    val confidence=(min(1.0,result.weight/4)*min(1.0,qualified.groups/12.0)*
                        (1.0-qualified.error/100).coerceIn(0.0,1.0)*(if(scope==query.context)1.0 else 0.75)).coerceIn(0.0,0.99)
                    return Estimate(result.rating.roundToInt().coerceIn(-100,100),confidence,revision,result.support,
                        "Independent held-out native representation regression: mean error %.1f (neutral %.1f; competing family %.1f); learned continuous effects and interactions".format(
                            Locale.ROOT,qualified.error,qualified.neutral,qualified.incumbent),result.references,
                        family="native-signed-interaction-regression")
                }
            }
            return null
        }
        private data class SharedBank(val representation:Representation,val target:List<Example>,val source:List<Example>,
            val scope:Map<String,String>,val domain:String,val sourceScope:Map<String,String>){
            val targetCohorts get()=target.map{it.work.cohort}.distinct().size
            val sourceCohorts get()=source.map{it.work.cohort}.distinct().size
        }
        private fun sharedBank(query:Work,rows:List<Example>,foreign:List<Example>):SharedBank?{
            if(query.representations.isEmpty()||foreign.isEmpty())return null
            val own=rows.filter{it.work.domain==query.domain&&contextApplies(it.work.context,query.context)}
            // Different file or edition aliases in the same cohort cannot
            // become independent source training and target validation.
            val targetIdentities=own.map{it.work.identity}.toSet()+query.identity
            val targetCohorts=own.map{it.work.cohort}.toSet()+query.cohort
            val available=foreign.filter{it.work.domain!=query.domain&&it.work.identity !in targetIdentities&&
                it.work.cohort !in targetCohorts&&contextApplies(it.work.context,query.context)}
            val candidates=mutableListOf<SharedBank>()
            for(r in query.representations){
                val key=space(r)
                for((context,scoped)in own.filter{representation(it.work,key)!=null}.groupBy{it.work.context}){
                    if(scoped.map{it.work.cohort}.distinct().size<3)continue
                    for((medium,inDomain)in available.filter{representation(it.work,key)!=null}.groupBy{it.work.domain})
                        for((sourceContext,matched)in inDomain.groupBy{it.work.context}){
                            if(!contextApplies(sourceContext,context)||matched.map{it.work.cohort}.distinct().size<4)continue
                            candidates+=SharedBank(r,scoped,matched,context,medium,sourceContext)
                        }
                }
            }
            // Coverage and context specificity select the bank before any
            // scores are inspected; do not shop across coincidental fits.
            val ordered=candidates.sortedWith(compareByDescending<SharedBank>{it.scope.size}
                .thenByDescending{it.targetCohorts}.thenByDescending{it.sourceScope.size}
                .thenByDescending{it.sourceCohorts}.thenBy{it.representation.space}
                .thenBy{it.representation.revision}.thenBy{it.domain})
            val chosen=ordered.firstOrNull()?:return null
            if(ordered.any{it.scope.size==chosen.scope.size&&it.scope!=chosen.scope&&
                !contextApplies(it.scope,chosen.scope)&&!contextApplies(chosen.scope,it.scope)})return null
            return chosen
        }
        private fun sharedRows(rows:List<Example>,r:Representation)=rows.mapNotNull{row->
            representation(row.work,space(r))?.let{
                NexusObservedPreferenceRegressor.Observation(row.work.cohort,row.event,row.score,it.values)
            }
        }
        private fun sharedEstimate(query:Work,rows:List<Example>,foreign:List<Example>,revision:Long):Estimate?{
            val bank=sharedBank(query,rows,foreign)?:return null
            val fitted=NexusSharedRepresentationTransfer.estimate(sharedRows(bank.target,bank.representation),
                sharedRows(bank.source,bank.representation),bank.representation.values)?:return null
            // The sparse cross-fit may justify actual study, but only
            // independently sealed target evidence becomes a suggested
            // rating. Qualified suggestions use the ordinary rating policy.
            if(!fitted.independentlyQualified)return null
            return Estimate(fitted.rating.roundToInt().coerceIn(-100,100),
                fitted.confidence*(if(bank.scope==query.context)1.0 else 0.75),revision,fitted.targetCohorts,
                "Shared native "+bank.representation.space+" transfer from "+bank.domain+
                    (": %d independently sealed target cohorts (of %d), mean error %.1f (neutral %.1f; target-only %.1f), %d independent source cohorts. No foreign absolute score." .format(
                    Locale.ROOT,fitted.sealedCohorts,fitted.targetCohorts,fitted.error,fitted.neutralError,fitted.targetOnlyError,fitted.sourceCohorts)),
                fitted.references,family="native-shared-space-calibrated")
        }
        private data class OrdinalBank(val representation:Representation,val target:List<Example>,
            val scope:Map<String,String>,val choices:List<NexusOrdinalNativeResponse.Choice>){
            val targetCohorts get()=target.map{it.work.cohort}.distinct().size
        }
        private fun ordinalBank(query:Work,rows:List<Example>,pairs:List<OrdinalExample>):OrdinalBank?{
            if(query.representations.isEmpty()||pairs.isEmpty())return null
            val own=rows.filter{it.work.domain==query.domain&&contextApplies(it.work.context,query.context)}
            val excluded=own.map{it.work.cohort}.toSet()+query.cohort
            val identities=own.map{it.work.identity}.toSet()+query.identity
            val banks=mutableListOf<OrdinalBank>()
            for(r in query.representations){
                val key=space(r)
                for((scope,target)in own.filter{representation(it.work,key)!=null}.groupBy{it.work.context}){
                    if(target.map{it.work.cohort}.distinct().size<3)continue
                    val choices=pairs.mapNotNull{p->
                        if(p.equal||p.preferred.domain!=query.domain||p.other.domain!=query.domain||
                            p.preferred.cohort in excluded||p.other.cohort in excluded||
                            p.preferred.identity in identities||p.other.identity in identities||
                            !contextApplies(p.context,scope)||!contextApplies(p.preferred.context,scope)||
                            !contextApplies(p.other.context,scope))return@mapNotNull null
                        val a=representation(p.preferred,key)?:return@mapNotNull null
                        val b=representation(p.other,key)?:return@mapNotNull null
                        NexusOrdinalNativeResponse.Choice(p.event,p.preferred.cohort,p.other.cohort,a.values,b.values)
                    }
                    if(choices.size>=3)banks+=OrdinalBank(r,target,scope,choices)
                }
            }
            // One applicable exact producer space chosen by coverage alone.
            val sorted=banks.sortedWith(compareByDescending<OrdinalBank>{it.scope.size}
                .thenByDescending{it.targetCohorts}.thenByDescending{bank->bank.choices.flatMap{listOf(it.preferredCohort,it.otherCohort)}.distinct().size}
                .thenBy{it.representation.space}.thenBy{it.representation.revision})
            val chosen=sorted.firstOrNull()?:return null
            if(sorted.any{it.scope.size==chosen.scope.size&&it.scope!=chosen.scope&&
                !contextApplies(it.scope,chosen.scope)&&!contextApplies(chosen.scope,it.scope)})return null
            return chosen
        }
        private fun sparseOrdinalEstimate(query:Work,rows:List<Example>,pairs:List<OrdinalExample>,revision:Long):Estimate?{
            val bank=ordinalBank(query,rows,pairs)?:return null
            val result=NexusSharedRepresentationTransfer.estimateOrdinal(sharedRows(bank.target,bank.representation),
                bank.choices,bank.representation.values)?:return null
            if(!result.independentlyQualified)return null
            return Estimate(result.rating.roundToInt().coerceIn(-100,100),
                result.confidence*(if(bank.scope==query.context)1.0 else 0.75),revision,result.targetCohorts,
                "Actual independent ordinal choices in "+bank.representation.space+
                    (": %d sealed numerical target cohorts (of %d), error %.1f (neutral %.1f; target-only %.1f); %d independently observed pair choices. No numerical vote inferred from a choice.".format(
                        Locale.ROOT,result.sealedCohorts,result.targetCohorts,result.error,result.neutralError,result.targetOnlyError,result.sourceCohorts)),
                result.references,family="native-ordinal-sealed-calibration")
        }
        internal fun canStudyOrdinal(query:Work,rows:List<Example>,pairs:List<OrdinalExample>):Boolean{
            val bank=ordinalBank(query,rows,pairs)?:return false
            return NexusSharedRepresentationTransfer.admitsOrdinalStudy(sharedRows(bank.target,bank.representation),bank.choices)
        }
        internal fun canStudyShared(query:Work,rows:List<Example>,foreign:List<Example>):Boolean{
            val bank=sharedBank(query,rows,foreign)?:return false
            return NexusSharedRepresentationTransfer.admitsStudy(sharedRows(bank.target,bank.representation),
                sharedRows(bank.source,bank.representation))
        }
        private val crossDomainFits=object:LinkedHashMap<String,NexusCrossDomainPreference.Qualified?>(16,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,NexusCrossDomainPreference.Qualified?>?)=size>48
        }
        /** An unfamiliar media domain need not await owner ratings of that
         * media when a shared producer has already demonstrated independent
         * whole-domain transfer. Select a bank by context/coverage only; no
         * hunt among source models for a conveniently high or low score. */
        private fun crossDomainEstimate(query:Work,own:List<Example>,foreign:List<Example>,revision:Long):Estimate? {
            data class Bank(val r:Representation,val key:Space,val scope:Map<String,String>,val rows:List<Example>)
            val ownCohorts=own.map{it.work.cohort}.toSet()+query.cohort
            val ownIdentities=own.map{it.work.identity}.toSet()+query.identity
            val source=foreign.filter{it.work.domain!=query.domain&&it.work.cohort !in ownCohorts&&
                it.work.identity !in ownIdentities&&contextApplies(it.work.context,query.context)&&
                it.work.identity.startsWith("sha:")}
            val banks=query.representations.flatMap{r->
                val key=space(r)
                source.filter{representation(it.work,key)!=null}.groupBy{it.work.context}.mapNotNull{(scope,items)->
                    val groups=items.groupBy{it.work.domain}.values.count{g->g.map{it.work.cohort}.distinct().size>=3}
                    if(groups<2)null else Bank(r,key,scope,items)
                }
            }.sortedWith(compareByDescending<Bank>{it.scope.size}.thenByDescending{it.rows.map{e->e.work.domain}.distinct().size}
                .thenByDescending{it.rows.map{e->e.work.cohort}.distinct().size}.thenBy{it.key.id}.thenBy{it.key.revision})
            val bank=banks.firstOrNull()?:return null
            if(banks.any{it.scope.size==bank.scope.size&&it.scope!=bank.scope&&
                !contextApplies(it.scope,bank.scope)&&!contextApplies(bank.scope,it.scope)})return null
            val rows=bank.rows.sortedBy{it.event}.mapNotNull{e->representation(e.work,bank.key)?.let{r->
                NexusCrossDomainPreference.Row(e.work.domain,e.work.cohort,e.event,e.score,r.values)
            }}
            val cacheKey=sha("foreign-domain-proof-v1:"+bank.key.toString()+rows.joinToString("\u001e"){
                it.domain+":"+it.cohort+":"+it.event+":"+it.score+":"+JSONArray(it.values).toString()
            })
            val qualified=synchronized(crossDomainFits){
                if(crossDomainFits.containsKey(cacheKey))crossDomainFits[cacheKey]
                else NexusCrossDomainPreference.qualify(rows).also{crossDomainFits[cacheKey]=it}
            }?:return null
            // Even one independent owner judgment in the actual target
            // domain can contradict the borrowed response. Never disregard
            // it simply because a target-only model cannot yet be fitted.
            val checks=own.filter{contextApplies(bank.scope,it.work.context)}.mapNotNull{e->
                representation(e.work,bank.key)?.let{r->qualified.predict(r.values)?.let{abs(it.rating-e.score)}}
            }
            if(checks.any{it>max(15.0,2.0*qualified.error)})return null
            val fit=qualified.predict(bank.r.values)?:return null
            val confidence=fit.confidence*(if(bank.scope==query.context)1.0 else 0.75)
            return Estimate(fit.rating.roundToInt().coerceIn(-100,100),confidence,revision,fit.support,
                "Shared exact native "+bank.key.id+" response; "+qualified.domains.joinToString(", ")+" held out in turn; "+
                    ("%d independently tested cohorts, mean error %.1f".format(Locale.ROOT,qualified.testedCohorts,qualified.error)),
                fit.references,family="native-cross-domain-heldout-response")
        }
        fun predict(query:Work,rows:List<Example>,revision:Long,pairs:List<OrdinalExample> = emptyList(),
            features:List<FeatureConstraint> = emptyList(),crossMedia:List<Example> = emptyList(),
            sharedMedia:List<Example> = emptyList()):Estimate? {
            val eligible=rows.filter{it.work.identity!=query.identity&&it.work.cohort!=query.cohort&&compatible(query,it.work)}.sortedBy{it.event}
            fun independentlyObserved()=observedEstimate(query,eligible,revision)
                ?:sparseOrdinalEstimate(query,eligible,pairs,revision)
                ?:sharedEstimate(query,eligible,sharedMedia,revision)?:crossDomainEstimate(query,eligible,sharedMedia,revision)?:smallEstimate(query,eligible,revision)
            val selected=qualify(eligible)?:return independentlyObserved()
            // A qualified interaction still abstains if this particular
            // work has incomplete/ambiguous cells. Use the independently
            // qualified predecessor when available, not invented contrasts.
            val conditional=if(selected.mode==CONDITIONAL_MODE)conditionalFit(query,eligible)else null
            val q=if(selected.mode==CONDITIONAL_MODE&&conditional==null)selected.fallback?:return independentlyObserved() else selected
            val metric=if(q.mode in 5..6)metrics(eligible)else emptyMap()
            val fit=conditional?:predictionFit(query,eligible,q.mode,metric)?:return independentlyObserved()
            val concordance=(1.0-sqrt(fit.variance)/100).coerceIn(0.0,1.0)
            val confidence=(min(1.0,fit.weight/4)*min(1.0,q.groups/12.0)*
                (1.0-q.error/100).coerceIn(0.0,1.0)*(0.5+0.5*concordance)).coerceIn(0.0,0.99)
            val names=listOf("contextual facets","treatment transfer","native observed representation","joint treatment/representation","interaction",
                "variance-normalized native representation","learned feature relevance in native representation","independent factorial conditional contrasts")
            val families=listOf("contextual-facets","treatment-transfer","native-cosine","joint-treatment-native","interaction","native-normalized","native-learned-relevance","factorial-conditional")
            val ordinal=fitOrdinal(eligible,pairs,q)
            val ordSignal=ordinal?.let{ordinalSignal(query,pairs,q.mode,metric,setOf(query.cohort))}
            val feature=fitFeature(eligible,features,q)
            val featSignal=feature?.let{featureSignal(query,features,setOf(query.cohort))}
            // Never stack two correlated residual corrections. A validated
            // applicable explicit statement has priority; otherwise prefer
            // a validated actual pair choice, then feature judgements. No
            // hyperparameter or adjustment winner is selected from sealed
            // error magnitude.
            val useOrdinal=ordinal!=null&&ordSignal!=null&&abs(ordSignal.direction)>1e-8
            val useFeature=feature!=null&&featSignal!=null&&abs(featSignal.direction)>1e-8
            val selectedFeature=useFeature&&(featSignal!!.explicit||!useOrdinal)
            val cross=if(!selectedFeature&&!useOrdinal)fitCrossMedia(eligible,crossMedia,q)else null
            val crossSignal=cross?.let{crossMediaSignal(query,crossMedia.filter{candidate->eligible.none{it.work.identity==candidate.work.identity}},eligible.map{it.work.cohort}.toSet()+query.cohort)}
            val useCross=cross!=null&&crossSignal!=null&&abs(crossSignal.direction)>1e-8
            val adjustment=if(selectedFeature)feature else if(useOrdinal)ordinal else if(useCross)cross else null
            val signal=if(selectedFeature)featSignal else if(useOrdinal)ordSignal else if(useCross)crossSignal else null
            // Do not compose corrections validated against different
            // baselines. Explicit feature/ordinal/cross-domain corrections
            // retain their established priority. Temporal adaptation is an
            // independently competing alternative only.
            val chronology=if(adjustment==null&&q.mode!=CONDITIONAL_MODE)fitChronology(eligible)else null
            val temporal=chronology?.let{weighted(eligible,temporalWeights(eligible,it.fraction,
                DoubleArray(eligible.size){i->similarity(query,eligible[i].work,q.mode,metric)}))}
            // Preserve independently qualified scoped explicit/ordinal,
            // cross-medium and temporal adjustments. The regression is a
            // competing base model, not an unvalidated stacked correction.
            if(adjustment==null&&temporal==null)observedEstimate(query,eligible,revision)?.let{return it}
            val score=if(adjustment!=null&&signal!=null)fit.rating+adjustment.coefficient*signal.direction else temporal?.rating?:fit.rating
            val kind=if(selectedFeature)"scoped feature/statement judgments"else if(useOrdinal)"owner comparisons"else "cross-medium treatment contrasts"
            val reason="Independent held-out cohort validation: mean error %.1f (baseline %.1f); %s".format(Locale.ROOT,q.error,q.baseline,names[q.mode])+
                (q.incumbentError?.let{"; unchanged competing-family comparison %.1f".format(Locale.ROOT,it)}?:"")+
                (fit.conditionalReason?.let{"; "+it}?:"")+
                if(adjustment!=null)"; calibrated %s improve paired sealed error %.1f → %.1f".format(Locale.ROOT,kind,adjustment.baseError,adjustment.adjustedError)
                else if(temporal!=null&&chronology!=null)"; chronological held-out adaptation improved %.1f → %.1f".format(Locale.ROOT,chronology.base,chronology.error)else ""
            val finalFit=temporal?:fit
            val refs=(finalFit.refs+signal?.refs.orEmpty()).distinct().take(24)
            val effectiveConfidence=if(temporal!=null&&chronology!=null)min(confidence,min(1.0,temporal.weight/4)*
                min(1.0,chronology.tested/6.0)*(1.0-chronology.error/100).coerceIn(0.0,1.0))else confidence
            return Estimate(score.roundToInt().coerceIn(-100,100),effectiveConfidence,revision,finalFit.support,reason,refs,
                family=families[q.mode]+if(selectedFeature)"+feature-calibrated"else if(useOrdinal)"+ordinal-calibrated"else if(useCross)"+cross-medium-calibrated"else if(temporal!=null)"+chronological-adaptation"else "")
        }
    }

    private fun ratedBucket(db:SQLiteDatabase,domain:String,key:String,w:Work,limit:Int):List<NexusPreferenceEvidenceSampling.RatedOriginal> =
        db.rawQuery("""SELECT w.id,w.cohort,e.score,e.id,e.stamp,w.descriptor FROM facts f JOIN works w ON w.id=f.work
            JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
            WHERE f.domain=? AND f.term=? AND w.cohort<>? AND w.id<>?
            ORDER BY e.stamp DESC,w.cohort,w.id,e.id""",
            arrayOf(domain,key,w.cohort,workKey(w))).use{q->
            val cohorts=hashSetOf<String>()
            buildList{while(size<limit&&q.moveToNext()){
                val descriptor=work(JSONObject(q.getString(5)));val cohort=q.getString(1)
                if(descriptor.identity==w.identity||descriptor.cohort!=cohort||!contextApplies(descriptor.context,w.context))continue
                if(key.startsWith("representation:")&&preFeedbackWork(db,descriptor,q.getLong(4)).representations.none{vectorTerm(it)==key})continue
                if(!cohorts.add(cohort))continue
                add(NexusPreferenceEvidenceSampling.RatedOriginal(q.getString(0),cohort,q.getInt(2),q.getString(3),q.getLong(4)))
            }}
        }
    /** Alternative values are discovered from actual owner-rated originals,
     * not the most recently introduced four taxonomy labels. A label with no
     * independent contextual evidence must never consume the fitting budget. */
    private fun ratedFamilyBucket(db:SQLiteDatabase,domain:String,f:Facet,w:Work,limit:Int,
                                  admit:(Example)->Boolean={true}):List<NexusPreferenceEvidenceSampling.RatedOriginal> =
        db.rawQuery("""SELECT w.id,w.cohort,e.score,e.id,e.stamp,w.descriptor,k.term FROM knowledge_terms k
            JOIN facts x ON x.domain=k.domain AND x.term=k.term JOIN works w ON w.id=x.work
            JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
            WHERE k.domain=? AND k.family=? AND k.term<>? AND w.cohort<>? AND w.id<>?
            ORDER BY e.stamp DESC,w.cohort,w.id,e.id,k.term""",
            arrayOf(domain,family(f),term(f),w.cohort,workKey(w))).use{q->
            val cohorts=hashSetOf<String>();val terms=hashSetOf<String>()
            val first=mutableListOf<NexusPreferenceEvidenceSampling.RatedOriginal>()
            val repeats=mutableListOf<NexusPreferenceEvidenceSampling.RatedOriginal>()
            while(first.size<limit&&q.moveToNext()){
                val descriptor=work(JSONObject(q.getString(5)));val cohort=q.getString(1);val observedTerm=q.getString(6)
                val actual=observedValue(descriptor,f)?:continue
                if(descriptor.identity==w.identity||descriptor.cohort!=cohort||cohort in cohorts||
                    !contextApplies(descriptor.context,w.context)||actual==f.value||observedTerm!=term(f.copy(value=actual)))continue
                if(!admit(Example(preFeedbackWork(db,descriptor,q.getLong(4)),q.getInt(2),q.getString(3),q.getLong(4))))continue
                val novel=observedTerm !in terms
                if(!novel&&repeats.size>=limit)continue
                val row=NexusPreferenceEvidenceSampling.RatedOriginal(q.getString(0),cohort,q.getInt(2),q.getString(3),q.getLong(4))
                cohorts+=cohort
                if(novel){terms+=observedTerm;first+=row}else repeats+=row
            }
            // At most a measured-size numerical population, with different
            // eligible values admitted before repeated values. No permanent
            // taxonomy prefix or global alphabetical choice.
            first+repeats.take((limit-first.size).coerceAtLeast(0))
        }
    private fun samples(db:SQLiteDatabase,w:Work,buckets:List<List<NexusPreferenceEvidenceSampling.RatedOriginal>>,
        contrast:List<List<NexusPreferenceEvidenceSampling.RatedOriginal>>,budget:Int):List<Example> =
        NexusPreferenceEvidenceSampling.select(buckets,contrast,budget){row->
            last(db,row.id)?.takeIf{it.identity!=w.identity&&it.cohort!=w.cohort&&it.cohort==row.cohort&&
                contextApplies(it.context,w.context)}?.let{Example(preFeedbackWork(db,it,row.stamp),row.score,row.event,row.stamp)}
        }
    private fun examples(db:SQLiteDatabase,w:Work):List<Example> {
        val bucket=keys(w).distinct().map{ratedBucket(db,w.domain,it,w,64)}
        val contrast=contrastFacets(w).map{ratedFamilyBucket(db,w.domain,it,w,48)}
        return samples(db,w,bucket,contrast,96)
    }
    private fun crossMediaExamples(db:SQLiteDatabase,w:Work):List<Example> {
        val axes=contrastFacets(w).filter{transferEligible(w.domain,it)}
        if(axes.isEmpty())return emptyList()
        val applicable=linkedMapOf<String,MutableList<Facet>>()
        for(axis in axes)for(domain in transferDomains(db,w.domain,axis))
            applicable.getOrPut(domain){mutableListOf()}.add(axis)
        return applicable.entries.sortedBy{it.key}.flatMap{(domain,sharedAxes)->
            val same=sharedAxes.map{ratedBucket(db,domain,term(it),w,16)}
            val alternatives=sharedAxes.map{ratedFamilyBucket(db,domain,it,w,32)}
            samples(db,w,same,alternatives,32)
        }.distinctBy{it.event}
    }
    private fun sharedMediaExamples(db:SQLiteDatabase,w:Work):List<Example>{
        val keys=w.representations.map(::vectorTerm).distinct()
        val buckets=mutableListOf<List<NexusPreferenceEvidenceSampling.RatedOriginal>>()
        for(key in keys){
            val domains=db.rawQuery("SELECT DISTINCT domain FROM facts WHERE term=? AND term LIKE 'representation:%' AND domain<>? ORDER BY domain",
                arrayOf(key,w.domain)).use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
            for(domain in domains)buckets+=ratedBucket(db,domain,key,w,64)
        }
        return samples(db,w,buckets,emptyList(),96)
    }
    private data class ComparisonCursor(val term:String,var stamp:Long=Long.MAX_VALUE,var id:String="",var exhausted:Boolean=false)
    private fun comparisonCandidates(db:SQLiteDatabase,domain:String,context:Map<String,String>,terms:List<String>,budget:Int,
                                     relationKind:String,admit:(OrdinalExample)->Boolean={true}):List<OrdinalExample>{
        require(relationKind in setOf("comparison","comparison-equal"))
        val cursors=terms.distinct().map{ComparisonCursor(it)};val accepted=linkedMapOf<String,OrdinalExample>()
        while(accepted.size<budget&&cursors.any{!it.exhausted}){
            for(cursor in cursors){
                if(cursor.exhausted||accepted.size>=budget)continue
                val page=db.rawQuery("""SELECT DISTINCT e.id,e.payload,e.stamp FROM facts f JOIN comparison_works cw ON cw.work=f.work
                    JOIN events e ON e.id=cw.event AND e.kind=? AND e.active=1
                    WHERE f.domain=? AND f.term=? AND (e.stamp<? OR (e.stamp=? AND e.id>?))
                    ORDER BY e.stamp DESC,e.id LIMIT 16""",arrayOf(relationKind,domain,cursor.term,cursor.stamp.toString(),cursor.stamp.toString(),cursor.id)).use{q->
                    buildList{while(q.moveToNext())add(Triple(q.getString(0),q.getString(1),q.getLong(2)))}}
                for((id,raw,stamp) in page){
                    cursor.id=id;cursor.stamp=stamp
                    if(id in accepted)continue
                    val p=JSONObject(raw)
                    val a=last(db,workKey(work(p.getJSONObject("preferred"))))?:continue
                    val b=last(db,workKey(work(p.getJSONObject("other"))))?:continue
                    val scope=p.optJSONObject("context")?.let{j->canonicalContext(j.keys().asSequence().associateWith{j.getString(it)})}.orEmpty()
                    if(a.domain!=domain||b.domain!=domain||!contextApplies(scope,context)||!contextApplies(a.context,context)||!contextApplies(b.context,context)||a.cohort==b.cohort)continue
                    val row=OrdinalExample(a,b,id,scope,relationKind=="comparison-equal")
                    if(admit(row))accepted[id]=row
                    // Interleave actual eligible comparisons, not an arbitrary
                    // raw prefix of one facet that may be out of context.
                    if(accepted.size>=budget)break
                }
                if(page.size<16)cursor.exhausted=true
            }
        }
        return accepted.values.toList()
    }
    private fun ordinalExamples(db:SQLiteDatabase,w:Work):List<OrdinalExample> {
        if(!db.rawQuery("SELECT 1 FROM events WHERE kind IN ('comparison','comparison-equal') AND active=1 LIMIT 1",null).use{it.moveToFirst()})return emptyList()
        val terms=keys(w).distinct()
        // Independent bounded sampling windows: recent confirmations of
        // equal appreciation must not erase the existing directional bank.
        return (comparisonCandidates(db,w.domain,w.context,terms,64,"comparison")+
            comparisonCandidates(db,w.domain,w.context,terms,64,"comparison-equal")).sortedBy{it.event}
    }
    /** A common query population for genuine ordinal-only inference. Unlike
     * absolute-rating residual fitting, this never needs numeric owner
     * ratings. The comparison index is traversed round-robin across stage
     * descriptors, so one popular work or feature cannot fill the sample. */
    fun ordinalOrdering(c:Context,works:Map<String,Work>):List<String> {
        if(works.size<2)return works.keys.toList()
        data class Population(val prior:List<String>,val points:List<NexusOrdinalPreferenceRanker.Point>,val choices:List<NexusOrdinalPreferenceRanker.Choice>)
        val populations=read(c){db->
        if(!db.rawQuery("SELECT 1 FROM events WHERE kind='comparison' AND active=1 LIMIT 1",null).use{it.moveToFirst()})
            return@read emptyList<Population>()
        val actual=works.mapValues{(_,w)->currentWork(db,canonical(w))}
        fun point(id:String,w:Work)=NexusOrdinalPreferenceRanker.Point(id,w.cohort,
            w.facets.filter{it.key!="title"&&it.role!="owner-quality-dimension"}.map(::term).toSet(),
            w.representations.associate{vectorTerm(it) to it.values})
        actual.entries.groupBy{it.value.domain to it.value.context}.values.mapNotNull{group->
            if(group.size<2)return@mapNotNull null
            val context=group.first().value.context;val domain=group.first().value.domain
            val terms=group.flatMap{(_,w)->keys(w.copy(facets=w.facets.filter{it.key!="title"&&it.role!="owner-quality-dimension"}))}.distinct()
            val sourceCohorts=mutableSetOf<String>()
            val candidateCohorts=group.map{it.value.cohort}.toSet()
            val candidateIdentities=group.map{it.value.identity}.toSet()
            val admit:(OrdinalExample)->Boolean={row->
                val a=row.preferred;val b=row.other
                if(a.cohort in sourceCohorts||b.cohort in sourceCohorts||a.cohort in candidateCohorts||b.cohort in candidateCohorts||
                    a.identity in candidateIdentities||b.identity in candidateIdentities)false
                else{sourceCohorts+=a.cohort;sourceCohorts+=b.cohort;true}
            }
            val choices=(comparisonCandidates(db,domain,context,terms,64,"comparison",admit)+
                comparisonCandidates(db,domain,context,terms,64,"comparison-equal",admit)).map{row->NexusOrdinalPreferenceRanker.Choice(row.event,point(row.preferred.identity,row.preferred),point(row.other.identity,row.other),row.equal)}
            Population(group.map{it.key},group.map{(id,w)->point(id,w)},choices)
        }}
        // Fit and sealed evaluation outside SQLite transactions. The caller
        // rechecks the exact owner authority/revision before using this order.
        val order=works.keys.toMutableList()
        for(group in populations){
            val fitted=NexusOrdinalPreferenceRanker.rank(group.points,group.choices)
            val next=NexusOrdinalPreferenceRanker.order(group.prior,fitted).iterator()
            val ids=group.prior.toSet()
            for(i in order.indices)if(order[i] in ids)order[i]=next.next()
        }
        return order
    }
    private fun featureEventScope(p:JSONObject,source:Work):Map<String,String>?{
        if(!p.optBoolean("directExactLibraryFeature"))return source.context
        val original=work(p.getJSONObject("work"))
        val scope=p.getJSONObject("context").let{a->canonicalContext(a.keys().asSequence().associateWith{a.getString(it)})}
        // A corrected media domain or changed scoped fact is not authority
        // to transfer this explicit response to another domain/context.
        // The owner can describe the context of their response even if it
        // is not a factual characteristic of the work. Preserve that scope;
        // reject only a conflicting corrected source context or media domain.
        return (source.context+scope).takeIf{source.domain==original.domain&&
            source.context.none{(key,value)->scope.containsKey(key)&&scope[key]!=value}}
    }
    private data class FeaturePool(val constraints:List<FeatureConstraint>,val resourceLimited:Boolean=false)
    private fun featureConstraints(db:SQLiteDatabase,w:Work):FeaturePool {
        if(!db.rawQuery("SELECT 1 FROM events WHERE kind IN ('statement','feature') AND active=1 AND score IS NOT NULL LIMIT 1",null).use{it.moveToFirst()})
            return FeaturePool(emptyList())
        data class Key(val facet:Facet,val context:Map<String,String>,val cohort:String,val identity:String)
        val statements=mutableListOf<FeatureConstraint>();val grouped=linkedMapOf<Key,FeatureConstraint>()
        val runtime=Runtime.getRuntime();val budget=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0L)/8
        var retained=0L
        fun admit(f:FeatureConstraint):Boolean{
            val extent=512L+2L*(f.event.length+f.facet.role.length+f.facet.key.length+f.facet.value.length+
                f.cohort.orEmpty().length+f.identity.orEmpty().length)+f.context.entries.sumOf{64L+2L*(it.key.length+it.value.length)}
            retained=Math.addExact(retained,extent);return retained<=budget
        }
        // Context is checked BEFORE any resource admission. Old LIMIT 32/64
        // allowed unrelated contexts to hide an explicit older relevant
        // judgement. Aggregate only identical exact work/cohort/context facts;
        // the original event history stays in its existing authority.
        for(f in w.facets){
            if(f.role=="owner-quality-dimension")continue
            db.rawQuery("""SELECT e.kind,e.id,e.score,e.stamp,e.payload,w.descriptor
                FROM event_facts ef JOIN events e ON e.id=ef.event LEFT JOIN works w ON w.id=e.work
                WHERE ef.term=? AND COALESCE(w.domain,e.domain)=? AND e.kind IN ('statement','feature')
                AND e.active=1 AND e.score IS NOT NULL""",arrayOf(term(f),w.domain)).use{q->
                while(q.moveToNext()){
                    val p=JSONObject(q.getString(4));val score=q.getInt(2);val event=q.getString(1);val stamp=q.getLong(3)
                    if(q.getString(0)=="statement"){
                        val ctx=p.getJSONObject("context").let{a->a.keys().asSequence().associateWith{a.getString(it)}}
                        if(!contextApplies(ctx,w.context))continue
                        val row=FeatureConstraint(f,score,event,ctx,observedAt=stamp)
                        if(!admit(row))return FeaturePool(emptyList(),true)
                        statements+=row
                    }else if(!q.isNull(5)){
                        val source=work(JSONObject(q.getString(5)));val original=work(p.getJSONObject("work"))
                        if(f in original.facets&&f !in source.facets)continue
                        val ctx=featureEventScope(p,source)?:continue
                        if(!contextApplies(ctx,w.context))continue
                        val key=Key(f,ctx,source.cohort,source.identity)
                        val previous=grouped[key]
                        if(previous==null){
                            val row=FeatureConstraint(f,score,event,ctx,source.cohort,source.identity,stamp)
                            if(!admit(row))return FeaturePool(emptyList(),true)
                            grouped[key]=row
                        }else{
                            val newer=stamp>previous.observedAt||stamp==previous.observedAt&&event>previous.event
                            grouped[key]=previous.copy(score=if(newer)score else previous.score,event=if(newer)event else previous.event,
                                observedAt=max(previous.observedAt,stamp),exactCount=Math.addExact(previous.exactCount,1L),
                                scoreTotal=Math.addExact(previous.scoreTotal,score.toLong()))
                        }
                    }
                }
            }
        }
        return FeaturePool((statements+grouped.values).sortedBy{it.event})
    }
    internal fun currentDescriptor(stored:Work?,incoming:Work):Work {
        val w=canonical(incoming)
        // The already retained exact work owns source facts and native
        // representation custody. A stale Download alias, pre-correction
        // snapshot or previously revoked representation must not re-enter
        // through a prediction query. Actual current source changes are
        // committed by the descriptor/observation reconciliation routes.
        // An unresolved Library-domain row can still be studied from its
        // newly established domain. Context is a separate current question.
        val exact=stored!=null&&w.identity.startsWith("sha:")&&stored.domain!="library"
        val domain=stored?.domain?.takeUnless{it=="library"}?:w.domain
        return w.copy(domain=domain,
            facets=if(exact)checkNotNull(stored).facets else
                (stored?.facets.orEmpty()+if(w.domain==domain)w.facets else emptyList()).distinct(),
            representations=if(exact)checkNotNull(stored).representations else
                (stored?.representations.orEmpty()+w.representations).distinctByLatest{it.space to it.revision},
            cohort=preserveCohort(w.identity,stored?.cohort,w.cohort),
            context=stored?.context.orEmpty()+w.context)
    }
    private fun currentWork(db:SQLiteDatabase,w:Work):Work=currentDescriptor(last(db,workKey(w)),w)
    private fun familiar(db:SQLiteDatabase,w:Work,terms:List<Facet>):Boolean? {
        if(terms.isEmpty())return null
        return terms.any{f->
            db.rawQuery("""SELECT 1 FROM facts f JOIN works w ON f.work=w.id
                JOIN events e ON e.work=w.id AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
                WHERE f.domain=? AND f.term=? AND w.cohort<>? AND w.id<>? LIMIT 1""",
                arrayOf(w.domain,term(f),w.cohort,workKey(w))).use{it.moveToFirst()}
        }
    }
    private fun familiarity(db:SQLiteDatabase,w:Work):Familiarity {
        val subjects=w.facets.filter{it.key in setOf("character","title","subject","work","canonical-identity","identity")}
        val creators=w.facets.filter{it.key in setOf("creator","artist","author","performer","studio")}
        val series=w.facets.filter{it.key in setOf("series","franchise")}
        return Familiarity(familiar(db,w,subjects),familiar(db,w,creators),familiar(db,w,series))
    }
    fun familiarity(c:Context,work:Work):Familiarity=read(c){db->familiarity(db,currentWork(db,canonical(work)))}
    private data class ConsumptionStudy(val report:NexusConsumptionPreference.Report,val trials:List<NexusConsumptionPreference.Trial>)
    private fun consumptionStudy(db:SQLiteDatabase,w:Work):ConsumptionStudy? {
        val id=workKey(w)
        if(!id.startsWith("sha:"))return null
        val history=db.rawQuery("SELECT id,stamp,payload FROM events WHERE work=? AND kind='consumption-purpose' AND active=1",arrayOf(id)).use{q->
            buildList{while(q.moveToNext()){val p=JSONObject(q.getString(2));val scope=p.getJSONObject("context").let{a->canonicalContext(a.keys().asSequence().associateWith{a.getString(it)})}
                if(work(p.getJSONObject("work")).domain==w.domain)add(NexusConsumptionPreference.Report(q.getString(0),p.getString("purpose"),scope,q.getLong(1)))}}
        }
        val report=NexusConsumptionPreference.appreciation(history,w.context)?:return null
        if(hasRatingHistory(db,id))return null
        // Baseline must predate the first genuine later owner rating; a
        // revised/cleared/retracted rating cannot be reconstructed as a
        // successful blind result. One independent cohort per observation.
        val trials=db.rawQuery("""SELECT e.id,e.payload,r.id,r.score,r.stamp,x.cohort FROM events e JOIN works x ON x.id=e.work
            JOIN events r ON r.work=e.work AND r.kind='rating' AND r.active=1 AND r.score IS NOT NULL AND r.revision>e.revision AND r.stamp>e.stamp
            WHERE e.kind='consumption-purpose' AND e.active=1 AND e.domain=? AND x.domain=? AND x.cohort<>? AND e.work<>? AND e.slot LIKE ?
                AND NOT EXISTS(SELECT 1 FROM events past WHERE past.work=e.work AND past.kind='rating' AND past.id<>r.id)
            ORDER BY r.stamp DESC,x.cohort,e.id,r.id""",arrayOf(w.domain,w.domain,w.cohort,id,"consumption-purpose:%:"+sha(JSONObject(report.scope).toString()))).use{q->val seen=hashSetOf<String>();buildList{while(size<256&&q.moveToNext()){
                val p=JSONObject(q.getString(1));val receipt=p.optJSONObject("forecastReceipt")?:continue
                if(receipt.optString("generation")!=PREDICTION_GENERATION||p.getString("purpose")!=NexusConsumptionPreference.APPRECIATION||p.getJSONObject("context").toString()!=JSONObject(report.scope).toString()||
                    receipt.getLong("at")>=q.getLong(4)||!seen.add(q.getString(5)))continue
                add(NexusConsumptionPreference.Trial(q.getString(5),q.getString(0),q.getString(2),receipt.getString("family"),receipt.getDouble("confidence"),receipt.getInt("predicted"),q.getInt(3)))
            }}}
        return ConsumptionStudy(report,trials)
    }
    private data class PredictionInput(val work:Work,val rows:List<Example>,val rev:Long,val familiarity:Familiarity,val comparisons:List<OrdinalExample>,val features:FeaturePool,val crossMedia:List<Example>,val consumption:ConsumptionStudy?,val sharedMedia:List<Example>)
    private fun predictionInput(db:SQLiteDatabase,query:Work,rev:Long,includeConsumption:Boolean=true):PredictionInput {
        val rows=examples(db,query)
        val useful=rows.map{it.work.cohort}.distinct().size>=8
        val sparseNative=rows.map{it.work.cohort}.distinct().size>=3&&query.representations.isNotEmpty()
        return PredictionInput(query,rows,rev,familiarity(db,query),
            if(useful||sparseNative)ordinalExamples(db,query)else emptyList(),if(useful)featureConstraints(db,query)else FeaturePool(emptyList()),
            if(useful)crossMediaExamples(db,query)else emptyList(),if(includeConsumption&&useful)consumptionStudy(db,query)else null,
            if(query.representations.isNotEmpty())sharedMediaExamples(db,query)else emptyList())
    }
    private fun predict(data:PredictionInput):Estimate? {
        val base=Transfer.predict(data.work,data.rows,data.rev,data.comparisons,data.features.constraints,data.crossMedia,data.sharedMedia)?.let{estimate->estimate.copy(
            familiarSubject=data.familiarity.subject,familiarCreator=data.familiarity.creator,familiarSeries=data.familiarity.series,
            reason=estimate.reason+if(data.features.resourceLimited)"; scoped feature adjustment deferred by actual available workspace"else "")}?:return null
        val study=data.consumption?:return base
        val family=base.family?:return base
        val fit=NexusConsumptionPreference.fit(study.trials,family,base.confidence)?:return base
        return base.copy(rating=(base.rating+fit.offset).roundToInt().coerceIn(-100,100),family=family+"+consumption-calibrated",
            reason=base.reason+"; owner-confirmed deliberate appreciation qualified against ${fit.cohorts} independent later judgements",
            evidenceReferences=(listOf(study.report.event)+fit.references+base.evidenceReferences).distinct().take(24))
    }
    fun explorationContrast(c:Context,work:Work):NexusPreferenceExplorationEvidence.Contrast?=read(c){db->
        val query=currentWork(db,canonical(work))
        val axes=explorationFacets(query)
        if(axes.size<2||axes.none(::explorationTreatment))return@read null
        val main=keys(query).distinct().map{ratedBucket(db,query.domain,it,query,64)}
        val alternatives=axes.map{ratedFamilyBucket(db,query.domain,it,query,48)}
        Transfer.explorationContrast(query,samples(db,query,main,alternatives,96))
    }
    fun predict(c:Context,work:Work):Estimate? {
        val data=read(c){db->predictionInput(db,currentWork(db,canonical(work)),revision(db))}
        return predict(data)
    }

    /** Authority-fenced read of a particular already-verified work. The
     * contextual query is not an owner observation or an obligation to
     * obtain/use that work. Ratings and prediction share one evidence
     * revision, not an arbitrary cached suggestion. */
    data class ExactAssessment(val domain:String,val owner:ActiveRatingEvent?,val estimate:Estimate?)
    fun assessExact(c:Context,work:Work,domain:String,authority:String,expectedRevision:Long):ExactAssessment? {
        val original=canonical(work)
        require(original.identity.startsWith("sha:"))
        val pair=read(c){db->
            verifyAuthority(db,authority);check(revision(db)==expectedRevision){"PREFERENCE_REVISION_CONFLICT"}
            val query=currentWork(db,original)
            if(query.domain!=norm(domain))return@read null
            val owner=db.rawQuery("SELECT id,score,stamp FROM events WHERE slot=? AND active=1",
                arrayOf("rating:"+workKey(query))).use{q->
                if(q.moveToFirst())ActiveRatingEvent(q.getString(0),if(q.isNull(1))null else q.getInt(1),q.getLong(2))else null
            }
            predictionInput(db,query,expectedRevision) to owner
        }?:return null
        return ExactAssessment(pair.first.work.domain,pair.second,predict(pair.first))
    }

    private data class Evidence(val id:String,val rev:Long,val stamp:Long,val kind:String,val score:Int?,val payload:JSONObject,val work:Work?,val active:Boolean)
    private fun evidenceApplies(db:SQLiteDatabase,kind:String,p:JSONObject,w:Work?,domain:String,ctx:Map<String,String>):Boolean {
        if(kind in setOf("comparison","comparison-equal")){
            val a=last(db,workKey(work(p.getJSONObject("preferred"))))?:return false
            val b=last(db,workKey(work(p.getJSONObject("other"))))?:return false
            val scope=p.optJSONObject("context")?.let{q->q.keys().asSequence().associateWith{q.getString(it)}}.orEmpty()
            return a.domain==domain&&b.domain==domain&&contextApplies(a.context,ctx)&&contextApplies(b.context,ctx)&&contextApplies(scope,ctx)
        }
        val scope=if(kind in setOf("statement","proposition","consumption-purpose")||kind=="feature"&&p.optBoolean("directExactLibraryFeature"))
            p.getJSONObject("context").let{a->a.keys().asSequence().associateWith{a.getString(it)}}
            else w?.context.orEmpty()
        return contextApplies(scope,ctx)
    }
    private fun scopedEvidence(db:SQLiteDatabase,domain:String,ctx:Map<String,String>,offset:Int,limit:Int):List<Evidence> {
        val out=mutableListOf<Evidence>()
        db.rawQuery("""SELECT e.id,e.revision,e.stamp,e.kind,e.score,e.payload,w.descriptor,e.active
            FROM events e LEFT JOIN works w ON e.work=w.id WHERE e.kind IN ('rating','feature','comparison','comparison-equal','statement','proposition','consumption-purpose') AND COALESCE(w.domain,e.domain)=?
            ORDER BY e.revision DESC""",arrayOf(domain)).use{q->
            var skipped=0
            while(q.moveToNext()&&out.size<limit){
                val p=JSONObject(q.getString(5));val w=if(q.isNull(6))null else work(JSONObject(q.getString(6)))
                if(!evidenceApplies(db,q.getString(3),p,w,domain,ctx))continue
                if(skipped++<offset)continue
                out+=Evidence(q.getString(0),q.getLong(1),q.getLong(2),q.getString(3),if(q.isNull(4))null else q.getInt(4),p,w,q.getInt(7)!=0)
            }
        };return out
    }
    private fun evidenceJson(e:Evidence)=JSONObject().put("id",e.id).put("revision",e.rev).put("observedAt",if(e.stamp>0)e.stamp else JSONObject.NULL).put("kind",e.kind)
        .put("active",e.active).put("score",e.score?:JSONObject.NULL).put("identity",e.work?.identity?:JSONObject.NULL)
        .put("affirmed",if(e.kind=="proposition")e.payload.getBoolean("affirmed")else JSONObject.NULL)
        .put("provenance",if(e.kind in setOf("proposition","consumption-purpose"))e.payload.getString("provenance")else JSONObject.NULL)
        .put("consumption",if(e.kind=="consumption-purpose")JSONObject().put("action",e.payload.getString("action"))
            .put("purpose",e.payload.getString("purpose")).put("reason",e.payload.optString("reason"))
            .put("sourceReceipt",e.payload.getString("sourceReceipt")).put("corroboration",e.payload.getString("consumptionCorroboration"))else JSONObject.NULL)
        .put("ambitionConfirmation",if(e.kind=="proposition"&&e.payload.has("ambitionId"))JSONObject().put("id",e.payload.getString("ambitionId"))
            .put("occasionId",e.payload.getString("occasionId"))else JSONObject.NULL)
        .put("facet",e.payload.optJSONObject("facet")?:JSONObject.NULL).put("context",e.payload.optJSONObject("context")?:JSONObject(e.work?.context.orEmpty()))
        .put("featureSource",e.payload.optString("featureSource").takeIf{it.isNotBlank()}?:JSONObject.NULL)
        .put("featureReceipt",e.payload.optString("featureReceipt").takeIf{it.isNotBlank()}?:JSONObject.NULL)
        .put("cohort",e.work?.cohort?:JSONObject.NULL)
        .put("preferred",if(e.kind=="comparison-equal")JSONObject.NULL else e.payload.optJSONObject("preferred")?.optString("identity")?:JSONObject.NULL)
        .put("other",if(e.kind=="comparison-equal")JSONObject.NULL else e.payload.optJSONObject("other")?.optString("identity")?:JSONObject.NULL)
        .apply{if(e.kind=="comparison-equal")put("equalPair",JSONArray(listOf(e.payload.getJSONObject("preferred").getString("identity"),e.payload.getJSONObject("other").getString("identity"))))}
        .put("preferredEvidence",e.payload.optString("preferredEvidence").takeIf{it.isNotBlank()}?:JSONObject.NULL)
        .put("otherEvidence",e.payload.optString("otherEvidence").takeIf{it.isNotBlank()}?:JSONObject.NULL)
    fun evidence(c:Context,domain:String,context:Map<String,String> = emptyMap(),offset:Int=0,limit:Int=50):JSONObject=read(c){db->
        val n=limit.coerceIn(1,100);val rows=scopedEvidence(db,norm(domain),canonicalContext(context),offset.coerceAtLeast(0),n+1)
        authorityState(c,db).put("evidence",JSONArray(rows.take(n).map(::evidenceJson)))
            .put("nextOffset",if(rows.size>n)offset+n else JSONObject.NULL)
    }
    fun evidenceByIds(c:Context,domain:String,context:Map<String,String>,ids:List<String>):JSONObject=read(c){db->
        require(ids.size<=50&&ids.all{it.isNotBlank()&&it.length<=256})
        val d=norm(domain);val ctx=canonicalContext(context)
        val rows=ids.distinct().mapNotNull{id->
            db.rawQuery("""SELECT e.id,e.revision,e.stamp,e.kind,e.score,e.payload,w.descriptor,e.active
                FROM events e LEFT JOIN works w ON e.work=w.id WHERE e.id=? AND e.kind IN
                ('rating','feature','comparison','comparison-equal','statement','proposition','consumption-purpose') AND COALESCE(w.domain,e.domain)=?""",arrayOf(id,d)).use{q->
                if(!q.moveToFirst())return@use null
                val p=JSONObject(q.getString(5));val w=if(q.isNull(6))null else work(JSONObject(q.getString(6)))
                if(!evidenceApplies(db,q.getString(3),p,w,d,ctx))return@use null
                Evidence(q.getString(0),q.getLong(1),q.getLong(2),q.getString(3),if(q.isNull(4))null else q.getInt(4),p,w,q.getInt(7)!=0)
            }
        }
        authorityState(c,db).put("evidence",JSONArray(rows.map(::evidenceJson))).put("nextOffset",JSONObject.NULL)
    }
    private fun conclusion(f:Facet,strength:Double,confidence:Double,positive:Int,negative:Int,refs:List<String>,
        ctx:Map<String,String>,last:Long,kind:String,relations:List<Facet> = emptyList()):JSONObject =
        facetJson(f).put("strength",strength.coerceIn(-1.0,1.0)).put("confidence",confidence.coerceIn(0.0,1.0))
            .put("support",positive).put("contradiction",negative).put("specificity",ctx.size+1+relations.size)
            .put("context",JSONObject(ctx)).put("evidenceReferences",JSONArray(refs.distinct().take(12)))
            .put("lastConfirmation",if(last>0)last else JSONObject.NULL).put("kind",kind).put("relationships",JSONArray(relations.map(::facetJson)))

    private data class ProjectedConclusion(val domain:String,val scope:String,val term:String,val dependency:Long,
        val issuedRevision:Long,val row:JSONObject?,val fresh:Boolean,val nativePin:String?=null)
    private fun conclusionDependency(db:SQLiteDatabase,d:String,k:String):Long {
        val related=family(parseTerm(k))
        return db.rawQuery("SELECT COALESCE(MAX(revision),0) FROM changed WHERE domain=? AND term IN (?,?)",arrayOf(d,k,related)).use{
            it.moveToFirst();it.getLong(0)
        }
    }
    private fun storedConclusion(k:SQLiteDatabase,id:String,d:String,scope:String,term:String,dependency:Long,rev:Long):ProjectedConclusion? {
        if(knowledgeIdentity(k)!=id)return null
        return k.rawQuery("SELECT dependency,issued_revision,conclusion FROM conclusions WHERE domain=? AND scope=? AND term=?",
            arrayOf(d,scope,term)).use{q->
            if(q.moveToFirst()&&q.getLong(0)==dependency&&q.getLong(1)<=rev)ProjectedConclusion(d,scope,term,dependency,q.getLong(1),
                if(q.isNull(2))null else JSONObject(q.getString(2)),false)else null
        }
    }
    private fun wire(item:ProjectedConclusion,selectorOnly:Boolean=false)=JSONObject().put("domain",item.domain)
        .put("scope",item.scope).put("term",item.term).put("dependency",item.dependency).apply{
            if(!selectorOnly)put("issuedRevision",item.issuedRevision).put("conclusion",item.row?:JSONObject.NULL)
        }
    /** Read actual selected native records in one bounded scoped page. Legacy
     * rows remain usable during migration, but cannot leak into native mode. A
     * failed native opening re-evaluates genuine evidence before any fallback. */
    private fun projectedPage(c:Context,db:SQLiteDatabase,d:String,ctx:Map<String,String>,terms:List<String>,rev:Long):List<ProjectedConclusion> {
        val scope=JSONObject(ctx).toString();val authority=evidenceIdentity(db);val k=c.knowledgeDb()
        val selectors=terms.map{key->ProjectedConclusion(d,scope,key,conclusionDependency(db,d,key),rev,null,false)}
        val mode=storage(k,authority)
        val positive=selectors.filter{it.dependency>0}
        val nativeRows=if(mode.native&&positive.isNotEmpty())try{
            val response=NexusOwnerKnowledgeNative.read(c,authority,rev,positive.map{wire(it,true)})
            require(!response.isNull("nativeRevision")){"Selected personal Knowledge is unavailable"}
            // A newer package append may survive a killed metadata update.
            // Its row still needs exact current source dependencies below.
            val pin=response.getString("nativeRevision")
            val rows=response.getJSONArray("rows")
            positive.mapIndexedNotNull{index,item->rows.optJSONObject(index)?.let{record->
                item.term to item.copy(issuedRevision=record.getLong("issuedRevision"),row=record.optJSONObject("conclusion"),nativePin=pin)
            }}.toMap()
        }catch(e:android.os.OperationCanceledException){throw e}catch(e:Exception){emptyMap<String,ProjectedConclusion>()}
         catch(e:LinkageError){emptyMap<String,ProjectedConclusion>()}else emptyMap()
        return selectors.map{item->
            val old=if(mode.native)nativeRows[item.term]else storedConclusion(k,authority,d,scope,item.term,item.dependency,rev)
            // Older signed/cached character conclusions used looser mixed
            // depiction matching. Do not select one as current merely because
            // the owner's evidence revision is unchanged after this upgrade.
            val character= d in visualDomains&&NexusCharacterDepictionContrast.identity(parseTerm(item.term))
            if(old!=null&&(!character||old.row==null||old.row.optString("scopeKind")==CHARACTER_ATTRIBUTION))old
            else if(item.dependency==0L)item
            else item.copy(row=evaluateConclusion(db,d,ctx,item.term)?.put("dependencyRevision",item.dependency)?.put("issuedRevision",rev),fresh=true)
        }
    }
    private data class DevelopmentCursor(val dependency:Long,val domain:String,val term:String):Comparable<DevelopmentCursor>{
        override fun compareTo(other:DevelopmentCursor):Int=compareValuesBy(this,other,{it.dependency},{it.domain},{it.term})
    }
    private fun cursor(k:SQLiteDatabase)=k.rawQuery("SELECT dependency,domain,term FROM development_cursor WHERE singleton=1",null).use{
        if(it.moveToFirst())DevelopmentCursor(it.getLong(0),it.getString(1),it.getString(2))else DevelopmentCursor(0,"","")
    }
    private data class KnowledgePage(val id:String,val rev:Long,val proposed:List<ProjectedConclusion>,val more:Boolean,
        val cursor:DevelopmentCursor?=null)
    private data class IssuedKnowledge(val rows:List<JSONObject>,val schema:String,val nativeRevision:String?=null)
    /** The native signed commit and readback happen under the same evidence
     * authority/revision guard as the legacy transaction. Only then change the
     * selected storage authority. SQLite's old rows remain a prior usable
     * artifact, never a second active answer. On a real native failure we
     * publish current evaluated rows to SQLite before selecting that mode;
     * neither source can supply stale conclusions at a later revision. */
    private fun issue(c:Context,page:KnowledgePage):IssuedKnowledge?=write(c){e->
        if(evidenceIdentity(e)!=page.id||revision(e)!=page.rev||
            page.proposed.any{conclusionDependency(e,it.domain,it.term)!=it.dependency})return@write null
        val k=c.knowledgeDb()
        val mode=storage(k,page.id)
        val items=page.proposed.filter{it.dependency>0}
        // The native read already authenticated every exact row and its
        // package revision. If both storage and evidence pins still match,
        // consulting an unchanged page never needs the private signer, a
        // second container opening, or another publication attempt.
        if(mode.native&&mode.nativeRevision!=null&&items.isNotEmpty()&&items.all{it.nativePin==mode.nativeRevision&&!it.fresh}){
            page.cursor?.let{next->if(next>cursor(k))knowledgeTransaction(k){
                k.execSQL("INSERT OR REPLACE INTO development_cursor VALUES(1,?,?,?)",arrayOf<Any>(next.dependency,next.domain,next.term))}}
            return@write IssuedKnowledge(items.mapNotNull{it.row},NexusOwnerKnowledgeNative.SCHEMA,mode.nativeRevision)
        }
        val now=System.currentTimeMillis()
        val native=if(items.isNotEmpty()&&(mode.native||mode.retryAfter<=now))try{
            NexusOwnerKnowledgeNative.issue(c,page.id,page.rev,items.map{wire(it)})
        }catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){null}catch(_:LinkageError){null}else null
        if(native!=null){
            val pin=native.getString("nativeRevision")
            knowledgeTransaction(k){
                bindKnowledge(k,page.id)
                // The old file's development cursor is not proof that the new
                // native representation contains those conclusions. Reset the
                // *derived term index* once; no original/Library rescan.
                if(!mode.native)k.execSQL("DELETE FROM development_cursor")
                else page.cursor?.let{next->if(next>cursor(k))k.execSQL(
                    "INSERT OR REPLACE INTO development_cursor VALUES(1,?,?,?)",arrayOf<Any>(next.dependency,next.domain,next.term))}
                k.execSQL("INSERT OR REPLACE INTO storage_state VALUES(1,1,?,0)",arrayOf(pin))
            }
            val rows=native.getJSONArray("rows")
            return@write IssuedKnowledge((0 until rows.length()).mapNotNull{rows.getJSONObject(it).optJSONObject("conclusion")},NexusOwnerKnowledgeNative.SCHEMA,pin)
        }
        if(mode.native&&items.isEmpty())return@write IssuedKnowledge(emptyList(),NexusOwnerKnowledgeNative.SCHEMA,mode.nativeRevision)
        // If a selected native authority failed, its rows can only become
        // current SQLite records by actual source re-evaluation under this
        // held evidence fence. Inactive rows are not used in native mode.
        val fallback=if(mode.native)items.map{item->
            val ctx=JSONObject(item.scope).let{q->q.keys().asSequence().associateWith{q.getString(it)}}
            item.copy(issuedRevision=page.rev,row=evaluateConclusion(e,item.domain,ctx,item.term)
                ?.put("dependencyRevision",item.dependency)?.put("issuedRevision",page.rev),fresh=true)
        }else items
        knowledgeTransaction(k){
            bindKnowledge(k,page.id)
            if(mode.native){k.execSQL("DELETE FROM conclusions");k.execSQL("DELETE FROM development_cursor")}
            fallback.forEach{item->
                if(mode.native||item.fresh||storedConclusion(k,page.id,item.domain,item.scope,item.term,item.dependency,page.rev)==null){
                    val cv=ContentValues().apply{put("domain",item.domain);put("scope",item.scope);put("term",item.term)
                        put("dependency",item.dependency);put("issued_revision",item.issuedRevision)
                        if(item.row==null)putNull("conclusion")else put("conclusion",item.row.toString())}
                    check(k.insertWithOnConflict("conclusions",null,cv,SQLiteDatabase.CONFLICT_REPLACE)>=0)
                }
            }
            if(!mode.native)page.cursor?.let{next->if(next>cursor(k))k.execSQL(
                "INSERT OR REPLACE INTO development_cursor VALUES(1,?,?,?)",arrayOf<Any>(next.dependency,next.domain,next.term))}
            val retry=if(items.isNotEmpty()&&(mode.native||mode.retryAfter<=now))now+60L*60*1000 else mode.retryAfter
            k.execSQL("INSERT OR REPLACE INTO storage_state VALUES(1,0,NULL,?)",arrayOf(retry))
        }
        IssuedKnowledge(fallback.mapNotNull{item->checkNotNull(storedConclusion(k,page.id,item.domain,item.scope,item.term,item.dependency,page.rev)){
                "Committed personal Knowledge row is unavailable"}.row},KNOWLEDGE_SCHEMA)
    }
    fun snapshot(c:Context,domain:String,context:Map<String,String> = emptyMap(),offset:Int=0,limit:Int=50):JSONObject {
        prepareKnowledge(c)
        val d=norm(domain);val ctx=canonicalContext(context);val n=limit.coerceIn(1,100)
        repeat(4){
            val data=read(c){db->
                val rev=revision(db);val id=evidenceIdentity(db)
                val terms=db.rawQuery("SELECT term FROM knowledge_terms WHERE domain=? ORDER BY term LIMIT ? OFFSET ?",
                    arrayOf(d,(n+1).toString(),offset.coerceAtLeast(0).toString())).use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
                KnowledgePage(id,rev,projectedPage(c,db,d,ctx,terms.take(n),rev),terms.size>n)
            }
            val issued=issue(c,data)?:return@repeat
            return JSONObject().put("schema","asterion.owner-knowledge/1").put("knowledgeSchema",issued.schema)
                .put("nativeKnowledgeRevision",issued.nativeRevision?:JSONObject.NULL)
                .put("knowledgeAuthority",data.id).put("revision",data.rev).put("domain",d).put("conclusions",JSONArray(issued.rows))
                .put("nextOffset",if(data.more)offset+n else JSONObject.NULL)
        }
        throw IllegalStateException("Personal Knowledge changed during consultation; retry")
    }
    fun conclusion(c:Context,domain:String,context:Map<String,String>,facet:Facet):JSONObject? {
        prepareKnowledge(c)
        repeat(4){
            val page=read(c){db->
                val rev=revision(db)
                KnowledgePage(evidenceIdentity(db),rev,projectedPage(c,db,norm(domain),canonicalContext(context),listOf(term(canonical(facet))),rev),false)
            }
            val rows=issue(c,page)?:return@repeat
            return rows.rows.singleOrNull()
        }
        throw IllegalStateException("Personal Knowledge changed during consultation; retry")
    }
    fun proposition(c:Context,domain:String,context:Map<String,String>,facet:Facet):JSONObject? {
        prepareKnowledge(c)
        repeat(4){
            val page=read(c){db->
                val rev=revision(db)
                KnowledgePage(evidenceIdentity(db),rev,projectedPage(c,db,norm(domain),canonicalContext(context),listOf(term(propositionFacet(facet))),rev),false)
            }
            val rows=issue(c,page)?:return@repeat
            return rows.rows.singleOrNull()
        }
        throw IllegalStateException("Personal Knowledge changed during proposition consultation; retry")
    }
    /** Progress by effective dependency revision and stable term key. New
     * labels, descriptor corrections and sibling family changes advance only
     * those terms, not an entire Library scan or a global stale flag. */
    fun materializePending(c:Context,limit:Int=16):Boolean {
        prepareKnowledge(c)
        val n=limit.coerceIn(1,100)
        val page=read(c){db->
            val id=evidenceIdentity(db);val rev=revision(db);val k=c.knowledgeDb()
            val after=if(knowledgeIdentity(k)==id)cursor(k)else DevelopmentCursor(0,"","")
            val terms=db.rawQuery("""SELECT domain,term,dep FROM
                (SELECT k.domain AS domain,k.term AS term,MAX(k.revision,COALESCE(f.revision,0)) AS dep
                FROM knowledge_terms k LEFT JOIN changed f ON f.domain=k.domain AND f.term=k.family)
                WHERE dep>CAST(? AS INTEGER) OR (dep=CAST(? AS INTEGER) AND (domain>? OR (domain=? AND term>?)))
                ORDER BY dep,domain,term LIMIT ?""",arrayOf(after.dependency.toString(),after.dependency.toString(),
                    after.domain,after.domain,after.term,(n+1).toString())).use{q->
                buildList{while(q.moveToNext())add(DevelopmentCursor(q.getLong(2),q.getString(0),q.getString(1)))}
            }
            val mode=storage(k,id)
            // An installation whose prior derived term scan already completed
            // still gets one real native admission attempt, without waiting
            // for a new owner rating or walking its original Library again.
            val migration=terms.isEmpty()&&!mode.native&&mode.retryAfter<=System.currentTimeMillis()
            val batch=if(migration)db.rawQuery("SELECT domain,term,revision FROM knowledge_terms ORDER BY domain,term LIMIT 1",null).use{q->
                if(q.moveToFirst())listOf(DevelopmentCursor(q.getLong(2),q.getString(0),q.getString(1)))else emptyList()
            }else terms.take(n)
            KnowledgePage(id,rev,batch.groupBy{it.domain}.flatMap{(domain,rows)->projectedPage(c,db,domain,emptyMap(),rows.map{it.term},rev)},terms.size>n,if(migration)null else batch.lastOrNull())
        }
        if(page.proposed.isEmpty())return false
        val selected=issue(c,page)?:return true
        return page.more||page.proposed.any{it.fresh}||page.cursor==null&&selected.nativeRevision!=null
    }
    internal data class DatedEffect(val value:Double,val first:Long,val last:Long,val refs:List<String>,val cohorts:Set<String>)
    /**
     * Historical change is not automatically preference drift. Compare
     * only dated, disjoint owner observations; avoid selecting recent
     * evidence specially for the predictor. Old forecasts do not enter.
     */
    internal fun temporalTrend(points:List<DatedEffect>,minimumEffect:Double):JSONObject {
        val unknown=points.filter{it.first<=0||it.last<=0}
        val known=points.filter{it.first>0&&it.last>=it.first}.sortedBy{it.last}
        val base=JSONObject().put("state","insufficient-chronological-evidence")
            .put("undatedEvidence",unknown.size).put("undatedReferences",JSONArray(unknown.flatMap{it.refs}.distinct().take(12)))
            .put("datedEvidence",known.size).put("predictionErrorsAreSeparate",true)
        if(known.isEmpty())return base
        base.put("firstObservedAt",known.minOf{it.first}).put("lastObservedAt",known.maxOf{it.last})
        val dates=known.map{it.last}.distinct()
        if(dates.size<2)return base
        val cutoff=dates[(dates.size-1)/2]
        val usedCohorts=mutableSetOf<String>();val usedRefs=mutableSetOf<String>()
        fun independent(rows:List<DatedEffect>)=rows.filter{p->
            if(p.cohorts.any{it in usedCohorts}||p.refs.any{it in usedRefs})false else {
                usedCohorts.addAll(p.cohorts);usedRefs.addAll(p.refs);true
            }
        }
        // A matched pair whose two owner judgements span the boundary
        // belongs to neither period. This is not a forecast-time ordering.
        val early=independent(known.filter{it.last<=cutoff})
        val late=independent(known.filter{it.first>cutoff})
        if(early.size<3||late.size<3)return base
        fun mean(rows:List<DatedEffect>)=rows.map{it.value}.average()
        val before=mean(early);val after=mean(late)
        val noise=sqrt(early.map{(it.value-before).pow(2)}.average()/early.size+
            late.map{(it.value-after).pow(2)}.average()/late.size)
        val state=if(abs(after-before)>max(minimumEffect,2*noise))"observed-temporal-shift"
            else if(abs(before)>=minimumEffect&&abs(after)>=minimumEffect&&before*after>0&&
                early.count{it.value*before>0}*3>=early.size*2&&late.count{it.value*after>0}*3>=late.size*2)
                "recurrent-across-observed-periods" else "no-supported-temporal-shift"
        fun period(rows:List<DatedEffect>,value:Double)=JSONObject().put("meanEffect",value).put("independentGroups",rows.size)
            .put("firstObservedAt",rows.minOf{it.first}).put("lastObservedAt",rows.maxOf{it.last})
            .put("evidenceReferences",JSONArray(rows.flatMap{it.refs}.distinct().take(12)))
        return base.put("state",state).put("earlier",period(early,before)).put("later",period(late,after))
            .put("causeEstablished",false).put("permanenceEstablished",false)
    }
    private data class Statement(val id:String,val stamp:Long,val score:Int,val scope:Map<String,String>,val active:Boolean)
    private fun statements(db:SQLiteDatabase,domain:String,term:String,ctx:Map<String,String>):List<Statement> =
        db.rawQuery("""SELECT e.id,e.stamp,e.score,e.payload,e.active FROM event_facts ef JOIN events e ON e.id=ef.event
            WHERE ef.term=? AND e.domain=? AND e.kind='statement' AND e.score IS NOT NULL ORDER BY e.stamp DESC,e.revision DESC""",
            arrayOf(term,domain)).use{q->
            buildList{while(q.moveToNext()){
                val raw=JSONObject(q.getString(3)).getJSONObject("context")
                val s=raw.keys().asSequence().associateWith{raw.getString(it)}
                if(contextApplies(s,ctx))add(Statement(q.getString(0),q.getLong(1),q.getInt(2),s,q.getInt(4)!=0))
            }}
        }
    private fun statementEvolution(current:Statement,history:List<Statement>):JSONObject {
        val same=history.filter{it.scope==current.scope}
        val undated=same.filter{it.stamp<=0}
        val before=if(current.stamp>0)same.firstOrNull{it.stamp in 1 until current.stamp}else null
        val out=JSONObject().put("state",when{
            current.stamp<=0->"undated-confirmation"
            same.any{it.stamp==current.stamp&&it.score!=current.score}->"same-time-conflicting-owner-statements"
            before==null->"single-dated-confirmation"
            before.score!=current.score->"owner-revised-same-scope"
            else->"owner-reconfirmed-same-scope"
        }).put("scopeKind",if(current.scope.isEmpty())"general"else if(current.scope.keys.any{it in setOf("session","until","temporary","time","expiresat")})
            "explicit-temporal-scope"else "context-bound")
            .put("current",JSONObject().put("id",current.id).put("score",current.score)
                .put("observedAt",if(current.stamp>0)current.stamp else JSONObject.NULL))
            .put("undatedEvidence",undated.size).put("undatedReferences",JSONArray(undated.map{it.id}.take(12)))
            .put("predictionErrorsAreSeparate",true)
        if(before!=null)out.put("previous",JSONObject().put("id",before.id).put("score",before.score).put("observedAt",before.stamp))
        val broad=history.filter{it.active&&it.scope.size<current.scope.size&&contextApplies(it.scope,current.scope)&&it.score!=current.score}
            .maxWithOrNull(compareBy({it.scope.size},{it.stamp}))
        if(broad!=null)out.put("exceptionTo",JSONObject().put("id",broad.id).put("score",broad.score).put("scope",JSONObject(broad.scope)))
        return out
    }
    private fun featureRevisions(db:SQLiteDatabase,d:String,k:String,ctx:Map<String,String>):JSONArray {
        data class Judgment(val slot:String,val id:String,val stamp:Long,val score:Int,val active:Boolean)
        val rows=db.rawQuery("""SELECT e.slot,e.id,e.stamp,e.score,e.active,w.descriptor,e.payload FROM event_facts ef
            JOIN events e ON e.id=ef.event JOIN works w ON w.id=e.work
            WHERE ef.term=? AND w.domain=? AND e.kind='feature' AND e.score IS NOT NULL AND e.stamp>0
            ORDER BY e.stamp DESC,e.revision DESC""",arrayOf(k,d)).use{q->
            buildList{while(q.moveToNext()){
                val w=work(JSONObject(q.getString(5)))
                val payload=JSONObject(q.getString(6))
                val original=work(payload.getJSONObject("work"));val f=parseTerm(k)
                if(f in original.facets&&f !in w.facets)continue
                val applicable=featureEventScope(payload,w)?:continue
                if(contextApplies(applicable,ctx))add(Judgment(q.getString(0),q.getString(1),q.getLong(2),q.getInt(3),q.getInt(4)!=0))
            }}
        }
        return JSONArray(rows.groupBy{it.slot}.values.mapNotNull{history->
            val now=history.firstOrNull{it.active}?:return@mapNotNull null
            val prior=history.firstOrNull{it.stamp<now.stamp&&it.score!=now.score}?:return@mapNotNull null
            // Same feature on the same work was revised; this is not proof
            // of a permanent broad preference change.
            JSONObject().put("current",JSONObject().put("id",now.id).put("observedAt",now.stamp).put("score",now.score))
                .put("previous",JSONObject().put("id",prior.id).put("observedAt",prior.stamp).put("score",prior.score))
                .put("state","owner-revised-same-feature-on-work")
        }.take(12))
    }
    internal data class PropositionEvidence(val id:String,val stamp:Long,val affirmed:Boolean,val scope:Map<String,String>,
        val active:Boolean,val facet:Facet,val provenance:String="owner-confirmed-control")
    internal fun resolveProposition(history:List<PropositionEvidence>,ctx:Map<String,String>):JSONObject? {
        val applicable=history.filter{contextApplies(it.scope,ctx)}
        val active=applicable.filter{it.active}
        if(active.isEmpty())return null
        // Explicit more-specific affirmation or denial supersedes a
        // broader assertion only in that scope. Incomparable scopes may
        // genuinely conflict; do not make one false precision.
        val maximal=active.filter{candidate->active.none{other->
            other.scope.size>candidate.scope.size&&contextApplies(candidate.scope,other.scope)
        }}
        val conflict=maximal.map{it.affirmed}.distinct().size>1
        val current=maximal.maxWithOrNull(compareBy({it.scope.size},{it.stamp}))!!
        fun row(p:PropositionEvidence)=JSONObject().put("id",p.id).put("observedAt",p.stamp).put("affirmed",p.affirmed)
            .put("scope",JSONObject(p.scope)).put("active",p.active).put("provenance",p.provenance)
        val exceptions=if(conflict)emptyList()else active.filter{it.affirmed!=current.affirmed&&
            it.scope.size<current.scope.size&&contextApplies(it.scope,current.scope)}
        return facetJson(current.facet).put("kind","owner-proposition").put("provenance",current.provenance)
            .put("affirmed",if(conflict)JSONObject.NULL else current.affirmed)
            .put("state",if(conflict)"contradictory-scopes"else if(current.affirmed)"affirmed"else "denied")
            .put("context",JSONObject(if(conflict)ctx else current.scope)).put("strength",JSONObject.NULL).put("confidence",JSONObject.NULL)
            .put("evidenceReferences",JSONArray(maximal.map{it.id}.take(12)))
            .put("applicableStatements",JSONArray(maximal.take(12).map(::row)))
            .put("contextualExceptions",JSONArray(exceptions.take(12).map(::row)))
            .put("historicalStatements",JSONArray(applicable.sortedByDescending{it.stamp}.take(12).map(::row)))
            .put("historyCount",applicable.size).put("lastConfirmation",current.stamp)
            .put("numericPreference",false).put("relationships",JSONArray())
    }
    private fun qualitativeConclusion(db:SQLiteDatabase,d:String,k:String,ctx:Map<String,String>):JSONObject? {
        val history=db.rawQuery("""SELECT e.id,e.stamp,e.payload,e.active FROM event_facts ef JOIN events e ON e.id=ef.event
            WHERE ef.term=? AND e.domain=? AND e.kind='proposition' AND e.score IS NULL ORDER BY e.stamp DESC,e.revision DESC""",
            arrayOf(k,d)).use{q->buildList{while(q.moveToNext()){
                val p=JSONObject(q.getString(2));val scope=p.getJSONObject("context").let{a->a.keys().asSequence().associateWith{a.getString(it)}}
                add(PropositionEvidence(q.getString(0),q.getLong(1),p.getBoolean("affirmed"),scope,q.getInt(3)!=0,facet(p.getJSONObject("facet")),p.optString("provenance","owner-confirmed-control")))
            }}}
        return resolveProposition(history,ctx)
    }
    private const val CHARACTER_ATTRIBUTION="reviewed-character-attribution/1"
    private fun characterDepictionStudy(db:SQLiteDatabase,d:String,ctx:Map<String,String>,f:Facet):JSONObject? {
        if(!NexusCharacterDepictionContrast.identity(f)||d !in visualDomains||f.key!="character")return null
        val rows=db.rawQuery("""SELECT e.id,e.score,e.stamp,w.descriptor FROM facts z JOIN works w ON z.work=w.id
            JOIN events e ON w.id=e.work AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL AND e.stamp>0
            WHERE z.domain=? AND z.term=? AND EXISTS(SELECT 1 FROM events proof WHERE proof.work=w.id AND proof.kind='reviewed-subject-proof' AND proof.active=1)
            ORDER BY e.stamp DESC,w.cohort,w.id,e.id""",arrayOf(d,term(f))).use{q->val seen=hashSetOf<String>();buildList{while(size<96&&q.moveToNext()){
            val w=work(JSONObject(q.getString(3)));if(w.cohort in seen||!contextApplies(w.context,ctx))continue
            val subject=reviewedSubject(db,w)?:continue
            if(subject.character==f.value&&seen.add(w.cohort))add(NexusCharacterDepictionContrast.Observation(w,subject,q.getString(0),q.getInt(1),q.getLong(2)))
        }}}
        return NexusCharacterDepictionContrast.study(rows)
    }
    private fun strictSubjectComparison(db:SQLiteDatabase,a:Work,b:Work,f:Facet):Boolean {
        if(!NexusCharacterDepictionContrast.identity(f)||a.domain !in visualDomains)return true
        if(f.key!="character")return false
        val x=reviewedSubject(db,a)?:return false;val y=reviewedSubject(db,b)?:return false
        return NexusCharacterDepictionContrast.comparableIdentity(NexusCharacterDepictionContrast.Observation(a,x,"",0,0),
            NexusCharacterDepictionContrast.Observation(b,y,"",0,0))
    }
    private fun independentContrasts(rows:List<Contrast>):List<Contrast>{
        val used=mutableSetOf<String>();val refs=mutableSetOf<String>()
        return rows.filter{row->if(row.cohorts.size<2||row.cohorts.any{it in used}||row.refs.any{it in refs})false else {
            used.addAll(row.cohorts);refs.addAll(row.refs);true}}
    }
    private fun subjectCondition(w:Work):String=NexusCorpusProtocol.canonical(JSONObject()
        .put("series",w.facets.singleOrNull{it.role=="subject"&&it.key=="series"}?.value.orEmpty())
        .put("scope",JSONObject(w.context)).put("matchedObservedDepiction",JSONObject(NexusCharacterDepictionContrast.axes(w))))
    private fun relativeIdentityEvidence(rows:List<Contrast>,ordinal:Boolean):JSONArray {
        // Never pool unlike depiction/context conditions into one positive
        // or negative character score. A direct ordinal choice remains a
        // scoped choice; whole-work comparisons need repeated independent,
        // interleaved owner observations in that specific condition.
        val comparisons=rows.filter{it.condition!=null}.groupBy{it.condition!!}.mapNotNull{(condition,all)->
            val scoped=independentContrasts(all)
            if(scoped.isEmpty())return@mapNotNull null
            val effect=scoped.map{it.effect}.average();val positive=scoped.count{it.effect>0};val negative=scoped.count{it.effect<0}
            if(!ordinal&&(scoped.size<3||abs(effect)<5||max(positive,negative)*3<scoped.size*2||
                !NexusCharacterDepictionContrast.temporalInterleaved(scoped.map{it.targetStamp},scoped.map{it.alternativeStamp})))return@mapNotNull null
            JSONObject().put("kind",if(ordinal)"scoped-owner-relative-choice"else "matched-whole-work-relative-subject-contrast")
                .put("condition",JSONObject(condition)).put("independentPairs",scoped.size).put("preferredTarget",positive).put("preferredAlternative",negative)
                .put("meanWholeWorkContrast",if(ordinal)JSONObject.NULL else effect).put("causeEstablished",false).put("numericIdentityVote",false)
                .put("evidenceReferences",JSONArray(scoped.flatMap{it.refs}.distinct().take(12))).put("lastObservedAt",scoped.maxOf{it.stamp})
        }
        return JSONArray(comparisons.sortedByDescending{it.getInt("independentPairs")}.take(4))
    }
    private fun evaluateConclusion(db:SQLiteDatabase,d:String,ctx:Map<String,String>,k:String):JSONObject? {
            val f=parseTerm(k)
            if(isProposition(f))return qualitativeConclusion(db,d,k,ctx)
            val characterIdentity=NexusCharacterDepictionContrast.identity(f)&&d in visualDomains
            val depiction=if(characterIdentity)characterDepictionStudy(db,d,ctx,f)else null
            fun annotate(row:JSONObject):JSONObject=row.apply{
                if(characterIdentity)put("scopeKind",CHARACTER_ATTRIBUTION)
                if(depiction!=null)put("contextualAlternatives",depiction)
            }
            fun variationOnly(relative:JSONArray=JSONArray()):JSONObject? {
                if(depiction==null&&relative.length()==0)return null
                val details=depiction?:JSONObject().put("numericIdentityVote",false).put("causeEstablished",false)
                val relativeRows=(0 until relative.length()).map(relative::getJSONObject)
                val refs=(depiction?.optJSONArray("evidenceReferences")?.let{a->(0 until a.length()).map(a::getString)}.orEmpty()+
                    relativeRows.flatMap{q->val a=q.getJSONArray("evidenceReferences");(0 until a.length()).map(a::getString)}).distinct().take(12)
                details.put("relativeIdentityComparisons",relative)
                return facetJson(f).put("kind",if(relative.length()>0)"conditional-subject-comparison"else "subject-depiction-contrast").put("state","identity-preference-unresolved")
                    .put("numericPreference",false).put("strength",JSONObject.NULL).put("confidence",JSONObject.NULL)
                    .put("context",JSONObject(ctx)).put("evidenceReferences",JSONArray(refs))
                    .put("lastConfirmation",max(depiction?.optLong("lastObservedAt")?:0L,relativeRows.maxOfOrNull{it.getLong("lastObservedAt")}?:0L))
                    .put("contextualAlternatives",details).put("scopeKind",CHARACTER_ATTRIBUTION)
            }
            val statementHistory=statements(db,d,k,ctx)
            val activeStatements=statementHistory.filter{it.active}.groupBy{it.scope}.values.flatMap{sameScope->
                val latest=sameScope.maxOf{it.stamp};sameScope.filter{it.stamp==latest}
            }
            val maximal=activeStatements.filter{candidate->activeStatements.none{other->
                other.scope.size>candidate.scope.size&&contextApplies(candidate.scope,other.scope)
            }}
            if(maximal.map{it.score}.distinct().size>1)
                return annotate(facetJson(f).put("strength",JSONObject.NULL).put("confidence",0.0).put("kind","unresolved-owner-scope-conflict")
                    .put("context",JSONObject(ctx)).put("support",0).put("contradiction",maximal.size)
                    .put("evidenceReferences",JSONArray(maximal.map{it.id}.take(12)))
                    .put("conflictingScopes",JSONArray(maximal.take(12).map{v->JSONObject().put("id",v.id).put("scope",JSONObject(v.scope)).put("score",v.score)})))
            val explicit=maximal.maxWithOrNull(compareBy({it.scope.size},{it.stamp}))
            if(explicit!=null)return annotate(conclusion(f,explicit.score/100.0,1.0,
                if(explicit.score>0)1 else 0,if(explicit.score<0)1 else 0,listOf(explicit.id),
                explicit.scope,explicit.stamp,"owner-statement").put("temporalEvolution",statementEvolution(explicit,statementHistory)))
            // Feature-specific judgements are not whole-work votes. Preserve
            // distinct work contexts and group copies. Never infer that a 94
            // whole-work rating means 94 for every feature.
            val direct=db.rawQuery("""SELECT e.id,e.stamp,e.score,e.payload,w.descriptor FROM event_facts ef JOIN events e ON ef.event=e.id
                JOIN works w ON w.id=e.work WHERE ef.term=? AND w.domain=? AND e.kind='feature' AND e.active=1 AND e.score IS NOT NULL""",arrayOf(k,d)).use{q->
                buildList{while(q.moveToNext()){
                    val p=JSONObject(q.getString(3));if(facet(p.getJSONObject("facet"))!=f)continue
                    val w=work(JSONObject(q.getString(4)));val applicable=featureEventScope(p,w)?:continue
                    if(!contextApplies(applicable,ctx))continue
                    val original=work(p.getJSONObject("work"))
                    // If the original rating named an observed factual facet
                    // that is now corrected away, don't continue attributing
                    // the judgement to that mistaken fact. Preserve the owner
                    // event itself for inspection and explicit correction.
                    if(f in original.facets&&f !in w.facets)continue
                    add(Triple(w.cohort,q.getInt(2),q.getString(0) to q.getLong(1)))
                }}
            }
            val groups=direct.groupBy{it.first}.values.map{a->a.map{it.second}.average() to a.maxBy{it.third.second}.third}
            if(groups.isNotEmpty()){
                val technical=f.role=="owner-quality-dimension";val midpoint=if(technical)50.0 else 0.0
                val mean=groups.map{it.first}.average();val positive=groups.count{it.first>midpoint};val negative=groups.count{it.first<midpoint}
                return annotate(conclusion(f,(mean-midpoint)/(if(technical)50.0 else 100.0),min(0.95,groups.size/4.0),positive,negative,
                    groups.map{it.second.first},ctx,groups.maxOf{it.second.second},
                    if(f.role=="owner-quality-dimension")"owner-quality-dimension" else "owner-feature")
                    .put("temporalEvolution",temporalTrend(direct.groupBy{it.first}.values.map{items->
                        val point=items.maxBy{it.third.second}
                        DatedEffect(point.second-midpoint,point.third.second,point.third.second,listOf(point.third.first),setOf(point.first))
                    },10.0).put("revisedJudgments",featureRevisions(db,d,k,ctx))))
            }
            // Owner comparisons are ordinal, never converted into absolute
            // work ratings. A direct preference for one configuration over
            // another supplies a conditional effect only when competing
            // observed factors are held fixed (or nearly identical).
            val comparisons=db.rawQuery("""SELECT e.id,e.stamp,e.payload FROM event_facts ef
                JOIN events e ON e.id=ef.event WHERE ef.term=? AND e.kind='comparison' AND e.active=1""",arrayOf(k)).use{q->
                buildList{while(q.moveToNext()){
                    val p=JSONObject(q.getString(2));val a=last(db,workKey(work(p.getJSONObject("preferred"))))?:continue
                    val b=last(db,workKey(work(p.getJSONObject("other"))))?:continue
                    val scope=p.optJSONObject("context")?.let{j->j.keys().asSequence().associateWith{j.getString(it)}}.orEmpty()
                    if(a.domain!=d||b.domain!=d||!contextApplies(a.context,ctx)||!contextApplies(b.context,ctx)||!contextApplies(scope,ctx))continue
                    if(characterIdentity&&!strictSubjectComparison(db,a,b,f))continue
                    val plus=f in a.facets;val minus=f in b.facets
                    if(plus==minus)continue
                    val alternative=(if(plus)b else a).facets.any{it.role==f.role&&it.key==f.key&&it.value!=f.value}
                    if(!alternative)continue
                    val af=a.facets.filterNot{it.role==f.role&&it.key==f.key}.toSet()
                    val bf=b.facets.filterNot{it.role==f.role&&it.key==f.key}.toSet()
                    if(af.union(bf).isEmpty()||af.intersect(bf).size*4<af.union(bf).size*3)continue
                    val pair=listOf(a.cohort,b.cohort).sorted().joinToString("\u001f")
                    add(pair to Contrast(if(plus)1.0 else -1.0,listOf(q.getString(0)),q.getLong(1),af.intersect(bf).toList(),q.getLong(1),setOf(a.cohort,b.cohort),condition=if(characterIdentity)subjectCondition(a)else null))
                }}.distinctBy{it.first}.map{it.second}
            }
            if(characterIdentity){val relative=relativeIdentityEvidence(comparisons,true);if(relative.length()>0)return variationOnly(relative)}
            val ordinal=if(characterIdentity)emptyList()else comparisons
            if(ordinal.isNotEmpty()){
                val positive=ordinal.count{it.effect>0};val negative=ordinal.count{it.effect<0}
                val agreement=abs(positive-negative).toDouble()/ordinal.size
                if(agreement>0.0)return annotate(conclusion(f,(positive-negative).toDouble()/ordinal.size,
                    min(0.9,ordinal.size/5.0)*agreement,positive,negative,ordinal.flatMap{it.refs},ctx,
                    ordinal.maxOf{it.stamp},"owner-comparison",ordinal.flatMap{it.shared}.groupingBy{it}
                        .eachCount().entries.sortedByDescending{it.value}.take(3).map{it.key})
                    .put("temporalEvolution",temporalTrend(ordinal.map{DatedEffect(it.effect,it.firstStamp,it.stamp,it.refs,it.cohorts)},0.4)))
            }
            // Evidence for inferred effects requires matched alternatives at
            // the same role/key and compatible observed context. Compare within
            // cohort as well as across unrelated cohorts, without unknown-as-no.
            val matched=contrast(db,d,f,ctx)
            if(characterIdentity)return variationOnly(relativeIdentityEvidence(matched,false))
            val candidates=matched
            if(candidates.size<3)return null
            val effect=candidates.map{it.effect}.average()
            val agreement=candidates.count{it.effect*effect>0}.toDouble()/candidates.size
            if(abs(effect)<5||agreement<0.6)return null
            return annotate(conclusion(f,effect/200.0,min(0.9,candidates.size/10.0)*agreement,candidates.count{it.effect>0},
                candidates.count{it.effect<0},candidates.flatMap{it.refs},ctx,candidates.maxOf{it.stamp},
                "matched-context-contrast",candidates.flatMap{it.shared}.groupingBy{it}.eachCount().entries.sortedByDescending{it.value}.take(3).map{it.key})
                .put("temporalEvolution",temporalTrend(candidates.map{DatedEffect(it.effect,it.firstStamp,it.stamp,it.refs,it.cohorts)},10.0)))
    }
    private data class Contrast(val effect:Double,val refs:List<String>,val stamp:Long,val shared:List<Facet>,val firstStamp:Long,val cohorts:Set<String>,val targetStamp:Long=0L,val alternativeStamp:Long=0L,val condition:String?=null)
    private fun observedValue(w:Work,f:Facet):String?=w.facets.filter{it.role==f.role&&it.key==f.key}
        .map{it.value}.distinct().singleOrNull()
    private fun comparableOriginal(w:Work)=w.identity.startsWith("sha:")&&rawSha.matches(w.identity.substring(4))
    /** Exact already-expressed ordinal choices address that pair, not a
     * general preference or the reason for the choice. Never suppress
     * a new context, changed facet attribution, or subsequently re-rated pair. */
    internal fun addressedCalibrationPair(f:Facet,context:Map<String,String>,first:Work,other:Work,
        latestRatingAt:Long,comparedAt:Long,comparedContext:Map<String,String>,preferred:Work,alternative:Work):Boolean {
        if(!comparableOriginal(first)||!comparableOriginal(other)||first.domain!=other.domain||
            first.cohort==other.cohort||comparedAt<=0||comparedAt<latestRatingAt||
            canonicalContext(context)!=canonicalContext(comparedContext))return false
        if(setOf(first.identity,other.identity)!=setOf(preferred.identity,alternative.identity)||
            preferred.domain!=first.domain||alternative.domain!=first.domain)return false
        val current=mapOf(first.identity to observedValue(first,f),other.identity to observedValue(other,f))
        val historical=mapOf(preferred.identity to observedValue(preferred,f),alternative.identity to observedValue(alternative,f))
        return current==historical&&current.values.none{it==null}&&current.values.toSet().size==2&&f.value in current.values
    }
    private fun pairAddressed(db:SQLiteDatabase,domain:String,f:Facet,ctx:Map<String,String>,
                              first:Work,other:Example,firstEvent:String,latestAt:Long):Boolean {
        if(!comparableOriginal(first)||!comparableOriginal(other.work))return false
        // The comparison must be newer than both actual rating events,
        // not an old decision from before a changed owner judgment. Exact
        // pair index avoids scanning any other owner's evidence.
        return db.rawQuery("""SELECT e.stamp,e.payload FROM comparison_works a
            JOIN comparison_works b ON a.event=b.event JOIN events e ON e.id=a.event
            WHERE a.work=? AND b.work=? AND e.kind IN ('comparison','comparison-equal') AND e.active=1 AND e.domain=?
            AND e.stamp>=? AND e.revision>(SELECT MAX(revision) FROM events WHERE id IN (?,?))""",
            arrayOf(workKey(first),workKey(other.work),domain,latestAt.toString(),firstEvent,other.event)).use{r->
                while(r.moveToNext()){
                    val p=JSONObject(r.getString(1))
                    val scope=p.getJSONObject("context").let{j->j.keys().asSequence().associateWith{j.getString(it)}}
                    if(addressedCalibrationPair(f,ctx,first,other.work,latestAt,r.getLong(0),scope,
                        work(p.getJSONObject("preferred")),work(p.getJSONObject("other"))))return@use true
                }
                false
            }
    }
    private fun contrast(db:SQLiteDatabase,domain:String,f:Facet,ctx:Map<String,String>,
                         question:Boolean=false,includeAddressed:Boolean=false):List<Contrast>{
        val comparisons=mutableListOf<Pair<String,Contrast>>()
        val matchedAnchors=hashSetOf<String>()
        db.rawQuery("""SELECT e.id,e.stamp,e.score,w.descriptor FROM facts z JOIN works w ON z.work=w.id
            JOIN events e ON w.id=e.work AND e.kind='rating' AND e.active=1 AND e.score IS NOT NULL
            WHERE z.domain=? AND z.term=? ${if(question)"AND substr(w.id,1,4)='sha:' AND length(w.id)=68"else ""}
            ORDER BY e.stamp DESC,w.cohort,w.id,e.id""",arrayOf(domain,term(f))).use{anchors->
            while(comparisons.size<16&&anchors.moveToNext()){
                val w=work(JSONObject(anchors.getString(3)));val score=anchors.getInt(2)
                val receipt=anchors.getString(0) to anchors.getLong(1)
                if(w.cohort in matchedAnchors||!contextApplies(w.context,ctx)||observedValue(w,f)!=f.value||
                    question&&!comparableOriginal(w))continue
                val related=w.facets.filter{it!=f&&it.key!=f.key}
                if(related.isEmpty())continue
                // Explicitly retrieve the other value of this very axis and
                // admit only actual matched circumstances before a model or
                // question sample is filled. Unrelated near-neighbors, a
                // same-value work and already answered calibration do not
                // hide earlier independent pairs.
                val bucket=ratedFamilyBucket(db,domain,f,w,32){other->
                    val v=other.work
                    v.cohort !in matchedAnchors&&contextApplies(v.context,ctx)&&
                        (f.key!="character"||!NexusCharacterDepictionContrast.identity(f)||strictSubjectComparison(db,w,v,f))&&
                        (!question||comparableOriginal(v))&&
                        related.intersect(v.facets.toSet()).size>=max(1,related.size*2/3)&&
                        (!question||includeAddressed||!pairAddressed(db,domain,f,ctx,w,other,receipt.first,max(receipt.second,other.observedAt)))
                }
                val matched=bucket.mapNotNull{row->last(db,row.id)?.let{Example(it,row.score,row.event,row.stamp)}}
                    .maxWithOrNull(compareBy<Example>{related.intersect(it.work.facets.toSet()).size}.thenByDescending{it.event})?:continue
                matchedAnchors+=w.cohort;matchedAnchors+=matched.work.cohort
                comparisons+=w.cohort to Contrast((score-matched.score).toDouble(),listOf(receipt.first,matched.event),max(receipt.second,matched.observedAt),
                    related.intersect(matched.work.facets.toSet()).toList(),min(receipt.second,matched.observedAt),setOf(w.cohort,matched.work.cohort),receipt.second,matched.observedAt,
                    if(NexusCharacterDepictionContrast.identity(f)&&domain in visualDomains)subjectCondition(w)else null)
            }
        }
        return comparisons.distinctBy{it.first}.map{it.second}.distinctBy{it.refs.sorted()}
    }
    private fun calibrationCandidate(db:SQLiteDatabase,d:String,k:String,ctx:Map<String,String>,includeAddressed:Boolean):JSONObject? {
            val f=parseTerm(k);if(isProposition(f))return null
            val matches=contrast(db,d,f,ctx,question=true,includeAddressed=includeAddressed)
            if(matches.size<2||matches.none{it.effect>10}||matches.none{it.effect< -10})return null
            val pair=matches.filter{it.effect>10}.flatMap{a->matches.filter{b->b.effect< -10&&
                a.cohorts.intersect(b.cohorts).isEmpty()&&a.refs.toSet().intersect(b.refs.toSet()).isEmpty()&&
                a.refs.distinct().size==2&&b.refs.distinct().size==2}.map{b->a to b}}
                .maxByOrNull{(a,b)->a.effect-b.effect}?:return null
            val (a,b)=pair;val examples=(a.refs+b.refs).distinct().sorted()
            if(ctx.isNotEmpty()&&!examples.any{event->
                db.rawQuery("SELECT work FROM events WHERE id=? AND active=1 AND kind='rating'",arrayOf(event)).use{q->
                    q.moveToFirst()&&last(db,q.getString(0))?.context==ctx
                }
            })return null
            return facetJson(f).put("id","calibration:"+sha(d+k+JSONObject(ctx)+examples.joinToString(":")))
                .put("context",JSONObject(ctx)).put("examples",JSONArray(examples))
                .put("comparisons",JSONArray(listOf(a,b).map{pair->JSONObject()
                    .put("evidenceIds",JSONArray(pair.refs.sorted())).put("effectMagnitude",abs(pair.effect))}))
                .put("disagreementMagnitude",a.effect-b.effect)
                .put("reason","Contradictory independent matched observations; clarify treatment or combination")
    }
    /** The persistent question agenda only examines changed, evidence-backed
     * axes. Family invalidation includes alternative values that were not
     * themselves present in the new judgement. No fixed catalogue of domains. */
    data class CalibrationCursor(val revision:Long=0,val family:String="",val afterTerm:String?=null)
    data class CalibrationChange(val term:String,val candidate:JSONObject?)
    data class CalibrationPage(val authority:String,val domain:String,val cursor:CalibrationCursor,val changes:List<CalibrationChange>)
    /** Discover actual owner-evidence scopes for persistent initiative.
     * Pagination is by submitted evidence revision; an empty page can have
     * a continuation. Never widen a scoped observation or merge incompatible
     * contexts merely to suggest an objective. */
    /** Same term/family dependencies as concluded Knowledge. A retracted
     * rating or corrected descriptor advances this even though no new active
     * event is introduced. Unrelated domains and raw media-only changes do
     * not force another creative context scan. */
    fun creativeContextDependency(c:Context,domain:String,expectedAuthority:String,expectedRevision:Long):Long=read(c){db->
        verifyAuthority(db,expectedAuthority)
        check(revision(db)==expectedRevision){"PREFERENCE_REVISION_CONFLICT"}
        db.rawQuery("""SELECT COALESCE(MAX(revision),0) FROM changed WHERE domain=? AND
            (term LIKE 'family:%' OR substr(term,1,1)='[')""",arrayOf(norm(domain))).use{q->
            check(q.moveToFirst());q.getLong(0)
        }
    }
    fun activeEvidenceContexts(c:Context,domain:String,afterRevision:Long,limit:Int,
        expectedAuthority:String,expectedRevision:Long,afterEventId:String?=null,ratingOnly:Boolean=false):JSONObject=read(c){db->
        require(afterRevision>=0&&limit>0)
        verifyAuthority(db,expectedAuthority)
        check(revision(db)==expectedRevision){"PREFERENCE_REVISION_CONFLICT"}
        val d=norm(domain)
        val rows=db.rawQuery("""WITH affected(id) AS (
            SELECT e.id FROM events e WHERE e.domain=? AND e.active=1 AND e.revision>=?
            UNION
            SELECT e.id FROM works w JOIN events e ON e.work=w.id AND e.active=1
                WHERE w.domain=? AND w.changed>=?
            UNION
            SELECT cw.event FROM works w JOIN comparison_works cw ON cw.work=w.id
                JOIN events e ON e.id=cw.event AND e.active=1 WHERE w.domain=? AND w.changed>=?
            ), current AS (
            SELECT e.id,e.kind,e.payload,w.descriptor,
                MAX(e.revision,COALESCE(w.changed,0),COALESCE(
                    (SELECT MAX(member.changed) FROM comparison_works cw JOIN works member ON cw.work=member.id
                     WHERE cw.event=e.id),0)) AS effective
            FROM affected a JOIN events e ON e.id=a.id LEFT JOIN works w ON e.work=w.id
            WHERE e.active=1 AND COALESCE(w.domain,e.domain)=?
                AND (CAST(? AS INTEGER)=0 OR e.kind='rating')
                AND (e.kind IN ('comparison','comparison-equal','proposition') OR
                (e.kind IN ('rating','feature','statement') AND e.score IS NOT NULL))
            )
            SELECT effective,kind,payload,descriptor,id FROM current
            WHERE effective<=CAST(? AS INTEGER) AND (effective>CAST(? AS INTEGER) OR
                (effective=CAST(? AS INTEGER) AND CAST(? AS INTEGER)=1 AND id>?))
            ORDER BY effective,id LIMIT ?""",
            arrayOf(d,afterRevision.toString(),d,afterRevision.toString(),d,afterRevision.toString(),d,
                if(ratingOnly)"1"else "0",expectedRevision.toString(),afterRevision.toString(),afterRevision.toString(),
                if(afterEventId!=null)"1"else "0",afterEventId.orEmpty(),Math.addExact(limit,1).toString())).use{q->
            buildList{while(q.moveToNext()){
                val p=JSONObject(q.getString(2));val w=if(q.isNull(3))null else work(JSONObject(q.getString(3)))
                val explicit=p.optJSONObject("context")?.let{a->canonicalContext(a.keys().asSequence().associateWith{a.getString(it)})}.orEmpty()
                fun mergeScopes(scopes:List<Map<String,String>>):Map<String,String>?{
                    val merged=linkedMapOf<String,String>()
                    for(scope in scopes)for((k,v)in scope){
                        if(merged[k]!=null&&merged[k]!=v)return null
                        merged[k]=v
                    }
                    return canonicalContext(merged)
                }
                val scope=when(q.getString(1)){
                    "comparison","comparison-equal"->{
                        val a=last(db,workKey(work(p.getJSONObject("preferred"))))
                        val b=last(db,workKey(work(p.getJSONObject("other"))))
                        if(a!=null&&b!=null&&a.domain==d&&b.domain==d)mergeScopes(listOf(a.context,b.context,explicit))else null
                    }
                    "feature"->w?.let{featureEventScope(p,it)}
                    "rating"->w?.context
                    else->explicit
                }
                add(Triple(q.getLong(0),q.getString(4),scope))
            }}
        }
        val visible=rows.take(limit)
        authorityState(c,db).put("contexts",JSONArray(visible.mapNotNull{it.third}.distinct().map{JSONObject(it)}))
            .put("nextAfterRevision",if(rows.size>limit)visible.last().first else JSONObject.NULL)
            .put("nextAfterEventId",if(rows.size>limit)visible.last().second else JSONObject.NULL)
    }
    fun calibrationAgendaDomains(c:Context):List<String> = read(c){db->
        db.rawQuery("SELECT DISTINCT domain FROM knowledge_terms ORDER BY domain",null).use{q->
            buildList{while(q.moveToNext())add(q.getString(0))}
        }
    }
    fun calibrationAgendaPage(c:Context,domain:String,cursor:CalibrationCursor,pageSize:Int,context:Map<String,String> = emptyMap()):CalibrationPage?=read(c){db->
        require(pageSize>0&&cursor.revision>=0)
        val d=norm(domain);val authority=evidenceIdentity(db)
        val family=(if(cursor.afterTerm!=null)cursor.revision to cursor.family else
            db.rawQuery("""SELECT revision,term FROM changed
                WHERE domain=? AND term LIKE 'family:%' AND
                (revision>? OR (revision=? AND term>?)) ORDER BY revision,term LIMIT 1""",
                arrayOf(d,cursor.revision.toString(),cursor.revision.toString(),cursor.family)).use{q->
                if(q.moveToFirst())q.getLong(0) to q.getString(1)else null
            })?:return@read null
        val rows=db.rawQuery("""SELECT term FROM knowledge_terms WHERE domain=? AND family=? AND term>?
            ORDER BY term LIMIT ?""",arrayOf(d,family.second,cursor.afterTerm.orEmpty(),Math.addExact(pageSize,1).toString())).use{q->
            buildList{while(q.moveToNext())add(q.getString(0))}
        }
        val visible=rows.take(pageSize)
        CalibrationPage(authority,d,CalibrationCursor(family.first,family.second,
            if(rows.size>pageSize)visible.last()else null), visible.map{k->
            CalibrationChange(k,calibrationCandidate(db,d,k,canonicalContext(context),false))
        })
    }
    /** Pending prompts remain only proposals, not observations. Before
     * delivery recompute the exact term against the current owner authority,
     * so changes, retractions and answered comparisons invalidate old rows. */
    fun calibrationAgendaCurrent(c:Context,domain:String,term:String,expectedAuthority:String,expectedRevision:Long,context:Map<String,String> = emptyMap()):JSONObject?=read(c){db->
        verifyAuthority(db,expectedAuthority)
        check(revision(db)==expectedRevision){"PREFERENCE_REVISION_CONFLICT"}
        val d=norm(domain)
        val present=db.rawQuery("SELECT 1 FROM knowledge_terms WHERE domain=? AND term=?",arrayOf(d,term)).use{it.moveToFirst()}
        if(present)calibrationCandidate(db,d,term,canonicalContext(context),false)else null
    }
    fun calibrationCandidates(c:Context,domain:String,context:Map<String,String> = emptyMap(),offset:Int=0,limit:Int=50,includeAddressed:Boolean=false):JSONObject=read(c){db->
        val d=norm(domain);val ctx=canonicalContext(context);val n=limit.coerceIn(1,100)
        val terms=db.rawQuery("SELECT term FROM knowledge_terms WHERE domain=? ORDER BY term LIMIT ? OFFSET ?",
            arrayOf(d,(n+1).toString(),offset.coerceAtLeast(0).toString())).use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
        val candidates=terms.take(n).mapNotNull{k->
            calibrationCandidate(db,d,k,ctx,includeAddressed)
        }
        authorityState(c,db).put("candidates",JSONArray(candidates)).put("nextOffset",if(terms.size>n)offset+n else JSONObject.NULL)
    }
}
