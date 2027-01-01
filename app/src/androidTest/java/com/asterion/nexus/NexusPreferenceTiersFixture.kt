package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import com.ailm.android.runtime.CorePreferenceEvidence
import org.json.JSONArray
import org.json.JSONObject

/** Production SQLite triggers and projection queries against disposable exact
 * source evidence. No phone owner's Library, network or rating is used. */
internal object NexusPreferenceTiersFixture {
    fun verify(){
        val t=NexusPreferenceTiers
        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE works(id TEXT PRIMARY KEY,domain TEXT NOT NULL,descriptor TEXT NOT NULL)")
            db.execSQL("CREATE TABLE facts(domain TEXT NOT NULL,term TEXT NOT NULL,work TEXT NOT NULL,PRIMARY KEY(domain,term,work))")
            db.execSQL("CREATE INDEX facts_work ON facts(work)")
            db.execSQL("CREATE TABLE events(id TEXT PRIMARY KEY,revision INTEGER NOT NULL,stamp INTEGER NOT NULL,kind TEXT NOT NULL,slot TEXT NOT NULL,domain TEXT NOT NULL,work TEXT NOT NULL,score INTEGER,payload TEXT NOT NULL,active INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX event_work ON events(work,active,kind)")
            db.execSQL("CREATE INDEX event_slot ON events(slot,active,stamp)")
            db.execSQL("CREATE TABLE rating_aliases(alias TEXT PRIMARY KEY,exact_work TEXT NOT NULL,migration_event TEXT NOT NULL)")
            t.install(db)
            var revision=0L
            fun id(n:Int)="sha:"+n.toString(16).padStart(64,'0')
            fun facets(vararg values:Pair<String,String>)=values.map{JSONArray(listOf("observed",it.first,it.second)).toString()}
            fun work(key:String,domain:String,terms:List<String>){
                db.execSQL("INSERT OR REPLACE INTO works VALUES(?,?,?)",arrayOf(key,domain,JSONObject().put("context",JSONObject()).toString()))
                db.execSQL("DELETE FROM facts WHERE work=?",arrayOf(key))
                for(term in terms)db.execSQL("INSERT OR IGNORE INTO facts VALUES(?,?,?)",arrayOf(domain,term,key))
            }
            fun rate(key:String,domain:String,value:Int?){
                revision++
                val slot="rating:$key"
                db.execSQL("UPDATE events SET active=0 WHERE slot=? AND active=1",arrayOf(slot))
                db.execSQL("INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,1)",arrayOf("e$revision",revision,revision,"rating",slot,domain,key,value,"{}"))
            }
            fun flush(){while(t.refreshBatch(db)){}}
            fun term(category:String,name:String)=NexusPreferenceTiers.Term(category,name,name)
            val a=id(1);val b=id(2);val c=id(3);val ado=term("music-artists","ado")
            listOf(a,b,c).forEach{work(it,"audio",facets("artist" to "ado"))}
            rate(a,"audio",100);rate(b,"audio",90);rate(c,"audio",85)
            t.recordSourceFacts(db,a,listOf(CorePreferenceEvidence.TierIdentity("music-artists","","Ado")),emptySet(),setOf("music-artists"),true)
            flush()
            check(t.scoreFor(db,ado)==NexusPreferenceTiers.Score(275,3,3,0))
            check(t.scoreFor(db,ado).display==92)
            // Reprocessing an unchanged original and metadata cannot add a vote.
            work(a,"audio",facets("artist" to "ado","artist" to "ado"));flush()
            check(t.scoreFor(db,ado).count==3L)
            rate(b,"audio",-50);flush();check(t.scoreFor(db,ado)==NexusPreferenceTiers.Score(135,3,3,0))
            work(c,"audio",facets("artist" to "other"));flush()
            check(t.scoreFor(db,ado)==NexusPreferenceTiers.Score(50,2,2,0));check(t.scoreFor(db,term("music-artists","other")).sum==85L)
            // Proven equivalent copy now has only its latest explicit opinion.
            t.linkEquivalent(db,a,b);flush();check(t.scoreFor(db,ado)==NexusPreferenceTiers.Score(-50,1,1,0))
            rate(b,"audio",null);flush();check(t.scoreFor(db,ado).count==0L)

            val feet=term("tags","feet");val sfw=term("tags","sfw")
            work(id(10),"artworks",facets("tag" to "feet","attribute" to "feet","tag" to "sfw"));rate(id(10),"artworks",64)
            work(id(11),"artworks",facets("tag" to "feet","tag" to "sfw"));rate(id(11),"artworks",72)
            work(id(12),"artworks",facets("tag" to "feet"));rate(id(12),"artworks",100)
            work(id(13),"artworks",facets("tag" to "sfw"));rate(id(13),"artworks",0)
            revision++
            val statement=JSONObject().put("facet",JSONObject().put("role","observed").put("key","tag").put("value","feet")).toString()
            db.execSQL("INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,1)",arrayOf("direct",revision,revision,"statement","direct-feet","artworks","",-100,statement))
            flush()
            check(t.scoreFor(db,feet)==NexusPreferenceTiers.Score(136,4,3,1))
            check(t.scoreFor(db,sfw)==NexusPreferenceTiers.Score(136,3,3,0))
            check(t.intersect(db,listOf(feet,sfw))==NexusPreferenceTiers.Score(136,2,2,0))
            check(t.intersect(db,listOf(feet,sfw)).display==68&&t.intersect(db,listOf(feet,sfw)).tier=="S")
            check(t.intersect(db,listOf(feet,term("tags","not present"))).average==null)

            // Canonical taxonomy alias, separate homonyms, and historical
            // source corrections. A known exact ID is not a name-only guess.
            val k=id(20);work(k,"artworks",facets("tag" to "old alias"));rate(k,"artworks",100)
            t.recordSourceFacts(db,k,listOf(CorePreferenceEvidence.TierIdentity("tags","AT1","Canonical",listOf("old alias"))),
                emptySet(),setOf("tags"),null);flush()
            val canonical=term("tags","id:at1")
            check(t.scoreFor(db,canonical).sum==100L&&t.scoreFor(db,term("tags","old alias")).count==0L)
            t.recordSourceFacts(db,k,listOf(CorePreferenceEvidence.TierIdentity("tags","AT2","Correct",listOf("old alias"))),
                emptySet(),setOf("tags"),null);flush()
            check(t.scoreFor(db,canonical).count==0L&&t.scoreFor(db,term("tags","id:at2")).sum==100L)
            // Reviewed identity facts may explicitly be empty. A stale
            // publisher label in the descriptor cannot resurrect a removed
            // character or classification. Other observed facts remain.
            val empty=id(21);work(empty,"artworks",facets("character" to "obsolete name","series" to "obsolete series","classification" to "obsolete classification","tag" to "independent tag"));rate(empty,"artworks",72);flush()
            check(t.scoreFor(db,term("characters","obsolete name")).sum==72L)
            t.recordSourceFacts(db,empty,emptyList(),emptySet(),setOf("characters","series","classification"),null);flush()
            check(t.scoreFor(db,term("characters","obsolete name")).count==0L)
            check(t.scoreFor(db,term("series","obsolete series")).count==0L)
            check(t.scoreFor(db,term("tags","obsolete classification")).count==0L)
            check(t.scoreFor(db,term("tags","independent tag")).sum==72L)
            t.recordSourceFacts(db,empty,listOf(CorePreferenceEvidence.TierIdentity("characters","identified","Correct identity")),emptySet(),setOf("characters"),null);flush()
            check(t.scoreFor(db,term("characters","id:identified")).sum==72L)
            check(t.scoreFor(db,term("characters","obsolete name")).count==0L)
            t.recordSourceFacts(db,empty,emptyList(),emptySet(),setOf("characters"),null);flush()
            check(t.scoreFor(db,term("characters","id:identified")).count==0L)
            check(t.scoreFor(db,term("characters","obsolete name")).count==0L)
            // Direct feature evaluation scope is independent of whole-file
            // score; equivalent copies of that same feature do not multiply it.
            fun feature(key:String,value:Int?,label:String){
                revision++
                val slot="feature:$key:$label"
                db.execSQL("UPDATE events SET active=0 WHERE slot=? AND active=1",arrayOf(slot))
                val payload=JSONObject().put("facet",JSONObject().put("role","observed").put("key","feature").put("value",label))
                    .put("work",JSONObject().put("facets",JSONArray()).put("context",JSONObject()).put("domain","artworks"))
                db.execSQL("INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,1)",arrayOf<Any?>("e$revision",revision,revision,"feature",slot,"artworks",key,value,payload.toString()))
            }
            val first=id(25);val second=id(26)
            work(first,"artworks",emptyList());work(second,"artworks",emptyList())
            feature(first,100,"gesture");feature(second,-50,"gesture");flush()
            check(t.scoreFor(db,term("tags","gesture"))==NexusPreferenceTiers.Score(50,2,0,2))
            t.linkEquivalent(db,first,second);flush()
            check(t.scoreFor(db,term("tags","gesture"))==NexusPreferenceTiers.Score(-50,1,0,1))
            feature(second,null,"gesture");flush();check(t.scoreFor(db,term("tags","gesture")).count==0L)
            // A suggested score or autonomous action cannot teach tiers.
            revision++
            db.execSQL("INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,1)",arrayOf("prediction",revision,revision,"prediction","pred","artworks",k,100,"{}"))
            flush();check(t.scoreFor(db,term("tags","id:at2")).count==1L)
        }
    }
}
