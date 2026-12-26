package com.asterion.nexus

import org.json.JSONObject

/**
 * A signed image provider's structural offer is not an allocation. Ordinary
 * Train grants only the topology envelope derivable from the current real
 * memory and private model-store authority, with native byte, work, paging
 * and storage admission still independent. Old providers keep their exact
 * original ceilings and source identity.
 */
internal object NexusArtworkArchitectureGrant {
    private val fields=listOf("maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements")
    fun admitted(base:JSONObject,offered:JSONObject,memoryBytes:Long,storeBytes:Long):JSONObject{
        require(memoryBytes>0L&&storeBytes>0L)
        // Same metadata and f32 element accounting as native neutral growth.
        // Each stored parameter, optimizer span and activation is charged
        // separately by the native trainer; this does not reserve anything.
        val metadata=(memoryBytes/4096L).coerceAtLeast(1L)
        val elements=(maxOf(memoryBytes,storeBytes)/4L).coerceAtLeast(1L)
        return JSONObject().also{result->
            for(key in fields){
                val lower=base.getLong(key);val upper=offered.getLong(key)
                require(lower>0&&upper>=lower)
                // Keep the already-authored topology declaration readable.
                // Its actual residency is still independently checked.
                val bound=if(key=="maximum_nodes"||key=="maximum_parameters") metadata else elements
                result.put(key,minOf(upper,maxOf(lower,bound)))
            }
        }
    }
}
