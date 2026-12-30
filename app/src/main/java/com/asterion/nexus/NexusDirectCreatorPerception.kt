package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** Ordinary Creator uses the acquired signed observation heads before construction.
 * Interpretations are candidate evidence, not certified observations or canonical facts. */
internal class NexusDirectCreatorPerception private constructor(
    private val context:Context, private val pin:NexusPrivateReviewSource.Binding,
    private val signal:CancellationSignal, private val native:NativePackage,
    private val card:NexusCreatorPerceptionCore.Card, work:Long,private val specialistRoute:JSONObject?,
    private val trackCharacterWork:Boolean
){
    private val p=NexusCorpusProtocol
    private val effort=NexusCreatorPerceptionCore.Effort(work)
    fun supportsThemeEvidence():Boolean = card.operations.keys.containsAll(listOf("text","image"))&&
        card.windows["image"]?.let{it.size==3&&it.first()==4&&it.drop(1).all{n->n>0}}==true
    private fun report(sha:String,modality:String)=JSONObject().put("schema","nexus.creator-acquired-observation/1")
        .put("sourceSha256",sha).put("producerRevision",pin.revision).put("modality",modality)
        .put("independentlyAccepted",false).put("claimsCanonicalTruth",false)
        .put("windows",JSONArray()).apply{specialistRoute?.let{put("textSpecialistSelection",it.getJSONArray("selected"))}}
    private fun invoke(report:JSONObject,scope:JSONObject,text:String,media:JSONObject?=null):Boolean{
        val operation=card.operations[report.getString("modality")]?:return false
        if(!effort.next())return false
        signal.throwIfCanceled()
        NexusPhoneBudget.ready(context,signal)
        val inputs=JSONObject().put("text",text).put("value_schema",card.schema())
        media?.let{inputs.put("media",it)}
        specialistRoute?.let{inputs.put("textSpecialistRoute",it)}
        val row=JSONObject().put("operation",operation).put("scope",scope).put("inputSha256",p.digest(inputs))
        report.getJSONArray("windows").put(row)
        try{
            val response=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",operation)
                .put("revision",pin.revision).put("inputs",inputs).toString()))
            require(response.getString("namespace")==pin.namespace&&response.getString("revision")==pin.revision)
            val actual=response.getJSONObject("result")
            NexusTextSpecialistRouting.creatorReceipt(specialistRoute,actual)
            row.put("textSpecialistExecution",actual.optJSONObject("textSpecialistExecution"))
            val receipt=response.getJSONObject("receipt")
            val actualWork=Math.addExact(receipt.getLong("fuel"),receipt.getLong("hostWork"))
            effort.record(actualWork)
            if(trackCharacterWork&&report.getString("modality")=="image"&&scope.has("parentRegionId")&&scope.isNull("parentRegionId")&&actualWork>0){
                row.put("actualObservationWork",actualWork);recordWholeCharacterWork(context,pin,actualWork)
            }
            row.put("outputSha256",p.digest(actual)).put("complete",actual.getBoolean("complete"))
                .put("decodePolicy",actual.opt("decode_policy")).put("searchState",actual.optJSONObject("bounded_search")?.optString("reason"))
                .put("alternatives",NexusCreatorPerceptionCore.alternatives(actual,if(media==null)text else null,
                    work={used->signal.throwIfCanceled();effort.prepare(used)},
                    admit={bytes->NexusJournalWire.admitLocal(bytes,2)}))
            return actual.getBoolean("complete")&&row.getJSONArray("alternatives").length()>0
        }catch(e:OperationCanceledException){throw e}
        catch(e:Exception){signal.throwIfCanceled();if(e.message?.contains("E_INTEGRITY: Creator acquired specialist execution receipt")==true)throw e
            effort.record(0);row.put("complete",false).put("technicalState","acquired-observation-unavailable");return false}
    }
    fun text(sha:String,text:String):JSONObject=textPass(sha,text,null)
    private fun textPass(sha:String,text:String,share:Long?):JSONObject{
        val before=effort.spent()
        fun admitted()=if(share==null)effort.next()else effort.nextWithin(before,share)
        val result=report(sha,"text")
        var attempted=0L
        var completed=0L
        val bytes=text.toByteArray(Charsets.UTF_8).size
        val extent=card.context-2
        for(span in NexusCreatorPerceptionCore.spans(text,extent)){
            if(!admitted()||!card.operations.containsKey("text"))break
            attempted+=(span.end-span.start)
            if(invoke(result,JSONObject().put("startByte",span.start).put("endByte",span.end)
                .put("windowKind","primary").put("leftBoundaryCandidate",span.leftBoundaryCandidate).put("rightBoundaryCandidate",span.rightBoundaryCandidate),span.text))completed+=(span.end-span.start)
        }
        // Full initial coverage has priority over re-observing a local
        // boundary. Bridge windows use only remaining real execution work;
        // they do not inflate the primary unique source-byte coverage.
        var bridgesAttempted=0;var bridgesCompleted=0
        if(attempted==bytes.toLong()&&admitted()){
            var previous:NexusCreatorPerceptionCore.Span?=null
            for(span in NexusCreatorPerceptionCore.spans(text,extent)){
                if(!admitted())break
                previous?.let{prior->NexusCreatorPerceptionCore.bridge(prior,span,extent)?.let{bridge->
                    bridgesAttempted++
                    if(invoke(result,JSONObject().put("startByte",bridge.start).put("endByte",bridge.end)
                        .put("windowKind","boundary-bridge").put("crossesByteBoundary",prior.end)
                        .put("leftBoundaryCandidate",bridge.leftBoundaryCandidate).put("rightBoundaryCandidate",bridge.rightBoundaryCandidate),bridge.text))bridgesCompleted++
                }}
                previous=span
            }
        }
        return result.put("sourceBytes",bytes).put("attemptedBytes",attempted).put("completedBytes",completed)
            .put("allBytesInterpreted",completed==bytes.toLong()&&completed>0).put("bridgesAttempted",bridgesAttempted).put("bridgesCompleted",bridgesCompleted)
    }

    private fun imageTensor(file:File,w:Int,h:Int):JSONObject{
        require(NexusJournalWire.admitLocal(Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),4L),4))
        val o=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,o)
        require(o.outWidth>0&&o.outHeight>0)
        o.inJustDecodeBounds=false;o.inSampleSize=1;o.inScaled=false;o.inPreferredConfig=Bitmap.Config.ARGB_8888
        while(maxOf(o.outWidth.toLong(),o.outHeight.toLong())/o.inSampleSize>maxOf(w,h).toLong()*2) o.inSampleSize*=2
        val b=requireNotNull(BitmapFactory.decodeFile(file.path,o))
        try{
            val projected=Bitmap.createScaledBitmap(b,w,h,true)
            try{
                val pixels=IntArray(Math.multiplyExact(w,h))
                projected.getPixels(pixels,0,w,0,0,w,h)
                val values=JSONArray()
                for(shift in listOf(16,8,0,24))for(v in pixels)values.put(((v ushr shift) and 255)/127.5-1.0)
                return JSONObject().put("shape",JSONArray(listOf(1,4,h,w))).put("values",values)
            }finally{if(projected!==b)projected.recycle()}
        }finally{b.recycle()}
    }
    /** Decode only the source-local rectangle. Larger rectangles are
     * downsampled; native-sized leaves are never downsampled, and edge leaves
     * retain actual scale via transparent padding rather than stretching. */
    @Suppress("DEPRECATION")
    private fun regionTensor(decoder:BitmapRegionDecoder?,full:Bitmap?,region:NexusCreatorPerceptionCore.Region,w:Int,h:Int,scope:JSONObject):JSONObject{
        require(NexusJournalWire.admitLocal(Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),4L),4))
        val options=BitmapFactory.Options().apply{inPreferredConfig=Bitmap.Config.ARGB_8888;inScaled=false;inSampleSize=1}
        while(maxOf(region.width.toLong()/options.inSampleSize/w,region.height.toLong()/options.inSampleSize/h)>2L)
            options.inSampleSize*=2
        val b=if(decoder!=null)requireNotNull(decoder.decodeRegion(Rect(region.left,region.top,region.right,region.bottom),options))
            else Bitmap.createBitmap(checkNotNull(full),region.left,region.top,region.width,region.height)
        try{
            if(region.nativeExtent(w,h))require(b.width==region.width&&b.height==region.height)
            val ratio=minOf(1.0,w.toDouble()/b.width,h.toDouble()/b.height)
            val actualWidth=maxOf(1,(b.width*ratio).toInt())
            val actualHeight=maxOf(1,(b.height*ratio).toInt())
            val projected=Bitmap.createScaledBitmap(b,actualWidth,actualHeight,true)
            try{
                val pixels=IntArray(Math.multiplyExact(w,h))
                val offsetX=(w-actualWidth)/2;val offsetY=(h-actualHeight)/2
                projected.getPixels(pixels,offsetY*w+offsetX,w,0,0,actualWidth,actualHeight)
                scope.put("sampleSize",if(decoder==null)1 else options.inSampleSize)
                    .put("validTensorRect",JSONArray(listOf(offsetX,offsetY,offsetX+actualWidth,offsetY+actualHeight)))
                    .put("padding","transparent")
                val values=JSONArray()
                for(shift in listOf(16,8,0,24))for(v in pixels)values.put(((v ushr shift) and 255)/127.5-1.0)
                return JSONObject().put("shape",JSONArray(listOf(1,4,h,w))).put("values",values)
            }finally{if(projected!==b)projected.recycle()}
        }finally{if(b!==full)b.recycle()}
    }
    @Suppress("DEPRECATION")
    fun image(ref:NexusDirectReferenceCreator.Source):JSONObject=imagePass(ref,report(ref.sha,"image"),false,null)

    /** Give every distinct actual Character original a whole-image acquired
     * observation before any source consumes the expensive native-detail
     * budget. Reuse those exact completed/failed windows, then partition
     * remaining real measured work across sources without rescanning roots. */
    fun characterImages(refs:List<NexusDirectReferenceCreator.Source>):List<JSONObject>{
        val reports=refs.map{ref->imagePass(ref,report(ref.sha,"image"),true,null)}
        for((i,ref) in refs.withIndex()){
            signal.throwIfCanceled()
            imagePass(ref,reports[i],false,effort.fairShare(refs.size-i))
        }
        return reports
    }
    /** Theme meaning is jointly acquired from the brief and exact selected
     * illustrations. Allow the text head and each whole original to consume
     * real work before native-detail regions refine the independent sources.
     * The old image-only order could exhaust the entire budget before ever
     * interpreting the authored relation. */
    fun themeEvidence(sha:String,text:String,refs:List<NexusDirectReferenceCreator.Source>):Pair<JSONObject,List<JSONObject>>{
        val authored=textPass(sha,text,effort.fairShare(refs.size+1))
        val reports=refs.mapIndexed{i,ref->imagePass(ref,report(ref.sha,"image"),true,effort.fairShare(refs.size-i))}
        for((i,ref) in refs.withIndex()){
            signal.throwIfCanceled()
            imagePass(ref,reports[i],false,effort.fairShare(refs.size-i))
        }
        return authored to reports
    }

    private fun imagePass(ref:NexusDirectReferenceCreator.Source,result:JSONObject,coarseOnly:Boolean,share:Long?):JSONObject{
        val start=effort.spent()
        fun admitted()=if(share==null)effort.next()else effort.nextWithin(start,share)
        val dims=card.windows["image"]
        if(dims==null||dims.size!=3||dims[0]!=4||!admitted()||!card.operations.containsKey("image"))return result
        val h=dims[1];val w=dims[2]
        var nativeAttempted=0L
        var nativeCompleted=0L
        var regionsAttempted=0L
        var regionsCompleted=0L
        var decoder:BitmapRegionDecoder?=null
        var full:Bitmap?=null
        try{
            val originalW=ref.observation.getInt("width");val originalH=ref.observation.getInt("height")
            val plan=NexusCreatorPerceptionCore.RasterPlan(originalW,originalH,w,h,ref.observation.optJSONObject("originalResolutionSurvey"))
            result.put("originalPixels",plan.root.area)
            val prior=hashMapOf<String,JSONObject>()
            val rows=result.getJSONArray("windows")
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val scope=row.getJSONObject("scope")
                val id=scope.getString("regionId");require(prior.put(id,row)==null)
                regionsAttempted++;val complete=row.optBoolean("complete")&&(row.optJSONArray("alternatives")?.length()?:0)>0
                if(complete)regionsCompleted++
                if(scope.optBoolean("nativeResolutionWindow")){
                    val r=scope.getJSONArray("encodedRasterRect")
                    val area=Math.multiplyExact((r.getInt(2)-r.getInt(0)).toLong(),(r.getInt(3)-r.getInt(1)).toLong())
                    nativeAttempted+=area;if(complete)nativeCompleted+=area
                }
            }
            for(region in plan.regions()){
                signal.throwIfCanceled()
                if(coarseOnly&&region.parent!=null)break
                if(prior.containsKey(region.id))continue
                if(!admitted())break
                val scope=JSONObject().put("regionId",region.id).put("parentRegionId",region.parent?:JSONObject.NULL)
                    .put("encodedRasterRect",region.coordinates()).put("sourceWidth",originalW).put("sourceHeight",originalH)
                    .put("headWidth",w).put("headHeight",h).put("depth",region.depth)
                    .put("nativeResolutionWindow",region.nativeExtent(w,h)).put("measuredDetail",plan.detail(region))
                val conditioning=NexusCreatorPerceptionCore.regionCondition(region,region.parent?.let(prior::get),card.context-2)
                scope.put("provisionalParentConditioning",conditioning)
                val media=if(region.parent==null&&!region.nativeExtent(w,h)){
                    scope.put("projection","whole-original-resampled")
                    if(w==32&&h==32&&ref.observation.has("rgba"))NexusVisualKnowledge.tensor(ref.observation.getString("rgba"),32)
                    else if(w==64&&h==64&&ref.observation.has("detailRgba"))NexusVisualKnowledge.tensor(ref.observation.getString("detailRgba"),64)
                    else imageTensor(ref.file,w,h)
                }else{
                    scope.put("projection","encoded-raster-region")
                    if(decoder==null&&full==null){
                        decoder=try{BitmapRegionDecoder.newInstance(ref.file.path,false)}
                            catch(_:java.io.IOException){null}catch(_:IllegalArgumentException){null}catch(_:UnsupportedOperationException){null}
                        if(decoder==null){
                            require(NexusJournalWire.admitLocal(Math.multiplyExact(plan.root.area,4L),4))
                            full=requireNotNull(BitmapFactory.decodeFile(ref.file.path,BitmapFactory.Options().apply{
                                inPreferredConfig=Bitmap.Config.ARGB_8888;inScaled=false;inSampleSize=1}))
                            require(full.width==originalW&&full.height==originalH)
                        }else require(decoder.width==originalW&&decoder.height==originalH)
                    }
                    regionTensor(decoder,full,region,w,h,scope)
                }
                val before=rows.length()
                val completed=invoke(result,scope,conditioning,media)
                if(rows.length()==before)break
                val row=rows.getJSONObject(rows.length()-1)
                prior[region.id]=row
                regionsAttempted++
                if(completed)regionsCompleted++
                if(region.nativeExtent(w,h)){
                    nativeAttempted+=region.area
                    if(completed)nativeCompleted+=region.area
                }
                if(coarseOnly)break
                // Failed/ambiguous semantics do not establish that later
                // diverse regions are useless. Continue within measured work.
            }
            result.put("originalPixels",plan.root.area).put("nativePixelsAttempted",nativeAttempted)
                .put("nativePixelsWithCompletedSearch",nativeCompleted)
                .put("nativeCoverageAttempted",nativeAttempted==plan.root.area)
                .put("allNativeRegionsCompletedSearch",nativeCompleted==plan.root.area)
        }catch(e:OperationCanceledException){throw e}
        catch(e:Exception){signal.throwIfCanceled();result.put("technicalState","projection-unavailable")}
        finally{decoder?.recycle();full?.recycle()}
        return result.put("regionsAttempted",regionsAttempted).put("regionsWithCompletedSearch",regionsCompleted)
            .put("nativePixelsAttempted",nativeAttempted).put("nativePixelsWithCompletedSearch",nativeCompleted)
            .put("fullResolutionSemanticsClaimed",false)
    }
    // Allocate real observation work across distinct originals before any
    // recording can consume it all. Start with distributed native windows,
    // then progressively refine uncovered temporal intervals.
    fun artistAudio(refs:List<NexusDirectReferenceCreator.Source>):List<JSONObject>{
        val reports=refs.map{report(it.sha,"audio")}
        for((i,ref) in refs.withIndex())audioPass(ref,reports[i],effort.fairShare(refs.size-i))
        return reports
    }
    fun audio(ref:NexusDirectReferenceCreator.Source):JSONObject=audioPass(ref,report(ref.sha,"audio"),effort.remaining())
    private fun audioPass(ref:NexusDirectReferenceCreator.Source,result:JSONObject,share:Long):JSONObject{
        val before=effort.spent()
        val dims=card.windows["audio"]
        val file=ref.decodedAudio
        if(file==null||dims==null||dims.size!=2||!card.operations.containsKey("audio")||!effort.nextWithin(before,share))return result
        try{
            RandomAccessFile(file,"r").use{f->
                val fmt=NexusPcmEdit.inspect(f);val channels=dims[0];val window=dims[1]
                val total=fmt.frames
                require(channels>0&&window>0&&total>0)
                require(NexusJournalWire.admitLocal(Math.multiplyExact(Math.multiplyExact(channels.toLong(),window.toLong()),8L),4))
                val positions=NexusCreatorPerceptionCore.temporalPartitions(total,window)
                for(start in positions){
                    if(!effort.nextWithin(before,share))break
                    val valid=minOf(total-start,window.toLong()).toInt()
                    f.seek(Math.addExact(fmt.offset,Math.multiplyExact(start,fmt.align.toLong())))
                    val values=Array(channels){DoubleArray(window)}
                    val frame=DoubleArray(fmt.channels)
                    val bytes=ByteArray(Math.multiplyExact(valid,fmt.align))
                    f.readFully(bytes)
                    var offset=0
                    for(i in 0 until valid){
                        if(i%8192==0)signal.throwIfCanceled()
                        for(ch in frame.indices){
                            var raw=0L
                            for(byte in 0 until fmt.bits/8)raw=raw or ((bytes[offset++].toLong() and 255) shl (byte*8))
                            val sign=1L shl (fmt.bits-1);if(raw>=sign)raw-=sign*2
                            frame[ch]=raw.toDouble()/sign
                        }
                        for(ch in 0 until channels)values[ch][i]=frame[minOf(ch,frame.lastIndex)]
                    }
                    val tensor=JSONArray();for(row in values)for(value in row)tensor.put(value)
                    val media=JSONObject().put("shape",JSONArray(listOf(1,channels,window))).put("values",tensor)
                    invoke(result,JSONObject().put("startFrame",start).put("validFrames",valid)
                        .put("paddingFrames",window-valid).put("originalChannels",fmt.channels).put("projectedChannels",channels)
                        .put("sampleRate",fmt.rate),"",media)
                }
                result.put("decodedFrames",total).put("temporalPartitionPolicy","disjoint-bisection-v1").put("fullRecordingSemanticsClaimed",false)
            }
        }catch(e:OperationCanceledException){throw e}catch(e:Exception){signal.throwIfCanceled();result.put("technicalState","projection-unavailable")}
        return result
    }
    companion object{
        private fun workStore(c:Context)=c.getSharedPreferences("nexus-e09-whole-image-work",Context.MODE_PRIVATE)
        internal fun wholeCharacterWork(c:Context,pin:NexusPrivateReviewSource.Binding):Long=
            workStore(c).getLong(pin.sha,0L).coerceAtLeast(0L)
        @Synchronized private fun recordWholeCharacterWork(c:Context,pin:NexusPrivateReviewSource.Binding,work:Long){
            val prior=wholeCharacterWork(c,pin)
            if(work>prior)workStore(c).edit().putLong(pin.sha,work).commit()
        }
        fun open(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,native:NativePackage,specialistRoute:JSONObject?=null,trackCharacterWork:Boolean=false):NexusDirectCreatorPerception?{
            try{
                val kept=NexusIntegratedExecutables.retained(c,pin);require(!kept.candidate)
                fun q(op:String)=JSONObject().put("method","nativeQuery").put("operation",op).put("namespace",pin.namespace).put("revision",pin.revision)
                val meta=JSONObject(native.request(q("manifestMetadata").put("manifestChunk",kept.manifest).toString()))
                require(meta.getBoolean("complete")&&meta.getString("namespace")==pin.namespace&&meta.getString("profile")=="E09"&&
                    meta.getString("revision")==pin.revision&&meta.getString("manifestChunk")==kept.manifest)
                fun record(id:String,type:String):JSONObject{
                    signal.throwIfCanceled()
                    val r=JSONObject(native.request(q("get").put("kind","objects").put("id",id).put("limit",1).toString()))
                    require(r.getBoolean("complete"));val rows=r.getJSONArray("records");require(rows.length()==1)
                    val entry=rows.getJSONObject(0);require(entry.getString("id")==id&&entry.getString("type")==type)
                    return entry.getJSONObject("payload")
                }
                val exports=meta.getJSONObject("exports")
                val root=record(exports.getJSONObject("asterion.profile").getString("object"),"asterion:profile")
                val cards=root.getJSONObject("content").getJSONArray("executable.production")
                for(i in 0 until cards.length()){
                    val card=NexusCreatorPerceptionCore.Card.parse(record(cards.getString(i),"owned:production-interface"),exports)?:continue
                    if(card.operations.isNotEmpty())return NexusDirectCreatorPerception(c,pin,signal,native,card,kept.admission.resources.getLong("work"),specialistRoute,trackCharacterWork)
                }
            }catch(e:OperationCanceledException){throw e}catch(e:Exception){signal.throwIfCanceled()}
            return null
        }
    }
}
