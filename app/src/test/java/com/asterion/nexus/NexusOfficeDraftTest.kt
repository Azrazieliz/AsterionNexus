package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class NexusOfficeDraftTest{
    @get:Rule val folder=TemporaryFolder()
    private val source="content://fixture/doc"
    private val sha="a".repeat(64)
    @Test fun exactDraftAndPreparedBytesSurviveFailedRegistration(){
        val root=folder.newFolder()
        val draft=JSONObject().put("field","unfinished").put("raw","12e-")
        val first=NexusOfficeDraft.open(root,source,sha,"xlsx")
        first.session.retain(draft)
        val competing=NexusOfficeDraft.open(root,source,sha,"xlsx")
        val bytes="exact generated copy".toByteArray()
        assertTrue(runCatching{first.session.publish(draft,{bytes}){throw IllegalStateException("interrupted registration")}}.isFailure)
        assertTrue(runCatching{competing.session.retain(JSONObject().put("field","different"))}.isFailure)
        val recovered=NexusOfficeDraft.open(root,source,sha,"xlsx")
        assertTrue(recovered.prepared)
        assertEquals("12e-",recovered.snapshot!!.getString("raw"))
        val result=recovered.session.publish(recovered.snapshot!!,{error("must not regenerate")}){copy->
            assertArrayEquals(bytes,copy.file.readBytes())
            assertEquals(NexusOfficeDraft.hash(bytes),copy.sha)
            copy.sha
        }
        assertEquals(NexusOfficeDraft.hash(bytes),result)
        assertNull(NexusOfficeDraft.open(root,source,sha,"xlsx").snapshot)
    }
    @Test fun draftScopeAndExplicitDiscard(){
        val root=folder.newFolder()
        val original=NexusOfficeDraft.open(root,source,sha,"docx")
        original.session.retain(JSONObject().put("text","owner change"))
        assertNull(NexusOfficeDraft.open(root,source,"b".repeat(64),"docx").snapshot)
        assertNull(NexusOfficeDraft.open(root,source+"/other",sha,"docx").snapshot)
        assertNull(NexusOfficeDraft.open(root,source,sha,"csv").snapshot)
        original.session.discard()
        assertNull(NexusOfficeDraft.open(root,source,sha,"docx").snapshot)
    }
}
