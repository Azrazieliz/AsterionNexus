package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.NexusArtworkCatalogEntry
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException

/** Supplies the canonical Core Start action with its existing connected Nexus
 * library. This consumes directory metadata only: no acquisition, hashing,
 * thumbnails, original downloads, inference or moves are performed here. */
object NexusArtworkCatalogBridge {
    const val EVIDENCE_PREFS = "nexus_artwork_catalog_intake_v1"

    fun install(context: Context) {
        val app = context.applicationContext
        StandaloneRuntime.installNexusOriginalReader { imageId, uri ->
            if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY) null
            else NexusCloudIdentity.openForAnalysis(app,imageId,uri)
        }
        StandaloneRuntime.installNexusArtworkCatalogPreparation { keepGoing -> prepare(app, keepGoing) }
    }

    private fun prepare(context: Context, keepGoing: () -> Boolean): Map<String, Any> {
        val evidence = context.getSharedPreferences(EVIDENCE_PREFS, Context.MODE_PRIVATE)
        val store = StandaloneRuntime.nexusArtworkCatalogStore()
        var registered = 0L
        var changed = 0L
        var excluded = 0L
        var conflicts = 0L
        var visited = 0L
        var completed = 0L
        var generation = 0L
        var lastSaved = 0L
        val failures = mutableListOf<String>()
        fun save(status: String, force: Boolean = false, error: String = "") {
            val now = System.currentTimeMillis()
            if (!force && now - lastSaved < 1000L) return
            val edit = evidence.edit().putString("status", status).putLong("updated_at_ms", now)
                .putLong("registered_rows", registered).putLong("changed_rows", changed)
                .putLong("excluded_rows", excluded).putLong("visited_rows", visited)
                .putLong("conflict_rows_this_run", conflicts)
                .putLong("completed_accounts_this_run", completed).putLong("catalogue_generation", generation)
                .putString("error_type", error)
            if (force) for ((key, value) in store.statistics()) if (value is Number) edit.putLong(key, value.toLong())
            check(edit.commit()) { "Catalogue preparation evidence could not be saved" }
            lastSaved = now
        }
        return try {
            if (!keepGoing()) throw InterruptedIOException("Catalogue preparation interrupted")
            val accounts = FgTeraboxClient.accounts(context).map { it.scope }.distinct()
            store.connectedAccounts(accounts, keepGoing)
            save("preparing", true)
            for (account in accounts) {
                if (!keepGoing()) throw InterruptedIOException("Catalogue preparation interrupted")
                try {
                val client = FgTeraboxClient.forScope(context, account)
                fun allowed(): Boolean = keepGoing() && !Thread.currentThread().isInterrupted &&
                    runCatching { client.requireScope(account); true }.getOrDefault(false)
                FgTeraboxSearchIndex(context, client, account, null).use { index ->
                    val snapshot = index.prepareArtworkCatalog { allowed() }
                    generation = snapshot.toLong()
                    var cursor = store.beginAccount(account, snapshot)
                    while (true) {
                        if (!allowed()) throw InterruptedIOException("Catalogue preparation interrupted or account disconnected")
                        val page = index.artworkMetadataPage(snapshot, cursor, 256)
                        if (page.isEmpty()) break
                        val entries = page.map { item ->
                            NexusArtworkCatalogEntry(account, item.path, item.fsId,
                                FgTeraboxDocumentsProvider.uriForAccount(account, item.path, item.size).toString(),
                                FgTeraboxDocumentsProvider.folderUriForAccount(account, "/").toString(),
                                FgTeraboxDocumentsProvider.folderUriForAccount(account, item.parent).toString(),
                                item.name, FgTeraboxClient.mime(item.name), item.size, item.modified, item.checksum,
                                NexusFolderPolicy.visible("Gallery", item.path, FgTeraboxClient.mime(item.name), false))
                        }
                        val result = store.importPage(account, snapshot, cursor, entries, ::allowed)
                        cursor = result.cursor
                        registered += result.registered
                        changed += result.changed
                        excluded += result.excluded
                        conflicts += result.conflicts
                        visited += entries.size
                        save("preparing")
                    }
                    if (!allowed()) throw InterruptedIOException("Catalogue preparation interrupted or account disconnected")
                    store.finishAccount(account, snapshot)
                    completed++
                    save("preparing")
                }
                } catch (error: Exception) {
                    if (!keepGoing() || Thread.currentThread().isInterrupted || error is InterruptedException) throw error
                    // Preserve the account's committed cursor. Never call
                    // finishAccount for a failed or incomplete enumeration.
                    // Do not suppress processing of the other accounts.
                    failures += error.javaClass.simpleName
                    save("preparing", true, error.javaClass.simpleName)
                }
            }
            if (!keepGoing()) throw InterruptedIOException("Catalogue preparation interrupted")
            val complete = failures.isEmpty()
            save(if (complete) "completed" else "partial", true, failures.distinct().joinToString(","))
            mapOf("ok" to complete, "status" to if (complete) "catalogue_prepared" else "catalogue_partial",
                "registered" to registered, "changed" to changed, "excluded" to excluded,
                "conflicts" to conflicts, "accounts" to completed, "failed_accounts" to failures.size,
                "message" to when {
                    !complete -> "$completed account(s) prepared; ${failures.size} unavailable account(s) retained for retry (${failures.distinct().joinToString(",")})."
                    conflicts > 0 -> "$conflicts replaced or ambiguous original(s) excluded; previous recognition retained."
                    else -> "Connected library metadata is ready."
                })
        } catch (error: Exception) {
            val interrupted = error is InterruptedException || error is InterruptedIOException || !keepGoing()
            runCatching { save(if (interrupted) "interrupted" else "failed", true, error.javaClass.simpleName) }
            mapOf("ok" to false, "status" to if (interrupted) "interrupted" else "catalogue_unavailable",
                "message" to if (interrupted) "Library preparation interrupted; committed metadata will resume."
                else "Connected library metadata could not be prepared: " + (error.message ?: error.javaClass.simpleName).take(160))
        }
    }
}
