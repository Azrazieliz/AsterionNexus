package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Full-role self-supervision made from an already verified original
 * projection, not invented author revisions or literary truth. Each
 * immutable original contributes its first eligible literal exercise;
 * ordinary byte-language acquisition continues over every original window. */
internal object NexusWritingLibraryTeacher {
    const val SCHEMA="nexus.writing-library-derived-course/1"
    private val p=NexusCorpusProtocol
    private class Database(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-writing-library-teacher.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE examples(account TEXT NOT NULL,sha TEXT NOT NULL,projection TEXT NOT NULL,body TEXT NOT NULL,used INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(account,sha))")
            db.execSQL("CREATE INDEX examples_unused ON examples(account,used,sha)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int)=error("Unknown Writing teacher evidence schema")
    }
    private fun clean(s:String)=s.isNotBlank()&&s.none{it.isISOControl()||it=='\uFEFF'||it in '\u202a'..'\u202e'||it in '\u2066'..'\u2069'||it in "\u061c\u200e\u200f"}
    private fun excerpt(raw:ByteArray,tail:Boolean):Pair<String,Int>?{
        val source=String(raw,Charsets.UTF_8);if(!p.utf8(source).contentEquals(raw))return null
        var text=(if(tail)source.substringAfterLast('\n')else source.substringBefore('\n')).trim()
        // Each literal must fit the actual existing full-role byte context
        // together with its paired literal and explicit exercise instruction.
        // This is not a document-length or total training source limit.
        while(p.utf8(text).size>58){
            if(tail){val n=Character.charCount(text.codePointAt(0));text=text.substring(n)}
            else{val n=Character.charCount(text.codePointBefore(text.length));text=text.dropLast(n)}
        }
        text=text.trim()
        if(!clean(text)||text.codePointCount(0,text.length)<2)return null
        val at=if(tail)source.lastIndexOf(text)else source.indexOf(text)
        require(at>=0)
        return text to p.utf8(source.substring(0,at)).size
    }
    internal fun observe(window:NexusWritingLibrarySamples.Window,sha:String,projection:String):JSONObject?{
        val (left,leftAt)=excerpt(window.prefix,true)?:return null
        val (right,rightAt)=excerpt(window.target,false)?:return null
        if(left==right)return null
        val source=window.evidence(sha,projection)
        return JSONObject().put("source",source).put("prefix",String(window.prefix,Charsets.UTF_8))
            .put("target",String(window.target,Charsets.UTF_8)).put("first",left).put("second",right)
            .put("firstStart",window.start+leftAt).put("firstEnd",window.start+leftAt+p.utf8(left).size)
            .put("secondStart",window.offset+rightAt).put("secondEnd",window.offset+rightAt+p.utf8(right).size)
    }
    private fun validateRow(row:JSONObject){
        val src=row.getJSONObject("source")
        val prefix=p.utf8(row.getString("prefix"));val target=p.utf8(row.getString("target"))
        require(listOf("originalSha256","projectionSha256","prefixSha256","targetSha256").all{p.sha.matches(src.getString(it))})
        require(p.digest(row.getString("prefix"))==src.getString("prefixSha256")&&p.digest(row.getString("target"))==src.getString("targetSha256"))
        val start=src.getLong("prefixStart");val boundary=src.getLong("targetStart");val end=src.getLong("targetEnd")
        require(start>=0&&boundary-start==prefix.size.toLong()&&end-boundary==target.size.toLong())
        for((key,raw,origin) in listOf(Triple("first",prefix,start),Triple("second",target,boundary))){
            val literal=row.getString(key);val at=row.getLong(key+"Start")-origin;val until=row.getLong(key+"End")-origin
            require(clean(literal)&&at>=0&&until<=raw.size&&until-at==p.utf8(literal).size.toLong()&&
                raw.copyOfRange(at.toInt(),until.toInt()).contentEquals(p.utf8(literal)))
        }
        require(row.getString("first")!=row.getString("second"))
    }
    /** All seven existing learned role heads receive defensible, reproducible
     * tasks. Ordering/length labels concern these literal observed spans;
     * the damaged version is a deliberate reversible exercise, not an
     * authored draft or guessed character fact. */
    internal fun documents(rows:List<JSONObject>):List<String>{
        require(rows.isNotEmpty())
        val roles=List(4){mutableListOf<String>()}
        rows.forEachIndexed{i,row->
            validateRow(row)
            val a=row.getString("first");val b=row.getString("second")
            val length=b.codePointCount(0,b.length);val bytes=p.utf8(b).size
            val brief="Continue after [$a]; next span has $length scalars."
            val plan="Preserve source ordering and realize the next span."
            val revised="Next span: $length Unicode scalars; $bytes UTF-8 bytes."
            val premise="Only these two exact spans are known in order: [$a] then [$b]."
            val (statement,label)=when(i%3){
                0->"The first exact span is [$a]." to "entailed"
                1->"The first exact span is [$b]." to "contradicted"
                else->"The unseen next span after these two is [$a]." to "unknown"
            }
            roles[0].addAll(listOf(brief,b))
            roles[1].addAll(listOf(brief,plan,revised))
            roles[2].addAll(listOf(premise,statement,label))
            roles[3].addAll(listOf("$b [inserted extra text]",b,"[$a] then [$b]"))
        }
        return roles.map{it.joinToString("\n")}
    }
    fun record(c:Context,account:String,sha:String,projection:String,windows:List<NexusWritingLibrarySamples.Window>){
        val actual=windows.firstNotNullOfOrNull{observe(it,sha,projection)}?:return
        Database(c).use{db->db.writableDatabase.execSQL("INSERT OR IGNORE INTO examples(account,sha,projection,body) VALUES(?,?,?,?)",
            arrayOf(account,sha,projection,p.canonical(actual)))}
    }
    private fun state(c:Context,account:String):AtomicFile{
        require(p.uuid.matches(account))
        val dir=File(c.noBackupFilesDir,"nexus-library-writing-teacher").canonicalFile
        require(dir.isDirectory||dir.mkdirs())
        return AtomicFile(File(dir,"$account.signed"))
    }
    internal fun verify(proof:JSONObject):List<String>{
        require(proof.getString("schema")==SCHEMA&&p.uuid.matches(proof.getString("account"))&&
            p.sha.matches(proof.getString("approval"))&&p.sha.matches(proof.getJSONObject("foundation").getString("checkpointSha256")))
        val raw=proof.getJSONArray("rows");val rows=(0 until raw.length()).map(raw::getJSONObject)
        require(rows.map{it.getJSONObject("source").getString("originalSha256")}.distinct().size==rows.size)
        return documents(rows)
    }
    internal fun requireLive(c:Context,proof:JSONObject,signal:CancellationSignal){
        signal.throwIfCanceled();verify(proof)
        val account=proof.getString("account")
        val consent=checkNotNull(NexusArtworkTrainingSetup.writingConsent(c,account))
        require(p.digest(consent)==proof.getString("approval"))
        val current=NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
        require(current?.account==account){"The approved Writing Library changed."}
    }
    /** The original full-role wire is an ordinary bounded teaching course.
     * Number of courses is not capped: unstudied exact sources remain in
     * the bank, with one independently accepted predecessor at a time. */
    fun advance(c:Context,account:String,signal:CancellationSignal,active:()->Unit):NexusWritingTraining.Status{
        active()
        val file=state(c,account)
        var retained=NexusPhoneReview.load(file)
        if(retained==null){
            // Do not replace an unreviewed full Writer or abandon its
            // distinct acquired parameters by automatically starting over.
            val acquired=NexusIntegratedExecutables.acquisition(c,"E07")
            val incumbent=NexusIntegratedExecutables.operationalJournal(c,"E07")
            if(NexusIntegratedExecutables.candidates(c,"E07").isNotEmpty()||acquired!=null&&
                incumbent?.optString("checkpointSha256")!=acquired.optString("checkpointSha256"))
                return NexusWritingTraining.Status("The learned Writer is awaiting independent review.",review=true)
            val foundation=NexusArtworkPartitions.writingHead(c,account)
                ?:return NexusWritingTraining.Status("Waiting for the acquired Library language foundation.")
            val consent=checkNotNull(NexusArtworkTrainingSetup.writingConsent(c,account))
            // Exact native full-role course has seven roles and STEPS visits.
            val courseExtent=NexusGenesisWriting.STEPS/7
            fun unused()=Database(c).use{helper->helper.readableDatabase.rawQuery(
                "SELECT body FROM examples WHERE account=? AND used=0 ORDER BY sha LIMIT ?",arrayOf(account,courseExtent.toString())).use{r->
                buildList{while(r.moveToNext())add(JSONObject(r.getString(0)))}
            }}
            var rows=unused()
            if(rows.isEmpty()){
                // Old installations may already have completed their raw
                // pass. Reopen the already authenticated source pages, not
                // another remote transfer or repeated language training.
                val recovered=try{NexusCreatorTraining.retainedWritingTeacher(c,foundation,signal)}catch(stop:android.os.OperationCanceledException){throw stop}catch(_:Exception){null}
                recovered?.let{record(c,account,it.first,it.second,it.third)}
                rows=unused()
            }
            if(rows.isEmpty())return NexusWritingTraining.Status("Library language and available derived Writing exercises are current. Professional qualification remains independent.")
            val proof=JSONObject().put("schema",SCHEMA).put("account",account).put("approval",p.digest(consent))
                .put("foundation",foundation).put("rows",JSONArray(rows))
            val texts=verify(proof)
            val refs=NexusPrivateWritingOriginals.saveDerivedLesson(c,texts,signal).map{it.uri}
            val physical=NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir)
            val inspected=NexusCreatorWriting.inspectDerived(c,refs,proof,signal,physical)
            val inherited=if(acquired==null)NexusCreatorTraining.writingFoundationCapacity(c,foundation,signal)else null
            val maximum=NexusCreatorSpans.successorMaximum(c.noBackupFilesDir.canonicalFile,inspected.job,physical,inherited,signal)
            val selection=if(maximum==physical)inspected else NexusCreatorWriting.inspectDerived(c,refs,proof,signal,maximum)
            val course=selection.continuation()
            retained=course
            NexusPhoneReview.save(file,course)
        }
        val selection=NexusCreatorWriting.restore(c,checkNotNull(retained),signal)
        active();requireLive(c,checkNotNull(selection.libraryTeacher),signal)
        val result=NexusCreatorWriting.run(c,selection,signal){active()}
        if(result.getBoolean("complete")){
            val proof=checkNotNull(selection.libraryTeacher)
            val rows=proof.getJSONArray("rows")
            Database(c).use{helper->val db=helper.writableDatabase;db.beginTransaction()
                try{for(i in 0 until rows.length())db.execSQL("UPDATE examples SET used=1 WHERE account=? AND sha=?",
                    arrayOf(account,rows.getJSONObject(i).getJSONObject("source").getString("originalSha256")))
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            file.delete()
            return NexusWritingTraining.Status("Full-role Writer acquisition retained from verified Library evidence; independent review remains.",review=true)
        }
        return NexusWritingTraining.Status("Continuing native full-role Writing acquisition from retained Library evidence.",pending=true,progressed=true)
    }
}
