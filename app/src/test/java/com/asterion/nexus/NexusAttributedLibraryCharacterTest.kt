package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAttributedLibraryCharacterTest {
    private val pair=NexusPublicIdentityLead.Pairing("Q100","Q200")
    private fun source(i:Int,publisher:String,publication:String="a".repeat(63)+i,visual:String="b".repeat(63)+i):JSONObject{
        val revision="c".repeat(63)+i
        val proof=NexusCorpusProtocol.digest(JSONObject().put("visualProof",visual).put("sourceRevision",revision)
            .put("publication",publication).put("pair",pair.json()))
        return JSONObject().put("kind","independently-attributed-library-original")
            .put("imageId",i).put("sha256","d".repeat(63)+i).put("raster","decoded-rgba16/1:"+"e".repeat(63)+i)
            .put("publisher",publisher).put("publication",publication).put("work",pair.work)
            .put("providerCharacter",pair.character).put("sourceRevision",revision).put("nativeUnknownProof",visual)
            .put("lineage",NexusDepictionIndependence.Lineage(setOf("8".repeat(63)+i),setOf("9".repeat(64))).wire())
            .put("nativeStudy",JSONObject().put("proof",visual).put("raster","decoded-rgba16/1:"+"e".repeat(63)+i)
                .put("source",JSONObject().put("sha256","d".repeat(63)+i).put("size",100)).put("nativeCheckpoint",JSONObject())
                .put("producerRevision","f".repeat(64)))
            .put("attributionProof",proof).put("ownerConfirmed",false).put("independentlyAccepted",false)
    }
    private fun proof(a:JSONObject,b:JSONObject)=JSONObject().put("referenceRoute","independent-publisher-library")
        .put("work",pair.work).put("providerCharacter",pair.character).put("independentlyAccepted",false)
        .put("personalApproval",false).put("sources",JSONArray().put(a).put(b))
    @Test fun independentlyAttributedWorkingPairOnly(){
        val a=source(1,"first.org");val b=source(2,"second.net")
        assertTrue(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,b)))
        assertFalse(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,source(2,"first.org"))))
        assertFalse(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,source(2,"second.net").put("raster",a.getString("raster")))))
        assertFalse(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,source(2,"second.net").put("ownerConfirmed",true))))
        assertFalse(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,b).put("personalApproval",true)))
        assertFalse(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,source(2,"second.net").put("lineage",a.getJSONObject("lineage")))))
        assertFalse(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,source(2,"second.net").apply{remove("lineage")})))
        assertFalse(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,source(2,"second.net").put("providerCharacter","Q300"))))
        assertFalse(NexusPublicCharacterEvidence.attributedLibraryPair(proof(a,source(2,"second.net").put("attributionProof","f".repeat(64)))))
    }
}
