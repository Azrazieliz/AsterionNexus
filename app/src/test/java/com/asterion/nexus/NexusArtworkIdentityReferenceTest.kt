package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.RandomAccessFile

class NexusArtworkIdentityReferenceTest {
    @Test fun exactSelectedReferencesAndAuthoredCropDoNotMixOverlappingSubjects(){
        val pin=JSONObject().put("profile","K01").put("namespace","asterion:K01/A").put("revision","aa".repeat(32)).put("sha256","bb".repeat(32)).put("manifestChunk","cc".repeat(32))
        val first="01".repeat(32);val second="02".repeat(32)
        val originals=JSONArray().put(JSONObject().put("sha256",first).put("canonicalResourceSha256",first).put("rgba","ff0000ff".repeat(32*32)))
            .put(JSONObject().put("sha256",second).put("rgba","0000ffff".repeat(32*32)))
            .put(JSONObject().put("sha256","03".repeat(32)).put("rgba","0000ffff".repeat(32*32)))
        val source=checkNotNull(NexusArtworkIdentityReference.source("A",pin,JSONObject().put("schema","asterion.character-regions/1").put("originals",originals)))
        assertEquals(2,source.getJSONArray("views").length())
        assertFalse(NexusArtworkIdentityReference.manifest(JSONArray().put(source)).getJSONObject(0).getJSONArray("views").getJSONObject(0).has("rgba"))
        val construction=JSONObject("""{"characters":[{"id":"A"},{"id":"B"}],"scene":{"subjects":[{"characterIdentity":"A","bounds":[0,0,0.75,1]},{"characterIdentity":"B","bounds":[0.25,0,1,1]}],"artworkObservation":{"subject":"A","bounds":[0.1,0.1,0.2,0.2]}}}""")
        val subjects=checkNotNull(NexusArtworkIdentityReference.subjects(construction));assertEquals(2,subjects.size)
        val file=File.createTempFile("k01-parent",".rgba");try{
            file.writeBytes(ByteArray(8*2*4){255.toByte()})
            val parent=RandomAccessFile(file,"r").use{NexusArtworkIdentityReference.parent(it,8,2,subjects[0],subjects,4,"ab".repeat(32)) {}}
            val rgba=checkNotNull(parent).getString("rgba");assertTrue(rgba.contains("00000000"));assertTrue(rgba.contains("ffffffff"))
            val ambiguous=JSONObject(construction.toString());ambiguous.getJSONObject("scene").getJSONArray("subjects").put(JSONObject("""{"characterIdentity":"A","bounds":[0,0,0.5,0.5]}"""));assertNull(NexusArtworkIdentityReference.subjects(ambiguous))
        }finally{file.delete()}
    }
}
