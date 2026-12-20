package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSoundWorkIdentityTest {
    private val id=NexusSoundWorkIdentity
    private val p=NexusCorpusProtocol
    private val small=1L shl 20
    private val large=16L shl 20
    private fun intent()=JSONObject().put("schema","nexus.sound-arrangement/3")
        .put("revision","a".repeat(64)).put("executable","b".repeat(64)).put("brief","Muted clarinet.")
        .put("choices",JSONArray(listOf("Opening","Theme"))).put("seed","c".repeat(64)).put("rules",JSONArray())
        .put("bars",2).put("beats",4).put("bpm",120)

    @Test fun changingAllowanceDoesNotStartANewAcousticWork(){
        val plan=intent().put("plan",JSONArray(listOf("Opening","Theme"))).put("frames",192000)
        val a=id.candidates(plan,small)
        val z=id.candidates(plan,large)
        assertEquals(a.stable,z.stable)
        assertNotEquals(a.legacyMetered,z.legacyMetered)
        assertEquals(id.candidates(plan,id.DEFAULT_MAX_WAVE).legacyMetered,a.stable)
        assertEquals(a.stable,id.select(a,false){false}.work)
        assertEquals(a.stable,id.select(z,false){it==a.stable}.work)
        assertNotEquals(id.lookup(intent(),"Project",false),id.lookup(intent(),"Other project",false))
        assertNotEquals(id.lookup(intent(),"Project",true),id.lookup(intent(),"Project",false))
        assertNotEquals(id.lookup(intent(),"Project",false),id.lookup(intent().put("seed","d".repeat(64)),"Project",false))
        assertNotEquals(id.legacyLookup(intent(),"Project",false,small),id.legacyLookup(intent(),"Project",false,large))
        // Match the exact previously published locator formula.
        val former=p.digest(JSONObject().put("inputs",intent()).put("project","Project")
            .put("search",false).put("maximumWaveBytes",small))
        assertEquals(former,id.legacyLookup(intent(),"Project",false,small))
    }

    @Test fun existingExactLegacyWindowsKeepTheirOriginalNativeSeedPolicy(){
        val plan=intent().put("plan",JSONArray(listOf("Opening","Theme"))).put("frames",192000)
        val keys=id.candidates(plan,small)
        assertEquals(NexusSoundWorkIdentity.Journal(keys.legacySeed,true),id.select(keys,true){it==keys.legacySeed})
        assertEquals(NexusSoundWorkIdentity.Journal(keys.legacyMetered,false),id.select(keys,false){it==keys.legacyMetered})
        assertEquals(NexusSoundWorkIdentity.Journal(keys.stable,false),id.select(keys,false){it==keys.legacySeed})
        assertEquals(NexusSoundWorkIdentity.Journal(keys.stable,false),id.select(keys,true){true})
    }

    @Test fun exactRetainedNativeWavStillNeedsTheCurrentBudgetAndOriginalInputs(){
        val request=intent()
        val sealed=p.copy(request).put("maximumWaveBytes",large).put("audioWork","d".repeat(64))
        id.checkPublication(request,sealed,800_000L,small)
        assertEquals(large,sealed.getLong("maximumWaveBytes"))
        assertThrows(IllegalArgumentException::class.java){id.checkPublication(request,sealed,small+1,small)}
        assertThrows(IllegalArgumentException::class.java){
            id.checkPublication(request,p.copy(sealed).put("brief","Wrong brief"),800_000L,small)
        }
        assertThrows(IllegalArgumentException::class.java){
            id.checkPublication(request,p.copy(sealed).put("nativeSoundRetake",JSONObject()),800_000L,small)
        }
    }
}
