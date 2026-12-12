package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator

/**
 * One separately authorized bounded component acquisition. The device key
 * binds actual observations and native optimizer state, never a package,
 * reviewer, release, or identity authority. A Keystore commit marker outside
 * the ordinary file store prevents an older file snapshot silently rewinding
 * a grant. No inference readiness or package admission is inferred here.
 */
internal object NexusCreatorTraining {
    private const val KEY = "nexus.creator.component.v1"
    private const val REQUEST = 1 shl 20
    private const val RESULT = 2 shl 20
    private const val STEPS = NexusCreatorCurriculum.STEPS
    private const val SLICE = NexusCreatorCurriculum.CHECKPOINT
    private val p = NexusCorpusProtocol
    private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun bridge() = Class.forName("org.asterion.runtime.InitialAcquisition", false, javaClass.classLoader)
        .getMethod("advance", ByteArray::class.java, ByteArray::class.java, ByteArray::class.java,
            ByteArray::class.java, PublicKey::class.java)
    fun available() = try {
        val method = bridge()
        java.lang.reflect.Modifier.isStatic(method.modifiers) && method.returnType == ByteArray::class.java
    } catch (_: ReflectiveOperationException) { false } catch (_: LinkageError) { false }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized private fun enroll() {
        if (store().containsAlias(KEY)) return
        val params = KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(params)
            generateKeyPair()
        }
    }

    private data class Signed(val raw: ByteArray, val proof: ByteArray) {
        fun verify(key: PublicKey) {
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(key); update(raw); verify(proof)
            }) { "Private acquisition checkpoint signature differs" }
        }
        fun json() = JSONObject(String(raw, Charsets.UTF_8))
    }

    private fun sign(bytes: ByteArray): Signed {
        val key = store().getKey(KEY, null) as PrivateKey
        val proof = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(bytes); sign() }
        return Signed(bytes, proof)
    }

    private class Journal(c: Context, private val id: String) {
        private val base = File(c.noBackupFilesDir, "nexus-creator-components")
        private val dir = File(base, id)
        private val prefix = KEY + "." + id + "."
        private val steps = 0..STEPS step SLICE
        init {
            require(p.uuid.matches(id) && dir.canonicalFile == dir && (dir.isDirectory || dir.mkdirs() || dir.isDirectory))
        }
        private fun target(step: Int): AtomicFile {
            require(step in steps)
            val file = File(dir, step.toString() + ".signed")
            require(file.canonicalFile == file)
            return AtomicFile(file)
        }
        private fun limit(step: Int) = if (step == 0) REQUEST else RESULT
        fun publicKey() = checkNotNull(store().getCertificate(KEY)) { "Original enrollment key unavailable" }.publicKey

        // Fixed step aliases are non-exportable host commit witnesses, not
        // access grants. No automatic recreation from a stale local backup.
        fun head(): Int? {
            val ks = store()
            val marks = steps.filter { ks.containsAlias(prefix + it) }
            if (marks.isEmpty()) {
                require(steps.none { target(it).baseFile.exists() }) { "Unconfirmed or missing enrollment; start a fresh job" }
                return null
            }
            require(marks == steps.take(marks.size)) { "Acquisition checkpoint history is incomplete" }
            return marks.last()
        }

        fun read(step: Int): Signed {
            val result = DataInputStream(target(step).openRead()).use { input ->
                val size = input.readInt(); val proof = input.readInt()
                require(size in 1..limit(step) && proof in 1..128)
                val data = ByteArray(size).also { input.readFully(it) }
                val signature = ByteArray(proof).also { input.readFully(it) }
                require(input.read() == -1)
                Signed(data, signature)
            }
            result.verify(publicKey())
            return result
        }

        fun commit(step: Int, signed: Signed) {
            require(signed.raw.size in 1..limit(step) && signed.proof.size in 1..128)
            signed.verify(publicKey())
            val alias = prefix + step
            require(!store().containsAlias(alias))
            val dest = target(step)
            val stream = dest.startWrite()
            try {
                DataOutputStream(stream).apply {
                    writeInt(signed.raw.size); writeInt(signed.proof.size)
                    write(signed.raw); write(signed.proof); flush()
                }
                dest.finishWrite(stream)
            } catch (e: Throwable) {
                dest.failWrite(stream)
                throw e
            }
            require(read(step).raw.contentEquals(signed.raw))
            // A crash before this write leaves a non-authoritative orphan;
            // it can never supersede a committed optimizer checkpoint.
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setDigests(KeyProperties.DIGEST_SHA256).build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").apply {
                init(spec); generateKey()
            }
            check(head() == step)
        }
    }

    internal fun checkProgress(request: JSONObject, result: JSONObject, requestSha: String, keySha: String,
                               previousSha: String?, step: Int): JSONObject {
        require(step in SLICE..STEPS && step % SLICE == 0)
        val profile = request.getString("profile")
        val plan = request.getJSONObject("proposal")
        val architecture = plan.getJSONObject("architecture")
        val names = architecture.getJSONObject("parameters").keys().asSequence().toSet()
        require(result.getString("schema") == "asterion.initial-native-progress/1" &&
            result.getString("phase") == "private-component-acquisition" &&
            result.getString("profile") == profile && result.getString("job") == request.getString("job") &&
            result.getString("requestSha256") == requestSha && result.getString("sourceRevision") == requestSha &&
            result.getString("signerSha256") == keySha && result.has("previousSha256") &&
            (if (previousSha == null) result.isNull("previousSha256") else result.getString("previousSha256") == previousSha))
        for (key in listOf("accepted", "canonicalWrite", "qualityVerified", "sealedTruthConsumed", "packageCreated"))
            require(result.get(key) == false)
        val checkpoint = result.getJSONObject("checkpoint")
        val latest = result.getJSONObject("last")
        val changed = result.getJSONArray("changedParameters")
        val moved = result.getJSONArray("movedParameters")
        val roots = request.getJSONObject("authority").getJSONArray("originals")
        val lastRoots = latest.getJSONArray("evidence")
        require(result.get("complete") == (step == STEPS) && result.get("acquisitionPerformed") == true &&
            checkpoint.getString("sourceRevision") == requestSha && checkpoint.getInt("step") == step &&
            latest.getInt("step") == step && latest.getDouble("loss").isFinite() &&
            latest.getDouble("gradientNorm").isFinite() && lastRoots.length() > 0 &&
            (0 until lastRoots.length()).all { i -> (0 until roots.length()).any { roots.getString(it) == lastRoots.getString(i) } })
        require(result.get("gradientMovement") == true && moved.length() > 0 &&
            (0 until moved.length()).all { moved.getString(it) in names } &&
            (0 until changed.length()).map { changed.getString(it) }.toSet() == names &&
            checkpoint.getJSONObject("parameters").keys().asSequence().toSet() == names)
        val tensor = result.getJSONObject("tensorSha256")
        require(tensor.keys().asSequence().toSet() == names && names.all { p.sha.matches(tensor.getString(it)) })
        val objective = plan.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0)
            .getJSONArray("objectives").getJSONObject(0).getString("kind")
        return JSONObject().put("approvalBinding", architecture.getJSONObject("source").getString("approvalBinding"))
            .put("step", step).put("steps", STEPS).put("complete", step == STEPS)
            .put("profile", profile).put("objective", objective).put("loss", latest.getDouble("loss"))
            .put("originalCount", roots.length()).put("originalDigests", roots)
            .put("parameterCount", p.integer(result, "parameterElements", 1, 1_000_000))
    }

    private data class Head(val request: Signed, val previous: Signed?, val summary: JSONObject?)

    private fun open(journal: Journal, step: Int, id: String): Head {
        val approved = journal.read(0)
        val request = approved.json()
        require(request.getString("job") == id && request.getString("schema") == "asterion.initial-native-acquisition/1")
        val requestSha = sha(approved.raw)
        val keySha = sha(journal.publicKey().encoded)
        var previous: Signed? = null
        var state: JSONObject? = null
        // Reverify each exact predecessor independently of the visible head.
        for (n in SLICE..step step SLICE) {
            val current = journal.read(n)
            state = checkProgress(request, current.json(), requestSha, keySha, previous?.let { sha(it.raw) }, n)
                .put("digest", sha(current.raw))
            previous = current
        }
        return Head(approved, previous, state)
    }

    fun inspect(c: Context, id: String): JSONObject? {
        val journal = Journal(c, id)
        val step = journal.head() ?: return null
        return open(journal, step, id).summary
    }

    /** Caller holds the exact job's write lock and has re-read all originals. */
    fun run(c: Context, request: JSONObject, signal: CancellationSignal, beforeSlice: () -> Unit,
            progress: (String) -> Unit): JSONObject {
        val method = bridge()
        val id = request.getString("job")
        val journal = Journal(c, id)
        val raw = p.utf8(p.canonical(request))
        require(raw.size <= REQUEST)
        signal.throwIfCanceled()
        if (journal.head() == null) {
            enroll()
            journal.commit(0, sign(raw))
        }
        var step = checkNotNull(journal.head())
        val head = open(journal, step, id)
        require(head.request.raw.contentEquals(raw)) { "Original evidence or admitted curriculum changed" }
        var previous = head.previous
        val key = journal.publicKey()
        val requestSha = sha(raw); val keySha = sha(key.encoded)
        var summary = head.summary
        val deadline = android.os.SystemClock.elapsedRealtime() + 180000L
        while (step < STEPS && android.os.SystemClock.elapsedRealtime() < deadline) {
            signal.throwIfCanceled()
            beforeSlice()
            progress("Private component study · step " + step + "/" + STEPS)
            val bytes = method.invoke(null, raw, head.request.proof, previous?.raw, previous?.proof, key) as ByteArray
            require(bytes.size in 1..RESULT)
            signal.throwIfCanceled()
            beforeSlice()
            val next = step + SLICE
            val result = checkProgress(request, JSONObject(String(bytes, Charsets.UTF_8)),
                requestSha, keySha, previous?.let { sha(it.raw) }, next)
            val signed = sign(bytes)
            journal.commit(next, signed)
            previous = signed
            step = next
            summary = result.put("digest", sha(bytes))
        }
        return checkNotNull(summary)
    }
}
