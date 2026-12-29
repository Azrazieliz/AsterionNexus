package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.*

/** An actual selected K03 illumination relationship, independently checked
 * against original reference rasters. The retained generated image supplies
 * a demonstrably attained candidate, never the independent target. Only a
 * separately enrolled editable within-variant light preference may evolve. */
internal object NexusThemeLightCalibration {
    const val SCHEMA="asterion.k03-independent-light-calibration/1"
    private val p=NexusCorpusProtocol
    data class Bounds(val left:Double,val top:Double,val right:Double,val bottom:Double){
        fun wire()=JSONArray(listOf(left,top,right,bottom))
        fun disjoint(z:Bounds)=right<=z.left||z.right<=left||bottom<=z.top||z.bottom<=top
        companion object{
            fun read(a:JSONArray):Bounds{
                require(a.length()==4);val r=List(4){a.getDouble(it)};require(r.all{it.isFinite()&&it in 0.0..1.0}&&r[0]<r[2]&&r[1]<r[3]);return Bounds(r[0],r[1],r[2],r[3])
            }
        }
    }
    internal data class RegionMeasure(val pixels:Long,val visible:Long,val sum:Long){
        fun wire(bounds:Bounds)=JSONObject().put("bounds",bounds.wire()).put("pixels",pixels).put("visible",visible).put("lumaCodeSum",sum)
    }
    /** Same exact display-code coefficients and alpha support as native
     * theme_light_field. No inferred radiance, material or artistic label. */
    internal fun codes(colors:IntArray):RegionMeasure{
        var visible=0L;var sum=0L
        for(color in colors){if((color ushr 24)<128)continue;visible++
            sum=Math.addExact(sum,2126L*((color ushr 16)and 255)+7152L*((color ushr 8)and 255)+722L*(color and 255))}
        return RegionMeasure(colors.size.toLong(),visible,sum)
    }
    private fun measure(reader:BitmapRegionDecoder,b:Bounds,signal:CancellationSignal):RegionMeasure{
        val left=floor(b.left*reader.width).toInt();val top=floor(b.top*reader.height).toInt()
        val right=ceil(b.right*reader.width).toInt();val bottom=ceil(b.bottom*reader.height).toInt()
        require(left>=0&&top>=0&&right<=reader.width&&bottom<=reader.height&&right>left&&bottom>top)
        var pixels=0L;var visible=0L;var sum=0L
        // Workspace tile, not a population or image-size limit. Every pixel
        // in the actual original disjoint aperture is observed exactly once.
        for(y in top until bottom step 256)for(x in left until right step 256){
            signal.throwIfCanceled();val w=min(256,right-x);val h=min(256,bottom-y)
            val bitmap=checkNotNull(reader.decodeRegion(Rect(x,y,x+w,y+h),BitmapFactory.Options().apply{
                inScaled=false;inPremultiplied=false;inPreferredConfig=Bitmap.Config.ARGB_8888}))
            val samples=IntArray(w*h);try{require(bitmap.width==w&&bitmap.height==h);bitmap.getPixels(samples,0,w,0,0,w,h)}finally{bitmap.recycle()}
            val actual=codes(samples);pixels=Math.addExact(pixels,actual.pixels);visible=Math.addExact(visible,actual.visible);sum=Math.addExact(sum,actual.sum)
        }
        require(pixels==(right-left).toLong()*(bottom-top)&&visible>0&&sum>0)
        return RegionMeasure(pixels,visible,sum)
    }
    private fun observe(file:File,sha:String,a:Bounds,z:Bounds,signal:CancellationSignal):JSONObject{
        require(p.sha.matches(sha)&&a.disjoint(z));val stamp=NexusPrivateFileStamp(android.system.Os.lstat(file.path))
        val reader=checkNotNull(BitmapRegionDecoder.newInstance(file.path,false))
        try{
            require(reader.width>0&&reader.height>0)
            val box:(Bounds)->Rect={r->Rect(floor(r.left*reader.width).toInt(),floor(r.top*reader.height).toInt(),ceil(r.right*reader.width).toInt(),ceil(r.bottom*reader.height).toInt())}
            require(!Rect.intersects(box(a),box(z))){"Calibration regions share actual source pixels"}
            return JSONObject().put("sha256",sha).put("width",reader.width).put("height",reader.height).put("coverage","complete-original-region-pixels")
                .put("from",measure(reader,a,signal).wire(a)).put("to",measure(reader,z,signal).wire(z)).also{
                    signal.throwIfCanceled();require(stamp==NexusPrivateFileStamp(android.system.Os.lstat(file.path)))}
        }finally{reader.recycle()}
    }
    private fun policy(def:JSONObject):JSONObject?{
        val rule=def.optJSONObject("measurementLearning")?:return null
        if(rule.optString("kind")!="theme-relation"||rule.optString("units")!="display-luma-ratio")return null
        return rule.optJSONObject("productionWitness")?.takeIf{it.optString("schema")==SCHEMA&&it.optString("controlRole")=="independent-held-out"&&it.optString("application")=="authored-image-plane-light-ratio"}
    }
    internal fun noThemeRegression(before:JSONObject,after:JSONObject):Boolean{
        val old=before.keys().asSequence().filter{it.startsWith("relation/theme/")||it.startsWith("shape/theme/")}.toSet()
        val next=after.keys().asSequence().filter{it.startsWith("relation/theme/")||it.startsWith("shape/theme/")}.toSet()
        return old.isNotEmpty()&&old==next&&old.all{key->val a=before.getDouble(key);val z=after.getDouble(key);a.isFinite()&&z.isFinite()&&z<=a+1e-12}
    }
    data class Outcome(val evidence:JSONObject?,val complete:Boolean)
    fun collect(c:Context,row:JSONObject,descriptor:JSONObject,receipt:JSONObject,receiptSha:String,s:CancellationSignal):Outcome?{
        val pin=NexusKnowledgeFiles.binding(row)
        if(pin.profile!="K03"||receipt.optString("profile") !in setOf("E01","E02"))return null
        if(NexusKnowledgeObservationQueue.references(receipt).none{it.profile==pin.profile&&it.namespace==pin.namespace&&it.revision==pin.revision&&it.sha==pin.sha})return null
        val result=receipt.optJSONObject("nativeResult")?:return null
        val construction=result.optJSONObject("artworkConstruction")?:return null
        val authority=construction.optJSONObject("themeAuthority")?:return null
        if(authority.optString("namespace")!=pin.namespace||authority.optString("revision")!=pin.revision||authority.optString("sha256")!=pin.sha||
            authority.optString("manifestChunk")!=row.getString("manifestChunk"))return null
        val version=authority.getString("version")
        val source=construction.optJSONObject("themeRasterSource")?:return null
        val wire=construction.optString("themeRasterWire")
        if(source.optString("schema")!="asterion.theme-raster-observation/1"||p.digest(wire)!=authority.optString("projectionSha256")||!p.same(JSONObject(wire),source))return null
        val fields=descriptor.optJSONObject("fields")?:return null
        val enrolled=fields.keys().asSequence().mapNotNull{key->policy(fields.getJSONObject(key))?.let{key to it}}
            .filter{it.second.optString("version")==version}.toList()
        if(enrolled.isEmpty())return null
        val phases=result.optJSONArray("artworkPhases")?:return Outcome(null,true)
        val phaseList=(0 until phases.length()).map(phases::getJSONObject)
        val phase=phaseList.singleOrNull{it.optString("phase")=="material-light"}?:return Outcome(null,true)
        if(phase.optString("selection")!="candidate"||phase.optBoolean("retainedObservedAppearanceRegression")||phase.optBoolean("retainedPhysicalAppearanceRegression"))return Outcome(null,true)
        val candidates=phase.getJSONArray("candidates").let{a->(0 until a.length()).map(a::getJSONObject)}
        val chosen=candidates.singleOrNull{it.optString("rasterSha256")==phase.getString("winnerRasterSha256")}?:return Outcome(null,true)
        val registration=chosen.optJSONObject("globalParentField")?.optJSONObject("actualLightRegistration")?:return Outcome(null,true)
        if(registration.optString("schema")!=NexusArtworkGlobalField.LIGHT_FIELD||registration.optString("state")!="registered"||
            registration.optJSONObject("source")?.let{p.same(it,authority)}!=true||registration.optString("parentRasterSha256")!=phase.optString("parentRasterSha256"))return Outcome(null,true)
        if(chosen.optJSONObject("changes")?.optJSONArray("losses")?.length()!=0)return Outcome(null,true)
        val winner=chosen.getJSONObject("observation")
        val parent=phaseList.takeWhile{it!==phase}.asReversed().asSequence().flatMap{entry->entry.getJSONArray("candidates").let{a->(0 until a.length()).map(a::getJSONObject).asSequence()}}
            .firstOrNull{it.optString("rasterSha256")==phase.getString("parentRasterSha256")}?.optJSONObject("observation")?:return Outcome(null,true)
        if(winner.optJSONArray("observedResolution")==null||winner.optJSONArray("observedResolution")?.toString()!=parent.optJSONArray("observedResolution")?.toString()||!noThemeRegression(parent.getJSONObject("errors"),winner.getJSONObject("errors")))return Outcome(null,true)
        val finalReview=result.optJSONObject("review")?:return Outcome(null,true)
        if(winner.optJSONArray("observedResolution")?.toString()!=finalReview.optJSONArray("observedResolution")?.toString()||
            !noThemeRegression(winner.getJSONObject("errors"),finalReview.getJSONObject("errors")))return Outcome(null,true)
        val files=receipt.getJSONArray("files");if(files.length()!=1)return Outcome(null,true)
        val meta=files.getJSONObject(0);if(meta.optString("mime")!="image/png")return Outcome(null,true)
        val output=meta.getString("sha256");val work=result.getString("canvasWork");require(p.sha.matches(work)&&p.sha.matches(output))
        val journal=File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work/canvas-publication.signed")
        require(journal.canonicalFile==journal)
        val publication=NexusPhoneReview.load(AtomicFile(journal),checkCapacity=true)?:return Outcome(null,false)
        if(!NexusCreatorArtworkUseCore.publication(result,publication,output,meta.getLong("bytes")))return Outcome(null,false)
        val uri=android.net.Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath(receipt.getString("profile")).appendPath(receipt.getString("id")).appendPath(meta.getString("file")).build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.sha==output&&saved.bytes==meta.getLong("bytes")&&saved.namespace==receipt.getString("namespace")&&saved.revision==receipt.getString("revision")&&saved.producer==receipt.getString("executableSha256"))
        NexusIntegratedResults.verify(file,saved,s)
        val relationRows=source.getJSONArray("relations").let{a->(0 until a.length()).map(a::getJSONObject)}
        val regions=source.getJSONArray("regions").let{a->(0 until a.length()).map(a::getJSONObject)}.associateBy{it.getString("id")}
        val registrationRows=registration.getJSONArray("relations").let{a->(0 until a.length()).map(a::getJSONObject)}
        val selected=enrolled.filter{(_,policy)->registrationRows.any{it.optString("id")==policy.optString("relationId")}}
        if(selected.isEmpty())return Outcome(null,true)
        val packet=NexusPhoneBudget.exclusive(c,s){
            val export=NexusVisualKnowledge.read(c,pin,s){native->
                val manifest=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata").put("namespace",pin.namespace)
                    .put("revision",pin.revision).put("manifestChunk",row.getString("manifestChunk")).toString()))
                require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K03")
                manifest.getJSONObject("exports").getJSONObject("theme.construct").getString("closureHash").also{require(p.sha.matches(it))}}
            val packets=JSONArray();val totalEvidence=linkedSetOf(receiptSha,output)
            val originals=mutableMapOf<String,File>();val measurements=mutableMapOf<Triple<String,Bounds,Bounds>,JSONObject>()
            fun measured(sha:String,original:File,a:Bounds,z:Bounds)=measurements.getOrPut(Triple(sha,a,z)){observe(original,sha,a,z,s)}
            for((field,policy) in selected){
                val relation=relationRows.singleOrNull{it.optString("id")==policy.getString("relationId")}?:continue
                if(relation.optString("kind")!="light-ratio"||relation.optString("from")!=policy.getString("from")||relation.optString("to")!=policy.getString("to")||
                    (0..1).any{relation.getJSONArray("ratio").getDouble(it)!=policy.getJSONArray("authoredRange").getDouble(it)})continue
                val a=regions.getValue(relation.getString("from"));val z=regions.getValue(relation.getString("to"));if(a.optString("scope")!="image-plane"||z.optString("scope")!="image-plane")continue
                val from=Bounds.read(a.getJSONArray("bounds"));val to=Bounds.read(z.getJSONArray("bounds"));if(!from.disjoint(to))continue
                val control=policy.getJSONArray("controls").let{r->(0 until r.length()).map(r::getJSONObject)}
                val evidence=linkedSetOf(receiptSha,output);val observations=JSONArray()
                val teaching=policy.getJSONArray("teachingRoots").let{r->(0 until r.length()).map(r::getString).toSet()}
                require(control.size>=2&&teaching.isNotEmpty())
                for(reference in control){val sha=reference.getString("sha256");require(sha !in teaching&&evidence.add(sha))
                    val original=originals.getOrPut(sha){NexusRasterSurvey.original(c,sha,s,review=true)}
                    observations.put(measured(sha,original,Bounds.read(reference.getJSONArray("fromBounds")),Bounds.read(reference.getJSONArray("toBounds"))))}
                val final=measured(output,file,from,to)
                totalEvidence.addAll(evidence)
                packets.put(JSONObject().put("schema",SCHEMA).put("field",field).put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision).put("version",version)
                    .put("outputSha256",output).put("receiptSha256",receiptSha).put("constructionClosure",export).put("publicationProofSha256",p.digest(publication))
                    .put("registration",registration).put("projectionWire",wire).put("phaseNoObservedRegression",true).put("phaseBeforeErrors",parent.getJSONObject("errors")).put("phaseAfterErrors",winner.getJSONObject("errors")).put("finalErrors",finalReview.getJSONObject("errors"))
                    .put("outputObservation",final).put("controlObservations",observations).put("qualityAccepted",false))
            }
            if(packets.length()==0)null else JSONObject().put("schema",SCHEMA).put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision)
                .put("receiptSha256",receiptSha).put("constructionClosure",export).put("observations",packets).put("evidence",JSONArray(totalEvidence.toList())).put("qualityAccepted",false)
        }
        s.throwIfCanceled();require(NexusKnowledgeFiles.current(c,pin.namespace)?.let(NexusKnowledgeFiles::binding)==pin)
        return Outcome(packet,true)
    }
}
