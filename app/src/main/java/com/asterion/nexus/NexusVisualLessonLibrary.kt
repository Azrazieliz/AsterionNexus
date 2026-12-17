package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import com.asterion.nexus.NexusVisualLesson.Problem
import com.asterion.nexus.NexusVisualStill.Purpose
import java.io.FileDescriptor

/**
 * Exact locally registered image only. Never open the general Library
 * provider (which can recover an evicted original over the network), a
 * partner grant, a hash-only alias, or an adjacent same-hash location.
 * Reading this receipt does not approve any learning.
 */
internal object NexusVisualLessonLibrary {
    private val imageMime = setOf("image/png", "image/jpeg")
    private val sha = Regex("[0-9a-f]{64}")
    private const val unavailable = "This exact Library original is not available on the phone. Restore it in Library, then check again."

    fun ownsUri(c: Context, uri: Uri): Boolean =
        uri.authority == c.packageName + ".library"

    fun candidate(item: NexusRegistry.Item): Boolean =
        item.locationId > 0 && item.length > 0 && sha.matches(item.sha256) &&
            item.mime in imageMime && item.sourceKind != "cloud-verified"

    /** Selection is local UI state. It grants no read or learning authority. */
    data class Reserve(val uri:Uri,val exactKey:String,val sha:String,val label:String)

    private val knownDerivatives=setOf("nexus-derivative","nexus-extraction","nexus-translation",
        "nexus-comic-release","nexus-assembly","nexus-video-edit","office-edit")

    private fun reserveOriginal(item:NexusRegistry.Item):Boolean =
        candidate(item) && item.mime=="image/png" && item.sourceKind !in knownDerivatives

    fun reserveCandidate(item:NexusRegistry.Item,learningSha:String):Boolean =
        reserveOriginal(item) && item.sha256!=learningSha

    internal data class Receipt(val location: Long, val sha: String, val length: Long,
                                val mime: String, val source: String, val account: String) {
        companion object {
            fun of(row: NexusRegistry.Item) = Receipt(row.locationId, row.sha256, row.length,
                row.mime, row.sourceKind, row.accountKey)
        }
    }

    private fun selected(c: Context, registry: NexusRegistry, uri: Uri, signal: CancellationSignal): NexusRegistry.Item {
        signal.throwIfCanceled()
        if (!ownsUri(c, uri) || uri.scheme != "content" || uri.fragment != null ||
            uri.getQueryParameter("localReceipt") != "1") throw Problem(unavailable)
        val row = try { NexusLibraryProvider.selectedOriginal(c, uri) }
        catch (_: IllegalArgumentException) { throw Problem(unavailable) }
        if (!candidate(row) || NexusLibraryProvider.uriForLocalReceipt(c, row) != uri) throw Problem(unavailable)
        // A registered URI can remain readable while publication staging or
        // eviction is pending. Rejoin the same eligible selection as the
        // device picker, never fall back to another location with these bytes.
        return registry.recoverDeviceSelection(listOf(row.registeredSelectionKey()), signal).singleOrNull()
            ?: throw Problem(unavailable)
    }

    fun available(c: Context, uri: Uri): Boolean = try {
        val registry = NexusRegistry(c)
        registry.original(selected(c, registry, uri, CancellationSignal()))
        true
    } catch (_: Problem) { false }
      catch (_: java.io.IOException) { false }

    private fun sameStat(a: StructStat, b: StructStat): Boolean =
        a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_size == b.st_size &&
            a.st_mode == b.st_mode && a.st_mtime == b.st_mtime && a.st_ctime == b.st_ctime &&
            a.st_mtim.tv_nsec == b.st_mtim.tv_nsec && a.st_ctim.tv_nsec == b.st_ctim.tv_nsec

    /**
     * Resolve before opening and after the callback, use a read-only regular
     * descriptor and validate complete encoded bytes against this receipt.
     * The callback must only derive a value, never start learning or publish.
     * Return that value only while the held inode and exact eligible row match.
     */
    fun <T> read(c: Context, uri: Uri, signal: CancellationSignal, purpose: Purpose,
                 use: (FileDescriptor, Receipt) -> T): T {
        require(purpose != Purpose.RESERVE) { "Independent references use the separate reservation path" }
        return readExact(c,uri,signal,purpose,null,use)
    }

    /** Independent owner holdouts use only their exact pinned local PNG and
     * return a digest. They confer no read grant or evaluator authority. */
    fun reserveFingerprint(c:Context, choice:Reserve, learningSha:String, signal:CancellationSignal):String {
        if(choice.sha==learningSha)throw Problem("A reserved image is a copy of the lesson. Choose an independent original.")
        return readExact(c,choice.uri,signal,Purpose.RESERVE,choice) { _, receipt -> receipt.sha }
    }

    private fun <T> readExact(c:Context, uri:Uri, signal:CancellationSignal, purpose:Purpose,
                             reserve:Reserve?, use:(FileDescriptor,Receipt)->T):T {
        signal.throwIfCanceled()
        val registry = NexusRegistry(c)
        val row = selected(c, registry, uri, signal)
        val key = row.registeredSelectionKey()
        if(reserve!=null && (reserve.exactKey!=key || reserve.sha!=row.sha256 || !reserveOriginal(row)))
            throw Problem("This reserved PNG changed. Select the same original again in Library.")
        val pinned = Receipt.of(row)
        val file = try { registry.original(row) }
        catch (_: java.io.IOException) { throw Problem(unavailable) }
        val fd = try { Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0) }
        catch (_: android.system.ErrnoException) { throw Problem(unavailable) }
        try {
            val stat = Os.fstat(fd)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != pinned.length) throw Problem(unavailable)
            val actual = NexusVisualStill.fingerprint(pinned.length, purpose, signal::throwIfCanceled) { at, bytes, offset, count ->
                Os.pread(fd, bytes, offset, count, at)
            }
            if (actual != pinned.sha) throw Problem(unavailable)
            signal.throwIfCanceled()
            val result = use(fd, pinned)
            signal.throwIfCanceled()
            if (!sameStat(stat, Os.fstat(fd)) || !sameStat(stat, Os.lstat(file.path)) ||
                selected(c, registry, uri, signal).registeredSelectionKey() != key) throw Problem(unavailable)
            return result
        } catch (_: android.system.ErrnoException) {
            throw Problem(unavailable)
        } finally { Os.close(fd) }
    }
}
