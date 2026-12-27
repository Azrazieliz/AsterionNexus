package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import org.asterion.runtime.NativePackage

/** Signed K01 identity anchor and actual original custody views, native full
 * source projection; no inferred camera, external model or canonical rewrite. */
internal object NexusGeometryReferenceViews {
    private val p=NexusCorpusProtocol
    data class Original(val resource:String,val digest:String,val bytes:Long,val mime:String,val canonical:Boolean)
    private fun codec(mime:String)=when(mime){"image/png"->"png";"image/jpeg"->"jpeg";"image/webp"->"webp";"image/tiff"->"tiff";"image/x-ms-bmp","image/bmp"->"bmp";else->null}
    private class Reader(val native:NativePackage,val pin:NexusPrivateReviewSource.Binding,val row:JSONObject){
        fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op).put("namespace",pin.namespace).put("revision",pin.revision)
        fun get(id:String):JSONObject{val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("limit",1).toString())).getJSONArray("records");require(result.length()==1&&result.getJSONObject(0).getString("id")==id);return result.getJSONObject(0)}
        fun original(id:String,canonical:Boolean):Original{
            val descriptor=get(id);val payload=descriptor.getJSONObject("payload");val sha=payload.getString("sha256");val bytes=NexusNativeTaskOptions.positiveInteger(payload,"size");val mime=payload.getString("mime")
            require(p.sha.matches(sha)&&mime.startsWith("image/")&&(!canonical||codec(mime)!=null)&&(canonical||descriptor.getString("type")=="native:resource"))
            val info=JSONObject(native.request(query("resourceInfo").put("id",id).toString())).getJSONObject("info")
            require(info.getString("sha256")==sha&&info.getLong("size")==bytes&&info.getString("mime")==mime)
            return Original(id,sha,bytes,mime,canonical)
        }
        fun originals(includeCustody:Boolean):List<Original>{
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K01"&&manifest.getJSONArray("dependencies").length()==0)
            val root=get(manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")).getJSONObject("payload")
            val data=root.getJSONObject("data");val content=root.getJSONObject("content");val identity=data.getJSONObject("character").getJSONObject("identity").getString("canonicalForm")
            require(identity==(NexusCharacterReceipt.identity(row)?:row.getString("title"))&&get(content.getJSONArray("character.identity").getString(0)).getJSONObject("payload").getString("canonicalForm")==identity)
            val canonical=get(content.getJSONArray("character.canonical").getString(0)).getJSONObject("payload").getString("resource")
            val originals=mutableListOf(original(canonical,true));if(!includeCustody)return originals;val seen=hashSetOf(originals.first().digest);val roster=data.optJSONArray("referenceCustody")?:JSONArray()
            for(i in 0 until roster.length()){
                val source=roster.getJSONObject(i);val id=source.getString("resource");val exact=source.getString("source");require(p.sha.matches(exact)&&!source.getBoolean("independentlyAccepted"))
                val reference=get(source.getString("reference"));require(reference.getString("type")=="knowledge:representation"&&reference.getJSONObject("payload").getString("resource")==id)
                val original=original(id,false);require(original.digest==exact);if(seen.add(exact))originals.add(original)
            };return originals
        }
        /** Same normalized full-source chart as the historical square K01
         * study, directly observed from the retained original bytes. No
         * guessed face/body crops, aspect or pose labels are introduced. */
        fun artworkProjection(c:Context,source:Original,side:Int,envelope:Long,signal:CancellationSignal):JSONObject{
            val format=checkNotNull(codec(source.mime));NexusPhoneBudget.ready(c,signal)
            val raw=native.request(query("conditionImage").put("id",source.resource).put("codec",format).put("conditioningChannels",4)
                .put("conditioningExtent",JSONArray(listOf(side,side))).put("maximumSourceBytes",source.bytes).put("maximumPixels",envelope).toString())
            signal.throwIfCanceled()
            val result=JSONObject(raw);val info=result.getJSONObject("native");val law=info.getJSONObject("conditioning")
            val width=NexusNativeTaskOptions.positiveInteger(info,"width");val height=NexusNativeTaskOptions.positiveInteger(info,"height")
            require(result.getString("sourceSha256")==source.digest&&info.getString("mime")==source.mime&&width<=envelope/height&&
                info.getBoolean("originalResourcePreserved")&&info.getBoolean("presentationOrientationApplied")&&!law.getBoolean("canonicalRepresentationReplaced")&&
                !law.getBoolean("fullOriginalDecodedCanvasRetained")&&!law.getBoolean("fullOriginalCompressedProjectionRetained")&&law.getString("filter")=="lanczos3"&&
                law.isNull("globalOutputGrid")&&law.getJSONArray("sourceWindow").toString()=="[0,0,$width,$height]")
            val pixels=result.getJSONObject("pixels");require(pixels.getJSONArray("shape").toString()=="[1,4,$side,$side]")
            val values=pixels.getJSONArray("values");val area=Math.multiplyExact(side,side);require(values.length()==Math.multiplyExact(area,4))
            val rgba=ByteArray(Math.multiplyExact(area,4))
            for(i in 0 until area){if(i%4096==0)signal.throwIfCanceled();for(channel in 0..3){
                val value=values.getDouble(channel*area+i);require(value.isFinite()&&value in -1.0..1.0)
                rgba[i*4+channel]=Math.round((value+1.0)*127.5).toByte()
            }}
            val projection=NexusAnimationSequence.sha(rgba)
            return JSONObject().put("originalSha256",source.digest).put("projectionSha256",projection).put("width",side).put("height",side).put("rgba",p.hex(rgba))
                .put("originalCustody",JSONObject().put("schema","asterion.k01-native-original-projection/1").put("resource",source.resource)
                    .put("sourceBytes",source.bytes).put("sourceRole",if(source.canonical)"signed-canonical" else "signed-original-reference-custody")
                    .put("originalResolution",JSONArray(listOf(width,height))).put("filter","lanczos3").put("fullOriginalSourceWindow",true)
                    .put("selectedRevision",pin.revision).put("namespace",pin.namespace).put("projectionSha256",projection))
        }
        fun project(c:Context,source:Original,w:Int,h:Int,envelope:Long,signal:CancellationSignal):ByteArray{
            val format=checkNotNull(codec(source.mime));NexusPhoneBudget.ready(c,signal)
            fun invoke(width:Int,height:Int):JSONObject{val raw=native.request(query("conditionImage").put("id",source.resource).put("codec",format).put("conditioningChannels",4).put("conditioningExtent",JSONArray(listOf(width,height))).put("maximumSourceBytes",source.bytes).put("maximumPixels",envelope).toString());signal.throwIfCanceled();return JSONObject(raw)}
            var projected=invoke(w,h);val native=projected.getJSONObject("native");val originalWidth=NexusNativeTaskOptions.positiveInteger(native,"width");val originalHeight=NexusNativeTaskOptions.positiveInteger(native,"height")
            fun verify(projection:JSONObject){val n=projection.getJSONObject("native");val law=n.getJSONObject("conditioning");require(projection.getString("sourceSha256")==source.digest&&n.getString("mime")==source.mime&&n.getLong("width")==originalWidth&&n.getLong("height")==originalHeight&&
                originalWidth<=envelope/originalHeight&&n.getBoolean("originalResourcePreserved")&&n.getBoolean("presentationOrientationApplied")&&!law.getBoolean("canonicalRepresentationReplaced")&&!law.getBoolean("fullOriginalDecodedCanvasRetained")&&!law.getBoolean("fullOriginalCompressedProjectionRetained")&&law.getString("filter")=="lanczos3"&&law.isNull("globalOutputGrid")&&law.getJSONArray("sourceWindow").toString()=="[0,0,$originalWidth,$originalHeight]")}
            verify(projected);val wide=Math.multiplyExact(originalWidth,h.toLong())>=Math.multiplyExact(originalHeight,w.toLong());val aw=if(wide)w else maxOf(1,(Math.multiplyExact(originalWidth,h.toLong())/originalHeight).toInt());val ah=if(wide)maxOf(1,(Math.multiplyExact(originalHeight,w.toLong())/originalWidth).toInt())else h
            if(aw!=w||ah!=h){projected=invoke(aw,ah);verify(projected)}
            val pixels=projected.getJSONObject("pixels");require(pixels.getJSONArray("shape").toString()=="[1,4,$ah,$aw]");val values=pixels.getJSONArray("values");val area=Math.multiplyExact(aw,ah);require(values.length()==Math.multiplyExact(area,4));val result=ByteArray(Math.multiplyExact(Math.multiplyExact(w,h),4))
            for(y in 0 until ah){signal.throwIfCanceled();for(x in 0 until aw)for(channel in 0..3){val v=values.getDouble(channel*area+y*aw+x);require(v.isFinite()&&v in -1.0..1.0);result[((y+(h-ah)/2)*w+x+(w-aw)/2)*4+channel]=Math.round((v+1.0)*127.5).toByte()}};return result
        }
    }
    /** Use only actual signed original resources whose digest was also
     * independently observed by the selected K01 study. */
    fun artworkOriginals(c:Context,row:JSONObject,observed:Set<String>,side:Int,signal:CancellationSignal):JSONArray{
        val pin=NexusKnowledgeFiles.binding(row)
        val envelope=NexusSurveyCapacity.canonicalPixels(NexusKnowledgeFiles.admission(c,pin).resources.getLong("work"))
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val reader=Reader(native,pin,row);val originals=reader.originals(true).filter{it.digest in observed&&codec(it.mime)!=null}
            if(originals.size<2)return@read JSONArray()
            val views=JSONArray();val unique=hashSetOf<String>()
            for(source in originals){
                signal.throwIfCanceled();val actual=reader.artworkProjection(c,source,side,envelope,signal)
                if(unique.add(actual.getString("projectionSha256")))views.put(actual)
            };views
        }
    }
    data class Result(val references:JSONArray,val selected:JSONArray,val decisions:JSONArray,val typedOnly:JSONArray)
    fun prepare(c:Context,rows:List<JSONObject>,shape:NexusGeometryProduction.ReferenceShape,signal:CancellationSignal):Result{
        val candidates=rows.filter{it.optString("profile")=="K01"&&it.optBoolean("visual")};val decisions=JSONArray();val typed=JSONArray();val eligible=candidates.take(shape.views)
        val bank=NexusGeometryViewCoverage<JSONObject>(shape.views,shape.width,shape.height,eligible.size,signal::throwIfCanceled)
        for(row in candidates.drop(shape.views))typed.put(row.getString("sha256"))
        for(row in eligible){val pin=NexusKnowledgeFiles.binding(row);val group=row.getString("sha256");val envelope=NexusSurveyCapacity.canonicalPixels(NexusKnowledgeFiles.admission(c,pin).resources.getLong("work"))
            NexusVisualKnowledge.read(c,pin,signal){native->val reader=Reader(native,pin,row);for(source in reader.originals(shape.views>eligible.size)){
                signal.throwIfCanceled();if(codec(source.mime)==null){decisions.put(JSONObject().put("characterSha256",group).put("sourceSha256",source.digest).put("decision","unsupported-native-still-format"));continue}
                val rgba=reader.project(c,source,shape.width,shape.height,envelope,signal);val projection=NexusAnimationSequence.sha(rgba)
                val receipt=JSONObject().put("characterSha256",group).put("sourceResourceSha256",source.digest).apply{if(source.canonical)put("canonicalResourceSha256",source.digest)}.put("sourceRole",if(source.canonical)"signed-canonical" else "signed-original-reference-custody").put("resource",source.resource).put("revision",pin.revision).put("namespace",pin.namespace).put("sourceBytes",source.bytes).put("projectionSha256",projection).put("independentWorldCalibration",false)
                val action=bank.offer(NexusGeometryViewCoverage.View(group,source.digest,projection,source.canonical,rgba,receipt));decisions.put(JSONObject().put("characterSha256",group).put("sourceSha256",source.digest).put("decision",action))
            }}
        }
        val references=JSONArray();val selected=JSONArray();val area=Math.multiplyExact(shape.width,shape.height);val retained=bank.views
        for(view in retained.sortedWith(compareBy<NexusGeometryViewCoverage.View<JSONObject>>{!it.canonical}.thenBy{eligible.indexOfFirst{r->r.getString("sha256")==it.group}})){
            val values=JSONArray();for(channel in 0..3)for(i in 0 until area){if(i%4096==0)signal.throwIfCanceled();values.put((view.rgba[i*4+channel].toInt() and 255)/127.5-1.0)}
            selected.put(view.value);references.put(JSONObject().put("source",view.value).put("media",JSONObject().put("shape",JSONArray(listOf(1,4,shape.height,shape.width))).put("values",values)))
        }
        val used=retained.map{it.group to it.source}.toSet();for(i in 0 until decisions.length()){val d=decisions.getJSONObject(i);d.put("usedInFinalReferenceTensor",(d.getString("characterSha256") to d.getString("sourceSha256")) in used)}
        return Result(references,selected,decisions,typed)
    }
}
