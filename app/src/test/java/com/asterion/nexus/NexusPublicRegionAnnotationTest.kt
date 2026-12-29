package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusPublicRegionAnnotationTest {
    private val source="https://publisher.org/original.png"
    private val concept="https://ontology.org/concept/feature"
    private val annotation="https://publisher.org/annotation/1"
    private fun target()=JSONObject().put("type","SpecificResource").put("source",source)
        .put("selector",JSONObject().put("type","FragmentSelector").put("value","xywh=pixel:2,3,10,20")
            .put("conformsTo","http://www.w3.org/TR/media-frags/"))
    private fun annotation(motivation:String,body:JSONObject)=JSONObject()
        .put("@context","http://www.w3.org/ns/anno.jsonld").put("type","Annotation").put("id",annotation)
        .put("creator","https://publisher.org/people/annotator").put("motivation",motivation).put("body",body)
        .put("target",target())
    private fun image(link:Any)=JSONObject().put("@type","ImageObject").put("contentUrl",source)
        .put("width",40).put("height",50).put("subjectOf",link)
    private fun positive()=annotation("tagging",JSONObject().put("type","Concept").put("id",concept).put("label","Source concept"))
    @Test fun directRegionOrExactGraphLinkAndNoCaptions(){
        val a=positive();val inline=NexusPublicRegionAnnotation.extract(listOf(image(a)),emptyList())
        val linked=NexusPublicRegionAnnotation.extract(listOf(image(annotation)),listOf(a))
        assertEquals(1,inline?.length());assertEquals(inline?.toString(),linked?.toString())
        val value=checkNotNull(inline).getJSONObject(0)
        val actual=NexusPublicRegionAnnotation.parse(value,"publisher.org",source,"a".repeat(64),JSONArray(listOf(50,40)))
        assertTrue(checkNotNull(actual).positive)
        assertTrue(NexusPublicRegionAnnotation.contains(actual.bounds,JSONArray(listOf(3,4,2,2))))
        assertFalse(NexusPublicRegionAnnotation.contains(actual.bounds,JSONArray(listOf(1,4,2,2))))
        assertNull(NexusPublicRegionAnnotation.parse(value,"publisher.org","https://publisher.org/other.png","a".repeat(64),JSONArray(listOf(50,40))))
        assertNull(NexusPublicRegionAnnotation.extract(listOf(JSONObject().put("@type","ImageObject").put("keywords","Source concept")),listOf(a)))
        assertNull(NexusPublicRegionAnnotation.extract(listOf(image(positive().put("target",target().put("source","https://publisher.org/preview.png")))),emptyList()))
        assertNull(NexusPublicRegionAnnotation.extract(listOf(image(positive().put("target",target().put("selector",JSONObject().put("type","FragmentSelector").put("value","xywh=percent:5,5,50,50"))))),emptyList()))
        assertNull(NexusPublicRegionAnnotation.extract(listOf(image(positive().apply{remove("@context")})),emptyList()))
    }
    @Test fun negativeOnlyExplicitLocalizedBoolean(){
        val negative=annotation("describing",JSONObject().put("type","PropertyValue").put("propertyID",concept)
            .put("name","Source concept").put("value",false))
        val row=NexusPublicRegionAnnotation.extract(listOf(image(negative)),emptyList())!!.getJSONObject(0)
        assertFalse(row.getBoolean("positive"))
        val text=annotation("describing",JSONObject().put("type","PropertyValue").put("propertyID",concept)
            .put("name","Source concept").put("value","false"))
        assertNull(NexusPublicRegionAnnotation.extract(listOf(image(text)),emptyList()))
        val absent=annotation("describing",JSONObject().put("type","PropertyValue").put("propertyID",concept).put("name","Source concept"))
        assertNull(NexusPublicRegionAnnotation.extract(listOf(image(absent)),emptyList()))
    }
}
