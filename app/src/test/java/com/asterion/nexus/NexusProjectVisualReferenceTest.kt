package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusProjectVisualReferenceTest {
    private val source="a".repeat(64)
    private val job="b".repeat(64)
    private fun proof():JSONObject=NexusProjectVisualReference.source("36d3bacc-c758-4f90-bd42-ce2bd3cabbbc","27bbb0d2-479a-4bf3-a285-4bdb26196201",job,job,"c".repeat(64),
        JSONObject().put("profile","E01").put("mime","image/png").put("file","output-0.png").put("sha",source).put("producer","d".repeat(64)).put("bytes",64L),
        JSONObject().put("location",12L).put("sha",source).put("bytes",64L).put("mime","image/png"),"A harbor at dusk with glass lanterns.")
    @Test fun exactExistingSourceHasDistinctCreativeContinuationsWithoutAcquisitionAuthority(){
        val row=proof()
        assertFalse(row.getBoolean("ownerSelected"));assertFalse(row.getBoolean("externalAcquisition"));assertFalse(row.getBoolean("canonicalAuthorityCreated"))
        val geometry=NexusProjectVisualReference.direction("E03",row)
        val animation=NexusProjectVisualReference.direction("E04",row)
        assertTrue(geometry.contains("invent coherent unseen geometry"));assertTrue(animation.contains("opening source moment"));assertNotEquals(geometry,animation)
        assertTrue(geometry.endsWith(row.getString("brief")));assertTrue(animation.endsWith(row.getString("brief")))
        assertTrue(runCatching{NexusProjectVisualReference.direction("E05",row)}.isFailure)
    }
    @Test fun changedOriginalOrOwnerAuthorityIsRejected(){
        assertTrue(runCatching{NexusProjectVisualReference.validate(proof().put("externalAcquisition",true))}.isFailure)
        assertTrue(runCatching{NexusProjectVisualReference.validate(proof().put("ownerSelected",true))}.isFailure)
        val wrong=proof();wrong.getJSONObject("delivery").put("sha","f".repeat(64))
        assertTrue(runCatching{NexusProjectVisualReference.validate(wrong)}.isFailure)
        val draft=proof();draft.put("job","d".repeat(64))
        assertTrue(runCatching{NexusProjectVisualReference.validate(draft)}.isFailure)
        val incompatible=proof();incompatible.getJSONObject("output").put("profile","E07")
        assertTrue(runCatching{NexusProjectVisualReference.validate(incompatible)}.isFailure)
    }
    @Test fun actualNativeGeometryWitnessDistinguishesCallerProjectionFromObservedReferences(){
        val digest=NexusCorpusProtocol.digest(proof())
        val role=JSONObject().put("sourceRole",NexusProjectVisualReference.ROLE).put("authoredReferenceSource",digest)
            .put("ownerSelected",false).put("canonicalAuthorityCreated",false).put("independentWorldCalibration",false)
            .put("sourceResourceSha256",source).put("sourceBytes",64L)
        val selected=JSONArray().put(role)
        val observed=JSONObject().put("references",JSONArray(selected.toString())).put("actualReferenceFields",true)
            .put("worldCalibrationClaimed",false).put("independentIdentityProof",false)
        assertTrue(NexusProjectVisualReference.nativeGeometryMatches(observed,selected,digest))
        assertFalse(NexusProjectVisualReference.nativeGeometryMatches(observed,selected,"f".repeat(64)))
        assertFalse(NexusProjectVisualReference.nativeGeometryMatches(JSONObject(),selected,digest))
        observed.getJSONArray("references").getJSONObject(0).put("sourceResourceSha256","f".repeat(64))
        assertFalse(NexusProjectVisualReference.nativeGeometryMatches(observed,selected,digest))
        val fabricated=JSONObject().put("references",selected).put("actualReferenceFields",false)
            .put("worldCalibrationClaimed",false).put("independentIdentityProof",false)
        assertFalse(NexusProjectVisualReference.nativeGeometryMatches(fabricated,selected,digest))
    }
}
