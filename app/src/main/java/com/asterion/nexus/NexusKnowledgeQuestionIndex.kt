package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import org.json.JSONArray
import java.io.Closeable
import java.security.MessageDigest
import kotlin.math.max

/** Query-scoped derived evidence, never a second source of Knowledge.
 * Each native signed scan page advances its own exact cursor only with its
 * complete retained matches. Reopening or asking Next does not rescan the
 * entire signed file. The selected package is still opened and revision-
 * checked by NexusKnowledgeQuestions before this index can be consulted. */
internal class NexusKnowledgeQuestionIndex(c:Context,pin:NexusPrivateReviewSource.Binding,question:String,
                                           private val signal:CancellationSignal,private val scope:String="scan"):Closeable {
    private class Store(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-knowledge-question-cache.db",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE scans(k TEXT PRIMARY KEY,kind INTEGER NOT NULL,cursor TEXT,complete INTEGER NOT NULL,
                matches INTEGER NOT NULL,accessed INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE facts(k TEXT NOT NULL,source TEXT NOT NULL,path TEXT NOT NULL,label TEXT NOT NULL,
                score INTEGER NOT NULL,chars INTEGER NOT NULL,digest TEXT NOT NULL,PRIMARY KEY(k,source,path))""")
            db.execSQL("CREATE INDEX fact_order ON facts(k,score DESC,source,path)")
            db.execSQL("""CREATE TABLE fact_text(k TEXT NOT NULL,source TEXT NOT NULL,path TEXT NOT NULL,ordinal INTEGER NOT NULL,
                body TEXT NOT NULL,PRIMARY KEY(k,source,path,ordinal))""")
            catalog(db)
        }
        private fun catalog(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE IF NOT EXISTS catalog_seen(k TEXT NOT NULL,code TEXT NOT NULL,id TEXT NOT NULL,
                source TEXT NOT NULL,PRIMARY KEY(k,code,id))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS catalog_characters(k TEXT NOT NULL,source TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL,
                series TEXT NOT NULL,namespace TEXT,revision TEXT,manifest TEXT,PRIMARY KEY(k,source,id,series))""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){require(oldVersion==1&&newVersion==2);catalog(db)}
    }
    class InvalidDerivedEvidence:IllegalStateException("Derived fact verification failed")
    data class State(val kind:Int,val cursor:String?,val complete:Boolean,val matches:Long)
    data class CharacterCard(val id:String,val name:String,val series:String,val namespace:String?,val revision:String?,val manifest:String?)
    data class Page(val facts:List<NexusKnowledgeQuestionSearch.Fact>,val next:NexusKnowledgeQuestionSearch.Cursor?,
                    val complete:Boolean,val matched:Long,val resourceLimited:Boolean)
    private val p=NexusCorpusProtocol
    private val app=c.applicationContext
    private val key=p.digest(JSONArray(listOf("signed-fact-index-v2",scope,pin.kind,pin.profile,pin.namespace,pin.revision,pin.sha,pin.bytes,p.digest(question))).toString())
    companion object{private val active=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()}
    private val helper=Store(app)
    private val db:SQLiteDatabase
    init{
        synchronized(active){check(active.add(key)){"This exact question is already being read; reopen its result."}}
        try{
            db=helper.writableDatabase
            db.execSQL("INSERT OR IGNORE INTO scans(k,kind,cursor,complete,matches,accessed) VALUES(?,0,NULL,0,0,?)",
                arrayOf(key,System.currentTimeMillis()))
            db.execSQL("UPDATE scans SET accessed=? WHERE k=?",arrayOf(System.currentTimeMillis(),key))
        }catch(e:Throwable){synchronized(active){active.remove(key)};helper.close();throw e}
    }
    fun state():State=db.rawQuery("SELECT kind,cursor,complete,matches FROM scans WHERE k=?",arrayOf(key),signal).use{q->
        check(q.moveToFirst());State(q.getInt(0),q.getString(1),q.getInt(2)!=0,q.getLong(3))}
    /** Only completed, other derived queries may be discarded under real
     * filesystem pressure. An interrupted current scan is never called done. */
    private fun requireRoom(){
        if(NexusPhoneBudget.spendable(app.noBackupFilesDir)>0)return
        synchronized(active){
            val victim=db.rawQuery("SELECT k FROM scans WHERE k<>? AND complete=1 ORDER BY accessed",arrayOf(key)).use{q->
                var chosen:String?=null
                while(q.moveToNext()){val candidate=q.getString(0);if(candidate !in active){chosen=candidate;break}}
                chosen
            }
            if(victim!=null){
                db.beginTransactionNonExclusive()
                try{
                    db.delete("fact_text","k=?",arrayOf(victim));db.delete("facts","k=?",arrayOf(victim));db.delete("catalog_seen","k=?",arrayOf(victim));db.delete("catalog_characters","k=?",arrayOf(victim));db.delete("scans","k=?",arrayOf(victim))
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            // SQLite deleted pages may be reused without whole-database
            // VACUUM; never interfere with an active retained source.
            val free=db.rawQuery("PRAGMA freelist_count",null).use{it.moveToFirst();it.getLong(0)}
            if(free>0)return
        }
        check(NexusPhoneBudget.spendable(app.noBackupFilesDir)>0){"No currently available derived query storage"}
    }
    private fun parts(value:String):Sequence<String> = sequence{
        var at=0
        while(at<value.length){
            signal.throwIfCanceled()
            var end=minOf(value.length,at+32_768)
            if(end<value.length&&Character.isHighSurrogate(value[end-1])&&Character.isLowSurrogate(value[end]))end--
            yield(value.substring(at,end));at=end
        }
        if(value.isEmpty())yield("")
    }
    private fun put(fact:NexusKnowledgeQuestionSearch.Fact):Boolean{
        signal.throwIfCanceled()
        val digest=MessageDigest.getInstance("SHA-256")
        for(part in parts(fact.value))digest.update(part.toByteArray(Charsets.UTF_8))
        val sha=p.hex(digest.digest())
        val old=db.rawQuery("""SELECT score,digest,label FROM facts WHERE k=? AND source=? AND path=?""",
            arrayOf(key,fact.source,fact.path)).use{q->if(q.moveToFirst())Triple(q.getInt(0),q.getString(1),q.getString(2))else null}
        if(old!=null&&(old.first>fact.score||old.first==fact.score&&
                (old.second<sha||old.second==sha&&old.third<=fact.label)))return false
        if(old!=null)db.delete("fact_text","k=? AND source=? AND path=?",arrayOf(key,fact.source,fact.path))
        db.execSQL("""INSERT OR REPLACE INTO facts(k,source,path,label,score,chars,digest) VALUES(?,?,?,?,?,?,?)""",
            arrayOf(key,fact.source,fact.path,fact.label,fact.score,fact.value.length,sha))
        for((index,part)in parts(fact.value).withIndex()){
            signal.throwIfCanceled()
            db.execSQL("INSERT INTO fact_text(k,source,path,ordinal,body) VALUES(?,?,?,?,?)",arrayOf(key,fact.source,fact.path,index,part))
        }
        return old==null
    }
    /** The cursor is advanced only with a complete page transaction, which
     * includes every actual matching leaf. Competing same-query readers can
     * only commit against their own still-current cursor. */
    fun append(expected:State,nextKind:Int,nextCursor:String?,complete:Boolean,collect:((NexusKnowledgeQuestionSearch.Fact)->Unit)->Unit){
        signal.throwIfCanceled();requireRoom()
        db.beginTransactionNonExclusive()
        try{
            if(state()!=expected){db.setTransactionSuccessful();return}
            var matches=expected.matches
            collect{fact->if(put(fact))matches=Math.incrementExact(matches)}
            signal.throwIfCanceled()
            db.execSQL("UPDATE scans SET kind=?,cursor=?,complete=?,matches=?,accessed=? WHERE k=?",
                arrayOf(nextKind,nextCursor,if(complete)1 else 0,matches,System.currentTimeMillis(),key))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Called inside append's exact current scan transaction. A repeated
     * alias or locale posting is not a new canonical entry. */
    fun markCatalog(code:String,id:String,source:String):Boolean{
        db.execSQL("INSERT OR IGNORE INTO catalog_seen(k,code,id,source) VALUES(?,?,?,?)",arrayOf(key,code,id,source))
        return db.rawQuery("SELECT changes()",null).use{q->q.moveToFirst();q.getLong(0)>0}
    }
    fun catalogSize():Long=db.rawQuery("SELECT count(*) FROM catalog_seen WHERE k=?",arrayOf(key),signal).use{q->q.moveToFirst();q.getLong(0)}
    fun storeCharacter(source:String,id:String,name:String,series:String,link:NexusKnowledgeQuestions.CharacterLink?){
        db.execSQL("""INSERT OR IGNORE INTO catalog_characters(k,source,id,name,series,namespace,revision,manifest) VALUES(?,?,?,?,?,?,?,?)""",
            arrayOf(key,source,id,name,series,link?.namespace,link?.revision,link?.manifest))
    }
    fun characters(sources:Set<String>):List<CharacterCard> = buildList{
        for(source in sources){
            signal.throwIfCanceled()
            db.rawQuery("""SELECT id,name,series,namespace,revision,manifest FROM catalog_characters
                WHERE k=? AND source=? ORDER BY id,series""",arrayOf(key,source),signal).use{q->
                while(q.moveToNext())add(CharacterCard(q.getString(0),q.getString(1),q.getString(2),q.getString(3),q.getString(4),q.getString(5)))
            }
        }
    }
    fun page(after:NexusKnowledgeQuestionSearch.Cursor?):Page{
        require(after==null||after.scope==scope)
        val state=state()
        val boundary=if(after==null)""else " AND (score<? OR (score=? AND (source>? OR (source=? AND path>?))))"
        val arguments=if(after==null)arrayOf(key)else arrayOf(key,after.score.toString(),after.score.toString(),after.source,after.source,after.path)
        data class Header(val source:String,val path:String,val label:String,val score:Int,val chars:Int,val digest:String)
        val headers=db.rawQuery("SELECT source,path,label,score,chars,digest FROM facts WHERE k=?$boundary ORDER BY score DESC,source,path LIMIT 26",
            arguments,signal).use{q->buildList{while(q.moveToNext())add(Header(q.getString(0),q.getString(1),q.getString(2),q.getInt(3),q.getInt(4),q.getString(5)))}}
        val results=mutableListOf<NexusKnowledgeQuestionSearch.Fact>();var limited=false
        val runtime=Runtime.getRuntime()
        val grant=max(0L,runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory()))/6
        var reserved=0L
        for(h in headers.take(25)){
            signal.throwIfCanceled()
            val needed=Math.addExact(512L,Math.multiplyExact(4L,h.chars.toLong()+h.label.length+h.source.length+h.path.length))
            if(needed>grant-reserved){limited=true;break}
            val value=StringBuilder(h.chars);val digest=MessageDigest.getInstance("SHA-256");var ordinal=0
            db.rawQuery("SELECT ordinal,body FROM fact_text WHERE k=? AND source=? AND path=? ORDER BY ordinal",
                arrayOf(key,h.source,h.path),signal).use{q->while(q.moveToNext()){
                signal.throwIfCanceled();if(q.getInt(0)!=ordinal++)throw InvalidDerivedEvidence()
                val part=q.getString(1);if(part.length>h.chars-value.length)throw InvalidDerivedEvidence()
                value.append(part);digest.update(part.toByteArray(Charsets.UTF_8))
            }}
            if(ordinal<=0||value.length!=h.chars||p.hex(digest.digest())!=h.digest)throw InvalidDerivedEvidence()
            results+=NexusKnowledgeQuestionSearch.Fact(h.label,value.toString(),h.source,h.path,h.score)
            reserved+=needed
        }
        val complete=state.complete&&(!limited||results.isNotEmpty())
        val last=results.lastOrNull()
        val next=if(state.complete&&last!=null&&(headers.size>results.size)){
            NexusKnowledgeQuestionSearch.Cursor(last.score,last.source,last.path,
                Math.addExact(after?.shown?:0L,results.size.toLong()),scope)
        }else null
        return Page(results,next,complete,state.matches,limited)
    }
    fun invalidateDerived(){
        db.beginTransactionNonExclusive()
        try{
            db.delete("fact_text","k=?",arrayOf(key));db.delete("facts","k=?",arrayOf(key));db.delete("catalog_seen","k=?",arrayOf(key));db.delete("catalog_characters","k=?",arrayOf(key))
            db.execSQL("UPDATE scans SET kind=0,cursor=NULL,complete=0,matches=0,accessed=? WHERE k=?",
                arrayOf(System.currentTimeMillis(),key))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    override fun close(){try{helper.close()}finally{synchronized(active){active.remove(key)}}}
}
