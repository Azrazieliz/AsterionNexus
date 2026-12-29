package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONObject

/**
 * Separately pinned P-256 owner approval of two recordings, both performer
 * permissions and eight original observations. Only hashes of protected
 * material are admitted. A signature is not a first-edition grant.
 */
internal class NexusVoiceApproval private constructor(
    val scopeSha: String, val sheetSha: String, val boundaries: String,
    val start: Long, val end: Long, val speech: String, val singing: String,
    val inventory: String, val phones: Set<Int>, val hop: Int, val observations: Map<String, String>,
    val maximumStorageBytes: Long,val topology:NexusVoiceIntake.Topology,val courseSteps:Int,val checkpointSteps:Int,val spokenPitchSupervision:Boolean?
) {
    fun current(now: Long) = now >= start && now < end

    companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
        private val p = NexusCorpusProtocol
        private val evidence = setOf("sha256", "source", "identity", "work", "lineage", "rightsReceipt")
        private fun JSONObject.exact(names: Set<String>) = require(keys().asSequence().toSet() == names)
        private fun digest(value: String) = value.also { require(p.sha.matches(it) && it.any { c -> c != '0' }) }
        private fun JSONObject.pin(key: String) = digest(get(key) as String)

        private fun document(text: String): JSONObject {
            var depth = 0
            var quoted = false
            var escaped = false
            for (c in text) when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '[' || c == '{' -> require(++depth <= 16)
                c == ']' || c == '}' -> require(--depth >= 0)
            }
            require(!quoted && depth == 0 && Json.parseToJsonElement(text).toString() == text)
            return JSONObject(text)
        }

        fun read(bytes: ByteArray, independentOwnerPin: String, now: Long): NexusVoiceApproval {
            require(bytes.size in 1..MAX_BYTES)
            val text = bytes.toString(Charsets.UTF_8)
            require(p.utf8(text).contentEquals(bytes))
            val envelope = document(text)
            envelope.exact(setOf("schema", "signed", "ownerSpkiHex", "signatureDerHex"))
            require(envelope.get("schema") == "nexus.initial-voice-approval/1")
            val key = envelope.get("ownerSpkiHex") as String
            val signed = envelope.get("signed") as String
            val signature = envelope.get("signatureDerHex") as String
            require(key.length == 182 && key.startsWith("3059301306072a8648ce3d020106082a8648ce3d03010703420004"))
            require(signature.length in 16..144 && NexusFirstPlan.verify(key, signature, signed) == digest(independentOwnerPin))
            val q = document(signed)
            q.exact(setOf("schema", "profile", "ownerSpkiPin", "scope", "template", "selection", "observations",
                "heldOut", "phone_inventory", "acoustic_hop_samples", "notBeforeUtcMs", "expiresAtUtcMs",
                "boundaries", "steps", "checkpoint", "maximumStorageBytes"))
            require(q.get("schema") == "nexus.initial-voice-selection/1" && q.get("profile") == "E06" &&
                q.get("scope") == "unsealed-private-voice-construction-and-study-retention" &&
                q.pin("ownerSpkiPin") == independentOwnerPin)
            val topology=NexusVoiceIntake.topology(q.pin("template"))
            if(topology==NexusVoiceIntake.legacy)require(bytes.size<=192*1024)
            val mixedCodec=topology in NexusVoiceIntake.mixedCodecTiers
            val steps=p.integer(q,"steps",if(mixedCodec)1 else 16,if(mixedCodec)1048576 else 16).toInt()
            val checkpoint=p.integer(q,"checkpoint",if(mixedCodec)1 else 4,if(mixedCodec)8 else 4).toInt()
            val maximum = NexusCreatorSpans.scopeMaximum(q)
            NexusVoiceIntake.capacity(topology)?.let{
                require(maximum>=it.checkpointBytes){"The explicitly selected Voice topology needs its actual checkpoint storage grant. Use a larger grant or independently select another edition; no automatic reduction."}
            }
            val start = p.integer(q, "notBeforeUtcMs", 1, 9007199254740991L)
            val end = p.integer(q, "expiresAtUtcMs", 1, 9007199254740991L)
            require(now >= start && now < end)
            val limits = q.get("boundaries") as String
            require(limits.isNotBlank() && p.utf8(limits).size <= 2048 &&
                limits.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
            val train = mutableSetOf<String>()
            val excluded = mutableSetOf<String>()
            fun roots(row: JSONObject, into: MutableSet<String>): String {
                val sha = row.pin("sha256")
                val parents = row.getJSONArray("lineage")
                require(parents.length() <= 32)
                val lineage = (0 until parents.length()).map { digest(parents.get(it) as String) }
                require(sha !in lineage && lineage.distinct().size == lineage.size)
                into.addAll(lineage)
                into.addAll(listOf(sha, row.pin("source"), row.pin("identity"), row.pin("work")))
                row.pin("rightsReceipt")
                return sha
            }
            val recordings = q.getJSONArray("selection")
            require(recordings.length() == 2)
            fun recording(i: Int, role: String): String {
                val row = recordings.getJSONObject(i)
                row.exact(evidence + setOf("role", "performerConsentReceipt", "voiceIdentityLearningAllowed"))
                require(row.get("role") == role && row.get("voiceIdentityLearningAllowed") == true)
                row.pin("performerConsentReceipt")
                return roots(row, train)
            }
            val speech = recording(0, "speech")
            val singing = recording(1, "singing")
            require(speech != singing)
            val observations = q.getJSONArray("observations")
            val roles = NexusVoiceIntake.roles.filterNot { it == "waveform-codec" }
            val spokenFlow=mixedCodec&&observations.length() in (roles.size+1)..(roles.size+2)
            val spokenPerformance=spokenFlow&&observations.length()==roles.size+2
            require(observations.length() == roles.size||spokenFlow)
            if(mixedCodec){
                val minimum=NexusVoiceIntake.minimumMixedCourse(checkpoint,spokenFlow,spokenPerformance)
                require(steps>=minimum){"The exact spoken/song codec and flow curriculum needs at least $minimum steps at this checkpoint interval."}
            }
            val labels = linkedMapOf<String, String>()
            var spokenPitchSupervision:Boolean?=null
            for ((i, role) in (roles+(if(spokenFlow)listOf("speech-waveform-flow")else emptyList())+(if(spokenPerformance)listOf("speech-performance")else emptyList())).withIndex()) {
                val row = observations.getJSONObject(i)
                val optionalPitch=role=="speech-performance"&&row.has("observePitch")
                val ensemble=role=="singing-score"&&row.has("ensembleContextSource")
                row.exact(evidence + setOf("component", "waveSha256", "originalUtf8")+
                    (if(optionalPitch)setOf("observePitch")else emptySet())+
                    (if(ensemble)setOf("ensembleContextSource")else emptySet()))
                if(optionalPitch)spokenPitchSupervision=row.get("observePitch") as Boolean
                val wave = if (role == "speech-transcription" || role == "acoustic-alignment" || role=="speech-waveform-flow" || role=="speech-performance") speech else singing
                require(row.get("component") == role && row.get("waveSha256") == wave)
                val original = row.get("originalUtf8") as String
                require(p.utf8(original).size in 1..topology.maximumObservationBytes && p.digest(original) == roots(row, train))
                val observed=document(original)
                // A joint lesson is admissible only as an explicit signed
                // owner-authorized, separately sourced original peer context.
                // Neither automatically generated candidates nor target
                // projection may substitute for this authored teaching input.
                if(role=="singing-score"){
                    val peer=observed.getJSONObject("captured_context").optJSONObject("ensembleContext")
                    require((peer!=null)==ensemble)
                    if(peer!=null){
                        val proof=row.getJSONObject("ensembleContextSource")
                        proof.exact(evidence+setOf("originalScoreLearningAllowed"))
                        require(proof.get("originalScoreLearningAllowed")==true&&proof.pin("sha256")==p.digest(peer)&&
                            proof.pin("source")!=row.pin("source")&&proof.pin("sha256")!=row.pin("sha256")&&
                            proof.pin("sha256")!=singing&&proof.pin("sha256")!=speech)
                        roots(proof,train)
                    }
                }
                labels[role] = original
            }
            // One coherent approved sung example, never splice a different
            // score, pronunciation or transcript into its timing supervision.
            val speechPlan = JSONObject(labels.getValue("phonology"))
            val score = JSONObject(labels.getValue("singing-score"))
            val alignment = JSONObject(labels.getValue("singing-alignment")).getJSONObject("captured_context")
            val transcript = speechPlan.getJSONObject("captured_context").get("transcript") as String
            require(transcript.isNotBlank() && score.getJSONObject("captured_context").get("transcript") == transcript &&
                alignment.get("transcript") == transcript && score.getJSONObject("value").get("kind") == "singing")
            val pronunciation = speechPlan.getJSONObject("value")
            require(p.same(pronunciation, score.getJSONObject("captured_context").getJSONObject("pronunciation")) &&
                p.same(pronunciation, alignment.getJSONObject("pronunciation")) &&
                p.same(score.getJSONObject("value"), alignment.getJSONObject("score")))
            val held = q.getJSONArray("heldOut")
            require(held.length() <= 128)
            val protected = (0 until held.length()).map {
                val row = held.getJSONObject(it)
                row.exact(evidence)
                roots(row, excluded)
            }
            require(protected.distinct().size == protected.size && train.none { it in excluded })
            val hop = p.integer(q, "acoustic_hop_samples", 1, topology.frames.toLong()).toInt()
            val inventory = q.getJSONArray("phone_inventory")
            require(inventory.length() in 1..263 && p.utf8(inventory.toString()).size <= 32768)
            val phones = (0 until inventory.length()).map {
                val phone = inventory.getJSONObject(it)
                phone.exact(setOf("id", "language", "symbol", "features"))
                require((phone.get("language") as String).isNotBlank() && (phone.get("symbol") as String).isNotBlank() &&
                    ((phone.optJSONObject("features")?.length() ?: 0) > 0 ||
                        (phone.optJSONArray("features")?.length() ?: 0) > 0))
                p.integer(phone, "id", 1, 263).toInt()
            }.toSet()
            require(phones.size == inventory.length())
            return NexusVoiceApproval(p.digest(signed), p.digest(text), limits, start, end, speech, singing,
                inventory.toString(), phones, hop, labels.toMap(), maximum,topology,steps,checkpoint,spokenPitchSupervision)
        }
    }
}
