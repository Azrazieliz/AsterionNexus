package com.asterion.nexus
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis.ConceptSnapshot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08TaxonomyReviewScopeTest{
    private val h=NexusE08TaxonomyReviewScope.Head("owner-k07","a".repeat(64),"b".repeat(64))
    private fun entry(name:String="Silver hair",definition:String="Silver visible hair",digest:String="c".repeat(64))=JSONObject()
        .put("canonicalNamespace","HC").put("canonicalId","HC1").put("canonicalName",name).put("taxonomyScope","subject").put("lifecycle","active")
        .put("entryDigest",digest).put("definition",definition)
    private fun pin(source:JSONObject=entry(),modern:Boolean=true)=JSONObject().put("schema","nexus.signed-k07-subject-term/1")
        .put("namespace",h.namespace).put("revision","d".repeat(64)).put("sha256","e".repeat(64)).put("entryDigest",source.getString("entryDigest"))
        .put("term","HC1").put("family","HC").put("scope","subject").put("name",source.getString("canonicalName")).put("canonicalWrite",false).apply{
            if(modern)put("semanticDigest",NexusE08TaxonomyReviewScope.semanticDigest(source))}
    @Test fun exactMeaningSurvivesNewHeadAndRenameWithoutRelearningButRedefinitionDoesNot(){
        val modern=pin();val changedName=entry("Silver","Silver visible hair","f".repeat(64)).put("aliases",JSONArray(listOf("Previous label")))
        val changedMeaning=entry("Silver","Reflective silver equipment","f".repeat(64))
        assertTrue(NexusE08TaxonomyReviewScope.compatible(modern,h,"HC1","subject",changedName){error("modern meaning does not reopen history")})
        assertFalse(NexusE08TaxonomyReviewScope.compatible(modern,h,"HC1","subject",changedMeaning){null})
        val legacy=pin(modern=false)
        assertTrue(NexusE08TaxonomyReviewScope.compatible(legacy,h,"HC1","subject",changedName){entry()})
        assertFalse(NexusE08TaxonomyReviewScope.compatible(legacy,h,"HC1","subject",changedMeaning){entry()})
        assertFalse(NexusE08TaxonomyReviewScope.compatible(modern,h,"HC1","subject",changedName.put("lifecycle","retired")){null})
        assertFalse(NexusE08TaxonomyReviewScope.compatible(modern,h.copy(namespace="other"),"HC1","subject",entry()){null})
    }
    @Test fun explicitImageCorrectionKeepsExactMeaningAndCannotBecomeSubjectTeaching(){
        val original=entry("Cloudy sky","Visible cloudy sky").put("canonicalNamespace","BG").put("canonicalId","BG1").put("taxonomyScope","image")
        val signed=pin(original).put("schema","nexus.signed-k07-image-term/1").put("scope","image").put("family","BG").put("term","BG1")
        val rename=JSONObject(original.toString()).put("canonicalName","Overcast").put("entryDigest","f".repeat(64))
        val changed=JSONObject(rename.toString()).put("definition","An interior ceiling")
        val retired=JSONObject(rename.toString()).put("lifecycle","retired")
        assertTrue(NexusE08TaxonomyReviewScope.compatible(signed,h,"BG1","image",rename){null})
        assertFalse(NexusE08TaxonomyReviewScope.compatible(signed,h,"BG1","subject",rename){null})
        assertFalse(NexusE08TaxonomyReviewScope.compatible(signed,h,"BG1","image",changed){null})
        assertFalse(NexusE08TaxonomyReviewScope.compatible(signed,h,"BG1","image",retired){null})
        val rows=JSONArray(listOf(JSONObject().put("scope","image").put("term","BG1").put("taxonomyTermPin",signed),
            JSONObject().put("scope","image").put("term","BG2")))
        val snapshot=ConceptSnapshot(rows.toString(),"original-digest","{}")
        assertEquals(snapshot.reviewedRows,NexusE08TaxonomyReviewScope.project(snapshot,h,{_,_->rename},{null}).reviewedRows)
        val after=NexusE08TaxonomyReviewScope.project(snapshot,h.copy(revision="1".repeat(64)),{_,_->changed},{null})
        assertEquals("BG2",JSONArray(after.reviewedRows).getJSONObject(0).getString("term"))
        assertEquals(2,JSONArray(snapshot.reviewedRows).length())
    }
    @Test fun currentProjectionRetainsExactRowsAndOnlyRevisesAffectedConcepts(){
        val modern=pin();val rows=JSONArray(listOf(JSONObject().put("scope","subject").put("term","HC1").put("taxonomyTermPin",modern),JSONObject().put("scope","subject").put("term","CH5")))
        val raw=rows.toString();val source=ConceptSnapshot(raw,"old-digest","{}");var reads=0
        val head=h.copy(namespace="owner-k07",revision="1".repeat(64),sha="2".repeat(64))
        val a=NexusE08TaxonomyReviewScope.project(source,head,{_,_->reads++;entry("Renamed",digest="f".repeat(64))},{null})
        assertEquals(raw,a.reviewedRows);assertEquals("old-digest",a.reviewDigest);assertEquals(1,reads)
        val b=NexusE08TaxonomyReviewScope.project(source.copy(population="{\"count\":2}"),head,{_,_->error("immutable catalog and review rows should not be queried twice")},{null})
        assertEquals(raw,b.reviewedRows);assertEquals("{\"count\":2}",b.population)
        val c=NexusE08TaxonomyReviewScope.project(source,head.copy(revision="3".repeat(64)),{_,_->reads++;entry(definition="Different meaning",digest="9".repeat(64))},{null})
        assertEquals(1,JSONArray(c.reviewedRows).length());assertEquals("CH5",JSONArray(c.reviewedRows).getJSONObject(0).getString("term"));assertNotEquals(source.reviewDigest,c.reviewDigest)
        assertEquals(2,reads);assertEquals(2,JSONArray(source.reviewedRows).length())
    }
}
