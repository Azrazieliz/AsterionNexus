package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class NexusInstalledFieldComparisonTest{
    @get:Rule val folder=TemporaryFolder()
    private fun join()=NexusMigrationJoin(folder.newFolder(),16L*1024*1024,{})
    private fun cell(value:Any)=JSONObject().put("type",if(value==JSONObject.NULL)"null" else "text").put("value",value)
    private fun row(source:String,table:String,id:String,name:String,parent:Any)=JSONObject()
        .put("kind","row").put("source",source).put("table",table).put("tableOrdinal",0)
        .put("key",JSONArray().put(cell(id))).put("values",JSONObject().put("tag_id",cell(id))
            .put("canonical_name",cell(name)).put("category",cell("test")).put("parent_tag_id",cell(parent)))
    private fun table(source:String,table:String)=JSONObject().put("kind","table").put("source",source).put("table",table)
    @Test fun typedDisagreementDoesNotChooseAuthority(){
        val audit=NexusInstalledFieldComparison(join())
        audit.accept(table("Fusion","fusion_tags"));audit.accept(table("ImportedKnowledge","knowledge_tags"))
        audit.accept(row("Fusion","fusion_tags","XX0001a","A",JSONObject.NULL))
        audit.accept(row("ImportedKnowledge","knowledge_tags","XX0001a","B",""))
        audit.accept(row("Fusion","fusion_tags","XX0001","A",JSONObject.NULL))
        val rows=JSONArray();val summary=audit.finish{rows.put(it)}
        assertEquals(1L,summary.getLong("paired"));assertEquals(2L,summary.getLong("fieldConflicts"))
        assertEquals(1L,summary.getLong("unpaired"));assertFalse(summary.getBoolean("authoritySelected"))
        val conflict=(0 until rows.length()).map{rows.getJSONObject(it)}.first{it.getString("status")=="typed-field-discrepancy"}
        assertEquals("XX0001a",conflict.getJSONArray("identity").getString(0))
        assertEquals(2,conflict.getJSONArray("differingFields").length())
    }
    @Test fun missingCounterpartIsNotProvenAbsentAndChunkIsUnresolved(){
        val audit=NexusInstalledFieldComparison(join())
        audit.accept(table("Fusion","fusion_tags"));audit.accept(row("Fusion","fusion_tags","XX0001","A",JSONObject.NULL))
        val rows=JSONArray();val summary=audit.finish{rows.put(it)}
        assertEquals(0L,summary.getLong("unpaired"));assertEquals(1L,summary.getLong("unresolved"))
        assertEquals("counterpart-table-unavailable",rows.getJSONObject(0).getString("status"))
        val two=NexusInstalledFieldComparison(join())
        two.accept(table("Fusion","fusion_tags"));two.accept(table("ImportedKnowledge","knowledge_tags"))
        two.accept(row("Fusion","fusion_tags","XX0001","A",JSONObject.NULL))
        val chunk=row("ImportedKnowledge","knowledge_tags","XX0001","A",JSONObject.NULL)
        chunk.getJSONObject("values").put("canonical_name",JSONObject().put("type","text").put("chunked",true).put("byteLength",3000))
        two.accept(chunk)
        assertEquals(1L,two.finish{}.getLong("unresolved"))
    }
}
