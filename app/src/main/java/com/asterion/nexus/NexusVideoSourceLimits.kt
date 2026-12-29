package com.asterion.nexus

import org.json.JSONObject

/** Physical source decoding admission shared by ordinary video perception
 * and independent animation observation. The complete clock must fit the
 * actual JNI/Android clock representation and the granted working memory.
 * These are per-opening resource bounds, not a maximum video duration. */
internal object NexusVideoSourceLimits {
    fun forBudget(bytes:Long,budget:JSONObject):JSONObject {
        val memory=budget.getLong("memory_bytes")
        require(bytes>0&&bytes<=budget.getLong("read_bytes")&&memory>0)
        // Account for the native and Java representations of an observed
        // frame clock record, the RGBA/decode/intermediate workspace and
        // encoded/metadata transfer. Native decoder separately validates
        // actual extents and its work/read/scratch quotas.
        val frames=minOf(Int.MAX_VALUE.toLong(),memory/384L)
        val framePixels=minOf(Int.MAX_VALUE.toLong()/4L,memory/48L)
        val metadata=minOf(Int.MAX_VALUE.toLong(),memory/8L)
        require(frames>0&&framePixels>0&&metadata>0){"Insufficient granted workspace for original video observation"}
        return JSONObject().put("maximumSourceBytes",bytes).put("maximumFrames",frames)
            .put("maximumFramePixels",framePixels).put("maximumPixels",Math.multiplyExact(frames,framePixels))
            .put("maximumMetadataBytes",metadata).put("maximumEncodedFrameBytes",metadata)
    }
}
