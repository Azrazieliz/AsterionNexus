package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Ordinary in-app approval, distinct from independent review. The device
 * signs only the owner's explicit declaration after the confirmation screen.
 * Saved pointers never substitute files or start learning on reopening. */
internal object NexusGuidedAudioLessons {
    class Expired : IllegalArgumentException("This lesson’s signed permission expired. Review renewed permission before learning again. The old checkpoint is retained. Ordinary renewal of the same journal is unavailable; no optimizer state was relabeled.")
    private const val KEY = "nexus.local-audio-owner-declaration.v1"
    private const val PREFS = "nexus-guided-audio-lessons-v1"
    private val p = NexusCorpusProtocol
    private val labels = NexusGuidedAudioLabels
    data class Saved(val key: String, val profile: String, val sheet: Uri, val owner: String,
                     val originals: List<Uri>, val title: String, val created: Long)
    class Inspection internal constructor(val profile: String, val originals: List<Uri>,
        internal val waves: List<NexusGuidedAudioLabels.Original>, val origin: String, val performer: String,
        internal val sound: List<NexusGuidedAudioLabels.Sound>?, internal val voice: NexusGuidedAudioLabels.Voice?,
        val maximum: Long, val key: String)

    private fun read(c: Context, uris: List<Uri>, profile: String, signal: CancellationSignal): List<NexusGuidedAudioLabels.Original> {
        val count = if (profile == "E05") 6 else 2
        require(profile in setOf("E05", "E06") && uris.size == count && uris.distinct().size == count)
        return uris.map { uri ->
            signal.throwIfCanceled()
            require(NexusCreatorWriting.local(c, uri)) { "Choose an available original on this device." }
            NexusRetainedRead.retain(c, uri)
            val source = NexusCreatorEvidence.read(c, uri, signal, motion = false,
                remaining = if (profile == "E05") NexusSoundIntake.WAVE_BYTES.toLong() else NexusVoiceIntake.WAVE_BYTES.toLong(), acquire = true)
            val raw = checkNotNull(source.sample)
            require(source.evidence.getLong("length") == raw.size.toLong())
            labels.pcm(raw, if (profile == "E05") 16000 else 8000, if (profile == "E05") 2048 else 1536)
            NexusGuidedAudioLabels.Original(uri.toString(), raw)
        }
    }
    private fun compile(review: Inspection, receipt: String, owner: String, now: Long): JSONObject =
        if (review.profile == "E05") labels.sound(review.waves, checkNotNull(review.sound), review.origin, review.performer,
            receipt, owner, now, review.maximum)
        else labels.voice(review.waves, checkNotNull(review.voice), review.origin, review.performer,
            receipt, owner, now, review.maximum)

    fun inspect(c: Context, profile: String, originals: List<Uri>, origin: String, performer: String,
                sound: List<NexusGuidedAudioLabels.Sound>?, voice: NexusGuidedAudioLabels.Voice?,
                signal: CancellationSignal): Inspection {
        val waves = read(c, originals.toList(), profile, signal)
        val temporary = Inspection(profile, originals.toList(), waves, origin.trim(), performer.trim(),
            sound?.toList(), voice, NexusCreatorSpans.LEGACY_BYTES, "")
        // This is an unsigned scope preview. The placeholder is never saved,
        // submitted to JNI or represented as a rights receipt.
        val selection = compile(temporary, p.digest("unsigned-private-inspection"), p.digest("unsigned-owner"), 1)
        val key = p.digest(JSONObject().put("profile", profile).put("scope", selection)
            .put("originals", JSONArray(originals.map(Uri::toString))))
        signal.throwIfCanceled()
        return Inspection(profile, originals.toList(), waves, temporary.origin, temporary.performer,
            sound?.toList(), voice, temporary.maximum, key)
    }
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    @Synchronized private fun enroll() {
        if (store().containsAlias(KEY)) return
        val spec = KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec); generateKeyPair()
        }
    }
    private fun sign(schema: String, raw: String): String {
        val key = store()
        val public = checkNotNull(key.getCertificate(KEY)).publicKey
        val proof = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.getKey(KEY, null) as PrivateKey); update(p.utf8(raw)); sign()
        }
        require(Signature.getInstance("SHA256withECDSA").run { initVerify(public); update(p.utf8(raw)); verify(proof) })
        return labels.compact(JSONObject().put("schema", schema).put("signed", raw)
            .put("ownerSpkiHex", p.hex(public.encoded)).put("signatureDerHex", p.hex(proof)))
    }
    private fun raw(saved: Saved): JSONObject = JSONObject().put("key", saved.key).put("profile", saved.profile)
        .put("sheet", saved.sheet.toString()).put("owner", saved.owner)
        .put("originals", JSONArray(saved.originals.map(Uri::toString))).put("title", saved.title).put("created", saved.created)
    private fun saved(row: JSONObject): Saved {
        val profile = row.getString("profile")
        val refs = row.getJSONArray("originals")
        require(profile in setOf("E05", "E06") && refs.length() == if (profile == "E05") 6 else 2)
        return Saved(row.getString("key").also { require(p.sha.matches(it)) }, profile,
            Uri.parse(row.getString("sheet")), row.getString("owner").also { require(p.sha.matches(it)) },
            List(refs.length()) { Uri.parse(refs.getString(it)) }, row.getString("title"), row.getLong("created"))
    }
    private fun keys(prefs: android.content.SharedPreferences, profile: String): List<String> {
        val raw = prefs.getString("index:$profile", "").orEmpty()
        val rows = if (raw.isEmpty()) emptyList() else raw.split(',')
        require(rows.size <= 24 && rows.distinct() == rows && rows.all { p.sha.matches(it) }) {
            "The saved lesson index could not be read. Its records were kept."
        }
        return rows
    }
    @Synchronized fun saved(c: Context, profile: String): List<Saved> {
        val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return keys(prefs, profile).map { key ->
            saved(JSONObject(checkNotNull(prefs.getString("lesson:$key", null)) {
                "A saved lesson pointer is missing. Its existing checkpoint was kept."
            })).also { require(it.profile == profile && it.key == key) { "A saved lesson pointer changed. Its records were kept." } }
        }.sortedByDescending { it.created }
    }
    /** Called only by the explicit confirmation action. A lost pointer is
     * not recovered through a same-byte or same-name Library alias. */
    @Synchronized fun approve(c: Context, review: Inspection, signal: CancellationSignal): Saved {
        val current = read(c, review.originals, review.profile, signal)
        require(current.zip(review.waves).all { (a, b) -> a.reference == b.reference && a.wave.contentEquals(b.wave) }) {
            "An original changed after inspection. Inspect this lesson again."
        }
        val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString("lesson:${review.key}", null)?.let {
            val previous = saved(JSONObject(it))
            require(previous.key == review.key && previous.profile == review.profile && previous.originals == review.originals)
            // Reopening, rights expiry and signature checks happen in the
            // original foreground compiler. Do not silently issue a fresh run.
            inspectSaved(c, previous, signal)
            return previous
        }
        signal.throwIfCanceled()
        enroll()
        val public = checkNotNull(store().getCertificate(KEY)).publicKey
        val owner = NexusVoiceIntake.hash(public.encoded)
        val now = System.currentTimeMillis()
        val declaration = JSONObject().put("schema", "nexus.local-audio-owner-declaration/1").put("profile", review.profile)
            .put("selection", review.key).put("ownerStatedOrigin", review.origin).put("ownerStatedPerformer", review.performer)
            .put("originals", JSONArray(review.waves.map { JSONObject().put("reference", p.digest(it.reference)).put("sha256", it.sha) }))
            .put("ownerDeclaresLearningRights", true).put("ownerAuthoredObservations", true)
            .put("performerAllowsVoiceIdentityLearning", review.profile == "E06")
            .put("independentEvidence", false).put("boundaries", labels.BOUNDARIES).put("approvedUtcMs", now)
        val receipt = NexusAuthoredLearningOriginals.saveText(c, review.profile, "audio-owner-declaration",
            sign("nexus.local-audio-owner-declaration-envelope/1", labels.compact(declaration)), signal)
        val selection = compile(review, receipt.sha, owner, now)
        val text = sign(if (review.profile == "E05") "nexus.initial-sound-approval/1" else "nexus.initial-voice-approval/2", labels.compact(selection))
        // Before saving a lesson, replay its exact normal verifier and full
        // source compiler. No private declaration is independent evidence.
        if (review.profile == "E05") {
            val permission = NexusSoundApproval.read(p.utf8(text), owner, now)
            val sources = permission.ordered(review.waves.map { NexusSoundApproval.Source(it.reference, it.wave) })
            NexusSoundIntake.inspect(sources, permission.boundaries, permission.heldOut, permission.scopeSha, permission.maximumStorageBytes)
        } else {
            val permission = NexusVoiceApproval.read(p.utf8(text), owner, now)
            NexusVoiceIntake.inspect(review.waves.map { NexusVoiceIntake.Source(it.reference, it.wave) }, permission)
        }
        val sheet = NexusAuthoredLearningOriginals.saveText(c, review.profile, "audio-learning-approval", text, signal)
        val saved = Saved(review.key, review.profile, sheet.uri, owner, review.originals, review.origin, now)
        val keys = keys(prefs, review.profile)
        check(prefs.edit().putString("lesson:${review.key}", raw(saved).toString())
            .putString("index:${review.profile}", (keys + review.key).distinct().takeLast(24).joinToString(",")).commit()) {
            "The lesson was saved privately but its resume pointer could not be retained. No learning started."
        }
        signal.throwIfCanceled()
        return saved
    }
    sealed interface Checked {
        val profile: String
        val job: String
        val binding: String
        val boundaries: String
        val expires: Long
        fun start(signal: CancellationSignal): NexusForegroundIntake
    }
    private class SoundChecked(private val review: NexusSoundForeground.Review) : Checked {
        override val profile = "E05"
        override val job get() = review.pin.job
        override val binding get() = review.pin.binding
        override val boundaries get() = review.permission.boundaries
        override val expires get() = review.permission.end
        override fun start(signal: CancellationSignal) = review.start()
    }
    private class VoiceChecked(private val review: NexusVoiceForeground.Review) : Checked {
        override val profile = "E06"
        override val job get() = review.pin.job
        override val binding get() = review.pin.binding
        override val boundaries get() = review.approval.boundaries
        override val expires get() = review.approval.end
        override fun start(signal: CancellationSignal) = review.start(signal)
    }
    fun inspectSaved(c: Context, saved: Saved, signal: CancellationSignal): Checked {
        // Give a precise expiry explanation only after checking the actual
        // signed private sheet, never from a preference timestamp alone.
        val raw = NexusAuthoredLearningOriginals.read(c, saved.sheet, signal)
        val envelope = JSONObject(raw.toString(Charsets.UTF_8))
        val signed = envelope.getString("signed")
        require(NexusFirstPlan.verify(envelope.getString("ownerSpkiHex"), envelope.getString("signatureDerHex"), signed) == saved.owner)
        val selection = JSONObject(signed)
        require(selection.getString("profile") == saved.profile)
        val now = System.currentTimeMillis()
        if (now >= selection.getLong("expiresAtUtcMs")) throw Expired()
        require(now >= selection.getLong("notBeforeUtcMs")) { "This lesson’s signed permission is not current yet. No learning started." }
        return when (saved.profile) {
            "E05" -> SoundChecked(NexusSoundForeground.inspect(c, saved.sheet, saved.owner, saved.originals, signal))
            "E06" -> VoiceChecked(NexusVoiceForeground.inspect(c, saved.sheet, saved.owner, saved.originals[0], saved.originals[1], signal))
            else -> error("Unknown audio profile")
        }
    }
}
