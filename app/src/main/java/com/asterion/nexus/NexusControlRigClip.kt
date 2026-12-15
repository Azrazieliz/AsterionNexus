package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File

/** A narrow second E04 asset representation. It is part of the same signed
 * issue-19 request/response pair, never an alternate creation endpoint. */
internal object NexusControlRigClip{
    const val TYPE="asset.E04.motion"
    private val p=NexusCorpusProtocol
    private val clips=NexusAnimationRigClip
    private val media=NexusCreativeMedia
    fun requested(body:JSONObject)=body.get("profile")=="E04"&&body.getJSONObject("constraints").get("format")==clips.MIME
    fun constraints(values:JSONObject):JSONObject{
        fun natural(name:String,max:Int)=(values.get(name) as Int).also{require(it in 1..max)}
        val shape=media.format("E03",values)
        require(shape.get("skin")==true)
        val frames=natural("frames",Int.MAX_VALUE-1)
        require(frames>1)
        shape.put("motion","e04.local-pivots/1").put("interpolation","STEP").put("clock","binary32-seconds")
            .put("loop",false).put("frames",frames).put("fps",natural("fps",65535))
            .put("shot",(values.get("shot") as String).also{require(p.uuid.matches(it))})
        if(values.opt("morph")==true)shape.put("morph",true).put("targetCount",1)
            .put("targetAttributes","POSITION+NORMAL").put("shape","e04.rest-sculpt/1")
        if(values.has("cueDelivery")){
            require(shape.get("morph")==true)
            shape.put("shapeTiming","e04.cue-energy/1")
                .put("cue",(values.get("cue") as String).also{require(p.uuid.matches(it))})
            for(name in listOf("cueDelivery","cueSourceSha256"))
                shape.put(name,(values.get(name) as String).also{require(p.sha.matches(it))})
        }
        for(name in listOf("sourceDelivery","sourceSha256","paletteSha256")){
            shape.put(name,(values.get(name) as String).also{require(p.sha.matches(it))})
        }
        return shape
    }
    /** The motion slot can have a new name, but never a different project,
     * engine target, licence or source. The earlier read has not been renewed. */
    fun requireSource(request:JSONObject,issuer:String,prior:JSONObject){
        val source=prior.getJSONObject("brief")
        val shape=request.getJSONObject("constraints")
        val tech=prior.getJSONObject("technical")
        require(requested(request)&&prior.get("issuer")==issuer&&source.get("profile")=="E03"&&
            p.same(shape,constraints(shape))&&prior.get("sha256")==shape.get("sourceSha256")&&tech.get("skin")==true&&
            p.same(tech,media.format("E03",shape))&&p.same(tech,source.getJSONObject("constraints"))&&
            prior.getJSONObject("dependencies").getJSONObject("surface").get("paletteSha256")==shape.get("paletteSha256"))
        for(field in listOf("owner","signer","scope","project","engine","engineVersion","target","usage","license"))
            require(request.get(field)==source.get(field))
        require(request.get("slot")!=source.get("slot"))
    }

    fun requireCue(request:JSONObject,issuer:String,prior:JSONObject){
        val source=prior.getJSONObject("brief")
        val shape=request.getJSONObject("constraints")
        val tech=prior.getJSONObject("technical")
        require(requested(request)&&shape.has("cueDelivery")&&p.same(shape,constraints(shape))&&prior.get("issuer")==issuer&&
            prior.get("sha256")==shape.get("cueSourceSha256")&&source.getString("profile") in setOf("E05","E06")&&
            tech.get("format")=="audio/wav"&&p.same(tech,source.getJSONObject("constraints"))&&
            p.same(tech,media.format(source.getString("profile"),tech)))
        for(field in listOf("owner","signer","scope","project","engine","engineVersion","target","usage","license"))
            require(request.get(field)==source.get(field))
        require(request.get("slot")!=source.get("slot"))
    }

    fun select(c:Context,request:JSONObject,item:NexusIntegratedResults.Saved,local:String,signal:CancellationSignal,
               source:NexusControlAssets.Selected,cue:NexusControlAssets.Selected?):NexusCreativeMedia.Asset{
        val shape=request.getJSONObject("constraints")
        val shot=shape.getString("shot")
        val files=NexusIntegratedResults
        val (saved,file)=files.resolve(c,files.uri(c,item))
        require(saved==item&&saved.profile=="E04"&&saved.project==local&&saved.mime=="image/apng")
        val record=File(file.parentFile,"receipt.json")
        require(record.isFile&&record.canonicalFile==record&&record.length() in 1..8L*1024*1024)
        val plan=JSONObject(record.readText()).getJSONObject("nativeResult").getString("plan")
        val pin=NexusIntegratedExecutables.retainedBinding(c,"E04",saved.producer)
        val result=files.sequence(c,pin,plan)
        require(result.saved==saved)
        val cut=result.take.shots.single{it.id==shot}
        val model=checkNotNull(cut.surface)
        require(model.motionMap==null){"This motion transfer is private to the project."}
        val rig=checkNotNull(model.skin)
        val prior=source.saved
        require(prior.id==model.result&&prior.file==model.file&&prior.project==local&&prior.bytes==model.size&&
            prior.sha==model.sha&&prior.producer==model.producer&&prior.namespace==model.namespace&&prior.revision==model.revision)
        val clip=clips.open(c,pin,plan,shot,signal)
        val fact=clip.receipt
        val binding=fact.getJSONObject("binding")
        require(clip.bytes in 1..NexusControlSources.MAX_BYTES&&binding.get("sourceSha256")==source.output.sha&&
            binding.get("paletteSha256")==rig.palette&&binding.get("picture")==saved.sha&&binding.get("asset")==model.id)
        val actual=p.copy(source.output.format).put("sourceDelivery",shape.getString("sourceDelivery"))
            .put("sourceSha256",source.output.sha).put("paletteSha256",rig.palette)
            .put("fps",result.take.fps).put("frames",cut.frames).put("shot",shot).put("morph",rig.morph!=null)
        val response=rig.morph?.response
        require((cue!=null)==(response!=null))
        if(response!=null){
            val sound=result.take.cues.single{it.id==response.cue}.sound
            val pcm=checkNotNull(cue).saved
            require(pcm.profile==sound.profile&&pcm.project==local&&pcm.sha==sound.sha&&pcm.bytes==sound.bytes&&
                pcm.id==sound.result&&pcm.file==sound.file&&pcm.namespace==sound.namespace&&
                pcm.producer==sound.producer&&pcm.revision==sound.revision)
            actual.put("cue",response.cue).put("cueSourceSha256",sound.sha).put("cueDelivery",shape.getString("cueDelivery"))
        }
        val format=constraints(actual)
        require(p.same(format,shape)&&fact.getLong("samples")==cut.frames+1L)
        // BIN is identical up to the newly appended lanes. Texture disclosure
        // must point into the delivered animated GLB, not the source path.
        val parent=source.output.detail.getJSONObject("surface")
        val png=Math.addExact(fact.getLong("binaryStart"),parent.getLong("pngOffset")-parent.getLong("positionOffset"))
        require(png>=0&&Math.addExact(png,parent.getLong("pngBytes"))<=fact.getLong("clockStart"))
        val surface=JSONObject().put("pngOffset",png).put("pngBytes",parent.getLong("pngBytes"))
            .put("pngSha256",parent.getString("pngSha256"))
        val detail=JSONObject().put("surface",surface).put("clipBinding",p.digest(binding)).put("plan",plan)
            .put("producer",JSONObject().put("profile","E04").put("namespace",pin.namespace)
                .put("sha256",pin.sha).put("revision",pin.revision))
            .put("knowledge",media.dependencies(result.record.getJSONArray("knowledge")))
            .put("sourceProducer",source.output.detail.getJSONObject("producer"))
            .put("sourceOperation",source.output.detail.getString("operationDigest"))
            .put("sourceKnowledge",source.output.detail.getJSONArray("knowledge"))
            .put("curves",rig.json()).put("asset",model.id).put("cutEvidence",binding.getString("cutEvidence"))
        for(field in listOf("scope","targets","binaryStart","clockStart","samples","clipSpace","clock","headerSha256")){
            detail.put(field,fact.get(field))
        }
        if(rig.morph!=null){
            val morph=fact.getJSONObject("morph")
            require(morph.get("type")=="POSITION+NORMAL"&&morph.getInt("vertices")==parent.getInt("vertices")&&
                morph.getLong("normalStart")+12L*morph.getInt("vertices")==clip.bytes)
            detail.put("morph",morph)
                .put("shapeImport","Keep target 0 and sample its STEP weight before skinning. Normalize the morphed and transformed normals.")
        }
        detail.put("import","Keep every influence set and local transform; sample STEP once per original frame. No world placement, contact correction, retargeting, camera, sound or lighting.")
        return NexusCreativeMedia.Asset(clip.file,clip.sha,clips.MIME,format,detail)
    }
}
