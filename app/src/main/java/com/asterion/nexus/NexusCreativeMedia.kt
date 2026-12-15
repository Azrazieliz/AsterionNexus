package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.nio.charset.CodingErrorAction
import java.util.zip.CRC32
import java.util.zip.Inflater

/** Whitelist the product's actual portable formats; neither a file name,
 * MIME type, native preview nor a successful request is proof of format. */
internal object NexusCreativeMedia {
    private val p=NexusCorpusProtocol
    data class Asset(val file:File,val sha:String,val mime:String,val format:JSONObject,val detail:JSONObject)
    private val pins=listOf("profile","namespace","sha256","revision","manifestChunk")
    fun mime(profile:String)=when(profile){
        "E01","E02"->"image/png"
        "E03"->"model/gltf-binary"
        "E04"->"video/quicktime"
        "E05","E06"->"audio/wav"
        "E07"->"text/plain"
        else->error("Unsupported specialist export")
    }
    fun picker(profile:String)=if(profile=="E04")"image/apng" else mime(profile)
    fun type(profile:String)="asset."+profile

    /** Same inventory on the signed request and measured output. Reject
     * unsupported fields before offering a workspace, not after production. */
    internal fun format(profile:String,values:JSONObject):JSONObject{
        fun valid(field:String)=(values.get(field) as Int).also{require(it>0)}
        val row=JSONObject().put("format",mime(profile))
        when(profile){
            "E01","E02"->row.put("width",valid("width")).put("height",valid("height"))
                .put("color","unprofiled-rgba8").put("scale","native-pixels")
            "E03"->row.put("version","2.0").put("unit","meter").put("axes","RH +X right +Y up -Z view")
                .put("topology","triangles").put("lod",0).put("skin",false).put("morph",false).put("collision",false)
                .put("textureWidth",valid("textureWidth")).put("textureHeight",valid("textureHeight")).put("uv","TEXCOORD_0")
                .apply{
                    if(values.opt("skin")==true){
                        val joints=valid("joints").also{require(it<=65536)}
                        put("skin",true).put("material","metallic-roughness+baseColor").put("color","sRGB-rgba8")
                            .put("rig","e03.pivot-skin/1").put("joints",joints).put("weightSets",(joints+3)/4)
                            .put("retarget","preserve-palette")
                    }else put("material","baked-display-baseColor").put("color","unprofiled-rgba8")
                }
            "E04"->if(values.opt("format")==NexusAnimationRigClip.MIME)return NexusControlRigClip.constraints(values)
                else row.put("width",valid("width")).put("height",valid("height")).put("fps",valid("fps"))
                    .put("codec","png+sowt").put("channels",2).put("sampleRate",valid("sampleRate"))
            "E05","E06"->row.put("sampleRate",valid("sampleRate")).put("channels",valid("channels").also{require(it<=2)})
                .put("encoding","pcm24le").put("loop",false)
            "E07"->row.put("encoding","UTF-8").put("locale","unverified").put("markup","plain")
        }
        return row
    }

    /** CRC, exact inflated extent, no metadata or private ancillary chunks.
     * This narrow profile matches the progressive canvas writer. */
    fun png(input:DataInputStream,width:Int,height:Int,signal:()->Unit){
        require(width>0&&height>0&&width.toLong()*height<=Int.MAX_VALUE/4)
        require(input.readLong()==-8552249625308161526L)
        val stride=1L+4L*width
        val extent=stride*height
        val encoded=ByteArray(65536);val decoded=ByteArray(32768)
        val inflater=Inflater()
        try{
            var first=true;var count=0L
            while(true){
                signal()
                val size=input.readInt()
                val tag=ByteArray(4).also{input.readFully(it)}
                require(size in 0..encoded.size)
                input.readFully(encoded,0,size)
                val crc=CRC32().apply{update(tag);update(encoded,0,size)}
                require(input.readInt()==crc.value.toInt())
                when(String(tag,Charsets.US_ASCII)){
                    "IHDR"->{
                        require(first&&size==13)
                        val data=java.nio.ByteBuffer.wrap(encoded)
                        require(data.int==width&&data.int==height&&encoded.copyOfRange(8,13).contentEquals(byteArrayOf(8,6,0,0,0)))
                        first=false
                    }
                    "IDAT"->{
                        require(!first&&size>0&&!inflater.finished()&&inflater.needsInput())
                        inflater.setInput(encoded,0,size)
                        while(!inflater.finished()){
                            signal()
                            val n=inflater.inflate(decoded)
                            if(n==0){require(inflater.needsInput()||inflater.finished());break}
                            require(count+n<=extent)
                            var start=(stride-count%stride)%stride
                            while(start<n){
                                require(decoded[start.toInt()]==0.toByte())
                                start+=stride
                            }
                            count+=n
                        }
                        require(inflater.remaining==0)
                    }
                    "IEND"->{require(size==0&&count==extent&&inflater.finished());break}
                    else->error("Unsupported image metadata or compression")
                }
            }
        }finally{inflater.end()}
    }
    internal fun dependencies(array:JSONArray)=JSONArray().apply{
        for(i in 0 until array.length()){
            val item=array.getJSONObject(i)
            require(p.uuid.matches(item.getString("namespace"))&&item.getString("profile").matches(Regex("K0[1-7]")))
            require(listOf("sha256","revision","manifestChunk").all{p.sha.matches(item.getString(it))})
            put(JSONObject().apply{for(k in pins)put(k,item.getString(k))})
        }
    }
    private fun sourcePin(item:NexusIntegratedResults.Saved)=JSONObject()
        .put("profile",item.profile).put("namespace",item.namespace)
        .put("revision",item.revision).put("sha256",item.producer)

    private fun wave(native:JSONObject,sound:E04Sound):JSONObject{
        val detail=JSONObject().put("samples",sound.samples).put("sourceTick","1/sampleRate")
        if(sound.profile=="E05"){
            val bars=native.getInt("bars");val beats=native.getInt("beats");val bpm=native.getInt("bpm")
            val sections=native.getJSONArray("plan").length()
            require(sections>0&&bars>0&&bars%sections==0&&beats>0&&bpm>0)
            val times=JSONArray()
            for(i in 0..sections){
                val ticks=Math.multiplyExact(Math.multiplyExact((bars/sections).toLong()*i,beats.toLong()),60L*sound.rate)
                times.put(Math.addExact(ticks,bpm/2L)/bpm)
            }
            require(times.getLong(sections)==sound.samples.toLong())
            detail.put("bars",bars).put("beatsPerBar",beats).put("bpm",bpm)
                .put("sectionBoundaries",times).put("knowledge",dependencies(native.getJSONArray("rules")))
        }else{
            val phrases=native.getJSONArray("phrases")
            val regions=JSONArray();var stop=0
            for(i in 0 until phrases.length()){
                val phrase=phrases.getJSONObject(i)
                val first=phrase.getInt("startFrame")
                val length=phrase.getJSONObject("timeline").getInt("end")
                require(first>=stop&&length>0)
                stop=Math.addExact(first,length)
                regions.put(JSONObject().put("first",first).put("end",stop))
            }
            require(stop==sound.samples)
            detail.put("phraseSamples",regions).put("knowledge",dependencies(native.getJSONArray("knowledge")))
        }
        return detail
    }
    fun examine(c:Context,selection:NexusIntegratedResults.Saved,project:String,signal:CancellationSignal):Asset{
        val files=NexusIntegratedResults
        val (saved,file)=files.resolve(c,files.uri(c,selection))
        require(saved==selection&&project.isNotBlank()&&saved.project==project&&saved.mime==picker(saved.profile))
        require(saved.bytes in 1..NexusControlSources.MAX_BYTES&&p.uuid.matches(saved.namespace)&&
            p.sha.matches(saved.revision)&&p.sha.matches(saved.producer))
        files.verify(file,saved,signal)
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.canonicalFile==receipt&&receipt.length() in 1..8L*1024*1024)
        val row=JSONObject(receipt.readText())
        require(row.getString("id")==saved.id&&row.getString("project")==project&&row.getString("profile")==saved.profile&&
            row.getString("revision")==saved.revision&&row.getString("executableSha256")==saved.producer)
        val native=row.getJSONObject("nativeResult")
        val mime=mime(saved.profile)
        val measured=JSONObject()
        val detail=JSONObject().put("producer",sourcePin(saved))
        var physical=file;var sha=saved.sha
        when(saved.profile){
            "E01","E02"->{
                require(native.getString("schema")=="nexus.progressive-canvas/6"&&
                    native.getString("revision")==saved.revision&&native.getString("executable")==saved.producer)
                val w=native.getInt("width");val h=native.getInt("height")
                DataInputStream(file.inputStream().buffered()).use{input->
                    png(input,w,h){signal.throwIfCanceled()};require(input.read()==-1)
                }
                measured.put("width",w).put("height",h)
                detail.put("knowledge",dependencies(native.getJSONArray("rules")))
                if(native.has("source"))detail.put("editedSource",native.getString("source").also{require(p.sha.matches(it))})
            }
            "E03"->{
                if(native.has("geometryExchange")){
                    val rig=NexusCreativeRig.approve(native,saved)
                    return Asset(file,rig.sha,mime,rig.format,rig.detail)
                }
                require(native.getString("revision")==saved.revision&&native.getString("executable")==saved.producer)
                val view=NexusCreativeSurface.inspect(file,saved.sha,native){signal.throwIfCanceled()}
                for(k in view.format.keys())measured.put(k,view.format.get(k))
                detail.put("surface",view.detail)
                sha=view.digest(file){signal.throwIfCanceled()}
            }
            "E05","E06"->{
                val sound=E04Sound.approve(c,saved,signal)
                measured.put("sampleRate",sound.rate).put("channels",sound.channels)
                detail.put("timing",wave(native,sound))
            }
            "E07"->{
                val utf8=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                var letters=0L
                java.io.InputStreamReader(file.inputStream(),utf8).use{reader->
                    val block=CharArray(4096)
                    while(true){
                        signal.throwIfCanceled()
                        val n=reader.read(block);if(n<0)break
                        for(i in 0 until n)require(!block[i].isISOControl()||block[i] in "\t\r\n")
                        letters+=n
                    }
                }
                require(letters>0)
                detail.put("utf16Units",letters)
                if(native.optString("schema")==NexusWritingSequence.SCHEMA){
                    detail.put("knowledge",dependencies(native.getJSONArray("knowledge")))
                    detail.put("writing",NexusAnimationWriting.index(native,saved))
                }else detail.put("dependencyCoverage","retained Writing edition only; no reusable inference dependency claimed")
            }
            "E04"->{
                val pin=NexusIntegratedExecutables.retainedBinding(c,"E04",saved.producer)
                val result=files.sequence(c,pin,native.getString("plan"))
                require(result.saved.sha==saved.sha&&result.take.project==project&&result.saved.id==saved.id)
                physical=NexusAnimationMovie.verified(NexusAnimationTakes.base(c,pin),result,signal)
                val movie=result.record.getJSONObject("movie")
                sha=movie.getString("sha256")
                measured.put("width",result.codec.w).put("height",result.codec.h).put("fps",result.codec.fps)
                    .put("sampleRate",movie.getInt("rate"))
                val tracks=JSONArray()
                if(result.take.shotMotion){
                    require(result.record.get("motionClock")==E04Take.MOTION_CLOCK)
                    detail.put("motionClock",E04Take.MOTION_CLOCK)
                }
                for(cue in result.take.cues){
                    val item=cue.place(result.codec.count,result.codec.fps,result.take.mixRate).json()
                    item.getJSONObject("sound").apply{remove("result");remove("file")}
                    tracks.put(item)
                }
                val cuts=JSONArray()
                fun redact(art:E04Artwork?)=art?.json()?.apply{remove("result");remove("file")}
                for((index,shot) in result.take.shots.withIndex()){
                    val cut=JSONObject().put("id",shot.id).put("frames",shot.frames).put("from",JSONArray(shot.from))
                        .put("to",JSONArray(shot.to)).put("ease",shot.ease)
                        .apply{if(shot.cameraKeys.isNotEmpty())put("cameraKeys",JSONArray(shot.cameraKeys.map{it.json()}))}
                        .put("focus",shot.focus)
                        .put("keyIn",redact(shot.keyIn)).put("keyOut",redact(shot.keyOut))
                    if(shot.drawings.isNotEmpty()){
                        val source=result.record.getJSONArray("shotEvidence").getJSONObject(index)
                        cut.put("drawings",JSONArray(shot.drawings.map{it.json(publicView=true)}))
                            .put("drawingPlates",NexusAnimationKeys.verified(shot,source))
                    }
                    if(shot.layers.isNotEmpty()){
                        val evidence=result.record.getJSONArray("shotEvidence").getJSONObject(index).getJSONArray("stage")
                        require(evidence.length()==shot.layers.size)
                        cut.put("layers",JSONArray(shot.layers.map{it.json(publicView=true)}))
                        cut.put("projection",E04Stage.SCHEMA)
                        cut.put("visibility",JSONArray().apply{
                            for((j,layer) in shot.layers.withIndex()){
                                val row=evidence.getJSONObject(j)
                                require(row.getString("id")==layer.id&&p.sha.matches(row.getString("plate")))
                                require(row.has("swing")== (layer.joint?.swing!=null))
                                put(JSONObject().put("id",layer.id).put("plate",row.getString("plate"))
                                    .put("joint",layer.joint?.let{link->
                                        E04JointWitness.verified(row.getJSONObject("joint"),link.parent,shot.frames)
                                    })
                                    .put("swing",layer.joint?.swing?.verified(row,result.take.fps,shot.frames))
                                    .put("pulse",layer.pulse?.verified(row,shot.frames,result.take.cues))
                                    .put("sampled",row.getLong("sampled")).put("unblocked",row.getLong("unblocked")))
                            }
                        })
                    }
                    result.record.getJSONArray("shotEvidence").getJSONObject(index).optJSONObject("repair")?.let{guard->
                        cut.put("repair",NexusAnimationRepair.summary(guard,shot.frames))
                            .put("visibilityScope","candidate-before-protection")
                    }
                    shot.writing?.let{selection->
                        val evidence=result.record.getJSONArray("shotEvidence").getJSONObject(index).getJSONObject("writing")
                        cut.put("writing",NexusAnimationWriting.publish(selection,evidence))
                    }
                    shot.surface?.let{mesh->
                        val facts=result.record.getJSONArray("shotEvidence").getJSONObject(index).getJSONObject("surface")
                        require(facts.getString("id")==mesh.id&&facts.getString("sha256")==mesh.sha)
                        val geometry=facts.getJSONObject("geometry")
                        val surface=mesh.json(publicView=true)
                        if(mesh.skin==null){
                            // Stereo exports redact the private GLB JSON.
                            // Join the three invariant binary spans instead.
                            surface.remove("sha256");surface.remove("bytes")
                            for(field in listOf("vertexSha256","indexSha256","pngSha256")){
                                val hash=geometry.getString(field);require(p.sha.matches(hash))
                                surface.put(field,hash)
                            }
                        }else surface.put("skinEvidence",mesh.skin.publication(facts,mesh.followVertex,shot.frames))
                        for(field in listOf("texturePlate","depthWindowsDigest")){
                            val hash=facts.getString(field);require(p.sha.matches(hash))
                            surface.put(field,hash)
                        }
                        val sampled=facts.getLong("sampled");val visible=facts.getLong("unblocked")
                        require(sampled>=0&&visible in 0..sampled)
                        surface.put("sampled",sampled).put("unblocked",visible)
                            .put("sourceSpace","E03 meters, +Y up, -Z view").put("shotSpace","X right, Y down, +Z view")
                            .put("placement","center XYZ, diagonal span, pitch yaw roll degrees; rotate X then Y then Z")
                        cut.put("projection",mesh.projection).put("surface",surface)
                    }
                    cuts.put(cut)
                }
                detail.put("plan",result.record.getString("plan")).put("frames",result.codec.count).put("cuts",cuts)
                    .put("appearance",redact(result.take.reference)).put("knowledge",dependencies(native.getJSONArray("knowledge")))
                    .put("audioCues",tracks).put("pictureDigest",movie.getString("pictureSamplesSha256"))
                    .put("pcmDigest",movie.getString("pcmSha256")).put("indexDigest",movie.getString("indexSha256"))
            }
        }
        require(physical.length() in 1..NexusControlSources.MAX_BYTES)
        return Asset(physical,sha,mime,format(saved.profile,measured),detail)
    }
}
