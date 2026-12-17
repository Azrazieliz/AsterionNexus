package com.asterion.nexus

import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import java.io.ByteArrayOutputStream

/** Test-only source inspection fixture for a fresh offline phonepilot guest.
 * This verifies exact Library input and 1:1 pixels, not training or output. */
internal object NexusVisualLessonLibraryFixture {
    fun run(i: Instrumentation, args: Bundle, status: (String) -> Unit) {
        val c = i.targetContext
        require(args.getString("nexus_visual_library_fixture") == "true" &&
            c.packageName == "com.asterion.nexus.testphone1111" &&
            i.context.packageName == c.packageName + ".test" &&
            c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            Build.HARDWARE in setOf("ranchu", "goldfish") && Build.PRODUCT.startsWith("sdk") &&
            Build.SUPPORTED_ABIS.firstOrNull() == "x86_64")
        val network = c.getSystemService(ConnectivityManager::class.java)
        require(network != null && network.activeNetwork == null &&
            Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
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
        val preview = NexusVisualLessonSource.preview(c, uri, "E01", stop, area)
        try {
            check(preview.sha == sha && preview.width == width && preview.height == height)
            check(preview.thumbnail.width < width && preview.thumbnail.height < height)
            val actual = NexusVisualLessonSource.detail(c, uri, sha, area, stop, retained = false)
            check(actual.contentEquals(expected))
            val resumed = NexusVisualLessonSource.detail(c, uri, sha, area, stop, retained = true)
            check(resumed.contentEquals(expected))
            for (other in listOf(NexusLibraryProvider.uriFor(c, sha), NexusLibraryProvider.uriForItem(c, item),
                uri.buildUpon().appendQueryParameter("location", item.locationId.toString()).build())) {
                check(!NexusVisualLessonSource.hasRead(c, other))
            }
            check(runCatching { NexusVisualLessonSource.detail(c, uri, "0".repeat(64), area, stop, retained = true) }
                .exceptionOrNull() is NexusVisualLesson.Problem)
            check(!java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .containsAlias("nexus.owner.visual-construction.v1"))
            check(NexusIntegratedExecutables.acquisition(c, "E01") == null)
            check(network.activeNetwork == null)
            status("VISUAL_LIBRARY_NATIVE_DETAIL_EXACT_RECEIPT_OBSERVED")
        } finally { preview.thumbnail.recycle() }
    }
}
