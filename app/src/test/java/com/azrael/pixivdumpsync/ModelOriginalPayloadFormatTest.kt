package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class ModelOriginalPayloadFormatTest {
    @Test fun glbMagicRemainsNativeGlb(){
        assertEquals("GLB",ModelOriginalPayloadFormat.detect(
            byteArrayOf(0x67,0x6c,0x54,0x46,0x02,0x00,0x00,0x00)))
    }
    @Test fun verifiedFederatedBlenderKitZipIsNotMislabeledGlb(){
        assertEquals("ZIP",ModelOriginalPayloadFormat.detect(
            byteArrayOf(0x50,0x4b,0x03,0x04,0x14,0x00,0x08,0x00)))
    }
    @Test fun loginHtmlAndTruncatedDataCannotQueueFakeOriginal(){
        assertNull(ModelOriginalPayloadFormat.detect(
            "<!doctype html".toByteArray()))
        assertNull(ModelOriginalPayloadFormat.detect(byteArrayOf(0x50,0x4b)))
        assertNull(ModelOriginalPayloadFormat.detect(byteArrayOf()))
    }
    @Test fun nonGlbPublisherOriginalsMustDeclareARealRecognisableFormat(){
        assertEquals("BLEND",ModelOriginalPayloadFormat.detectDeclared("BLENDER-v300".toByteArray(),"blend"))
        assertEquals("GLTF",ModelOriginalPayloadFormat.detectDeclared("""{"asset":{"version":"2.0"},"scenes":[]}""".toByteArray(),"gltf"))
        assertEquals("OBJ",ModelOriginalPayloadFormat.detectDeclared("v 0 0 0\nv 1 0 0\nf 1 2 3\n".toByteArray(),"obj"))
        assertNull(ModelOriginalPayloadFormat.detectDeclared("<html>download page</html>".toByteArray(),"gltf"))
    }
}
