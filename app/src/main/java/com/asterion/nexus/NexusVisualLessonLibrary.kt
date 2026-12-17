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
                 use: (FileDescriptor, Receipt) -> T): T =
        readVerified(c,uri,signal,purpose,signal::throwIfCanceled,signal::throwIfCanceled,use)

    /** Whole-library input is not loaded into RAM or staged as another copy.
     * Hash/CRC verification uses the exact local descriptor and yields at
     * existing bounded buffer reads. Check live phone readiness periodically
     * during long reads and both sides of the actual original-pixel decode. */
    fun <T> readForWholeLibrary(c:Context,uri:Uri,signal:CancellationSignal,
                                use:(FileDescriptor,Receipt)->T):T {
        val app=c.applicationContext
        var last=android.os.SystemClock.elapsedRealtime()
        fun ready() {
            NexusPhoneBudget.ready(app,signal)
            last=android.os.SystemClock.elapsedRealtime()
        }
        fun duringRead() {
            signal.throwIfCanceled()
            if(android.os.SystemClock.elapsedRealtime()-last>=1000L)ready()
        }
        ready()
        return readVerified(app,uri,signal,Purpose.PICTURE,::duringRead,::ready,use)
    }

    private fun <T> readVerified(c:Context,uri:Uri,signal:CancellationSignal,purpose:Purpose,
                                 duringRead:()->Unit,aroundDecode:()->Unit,
                                 use:(FileDescriptor,Receipt)->T):T {
        require(purpose != Purpose.RESERVE) { "Independent references use the separate reservation path" }
        signal.throwIfCanceled()
        val registry = NexusRegistry(c)
        val row = selected(c, registry, uri, signal)
        val key = row.registeredSelectionKey()
        val pinned = Receipt.of(row)
        val file = try { registry.original(row) }
        catch (_: java.io.IOException) { throw Problem(unavailable) }
        val fd = try { Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0) }
        catch (_: android.system.ErrnoException) { throw Problem(unavailable) }
        try {
            val stat = Os.fstat(fd)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != pinned.length) throw Problem(unavailable)
            val actual = NexusVisualStill.fingerprint(pinned.length, purpose, duringRead) { at, bytes, offset, count ->
                Os.pread(fd, bytes, offset, count, at)
            }
            if (actual != pinned.sha) throw Problem(unavailable)
            aroundDecode()
            val result = use(fd, pinned)
            aroundDecode()
            if (!sameStat(stat, Os.fstat(fd)) || !sameStat(stat, Os.lstat(file.path)) ||
                selected(c, registry, uri, signal).registeredSelectionKey() != key) throw Problem(unavailable)
            return result
        } catch (_: android.system.ErrnoException) {
            throw Problem(unavailable)
        } finally { Os.close(fd) }
    }
}
