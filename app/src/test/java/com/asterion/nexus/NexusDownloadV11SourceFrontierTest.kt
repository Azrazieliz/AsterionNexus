package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Source
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11SourceFrontierTest {
    private val base="https://publisher.example.org/"
    private val a=base+"a"
    private val b=base+"b"
    private fun source(vararg sections:String)=Source("site",base,"Publisher","Books",metadata=JSONObject()
        .put("entryUrl",sections.first()).put("entryUrls",JSONArray(sections.toList())).toString())
    private fun proof(s:Source)=JSONObject().put("schema","nexus-web-sections/1")
        .put("binding",NexusDownloadV11SourceFrontier.historyBinding(s)).put("sections",JSONObject()
            .put(a,JSONObject().put("cursor",JSONObject.NULL).put("complete",true))).toString()

    @Test fun oldQueuedSourceCannotStartAfterRosterChange(){
        val captured=source(a)
        val current=source(a,b)
        assertFalse(NexusDownloadV11SourceFrontier.current(captured,current))
        assertTrue(NexusDownloadV11SourceFrontier.current(current,current.copy(title="Renamed")))
        assertFalse(NexusDownloadV11SourceFrontier.current(current,current.copy(enabled=false)))
    }

    @Test fun exactSectionAppendRetainsOnlyExistingProofs(){
        val old=source(a);val updated=source(a,b);val retained=proof(old)
        assertEquals(retained,NexusDownloadV11SourceFrontier.retainedHistory(old,updated,retained,true))
        assertTrue(JSONObject(retained).getJSONObject("sections").getJSONObject(a).getBoolean("complete"))
        assertFalse(JSONObject(retained).getJSONObject("sections").has(b))
        assertNull(NexusDownloadV11SourceFrontier.retainedHistory(old,updated,null,true))
        assertNull(NexusDownloadV11SourceFrontier.retainedHistory(old,updated.copy(method="different"),retained,true))
        assertNull(NexusDownloadV11SourceFrontier.retainedHistory(old,source(b,a),retained,true))
        assertNull(NexusDownloadV11SourceFrontier.retainedHistory(old,updated,
            JSONObject(retained).put("binding","other source").toString(),true))
    }

    @Test fun preservePartialSingleSectionButNeverInventTerminalEvidence(){
        val partial=JSONObject().put("binding","existing bound inner continuation").put("next",a+"?page=20").toString()
        assertEquals(partial,NexusDownloadV11SourceFrontier.retainedHistory(source(a),source(a,b),partial,false))
        assertNull(NexusDownloadV11SourceFrontier.retainedHistory(source(a),source(a,b),partial,true))
        assertNull(NexusDownloadV11SourceFrontier.retainedHistory(source(a,b),source(a,b,base+"c"),partial,false))
        val changed=source(a,b).copy(metadata=JSONObject(source(a,b).metadata).put("catalogue",JSONObject().put("historyUrl",base+"other")).toString())
        assertNull(NexusDownloadV11SourceFrontier.retainedHistory(source(a),changed,proof(source(a)),true))
    }
}
