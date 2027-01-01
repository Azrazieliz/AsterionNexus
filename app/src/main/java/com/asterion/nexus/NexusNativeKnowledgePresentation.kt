package com.asterion.nexus

import android.os.Bundle
import org.json.JSONObject

/** Reopen presentation through native validated operations on the exact
 * source revision. A saved view is never a capability, signed grant or
 * substitute for a fresh native lookup. */
internal object NexusNativeKnowledgePresentation {
    private const val KEY="nexus.knowledgePresentation"
    private val sections=mapOf("K01" to setOf("atlas"),"K02" to setOf("purpose","taxonomy","laboratory"),
        "K03" to setOf("overview","systems","relations","versions"),"K04" to setOf("overview","grammar","studies","variation"),
        "K05" to setOf("overview","grammar","studies","variation"),"K06" to setOf("overview","dynamics","interactions","variation"))
    private val viewFields=listOf("yaw","pitch","zoom","mode","uvSet","sectionAxis","sectionPosition","isolation","feature","time","animation","loopAnimation")
    private val mediaFields=listOf("media","timeMs","animation","mediaLoop")
    private val fields=listOf("section","atlasTab","atlasIllustration","atlasMenuScroll","version","selected",
        "detailPane","imageZoom","imagePanX","imagePanY","imageZoomObject","palettePage","legendPage","scroll","detailScroll",
        "graphFocus","graphSearch","graphOffset","graphDetailScroll")+viewFields+mediaFields

    fun save(bundle:Bundle,profile:String,revision:String,namespace:String,raw:String){
        if(profile !in sections||raw=="{}")return
        val state=runCatching{JSONObject(raw)}.getOrNull()?:return
        val projection=JSONObject().put("profile",profile).put("revision",revision).put("namespace",namespace)
        fields.distinct().forEach{field->if(state.has(field)&&!state.isNull(field))projection.put(field,state.get(field))}
        // Preserve only actual view fields from the host, never native
        // operational state, arbitrary authored content or transient grants.
        if(projection.toString().length<=131072)bundle.putString(KEY,projection.toString())
    }
    fun restore(session:NexusNativeDocumentSession,bundle:Bundle?):String?{
        val profile=session.inspection.optString("profile")
        val allowed=sections[profile]?:return null
        val saved=bundle?.getString(KEY)?.let{runCatching{JSONObject(it)}.getOrNull()}?.takeIf{
            it.optString("profile")==profile&&it.optString("revision")==session.revision&&
                it.optString("namespace")==session.inspection.optString("namespace")
        }
        fun request(method:String,configure:(JSONObject)->Unit):JSONObject {
            val value=JSONObject().put("method",method).put("expected",session.revision).apply(configure)
            return JSONObject(session.runtime.request(value.toString()))
        }
        fun present(name:String)=saved!=null&&saved.has(name)&&!saved.isNull(name)
        fun copy(name:String,destination:JSONObject){if(present(name))destination.put(name,saved!!.get(name))}
        val failures=linkedSetOf<String>()
        fun optional(label:String,operation:()->Unit){try{operation()}catch(_:Exception){failures+=label}}
        if(profile=="K03"&&present("version"))optional("theme version"){request("viewVersion"){copy("version",it)}}
        val section=saved?.optString("section")?.let{if(profile=="K05"&&it=="voice")"grammar" else it}
            ?.takeIf{it in allowed}?:allowed.first()
        request("viewSection"){q->
            q.put("section",section)
            if(profile=="K01"){
                val original=saved?.optString("atlasTab")?.takeIf{it.isNotBlank()}?:bundle?.getString("nexus.atlasTab")?:"identity"
                val tab=when(original){"model"->"identity";"studies"->"illustrations";else->original}
                    .takeIf{it in setOf("identity","illustrations","details","attire","weapons","items")}?: "identity"
                q.put("atlasTab",tab)
            }
        }
        if(profile=="K01"&&saved?.optString("atlasTab")=="illustrations"&&present("atlasIllustration"))
            optional("illustration view"){request("viewSection"){it.put("section","atlas").put("atlasTab","illustrations");copy("atlasIllustration",it)}}
        if(saved==null)return null
        saved.optJSONObject("selected")?.takeIf{it.optString("revision")==session.revision&&
            it.optString("namespace")==session.inspection.optString("namespace")&&it.optString("object").isNotBlank()}?.let{selection->
            optional("selected element"){request("viewSelect"){q->
                listOf("object","feature","node","frame","time","nativePath").forEach{field->
                    if(selection.has(field)&&!selection.isNull(field))q.put(field,selection.get(field))
                }
                if(present("detailPane"))q.put("pane",saved.get("detailPane"))
            }}
        }
        if(viewFields.any(::present))optional("model view"){request("viewMode"){q->viewFields.forEach{copy(it,q)}}}
        if(listOf("imageZoom","imagePanX","imagePanY").any(::present))optional("illustration zoom"){
            request("viewImage"){q->listOf("imageZoom","imagePanX","imagePanY").forEach{copy(it,q)}
                if(present("imageZoomObject"))q.put("object",saved.get("imageZoomObject"))}}
        if(listOf("graphFocus","graphSearch","graphOffset").any(::present))optional("taxonomy position"){
            request("viewGraph"){q->
                if(present("graphFocus"))q.put("focus",saved.get("graphFocus"))
                if(present("graphSearch"))q.put("search",saved.get("graphSearch"))
                if(present("graphOffset"))q.put("offset",saved.get("graphOffset"))
            }}
        for(area in listOf("scroll","detailScroll","graphDetailScroll","atlasMenuScroll"))if(present(area))
            optional("scroll position"){request("viewScroll"){it.put("area",area).put("offset",saved.get(area))}}
        for(field in listOf("palettePage","legendPage"))if(present(field)){
            val id=saved.optJSONObject("selected")?.optString("object").orEmpty()
            if(id.isNotBlank())optional("palette position"){request("viewPalette"){it.put("object",id)
                .put(if(field=="palettePage")"page" else field,saved.get(field))}}
        }
        if(present("media"))optional("playback position"){
            val id=saved.getString("media")
            val actual=request("mediaSelect"){q->q.put("object",id).put("playing",false)
                if(present("animation"))copy("animation",q)
                if(present("mediaLoop"))q.put("loop",saved.get("mediaLoop"))}
            val time=saved.optLong("timeMs",-1)
            if(time>=0&&time<actual.optLong("durationMs",-1))request("mediaSeek"){it.put("object",id).put("milliseconds",time)}
        }
        return failures.takeIf{it.isNotEmpty()}?.joinToString(", ","Could not restore: ")
    }
}
