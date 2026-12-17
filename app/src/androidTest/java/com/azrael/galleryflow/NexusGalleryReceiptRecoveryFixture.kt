package com.azrael.galleryflow

import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import com.azrael.pixivdumpsync.R
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Real private-transfer journal, synthetic bytes, no live cloud or source. */
internal object NexusGalleryReceiptRecoveryFixture {
    fun run(i: Instrumentation, args: Bundle, status: (String) -> Unit) {
        val c = i.targetContext
        val keys = args.keySet().filter { it.startsWith("nexus_") }.toSet()
        check(keys == setOf("nexus_gallery_receipt_recovery", "nexus_expected_revision") &&
            args.getString("nexus_gallery_receipt_recovery") == "true" &&
            c.packageName == "com.asterion.nexus.testphone1111" &&
            i.context.packageName == c.packageName + ".test" &&
            c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            Build.HARDWARE in setOf("ranchu", "goldfish") && Build.PRODUCT.startsWith("sdk") &&
            Build.SUPPORTED_ABIS.firstOrNull() == "x86_64")
        val revision = args.getString("nexus_expected_revision").orEmpty()
        check(revision.matches(Regex("[0-9a-f]{40}")) && c.getString(R.string.nexus_source_revision) == revision)
        val network = checkNotNull(c.getSystemService(ConnectivityManager::class.java))
        fun offline() {
            check(Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 &&
                network.activeNetwork == null && network.allNetworks.none {
                    network.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != false
                })
        }
        offline()
        val marker = java.io.File(c.noBackupFilesDir, "neutral-gallery-receipt-recovery.once")
        check(marker.createNewFile())
        val address = "https://neutral.example.org/exact.png"
        val media = MediaRef(SourceId.ADAPTIVE, "neutral-image", "neutral-selection", 0, address,
            address, address, "image/png", MediaKind.IMAGE, provider = "neutral.example.org")
        val bitmap = Bitmap.createBitmap(21, 19, Bitmap.Config.ARGB_8888)
        val encoded = try {
            bitmap.eraseColor(0xff32a1bd.toInt())
            ByteArrayOutputStream().use { out ->
                require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
        val sha = MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it) }
        val receipt = GalleryTransferJournal.Receipt("exact.png", "image/png", encoded.size.toLong(), sha)
        // Simulate process re-entry without carrying the in-memory committed bit.
        GalleryTransferJournal.open(c, media).use { journal ->
            check(!journal.payload.exists())
            journal.payload.writeBytes(encoded)
            journal.commit(receipt)
        }
        GalleryTransferJournal.open(c, media).use { journal ->
            val saved = GalleryReceiptRecovery.resume(recover = { journal.recover(::offline) },
                beforeFetch = { error("Live folder checked for sealed receipt") },
                fetch = { error("Publisher read attempted for sealed receipt") })
            check(saved == receipt && journal.verifiedFile().readBytes().contentEquals(encoded))
            status("GALLERY_RECOVERED_EXACT_BYTES_WITHOUT_LIVE_FOLDER")
            RandomAccessFile(journal.verifiedFile(), "rw").use { file ->
                val at = file.length() - 1
                file.seek(at)
                val previous = file.readUnsignedByte()
                file.seek(at)
                file.write(previous xor 1)
            }
        }
        GalleryTransferJournal.open(c, media).use { journal ->
            val unavailable = IOException("Synthetic saved cloud folder unavailable")
            val result = runCatching {
                GalleryReceiptRecovery.resume(recover = { journal.recover(::offline) },
                    beforeFetch = { throw unavailable },
                    fetch = { error("Publisher contacted without the exact folder check") })
            }
            check(result.exceptionOrNull() === unavailable)
            check(!journal.verifiedFile().exists())
            status("GALLERY_CHANGED_BYTES_REQUIRE_EXACT_LIVE_FOLDER_BEFORE_REFETCH")
        }
        offline()
    }
}
