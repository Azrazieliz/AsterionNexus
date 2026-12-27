package com.asterion.nexus
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Test
class NexusArtworkLocalizerEvaluationTest{
@Test fun exactReviewedMedianChoosesObservedOriginalPixel(){
 val raw=byteArrayOf(9,4,7,4,3,2)
 val compressed=ByteArrayOutputStream();DeflaterOutputStream(compressed).use{it.write(raw)}
 val r=JSONObject().put("schema",NexusReviewedVisualRegion.SCHEMA).put("encoding",NexusReviewedVisualRegion.ENCODING)
 .put("actualOriginalSupport",true).put("claimsCanonicalTruth",false).put("sourceExtent",JSONArray(listOf(5,8)))
 .put("sourcePixelCount",10).put("runCount",3).put("runDigest",NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(raw)))
 .put("runsZlibHex",NexusCorpusProtocol.hex(compressed.toByteArray()))
 val (origin,grant)=checkNotNull(NexusArtworkLocalizerEvaluation.reviewedOrigin(r,4,2){})
 assertEquals(3,origin.getInt(0));assertEquals(1,origin.getInt(1));assertEquals(40L,grant)
 r.put("runDigest","0".repeat(64))
 try{NexusArtworkLocalizerEvaluation.reviewedOrigin(r,4,2){};fail("Changed runs must fail")}catch(_:IllegalArgumentException){}
}
}
