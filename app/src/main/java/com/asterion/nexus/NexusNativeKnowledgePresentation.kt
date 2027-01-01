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
    private val atlas=setOf("identity","illustrations","details","attire","weapons","items")
    private val viewFields=listOf("yaw","pitch","zoom","mode","uvSet","sectionAxis","sectionPosition","isolation","feature","time","animation","loopAnimation")
    private val selectedFields=listOf("namespace","revision","object","feature","node","primitive","triangle","frame","time","nativePath","meshObject","illustrationObject")
    private val scopedFields=listOf("selected","pairedParent","detailPane","imageZoom","imagePanX","imagePanY","imageZoomObject",
        "palettePage","legendPage","scroll","detailScroll","graphFocus","graphSearch","graphOffset","graphDetailScroll",
        "atlasIllustration","authoredCameraNode","authoredCameraObject","studyOwner","studyIndex","studyMode")+viewFields
    private val fields=listOf("section","atlasTab","atlasMenuScroll","version","media","timeMs","mediaLoop","animationStudyPair",
        "musicOwner","musicPane","musicChannel","musicDetailStart","scoreStart","stemStart")+scopedFields

    private fun JSONObject.hasValue(name:String)=has(name)&&!isNull(name)
    private fun selectFields(source:JSONObject,keys:List<String>):JSONObject=JSONObject().apply{
        keys.distinct().forEach{field->if(source.hasValue(field)){
            val value=if(field=="selected")source.optJSONObject(field)?.let{selectFields(it,selectedFields)}
                else if(field=="animationStudyPair")source.optJSONObject(field)?.let{selectFields(it,listOf("namespace","revision","study","index","reference","candidate","durationMs"))}
                else source.get(field)
            if(value!=null)put(field,value)
        }}
    }
    fun save(bundle:Bundle,profile:String,revision:String,namespace:String,raw:String){
        if(profile !in sections||raw=="{}")return
        val state=runCatching{JSONObject(raw)}.getOrNull()?:return
        val projection=selectFields(state,fields).put("profile",profile).put("revision",revision).put("namespace",namespace)
        val nativeVisits=state.optJSONObject(if(profile=="K01")"atlasVisits" else "sectionVisits")
        val visits=JSONObject()
        for(key in if(profile=="K01")atlas else sections.getValue(profile)){
            nativeVisits?.optJSONObject(key)?.let{visits.put(key,selectFields(it,scopedFields))}
        }
        projection.put("visits",visits)
        // Android's process-state parcel is deliberately small. The current
        // exact view takes precedence over optional visit history if needed.
        if(projection.toString().length>131072)projection.remove("visits")
        if(projection.toString().length<=131072)bundle.putString(KEY,projection.toString())
    }
    fun restore(session:NexusNativeDocumentSession,bundle:Bundle?):String?{
        val profile=session.inspection.optString("profile")
        val allowed=sections[profile]?:return null
        val namespace=session.inspection.optString("namespace")
        val saved=bundle?.getString(KEY)?.let{runCatching{JSONObject(it)}.getOrNull()}?.takeIf{
            it.optString("profile")==profile&&it.optString("revision")==session.revision&&it.optString("namespace")==namespace
        }
        fun request(method:String,configure:(JSONObject)->Unit):JSONObject {
            val value=JSONObject().put("method",method).put("expected",session.revision).apply(configure)
            return JSONObject(session.runtime.request(value.toString()))
        }
        val failures=linkedSetOf<String>()
        fun optional(label:String,operation:()->Unit){try{operation()}catch(_:Exception){failures+=label}}
        fun restoreSection(section:String,tab:String?,state:JSONObject?){
            fun present(name:String)=state?.hasValue(name)==true
            fun copy(name:String,destination:JSONObject){if(present(name))destination.put(name,state!!.get(name))}
            request("viewSection"){q->q.put("section",section);if(tab!=null)q.put("atlasTab",tab)}
            if(tab=="illustrations"&&present("atlasIllustration"))request("viewSection"){
                it.put("section","atlas").put("atlasTab",tab);copy("atlasIllustration",it)
            }
            if(state==null)return
            state.optJSONObject("selected")?.takeIf{it.optString("revision")==session.revision&&
                it.optString("namespace")==namespace&&it.optString("object").isNotBlank()}?.let{selection->
                optional("selected element"){
                    val parent=state.optString("pairedParent").takeIf{it.isNotBlank()&&it!="null"&&it!=selection.optString("object")}
                    if(parent!=null)request("viewSelect"){it.put("object",parent).put("pane","representation")}
                    request("viewSelect"){q->
                        selectedFields.filterNot{it in setOf("namespace","revision")}.forEach{field->
                            if(selection.hasValue(field))q.put(field,selection.get(field))
                        }
                        if(parent!=null)q.put("pairedAsset",parent)
                        if(present("detailPane"))q.put("pane",state.get("detailPane"))
                    }
                }
            }
            if(viewFields.any(::present)||present("authoredCameraNode"))optional("model view"){request("viewMode"){q->
                viewFields.forEach{copy(it,q)}
                if(present("authoredCameraNode")){copy("authoredCameraNode",q);if(present("authoredCameraObject"))q.put("object",state.get("authoredCameraObject"))}
            }}
            if(listOf("imageZoom","imagePanX","imagePanY").any(::present))optional("illustration zoom"){
                request("viewImage"){q->listOf("imageZoom","imagePanX","imagePanY").forEach{copy(it,q)}
                    if(present("imageZoomObject"))q.put("object",state.get("imageZoomObject"))}}
            if(listOf("graphFocus","graphSearch","graphOffset").any(::present))optional("taxonomy position"){
                request("viewGraph"){q->
                    if(present("graphFocus"))q.put("focus",state.get("graphFocus"))
                    if(present("graphSearch"))q.put("search",state.get("graphSearch"))
                    if(present("graphOffset"))q.put("offset",state.get("graphOffset"))
                }}
            if(present("studyOwner")&&present("studyIndex"))optional("study position"){request("viewStudy"){q->
                q.put("object",state.get("studyOwner")).put("index",state.get("studyIndex"))
                if(present("studyMode"))q.put("mode",state.get("studyMode"))
            }}
            for(area in listOf("scroll","detailScroll","graphDetailScroll","atlasMenuScroll"))if(present(area))
                optional("scroll position"){request("viewScroll"){it.put("area",area).put("offset",state.get(area))}}
            for(field in listOf("palettePage","legendPage"))if(present(field)){
                val id=state.optJSONObject("selected")?.optString("object").orEmpty()
                if(id.isNotBlank())optional("palette position"){request("viewPalette"){it.put("object",id)
                    .put(if(field=="palettePage")"page" else field,state.get(field))}}
            }
        }
        if(profile=="K03"&&saved?.hasValue("version")==true)optional("theme version"){request("viewVersion"){it.put("version",saved.get("version"))}}
        val section=saved?.optString("section")?.let{if(profile=="K05"&&it=="voice")"grammar" else it}
            ?.takeIf{it in allowed}?:allowed.first()
        val tab=if(profile=="K01"){
            val original=saved?.optString("atlasTab")?.takeIf{it.isNotBlank()}?:bundle?.getString("nexus.atlasTab")?:"identity"
            when(original){"model"->"identity";"studies"->"illustrations";else->original}.takeIf{it in atlas}?:"identity"
        }else null
        // Seed each actual native visit before the current one. The native
        // section transition stores it under its own exact section handle.
        val visits=saved?.optJSONObject("visits")
        for(key in if(profile=="K01")atlas else allowed){
            if(key==(tab?:section))continue
            val previous=visits?.optJSONObject(key)?:continue
            optional("previous section"){restoreSection(if(tab!=null)"atlas" else key,if(tab!=null)key else null,previous)}
        }
        restoreSection(section,tab,saved)
        if(saved==null)return null
        // Restore actual paired animation transport through its signed study
        // mapping. No unrelated full media or guessed clock may replace it.
        val pair=saved.optJSONObject("animationStudyPair")
        if(pair!=null&&pair.optString("revision")==session.revision&&pair.optString("namespace")==namespace)optional("matched motion position"){
            val duration=pair.getLong("durationMs")
            require(duration>0)
            val position=saved.getLong("timeMs")%duration
            require(position>=0)
            request("viewStudy"){it.put("object",pair.getString("study")).put("index",pair.getLong("index"))
                .put("operation","animation-compare").put("command","seek").put("milliseconds",position)}
        }else if(saved.hasValue("media"))optional("playback position"){
            val id=saved.getString("media")
            val actual=request("mediaSelect"){q->q.put("object",id).put("playing",false)
                if(saved.hasValue("animation"))q.put("animation",saved.get("animation"))
                if(saved.hasValue("mediaLoop"))q.put("loop",saved.get("mediaLoop"))}
            val time=saved.optLong("timeMs",-1)
            val extent=actual.optLong("durationMs",-1)
            if(time>=0&&extent>0){
                val position=if(saved.optBoolean("mediaLoop"))time%extent else time
                require(position<extent){"Saved playback position is outside the actual retained source"}
                request("mediaSeek"){it.put("object",id).put("milliseconds",position)}
            }
        }
        if(saved.hasValue("musicOwner")&&saved.hasValue("musicPane"))optional("musical inspection"){
            val owner=saved.getString("musicOwner");val pane=saved.getString("musicPane")
            request("viewScore"){it.put("object",owner).put("operation","panel").put("panel",pane)}
            when(pane){
                "acoustics"->request("viewScore"){it.put("object",owner).put("operation","acousticChannel").put("channel",saved.optLong("musicChannel",0))}
                "score"->if(saved.hasValue("scoreStart"))request("viewScore"){it.put("object",owner).put("operation","page").put("start",saved.getLong("scoreStart"))}
                "components"->if(saved.hasValue("stemStart"))request("viewScore"){it.put("object",owner).put("operation","page").put("stemStart",saved.getLong("stemStart"))}
                else->if(saved.hasValue("musicDetailStart"))request("viewScore"){it.put("object",owner).put("operation","detailPage")
                    .put("panel",pane).put("index",saved.getLong("musicDetailStart"))}
            }
            Unit
        }
        return failures.takeIf{it.isNotEmpty()}?.joinToString(", ","Could not restore: ")
    }
}
