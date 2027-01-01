package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class ControlPrincipal(val packageName: String, val signerSha256: String)

/** sourcePin is Nexus-private. Never serialize this object as an IPC response. */
internal data class ControlItem(
    val itemId: String, val revision: String, val sha256: String, val size: Long,
    val type: String, val sourcePin: String = ""
) {
    override fun toString() = "ControlItem($type, $size bytes)"
}

/** The owner-selected public trust document is validated by the native admission
 * path. Neither a destination path nor a caller-selected collection is accepted. */
internal data class ControlWrite(val projectId: String, val trustJson: String, val maxBytes: Long, val requestPin:String? = null) {
    override fun toString() = "ControlWrite($projectId, $maxBytes bytes)"
}

internal data class ControlApproval(
    val id: String, val who: ControlPrincipal, val expiresAt: Long,
    val items: List<ControlItem>, val write: ControlWrite?, val consumed: Boolean = false
)

internal class ControlDenied(val code: String) : SecurityException(code)

internal interface ControlRangeReader : Closeable {
    fun read(offset: Long, count: Int): ByteArray
}

/** A proxy can remain open in Control without another read or release call.
 * Free its Nexus-side handle and slot at revocation or expiry anyway. The
 * durable grant (not this process-local resource table) authorizes each read. */
internal class ControlReadLease private constructor(
    private val approvalId: String, val item: ControlItem
) : Closeable {
    companion object {
        private val sessions = mutableSetOf<ControlReadLease>()
        private val timer = ScheduledThreadPoolExecutor(1) { work ->
            Thread(work, "Control read expiry").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }

        /** Called under the grant lock: a concurrent revoke either denies
         * registration or includes this lease in the set it closes. */
        fun register(id: String, item: ControlItem, remainingMs: Long): ControlReadLease = synchronized(sessions) {
            if (remainingMs !in 1..NexusControlGrants.MAX_AGE_MS) throw ControlDenied("EXPIRED")
            if (sessions.size >= 8) throw ControlDenied("BUSY")
            val lease = ControlReadLease(id, item)
            lease.deadline = timer.schedule({ lease.retire("EXPIRED") }, remainingMs, TimeUnit.MILLISECONDS)
            sessions.add(lease)
            lease
        }

        fun revoke(id: String, expired: Boolean = false) {
            val retiring = synchronized(sessions) { sessions.filter { it.approvalId == id } }
            retiring.forEach { if (expired) it.retire("EXPIRED", deferClose = true) else it.retire("REVOKED") }
        }
    }

    @Volatile var terminal: String? = null
        private set
    private var handle: ControlRangeReader? = null
    private var deadline: ScheduledFuture<*>? = null

    fun requireOpen() { terminal?.let { throw ControlDenied(it) } }

    fun reader(): ControlRangeReader = synchronized(sessions) {
        requireOpen()
        handle ?: throw ControlDenied("UNREADABLE")
    }

    /** A slow provider can finish opening after the owner has revoked. Never
     * leave its late descriptor attached to a retired, untracked session. */
    fun attach(resource: ControlRangeReader) {
        val reason = synchronized(sessions) {
            val reason = terminal
            if (reason == null && handle == null) {
                handle = resource
                return
            }
            reason ?: "BUSY"
        }
        runCatching { resource.close() }
        throw ControlDenied(reason)
    }

    private fun retire(reason: String, deferClose: Boolean = false) {
        val resource = synchronized(sessions) {
            if (terminal != null) return
            terminal = reason
            sessions.remove(this)
            deadline?.cancel(false)
            deadline = null
            handle.also { handle = null }
        }
        // Never block a grant check or a different session on provider I/O.
        if (resource != null) {
            if (deferClose) timer.execute { runCatching { resource.close() } }
            else runCatching { resource.close() }
        }
    }

    override fun close() = retire("REVOKED")
}

/**
 * Independent of partner diagnostics, selected-original transfers, and embedded
 * corpus inheritance. Only the local owner surface may issue or revoke grants.
 * Callers authenticate the current Binder principal before every operation.
 *
 * One short-lived private record per token, under Context.noBackupFilesDir.
 * Authority is the Nexus app sandbox, not the checksum (which detects damage).
 * The 256-bit bearer secret is returned once and never stored here. File locks
 * and atomic replacement order revocation against new reads and final commits.
 * A read check authorizes one operation; recheck while delivering open streams.
 */
internal class NexusControlGrants(directory: File, private val now: () -> Long = System::currentTimeMillis) {
    companion object {
        val OWNER = ControlPrincipal("com.asterion.control",
            "9bc439712a0a460cc4703ebf254aaaf9bf3cc6e67b0ced6fc12162ed3ca3b9ad")
        const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
        const val MAX_ITEMS = 64
        const val MAX_WRITE_BYTES = Long.MAX_VALUE // actual positive file extent; exact owner consent and available staging bind each write
        private const val MAX_RECORDS = 32
        private const val MAX_RECORD_BYTES = 320 * 1024
        private const val MAX_TRUST_BYTES = 256 * 1024
        private const val MAX_PIN_BYTES = 4096
        private val hex = Regex("[a-f0-9]{64}")
        private val project = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
        private val entropy = SecureRandom()
        private val monitor = Any()
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        private fun encode(bytes: ByteArray) = buildString(2 * bytes.size) {
            for (byte in bytes) {
                val n = byte.toInt() and 255
                append("0123456789abcdef"[n ushr 4])
                append("0123456789abcdef"[n and 15])
            }
        }
        private fun deny(code: String): Nothing = throw ControlDenied(code)
    }

    private val dir = File(directory, "control-library-grants-v1")
    private fun release(entry: Entry) {
        // Dispose only the private, one-grant transport projection, never
        // the selected Knowledge revision or its source evidence.
        NexusControlKnowledge.retire(checkNotNull(dir.parentFile), entry.scope.items)
        NexusControlPortableRevision.retire(checkNotNull(dir.parentFile),entry.scope.items)
    }
    private data class Entry(
        val scope: ControlApproval, val issued: Long, val revoked: Boolean = false, val expired: Boolean = false
    )
    private fun child(name: String) = File(dir, name).also { check(!Files.isSymbolicLink(it.toPath())) }

    private fun <T> locked(action: () -> T): T = synchronized(monitor) {
        try {
            check((dir.isDirectory || dir.mkdir()) && !Files.isSymbolicLink(dir.toPath()))
            RandomAccessFile(child("lock"), "rw").use { file ->
                file.channel.lock().use { action() }
            }
        } catch (e: ControlDenied) {
            throw e
        } catch (_: Exception) {
            // Damage, unsupported schema, unavailable storage, or a failed sync
            // never grants a wider scope or switches to an older record.
            deny("STATE_UNAVAILABLE")
        }
    }

    fun approvalId(token: String): String {
        if (!hex.matches(token)) deny("NOT_APPROVED")
        return encode(digest(token.toByteArray(Charsets.UTF_8)))
    }

    private fun validText(value: String, cap: Int): Boolean {
        if (value.length !in 1..cap || value.isBlank()) return false
        val bytes = value.toByteArray(Charsets.UTF_8)
        return bytes.size <= cap && String(bytes, Charsets.UTF_8) == value
    }

    private fun validItems(items: List<ControlItem>): Boolean {
        if (items.size !in 1..MAX_ITEMS || items.distinctBy { it.itemId }.size != items.size || !items.all {
                hex.matches(it.itemId) && hex.matches(it.revision) && hex.matches(it.sha256) &&
                    it.size>0 && validText(it.sourcePin, MAX_PIN_BYTES)
            }) return false
        if(items.any{it.type.startsWith(NexusControlPortableRevision.TYPE_PREFIX)})return items.size==1&&
            runCatching{NexusControlLibraryProvider.matched(items.single()).portable!=null}.getOrDefault(false)
        if(items.all{it.type=="library.original"})return items.all{item->
            runCatching{NexusControlLibraryProvider.matched(item).let{it.parent==null&&it.knowledge==null}}.getOrDefault(false)
        }
        if (items.all { it.type == "original" || it.type == "K01" && it.size >= 200 }) {
            // A Creator projection is a self-contained, single-item read.
            // Never extend it into a parent grant for a registered original.
            for (item in items) if (item.type == "K01" && item.sourcePin.startsWith("{")) {
                val learned = try { org.json.JSONObject(item.sourcePin).has("knowledge") }
                    catch (_: Exception) { false }
                if (learned) return items.size == 1 && try {
                    NexusControlLibraryProvider.matched(item).knowledge != null
                } catch (_: Exception) { false }
            }
            return true
        }
        // Creative deliveries are indivisible and never mixed with Library
        // source reads, a write grant, private models or unrelated projects.
        if (items.size != 2) return false
        val pair = items.map { it.type }.toSet()
        val animation = pair == setOf(NexusControlCreativeBrief.EDIT, NexusControlCreativeBrief.MOVIE) ||
            pair == setOf(NexusControlCreativeBrief.EDIT, NexusControlCreativeBrief.TIMED)
        val specialist = NexusControlAssets.MANIFEST in pair && pair.size == 2 &&
            pair.all { it.startsWith("asset.") }
        if (!animation && !specialist) return false
        return try {
            val (edit, movie) = items.map { NexusControlLibraryProvider.matched(it) }
            edit.anchor == movie.anchor && edit.locator == movie.locator && edit.revision == movie.revision
        } catch (_: Exception) { false }
    }

    private fun validWrite(grant: ControlWrite): Boolean =
        project.matches(grant.projectId) && grant.maxBytes in 200..MAX_WRITE_BYTES &&
            validText(grant.trustJson, MAX_TRUST_BYTES) && (grant.requestPin==null||hex.matches(grant.requestPin))

    fun issueRead(who: ControlPrincipal, items: List<ControlItem>, expiresAt: Long): String {
        if (items.size !in 1..MAX_ITEMS) deny("INVALID_SCOPE")
        val snapshot = items.toList()
        if (!validItems(snapshot)) deny("INVALID_SCOPE")
        return issue(who, snapshot, null, expiresAt)
    }

    fun issueWrite(who: ControlPrincipal, write: ControlWrite, expiresAt: Long): String {
        if (!validWrite(write)) deny("INVALID_SCOPE")
        return issue(who, emptyList(), write, expiresAt)
    }

    private fun ids(): List<String> = checkNotNull(dir.list()).filter { hex.matches(it) }.also {
        check(it.size <= MAX_RECORDS)
    }

    private fun issue(who: ControlPrincipal, items: List<ControlItem>, write: ControlWrite?, expires: Long): String {
        if (who != OWNER) deny("CALLER_MISMATCH")
        return locked {
            val time = now()
            if (time < 0 || expires <= time || expires - time > MAX_AGE_MS) deny("INVALID_EXPIRY")
            var count = 0
            for (id in ids()) {
                val old = localRow(id)
                if (old != null && old.scope.expiresAt <= time) {
                    check(child(id).delete())
                    ControlReadLease.revoke(id, expired = true)
                    release(old)
                } else count++
            }
            if (count >= MAX_RECORDS) deny("GRANT_LIMIT")
            val token = encode(ByteArray(32).also(entropy::nextBytes))
            val id = approvalId(token)
            check(Files.notExists(child(id).toPath(), LinkOption.NOFOLLOW_LINKS))
            save(Entry(ControlApproval(id, who, expires, items, write), time))
            token
        }
    }

    // Enumeration is local only. A damaged row cannot confer access or block
    // revocation of a different valid grant; it still counts against capacity.
    private fun localRow(id: String): Entry? = try { load(id) } catch (_: Exception) { null }

    private fun expired(entry: Entry, time: Long): Boolean {
        if (entry.expired) return true
        if (time >= entry.issued && time < entry.scope.expiresAt) return false
        // Once the deadline or a rollback before issuance is observed, a later
        // wall-clock adjustment must not reanimate this grant or its receipts.
        save(entry.copy(expired = true))
        // A wall-clock correction or device sleep may overtake the relative
        // deadline. Retire the slots now; close any provider outside this lock.
        ControlReadLease.revoke(entry.scope.id, expired = true)
        release(entry)
        return true
    }

    /** Local UI only. Even the owner may revoke after Control was uninstalled.
     * An ID identifies a row but is never a substitute for its bearer secret. */
    fun approvals(): List<ControlApproval> = locked {
        val time = now()
        ids().mapNotNull(::localRow).filter { !it.revoked && !expired(it, time) }
            .map { it.scope }.sortedBy { it.expiresAt }
    }

    fun revoke(token: String) = revokeId(approvalId(token))

    fun revokeId(id: String) {
        if (!hex.matches(id)) deny("NOT_APPROVED")
        locked {
            val entry = load(id)
            if (!entry.revoked) {
                save(entry.copy(revoked = true))
                release(entry)
            }
        }
        ControlReadLease.revoke(id)
    }

    private fun active(who: ControlPrincipal, token: String): Entry {
        if (who != OWNER) deny("CALLER_MISMATCH")
        val entry = load(approvalId(token))
        if (entry.scope.who != who) deny("CALLER_MISMATCH")
        if (entry.revoked) deny("REVOKED")
        if (expired(entry, now())) deny("EXPIRED")
        return entry
    }

    fun list(who: ControlPrincipal, token: String): List<ControlItem> = locked {
        val scope = active(who, token).scope
        if (scope.write != null) deny("READ_REQUIRED")
        scope.items
    }

    private fun selected(items: List<ControlItem>, itemId: String, revision: String): ControlItem {
        val item = items.singleOrNull { it.itemId == itemId } ?: deny("OUT_OF_SCOPE")
        if (item.revision != revision) deny("REVISION_CHANGED")
        return item
    }

    fun requireRead(who: ControlPrincipal, token: String, itemId: String, revision: String): ControlItem =
        selected(list(who, token), itemId, revision)

    fun reserveRead(who: ControlPrincipal, token: String, itemId: String, revision: String): ControlReadLease =
        locked {
            val entry = active(who, token)
            val scope = entry.scope
            if (scope.write != null) deny("READ_REQUIRED")
            val item = selected(scope.items, itemId, revision)
            val time = now()
            if (expired(entry, time)) deny("EXPIRED")
            ControlReadLease.register(scope.id, item, scope.expiresAt - time)
        }

    fun expiry(who:ControlPrincipal,token:String):Long=locked{active(who,token).scope.expiresAt}

    fun requireWrite(who: ControlPrincipal, token: String): ControlWrite = locked {
        val scope = active(who, token).scope
        if (scope.consumed) deny("CONSUMED")
        scope.write ?: deny("WRITE_REQUIRED")
    }

    /** For a receipt lookup only. The writer must also match the exact token
     * digest, project and request to a successful independently reopened result. */
    fun requireReceipt(who: ControlPrincipal, token: String): ControlWrite = locked {
        val scope = active(who, token).scope
        val grant = scope.write ?: deny("WRITE_REQUIRED")
        if (!scope.consumed) deny("NOT_COMMITTED")
        grant
    }

    /** Validate and stage outside this lock. Burn the authorization durably BEFORE
     * publishing so a crash/ambiguous commit cannot be replayed as a new create.
     * The final local create-only transaction must not re-enter this store. */
    fun <T> consumeWrite(who: ControlPrincipal, token: String, expected: ControlWrite, commit: () -> T): T =
        locked {
            val entry = active(who, token)
            val grant = entry.scope.write ?: deny("WRITE_REQUIRED")
            if (entry.scope.consumed) deny("CONSUMED")
            if (expected != grant) deny("OUT_OF_SCOPE")
            save(entry.copy(scope = entry.scope.copy(consumed = true)))
            active(who, token)
            runCatching { commit() }
        }.getOrThrow()

    /** Only the exact request-pinned path may reopen a consumed grant after
     * verified staging. The artifact store must first establish its own
     * durable ready file and absence of an already committed receipt. */
    fun exactRecoveryGrant(who:ControlPrincipal,token:String,requestPin:String):ControlWrite=locked{
        val grant=active(who,token).scope.write?:deny("WRITE_REQUIRED")
        if(grant.requestPin!=requestPin||!hex.matches(requestPin))deny("OUT_OF_SCOPE")
        grant
    }
    fun <T> finishExactWrite(who:ControlPrincipal,token:String,expected:ControlWrite,requestPin:String,commit:()->T):T=locked{
        val entry=active(who,token);val grant=entry.scope.write?:deny("WRITE_REQUIRED")
        if(grant!=expected||grant.requestPin!=requestPin||!hex.matches(requestPin))deny("OUT_OF_SCOPE")
        if(!entry.scope.consumed)save(entry.copy(scope=entry.scope.copy(consumed=true)))
        active(who,token)
        runCatching{commit()}
    }.getOrThrow()

    // Fixed version, strict sizes and exact EOF. Only opaque private source
    // pins and validated public trust documents need length-prefixed UTF-8.
    private fun DataOutputStream.blob(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.blob(max: Int): String {
        val n = readInt()
        check(n in 1..max)
        val bytes = ByteArray(n).also(::readFully)
        return String(bytes, Charsets.UTF_8).also { check(it.toByteArray(Charsets.UTF_8).contentEquals(bytes)) }
    }

    private fun save(entry: Entry) {
        val s = entry.scope
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use { out ->
            out.writeUTF("nexus.control-grant/1")
            out.writeUTF(s.id)
            out.writeUTF(s.who.packageName)
            out.writeUTF(s.who.signerSha256)
            out.writeLong(entry.issued)
            out.writeLong(s.expiresAt)
            when {
                // Terminal rows retain no private pins or trust.
                entry.revoked -> out.writeUTF("revoked")
                entry.expired -> out.writeUTF("expired")
                s.write != null -> {
                    out.writeUTF(if (s.consumed) "consumed" else "create")
                    out.writeUTF(s.write.projectId)
                    out.writeLong(s.write.maxBytes)
                    out.blob(s.write.trustJson)
                    // Legacy create/consumed records have no trailing request pin.
                    // A renewed exact request stores its SHA instead of widening consent.
                    s.write.requestPin?.let(out::writeUTF)
                }
                else -> {
                    out.writeUTF("read")
                    out.writeInt(s.items.size)
                    for (item in s.items) {
                        out.writeUTF(item.itemId)
                        out.writeUTF(item.revision)
                        out.writeUTF(item.sha256)
                        out.writeLong(item.size)
                        out.writeUTF(item.type)
                        out.blob(item.sourcePin)
                    }
                }
            }
        }
        val payload = body.toByteArray()
        check(payload.size + 32 <= MAX_RECORD_BYTES)
        val tmp = child("writing")
        if (tmp.exists()) check(tmp.isFile && tmp.delete())
        check(tmp.createNewFile())
        FileOutputStream(tmp).use { out ->
            out.write(payload)
            out.write(digest(payload))
            out.fd.sync()
        }
        Files.move(tmp.toPath(), child(s.id).toPath(), StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING)
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    private fun load(id: String): Entry {
        val path = child(id)
        if (Files.notExists(path.toPath(), LinkOption.NOFOLLOW_LINKS)) deny("NOT_APPROVED")
        check(path.isFile)
        val payload = path.inputStream().use { stream ->
            val total = stream.channel.size()
            check(total in 33..MAX_RECORD_BYTES.toLong())
            val input = DataInputStream(stream)
            val bytes = ByteArray(total.toInt() - 32).also(input::readFully)
            val hash = ByteArray(32).also(input::readFully)
            check(input.read() == -1 && MessageDigest.isEqual(hash, digest(bytes)))
            bytes
        }
        return DataInputStream(payload.inputStream()).use { input ->
            check(input.readUTF() == "nexus.control-grant/1" && input.readUTF() == id)
            val who = ControlPrincipal(input.readUTF(), input.readUTF())
            check(who == OWNER)
            val issued = input.readLong()
            val expires = input.readLong()
            check(issued >= 0 && expires > issued && expires - issued <= MAX_AGE_MS)
            val mode = input.readUTF()
            val base = ControlApproval(id, who, expires, emptyList(), null)
            val approval = when (mode) {
                "revoked", "expired" -> base
                "create", "consumed" -> {
                    val projectId = input.readUTF()
                    val cap = input.readLong()
                    val trust=input.blob(MAX_TRUST_BYTES)
                    val write = ControlWrite(projectId, trust, cap,if(input.available()>0)input.readUTF()else null)
                    check(validWrite(write))
                    base.copy(write = write, consumed = mode == "consumed")
                }
                "read" -> {
                    val count = input.readInt()
                    check(count in 1..MAX_ITEMS)
                    val items = List(count) {
                        ControlItem(input.readUTF(), input.readUTF(), input.readUTF(),
                            input.readLong(), input.readUTF(), input.blob(MAX_PIN_BYTES))
                    }
                    check(validItems(items))
                    base.copy(items = items)
                }
                else -> error("Unknown grant")
            }
            check(input.read() == -1)
            Entry(approval, issued, mode == "revoked", mode == "expired")
        }
    }
}
