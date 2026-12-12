package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.util.Base64
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONObject

/** Private first measurement archive. This non-exportable local key proves only
 * that this installation recorded matching bytes. It is not an evaluator key. */
internal object NexusBenchmarkArchive {
    private const val ALIAS = "nexus.host.first-benchmark.v1"
    private const val HEADER = 65536
    private val P = NexusCorpusProtocol
    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun sha(bytes: ByteArray) = P.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun sign(body: JSONObject): JSONObject {
        val keys = store()
        if (!keys.containsAlias(ALIAS)) {
            val params = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(params)
                generateKeyPair()
            }
        }
        val encoded = P.utf8(P.canonical(body))
        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(keys.getKey(ALIAS, null) as PrivateKey)
            update(encoded)
        }.sign()
        return JSONObject().put("schema", "nexus.local-first-measurement/1")
            .put("publicKeySpkiBase64", b64(keys.getCertificate(ALIAS).publicKey.encoded))
            .put("signatureDerBase64", b64(signature)).put("algorithm", "SHA256withECDSA")
            .put("signedUtf8Base64", b64(encoded)).put("measurement", body)
    }

    private fun verify(envelope: JSONObject): JSONObject {
        val key = requireNotNull(store().getCertificate(ALIAS)) { "Original device signature is unavailable." }.publicKey
        val body = envelope.getJSONObject("measurement")
        val encoded = P.utf8(P.canonical(body))
        require(envelope.length() == 6 && envelope.get("schema") == "nexus.local-first-measurement/1" &&
            envelope.get("publicKeySpkiBase64") == b64(key.encoded) && envelope.get("algorithm") == "SHA256withECDSA" &&
            envelope.get("signedUtf8Base64") == b64(encoded) && Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(encoded)
                verify(Base64.decode(envelope.getString("signatureDerBase64"), Base64.NO_WRAP))
            }) { "This measurement is not signed by the original Nexus installation." }
        return body
    }

    private fun directory(c: Context, digest: String): File {
        require(P.sha.matches(digest))
        val dir = File(c.noBackupFilesDir, "nexus-first-measurements/$digest")
        require((dir.mkdirs() || dir.isDirectory) && dir.canonicalFile == dir)
        return dir
    }

    fun remaining(c: Context, cohort: NexusInitialBaselines.Collection): Long {
        var left = cohort.plan.owner.maximumStoreBytes
        for (file in cohort.files) {
            val size = file.file.length()
            require(size in 200L..left)
            left -= size
        }
        val dir = directory(c, cohort.plan.expected)
        for (entry in requireNotNull(dir.listFiles())) {
            val size = entry.length()
            require(entry.isFile && entry.canonicalFile == entry && size in 0L..left)
            left -= size
        }
        return left
    }

    private fun target(c: Context, trial: NexusBaselineBenchmark.Trial): File =
        File(directory(c, trial.manifest), trial.caseHash + ".measurement")

    private fun segment(input: DataInputStream, max: Long, expected: String, signal: CancellationSignal) {
        var left = input.readLong()
        require(left in 1L..max)
        val scratch = ByteArray(65536)
        val digest = MessageDigest.getInstance("SHA-256")
        while (left > 0) {
            signal.throwIfCanceled()
            val n = minOf(left, scratch.size.toLong()).toInt()
            input.readFully(scratch, 0, n)
            digest.update(scratch, 0, n)
            left -= n
        }
        require(P.hex(digest.digest()) == expected) { "Private measurement bytes changed." }
    }

    /** Filenames are untrusted hints only. Enumerate only this freshly
     * verified cohort, bound page memory and require a full reopen on tap. */
    data class Cases(val hashes: List<String>, val more: Boolean)
    fun cases(c: Context, cohort: NexusInitialBaselines.Collection, after: String?, signal: CancellationSignal): Cases {
        require(after == null || P.sha.matches(after))
        val page = sortedSetOf<String>()
        val root = directory(c, cohort.plan.expected)
        Files.newDirectoryStream(root.toPath(), "*.measurement").use { stream ->
            for (file in stream) {
                signal.throwIfCanceled()
                val hash = file.fileName.toString().removeSuffix(".measurement")
                if (!P.sha.matches(hash) || (after != null && hash <= after)) continue
                page.add(hash)
                if (page.size > 9) page.remove(page.last())
            }
        }
        return Cases(page.take(8), page.size > 8)
    }

    /** Framing and checksum only. Caller verifies the envelope before this
     * read, re-admits the case on its roster and checks the response after. */
    internal fun frozenCase(input: DataInputStream, hash: String, check: () -> Unit): String {
        val length = input.readLong()
        require(length in 1L..1024L * 1024L)
        val frozen = ByteArray(length.toInt())
        var start = 0
        while (start < frozen.size) {
            check()
            val n = minOf(frozen.size - start, 65536)
            input.readFully(frozen, start, n)
            start += n
        }
        check()
        require(sha(frozen) == hash)
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(frozen)).toString()
    }

    /** Recover the private frozen case even when the external JSON was lost.
     * A measurement cannot itself authorize a different roster or access. */
    fun recover(c: Context, cohort: NexusInitialBaselines.Collection, hash: String,
                signal: CancellationSignal): Pair<NexusBaselineBenchmark.Trial, JSONObject> {
        require(P.sha.matches(hash))
        signal.throwIfCanceled()
        val file = File(directory(c, cohort.plan.expected), "$hash.measurement")
        require(file.isFile && file.canonicalFile == file && file.length() in 24L..cohort.plan.owner.maximumStoreBytes)
        return DataInputStream(file.inputStream().buffered()).use { input ->
            val n = input.readInt()
            require(n in 1..HEADER)
            val bytes = ByteArray(n)
            input.readFully(bytes)
            val envelope = NexusBaselineDocuments.parse(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
            val body = verify(envelope)
            require(body.get("manifestSha256") == cohort.plan.expected && body.get("caseSha256") == hash)
            val text = frozenCase(input, hash, signal::throwIfCanceled)
            val length = P.utf8(text).size
            val trial = NexusBaselineBenchmark.select(cohort, NexusBaselineDocuments.parse(text))
            require(trial.canonicalCase == text && trial.caseHash == hash)
            val reading = NexusBenchmarkReadback.from(trial, body)
            val size = reading.responseBytes
            require(size <= cohort.plan.owner.resources.getLong("output_bytes") &&
                file.length() - 20L - n - length == size)
            segment(input, size, body.getString("responseSha256"), signal)
            require(input.read() == -1)
            signal.throwIfCanceled()
            trial to envelope
        }
    }

    fun reopen(c: Context, cohort: NexusInitialBaselines.Collection, trial: NexusBaselineBenchmark.Trial,
               signal: CancellationSignal): JSONObject? {
        signal.throwIfCanceled()
        require(trial.manifest == cohort.plan.expected)
        if (!target(c, trial).exists()) return null
        val (stored, envelope) = recover(c, cohort, trial.caseHash, signal)
        require(stored == trial) { "Saved measurement no longer belongs to this frozen selection." }
        return envelope
    }

    @Synchronized fun retain(c: Context, cohort: NexusInitialBaselines.Collection, trial: NexusBaselineBenchmark.Trial,
                             measurement: JSONObject, response: ByteArray, signal: CancellationSignal): JSONObject {
        val target = target(c, trial)
        require(!target.exists()) { "The original measurement is already preserved. Reopen it instead." }
        val body = P.copy(measurement).put("responseSha256", sha(response)).put("responseBytes", response.size)
        NexusBenchmarkReadback.from(trial, body)
        val header = P.utf8(sign(body).toString())
        val frozen = P.utf8(trial.canonicalCase)
        require(header.size in 1..HEADER && 20L + header.size + frozen.size + response.size <= remaining(c, cohort)) {
            "The private first-edition storage limit is full."
        }
        val temp = File.createTempFile("measuring-", ".pending", target.parentFile)
        try {
            FileOutputStream(temp).use { output ->
                val data = DataOutputStream(output.buffered())
                data.writeInt(header.size)
                data.write(header)
                for (part in listOf(frozen, response)) {
                    signal.throwIfCanceled()
                    data.writeLong(part.size.toLong())
                    data.write(part)
                }
                data.flush()
                output.fd.sync()
            }
            signal.throwIfCanceled()
            require(temp.setReadOnly())
            Os.link(temp.absolutePath, target.absolutePath)
        } finally { temp.delete() }
        return requireNotNull(reopen(c, cohort, trial, signal))
    }
}
