package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/**
 * Bind only previously delivered manifest addresses. A requested reference
 * cannot denote a local file, generated-content URI, imported voice, package
 * of weights or canonical record. Actual joins live in NexusControlAssets.
 */
internal class NexusControlStaging private constructor(
    val assets:Map<String,JSONObject>,val uses:List<JSONObject>,val timed:Boolean,val projection:String,
    private val transport:Boolean
){
    data class Input(val result:NexusIntegratedResults.Saved,val technical:JSONObject,val writing:JSONObject?=null,
                     val paletteSha256:String?=null)
    fun constraints()=NexusControlCreativeBrief.constraints()
        .put("editable","nexus.e04-shot-list/2")
        .put("projection",projection)
        .put("format",if(timed)"video/quicktime" else "image/apng")
        .put("playCount",if(timed)null else 1)
        .put("audio",if(timed)"sowt-stereo-max-source-or-48000" else "none")
        .apply{if(transport)put("drawingTransport",E04Transport.SCHEMA)}
        .apply{if(uses.any{it.get("kind")=="layer"&&it.getJSONObject("parameters").has("hold")})
            put("planarHold",E04Hold.SCHEMA)}
        .apply{if(timed)put("pictures","full-rgba8-png")}

    /** Resolve the public joins into one private E04Take. No fork of
     * projection, mixing, revision protection or learned generation. */
    fun applyTo(base:E04Take,inputs:Map<String,Input>):E04Take{
        require(assets.keys==inputs.keys)
        val cuts=base.shots.toMutableList()
        val positions=cuts.withIndex().associate{it.value.id to it.index}
        var reference:E04Artwork?=null
        val cues=mutableListOf<E04Cue>()
        for(use in uses){
            val key=use.getString("delivery")
            val asset=assets.getValue(key)
            val binding=inputs.getValue(key)
            val pin=binding.result
            require(pin.project==base.project&&pin.profile==asset.getString("profile")&&
                pin.mime==NexusCreativeMedia.picker(pin.profile)&&binding.technical.get("format")==pin.mime)
            // E03 exports replace the private GLB JSON; the public SHA
            // belongs to the prior receipt and not the local source.
            if(pin.profile!="E03"||binding.technical.opt("skin")==true)require(pin.sha==asset.getString("sha256"))
            fun art()=E04Artwork(pin.profile,pin.id,pin.file,pin.bytes,pin.sha,pin.namespace,pin.producer,pin.revision)
            val kind=use.getString("kind")
            if(kind=="reference"){
                require(reference==null)
                reference=art()
                continue
            }
            val params=use.optJSONObject("parameters")
            if(kind=="cue"){
                val rate=binding.technical.getInt("sampleRate")
                val channels=binding.technical.getInt("channels")
                require(channels in 1..2)
                val sound=E04Sound(pin.profile,pin.id,pin.file,pin.sha,pin.bytes,pin.namespace,pin.revision,pin.producer,
                    rate,channels,Math.toIntExact((pin.bytes-44)/(3*channels)))
                val row=p.copy(checkNotNull(params)).put("sound",sound.json())
                val cue=E04Cue.read(row)
                require(p.same(row,cue.json()))
                cues.add(cue)
                continue
            }
            val index=positions.getValue(use.getString("shot"))
            val shot=cuts[index]
            cuts[index]=when(kind){
                "writing"->{
                    require(shot.writing==null)
                    val index=requireNotNull(binding.writing){"A sectioned Writing delivery is required"}
                    shot.copy(writing=E04Writing.select(pin,index,checkNotNull(params).getInt("section")))
                }
                "opening"->{require(shot.keyIn==null);shot.copy(keyIn=art())}
                "closing"->{require(shot.keyOut==null);shot.copy(keyOut=art())}
                "drawing"->{
                    val keyframe=E04Drawing(checkNotNull(params).getInt("frame"),art())
                    shot.copy(drawings=shot.drawings+keyframe)
                }
                "layer"->{
                    val row=p.copy(checkNotNull(params)).put("art",art().json())
                    val layer=E04Layer.read(row)
                    require(p.same(row,layer.json()))
                    shot.copy(layers=shot.layers+layer)
                }
                "surface"->{
                    val skinned=binding.technical.opt("skin")==true
                    require(shot.surface==null)
                    val row=p.copy(checkNotNull(params)).put("profile","E03").put("result",pin.id)
                        .put("file",pin.file).put("namespace",pin.namespace).put("sha256",pin.sha).put("bytes",pin.bytes)
                        .put("producer",pin.producer).put("revision",pin.revision)
                    val surface=E04Surface.read(row)
                    require(p.same(row,surface.json())&&(surface.skin!=null)==skinned)
                    if(surface.skin!=null){
                        require(binding.technical.get("rig")=="e03.pivot-skin/1"&&
                            surface.skin.joints==binding.technical.getInt("joints")&&
                            surface.skin.palette==binding.paletteSha256){"Match the exact delivered E03 joint palette"}
                    }
                    shot.copy(surface=surface)
                }
                else->error("Unsupported placement")
            }
        }
        return base.copy(shots=cuts,cues=cues,reference=reference).also{it.check()}
    }

    companion object{
        private val p=NexusCorpusProtocol
        private val profiles=mapOf("opening" to setOf("E01","E02"),"closing" to setOf("E01","E02"),
            "reference" to setOf("E01","E02"),"layer" to setOf("E01","E02"),"drawing" to setOf("E01","E02"),
            "surface" to setOf("E03"),"cue" to setOf("E05","E06"),"writing" to setOf("E07"))
        fun parse(body:JSONObject,shots:List<E04Shot>):NexusControlStaging=with(NexusControlCreativeBrief){
            val rows=body.getJSONArray("assets")
            val assets=linkedMapOf<String,JSONObject>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                row.fields("delivery","sha256","profile","slot","revision","license","provenance","scope")
                for(name in listOf("delivery","sha256"))require(p.sha.matches(row.clean(name)))
                require(p.uuid.matches(row.clean("slot"))&&row.get("revision") is Int&&row.getInt("revision")>=1)
                require(row.get("scope")=="condition-this-sequence-only")
                row.clean("license");row.clean("provenance");row.clean("profile")
                require(assets.put(row.getString("delivery"),row)==null)
            }
            require(assets.isNotEmpty()||shots.any{it.cameraKeys.isNotEmpty()}||body.opt("motionClock")==E04Take.MOTION_CLOCK)
            val places=body.getJSONArray("placements")
            val valid=shots.mapTo(hashSetOf()){it.id}
            val used=hashSetOf<String>()
            val uses=List(places.length()){index->
                val row=places.getJSONObject(index)
                val key=row.clean("delivery")
                val kind=row.clean("kind")
                require(assets.getValue(key).getString("profile") in profiles.getValue(kind))
                used.add(key)
                val names=mutableListOf("delivery","kind")
                if(kind!="cue"&&kind!="reference"){
                    names.add("shot");require(row.clean("shot") in valid)
                }
                if(kind=="writing"){
                    names.add("parameters")
                    val params=row.getJSONObject("parameters")
                    params.fields("section")
                    require(params.get("section") is Int&&params.getInt("section")>0)
                }
                if(kind=="drawing"){
                    names.add("parameters")
                    val params=row.getJSONObject("parameters")
                    params.fields("frame")
                    require(params.get("frame") is Int&&params.getInt("frame")>0)
                }
                if(kind=="layer"||kind=="surface"||kind=="cue"){
                    names.add("parameters")
                    val params=row.getJSONObject("parameters")
                    require(p.uuid.matches(params.clean("id")))
                    when(kind){
                        "layer"->{
                            params.fields("id","role","origin","blend","ease","path","matte",
                                *listOf("joint","pulse","hold").filter{params.has(it)}.toTypedArray())
                            if(params.has("hold")){
                                val hold=E04Hold.read(params.getJSONObject("hold"))
                                require(params.get("role")=="prop"&&!params.has("joint")&&!hold.uses(params.getString("id")))
                            }
                        }
                        "surface"->params.fields("id","from","to","ease",
                            *listOf("keys","plantLowPoint","checkSupport","skin","followVertex").filter{params.has(it)}.toTypedArray())
                        "cue"->params.fields("id","role","frame","start","end","gain",
                            *listOf("fadeInSamples","fadeOutSamples").filter{params.has(it)}.toTypedArray())
                    }
                }
                row.fields(*names.toTypedArray())
                row
            }
            require(used==assets.keys){"Every dependency must have an explicit use"}
            for(cut in shots)if(cut.focus!=null)require(uses.count{
                it.get("kind")=="layer"&&it.get("shot")==cut.id&&it.getJSONObject("parameters").get("id")==cut.focus
            }==1){"A tracked subject must be a unique placed layer in the same shot"}
            val mode=when{
                uses.any{it.get("kind")=="surface"&&it.getJSONObject("parameters").has("skin")}->E04Rig.PROJECTION
                uses.any{it.get("kind")=="surface"}->NexusAnimationSurface.SCHEMA
                uses.any{it.get("kind")=="layer"}->E04Stage.SCHEMA
                else->"perspective-z0-plane/1"
            }
            NexusControlStaging(assets,uses,uses.any{it.get("kind")=="cue"},mode,shots.any{it.transport!=null})
        }
    }
}
