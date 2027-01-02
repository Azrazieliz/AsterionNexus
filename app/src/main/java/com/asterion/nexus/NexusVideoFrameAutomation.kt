package com.asterion.nexus

import com.ailm.android.runtime.NexusAutomationPolicy
import com.ailm.android.runtime.NexusAutomationPolicy.Feature

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean

/** Ordinary authenticated Core video sampling. The selected E08 edition
 * must actually export the separate signed frame observer. Older editions
 * do not consume video originals, and no still-image result is fabricated.
 * An incremental presentation-clock study retains compact uncalibrated
 * evidence per observed frame, never a filing/Junk case. */
internal object NexusVideoFrameAutomation {
    private val p=NexusCorpusProtocol
    // Keep the v1 producer key so already observed anchors can migrate without
    // observing the same exact frame and producer again.
    private const val PRODUCER_KEY_POLICY="three-stratified-presented-frame-ordinals/1"
    private const val POLICY="adaptive-presentation-clock-latent-change/2"
    // Exploration/revisit scheduling heuristics, not confidence or semantic
    // thresholds. A stable interval still gets periodic temporal exploration.
    private const val EXPLORATION_SECONDS=12.0
    private const val CHANGE_SECONDS=0.5
    private const val CHANGE_DISTANCE=0.15
    private const val SLICE_MS=90_000L
    private val JUNK_PROFILES=listOf("silent","audio-visual")
    private const val JUNK_FEATURE_POLICY="observed-motion-ablation/2-known-source-family"
    private fun junkPolicy(roots:String)=JUNK_FEATURE_POLICY+"|"+roots
    data class Slice(val more:Boolean,val retryAt:Long=0)
    private data class Observer(val pin:NexusPrivateReviewSource.Binding,val operation:String,val manifest:String){
        val key get()=p.digest(listOf(pin.namespace,pin.revision,pin.sha,manifest,operation,PRODUCER_KEY_POLICY).joinToString("\u0000"))
    }
    private data class Capability(val pin:NexusPrivateReviewSource.Binding,val manifest:String,val observer:Observer?)
    @Volatile private var capability:Capability?=null
    private data class Edge(val generation:Int,val revision:Long,val path:String,val policy:String,val producer:String)
    private data class Member(val path:String,val id:Long,val bytes:Long,val modified:Long,val md5:String){
        fun json()=JSONObject().put("path",path).put("id",id).put("bytes",bytes).put("modified",modified).put("md5",md5)
        fun uri(account:String)=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,id.toString(),modified,md5)
        fun matches(value:NexusCloudOperations.Remote)=value.fsId==id&&value.path==path&&value.bytes==bytes&&value.md5==md5
        companion object{
            fun from(row:FgTeraboxSearchIndex.HomeMedia)=Member(row.path,row.objectId.toLong(),row.size,row.modified,row.checksum)
            fun from(row:JSONObject)=Member(row.getString("path"),row.getLong("id"),row.getLong("bytes"),row.getLong("modified"),row.getString("md5"))
        }
    }
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_e08_video_frame_automation.sqlite",null,11){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(account TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL,policy TEXT NOT NULL,producer TEXT NOT NULL)")
            db.execSQL("CREATE TABLE work(account TEXT NOT NULL,fs_id INTEGER NOT NULL,member TEXT NOT NULL,source_key TEXT NOT NULL,producer TEXT NOT NULL,state TEXT NOT NULL,retry INTEGER NOT NULL DEFAULT 0,evidence TEXT,PRIMARY KEY(account,fs_id))")
            db.execSQL("CREATE INDEX work_ready ON work(account,producer,state,retry,fs_id)")
            studySchema(db);calibrationSchema(db);physicalSchema(db);junkStudySchema(db);junkSuggestionSchema(db);junkProfileSchema(db);appearanceSchema(db);preferenceSchema(db)
            activitySchema(db)
        }
        /** Normalized exact video receipt keys from the existing member
         * record. No JSON SQL dependency, no original/frame retrieval. */
        private fun activitySchema(db:SQLiteDatabase){
            db.execSQL("ALTER TABLE work ADD COLUMN activity_path TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE work ADD COLUMN activity_bytes INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE work ADD COLUMN activity_modified INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE work ADD COLUMN activity_checksum TEXT NOT NULL DEFAULT ''")
            db.execSQL("""CREATE TABLE activity_dirty(seq INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,
                remote_id INTEGER NOT NULL,UNIQUE(account,remote_id))""")
            db.execSQL("CREATE INDEX video_activity_dirty_scope ON activity_dirty(account,seq)")
            fun mark(a:String)="INSERT INTO activity_dirty(account,remote_id) SELECT $a.account,$a.fs_id WHERE $a.fs_id>0 ON CONFLICT(account,remote_id) DO UPDATE SET seq=excluded.seq;"
            db.execSQL("CREATE TRIGGER video_activity_insert AFTER INSERT ON work BEGIN "+mark("NEW")+" END")
            db.execSQL("CREATE TRIGGER video_activity_update AFTER UPDATE OF state,activity_path,activity_bytes,activity_modified,activity_checksum ON work WHEN OLD.state IS NOT NEW.state OR OLD.activity_path IS NOT NEW.activity_path OR OLD.activity_bytes IS NOT NEW.activity_bytes OR OLD.activity_modified IS NOT NEW.activity_modified OR OLD.activity_checksum IS NOT NEW.activity_checksum BEGIN "+mark("NEW")+" END")
            db.execSQL("CREATE TRIGGER video_activity_delete AFTER DELETE ON work BEGIN "+mark("OLD")+" END")
            var account="";var id=-1L
            while(true){
                val page=db.rawQuery("SELECT account,fs_id,member FROM work WHERE (account>? OR (account=? AND fs_id>?)) ORDER BY account,fs_id LIMIT 128",
                    arrayOf(account,account,id.toString())).use{r->buildList{while(r.moveToNext())add(Triple(r.getString(0),r.getLong(1),r.getString(2)))}}
                if(page.isEmpty())break
                for((scope,objectId,raw)in page){
                    val member=runCatching{Member.from(JSONObject(raw))}.getOrNull()
                    if(member!=null&&member.id==objectId)
                        db.execSQL("UPDATE work SET activity_path=?,activity_bytes=?,activity_modified=?,activity_checksum=? WHERE account=? AND fs_id=?",
                            arrayOf(member.path,member.bytes,com.openlocal.office.core.FgCloudRevision.canonicalMillis(member.modified),member.md5,scope,objectId))
                }
                account=page.last().first;id=page.last().second
            }
        }
        private fun studySchema(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE sample(study TEXT NOT NULL,ordinal INTEGER NOT NULL,pts REAL NOT NULL,evidence TEXT NOT NULL,PRIMARY KEY(study,ordinal))")
            db.execSQL("CREATE TABLE gap(study TEXT NOT NULL,left_ordinal INTEGER NOT NULL,right_ordinal INTEGER NOT NULL,span REAL NOT NULL,priority REAL NOT NULL,PRIMARY KEY(study,left_ordinal))")
            db.execSQL("CREATE INDEX gap_ready ON gap(study,priority DESC,left_ordinal)")
        }
        private fun calibrationSchema(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE temporal_moments(study TEXT PRIMARY KEY,account TEXT NOT NULL,producer TEXT NOT NULL,member TEXT NOT NULL,original_sha TEXT NOT NULL,moments TEXT NOT NULL)")
            db.execSQL("CREATE INDEX temporal_moment_page ON temporal_moments(account,producer,study)")
            db.execSQL("CREATE TABLE temporal_lesson(study TEXT NOT NULL,account TEXT NOT NULL,producer TEXT NOT NULL,member TEXT NOT NULL,middle INTEGER NOT NULL,left_ordinal INTEGER NOT NULL,right_ordinal INTEGER NOT NULL,retry INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(study,middle))")
            db.execSQL("CREATE INDEX temporal_lesson_due ON temporal_lesson(account,producer,retry,study,middle)")
            // Per gap features, not semantic confidence. V2 intervals retain
            // their original priorities and recover features from exact anchors.
            db.execSQL("ALTER TABLE gap ADD COLUMN base_priority REAL")
            db.execSQL("ALTER TABLE gap ADD COLUMN endpoint REAL")
            db.execSQL("ALTER TABLE gap ADD COLUMN duration_feature REAL")
        }
        private fun physicalSchema(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE physical_frame_aggregate(study TEXT PRIMARY KEY,observed INTEGER NOT NULL DEFAULT 0,
                measured INTEGER NOT NULL DEFAULT 0,uniform_frames INTEGER NOT NULL DEFAULT 0,near_black_frames INTEGER NOT NULL DEFAULT 0,
                distinct_rasters INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("CREATE TABLE physical_frame_raster(study TEXT NOT NULL,raster TEXT NOT NULL,PRIMARY KEY(study,raster)) WITHOUT ROWID")
            db.execSQL("""CREATE TABLE video_junk_event(event_id TEXT PRIMARY KEY,account TEXT NOT NULL,source_key TEXT NOT NULL,
                fs_id INTEGER NOT NULL,original_sha TEXT NOT NULL,producer TEXT,study_identity TEXT,
                judgement TEXT NOT NULL,prior_event TEXT,observed_at INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE video_junk_current(account TEXT NOT NULL,source_key TEXT NOT NULL,event_id TEXT NOT NULL,
                PRIMARY KEY(account,source_key)) WITHOUT ROWID""")
        }
        private fun junkStudySchema(db:SQLiteDatabase){
            db.execSQL("CREATE INDEX video_junk_event_account_file ON video_junk_event(account,fs_id,event_id)")
            db.execSQL("CREATE TABLE video_junk_study(account TEXT PRIMARY KEY,epoch INTEGER NOT NULL,producer TEXT,generation INTEGER,policy TEXT,basis TEXT,evaluation TEXT,completed_epoch INTEGER)")
            db.execSQL("INSERT OR IGNORE INTO video_junk_study(account,epoch) SELECT DISTINCT account,1 FROM video_junk_current")
        }
        private fun invalidateJunkStudy(db:SQLiteDatabase,account:String,profile:String?=null){
            for(p in if(profile in JUNK_PROFILES)listOf(checkNotNull(profile))else JUNK_PROFILES){
                db.execSQL("INSERT OR IGNORE INTO video_junk_profile_state(account,profile,epoch) VALUES(?,?,0)",arrayOf(account,p))
                db.execSQL("UPDATE video_junk_profile_state SET epoch=epoch+1,evaluation=NULL,basis=NULL WHERE account=? AND profile=?",arrayOf(account,p))
            }
        }
        private fun profileForEvidence(evidence:JSONObject?):String?{
            val identity=evidence?.optJSONObject("identity")
            val scope=identity?.optJSONObject("trackScope")
            if(scope==null||scope.optInt("videoTracks",-1)!=1||scope.optInt("otherTracks",-1)!=0)return null
            return when(scope.optInt("audioTracks",-1)){0->"silent";1->"audio-visual";else->null}
        }
        private fun invalidateJunkStudyIfLabelled(db:SQLiteDatabase,account:String,fsId:Long,profile:String?=null){
            if(db.rawQuery("SELECT 1 FROM video_junk_event WHERE account=? AND fs_id=? LIMIT 1",arrayOf(account,fsId.toString())).use{it.moveToFirst()})
                invalidateJunkStudy(db,account,profile)
        }
        data class JunkCohort(val member:Member,val sourceKey:String,val event:String,val sha:String,val judgement:String,val summary:JSONObject,val study:String)
        fun junkStudyEpoch(account:String,profile:String,producer:String,generation:Int,policy:String):Long?=readableDatabase.rawQuery(
            "SELECT epoch FROM video_junk_profile_state WHERE account=? AND profile=? AND (completed_epoch IS NULL OR completed_epoch<>epoch OR producer<>? OR generation<>? OR policy<>?)",
            arrayOf(account,profile,producer,generation.toString(),policy)).use{if(it.moveToFirst())it.getLong(0)else null}
        fun junkCohortPage(account:String,producer:String,after:String):List<JunkCohort> = readableDatabase.rawQuery(
            """SELECT w.member,e.source_key,e.event_id,e.original_sha,e.judgement,w.evidence FROM video_junk_current j
                JOIN video_junk_event e ON e.event_id=j.event_id JOIN work w ON w.account=e.account AND w.fs_id=e.fs_id
                WHERE j.account=? AND w.producer=? AND w.state='observed' AND w.evidence IS NOT NULL AND e.judgement IN ('junk','not-junk')
                AND e.source_key>? ORDER BY e.source_key LIMIT 64""",arrayOf(account,producer,after)).use{r->
                buildList{while(r.moveToNext()){
                    val member=Member.from(JSONObject(r.getString(0)))
                    add(JunkCohort(member,r.getString(1),r.getString(2),r.getString(3),r.getString(4),JSONObject(r.getString(5)),studyKey(account,member,producer)))
                }}
            }
        /** Compact, actual sampled temporal evidence. Endpoints across
         * an interval describe only their measured change, never the
         * unobserved interior or a semantic movement. Old interval rows
         * can recover missing features from existing compact exact sample
         * witnesses without media I/O or another native observation. */
        private fun observedMotion(study:String,summary:JSONObject,signal:CancellationSignal):JSONObject?{
            signal.throwIfCanceled()
            val identity=summary.getJSONObject("identity")
            val observed=summary.getLong("observedFrameCount")
            if(observed<2||summary.getLong("intervalCount")!=observed-1)return null
            val db=writableDatabase
            // Recover only omitted prior numerical endpoints. The active
            // adaptive agenda's original priority and policy are unchanged.
            while(true){
                val missing=db.rawQuery("""SELECT left_ordinal,right_ordinal FROM gap WHERE study=? AND endpoint IS NULL
                    ORDER BY left_ordinal LIMIT 64""",arrayOf(study)).use{r->
                    buildList{while(r.moveToNext())add(r.getLong(0) to r.getLong(1))}
                }
                if(missing.isEmpty())break
                db.beginTransaction()
                try{
                    for((a,z) in missing){
                        signal.throwIfCanceled()
                        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Motion evidence paused")
                        val x=sample(db,study,a)?:return null
                        val y=sample(db,study,z)?:return null
                        val wx=x.getJSONObject("frameWitness");val wy=y.getJSONObject("frameWitness")
                        if(listOf(wx,wy).any{it.getString("originalSha256")!=identity.getString("originalSha256")||
                            it.getString("frameClockDigest")!=identity.getString("frameClockDigest")||
                            it.getInt("track")!=identity.getInt("track")})return null
                        db.execSQL("UPDATE gap SET endpoint=? WHERE study=? AND left_ordinal=? AND right_ordinal=? AND endpoint IS NULL",
                            arrayOf(change(x,y),study,a,z))
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            signal.throwIfCanceled()
            val count=identity.getLong("frameCount")
            val first=sample(db,study,0)?:return null
            val last=sample(db,study,count-1)?:return null
            val span=pts(last)-pts(first)
            if(!span.isFinite()||span<=0.0)return null
            return db.rawQuery("""SELECT COUNT(*),COUNT(endpoint),COALESCE(SUM(span),0),
                COALESCE(SUM(span*endpoint/2.0),0),COALESCE(SUM(span*endpoint*endpoint/4.0),0),
                COALESCE(MAX(endpoint/2.0),0),COALESCE(SUM(endpoint/2.0),0),
                COALESCE(MIN(endpoint),0),COALESCE(MAX(endpoint),0),COALESCE(MIN(span),0)
                FROM gap WHERE study=?""",arrayOf(study)).use{r->
                check(r.moveToFirst())
                if(r.getLong(0)!=observed-1||r.getLong(1)!=observed-1||r.getDouble(7)<0.0||
                    r.getDouble(8)>2.0||r.getDouble(9)<=0.0||kotlin.math.abs(r.getDouble(2)-span)>maxOf(1e-6,span*1e-8))return@use null
                val mean=r.getDouble(3)/span
                val rms=kotlin.math.sqrt((r.getDouble(4)/span).coerceAtLeast(0.0))
                val peak=r.getDouble(5)
                val rate=r.getDouble(6)/span
                val values=listOf(mean,rms,peak,rate/(1.0+rate))
                if(values.any{!it.isFinite()||it !in 0.0..1.000000001})return@use null
                JSONObject().put("schema","nexus.e08-observed-temporal-change/1").put("study",study)
                    .put("originalSha256",identity.getString("originalSha256"))
                    .put("frameClockDigest",identity.getString("frameClockDigest")).put("track",identity.getInt("track"))
                    .put("observedFrameCount",observed).put("observedIntervalCount",observed-1)
                    .put("observedSpanSeconds",span).put("weightedMeanChange",mean.coerceIn(0.0,1.0))
                    .put("weightedRmsChange",rms.coerceIn(0.0,1.0)).put("maximumChange",peak.coerceIn(0.0,1.0))
                    .put("boundedObservedChangeRate",values.last().coerceIn(0.0,1.0))
                    .put("allSampleIntervalsRepresented",true).put("unobservedInteriorInferred",false)
                    .put("wholeVideoClassification",false).put("canonicalWrite",false)
            }
        }
        fun junkCohortSample(row:JunkCohort,profile:String,signal:CancellationSignal):JSONObject?{
            val summary=row.summary;val identity=summary.getJSONObject("identity");val physical=summary.optJSONObject("physicalObservations")?:return null
            val n=summary.optLong("observedFrameCount",-1);val count=identity.getLong("frameCount")
            val scope=identity.optJSONObject("trackScope")?:return null
            if(scope.optString("schema")!="nexus.exact-video-track-census/1"||scope.optString("originalSha256")!=row.sha||
                scope.optInt("audioTracks",-1)!=(if(profile=="silent")0 else 1)||scope.optInt("videoTracks",-1)!=1||scope.optInt("otherTracks",-1)!=0||
                scope.optInt("selectedTrack",-1)!=identity.getInt("track")||summary.optDouble("largestObservedEndpointGapSeconds",Double.POSITIVE_INFINITY)>12.0)return null
            if(profile=="audio-visual"){
                val audio=identity.optJSONObject("audioStudy")?:return null
                if(audio.optString("schema")!=NexusVideoAudioStudy.SCHEMA||audio.optString("originalSha256")!=row.sha||
                    audio.optLong("originalBytes")!=row.member.bytes||audio.optInt("track",-1)!=scope.optInt("selectedAudioTrack",-2)||
                    !audio.optBoolean("continuousDecodedClock")||!audio.optBoolean("inputAndOutputEos")||
                    !audio.optBoolean("declaredDurationAgreement")||!audio.optBoolean("coversObservedVideoClock"))return null
            }
            if(!summary.optBoolean("completeSamplePolicy")||n<minOf(count,3L)||physical.optLong("physicallyMeasuredFrameCount",-2)!=n||
                identity.getString("originalSha256")!=row.sha||!p.same(identity.getJSONObject("source"),row.member.json()))return null
            val db=readableDatabase;val first=sample(db,row.study,0)?:return null;val last=sample(db,row.study,count-1)?:return null
            val sampled=p.copy(summary)
            val motion=try{observedMotion(row.study,summary,signal)}catch(cancel:OperationCanceledException){throw cancel}
                catch(failure:Exception){
                    if(Thread.currentThread().isInterrupted||failure is InterruptedIOException)throw failure
                    null
                }
            motion?.let{sampled.put("observedMotion",it)}
            return JSONObject().put("originalSha256",row.sha).put("event",row.event).put("judgement",row.judgement)
                .put("study",row.study).put("summary",sampled).put("first",first).put("last",last)
        }
        fun finishJunkStudy(account:String,profile:String,producer:String,generation:Int,policy:String,epoch:Long,basis:String,evaluation:JSONObject,current:()->Boolean){
            val db=writableDatabase;db.beginTransaction()
            try{
                check(current())
                val row=ContentValues().apply{put("producer",producer);put("generation",generation);put("policy",policy);put("basis",basis)
                    put("evaluation",evaluation.toString());put("completed_epoch",epoch)}
                check(db.update("video_junk_profile_state",row,"account=? AND profile=? AND epoch=?",arrayOf(account,profile,epoch.toString()))==1)
                check(current());db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        private fun junkSuggestionSchema(db:SQLiteDatabase){
            db.execSQL("CREATE INDEX work_observed_by_id ON work(account,producer,state,fs_id)")
            db.execSQL("CREATE TABLE video_junk_suggestion(account TEXT NOT NULL,producer TEXT NOT NULL,source_key TEXT NOT NULL,member TEXT NOT NULL,fs_id INTEGER NOT NULL,basis TEXT NOT NULL,original_sha TEXT NOT NULL,study TEXT NOT NULL,evidence TEXT NOT NULL,PRIMARY KEY(account,producer,source_key))")
            db.execSQL("CREATE INDEX video_junk_suggestion_page ON video_junk_suggestion(account,producer,basis,fs_id)")
            db.execSQL("CREATE TABLE video_junk_suggestion_cursor(account TEXT PRIMARY KEY,producer TEXT NOT NULL,basis TEXT NOT NULL,after_id INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE video_junk_suggestion_dirty(account TEXT NOT NULL,producer TEXT NOT NULL,fs_id INTEGER NOT NULL,PRIMARY KEY(account,producer,fs_id)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE video_junk_suggestion_dismissal(account TEXT NOT NULL,source_key TEXT NOT NULL,PRIMARY KEY(account,source_key)) WITHOUT ROWID")
        }
        data class JunkModel(val profile:String,val basis:String,val evaluation:JSONObject)
        fun junkModel(account:String,profile:String,producer:String,generation:Int,policy:String):JunkModel?=readableDatabase.rawQuery(
            "SELECT basis,evaluation FROM video_junk_profile_state WHERE account=? AND profile=? AND producer=? AND generation=? AND policy=? AND completed_epoch=epoch AND evaluation IS NOT NULL",
            arrayOf(account,profile,producer,generation.toString(),policy)).use{r->
                if(r.moveToFirst())JunkModel(profile,r.getString(0),JSONObject(r.getString(1))).takeIf{it.evaluation.optBoolean("qualifiedScopedSampleSuggestion")}else null
            }
        fun candidateCursor(account:String,profile:String,producer:String,basis:String):Long=readableDatabase.rawQuery(
            "SELECT after_id FROM video_junk_profile_cursor WHERE account=? AND profile=? AND producer=? AND basis=?",arrayOf(account,profile,producer,basis)).use{if(it.moveToFirst())it.getLong(0)else 0L}
        fun candidatePage(account:String,producer:String,after:Long):List<Pair<Member,JSONObject>> = readableDatabase.rawQuery(
            "SELECT member,evidence FROM work WHERE account=? AND producer=? AND state='observed' AND evidence IS NOT NULL AND fs_id>? ORDER BY fs_id LIMIT 32",
            arrayOf(account,producer,after.toString())).use{r->buildList{while(r.moveToNext())add(Member.from(JSONObject(r.getString(0))) to JSONObject(r.getString(1)))}}
        fun dirtyCandidates(account:String,profile:String,producer:String):List<Pair<Member,JSONObject>> = readableDatabase.rawQuery(
            "SELECT w.member,w.evidence FROM video_junk_profile_dirty d JOIN work w ON w.account=d.account AND w.fs_id=d.fs_id AND w.producer=d.producer WHERE d.account=? AND d.profile=? AND d.producer=? AND w.state='observed' ORDER BY w.fs_id LIMIT 32",
            arrayOf(account,profile,producer)).use{r->buildList{while(r.moveToNext())add(Member.from(JSONObject(r.getString(0))) to JSONObject(r.getString(1)))}}
        fun storeSuggestion(account:String,producer:String,model:JunkModel,member:Member,key:String,sha:String,study:String,result:JSONObject?,advance:Boolean,deferred:Boolean=false){
            val db=writableDatabase;db.beginTransaction()
            try{
                if(result!=null&&result.getBoolean("suggestedJunk")&&junkCurrent(account,key)==null){
                    val v=ContentValues().apply{put("account",account);put("producer",producer);put("source_key",key);put("member",member.json().toString());put("fs_id",member.id)
                        put("basis",model.basis);put("original_sha",sha);put("study",study);put("evidence",result.toString())}
                    db.insertWithOnConflict("video_junk_suggestion",null,v,SQLiteDatabase.CONFLICT_REPLACE)
                }else{
                    // A current derived suggestion can cease to be supported
                    // when its exact evidence is completed/reassessed. Do not
                    // leave its previous prediction active on the same basis.
                    // Explicit owner labels and dismissals remain untouched.
                    db.delete("video_junk_suggestion","account=? AND producer=? AND fs_id=? AND basis=?",
                        arrayOf(account,producer,member.id.toString(),model.basis))
                }
                if(deferred)db.execSQL("INSERT OR IGNORE INTO video_junk_profile_dirty(account,profile,producer,fs_id) VALUES(?,?,?,?)",
                    arrayOf(account,model.profile,producer,member.id))
                else db.delete("video_junk_profile_dirty","account=? AND profile=? AND producer=? AND fs_id=?",arrayOf(account,model.profile,producer,member.id.toString()))
                if(advance){
                    val cursor=ContentValues().apply{put("account",account);put("profile",model.profile);put("producer",producer);put("basis",model.basis);put("after_id",member.id)}
                    db.insertWithOnConflict("video_junk_profile_cursor",null,cursor,SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun invalidateJunkFamily(account:String,profile:String,basis:String){
            // Preserve the prior evaluation as historical until replacement;
            // it is immediately no longer current and the existing epoch
            // worker must fit the changed exact source-family roster.
            writableDatabase.execSQL("UPDATE video_junk_profile_state SET epoch=epoch+1 WHERE account=? AND profile=? AND basis=? AND completed_epoch=epoch",
                arrayOf(account,profile,basis))
        }
        fun refreshJunkFamilyCandidate(account:String,profile:String,producer:String,fsId:Long){
            writableDatabase.execSQL("INSERT OR IGNORE INTO video_junk_profile_dirty(account,profile,producer,fs_id) VALUES(?,?,?,?)",
                arrayOf(account,profile,producer,fsId))
        }
        fun dismissSuggestion(account:String,sourceKey:String){
            writableDatabase.execSQL("INSERT OR IGNORE INTO video_junk_suggestion_dismissal(account,source_key) VALUES(?,?)",arrayOf(account,sourceKey))
        }
        fun isJunkBasisCurrent(account:String,profile:String,producer:String,basis:String):Boolean=readableDatabase.rawQuery(
            "SELECT 1 FROM video_junk_profile_state WHERE account=? AND profile=? AND producer=? AND basis=? AND completed_epoch=epoch",
            arrayOf(account,profile,producer,basis)).use{it.moveToFirst()}
        data class Candidate(val member:Member,val key:String,val study:String,val sha:String,val evidence:JSONObject)
        fun suggestions(account:String,producer:String,model:JunkModel,after:Long,limit:Int):List<Candidate> = readableDatabase.rawQuery(
            """SELECT s.member,s.source_key,s.study,s.original_sha,s.evidence FROM video_junk_suggestion s JOIN work w
                ON w.account=s.account AND w.fs_id=s.fs_id AND w.member=s.member AND w.producer=s.producer AND w.state='observed'
                WHERE s.account=? AND s.producer=? AND s.basis=? AND s.fs_id>? AND NOT EXISTS
                (SELECT 1 FROM video_junk_current j WHERE j.account=s.account AND j.source_key=s.source_key)
                AND NOT EXISTS(SELECT 1 FROM video_junk_suggestion_dismissal d WHERE d.account=s.account AND d.source_key=s.source_key)
                ORDER BY s.fs_id LIMIT ?""",arrayOf(account,producer,model.basis,after.toString(),limit.toString())).use{r->
                buildList{while(r.moveToNext())add(Candidate(Member.from(JSONObject(r.getString(0))),r.getString(1),r.getString(2),r.getString(3),JSONObject(r.getString(4))))}
            }
        private fun junkProfileSchema(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE video_junk_profile_state(account TEXT NOT NULL,profile TEXT NOT NULL,epoch INTEGER NOT NULL,producer TEXT,generation INTEGER,policy TEXT,basis TEXT,evaluation TEXT,completed_epoch INTEGER,PRIMARY KEY(account,profile))")
            for(profile in JUNK_PROFILES)db.execSQL("INSERT OR IGNORE INTO video_junk_profile_state(account,profile,epoch) SELECT account,?,epoch+1 FROM video_junk_study",arrayOf(profile))
            db.execSQL("CREATE TABLE video_junk_profile_cursor(account TEXT NOT NULL,profile TEXT NOT NULL,producer TEXT NOT NULL,basis TEXT NOT NULL,after_id INTEGER NOT NULL,PRIMARY KEY(account,profile))")
            db.execSQL("DROP TABLE video_junk_suggestion_cursor")
            db.execSQL("DROP TABLE video_junk_suggestion_dirty")
            db.execSQL("CREATE TABLE video_junk_profile_dirty(account TEXT NOT NULL,profile TEXT NOT NULL,producer TEXT NOT NULL,fs_id INTEGER NOT NULL,PRIMARY KEY(account,profile,producer,fs_id)) WITHOUT ROWID")
            db.execSQL("DROP TABLE video_junk_study")
            db.execSQL("DELETE FROM video_junk_suggestion")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..10&&newVersion==11)
            if(oldVersion==1){
                studySchema(db)
                // V1 completed sets are anchors for deeper study, not discarded.
                db.execSQL("UPDATE work SET state='partial',retry=0 WHERE state='observed'")
            }
            if(oldVersion<3)calibrationSchema(db)
            if(oldVersion<4)physicalSchema(db)
            if(oldVersion<5)junkStudySchema(db)
            if(oldVersion<6)junkSuggestionSchema(db)
            if(oldVersion<7)junkProfileSchema(db)
            if(oldVersion<8)appearanceSchema(db)
            preferenceSchema(db)
            // Existing exact completed video audio observations are already
            // sufficient for the new identical shared texture representation.
            // Reproject only retained metadata; never reacquire/decode originals.
            if(oldVersion<10)db.execSQL("UPDATE video_preference_transfer SET done=0,due=0")
            activitySchema(db)
        }
        private fun preferenceSchema(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE IF NOT EXISTS video_preference_frontier(account TEXT NOT NULL,producer TEXT NOT NULL,after_id INTEGER NOT NULL,PRIMARY KEY(account,producer))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS video_preference_transfer(account TEXT NOT NULL,fs_id INTEGER NOT NULL,producer TEXT NOT NULL,
                source_key TEXT NOT NULL,basis TEXT NOT NULL,stamp INTEGER NOT NULL,due INTEGER NOT NULL DEFAULT 0,done INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(account,fs_id,producer,source_key))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS video_preference_due ON video_preference_transfer(account,producer,done,due,fs_id)")
        }
        data class PreferenceTransfer(val member:Member,val sourceKey:String,val summary:JSONObject,val stamp:Long,val basis:String)
        private fun queuePreference(db:SQLiteDatabase,account:String,member:Member,producer:String,evidence:JSONObject){
            val key=p.digest(member.json());val basis=p.digest(evidence)
            val args=arrayOf(account,member.id.toString(),producer,key)
            val old=db.rawQuery("SELECT basis FROM video_preference_transfer WHERE account=? AND fs_id=? AND producer=? AND source_key=?",args)
                .use{if(it.moveToFirst())it.getString(0)else null}
            if(old==basis)return
            db.execSQL("INSERT OR REPLACE INTO video_preference_transfer(account,fs_id,producer,source_key,basis,stamp) VALUES(?,?,?,?,?,?)",
                arrayOf(account,member.id,producer,key,basis,System.currentTimeMillis()))
        }
        fun seedPreference(account:String,producer:String):Boolean{
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                val after=db.rawQuery("SELECT after_id FROM video_preference_frontier WHERE account=? AND producer=?",arrayOf(account,producer)).use{
                    if(it.moveToFirst())it.getLong(0)else 0L}
                val members=db.rawQuery("SELECT member,evidence FROM work WHERE account=? AND producer=? AND state='observed' AND evidence IS NOT NULL AND fs_id>? ORDER BY fs_id LIMIT 24",
                    arrayOf(account,producer,after.toString())).use{r->buildList{while(r.moveToNext())add(Member.from(JSONObject(r.getString(0))) to JSONObject(r.getString(1)))}}
                for((member,evidence) in members)queuePreference(db,account,member,producer,evidence)
                if(members.isNotEmpty())db.execSQL("INSERT OR REPLACE INTO video_preference_frontier VALUES(?,?,?)",
                    arrayOf(account,producer,members.last().first.id))
                db.setTransactionSuccessful();return members.isNotEmpty()
            }finally{db.endTransaction()}
        }
        fun nextPreference(account:String,producer:String):PreferenceTransfer?=readableDatabase.rawQuery(
            """SELECT w.member,w.source_key,w.evidence,t.stamp,t.basis FROM video_preference_transfer t JOIN work w
                ON w.account=t.account AND w.fs_id=t.fs_id AND w.source_key=t.source_key AND w.producer=t.producer
                WHERE t.account=? AND t.producer=? AND t.done=0 AND t.due<=? AND w.state='observed' AND w.evidence IS NOT NULL
                ORDER BY t.due,t.fs_id LIMIT 1""",arrayOf(account,producer,System.currentTimeMillis().toString())).use{
            if(it.moveToFirst())PreferenceTransfer(Member.from(JSONObject(it.getString(0))),it.getString(1),JSONObject(it.getString(2)),it.getLong(3),it.getString(4))else null
        }
        fun preferenceResult(account:String,producer:String,row:PreferenceTransfer,done:Boolean){
            writableDatabase.execSQL("UPDATE video_preference_transfer SET done=?,due=? WHERE account=? AND fs_id=? AND producer=? AND source_key=? AND stamp=? AND basis=?",
                arrayOf(if(done)1 else 0,if(done)0L else System.currentTimeMillis()+30*60_000L,account,row.member.id,producer,row.sourceKey,row.stamp,row.basis))
        }
        fun preferenceRetry(account:String,producer:String):Long?=readableDatabase.rawQuery(
            """SELECT MIN(t.due) FROM video_preference_transfer t JOIN work w ON w.account=t.account AND w.fs_id=t.fs_id
                AND w.source_key=t.source_key AND w.producer=t.producer WHERE t.account=? AND t.producer=? AND t.done=0 AND w.state='observed'""",
            arrayOf(account,producer)).use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
        fun preferenceMotion(account:String,producer:String,row:PreferenceTransfer,signal:CancellationSignal):JSONObject?=
            observedMotion(studyKey(account,row.member,producer),row.summary,signal)
        private fun appearanceSchema(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE video_appearance(study TEXT PRIMARY KEY,account TEXT NOT NULL,fs_id INTEGER NOT NULL,
                producer TEXT NOT NULL,member TEXT NOT NULL,original_sha TEXT NOT NULL,body TEXT NOT NULL,
                complete INTEGER NOT NULL,retry INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("CREATE INDEX video_appearance_current ON video_appearance(account,producer,fs_id,member)")
            db.execSQL("CREATE TABLE video_appearance_seen(study TEXT NOT NULL,ordinal INTEGER NOT NULL,PRIMARY KEY(study,ordinal)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE video_appearance_band(study TEXT NOT NULL,band INTEGER NOT NULL,cell INTEGER NOT NULL,PRIMARY KEY(study,band)) WITHOUT ROWID")
            db.execSQL("CREATE INDEX video_appearance_band_cell ON video_appearance_band(band,cell,study)")
            db.execSQL("CREATE TABLE video_context_cursor(study TEXT NOT NULL,lane TEXT NOT NULL,cursor TEXT NOT NULL,PRIMARY KEY(study,lane)) WITHOUT ROWID")
        }
        private fun appearance(db:SQLiteDatabase,study:String):NexusVideoAppearanceContext.Accumulator?=
            db.rawQuery("SELECT body FROM video_appearance WHERE study=?",arrayOf(study)).use{
                if(it.moveToFirst())NexusVideoAppearanceContext.decode(JSONObject(it.getString(0)))else null
            }
        fun appearance(account:String,member:Member,producer:String)=appearance(readableDatabase,studyKey(account,member,producer))
        /** Each genuine frame contributes once, even with adaptive out-of-order
         * ordinals. Older studies migrate by bounded pages without decoding
         * original media or re-running the observer. */
        fun advanceAppearance(account:String,member:Member,producer:String,summary:JSONObject,limit:Int=64,active:()->Boolean):Boolean{
            if(!active())throw InterruptedIOException("Video context observation paused")
            val identity=summary.getJSONObject("identity")
            val sha=identity.getString("originalSha256")
            check(p.sha.matches(sha)&&identity.getString("account")==account&&identity.getString("producer")==producer&&
                p.same(identity.getJSONObject("source"),member.json()))
            val study=studyKey(account,member,producer);val db=writableDatabase
            db.beginTransaction()
            try{
                var aggregate=appearance(db,study)?:NexusVideoAppearanceContext.empty()
                val page=db.rawQuery("""SELECT s.ordinal,s.evidence FROM sample s WHERE s.study=? AND NOT EXISTS
                    (SELECT 1 FROM video_appearance_seen a WHERE a.study=s.study AND a.ordinal=s.ordinal)
                    ORDER BY s.ordinal LIMIT ?""",arrayOf(study,limit.toString())).use{r->
                    buildList{while(r.moveToNext())add(r.getLong(0) to JSONObject(r.getString(1)))}
                }
                for((ordinal,frame) in page){
                    if(!active())throw InterruptedIOException("Video context observation paused")
                    val witness=frame.getJSONObject("frameWitness")
                    check(witness.getLong("ordinal")==ordinal&&witness.getString("originalSha256")==sha&&
                        witness.getString("frameClockDigest")==identity.getString("frameClockDigest")&&
                        witness.getInt("track")==identity.getInt("track")&&witness.getLong("originalBytes")==member.bytes)
                    aggregate=aggregate.add(frame,active)
                    db.execSQL("INSERT INTO video_appearance_seen VALUES(?,?)",arrayOf(study,ordinal))
                }
                val observed=summary.optLong("observedFrameCount",-1)
                check(observed>=aggregate.count)
                val complete=observed==aggregate.count
                check(complete||page.isNotEmpty()){"Observed compact frame roster not yet available"}
                val row=ContentValues().apply{put("study",study);put("account",account);put("fs_id",member.id)
                    put("producer",producer);put("member",member.json().toString());put("original_sha",sha)
                    put("body",aggregate.wire().toString());put("complete",if(complete)1 else 0);put("retry",0)}
                check(db.insertWithOnConflict("video_appearance",null,row,SQLiteDatabase.CONFLICT_REPLACE)>=0)
                // Index only the actually observed population, never an
                // invented representation of missing intervals.
                db.delete("video_appearance_band","study=?",arrayOf(study))
                if(aggregate.count>=3)for((band,cell) in NexusVideoAppearanceContext.bands(aggregate.descriptor()).withIndex())
                    db.execSQL("INSERT INTO video_appearance_band VALUES(?,?,?)",arrayOf(study,band,cell))
                if(!active())throw InterruptedIOException("Video context observation paused")
                db.setTransactionSuccessful()
                return complete
            }finally{db.endTransaction()}
        }
        /** Old exact source studies remain available; a bounded current
         * backfill quantum does not postpone ordinary sampling. */
        fun nextAppearance(account:String,producer:String):Pair<Member,JSONObject>?=readableDatabase.rawQuery(
            """SELECT w.member,w.evidence FROM work w LEFT JOIN video_appearance a ON a.account=w.account AND a.fs_id=w.fs_id
                AND a.producer=w.producer AND a.member=w.member WHERE w.account=? AND w.producer=? AND w.state IN ('observed','partial')
                AND w.evidence IS NOT NULL AND (a.study IS NULL OR (a.complete=0 AND a.retry<=?))
                ORDER BY w.fs_id LIMIT 1""",arrayOf(account,producer,System.currentTimeMillis().toString())).use{
                if(it.moveToFirst())Member.from(JSONObject(it.getString(0))) to JSONObject(it.getString(1))else null
            }
        fun deferAppearance(account:String,member:Member,producer:String,summary:JSONObject){
            val study=studyKey(account,member,producer);val db=writableDatabase
            val sha=summary.getJSONObject("identity").getString("originalSha256")
            db.execSQL("""INSERT OR IGNORE INTO video_appearance(study,account,fs_id,producer,member,original_sha,body,complete,retry)
                VALUES(?,?,?,?,?,?,?,0,?)""",arrayOf(study,account,member.id,producer,member.json().toString(),sha,
                NexusVideoAppearanceContext.empty().wire().toString(),System.currentTimeMillis()+15*60_000L))
            db.execSQL("UPDATE video_appearance SET complete=0,retry=? WHERE study=?",arrayOf(System.currentTimeMillis()+15*60_000L,study))
        }
        fun appearanceRetry(account:String,producer:String):Long?=readableDatabase.rawQuery(
            """SELECT MIN(a.retry) FROM video_appearance a JOIN work w ON w.account=a.account AND w.fs_id=a.fs_id
                AND w.producer=a.producer AND w.member=a.member WHERE a.account=? AND a.producer=? AND a.complete=0
                AND a.retry>0 AND w.state IN ('observed','partial')""",arrayOf(account,producer)).use{
                if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null
            }
        fun contextCursor(account:String,member:Member,producer:String,lane:String,seed:String):String=readableDatabase.rawQuery(
            "SELECT cursor FROM video_context_cursor WHERE study=? AND lane=?",arrayOf(studyKey(account,member,producer),lane)).use{
                if(it.moveToFirst())it.getString(0)else seed
            }
        fun checkpointContextCursor(account:String,member:Member,producer:String,lane:String,cursor:String){
            writableDatabase.execSQL("INSERT OR REPLACE INTO video_context_cursor VALUES(?,?,?)",
                arrayOf(studyKey(account,member,producer),lane,cursor))
        }
        data class ContextCohort(val cohort:Cohort,val appearance:NexusVideoAppearanceContext.Accumulator)
        fun contextPage(account:String,producer:String,bands:List<Int>,after:String,limit:Int):List<ContextCohort>{
            if(bands.isEmpty())return emptyList()
            val values=bands.joinToString(","){"(?,?)"}
            val args=bands.flatMapIndexed{i,v->listOf(i.toString(),v.toString())}+listOf(after,account,producer,limit.toString())
            return readableDatabase.rawQuery("""WITH query(band,cell) AS (VALUES $values)
                SELECT m.study,m.member,m.original_sha,m.moments,a.body FROM query q JOIN video_appearance_band b
                ON b.band=q.band AND b.cell=q.cell AND b.study>? JOIN video_appearance a ON a.study=b.study
                JOIN temporal_moments m ON m.study=a.study AND m.original_sha=a.original_sha
                JOIN work w ON w.account=a.account AND w.fs_id=a.fs_id AND w.producer=a.producer AND w.member=a.member
                WHERE a.account=? AND a.producer=? AND w.state IN ('observed','partial')
                GROUP BY a.study ORDER BY a.study LIMIT ?""",args.toTypedArray()).use{r->
                buildList{while(r.moveToNext())add(ContextCohort(Cohort(r.getString(0),Member.from(JSONObject(r.getString(1))),
                    r.getString(2),JSONObject(r.getString(3))),NexusVideoAppearanceContext.decode(JSONObject(r.getString(4)))))}
            }
        }
        fun memberForReview(account:String,id:Long,producer:String):Member?=readableDatabase.rawQuery(
            "SELECT member FROM work WHERE account=? AND fs_id=? AND producer=? AND state IN ('observed','partial')",
            arrayOf(account,id.toString(),producer)).use{r->if(r.moveToFirst())Member.from(JSONObject(r.getString(0)))else null}
        fun junkCurrent(account:String,sourceKey:String):Pair<String,String>?=readableDatabase.rawQuery(
            "SELECT e.event_id,e.judgement FROM video_junk_current c JOIN video_junk_event e ON e.event_id=c.event_id WHERE c.account=? AND c.source_key=?",
            arrayOf(account,sourceKey)).use{r->if(r.moveToFirst())r.getString(0) to r.getString(1)else null}
        fun recentJunk(accounts:Set<String>,limit:Int):List<JunkDecision>{
            if(accounts.isEmpty())return emptyList()
            return readableDatabase.rawQuery("SELECT e.event_id,e.account,e.source_key,e.fs_id,e.original_sha,e.judgement FROM video_junk_current c "+
                "JOIN video_junk_event e ON e.event_id=c.event_id WHERE e.judgement<>'withdrawn' AND e.account IN ("+
                accounts.joinToString(","){"?"}+") ORDER BY e.observed_at DESC,e.event_id DESC LIMIT ?",
                (accounts.toList()+limit.toString()).toTypedArray()).use{q->buildList{
                    while(q.moveToNext())add(JunkDecision(q.getString(0),q.getString(1),q.getString(2),q.getLong(3),q.getString(4),q.getString(5)))
                }}
        }
        data class CleanupLabel(val event:String,val source:String,val id:Long,val sha:String)
        fun dueExplicitCleanup(account:String,now:Long):List<CleanupLabel>{
            val db=writableDatabase
            db.execSQL("CREATE TABLE IF NOT EXISTS video_junk_cleanup(event TEXT PRIMARY KEY,retry_at INTEGER NOT NULL)")
            return db.rawQuery("""SELECT e.event_id,e.source_key,e.fs_id,e.original_sha FROM video_junk_current c
                JOIN video_junk_event e ON e.event_id=c.event_id LEFT JOIN video_junk_cleanup q ON q.event=e.event_id
                WHERE c.account=? AND e.judgement='junk' AND COALESCE(q.retry_at,0)<=?
                ORDER BY e.observed_at,e.event_id LIMIT 4""",arrayOf(account,now.toString())).use{q->
                buildList{while(q.moveToNext())add(CleanupLabel(q.getString(0),q.getString(1),q.getLong(2),q.getString(3)))}}
        }
        fun cleanupResult(label:CleanupLabel,done:Boolean){
            writableDatabase.execSQL("INSERT OR REPLACE INTO video_junk_cleanup VALUES(?,?)",
                arrayOf(label.event,if(done)Long.MAX_VALUE else System.currentTimeMillis()+15*60_000L))
        }
        fun recordJunk(account:String,sourceKey:String,fsId:Long,sha:String,producer:String?,study:String?,expected:String?,judgement:String,event:String,current:()->Unit){
            require(p.sha.matches(sha)&&p.sha.matches(sourceKey)&&
                (producer==null&&study==null||producer!=null&&study!=null&&p.sha.matches(producer)&&p.sha.matches(study))&&
                judgement in setOf("junk","not-junk","withdrawn"))
            require(java.util.UUID.fromString(event).toString()==event)
            val db=writableDatabase;db.beginTransaction()
            try{
                current()
                val key=sourceKey
                val prior=junkCurrent(account,key)
                check(prior?.first==expected){"Junk judgement changed; reopen the exact file review"}
                val row=ContentValues().apply{put("event_id",event);put("account",account);put("source_key",key);put("fs_id",fsId)
                    put("original_sha",sha);if(producer==null)putNull("producer")else put("producer",producer)
                    if(study==null)putNull("study_identity")else put("study_identity",study)
                    put("judgement",judgement)
                    if(expected==null)putNull("prior_event")else put("prior_event",expected)
                    put("observed_at",System.currentTimeMillis())}
                db.insertOrThrow("video_junk_event",null,row)
                check(db.insertWithOnConflict("video_junk_current",null,ContentValues().apply{put("account",account);put("source_key",key);put("event_id",event)},SQLiteDatabase.CONFLICT_REPLACE)>=0)
                val evidence=db.rawQuery("SELECT evidence FROM work WHERE account=? AND fs_id=? AND evidence IS NOT NULL",arrayOf(account,fsId.toString())).use{
                    if(it.moveToFirst())JSONObject(it.getString(0)).takeIf{v->v.optJSONObject("identity")?.optString("originalSha256")==sha}else null
                }
                invalidateJunkStudy(db,account,profileForEvidence(evidence))
                current();db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        private fun studyKey(account:String,member:Member,producer:String)=p.digest(
            listOf(account,member.id.toString(),p.digest(member.json()),producer).joinToString("\u0000"))
        private fun sample(db:SQLiteDatabase,study:String,ordinal:Long):JSONObject?=db.rawQuery(
            "SELECT evidence FROM sample WHERE study=? AND ordinal=?",arrayOf(study,ordinal.toString())).use{
            if(it.moveToFirst())JSONObject(it.getString(0))else null
        }
        private fun adjacent(db:SQLiteDatabase,study:String,ordinal:Long,left:Boolean):JSONObject?=db.rawQuery(
            if(left)"SELECT evidence FROM sample WHERE study=? AND ordinal<? ORDER BY ordinal DESC LIMIT 1"
            else "SELECT evidence FROM sample WHERE study=? AND ordinal>? ORDER BY ordinal LIMIT 1",
            arrayOf(study,ordinal.toString())).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}
        private fun ordinal(sample:JSONObject)=sample.getJSONObject("frameWitness").getLong("ordinal")
        private fun pts(sample:JSONObject)=seconds(sample.getJSONObject("frameWitness").getJSONObject("presentationTime"))
        private fun accumulatePhysical(db:SQLiteDatabase,study:String,value:JSONObject){
            val witness=value.getJSONObject("frameWitness")
            val raster=witness.getString("frameRasterSha256");require(p.sha.matches(raster))
            val distinct=db.insertWithOnConflict("physical_frame_raster",null,ContentValues().apply{put("study",study);put("raster",raster)},SQLiteDatabase.CONFLICT_IGNORE)>=0
            val physical=physical(witness)
            val uniform=physical?.getBoolean("uniformRgba")==true
            val nearBlack=physical?.let{it.getLong("nearBlackRgbPixels")==it.getLong("pixelCount")}==true
            db.execSQL("UPDATE physical_frame_aggregate SET observed=observed+1,measured=measured+?,uniform_frames=uniform_frames+?,near_black_frames=near_black_frames+?,distinct_rasters=distinct_rasters+? WHERE study=?",
                arrayOf(if(physical!=null)1 else 0,if(uniform)1 else 0,if(nearBlack)1 else 0,if(distinct)1 else 0,study))
        }
        private fun ensurePhysical(db:SQLiteDatabase,study:String){
            if(db.rawQuery("SELECT 1 FROM physical_frame_aggregate WHERE study=?",arrayOf(study)).use{it.moveToFirst()})return
            db.execSQL("INSERT INTO physical_frame_aggregate(study) VALUES(?)",arrayOf(study))
            var after=-1L
            while(true){
                val page=db.rawQuery("SELECT ordinal,evidence FROM sample WHERE study=? AND ordinal>? ORDER BY ordinal LIMIT 64",arrayOf(study,after.toString())).use{
                    buildList{while(it.moveToNext())add(it.getLong(0) to JSONObject(it.getString(1)))}
                }
                if(page.isEmpty())break
                for((n,value)in page){accumulatePhysical(db,study,value);after=n}
            }
        }
        private fun physicalSummary(db:SQLiteDatabase,study:String):JSONObject=
            db.rawQuery("SELECT observed,measured,uniform_frames,near_black_frames,distinct_rasters FROM physical_frame_aggregate WHERE study=?",arrayOf(study)).use{r->
                check(r.moveToFirst());JSONObject().put("observedFrameCount",r.getLong(0)).put("physicallyMeasuredFrameCount",r.getLong(1))
                    .put("uniformObservedFrameCount",r.getLong(2)).put("nearBlackObservedFrameCount",r.getLong(3)).put("distinctObservedRasterCount",r.getLong(4))
                    .put("audioObserved",false).put("wholeVideoClassification",false).put("junkClassification",false).put("deletionAuthority",false)
            }
        private fun gap(db:SQLiteDatabase,study:String,left:JSONObject,right:JSONObject,model:JSONObject?=null){
            val a=ordinal(left);val z=ordinal(right);val span=pts(right)-pts(left)
            require(z>a&&span>0.0&&span.isFinite())
            val distance=change(left,right)
            // For an unfamiliar/high-change interval, refine much further;
            // low-change endpoint pairs still receive periodic exploration.
            // Neither endpoint similarity nor this heuristic proves the
            // unobserved interior is stable.
            val duration=kotlin.math.ln1p(span).let{it/(1.0+it)}
            // Physical evidence of a blank/visible transition warrants
            // finer observation even if the learned still-image latent is
            // insensitive to it. Stable black intervals still receive
            // ordinary coarse exploration rather than brute-force sampling.
            val technical=physicalGapPriority(left,right,span,z-a)
            val baseline=maxOf(priority(span,distance,z-a),technical)
            val predicted=prediction(model,duration,distance)
            val priority=maxOf(baseline,priority(span,maxOf(distance,predicted),z-a))
            val row=ContentValues().apply{put("study",study);put("left_ordinal",a);put("right_ordinal",z);put("span",span)
                put("priority",priority);put("base_priority",baseline);put("endpoint",distance);put("duration_feature",duration)}
            db.insertWithOnConflict("gap",null,row,SQLiteDatabase.CONFLICT_REPLACE)
        }
        private fun insertSample(db:SQLiteDatabase,study:String,value:JSONObject,model:JSONObject?=null){
            val n=ordinal(value)
            if(sample(db,study,n)!=null)return
            ensurePhysical(db,study)
            val left=adjacent(db,study,n,true);val right=adjacent(db,study,n,false)
            val row=ContentValues().apply{put("study",study);put("ordinal",n);put("pts",pts(value));put("evidence",value.toString())}
            check(db.insertOrThrow("sample",null,row)!=-1L);accumulatePhysical(db,study,value)
            db.execSQL("UPDATE video_appearance SET complete=0,retry=0 WHERE study=?",arrayOf(study))
            if(left!=null)gap(db,study,left,value,model)
            if(right!=null)gap(db,study,value,right,model)
        }
        fun bracket(account:String,member:Member,producer:String,ordinal:Long):Pair<JSONObject,JSONObject>?{
            val study=studyKey(account,member,producer);val db=readableDatabase
            val left=adjacent(db,study,ordinal,true)?:return null
            val right=adjacent(db,study,ordinal,false)?:return null
            return left to right
        }
        fun temporalMoments(account:String,member:Member,producer:String):JSONObject?=readableDatabase.rawQuery(
            "SELECT moments FROM temporal_moments WHERE study=?",arrayOf(studyKey(account,member,producer))).use{
            if(it.moveToFirst())JSONObject(it.getString(0))else null
        }
        data class Cohort(val study:String,val member:Member,val sha:String,val moments:JSONObject)
        fun calibrationPage(account:String,producer:String,after:String,limit:Int):List<Cohort> = readableDatabase.rawQuery(
            "SELECT study,member,original_sha,moments FROM temporal_moments WHERE account=? AND producer=? AND study>? ORDER BY study LIMIT ?",
            arrayOf(account,producer,after,limit.toString())).use{
            buildList{while(it.moveToNext())add(Cohort(it.getString(0),Member.from(JSONObject(it.getString(1))),it.getString(2),JSONObject(it.getString(3))))}
        }
        fun candidateSample(account:String,profile:String,producer:String,member:Member,summary:JSONObject,signal:CancellationSignal):Pair<JunkCohort,JSONObject>?{
            val sha=summary.getJSONObject("identity").getString("originalSha256")
            val key=junkSourceKey(NexusCloudOperations.Remote(account,member.id,member.path,member.bytes,member.md5),sha)
            if(junkCurrent(account,key)!=null)return null
            val source=JunkCohort(member,key,"",sha,"",summary,studyKey(account,member,producer))
            return source to (junkCohortSample(source,profile,signal)?:return null)
        }
        private fun putMoments(db:SQLiteDatabase,study:String,account:String,member:Member,producer:String,moments:JSONObject){
            val sha=moments.getString("originalSha256")
            require(p.sha.matches(sha)&&moments.getString("edition")==producer&&moments.getLong("n")>0&&
                !moments.getBoolean("semanticCalibration")&&!moments.getBoolean("canonicalWrite"))
            val row=ContentValues().apply{put("study",study);put("account",account);put("producer",producer);put("member",member.json().toString())
                put("original_sha",sha);put("moments",moments.toString())}
            check(db.insertWithOnConflict("temporal_moments",null,row,SQLiteDatabase.CONFLICT_REPLACE)>=0)
        }
        data class Lesson(val study:String,val member:Member,val middle:Long,val left:Long,val right:Long)
        fun dueLesson(account:String,producer:String,now:Long):Lesson?=readableDatabase.rawQuery(
            "SELECT study,member,middle,left_ordinal,right_ordinal FROM temporal_lesson WHERE account=? AND producer=? AND retry<=? ORDER BY retry,study,middle LIMIT 1",
            arrayOf(account,producer,now.toString())).use{
            if(it.moveToFirst())Lesson(it.getString(0),Member.from(JSONObject(it.getString(1))),it.getLong(2),it.getLong(3),it.getLong(4))else null
        }
        fun lessonRetry(account:String,producer:String):Long?=readableDatabase.rawQuery(
            "SELECT MIN(retry) FROM temporal_lesson WHERE account=? AND producer=?",arrayOf(account,producer)).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null
        }
        fun lessonFrames(lesson:Lesson):Triple<JSONObject,JSONObject,JSONObject>{
            val db=readableDatabase
            return Triple(checkNotNull(sample(db,lesson.study,lesson.left)),checkNotNull(sample(db,lesson.study,lesson.middle)),
                checkNotNull(sample(db,lesson.study,lesson.right)))
        }
        fun finishLesson(account:String,producer:String,lesson:Lesson,moments:JSONObject?,retry:Long=0){
            val db=writableDatabase;db.beginTransaction()
            try{
                if(moments!=null)putMoments(db,lesson.study,account,lesson.member,producer,moments)
                if(moments!=null||retry==0L)db.delete("temporal_lesson","study=? AND middle=?",arrayOf(lesson.study,lesson.middle.toString()))
                else db.update("temporal_lesson",ContentValues().apply{put("retry",retry)},"study=? AND middle=?",arrayOf(lesson.study,lesson.middle.toString()))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        private fun refreshPriorities(db:SQLiteDatabase,study:String,model:JSONObject?){
            // Legacy compact anchors can recover missing numeric gap features
            // without a media read. Each missing row is migrated only once.
            while(true){
                val missing=db.rawQuery("SELECT left_ordinal,right_ordinal FROM gap WHERE study=? AND base_priority IS NULL ORDER BY left_ordinal LIMIT 64",arrayOf(study)).use{
                    buildList{while(it.moveToNext())add(it.getLong(0) to it.getLong(1))}
                }
                if(missing.isEmpty())break
                for((a,z) in missing)gap(db,study,checkNotNull(sample(db,study,a)),checkNotNull(sample(db,study,z)),model)
            }
            val beta=model?.optJSONArray("coefficients")
            if(beta==null){
                db.execSQL("UPDATE gap SET priority=base_priority WHERE study=? AND priority<>base_priority",arrayOf(study))
                return
            }
            require(beta.length()==3)
            val coeff=(0..2).map{beta.getDouble(it).also{v->require(v.isFinite())}}
            // The held-validated model can prioritize unseen interior
            // residual even where the observed endpoints appear alike.
            // Retain every existing exploration/change obligation.
            val drive="MAX(endpoint,2.0*MAX(0.0,MIN(1.0,(?+?*duration_feature+?*endpoint/2.0))))"
            val score="span/MAX($CHANGE_SECONDS,$EXPLORATION_SECONDS/(1.0+$drive/$CHANGE_DISTANCE*$EXPLORATION_SECONDS/$CHANGE_SECONDS))"
            db.execSQL("UPDATE gap SET priority=CASE WHEN right_ordinal-left_ordinal<=1 THEN 0.0 ELSE MAX(base_priority,CASE WHEN $score>1.0 THEN $score ELSE 0.0 END) END WHERE study=?",
                (coeff+coeff+study).toTypedArray())
        }
        fun prepareStudy(account:String,member:Member,producer:String,identity:JSONObject,prior:JSONObject?,model:JSONObject?){
            val study=studyKey(account,member,producer);val db=writableDatabase
            db.beginTransaction()
            try{
                if(prior!=null){
                    val old=prior.getJSONObject("identity")
                    val sameClock=listOf("account","source","originalSha256","originalBytes","producer","producerRevision","operation","frameClockDigest","track","frameCount","sourceExtent")
                        .all{old.has(it)&&identity.has(it)&&p.canonical(old.get(it))==p.canonical(identity.get(it))}
                    check(sameClock){"Stored frame evidence cannot be reused on a different physical clock"}
                    // V1 evidence was already verified in the ordinary flow.
                    // Import its compact exact witnesses only, never reconstruct
                    // missing frame observations or re-run known anchors.
                    prior.optJSONArray("samples")?.let{anchors->
                        for(i in 0 until anchors.length())insertSample(db,study,anchors.getJSONObject(i))
                    }
                }
                refreshPriorities(db,study,model)
                val evidence=summary(db,study,identity).put("temporalResidualCalibration",model?:JSONObject.NULL)
                finish(account,member,producer,if(evidence.getBoolean("completeSamplePolicy"))"observed" else "partial",evidence=evidence)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun nextOrdinal(account:String,member:Member,producer:String,count:Long,positions:JSONArray):Long?{
            val study=studyKey(account,member,producer);val db=readableDatabase
            if(sample(db,study,0)==null)return 0
            if(sample(db,study,count-1)==null)return count-1
            val total=db.rawQuery("SELECT COUNT(*) FROM sample WHERE study=?",arrayOf(study)).use{it.moveToFirst();it.getLong(0)}
            val interval=(if(count>2&&total<3)0L to (count-1L) else db.rawQuery("SELECT left_ordinal,right_ordinal FROM gap WHERE study=? AND priority>0 ORDER BY priority DESC,left_ordinal LIMIT 1",
                arrayOf(study)).use{if(it.moveToFirst())it.getLong(0) to it.getLong(1) else null})?:return null
            val (a,z)=interval
            require(z-a>1)
            // Physical-time midpoint, not ordinal midpoint: variable-frame-
            // rate sources allocate observations by actual displayed time.
            val target=(seconds(positions.getJSONObject(a.toInt()))+seconds(positions.getJSONObject(z.toInt())))/2.0
            var lo=a+1;var hi=z-1
            while(lo<hi){val mid=lo+(hi-lo)/2
                if(seconds(positions.getJSONObject(mid.toInt()))<target)lo=mid+1 else hi=mid}
            return lo.coerceIn(a+1,z-1)
        }
        private fun summary(db:SQLiteDatabase,study:String,identity:JSONObject):JSONObject{
            val count=identity.getLong("frameCount")
            ensurePhysical(db,study)
            val physical=physicalSummary(db,study)
            val total=physical.getLong("observedFrameCount")
            val bounds=db.rawQuery("SELECT COUNT(*),COALESCE(MAX(span),0),COALESCE(MAX(priority),0) FROM gap WHERE study=?",arrayOf(study)).use{
                it.moveToFirst();Triple(it.getLong(0),it.getDouble(1),it.getDouble(2))}
            check(total<=count)
            val done=total>=minOf(count,3L)&&sample(db,study,0)!=null&&sample(db,study,count-1)!=null&&bounds.third==0.0
            return JSONObject().put("identity",identity).put("observedFrameCount",total).put("unobservedFrameCount",count-total)
                .put("observedFraction",total.toDouble()/count).put("largestObservedEndpointGapSeconds",bounds.second)
                .put("intervalCount",bounds.first).put("completeSamplePolicy",done).put("allFramesObserved",total==count)
                .put("physicalObservations",physical.put("entirePresentationClockSampled",total==count)
                    .put("technicalInvestigation",when{
                        physical.getLong("nearBlackObservedFrameCount")>0->"observed-near-black-visual-intervals"
                        total>1&&physical.getLong("distinctObservedRasterCount")==1L->"same-raster-in-observed-presentation-frames"
                        physical.getLong("uniformObservedFrameCount")>0->"observed-uniform-visual-frames"
                        else->"no-specific-observed-technical-pattern"
                    }).put("semanticConclusionEstablished",false))
                .put("wholeVideoClassification",false).put("semanticSceneAcceptance",false)
        }
        fun recordSample(account:String,member:Member,producer:String,identity:JSONObject,value:JSONObject,moments:JSONObject?,model:JSONObject?):JSONObject{
            val study=studyKey(account,member,producer);val db=writableDatabase;db.beginTransaction()
            try{
                val n=ordinal(value)
                check(sample(db,study,n)==null)
                val left=adjacent(db,study,n,true);val right=adjacent(db,study,n,false)
                insertSample(db,study,value,model)
                if(moments!=null)putMoments(db,study,account,member,producer,moments)
                else if(left!=null&&right!=null){
                    // Store the exact already observed triple's row addresses,
                    // not another frame or re-acquisition job. A temporary
                    // numerical failure does not discard the lesson.
                    val row=ContentValues().apply{put("study",study);put("account",account);put("producer",producer);put("member",member.json().toString())
                        put("middle",n);put("left_ordinal",ordinal(left));put("right_ordinal",ordinal(right));put("retry",System.currentTimeMillis()+60_000L)}
                    db.insertWithOnConflict("temporal_lesson",null,row,SQLiteDatabase.CONFLICT_IGNORE)
                }
                val evidence=summary(db,study,identity).put("temporalResidualCalibration",model?:JSONObject.NULL)
                finish(account,member,producer,if(evidence.getBoolean("completeSamplePolicy"))"observed" else "partial",evidence=evidence)
                db.setTransactionSuccessful();return evidence
            }finally{db.endTransaction()}
        }
        fun samples(account:String,member:Member,producer:String,after:Long,limit:Int):JSONArray{
            require(limit>0)
            val result=JSONArray();readableDatabase.rawQuery("SELECT evidence FROM sample WHERE study=? AND ordinal>? ORDER BY ordinal LIMIT ?",
                arrayOf(studyKey(account,member,producer),after.toString(),limit.toString())).use{
                while(it.moveToNext())result.put(JSONObject(it.getString(0)))
            };return result
        }
        private fun deleteStudy(db:SQLiteDatabase,account:String,member:Member,producer:String){
            val key=studyKey(account,member,producer)
            db.delete("video_preference_transfer","account=? AND fs_id=? AND producer=? AND source_key=?",
                arrayOf(account,member.id.toString(),producer,p.digest(member.json())))
            db.delete("sample","study=?",arrayOf(key));db.delete("gap","study=?",arrayOf(key));db.delete("temporal_moments","study=?",arrayOf(key));db.delete("temporal_lesson","study=?",arrayOf(key))
            db.delete("physical_frame_aggregate","study=?",arrayOf(key));db.delete("physical_frame_raster","study=?",arrayOf(key))
            db.delete("video_appearance","study=?",arrayOf(key));db.delete("video_appearance_seen","study=?",arrayOf(key))
            db.delete("video_appearance_band","study=?",arrayOf(key))
            db.delete("video_context_cursor","study=?",arrayOf(key))
            db.delete("video_junk_suggestion","account=? AND fs_id=?",arrayOf(account,member.id.toString()))
            db.delete("video_junk_profile_dirty","account=? AND fs_id=?",arrayOf(account,member.id.toString()))
            invalidateJunkStudyIfLabelled(db,account,member.id)
        }
        fun edge(account:String,generation:Int,policy:String,producer:String)=readableDatabase.rawQuery(
            "SELECT generation,revision,path,policy,producer FROM frontier WHERE account=?",arrayOf(account)).use{
            if(it.moveToFirst()&&it.getInt(0)==generation&&it.getString(3)==policy&&it.getString(4)==producer)
                Edge(generation,it.getLong(1),it.getString(2),policy,producer) else Edge(generation,0,"",policy,producer)
        }
        fun advance(account:String,edge:Edge,members:List<Member>,current:()->Boolean){
            val db=writableDatabase;db.beginTransaction()
            try{
                for(member in members){
                    val sourceKey=p.digest(member.json())
                    val previous=db.rawQuery("SELECT source_key,producer,state,member FROM work WHERE account=? AND fs_id=?",
                        arrayOf(account,member.id.toString())).use{if(it.moveToFirst())Triple(it.getString(0),it.getString(1),it.getString(2)) to Member.from(JSONObject(it.getString(3)))else null}
                    if(previous==null||previous.first.first!=sourceKey||previous.first.second!=edge.producer||previous.first.third=="retired"){
                        if(previous!=null)deleteStudy(db,account,previous.second,previous.first.second)
                        val row=ContentValues().apply{put("account",account);put("fs_id",member.id);put("member",member.json().toString())
                            put("source_key",sourceKey);put("producer",edge.producer);put("state","pending")
                            put("activity_path",member.path);put("activity_bytes",member.bytes)
                            put("activity_modified",com.openlocal.office.core.FgCloudRevision.canonicalMillis(member.modified));put("activity_checksum",member.md5)}
                        db.insertWithOnConflict("work",null,row,SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
                check(current())
                val row=ContentValues().apply{put("account",account);put("generation",edge.generation);put("revision",edge.revision)
                    put("path",edge.path);put("policy",edge.policy);put("producer",edge.producer)}
                db.insertWithOnConflict("frontier",null,row,SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        /** The ordinary raw producer is distinct from the existing signed
         * frame/temporal study. Never retire its previous verified evidence
         * merely because another producer is temporarily unavailable. */
        private fun rawSourceKey(member:Member)=p.digest(JSONObject().put("id",member.id).put("bytes",member.bytes)
            .put("modified",member.modified).put("md5",member.md5))
        fun rawSchema(){
            val db=writableDatabase
            db.execSQL("""CREATE TABLE IF NOT EXISTS raw_video_frontier(account TEXT NOT NULL,producer TEXT NOT NULL,generation INTEGER NOT NULL,
                revision INTEGER NOT NULL,path TEXT NOT NULL,policy TEXT NOT NULL,PRIMARY KEY(account,producer)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS raw_video_work(account TEXT NOT NULL,producer TEXT NOT NULL,fs_id INTEGER NOT NULL,
                member TEXT NOT NULL,source_key TEXT NOT NULL,next_ordinal INTEGER NOT NULL DEFAULT 0,retry INTEGER NOT NULL DEFAULT 0,
                complete INTEGER NOT NULL DEFAULT 0,original_sha TEXT,clock TEXT,track INTEGER,frame_count INTEGER,resume TEXT,
                PRIMARY KEY(account,producer,fs_id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS raw_video_pending ON raw_video_work(account,producer,complete,retry,fs_id)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS raw_video_sample(account TEXT NOT NULL,producer TEXT NOT NULL,fs_id INTEGER NOT NULL,
                source_key TEXT NOT NULL,ordinal INTEGER NOT NULL,page_key TEXT NOT NULL,evidence TEXT NOT NULL,
                PRIMARY KEY(account,producer,fs_id,source_key,ordinal,page_key)) WITHOUT ROWID""")
        }
        // The current small raster derivative has a separate durable lifetime
        // from the original-video lease and already committed observation pages.
        fun pendingRasterSchema(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE IF NOT EXISTS raw_video_pending_raster(account TEXT NOT NULL,producer TEXT NOT NULL,fs_id INTEGER NOT NULL,
                source_key TEXT NOT NULL,ordinal INTEGER NOT NULL,metadata TEXT NOT NULL,digest TEXT NOT NULL,rgb BLOB NOT NULL,
                PRIMARY KEY(account,producer,fs_id)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS raw_video_temporal_anchor(account TEXT NOT NULL,producer TEXT NOT NULL,fs_id INTEGER NOT NULL,
                source_key TEXT NOT NULL,ordinal INTEGER NOT NULL,body TEXT NOT NULL,digest TEXT NOT NULL,
                PRIMARY KEY(account,producer,fs_id)) WITHOUT ROWID""")
        }
        fun temporalAnchor(account:String,member:Member,producer:String):NexusE08TemporalApertures.Anchor?=
            readableDatabase.rawQuery("SELECT body,digest FROM raw_video_temporal_anchor WHERE account=? AND producer=? AND fs_id=? AND source_key=?",
                arrayOf(account,producer,member.id.toString(),rawSourceKey(member))).use{r->
                if(!r.moveToFirst())null else runCatching{NexusE08TemporalApertures.restore(JSONObject(r.getString(0)),r.getString(1))}.getOrNull()
            }
        fun pendingRaster(account:String,member:Member,producer:String,prior:RawPosition):NexusRawVideoCheckpoint?{
            val db=readableDatabase
            return db.rawQuery("""SELECT metadata,digest,rgb FROM raw_video_pending_raster
                WHERE account=? AND producer=? AND fs_id=? AND source_key=? AND ordinal=?""",
                arrayOf(account,producer,member.id.toString(),rawSourceKey(member),prior.next.toString())).use{r->
                if(!r.moveToFirst())null else runCatching{
                    NexusRawVideoCheckpoint.restore(JSONObject(r.getString(0)),r.getBlob(2),r.getString(1))
                        .also{require(it.samePosition(member.bytes,prior.next,prior.sha,prior.clock,prior.track,prior.frames))}
                }.getOrNull()
            }
        }
        fun retainPendingRaster(account:String,member:Member,producer:String,prior:RawPosition,raster:NexusRawVideoCheckpoint,current:()->Boolean){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                check(current())
                val position=checkNotNull(rawPosition(account,member,producer))
                require(position.next==prior.next&&position.sha==prior.sha&&position.clock==prior.clock&&
                    position.track==prior.track&&position.frames==prior.frames&&position.resume?.toString()==prior.resume?.toString())
                require(raster.samePosition(member.bytes,position.next,position.sha,position.clock,position.track,position.frames))
                pendingRaster(account,member,producer,position)?.let{require(it.digest==raster.digest)}
                db.execSQL("INSERT OR REPLACE INTO raw_video_pending_raster VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf(account,producer,member.id,rawSourceKey(member),raster.ordinal,raster.meta.toString(),raster.digest,raster.rgb))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun rawEdge(account:String,generation:Int,policy:String,producer:String)=readableDatabase.rawQuery(
            "SELECT generation,revision,path,policy FROM raw_video_frontier WHERE account=? AND producer=?",arrayOf(account,producer)).use{
            if(it.moveToFirst()&&it.getInt(0)==generation&&it.getString(3)==policy)Edge(generation,it.getLong(1),it.getString(2),policy,producer)
            else Edge(generation,0,"",policy,producer)
        }
        fun rawAdvance(account:String,edge:Edge,members:List<Member>,current:()->Boolean){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                for(member in members){
                    // An indexed relocation of the same exact remote
                    // revision refreshes the locator without losing any
                    // sampled-frame or partially committed model page.
                    db.execSQL("UPDATE raw_video_work SET member=? WHERE account=? AND producer=? AND fs_id=? AND source_key=?",
                        arrayOf(member.json().toString(),account,edge.producer,member.id,rawSourceKey(member)))
                    db.execSQL("""INSERT INTO raw_video_work(account,producer,fs_id,member,source_key) VALUES(?,?,?,?,?)
                    ON CONFLICT(account,producer,fs_id) DO UPDATE SET member=excluded.member,source_key=excluded.source_key,
                    next_ordinal=0,retry=0,complete=0,original_sha=NULL,clock=NULL,track=NULL,frame_count=NULL,resume=NULL
                    WHERE source_key<>excluded.source_key""",arrayOf(account,edge.producer,member.id,member.json().toString(),rawSourceKey(member)))
                    db.execSQL("DELETE FROM raw_video_pending_raster WHERE account=? AND producer=? AND fs_id=? AND source_key<>?",
                        arrayOf(account,edge.producer,member.id,rawSourceKey(member)))
                    db.execSQL("DELETE FROM raw_video_temporal_anchor WHERE account=? AND producer=? AND fs_id=? AND source_key<>?",
                        arrayOf(account,edge.producer,member.id,rawSourceKey(member)))
                }
                check(current())
                db.execSQL("INSERT OR REPLACE INTO raw_video_frontier VALUES(?,?,?,?,?,?)",
                    arrayOf(account,edge.producer,edge.generation,edge.revision,edge.path,edge.policy))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun rawNext(account:String,producer:String,now:Long)=readableDatabase.rawQuery(
            "SELECT member FROM raw_video_work WHERE account=? AND producer=? AND complete=0 AND retry<=? ORDER BY retry,fs_id LIMIT 1",
            arrayOf(account,producer,now.toString())).use{if(it.moveToFirst())Member.from(JSONObject(it.getString(0)))else null}
        data class RawPosition(val next:Long,val sha:String?,val clock:String?,val track:Int?,val frames:Long?,val resume:JSONObject?)
        fun rawPosition(account:String,member:Member,producer:String):RawPosition?=readableDatabase.rawQuery(
            """SELECT next_ordinal,original_sha,clock,track,frame_count,resume FROM raw_video_work
                WHERE account=? AND producer=? AND fs_id=? AND source_key=? AND complete=0""",
            arrayOf(account,producer,member.id.toString(),rawSourceKey(member))).use{r->
                if(!r.moveToFirst())null else RawPosition(r.getLong(0),if(r.isNull(1))null else r.getString(1),
                    if(r.isNull(2))null else r.getString(2),if(r.isNull(3))null else r.getInt(3),
                    if(r.isNull(4))null else r.getLong(4),if(r.isNull(5))null else JSONObject(r.getString(5)))
            }
        fun rawRetry(account:String,member:Member,producer:String,retry:Long,retired:Boolean=false){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("UPDATE raw_video_work SET retry=?,complete=? WHERE account=? AND producer=? AND fs_id=? AND source_key=?",
                    arrayOf(retry,if(retired)1 else 0,account,producer,member.id,rawSourceKey(member)))
                if(retired){
                    db.execSQL("DELETE FROM raw_video_pending_raster WHERE account=? AND producer=? AND fs_id=? AND source_key=?",
                        arrayOf(account,producer,member.id,rawSourceKey(member)))
                    db.execSQL("DELETE FROM raw_video_temporal_anchor WHERE account=? AND producer=? AND fs_id=? AND source_key=?",
                        arrayOf(account,producer,member.id,rawSourceKey(member)))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun rawEarliest(account:String,producer:String):Long?=readableDatabase.rawQuery(
            "SELECT MIN(retry) FROM raw_video_work WHERE account=? AND producer=? AND complete=0",arrayOf(account,producer)).use{
                if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null
            }
        fun rawSave(account:String,member:Member,producer:String,prior:RawPosition,sha:String,clock:String,track:Int,frames:Long,
                    next:Long,receipt:JSONObject,page:JSONObject?,finished:Boolean,anchor:NexusE08TemporalApertures.Anchor?,
                    previousAnchor:String?,current:()->Boolean){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                check(current())
                val position=checkNotNull(rawPosition(account,member,producer))
                require(position.next==prior.next&&position.sha==prior.sha&&position.clock==prior.clock&&
                    position.track==prior.track&&position.frames==prior.frames&&
                    (position.resume?.toString()==prior.resume?.toString()))
                if(position.sha!=null)require(position.sha==sha&&position.clock==clock&&position.track==track&&position.frames==frames)
                val pageKey=if(page==null)"geometry-only" else p.digest(JSONObject().put("query",page.getString("queryDigest"))
                    .put("generation",page.getLong("generation")).put("after",page.getString("after")).put("through",page.getString("through")))
                db.execSQL("INSERT OR REPLACE INTO raw_video_sample VALUES(?,?,?,?,?,?,?)",
                    arrayOf(account,producer,member.id,rawSourceKey(member),prior.next,pageKey,receipt.toString()))
                val resume=page?.takeUnless{it.optBoolean("finished")}
                val advanced=if(resume!=null)prior.next else next
                db.execSQL("""UPDATE raw_video_work SET next_ordinal=?,retry=?,complete=?,original_sha=?,clock=?,track=?,frame_count=?,resume=?
                    WHERE account=? AND producer=? AND fs_id=? AND source_key=?""",
                    arrayOf<Any?>(advanced,if(resume!=null)System.currentTimeMillis()+60_000L else 0L,
                        if(finished&&resume==null)1 else 0,sha,clock,track,frames,resume?.toString(),
                        account,producer,member.id,rawSourceKey(member)))
                if(resume==null){
                    db.execSQL("DELETE FROM raw_video_pending_raster WHERE account=? AND producer=? AND fs_id=? AND source_key=? AND ordinal=?",
                        arrayOf(account,producer,member.id,rawSourceKey(member),prior.next))
                    // Only the acknowledged last semantic page may move
                    // the temporal anchor. An interrupted or superseded
                    // page cannot publish a correspondence twice.
                    if(anchor!=null)require(anchor.ordinal==prior.next&&
                        temporalAnchor(account,member,producer)?.digest==previousAnchor)
                    // A completed ordinary frame outside the learning window
                    // breaks temporal adjacency, but never blocks its receipt.
                    if(finished||anchor==null)db.execSQL("DELETE FROM raw_video_temporal_anchor WHERE account=? AND producer=? AND fs_id=? AND source_key=?",
                        arrayOf(account,producer,member.id,rawSourceKey(member)))
                    else db.execSQL("INSERT OR REPLACE INTO raw_video_temporal_anchor VALUES(?,?,?,?,?,?,?)",
                        arrayOf(account,producer,member.id,rawSourceKey(member),anchor.ordinal,anchor.body.toString(),anchor.digest))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun next(account:String,producer:String,now:Long)=readableDatabase.rawQuery(
            "SELECT member FROM work WHERE account=? AND producer=? AND state IN ('pending','partial') AND retry<=? ORDER BY retry,fs_id LIMIT 1",
            arrayOf(account,producer,now.toString())).use{if(it.moveToFirst())Member.from(JSONObject(it.getString(0)))else null}
        fun previous(account:String,member:Member,producer:String):JSONObject?=readableDatabase.rawQuery(
            "SELECT evidence FROM work WHERE account=? AND fs_id=? AND source_key=? AND producer=?",
            arrayOf(account,member.id.toString(),p.digest(member.json()),producer)).use{
            if(it.moveToFirst()&&!it.isNull(0))JSONObject(it.getString(0))else null
        }
        fun finish(account:String,member:Member,producer:String,state:String,retry:Long=0,evidence:JSONObject?=null){
            val row=ContentValues().apply{put("state",state);put("retry",retry)
                if(evidence!=null)put("evidence",evidence.toString()) else if(state=="retired")putNull("evidence")}
            val db=writableDatabase
            if(state!="retired"){
                check(db.update("work",row,"account=? AND fs_id=? AND source_key=? AND producer=?",
                    arrayOf(account,member.id.toString(),p.digest(member.json()),producer))==1)
                if(state=="observed"&&evidence!=null){
                    queuePreference(db,account,member,producer,evidence)
                    invalidateJunkStudyIfLabelled(db,account,member.id,profileForEvidence(evidence))
                    val scope=evidence.optJSONObject("identity")?.optJSONObject("trackScope")
                    val profile=when(scope?.optInt("audioTracks",-1)){
                        0->"silent"
                        1->if(evidence.optJSONObject("identity")?.optJSONObject("audioStudy")!=null)"audio-visual" else null
                        else->null
                    }
                    if(profile!=null)db.execSQL("INSERT OR IGNORE INTO video_junk_profile_dirty(account,profile,producer,fs_id) VALUES(?,?,?,?)",arrayOf(account,profile,producer,member.id))
                }
            }else{
                db.beginTransaction();try{
                    check(db.update("work",row,"account=? AND fs_id=? AND source_key=? AND producer=?",
                        arrayOf(account,member.id.toString(),p.digest(member.json()),producer))==1)
                    deleteStudy(db,account,member,producer);db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
        }
        fun earliest(account:String,producer:String):Long?=readableDatabase.rawQuery(
            "SELECT MIN(retry) FROM work WHERE account=? AND producer=? AND state IN ('pending','partial')",arrayOf(account,producer)).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null
        }
    }

    /** Publication and verified reviewed source custody for training/held
     * independence only. No subject labels, search terms or source
     * preference scores enter either temporal or Junk feature models. */
    private fun knownVideoSourceFamilyPins(c:Context,source:String,bytes:Long,signal:CancellationSignal):JSONArray? = try{
        signal.throwIfCanceled()
        require(p.sha.matches(source)&&bytes>0)
        val linked=com.ailm.android.runtime.StandaloneRuntime.e08ReviewSourceFamily(source)
        val publications=NexusDownloadV11Store(c).use{it.ordinaryArtworkPublications(source,bytes)}
        val values=(listOf(source,linked)+publications.map{it.publication}).distinct().sorted()
        require(values.all(p.sha::matches));signal.throwIfCanceled()
        JSONArray(values)
    }catch(cancel:OperationCanceledException){throw cancel}
    catch(_:Exception){signal.throwIfCanceled();null}
    private fun familyPinDigest(pins:JSONArray)=p.digest(pins.toString())

    private fun seconds(position:JSONObject):Double{
        val denominator=position.getLong("denominator");require(denominator>0)
        return (position.getLong("numerator").toDouble()/denominator).also{require(it.isFinite())}
    }
    private fun change(a:JSONObject,b:JSONObject):Double{
        if(a.getJSONObject("frameWitness").getString("frameRasterSha256")==b.getJSONObject("frameWitness").getString("frameRasterSha256"))return 0.0
        val x=a.getJSONArray("pooledFeatureMean");val y=b.getJSONArray("pooledFeatureMean")
        require(x.length()>0&&x.length()==y.length())
        var diff=0.0;var norm=0.0
        for(i in 0 until x.length()){
            val u=x.getDouble(i);val v=y.getDouble(i);require(u.isFinite()&&v.isFinite())
            val scale=maxOf(kotlin.math.abs(u),kotlin.math.abs(v),1e-12)
            val uu=u/scale;val vv=v/scale
            diff+=(uu-vv)*(uu-vv);norm+=uu*uu+vv*vv
        }
        // Bounded numerical endpoint change, *not* semantic uncertainty.
        return kotlin.math.sqrt(diff/maxOf(norm,1e-12)).coerceIn(0.0,2.0)
    }
    private fun physical(witness:JSONObject):JSONObject?{
        val value=witness.optJSONObject("physicalObservations")?:return null
        val extent=witness.getJSONArray("extent")
        val n=Math.multiplyExact(extent.getLong(0),extent.getLong(1))
        require(value.getString("schema")=="asterion.presented-frame-physical-observation/1"&&
            value.getString("frameRasterSha256")==witness.getString("frameRasterSha256")&&value.getLong("pixelCount")==n&&
            value.getBoolean("fullSelectedFrameObserved")&&!value.getBoolean("wholeVideoCoverage")&&!value.getBoolean("audioObserved")&&
            !value.getBoolean("junkClassification")&&!value.getBoolean("deletionAuthority")&&
            value.getLong("nearBlackRgbPixels") in 0L..n&&value.getLong("opaquePixels") in 0L..n&&
            value.getLong("matchingFirstRgbaPixels") in 1L..n&&
            value.getBoolean("uniformRgba")==(value.getLong("matchingFirstRgbaPixels")==n)&&
            value.getInt("encodedLumaMinimum") in 0..255&&value.getInt("encodedLumaMaximum") in value.getInt("encodedLumaMinimum")..255&&
            value.getDouble("encodedLumaMean").let{it.isFinite()&&it in 0.0..255.0}&&
            value.getDouble("encodedLumaVariance").let{it.isFinite()&&it>=0.0})
        return value
    }
    private fun physicalGapPriority(left:JSONObject,right:JSONObject,span:Double,ordinalGap:Long):Double{
        if(ordinalGap<=1)return 0.0
        val a=physical(left.getJSONObject("frameWitness"))?:return 0.0
        val z=physical(right.getJSONObject("frameWitness"))?:return 0.0
        fun black(w:JSONObject)=w.getLong("nearBlackRgbPixels")==w.getLong("pixelCount")
        val target=when{
            black(a)!=black(z)||a.getBoolean("uniformRgba")!=z.getBoolean("uniformRgba")->CHANGE_SECONDS
            else->return 0.0
        }
        return (span/target).let{if(it>1.0)it else 0.0}
    }
    private fun checkedMoments(value:JSONObject,frame:JSONObject,previous:JSONObject?,producer:String):JSONObject{
        val witness=frame.getJSONObject("frameWitness")
        require(value.getString("schema")=="asterion.e08-temporal-residual-moments/1"&&value.getString("edition")==producer&&
            value.getString("originalSha256")==witness.getString("originalSha256")&&
            value.getString("frameClockDigest")==witness.getString("frameClockDigest")&&value.getInt("track")==witness.getInt("track")&&
            value.getInt("dimension")==frame.getJSONArray("pooledFeatureMean").length()&&
            value.getLong("n")==Math.addExact(previous?.getLong("n")?:0L,1L)&&
            !value.getBoolean("semanticCalibration")&&!value.getBoolean("canonicalWrite"))
        return value
    }
    private fun priority(span:Double,drive:Double,ordinalGap:Long):Double{
        if(ordinalGap<=1)return 0.0
        val target=EXPLORATION_SECONDS/(1.0+drive/CHANGE_DISTANCE*EXPLORATION_SECONDS/CHANGE_SECONDS)
        return (span/maxOf(CHANGE_SECONDS,target)).let{if(it>1.0)it else 0.0}
    }
    private fun prediction(model:JSONObject?,duration:Double,endpoint:Double):Double{
        val beta=model?.optJSONArray("coefficients")?:return 0.0
        require(model.getBoolean("acceptedForSampling")&&beta.length()==3)
        return 2.0*(beta.getDouble(0)+beta.getDouble(1)*duration+beta.getDouble(2)*endpoint/2.0).coerceIn(0.0,1.0)
    }
    private fun suitable(contract:JSONObject):Boolean{
        val inputs=contract.optJSONObject("inputs")?:return false
        val outputs=contract.optJSONObject("outputs")?:return false
        return setOf("nativeInputs","frame","resourceLimits","instruction","regionMeasurement").all(inputs::has)&&
            outputs.optJSONObject("frameWitness")?.optString("semantic_id")=="asterion:recognition/authenticated-video-frame"&&
            setOf("rawPerception","measuredRegions","calibration","semanticSceneAcceptance","wholeVideoClassification","identityClaim","canonicalWrite").all(outputs::has)
    }
    private fun retained(c:Context,signal:CancellationSignal):Observer?{
        val store=NexusIntegratedExecutables
        val pin=store.coreRecognitionPin(c)?:return null
        val edition=try{store.retained(c,pin)}catch(failure:Exception){
            signal.throwIfCanceled()
            store.reopenSavedGeneralEdition(c,"E08",signal)?.takeIf{it.binding==pin&&!it.candidate}?:return null
        }
        if(edition.candidate||edition.binding!=pin)return null
        store.ordinaryOpening(c,pin,signal)
        capability?.takeIf{it.pin==pin&&it.manifest==edition.manifest}?.let{return it.observer}
        val observer=NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",edition.manifest).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&
                manifest.getString("profile")=="E08"&&manifest.getString("manifestChunk")==edition.manifest)
            val exports=manifest.getJSONObject("exports")
            val candidates=exports.keys().asSequence().filter{it.startsWith("observe/video-frame/")}.filter{name->
                val id=exports.getJSONObject(name).getString("object")
                val answer=JSONObject(native.request(query("get").put("kind","mechanisms").put("id",id).put("limit",1).toString()))
                val rows=answer.getJSONArray("records");require(answer.getBoolean("complete")&&rows.length()==1)
                val entry=rows.getJSONObject(0);require(entry.getString("id")==id)
                suitable(entry.getJSONObject("payload").getJSONObject("contract"))
            }.toList()
            // Explicit main acquired topology if present; never guess among
            // otherwise ambiguous alternative resource profiles.
            (candidates.singleOrNull()?:candidates.singleOrNull{it=="observe/video-frame/main"})?.let{Observer(pin,it,edition.manifest)}
        }
        capability=Capability(pin,edition.manifest,observer)
        c.getSharedPreferences("nexus_e08_frame_capability_v1",Context.MODE_PRIVATE).edit()
            .putString("edition",pin.sha).putString("revision",pin.revision)
            .putString("state",if(observer==null)"signed-frame-export-unavailable" else "signed-frame-export-present")
            .putString("operation",observer?.operation.orEmpty()).apply()
        return observer
    }

    private fun current(c:Context,observer:Observer,signal:CancellationSignal){
        signal.throwIfCanceled()
        check(NexusIntegratedExecutables.coreRecognitionPin(c)==observer.pin){"Selected E08 edition changed"}
        NexusIntegratedExecutables.ordinaryOpening(c,observer.pin,signal)
    }
    private fun resourceLimits(admission:NexusNativeTaskOptions.Admission,bytes:Long):JSONObject{
        require(bytes>0&&bytes<=admission.maximumScratchStorageBytes)
        return NexusVideoSourceLimits.forBudget(bytes,admission.resources)
    }
    private fun importRead(c:Context,observer:Observer,member:Member,account:String,source:File,sha:String,
                           signal:CancellationSignal,active:()->Boolean,store:Store,prior:JSONObject?,cohortCurrent:(Member)->Boolean,allCohortCurrent:(List<Member>)->Boolean,verifyCurrent:()->Unit){
        current(c,observer,signal)
        val edition=NexusIntegratedExecutables.retained(c,observer.pin);require(!edition.candidate)
        val pin=observer.pin
        val admission=edition.admission
        val limits=resourceLimits(admission,member.bytes)
        val scratch=minOf(admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.noBackupFilesDir)/2L)
        require(scratch>=member.bytes){"Free space required for the authorized temporary native decoder"}
        val options=p.copy(admission.trust).put("compute",true).put("edit",false).put("revision",pin.revision)
            .put("preservedBaselineSha256",pin.sha).put("mediaScratchBytes",scratch)
            .put("budget",NexusNativeTaskOptions.acquisitionBudget(admission))
        NexusNativeHost.initialize(c);NexusNativeHost.configureTrustedCompute(c,options,admission)
        val mime=FgTeraboxClient.mime(member.path)
        NativePackage.openEmbedded(NexusIntegratedExecutables.file(c,pin,signal),options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                val cap=JSONObject(native.request("""{"method":"capabilities"}"""))
                require(cap.getString("authority")=="Authorized"&&cap.getBoolean("compute")&&cap.getString("profile")=="E08")
                val imported=JSONObject(native.request(JSONObject().put("method","nativeImport").put("path",source.path)
                    .put("mime",mime).put("filename","original-video-observation").put("purpose","Core exact scoped sampled video observation")
                    .put("maximumBytes",member.bytes).put("expectedBytes",member.bytes).put("expectedSha256",sha).toString()))
                require(imported.getString("state")=="observed_input"&&imported.getString("sha256")==sha&&imported.getLong("size")==member.bytes)
                try{
                    val handle=p.copy(imported)
                    fun nativeQuery(operation:String)=p.copy(limits).put("method","nativeQuery").put("operation",operation)
                        .put("namespace",imported.getString("namespace")).put("revision",imported.getString("revision"))
                        .put("id",imported.getString("object")).also{q->
                            for(field in listOf("lease","lease_epoch","generation","selector","binding"))
                                if(imported.has(field)&&!imported.isNull(field))q.put(field,imported.get(field))
                        }
                    val describe=JSONObject(native.request(nativeQuery("conditionVideo").put("mode","describe")
                        .put("platformVideoDecode",true).toString()))
                    require(describe.getString("sourceSha256")==sha)
                    val graph=describe.getJSONObject("native")
                    require(graph.getString("implementation")=="android-platform-video-presentation-window")
                    val track=graph.getJSONObject("source").getInt("track")
                    val count=graph.getLong("frameCount")
                    val clock=graph.getString("frameClockDigest")
                    val positions=describe.getJSONArray("positions")
                    val extent=JSONArray(listOf(graph.getInt("height"),graph.getInt("width")))
                    require(count>0&&count==positions.length().toLong()&&p.sha.matches(clock))
                    val identity=JSONObject().put("schema","nexus.e08-video-sample-set/2").put("source",member.json())
                        .put("account",account).put("originalSha256",sha).put("originalBytes",member.bytes)
                        .put("producer",observer.key).put("producerRevision",pin.revision).put("operation",observer.operation)
                        .put("frameClockDigest",clock).put("track",track).put("frameCount",count)
                        .put("sourceExtent",extent).put("samplingPolicy",POLICY)
                        .put("explorationIntervalSeconds",EXPLORATION_SECONDS).put("minimumChangeIntervalSeconds",CHANGE_SECONDS)
                        .put("wholeVideoClassification",false).put("independentlyCalibrated",false)
                    val trackScope=try{
                        val extractor=android.media.MediaExtractor()
                        try{
                            extractor.setDataSource(source.path)
                            var audio=0;var video=0;var other=0;var audioTrack=-1
                            for(i in 0 until extractor.trackCount){
                                signal.throwIfCanceled()
                                val mime=extractor.getTrackFormat(i).getString("mime").orEmpty()
                                when{mime.startsWith("audio/")->{audio++;audioTrack=i};mime.startsWith("video/")->video++;else->other++}
                            }
                            require(track in 0 until extractor.trackCount&&extractor.getTrackFormat(track).getString("mime").orEmpty().startsWith("video/"))
                            JSONObject().put("schema","nexus.exact-video-track-census/1").put("originalSha256",sha).put("selectedTrack",track)
                                .put("audioTracks",audio).put("videoTracks",video).put("otherTracks",other).put("selectedAudioTrack",if(audio==1)audioTrack else JSONObject.NULL)
                        }finally{extractor.release()}
                    }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
                    if(trackScope!=null)identity.put("trackScope",trackScope)
                    // Retain exact prior compact observation on the same
                    // authenticated source/track. No audio bytes are retained.
                    prior?.optJSONObject("identity")?.optJSONObject("audioStudy")?.takeIf{audio->
                        audio.optString("schema")==NexusVideoAudioStudy.SCHEMA&&audio.optString("originalSha256")==sha&&
                            audio.optLong("originalBytes")==member.bytes&&audio.optInt("track",-1)==trackScope?.optInt("selectedAudioTrack",-2)
                    }?.let{identity.put("audioStudy",it)}
                    verifyCurrent()
                    fun residual(mode:String,fields:JSONObject):JSONObject=JSONObject(native.request(fields
                        .put("method","nativeRecognitionConcepts").put("mode",mode).put("expected",pin.revision)
                        .put("edition",observer.key).toString()))
                    // Rotate the compact exact-source population window by
                    // target original, with one time/work quantum rather than
                    // a permanent population-size ceiling. No original media
                    // is acquired or re-decoded for fitting.
                    fun fitPopulation():Pair<JSONObject?,List<Member>>{
                        val population=JSONArray();val sourceMembers=mutableListOf<Member>();val seen=hashSetOf(sha)
                        val basis=JSONArray()
                        // Publication identity is used only to keep known
                        // alternate encodes/reposts together in assessment.
                        // Exact retained source receipts, never inferred tags
                        // or current predicted semantic associations.
                        val familyCache=HashMap<String,JSONArray?>()
                        fun pins(source:String,bytes:Long):JSONArray?{
                            if(familyCache.containsKey(source))return familyCache[source]
                            val result=knownVideoSourceFamilyPins(c,source,bytes,signal)
                            familyCache[source]=result;return result
                        }
                        val targetPins=pins(sha,member.bytes)?:return null to emptyList<Member>()
                        val admittedPopulationBytes=admission.resources.getLong("memory_bytes")/64
                        var populationBytes=0L
                        val fitStart=android.os.SystemClock.elapsedRealtime()
                        // Locality complements, never replaces, the ordinary
                        // diverse held-source population. Rank candidate donors
                        // by the actual pooled native frame representation and
                        // observed dispersion; reserve half of the fit budget
                        // for independent global exploration.
                        val targetAppearance=runCatching{store.appearance(account,member,observer.key)?.takeIf{it.count>=3}}.getOrNull()
                        if(targetAppearance!=null)try{
                            val descriptor=targetAppearance.descriptor()
                            val bands=NexusVideoAppearanceContext.bands(descriptor)
                            val shortlist=java.util.PriorityQueue<Pair<Double,Store.Cohort>>(
                                compareByDescending<Pair<Double,Store.Cohort>>{it.first}.thenByDescending{it.second.study})
                            val localStart=store.contextCursor(account,member,observer.key,"local",sha)
                            var localCursor=localStart;var localWrapped=false
                            while(active()&&android.os.SystemClock.elapsedRealtime()-fitStart<700L){
                                val page=store.contextPage(account,observer.key,bands,localCursor,32)
                                if(page.isEmpty()){
                                    if(localWrapped)break
                                    localWrapped=true;localCursor="";continue
                                }
                                var localStop=false
                                for(candidate in page){
                                    val row=candidate.cohort
                                    if(localWrapped&&row.study>=localStart){localStop=true;break}
                                    if(!active()||android.os.SystemClock.elapsedRealtime()-fitStart>=700L){localStop=true;break}
                                    localCursor=row.study
                                    if(row.sha==sha||candidate.appearance.dimension!=targetAppearance.dimension||candidate.appearance.count<3)continue
                                    val score=NexusVideoAppearanceContext.distance(descriptor,candidate.appearance.descriptor())
                                    shortlist.add(score to row)
                                    // This is a working fit shortlist, not a
                                    // population cap. Keyset discovery rotates
                                    // around each target and global donors remain.
                                    if(shortlist.size>64)shortlist.poll()
                                }
                                if(localStop)break
                            }
                            if(active())store.checkpointContextCursor(account,member,observer.key,"local",localCursor)
                            val localBudget=admittedPopulationBytes/2
                            for((_,row) in shortlist.sortedWith(compareBy<Pair<Double,Store.Cohort>>{it.first}.thenBy{it.second.study})){
                                if(!active()||android.os.SystemClock.elapsedRealtime()-fitStart>=1_000L)break
                                if(row.sha in seen||!cohortCurrent(row.member))continue
                                val groups=pins(row.sha,row.member.bytes)?:continue
                                val source=p.copy(row.moments).put("sourceFamilyPins",groups)
                                val bytes=p.utf8(source.toString()).size.toLong()
                                if(bytes>localBudget-populationBytes)continue
                                populationBytes+=bytes;seen.add(row.sha);population.put(source);sourceMembers.add(row.member)
                                basis.put(JSONObject().put("sourceSha256",row.sha).put("study",row.study).put("momentsSha256",p.digest(row.moments))
                                    .put("knownSourceFamilyPinDigest",p.digest(groups.toString()))
                                    .put("acquisitionContext","observed-native-appearance-neighbor"))
                            }
                        }catch(failure:Exception){
                            if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                            // Optional locality must not prevent the already
                            // established diverse exact-source fit.
                        }
                        val globalStart=store.contextCursor(account,member,observer.key,"global",sha)
                        var cursor=globalStart;var wrapped=false
                        while(active()&&android.os.SystemClock.elapsedRealtime()-fitStart<2_000L){
                            val page=store.calibrationPage(account,observer.key,cursor,64)
                            if(page.isEmpty()){
                                if(wrapped)break
                                wrapped=true;cursor="";continue
                            }
                            var stop=false
                            for(row in page){
                                if(wrapped&&row.study>=globalStart){stop=true;break}
                                if(!active()||android.os.SystemClock.elapsedRealtime()-fitStart>=2_000L){stop=true;break}
                                cursor=row.study
                                if(row.sha in seen||!cohortCurrent(row.member))continue
                                val groups=pins(row.sha,row.member.bytes)?:continue
                                val source=p.copy(row.moments).put("sourceFamilyPins",groups)
                                val bytes=p.utf8(source.toString()).size.toLong()
                                if(bytes>admittedPopulationBytes-populationBytes){stop=true;break}
                                populationBytes+=bytes
                                seen.add(row.sha);population.put(source);sourceMembers.add(row.member)
                                basis.put(JSONObject().put("sourceSha256",row.sha).put("study",row.study).put("momentsSha256",p.digest(row.moments))
                                    .put("knownSourceFamilyPinDigest",p.digest(groups.toString())))
                            }
                            if(stop)break
                        }
                        if(active())store.checkpointContextCursor(account,member,observer.key,"global",cursor)
                        var model=if(population.length()<4)null else try{
                            residual("temporalResidualFit",JSONObject().put("targetOriginalSha256",sha).put("targetSourceFamilyPins",targetPins).put("sources",population))
                                .takeIf{it.getString("schema")=="asterion.e08-temporal-residual-fit/1"&&it.getString("edition")==observer.key&&
                                    !it.getBoolean("semanticCalibration")&&!it.getBoolean("nearAliasIndependenceEstablished")&&!it.getBoolean("canonicalWrite")&&
                                    it.getBoolean("acceptedForSampling")&&it.getString("targetOriginalSha256")==sha&&
                                    it.opt("knownPublicationFamilySeparate")==true&&it.optInt("heldRegressedSources",-1)==0}
                                ?.put("exactObservedSourceBasisSha256",p.digest(basis.toString()))
                                ?.put("exactObservedSourceBasisCount",basis.length())
                                ?.put("targetKnownSourceFamilyPinDigest",p.digest(targetPins.toString()))
                                ?.put("appearanceConditionedDonors",targetAppearance!=null&&
                                    (0 until basis.length()).any{basis.getJSONObject(it).has("acquisitionContext")})
                                ?.put("semanticSimilarityAccepted",false)
                        }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
                        if(model!=null&&!allCohortCurrent(sourceMembers))model=null
                        return model to sourceMembers.toList()
                    }
                    fun recognitionEnabled()=NexusAutomationPolicy.enabled(c,Feature.RECOGNITION)
                    val initialFit=if(recognitionEnabled())fitPopulation().takeIf{recognitionEnabled()}?: (null to emptyList<Member>())
                        else null to emptyList<Member>()
                    var model=initialFit.first
                    var sourceMembers=initialFit.second
                    var contextFitAttempted=runCatching{store.appearance(account,member,observer.key)?.count?.let{it>=3}==true}.getOrDefault(true)
                    store.prepareStudy(account,member,observer.key,identity,prior,model)
                    val start=android.os.SystemClock.elapsedRealtime()
                    var progressed=false
                    while(true){
                        // A rights/revision correction invalidates transfer at
                        // the next actual observation, not after a full pass.
                        if(model!=null&&(!recognitionEnabled()||!allCohortCurrent(sourceMembers))){
                            model=null
                            store.prepareStudy(account,member,observer.key,identity,store.previous(account,member,observer.key),null)
                        }
                        val ordinal=store.nextOrdinal(account,member,observer.key,count,positions)?:break
                        // A scheduling quantum, not a permanent sample ceiling.
                        // Always offer one progress step per visit. Pending
                        // intervals survive this session and resume later.
                        if(progressed&&android.os.SystemClock.elapsedRealtime()-start>=SLICE_MS)break
                        if(!active())throw InterruptedIOException("Video frame observation paused")
                        current(c,observer,signal)
                        val frame=JSONObject().put("originalSha256",sha).put("originalBytes",member.bytes)
                            .put("frameCount",count).put("frameClockDigest",clock).put("track",track)
                            .put("ordinal",ordinal).put("extent",extent).put("presentationTime",positions.getJSONObject(ordinal.toInt()))
                        val input=JSONObject().put("nativeInputs",JSONObject().put("source",JSONArray().put(handle)))
                            .put("frame",frame).put("resourceLimits",limits)
                            .put("instruction","Observe the selected video presentation frame without asserting whole-video identity or classification.")
                            .put("regionMeasurement",JSONObject.NULL)
                        val reply=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",observer.operation)
                            .put("revision",pin.revision).put("inputs",input).toString()))
                        require(reply.getString("namespace")==pin.namespace&&reply.getString("revision")==pin.revision)
                        val value=reply.getJSONObject("result")
                        val sample=compact(value,frame)
                        current(c,observer,signal)
                        val selected=NexusCloudIdentity.selected(c,member.uri(account))
                        check(member.matches(selected)&&selected.account==account&&active())
                        verifyCurrent()
                        val bracket=store.bracket(account,member,observer.key,ordinal)
                        val moments=if(bracket==null||!recognitionEnabled())null else try{
                            val previous=store.temporalMoments(account,member,observer.key)
                            checkedMoments(residual("temporalResidualObserve",JSONObject().put("left",bracket.first).put("middle",sample)
                                .put("right",bracket.second).put("prior",previous?:JSONObject.NULL)),sample,previous,observer.key)
                        }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
                        verifyCurrent()
                        val exactModel=model?.takeIf{allCohortCurrent(sourceMembers)}
                        if(model!=null&&exactModel==null){
                            model=null
                            store.prepareStudy(account,member,observer.key,identity,store.previous(account,member,observer.key),null)
                        }
                        val updated=store.recordSample(account,member,observer.key,identity,sample,moments.takeIf{recognitionEnabled()},exactModel?.takeIf{recognitionEnabled()})
                        try{if(recognitionEnabled())store.advanceAppearance(account,member,observer.key,updated,active={active()&&recognitionEnabled()})
                            else store.deferAppearance(account,member,observer.key,updated)}
                        catch(failure:Exception){
                            if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                            runCatching{store.deferAppearance(account,member,observer.key,updated)}
                        }
                        // A new short source can acquire an initial genuine
                        // context within this same session. If the initial
                        // diverse fit failed, offer one locality-assisted
                        // held-source fit instead of waiting for a future
                        // resume. Never replace an accepted fit merely
                        // because a different donor set is available.
                        if(active()&&recognitionEnabled()&&model==null&&!contextFitAttempted&&
                            runCatching{store.appearance(account,member,observer.key)?.count?.let{it>=3}==true}.getOrDefault(false)){
                            contextFitAttempted=true
                            val repaired=fitPopulation()
                            if(repaired.first!=null&&recognitionEnabled()){
                                model=repaired.first;sourceMembers=repaired.second
                                store.prepareStudy(account,member,observer.key,identity,updated,model)
                            }
                        }
                        progressed=true
                    }
                    // Measure the actual single audio track only while the
                    // exact original is already admitted in this session.
                    // Finishing visual study first preserves all evidence if
                    // audio decoding is interrupted or unsupported.
                    if(active()&&trackScope!=null&&trackScope.optInt("audioTracks")==1&&trackScope.optInt("videoTracks")==1&&
                        trackScope.optInt("otherTracks")==0&&!identity.has("audioStudy")&&
                        store.previous(account,member,observer.key)?.optBoolean("completeSamplePolicy")==true){
                        val audio=try{NexusVideoAudioStudy.observe(source,sha,trackScope.getInt("selectedAudioTrack"),signal)}
                        catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
                        if(audio!=null){
                            // Original and selected video PTS remain the
                            // authoritative comparison domain; a differing
                            // track clock must not mean missing audio.
                            val first=seconds(positions.getJSONObject(0))
                            val last=seconds(positions.getJSONObject(count.toInt()-1))
                            val end=seconds(graph.getJSONObject("source").getJSONObject("declaredEnd"))
                            require(end>last)
                            audio.put("videoClockFirstSeconds",first).put("videoClockLastSeconds",last).put("videoClockEndSeconds",end)
                            audio.put("coversObservedVideoClock",audio.getLong("decodedStartPtsUs")/1e6<=first+0.05&&
                                audio.getLong("decodedEndPtsUs")/1e6>=end-0.05)
                            verifyCurrent();identity.put("audioStudy",audio)
                            store.prepareStudy(account,member,observer.key,identity,store.previous(account,member,observer.key),model)
                        }
                    }
                }finally{
                    val released=JSONObject(native.request(JSONObject().put("method","nativeReleaseInput")
                        .put("namespace",imported.getString("namespace")).put("revision",imported.getString("revision")).toString()))
                    require(released.getBoolean("released")&&!released.getBoolean("originalLibraryBytesDeleted"))
                }
            }finally{signal.setOnCancelListener(null)}
        }
    }

    /** Preserve authentic per-sample witness and a compact pooled latent
     * descriptor. Raw numerical outputs are uncalibrated; no labels, scores,
     * identity, quality, preference or automatic deletion are inferred. */
    private fun compact(value:JSONObject,frame:JSONObject):JSONObject{
        require(value.getString("state")=="uncalibrated-sampled-frame-observation"&&
            !value.getBoolean("wholeVideoClassification")&&!value.getBoolean("semanticSceneAcceptance")&&
            !value.getBoolean("identityClaim")&&!value.getBoolean("canonicalWrite"))
        val witness=value.getJSONObject("frameWitness")
        require(witness.getString("schema")=="asterion.authenticated-video-frame/1"&&witness.getBoolean("completeSelectedFrameCoverage")&&
            witness.getBoolean("completeOriginalClockObserved")&&!witness.getBoolean("wholeVideoCoverage")&&!witness.getBoolean("deletionAuthority"))
        for(key in listOf("originalSha256","originalBytes","track","ordinal","frameCount","frameClockDigest","extent","presentationTime"))
            require(p.canonical(witness.get(key))==p.canonical(frame.get(key))){"Actual native frame witness differs"}
        require(p.sha.matches(witness.getString("frameRasterSha256")));physical(witness)
        val features=value.getJSONObject("rawPerception").getJSONObject("features")
        val shape=features.getJSONArray("shape");require(shape.length()==3&&shape.getLong(0)==1L)
        val rows=shape.getInt(1);val width=shape.getInt(2);val values=features.getJSONArray("values")
        require(rows>0&&width>0&&Math.multiplyExact(rows,width)==values.length())
        val means=DoubleArray(width)
        for(i in 0 until values.length()){
            val v=values.getDouble(i);require(v.isFinite());means[i%width]+=v/rows
        }
        require(means.all(Double::isFinite))
        return JSONObject().put("frameWitness",witness).put("projectionCoordinates",value.getJSONObject("projectionCoordinates"))
            .put("rawFeatureShape",shape).put("pooledFeatureMean",JSONArray(means.toList()))
            .put("featureProjection","mean-of-actual-uncalibrated-region-features/1").put("semanticSceneAcceptance",false)
    }

    /** Existing exact cloud selection may read the current producer's
     * coverage summary and, optionally, one explicit page of actual compact
     * frame evidence. No re-observation, raw video, or semantic rating. */
    fun retainedEvidence(c:Context,uri:android.net.Uri,signal:CancellationSignal,afterOrdinal:Long=-1,pageSize:Int=0):JSONObject?{
        val revision=FgTeraboxDocumentsProvider.revisionForUri(uri)?:return null
        val observer=retained(c,signal)?:return null
        val selected=NexusCloudIdentity.selected(c,uri)
        if(revision.md5==null||revision.objectId!=selected.fsId||revision.size!=selected.bytes||
            revision.path!=selected.path||revision.md5!=selected.md5)return null
        current(c,observer,signal)
        val member=Member(selected.path,selected.fsId,selected.bytes,revision.modified,selected.md5)
        return Store(c).use{store->
            store.previous(selected.account,member,observer.key)?.let{summary->
                if(pageSize>0)summary.put("samples",store.samples(selected.account,member,observer.key,afterOrdinal,pageSize))
                summary
            }
        }
    }
    /** Optional owner judgement in an already-present cloud file Review.
     * Exact authenticated whole-source digest and a current sampled study
     * anchor the declaration, not a frame-model automatic label. No
     * personal rating, deletion, move, Review dismissal, or learning
     * acceptance is generated by either explicit answer. */
    data class JunkTarget internal constructor(val remote:NexusCloudOperations.Remote,val memberJson:String?,val sha:String,val producer:String?,
        val studyIdentity:String?,val sourceKey:String,val expectedEvent:String?,val previousJudgement:String?,val fileName:String)
    private fun junkSourceKey(remote:NexusCloudOperations.Remote,sha:String)=p.digest(JSONObject()
        .put("account",remote.account).put("path",remote.path).put("fsId",remote.fsId).put("bytes",remote.bytes)
        .put("md5",remote.md5).put("verifiedOriginalSha256",sha))
    fun prepareOwnerJunkJudgement(c:Context,row:NexusRegistry.OrganizationReview,signal:CancellationSignal):JunkTarget?=
        prepareOwnerJunkJudgement(c,row.account(),row.path(),row.fsId(),row.bytes(),signal)
    private fun prepareOwnerJunkJudgement(c:Context,account:String,path:String,fsId:Long,bytes:Long,signal:CancellationSignal):JunkTarget?{
        signal.throwIfCanceled()
        val remote=NexusCloudOperations.inspect(c,account,path)
        if(remote.fsId!=fsId||remote.bytes!=bytes||!remote.md5.matches(Regex("[a-f0-9]{32}")))return null
        // Explicit owner assessment is independent of model availability.
        // An existing exact verified registration is an admissible source
        // pin even before the first compatible native video observation.
        val registered=NexusCloudIdentity.verifiedRegistration(c,remote)?.sha256
        val observer=try{retained(c,signal)}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
        return Store(c).use{store->
            val member=observer?.let{store.memberForReview(account,fsId,it.key)}?.takeIf{it.matches(remote)}
            val evidence=if(member!=null&&observer!=null)store.previous(account,member,observer.key) else null
            val identity=evidence?.takeIf{it.optLong("observedFrameCount",(it.optJSONArray("samples")?.length()?:0).toLong())>0}?.getJSONObject("identity")
            val studied=if(identity!=null&&member!=null&&observer!=null){
                val selected=NexusCloudIdentity.selected(c,member.uri(account))
                check(member.matches(selected)&&selected.account==account)
                current(c,observer,signal)
                require(identity.getLong("originalBytes")==member.bytes&&identity.getString("producer")==observer.key&&
                    identity.getString("account")==account&&p.same(identity.getJSONObject("source"),member.json()))
                identity.getString("originalSha256")
            }else null
            if(registered!=null&&studied!=null)check(registered==studied){"Verified original and native video study disagree"}
            val sha=(registered?:studied)?.takeIf(p.sha::matches)?:return@use null
            val sourceKey=junkSourceKey(remote,sha)
            val previous=store.junkCurrent(account,sourceKey)
            JunkTarget(remote,if(studied!=null)member?.json()?.toString()else null,sha,if(studied!=null)observer?.key else null,
                identity?.let(p::digest).takeIf{studied!=null},sourceKey,previous?.first,previous?.second,remote.path.substringAfterLast('/'))
        }
    }
    fun recordOwnerJunkJudgement(c:Context,target:JunkTarget,judgement:String,event:String,signal:CancellationSignal){
        Store(c).use{store->
            fun currentTarget(){
                signal.throwIfCanceled()
                val live=NexusCloudOperations.inspect(c,target.remote.account,target.remote.path)
                check(live==target.remote&&junkSourceKey(live,target.sha)==target.sourceKey){"Original video changed before judgement"}
                val registered=NexusCloudIdentity.verifiedRegistration(c,live)?.sha256
                if(registered!=null){check(registered==target.sha);return}
                val member=target.memberJson?.let{Member.from(JSONObject(it))}?:error("Verified video source unavailable")
                val observer=retained(c,signal)?:error("Current native video study unavailable")
                check(observer.key==target.producer)
                val selected=NexusCloudIdentity.selected(c,member.uri(live.account))
                check(member.matches(selected)&&selected.account==live.account)
                current(c,observer,signal)
                val identity=store.previous(live.account,member,observer.key)?.getJSONObject("identity")?:error("Video study changed")
                check(p.digest(identity)==target.studyIdentity&&identity.getString("originalSha256")==target.sha)
            }
            store.recordJunk(target.remote.account,target.sourceKey,target.remote.fsId,target.sha,target.producer,target.studyIdentity,
                target.expectedEvent,judgement,event,::currentTarget)
        }
    }
    /** Fit only after real owner labels and compatible completed visual studies.
     * No media re-opening, no auto-created judgement, no score or deletion.
     * Audio and unobserved temporal interiors are not calibrated by this path. */
    private fun evaluateJunkStudy(c:Context,account:String,profile:String,observer:Observer,store:Store,index:FgTeraboxSearchIndex,
                                  generation:Int,policy:String,signal:CancellationSignal,active:()->Boolean,allowed:(Member)->Boolean):Boolean{
        val epoch=store.junkStudyEpoch(account,profile,observer.key,generation,junkPolicy(policy))?:return true
        val admission=NexusIntegratedExecutables.retained(c,observer.pin).admission
        val allowance=admission.resources.getLong("memory_bytes")/64
        val population=JSONArray();val basis=JSONArray();val cohort=mutableListOf<Store.JunkCohort>()
        var bytes=0L;var after=""
        while(active()){
            val page=store.junkCohortPage(account,observer.key,after)
            if(page.isEmpty())break
            for(row in page){
                signal.throwIfCanceled();after=row.sourceKey
                if(!allowed(row.member)||!index.duplicateMemberCurrent(generation,row.member.path,row.member.id,row.member.bytes,row.member.modified,row.member.md5))continue
                val remote=NexusCloudOperations.Remote(account,row.member.id,row.member.path,row.member.bytes,row.member.md5)
                if(junkSourceKey(remote,row.sha)!=row.sourceKey)continue
                val sample=store.junkCohortSample(row,profile,signal)?:continue
                val pins=knownVideoSourceFamilyPins(c,row.sha,row.member.bytes,signal)?:return false
                sample.put("sourceFamilyPins",pins)
                val size=p.utf8(sample.toString()).size.toLong()
                if(size>allowance-bytes)return false // current memory grant, not a population ceiling
                bytes+=size;population.put(sample);cohort.add(row)
                basis.put(JSONObject().put("event",row.event).put("source",row.sourceKey).put("study",row.study).put("evidence",p.digest(sample))
                    .put("judgement",row.judgement).put("member",row.member.json())
                    .put("sourceSha256",row.sha).put("knownSourceFamilyPinDigest",familyPinDigest(pins)))
            }
        }
        if(!active())return false
        fun valid():Boolean=active()&&cohort.withIndex().all{(i,row)->
            allowed(row.member)&&store.junkCurrent(account,row.sourceKey)==(row.event to row.judgement)&&
                knownVideoSourceFamilyPins(c,row.sha,row.member.bytes,signal)?.let(::familyPinDigest)==basis.getJSONObject(i).getString("knownSourceFamilyPinDigest")
        }&&index.exactVideoStudyCohortCurrent(generation,cohort.map{row->val m=row.member;arrayOf(m.path,m.id.toString(),m.bytes.toString(),m.modified.toString(),m.md5)})
        if(!valid())return false
        val evaluation=if(population.length()==0)JSONObject().put("schema","asterion.e08-video-junk-visual-study/1")
            .put("edition",observer.key).put("state","no-compatible-labelled-studies").put("wholeVideoCalibration",false)
            .put("suggestedJunk",false).put("deletionAuthority",false).put("canonicalWrite",false)
        else NexusPhoneBudget.exclusive(c,signal){
            current(c,observer,signal)
            NexusVisualKnowledge.read(c,observer.pin,signal){native->
                JSONObject(native.request(JSONObject().put("method","nativeRecognitionConcepts").put("mode","videoJunkVisualFit").put("profile",profile)
                    .put("expected",observer.pin.revision).put("edition",observer.key).put("observedMotionAblation",true)
                    .put("sources",population).toString()))
            }
        }
        require(evaluation.getString("schema")=="asterion.e08-video-junk-visual-study/1"&&evaluation.getString("edition")==observer.key&&
            !evaluation.getBoolean("wholeVideoCalibration")&&!evaluation.getBoolean("suggestedJunk")&&!evaluation.getBoolean("deletionAuthority")&&!evaluation.getBoolean("canonicalWrite")&&
            (!evaluation.optBoolean("qualifiedScopedSampleSuggestion")||evaluation.opt("knownPublicationFamilySeparate")==true))
        current(c,observer,signal)
        if(!valid())return false
        evaluation.put("currentSourceBasis",basis)
        store.finishJunkStudy(account,profile,observer.key,generation,junkPolicy(policy),epoch,p.digest(profile+"\u0000"+basis.toString()),evaluation,::valid)
        return true
    }
    private fun allowedJunk(member:Member,roots:List<String>)=roots.none{root->
        root=="/"||member.path==root||member.path.startsWith(root.trimEnd('/')+"/")
    }&&!member.path.startsWith("/Asterion Learning/")&&member.path.split('/').none{it=="Nexus publishing"}
    private fun currentJunkModel(c:Context,store:Store,account:String,profile:String,observer:Observer,index:FgTeraboxSearchIndex,generation:Int,
                                 roots:List<String>,signal:CancellationSignal):Store.JunkModel?{
        val model=store.junkModel(account,profile,observer.key,generation,junkPolicy(JSONArray(roots).toString()))?:return null
        val basis=model.evaluation.getJSONArray("currentSourceBasis")
        if(p.digest(profile+"\u0000"+basis.toString())!=model.basis||model.evaluation.opt("knownPublicationFamilySeparate")!=true)return null
        val members=mutableListOf<Array<String>>()
        for(i in 0 until basis.length()){
            val row=basis.getJSONObject(i);val member=Member.from(row.getJSONObject("member"))
            if(!allowedJunk(member,roots)||store.junkCurrent(account,row.getString("source"))!=(row.getString("event") to row.getString("judgement")))return null
            val pins=knownVideoSourceFamilyPins(c,row.getString("sourceSha256"),member.bytes,signal)?:return null
            if(familyPinDigest(pins)!=row.getString("knownSourceFamilyPinDigest")){
                store.invalidateJunkFamily(account,profile,model.basis);return null
            }
            members.add(arrayOf(member.path,member.id.toString(),member.bytes.toString(),member.modified.toString(),member.md5))
        }
        return model.takeIf{index.exactVideoStudyCohortCurrent(generation,members)}
    }
    private fun suggestJunkSlice(c:Context,account:String,profile:String,observer:Observer,store:Store,index:FgTeraboxSearchIndex,generation:Int,
                                 roots:()->List<String>,signal:CancellationSignal,active:()->Boolean):Boolean{
        val model=currentJunkModel(c,store,account,profile,observer,index,generation,roots(),signal)?:return false
        val next=store.candidatePage(account,observer.key,store.candidateCursor(account,profile,observer.key,model.basis))
        val dirty=store.dirtyCandidates(account,profile,observer.key).filter{d->next.none{it.first.id==d.first.id}}
        if(next.isEmpty()&&dirty.isEmpty())return false
        val start=android.os.SystemClock.elapsedRealtime()
        var processed=0
        NexusPhoneBudget.exclusive(c,signal){
            current(c,observer,signal)
            NexusVisualKnowledge.read(c,observer.pin,signal){native->
                for((advance,page) in listOf(true to next,false to dirty)){
                    for((member,summary) in page){
                        if(!active()||processed>0&&android.os.SystemClock.elapsedRealtime()-start>=2_000L)return@read
                        val allowed=allowedJunk(member,roots())&&index.duplicateMemberCurrent(generation,member.path,member.id,member.bytes,member.modified,member.md5)
                        val candidate=if(allowed)store.candidateSample(account,profile,observer.key,member,summary,signal)else null
                        val pins=candidate?.let{knownVideoSourceFamilyPins(c,it.first.sha,member.bytes,signal)}
                        val deferred=candidate!=null&&pins==null
                        val result=if(candidate==null||pins==null)null else JSONObject(native.request(JSONObject().put("method","nativeRecognitionConcepts")
                            .put("mode","videoJunkVisualSuggest").put("profile",profile).put("expected",observer.pin.revision).put("edition",observer.key)
                            .put("model",model.evaluation).put("source",p.copy(candidate.second).put("sourceFamilyPins",pins)).toString())).also{
                                require(it.getString("schema")=="asterion.e08-silent-video-junk-suggestion/1"&&it.getString("edition")==observer.key&&
                                    !it.getBoolean("deletionAuthority")&&!it.getBoolean("semanticAcceptance")&&!it.getBoolean("wholeVideoClassification"))
                                if(it.getBoolean("suggestedJunk")){
                                    require(it.getString("originalSha256")==candidate.first.sha&&it.getString("study")==candidate.first.study&&
                                        it.opt("knownPublicationFamilySeparate")==true)
                                    it.put("knownSourceFamilyPinDigest",familyPinDigest(pins))
                                }
                            }
                        if(!active()||!store.isJunkBasisCurrent(account,profile,observer.key,model.basis))return@read
                        store.storeSuggestion(account,observer.key,model,member,candidate?.first?.sourceKey.orEmpty(),candidate?.first?.sha.orEmpty(),
                            candidate?.first?.study.orEmpty(),result,advance,deferred)
                        processed++
                    }
                }
            }
        }
        // Whole cohort was authenticated once before this batch; serving
        // checks it again, including rights changes during the batch.
        if(currentJunkModel(c,store,account,profile,observer,index,generation,roots(),signal)?.basis!=model.basis)return false
        return processed>0&&(processed<next.size+dirty.size||next.size==32||dirty.size==32)
    }

    /** Independent evidence in the existing Review workspace, not a file
     * organization case. Exact current owner correction/rights/model/source
     * checking occurs before any retained suggestion is shown. */
    data class JunkSuggestion(val account:String,val path:String,val fsId:Long,val bytes:Long,val md5:String,val sha:String,val basis:String,
                              val observedFraction:Double,val heldPrecisionLower:Double,val profile:String)
    data class JunkQueue(val rows:List<JunkSuggestion>,val count:Long,val anchor:Pair<Long,JunkSuggestion>?=null)
    fun reviewSuggestions(c:Context,accounts:Set<String>,offset:Int,limit:Int,signal:CancellationSignal):List<JunkSuggestion> =
        reviewSuggestionQueue(c,accounts,offset.toLong(),limit,signal,false).rows

    /** Exact count of admitted current suggestions, without accumulating the
     * media or repeating OFFSET scans to determine the total. Count and a
     * bounded page use the same validated membership predicate. */
    fun reviewSuggestionQueue(c:Context,accounts:Set<String>,offset:Long,limit:Int,signal:CancellationSignal,countAll:Boolean=true,anchorKey:String?=null):JunkQueue{
        require(offset>=0&&limit>=0)
        if(accounts.isEmpty())return JunkQueue(emptyList(),0)
        val observer=retained(c,signal)?:return JunkQueue(emptyList(),0)
        val result=mutableListOf<JunkSuggestion>();var skipped=0L
        val seen=hashSetOf<String>()
        var anchor:Pair<Long,JunkSuggestion>?=null
        fun full()=!countAll&&result.size>=limit
        Store(c).use{store->
            for(account in accounts.sorted()){
                val roots=com.ailm.android.runtime.StandaloneRuntime.nexusArtworkCatalogStore().duplicateExcludedPaths(account)
                for(profile in JUNK_PROFILES){
                val firstResult=result.size;val firstSkipped=skipped;val priorAnchor=anchor
                val admitted=mutableListOf<String>()
                try{
                    val provider=FgTeraboxClient.forScope(c,account)
                    FgTeraboxSearchIndex(c,provider,account,null).use{index->
                        val generation=index.artworkIntakeFrontier().generation
                        val model=currentJunkModel(c,store,account,profile,observer,index,generation,roots,signal)?:return@use
                        var after=0L
                        while(!full()){
                            signal.throwIfCanceled()
                            val page=store.suggestions(account,observer.key,model,after,32)
                            if(page.isEmpty())break
                            for(row in page){
                                val m=row.member;after=m.id
                                if(!allowedJunk(m,roots)||!index.duplicateMemberCurrent(generation,m.path,m.id,m.bytes,m.modified,m.md5))continue
                                val value=row.evidence
                                if(!value.optBoolean("suggestedJunk")||value.optString("originalSha256")!=row.sha||value.optString("study")!=row.study)continue
                                val pins=knownVideoSourceFamilyPins(c,row.sha,m.bytes,signal)
                                if(pins==null||value.opt("knownPublicationFamilySeparate")!=true||
                                    familyPinDigest(pins)!=value.optString("knownSourceFamilyPinDigest")){
                                    store.refreshJunkFamilyCandidate(account,profile,observer.key,m.id);continue
                                }
                                val source=account+":"+m.id+":"+row.sha
                                if(!seen.add(source))continue
                                admitted.add(source)
                                val indexInQueue=skipped++
                                if(indexInQueue>=offset&&result.size<limit||anchorKey=="video:"+source){
                                    val candidate=JunkSuggestion(account,m.path,m.id,m.bytes,m.md5,row.sha,model.basis,value.getDouble("observedFraction"),value.getDouble("heldPrecisionLower95"),profile)
                                    if(indexInQueue>=offset&&result.size<limit)result.add(candidate)
                                    if(anchorKey=="video:"+source)anchor=indexInQueue to candidate
                                }
                                if(full())break
                            }
                        }
                        current(c,observer,signal)
                        if(currentJunkModel(c,store,account,profile,observer,index,generation,
                                com.ailm.android.runtime.StandaloneRuntime.nexusArtworkCatalogStore().duplicateExcludedPaths(account),signal)?.basis!=model.basis)
                            error("Junk study revision changed during review")
                    }
                }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){
                    signal.throwIfCanceled()
                    while(result.size>firstResult)result.removeAt(result.lastIndex)
                    skipped=firstSkipped
                    anchor=priorAnchor
                    seen.removeAll(admitted.toSet())
                }
                if(full())break
                }
                if(full())break
            }
        }
        return JunkQueue(result,skipped,anchor)
    }
    data class JunkDecision(val event:String,val account:String,val key:String,val fsId:Long,val sha:String,val judgement:String)
    fun recentJunkDecisions(c:Context,accounts:Set<String>,limit:Int=50):List<JunkDecision>{
        require(limit in 1..250)
        if(!c.applicationContext.getDatabasePath("nexus_e08_video_frame_automation.sqlite").isFile)return emptyList()
        return Store(c).use{it.recentJunk(accounts,limit)}
    }
    fun withdrawJunkDecision(c:Context,decision:JunkDecision,signal:CancellationSignal):Boolean{
        val row=NexusRegistry(c).remote(decision.account,decision.fsId)?:return false
        if(row.sha256!=decision.sha)return false
        val target=prepareOwnerJunkJudgement(c,decision.account,row.path,decision.fsId,row.length,signal)?:return false
        if(target.sourceKey!=decision.key||target.sha!=decision.sha||target.expectedEvent!=decision.event)return false
        recordOwnerJunkJudgement(c,target,"withdrawn",java.util.UUID.randomUUID().toString(),signal)
        return true
    }
    fun dismissJunkSuggestion(c:Context,row:JunkSuggestion,signal:CancellationSignal){
        val target=prepareSuggestedJunkJudgement(c,row,signal)?:error("Exact suggestion source unavailable")
        Store(c).use{it.dismissSuggestion(row.account,target.sourceKey)}
    }
    fun prepareSuggestedJunkJudgement(c:Context,row:JunkSuggestion,signal:CancellationSignal):JunkTarget?{
        val target=prepareOwnerJunkJudgement(c,row.account,row.path,row.fsId,row.bytes,signal)?:return null
        return target.takeIf{it.remote.md5==row.md5&&it.sha==row.sha}
    }
    /** Reuse only compact factual observations already produced by an
     * ordinary exact E08 video study. No media is reopened and no Junk
     * judgement, ownership, suggested score, identity or semantic label
     * becomes owner appreciation. The common predictor independently
     * requires genuine rated cohorts and qualification. */
    private fun transferPreference(c:Context,account:String,observer:Observer,store:Store,row:Store.PreferenceTransfer,
                                   signal:CancellationSignal,valid:()->Boolean):Boolean{
        signal.throwIfCanceled()
        if(!valid())return false
        val summary=row.summary;val member=row.member
        if(p.digest(summary)!=row.basis)return false
        val identity=summary.getJSONObject("identity")
        val sha=identity.getString("originalSha256")
        if(!p.sha.matches(sha)||identity.optString("account")!=account||identity.optString("producer")!=observer.key||
            identity.optLong("originalBytes")!=member.bytes||!p.same(identity.getJSONObject("source"),member.json())||
            !p.sha.matches(identity.optString("frameClockDigest"))||identity.optString("samplingPolicy")!=POLICY||
            !summary.optBoolean("completeSamplePolicy"))return true
        val item=NexusCloudIdentity.verifiedRegistration(c,NexusCloudOperations.Remote(account,member.id,member.path,member.bytes,member.md5))
            ?:return false
        if(item.sha256!=sha||item.length!=member.bytes||!item.mime.startsWith("video/"))return true
        val work=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)?:return false
        if(work.identity!="sha:$sha")return true
        val scope=identity.optJSONObject("trackScope")?:return true
        if(scope.optString("schema")!="nexus.exact-video-track-census/1"||scope.optString("originalSha256")!=sha||
            scope.optInt("videoTracks",-1)!=1||scope.optInt("otherTracks",-1)!=0||
            scope.optInt("selectedTrack",-1)!=identity.optInt("track",-2))return true
        val n=summary.optLong("observedFrameCount",-1)
        val count=identity.optLong("frameCount",-1)
        val physical=summary.optJSONObject("physicalObservations")?:return true
        val maxGap=summary.optDouble("largestObservedEndpointGapSeconds",Double.NaN)
        if(count<2||n<minOf(count,3L)||n>count||physical.optLong("physicallyMeasuredFrameCount",-1)!=n||
            !maxGap.isFinite()||maxGap<0.0||maxGap>EXPLORATION_SECONDS)return true
        val motion=store.preferenceMotion(account,observer.key,row,signal)?:return true
        if(motion.optString("originalSha256")!=sha||motion.optString("frameClockDigest")!=identity.getString("frameClockDigest")||
            motion.optInt("track",-1)!=identity.optInt("track",-2)||!motion.optBoolean("allSampleIntervalsRepresented")||
            motion.optBoolean("unobservedInteriorInferred")||motion.optLong("observedFrameCount")!=n)return true
        fun ratio(key:String)=physical.getLong(key).also{require(it in 0..n)}.toDouble()/n
        val visual=listOf(ratio("uniformObservedFrameCount"),ratio("nearBlackObservedFrameCount"),ratio("distinctObservedRasterCount"),
            motion.getDouble("weightedMeanChange"),motion.getDouble("weightedRmsChange"),motion.getDouble("maximumChange"),
            motion.getDouble("boundedObservedChangeRate"))
        val visualRevision=p.digest(listOf(observer.key,POLICY,"sampled-physical-endpoint-vector/1").joinToString("\u0000"))
        fun retain(space:String,revision:String,values:List<Double>,observation:JSONObject):Boolean{
            if(values.any{!it.isFinite()||it !in 0.0..1.0})return true
            if(!valid())return false
            val current=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)?:return false
            if(current.domain!=work.domain||current.cohort!=work.cohort||current.identity!=work.identity)return false
            if(NexusPersonalUnderstanding.hasRepresentation(c,current,space,revision))return true
            val receipt=p.digest(observation.put("source",sha).put("bytes",member.bytes).put("scope","factual exact source observations, not appreciation")
                .put("sourceIdentity",p.digest(identity)).put("transferredAt",row.stamp)
                .put("vector",p.digest(JSONArray(values).toString())).put("revision",revision))
            NexusPersonalUnderstanding.recordRepresentation(c,current,NexusPersonalUnderstanding.Representation(space,revision,sha,values,receipt),
                "ordinary-video-preference-observation:$receipt:${row.stamp}",row.stamp)
            return true
        }
        if(!retain("nexus.private-e08-video-change",visualRevision,visual,JSONObject().put("summary",p.digest(summary))
                .put("motion",p.digest(motion)).put("sampled",n).put("frameCount",count).put("largestObservedGap",maxGap)
                .put("wholeMotionObserved",false)))return false
        // The independently complete decoded audio aggregate may be reused
        // in a separate comparable bank. No ordered pitch, waveform, event
        // sequence, music structure or protected performance is retained.
        val audio=identity.optJSONObject("audioStudy")
        if(scope.optInt("audioTracks",-1)==1&&audio!=null&&audio.optString("schema")==NexusVideoAudioStudy.SCHEMA&&
            audio.optString("originalSha256")==sha&&audio.optLong("originalBytes")==member.bytes&&
            audio.optInt("track",-1)==scope.optInt("selectedAudioTrack",-2)&&audio.optBoolean("continuousDecodedClock")&&
            audio.optBoolean("inputAndOutputEos")&&audio.optBoolean("declaredDurationAgreement")&&audio.optBoolean("coversObservedVideoClock")){
            val texture=audio.optJSONArray("texture")
            if(texture!=null&&texture.length()==15){
                val values=listOf(audio.getDouble("rms"),audio.getDouble("peak"),audio.getDouble("zeroCrossingFraction"))+
                    List(15){texture.getDouble(it)}
                if(!retain("nexus.private-video-acoustic-texture",p.digest(NexusVideoAudioStudy.SCHEMA+":coarse-texture-vector/1"),
                        values,JSONObject().put("audio",p.digest(audio)).put("completeAcousticAggregate",true)))return false
                // The exact same NexusAcousticTexture 15-dimensional
                // computation as ordinary Audio, only with the independently
                // complete original selected video-audio clock admitted above.
                if(!retain(NexusPersonalAcousticPreference.TEXTURE_SPACE,NexusPersonalAcousticPreference.TEXTURE_REVISION,
                        List(15){texture.getDouble(it)},JSONObject().put("audio",p.digest(audio)).put("completeAcousticTexture",true)
                            .put("selectedAudioTrack",scope.getInt("selectedAudioTrack"))
                            .put("sharedMeasurement","NexusAcousticTexture")))return false
            }
        }
        NexusPreferenceEvidence.markLibraryChanged(c,sha)
        return true
    }

    /** An explicit current Junk judgement concerns the whole authenticated
     * source independently of whether a native video model is available.
     * Sampled-frame advisory suggestions never enter this mutation path. */
    private fun cleanExplicitJunk(c:Context,accounts:List<String>,signal:CancellationSignal,active:()->Boolean):Slice{
        fun junkActive()=active()&&NexusAutomationPolicy.enabled(c,Feature.JUNK)
        if(!junkActive())return Slice(false)
        var more=false;var pending=false
        Store(c).use{store->
            for(account in accounts){
                if(!junkActive())break
                val labels=store.dueExplicitCleanup(account,System.currentTimeMillis())
                more=more||labels.size==4
                for(label in labels){
                    if(!junkActive())break
                    var done=false
                    try{
                        val proof=p.digest("owner-confirmed-junk:"+label.event+":"+label.source)
                        if(NexusCloudOperations.confirmedVerifiedCleanupDeparture(c,account,label.id,proof,"junk")){
                            done=true;continue
                        }
                        val binding=NexusRegistry(c).remote(account,label.id)?:continue
                        if(binding.sha256!=label.sha||!NexusRegistry(c).hasVerifiedCloudLocation(binding))continue
                        val remote=NexusCloudOperations.Remote(account,binding.fsId,binding.path,binding.length,binding.md5)
                        if(junkSourceKey(remote,label.sha)!=label.source)continue
                        val selected=FgTeraboxSearchIndex.currentExactObjectLocation(c,account,remote.fsId,remote.bytes,remote.md5)?:continue
                        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,selected)
                        fun current()=junkActive()&&store.junkCurrent(account,label.source)==(label.event to "junk")
                        if(current())done=NexusCloudOperations.deleteAutomaticallyVerified(c,uri,remote,proof,
                            NexusCloudOperations.Cleanup("junk",label.sha),{!junkActive()},::current).state=="DELETED"
                    }catch(cancel:OperationCanceledException){throw cancel}
                    catch(failure:Exception){if(!active()||failure is InterruptedException)throw failure}
                    finally{store.cleanupResult(label,done);pending=pending||!done}
                }
            }
        }
        return Slice(more,if(pending)System.currentTimeMillis()+15*60_000L else 0L)
    }

    @Volatile private var activityProjectionReady=false
    fun prepareActivityProjection(c:Context){
        if(!activityProjectionReady){Store(c).use{it.writableDatabase};activityProjectionReady=true}
    }
    /** Actual native-decoded frame overview. The transport is the existing
     * authenticated original-observation decoder, not a player screenshot,
     * remote thumbnail or guessed timestamp. Rescale its real support to
     * the ordinary encoder's existing 64x64 RGB input. */
    internal fun rawFrameRgb(window:JSONObject,ordinal:Long,sha:String,clock:String):ByteArray{
        require(window.getString("sourceSha256")==sha)
        val native=window.getJSONObject("native")
        require(native.getString("frameClockDigest")==clock)
        val conditioning=native.getJSONObject("conditioning")
        val valid=conditioning.getJSONArray("validExtent")
        require(valid.getInt(0)==4&&valid.getInt(1)==1&&conditioning.get("paddingIsObserved")==false&&
            p.canonical(conditioning.getJSONArray("origin"))==p.canonical(JSONArray(listOf(0,ordinal,0,0))))
        val rows=valid.getInt(2);val cols=valid.getInt(3)
        require(rows in 1..64&&cols in 1..64&&window.getJSONArray("positions").length()==1)
        val frames=window.getJSONObject("frames")
        require(frames.getJSONArray("shape").toString()=="[1,4,1,64,64]")
        val values=frames.getJSONArray("values");require(values.length()==4*64*64&&ordinal>=0)
        return ByteArray(3*64*64){i->
            val channel=i/4096;val y=i%4096/64;val x=i%64
            val v=values.getDouble(channel*4096+(y*rows/64)*64+x*cols/64)
            require(v.isFinite()&&v in -1.0..1.0)
            Math.round((v+1)*127.5).toByte()
        }
    }

    private fun rawVideoSlice(c:Context,accounts:List<String>,signal:CancellationSignal,active:()->Boolean,excluded:(String)->List<String>):Slice{
        if(!NexusAutomationPolicy.enabled(c,Feature.RECOGNITION))return Slice(false)
        val ref=NexusRawOrdinaryE08Motifs.semanticSelection(c)?:return Slice(false)
        val roster=NexusRawOrdinaryE08Motifs.semanticRoster(c,ref)?:return Slice(false)
        // The first qualification justifies revisiting geometry-only
        // samples. Later individual semantic revisions must not restart
        // the entire original-video catalogue every time a term improves.
        val producer=p.digest("ordinary-video-frame/1:"+ref.edition+":"+NexusRawOrdinaryE08Motifs.semanticModelsAvailable(c))
        fun producerCurrent()=active()&&NexusAutomationPolicy.enabled(c,Feature.RECOGNITION)&&
            NexusRawOrdinaryE08Motifs.semanticSelection(c)==ref&&NexusRawOrdinaryE08Motifs.semanticRoster(c,ref)==roster
        var more=false;var retryAt=0L
        fun retry(value:Long){if(value>0)retryAt=if(retryAt==0L)value else minOf(retryAt,value)}
        Store(c).use{store->
            store.rawSchema()
            store.pendingRasterSchema(store.writableDatabase)
            for(account in accounts){
                if(!producerCurrent())break
                try{
                    val provider=FgTeraboxClient.forScope(c,account);provider.requireScope(account)
                    val policy=JSONArray(excluded(account)).toString()
                    fun allowed(member:Member)=excluded(account).none{root->root=="/"||member.path==root||member.path.startsWith(root.trimEnd('/')+"/")}&&
                        !member.path.startsWith("/Asterion Learning/")&&member.path.split('/').none{it=="Nexus publishing"}
                    FgTeraboxSearchIndex(c,provider,account,null).use{index->
                        val frontier=index.artworkIntakeFrontier();if(frontier.generation<=0)return@use
                        var work=store.rawNext(account,producer,System.currentTimeMillis())
                        if(work==null){
                            val edge=store.rawEdge(account,frontier.generation,policy,producer)
                            val page=index.videoObservationMetadataPage(frontier.generation,edge.revision,edge.path,64)
                            if(page.isNotEmpty()){
                                val tail=page.last()
                                store.rawAdvance(account,Edge(frontier.generation,tail.revision,tail.media.path,policy,producer),
                                    page.map{Member.from(it.media)}.filter(::allowed),::producerCurrent)
                                more=more||page.size==64
                            }
                            work=store.rawNext(account,producer,System.currentTimeMillis())
                        }
                        val member=work?:run{store.rawEarliest(account,producer)?.let(::retry);return@use}
                        fun exactCurrent()=producerCurrent()&&allowed(member)&&
                            index.duplicateMemberCurrent(frontier.generation,member.path,member.id,member.bytes,member.modified,member.md5)
                        if(!allowed(member)){store.rawRetry(account,member,producer,0,true);return@use}
                        if(!exactCurrent()){
                            store.rawRetry(account,member,producer,System.currentTimeMillis()+15*60_000L,frontier.complete)
                            return@use
                        }
                        var receipt:com.ailm.android.runtime.NexusAutomationActivityJournal.Handle?=null
                        try{
                            NexusPhoneBudget.exclusive(c,signal){
                                val live=NexusCloudIdentity.selected(c,member.uri(account));check(member.matches(live)&&live.account==account)
                                receipt=com.ailm.android.runtime.NexusAutomationActivityJournal.begin(c,
                                    com.ailm.android.runtime.NexusAutomationActivityJournal.Source(member.uri(account).toString(),
                                        member.path,"video",account,member.id,member.bytes,member.modified,member.md5),
                                    "Video analysis","Observing actual decoded presentation frames with the ordinary raw encoder")
                                fun consume(prior:Store.RawPosition,raster:NexusRawVideoCheckpoint):Boolean{
                                    signal.throwIfCanceled();check(exactCurrent())
                                    require(raster.samePosition(member.bytes,prior.next,prior.sha,prior.clock,prior.track,prior.frames))
                                    val actual=checkNotNull(NexusRawOrdinaryE08Motifs.semanticVideoFrame(c,raster.sha,raster.bytes,raster.track,
                                        raster.clock,raster.ordinal,raster.width,raster.height,raster.rgb,signal,prior.resume))
                                    require(actual.getString("originalVideoSha256")==raster.sha&&actual.getLong("frameOrdinal")==raster.ordinal&&
                                        actual.getString("sampledRasterSha256")==raster.pixel&&actual.opt("canonicalWrite")==false&&actual.opt("wholeVideoClassification")==false)
                                    val page=actual.optJSONObject("externalRetrievalPage")
                                    val projection=actual.remove("temporalApertureProjection") as JSONObject
                                    require(projection.getJSONArray("sourceExtent").getLong(0)==raster.height.toLong()&&
                                        projection.getJSONArray("sourceExtent").getLong(1)==raster.width.toLong())
                                    val partial=page?.optBoolean("finished")==false
                                    // Provisional correspondence has not qualified for ordinary
                                    // inference. Spend learning resources only during the established
                                    // charging/idle window, independently of ordinary frame receipts.
                                    val memory=NexusResidentBudget.unclaimed(c)/8
                                    val work=NexusNativeTaskOptions.defaultResources().getLong("work")
                                    fun learningReady()=NexusInitiativePower.intensiveReady(c)&&memory>0&&work>0
                                    var anchor:NexusE08TemporalApertures.Anchor?=null
                                    var previous:NexusE08TemporalApertures.Anchor?=null
                                    var temporal:JSONObject?=null
                                    if(!partial&&learningReady()){
                                        try{
                                            val candidate=NexusE08TemporalApertures.anchor(raster.sha,raster.bytes,raster.clock,raster.track,
                                                raster.ordinal,raster.position,raster.pixel,actual.getString("basis"),projection)
                                            val priorAnchor=store.temporalAnchor(account,member,producer)
                                            val observed=priorAnchor?.let{NexusE08TemporalApertures.observe(it,candidate,memory,work){
                                                signal.throwIfCanceled();active()&&learningReady()}}
                                            if(learningReady()){
                                                anchor=candidate;previous=priorAnchor;temporal=observed
                                            }
                                        }catch(_:java.io.InterruptedIOException){
                                            signal.throwIfCanceled();check(exactCurrent())
                                            // Loss of the optional learning window does not retry the ordinary frame.
                                        }
                                    }
                                    val data=JSONObject().put("schema","nexus.e08-ordinary-video-presentation-candidate/1")
                                        .put("originalSha256",raster.sha).put("originalBytes",raster.bytes).put("track",raster.track).put("frameClockDigest",raster.clock)
                                        .put("frameCount",raster.count).put("ordinal",raster.ordinal).put("presentationTime",raster.position)
                                        .put("sourceExtent",JSONArray(listOf(raster.height,raster.width))).put("actualSampledFrameCandidates",actual)
                                        .put("semanticRosterDigest",roster).put("publisherLabelsAssignedToFrame",false).put("wholeVideoClassification",false).put("canonicalWrite",false)
                                    temporal?.let{data.put("temporalApertureCorrespondence",it)}
                                    store.rawSave(account,member,producer,prior,raster.sha,raster.clock,raster.track,raster.count,raster.next,data,page,raster.finished,
                                        anchor,previous?.digest,::exactCurrent)
                                    receipt?.stage("Observed presentation frame "+(raster.ordinal+1)+" / "+raster.count,
                                        com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=
                                            "Actual pixels; "+(actual.optJSONArray("observations")?.length()?:0)+" provisional associations"+
                                                (temporal?.let{"; "+it.getJSONArray("pairs").length()+" measured aperture correspondences"}?:"")+
                                                ", no whole-video classification."))
                                    return partial||raster.finished
                                }
                                fun observe(file:File,sha:String){
                                    val memory=NexusResidentBudget.unclaimed(c)/3L
                                    require(memory>0)
                                    val resources=NexusNativeTaskOptions.defaultResources().put("memory_bytes",memory).put("output_bytes",memory/4L)
                                        .put("read_bytes",maxOf(1024L*1024L*1024L,Math.multiplyExact(member.bytes,4L)))
                                        .put("work",maxOf(1_000_000_000L,Math.multiplyExact(member.bytes,256L)))
                                    val budget=NexusNativeTaskOptions.readBudget(resources)
                                    NexusNativeHost.initialize(c)
                                    val mime=FgTeraboxClient.mime(member.path)
                                    val limits=NexusVideoSourceLimits.forBudget(member.bytes,budget).put("mode","describe")
                                    val description=org.asterion.runtime.NativeVideoDecode.observeOriginal(file,sha,mime,limits,budget,signal)
                                    require(description.getString("sourceSha256")==sha)
                                    val decoded=description.getJSONObject("native");val clock=decoded.getString("frameClockDigest")
                                    val track=decoded.getJSONObject("source").getInt("track");val frames=decoded.getLong("frameCount")
                                    val width=decoded.getInt("width");val height=decoded.getInt("height")
                                    val positions=description.getJSONArray("positions")
                                    require(p.sha.matches(clock)&&frames>0&&frames==positions.length().toLong()&&width>0&&height>0)
                                    val started=android.os.SystemClock.elapsedRealtime()
                                    do{
                                        signal.throwIfCanceled();check(exactCurrent())
                                        val prior=store.rawPosition(account,member,producer)?:break
                                        if(prior.sha!=null)require(prior.sha==sha&&prior.clock==clock&&prior.track==track&&prior.frames==frames)
                                        val ordinal=prior.next;require(ordinal in 0 until frames)
                                        val query=p.copy(limits).put("mode","window").put("track",track).put("origin",JSONArray(listOf(0,ordinal,0,0)))
                                            .put("conditioningExtent",JSONArray(listOf(4,1,64,64))).put("spatialProjection","whole-canvas").put("clockWindowOnly",true)
                                            .put("observedWindowSource",JSONObject().put("sourceSha256",sha).put("frameCount",frames).put("frameClockDigest",clock))
                                        val window=org.asterion.runtime.NativeVideoDecode.observeOriginal(file,sha,mime,query,budget,signal)
                                        require(p.canonical(window.getJSONArray("positions").getJSONObject(0))==
                                            p.canonical(positions.getJSONObject(ordinal.toInt())))
                                        val rgb=rawFrameRgb(window,ordinal,sha,clock)
                                        val target=seconds(positions.getJSONObject(ordinal.toInt()))+EXPLORATION_SECONDS
                                        var low=ordinal+1;var high=frames-1
                                        while(low<high){val mid=(low+high)/2;if(seconds(positions.getJSONObject(mid.toInt()))<target)low=mid+1 else high=mid}
                                        val next=if(ordinal==frames-1)frames else low
                                        val raster=NexusRawVideoCheckpoint.create(sha,member.bytes,clock,track,ordinal,frames,next,width,height,
                                            positions.getJSONObject(ordinal.toInt()),rgb)
                                        store.retainPendingRaster(account,member,producer,prior,raster,::exactCurrent)
                                        if(consume(prior,raster))break
                                    }while(android.os.SystemClock.elapsedRealtime()-started<SLICE_MS&&exactCurrent())
                                }
                                val prior=checkNotNull(store.rawPosition(account,member,producer))
                                val pendingRaster=store.pendingRaster(account,member,producer,prior)
                                if(pendingRaster!=null){
                                    // A committed exact raster is sufficient to finish a semantic
                                    // page even when full remote transport is currently unavailable.
                                    // No video original or decoder is opened for this recovery.
                                    consume(prior,pendingRaster)
                                }else{
                                    val existing=NexusCloudIdentity.verifiedRegistration(c,live)
                                    if(existing!=null){
                                        NexusCloudRetention.processingFile(c,existing){!active()}.use{source->observe(source.file,existing.sha256)}
                                    }else NexusProcessingScratch.obtain(c,{!active()}){
                                        require(member.bytes<=NexusPhoneBudget.spendable(c.cacheDir)/2L)
                                    }.use{lease->
                                        val verified=FileOutputStream(lease.file).use{out->
                                            NexusCloudIdentity.verifySelectedTo(c,member.uri(account),member.path.substringAfterLast('/'),
                                                FgTeraboxClient.mime(member.path),live,out,{!active()}){_,_->}.also{out.fd.sync()}
                                        }
                                        observe(lease.file,verified.sha256)
                                    }
                                }
                                val pending=store.rawPosition(account,member,producer)
                                receipt?.finish(if(pending==null)"Ordinary sampled video evidence saved"else "Ordinary video checkpoint saved","unresolved")
                            }
                        }catch(failure:Exception){
                            if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                            store.rawRetry(account,member,producer,System.currentTimeMillis()+15*60_000L)
                            receipt?.finish("Ordinary video processing deferred","failed",
                                com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=failure.javaClass.simpleName))
                        }finally{receipt?.close()}
                        store.rawEarliest(account,producer)?.let{if(it<=System.currentTimeMillis())more=true else retry(it)}
                    }
                }catch(failure:Exception){
                    if(!active()||failure is OperationCanceledException||failure is InterruptedException)break
                    retry(System.currentTimeMillis()+15*60_000L)
                }
            }
        }
        return Slice(active()&&more,if(active())retryAt else 0)
    }
    @Synchronized fun run(c:Context,accounts:List<String>,keepGoing:()->Boolean,excluded:(String)->List<String>):Slice{
        val owner=Thread.currentThread()
        val finished=AtomicBoolean(false)
        val signal=CancellationSignal()
        val power=com.azrael.pixivdumpsync.AppPower.ticket(c)
        fun recognitionEnabled()=NexusAutomationPolicy.enabled(c,Feature.RECOGNITION)
        fun junkEnabled()=NexusAutomationPolicy.enabled(c,Feature.JUNK)
        fun active()=!signal.isCanceled&&!owner.isInterrupted&&keepGoing()&&com.azrael.pixivdumpsync.AppPower.current(c,power)&&
            (recognitionEnabled()||junkEnabled())
        val watcher=kotlin.concurrent.thread(name="e08-frame-stop",isDaemon=true){
            while(!finished.get()){
                if(!runCatching{active()}.getOrDefault(false)){signal.cancel();break}
                try{Thread.sleep(150L)}catch(_:InterruptedException){break}
            }
        }
        try{
            if(!active())return Slice(false)
            val explicit=cleanExplicitJunk(c,accounts,signal,::active)
            if(!NexusAutomationPolicy.enabled(c,Feature.RECOGNITION)&&!NexusAutomationPolicy.enabled(c,Feature.JUNK))return explicit
            val observer=try{retained(c,signal)}catch(e:OperationCanceledException){return Slice(false)}
                catch(_:Exception){signal.throwIfCanceled();null}
            if(observer==null){
                val raw=rawVideoSlice(c,accounts,signal,::active,excluded)
                return Slice(explicit.more||raw.more,listOf(explicit.retryAt,raw.retryAt).filter{it>0}.minOrNull()?:0L)
            }
            val registry=NexusRegistry(c);var more=explicit.more;var retryAt=explicit.retryAt
            fun retry(time:Long){if(time>0)retryAt=if(retryAt==0L)time else minOf(retryAt,time)}
            Store(c).use{store->
                for(account in accounts){
                    if(!active())break
                    try{
                        current(c,observer,signal)
                        val provider=FgTeraboxClient.forScope(c,account);provider.requireScope(account)
                        val blocked=excluded(account)
                        fun allowed(member:Member,roots:List<String>)=roots.none{root->
                            root=="/"||member.path==root||member.path.startsWith(root.trimEnd('/')+"/")
                        }&&!member.path.startsWith("/Asterion Learning/")&&member.path.split('/').none{it=="Nexus publishing"}
                        val policy=JSONArray(blocked).toString()
                        FgTeraboxSearchIndex(c,provider,account,null).use{index->
                            val frontier=index.artworkIntakeFrontier()
                            if(frontier.generation<=0)return@use
                            if(recognitionEnabled()){
                            if(store.seedPreference(account,observer.key))more=true
                            store.nextPreference(account,observer.key)?.let{row->
                                fun valid()=active()&&recognitionEnabled()&&allowed(row.member,excluded(account))&&
                                    index.duplicateMemberCurrent(frontier.generation,row.member.path,row.member.id,row.member.bytes,row.member.modified,row.member.md5)
                                try{
                                    store.preferenceResult(account,observer.key,row,transferPreference(c,account,observer,store,row,signal,::valid))
                                }catch(failure:Exception){
                                    if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                                    store.preferenceResult(account,observer.key,row,false)
                                }
                            }
                            store.preferenceRetry(account,observer.key)?.let{next->if(next<=System.currentTimeMillis())more=true else retry(next)}
                            store.nextAppearance(account,observer.key)?.let{(member,summary)->
                                try{
                                    if(active()&&recognitionEnabled()&&allowed(member,excluded(account))&&index.duplicateMemberCurrent(frontier.generation,
                                        member.path,member.id,member.bytes,member.modified,member.md5)){
                                        store.advanceAppearance(account,member,observer.key,summary,active={active()&&recognitionEnabled()})
                                        if(store.nextAppearance(account,observer.key)!=null)more=true
                                    }else store.deferAppearance(account,member,observer.key,summary)
                                }catch(failure:Exception){
                                    if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                                    store.deferAppearance(account,member,observer.key,summary)
                                }
                            }
                            store.appearanceRetry(account,observer.key)?.let{retry(it)}
                            store.dueLesson(account,observer.key,System.currentTimeMillis())?.let{lesson->
                                fun lessonCurrent()=active()&&recognitionEnabled()&&allowed(lesson.member,excluded(account))&&
                                    index.duplicateMemberCurrent(frontier.generation,lesson.member.path,lesson.member.id,lesson.member.bytes,lesson.member.modified,lesson.member.md5)
                                try{
                                    if(!active())throw OperationCanceledException()
                                    if(!lessonCurrent()){
                                        if(!active())throw OperationCanceledException()
                                        // Temporary incomplete catalogue state
                                        // is not evidence that the lesson is invalid.
                                        store.finishLesson(account,observer.key,lesson,null,System.currentTimeMillis()+15*60_000L)
                                    }else NexusPhoneBudget.exclusive(c,signal){
                                        current(c,observer,signal)
                                        val frames=store.lessonFrames(lesson)
                                        val previous=store.temporalMoments(account,lesson.member,observer.key)
                                        val moments=NexusVisualKnowledge.read(c,observer.pin,signal){native->
                                            checkedMoments(JSONObject(native.request(JSONObject().put("method","nativeRecognitionConcepts")
                                                .put("mode","temporalResidualObserve").put("expected",observer.pin.revision)
                                                .put("edition",observer.key).put("left",frames.first).put("middle",frames.second)
                                                .put("right",frames.third).put("prior",previous?:JSONObject.NULL).toString())),frames.second,previous,observer.key)
                                        }
                                        current(c,observer,signal);check(lessonCurrent())
                                        store.finishLesson(account,observer.key,lesson,moments)
                                    }
                                }catch(failure:Exception){
                                    if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                                    store.finishLesson(account,observer.key,lesson,null,System.currentTimeMillis()+15*60_000L)
                                }
                            }
                            }
                            // Experimental calibration must not interrupt
                            // unrelated ordinary video observation.
                            for(profile in JUNK_PROFILES){
                            if(!junkEnabled())break
                            val junkStudyDone=try {
                                evaluateJunkStudy(c,account,profile,observer,store,index,frontier.generation,policy,signal,{active()&&junkEnabled()}){allowed(it,excluded(account))}
                            }catch(failure:Exception){
                                if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                                false
                            }
                            if(!junkStudyDone)retry(System.currentTimeMillis()+15*60_000L)
                            else try{
                                if(suggestJunkSlice(c,account,profile,observer,store,index,frontier.generation,{excluded(account)},signal,{active()&&junkEnabled()}))more=true
                            }catch(failure:Exception){
                                if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                                retry(System.currentTimeMillis()+15*60_000L)
                            }
                            }
                            if(recognitionEnabled())store.lessonRetry(account,observer.key)?.let{next->if(next<=System.currentTimeMillis())more=true else retry(next)}
                            var work=store.next(account,observer.key,System.currentTimeMillis())
                            if(work==null){
                                val edge=store.edge(account,frontier.generation,policy,observer.key)
                                val page=index.videoObservationMetadataPage(frontier.generation,edge.revision,edge.path,64)
                                if(page.isNotEmpty()){
                                    val tail=page.last()
                                    val members=page.map{Member.from(it.media)}.filter{allowed(it,blocked)}
                                    store.advance(account,Edge(frontier.generation,tail.revision,tail.media.path,policy,observer.key),members,::active)
                                    more=more||page.size==64
                                }
                                work=store.next(account,observer.key,System.currentTimeMillis())
                            }
                            if(work!=null&&active()){
                                val member=work
                                var receipt:com.ailm.android.runtime.NexusAutomationActivityJournal.Handle?=null
                                try{
                                    if(!allowed(member,excluded(account))){store.finish(account,member,observer.key,"retired")}
                                    else if(!index.duplicateMemberCurrent(frontier.generation,member.path,member.id,member.bytes,member.modified,member.md5)){
                                        if(frontier.complete)store.finish(account,member,observer.key,"retired")
                                        else store.finish(account,member,observer.key,"pending",System.currentTimeMillis()+15*60_000L)
                                    }else NexusPhoneBudget.exclusive(c,signal){
                                        val live=NexusCloudIdentity.selected(c,member.uri(account))
                                        check(member.matches(live)&&live.account==account)
                                        receipt=com.ailm.android.runtime.NexusAutomationActivityJournal.begin(c,
                                            com.ailm.android.runtime.NexusAutomationActivityJournal.Source(member.uri(account).toString(),
                                                member.path,"video",account,member.id,member.bytes,member.modified,member.md5),
                                            "Video analysis","Observing video frames and temporal evidence")
                                        val admission=NexusIntegratedExecutables.retained(c,observer.pin).admission
                                        require(member.bytes<=admission.maximumScratchStorageBytes&&member.bytes<=NexusPhoneBudget.spendable(c.cacheDir)/3)
                                        val existing=NexusCloudIdentity.verifiedRegistration(c,live)
                                        val prior=store.previous(account,member,observer.key)
                                        fun observe(file:File,sha:String){
                                            importRead(c,observer,member,account,file,sha,signal,::active,store,prior,{candidate->
                                                active()&&allowed(candidate,excluded(account))&&
                                                    index.duplicateMemberCurrent(frontier.generation,candidate.path,candidate.id,candidate.bytes,candidate.modified,candidate.md5)
                                            },{candidates->
                                                val roots=excluded(account)
                                                active()&&candidates.all{allowed(it,roots)}&&
                                                    index.exactVideoStudyCohortCurrent(frontier.generation,candidates.map{candidate->
                                                        arrayOf(candidate.path,candidate.id.toString(),candidate.bytes.toString(),candidate.modified.toString(),candidate.md5)
                                                    })
                                            }){
                                                check(active()&&allowed(member,excluded(account)))
                                                current(c,observer,signal)
                                                check(index.duplicateMemberCurrent(frontier.generation,member.path,member.id,member.bytes,member.modified,member.md5))
                                            }
                                            if(store.previous(account,member,observer.key)?.optBoolean("completeSamplePolicy")!=true){
                                                store.finish(account,member,observer.key,"partial",System.currentTimeMillis()+60_000L)
                                                receipt?.finish("Video checkpoint saved","unresolved")
                                            }else receipt?.finish("Video observation complete")
                                        }
                                        if(existing!=null){
                                            NexusCloudRetention.processingFile(c,existing){!active()}.use{source->observe(source.file,existing.sha256)}
                                        }else{
                                            NexusProcessingScratch.obtain(c,{!active()}){
                                                require(member.bytes<=NexusPhoneBudget.spendable(c.cacheDir)/3)
                                            }.use{lease->
                                                val verified=FileOutputStream(lease.file).use{out->
                                                    NexusCloudIdentity.verifySelectedTo(c,member.uri(account),member.path.substringAfterLast('/'),
                                                        FgTeraboxClient.mime(member.path),live,out,{!active()}){_,_->}.also{out.fd.sync()}
                                                }
                                                observe(lease.file,verified.sha256)
                                            }
                                        }
                                    }
                                }catch(failure:Exception){
                                    if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                                    val until=(failure as? com.openlocal.office.core.FgProviderRateGate.RateLimitedException)?.retryAtMs
                                    val prior=store.previous(account,member,observer.key)
                                    // Compact completed samples are preserved; later attempts
                                    // resume at the remaining ordinals of the same source clock.
                                    if(prior?.optBoolean("completeSamplePolicy")!=true)
                                        store.finish(account,member,observer.key,if(prior==null)"pending" else "partial",
                                            maxOf(System.currentTimeMillis()+15*60_000L,until?:0L))
                                    receipt?.finish("Video processing failed; checkpoint retained","failed",
                                        com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=failure.javaClass.simpleName))
                                }finally{receipt?.close()}
                            }
                            store.earliest(account,observer.key)?.let{next->if(next<=System.currentTimeMillis())more=true else retry(next)}
                        }
                    }catch(failure:Exception){
                        if(!active()||failure is OperationCanceledException||failure is InterruptedException)break
                        retry(System.currentTimeMillis()+15*60_000L)
                    }
                }
            }
            return Slice(active()&&more,if(active())retryAt else 0)
        }finally{finished.set(true);watcher.interrupt()}
    }
}
