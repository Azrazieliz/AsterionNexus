package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONObject

/** First-use, private visual learning from the existing indexed Library.
 * No generated tags, class names or automatic filing at this stage. */
internal object NexusE08VisualTraining {
    private val p=NexusCorpusProtocol
    private const val WORK="nexus-e08-initial-visual-"
    private const val PREF="nexus-e08-initial-visual"
    private fun preferences(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private data class Scope(val key:String,val account:String?)
    private fun scope(c:Context):Scope{
        val scopes=NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c))
        val accounts=scopes.filter{it.kind=="terabox"&&it.inherited&&it.root=="/"}
        require(accounts.size<=1){"Select the connected Library before training."}
        val account=accounts.singleOrNull()?.account
        val root=accounts.singleOrNull()?:scopes.single{it.kind=="registry-all"}
        return Scope(p.digest("e08-visual-v1:"+root.id+":"+root.signer),account)
    }
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-e08-visual-learning-v1.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE state(scope TEXT NOT NULL,name TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(scope,name))")
            db.execSQL("CREATE TABLE learned(scope TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(scope,sha))")
            db.execSQL("CREATE TABLE source_seen(scope TEXT NOT NULL,source TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(scope,source))")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Visual learning ledger migration required")
        fun get(scope:String,key:String):String?=readableDatabase.rawQuery("SELECT value FROM state WHERE scope=? AND name=?",arrayOf(scope,key)).use{if(it.moveToFirst())it.getString(0)else null}
        private fun put(db:SQLiteDatabase,scope:String,key:String,value:String){
            check(db.insertWithOnConflict("state",null,ContentValues().apply{put("scope",scope);put("name",key);put("value",value)},SQLiteDatabase.CONFLICT_REPLACE)>=0)
        }
        fun set(scope:String,key:String,value:String)=put(writableDatabase,scope,key,value)
        fun seen(scope:String,sha:String)=readableDatabase.rawQuery("SELECT 1 FROM learned WHERE scope=? AND sha=?",arrayOf(scope,sha)).use{it.moveToFirst()}
        fun seenSource(scope:String,revision:String)=readableDatabase.rawQuery("SELECT 1 FROM source_seen WHERE scope=? AND source=?",arrayOf(scope,revision)).use{it.moveToFirst()}
        fun bind(scope:String,revision:String,sha:String){
            check(writableDatabase.insertWithOnConflict("source_seen",null,ContentValues().apply{put("scope",scope);put("source",revision);put("sha",sha)},SQLiteDatabase.CONFLICT_REPLACE)>=0)
        }
        fun complete(scope:String,sha:String,terminal:JSONObject){
            val db=writableDatabase;db.beginTransaction()
            try{
                require(db.insertOrThrow("learned",null,ContentValues().apply{put("scope",scope);put("sha",sha)})>=0)
                put(db,scope,"head",terminal.toString())
                db.delete("state","scope=? AND name=?",arrayOf(scope,"active"))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    // Only the native authenticated parent-address fields belong on wire.
    private fun wire(row:JSONObject)=JSONObject().put("job",row.getString("job"))
        .put("requestSha256",row.getString("requestSha256")).put("checkpointSha256",row.getString("checkpointSha256"))
    fun head(c:Context):JSONObject?=Store(c).use{store->store.get(scope(c).key,"head")?.let(::JSONObject)?.let(::wire)}
    data class Status(val message:String,val running:Boolean)
    fun status(c:Context,key:String):Status{
        val prefs=preferences(c)
        return Status(prefs.getString("$key:message","Ready to learn visual features.").orEmpty(),prefs.getBoolean("$key:running",false))
    }
    fun begin(c:Context):String{
        val key=scope(c).key
        val prefs=preferences(c)
        val edit=prefs.edit()
        if(prefs.getBoolean("$key:complete",false))edit.putLong("$key:order",-1L).putInt("$key:image",0).putBoolean("$key:complete",false)
        check(edit.putBoolean("$key:running",true).putString("$key:message","Learning from verified Library originals…").commit())
        schedule(c,key,false);return key
    }
    fun stop(c:Context,key:String){
        preferences(c).edit().putBoolean("$key:running",false).putString("$key:message","Paused; signed visual encoder checkpoint retained.").commit()
        WorkManager.getInstance(c).cancelUniqueWork(WORK+key)
    }
    fun retry(c:Context,key:String){if(status(c,key).running)preferences(c).edit().putString("$key:message",
        "Waiting for the same verified original, working storage or the native learner. The previous checkpoint is preserved.").commit()}
    fun schedule(c:Context,key:String,again:Boolean){
        val job=OneTimeWorkRequestBuilder<NexusE08VisualTrainingWorker>().setInputData(workDataOf("scope" to key))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(WORK+key,if(again)ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,job)
    }
    private fun acquire(c:Context,scope:Scope,store:Store,sha:String,bytes:Long,file:java.io.File?,revision:String,signal:CancellationSignal,
                        current:()->Unit):StandaloneRuntime.E08RawDisposition?{
        val key=scope.key
        if(store.seen(key,sha))return StandaloneRuntime.E08RawDisposition.COMPLETE
        fun boundary(){
            current();signal.throwIfCanceled()
            require(this.scope(c)==scope&&status(c,key).running){"The approved Library changed or training was paused."}
            NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
        }
        try{boundary()}catch(_:NexusVisualLesson.Problem){return StandaloneRuntime.E08RawDisposition.EXCLUDED}
        catch(_:NexusCreatorLessonSet.Problem){return StandaloneRuntime.E08RawDisposition.EXCLUDED}
        val parent=store.get(key,"head")?.let(::JSONObject)?.let(::wire)
        val identity=JSONObject().put("schema","nexus.e08-visual-library-batch/1").put("scope",key).put("originalSha256",sha)
            .put("bytes",bytes).put("parent",parent?:JSONObject.NULL).put("template",NexusE08VisualSamples.ASSET_SHA)
        val binding=p.digest(identity);val id=NexusWritingLibrarySamples.job(binding)
        val old=store.get(key,"active")?.let(::JSONObject)
        // If a catalogue revision displaced a partial job, its journal is
        // preserved but never confused with the new exact source selection.
        val maximum=old?.takeIf{it.optString("job")==id}?.getLong("maximum")
            ?:minOf(NexusCreatorSpans.MAX_BYTES,NexusPhoneBudget.spendable(c.noBackupFilesDir)).also{NexusCreatorSpans.range(it)}
        if(file==null&&old?.optString("job")!=id)return null
        store.set(key,"active",JSONObject().put("job",id).put("maximum",maximum).put("binding",binding)
            .put("sourceRevision",revision).put("sha",sha).put("bytes",bytes).toString())
        fun enrollment(q:JSONObject){
            NexusLibraryLearningExecution.checkEnrollment(q,id,"E08",binding,maximum,listOf(sha))
            NexusCreatorTraining.visualTopology(q)
        }
        return NexusIntegratedExecutables.learningLease(c,"E08"){
            NexusPhoneBudget.exclusive(c,signal){NexusCreatorDrafts(c,id).exclusive draft@{
                boundary()
                val stored=NexusCreatorTraining.committedLibraryComponent(c,id,signal,::enrollment)
                fun retain():StandaloneRuntime.E08RawDisposition{
                    boundary();store.complete(key,sha,NexusCreatorTraining.visualTerminal(c,id,signal))
                    return StandaloneRuntime.E08RawDisposition.COMPLETE
                }
                if(stored?.progress?.getBoolean("complete")==true)return@draft retain()
                val request=if(stored==null){
                    if(file==null)return@draft null
                    val crops=try{NexusE08VisualSamples.capture(file,sha,bytes,signal,::boundary)}
                        catch(_:NexusE08VisualSamples.Unsupported){return@draft StandaloneRuntime.E08RawDisposition.EXCLUDED}
                    val graph=c.assets.open(NexusE08VisualSamples.ASSET).use{it.readBytes()}
                    NexusE08VisualSamples.request(graph,id,binding,sha,crops,maximum,parent)
                }else null
                NexusLessonCustody.enroll(c,signal){
                    boundary();NexusNativeHost.initialize(c)
                    fun reserve()=NexusPhoneBudget.beforeSlice(c,signal,id,maximum)
                    if(stored==null)NexusCreatorTraining.advanceLibraryComponent(c,checkNotNull(request),signal,::boundary,::reserve){}
                    else NexusCreatorTraining.continueLibraryComponent(c,stored.cursor,signal,::boundary,::reserve,::enrollment){}
                    val after=checkNotNull(NexusCreatorTraining.committedLibraryComponent(c,id,signal,::enrollment)?.progress)
                    require(after.getInt("step")== (stored?.cursor?.step?:0)+4)
                    if(after.getBoolean("complete"))retain()else StandaloneRuntime.E08RawDisposition.CONTINUE
                }
            }}
        }
    }
    fun run(c:Context,key:String,signal:CancellationSignal):StandaloneRuntime.E08LearningSlice?{
        val scope=scope(c)
        if(scope.key!=key){preferences(c).edit().putBoolean("$key:running",false).putString("$key:message","The connected Library changed. Start Train on the current Library.").commit();return null}
        if(!status(c,key).running)return null
        val prefs=preferences(c);val order=prefs.getLong("$key:order",-1L);val id=prefs.getInt("$key:image",0)
        val next=Store(c).use{store->
            var revision:String?=null
            StandaloneRuntime.trainE08RawSlice(order,id,scope.account,signal,{image,pin->
                revision=p.digest("$image:"+pin.toString())
                store.seenSource(key,checkNotNull(revision))||pin.sha256?.let{store.seen(key,it)}==true
            },{pin,current->
                val source=checkNotNull(revision);val active=store.get(key,"active")?.let(::JSONObject)
                val sha=active?.optString("sha")
                if(active==null||sha==null||!p.sha.matches(sha)||active.optString("sourceRevision")!=source||
                    active.optLong("bytes")!=pin.bytes||pin.sha256!=null&&pin.sha256!=sha)null
                else acquire(c,scope,store,sha,active.getLong("bytes"),null,source,signal,current).also{outcome->
                    if(outcome==StandaloneRuntime.E08RawDisposition.COMPLETE)store.bind(key,source,sha)
                }
            }){original,current->
                val source=checkNotNull(revision)
                val outcome=checkNotNull(acquire(c,scope,store,original.sha,original.bytes,original.file,source,signal,current))
                if(outcome==StandaloneRuntime.E08RawDisposition.COMPLETE)store.bind(key,source,original.sha)
                outcome
            }
        }
        if(!status(c,key).running)return null
        check(prefs.edit().putLong("$key:order",next.order).putInt("$key:image",next.imageId)
            .putString("$key:message",next.message).putBoolean("$key:complete",next.complete)
            .putBoolean("$key:running",!next.complete).commit())
        return next
    }
}
class NexusE08VisualTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val key=inputData.getString("scope")?:return Result.failure()
        return try{
            val next=NexusE08VisualTraining.run(applicationContext,key,signal)?:return Result.success()
            if(isStopped)return Result.success()
            if(next.retry)return Result.retry()
            if(!next.complete&&NexusE08VisualTraining.status(applicationContext,key).running)NexusE08VisualTraining.schedule(applicationContext,key,true)
            Result.success()
        }catch(e:InterruptedException){Thread.currentThread().interrupt();Result.retry()}
        catch(e:Exception){if(isStopped)Result.success()else{NexusE08VisualTraining.retry(applicationContext,key);Result.retry()}}
    }
}
