package com.asterion.nexus

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Consent for bounded component learning on the phone, not training, evaluation
 * or an issuer. Partner/library_read grants never reach this entry point.
 * Review uses the existing registry proof frontier, not a second media catalogue.
 */
internal object NexusLibraryLearningApproval {
    private const val ALIAS = "nexus.owner.library-component-learning.v1"
    private const val SCHEMA = "nexus.owner-library-component-learning/1"
    private const val DIRECTORY = "owned-library-component-learning-v1"
    private const val MAX_WIRE_BYTES = 48_000
    private const val REVIEW_WINDOW = 10L * 60 * 1000
    private const val APPROVAL_WINDOW = 30L * 24 * 60 * 60 * 1000
    const val MAX_ORIGINALS = 64
    const val BATCH_SIZE = 4
    private const val MAX_CANDIDATES = 512
    private val HEX = Regex("[0-9a-f]{64}")
    private val STAMP = Regex("[0-9a-f]{32}:[0-9]{1,19}")
    private fun pin(s: String) = s.also { require(HEX.matches(it) && it.any { digit -> digit != '0' }) }
    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }

    class Unavailable(message: String) : IllegalStateException(message)

    enum class Profile(val code: String, val label: String, val objective: String, val format: String,
                       val mime: Set<String>, val maximumSourceBytes: Long) {
        DRAWING("E01", "Drawing", "learn from small original-pixel regions", "PNG or JPEG",
            setOf("image/png", "image/jpeg"), 32L shl 20),
        SCENE("E02", "Realistic images", "learn from small original-pixel regions", "PNG or JPEG",
            setOf("image/png", "image/jpeg"), 32L shl 20),
        WRITING("E07", "Writing", "learn what text follows nearby text", "UTF-8 plain text",
            setOf("text/plain"), 1L shl 20);

        companion object {
            fun parse(code: String): Profile = entries.firstOrNull { it.code == code }
                ?: throw Unavailable("This tool doesn’t have a Library learning path.")
        }
    }

    /** Registered location and immutable content, not a URI grant or a provider id. */
    data class Pin(val locationId: Long, val sha256: String, val length: Long, val mime: String,
                   val registeredSelectionKey: String) {
        init {
            require(locationId > 0 && length > 0 && mime.length in 1..64 && mime.all { it in '!'..'~' })
            pin(sha256)
            val prefix = "registered:2:$locationId:"
            require(registeredSelectionKey.startsWith(prefix) && HEX.matches(registeredSelectionKey.removePrefix(prefix)))
        }
        companion object {
            fun capture(item: NexusRegistry.Item): Pin = Pin(item.locationId, item.sha256, item.length,
                item.mime, item.registeredSelectionKey())
        }
    }

    data class Preview(val pin: Pin, val displayName: String)

    data class Review internal constructor(
        val profile: Profile,
        val nameContains: String,
        val maximumOriginals: Int,
        val approvedStorageBytes: Long,
        val registryRevision: String,
        val capturedAtUtcMs: Long,
        val entries: List<Preview>,
        /** The review does not promise a complete census beyond its bounded selection. */
        val selectionLimited: Boolean
    ) {
        val totalSourceBytes get() = entries.sumOf { it.pin.length }
        val count get() = entries.size
    }

    /** Canonical signed scope. No raw bytes, file paths, names or arbitrary caller text.
     * Each recorded location, digest, representation, order, bound and expiry is exact. */
    internal class Manifest(
        val id: String,
        val profile: Profile,
        val registryRevision: String,
        val filterSha256: String,
        val ownerSha256: String,
        val approvedStorageBytes: Long,
        val approvedAtUtcMs: Long,
        val expiresAtUtcMs: Long,
        entries: List<Pin>
    ) {
        val sources: List<Pin> = java.util.Collections.unmodifiableList(entries.toList())
        val batchSize get() = BATCH_SIZE
        init {
            require(UUID.fromString(id).toString() == id && STAMP.matches(registryRevision))
            pin(filterSha256); pin(ownerSha256)
            NexusCreatorSpans.range(approvedStorageBytes)
            require(approvedAtUtcMs > 0 && Math.addExact(approvedAtUtcMs, APPROVAL_WINDOW) == expiresAtUtcMs)
            require(sources.size in 1..MAX_ORIGINALS && sources.distinctBy { it.sha256 }.size == sources.size)
            require(approvedStorageBytes >= NexusCreatorSpans.MIN_BYTES * ((sources.size + BATCH_SIZE - 1) / BATCH_SIZE))
            require(sources.zipWithNext().all { (left, right) -> left.locationId > right.locationId })
            require(sources.all { it.mime in profile.mime && it.length <= profile.maximumSourceBytes })
        }

        fun current(now: Long) = now in approvedAtUtcMs until expiresAtUtcMs

        fun wire(): ByteArray {
            val sink = ByteArrayOutputStream()
            DataOutputStream(sink).use { out ->
                out.writeUTF(SCHEMA)
                out.writeUTF(id)
                out.writeUTF(profile.code)
                out.writeUTF(registryRevision)
                out.writeUTF(filterSha256)
                out.writeUTF(ownerSha256)
                out.writeLong(approvedStorageBytes)
                out.writeLong(approvedAtUtcMs)
                out.writeLong(expiresAtUtcMs)
                out.writeInt(batchSize)
                out.writeInt(sources.size)
                for (p in sources) {
                    out.writeLong(p.locationId)
                    out.writeUTF(p.sha256)
                    out.writeLong(p.length)
                    out.writeUTF(p.mime)
                    out.writeUTF(p.registeredSelectionKey)
                }
            }
            return sink.toByteArray().also { require(it.size <= MAX_WIRE_BYTES) }
        }

        fun verify(owner: PublicKey, proof: ByteArray): Boolean =
            sha(owner.encoded) == ownerSha256 && proof.size in 8..128 &&
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(owner); update(wire()); verify(proof)
                }

        companion object {
            fun read(bytes: ByteArray): Manifest {
                require(bytes.size in 1..MAX_WIRE_BYTES)
                return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                    require(input.readUTF() == SCHEMA)
                    val id = input.readUTF()
                    val profile = Profile.parse(input.readUTF())
                    val stamp = input.readUTF()
                    val filter = input.readUTF()
                    val owner = input.readUTF()
                    val maximum = input.readLong()
                    val start = input.readLong()
                    val expires = input.readLong()
                    require(input.readInt() == BATCH_SIZE)
                    val count = input.readInt()
                    require(count in 1..MAX_ORIGINALS)
                    val sources = List(count) {
                        Pin(input.readLong(), input.readUTF(), input.readLong(), input.readUTF(), input.readUTF())
                    }
                    val result = Manifest(id, profile, stamp, filter, owner, maximum, start, expires, sources)
                    require(input.read() == -1 && bytes.contentEquals(result.wire()))
                    result
                }
            }
        }
    }

    class Approval private constructor(private val signed: Manifest, val approvalSha256: String) {
        val profile get() = signed.profile.code
        val approvedStorageBytes get() = signed.approvedStorageBytes
        val approvedAtUtcMs get() = signed.approvedAtUtcMs
        val expiresAtUtcMs get() = signed.expiresAtUtcMs
        val sources get() = signed.sources
        val batchSize get() = signed.batchSize
        val batchCount get() = (sources.size + batchSize - 1) / batchSize
        fun batchStorageBytes(index: Int): Long {
            require(index in 0 until batchCount)
            return approvedStorageBytes / batchCount + if (index.toLong() < approvedStorageBytes % batchCount) 1L else 0L
        }
        fun batch(index: Int): List<Pin> {
            require(index in 0 until batchCount)
            val first = index * batchSize
            return sources.subList(first, minOf(first + batchSize, sources.size))
        }

        companion object {
            internal fun authenticated(signed: Manifest, address: String, owner: PublicKey,
                                       proof: ByteArray, now: Long): Approval {
                require(sha(signed.wire()) == address && signed.verify(owner, proof)) { "The phone approval changed." }
                if (!signed.current(now)) throw Unavailable("This Library approval has expired. Review the scope again.")
                return Approval(signed, address)
            }
        }
    }

    private fun canonicalFilter(name: String): String = name.trim().also {
        require(it.length <= 160 && it.none { ch -> ch.isISOControl() })
    }

    /** Preview does not take a permission, read teaching payloads, refresh an
     * account or resolve a mutable filename to an arbitrary cloud equivalent. */
    fun review(c: Context, profile: String, nameContains: String, maxOriginals: Int,
               approvedStorageBytes: Long, signal: CancellationSignal): Review {
        require(maxOriginals in 1..MAX_ORIGINALS)
        NexusCreatorSpans.range(approvedStorageBytes)
        val mode = Profile.parse(profile)
        val filter = canonicalFilter(nameContains)
        val registry = NexusRegistry(c.applicationContext)
        signal.throwIfCanceled()
        registry.corpusReadDatabase().use { db ->
            val start = NexusCorpusProofRevision.stamp(db)
            if (start == NexusCorpusProofRevision.EMPTY)
                throw Unavailable("No local originals are saved in Library yet.")
            if (!STAMP.matches(start))
                throw Unavailable("Open Library once to finish updating the local catalogue.")
            val formatArgs = mode.mime.sorted()
            val binds = formatArgs.joinToString(",") { "?" }
            val clauses = """
                SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length
                FROM locations l JOIN originals o ON o.sha256=l.sha256
                WHERE o.mime IN ($binds) AND o.byte_length>0 AND o.byte_length<=CAST(? AS INTEGER)
                  AND instr(l.display_name,?)>0
                  AND l.source_kind<>'cloud-verified' AND l.source_kind NOT LIKE 'nexus-%'
                  AND NOT EXISTS (SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256)
                  AND NOT EXISTS (SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256)
                  AND NOT EXISTS (SELECT 1 FROM content_relations r WHERE r.output_sha=o.sha256)
                ORDER BY l.id DESC LIMIT ?
            """.trimIndent()
            val args = (formatArgs + listOf(mode.maximumSourceBytes.toString(), filter,
                (MAX_CANDIDATES + 1).toString())).toTypedArray()
            val chosen = ArrayList<Preview>(maxOriginals)
            val added = HashSet<String>(maxOriginals)
            var limited = false
            db.rawQuery(clauses, args, signal).use { rows ->
                var visited = 0
                while (rows.moveToNext()) {
                    signal.throwIfCanceled()
                    if (++visited > MAX_CANDIDATES) {
                        limited = true
                        break
                    }
                    val item = NexusRegistry.Item(rows.getLong(0), rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getString(4), rows.getString(5), rows.getLong(6))
                    if (item.sha256 in added) continue
                    // No content opened during review. The executing lane must
                    // verify the exact source's full digest and byte length.
                    try {
                        registry.original(item)
                    } catch (_: IOException) {
                        continue
                    }
                    if (chosen.size == maxOriginals) {
                        limited = true
                        break
                    }
                    chosen.add(Preview(Pin.capture(item), item.displayName))
                    added.add(item.sha256)
                }
            }
            if (start != NexusCorpusProofRevision.stamp(db))
                throw Unavailable("Library changed during review. Refresh the selection before approving.")
            if (chosen.isEmpty())
                throw Unavailable("No eligible local ${mode.format} originals match this Library selection.")
            signal.throwIfCanceled()
            if (approvedStorageBytes < NexusCreatorSpans.MIN_BYTES * ((chosen.size + BATCH_SIZE - 1) / BATCH_SIZE))
                throw Unavailable("This Library selection exceeds the reviewed learning storage allowance.")
            return Review(mode, filter, maxOriginals, approvedStorageBytes, start, System.currentTimeMillis(),
                java.util.Collections.unmodifiableList(chosen), limited)
        }
    }

    private fun recheck(c: Context, selected: Review, signal: CancellationSignal) {
        if (System.currentTimeMillis() - selected.capturedAtUtcMs !in 0..REVIEW_WINDOW)
            throw Unavailable("This review is out of date. Refresh the Library selection.")
        val current = review(c, selected.profile.code, selected.nameContains, selected.maximumOriginals,
            selected.approvedStorageBytes, signal)
        if (current.registryRevision != selected.registryRevision || current.entries != selected.entries ||
                current.selectionLimited != selected.selectionLimited)
            throw Unavailable("The Library selection changed. Review it again before approving.")
    }

    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized private fun ownerKey(enroll: Boolean): PublicKey {
        if (enroll && !keystore().containsAlias(ALIAS)) {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(spec)
                generateKeyPair()
            }
        }
        return keystore().getCertificate(ALIAS)?.publicKey
            ?: throw Unavailable("This phone’s original Library approval key is unavailable.")
    }

    private class Confirmation(val manifest: Manifest, val owner: PublicKey, val signer: Signature)

    private suspend fun confirm(host: Activity, checked: Confirmation, signal: CancellationSignal): ByteArray {
        val auth = CancellationSignal()
        try {
            return suspendCancellableCoroutine { result ->
                result.invokeOnCancellation { auth.cancel() }
                signal.setOnCancelListener { auth.cancel() }
                signal.throwIfCanceled()
                val manifest = checked.manifest
                val prompt = BiometricPrompt.Builder(host)
                    .setTitle("Approve Library learning on this phone")
                    .setSubtitle("${manifest.sources.size} originals · ${manifest.profile.label}")
                    .setDescription("Confirm you may use these originals. Private component learning only. No uploading or automatic activation.")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .setConfirmationRequired(true).build()
                prompt.authenticate(BiometricPrompt.CryptoObject(checked.signer), auth, host.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (result.isActive) result.resumeWithException(
                                Unavailable("Phone approval didn’t finish. No learning was started."))
                        }
                        override fun onAuthenticationSucceeded(response: BiometricPrompt.AuthenticationResult) {
                            if (!result.isActive) return
                            try {
                                signal.throwIfCanceled()
                                require(manifest.current(System.currentTimeMillis()))
                                val signer = checkNotNull(response.cryptoObject?.signature)
                                require(signer === checked.signer)
                                signer.update(manifest.wire())
                                val proof = signer.sign()
                                signal.throwIfCanceled()
                                result.resume(proof)
                            } catch (failure: Exception) {
                                if (result.isActive) result.resumeWithException(failure)
                            }
                        }
                    })
            }
        } finally {
            signal.setOnCancelListener(null)
            auth.cancel()
        }
    }

    /** Invoke only from the foreground confirmation control for the reviewed scope.
     * Creating the consent receipt deliberately does not start/restart a worker. */
    suspend fun approve(host: Activity, proposed: Review, signal: CancellationSignal,
                        beforePrompt: () -> Unit): Approval {
        val app = host.applicationContext
        val review = proposed.copy(entries = proposed.entries.toList())
        val checked = withContext(Dispatchers.IO) {
            recheck(app, review, signal)
            if (app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true)
                throw Unavailable("Set up a phone screen lock to approve Library learning.")
            if (!NexusCreatorTraining.available())
                throw Unavailable("Private component learning is unavailable on this installation.")
            val key = ownerKey(true)
            val now = System.currentTimeMillis()
            val scope = Manifest(UUID.randomUUID().toString(), review.profile, review.registryRevision,
                sha(review.nameContains.toByteArray(Charsets.UTF_8)), sha(key.encoded), review.approvedStorageBytes,
                now, Math.addExact(now, APPROVAL_WINDOW), review.entries.map { it.pin })
            val signer = Signature.getInstance("SHA256withECDSA").apply {
                initSign(keystore().getKey(ALIAS, null) as PrivateKey)
            }
            Confirmation(scope, key, signer)
        }
        signal.throwIfCanceled()
        beforePrompt()
        val proof = withContext(Dispatchers.Main.immediate) { confirm(host, checked, signal) }
        return withContext(Dispatchers.IO) {
            recheck(app, review, signal)
            val signed = checked.manifest
            val address = sha(signed.wire())
            val approval = Approval.authenticated(signed, address, checked.owner, proof, System.currentTimeMillis())
            val teaching = signed.sources.map { it.sha256 }.toSet()
            NexusLessonCustody.enroll(app, signal) {
                val key = ownerKey(false)
                require(key.encoded.contentEquals(checked.owner.encoded))
                NexusVisualLessonVault.enforceBoundaries(app, teaching, emptySet(), signal)
                NexusCreatorPersonalVault.enforceBoundaries(app, teaching, emptySet(), signal)
                // No provider opens while holding custody. Repeat the exact local
                // revision check so the signed roster is not installed from stale metadata.
                recheck(app, review, signal)
                persist(app, address, signed, proof, signal)
            }
            approval
        }
    }

    private fun root(c: Context, create: Boolean = false): File =
        File(c.noBackupFilesDir.canonicalFile, DIRECTORY).also { dir ->
            require(dir.canonicalFile == dir)
            if (create) require(dir.isDirectory || dir.mkdirs() || dir.isDirectory)
            require(!dir.exists() || Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS))
        }

    private fun child(dir: File, name: String): File = File(dir, name).also { f ->
        require(f.canonicalFile == f && (!f.exists() || Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)))
    }

    private fun record(dir: File, address: String): AtomicFile {
        val leaf = pin(address) + ".receipt"
        val target = child(dir, leaf)
        child(dir, "$leaf.bak")
        child(dir, "$leaf.new")
        return AtomicFile(target)
    }

    private fun revoked(dir: File, address: String) = child(dir, pin(address) + ".withdrawn")

    private fun persist(c: Context, address: String, signed: Manifest, proof: ByteArray, signal: CancellationSignal) {
        val dir = root(c, create = true)
        val file = record(dir, address)
        val wire = signed.wire()
        check(!file.baseFile.exists() && !child(dir, "$address.receipt.bak").exists() && !revoked(dir, address).exists())
        if (NexusPhoneBudget.spendable(dir) < 3L * wire.size + 4096L)
            throw Unavailable("Not enough private storage to save this Library approval.")
        signal.throwIfCanceled()
        // The separate owner key authorizes exactly the scope. The established
        // operator envelope protects private storage; it can’t extend consent.
        NexusPhoneReview.save(file, JSONObject().put("schema", SCHEMA)
            .put("scope", Base64.encodeToString(wire, Base64.NO_WRAP))
            .put("proof", Base64.encodeToString(proof, Base64.NO_WRAP)))
        val (readback, signature) = read(dir, address)
        require(readback.wire().contentEquals(wire) && signature.contentEquals(proof))
    }

    private fun read(dir: File, address: String): Pair<Manifest, ByteArray> {
        val file = record(dir, address)
        if (!file.baseFile.exists()) throw Unavailable("This Library approval is not saved on the phone.")
        // Receipts are immutable. AtomicFile is only used for the initial
        // rename; withdrawal never rewrites the document another reader verifies.
        require(file.baseFile.length() in 1..(2L * MAX_WIRE_BYTES + 512L))
        val row = checkNotNull(NexusPhoneReview.load(file))
        require(row.keys().asSequence().toSet() == setOf("schema", "scope", "proof") &&
            row.getString("schema") == SCHEMA)
        fun bytes(name: String, maximum: Int): ByteArray {
            val encoded = row.getString(name)
            require(encoded.length in 1..(2 * maximum))
            return Base64.decode(encoded, Base64.NO_WRAP).also {
                require(it.size in 1..maximum && Base64.encodeToString(it, Base64.NO_WRAP) == encoded)
            }
        }
        val raw = bytes("scope", MAX_WIRE_BYTES)
        require(sha(raw) == address)
        return Manifest.read(raw) to bytes("proof", 128)
    }

    fun requireActive(c: Context, approvalSha256: String, signal: CancellationSignal = CancellationSignal()): Approval {
        signal.throwIfCanceled()
        val dir = root(c)
        val withdrawn = revoked(dir, approvalSha256)
        if (withdrawn.exists()) throw Unavailable("Library learning permission was withdrawn.")
        val (signed, proof) = read(dir, approvalSha256)
        val active = Approval.authenticated(signed, approvalSha256, ownerKey(false), proof, System.currentTimeMillis())
        if (withdrawn.exists()) throw Unavailable("Library learning permission was withdrawn.")
        signal.throwIfCanceled()
        return active
    }

    private fun each(dir: File, signal: CancellationSignal, accept: (String) -> Boolean) {
        if (!dir.exists()) return
        Files.newDirectoryStream(dir.toPath(), "*.receipt").use { receipts ->
            for (file in receipts) {
                signal.throwIfCanceled()
                val address = pin(file.fileName.toString().removeSuffix(".receipt"))
                if (!accept(address)) return
            }
        }
    }

    /** Saved scopes only. This confers no source rights and does not start work. */
    fun active(c: Context, profile: String, signal: CancellationSignal): List<Approval> {
        val mode = Profile.parse(profile)
        val dir = root(c)
        val result = ArrayList<Approval>()
        each(dir, signal) { address ->
            if (!revoked(dir, address).exists()) {
                val (body, proof) = read(dir, address)
                val now = System.currentTimeMillis()
                if (body.profile == mode && body.current(now)) {
                    val approval = Approval.authenticated(body, address, ownerKey(false), proof, now)
                    if (!revoked(dir, address).exists()) result.add(approval)
                }
            }
            true
        }
        return result.sortedByDescending { it.approvedAtUtcMs }
    }

    /** Call under the shared lesson-custody lease for any new held-out enrollment.
     * Even revoked/expired consent retains its negative evidence. This does not
     * guarantee a manuscript and an excerpt are unrelated or qualify a result. */
    fun containsTeachingSha(c: Context, sha256: String,
                            signal: CancellationSignal = CancellationSignal()): Boolean =
        containsAnyTeachingSha(c, setOf(sha256), signal)

    fun containsAnyTeachingSha(c: Context, hashes: Set<String>, signal: CancellationSignal): Boolean {
        hashes.forEach { pin(it) }
        if (hashes.isEmpty()) return false
        val dir = root(c)
        var found = false
        each(dir, signal) { address ->
            found = read(dir, address).first.sources.any { it.sha256 in hashes }
            !found
        }
        return found
    }

    /** Local denial is permanent for this exact receipt. It cannot authorize
     * another scope, erase exclusion evidence or reinstate a withdrawn job. */
    fun revoke(c: Context, approvalSha256: String, signal: CancellationSignal) =
        NexusLessonCustody.enroll(c, signal) {
            val dir = root(c)
            read(dir, approvalSha256)
            val denial = revoked(dir, approvalSha256)
            if (!denial.exists()) {
                signal.throwIfCanceled()
                if (!denial.createNewFile() && !denial.isFile)
                    throw Unavailable("Library learning permission could not be withdrawn.")
            }
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try { Os.fsync(fd) } finally { Os.close(fd) }
        }
}
