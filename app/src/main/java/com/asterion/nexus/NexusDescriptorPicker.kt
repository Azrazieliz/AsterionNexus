package com.asterion.nexus

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.azrael.pixivdumpsync.AsterionHomeActivity
import com.azrael.pixivdumpsync.ResourceDownloads
import com.azrael.pixivdumpsync.TorrentArea

/** A launch has one immutable destination, including after Activity recreation.
 * No global "last folder", persisted document grant, or transfer on selection. */
internal class NexusDescriptorPicker(host: ComponentActivity) {
    private var busy = false
    private val launchers = TorrentArea.entries.associateWith { area ->
        host.activityResultRegistry.register("nexus.descriptor.v1." + area.name, host,
            ActivityResultContracts.StartActivityForResult()) { result ->
            busy = false
            deliver(host, area, result.resultCode, result.data)
        }
    }

    private fun open(area: TorrentArea, request: Intent) {
        if (busy) return
        busy = true
        try {
            launchers.getValue(area).launch(request)
        } catch (failure: RuntimeException) {
            busy = false
            throw failure
        }
    }

    companion object {
        internal fun folder(area: TorrentArea) = when (area) {
            TorrentArea.GAMES -> "Games"
            TorrentArea.BOOKS -> "Books"
            TorrentArea.ADULT -> "Videos"
        }

        internal fun code(area: TorrentArea) = when (area) {
            TorrentArea.GAMES -> 5223
            TorrentArea.BOOKS -> 5224
            TorrentArea.ADULT -> 5225
        }

        internal fun area(request: Int) = TorrentArea.entries.firstOrNull { code(it) == request }

        fun pick(activity: Activity, area: TorrentArea) {
            val request = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/x-bittorrent", "application/octet-stream"))
            }
            try {
                when (activity) {
                    is NexusPremiumHomeActivity -> activity.descriptors.open(area, request)
                    is AsterionHomeActivity -> activity.startActivityForResult(request, code(area))
                    else -> notice(activity, "Open this preview in Downloads.")
                }
            } catch (_: RuntimeException) {
                notice(activity, "Android couldn’t open the file picker. Try again.")
            }
        }

        fun consume(host: AsterionHomeActivity, code: Int, resultCode: Int, data: Intent?): Boolean {
            if (code == 5222) {
                // A pending pre-migration request cannot prove which folder it targeted.
                if (resultCode == Activity.RESULT_OK) notice(host, "Choose the destination again to preview this file.")
                return true
            }
            val area = area(code) ?: return false
            deliver(host, area, resultCode, data)
            return true
        }

        private fun deliver(host: Activity, area: TorrentArea, resultCode: Int, data: Intent?) {
            if (resultCode != Activity.RESULT_OK || host.isFinishing || host.isDestroyed) return
            val document = try {
                val clip = data?.clipData
                val single = if (clip?.itemCount == 1) clip.getItemAt(0).uri else null
                (data?.data ?: single)?.takeIf { uri ->
                    uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank() &&
                        (clip == null || single == uri) && data?.hasExtra(Intent.EXTRA_STREAM) != true
                }
            } catch (_: RuntimeException) { null }
            if (document == null) {
                notice(host, "Select one readable .torrent document for " + folder(area) + ".")
                return
            }
            ResourceDownloads.onTorrentPicked(host, document, folder(area))
        }

        private fun notice(host: Activity, message: String) =
            Toast.makeText(host, message, Toast.LENGTH_LONG).show()
    }
}
