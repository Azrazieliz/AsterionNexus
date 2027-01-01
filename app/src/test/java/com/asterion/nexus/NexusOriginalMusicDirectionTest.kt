package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalMusicDirectionTest {
    private val source="Musical identity: Fictional Quiet Horizon\nIdentity character: chamber textures unfolding toward bright contrast\nTempo BPM: 87\nBeats per bar: 7\nBars: 19\nPart: sustained register\nPart: shifting rhythmic detail"
    @Test fun exactAuthorControlsNotGuessedDefaults(){
        val plan=checkNotNull(NexusOriginalMusicDirection.parse(source))
        assertEquals(87,plan.bpm);assertEquals(7,plan.beats);assertEquals(19,plan.bars)
        assertEquals(listOf("sustained register","shifting rhythmic detail"),plan.roles)
        assertNull(NexusOriginalMusicDirection.parse(source.replace("Tempo BPM: 87","Maybe 87 BPM")))
        assertNull(NexusOriginalMusicDirection.parse(source+"\nTempo BPM: 115"))
        // A genuine authored clock is not restricted to the former 1–16/30–300 conventions.
        assertEquals(17,checkNotNull(NexusOriginalMusicDirection.parse(source.replace("Beats per bar: 7","Beats per bar: 17"))).beats)
        assertEquals(320,checkNotNull(NexusOriginalMusicDirection.parse(source.replace("Tempo BPM: 87","Tempo BPM: 320"))).bpm)
        assertEquals(24,checkNotNull(NexusOriginalMusicDirection.parse(source.replace("Tempo BPM: 87","Tempo BPM: 24"))).bpm)
        assertNull(NexusOriginalMusicDirection.parse(source.replace("Beats per bar: 7","Beats per bar: 0")))
        assertNull(NexusOriginalMusicDirection.parse(source.replace("Tempo BPM: 87","Tempo BPM: 0")))
        assertNull(NexusOriginalMusicDirection.parse(source.replace("Part: shifting rhythmic detail","Part: SUSTAINED register")))
    }
    private fun rows(a:Double,b:Double)=JSONArray(listOf(a,b).mapIndexed{i,x->JSONObject().put("section",i)
        .put("occupiedEnergy",x).put("evidenceDigest",("$i".repeat(64))).put("bandOccupancy",JSONArray(listOf(.2,.3,.5)))})
    @Test fun priorEvidenceOnlyAggregateEnergyAndSameAuthoredDefinition(){
        val definition=NexusOriginalMusicDirection.definition("one","origin",source,checkNotNull(NexusOriginalMusicDirection.parse(source)))
        val observed=NexusOriginalMusicDirection.observe(rows(.01,.04),longArrayOf(100,300),"a".repeat(64),"b".repeat(64))
        val context=NexusOriginalMusicDirection.context(definition,observed)
        assertEquals(definition.getString("id"),context.getJSONObject("definition").getString("id"))
        assertEquals(.5,observed.getDouble("relativeContrast"),1e-12)
        assertEquals(kotlin.math.sqrt(.03),observed.getDouble("roleEnergyRms"),1e-12)
        assertFalse(observed.has("sections"));assertFalse(observed.getBoolean("orderedAudioRetained"))
        assertFalse(observed.getBoolean("independentIdentityAccepted"))
        val direction=NexusOriginalMusicDirection.guidance(context)
        assertTrue(direction.contains("low/middle/high relative band energy 0.20/0.30/0.50"))
        assertTrue(direction.contains("develop fresh independent music"));assertFalse(direction.contains("Tempo BPM:"))
        assertNotEquals(definition.getString("id"),NexusOriginalMusicDirection.definition("other","origin",source,checkNotNull(NexusOriginalMusicDirection.parse(source))).getString("id"))
    }
    @Test fun identityContextRejectsTamperAndUnexpectedMediaFields(){
        val observed=NexusOriginalMusicDirection.observe(rows(.02,.02),longArrayOf(100,200),"a".repeat(64),"b".repeat(64))
        assertTrue(runCatching{NexusOriginalMusicDirection.validateObservation(JSONObject(observed.toString()).put("frames",201))}.isFailure)
        val body=JSONObject(observed.toString()).apply{remove("digest");put("waveform",JSONArray(listOf(0,1)))}
        body.put("digest",NexusCorpusProtocol.digest(body))
        assertTrue(runCatching{NexusOriginalMusicDirection.validateObservation(body)}.isFailure)
        val definition=NexusOriginalMusicDirection.definition("one","origin",source,checkNotNull(NexusOriginalMusicDirection.parse(source)))
        assertTrue(runCatching{NexusOriginalMusicDirection.context(definition.put("character","a changed unauthorized character"))}.isFailure)
    }
}
