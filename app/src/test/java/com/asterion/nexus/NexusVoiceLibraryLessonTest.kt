package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Cryptographic metadata fixtures, never recording files or claimed vocal
 * consent. The fixture cannot be used to train because it has no originals. */
class NexusVoiceLibraryLessonTest {
    private val p=NexusCorpusProtocol
    private val now=1000L
    private val speech="a".repeat(64);private val singing="b".repeat(64)
    private fun canonical(j:JSONObject)=Json.parseToJsonElement(j.toString()).toString()
    private fun row(sha:String)=JSONObject().put("sha256",sha).put("source","c".repeat(64)).put("identity","d".repeat(64))
        .put("work","e".repeat(64)).put("rightsReceipt","f".repeat(64)).put("lineage",JSONArray())
    private fun fixture():Pair<String,ByteArray>{
        val pair=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val owner=p.hex(MessageDigest.getInstance("SHA-256").digest(pair.public.encoded))
        val selection=JSONArray(listOf("speech" to speech,"singing" to singing).map{(role,sha)->row(sha).put("role",role)
            .put("performerConsentReceipt","1".repeat(64)).put("voiceIdentityLearningAllowed",true)})
        val pronunciation=JSONObject().put("units",JSONArray()).put("language","en")
        val score=JSONObject().put("kind","singing").put("notes",JSONArray())
        val annotations=JSONArray(NexusVoiceIntake.roles.filterNot{it=="waveform-codec"}.map{role->
            val doc=when(role){
                "phonology"->JSONObject().put("captured_context",JSONObject().put("transcript","x")).put("value",pronunciation)
                "singing-score"->JSONObject().put("captured_context",JSONObject().put("transcript","x").put("pronunciation",pronunciation)).put("value",score)
                "singing-alignment"->JSONObject().put("captured_context",JSONObject().put("transcript","x").put("pronunciation",pronunciation).put("score",score)).put("value",JSONObject())
                else->JSONObject().put("component",role)
            }
            val raw=canonical(doc);row(p.digest(raw)).put("component",role).put("waveSha256",if(role in setOf("speech-transcription","acoustic-alignment"))speech else singing).put("originalUtf8",raw)
        })
        val body=JSONObject().put("schema","nexus.initial-voice-selection/1").put("profile","E06").put("ownerSpkiPin",owner)
            .put("scope","unsealed-private-voice-construction-and-study-retention").put("template",NexusVoiceIntake.library.sha)
            .put("selection",selection).put("observations",annotations).put("heldOut",JSONArray())
            .put("phone_inventory",JSONArray(listOf(JSONObject().put("id",1).put("language","en").put("symbol","x").put("features",JSONObject().put("observed",true)))))
            .put("acoustic_hop_samples",1).put("notBeforeUtcMs",now-10).put("expiresAtUtcMs",now+10)
            .put("boundaries","Metadata test only").put("steps",16).put("checkpoint",4).put("maximumStorageBytes",64L*1024*1024)
        val signed=canonical(body)
        val signature=Signature.getInstance("SHA256withECDSA").run{initSign(pair.private);update(signed.toByteArray());p.hex(sign())}
        return owner to canonical(JSONObject().put("schema","nexus.initial-voice-approval/1").put("signed",signed)
            .put("ownerSpkiHex",p.hex(pair.public.encoded)).put("signatureDerHex",signature)).toByteArray()
    }
    @Test fun discoverOnlyCurrentlyApprovedKnownOwner(){
        val (owner,bytes)=fixture()
        val valid=checkNotNull(NexusVoiceLibraryLessons.candidate(bytes,owner,now))
        assertEquals(speech,valid.speech);assertEquals(singing,valid.singing)
        assertNull(NexusVoiceLibraryLessons.candidate(bytes,"9".repeat(64),now))
        assertNull(NexusVoiceLibraryLessons.candidate(bytes,owner,now+11))
        val modified=bytes.toString(Charsets.UTF_8).replace("Metadata test only","Changed source claim").toByteArray()
        assertNull(NexusVoiceLibraryLessons.candidate(modified,owner,now))
        assertNull(NexusVoiceLibraryLessons.candidate("{\"schema\":\"unrelated\"}".toByteArray(),owner,now))
    }
}
