package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalIdentityNamingTest {
    @Test fun unnamedLocatorNeverActsAsCanonicalName(){
        val key="a".repeat(64)
        val privateLabel="Unnamed original private locator"
        val proof=JSONObject().put("unnamedOriginal",true).put("identityKey",key).put("identity",privateLabel)
        val row=JSONObject().put("originalProjectIdentity",proof)
        val local="original-project:$key"
        fun identity(name:String,canonical:String=local)=JSONObject().put("name",name).put("canonicalForm",canonical)
        assertFalse(NexusK01IdentificationIntake.nameReady(row,identity(privateLabel)))
        assertFalse(NexusK01IdentificationIntake.nameReady(row,identity("")))
        assertFalse(NexusK01IdentificationIntake.nameReady(row,identity("Élan","wrong identity")))
        assertTrue(NexusK01IdentificationIntake.nameReady(row,identity("Élan")))
        assertTrue(NexusK01IdentificationIntake.nameReady(JSONObject(),identity("ordinary")))
    }
    @Test fun authoredScoresPreserveNeutralAndOnlyDeclaredRanges(){
        val controls=listOf(NexusThemeCreation.ScoreControl("repose","Repose",-8.0,12.0),
            NexusThemeCreation.ScoreControl("scale","Scale",null,null))
        val values=NexusThemeCreation.scoreValues(mapOf("repose" to "0","scale" to "250"),controls)
        assertEquals(0.0,values.getDouble("repose"),0.0)
        assertEquals(250.0,values.getDouble("scale"),0.0)
        assertFalse(NexusThemeCreation.scoreValues(mapOf("repose" to "X"),controls).has("repose"))
        assertThrows(IllegalArgumentException::class.java){NexusThemeCreation.scoreValues(mapOf("B" to "0"),controls)}
        assertThrows(IllegalArgumentException::class.java){NexusThemeCreation.scoreValues(mapOf("repose" to "13"),controls)}
    }
}
