package com.azrael.pixivdumpsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.ailm.android.workers.LibraryAutomationWorker
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** An event, not an instruction to process any particular URI. The private
 * receiver accepts no source, account or action scope. Only normal automatic
 * admission may run, after checking the durable owner control and catalogue. */
class CatalogueCommitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != context.packageName + ".CATALOGUE_COMMITTED") return
        val pending = goAsync()
        val finished = AtomicBoolean()
        val handler = Handler(Looper.getMainLooper())
        val release = Runnable { if (finished.compareAndSet(false, true)) pending.finish() }
        // Never block a Binder or main thread. A refused/timed-out enqueue
        // cannot discard committed deltas; the normal watchdog reconciles them.
        handler.postDelayed(release, 5_000L)
        try {
            val result = LibraryAutomationWorker.enqueueLibraryDiscovery(context.applicationContext).result
            result.addListener({
                try { result.get() }
                catch (_: Exception) { Log.w("AsterionAutomation", "Private catalogue wake deferred") }
                finally { handler.removeCallbacks(release); release.run() }
            }, Executor { command -> command.run() })
        } catch (_: RuntimeException) {
            handler.removeCallbacks(release)
            release.run()
            Log.w("AsterionAutomation", "Private catalogue wake unavailable")
        }
    }
}
