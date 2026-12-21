package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMotionObservationGeometryTest {
    @Test fun nonSquareOriginalUsesItsOwnPixelSpaceNotMiniaturePreview(){
        val motion=JSONObject("""{"correspondence":{"schema":"asterion.motion-original-raster/2","sourceExtent":[4000,2000],"previewUsedAsEvidence":false}}""")
        val track=JSONObject("""{"extent":[4000,2000],"originPixels":[2500,750]}""")
        val basis=NexusMotionObservationGeometry.extent(motion)
        assertTrue(basis.originals)
        assertEquals(0.625f to 0.375f,basis.origin(track))
        track.getJSONArray("extent").put(1,32)
        assertThrows(IllegalArgumentException::class.java){basis.origin(track)}
        motion.getJSONObject("correspondence").put("previewUsedAsEvidence",true)
        assertThrows(IllegalArgumentException::class.java){NexusMotionObservationGeometry.extent(motion)}
    }

    @Test fun legacyMotionAndIts32PixelSpaceStayReopenable(){
        val legacy=NexusMotionObservationGeometry.extent(JSONObject())
        assertFalse(legacy.originals)
        assertEquals(0.125f to 0.875f,legacy.origin(JSONObject("""{"extent":[32,32],"originPixels":[4,28]}""")))
    }
}
