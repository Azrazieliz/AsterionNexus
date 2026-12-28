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
    }
    fun wake(c: Context) {
        if(current(c)?.optBoolean("enabled") != true) return
        val work=OneTimeWorkRequestBuilder<NexusK07IntakeWorker>()
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(WORK,ExistingWorkPolicy.APPEND_OR_REPLACE,work)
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
            val pending = NexusK01IdentificationIntake.pending(c, signal)
            var registered = 0
            var unresolved = 0
            var retryPending=false
            for (source in pending) {
                signal.throwIfCanceled()
                if (NexusK07IntakeQueue.current(c)?.toString() != row.toString()) return Result.success()
                try {
                    NexusK07Transfer.completeIndependentIntake(c,file,g,key,source,null,signal,current={
                        if(NexusK07IntakeQueue.current(c)?.toString()!=row.toString()||isStopped)throw android.os.OperationCanceledException()
                    })
                    if (NexusK07Transfer.associated(c, source, signal)) registered++ else unresolved++
                } catch (e: android.os.OperationCanceledException) {
                    throw e
                } catch (e: Exception) {
                    unresolved++
                    retryPending=retryPending||NexusK07IntakePlan.retryable(e)
                }
            }
            NexusK07IntakeQueue.report(c, "$registered registered · $unresolved need identity or writer review")
            return if(retryPending)Result.retry() else Result.success()
        } catch (e: android.os.OperationCanceledException) {
            return Result.retry()
        } catch (e: Exception) {
            NexusK07IntakeQueue.report(c, e.message ?: "K07 writer unavailable")
            return Result.retry()
        }
    }
}
