package com.ailm.android.runtime

import org.json.JSONObject

/** Exact ordered decoder code-sample witness, used exclusively to avoid
 * pretending re-encoded copies are independent learning examples. */
object CoreE08RasterWitness {
    private val sha=Regex("[a-f0-9]{64}")
    fun key(value:JSONObject?,source:String):String? {
        if(value==null||!sha.matches(source)||value.optString("schema")!="asterion.decoded-rgba16-raster/1"||
            value.optString("sourceSha256")!=source||value.optString("sampleFormat")!="uint16-expanded-rgba-be"||
            value.opt("completeOriginalCoverage")!=true||value.opt("identityClaim")!=false||value.opt("deletionAuthority")!=false)return null
        val extent=value.optJSONArray("sourceExtent")?.takeIf{it.length()==2}?:return null
        fun integer(v:Any?):Long?=when(v){is Int->v.toLong();is Long->v;else->null}
        val h=integer(extent.opt(0))?:return null;val w=integer(extent.opt(1))?:return null;if(h<=0||w<=0)return null
        val pixels=runCatching{Math.multiplyExact(h,w)}.getOrNull()?:return null
        if(integer(value.opt("samples"))!=pixels)return null
        val digest=value.optString("digest").takeIf(sha::matches)?:return null
        return "decoded-rgba16/1:$digest"
    }
}
