package com.asterion.nexus

import android.content.Context
import org.json.JSONObject

/** Ordinary verified Library sound can teach the same acoustic/codec
 * representation as the production-capable studio Voice family. This
 * exact existing graph is still a component, not a transcript, identity
 * or complete vocal-performance edition. Its separate incremental parent
 * never overwrites an incompatible compact component. */
internal object NexusVoiceLibraryFoundation {
    const val STUDIO="studio-spectral-acoustic/1"
    const val STUDIO_FRAMES=8194L // two complete 4096-frame windows and two history samples
    const val COMPACT_FRAMES=32L // exact existing compact capture envelope
    private const val ASSET="asterion/voice-studio-spectral-lab.json"
    private const val SHA="698d63239a176a6ed7a1afb7c2133659ac3d3664471d16161e83dd9c4616c36f"
    fun template(c:Context):JSONObject{
        val raw=c.assets.open(ASSET).use{it.readBytes()}
        require(raw.size==474967&&NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==SHA)
        return JSONObject(raw.toString(Charsets.UTF_8))
    }
    /** Admission derives from the actual graph, not device marketing,
     * an arbitrary model count or a request reservation. Rank compact only
     * when current recoverable studio storage cannot fit; preserve any
     * existing studio job regardless of transient pressure. */
    fun minimumStorage(template:JSONObject):Long{
        val declarations=template.getJSONObject("architecture").getJSONObject("parameters")
        var count=0L
        for(key in declarations.keys()){
            val shape=declarations.getJSONObject(key).getJSONArray("shape")
            var n=1L
            for(i in 0 until shape.length())n=Math.multiplyExact(n,shape.getLong(i).also{require(it>0L)})
            count=Math.addExact(count,n)
        }
        // Two recoverable snapshots before any immutable block reuse:
        // actual f32 weight, numerical update and Adam slots. The ordinary
        // native resource admission continues to meter the real job.
        return Math.multiplyExact(count,40L)
    }
}
