package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusInstalledEvidenceAuditTest{
    private fun records(id:String="CH0001a",score:Any=0,chunked:Boolean=false):List<JSONObject>{
        val source="Fusion";val table="fusion_image_profiles"
        fun row(kind:String)=JSONObject().put("kind",kind).put("source",source).put("table",table)
        val key=JSONArray().put(JSONObject().put("type","text").put("value",id))
        val values=JSONObject().put("id",key.getJSONObject(0)).put("rating",JSONObject().put("type",if(score==JSONObject.NULL)"null"else "integer").put("value",score))
        if(chunked)values.put("evidence",JSONObject().put("type","blob").put("chunked",true).put("byteLength",3))
        val rows=mutableListOf(JSONObject().put("kind","owner-manifest").put("schema","nexus-owner-installed-source/1")
                .put("sourceDatabases",JSONArray().put(source)).put("crossDatabaseAtomic",false).put("canonicalAuthorityTransferred",false),
            JSONObject().put("kind","source-schema").put("source",source).put("selectedTables",JSONArray().put(table)).put("missingRequiredTables",JSONArray()),
            row("table").put("rowCount",1),row("row").put("tableOrdinal",0).put("key",key).put("values",values))
        if(chunked)rows.add(row("cell-chunk").put("tableOrdinal",0).put("key",key).put("column","evidence")
            .put("byteOffset",0).put("byteLength",3).put("totalBytes",3).put("type","blob").put("encoding","hex").put("value","123456"))
        rows.add(row("table-end").put("rowCount",1));rows.add(JSONObject().put("kind","source-end").put("source",source).put("tableCount",1).put("missingRequiredCount",0))
        return rows
    }
    private fun run(rows:List<JSONObject>):JSONObject{
        val l=NexusInstalledEvidenceAudit.Ledger();rows.forEach(l::accept);return l.finish()
    }
    @Test fun exactTableRevisionDistinguishesZeroNullAndHistoricalSuffix(){
        val first=run(records())
        assertTrue(NexusInstalledEvidenceAudit.compare(first,run(records())).getBoolean("exactEvidenceMatches"))
        for(changed in listOf(records(id="CH0001"),records(score=JSONObject.NULL))){
            val result=NexusInstalledEvidenceAudit.compare(first,run(changed))
            assertFalse(result.getBoolean("exactEvidenceMatches"));assertEquals(1,result.getJSONArray("changedTables").length())
            assertFalse(result.getBoolean("canonicalActivationAuthorized"))
        }
    }
    @Test fun declaredTablesAndSourcesCannotSilentlyDisappear(){
        val rows=records()
        rows.first().getJSONArray("sourceDatabases").put("ImportedKnowledge")
        assertTrue(runCatching{run(rows)}.isFailure)
        val omitted=records();omitted[1].getJSONArray("selectedTables").put("fusion_tags")
        assertTrue(runCatching{run(omitted)}.isFailure)
        val type=records(chunked=true);type.first{it.getString("kind")=="cell-chunk"}.put("type","text")
        assertTrue(runCatching{run(type)}.isFailure)
    }
    @Test fun incompleteOrReboundCellChunkCannotCompleteCapture(){
        val rows=records(chunked=true)
        assertEquals(1L,run(rows).getJSONArray("tables").getJSONObject(0).getLong("cellChunks"))
        val missing=rows.filter{it.getString("kind")!="cell-chunk"}
        assertTrue(runCatching{run(missing)}.isFailure)
        val changed=records(chunked=true)
        changed.first{it.getString("kind")=="cell-chunk"}.put("byteOffset",1)
        assertTrue(runCatching{run(changed)}.isFailure)
        val bytes=records(chunked=true)
        bytes.first{it.getString("kind")=="cell-chunk"}.put("value","123457")
        assertFalse(NexusInstalledEvidenceAudit.compare(run(rows),run(bytes)).getBoolean("exactEvidenceMatches"))
    }
}
