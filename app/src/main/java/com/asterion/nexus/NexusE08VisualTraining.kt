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
import org.json.JSONArray
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
    private data class Cursor(val next:Long,val total:Long,val width:Int,val height:Int)
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-e08-visual-learning-v1.sqlite",null,5){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE state(scope TEXT NOT NULL,name TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(scope,name))")
            db.execSQL("CREATE TABLE learned(scope TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(scope,sha))")
            db.execSQL("CREATE TABLE source_seen(scope TEXT NOT NULL,source TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(scope,source))")
            addDetailCoverage(db);addFullCoverage(db);addTileCoverage(db);addHeldCoverage(db)
        }
        private fun addDetailCoverage(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE detail_learned(scope TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(scope,sha))")
            db.execSQL("CREATE TABLE detail_source_seen(scope TEXT NOT NULL,source TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(scope,source))")
        }
        private fun addFullCoverage(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE full_learned(scope TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(scope,sha))")
            db.execSQL("CREATE TABLE full_source_seen(scope TEXT NOT NULL,source TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(scope,source))")
            db.execSQL("CREATE TABLE full_progress(scope TEXT NOT NULL,sha TEXT NOT NULL,next INTEGER NOT NULL,total INTEGER NOT NULL,width INTEGER NOT NULL,height INTEGER NOT NULL,PRIMARY KEY(scope,sha))")
        }
        private fun addTileCoverage(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE full_tiles(scope TEXT NOT NULL,sha TEXT NOT NULL,pixel TEXT NOT NULL,PRIMARY KEY(scope,sha,pixel)) WITHOUT ROWID")
        }
        private fun addHeldCoverage(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE independent_holdout(scope TEXT NOT NULL,sha TEXT NOT NULL,cohort TEXT NOT NULL,retained INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(scope,sha)) WITHOUT ROWID""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..4&&newVersion==5)
            if(oldVersion==1)addDetailCoverage(db)
            if(oldVersion<3)addFullCoverage(db)
            if(oldVersion<4)addTileCoverage(db)
            addHeldCoverage(db)
        }
        fun held(scope:String,sha:String):Boolean?=readableDatabase.rawQuery("SELECT retained FROM independent_holdout WHERE scope=? AND sha=?",arrayOf(scope,sha))
            .use{if(it.moveToFirst())it.getInt(0)!=0 else null}
        fun reserve(scope:String,sha:String,cohort:JSONObject){
            writableDatabase.execSQL("INSERT OR IGNORE INTO independent_holdout(scope,sha,cohort) VALUES(?,?,?)",arrayOf(scope,sha,cohort.toString()))
        }
        fun retainHoldout(scope:String,sha:String,sampled:Boolean=true){
            writableDatabase.execSQL("UPDATE independent_holdout SET retained=? WHERE scope=? AND sha=?",arrayOf(if(sampled)1 else -1,scope,sha))
        }
        fun get(scope:String,key:String):String?=readableDatabase.rawQuery("SELECT value FROM state WHERE scope=? AND name=?",arrayOf(scope,key)).use{if(it.moveToFirst())it.getString(0)else null}
        private fun put(db:SQLiteDatabase,scope:String,key:String,value:String){
            check(db.insertWithOnConflict("state",null,ContentValues().apply{put("scope",scope);put("name",key);put("value",value)},SQLiteDatabase.CONFLICT_REPLACE)>=0)
        }
        fun set(scope:String,key:String,value:String)=put(writableDatabase,scope,key,value)
        fun clear(scope:String,key:String){writableDatabase.delete("state","scope=? AND name=?",arrayOf(scope,key))}
        private fun learnedTable(mode:Int)=when(mode){1->"learned";2->"detail_learned";else->"full_learned"}
        private fun sourceTable(mode:Int)=when(mode){1->"source_seen";2->"detail_source_seen";else->"full_source_seen"}
        fun seen(scope:String,sha:String,mode:Int)=readableDatabase.rawQuery("SELECT 1 FROM "+learnedTable(mode)+" WHERE scope=? AND sha=?",arrayOf(scope,sha)).use{it.moveToFirst()}
        fun seenSource(scope:String,revision:String,mode:Int)=readableDatabase.rawQuery("SELECT 1 FROM "+sourceTable(mode)+" WHERE scope=? AND source=?",arrayOf(scope,revision)).use{it.moveToFirst()}
        fun cursor(scope:String,sha:String):Cursor?=readableDatabase.rawQuery("SELECT next,total,width,height FROM full_progress WHERE scope=? AND sha=?",arrayOf(scope,sha)).use{
            if(it.moveToFirst())Cursor(it.getLong(0),it.getLong(1),it.getInt(2),it.getInt(3))else null
        }
        fun bind(scope:String,revision:String,sha:String,mode:Int){
            fun put(table:String){check(writableDatabase.insertWithOnConflict(table,null,ContentValues().apply{put("scope",scope);put("source",revision);put("sha",sha)},SQLiteDatabase.CONFLICT_REPLACE)>=0)}
            put("source_seen")
            if(seen(scope,sha,mode))put(sourceTable(mode))
        }
        fun tileSeen(scope:String,sha:String,pixel:String):Boolean{
            require(p.sha.matches(pixel))
            return readableDatabase.rawQuery("SELECT 1 FROM full_tiles WHERE scope=? AND sha=? AND pixel=?",arrayOf(scope,sha,pixel)).use{it.moveToFirst()}
        }
        fun complete(scope:String,sha:String,terminal:JSONObject,mode:Int,progress:Cursor?=null,pixels:Set<String> = emptySet()):Boolean{
            val finished=if(mode<3)true else checkNotNull(progress).let{it.next==it.total}
            val db=writableDatabase;db.beginTransaction()
            try{
                if(mode>=3)for(pixel in pixels){
                    require(p.sha.matches(pixel))
                    db.insertWithOnConflict("full_tiles",null,ContentValues().apply{put("scope",scope);put("sha",sha);put("pixel",pixel)},SQLiteDatabase.CONFLICT_IGNORE)
                }
                if(finished){
                    val entry=ContentValues().apply{put("scope",scope);put("sha",sha)}
                    db.insertWithOnConflict("learned",null,entry,SQLiteDatabase.CONFLICT_IGNORE)
                    if(mode>=2)db.insertWithOnConflict("detail_learned",null,entry,SQLiteDatabase.CONFLICT_IGNORE)
                    if(mode>=3){
                        db.insertWithOnConflict("full_learned",null,entry,SQLiteDatabase.CONFLICT_IGNORE)
                        db.delete("full_progress","scope=? AND sha=?",arrayOf(scope,sha))
                        db.delete("state","scope=? AND name=?",arrayOf(scope,"source"))
                    }
                }else{
                    val next=checkNotNull(progress)
                    require(next.next in 1 until next.total)
                    check(db.insertWithOnConflict("full_progress",null,ContentValues().apply{
                        put("scope",scope);put("sha",sha);put("next",next.next);put("total",next.total)
                        put("width",next.width);put("height",next.height)
                    },SQLiteDatabase.CONFLICT_REPLACE)>=0)
                }
                put(db,scope,"head",terminal.toString())
                db.delete("state","scope=? AND name=?",arrayOf(scope,"active"))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return finished
        }
    }

    /** Separate private training spool. A remote original is fetched once
     * per full-image curriculum, not once for every numerical batch. Its
     * hash and live catalogue revision are still rechecked. */
    private fun spool(c:Context,key:String,sha:String):File{
        require(p.sha.matches(key)&&p.sha.matches(sha))
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-e08-source/$key")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        return File(root,sha+".original").also{require(it.canonicalFile==it)}
    }
    private fun original(c:Context,key:String,sha:String,bytes:Long,file:File?,s:CancellationSignal,current:()->Unit):File?{
        val target=spool(c,key,sha)
        if(NexusE08VisualSpool.matches(target,bytes,sha,s))return target
        if(file==null)return null
        current();require(file.isFile&&file.length()==bytes)
        val dir=checkNotNull(target.parentFile)
        val stage=File.createTempFile("pending-",".original",dir)
        try{
            // Do not share a writable inode with the original provider.
            // Copy once on the same local volume, then verify and seal it.
            require(NexusPhoneBudget.spendable(dir)>=bytes){"Free space to retain this exact original during training."}
            file.inputStream().use{input->stage.outputStream().use{output->
                val block=ByteArray(131072);var count=0L
                while(true){current();val n=input.read(block);if(n<0)break;if(n==0)continue
                    require(n<=bytes-count);output.write(block,0,n);count+=n}
                require(count==bytes);output.fd.sync()
            }}
            current();require(NexusOriginalStore.matches(stage,bytes,sha){s.throwIfCanceled()})
            stage.setReadOnly()
            NexusE08VisualSpool.forget(target)
            try{Files.move(stage.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
            catch(_:java.nio.file.AtomicMoveNotSupportedException){Files.move(stage.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING)}
            // Only our content-addressed, superseded private training copies.
            dir.listFiles()?.filter{it!=target&&it.name.matches(Regex("[a-f0-9]{64}[.]original"))&&it.canonicalFile==it}
                ?.forEach{NexusE08VisualTileCache.remove(it);NexusE08VisualSpool.forget(it);it.delete()}
            return target
        }finally{stage.delete()}
    }

    // Only the native authenticated parent-address fields belong on wire.
    private fun wire(row:JSONObject)=JSONObject().put("job",row.getString("job"))
        .put("requestSha256",row.getString("requestSha256")).put("checkpointSha256",row.getString("checkpointSha256"))
    data class VisualParent(val pin:JSONObject,val tier:String,val growth:JSONArray?)
    fun parentSelection(c:Context):VisualParent?=Store(c).use{store->
        val key=scope(c).key;val row=store.get(key,"head")?.let(::JSONObject)?:return@use null
        VisualParent(wire(row),store.get(key,"capacityTier")?:"historic",row.optJSONObject(NexusE08PairedGrowth.FIELD)?.getJSONArray("components")?.let{JSONArray(it.toString())})
    }
    fun canReserveHoldout(c:Context)=!status(c,scope(c).key).running
    fun wasStudied(c:Context,sha:String):Boolean=Store(c).use{store->
        val key=scope(c).key
        store.seen(key,sha,1)||store.cursor(key,sha)!=null||
            store.get(key,"active")?.let(::JSONObject)?.optString("sha")==sha||
            store.get(key,"source")?.let(::JSONObject)?.optString("sha")==sha
    }
    fun head(c:Context):JSONObject?=parentSelection(c)?.pin
    internal fun ordinaryRawScope(c:Context)=scope(c).key
    internal fun ordinaryRawAccount(c:Context)=scope(c).account
    internal fun ordinaryRawComplete(c:Context)=complete(c,scope(c).key)
    internal fun ordinaryRawPaused(c:Context)=preferences(c).getBoolean(scope(c).key+":paused",false)
    fun enrolledTier(c:Context):String?=Store(c).use{store->
        val key=scope(c).key
        store.get(key,"capacityTier")?:if(store.get(key,"head")!=null||store.get(key,"active")!=null)"historic" else null
    }
    fun headTier(c:Context):String?=Store(c).use{store->
        val key=scope(c).key
        if(store.get(key,"head")==null)null else store.get(key,"capacityTier")?:"historic"
    }
    private fun capacityTier(c:Context,store:Store,key:String):NexusE08CapacityTiers.Tier{
        store.get(key,"capacityTier")?.let{return NexusE08CapacityTiers.get(it)}
        // Existing exact positive coverage and active journals cannot be
        // relabelled as a different-width pretraining bank. A genuinely
        // fresh Train directly selects the best physically admitted pair.
        val selected=if(store.get(key,"head")!=null||store.get(key,"active")!=null)NexusE08CapacityTiers.get("historic") else if(NexusIntegratedExecutables.acquisition(c,"E08")!=null){
            NexusE08CapacityTiers.get(NexusCreatorTraining.architectureSource(c,"E08").getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optString("recognitionCapacityTier","historic"))
        }else {
            val maximum=NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir)
            NexusE08CapacityTiers.select(NexusResidentBudget.unclaimed(c),maximum,NexusE08CapacityTiers.workCeiling(maximum))
        }
        store.set(key,"capacityTier",selected.id)
        return selected
    }
    data class Status(val message:String,val running:Boolean)
    /** Completion is persisted before downstream work is started. Key the
     * handoff by the actual signed encoder checkpoint so a killed worker can
     * retry it and a subsequently learned parent receives another handoff. */
    fun finishRawHandoff(c:Context,key:String,signal:CancellationSignal){
        if(!complete(c,key)||!automaticReady(c,key)||preferences(c).getBoolean("$key:paused",false))return
        val checkpoint=head(c)?.optString("checkpointSha256")?.takeIf{p.sha.matches(it)}?:return
        val prefs=preferences(c)
        if(prefs.getString("$key:handoffCheckpoint",null)==checkpoint)return
        fun current(){
            signal.throwIfCanceled()
            if(!complete(c,key)||!automaticReady(c,key)||prefs.getBoolean("$key:paused",false)||
                head(c)?.optString("checkpointSha256")!=checkpoint)throw android.os.OperationCanceledException()
        }
        // Labelled owner apertures are optional, not the admission gate
        // for independent ordinary-source semantic acquisition.
        current()
        try{NexusE08RawApertures.afterRaw(c,signal)}
        catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled()}
        current()
        try{NexusRawOrdinaryE08Motifs.runSlice(c,signal)}
        catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled()} // The durable autonomy lane also owns motif slices.
        current();NexusE08SemanticBootstrap.enqueue(c,waitForAdmission=true)
        current();check(prefs.edit().putString("$key:handoffCheckpoint",checkpoint).commit())
    }
    fun status(c:Context,key:String):Status{
        val prefs=preferences(c)
        return Status(prefs.getString("$key:message","Ready to learn visual features.").orEmpty(),prefs.getBoolean("$key:running",false))
    }
    fun complete(c:Context,key:String)=scope(c).key==key&&preferences(c).getBoolean("$key:complete",false)
    fun begin(c:Context):String{
        val key=scope(c).key
        val prefs=preferences(c)
        check(prefs.edit().putBoolean("$key:paused",false).putBoolean("$key:automatic",false).commit())
        // A completed visual pass already owns its native parent. Resume
        // an approved pending semantic population directly after process loss.
        if(prefs.getBoolean("$key:complete",false)&&NexusE08SemanticBootstrap.running(c)){
            NexusE08SemanticBootstrap.enqueue(c);return key
        }
        val edit=prefs.edit()
        if(prefs.getBoolean("$key:complete",false))edit.putLong("$key:order",-1L).putInt("$key:image",0).putBoolean("$key:complete",false)
        check(edit.putBoolean("$key:running",true).putString("$key:message","Learning from verified Library originals…").commit())
        schedule(c,key,false);return key
    }
    private fun autoAllowed(c:Context)=com.azrael.pixivdumpsync.AppPower.enabled(c)&&
        com.ailm.android.runtime.NexusAutomationPolicy.enabled(c,com.ailm.android.runtime.NexusAutomationPolicy.Feature.RECOGNITION)&&
        NexusInitiativePower.intensiveReady(c)
    fun isAutomatic(c:Context,key:String)=preferences(c).getBoolean("$key:automatic",false)
    fun automaticReady(c:Context,key:String)=!isAutomatic(c,key)||autoAllowed(c)
    /** Re-arm the same exact learning frontier when charging and idle.
     * Explicit Pause is sticky. A completed pass retains its cursor, so only
     * new/changed sources or deferred originals acquire numerical work. */
    fun automatic(c:Context,signal:CancellationSignal){
        signal.throwIfCanceled()
        if(!autoAllowed(c))return
        val key=scope(c).key
        val prefs=preferences(c)
        if(prefs.getBoolean("$key:paused",false))return
        if(!prefs.getBoolean("$key:running",false)){
            check(prefs.edit().putBoolean("$key:running",true).putBoolean("$key:automatic",true)
                .putString("$key:message","Continuing incremental visual learning when charging and idle.").commit())
        }
        schedule(c,key,false)
    }
    fun stop(c:Context,key:String){
        preferences(c).edit().putBoolean("$key:running",false).putBoolean("$key:paused",true)
            .putString("$key:message","Paused; signed visual encoder checkpoint retained.").commit()
        WorkManager.getInstance(c).cancelUniqueWork(WORK+key)
    }
    fun retry(c:Context,key:String){if(status(c,key).running)preferences(c).edit().putString("$key:message",
        "Waiting for the same verified original, working storage or the native learner. The previous checkpoint is preserved.").commit()}
    fun schedule(c:Context,key:String,again:Boolean,notBefore:Long?=null){
        val job=OneTimeWorkRequestBuilder<NexusE08VisualTrainingWorker>().setInputData(workDataOf("scope" to key))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiresCharging(isAutomatic(c,key)).setRequiredNetworkType(NetworkType.CONNECTED).build())
            .apply{if(notBefore!=null)setInitialDelay((notBefore-System.currentTimeMillis()).coerceAtLeast(0L),java.util.concurrent.TimeUnit.MILLISECONDS)}
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork(WORK+key,if(again)ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,job)
    }
    private fun acquire(c:Context,scope:Scope,store:Store,sha:String,bytes:Long,file:File?,revision:String,imageId:Int,signal:CancellationSignal,
                        current:()->Unit):StandaloneRuntime.E08RawDisposition?{
        val key=scope.key
        val old=store.get(key,"active")?.let(::JSONObject)?.takeIf{it.optString("sha")==sha&&it.optLong("bytes")==bytes&&it.optString("sourceRevision")==revision}
        val mode=old?.optInt("apertures",1)?:preferences(c).getInt("$key:apertures",3)
        if(store.seen(key,sha,mode))return StandaloneRuntime.E08RawDisposition.COMPLETE
        if(NexusE08SemanticBootstrap.reserved(c,sha))return StandaloneRuntime.E08RawDisposition.EXCLUDED
        fun boundary(){
            current();signal.throwIfCanceled()
            if(!automaticReady(c,key))throw android.os.OperationCanceledException()
            require(this.scope(c)==scope&&status(c,key).running){"The approved Library changed or training was paused."}
            NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
        }
        try{boundary()}catch(_:NexusVisualLesson.Problem){return StandaloneRuntime.E08RawDisposition.EXCLUDED}
        catch(_:NexusCreatorLessonSet.Problem){return StandaloneRuntime.E08RawDisposition.EXCLUDED}
        // Reserve stable source/artist holdout groups BEFORE any new raw
        // visual optimization. Legacy checkpoint ancestry is not retroactively
        // certified; already studied or active originals retain their real
        // curriculum. The held original still enters semantic evaluation
        // through a measured overview, without teaching the raw optimizer.
        if(store.held(key,sha)==null&&old==null&&store.cursor(key,sha)==null&&!store.seen(key,sha,1)&&
            store.get(key,"source")?.let(::JSONObject)?.optString("sha")!=sha){
            val cohort=NexusE08OrdinarySourceEvidence.trainingPartitionPin(c,sha,bytes,signal)
            if(NexusE08OrdinarySemantic.partition(cohort)=="held")store.reserve(key,sha,cohort)
        }
        store.held(key,sha)?.let{retained->
            if(!retained){
                val exact=file?:return null
                try{NexusRawOrdinaryE08Motifs.enrollReserved(c,key,imageId,sha,bytes,revision,exact,signal);boundary()}
                catch(_:NexusE08VisualSamples.Unsupported){store.retainHoldout(key,sha,sampled=false);return StandaloneRuntime.E08RawDisposition.EXCLUDED}
                store.retainHoldout(key,sha)
            }
            return StandaloneRuntime.E08RawDisposition.EXCLUDED
        }
        val parentRow=store.get(key,"head")?.let(::JSONObject)
        val parent=parentRow?.let(::wire)
        val tier=capacityTier(c,store,key)
        val inheritedRoster=parentRow?.optJSONObject(NexusE08PairedGrowth.FIELD)?.getJSONArray("components")
        val paired=if(old!=null)old.optJSONArray("pairedRoster") else inheritedRoster?:if(parent!=null&&tier.id=="historic"){
            val template=c.assets.open("asterion/"+tier.raw).use{JSONObject(it.readBytes().toString(Charsets.UTF_8))}
            NexusE08PairedGrowth.choose(template.getJSONObject("architecture"),NexusResidentBudget.unclaimed(c),NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir),economical=true)
        }else null
        val identity=JSONObject().put("schema","nexus.e08-visual-library-batch/1").put("scope",key).put("originalSha256",sha)
            .put("bytes",bytes).put("parent",parent?:JSONObject.NULL).put("template",tier.rawSha)
        if(paired!=null)identity.put("pairedRoster",paired)
        val legacyBinding=p.digest(identity)
        val legacy=mode==1&&old!=null&&old.optString("job")==NexusWritingLibrarySamples.job(legacyBinding)
        var source=file
        var position:Cursor?=null
        if(mode>=3){
            val prior=store.cursor(key,sha)
            // The active exact request may resume from its signed journal
            // without obtaining the source again. A new batch needs the
            // same verified private spool or a fresh authorized fetch.
            val frozen=old?.takeIf{it.has("first")}?.let{Cursor(it.getLong("first"),it.getLong("total"),it.getInt("width"),it.getInt("height"))}
            if(frozen!=null){require(prior==null&&frozen.next==0L||prior==frozen);position=frozen}
            else if(prior!=null)position=prior
            if(position==null){
                val exactSource=original(c,key,sha,bytes,file,signal,::boundary)?:return null
                source=exactSource
                val extent=try{NexusE08VisualSamples.extent(exactSource,signal)}
                    catch(_:NexusE08VisualSamples.Unsupported){exactSource.delete();return StandaloneRuntime.E08RawDisposition.EXCLUDED}
                val topology=NexusE08VisualApertures.Coverage(extent.first,extent.second,sha)
                position=Cursor(0,topology.count,extent.first,extent.second)
            }
            val cursor=checkNotNull(position)
            require(cursor.next in 0 until cursor.total&&NexusE08VisualApertures.Coverage(cursor.width,cursor.height,sha).count==cursor.total)
            identity.put("schema","nexus.e08-visual-library-batch/3").put("apertures","complete-original-space/3")
                .put("first",cursor.next).put("total",cursor.total).put("width",cursor.width).put("height",cursor.height)
            store.set(key,"source",JSONObject().put("sha",sha).put("bytes",bytes).put("sourceRevision",revision).put("imageId",imageId).toString())
        }else if(!legacy)identity.put("schema","nexus.e08-visual-library-batch/2").put("apertures","original-space/2")
        val binding=p.digest(identity);val id=NexusWritingLibrarySamples.job(binding)
        val inherited=NexusCreatorTraining.componentParentCapacityForJob(c,id,"E08",parent,signal)
        val maximum=old?.takeIf{it.optString("job")==id}?.getLong("maximum")
            ?:NexusCreatorSpans.successorMaximum(c.noBackupFilesDir.canonicalFile,id,
                NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir),inherited,signal)
        if(mode<3&&file==null&&old?.optString("job")!=id)return null
        val active=JSONObject().put("job",id).put("maximum",maximum).put("binding",binding)
            .put("sourceRevision",revision).put("sha",sha).put("bytes",bytes).put("apertures",mode).put("imageId",imageId)
        if(paired!=null)active.put("pairedRoster",paired)
        position?.let{active.put("first",it.next).put("total",it.total).put("width",it.width).put("height",it.height)}
        store.set(key,"active",active.toString())
        var verifiedPixels=emptySet<String>()
        fun enrollment(q:JSONObject){
            NexusLibraryLearningExecution.checkEnrollment(q,id,"E08",binding,maximum,listOf(sha))
            NexusCreatorTraining.visualTopology(q)
            val architecture=q.getJSONObject("proposal").getJSONObject("architecture")
            require(architecture.getJSONObject("source").optString("recognitionCapacityTier","historic")==tier.id)
            val actual=NexusE08PairedGrowth.roster(architecture)
            require(if(paired==null)actual==null else actual!=null&&actual.length()==paired.length()&&(0 until actual.length()).all{p.same(actual.getJSONObject(it),paired.getJSONObject(it))})
            if(mode>=3){
                val windows=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getJSONArray("visualWindows")
                val grouped=(0 until windows.length()).map(windows::getJSONObject).groupBy{it.getString("pixelSha256")}
                require(grouped.all{(pixel,rows)->p.sha.matches(pixel)&&rows.map{it.getInt("phase")}.toSet()==setOf(0,1,2,3)})
                verifiedPixels=grouped.keys
            }
        }
        return NexusIntegratedExecutables.learningLease(c,"E08"){
            NexusPhoneBudget.exclusive(c,signal){NexusCreatorDrafts(c,id).exclusive draft@{
                boundary()
                val stored=NexusCreatorTraining.committedLibraryComponent(c,id,signal,::enrollment)
                fun retain(terminal:JSONObject,pixels:Set<String>):StandaloneRuntime.E08RawDisposition{
                    boundary()
                    val completed=position?.let{it.copy(next=minOf(it.total,Math.addExact(it.next,4L)))}
                    // The initial actual global/overview sample is already
                    // in this signed ordinary curriculum. Enrol a pointer,
                    // not another retained original or additional transfer,
                    // before advancing the raw encoder cursor.
                    if((position?.next?:0L)==0L&&terminal.optString("job")==id)try{
                        NexusRawOrdinaryE08Motifs.enroll(c,key,imageId,sha,bytes,revision,id,terminal.getString("requestSha256"))
                    }catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled()} // The existing raw encoder acquisition is independently usable.
                    val finished=store.complete(key,sha,terminal,mode,completed,pixels)
                    if(finished&&mode>=3){
                        val source=spool(c,key,sha)
                        NexusE08VisualTileCache.remove(source)
                        NexusE08VisualSpool.forget(source);source.delete()
                    }
                    return if(finished)StandaloneRuntime.E08RawDisposition.COMPLETE else StandaloneRuntime.E08RawDisposition.CONTINUE
                }
                fun learned()=retain(NexusCreatorTraining.visualTerminal(c,id,signal),verifiedPixels)
                if(stored?.progress?.getBoolean("complete")==true)return@draft learned()
                val request=if(stored==null){
                    val exact=if(mode>=3)original(c,key,sha,bytes,source,signal,::boundary) else source
                    if(exact==null)return@draft null
                    val cursor=position
                    val crops=try{NexusE08VisualSamples.capture(exact,sha,bytes,signal,::boundary,cursor?.next,cursor?.let{it.width to it.height},
                        if(mode>=3)({NexusE08VisualSpool.matches(exact,bytes,sha,signal)})else null,
                        if(mode>=3)c else null,maximum)}
                        catch(_:NexusE08VisualSamples.Unsupported){return@draft StandaloneRuntime.E08RawDisposition.EXCLUDED}
                    // The native masked objective depends solely on the exact
                    // RGB bytes and four mask phases, not the tile location.
                    // Identical pixels already trained within this original
                    // add no new supervision. Advance only that coverage,
                    // under the previous authenticated numerical parent.
                    if(mode>=3){
                        val pixels=crops.map{it.evidence(sha).getString("pixelSha256")}.toSet()
                        if(pixels.isNotEmpty()&&pixels.all{store.tileSeen(key,sha,it)})
                            return@draft retain(checkNotNull(parentRow),pixels)
                    }
                    val graph=c.assets.open("asterion/"+tier.raw).use{it.readBytes()}
                    if(paired!=null)NexusNativeHost.initialize(c)
                    NexusE08VisualSamples.request(graph,id,binding,sha,crops,maximum,parent,tier,paired)
                }else null
                NexusLessonCustody.enroll(c,signal){
                    boundary();NexusNativeHost.initialize(c)
                    fun reserve()=NexusPhoneBudget.beforeSlice(c,signal,id,maximum,inherited)
                    if(stored==null)NexusCreatorTraining.advanceLibraryComponent(c,checkNotNull(request),signal,::boundary,::reserve){}
                    else NexusCreatorTraining.continueLibraryComponent(c,stored.cursor,signal,::boundary,::reserve,::enrollment){}
                    val after=checkNotNull(NexusCreatorTraining.committedLibraryComponent(c,id,signal,::enrollment)?.progress)
                    require(after.getInt("step")== (stored?.cursor?.step?:0)+4)
                    if(after.getBoolean("complete"))learned()else StandaloneRuntime.E08RawDisposition.CONTINUE
                }
            }}
        }
    }
    fun run(c:Context,key:String,signal:CancellationSignal):StandaloneRuntime.E08LearningSlice?{
        val scope=scope(c)
        if(scope.key!=key){preferences(c).edit().putBoolean("$key:running",false).putString("$key:message","The connected Library changed; its previous checkpoint is retained.").commit();return null}
        if(!status(c,key).running||!automaticReady(c,key))return null
        val prefs=preferences(c)
        val next=Store(c).use{store->
            // Existing global-image learning remains the numerical parent.
            // Start one resumable original-detail learning pass only during
            // Train, never by reopening the Library or reindexing it.
            if(prefs.getInt("$key:apertures",1)<3&&store.get(key,"active")==null){
                check(prefs.edit().putInt("$key:apertures",3).putLong("$key:order",-1L).putInt("$key:image",0).commit())
            }
            val mode=prefs.getInt("$key:apertures",1)
            val order=prefs.getLong("$key:order",-1L);val id=prefs.getInt("$key:image",0)
            var revision:String?=null;var imageId=0
            fun belongs(marker:JSONObject?,image:Int):Boolean=marker!=null&&(
                marker.optInt("imageId",0)==image||image==imageId&&revision!=null&&marker.optString("sourceRevision")==revision)
            val activeImage=(store.get(key,"active")?:store.get(key,"source"))?.let(::JSONObject)
                ?.optInt("imageId",0)?.takeIf{it>0}
            StandaloneRuntime.trainE08RawSlice(order,id,scope.account,signal,{image,pin->
                imageId=image;revision=p.digest("$image:"+pin.toString())
                store.seenSource(key,checkNotNull(revision),mode)||pin.sha256?.let{store.seen(key,it,mode)||store.held(key,it)==true||NexusE08SemanticBootstrap.reserved(c,it)}==true
            },{pin,current->
                val source=checkNotNull(revision);val active=store.get(key,"active")?.let(::JSONObject)
                    ?:store.get(key,"source")?.let(::JSONObject)
                val sha=active?.optString("sha")
                if(active==null||sha==null||!p.sha.matches(sha)||active.optString("sourceRevision")!=source||
                    active.optLong("bytes")!=pin.bytes||pin.sha256!=null&&pin.sha256!=sha)null
                else acquire(c,scope,store,sha,active.getLong("bytes"),null,source,imageId,signal,current).also{outcome->
                    if(outcome==StandaloneRuntime.E08RawDisposition.COMPLETE)store.bind(key,source,sha,mode)
                }
            },scopeKey=key,afterSourceChange=prefs.getLong("$key:sourceChange",0L),activeImage=activeImage,
                canDefer={image,_->!belongs(store.get(key,"active")?.let(::JSONObject),image)},
                releasePointer={image->
                    for(marker in listOf("active","source"))if(belongs(store.get(key,marker)?.let(::JSONObject),image))store.clear(key,marker)
                }){original,current->
                val source=checkNotNull(revision)
                val outcome=checkNotNull(acquire(c,scope,store,original.sha,original.bytes,original.file,source,imageId,signal,current))
                if(outcome==StandaloneRuntime.E08RawDisposition.COMPLETE)store.bind(key,source,original.sha,mode)
                outcome
            }
        }
        if(!status(c,key).running)return null
        val migrate=prefs.getInt("$key:apertures",1)<3&&Store(c).use{it.get(key,"active")==null}
        check(prefs.edit().putLong("$key:order",next.order).putInt("$key:image",next.imageId)
            .putString("$key:message",if(migrate)"Continuing original-detail learning from the retained encoder." else next.message)
            .putBoolean("$key:complete",next.complete&&!migrate)
            .apply{next.sourceChangeSequence?.let{putLong("$key:sourceChange",it)}}
            .putBoolean("$key:running",!next.complete||migrate).commit())
        return next
    }
}
class NexusE08VisualTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val key=inputData.getString("scope")?:return Result.failure()
        if(!NexusE08VisualTraining.automaticReady(applicationContext,key))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(applicationContext,signal)
        val power=if(NexusE08VisualTraining.isAutomatic(applicationContext,key))NexusInitiativePower.watch(applicationContext,signal)else null
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(applicationContext,key,"E08"))}
            signal.throwIfCanceled()
            // Resume the handoff even if the previous worker committed its
            // terminal curriculum cursor but was killed before publication.
            NexusE08VisualTraining.finishRawHandoff(applicationContext,key,signal)
            val next=NexusE08VisualTraining.run(applicationContext,key,signal)?:return Result.success()
            if(isStopped)return Result.success()
            if(next.retry)return Result.retry()
            if(NexusE08VisualTraining.status(applicationContext,key).running)NexusE08VisualTraining.schedule(applicationContext,key,true,next.nextRetryAt)
            else if(next.complete)NexusE08VisualTraining.finishRawHandoff(applicationContext,key,signal)
            Result.success()
        }catch(e:InterruptedException){Thread.currentThread().interrupt();Result.retry()}
        catch(e:Exception){if(isStopped)Result.success()else{NexusE08VisualTraining.retry(applicationContext,key);Result.retry()}}
        finally{power?.close();learning.close()}
    }
}
