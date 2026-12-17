package com.asterion.nexus

import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import com.azrael.pixivdumpsync.R
import java.io.ByteArrayOutputStream

/** Test-only source inspection fixture for a fresh offline phonepilot guest.
 * This verifies exact Library input and 1:1 pixels, not training or output. */
internal object NexusVisualLessonLibraryFixture {
    fun run(i: Instrumentation, args: Bundle, status: (String) -> Unit) {
        val c = i.targetContext
        val keys = args.keySet().filter { it.startsWith("nexus_") }.toSet()
        require(keys == setOf("nexus_visual_library_fixture", "nexus_expected_revision") &&
            args.getString("nexus_visual_library_fixture") == "true" &&
            c.packageName == "com.asterion.nexus.testphone1111" &&
            i.context.packageName == c.packageName + ".test" &&
            c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            Build.HARDWARE in setOf("ranchu", "goldfish") && Build.PRODUCT.startsWith("sdk") &&
            Build.SUPPORTED_ABIS.firstOrNull() == "x86_64")
        val revision = args.getString("nexus_expected_revision").orEmpty()
        check(revision.matches(Regex("[0-9a-f]{40}")) && c.getString(R.string.nexus_source_revision) == revision)
        val network = checkNotNull(c.getSystemService(ConnectivityManager::class.java))
        fun offline() {
            check(network.activeNetwork == null && network.allNetworks.none {
                network.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != false
            } && Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
        }
        offline()
        val registry = NexusRegistry(c)
        require(registry.searchDevicePage("", 0, 1, "All").isEmpty())
        val marker = java.io.File(c.noBackupFilesDir, "neutral-visual-library-fixture.once")
        require(marker.createNewFile())
        val width = 1921
        val height = 513
        val area = NexusVisualLesson.Crop(width - 72, height - 64, 72, 64)
        val expected = IntArray(area.width * area.height) { p ->
            0xff000000.toInt() or ((p % area.width) shl 16) or ((p / area.width) shl 8) or 0x7f
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val bytes = try {
            bitmap.eraseColor(0xffe6c374.toInt())
            bitmap.setPixels(expected, 0, area.width, area.x, area.y, area.width, area.height)
            ByteArrayOutputStream().use { out ->
                require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
        val sha = NexusVisualRights.hash(bytes)
        val item = bytes.inputStream().use {
            registry.ingest(it, "Neutral native detail.png", "image/png", "document", "device",
                "neutral:visual-library-fixture", bytes.size.toLong(), sha)
        }
        val uri = NexusLibraryProvider.uriForLocalReceipt(c, item)
        val stop = CancellationSignal()
        check(NexusVisualLessonSource.hasRead(c, uri))
        val first = NexusVisualLessonSource.openCentered(c, uri, "E01", stop, area)
        try {
            check(first.preview.sha == sha && first.crop == first.preview.centered(width / 2, height / 2))
            check(first.pixels.size == area.width * area.height && first.pixels.all { it == 0xffe6c374.toInt() })
            status("VISUAL_LIBRARY_FIRST_OVERVIEW_AND_CENTER_SHARE_EXACT_SOURCE")
        } finally { first.preview.thumbnail.recycle() }
        val preview = NexusVisualLessonSource.preview(c, uri, "E01", stop, area)
        try {
            check(preview.sha == sha && preview.width == width && preview.height == height)
            check(preview.thumbnail.width < width && preview.thumbnail.height < height)
            val actual = NexusVisualLessonSource.detail(c, uri, sha, area, stop, retained = false)
            check(actual.contentEquals(expected))
            val resumed = NexusVisualLessonSource.detail(c, uri, sha, area, stop, retained = true)
            check(resumed.contentEquals(expected))
            // The inspected viewport is larger than the supervised lesson
            // lattice and consists of actual 1:1 positions near the edge.
            val view = checkNotNull(NexusVisualViewportWindow.at(width, height, 320, 256, width, height, 100_000))
            check(view.width == 320 && view.height == 256 && view.pixels > 8_192)
            val actualView = NexusVisualLessonSource.viewport(c, preview, view, stop, retained = true)
            try {
                check(actualView.width == 320 && actualView.height == 256)
                check(actualView.getPixel(area.x - view.left, area.y - view.top) == expected.first())
                check(actualView.getPixel(width - 1 - view.left, height - 1 - view.top) == expected.last())
                check(actualView.getPixel(0, 0) == 0xffe6c374.toInt())
            } finally { actualView.recycle() }
            // The same pane's bounded pan must leave the locked edge only
            // in a legal direction, without converting the next crop to an overview.
            check(view.panBy(width, height, 0, view.height / 2) == view)
            val previous = view.panBy(width, height, 0, -view.height / 4)
            check(previous.top == view.top - view.height / 4 && previous.width == view.width &&
                previous.height == view.height)
            val previousView = NexusVisualLessonSource.viewport(c, preview, previous, stop, retained = true)
            try {
                check(previousView.width == previous.width && previousView.height == previous.height)
                val x = area.x - previous.left
                val y = area.y - previous.top
                check(y == previous.height && previousView.getPixel(x, y - 1) == 0xffe6c374.toInt())
            } finally { previousView.recycle() }
            status("VISUAL_LIBRARY_ORIGINAL_VIEWPORT_NOT_LESSON_GRID_OBSERVED")
            for (other in listOf(NexusLibraryProvider.uriFor(c, sha), NexusLibraryProvider.uriForItem(c, item),
                uri.buildUpon().appendQueryParameter("location", item.locationId.toString()).build())) {
                check(!NexusVisualLessonSource.hasRead(c, other))
            }
            check(runCatching { NexusVisualLessonSource.detail(c, uri, "0".repeat(64), area, stop, retained = true) }
                .exceptionOrNull() is NexusVisualLesson.Problem)
            // A real canonical receipt still resolves and bytes remain in
            // place, but the row can become ineligible on either read boundary.
            SQLiteDatabase.openDatabase(registry.searchDatabase().path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                fun block(table: String) {
                    offline()
                    when (table) {
                        "publication_staging" -> db.execSQL("INSERT INTO publication_staging(sha256) VALUES (?)", arrayOf(sha))
                        "local_evictions" -> db.execSQL(
                            "INSERT INTO local_evictions(sha256,account,fs_id,remote_md5,bytes,verified_at,state) " +
                                "VALUES (?,?,?,?,?,?,'PREPARED')",
                            arrayOf(sha, "neutral-fixture", 1L, "0".repeat(32), item.length, 1L))
                        else -> error("Invalid neutral fixture table")
                    }
                    check(registry.localPresent(item))
                    check(NexusLibraryProvider.selectedOriginal(c, uri).locationId == item.locationId)
                }
                for (table in listOf("publication_staging", "local_evictions")) {
                    try {
                        block(table)
                        check(!NexusVisualLessonSource.hasRead(c, uri))
                        val rejected = runCatching {
                            NexusVisualLessonLibrary.read(c, uri, stop, NexusVisualStill.Purpose.RECHECK) { _, _ ->
                                error("Ineligible receipt reached pixel work")
                            }
                        }
                        check(rejected.exceptionOrNull() is NexusVisualLesson.Problem)
                    } finally { db.delete(table, "sha256=?", arrayOf(sha)) }
                    check(NexusVisualLessonSource.hasRead(c, uri))
                    var afterRead = false
                    try {
                        val rejected = runCatching {
                            NexusVisualLessonLibrary.read(c, uri, stop, NexusVisualStill.Purpose.RECHECK) { _, _ ->
                                block(table)
                                afterRead = true
                                true
                            }
                        }
                        check(afterRead && rejected.exceptionOrNull() is NexusVisualLesson.Problem)
                    } finally { db.delete(table, "sha256=?", arrayOf(sha)) }
                }
            }
            check(NexusVisualLessonSource.detail(c, uri, sha, area, stop, retained = true).contentEquals(expected))
            status("VISUAL_LIBRARY_INELIGIBLE_RECEIPTS_REFUSED_BEFORE_AND_AFTER_READ")
            check(!java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .containsAlias("nexus.owner.visual-construction.v1"))
            check(NexusIntegratedExecutables.acquisition(c, "E01") == null)
            offline()
            status("VISUAL_LIBRARY_NATIVE_DETAIL_EXACT_RECEIPT_OBSERVED")
        } finally { preview.thumbnail.recycle() }
    }
}
