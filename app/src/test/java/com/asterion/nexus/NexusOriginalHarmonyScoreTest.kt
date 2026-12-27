package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class NexusOriginalHarmonyScoreTest {
    @Test fun exactOriginalNoteAcrossPhonesRetainsOneHarmonyPitchAndRelativeExpression(){
        val entry=JSONObject("""{"originalScore":{"notes":[{"id":"a","frequency_hz":220.0,"dynamics":0.7,"effort":0.4,"register":"belt"},{"id":"b","frequency_hz":260.0,"dynamics":0.2,"effort":0.6,"register":"head"}]},"alignment":{"segments":[{"note_id":"a"},{"note_id":"a"},{"note_id":"b"}]},"notes":[{"frequency_hz":220.0,"samples":10},{"frequency_hz":220.0,"samples":20},{"frequency_hz":260.0,"samples":30}]}""")
        val control=JSONObject().put("notes",entry.getJSONArray("notes")).put("originalSingingSource",JSONObject())
        val source=NexusOriginalSingingPlan.Plan(listOf(control),listOf(entry),"a".repeat(64),listOf("abstract"),listOf(null),listOf(true))
        val harmony=NexusOriginalSingingPlan.harmony(source,NexusOriginalHarmony.POLICY){}
        val notes=harmony.rows.single().getJSONArray("notes")
        assertEquals(notes.getJSONObject(0).getDouble("frequency_hz"),notes.getJSONObject(1).getDouble("frequency_hz"),0.0)
        assertEquals(10L,notes.getJSONObject(0).getLong("samples"))
        assertEquals(20L,notes.getJSONObject(1).getLong("samples"))
        val authored=harmony.rows.single().getJSONObject("originalSingingSource").getJSONObject("plan").getJSONObject("originalScore").getJSONArray("notes")
        assertEquals(authored.getJSONObject(0).getDouble("frequency_hz"),notes.getJSONObject(0).getDouble("frequency_hz"),0.0)
        assertEquals(0.7,authored.getJSONObject(0).getDouble("dynamics"),0.0)
        assertEquals(0.4,authored.getJSONObject(0).getDouble("effort"),0.0)
        assertEquals("generic",authored.getJSONObject(0).getString("register"))
        assertEquals(220.0,entry.getJSONObject("originalScore").getJSONArray("notes").getJSONObject(0).getDouble("frequency_hz"),0.0)
    }
}
