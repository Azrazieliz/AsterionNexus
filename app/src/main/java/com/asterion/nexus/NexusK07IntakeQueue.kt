package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File

/** Persist only the owner's selected native writer opening, never the key
 * bytes. K01 publication and selection can occur independently of K07. */
internal object NexusK07IntakeQueue {
    private const val WORK = "nexus-k07-independent-character-intake"
    private fun prefs(c: Context) = c.getSharedPreferences(WORK, Context.MODE_PRIVATE)
    fun current(c: Context): JSONObject? = prefs(c).getString("opening", null)?.let(::JSONObject)
    fun enable(c: Context, file: File, grantUri: Uri, key: Uri, g: NexusNativeMigration.Grant, signal: CancellationSignal) {
        val rawGrant = NexusNativeMigration.readText(c, grantUri, signal)
        val actual = NexusNativeMigration.parse(rawGrant)
        val grantHash = NexusCorpusProtocol.digest(rawGrant)
        require(actual.namespace == g.namespace && actual.baseline == g.baseline && NexusCorpusProtocol.same(actual.source,g.source)&&
            NexusCorpusProtocol.same(actual.header,g.header)&&NexusCorpusProtocol.same(actual.trust.trust,g.trust.trust))
        require(NexusNativeMigration.status(c,file,g,key,signal).getJSONObject("nativeMigration").getString("mode") == "local-k07")
        NexusRetainedRead.retain(c,grantUri);NexusRetainedRead.retain(c,key)
        bind(c,file,grantUri,key,g,grantHash,true)
    }
    /** The ordinary retained living writer already carries owner authority.
     * Enroll its matching intake queue automatically unless deliberately
     * paused. A different writer never inherits the old writer's grant. */
    fun retainedWriter(c:Context,file:File,grantUri:Uri,key:Uri,g:NexusNativeMigration.Grant,grantHash:String){
        val old=current(c)
        val same=old?.optString("namespace")==g.namespace&&old?.optString("baseline")==g.baseline
        bind(c,file,grantUri,key,g,grantHash,!same||old?.optBoolean("enabled")!=false)
    }
    private fun bind(c:Context,file:File,grantUri:Uri,key:Uri,g:NexusNativeMigration.Grant,grantHash:String,enabled:Boolean){
        val row = JSONObject().put("grant",grantUri.toString()).put("key",key.toString()).put("grantHash",grantHash)
            .put("namespace",g.namespace).put("baseline",g.baseline).put("file",file.name).put("enabled",enabled)
        check(prefs(c).edit().putString("opening",row.toString()).commit())
        if(enabled)wake(c)
    }
    fun disable(c: Context) {
        val row=current(c) ?: return
        check(prefs(c).edit().putString("opening",row.put("enabled",false).toString()).commit())
        WorkManager.getInstance(c).cancelUniqueWork(WORK)
        WorkManager.getInstance(c).cancelAllWorkByTag(WORK)
    }
    fun wake(c: Context) {
        if(current(c)?.optBoolean("enabled") != true) return
        val work=OneTimeWorkRequestBuilder<NexusK07IntakeWorker>()
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(WORK,ExistingWorkPolicy.APPEND_OR_REPLACE,work)
    }
    /** New Character publication needs one exact source projection, not a
     * sweep through every K01, K05 and other retained Knowledge file. */
    fun characterChanged(c:Context,row:JSONObject){
        if(row.optBoolean("provisionalUnresolvedCharacter"))return
        val pin=NexusKnowledgeFiles.binding(row)
        require(pin.profile=="K01")
        runCatching{NexusAssetKnowledgeFrontier(c).use{it.offer(pin.namespace,pin.sha)}}
        val writer=current(c)?.takeIf{it.optBoolean("enabled")}?:return
        val request=OneTimeWorkRequestBuilder<NexusK07IntakeWorker>()
            .setInputData(workDataOf("characterNamespace" to pin.namespace,"characterSha" to pin.sha,
                "writerGrant" to writer.getString("grantHash"))).addTag(WORK)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        // Each source is independently schedulable. Native K07 owns the
        // existing exclusive transactional/CAS mutation authority.
        WorkManager.getInstance(c).enqueueUniqueWork("$WORK:${writer.getString("grantHash")}:${pin.sha}",
            ExistingWorkPolicy.KEEP,request)
    }
    fun report(c: Context, status: String) { prefs(c).edit().putString("status",status).apply() }
    fun report(c: Context): String = prefs(c).getString("status","").orEmpty()
}

class NexusK07IntakeWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    private val signal = CancellationSignal()
    override fun onStopped() {
        signal.cancel()
        super.onStopped()
    }
    override fun doWork(): Result {
        val c = applicationContext
        val row = NexusK07IntakeQueue.current(c) ?: return Result.success()
        if (!row.optBoolean("enabled")) return Result.success()
        val power=com.azrael.pixivdumpsync.AppPower.ticket(c)
        if(!com.azrael.pixivdumpsync.AppPower.current(c,power))return Result.retry()
        val watcher=Thread{
            try{while(!Thread.currentThread().isInterrupted&&!signal.isCanceled){
                if(!com.azrael.pixivdumpsync.AppPower.current(c,power)){signal.cancel();return@Thread}
                Thread.sleep(150)
            }}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}

        try {
            val uri = Uri.parse(row.getString("grant"))
            val key = Uri.parse(row.getString("key"))
            require(NexusRetainedRead.has(c, uri) && NexusRetainedRead.has(c, key)) { "K07 writer document access needs renewal" }
            val raw = NexusNativeMigration.readText(c, uri, signal)
            require(NexusCorpusProtocol.digest(raw) == row.getString("grantHash")) { "K07 writer grant changed" }
            val g = NexusNativeMigration.parse(raw)
            require(g.namespace == row.getString("namespace") && g.baseline == row.getString("baseline"))
            require(row.getString("file") == NexusNativeMigration.exactWorkingName("K07", g.baseline))
            val file = File(File(c.filesDir, "asterion-documents").canonicalFile, row.getString("file"))
            val ns=inputData.getString("characterNamespace")
            val sha=inputData.getString("characterSha")
            val pending = if(ns==null&&sha==null)NexusK01IdentificationIntake.pending(c,signal) else {
                require(ns!=null&&sha!=null)
                if(inputData.getString("writerGrant")!=row.getString("grantHash"))return Result.success()
                val current=NexusKnowledgeFiles.current(c,ns)
                if(current==null||current.optString("sha256")!=sha||current.optBoolean("provisionalUnresolvedCharacter")||NexusKnowledgeAutonomy.contradicted(c,current,signal))return Result.success()
                val inspected=NexusK01IdentificationIntake.inspect(c,current,signal)
                if(!NexusK01IdentificationIntake.nameReady(current,inspected.getJSONObject("identity")))return Result.success()
                val source=inspected.getJSONObject("source")
                if(NexusK07Transfer.associated(c,source,signal))emptyList()else listOf(source)
            }
            var registered = 0
            var unresolved = 0
            var retryPending=false
            for (source in pending) {
                signal.throwIfCanceled()
                if (NexusK07IntakeQueue.current(c)?.toString() != row.toString()) return Result.success()
                try {
                    fun checkCurrent(){
                        val current=NexusKnowledgeFiles.resolve(c,source.getString("namespace"),source.getString("sha256"))
                        require(!NexusKnowledgeAutonomy.contradicted(c,current,signal)){"Contradicted automatic Character original"}
                        if(current.optJSONObject("originalProjectIdentity")?.optBoolean("unnamedOriginal")==true){
                            val inspected=NexusK01IdentificationIntake.inspect(c,current,signal)
                            require(NexusK01IdentificationIntake.nameReady(current,inspected.getJSONObject("identity"))){"Name the original Character before K07 registration"}
                        }
                    }
                    checkCurrent()
                    NexusK07Transfer.completeIndependentIntake(c,file,g,key,source,null,signal,current={
                        if(NexusK07IntakeQueue.current(c)?.toString()!=row.toString()||isStopped)throw android.os.OperationCanceledException()
                        checkCurrent()
                    })
                    if (NexusK07Transfer.associated(c, source, signal)){
                        registered++
                        runCatching{NexusAssetKnowledgeFrontier(c).use{it.offer(source.getString("namespace"),source.getString("sha256"))}}
                        // Resume only the already durable exact Character
                        // task now that its actual K07 association is usable.
                        runCatching{NexusKnowledgeAutonomy.signerAvailable(c,source.getString("namespace"))}
                        runCatching{NexusInitiativeWorker.nudge(c,"knowledge")}
                    }else unresolved++
                } catch (e: android.os.OperationCanceledException) {
                    throw e
                } catch (e: Exception) {
                    unresolved++
                    retryPending=retryPending||NexusK07IntakePlan.retryable(e)||
                        e.message.orEmpty().contains("Another K07 transfer operation")
                }
            }
            NexusK07IntakeQueue.report(c, "$registered registered · $unresolved need identity or writer review")
            return if(retryPending)Result.retry() else Result.success()
        } catch (e: android.os.OperationCanceledException) {
            return Result.retry()
        } catch (e: Exception) {
            NexusK07IntakeQueue.report(c, e.message ?: "K07 writer unavailable")
            return Result.retry()
        }finally{watcher.interrupt();signal.cancel()}
    }
}
