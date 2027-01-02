package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Explicitly selected local audio, not the historical sixteen-original
 * private component screen. Original identities and roles are enrolled once
 * in a paged local roster. Each exact original gets its own resumable native
 * acoustic component curriculum and inherits only a validated prior head.
 * Raw audio does not establish a transcript, singer, or full Voice edition. */
internal object NexusLocalVoiceCurriculum {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.e06-local-acoustic-course/1"
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-local-voice-courses.db",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE course(id TEXT PRIMARY KEY, phase TEXT NOT NULL, created INTEGER NOT NULL, scope TEXT, message TEXT NOT NULL)")
            db.execSQL("CREATE TABLE original(course TEXT NOT NULL, ordinal INTEGER NOT NULL, uri TEXT NOT NULL, sha TEXT, bytes INTEGER, stamp TEXT, role TEXT, state TEXT NOT NULL, tier TEXT, job TEXT, binding TEXT, maximum INTEGER, parent TEXT, terminal TEXT, comparison TEXT, PRIMARY KEY(course,ordinal), UNIQUE(course,uri))")
            db.execSQL("CREATE INDEX original_cursor ON original(course,state,ordinal)")
            db.execSQL("CREATE INDEX original_digest ON original(course,sha)")
            db.execSQL("CREATE TABLE role(sha TEXT PRIMARY KEY, role TEXT NOT NULL, attempted INTEGER NOT NULL DEFAULT 0, held_checks INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE head(tier TEXT PRIMARY KEY, pin TEXT NOT NULL, comparison TEXT NOT NULL)")
            evaluations(db)
        }
        private fun evaluations(db:SQLiteDatabase){db.execSQL("CREATE TABLE IF NOT EXISTS held_evaluation(course TEXT NOT NULL, ordinal INTEGER NOT NULL, checkpoint TEXT NOT NULL, root TEXT NOT NULL, comparison TEXT NOT NULL, PRIMARY KEY(course,ordinal,root))")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2);db.execSQL("ALTER TABLE role ADD COLUMN held_checks INTEGER NOT NULL DEFAULT 0");evaluations(db)
            // Recover only actual prior independent native evaluation
            // receipts. Missing/unqualified old rows remain unknown.
            db.rawQuery("SELECT terminal,comparison FROM original WHERE state IN ('accepted','rejected') AND terminal IS NOT NULL AND comparison IS NOT NULL",null).use{r->
                while(r.moveToNext()){
                    val original=runCatching{JSONObject(r.getString(0))}.getOrNull()?:continue
                    val comparison=runCatching{JSONObject(r.getString(1))}.getOrNull()?:continue
                    val root=comparison.optString("heldOriginal");val after=comparison.optJSONObject("after")?:continue
                    if(p.sha.matches(root)&&p.sha.matches(after.optString("holdoutSha256"))&&p.sha.matches(original.optString("checkpointSha256"))&&
                        after.optString("checkpointSha256")==original.optString("checkpointSha256")&&after.optBoolean("heldoutConsumedByOptimizer",true)==false)
                        db.execSQL("UPDATE role SET held_checks=held_checks+1 WHERE sha=? AND role='held'",arrayOf(root))
                }
            }
        }
    }
    private fun <T> db(c:Context,block:(SQLiteDatabase)->T)=Store(c).use{block(it.writableDatabase)}
    private fun <T> transaction(db:SQLiteDatabase,block:()->T):T{db.beginTransaction();try{return block().also{db.setTransactionSuccessful()}}finally{db.endTransaction()}}
    private fun uuid(binding:String):String{val raw=ByteArray(16){binding.substring(it*2,it*2+2).toInt(16).toByte()};raw[6]=((raw[6].toInt() and 15) or 64).toByte();raw[8]=((raw[8].toInt() and 63) or 128).toByte();return java.nio.ByteBuffer.wrap(raw).run{UUID(long,long).toString()}}
    private data class Original(val ordinal:Long,val uri:Uri,val sha:String?,val bytes:Long?,val stamp:String?,val state:String,val tier:String?,val job:String?,val binding:String?,val maximum:Long?,val parent:JSONObject?){
        fun pin()=JSONObject().put("ordinal",ordinal).put("uri",uri.toString()).put("sha256",checkNotNull(sha)).put("bytes",checkNotNull(bytes)).put("stamp",checkNotNull(stamp))
    }
    private fun next(db:SQLiteDatabase,id:String,state:String,after:Long=-1):Original?=db.rawQuery("SELECT ordinal,uri,sha,bytes,stamp,state,tier,job,binding,maximum,parent FROM original WHERE course=? AND state=? AND ordinal>? ORDER BY ordinal LIMIT 1",arrayOf(id,state,after.toString())).use{r->
        if(!r.moveToFirst())null else Original(r.getLong(0),Uri.parse(r.getString(1)),r.getString(2),if(r.isNull(3))null else r.getLong(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8),if(r.isNull(9))null else r.getLong(9),r.getString(10)?.let(::JSONObject))}
    private fun course(db:SQLiteDatabase,id:String)=db.rawQuery("SELECT phase,scope,message FROM course WHERE id=?",arrayOf(id)).use{r->if(!r.moveToFirst())null else Triple(r.getString(0),r.getString(1),r.getString(2))}
    private fun status(db:SQLiteDatabase,id:String,phase:String,message:String){db.execSQL("UPDATE course SET phase=?,message=? WHERE id=?",arrayOf(phase,message,id))}
    fun current(c:Context,id:String)=db(c){course(it,id)?.first in setOf("pinning","training")}
    fun latest(c:Context):String?=db(c){it.rawQuery("SELECT id FROM course ORDER BY created DESC,rowid DESC LIMIT 1",null).use{r->if(r.moveToFirst())r.getString(0)else null}}
    fun status(c:Context,id:String):NexusVoiceTraining.Status?=db(c){course(it,id)?.let{row->NexusVoiceTraining.Status(row.third,row.first in setOf("pinning","training"),row.first in setOf("blocked","complete-with-unresolved"))}}
    fun progress(c:Context,id:String,message:String){db(c){val phase=course(it,id)?.first;if(phase in setOf("pinning","training"))status(it,id,checkNotNull(phase),message)}}
    fun blocked(c:Context,id:String,message:String){db(c){if(course(it,id)?.first in setOf("pinning","training"))status(it,id,"blocked",message)}}
    private fun local(c:Context,uri:Uri):Boolean=if(NexusVoiceLibrarySource.library(c,uri))runCatching{
        val row=NexusLibraryProvider.selectedOriginal(c,uri);row.sourceKind!="cloud-verified"&&NexusRegistry(c).localPresent(row)&&NexusLibraryProvider.uriForItem(c,row)==uri
    }.getOrDefault(false) else NexusCreatorWriting.local(c,uri)
    private fun permitted(c:Context,uri:Uri)=local(c,uri)&&NexusRetainedRead.has(c,uri)
    /** A new explicit picker action grants the course's exact roster. Do
     * not silently inherit or enlarge an old reviewed private scope. */
    fun start(c:Context,selected:List<Uri>,signal:CancellationSignal):String{
        val originals=selected.distinct();require(originals.size>=2){"Choose at least two distinct original audio files so one can remain independent."}
        for(uri in originals){signal.throwIfCanceled();require(local(c,uri)){"Choose actual local audio originals."};NexusRetainedRead.retain(c,uri);require(permitted(c,uri))}
        return db(c){db->transaction(db){
            require(!db.rawQuery("SELECT 1 FROM course WHERE phase IN ('pinning','training') LIMIT 1",null).use{it.moveToFirst()}){"A local Voice course is already running."}
            val id=UUID.randomUUID().toString();db.execSQL("INSERT INTO course(id,phase,created,message) VALUES(?,?,?,?)",arrayOf(id,"pinning",System.currentTimeMillis(),"Verifying selected exact local originals…"))
            for((i,uri)in originals.withIndex()){signal.throwIfCanceled();db.execSQL("INSERT INTO original(course,ordinal,uri,state) VALUES(?,?,?,'pending')",arrayOf(id,i.toLong(),uri.toString()))};id
        }}
    }
    private fun stamp(fd:ParcelFileDescriptor):String{
        val s=Os.fstat(fd.fileDescriptor);require(OsConstants.S_ISREG(s.st_mode)&&s.st_size>0){"The selected local file has no stable regular original."}
        return p.digest(listOf(s.st_dev,s.st_ino,s.st_size,s.st_mtim.tv_sec,s.st_mtim.tv_nsec,s.st_ctim.tv_sec,s.st_ctim.tv_nsec).joinToString(":"))
    }
    private class OriginalUnavailable(message:String,cause:Throwable?=null):IllegalStateException(message,cause)
    private data class Bytes(val sha:String,val bytes:Long,val stamp:String)
    private fun read(c:Context,source:Original,signal:CancellationSignal,live:()->Unit,file:File?=null):Bytes{
        live();try{return readExact(c,source,signal,live,file)}catch(e:android.os.OperationCanceledException){throw e}catch(e:Exception){signal.throwIfCanceled();if(e is NexusCreatorSpans.StorageUnavailable||NexusSelfTraining.temporaryFailure(e))throw e;throw OriginalUnavailable("The selected local original is unavailable or changed: ${e.message.orEmpty()}",e)}
    }
    private fun readExact(c:Context,source:Original,signal:CancellationSignal,live:()->Unit,file:File?=null):Bytes{
        live();require(permitted(c,source.uri));val fd=checkNotNull(c.contentResolver.openFileDescriptor(source.uri,"r",signal))
        ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            val first=stamp(fd);val length=Os.fstat(fd.fileDescriptor).st_size
            source.stamp?.let{require(first==it&&length==source.bytes){"An enrolled exact local audio original changed."}}
            if(file!=null&&length>NexusPhoneBudget.spendable(c.cacheDir))throw NexusCreatorSpans.StorageUnavailable()
            val digest=MessageDigest.getInstance("SHA-256");var size=0L;val block=ByteArray(131072)
            val out=file?.outputStream();try{while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;require(n>0&&n<=length-size);digest.update(block,0,n);out?.write(block,0,n);size+=n};out?.fd?.sync()}finally{out?.close()}
            val sha=p.hex(digest.digest());require(size==length&&stamp(fd)==first&&source.sha?.let{it==sha}!=false&&permitted(c,source.uri)){"The exact local audio source changed while reading."}
            live();return Bytes(sha,size,first)
        }
    }
    private fun recheck(c:Context,row:Original,signal:CancellationSignal){signal.throwIfCanceled();try{require(permitted(c,row.uri));checkNotNull(c.contentResolver.openFileDescriptor(row.uri,"r",signal)).use{require(stamp(it)==row.stamp&&Os.fstat(it.fileDescriptor).st_size==row.bytes)}}catch(e:android.os.OperationCanceledException){throw e}catch(e:Exception){signal.throwIfCanceled();throw OriginalUnavailable("An enrolled exact local original changed or cannot be reopened; previous learning remains retained.",e)}}
    private fun partition(c:Context,id:String,signal:CancellationSignal):NexusVoiceTraining.Status=db(c){db->transaction(db){
        require(course(db,id)?.first=="pinning"&&next(db,id,"pending")==null)
        // Existing local heldout roots never become construction; a used or
        // previously attempted source is not trained again merely by reselecting it.
        db.execSQL("UPDATE original SET state='duplicate' WHERE course=? AND state='pinned' AND EXISTS(SELECT 1 FROM role r WHERE r.sha=original.sha AND r.role='train' AND r.attempted=1)",arrayOf(id))
        db.execSQL("UPDATE original SET role='held',state='held' WHERE course=? AND state='pinned' AND EXISTS(SELECT 1 FROM role WHERE role.sha=original.sha AND role.role='held')",arrayOf(id))
        val held=db.rawQuery("SELECT COUNT(*) FROM original WHERE course=? AND state='held'",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        val count=db.rawQuery("SELECT COUNT(*) FROM original WHERE course=? AND state='pinned'",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        val wanted=maxOf(1L,count/5+if(count%5==0L)0L else 1L)-held
        if(wanted>0&&count>wanted){var admitted=0L;while(admitted<wanted){signal.throwIfCanceled();val heldRoot=db.rawQuery("SELECT ordinal,sha FROM original WHERE course=? AND state='pinned' AND NOT EXISTS(SELECT 1 FROM role WHERE role.sha=original.sha) ORDER BY sha LIMIT 1",arrayOf(id)).use{r->if(r.moveToFirst())r.getLong(0) to r.getString(1) else null}?:break
            db.execSQL("INSERT INTO role(sha,role) VALUES(?,'held')",arrayOf(heldRoot.second));db.execSQL("UPDATE original SET role='held',state='held' WHERE course=? AND ordinal=?",arrayOf(id,heldRoot.first));admitted++}}
        if(next(db,id,"held")==null||next(db,id,"pinned")==null){status(db,id,"blocked","No independent local training/heldout split remains. Choose unfamiliar exact audio originals.");return@transaction NexusVoiceTraining.Status("No independent local training/heldout split remains.",review=true)}
        db.execSQL("INSERT OR IGNORE INTO role(sha,role) SELECT sha,'train' FROM original WHERE course=? AND state='pinned'",arrayOf(id))
        db.execSQL("UPDATE original SET role='train',state='ready' WHERE course=? AND state='pinned'",arrayOf(id))
        val digest=MessageDigest.getInstance("SHA-256");db.rawQuery("SELECT ordinal,sha,bytes,stamp,role FROM original WHERE course=? AND role IS NOT NULL ORDER BY ordinal",arrayOf(id)).use{r->while(r.moveToNext()){signal.throwIfCanceled();digest.update(p.utf8(p.canonical(JSONArray(listOf(r.getLong(0),r.getString(1),r.getLong(2),r.getString(3),r.getString(4))))))}}
        val scope=p.hex(digest.digest());db.execSQL("UPDATE course SET phase='training',scope=?,message=? WHERE id=?",arrayOf(scope,"Exact independent local audio roles enrolled.",id))
        NexusVoiceTraining.Status("Exact independent local audio roles enrolled; continuing native acoustic acquisition…",pending=true)
    }}
    private fun head(db:SQLiteDatabase,tier:String)=db.rawQuery("SELECT pin FROM head WHERE tier=?",arrayOf(tier)).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}
    fun latestParent(c:Context,studio:Boolean,signal:CancellationSignal):NexusVoiceIntake.Parent?{
        val pin=db(c){head(it,if(studio)"studio" else "compact")}?:return null
        val parent=NexusVoiceIntake.Parent.read(pin)
        NexusCreatorDrafts(c,parent.job).exclusive{val actual=NexusCreatorTraining.acousticTerminal(c,parent.job,signal);require(actual.getString("requestSha256")==parent.request&&actual.getString("checkpointSha256")==parent.checkpoint)}
        return parent
    }
    private fun prepare(c:Context,id:String,original:Original,signal:CancellationSignal):Original{
        val tier=original.tier?:"studio"
        val template=if(tier=="studio")NexusVoiceLibraryFoundation.template(c)else null
        val parent=db(c){head(it,tier)}
        val scope=db(c){checkNotNull(course(it,id)?.second)}
        val binding=p.digest(JSONObject().put("schema",SCHEMA).put("course",id).put("scope",scope).put("source",original.pin()).put("tier",tier).put("parent",parent))
        val job=uuid(binding);val inherited=NexusCreatorTraining.componentParentCapacityForJob(c,job,"E06",parent,signal)
        val maximum=NexusCreatorSpans.successorMaximum(c.noBackupFilesDir.canonicalFile,job,NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir),inherited,signal)
        // Parent reuse reduces retained live bytes, not the cumulative
        // per-slice native output meter. Check the actual new signed grant.
        if(template!=null&&maximum<NexusVoiceLibraryFoundation.minimumStorage(template))throw NexusCreatorSpans.StorageUnavailable()
        return db(c){db->transaction(db){
            db.execSQL("UPDATE original SET state='working',tier=?,job=?,binding=?,maximum=?,parent=? WHERE course=? AND ordinal=? AND state='ready'",arrayOf(tier,job,binding,maximum,parent?.toString(),id,original.ordinal));checkNotNull(next(db,id,"working"))
        }}
    }
    private fun capture(c:Context,row:Original,course:NexusCreatorCurriculum,signal:CancellationSignal,live:()->Unit,own:Boolean){
        val file=File.createTempFile("e06-selected-local-",".part",c.cacheDir)
        try{val actual=read(c,row,signal,live,file);course.add(actual.sha){count,emit->
            try{NexusVoiceAcousticInput.captureFile(c,file,actual.sha,actual.bytes,course,count,signal,{live();recheck(c,row,signal)},emit,observeIdentity=own)}
            catch(e:NexusVoiceAcousticInput.ShortOriginal){throw e}catch(e:OriginalUnavailable){throw e}catch(e:android.os.OperationCanceledException){throw e}
            catch(e:Exception){signal.throwIfCanceled();if(NexusSelfTraining.temporaryFailure(e)||e is NexusCreatorSpans.StorageUnavailable)throw e
                throw OriginalUnavailable("The actual local recording cannot be decoded into this acoustic input: ${e.message.orEmpty()}",e)}
        }}finally{file.delete()}
    }
    private fun holdout(c:Context,id:String,row:Original,template:JSONObject?,signal:CancellationSignal,live:()->Unit):JSONObject?{
        // Bounded retained sealed observation (two actual windows, not the
        // original recording) can serve successive candidates in the exact
        // course. It never becomes construction evidence. Current source
        // permission and stable exact stat must still match on each reuse.
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-local-voice-holdouts").also{if(!it.exists())require(it.mkdir());require(it.isDirectory&&it.canonicalFile==it.absoluteFile)}
        // Least-evaluated global held identity first, with stable ordinal
        // ties. Each measured root is charged transactionally after its
        // exact candidate comparison. Resume never selects it twice.
        var cursorCount=-1L;var cursorOrdinal=-1L
        while(true){
            val selected=db(c){db->db.rawQuery("SELECT o.ordinal,o.uri,o.sha,o.bytes,o.stamp,o.state,o.tier,o.job,o.binding,o.maximum,o.parent,r.held_checks FROM original o JOIN role r ON r.sha=o.sha WHERE o.course=? AND o.state='held' AND (r.held_checks>? OR (r.held_checks=? AND o.ordinal>?)) AND NOT EXISTS(SELECT 1 FROM held_evaluation e WHERE e.course=o.course AND e.ordinal=? AND e.root=o.sha) ORDER BY r.held_checks,o.ordinal LIMIT 1",arrayOf(id,cursorCount.toString(),cursorCount.toString(),cursorOrdinal.toString(),row.ordinal.toString())).use{r->
                if(!r.moveToFirst())null else Original(r.getLong(0),Uri.parse(r.getString(1)),r.getString(2),r.getLong(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8),if(r.isNull(9))null else r.getLong(9),r.getString(10)?.let(::JSONObject)) to r.getLong(11)
            }}?:return null
            val held=selected.first;cursorCount=selected.second;cursorOrdinal=held.ordinal
            live();try{recheck(c,held,signal)}catch(_:OriginalUnavailable){continue}
            val key=p.digest(JSONObject().put("course",id).put("held",held.pin()).put("tier",row.tier));val saved=AtomicFile(File(dir,"$key.signed"))
            val previous=NexusPhoneReview.load(saved)
            if(previous!=null){require(previous.getString("key")==key&&p.canonical(previous.getJSONObject("source"))==p.canonical(held.pin()));if(previous.optBoolean("short"))continue
                return previous.getJSONObject("holdout").apply{if(template!=null&&row.parent!=null)put("comparisonMode","retained-model-only/1")else remove("comparisonMode")}}
            val course=NexusCreatorCurriculum(uuid(key),"E06",key,1,template,diverseAcoustic=template!=null)
            try{capture(c,held,course,signal,live,false)}catch(_:OriginalUnavailable){continue}catch(short:NexusVoiceAcousticInput.ShortOriginal){
                NexusPhoneReview.save(saved,JSONObject().put("key",key).put("source",held.pin()).put("short",true).put("actualFrames",short.frames).put("requiredFrames",short.required));continue}
            val request=course.request();val authority=request.getJSONObject("authority").put("partition","sealed").put("learningAllowed",false).put("sealedTruth",true)
            val all=request.getJSONArray("samples");val samples=JSONArray(listOf(all.getJSONObject(0),all.getJSONObject(all.length()-1)));request.remove("samples")
            val hold=JSONObject().put("schema","asterion.local-laboratory-holdout/1").put("profile","E06")
                .put("authority",p.copy(authority)).put("samples",samples).put("sourceRequest",request)
            live();recheck(c,held,signal);NexusPhoneReview.save(saved,JSONObject().put("key",key).put("source",held.pin()).put("holdout",hold))
            return hold.apply{if(template!=null&&row.parent!=null)put("comparisonMode","retained-model-only/1")}
        }
    }
    fun advance(c:Context,id:String,signal:CancellationSignal):NexusVoiceTraining.Status{
        fun live(){signal.throwIfCanceled();require(current(c,id)){"The explicitly selected local course is no longer active."}}
        live();val state=db(c){checkNotNull(course(it,id)).first}
        if(state=="pinning"){
            val row=db(c){next(it,id,"pending")}?:return partition(c,id,signal)
            val bytes=try{read(c,row,signal,::live)}catch(error:OriginalUnavailable){
                db(c){it.execSQL("UPDATE original SET state='blocked',comparison=? WHERE course=? AND ordinal=?",arrayOf(error.message,id,row.ordinal))}
                return NexusVoiceTraining.Status("One exact selected original is unavailable; continuing the other roster entries…",pending=true)
            }
            db(c){db->transaction(db){val duplicate=db.rawQuery("SELECT 1 FROM original WHERE course=? AND sha=? LIMIT 1",arrayOf(id,bytes.sha)).use{it.moveToFirst()}
                db.execSQL("UPDATE original SET sha=?,bytes=?,stamp=?,state=? WHERE course=? AND ordinal=? AND state='pending'",arrayOf(bytes.sha,bytes.bytes,bytes.stamp,if(duplicate)"duplicate" else "pinned",id,row.ordinal))}}
            return NexusVoiceTraining.Status("Verified an exact local audio original; retaining roster progress…",pending=true)
        }
        return NexusIntegratedExecutables.learningLease(c,"E06"){NexusPhoneBudget.exclusive(c,signal){
            live();val active=db(c){next(it,id,"working")?:next(it,id,"ready")}
            if(active==null){val counts=db(c){db->db.rawQuery("SELECT state,COUNT(*) FROM original WHERE course=? GROUP BY state",arrayOf(id)).use{r->buildMap<String,Long>{while(r.moveToNext())put(r.getString(0),r.getLong(1))}}}
                val unresolved=(counts["blocked"]?:0)+(counts["unqualified"]?:0)+(counts["short"]?:0)
                val message="Local acoustic course: ${counts["accepted"]?:0} retained improved or independently observed initial checkpoints, ${counts["rejected"]?:0} measured regressions, $unresolved unresolved originals. Full Voice still requires genuine vocal supervision."
                db(c){status(it,id,if(unresolved>0)"complete-with-unresolved" else "complete",message)};return@exclusive NexusVoiceTraining.Status(message,review=unresolved>0)}
            val row=if(active.state=="ready")prepare(c,id,active,signal)else active
            val job=checkNotNull(row.job);val binding=checkNotNull(row.binding);val maximum=checkNotNull(row.maximum);val root=checkNotNull(row.sha)
            val template=if(row.tier=="studio")NexusVoiceLibraryFoundation.template(c)else null
            fun boundary(){live();recheck(c,row,signal);NexusVisualLessonVault.enforceBoundaries(c,setOf(root),emptySet(),signal);NexusCreatorPersonalVault.enforceBoundaries(c,setOf(root),emptySet(),signal)}
            fun enrollment(q:JSONObject){NexusLibraryLearningExecution.checkEnrollment(q,job,"E06",binding,maximum,listOf(root));NexusCreatorTraining.acousticTopology(q)
                val source=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                require((source.optString("voiceCapacityEdition")=="nexus.voice.studio48k.v3")== (template!=null))
                require(p.canonical(source.optJSONObject("componentAcousticParent"))==p.canonical(row.parent))}
            try{NexusCreatorDrafts(c,job).exclusive draft@{
                boundary();val stored=NexusCreatorTraining.committedLibraryComponent(c,job,signal,::enrollment)
                if(stored?.progress?.getBoolean("complete")==true){
                    val terminal=NexusCreatorTraining.acousticTerminal(c,job,signal)
                    val checkpoint=terminal.getString("checkpointSha256")
                    fun observations()=db(c){db->db.rawQuery("SELECT checkpoint,comparison FROM held_evaluation WHERE course=? AND ordinal=? ORDER BY root",arrayOf(id,row.ordinal.toString())).use{r->
                        val list=mutableListOf<JSONObject>();while(r.moveToNext()){require(r.getString(0)==checkpoint){"The exact local acoustic evaluation checkpoint changed."};list.add(JSONObject(r.getString(1)))};list}}
                    val available=db(c){db->db.rawQuery("SELECT COUNT(*) FROM original WHERE course=? AND state='held'",arrayOf(id)).use{r->r.moveToFirst();r.getLong(0)}}
                    // A long roster rotates at least two distinct observed
                    // roots per accepted candidate. One-root selections
                    // explicitly retain their smaller evidence population.
                    val required=minOf(2L,available).toInt()
                    var comparisons=observations()
                    var exhausted=false
                    if(comparisons.size<required&&comparisons.none{!it.getBoolean("improved")}){
                        val hold=holdout(c,id,row,template,signal,::live)
                        if(hold==null)exhausted=true else{
                            val held=hold.getJSONObject("authority").getJSONArray("originals").getString(0);require(held!=root)
                            NexusLessonCustody.enroll(c,signal){NexusVisualLessonVault.enforceBoundaries(c,setOf(root),setOf(held),signal);NexusCreatorPersonalVault.enforceBoundaries(c,setOf(root),setOf(held),signal)}
                            val after=NexusCreatorTraining.evaluateLaboratory(c,job,hold,signal)
                            val before=row.parent?.let{parent->NexusCreatorDrafts(c,parent.getString("job")).exclusive{NexusCreatorTraining.evaluateLaboratory(c,parent.getString("job"),hold,signal)}}
                            require(before==null||before.getString("holdoutSha256")==after.getString("holdoutSha256"))
                            val prior=before?.getJSONArray("after")?:after.getJSONArray("before")
                            var improved=NexusSelfTraining.beneficial(prior,after.getJSONArray("after"))
                            if(template!=null){
                                val old=(before?:after).getJSONObject("objectiveReadback").getJSONObject(if(before==null)"before" else "after")
                                val next=after.getJSONObject("objectiveReadback").getJSONObject("after");val names=old.keys().asSequence().sorted().toList()
                                require(names.size==13&&names.toSet()==next.keys().asSequence().toSet())
                                fun totals(data:JSONObject)=JSONArray(names.map{name->val values=data.getJSONArray(name);(0 until values.length()).map(values::getDouble).also{require(it.all{v->v.isFinite()&&v>=0.0})}.sum()})
                                improved=improved&&NexusSelfTraining.beneficial(totals(old),totals(next))
                            }
                            val result=JSONObject().put("heldOriginal",held).put("before",before).put("after",after).put("improved",improved).put("firstObservedHead",before==null)
                            boundary();db(c){db->transaction(db){
                                db.execSQL("INSERT INTO held_evaluation(course,ordinal,checkpoint,root,comparison) VALUES(?,?,?,?,?)",arrayOf(id,row.ordinal,checkpoint,held,result.toString()))
                                db.execSQL("UPDATE role SET held_checks=held_checks+1 WHERE sha=? AND role='held'",arrayOf(held))
                            }}
                            comparisons=observations()
                            if(comparisons.size<required&&comparisons.all{it.getBoolean("improved")})return@draft NexusVoiceTraining.Status("One independent local heldout comparison retained; evaluating a distinct recording before adopting this checkpoint…",pending=true)
                        }
                    }
                    val measuredRegression=comparisons.any{!it.getBoolean("improved")}
                    val cohortComplete=required>0&&comparisons.size>=required
                    val comparison=JSONObject().put("schema","nexus.e06-local-rotating-held-cohort/1").put("checkpointSha256",checkpoint)
                        .put("requiredDistinctRoots",required).put("availableHeldRoots",available).put("comparisons",JSONArray(comparisons))
                        .put("completeIndependentCohort",cohortComplete).put("compatibleSourcesExhausted",exhausted).put("measuredRegression",measuredRegression)
                        .put("improved",cohortComplete&&!measuredRegression).put("claimsProfessionalVocalQuality",false)
                    boundary();db(c){db->transaction(db){
                        val accepted=comparison.getBoolean("improved")
                        if(accepted){require(p.canonical(head(db,checkNotNull(row.tier)))==p.canonical(row.parent));val pin=NexusVoiceIntake.Parent.read(terminal).wire()
                            db.execSQL("INSERT OR REPLACE INTO head(tier,pin,comparison) VALUES(?,?,?)",arrayOf(row.tier,pin.toString(),comparison.toString()))}
                        db.execSQL("UPDATE original SET state=?,terminal=?,comparison=? WHERE course=? AND ordinal=? AND job=?",arrayOf(if(accepted)"accepted" else if(!measuredRegression)"unqualified" else "rejected",terminal.toString(),comparison.toString(),id,row.ordinal,job))
                        db.execSQL("UPDATE role SET attempted=1 WHERE sha=? AND role='train'",arrayOf(root))
                    }}
                    return@draft NexusVoiceTraining.Status("Exact local acoustic checkpoint retained${if(comparison.getBoolean("improved"))" with independent observation" else "; previous usable head preserved"}. Continuing…",pending=true)
                }
                val request=if(stored==null){
                    val course=NexusCreatorCurriculum(job,"E06",binding,1,template,diverseAcoustic=template!=null)
                    try{capture(c,row,course,signal,::live,true)}catch(short:NexusVoiceAcousticInput.ShortOriginal){
                        boundary();db(c){db->transaction(db){if(template!=null){db.execSQL("UPDATE original SET state='ready',tier='compact',job=NULL,binding=NULL,maximum=NULL,parent=NULL WHERE course=? AND ordinal=?",arrayOf(id,row.ordinal))}
                            else{db.execSQL("UPDATE original SET state='short' WHERE course=? AND ordinal=?",arrayOf(id,row.ordinal));db.execSQL("UPDATE role SET attempted=1 WHERE sha=?",arrayOf(root))}}}
                        return@draft NexusVoiceTraining.Status("Verified short local recording; ${if(template!=null)"using the compatible compact acoustic graph" else "insufficient actual samples for this native graph"}…",pending=true)
                    }
                    course.request().also{q->q.getJSONObject("authority").put("maximumStorageBytes",maximum);row.parent?.let{q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").put("componentAcousticParent",it)};enrollment(q)}
                }else null
                val inherited=NexusCreatorTraining.componentParentCapacityForJob(c,job,"E06",row.parent,signal)
                NexusLessonCustody.enroll(c,signal){boundary();NexusNativeHost.initialize(c)
                    fun reserve()=NexusPhoneBudget.beforeSlice(c,signal,job,maximum,inherited)
                    if(stored==null)NexusCreatorTraining.advanceLibraryComponent(c,checkNotNull(request),signal,::boundary,::reserve){}
                    else NexusCreatorTraining.continueLibraryComponent(c,stored.cursor,signal,::boundary,::reserve,::enrollment){}
                    val latest=checkNotNull(NexusCreatorTraining.committedLibraryComponent(c,job,signal,::enrollment)?.progress)
                    require(latest.getInt("step")== (stored?.cursor?.step?:0)+NexusCreatorCurriculum.CHECKPOINT)
                    NexusVoiceTraining.Status("Local acoustic native checkpoint ${latest.getInt("step")} of ${latest.getInt("steps")} · continuing exact selected originals…",pending=true)
                }
            }}catch(error:OriginalUnavailable){
                db(c){db->transaction(db){db.execSQL("UPDATE original SET state='blocked',comparison=? WHERE course=? AND ordinal=? AND job=?",arrayOf(error.message,id,row.ordinal,job))}}
                NexusVoiceTraining.Status("An exact selected recording is unavailable or invalid; retained checkpoint preserved while the other recordings continue…",pending=true)
            }
        }}
    }
}
