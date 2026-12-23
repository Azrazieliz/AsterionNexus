package com.ailm.android.runtime

/** Host → Fusion signal. An unverified original never authorizes inference
 * or a replacement of prior identity, even when a transport error is nested. */
class ArtworkOriginalIntegrityException(cause: Throwable? = null) :
    java.io.IOException("Artwork original integrity mismatch", cause)

/** A positive, absolute deadline from the existing provider admission gate. */
class ArtworkOriginalCooldownException(val retryAtMs: Long, cause: Throwable) :
    java.io.IOException("Artwork provider asked to defer reading", cause) {
    init { require(retryAtMs > 0L) }
}

/** A verified cloud adapter exhausted its immediate recovery without
 * obtaining any source evidence. The automatic cursor must keep this row. */
class ArtworkOriginalConnectionException(cause: Throwable) :
    java.io.IOException("Artwork provider connection interrupted", cause)

/** An unreachable TeraBox host is not evidence about an individual image.
 * Only actual transport failures enter the alternate keyset. Integrity errors,
 * missing documents, owner revocation and failures in other providers keep
 * their ordinary per-original handling. */
internal object AutomationSourcePolicy {
    const val DNS = "cloud_dns"
    const val CONNECTION = "cloud_connection"
    const val COOLDOWN = "cloud_provider_cooldown"
    const val ACCOUNT_DIRECTORY = "cloud_account_directory"
    const val ACCOUNT_SESSION = "cloud_account_session"
    const val READS = "source_reads"
    const val INTEGRITY = "original_integrity_mismatch"
    const val STAGING_STORAGE = "insufficient_staging_storage"
    private const val MAX_LOCAL_WAKE_MS = 86_400_000L
    // Keep the donor SAF authority remote in both the SQL keyset and
    // Kotlin transport handling. The slash is part of the authority boundary.
    private val CLOUD_PREFIXES = listOf(
        "content://com.asterion.nexus.terabox.documents/",
        "content://com.openlocal.office.terabox.documents/",
        "terabox:",
    )
    private val CLOUD = CLOUD_PREFIXES.joinToString(" OR ", "(", ")") { prefix ->
        "SUBSTR(COALESCE(i.uri,''),1,${prefix.length})='$prefix' COLLATE NOCASE"
    }
    /** A partial directory can narrow *ordinary* pending eligibility only.
     * Exact missing-account bindings, ambiguous legacy cloud URIs, and
     * unrelated/malformed scope identifiers never match this predicate. */
    fun checkedAccountSelection(scopes: Set<String>, includeIndependent: Boolean = true): Selection {
        require(scopes.isNotEmpty())
        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        require(scopes.all(uuid::matches))
        // A single bound value also works beyond SQLite's variable-number limit.
        val members = scopes.sorted().joinToString("|", prefix="|", postfix="|")
        val cloudClause = if (includeIndependent) "NOT $CLOUD OR" else "$CLOUD AND"
        return Selection("($cloudClause (b.authorized=1 AND b.conflicted=0 AND typeof(b.remote_id)='integer' AND b.remote_id>0 " +
            "AND typeof(b.checksum)='text' AND length(b.checksum)=32 AND length(CAST(b.checksum AS BLOB))=32 AND lower(b.checksum) NOT GLOB '*[^a-f0-9]*' AND instr(?, '|' || b.account || '|') > 0))", arrayOf(members))
    }

    fun isCloud(uri: String): Boolean = CLOUD_PREFIXES.any { prefix ->
        uri.length >= prefix.length && prefix.indices.all { i ->
            val c = uri[i]
            // SQLite NOCASE folds ASCII only. Do not interpret Unicode
            // lookalike domains as a TeraBox provider in just one partition.
            c == prefix[i] || (c in 'A'..'Z' && c.lowercaseChar() == prefix[i])
        }
    }

    data class TransportProblem(val code: String, val retryAtMs: Long = 0L)

    fun transportFailure(uri: String, error: Throwable): String? = transportProblem(uri, error)?.code

    fun transportProblem(uri: String, error: Throwable): TransportProblem? {
        if (!isCloud(uri) || Thread.currentThread().isInterrupted) return null
        var cause: Throwable? = error
        var transport: TransportProblem? = null
        var provenAdapterOutage = false
        fun result() = transport ?: if (provenAdapterOutage) TransportProblem(CONNECTION) else null
        repeat(8) {
            val current = cause ?: return result()
            when (current) {
                is ArtworkOriginalCooldownException -> if (current.retryAtMs > (transport?.retryAtMs ?: 0L))
                    transport = TransportProblem(COOLDOWN, current.retryAtMs)
                is java.net.UnknownHostException -> if (transport == null) transport = TransportProblem(DNS)
                is ArtworkOriginalConnectionException -> provenAdapterOutage = true
                // SocketTimeoutException extends InterruptedIOException, but
                // is a connection timeout rather than an owner/OS stop.
                is java.net.SocketTimeoutException, is java.net.ConnectException,
                is java.net.NoRouteToHostException -> if (transport == null) transport = TransportProblem(CONNECTION)
                // A seekable provider cannot propagate typed socket
                // exceptions over a proxy descriptor, but Android preserves
                // these exact errno values when its original read fails.
                is android.system.ErrnoException -> if (transport == null && current.errno in intArrayOf(
                    android.system.OsConstants.ETIMEDOUT, android.system.OsConstants.ENETUNREACH,
                    android.system.OsConstants.EHOSTUNREACH,
                )) transport = TransportProblem(CONNECTION)
                // Keep scanning past a timeout candidate. An authoritative
                // source refusal anywhere in the observed chain wins.
                is SecurityException, is ArtworkOriginalIntegrityException, is java.io.FileNotFoundException,
                is java.nio.file.AccessDeniedException, is java.nio.file.NoSuchFileException,
                is javax.net.ssl.SSLException,
                is InterruptedException, is java.io.InterruptedIOException,
                is java.util.concurrent.CancellationException -> return null
            }
            cause = current.cause
        }
        // A deeper or cyclic chain could conceal a source refusal.
        return if (cause == null) result() else null
    }

    fun unavailable(code: String): Boolean = code == DNS || code == CONNECTION || code == COOLDOWN

    fun cooldownDeadline(snapshot: Map<String, Any>): Long =
        (snapshot["automation_source_retry_at_ms"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L

    /** A day is the longest local wake; a very long provider deadline
     * stays absolute and a wake before it checks local state only. */
    fun cooldownDelayMillis(deadline: Long, now: Long): Long =
        (deadline.coerceAtLeast(0L) - now.coerceAtLeast(0L)).coerceIn(0L, MAX_LOCAL_WAKE_MS)

    /** A local roster read failure is not a network or per-original failure.
     * Hold cloud work without interpreting earlier scope rows as current. */
    fun catalogueHold(preparation: Map<String, Any>): String =
        if (preparation["ok"] != false) "" else when (preparation["status"]) {
            "catalogue_accounts_unavailable" -> ACCOUNT_DIRECTORY
            "catalogue_session_required" -> ACCOUNT_SESSION
            else -> ""
        }

    fun holdCloud(code: String): Boolean = unavailable(code) || code in setOf(ACCOUNT_DIRECTORY, ACCOUNT_SESSION)

    /** This generation's first unread cloud image is never passed by the
     * main cursor. Independent rows may run ahead during an outage. Keep the
     * second high-water mark with the same commit, even for force-all runs. */
    data class Key(val order: Long, val id: Int) : Comparable<Key> {
        override fun compareTo(other: Key): Int =
            compareValuesBy(this, other, Key::order, Key::id)
    }
    data class Selection(val where: String, val args: Array<String>)
    data class Cursor(val main: Key, val independent: Key = main) {
        init { require(independent >= main) }

        fun advance(next: Key, independentOnly: Boolean, cloud: Boolean): Cursor {
            require(next > main && (cloud || next > independent))
            if (independentOnly) {
                require(!cloud)
                return copy(independent = next)
            }
            return Cursor(next, maxOf(independent, next))
        }

        /** Count and page use precisely the same eligibility suffix.
         * In a normal pass this is the original single indexed keyset. */
        fun selection(independentOnly: Boolean = false): Selection {
            val args = mutableListOf<String>()
            fun after(position: Key): String {
                val order = position.order.toString()
                args.addAll(listOf(order, order, order, position.id.toString()))
                return "(i.imported_order>=? AND (i.imported_order>? OR (i.imported_order=? AND i.image_id>?)))"
            }
            val sql = when {
                independentOnly -> after(independent) + " AND NOT " + CLOUD
                independent > main -> after(main) + " AND (" + CLOUD + " OR " + after(independent) + ")"
                else -> after(main)
            }
            return Selection(sql, args.toTypedArray())
        }
    }

    /** One actual successful image can be published before its preference
     * checkpoint. Only the exact previously saved two-key cursor may spend it. */
    data class CompletionStep(val before: Cursor, val after: Cursor) {
        init {
            require(if (after.main == before.main) after.independent > before.independent
                else after.main > before.main && after.independent == maxOf(before.independent, after.main))
        }
        val imageId: Int get() = if (after.main != before.main) after.main.id else after.independent.id
    }

    fun cursor(checkpoint: Map<String, Any>): Cursor {
        val main = Key((checkpoint["cursor_order"] as? Number)?.toLong() ?: -1L,
            (checkpoint["cursor_id"] as? Number)?.toInt() ?: 0)
        val order = (checkpoint["independent_order"] as? Number)?.toLong()
        val id = (checkpoint["independent_id"] as? Number)?.toInt()
        require((order == null) == (id == null))
        return Cursor(main, if (order != null && id != null) Key(order, id) else main)
    }

    fun retryDelaySeconds(streak: Int): Long = 30L shl streak.coerceIn(0, 3)

    /** Old requests already sleeping in WorkManager have no typed marker.
     * Permit the exact legacy source-wait state, not generic "queued". */
    fun waitingReason(snapshot: Map<String, Any>): String? {
        if (snapshot["automation_status"] != "queued") return null
        return when (snapshot["automation_source_wait"]) {
            DNS -> DNS
            CONNECTION -> CONNECTION
            COOLDOWN -> COOLDOWN
            ACCOUNT_DIRECTORY -> ACCOUNT_DIRECTORY
            ACCOUNT_SESSION -> ACCOUNT_SESSION
            READS -> READS
            else -> if (snapshot["automation_message"]?.toString()?.startsWith(
                "Five source reads were deferred. Continuing from the saved checkpoint after backoff.") == true)
                READS else null
        }
    }
    fun validSourceWake(reason: String, delayMs: Long, nextStreak: Int): Boolean {
        if (holdCloud(reason)) {
            if (nextStreak !in 1..4) return false
        } else if (reason != READS || nextStreak != 0) return false
        return delayMs in (retryDelaySeconds(nextStreak - 1) * 1000L)..MAX_LOCAL_WAKE_MS
    }

    data class SourceWorkRecovery(val delayMs: Long = 0L, val nextStreak: Int? = null)

    /** Rebuild only the missing request's timing from the exact saved hold.
     * A longer provider gate still wins. Older releases didn't retain the
     * request timing, so preserve the conservative fallback for them. */
    fun recoverSourceWork(snapshot: Map<String, Any>, now: Long): SourceWorkRecovery {
        val reason = waitingReason(snapshot) ?: return SourceWorkRecovery()
        val savedAt = snapshot["automation_updated_at_ms"] as? Long
        val wakeAt = snapshot["automation_source_wake_at_ms"] as? Long
        val streak = snapshot["automation_source_wake_streak"] as? Int
        val exact = snapshot["automation_source_wait"] == reason && savedAt != null && savedAt > 0L &&
            wakeAt != null && wakeAt >= savedAt && streak != null && validSourceWake(reason, wakeAt - savedAt, streak)
        val localDelay = if (exact) cooldownDelayMillis(checkNotNull(wakeAt), now) else {
            val ceiling = retryDelaySeconds(if (holdCloud(reason)) 3 else 0) * 1000L
            if (savedAt == null || savedAt !in 1L..now) ceiling else
                (ceiling - (now - savedAt)).coerceAtLeast(0L)
        }
        val providerDelay = if (holdCloud(reason)) cooldownDelayMillis(cooldownDeadline(snapshot), now) else 0L
        return SourceWorkRecovery(maxOf(localDelay, providerDelay), streak.takeIf { exact })
    }

    fun ownerRetryAvailable(snapshot: Map<String, Any>, now: Long = System.currentTimeMillis()): Boolean =
        waitingReason(snapshot)?.let { !holdCloud(it) || cooldownDelayMillis(cooldownDeadline(snapshot), now) == 0L } == true

    fun mayRetry(snapshot: Map<String, Any>, saved: Map<String, Any>, expected: Long,
                 observedUpdate: Long, ownerPaused: Boolean): Boolean =
        ownerRetryAvailable(snapshot) && observedUpdate > 0L &&
            snapshot["automation_updated_at_ms"] == observedUpdate &&
            !ownerPaused && expected >= 0L && snapshot["automation_generation"] == expected &&
            saved["checkpoint_present"] == true &&
            ((saved["cursor_id"] as? Number)?.toInt() ?: -1) >= 0 &&
            saved["force_all"] is Boolean && saved["failed_only"] is Boolean &&
            !(saved["force_all"] == true && saved["failed_only"] == true)
}
