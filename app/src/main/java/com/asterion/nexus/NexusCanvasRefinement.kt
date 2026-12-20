package com.asterion.nexus

import org.json.JSONObject

/** Reopen a window journal only under the same native refinement semantics. */
internal object NexusCanvasRefinement {
    private const val FIELD="nativeRefinement"
    private const val VERSION="asterion.canvas-refinement/2"

    fun bind(record:JSONObject){
        require(!record.has(FIELD))
        record.put(FIELD,VERSION)
    }

    fun requireNative(result:JSONObject){
        require(result.opt(FIELD)==VERSION){"This build does not have the matching native Canvas renderer."}
    }
}
