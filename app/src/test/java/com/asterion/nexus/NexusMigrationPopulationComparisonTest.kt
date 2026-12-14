package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class NexusMigrationPopulationComparisonTest{
    @get:Rule val folder=TemporaryFolder()
    private fun join()=NexusMigrationJoin(folder.newFolder(),16L*1024*1024,{})
    private fun installed(source:String,table:String,key:String,id:String)=JSONObject().put("kind","row").put("source",source)
        .put("table",table).put("tableOrdinal",0).put("key",JSONArray().put(JSONObject().put("type","text").put("value",id)))
        .put("values",JSONObject().put(key,JSONObject().put("type","text").put("value",id)))
    @Test fun exactHistoricalSuffixAndIndependentMembershipArePreserved(){
        val compare=NexusMigrationPopulationComparison(join())
        compare.archive("OF017-11","a.json","/0","original")
        compare.archive("SE001","b.json","/0","original")
        compare.archive("SE001","correction.json","/1","owner-correction")
        compare.installed(installed("Fusion","fusion_tags","tag_id","OF017"))
        compare.installed(installed("Fusion","fusion_series","series_code","SE001"))
        compare.installed(installed("ImportedKnowledge","knowledge_series","series_code","SE001"))
        compare.installed(installed("ImportedKnowledge","knowledge_characters","character_id","CH0001-2"))
        val rows=mutableListOf<JSONObject>()
        val report=compare.compare(rows::add)
        assertEquals(1L,report.getLong("archiveOnly"))
        assertEquals(2L,report.getLong("installedOnly"))
        assertEquals(1L,report.getLong("both"))
        assertEquals(1L,report.getLong("bothInstalled"))
        assertEquals(1L,report.getLong("repeatedArchiveIds"))
        assertTrue(rows.single{it.getString("id")=="SE001"}.isNull("semanticEquivalence"))
        assertEquals("OF017-11",rows.single{it.getString("membership")=="archive-only"}.getString("id"))
    }
    @Test fun correctionAndOriginalKeepIndependentContainerAndRecordPointer(){
        val compare=NexusMigrationPopulationComparison(join())
        compare.archive("CH0001-2","original.json","/0","original")
        compare.archive("CH0001-2","correction.json","/17","owner-correction","correction-file")
        val rows=mutableListOf<JSONObject>()
        val report=compare.compare(rows::add)
        assertEquals(1L,report.getLong("repeatedArchiveIds"))
        val source=rows.single().getJSONArray("archive")
        assertEquals("original-zip",source.getJSONObject(0).getString("container"))
        assertEquals("correction-file",source.getJSONObject(1).getString("container"))
        assertEquals("/17",source.getJSONObject(1).getString("pointer"))
        assertTrue(rows.single().isNull("semanticEquivalence"))
    }
    @Test fun declaredPointerAndPopulationCountAreUsed(){
        val manifest=JSONObject().put("role","original").put("populations",JSONArray().put(
            JSONObject().put("kind","array").put("pointer","/a~1b").put("idField","id").put("count",1)))
        val rows=JSONObject().put("a/b",JSONArray().put(JSONObject().put("id","CH0001-2")))
        val emitted=mutableListOf<String>()
        assertEquals(1L,NexusMigrationPopulationComparison.enumerate("a.json",manifest,rows){id,pointer,_->emitted.add(id+":"+pointer)})
        assertEquals(listOf("CH0001-2:/a~1b/0"),emitted)
        manifest.getJSONArray("populations").getJSONObject(0).put("count",2)
        assertTrue(runCatching{NexusMigrationPopulationComparison.enumerate("a.json",manifest,rows){_,_,_->}}.isFailure)
    }
}
