package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** The existing native Writer's acquired semantic readback, not a second
 * fictional universe generator. Preserve exact character/event scope and
 * manuscript witnesses. Only asserted observed claims enter working
 * continuity. Quoted/hypothetical/ambiguous claims remain in Writer's receipt
 * and are never silently promoted to canon. */
internal object NexusOriginalStoryState {
    private val p=NexusCorpusProtocol
    private class Db(c:Context):SQLiteOpenHelper(c,"nexus-original-story-state.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE sources(project TEXT NOT NULL,sha TEXT NOT NULL,sections INTEGER NOT NULL,next INTEGER NOT NULL,ready INTEGER NOT NULL,PRIMARY KEY(project,sha))")
            db.execSQL("CREATE TABLE claims(project TEXT NOT NULL,sha TEXT NOT NULL,section INTEGER NOT NULL,id TEXT NOT NULL,body TEXT NOT NULL,PRIMARY KEY(project,sha,section,id))")
            db.execSQL("CREATE TABLE subjects(project TEXT NOT NULL,sha TEXT NOT NULL,section INTEGER NOT NULL,claim TEXT NOT NULL,identity TEXT NOT NULL,scope TEXT NOT NULL,parser TEXT NOT NULL,PRIMARY KEY(project,sha,section,claim,identity,scope,parser))")
            db.execSQL("CREATE INDEX subject_lookup ON subjects(project,identity,scope,sha)")
        }
        override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int)=error("No migration defined")
    }
    private data class Span(val claim:JSONObject,val start:Long,val end:Long,val digest:MessageDigest=MessageDigest.getInstance("SHA-256"))
    /** Verify native scalar offsets against actual retained UTF-8 bytes,
     * including surrogate pairs, without loading a chapter into memory. */
    private fun verified(file:java.io.File,section:E04Writing.Passage,claims:List<JSONObject>,signal:CancellationSignal):List<JSONObject>{
        if(claims.isEmpty())return emptyList()
        val spans=claims.map{claim->
            val range=claim.getJSONArray("span");require(range.length()==2)
            val a=range.getLong(0);val b=range.getLong(1);require(a>=0&&b>a&&p.sha.matches(claim.getString("spanSha256")))
            Span(claim,a,b)
        }.sortedBy{it.start}
        var index=0L;var next=0;val active=mutableListOf<Span>()
        RandomAccessFile(file,"r").use{source->
            source.seek(section.offset)
            val bounded=object:InputStream(){
                var remaining=section.bytes
                override fun read():Int {if(remaining==0L)return -1;val n=source.read();require(n>=0);remaining--;return n}
                override fun read(buffer:ByteArray,off:Int,len:Int):Int{
                    if(len==0)return 0
                    if(remaining==0L)return -1
                    val n=source.read(buffer,off,minOf(len.toLong(),remaining).toInt())
                    require(n>0);remaining-=n;return n
                }
            }
            val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            InputStreamReader(bounded,decoder).buffered().use{reader->
                while(true){
                    if(index%1024==0L)signal.throwIfCanceled()
                    val first=reader.read();if(first<0)break
                    val ch=first.toChar()
                    val cp=if(ch.isHighSurrogate()){val low=reader.read();require(low>=0&&low.toChar().isLowSurrogate());Character.toCodePoint(ch,low.toChar())}
                        else{require(!ch.isLowSurrogate());first}
                    while(next<spans.size&&spans[next].start==index){active.add(spans[next]);next++}
                    if(active.isNotEmpty()){
                        val bytes=p.utf8(String(Character.toChars(cp)))
                        active.forEach{it.digest.update(bytes)}
                    }
                    index++
                    val iterator=active.iterator()
                    while(iterator.hasNext()){
                        val span=iterator.next()
                        if(span.end==index){require(p.hex(span.digest.digest())==span.claim.getString("spanSha256")){"Native story claim differs from retained manuscript span"};iterator.remove()}
                    }
                }
            }
        }
        require(next==spans.size&&active.isEmpty()){"Native story claim exceeds exact chapter"}
        return spans.map{it.claim}
    }
    fun capture(c:Context,source:NexusIntegratedResults.Saved,record:JSONObject,signal:CancellationSignal){
        require(source.profile=="E07"&&source.project!=null&&record.getBoolean("complete"))
        val project=checkNotNull(source.project)
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,source));require(exact==source)
        val index=NexusAnimationWriting.index(record,source).getJSONArray("sections")
        val sections=NexusWritingSequence.effectiveSections(record)
        require(sections.size==index.length())
        val helper=Db(c.applicationContext)
        try{
            val db=helper.writableDatabase
            db.execSQL("INSERT OR IGNORE INTO sources(project,sha,sections,next,ready) VALUES(?,?,?,0,0)",arrayOf<Any>(project,source.sha,sections.size))
            val progress=db.rawQuery("SELECT next,ready,sections FROM sources WHERE project=? AND sha=?",arrayOf(project,source.sha)).use{
                require(it.moveToFirst()&&it.getInt(2)==sections.size);it.getInt(0) to (it.getInt(1)==1)
            }
            if(progress.second)return
            NexusIntegratedResults.verify(file,exact,signal)
            for(i in progress.first until sections.size){
                signal.throwIfCanceled()
                val passage=E04Writing.Passage.read(index.getJSONObject(i))
                val row=sections[i];val observation=row.optJSONObject("narrativeObservation")
                val accepted=if(observation!=null){
                    require(observation.getString("schema")=="asterion.writing-narrative-observation/1"&&
                        observation.getString("literalSha256")==passage.sha&&!observation.getBoolean("canonicalWrite")&&!observation.getBoolean("independentAcceptance"))
                    val claims=observation.getJSONArray("claims")
                    verified(file,passage,(0 until claims.length()).map(claims::getJSONObject).filter{
                        it.optString("commitment")=="asserted"&&it.isNull("speaker")&&it.optJSONObject("atom")!=null
                    },signal)
                }else emptyList()
                db.beginTransaction()
                try{
                    for(claim in accepted){
                        signal.throwIfCanceled()
                        val atom=claim.getJSONObject("atom")
                        val parser=checkNotNull(observation).getString("parserProgramDigest")
                        require(p.sha.matches(parser))
                        val body=JSONObject().put("schema","nexus.original-working-claim/1").put("sourceSha256",source.sha)
                            .put("section",i+1).put("literalSha256",passage.sha).put("producer",source.producer).put("revision",source.revision)
                            .put("parser",parser).put("claim",claim).put("ownerAccepted",false)
                        val id=p.digest(body)
                        db.execSQL("INSERT OR IGNORE INTO claims(project,sha,section,id,body) VALUES(?,?,?,?,?)",arrayOf<Any>(project,source.sha,i+1,id,p.canonical(body)))
                        val scope=atom.optString("scope")
                        val arguments=atom.optJSONArray("arguments")?:JSONArray()
                        if(scope.isNotBlank())for(n in 0 until arguments.length()){
                            val term=arguments.optJSONObject(n)?:continue
                            val identity=term.optString("entity")
                            if(identity.isNotBlank()&&term.optString("type") in setOf("person","character")){
                                db.execSQL("INSERT OR IGNORE INTO subjects(project,sha,section,claim,identity,scope,parser) VALUES(?,?,?,?,?,?,?)",
                                    arrayOf<Any>(project,source.sha,i+1,id,identity,scope,parser))
                            }
                        }
                    }
                    db.execSQL("UPDATE sources SET next=?,ready=? WHERE project=? AND sha=?",arrayOf<Any>(i+1,if(i+1==sections.size)1 else 0,project,source.sha))
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
        }finally{helper.close()}
    }
    /** Project-local candidate identities from exact asserted native claims.
     * Namesakes in different native scopes/parsers stay separate. */
    fun identities(c:Context,project:String,sourceSha:String?=null,offset:Int=0,limit:Int=30):List<JSONObject>{
        require(offset>=0&&limit>0)
        val helper=Db(c.applicationContext)
        return try{
            val filter=if(sourceSha==null)"" else " AND s.sha=?"
            val args=if(sourceSha==null)arrayOf(project,limit.toString(),offset.toString())else arrayOf(project,sourceSha,limit.toString(),offset.toString())
            helper.readableDatabase.rawQuery("SELECT s.identity,s.scope,s.parser,COUNT(DISTINCT s.section),COUNT(DISTINCT s.sha) FROM subjects s JOIN sources r ON r.project=s.project AND r.sha=s.sha WHERE r.ready=1 AND s.project=?"+filter+" GROUP BY s.identity,s.scope,s.parser ORDER BY COUNT(DISTINCT s.section) DESC,s.identity,s.scope LIMIT ? OFFSET ?",args).use{
                buildList{while(it.moveToNext())add(JSONObject().put("identity",it.getString(0)).put("scope",it.getString(1))
                    .put("parser",it.getString(2)).put("observedSections",it.getInt(3)).put("sourceVersions",it.getInt(4))
                    .put("ownerAccepted",false))}
            }
        }finally{helper.close()}
    }
    fun identityCount(c:Context,project:String,sourceSha:String):Int{
        val helper=Db(c.applicationContext)
        return try{
            helper.readableDatabase.rawQuery("SELECT count(*) FROM (SELECT s.identity,s.scope,s.parser FROM subjects s JOIN sources r ON r.project=s.project AND r.sha=s.sha WHERE r.ready=1 AND s.project=? AND s.sha=? GROUP BY s.identity,s.scope,s.parser)",
                arrayOf(project,sourceSha)).use{it.moveToFirst();it.getInt(0)}
        }finally{helper.close()}
    }
    fun matchIdentity(c:Context,project:String,sourceSha:String,passage:String,section:Int?=null):JSONObject?{
        var offset=0
        val candidates=mutableListOf<JSONObject>()
        while(true){
            val page=identities(c,project,sourceSha,offset,30)
            for(row in page){
                val name=row.getString("identity")
                if(Regex("(?<![\\p{L}\\p{N}])"+Regex.escape(name)+"(?![\\p{L}\\p{N}])",RegexOption.IGNORE_CASE).containsMatchIn(passage))
                    candidates.add(row)
            }
            if(page.size<30)break
            offset=Math.addExact(offset,page.size)
        }
        // Never pick a namesake from another native scope using its spelling.
        // The selected identity is a deliberate authored design direction,
        // not an independently recognized visual subject.
        val distinct=candidates.groupBy{it.getString("identity").lowercase()}
        return distinct.values.mapNotNull{group->group.singleOrNull()}.firstOrNull{row->
            if(row.optInt("observedSections")<2)return@firstOrNull false
            if(section==null)return@firstOrNull true
            val h=Db(c.applicationContext)
            try{h.readableDatabase.rawQuery("SELECT 1 FROM subjects WHERE project=? AND sha=? AND identity=? AND scope=? AND parser=? AND section=? LIMIT 1",
                arrayOf(project,sourceSha,row.getString("identity"),row.getString("scope"),row.getString("parser"),section.toString())).use{it.moveToFirst()}}
            finally{h.close()}
        }
    }
    /** A bounded representative chronological selection of actual source
     * assertions, retaining their exact witnesses. No title/tag inference.
     * Sample from across the original volume, not just its final page. */
    fun volumeClaims(c:Context,project:String,sourceSha:String,maximum:Int):List<JSONObject>{
        require(maximum>0&&p.sha.matches(sourceSha))
        val h=Db(c.applicationContext)
        try{
            val db=h.readableDatabase
            val count=db.rawQuery("SELECT sections FROM sources WHERE project=? AND sha=? AND ready=1",arrayOf(project,sourceSha)).use{
                if(it.moveToFirst())it.getInt(0)else 0
            }
            if(count<=0)return emptyList()
            val sections=if(count<=maximum)(1..count).toList()else List(maximum){i->
                if(maximum==1)count else (1L+i.toLong()*(count-1)/(maximum-1)).toInt()
            }
            return sections.flatMap{section->
                db.rawQuery("SELECT body FROM claims WHERE project=? AND sha=? AND section=? ORDER BY id LIMIT 1",
                    arrayOf(project,sourceSha,section.toString())).use{q->
                    if(q.moveToFirst())listOf(JSONObject(q.getString(0)))else emptyList()
                }
            }
        }finally{h.close()}
    }
    fun witnesses(c:Context,project:String,sourceSha:String,identity:String,scope:String,parser:String,offset:Int=0,limit:Int=30,section:Int?=null):List<JSONObject>{
        require(offset>=0&&limit>0&&p.sha.matches(sourceSha)&&(section==null||section>0))
        val helper=Db(c.applicationContext)
        return try{
            helper.readableDatabase.rawQuery("SELECT q.body FROM claims q JOIN subjects s ON s.project=q.project AND s.sha=q.sha AND s.section=q.section AND s.claim=q.id JOIN sources r ON r.project=q.project AND r.sha=q.sha WHERE r.ready=1 AND q.project=? AND q.sha=? AND s.identity=? AND s.scope=? AND s.parser=?"+(if(section!=null)" AND s.section=?"else "")+" ORDER BY q.section,q.id LIMIT ? OFFSET ?",
                arrayOf(project,sourceSha,identity,scope,parser)+(if(section==null)emptyArray()else arrayOf(section.toString()))+arrayOf(limit.toString(),offset.toString())).use{buildList{while(it.moveToNext())add(JSONObject(it.getString(0)))}}
        }finally{helper.close()}
    }
}
