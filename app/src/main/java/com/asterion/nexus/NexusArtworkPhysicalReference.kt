package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Only an actually constructed, signed Theme's explicit scene, camera,
 * spectral sensor and display law can contribute this material hypothesis. */
internal object NexusArtworkPhysicalReference {
    const val SOURCE="asterion.theme-radiometric-scene/1"
    const val CHARACTER_INSTANCES="asterion.artwork-physical-character-instances/1"
    fun authored(source:JSONObject):JSONObject{val wire=JSONObject(source.getString("wire"));return if(wire.optString("schema")==CHARACTER_INSTANCES)JSONObject(wire.getString("authoredWire"))else wire}
    const val VIEW="asterion.artwork-physical-reference/1"
    const val RECEIPT="asterion.artwork-authored-radiometric-observation/1"
    const val PACKED_RESIDUAL="asterion.artwork-physical-packed-residual/1"
    const val DETAIL="asterion.artwork-authored-physical-detail/1"
    const val PARTITION="asterion.artwork-character-material-partition/1"
    const val FOUNDATION="asterion.artwork-authored-camera-foundation/1"
    const val THIN_FILM="asterion.transport-transparent-thin-film/1"
    const val ANISOTROPIC_SURFACE="asterion.transport-anisotropic-microfacet/1"
    const val PLANAR_REFRACTION="asterion.transport-planar-point-refraction/1"
    const val AREA_VISIBILITY="asterion.transport-null-area-mis/1"
    const val POINT_VISIBILITY="asterion.transport-point-null-visibility/1"
    const val TRAINED_TEXTURE="asterion.artwork-trained-texture-input/1"
    const val SUBJECT_GEOMETRY="asterion.artwork-physical-subject-geometry/1"
    const val PARENT_CONTEXT="asterion.artwork-physical-parent-context/1"
    const val VISIBILITY="asterion.transport-first-surface-agreement/1"
    private val p=NexusCorpusProtocol
    fun capture(scene:JSONObject,authority:JSONObject):JSONObject?{
        val actual=scene.optJSONObject("physicalScene")?.takeIf{it.optString("schema")==SOURCE}?:return null
        if(actual.optJSONObject("scene")==null||actual.optJSONObject("camera")==null||actual.optJSONObject("transport")?.optString("schema")!="asterion.transport/1"||actual.optJSONObject("display")==null)return null
        val wire=p.canonical(actual)
        val pin=p.copy(authority).put("physicalSourceSha256",p.digest(wire))
        return JSONObject().put("authority",pin).put("wire",wire)
    }
    private fun expectedVisibility(source:JSONObject,field:String):String=source.optString(field).ifBlank{
        authored(source).getJSONObject("transport").optString(field)
    }
    private fun verifyPlanarEvidence(row:JSONObject){
        if(row.optString("planarPointRefraction")==PLANAR_REFRACTION){
            val evidence=row.getJSONObject("planarPointRefractionEvidence")
            require(evidence.getLong("nonzeroContributionsThisStage") in 0L..evidence.getLong("verifiedConnectionsThisStage")&&!evidence.getBoolean("generalCausticsEstablished"))
            require(evidence.getBoolean("countsIncludeExecutedPilotAndProduction")&&evidence.getLong("coursePilotPaths")>=0L)
        }
    }
    private fun verifyAnisotropicEvidence(source:JSONObject,row:JSONObject){
        if(row.optString("anisotropicSurface")==ANISOTROPIC_SURFACE){
            val evidence=row.getJSONObject("anisotropicSurfaceEvidence")
            val scene=authored(source).getJSONObject("scene")
            val materials=scene.getJSONArray("materials")
            val count=(0 until materials.length()).count{materials.getJSONObject(it).has("anisotropicSurface")}
            val actualTriangles=Math.addExact(scene.getJSONArray("triangles").length().toLong(),row.optJSONObject("characterInstances")?.optLong("materializedTriangles",0L)?:0L)
            require(evidence.getInt("actualDirectionalMaterials")==count&&evidence.getLong("actualDirectionalTriangles") in 0L..actualTriangles&&
                evidence.getLong("surfaceEvaluationsThisStage")>=0L&&evidence.getBoolean("actualUvTangentFrame")&&
                evidence.getBoolean("countsIncludeExecutedPilotAndProduction")&&!evidence.getBoolean("materialIdentityInferred"))
        }
    }
    private fun verifyThinFilmEvidence(source:JSONObject,row:JSONObject){
        if(row.optString("thinFilm")==THIN_FILM){
            val evidence=row.getJSONObject("thinFilmEvidence")
            val scene=authored(source).getJSONObject("scene")
            val materials=scene.getJSONArray("materials")
            val count=(0 until materials.length()).count{materials.getJSONObject(it).has("thinFilm")}
            val actualTriangles=Math.addExact(scene.getJSONArray("triangles").length().toLong(),row.optJSONObject("characterInstances")?.optLong("materializedTriangles",0L)?:0L)
            require(evidence.getInt("actualCoatedMaterials")==count&&evidence.getLong("actualCoatedTriangles") in 0L..actualTriangles&&
                evidence.getLong("surfaceEvaluationsThisStage")>=0L&&evidence.getBoolean("actualSpectralInterference")&&
                evidence.getBoolean("countsIncludeExecutedPilotAndProduction")&&!evidence.getBoolean("materialIdentityInferred"))
        }
    }
    private fun verifyCharacterGeometry(source:JSONObject,row:JSONObject){
        val authority=source.getJSONObject("authority")
        if(authority.has("physicalGeometryWireSha256")){
            val evidence=row.getJSONObject("characterInstances")
            require(evidence.getString("schema")==CHARACTER_INSTANCES&&evidence.getString("geometryWireSha256")==authority.getString("physicalGeometryWireSha256")&&
                evidence.getInt("instances")==authority.getJSONArray("geometrySources").length()&&evidence.getLong("materializedTriangles")>0L&&
                Math.addExact(evidence.getLong("authoredVertexNormalTriangles"),evidence.getLong("unresolvedAuthoredNormalTriangles")) in 0L..evidence.getLong("materializedTriangles")&&evidence.getLong("actualUvCorners")>=0L&&
                evidence.getBoolean("exactSourceGeometry")&&!evidence.getBoolean("canonicalMutation"))
        }else require(!row.has("characterInstances"))
    }
    fun unchanged(source:JSONObject,scene:JSONObject)=scene.optJSONObject("physicalScene")?.let{p.digest(p.canonical(it))==source.getJSONObject("authority").getString("physicalSourceSha256")}==true
    fun summary(source:JSONObject):JSONObject{
        val physical=authored(source);val scene=physical.getJSONObject("scene");val camera=physical.getJSONObject("camera")
        val materials=scene.optJSONArray("materials")?:JSONArray()
        val kinds=(0 until materials.length()).mapNotNull{materials.optJSONObject(it)?.optString("kind")?.takeIf(String::isNotBlank)}.distinct().sorted()
        return JSONObject().put("schema","asterion.artwork-authored-physical-scene-summary/1").put("sourceSha256",source.getJSONObject("authority").getString("physicalSourceSha256"))
            .put("lengthUnit",scene.optString("lengthUnit")).put("spectralUnit",scene.optString("spectralUnit"))
            .put("triangles",scene.optJSONArray("triangles")?.length()?:0).put("materials",materials.length()).put("materialKinds",JSONArray(kinds))
            .put("media",scene.optJSONArray("media")?.length()?:0).put("pointLights",scene.optJSONArray("pointLights")?.length()?:0)
            .put("camera",JSONObject().also{j->for(key in listOf("position","forward","up","focalLength","sensorWidth","sensorHeight","focusDistance","apertureRadius"))camera.opt(key)?.let{j.put(key,it)}})
            .also{row->source.getJSONObject("authority").optJSONArray("geometrySources")?.let{row.put("characterGeometryState","bound-native-source").put("characterGeometrySources",it.length())}}
            .also{row->if(expectedVisibility(source,"anisotropicSurface")==ANISOTROPIC_SURFACE)
                row.put("directionalMaterialCount",(0 until materials.length()).count{materials.getJSONObject(it).has("anisotropicSurface")})}
            .also{row->if(expectedVisibility(source,"thinFilm")==THIN_FILM)
                row.put("coatedMaterialCount",(0 until materials.length()).count{materials.getJSONObject(it).has("thinFilm")})}
    }
    private fun bytes(hex:String):ByteArray{
        require(hex.length%2==0&&hex.all{it in '0'..'9'||it in 'a'..'f'})
        return ByteArray(hex.length/2){i->((hex[i*2].digitToInt(16)*16)+hex[i*2+1].digitToInt(16)).toByte()}
    }
    fun verify(source:JSONObject,result:JSONObject,revision:String,head:String,w:Int,h:Int):JSONObject{
        val auth=source.getJSONObject("authority")
        require(result.getString("schema")==VIEW&&result.getString("physicalSourceSha256")==auth.getString("physicalSourceSha256"))
        val wire=result.getString("physicalReceiptWire")
        require(p.digest(wire)==result.getString("physicalReceiptSha256"))
        val receipt=JSONObject(wire)
        verifyPlanarEvidence(receipt);verifyAnisotropicEvidence(source,receipt);verifyThinFilmEvidence(source,receipt);verifyCharacterGeometry(source,receipt)
        require(receipt.optString("pointLightVisibility")==expectedVisibility(source,"pointLightVisibility")&&receipt.optString("areaLightVisibility")==expectedVisibility(source,"areaLightVisibility")&&receipt.optString("planarPointRefraction")==expectedVisibility(source,"planarPointRefraction")&&receipt.optString("anisotropicSurface")==expectedVisibility(source,"anisotropicSurface")&&receipt.optString("thinFilm")==expectedVisibility(source,"thinFilm"))
        require(receipt.getString("schema")==RECEIPT&&p.same(receipt.getJSONObject("source"),auth)&&receipt.getString("producerRevision")==revision&&receipt.getString("artworkHead")==head&&
            receipt.getJSONArray("canvas").toString()==JSONArray(listOf(w,h)).toString()&&receipt.getString("projectionSha256")==result.getString("projectionSha256")&&
            receipt.getJSONArray("fitted").toString()==result.getJSONArray("fitted").toString()&&receipt.getBoolean("samplingComplete")&&
            receipt.getString("geometry")=="actual-authored-triangles"&&receipt.getString("empiricalAcceptance")=="pending"&&receipt.getString("artisticAcceptance")=="unreviewed")
        val tw=result.getInt("width");val th=result.getInt("height");require(tw>0&&th>0&&receipt.getJSONArray("projectionResolution").toString()==JSONArray(listOf(tw,th)).toString())
        val rgba=bytes(result.getString("rgba"));require(rgba.size==Math.multiplyExact(Math.multiplyExact(tw,th),4)&&p.hex(MessageDigest.getInstance("SHA-256").digest(rgba))==result.getString("projectionSha256"))
        return result
    }
    /** Exact camera fit shared with the native renderer. A detailed source
     * is attempted only with its actual independently authored full aperture
     * grant, not by manufacturing permission from the current device size. */
    fun fitted(source:JSONObject,w:Int,h:Int):List<Int>{
        val camera=authored(source).getJSONObject("camera")
        val ratio=camera.getDouble("sensorWidth")/camera.getDouble("sensorHeight")
        require(w>0&&h>0&&ratio.isFinite()&&ratio>0)
        val fw=if(w.toDouble()/h>ratio)kotlin.math.floor(h*ratio).coerceIn(1.0,w.toDouble()).toInt()else w
        val fh=if(w.toDouble()/h<ratio)kotlin.math.floor(w/ratio).coerceIn(1.0,h.toDouble()).toInt()else h
        return listOf((w-fw)/2,(h-fh)/2,fw,fh)
    }
    fun detailAdmitted(source:JSONObject,w:Int,h:Int):Boolean=runCatching{
        val transport=authored(source).getJSONObject("transport");val fit=fitted(source,w,h)
        val max=transport.getJSONArray("maximumExtent");val mw=max.getLong(0);val mh=max.getLong(1)
        require(mw>0&&mh>0)
        if(transport.has("maximumRasterPixels"))Math.multiplyExact(fit[2].toLong(),fit[3].toLong())<=transport.getLong("maximumRasterPixels")
        else fit[2].toLong()<=mw&&fit[3].toLong()<=mh
    }.getOrDefault(false)
    fun verifyDetail(source:JSONObject,actual:JSONObject,revision:String,head:String,seed:String,w:Int,h:Int,x:Int,y:Int,tw:Int,th:Int):JSONObject{
        verifyCharacterGeometry(source,actual)
        require(actual.optString("pointLightVisibility")==expectedVisibility(source,"pointLightVisibility")&&actual.optString("areaLightVisibility")==expectedVisibility(source,"areaLightVisibility")&&actual.optString("planarPointRefraction")==expectedVisibility(source,"planarPointRefraction")&&actual.optString("anisotropicSurface")==expectedVisibility(source,"anisotropicSurface")&&actual.optString("thinFilm")==expectedVisibility(source,"thinFilm"))
        val fit=fitted(source,w,h);val ox=maxOf(x,fit[0]);val oy=maxOf(y,fit[1]);val rx=minOf(x.toLong()+tw,fit[0].toLong()+fit[2],w.toLong());val ry=minOf(y.toLong()+th,fit[1].toLong()+fit[3],h.toLong())
        val covered=if(rx>ox&&ry>oy)Math.multiplyExact(rx-ox,ry-oy) else 0L
        require(actual.getString("schema")==DETAIL&&p.same(actual.getJSONObject("source"),source.getJSONObject("authority"))&&actual.getString("producerRevision")==revision&&actual.getString("artworkHead")==head&&
            actual.getString("seed")==seed&&actual.getJSONArray("canvas").toString()==JSONArray(listOf(w,h)).toString()&&actual.getJSONArray("window").toString()==JSONArray(listOf(x,y,tw,th)).toString()&&
            actual.getJSONArray("fittedSensor").toString()==JSONArray(fit).toString()&&actual.getLong("coveredPixels")==covered&&actual.getBoolean("samplingComplete")&&p.sha.matches(actual.getString("sourceProjectionSha256"))&&
            actual.getLong("changedLatentCells")>=0&&actual.getLong("changedLatentCodes")>=actual.getLong("changedLatentCells")&&
            (actual.getLong("changedLatentCells")==0L||actual.getBoolean("nativeSourceEncoderExecuted"))&&
            !actual.getBoolean("establishedMaterialIdentity")&&actual.getString("artisticAcceptance")=="unreviewed")
        actual.optJSONObject("packedResidual")?.let{packed->
            val observed=packed.getLong("actualObservedSamples");val changed=packed.getLong("actualChangedSamples")
            require(packed.getString("schema")==PACKED_RESIDUAL&&observed in 0L..covered&&changed in 0L..observed&&packed.getInt("packingPhase")>=1&&
                packed.getLong("additionalPhysicalRays")==0L&&!packed.getBoolean("rawSourcePixelsPasted"))
            when(packed.getString("state")){
                "actual-learned-residual"->{require(observed>0&&packed.getInt("packingPhase")>1&&x%packed.getInt("packingPhase")==0&&y%packed.getInt("packingPhase")==0)
                    val route=packed.getJSONObject("baseSpecialistRoute");require(route.getString("schema")=="asterion.explicit-specialist-route/1"&&route.getJSONArray("active").length()==0&&!route.getBoolean("competenceVerified"));packed.getBoolean("styleLuminanceOnly")}
                "no-supported-aperture","resource-deferred","head-unavailable","phase-unavailable"->require(observed==0L)
                else->error("Unknown actual physical packed residual state")
            }
        }
        if(covered>0){
            verifyPlanarEvidence(actual);verifyAnisotropicEvidence(source,actual);verifyThinFilmEvidence(source,actual)
            require(actual.getJSONArray("clip").toString()==JSONArray(listOf(ox.toLong(),oy.toLong(),rx-ox,ry-oy)).toString()&&
                actual.getJSONArray("actualSensorOrigin").toString()==JSONArray(listOf(ox-fit[0],oy-fit[1])).toString()&&actual.getJSONArray("sampleCountRange").getLong(0)>=2&&
                actual.getJSONArray("sampleCountRange").getLong(1)>=actual.getJSONArray("sampleCountRange").getLong(0))
        }else require(actual.getLong("changedLatentCells")==0L&&!actual.getBoolean("nativeSourceEncoderExecuted"))
        return actual
    }
    const val FEEDBACK="asterion.artwork-physical-appearance-observation/1"
    fun verifyFeedback(physical:JSONObject,candidate:JSONObject,actual:JSONObject,authority:JSONObject,revision:String,head:String):JSONObject{
        require(actual.getString("schema")==FEEDBACK&&p.same(actual.getJSONObject("source"),authority)&&actual.getString("producerRevision")==revision&&actual.getString("artworkHead")==head&&
            actual.getString("candidateRasterSha256")==candidate.getString("parentRasterSha256")&&actual.getString("candidateProjectionSha256")==candidate.getString("projectionSha256")&&
            actual.getString("physicalProjectionSha256")==physical.getString("projectionSha256")&&actual.getString("physicalReceiptSha256")==physical.getString("physicalReceiptSha256")&&
            p.sha.matches(actual.getString("sourceFeatureKey"))&&p.sha.matches(actual.getString("supportSha256"))&&actual.getLong("actualCommonProjectionCells")>0&&
            actual.getInt("excludedAuthoredSubjects")>=0&&!actual.getBoolean("observedMaterialIdentity")&&actual.getString("artisticAcceptance")=="unreviewed")
        val levels=actual.getJSONArray("levels");require(levels.length()>0);var previous=0
        for(i in 0 until levels.length()){
            val row=levels.getJSONObject(i);val scale=row.getInt("scale")
            require(scale>previous&&(scale and (scale-1))==0&&row.getLong("channels")>0&&row.getLong("observedBlocks")>=2&&row.getLong("observedLinks")>=0)
            require(row.getDouble("cellResidual").let{it.isFinite()&&it>=0.0}&&(row.isNull("relationResidual")||row.getDouble("relationResidual").let{it.isFinite()&&it>=0.0}));previous=scale
        }
        return actual
    }
    /** Pareto comparison of actual acquired scene-relational observations at
     * matching spatial scales and exact visible support. No general artistic
     * score, no comparison where identity/camera/producer/support changed. */
    fun compareFeedback(a:JSONObject?,b:JSONObject?):Int?{
        if(a==null||b==null||a.getString("sourceFeatureKey")!=b.getString("sourceFeatureKey")||a.getString("supportSha256")!=b.getString("supportSha256"))return null
        val aa=a.getJSONArray("levels");val zz=b.getJSONArray("levels");if(aa.length()!=zz.length()||aa.length()==0)return null
        var gain=false;var loss=false
        for(i in 0 until aa.length()){
            val x=aa.getJSONObject(i);val y=zz.getJSONObject(i)
            if(listOf("scale","channels","observedBlocks","observedLinks").any{x.getLong(it)!=y.getLong(it)})return null
            for(key in listOf("cellResidual","relationResidual")){
                if(x.isNull(key)||y.isNull(key)){if(x.isNull(key)!=y.isNull(key))return null;continue}
                val u=x.getDouble(key);val v=y.getDouble(key)
                if(u+1e-8<v)gain=true else if(v+1e-8<u)loss=true
            }
        }
        return when{gain&&!loss->-1;loss&&!gain->1;!gain&&!loss->0;else->null}
    }
    fun verifyApplied(view:JSONObject,actual:JSONObject,authority:JSONObject){
        require(actual.getString("schema")==RECEIPT&&actual.getString("projectionSha256")==view.getString("projectionSha256")&&
            actual.getString("physicalReceiptSha256")==view.getString("physicalReceiptSha256")&&p.same(actual.getJSONObject("source"),authority)&&
            actual.getBoolean("samplingComplete")&&actual.getString("artisticAcceptance")=="unreviewed")
    }
}
