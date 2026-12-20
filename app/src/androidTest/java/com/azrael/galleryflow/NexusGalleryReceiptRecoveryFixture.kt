package com.azrael.galleryflow

import android.app.Instrumentation
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.AtomicFile
import com.asterion.nexus.GalleryDestinationDeferred
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.R
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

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
        val encoded = png(0xff32a1bd.toInt())
        val receipt = GalleryTransferJournal.Receipt("exact.png", "image/png", encoded.size.toLong(), digest(encoded))
        // Simulate process re-entry without carrying the in-memory committed bit.
        GalleryTransferJournal.open(c, media).use { journal ->
            check(!journal.payload.exists())
            journal.payload.writeBytes(encoded)
            journal.commit(receipt)
        }
        // Simulate an unreadable metadata entry without permissions or a
        // filesystem race. The real receipt and bytes are restored verbatim.
        blockedCheckpoint(c, media, "verified.json") { journal ->
            GalleryReceiptRecovery.resume(recover = { journal.recover(::offline) },
                beforeFetch = { error("Live folder checked for unreadable receipt") },
                fetch = { error("Publisher read attempted for unreadable receipt") })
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
        val partialMedia = media.copy(stableId = "neutral-partial")
        val prefix = encoded.copyOf(40)
        val pin = GalleryRangePin(0L, encoded.size.toLong(), "\"neutral-range-tag\"", digest(address.toByteArray()))
        GalleryTransferJournal.open(c, partialMedia).use { journal ->
            journal.payload.writeBytes(prefix)
            journal.checkpoint(pin, emptyList(), prefix.size.toLong(), digest(prefix))
        }
        blockedCheckpoint(c, partialMedia, "partial.json") { journal -> journal.partial(::offline) }
        GalleryTransferJournal.open(c, partialMedia).use { journal ->
            check(journal.partial(::offline)?.pin?.offset == prefix.size.toLong())
            check(journal.payload.readBytes().contentEquals(prefix))
            journal.complete()
        }
        status("GALLERY_UNREADABLE_CHECKPOINT_RETAINS_VERIFIED_AND_PARTIAL_BYTES")
        retainedBook(c,media,encoded,::offline)
        status("GALLERY_BOOK_VALIDATION_RESUMED_FROM_THE_SAME_COMPLETE_ARCHIVE")
        illustrated(c, ::offline, status)
        offline()
    }

    private fun retainedBook(c:Context,image:MediaRef,png:ByteArray,offline:()->Unit){
        val url="https://neutral.example.org/exact.cbz"
        val media=image.copy(stableId="neutral-book",url=url,normalizedUrl=url,kind=MediaKind.FILE,
            mimeHint=AdaptiveFileFormat.CBZ.mime,publicationArea="COMICS")
        val data=ByteArrayOutputStream().let{out->
            ZipOutputStream(out).use{zip->
                zip.putNextEntry(ZipEntry("001.png"));zip.write(png);zip.closeEntry()
            }
            out.toByteArray()
        }
        val proof=GalleryTransferJournal.Receipt(FlatStoragePolicy.filename(media,"cbz"),
            AdaptiveFileFormat.CBZ.mime,data.size.toLong(),digest(data))
        GalleryTransferJournal.open(c,media).use{journal->
            java.io.FileOutputStream(journal.payload).use{it.write(data);it.fd.sync()}
            journal.preserveForValidation(proof)
            journal.discardUncommitted()
        }
        GalleryTransferJournal.open(c,media).use{journal->
            check(journal.recover(offline)==null)
            val pending=checkNotNull(journal.pendingValidation(offline))
            check(pending==proof&&journal.payload.readBytes().contentEquals(data))
            var checks=0
            check(runCatching{journal.payload.inputStream().use{
                com.azrael.pixivdumpsync.ArchiveIntegrity.inspect(it,"ZIP",1,stop={++checks==2})
            }}.exceptionOrNull() is java.io.InterruptedIOException)
            journal.discardUncommitted()
        }
        GalleryTransferJournal.open(c,media).use{journal->
            val result=GalleryReceiptRecovery.resume(recover={
                val pending=journal.pendingValidation(offline)?:return@resume null
                AdaptiveFileFormat.CBZ.verifyFile(journal.payload)
                journal.commit(pending)
                pending
            },beforeFetch={error("Folder checked for a complete retained book")},
                fetch={error("Publisher contacted for a complete retained book")})
            check(result==proof&&journal.recover(offline)==proof)
            journal.complete()
        }
        GalleryTransferJournal.open(c,media).use{journal->
            java.io.FileOutputStream(journal.payload).use{it.write(data);it.fd.sync()}
            journal.preserveForValidation(proof)
            journal.payload.writeBytes(data.copyOf().apply{this[lastIndex]=(last().toInt() xor 1).toByte()})
        }
        GalleryTransferJournal.open(c,media).use{journal->
            check(journal.recover(offline)==null&&journal.pendingValidation(offline)==null)
            journal.complete()
        }
    }

    private fun blockedCheckpoint(c:Context,media:MediaRef,name:String,read:(GalleryTransferJournal)->Unit) {
        GalleryTransferJournal.open(c,media).use { journal ->
            val original=journal.payload.readBytes()
            val active=File(journal.payload.parentFile,name)
            val parked=File(journal.payload.parentFile,name+".fixture")
            check(active.renameTo(parked)&&active.mkdir())
            try{
                check(runCatching { read(journal) }.exceptionOrNull() is IOException)
                journal.discardUncommitted()
                check(active.isDirectory&&journal.payload.readBytes().contentEquals(original))
            }finally{
                check(active.delete()&&parked.renameTo(active))
            }
        }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(21, 19, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    /** Local test authority plus transport-seeded bytes; no remote account,
     * no test exception in production admission, no wire-success assertion. */
    private fun illustrated(c: Context, offline: () -> Unit, status: (String) -> Unit) {
        offline()
        val browser = UUID.randomUUID().toString()
        val upload = UUID.randomUUID().toString()
        val otherScope = UUID.randomUUID().toString()
        val folder = "/Neutral fixture/Exact comics"
        val category = "comics"
        check(FgTeraboxClient.accounts(c).isEmpty()&&NduSettings.currentAccountScope(c).isBlank()&&
            !NduSettings.enabled(c)&&NduSettings.oneOffEpoch(c)==0L)
        val browserSlot = c.getSharedPreferences("fg_terabox_secure", Context.MODE_PRIVATE)
        val leaseVault = c.getSharedPreferences("nexus_upload_account_vault", Context.MODE_PRIVATE)
        check(listOf("preview_scope", "ndus", "iv").none { browserSlot.contains(it) })
        try {
            check(browserSlot.edit().putString("preview_scope", browser)
                .putString("ndus", "offline fixture marker, not a credential")
                .putString("iv", "offline fixture marker").commit())
            NduSettings.saveAccount(c, browser, "nexus-offline-fixture-not-a-provider-session", upload)
            val lease = NduSettings.uploadAccounts(c).single()
            check(lease.browserScope == browser && lease.scope == upload && NduSettings.stillAuthorized(c, lease))
            val registry = NexusRegistry(c)
            fun files(scope: String) = MediaStoreFiles(c, HttpClient(c),
                checkpoint = { offline(); true }, selectedScope = scope)

            fun collect(name: String, images: List<ByteArray>, rebuild: Boolean): Long {
                offline()
                val address = "https://neutral.example.org/" + name
                val gallery = GalleryMeta(SourceId.ADAPTIVE, name, name, address,
                    name, emptyList(), null, emptyList())
                val pages = images.mapIndexed { index, image ->
                    val page = address + "/" + (index + 1) + ".png"
                    MediaRef(SourceId.ADAPTIVE, name + "-page-" + index, name, index, page, page, address,
                        "image/png", MediaKind.IMAGE, provider = "neutral.example.org", publicationArea = "COMICS",
                        expectedOriginalBytes = image.size.toLong(), observedTag = "\"neutral-$name-$index\"")
                }
                val comic = GalleryIllustratedSelection.compose(gallery, pages)
                val loader = files(upload)
                val source = loader.sourceIdentity(comic)
                val route = registry.reserveGalleryRoute(source, category, upload, folder)
                fun assertRoute(saved:NexusRegistry.GalleryRoute?) {
                    check(saved!=null&&saved.accountScope==upload&&saved.destination==folder&&
                        saved.category==category&&saved.originKey==route.originKey)
                }
                val working = File(c.noBackupFilesDir, "nexus-illustrated-books/" + comic.stableId)
                check(working.mkdirs())
                val archive = File(working, "complete.zip")
                val names = listOf("000001.png", "000002.png")
                fun archiveBytes(parts: List<ByteArray>): ByteArray = ByteArrayOutputStream().use { buffer ->
                    ZipOutputStream(buffer).use { zip ->
                        zip.setLevel(0)
                        names.zip(parts).forEach { (entry, image) ->
                            zip.putNextEntry(ZipEntry(entry).apply { time = 0L })
                            zip.write(image)
                            zip.closeEntry()
                        }
                        val pageManifest = JSONArray()
                        pages.forEachIndexed { index, page ->
                            pageManifest.put(JSONObject().put("sourceId", page.stableId)
                                .put("binding", GalleryTransferJournal.identity(page)).put("name", names[index])
                                .put("bytes", parts[index].size).put("sha256", digest(parts[index])))
                        }
                        zip.putNextEntry(ZipEntry("nexus-comic-manifest.json").apply { time = 0L })
                        zip.write(JSONObject().put("version", 1).put("galleryId", gallery.stableId)
                            .put("selection", comic.stableId).put("pages", pageManifest)
                            .toString().toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                    buffer.toByteArray()
                }
                val expectedArchive = archiveBytes(images)
                archive.writeBytes(expectedArchive)
                val witness = AtomicFile(File(working, "complete.json"))
                val file = witness.startWrite()
                try {
                    file.write(JSONObject().put("selection", comic.stableId)
                        .put("binding", GalleryTransferJournal.identity(comic))
                        .put("pages", pages.size).put("bytes", expectedArchive.size.toLong())
                        .put("sha256", digest(expectedArchive)).toString().toByteArray(Charsets.UTF_8))
                    witness.finishWrite(file)
                } catch (failure: Exception) {
                    witness.failWrite(file)
                    throw failure
                }

                // A different chosen account cannot consume even a perfectly
                // valid local completed archive or change its reservation.
                check(runCatching { files(otherScope).download(gallery, comic) }
                    .exceptionOrNull() is GalleryDestinationDeferred)
                assertRoute(registry.galleryRoute(source))
                check(registry.findSourceIdentity("downloader/comics", upload, source)==null)
                check(archive.readBytes().contentEquals(expectedArchive))

                if (rebuild) {
                    // Same extent, different digest. This must not be
                    // adopted as the finished comic; both exact pages remain
                    // verifiable from their individual transfer journals.
                    val changed = expectedArchive.copyOf().apply {
                        this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
                    }
                    archive.writeBytes(changed)
                    pages.forEachIndexed { index, page ->
                        val bytes = images[index]
                        GalleryTransferJournal.open(c, page).use { journal ->
                            check(!journal.payload.exists())
                            journal.payload.writeBytes(bytes)
                            journal.commit(GalleryTransferJournal.Receipt(names[index], "image/png",
                                bytes.size.toLong(), digest(bytes)))
                        }
                    }
                }
                val result = loader.download(gallery, comic)
                offline()
                val item = checkNotNull(registry.findSourceIdentity("downloader/comics", upload, source))
                assertRoute(registry.galleryRouteForLocation(item.locationId))
                check(registry.verifyOriginal(item) && result.extracted.isEmpty() &&
                    result.primary.sha256 == item.sha256 && result.primary.bytes == item.length)
                val data = registry.original(item)
                if (!rebuild) check(data.readBytes().contentEquals(expectedArchive))
                ZipFile(data).use { saved ->
                    check(java.util.Collections.list(saved.entries()).map { it.name } ==
                        names + "nexus-comic-manifest.json")
                    names.zip(images).forEach { (entry, expected) ->
                        check(saved.getInputStream(saved.getEntry(entry)).use { it.readBytes() }.contentEquals(expected))
                    }
                    val manifest = saved.getInputStream(saved.getEntry("nexus-comic-manifest.json")).use {
                        JSONObject(it.readBytes().toString(Charsets.UTF_8))
                    }
                    check(manifest.getString("selection") == comic.stableId)
                }
                check(!archive.exists())
                val uri = NexusLibraryProvider.uriFor(c, item.sha256).toString()
                check(result.primary.contentUri == uri)
                fun pendingRow(): Long = NduCloudQueue(c).use { queue ->
                    val row = queue.nexusPublications().single { it.uri == uri }
                    check(row.scope == upload && row.destination == folder && row.state == "PENDING" &&
                        row.attempts == 0 && row.verifiedAt == 0L && row.fsId == null)
                    check(queue.receiptForPublication(uri, upload, category, item.displayName, folder) == null)
                    row.ledgerId
                }
                val id = pendingRow()
                check(loader.download(gallery, comic).primary == result.primary)
                check(pendingRow() == id && registry.findSourceIdentity("downloader/comics", upload, source)?.locationId == item.locationId)
                return id
            }
            val exact = collect("neutral-prior-comic", listOf(png(0xff325ca1.toInt()), png(0xffa15c32.toInt())), false)
            status("ILLUSTRATED_EXACT_ARCHIVE_REOPENED_IN_PINNED_PENDING_OUTBOX")
            val rebuilt = collect("neutral-rebuilt-comic", listOf(png(0xff902242.toInt()), png(0xff215c44.toInt())), true)
            check(exact != rebuilt)
            status("ILLUSTRATED_CHANGED_ARCHIVE_REBUILT_FROM_EXACT_PAGE_JOURNALS")
        } finally {
            check(leaseVault.edit().remove("$browser:cipher").remove("$browser:scope")
                .remove("$browser:domain").commit())
            if(browserSlot.getString("preview_scope",null)==browser)
                check(browserSlot.edit().remove("preview_scope").remove("ndus").remove("iv").commit())
            offline()
        }
    }
}
