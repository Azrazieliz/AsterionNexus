package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.content.Context
import org.json.JSONObject

/** Asterion Control submits to the owning Downloader queue. URLs stay in its existing vault. */
internal object NexusSignedDownloads {
    const val ACTION = "download.enqueue"
    private const val CONTROL = "com.asterion.control"
    private val browserId = Regex("browser-[a-f0-9-]{36}")
    private val lock = Any()

    private fun result(id: String, ok: Boolean, status: String, reason: String? = null) =
        JSONObject().put("request_id", id).put("ok", ok).put("status", status).apply {
            reason?.let { put("reason", it) }
        }

    private fun approved(context: Context, uid: Int): Boolean {
        val caller = AsterionPeerTrust.verifiedCaller(context, uid)
        return caller?.pkg == CONTROL && caller.approved
    }

    private fun receipts(context: Context) =
        context.getSharedPreferences("nexus_control_downloader_receipts_v1", Context.MODE_PRIVATE)

    @JvmStatic
    fun submit(context: Context, uid: Int, id: String, raw: String): JSONObject = synchronized(lock) {
        if (!browserId.matches(id) || raw.length > 4096)
            return@synchronized result(id, false, "rejected", "invalid_browser_download_request")
        if (!approved(context, uid))
            return@synchronized result(id, false, "rejected", "nexus_download_peer_approval_required")
        val payload = runCatching { JSONObject(raw) }.getOrNull()
            ?: return@synchronized result(id, false, "rejected", "invalid_download_payload")
        val url = payload.optString("url")
        if (payload.length() != 1 || url.length > 3500 || !url.startsWith("https://") || !SearchRanking.validUrl(url))
            return@synchronized result(id, false, "rejected", "verified_https_original_required")
        val hash = AsterionDownloadIPC.identifier(url, "ASSETS", CONTROL)
        val prefs = receipts(context)
        val previous = prefs.getString(id, null)
        if (previous != null) {
            if (previous != hash) return@synchronized result(id, false, "rejected", "request_id_collision")
            return@synchronized report(context, id, hash)
        }
        // Seal the binding before handing work to the owning queue. An uncertain
        // interruption is queried, never replayed through the same request ID.
        if (!prefs.edit().putString(id, hash).commit())
            return@synchronized result(id, false, "rejected", "download_receipt_storage_unavailable")
        try {
            InterAppDownloadDb(context).use { db ->
                check(db.enqueue(url, "ASSETS", "", CONTROL, approved = true) == hash)
            }
            AsterionDownloadWorker.schedule(context)
            report(context, id, hash)
        } catch (_: Exception) {
            result(id, false, "outcome_unknown", "query_existing_downloader_receipt")
        }
    }

    @JvmStatic
    fun operation(context: Context, uid: Int, id: String, cancel: Boolean): JSONObject? = synchronized(lock) {
        if (!browserId.matches(id)) return@synchronized null
        val hash = receipts(context).getString(id, null) ?: return@synchronized null
        if (!approved(context, uid))
            return@synchronized result(id, false, "rejected", "nexus_download_peer_approval_required")
        val cancelled = cancel && AsterionDownloadWorker.cancelQueued(context, hash, CONTROL)
        report(context, id, hash).apply {
            if (cancel && !cancelled && optString("status") != "cancelled")
                put("reason", "engine_already_running_or_terminal")
        }
    }

    private fun report(context: Context, id: String, hash: String): JSONObject {
        val receipt = InterAppDownloadDb(context).use { it.receipt(hash, CONTROL) }
            ?: return result(id, false, "outcome_unknown", "downloader_request_not_observed")
        val status = when (receipt.state) {
            "PENDING", "RETRY" -> "queued"
            "WAITING_APPROVAL" -> "awaiting_approval"
            "QUEUED" -> "running"
            "COMPLETED" -> "completed"
            "CANCELLED" -> "cancelled"
            "NEEDS_AUTH" -> "needs_auth"
            "ERROR" -> "failed"
            else -> "outcome_unknown"
        }
        val answer = result(id, status !in setOf("failed", "outcome_unknown"), status)
            .put("engine_receipt", hash).put("retry_attempts", receipt.attempts)
        if (receipt.downloadId > 0) {
            val manager = context.getSystemService(DownloadManager::class.java)
            runCatching {
                manager?.query(DownloadManager.Query().setFilterById(receipt.downloadId))?.use { row ->
                    if (row.moveToFirst()) {
                        val received = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val total = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        if (received >= 0) answer.put("bytes_received", received)
                        if (total >= 0) answer.put("total_bytes", total)
                    }
                }
            }
        }
        return answer
    }
}
