package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.Semaphore

/** This is not .corpus, a repository mount, or the diagnostic Control bridge. */
internal object NexusControlCaller {
    const val PACKAGE = "com.asterion.control"
    private const val CERTIFICATE = "9bc439712a0a460cc4703ebf254aaaf9bf3cc6e67b0ced6fc12162ed3ca3b9ad"

    // This verifies the installed peer, not support for a particular Binder exchange.
    fun approvedCorePeerInstalled(c: Context): Boolean = runCatching {
        check(c, c.packageManager.getPackageUid(PACKAGE, 0)) == NexusControlGrants.OWNER
    }.getOrDefault(false)

    fun check(c: Context, uid: Int): ControlPrincipal {
        if (uid == Process.myUid() ||
            c.packageManager.getPackagesForUid(uid)?.toList() != listOf(PACKAGE))
            throw SecurityException("CALLER_DENIED")
        val info = try {
            c.packageManager.getPackageInfo(PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) {
            throw SecurityException("CALLER_DENIED")
        }
        val signer = info.signingInfo?.apkContentsSigners?.singleOrNull() ?: throw SecurityException("CALLER_DENIED")
        val digest = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        if (info.applicationInfo?.uid != uid || !MessageDigest.isEqual(digest.toByteArray(Charsets.US_ASCII),
                CERTIFICATE.toByteArray(Charsets.US_ASCII))) throw SecurityException("CALLER_DENIED")
        return ControlPrincipal(PACKAGE, digest)
    }
}

class NexusControlLibraryProvider : ContentProvider() {
    internal companion object {
        const val CONTRACT = "asterion.control.library/1"
        const val LIST = "asterion.control.library.v1.list"
        const val CLOSE = "asterion.control.library.v1.close"
        const val CREATE = "asterion.control.library.v1.create"
        const val RECEIPT = "asterion.control.library.v1.receipt"
        const val APPROVE_READ = "asterion.control.library.v1.request_read"
        const val APPROVE_WRITE = "asterion.control.library.v1.request_write"
        const val SCOPE = "scope"
        private const val MAX_READ = 256 shl 10
        private const val READ_BLOCK = 64 shl 10
        private val writes = Semaphore(1, true)
        private val callbacks by lazy {
            Handler(HandlerThread("Nexus scoped Control reads").apply { start() }.looper)
        }

        fun matched(item: ControlItem): NexusControlSources.Pin {
            val pin = NexusControlSources.parse(JSONObject(item.sourcePin))
            if (item.itemId != pin.itemId || item.revision != pin.revision || item.sha256 != pin.sha256 ||
                item.size != pin.bytes || item.type != pin.type) throw ControlDenied("STALE")
            return pin
        }

        fun requireParent(pin: NexusControlSources.Pin, approved: (String, String) -> ControlItem) {
            val parent = pin.parent ?: return
            if (matched(approved(parent.itemId, parent.revision)) != parent)
                throw ControlDenied("OUT_OF_SCOPE")
        }
    }

    override fun onCreate() = true
    private fun app() = checkNotNull(context).applicationContext
    private fun store() = NexusControlGrants(app().noBackupFilesDir)
    private inline fun <T> asNexus(action: () -> T): T {
        val identity = Binder.clearCallingIdentity()
        try { return action() } finally { Binder.restoreCallingIdentity(identity) }
    }
    /** Exact authenticated peer, no library token, no file descriptor,
     * no ability to select, run or withdraw a model on behalf of the owner. */
    private fun coreApproval(method: String, arg: String?, extras: Bundle?, uid: Int, who: ControlPrincipal): Bundle {
        if (arg != null || who != NexusControlGrants.OWNER) return failure("OUT_OF_SCOPE")
        return try {
            val result = when (method) {
                NexusCoreApproval.REQUEST -> {
                    if (extras != null && !extras.isEmpty) return failure("INVALID_REQUEST")
                    if (NexusControlCaller.check(app(), uid) != who) return failure("CALLER_DENIED")
                    val request = asNexus { NexusCoreAnalysisSelection.controlRequest(app(), who) }
                        ?: return failure("NOT_APPROVED")
                    request.encode().toString()
                }
                NexusCoreApproval.APPROVE -> {
                    if (extras?.keySet() != setOf("receipt_json")) return failure("INVALID_REQUEST")
                    val body = extras.getString("receipt_json") ?: return failure("INVALID_REQUEST")
                    if (body.toByteArray(Charsets.UTF_8).size !in 1..8192) return failure("INVALID_REQUEST")
                    val receipt = NexusCoreApproval.Receipt.parse(NexusBaselineDocuments.parse(body))
                    if (NexusControlCaller.check(app(), uid) != who) return failure("CALLER_DENIED")
                    if (!asNexus { NexusCoreAnalysisSelection.returnControlReceipt(app(), who, receipt) })
                        return failure("OUT_OF_SCOPE")
                    receipt.encode().toString()
                }
                else -> return failure("UNSUPPORTED")
            }
            Bundle().apply { putBoolean("ok", true); putString("result_json", result) }
        } catch (_: Exception) {
            failure("INVALID_REQUEST")
        }
    }

    private fun requireAuthority(uri: Uri) {
        if (uri.scheme != "content" || uri.authority != app().packageName + ".control-library" ||
            uri.query != null || uri.fragment != null) throw FileNotFoundException("OUT_OF_SCOPE")
    }
    private fun closed(): Nothing = throw SecurityException("UNSUPPORTED")

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val uid = Binder.getCallingUid()
        val who = NexusControlCaller.check(app(), uid)
        if (method == NexusCoreApproval.REQUEST || method == NexusCoreApproval.APPROVE)
            return coreApproval(method, arg, extras, uid, who)
        if(method in NexusPreferencePeerContract.operations){
            if(who!=NexusControlGrants.OWNER||arg!=null||extras?.keySet()!=setOf("request_json"))return failure("OUT_OF_SCOPE")
            val raw=extras.getString("request_json")?:return failure("INVALID_REQUEST")
            return try{
                if(NexusControlCaller.check(app(),uid)!=who)return failure("CALLER_DENIED")
                val result=asNexus{NexusPreferencePeer.apply(app(),method,raw)}.toString()
                if(NexusControlCaller.check(app(),uid)!=who)return failure("REVOKED")
                if(result.toByteArray(Charsets.UTF_8).size>NexusPreferencePeerContract.RESPONSE_BYTES)return failure("PAGE_TOO_LARGE")
                Bundle().apply{putBoolean("ok",true);putString("result_json",result)}
            }catch(e:IllegalStateException){
                failure(when(e.message){
                    "PREFERENCE_REVISION_CONFLICT","OBJECTIVE_REVISION_CONFLICT"->"REVISION_CONFLICT"
                    "PREFERENCE_AUTHORITY_CONFLICT","OBJECTIVE_AUTHORITY_CONFLICT"->"AUTHORITY_CONFLICT"
                    else->"UNREADABLE"
                })
            }catch(_:Exception){failure("INVALID_REQUEST")}
        }
        val required = when (method) {
            LIST, CLOSE -> setOf(SCOPE)
            CREATE -> setOf(SCOPE, "request_json", "source")
            RECEIPT -> setOf(SCOPE, "request_json")
            else -> return failure("UNSUPPORTED")
        }
        val args = extras ?: return failure("INVALID_REQUEST")
        if (arg != null || args.keySet() != required) return failure("INVALID_REQUEST")
        val token = args.getString(SCOPE) ?: return failure("INVALID_REQUEST")
        return try {
            when (method) {
                LIST -> {
                    val list = JSONArray()
                    val records = store().list(who, token)
                    for (record in records) {
                        val pin = matched(record)
                        requireParent(pin) { id, revision ->
                            records.singleOrNull { it.itemId == id && it.revision == revision }
                                ?: throw ControlDenied("OUT_OF_SCOPE")
                        }
                        list.put(pin.descriptor())
                    }
                    val result = JSONObject().put("contract", CONTRACT).put("items", list).toString()
                    if (result.toByteArray(Charsets.UTF_8).size > 64 shl 10) return failure("UNREADABLE")
                    if (NexusControlCaller.check(app(), uid) != who || store().list(who, token) != records)
                        return failure("REVOKED")
                    Bundle().apply { putBoolean("ok", true); putString("result_json", result) }
                }
                CLOSE -> {
                    // Revocation through the bridge never accepts a guessed
                    // owner-local approval ID or a capability for another app.
                    store().list(who, token)
                    store().revoke(token)
                    Bundle().apply { putBoolean("ok", true) }
                }
                CREATE, RECEIPT -> {
                    val body = args.getString("request_json") ?: return failure("INVALID_REQUEST")
                    if (body.toByteArray(Charsets.UTF_8).size !in 1..8192) return failure("INVALID_REQUEST")
                    val request = NexusControlArtifactStore.Request.parse(JSONObject(body))
                    val started = SystemClock.elapsedRealtime()
                    fun active() {
                        if (SystemClock.elapsedRealtime() - started > 60_000L ||
                            NexusControlCaller.check(app(), uid) != who) throw ControlDenied("CALLER_DENIED")
                    }
                    active()
                    val receipt = if (method == RECEIPT) {
                        asNexus { NexusControlArtifactStore.receipt(app(), who, token, request, ::active) }
                    } else {
                        @Suppress("DEPRECATION")
                        val fd = args.getParcelable<ParcelFileDescriptor>("source") ?: return failure("INVALID_REQUEST")
                        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                            // No pipes, sockets, paths, polling or unbounded waits
                            // under a remote caller's control.
                            val flags = Os.fcntlInt(fd.fileDescriptor, OsConstants.F_GETFL, 0)
                            val stat = Os.fstat(fd.fileDescriptor)
                            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != request.bytes ||
                                (flags and OsConstants.O_ACCMODE) != OsConstants.O_RDONLY ||
                                Os.lseek(fd.fileDescriptor, 0, OsConstants.SEEK_CUR) != 0L)
                                return failure("UNREADABLE")
                            if (!writes.tryAcquire()) return failure("BUSY")
                            try { asNexus { NexusControlArtifactStore.create(app(), who, token, request, input, ::active) } }
                            finally { writes.release() }
                        }
                    }
                    Bundle().apply { putBoolean("ok", true); putString("result_json", receipt.toString()) }
                }
                else -> failure("UNSUPPORTED")
            }
        } catch (e: ControlDenied) {
            failure(e.code)
        } catch (e: NexusControlSources.Failure) {
            failure(e.code)
        } catch (_: Exception) {
            failure("UNREADABLE")
        }
    }

    private fun failure(code: String) = Bundle().apply {
        putBoolean("ok", false)
        putString("reason", code)
    }

    private data class Address(val token: String, val item: String, val revision: String)
    private fun address(uri: Uri): Address {
        requireAuthority(uri)
        val p = uri.pathSegments
        if (p.size != 5 || p[0] != "v1" || p[1] != "read" ||
            p.drop(2).any { it.isBlank() || it.length > 128 || it.any { ch -> ch.isISOControl() || ch == '/' || ch == '\\' } })
            throw FileNotFoundException("OUT_OF_SCOPE")
        return Address(p[2], p[3], p[4])
    }

    override fun getType(uri: Uri): String {
        val caller = NexusControlCaller.check(app(), Binder.getCallingUid())
        val a = address(uri)
        val scope = store()
        val pin = matched(scope.requireRead(caller, a.token, a.item, a.revision))
        requireParent(pin) { id, revision -> scope.requireRead(caller, a.token, id, revision) }
        return pin.mime
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = openFile(uri, mode, null)
    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val uid = Binder.getCallingUid()
        val principal = NexusControlCaller.check(app(), uid)
        if (mode != "r") throw FileNotFoundException("READ_REQUIRED")
        val a = address(uri)
        val scope = store()
        val lease = try {
            scope.reserveRead(principal, a.token, a.item, a.revision)
        } catch (e: ControlDenied) {
            throw FileNotFoundException(e.code)
        }
        try {
            val item = lease.item
            val pin = matched(item)
            fun live() {
                lease.requireOpen()
                signal?.throwIfCanceled()
                if (NexusControlCaller.check(app(), uid) != principal ||
                    scope.requireRead(principal, a.token, a.item, a.revision) != item)
                    throw ControlDenied("REVOKED")
                requireParent(pin) { id, revision -> scope.requireRead(principal, a.token, id, revision) }
            }
            // The grant is checked on the incoming Binder call and again on
            // the asynchronous descriptor thread, against the saved UID and
            // current installed signer/scope. Never trust a client pathname.
            live()
            lease.attach(asNexus { NexusControlSources.open(app(), pin, ::live) })
            live()
            val storage = checkNotNull(app().getSystemService(StorageManager::class.java))
            return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
                object : ProxyFileDescriptorCallback() {
                    override fun onGetSize(): Long = guarded { live(); item.size }
                    @Synchronized override fun onRead(offset: Long, size: Int, data: ByteArray): Int = guarded {
                        live()
                        if (offset < 0 || size !in 0..minOf(MAX_READ, data.size))
                            throw ErrnoException("Control scope range", OsConstants.EINVAL)
                        val count = minOf(size.toLong(), (item.size - offset).coerceAtLeast(0)).toInt()
                        if (count == 0) return@guarded 0
                        // Do not retain the source or its block hashes in a
                        // proxy that Control may keep open after revocation.
                        val source = lease.reader()
                        var done = 0
                        while (done < count) {
                            val n = minOf(READ_BLOCK, count - done)
                            live()
                            val raw = source.read(offset + done, n)
                            if (raw.size != n) throw ErrnoException("Control source truncated", OsConstants.EIO)
                            live()
                            raw.copyInto(data, destinationOffset = done)
                            done += n
                        }
                        live() // don't return data after an in-flight revocation
                        count
                    }
                    override fun onRelease() = lease.close()
                    private fun <T> guarded(action: () -> T): T = try {
                        action()
                    } catch (e: ErrnoException) {
                        throw e
                    } catch (_: SecurityException) {
                        lease.close()
                        throw ErrnoException("Control scope", OsConstants.EACCES)
                    } catch (_: android.os.OperationCanceledException) {
                        lease.close()
                        throw ErrnoException("Control scope cancelled", OsConstants.ECANCELED)
                    } catch (e: NexusControlSources.Failure) {
                        val reason = lease.terminal ?: e.code
                        lease.close()
                        val code = when (reason) {
                            "REVOKED", "EXPIRED", "OUT_OF_SCOPE" -> OsConstants.EACCES
                            "MISSING" -> OsConstants.ENOENT
                            else -> OsConstants.EIO
                        }
                        throw ErrnoException("Control source", code)
                    } catch (_: Exception) {
                        lease.close()
                        throw ErrnoException("Control source unreadable", OsConstants.EIO)
                    }
                }, callbacks)
        } catch (e: Throwable) {
            val terminal = lease.terminal
            lease.close()
            if (e !is Exception) throw e
            val code = terminal ?: when (e) {
                is ControlDenied -> e.code
                is NexusControlSources.Failure -> e.code
                is SecurityException -> "CALLER_DENIED"
                else -> "UNREADABLE"
            }
            throw FileNotFoundException(code)
        }
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, args: Array<out String>?, sort: String?): Cursor? = closed()
    override fun insert(uri: Uri, values: ContentValues?): Uri? = closed()
    override fun delete(uri: Uri, s: String?, args: Array<out String>?): Int = closed()
    override fun update(uri: Uri, values: ContentValues?, s: String?, args: Array<out String>?): Int = closed()
}
