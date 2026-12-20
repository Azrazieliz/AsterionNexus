package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingReviewLocatorTest {
    private val sources=listOf("language","narrative","continuity","revision").map {
        "content://com.android.externalstorage.documents/document/primary%3A"+it+".txt"
    }
    private val text=listOf("Describe rain.\r\nThe wind moves the clouds.\r\n",
        "Quiet lake.\nClouds.\nClouds and rain.",
        "The sky is grey.\nThe sky is blue.\ncontradicted",
        "its cloudy.\nIt's cloudy.\nThe rain is coming.")
    private val raw=text.map{it.toByteArray(Charsets.UTF_8)}
    private val boundaries="Private study of these four exact examples, not independent review."
    private val maximum=192L shl 20
    private val pin=NexusWritingIntake.inspect(sources,raw,boundaries,maximum)
    private fun saved()=NexusWritingReviewLocator.Saved(pin.job,pin.binding,boundaries,maximum,sources,pin.hashes)

    @Test fun nondefaultReviewedScopeReopensTheSameNativeJobWithoutManualOptions(){
        val defaults=NexusWritingIntake.inspect(sources,raw,
            "Use these four exact examples for private on-phone learning only. This consent does not allow evaluation, sharing or publication.",
            NexusCreatorSpans.LEGACY_BYTES)
        assertNotEquals(pin.job,defaults.job)
        val restored=NexusWritingReviewLocator.decode(saved().bytes())
        assertEquals(pin.job,restored.job)
        assertEquals(192L,restored.maximum/(1L shl 20))
        assertEquals(boundaries,restored.boundaries)
        assertEquals(sources,restored.references)
        assertTrue(restored.sameInputs(sources,boundaries,maximum))
        restored.requirePin(NexusWritingIntake.inspect(restored.references,raw,restored.boundaries,restored.maximum))
    }

    @Test fun retainedReviewNeverAcceptsUpdatedBytesOrASubstitutedDocument(){
        val saved=NexusWritingReviewLocator.decode(saved().bytes())
        val changed=raw.toMutableList().apply {
            this[0]=text[0].replace("wind","rain").toByteArray(Charsets.UTF_8)
        }
        assertThrows(IllegalArgumentException::class.java){
            saved.requirePin(NexusWritingIntake.inspect(sources,changed,boundaries,maximum))
        }
        val aliased=sources.toMutableList().apply{this[0]+="%20copy"}
        assertFalse(saved.sameInputs(aliased,boundaries,maximum))
        assertThrows(IllegalArgumentException::class.java){
            saved.requirePin(NexusWritingIntake.inspect(aliased,raw,boundaries,maximum))
        }
        assertThrows(IllegalArgumentException::class.java){
            saved.requirePin(NexusWritingIntake.inspect(sources,raw,boundaries,maximum*2))
        }
    }

    @Test fun shortcutContainsNoReceiptSourceBytesOrAuthorityAndRejectsExtraState(){
        val bytes=saved().bytes()
        val value=JSONObject(String(bytes,Charsets.UTF_8))
        assertEquals(setOf("schema","locator","hashes"),value.keys().asSequence().toSet())
        assertEquals(setOf("schema","profile","job","binding","references","boundaries","maximum"),
            value.getJSONObject("locator").keys().asSequence().toSet())
        assertFalse(String(bytes,Charsets.UTF_8).contains(text[1]))
        value.put("authority",JSONObject().put("learningAllowed",true))
        assertThrows(IllegalArgumentException::class.java){
            NexusWritingReviewLocator.decode(NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(value)))
        }
    }
}
