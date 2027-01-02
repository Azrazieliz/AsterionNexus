package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.ailm.android.runtime.CorePreferenceEvidence
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/**
 * Read-only presentation projection of the Personal Preference Knowledge authority.
 *
 * All source facts and scores are taken from its existing works and current owner
 * events. This index neither records an owner judgment nor feeds a prediction or
 * an acquisition decision. Dirty work IDs and statements survive interruptions;
 * a correction replaces the corresponding projection transactionally.
 */
internal object NexusPreferenceTiers {
    data class Category(val id:String,val label:String)
    data class Term(val category:String,val key:String,val name:String)
    data class Score(val sum:Long,val count:Long,val fileCount:Long,val directCount:Long) {
        init { require(count>=0&&fileCount>=0&&directCount>=0&&count==fileCount+directCount) }
        val average:Double? get()=if(count==0L)null else sum.toDouble()/count
        // Round only the display, with a symmetric signed half away from zero.
        val display:Int? get()=if(count==0L)null else {
            val magnitude=kotlin.math.abs(sum)
            val quotient=magnitude/count
            val remainder=magnitude%count
            ((quotient+if(remainder>=count-remainder)1 else 0)*if(sum<0)-1 else 1).toInt()
        }
        val tier:String? get()=average?.let(::tierFor)
    }
    data class Ranked(val term:Term,val score:Score)
    private data class Axis(val domain:String,val role:String,val field:String)
    /** Typed ranking policy registry: add meaningful authority-supported axes
     * without a schema migration, category limit, or unfiltered metadata list.
     * Only approved purposes are currently exposed. More values/aliases within
     * these dimensions appear automatically as real Knowledge evolves. */
    private data class Definition(val category:Category,val accepts:(Axis)->Boolean)
    private val subjectRoles=setOf("observed","subject","identity")
    private val definitions=listOf(
        Definition(Category("characters","Characters")){it.field=="character"&&it.role in subjectRoles},
        Definition(Category("series","Series")){it.field=="series"&&it.role in subjectRoles},
        Definition(Category("illustration-artists","Illustration artists")){it.domain=="artworks"&&it.field in setOf("artist","creator")&&it.role in subjectRoles},
        Definition(Category("cosplayers","Cosplayers")){it.domain=="cosplays"&&it.field in setOf("cosplayer","artist","creator","performer")&&it.role in subjectRoles},
        Definition(Category("models","Models")){it.domain in setOf("porn","photographs","photography","models")&&
            it.field in setOf("model","actress","actor","performer","creditednames")&&it.role in subjectRoles},
        Definition(Category("music-artists","Music artists")){it.domain in setOf("audio","music")&&
            it.field in setOf("artist","performer")&&it.role in subjectRoles},
        Definition(Category("genres","Genres")){it.field=="genre"&&it.role in setOf("observed","subject","narrative","acoustic")},
        Definition(Category("tags","Tags")){(it.role=="observed"&&it.field in setOf("tag","attribute","feature","classification","content-rating","style","theme","situation","relationship","composition","material","form"))||
            (it.role in setOf("treatment","composition","material","motion","narrative","acoustic")&&
                it.field !in setOf("technical-quality","classification","rating","score","identification-confidence","reference-usefulness","methodology-compliance"))})
    private val categories=definitions.map{it.category}.sortedBy{if(it.id=="tags")0 else 1}
    private val categoryIds=categories.map{it.id}.toSet()
    private val empty=Score(0,0,0,0)
    private fun clean(value:String)=Normalizer.normalize(value,Normalizer.Form.NFKC).trim().replace(Regex("\\s+")," ")
    private fun norm(value:String)=clean(value).lowercase(Locale.ROOT)
    internal fun tierFor(score:Double)=when{
        score>=90->"EX";score>=80->"SS";score>=60->"S";score>=40->"A";score>=20->"B"
        score> -20->"C";score> -40->"D";score> -60->"E";else->"F"
    }
    fun categories(context:Context):List<Category> = categories
    fun revision(context:Context):Long=NexusPersonalUnderstanding.tierRead(context){db->db.rawQuery("SELECT revision FROM tier_state",null).use{r->r.moveToFirst();r.getLong(0)}}

    /** Only meaningful presentation axes, never the entire descriptor vocabulary.
     * E08/K07 factual canonical labels already reach the retained Work; identical
     * normalized names and interchangeable tag/attribute roles share a term. */
    internal fun term(domain:String,facet:NexusPersonalUnderstanding.Facet):Term?{
        val role=norm(facet.role);val field=norm(facet.key);val d=norm(domain);val name=clean(facet.value)
        if(name.isBlank()||name.any(Char::isISOControl)||name.contains("://")||name.startsWith("magnet:",true))return null
        if(role=="owner-quality-dimension"||role.startsWith("qualitative-proposition:")||
            role in setOf("presentation-interest","recommendation-relevance")||
            d=="recommendations")return null
        val category=definitions.firstOrNull{it.accepts(Axis(d,role,field))}?.category?.id?:return null
        return Term(category,norm(name),name)
    }
    private fun facet(raw:String):NexusPersonalUnderstanding.Facet?=runCatching{
        val a=JSONArray(raw)
        NexusPersonalUnderstanding.Facet(a.getString(0),a.getString(1),a.getString(2))
    }.getOrNull()
    private fun facet(o:JSONObject)=NexusPersonalUnderstanding.Facet(o.getString("role"),o.getString("key"),o.getString("value"))

    internal fun install(db:SQLiteDatabase) {
        // Derivative tables are located inside the existing authority's database.
        // No preference information is copied into another source of truth.
        db.execSQL("CREATE TABLE IF NOT EXISTS tier_dirty(source TEXT PRIMARY KEY NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS tier_state(revision INTEGER NOT NULL)")
        db.execSQL("INSERT INTO tier_state SELECT 0 WHERE NOT EXISTS(SELECT 1 FROM tier_state)")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS tier_dirty_revision AFTER INSERT ON tier_dirty BEGIN UPDATE tier_state SET revision=revision+1; END")
        db.execSQL("""CREATE TABLE IF NOT EXISTS tier_votes(
            source TEXT NOT NULL, evidence TEXT NOT NULL, category TEXT NOT NULL,
            term TEXT NOT NULL, name TEXT NOT NULL, search TEXT NOT NULL, score INTEGER NOT NULL CHECK(score BETWEEN -100 AND 100),
            kind TEXT NOT NULL CHECK(kind IN ('file','direct')), PRIMARY KEY(category,term,evidence))""")
        // These are derivative source facts, not a second persona. Exact
        // IDs come from K07 or verified publication attribution. The field
        // scope records known-empty corrections as well as current values.
        db.execSQL("CREATE TABLE IF NOT EXISTS tier_source_scope(work TEXT NOT NULL,field TEXT NOT NULL,PRIMARY KEY(work,field))")
        db.execSQL("""CREATE TABLE IF NOT EXISTS tier_source_fact(work TEXT NOT NULL,field TEXT NOT NULL,category TEXT NOT NULL,
            term TEXT NOT NULL,name TEXT NOT NULL,alias TEXT NOT NULL,PRIMARY KEY(work,field,category,term,alias))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS tier_source_alias ON tier_source_fact(category,alias,term)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tier_source_term ON tier_source_fact(category,term,alias)")
        db.execSQL("CREATE TABLE IF NOT EXISTS tier_alias_dependency(source TEXT NOT NULL,category TEXT NOT NULL,alias TEXT NOT NULL,PRIMARY KEY(source,category,alias))")
        db.execSQL("CREATE INDEX IF NOT EXISTS tier_alias_dependency_lookup ON tier_alias_dependency(category,alias,source)")
        db.execSQL("CREATE TABLE IF NOT EXISTS tier_equivalence(work TEXT PRIMARY KEY NOT NULL,group_key TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tier_equivalence_group ON tier_equivalence(group_key,work)")
        db.execSQL("CREATE TABLE IF NOT EXISTS tier_cursor(name TEXT PRIMARY KEY,value TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS tier_source_pending(work TEXT PRIMARY KEY,retry_after INTEGER NOT NULL DEFAULT 0,generation INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tier_source_due ON tier_source_pending(retry_after,work)")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS tier_owner_source_added AFTER INSERT ON events
            WHEN NEW.active=1 AND NEW.score IS NOT NULL AND NEW.kind IN ('rating','feature') AND substr(NEW.work,1,4)='sha:'
            BEGIN INSERT OR IGNORE INTO tier_source_pending(work) VALUES(NEW.work);
                UPDATE tier_source_pending SET retry_after=0,generation=generation+1 WHERE work=NEW.work;
            END""")
        db.execSQL("CREATE INDEX IF NOT EXISTS tier_votes_source ON tier_votes(source)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tier_votes_evidence ON tier_votes(evidence,category,term)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS tier_summary(category TEXT NOT NULL,term TEXT NOT NULL,
            name TEXT NOT NULL,search TEXT NOT NULL,total INTEGER NOT NULL,count INTEGER NOT NULL,file_count INTEGER NOT NULL,
            mean REAL NOT NULL,PRIMARY KEY(category,term))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS tier_summary_rank ON tier_summary(category,mean DESC,term)")
        // Delta maintenance requires no re-aggregation on screen opening.
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS tier_vote_added AFTER INSERT ON tier_votes BEGIN
            INSERT OR IGNORE INTO tier_summary(category,term,name,search,total,count,file_count,mean)
                VALUES(NEW.category,NEW.term,NEW.name,NEW.search,0,0,0,0);
            UPDATE tier_summary SET name=NEW.name,search=NEW.search,total=total+NEW.score,count=count+1,
                file_count=file_count+(NEW.kind='file'),mean=(total+NEW.score)*1.0/(count+1)
                WHERE category=NEW.category AND term=NEW.term;
            END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS tier_vote_removed AFTER DELETE ON tier_votes BEGIN
            DELETE FROM tier_summary WHERE category=OLD.category AND term=OLD.term AND count=1;
            UPDATE tier_summary SET total=total-OLD.score,count=count-1,file_count=file_count-(OLD.kind='file'),
                mean=(total-OLD.score)*1.0/(count-1),
                name=(SELECT name FROM tier_votes WHERE category=OLD.category AND term=OLD.term ORDER BY evidence LIMIT 1),
                search=(SELECT search FROM tier_votes WHERE category=OLD.category AND term=OLD.term ORDER BY evidence LIMIT 1)
                WHERE category=OLD.category AND term=OLD.term;
            END""")
        // Rating/feature histories use exact work/slot. A changed event and
        // descriptor refresh enqueue only that evidence, not the Library.
        fun dirtyEvent(alias:String)="""
            INSERT OR IGNORE INTO tier_dirty SELECT 'work:'||$alias.work
                WHERE $alias.kind IN ('rating','feature') AND $alias.work<>'';
            INSERT OR IGNORE INTO tier_dirty SELECT 'work:'||e.work FROM tier_equivalence e
                WHERE $alias.kind IN ('rating','feature') AND e.group_key=(SELECT group_key FROM tier_equivalence WHERE work=$alias.work);
            INSERT OR IGNORE INTO tier_dirty SELECT 'statement:'||$alias.id WHERE $alias.kind='statement';
        """
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS tier_event_added AFTER INSERT ON events
            WHEN NEW.active=1 AND NEW.score IS NOT NULL BEGIN ${dirtyEvent("NEW")} END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS tier_event_changed AFTER UPDATE OF active,score ON events
            WHEN OLD.active<>NEW.active OR OLD.score IS NOT NEW.score BEGIN ${dirtyEvent("OLD")} ${dirtyEvent("NEW")} END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS tier_event_removed AFTER DELETE ON events
            WHEN OLD.active=1 BEGIN ${dirtyEvent("OLD")} END""")
        for((operation,alias) in listOf("INSERT" to "NEW","UPDATE" to "NEW","DELETE" to "OLD")){
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS tier_work_${operation.lowercase(Locale.ROOT)} AFTER $operation ON works
                WHEN EXISTS(SELECT 1 FROM events WHERE work=$alias.id AND active=1
                    AND kind IN ('rating','feature') AND score IS NOT NULL)
                BEGIN INSERT OR IGNORE INTO tier_dirty VALUES('work:'||$alias.id); END""")
        }
        // One additive migration seed: exact *rated* evidence only. Existing
        // signed events remain untouched, including historical removed works.
        db.execSQL("""INSERT OR IGNORE INTO tier_dirty SELECT DISTINCT 'work:'||work FROM events
            WHERE active=1 AND score IS NOT NULL AND kind IN ('rating','feature') AND work<>''""")
        db.execSQL("""INSERT OR IGNORE INTO tier_dirty SELECT 'statement:'||id FROM events
            WHERE active=1 AND score IS NOT NULL AND kind='statement'""")
        db.execSQL("""INSERT OR IGNORE INTO tier_source_pending(work) SELECT DISTINCT work FROM events
            WHERE active=1 AND score IS NOT NULL AND kind IN ('rating','feature') AND substr(work,1,4)='sha:'""")
    }

    private fun add(db:SQLiteDatabase,source:String,evidence:String,kind:String,score:Int,terms:Collection<Term>) {
        if(score !in -100..100)return
        for(term in terms.distinctBy{it.category to it.key}){
            db.execSQL("""INSERT OR IGNORE INTO tier_votes(source,evidence,category,term,name,search,score,kind)
                VALUES(?,?,?,?,?,?,?,?)""",arrayOf(source,evidence,term.category,term.key,term.name,norm(term.name),score,kind))
        }
    }

    internal fun eligible(c:Context,sha:String):Boolean=NexusPersonalUnderstanding.tierRead(c){db->
        db.rawQuery("""SELECT 1 FROM events WHERE work=? AND kind IN ('rating','feature')
            AND active=1 AND score IS NOT NULL LIMIT 1""",arrayOf("sha:$sha")).use{it.moveToFirst()}
    }

    fun sourcePending(context:Context):Boolean=NexusPersonalUnderstanding.tierRead(context){db->
        db.rawQuery("SELECT 1 FROM tier_source_pending LIMIT 1",null).use{it.moveToFirst()}
    }
    /** Reciprocal source-profile verification can join previously distinct
     * known artist IDs. Refresh only those actually evaluated originals. */
    internal fun artistRelationChanged(c:Context,pixivId:String,xId:String){
        val changed=NexusPersonalUnderstanding.tierWrite(c){db->
            val keys=arrayOf("id:pixiv:"+norm(pixivId),"id:x:"+norm(xId))
            val affected=db.rawQuery("""SELECT DISTINCT work FROM tier_source_fact
                WHERE category='illustration-artists' AND term IN (?,?)""",keys).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            for(id in affected)enqueueSource(db,id)
            affected.isNotEmpty()
        }
        if(changed)NexusPreferenceEvidence.nudge(c)
    }
    internal fun markSourceChanged(c:Context,sha:String){
        if(!eligible(c,sha))return
        NexusPersonalUnderstanding.tierWrite(c){db->enqueueSource(db,"sha:$sha")}
        NexusPreferenceEvidence.nudge(c)
    }
    private fun enqueueSource(db:SQLiteDatabase,id:String){
        db.execSQL("INSERT OR IGNORE INTO tier_source_pending(work) VALUES(?)",arrayOf(id))
        db.execSQL("UPDATE tier_source_pending SET retry_after=0,generation=generation+1 WHERE work=?",arrayOf(id))
    }
    /** Retain only exact verified source metadata for already evaluated
     * originals. The existing descriptor authority decides whether a field
     * may be replaced; an absent/unavailable source is not a correction. */
    internal fun sourceFacts(c:Context,sha:String,identities:List<CorePreferenceEvidence.TierIdentity>,
                             classifications:Set<String>,fields:Set<String>,music:Boolean?){
        if(!sha.matches(Regex("[a-f0-9]{64}"))||fields.isEmpty()&&music==null)return
        val id="sha:$sha"
        NexusPersonalUnderstanding.tierWrite(c){db->recordSourceFacts(db,id,identities,classifications,fields,music)}
    }
    internal fun recordSourceFacts(db:SQLiteDatabase,id:String,identities:List<CorePreferenceEvidence.TierIdentity>,
                                   classifications:Set<String>,fields:Set<String>,music:Boolean?){
            if(!db.rawQuery("SELECT 1 FROM events WHERE work=? AND kind IN ('rating','feature') AND active=1 AND score IS NOT NULL LIMIT 1",arrayOf(id)).use{it.moveToFirst()})return
            val scopes=fields+(if(music!=null)setOf("audio-kind")else emptySet())
            data class Fact(val field:String,val category:String,val key:String,val name:String,val alias:String)
            fun validLabel(value:String)=value.isNotBlank()&&!value.contains("://")&&!value.startsWith("magnet:",true)&&value.none(Char::isISOControl)
            val proposed=buildSet{
                // Multiple exact source aliases can spell an artist
                // differently. Deduplicate their shared canonical key/alias
                // before insertion, preserving an actual source label.
                val typed=identities.filter{it.category in fields&&it.category in categoryIds&&validLabel(it.name)}
                    .groupBy{row->row.category to if(row.id.isNotBlank())"id:"+norm(row.id)else norm(row.name)}
                for((id,group) in typed){
                    val label=clean(group.first().name)
                    for(alias in group.flatMap{it.aliases+it.name}.map(::norm).filter(::validLabel).distinct())
                        add(Fact(id.first,id.first,id.second,label,alias))
                }
                if("classification" in fields)for(label in classifications.map(::clean).filter(::validLabel))
                    add(Fact("classification","tags",norm(label),label,norm(label)))
                if(music!=null)add(Fact("audio-kind","","",if(music)"music"else "sound",""))
            }
            val old=db.rawQuery("SELECT field,category,term,name,alias FROM tier_source_fact WHERE work=?",arrayOf(id)).use{r->buildSet{
                while(r.moveToNext())if(r.getString(0) in scopes)add(Fact(r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4)))
            }}
            val retainedScopes=db.rawQuery("SELECT field FROM tier_source_scope WHERE work=?",arrayOf(id)).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
            // An authoritative empty identity/classification is different
            // from having no verified source. Retain the scope even when
            // neither the old nor the new row has a displayable value.
            if(old==proposed&&retainedScopes.containsAll(scopes))return
            // Change only owned scopes. Inconsistent source aliases never
            // resolve to an arbitrary homonym.
            for(field in scopes){
                db.delete("tier_source_fact","work=? AND field=?",arrayOf(id,field))
                db.execSQL("INSERT OR IGNORE INTO tier_source_scope VALUES(?,?)",arrayOf(id,field))
            }
            for(row in proposed)db.execSQL("INSERT INTO tier_source_fact VALUES(?,?,?,?,?,?)",
                arrayOf(id,row.field,row.category,row.key,row.name,row.alias))
            db.execSQL("INSERT OR IGNORE INTO tier_dirty VALUES(?)",arrayOf("work:"+id))
            for((category,alias) in (old+proposed).map{it.category to it.alias}.distinct()){
                if(category.isBlank()||alias.isBlank())continue
                db.execSQL("INSERT OR IGNORE INTO tier_dirty SELECT source FROM tier_alias_dependency WHERE category=? AND alias=?",arrayOf(category,alias))
            }
    }

    private fun canonicalTerm(db:SQLiteDatabase,source:String,t:Term):Term?{
        // A directly attributable named answer can use an established,
        // unambiguous canonical alias. Retain the dependency even if a
        // future correction/identity resolution changes that answer's row.
        db.execSQL("INSERT OR IGNORE INTO tier_alias_dependency VALUES(?,?,?)",arrayOf(source,t.category,norm(t.name)))
        val matches=db.rawQuery("""SELECT term,MIN(name) FROM tier_source_fact
            WHERE category=? AND alias=? AND term LIKE 'id:%' GROUP BY term""",arrayOf(t.category,norm(t.name))).use{r->
            buildList{while(r.moveToNext())add(Term(t.category,r.getString(0),r.getString(1)))}
        }
        return if(matches.isEmpty())t else matches.singleOrNull()
    }

    /** Exact, certified duplicate/edition lineage from the Registry only.
     * Same names, publication cohorts, or similar metadata never collapse
     * distinct rated works. The current latest actual vote wins; an
     * inherited copy creates no second evaluation. */
    internal fun linkEquivalent(db:SQLiteDatabase,old:String,next:String){
        if(old==next)return
        fun group(id:String)=db.rawQuery("SELECT group_key FROM tier_equivalence WHERE work=?",arrayOf(id)).use{r->if(r.moveToFirst())r.getString(0)else id}
        val a=group(old);val b=group(next);val root=minOf(a,b)
        if(a==b)return
        db.execSQL("INSERT OR IGNORE INTO tier_equivalence VALUES(?,?)",arrayOf(old,a))
        db.execSQL("INSERT OR IGNORE INTO tier_equivalence VALUES(?,?)",arrayOf(next,b))
        db.execSQL("UPDATE tier_equivalence SET group_key=? WHERE group_key IN (?,?)",arrayOf(root,a,b))
        db.execSQL("""INSERT OR IGNORE INTO tier_dirty SELECT 'work:'||e.work FROM tier_equivalence e
            WHERE e.group_key=? AND EXISTS(SELECT 1 FROM events v WHERE v.work=e.work AND v.kind IN ('rating','feature') AND v.active=1)""",arrayOf(root))
    }

    /** Read previously committed, verified Registry relations incrementally.
     * The per-row cursor commits together with the derived relationship. */
    private fun advanceEquivalence(c:Context):Boolean{
        val after=NexusPersonalUnderstanding.tierRead(c){db->db.rawQuery("SELECT value FROM tier_cursor WHERE name='verified-equivalence'",null).use{r->if(r.moveToFirst())r.getString(0).toLong()else 0L}}
        data class Relation(val row:Long,val old:String,val next:String)
        val (ceiling,rows)=NexusRegistry(c).retainedResultIndex().use{h->
            val db=h.readableDatabase
            val ceiling=db.rawQuery("SELECT COALESCE(MAX(rowid),0) FROM content_relations",null).use{r->r.moveToFirst();r.getLong(0)}
            val rows=db.rawQuery("""SELECT rowid,source_sha,output_sha FROM content_relations
                WHERE rowid>? AND rowid<=? AND kind IN ('media_edition_supersedes','book_append_supersedes')
                ORDER BY rowid LIMIT 128""",arrayOf(after.toString(),ceiling.toString())).use{r->
                buildList{while(r.moveToNext())add(Relation(r.getLong(0),"sha:"+r.getString(1),"sha:"+r.getString(2)))}
            }
            ceiling to rows
        }
        if(ceiling<=after)return false
        // Skip over irrelevant relations when reaching the observed high
        // water event. Otherwise every screen could re-scan a long suffix.
        val next=if(rows.size==128)rows.last().row else ceiling
        NexusPersonalUnderstanding.tierWrite(c){db->
            for(row in rows)linkEquivalent(db,row.old,row.next)
            db.execSQL("INSERT OR IGNORE INTO tier_cursor VALUES('verified-equivalence',?)",arrayOf(next.toString()))
            db.execSQL("UPDATE tier_cursor SET value=? WHERE name='verified-equivalence' AND CAST(value AS INTEGER)<?",arrayOf(next.toString(),next))
        }
        return true
    }

    private fun refreshWork(db:SQLiteDatabase,source:String,id:String){
        val domain=db.rawQuery("SELECT domain FROM works WHERE id=?",arrayOf(id)).use{r->if(r.moveToFirst())r.getString(0)else null}?:return
        // Use the canonical current factual index, not the stale event payload.
        val facts=db.rawQuery("SELECT term FROM facts WHERE work=? AND substr(term,1,1)='['",arrayOf(id)).use{r->
            buildSet{while(r.moveToNext())facet(r.getString(0))?.let(::add)}
        }
        val explicit=db.rawQuery("""SELECT category,term,name,alias FROM tier_source_fact WHERE work=?
            AND category<>''""",arrayOf(id)).use{r->
            buildList{while(r.moveToNext())add(Term(r.getString(0),r.getString(1),r.getString(2)) to r.getString(3))}
        }
        val sound=db.rawQuery("SELECT 1 FROM tier_source_fact WHERE work=? AND field='audio-kind' AND name='sound'",arrayOf(id)).use{it.moveToFirst()}
        val reviewedScopes=db.rawQuery("SELECT field FROM tier_source_scope WHERE work=?",arrayOf(id)).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
        // Accepted Core subject attribution and content classification are
        // complete for their exact reviewed scopes. Never resurrect a
        // corrected or explicitly absent identity from stale publisher or
        // descriptor labels. Ordinary attribute tags are not exhaustive;
        // preserve other independent observed facts outside these scopes.
        fun reviewedScope(f:NexusPersonalUnderstanding.Facet,t:Term)=
            (t.category in setOf("characters","series")&&t.category in reviewedScopes)||
            (t.category=="tags"&&norm(f.key) in setOf("classification","content-rating")&&"classification" in reviewedScopes)
        val directTerms=explicit.map{it.first}
        fun hasCanonical(t:Term)=explicit.any{(known,alias)->known.category==t.category&&alias==t.key&&known.key.startsWith("id:")}
        val terms=(directTerms.filter{t->(!sound||t.category!="music-artists")&&(t.key.startsWith("id:")||!hasCanonical(t))}+
            facts.mapNotNull{f->term(domain,f)?.takeUnless{t->reviewedScope(f,t)}}.filter{t->(!sound||t.category!="music-artists")&&!hasCanonical(t)}
                .mapNotNull{t->if(t.category in setOf("tags","characters","series"))canonicalTerm(db,source,t)else t})
            .distinctBy{it.category to it.key}
        // One current vote per exact authority work or proven logical
        // equivalent group. Latest explicit withdrawal also takes precedence.
        val rating=db.rawQuery("""SELECT e.work,e.score FROM events e WHERE e.kind='rating' AND e.active=1
            AND (e.work=? OR e.work IN (SELECT work FROM tier_equivalence WHERE group_key=(SELECT group_key FROM tier_equivalence WHERE work=?)))
            AND NOT EXISTS(SELECT 1 FROM rating_aliases WHERE alias=e.work)
            ORDER BY e.stamp DESC,e.revision DESC LIMIT 1""",arrayOf(id,id)).use{r->
            if(r.moveToFirst()&&r.getString(0)==id&&!r.isNull(1))r.getInt(1)else null
        }
        rating?.let{add(db,source,"file:$id","file",it,terms)}
        // Individual feature evaluations are never votes for every other
        // facet of the file. A corrected-away verified feature ceases to
        // teach the obsolete fact (the authority still retains the event).
        val context by lazy { db.rawQuery("SELECT descriptor FROM works WHERE id=?",arrayOf(id)).use{r->
            if(r.moveToFirst())JSONObject(r.getString(0)).getJSONObject("context")else JSONObject()
        } }
        // Equivalent renditions also cannot inflate identical current
        // feature judgments. A different feature or response scope remains
        // independent. A later explicit withdrawal wins within that scope.
        val seen=hashSetOf<Pair<NexusPersonalUnderstanding.Facet,String>>()
        db.rawQuery("""SELECT id,score,payload,work FROM events WHERE kind='feature' AND active=1
            AND (work=? OR work IN (SELECT work FROM tier_equivalence WHERE group_key=(SELECT group_key FROM tier_equivalence WHERE work=?)))
            ORDER BY stamp DESC,revision DESC""",arrayOf(id,id)).use{r->
            while(r.moveToNext()){
                val p=JSONObject(r.getString(2));val feature=facet(p.getJSONObject("facet"))
                val scope=p.optJSONObject("context")?:p.getJSONObject("work").optJSONObject("context")?:JSONObject()
                val scopeKey=JSONObject(scope.keys().asSequence().associateWith{scope.getString(it)}.toSortedMap()).toString()
                if(!seen.add(feature to scopeKey)||r.getString(3)!=id||r.isNull(1))continue
                val term=term(domain,feature)?:continue
                if(sound&&term.category=="music-artists")continue
                val exact=explicit.filter{(typed,alias)->typed.category==term.category&&alias==term.key}.map{it.first}.distinctBy{it.key}
                // An explicit owner description remains direct testimony;
                // a rating of an obsolete source-derived feature does not.
                if(exact.isEmpty()&&reviewedScope(feature,term)&&p.optString("featureSource")!="owner-described")continue
                val target=(if(exact.isEmpty())canonicalTerm(db,source,term)else exact.singleOrNull())?:continue
                val recorded=p.getJSONObject("work")
                if(p.optBoolean("directExactLibraryFeature")){
                    if(norm(recorded.getString("domain"))!=domain)continue
                    val scope=p.getJSONObject("context")
                    if(scope.keys().asSequence().any{key->context.has(key)&&context.getString(key)!=scope.getString(key)})continue
                }
                val original=recorded.getJSONArray("facets")
                if((0 until original.length()).any{facet(original.getJSONObject(it))==feature}&&feature !in facts)continue
                add(db,source,"direct:"+r.getString(0),"direct",r.getInt(1),listOf(target))
            }
        }
    }
    private fun refreshStatement(db:SQLiteDatabase,source:String,id:String){
        db.rawQuery("SELECT domain,score,payload FROM events WHERE id=? AND kind='statement' AND active=1 AND score IS NOT NULL",
            arrayOf(id)).use{r->if(r.moveToFirst()){
            // Authoritative numeric statements only. Ordinal choices, unknown,
            // recommendation relevance and generated suggestions are not votes.
            val p=JSONObject(r.getString(2));term(r.getString(0),facet(p.getJSONObject("facet")))?.let{canonicalTerm(db,source,it)}?.let{
                add(db,source,"direct:$id","direct",r.getInt(1),listOf(it))
            }
        }}
    }
    internal fun refreshBatch(db:SQLiteDatabase,size:Int=128):Boolean{
        val dirty=db.rawQuery("SELECT source FROM tier_dirty ORDER BY source LIMIT ?",arrayOf(size.toString())).use{r->
            buildList{while(r.moveToNext())add(r.getString(0))}
        }
        for(source in dirty){
            db.delete("tier_votes","source=?",arrayOf(source))
            db.delete("tier_alias_dependency","source=?",arrayOf(source))
            if(source.startsWith("work:"))refreshWork(db,source,source.removePrefix("work:"))
            else if(source.startsWith("statement:"))refreshStatement(db,source,source.removePrefix("statement:"))
            db.delete("tier_dirty","source=?",arrayOf(source))
        }
        if(dirty.isNotEmpty())db.execSQL("UPDATE tier_state SET revision=revision+1")
        return dirty.isNotEmpty()
    }
    private fun advanceSourceFacts(c:Context,stop:()->Boolean):Boolean {
        val now=System.currentTimeMillis()
        val rows=NexusPersonalUnderstanding.tierRead(c){db->db.rawQuery("""SELECT work,generation FROM tier_source_pending
            WHERE retry_after<=? ORDER BY retry_after,work LIMIT 16""",arrayOf(now.toString())).use{r->buildList{while(r.moveToNext())add(r.getString(0) to r.getLong(1))}}}
        var progress=false
        for((id,generation) in rows){
            if(stop())break
            try{
                NexusPreferenceEvidence.refreshTierSource(c,id.removePrefix("sha:"))
                NexusPersonalUnderstanding.tierWrite(c){db->db.delete("tier_source_pending","work=? AND generation=?",arrayOf(id,generation.toString()))}
                progress=true
            }catch(failure:Exception){
                android.util.Log.w("NexusPreferenceTiers","Source attribution refresh deferred",failure)
                NexusPersonalUnderstanding.tierWrite(c){db->db.execSQL("UPDATE tier_source_pending SET retry_after=? WHERE work=? AND generation=?",arrayOf<Any>(now+60_000L,id,generation))}
            }
        }
        return progress
    }
    /** Bounded continuation joins the existing evidence worker; the UI
     * only reads the derived current projection and never retrains. */
    internal fun advance(c:Context,stop:()->Boolean):Boolean {
        if(stop())return false
        val sources=advanceSourceFacts(c,stop)
        if(stop())return sources
        val links=advanceEquivalence(c)
        if(stop())return sources||links
        return NexusPersonalUnderstanding.tierWrite(c){refreshBatch(it)}||sources||links
    }
    private fun refresh(c:Context){
        // Bounded durable batches. No repeated full evidence scan as a screen
        // opens. If interrupted, the same source remains in the queue.
        while(!Thread.currentThread().isInterrupted&&advanceEquivalence(c)){ /* exact lineage only */ }
        while(!Thread.currentThread().isInterrupted&&NexusPersonalUnderstanding.tierWrite(c){refreshBatch(it)}){ /* drain explicit changes */ }
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preference projection interrupted")
    }
    private fun score(cursor:android.database.Cursor,offset:Int=0):Score{
        val count=cursor.getLong(offset+1);val files=cursor.getLong(offset+2)
        return Score(cursor.getLong(offset),count,files,count-files)
    }
    fun rows(context:Context,category:String,query:String="",offset:Int=0,limit:Int=128):List<Ranked>{
        require(category in categoryIds&&offset>=0&&limit>0)
        refresh(context)
        return NexusPersonalUnderstanding.tierRead(context){db->db.rawQuery("""SELECT term,name,total,count,file_count
            FROM tier_summary WHERE category=? AND (instr(search,?)>0 OR EXISTS(SELECT 1 FROM tier_source_fact a
                WHERE a.category=tier_summary.category AND a.term=tier_summary.term AND instr(a.alias,?)>0))
            ORDER BY mean DESC,term LIMIT ? OFFSET ?""",
            // Empty search is explicitly match-all. SQLite instr(text,'')=1.
            arrayOf(category,norm(query),norm(query),limit.toString(),offset.toString())).use{r->
            buildList{while(r.moveToNext())add(Ranked(Term(category,r.getString(0),r.getString(1)),score(r,2)))}
        }}
    }
    fun rowCount(context:Context,category:String,query:String=""):Int{
        require(category in categoryIds);refresh(context)
        return NexusPersonalUnderstanding.tierRead(context){db->db.rawQuery(
            """SELECT count(*) FROM tier_summary WHERE category=? AND (instr(search,?)>0 OR EXISTS(SELECT 1 FROM tier_source_fact a
                WHERE a.category=tier_summary.category AND a.term=tier_summary.term AND instr(a.alias,?)>0))""",arrayOf(category,norm(query),norm(query))).use{r->r.moveToFirst();r.getInt(0)}}
    }
    fun rowIndex(context:Context,category:String,query:String,termKey:String):Int?{
        require(category in categoryIds);refresh(context)
        return NexusPersonalUnderstanding.tierRead(context){db->db.rawQuery("""SELECT
            (SELECT count(*) FROM tier_summary before WHERE before.category=target.category
                AND (instr(before.search,?)>0 OR EXISTS(SELECT 1 FROM tier_source_fact a WHERE a.category=before.category AND a.term=before.term AND instr(a.alias,?)>0))
                AND (before.mean>target.mean OR (before.mean=target.mean AND before.term<target.term)))
            FROM tier_summary target WHERE target.category=? AND target.term=? AND (instr(target.search,?)>0 OR EXISTS(
                SELECT 1 FROM tier_source_fact a WHERE a.category=target.category AND a.term=target.term AND instr(a.alias,?)>0))""",
            arrayOf(norm(query),norm(query),category,norm(termKey),norm(query),norm(query))).use{r->if(r.moveToFirst())r.getInt(0)else null}}
    }
    internal fun scoreFor(db:SQLiteDatabase,term:Term):Score=db.rawQuery(
        "SELECT total,count,file_count FROM tier_summary WHERE category=? AND term=?",arrayOf(term.category,norm(term.key))).use{r->
        if(r.moveToFirst())score(r)else empty
    }
    fun score(context:Context,term:Term):Score{
        require(term.category in categoryIds);refresh(context)
        return NexusPersonalUnderstanding.tierRead(context){scoreFor(it,term)}
    }
    internal fun intersect(db:SQLiteDatabase,selection:List<Term>):Score {
        if(selection.isEmpty())return empty
        if(selection.size==1)return scoreFor(db,selection.single())
        // Bind one term at a time rather than hitting SQLite's parameter
        // ceiling or OR-expression depth. No arbitrary combination limit.
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS tier_selection(category TEXT NOT NULL,term TEXT NOT NULL,PRIMARY KEY(category,term))")
        db.execSQL("DELETE FROM tier_selection")
        for(t in selection)db.execSQL("INSERT INTO tier_selection VALUES(?,?)",arrayOf(t.category,t.key))
        try{
            return db.rawQuery("""SELECT COALESCE(sum(score),0),count(*),count(*) FROM (
                SELECT v.evidence,MIN(v.score) AS score FROM tier_selection s JOIN tier_votes v
                ON v.category=s.category AND v.term=s.term WHERE v.kind='file'
                GROUP BY v.evidence HAVING count(*)=CAST(? AS INTEGER))""",arrayOf(selection.size.toString())).use{r->r.moveToFirst();score(r)}
        }finally{db.execSQL("DELETE FROM tier_selection")}
    }
    fun intersection(context:Context,terms:Collection<Term>):Score=relationship(context,terms.toList()).second
    /** One coherent projection generation across individual and combined
     * numerical breakdowns, even while independent Automation continues. */
    fun relationship(context:Context,terms:List<Term>):Pair<List<Score>,Score>{
        val selection=terms.map{it.copy(key=norm(it.key))}.distinctBy{it.category to it.key}
        require(selection.all{it.category in categoryIds})
        // The entire Library's dirty source queue must never be drained
        // while holding the final Laboratory writer transaction. A large
        // incoming correction burst would otherwise prevent independent
        // acquisition, owner feedback and Automation updates from committing.
        // Retry through the ordinary small durable transactions if a newer
        // event races the snapshot. Only a wholly caught-up snapshot may
        // yield the individual and combined scores together.
        while(true){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preference projection interrupted")
            refresh(context)
            val result=NexusPersonalUnderstanding.tierWrite(context){db->
                val pending=db.rawQuery("SELECT 1 FROM tier_dirty LIMIT 1",null).use{it.moveToFirst()}
                if(pending)null else terms.map{scoreFor(db,it)} to intersect(db,selection)
            }
            if(result!=null)return result
        }
    }
}
