package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusGameLanguageTest {
    @Test fun selectedExplicitLanguageObjectAndArrayAreRead(){
        val english=JSONObject().put("@type","Language").put("name","English").put("alternateName","en-US")
        val japanese=JSONObject().put("@type","https://schema.org/Language").put("name","Japanese").put("alternateName","ja")
        assertEquals(setOf("en"),NexusGameLanguage.declared(english))
        assertEquals(setOf("en","ja"),NexusGameLanguage.declared(JSONArray().put(english).put(japanese)))
        assertEquals(setOf("en","ja"),NexusGameLanguage.declared("English, Japanese"))
    }
    @Test fun conflictingOrUnrelatedMetadataDoesNotCreateEnglishAuthority(){
        val conflict=JSONObject().put("@type","Language").put("name","English").put("alternateName","ja")
        assertTrue(NexusGameLanguage.declared(conflict).isEmpty())
        assertTrue(NexusGameLanguage.declared(JSONObject().put("@type","Game").put("name","English")).isEmpty())
        assertTrue(NexusGameLanguage.declared("English patch may exist").isEmpty())
        assertTrue(NexusGameLanguage.declared(JSONObject().put("title","English edition")).isEmpty())
    }
}
