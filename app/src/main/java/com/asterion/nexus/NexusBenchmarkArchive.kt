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

    fun reopen(c: Context, cohort: NexusInitialBaselines.Collection, trial: NexusBaselineBenchmark.Trial,
               signal: CancellationSignal): JSONObject? {
        signal.throwIfCanceled()
        val file = target(c, trial)
        if (!file.exists()) return null
        require(file.isFile && file.canonicalFile == file && file.length() in 24L..cohort.plan.owner.maximumStoreBytes)
        return DataInputStream(file.inputStream().buffered()).use { input ->
            val n = input.readInt()
            require(n in 1..HEADER)
            val bytes = ByteArray(n)
            input.readFully(bytes)
            val envelope = NexusBaselineDocuments.parse(String(bytes, Charsets.UTF_8))
            val body = verify(envelope)
            require(body.get("manifestSha256") == cohort.plan.expected && body.get("manifestSha256") == trial.manifest &&
                body.get("caseSha256") == trial.caseHash && body.get("operation") == trial.operation &&
                body.get("mechanism") == trial.mechanism && body.get("seed") == trial.seed &&
                P.same(body.getJSONObject("source"), trial.original.pin) && body.get("qualityAccepted") == false &&
                body.get("trainingAuthorized") == false && body.get("promoted") == false)
            segment(input, trial.canonicalCase.toByteArray().size.toLong(), trial.caseHash, signal)
            val size = body.getLong("responseBytes")
            require(size in 1L..cohort.plan.owner.resources.getLong("output_bytes") &&
                file.length() == 20L + n + trial.canonicalCase.toByteArray().size + size)
            segment(input, size, body.getString("responseSha256"), signal)
            require(input.read() == -1)
            envelope
        }
    }

    @Synchronized fun retain(c: Context, cohort: NexusInitialBaselines.Collection, trial: NexusBaselineBenchmark.Trial,
                             measurement: JSONObject, response: ByteArray, signal: CancellationSignal): JSONObject {
        val target = target(c, trial)
        require(!target.exists()) { "The original measurement is already preserved. Reopen it instead." }
        val body = P.copy(measurement).put("responseSha256", sha(response)).put("responseBytes", response.size)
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
