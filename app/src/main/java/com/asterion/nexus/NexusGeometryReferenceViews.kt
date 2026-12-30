package com.asterion.nexus

import android.content.Context
import java.io.File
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
        fun retainedCompositionOriginals():List<Original>{
            require(pin.profile in setOf("K03","K04"))
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")==pin.profile&&manifest.getJSONArray("dependencies").length()==0)
            val root=get(manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")).getJSONObject("payload")
            val roster=root.getJSONObject("data").optJSONArray("referenceCustody")?:return emptyList()
            return (0 until roster.length()).map{i->
                val item=roster.getJSONObject(i);val id=item.getString("resource")
                val reference=get(item.getString("reference"))
                require(reference.getString("type")=="knowledge:representation"&&reference.getJSONObject("payload").getString("resource")==id)
                original(id,false).also{require(it.digest==item.getString("source"))}
            }.distinctBy{it.digest}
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
            return fit(source.digest,source.mime,w,h,envelope,signal,::invoke).rgba
        }
    }
    private data class Projection(val rgba:ByteArray,val width:Long,val height:Long)
    // Both independently authorized owner originals and signed K01
    // originals use the exact same native full-source orientation and
    // Lanczos projection. The signed conditioning grid is not a source cap.
    private fun fit(digest:String,mime:String,w:Int,h:Int,envelope:Long,signal:CancellationSignal,invoke:(Int,Int)->JSONObject):Projection{
            var projected=invoke(w,h);val native=projected.getJSONObject("native");val originalWidth=NexusNativeTaskOptions.positiveInteger(native,"width");val originalHeight=NexusNativeTaskOptions.positiveInteger(native,"height")
            fun verify(projection:JSONObject){val n=projection.getJSONObject("native");val law=n.getJSONObject("conditioning");require(projection.getString("sourceSha256")==digest&&n.getString("mime")==mime&&n.getLong("width")==originalWidth&&n.getLong("height")==originalHeight&&
                originalWidth<=envelope/originalHeight&&n.getBoolean("originalResourcePreserved")&&n.getBoolean("presentationOrientationApplied")&&!law.getBoolean("canonicalRepresentationReplaced")&&!law.getBoolean("fullOriginalDecodedCanvasRetained")&&!law.getBoolean("fullOriginalCompressedProjectionRetained")&&law.getString("filter")=="lanczos3"&&law.isNull("globalOutputGrid")&&law.getJSONArray("sourceWindow").toString()=="[0,0,$originalWidth,$originalHeight]")}
            verify(projected);val wide=Math.multiplyExact(originalWidth,h.toLong())>=Math.multiplyExact(originalHeight,w.toLong());val aw=if(wide)w else maxOf(1,(Math.multiplyExact(originalWidth,h.toLong())/originalHeight).toInt());val ah=if(wide)maxOf(1,(Math.multiplyExact(originalHeight,w.toLong())/originalWidth).toInt())else h
            if(aw!=w||ah!=h){projected=invoke(aw,ah);verify(projected)}
            val pixels=projected.getJSONObject("pixels");require(pixels.getJSONArray("shape").toString()=="[1,4,$ah,$aw]");val values=pixels.getJSONArray("values");val area=Math.multiplyExact(aw,ah);require(values.length()==Math.multiplyExact(area,4));val result=ByteArray(Math.multiplyExact(Math.multiplyExact(w,h),4))
            for(y in 0 until ah){signal.throwIfCanceled();for(x in 0 until aw)for(channel in 0..3){val v=values.getDouble(channel*area+y*aw+x);require(v.isFinite()&&v in -1.0..1.0);result[((y+(h-ah)/2)*w+x+(w-aw)/2)*4+channel]=Math.round((v+1.0)*127.5).toByte()}};return Projection(result,originalWidth,originalHeight)
    }
    /** Use only actual signed original resources whose digest was also
     * independently observed by the selected K01 study. */
    /** Reopen exact already-owned bytes embedded in a selected signed
     * Character study. No public acquisition or fabricated reference view. */
    fun recoverExactEmbedded(c:Context,row:JSONObject,sha:String,bytes:Long,signal:CancellationSignal):E04Original?{
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        require(pin.profile in setOf("K01","K03","K04")&&p.sha.matches(sha)&&bytes>0)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val reader=Reader(native,pin,row)
            val originals=if(pin.profile=="K01")reader.originals(true)else reader.retainedCompositionOriginals()
            val actual=originals.singleOrNull{it.digest==sha&&it.bytes==bytes&&codec(it.mime)!=null}?:return@read null
            require(NexusPhoneBudget.spendable(c.cacheDir)>=bytes){"Exact embedded original staging unavailable"}
            val temporary=File.createTempFile("geometry-exact-reference-",".source",c.cacheDir)
            try{
                temporary.outputStream().use{output->
                    var start=0L
                    while(start<bytes){
                        signal.throwIfCanceled()
                        val end=minOf(bytes,Math.addExact(start,65536L))
                        val response=JSONObject(native.request(reader.query("readResource").put("id",actual.resource).put("start",start).put("end",end).toString()))
                        require(response.getString("namespace")==pin.namespace&&response.getString("revision")==pin.revision&&response.getString("resource")==actual.resource&&
                            response.getString("sha256")==sha&&response.getLong("start")==start&&response.getLong("end")==end)
                        val raw=response.get("bytes")
                        val values=if(raw is JSONArray)raw else (raw as JSONObject).getJSONArray("nativeBytes")
                        require(values.length().toLong()==end-start)
                        val block=ByteArray(values.length()){i->values.getInt(i).also{require(it in 0..255)}.toByte()}
                        output.write(block);start=end
                    }
                }
                signal.throwIfCanceled()
                E04Original.captureExact(c,android.net.Uri.fromFile(temporary),sha,bytes,signal)
            }finally{temporary.delete()}
        }
    }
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
    data class Result(val references:JSONArray,val selected:JSONArray,val decisions:JSONArray,val typedOnly:JSONArray,
                      val supplemental:JSONArray=JSONArray(),val supplementalSelected:JSONArray=JSONArray())
    /** Separate packed source windows from the fixed simultaneous learned
     * surface context. The complete supplemental wire is admitted against
     * live heap and the current exact signed producer resource grant. */
    private class ExtraViews(c:Context,producer:NexusPrivateReviewSource.Binding?,private val shape:NexusGeometryProduction.ReferenceShape,
                             enabled:Boolean,private val signal:CancellationSignal){
        private val cost=Math.multiplyExact(Math.multiplyExact(shape.width.toLong(),shape.height.toLong()),4L*64L)
        private val maximum=if(!enabled||!shape.supplemental||producer==null)0L else {
            val admission=NexusIntegratedExecutables.retained(c,producer).admission.resources
            val vm=Runtime.getRuntime();val free=(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())).coerceAtLeast(0L)
            minOf(free/8,NexusResidentBudget.unclaimed(c)/4,admission.getLong("memory_bytes")/4,admission.getLong("read_bytes"))
        }
        private val candidates=ArrayList<NexusGeometryViewCoverage.View<JSONObject>>()
        private val sources=HashSet<String>();private val projections=HashSet<String>()
        fun offer(view:NexusGeometryViewCoverage.View<JSONObject>){
            if(maximum<=0||cost>maximum||candidates.size.toLong()>=maximum/cost+shape.views||view.source in sources||view.projection in projections)return
            signal.throwIfCanceled();sources+=view.source;projections+=view.projection;candidates+=view
        }
        fun finish(surface:List<NexusGeometryViewCoverage.View<JSONObject>>):Pair<JSONArray,JSONArray>{
            val refs=JSONArray();val receipts=JSONArray()
            val used=surface.map{it.source}.toSet();val image=surface.map{it.projection}.toSet()
            val area=Math.multiplyExact(shape.width,shape.height)
            for(view in candidates){
                signal.throwIfCanceled()
                if(view.source in used||view.projection in image)continue
                if((refs.length().toLong()+1)>maximum/cost||!NexusJournalWire.admitLocal(cost,3))break
                val values=JSONArray()
                for(channel in 0..3)for(i in 0 until area){
                    if(i%4096==0)signal.throwIfCanceled()
                    values.put((view.rgba[i*4+channel].toInt() and 255)/127.5-1.0)
                }
                receipts.put(view.value)
                refs.put(JSONObject().put("source",view.value).put("media",JSONObject().put("shape",JSONArray(listOf(1,4,shape.height,shape.width))).put("values",values)))
            }
            return refs to receipts
        }
    }
    private fun signedView(c:Context,reader:Reader,source:Original,pin:NexusPrivateReviewSource.Binding,group:String,
                           shape:NexusGeometryProduction.ReferenceShape,envelope:Long,signal:CancellationSignal):NexusGeometryViewCoverage.View<JSONObject>{
        val rgba=reader.project(c,source,shape.width,shape.height,envelope,signal);val projection=NexusAnimationSequence.sha(rgba)
        val receipt=JSONObject().put("characterSha256",group).put("sourceResourceSha256",source.digest).apply{if(source.canonical)put("canonicalResourceSha256",source.digest)}
            .put("sourceRole",if(source.canonical)"signed-canonical" else "signed-original-reference-custody").put("resource",source.resource)
            .put("revision",pin.revision).put("namespace",pin.namespace).put("sourceBytes",source.bytes).put("projectionSha256",projection).put("independentWorldCalibration",false)
        return NexusGeometryViewCoverage.View(group,source.digest,projection,source.canonical,rgba,receipt)
    }
    private fun refitKnowledge(c:Context,rows:List<JSONObject>,shape:NexusGeometryProduction.ReferenceShape,plan:JSONObject,signal:CancellationSignal,producer:NexusPrivateReviewSource.Binding?):Result{
        NexusGeometryReferenceRepair.validate(plan)
        val previous=plan.getJSONArray("previous");val surface=NexusGeometryReferenceRepair.surfaceCount(plan)
        require(surface<=shape.views)
        val extras=previous.length()-surface
        // Correct against the same complete frozen roster; resource pressure
        // must postpone this alternative, never silently change its input.
        if(extras>0){
            require(shape.supplemental&&producer!=null)
            val admission=NexusIntegratedExecutables.retained(c,producer).admission.resources
            val cost=Math.multiplyExact(Math.multiplyExact(shape.width.toLong(),shape.height.toLong()),4L*64L)
            val vm=Runtime.getRuntime();val free=(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())).coerceAtLeast(0L)
            val maximum=minOf(free/8,NexusResidentBudget.unclaimed(c)/4,admission.getLong("memory_bytes")/4,admission.getLong("read_bytes"))
            require(extras.toLong()<=maximum/cost&&NexusJournalWire.admitLocal(Math.multiplyExact(extras.toLong(),cost),3)){"E_RESOURCE: exact corrective supplemental roster requires a larger live workspace"}
        }
        val group=previous.getJSONObject(0).getString("characterSha256")
        val row=rows.single{it.optString("profile")=="K01"&&it.optBoolean("visual")&&it.getString("sha256")==group}
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        val envelope=NexusSurveyCapacity.canonicalPixels(NexusKnowledgeFiles.admission(c,pin).resources.getLong("work"))
        val selected=JSONArray();val references=JSONArray();val decisions=JSONArray();val supplemental=JSONArray();val supplementalSelected=JSONArray();val area=Math.multiplyExact(shape.width,shape.height)
        NexusVisualKnowledge.read(c,pin,signal){native->
            val reader=Reader(native,pin,row);val sources=reader.originals(true)
            for(i in 0 until previous.length()){
                signal.throwIfCanceled()
                val digest=if(i==plan.getInt("replace"))plan.getString("replacementSha")else previous.getJSONObject(i).getString("sourceResourceSha256")
                val source=sources.single{it.digest==digest&&codec(it.mime)!=null}
                val view=signedView(c,reader,source,pin,group,shape,envelope,signal)
                require(NexusGeometryReferenceRepair.matches(i,view.value,plan)){"Exact signed retained Geometry reference no longer matches corrective roster"}
                val values=JSONArray();for(channel in 0..3)for(i in 0 until area){if(i%4096==0)signal.throwIfCanceled();values.put((view.rgba[4*i+channel].toInt() and 255)/127.5-1.0)}
                val projected=JSONObject().put("source",view.value).put("media",JSONObject().put("shape",JSONArray(listOf(1,4,shape.height,shape.width))).put("values",values))
                if(i<surface){selected.put(view.value);references.put(projected)}else{supplementalSelected.put(view.value);supplemental.put(projected)}
                decisions.put(JSONObject().put("characterSha256",group).put("sourceSha256",digest).put("projectionSha256",view.projection)
                    .put("sourceRole",view.value.getString("sourceRole")).put("usedInFinalReferenceTensor",i<surface).put("suppliedToSupplementalCorrespondence",i>=surface)
                    .put("decision",if(i==plan.getInt("replace"))"owned-source-repair" else "preserved-exact-view"))
            }
        }
        return Result(references,selected,decisions,JSONArray(rows.filter{it.optString("profile")=="K01"&&it.optBoolean("visual")&&it.getString("sha256")!=group}.map{it.getString("sha256")}),supplemental,supplementalSelected)
    }
    private fun prepareKnowledge(c:Context,rows:List<JSONObject>,shape:NexusGeometryProduction.ReferenceShape,signal:CancellationSignal,
                                 producer:NexusPrivateReviewSource.Binding?=null):Result{
        val candidates=rows.filter{it.optString("profile")=="K01"&&it.optBoolean("visual")};val decisions=JSONArray();val typed=JSONArray();val eligible=candidates.take(shape.views)
        val bank=NexusGeometryViewCoverage<JSONObject>(shape.views,shape.width,shape.height,eligible.size,signal::throwIfCanceled)
        val extra=ExtraViews(c,producer,shape,candidates.size==1,signal)
        for(row in candidates.drop(shape.views))typed.put(row.getString("sha256"))
        for(row in eligible){val pin=NexusKnowledgeFiles.binding(row);val group=row.getString("sha256");val envelope=NexusSurveyCapacity.canonicalPixels(NexusKnowledgeFiles.admission(c,pin).resources.getLong("work"))
            NexusVisualKnowledge.read(c,pin,signal){native->val reader=Reader(native,pin,row);for(source in reader.originals(shape.views>eligible.size||shape.supplemental&&candidates.size==1)){
                signal.throwIfCanceled();if(codec(source.mime)==null){decisions.put(JSONObject().put("characterSha256",group).put("sourceSha256",source.digest).put("decision","unsupported-native-still-format"));continue}
                val view=signedView(c,reader,source,pin,group,shape,envelope,signal)
                extra.offer(view)
                val action=bank.offer(view);decisions.put(JSONObject().put("characterSha256",group).put("sourceSha256",source.digest)
                    .put("projectionSha256",view.projection).put("sourceRole",view.value.getString("sourceRole")).put("decision",action))
            }}
        }
        val references=JSONArray();val selected=JSONArray();val area=Math.multiplyExact(shape.width,shape.height);val retained=bank.views
        for(view in retained.sortedWith(compareBy<NexusGeometryViewCoverage.View<JSONObject>>{!it.canonical}.thenBy{eligible.indexOfFirst{r->r.getString("sha256")==it.group}})){
            val values=JSONArray();for(channel in 0..3)for(i in 0 until area){if(i%4096==0)signal.throwIfCanceled();values.put((view.rgba[i*4+channel].toInt() and 255)/127.5-1.0)}
            selected.put(view.value);references.put(JSONObject().put("source",view.value).put("media",JSONObject().put("shape",JSONArray(listOf(1,4,shape.height,shape.width))).put("values",values)))
        }
        val used=retained.map{it.group to it.source}.toSet();for(i in 0 until decisions.length()){val d=decisions.getJSONObject(i);d.put("usedInFinalReferenceTensor",(d.getString("characterSha256") to d.getString("sourceSha256")) in used)}
        val(supplemental,supplementalReceipts)=extra.finish(retained)
        val extraUsed=(0 until supplementalReceipts.length()).map{supplementalReceipts.getJSONObject(it).getString("sourceResourceSha256")}.toSet()
        for(i in 0 until decisions.length())decisions.getJSONObject(i).apply{put("suppliedToSupplementalCorrespondence",optString("sourceSha256") in extraUsed)}
        return Result(references,selected,decisions,typed,supplemental,supplementalReceipts)
    }
    private fun ownerProjection(c:Context,pin:NexusPrivateReviewSource.Binding,native:NativePackage,source:E04Original,
                                shape:NexusGeometryProduction.ReferenceShape,referenceSet:String,signal:CancellationSignal,authoredReferenceSource:String?):NexusGeometryViewCoverage.View<JSONObject>{
        val admission=NexusIntegratedExecutables.retained(c,pin).admission
        val maximum=minOf(admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.cacheDir))
        require(source.bytes<=maximum){"Free space for the exact selected original illustration"}
        val format=codec(source.mime)?:error("The acquired Geometry native reader does not yet support ${source.mime}. Choose a supported still image.")
        val file=NexusRasterSurvey.original(c,source.sha,signal);require(file.length()==source.bytes)
        val envelope=NexusSurveyCapacity.canonicalPixels(admission.resources.getLong("work"))
        val imported=JSONObject(native.request(JSONObject().put("method","nativeImport").put("path",file.path)
            .put("mime",source.mime).put("filename","original-geometry-reference").put("purpose",if(authoredReferenceSource==null)"owner selected Geometry appearance reference" else "retained authored project Geometry appearance reference")
            .put("maximumBytes",maximum).put("expectedBytes",source.bytes).put("expectedSha256",source.sha).toString()))
        require(imported.getString("state")=="observed_input"&&imported.getString("sha256")==source.sha&&imported.getLong("size")==source.bytes)
        try{
            fun invoke(width:Int,height:Int):JSONObject{
                signal.throwIfCanceled()
                val request=JSONObject().put("method","nativeQuery").put("operation","conditionImage")
                    .put("id",imported.getString("object")).put("codec",format).put("conditioningChannels",4)
                    .put("conditioningExtent",JSONArray(listOf(width,height))).put("maximumSourceBytes",source.bytes).put("maximumPixels",envelope)
                for(field in listOf("namespace","revision","lease","lease_epoch","generation","selector"))if(imported.has(field))request.put(field,imported.get(field))
                return JSONObject(native.request(request.toString())).also{signal.throwIfCanceled()}
            }
            val observation=fit(source.sha,source.mime,shape.width,shape.height,envelope,signal,::invoke)
            val sha=NexusAnimationSequence.sha(observation.rgba)
            val evidence=JSONObject().put("sourceRole",if(authoredReferenceSource==null)"owner-selected-original" else NexusProjectVisualReference.ROLE)
                .apply{if(authoredReferenceSource==null)put("ownerReferenceSetSha256",referenceSet)
                    else put("projectReferenceSetSha256",referenceSet).put("authoredReferenceSource",authoredReferenceSource).put("ownerSelected",false)}
                .put("sourceResourceSha256",source.sha).put("sourceBytes",source.bytes)
                .put("originalMime",source.mime).put("originalResolution",JSONArray(listOf(observation.width,observation.height)))
                .put("projectionSha256",sha).put("fullOriginalSourceWindow",true).put("presentationOrientationApplied",true)
                .put("filter","lanczos3").put("independentWorldCalibration",false).put("canonicalAuthorityCreated",false)
            return NexusGeometryViewCoverage.View(if(authoredReferenceSource==null)"owner-selected-originals" else "project-authored-originals",source.sha,sha,false,observation.rgba,evidence)
        }finally{
            val released=JSONObject(native.request(JSONObject().put("method","nativeReleaseInput")
                .put("namespace",imported.getString("namespace")).put("revision",imported.getString("revision")).toString()))
            require(released.getBoolean("released")&&!released.getBoolean("originalLibraryBytesDeleted"))
        }
    }
    fun prepare(c:Context,rows:List<JSONObject>,shape:NexusGeometryProduction.ReferenceShape,signal:CancellationSignal,
                originals:List<E04Original> = emptyList(),producer:NexusPrivateReviewSource.Binding?=null,native:NativePackage?=null,authoredReferenceSource:String?=null,referenceRefit:JSONObject?=null):Result{
        if(authoredReferenceSource!=null)require(p.sha.matches(authoredReferenceSource)&&originals.size==1)
        if(referenceRefit!=null){require(originals.isEmpty()&&authoredReferenceSource==null);return refitKnowledge(c,rows,shape,referenceRefit,signal,producer)}
        if(originals.isEmpty())return prepareKnowledge(c,rows,shape,signal,producer)
        require(originals.map{it.sha}.distinct().size==originals.size)
        require(shape.views>0)
        val selected=ArrayList<NexusGeometryViewCoverage.View<JSONObject>>();val decisions=JSONArray()
        // Explicit originals have priority over automatic Knowledge views.
        // All selected originals are read unless actual signed slots need
        // diverse selection. Canonical=true below only reserves the first
        // caller view in the coverage algorithm; its source receipt is
        // explicitly NOT canonical identity authority.
        val referenceSet=p.digest(p.canonical(JSONArray(originals.map{it.json()})))
        val overflow=originals.size>shape.views
        val bank=if(overflow)NexusGeometryViewCoverage<JSONObject>(shape.views,shape.width,shape.height,1,signal::throwIfCanceled)else null
        val extra=ExtraViews(c,producer,shape,overflow&&authoredReferenceSource==null,signal)
        for((i,original)in originals.withIndex()){
            signal.throwIfCanceled()
            val view=ownerProjection(c,checkNotNull(producer),checkNotNull(native),original,shape,referenceSet,signal,authoredReferenceSource)
            extra.offer(view)
            val decision=if(bank!=null)bank.offer(view.copy(canonical=i==0)) else {selected.add(view);"selected-owner-original"}
            decisions.put(JSONObject().put("sourceRole",if(authoredReferenceSource==null)"owner-selected-original" else NexusProjectVisualReference.ROLE)
                .put("sourceSha256",original.sha).put("decision",if(authoredReferenceSource==null)decision else "selected-project-authored-original"))
        }
        if(bank!=null)selected.addAll(bank.views)
        require(selected.isNotEmpty()){"No actual owner-selected original could reach the signed reference slots"}
        val ordered=selected.sortedBy{view->originals.indexOfFirst{it.sha==view.source}}
        val actual=ordered.map{it.source}.toSet()
        for(i in 0 until decisions.length()){val d=decisions.getJSONObject(i);d.put("usedInFinalReferenceTensor",d.getString("sourceSha256") in actual)}
        val refs=JSONArray();val receipts=JSONArray();val area=Math.multiplyExact(shape.width,shape.height)
        for(view in ordered){
            val values=JSONArray()
            for(channel in 0..3)for(i in 0 until area){if(i%4096==0)signal.throwIfCanceled();values.put((view.rgba[i*4+channel].toInt() and 255)/127.5-1.0)}
            receipts.put(view.value);refs.put(JSONObject().put("source",view.value).put("media",JSONObject().put("shape",JSONArray(listOf(1,4,shape.height,shape.width))).put("values",values)))
        }
        val free=shape.views-ordered.size
        val knowledge=if(free>0)prepareKnowledge(c,rows,shape.copy(views=free),signal)else Result(JSONArray(),JSONArray(),JSONArray(),
            JSONArray(rows.filter{it.optString("profile")=="K01"&&it.optBoolean("visual")}.map{it.getString("sha256")}))
        for(i in 0 until knowledge.references.length())refs.put(knowledge.references.get(i))
        for(i in 0 until knowledge.selected.length())receipts.put(knowledge.selected.get(i))
        for(i in 0 until knowledge.decisions.length())decisions.put(knowledge.decisions.get(i))
        val(supplemental,supplementalReceipts)=extra.finish(ordered)
        val extraUsed=(0 until supplementalReceipts.length()).map{supplementalReceipts.getJSONObject(it).getString("sourceResourceSha256")}.toSet()
        for(i in 0 until decisions.length())decisions.getJSONObject(i).apply{put("suppliedToSupplementalCorrespondence",optString("sourceSha256") in extraUsed)}
        return Result(refs,receipts,decisions,knowledge.typedOnly,supplemental,supplementalReceipts)
    }

}
