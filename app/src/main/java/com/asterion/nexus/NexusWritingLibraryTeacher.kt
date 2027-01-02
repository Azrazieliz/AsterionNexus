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
 * projection, not invented author revisions or literary truth. Ordinary
 * byte-language acquisition continues over every original window. A varied
 * full-role bank samples informative transition regions from successive
 * completed batches, and advances without waiting for the whole Library. */
internal object NexusWritingLibraryTeacher {
    const val SCHEMA="nexus.writing-library-derived-course/1"
    private val p=NexusCorpusProtocol
    private class Database(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-writing-library-teacher.sqlite",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE examples(account TEXT NOT NULL,sha TEXT NOT NULL,projection TEXT NOT NULL,body TEXT NOT NULL,used INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(account,sha))")
            db.execSQL("CREATE INDEX examples_unused ON examples(account,used,sha)")
            transitions(db)
        }
        private fun transitions(db:SQLiteDatabase){
            // Exact source-batch identity avoids counting retries twice;
            // target and literal-pair constraints avoid redundant teaching.
            // Consumed source bodies are released from this queue: the
            // actual acquired course retains the exact evidence itself.
            db.execSQL("""CREATE TABLE transitions(account TEXT NOT NULL,sha TEXT NOT NULL,projection TEXT NOT NULL,
                batch_start INTEGER NOT NULL,target_start INTEGER NOT NULL,target_end INTEGER NOT NULL,
                family TEXT NOT NULL,information INTEGER NOT NULL,pair TEXT NOT NULL,body TEXT,
                used INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(account,sha,projection,batch_start),
                UNIQUE(account,sha,projection,target_start),UNIQUE(account,pair))""")
            db.execSQL("CREATE INDEX transitions_unused ON transitions(account,used,sha,target_start)")
            db.execSQL("CREATE INDEX transitions_family ON transitions(account,family)")
            db.execSQL("CREATE TABLE transition_families(account TEXT NOT NULL,family TEXT NOT NULL,total INTEGER NOT NULL,PRIMARY KEY(account,family))")
            db.execSQL("""CREATE TRIGGER transition_family_added AFTER INSERT ON transitions BEGIN
                INSERT OR IGNORE INTO transition_families VALUES(NEW.account,NEW.family,0);
                UPDATE transition_families SET total=total+1 WHERE account=NEW.account AND family=NEW.family;
                END""")
            db.execSQL("CREATE TABLE legacy_transitions(account TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(account,sha))")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){require(old==1&&new==2);transitions(db)}
    }
    private fun clean(s:String)=s.isNotBlank()&&s.none{it.isISOControl()||it=='\uFEFF'||it in '\u202a'..'\u202e'||it in '\u2066'..'\u2069'||it in "\u061c\u200e\u200f"}
    private fun excerpt(raw:ByteArray,tail:Boolean):Pair<String,Int>?{
        val source=String(raw,Charsets.UTF_8);if(!p.utf8(source).contentEquals(raw))return null
        // Prefer complete sentences bounded by visible source punctuation.
        // Fall back to the exact adjoining line when no such segment fits.
        val boundary=setOf('.','!','?','。','！','？','…','\n')
        val ranges=ArrayList<IntRange>();var from=0
        for(i in source.indices)if(source[i] in boundary){
            if(i+1>from)ranges.add(from until i+1)
            from=i+1
        }
        if(from<source.length)ranges.add(from until source.length)
        val ordered=if(tail)ranges.asReversed()else ranges
        val complete=ordered.asSequence().filter{r->source[r.last] in boundary}.map{r->source.substring(r.first,r.last+1).trim()}
            .firstOrNull{clean(it)&&it.codePointCount(0,it.length)>=2}
        // Preserve the entire actual adjoining sentence or visible line.
        // Its only bound is the authenticated source window, not 58 bytes.
        val text=(complete?:((if(tail)source.substringAfterLast('\n')else source.substringBefore('\n')).trim())).trim()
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
    private val legacyCourseExtent get()=NexusGenesisWriting.STEPS/7
    private fun pair(row:JSONObject)=p.digest(JSONObject().put("first",row.getString("first")).put("second",row.getString("second")))
    private fun insert(db:SQLiteDatabase,account:String,batchStart:Long,row:JSONObject){
        validateRow(row)
        val src=row.getJSONObject("source")
        // A changed projection or overlapping target from a historical
        // bank isn't another source exercise. Keep the existing custody.
        if(db.rawQuery("""SELECT 1 FROM transitions WHERE account=? AND sha=? AND
            (projection!=? OR (target_start<? AND target_end>?)) LIMIT 1""",arrayOf(account,
            src.getString("originalSha256"),src.getString("projectionSha256"),src.getLong("targetEnd").toString(),
            src.getLong("targetStart").toString())).use{it.moveToFirst()})return
        db.execSQL("""INSERT OR IGNORE INTO transitions(account,sha,projection,batch_start,target_start,target_end,family,information,pair,body)
            VALUES(?,?,?,?,?,?,?,?,?,?)""",arrayOf(account,src.getString("originalSha256"),src.getString("projectionSha256"),batchStart,
                src.getLong("targetStart"),src.getLong("targetEnd"),NexusWritingNarrativeLesson.family(row),
                NexusWritingNarrativeLesson.information(row),pair(row),p.canonical(row)))
    }
    fun record(c:Context,account:String,sha:String,projection:String,windows:List<NexusWritingLibrarySamples.Window>){
        val choices=windows.mapNotNull{observe(it,sha,projection)}
        if(choices.isEmpty())return
        Database(c).use{helper->val db=helper.writableDatabase;db.beginTransaction()
            try{
                val batch=windows.first().offset
                val recorded=db.rawQuery("SELECT 1 FROM transitions WHERE account=? AND sha=? AND projection=? AND batch_start=?",
                    arrayOf(account,sha,projection,batch.toString())).use{it.moveToFirst()}
                if(!recorded){
                    // Select a previously underrepresented literal transition
                    // from every raw batch. All language windows already
                    // learned; only this smaller full-role queue is retained.
                    val scored=choices.mapNotNull{row->
                        if(db.rawQuery("SELECT 1 FROM transitions WHERE account=? AND pair=?",arrayOf(account,pair(row))).use{it.moveToFirst()})
                            return@mapNotNull null
                        val family=NexusWritingNarrativeLesson.family(row)
                        val seen=db.rawQuery("SELECT total FROM transition_families WHERE account=? AND family=?",arrayOf(account,family))
                            .use{r->if(r.moveToFirst())r.getLong(0)else 0L}
                        Triple(row,seen,NexusWritingNarrativeLesson.information(row))
                    }
                    val selected=scored.minWithOrNull(compareBy<Triple<JSONObject,Long,Int>>{it.second}
                        .thenByDescending{it.third}.thenBy{it.first.getJSONObject("source").getLong("targetStart")})?.first
                    // Do not fill the phone merely to queue redundant
                    // extractive lessons while an incumbent awaits review.
                    // Actual source language remains acquired regardless.
                    if(selected!=null&&NexusPhoneBudget.spendable(c.noBackupFilesDir)>p.utf8(p.canonical(selected)).size.toLong()*16)
                        insert(db,account,batch,selected)
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** The old single-region bank remains intact, including old completed
     * courses. Reuse its exact already authenticated examples at most once
     * for the new, distinct role objective, without fetching the work. */
    private fun migrate(c:Context,account:String){
        Database(c).use{helper->val db=helper.writableDatabase;db.beginTransaction()
            try{
                val old=db.rawQuery("""SELECT e.sha,e.body FROM examples e WHERE e.account=?
                    AND NOT EXISTS(SELECT 1 FROM legacy_transitions m WHERE m.account=e.account AND m.sha=e.sha)
                    ORDER BY e.sha LIMIT ?""",arrayOf(account,legacyCourseExtent.toString())).use{r->
                    buildList{while(r.moveToNext())add(r.getString(0) to JSONObject(r.getString(1)))}
                }
                for((sha,row) in old){
                    insert(db,account,row.getJSONObject("source").getLong("targetStart"),row)
                    db.execSQL("INSERT OR IGNORE INTO legacy_transitions VALUES(?,?)",arrayOf(account,sha))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** Work-balanced selection, then other nonoverlapping exact regions
     * if there are fewer works than the actual native course can hold.
     * Each source gets at most one row in the first round, never claiming
     * same-work regions are independent held-out books. */
    private fun rows(c:Context,account:String):List<JSONObject>{
        return Database(c).use{helper->val db=helper.readableDatabase
            val result=ArrayList<JSONObject>()
            val selectedWorks=linkedSetOf<String>();val selectedPairs=linkedSetOf<String>()
            var largest=256;val retainedBytes=LongArray(4)
            val sourceBudget=NexusWritingIntake.sourceAllowance().toLong()
            val rt=Runtime.getRuntime();val working=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory())
            val request=NexusJournalWire.request.toLong()
            if(!NexusWritingIntake.courseFits(3,256,working,request))return@use emptyList()
            fun accept(row:JSONObject):Boolean{
                val source=row.getJSONObject("source")
                val earlier=if(result.isEmpty())null else NexusWritingNarrativeLesson.earlierScene(result+row,result.size)
                // Third withheld literal can be any exact target window in this
                // course. Reserve its genuine source-window maximum while
                // selecting, never use these budget placeholders for training.
                val plannedThird="x".repeat(NexusWritingLibrarySamples.TARGET-2)
                val generated=List(4){role->(0..2).flatMap{label->
                    val withThird=NexusWritingNarrativeLesson.contrastRoleRows(row,earlier,plannedThird,result.size,label)[role]
                    val without=NexusWritingNarrativeLesson.contrastRoleRows(row,earlier,null,result.size,label)[role]
                    if(withThird.sumOf{p.utf8(it).size.toLong()}>=without.sumOf{p.utf8(it).size.toLong()})withThird else without}}

                val extent=NexusWritingIntake.extentForByteCount(generated.maxOf{fields->fields.maxOf{p.utf8(it).size}})
                val next=maxOf(largest,extent)
                val combined=LongArray(4){i->Math.addExact(retainedBytes[i],generated[i].sumOf{p.utf8(it).size.toLong()+1})}
                if(combined.any{it>sourceBudget}||!NexusWritingIntake.courseFits(Math.multiplyExact(result.size+1,3),next,working,request))return false
                combined.copyInto(retainedBytes)
                largest=next;selectedWorks.add(source.getString("originalSha256"));selectedPairs.add(pair(row));result.add(row)
                return true
            }
            // Prioritize a genuinely separated earlier/later source region;
            // the current admitted page can hold as many complete records
            // as the actual request and working-set permit. Remaining
            // observations are never consumed by selecting this page.
            val early=db.rawQuery("SELECT body FROM transitions WHERE account=? AND used=0 AND body IS NOT NULL ORDER BY target_start,sha LIMIT 1",arrayOf(account))
                .use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}
            if(early!=null&&accept(early)){
                val src=early.getJSONObject("source")
                val later=db.rawQuery("""SELECT body FROM transitions WHERE account=? AND used=0 AND body IS NOT NULL AND sha=? AND projection=?
                    AND target_start>? ORDER BY target_start DESC LIMIT 1""",arrayOf(account,src.getString("originalSha256"),
                    src.getString("projectionSha256"),src.getLong("targetEnd").toString())).use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}
                if(later!=null&&NexusWritingNarrativeLesson.earlierScene(listOf(early,later),1)!=null)accept(later)
            }
            var full=false
            for(distinct in listOf(true,false)){
                db.rawQuery("SELECT body FROM transitions WHERE account=? AND used=0 AND body IS NOT NULL ORDER BY target_start,sha,pair",arrayOf(account)).use{r->
                    while(r.moveToNext()){
                        val row=JSONObject(r.getString(0));if(pair(row) in selectedPairs)continue
                        if(distinct&&row.getJSONObject("source").getString("originalSha256") in selectedWorks)continue
                        if(!accept(row)&&result.isNotEmpty()){full=true;break}
                    }
                }
                if(full||!NexusWritingIntake.courseFits(Math.multiplyExact(result.size+1,3),largest,working,request))break
            }
            result
        }
    }
    private fun readyCourse(c:Context,account:String)=Database(c).use{helper->helper.readableDatabase.rawQuery(
        "SELECT 1 FROM transitions WHERE account=? AND used=0 LIMIT 1 OFFSET ?",arrayOf(account,(legacyCourseExtent-1).toString())).use{it.moveToFirst()}}
    private fun reviewerPending(c:Context):Boolean{
        val acquired=NexusIntegratedExecutables.acquisition(c,"E07")
        val incumbent=NexusIntegratedExecutables.operationalJournal(c,"E07")
        return NexusIntegratedExecutables.candidates(c,"E07").isNotEmpty()||acquired!=null&&
            incumbent?.optString("checkpointSha256")!=acquired.optString("checkpointSha256")
    }
    internal fun ready(c:Context,account:String):Boolean{
        val file=state(c,account).baseFile
        if(file.isFile||File(file.path+".bak").isFile)return true
        return NexusArtworkPartitions.writingHead(c,account)!=null&&readyCourse(c,account)&&!reviewerPending(c)
    }
    private fun state(c:Context,account:String):AtomicFile{
        require(p.uuid.matches(account))
        val dir=File(c.noBackupFilesDir,"nexus-library-writing-teacher").canonicalFile
        require(dir.isDirectory||dir.mkdirs())
        return AtomicFile(File(dir,"$account.signed"))
    }
    internal fun verify(proof:JSONObject):List<String>{
        val schema=proof.getString("schema")
        require(!proof.has("lexicalContextStudy")||proof.getString("lexicalContextStudy")=="source-directional-context/1")
        require((schema==SCHEMA||NexusWritingNarrativeLesson.masked(schema))&&p.uuid.matches(proof.getString("account"))&&
            p.sha.matches(proof.getString("approval"))&&p.sha.matches(proof.getJSONObject("foundation").getString("checkpointSha256")))
        val raw=proof.getJSONArray("rows");val rows=(0 until raw.length()).map(raw::getJSONObject)
        val expanded=NexusWritingNarrativeLesson.expanded(schema)
        require(rows.isNotEmpty()&&(expanded||rows.size<=legacyCourseExtent))
        if(schema==SCHEMA){
            require(rows.map{it.getJSONObject("source").getString("originalSha256")}.distinct().size==rows.size)
            return documents(rows)
        }
        rows.forEach{row->
            validateRow(row)
            require(p.utf8(row.getString("prefix")).size<=NexusWritingLibrarySamples.PREFIX-2&&
                p.utf8(row.getString("target")).size<=NexusWritingLibrarySamples.TARGET-2&&
                (expanded||p.utf8(row.getString("first")).size<=58&&p.utf8(row.getString("second")).size<=58))
        }
        require(rows.map(::pair).distinct().size==rows.size)
        val byRoot=rows.map{it.getJSONObject("source")}.groupBy{it.getString("originalSha256")}
        for(region in byRoot.values){
            require(region.map{it.getString("projectionSha256")}.distinct().size==1)
            require(region.sortedBy{it.getLong("targetStart")}.zipWithNext().all{(a,z)->a.getLong("targetEnd")<=z.getLong("targetStart")})
        }
        val cross=NexusWritingNarrativeLesson.crossScene(schema)
        require(!cross||rows.indices.any{NexusWritingNarrativeLesson.earlierScene(rows,it)!=null})
        return NexusWritingNarrativeLesson.documents(rows,cross,expanded,NexusWritingNarrativeLesson.contrasted(schema),NexusWritingNarrativeLesson.asserted(schema))
    }
    internal fun requireLive(c:Context,proof:JSONObject,signal:CancellationSignal){
        signal.throwIfCanceled();verify(proof)
        val account=proof.getString("account")
        val consent=checkNotNull(NexusArtworkTrainingSetup.writingConsent(c,account))
        require(p.digest(consent)==proof.getString("approval"))
        val current=NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
        require(current?.account==account){"The approved Writing Library changed."}
        val originals=proof.getJSONArray("rows").let{a->(0 until a.length()).map{a.getJSONObject(it).getJSONObject("source").getString("originalSha256")}.toSet()}
        NexusVisualLessonVault.enforceBoundaries(c,originals,emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,originals,emptySet(),signal)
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
            if(reviewerPending(c))
                return NexusWritingTraining.Status("The learned Writer is awaiting independent review.",review=true)
            val foundation=NexusArtworkPartitions.writingHead(c,account)
                ?:return NexusWritingTraining.Status("Waiting for the acquired Library language foundation.")
            val consent=checkNotNull(NexusArtworkTrainingSetup.writingConsent(c,account))
            // The signed native course has seven roles. Its page length
            // follows actual teaching extents and available request space.
            var rows=rows(c,account)
            if(rows.size<legacyCourseExtent){
                migrate(c,account);rows=rows(c,account)
            }
            if(rows.isEmpty()){
                val recovered=try{NexusCreatorTraining.retainedWritingTeacher(c,foundation,signal)}catch(stop:android.os.OperationCanceledException){throw stop}catch(_:Exception){null}
                recovered?.let{record(c,account,it.first,it.second,it.third)}
                rows=rows(c,account)
            }
            if(rows.isEmpty())return NexusWritingTraining.Status("Library language and available derived Writing exercises are current. Professional qualification remains independent.")
            val cross=rows.indices.any{NexusWritingNarrativeLesson.earlierScene(rows,it)!=null}
            val assertions=NexusWritingAssertionLesson.groups(rows,cross).isNotEmpty()
            val schema=if(assertions){if(cross)NexusWritingNarrativeLesson.ASSERTION_SCENE else NexusWritingNarrativeLesson.ASSERTION_SCHEMA}
                else if(cross)NexusWritingNarrativeLesson.CONTRAST_SCENE else NexusWritingNarrativeLesson.CONTRAST_SCHEMA
            val proof=JSONObject().put("schema",schema).put("account",account).put("approval",p.digest(consent))
                .put("foundation",foundation).put("rows",JSONArray(rows))
                // New signed source courses may retain an independently
                // inspectable learned lexical research representation. Old
                // frozen proofs do not acquire this field during recovery.
                .put("lexicalContextStudy","source-directional-context/1")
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
                try{for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i)
                    if(proof.getString("schema")==SCHEMA)
                        db.execSQL("UPDATE examples SET used=1 WHERE account=? AND sha=?",arrayOf(account,row.getJSONObject("source").getString("originalSha256")))
                    else db.execSQL("UPDATE transitions SET used=1,body=NULL WHERE account=? AND pair=?",arrayOf(account,pair(row)))
                }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            file.delete()
            return NexusWritingTraining.Status("Full-role Writer acquisition retained from verified Library evidence; independent review remains.",review=true)
        }
        return NexusWritingTraining.Status("Continuing native full-role Writing acquisition from retained Library evidence.",pending=true,progressed=true)
    }
}
