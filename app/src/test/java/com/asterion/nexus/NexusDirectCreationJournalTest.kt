package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDirectCreationJournalTest {
    @Test fun exactInputAndEditionDetermineTheRetainedCreation() {
        val p=NexusCorpusProtocol
        val producer=NexusPrivateReviewSource.Binding("integrated","a".repeat(64),
            "11111111-1111-4111-8111-111111111111","E09","b".repeat(64),"a".repeat(64),100)
        val objective=JSONObject().put("sourceSha256","c".repeat(64)).put("name","Fixture").put("mime","text/plain")
        fun key(pin:NexusPrivateReviewSource.Binding=producer,profile:String="K02",project:String="",source:JSONObject=objective)=
            p.digest(NexusDirectCreationJournal.identity(pin,profile,project,source))
        assertEquals(key(),key(source=JSONObject(objective.toString())))
        assertNotEquals(key(),key(pin=producer.copy(revision="d".repeat(64))))
        assertNotEquals(key(),key(profile="K03"))
        assertNotEquals(key(),key(project="other"))
        assertNotEquals(key(),key(source=JSONObject(objective.toString()).put("sourceSha256","e".repeat(64))))
    }
}
