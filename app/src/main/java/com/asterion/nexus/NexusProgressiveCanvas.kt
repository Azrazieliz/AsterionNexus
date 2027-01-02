package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.security.DigestOutputStream
import java.security.DigestInputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.*

/** A persistent row-major journal of learned windows. Restart replays
 * verified bytes through the compositor, never the acquired flow. */
internal object NexusProgressiveCanvas {
    private val p=NexusCorpusProtocol
    // Transport ceiling in NativePackage.request0, not a learned image grid.
    private const val JNI_REQUEST_BYTES=4L*1024*1024
    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun rgba(hex:String):ByteArray{
        require(hex.length%8==0)
        return ByteArray(hex.length/2){(16*hex[2*it].digitToInt(16)+hex[2*it+1].digitToInt(16)).toByte()}
    }
    private fun wire(bytes:ByteArray):String{
        val digits="0123456789abcdef"
        return buildString(bytes.size*2){for(b in bytes){
            append(digits[(b.toInt() ushr 4) and 15]);append(digits[b.toInt() and 15])
        }}
    }
    private class ReviewResources(private val spec:JSONObject){
        init{require(spec.getString("schema")=="asterion.canvas-review-resources/1")}
        private fun positive(key:String)=spec.getLong(key).also{require(it>0)}
        fun preservationWork(axis:Int):Long{
            var radius=1L;var levels=0L
            while(radius<axis){levels++;radius*=2}
            return 128+64*levels
        }
        fun pixels(template:JSONObject,parts:Int,links:Int,preservation:Boolean,rasterOnly:Boolean,axis:Int):Int{
            // Header growth, UTF-16/UTF-8 copies, decoded JSON and both live
            // rasters are admitted before constructing the large strings.
            val header=template.toString().toByteArray(Charsets.UTF_8).size.toLong()+1024
            val encoded=if(preservation)18L else 8L
            val fixed=positive("fixedBytes")+if(rasterOnly)0L else (parts.toLong()+links)*positive("sceneBytesPerItem")
            val subjects=template.optJSONObject("artworkConstruction")?.optJSONArray("characters")?.length()?.toLong()?:0L
            val legacy=template.optJSONArray("knowledge")?.let{rules->(0 until rules.length()).count{rules.getJSONObject(it).optString("profile")=="K01"}.toLong()}?:0L
            val appearance=maxOf(subjects,legacy)
            val scratch=positive(if(rasterOnly)"rasterBytesPerPixel" else "sceneBytesPerPixel")+if(!rasterOnly&&appearance>0)96L else 0L
            val native=positive("maximumWorkingBytes")-fixed-header*16
            val runtime=Runtime.getRuntime()
            val headroom=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
            val java=headroom/4-fixed-header*16
            val work=(if(rasterOnly)0L else positive("sceneBaseWorkPerPixel")+
                parts*positive("scenePartWorkPerPixel")+links*positive("sceneLinkWorkPerPixel")+
                appearance*appearance*8192L)+
                if(preservation)preservationWork(axis) else 0L
            val capacity=minOf((JNI_REQUEST_BYTES-header)/encoded,native/(scratch+encoded*16),
                java/(scratch+encoded*16),positive("maximumWork")/work.coerceAtLeast(1),Int.MAX_VALUE.toLong())
            require(capacity>0){"The admitted memory or request budget cannot hold this canvas observation"}
            return capacity.toInt()
        }
    }
    private fun reviewed(native:NativePackage,revision:String,q:JSONObject):JSONObject{
        val text=q.toString()
        require(text.length.toLong()<=JNI_REQUEST_BYTES&&text.toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){
            "Canvas observation exceeds the native request transport"
        }
        return JSONObject(native.request(text)).also{
            require(it.getString("revision")==revision&&!it.getBoolean("qualityAccepted"))
        }
    }
    private fun rasterDigest(layer:Layer,signal:CancellationSignal):String{
        val expected=layer.w.toLong()*layer.h*4
        require(layer.file.length()==expected)
        val hash=MessageDigest.getInstance("SHA-256");var bytes=0L
        layer.file.inputStream().buffered().use{input->
            val block=ByteArray(65536)
            while(true){
                signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                hash.update(block,0,n);bytes+=n
            }
        }
        require(bytes==expected&&layer.file.length()==expected)
        return p.hex(hash.digest())
    }
    private fun projectedMask(edit:Rect,w:Int,h:Int,sourceW:Int,sourceH:Int):ByteArray{
        return ByteArray(w*h){i->
            val x=(((i%w+0.5)*sourceW/w)-0.5).coerceIn(0.0,sourceW-1.0)
            val y=(((i/w+0.5)*sourceH/h)-0.5).coerceIn(0.0,sourceH-1.0)
            val left=x.toInt();val top=y.toInt()
            val right=if(x>left)min(left+1,sourceW-1) else left
            val bottom=if(y>top)min(top+1,sourceH-1) else top
            // A projected pixel is editable if any contributing source
            // pixel is editable; it cannot certify preservation at an edge.
            if(left<edit.right&&right>=edit.left&&top<edit.bottom&&bottom>=edit.top)255.toByte()else 0.toByte()
        }
    }
    private fun preservation(native:NativePackage,revision:String,resources:ReviewResources,layer:Layer,reference:Layer,
                             sourceSha:String,referenceSha:String,edit:Rect,signal:CancellationSignal):JSONObject{
        require(layer.w==reference.w&&layer.h==reference.h)
        val q=JSONObject().put("method","nativeCanvas").put("mode","reviewRaster").put("expected",revision)
            .put("regime","selective-transformation").put("sourceSha256",sourceSha).put("referenceRasterSha256",referenceSha)
            .put("rgba","").put("referenceRgba","").put("editableMask","")
            .put("window",JSONObject().put("x",0).put("y",0).put("canvasWidth",layer.w).put("canvasHeight",layer.h))
        val capacity=resources.pixels(q,0,0,true,true,max(layer.w,layer.h))
        val bw=min(layer.w,capacity);val bh=min(layer.h,max(1,capacity/bw))
        val sums=DoubleArray(4);var protectedPixels=0L;var editable=0L;var changed=0L;var editChange=0.0;var maximum=0.0;var windows=0L
        val bounds=intArrayOf(layer.w,layer.h,0,0)
        val scales=sortedMapOf<Int,JSONObject>()
        RandomAccessFile(layer.file,"r").use{actual->RandomAccessFile(reference.file,"r").use{original->
            for(y in 0 until layer.h step bh)for(x in 0 until layer.w step bw){
                signal.throwIfCanceled()
                val w=min(bw,layer.w-x);val h=min(bh,layer.h-y)
                val pixels=layer.project(actual,x,y,w,h,layer.w,layer.h,signal)
                val ref=reference.project(original,x,y,w,h,layer.w,layer.h,signal)
                val mask=ByteArray(w*h){i->if(edit.contains(x+i%w,y+i/w))255.toByte()else 0.toByte()}
                q.put("width",w).put("height",h).put("rgba",wire(pixels)).put("referenceRgba",wire(ref)).put("editableMask",wire(mask))
                    .put("window",JSONObject().put("x",x).put("y",y).put("canvasWidth",layer.w).put("canvasHeight",layer.h))
                val observed=reviewed(native,revision,q).getJSONObject("regime")
                require(observed.getString("coverage")=="exact-window"&&observed.getString("sourceSha256")==sourceSha&&
                    observed.getString("referenceRasterSha256")==referenceSha&&
                    observed.getString("actualWindowSha256")==p.hex(digest(pixels))&&
                    observed.getString("referenceWindowSha256")==p.hex(digest(ref))&&
                    observed.getString("editableMaskSha256")==p.hex(digest(mask))&&
                    listOf("x","y","canvasWidth","canvasHeight").all{
                        observed.getJSONObject("window").getInt(it)==q.getJSONObject("window").getInt(it)}&&
                    observed.getJSONArray("observedResolution").toString()==JSONArray(listOf(w,h)).toString())
                val keep=observed.getLong("protectedPixels");val change=observed.getLong("editablePixels")
                require(keep>=0&&change>=0&&keep+change==w.toLong()*h)
                protectedPixels+=keep;editable+=change;changed+=observed.getLong("changedProtectedPixels");windows++
                if(keep>0){
                    val mae=observed.getJSONArray("channelMAE")
                    for(k in 0..3)sums[k]+=mae.getDouble(k)*keep
                    maximum=max(maximum,observed.getDouble("maximumProtectedError"))
                }
                if(change>0)editChange+=observed.getDouble("meanEditableChange")*change
                observed.optJSONArray("changedProtectedBounds")?.let{box->
                    bounds[0]=min(bounds[0],x+box.getInt(0));bounds[1]=min(bounds[1],y+box.getInt(1))
                    bounds[2]=max(bounds[2],x+box.getInt(2));bounds[3]=max(bounds[3],y+box.getInt(3))
                }
                val measured=observed.getJSONArray("spatialDifferenceScales")
                for(i in 0 until measured.length()){
                    val row=measured.getJSONObject(i);val radius=row.getInt("radiusPixels")
                    val total=scales.getOrPut(radius){JSONObject().put("radiusPixels",radius)
                        .put("horizontalDifference",0.0).put("verticalDifference",0.0).put("horizontalPairs",0L).put("verticalPairs",0L)}
                    for(key in listOf("horizontalDifference","verticalDifference"))total.put(key,total.getDouble(key)+row.getDouble(key))
                    for(key in listOf("horizontalPairs","verticalPairs"))total.put(key,total.getLong(key)+row.getLong(key))
                }
                // Release previous large strings before the next allocation.
                q.put("rgba","").put("referenceRgba","").put("editableMask","")
            }
        }}
        require(protectedPixels+editable==layer.w.toLong()*layer.h&&editable==edit.width().toLong()*edit.height())
        require(rasterDigest(reference,signal)==referenceSha){"The decoded source changed during pixel review"}
        val exact=JSONObject().put("kind","selective-transformation").put("sourceSha256",sourceSha)
            .put("referenceRasterSha256",referenceSha).put("actualRasterSha256",rasterDigest(layer,signal))
            .put("referenceFidelityUsed",true).put("coverage","complete-original-pixels").put("coveredPixels",protectedPixels+editable)
            .put("observedResolution",JSONArray(listOf(layer.w,layer.h))).put("windows",windows)
            .put("protectedPixels",protectedPixels).put("editablePixels",editable).put("changedProtectedPixels",changed)
            .put("maximumProtectedError",if(protectedPixels>0)maximum else JSONObject.NULL)
            .put("channelMAE",if(protectedPixels>0)JSONArray(sums.map{it/protectedPixels})else JSONObject.NULL)
            .put("changedProtectedBounds",if(changed>0)JSONArray(bounds.toList())else JSONObject.NULL)
            .put("meanEditableChange",if(editable>0)editChange/editable else JSONObject.NULL)
            .put("editableRectangle",JSONArray(listOf(edit.left,edit.top,edit.right,edit.bottom)))
            .put("pixelPreservation",if(protectedPixels==0L)"not-applicable-no-protected-pixels" else if(changed==0L)"observed-intact" else "observed-violation")
            .put("spatialDifferenceScales",JSONArray(scales.values.toList()))
            .put("finiteDifferenceCoverage","within-window pairs; cross-window pairs were not observed")
            .put("requestedTransformationStatus","requires-independent-observation").put("artisticExcellenceEstablished",false)
        return exact
    }
    /** At most two touched parent scanline spans serve each native row. */
    private class Layer(val file:File,val w:Int,val h:Int,private val coverage:Boolean=false,val linearTransfer:Boolean=false){
        fun project(data:RandomAccessFile,x:Int,y:Int,tw:Int,th:Int,cw:Int,ch:Int,signal:CancellationSignal?=null):ByteArray=
            if(linearTransfer)NexusCanvasProjection.projectLinear(data,w,h,x,y,tw,th,cw,ch){signal?.throwIfCanceled()}
            else NexusCanvasProjection.project(data,w,h,x,y,tw,th,cw,ch,coverage){signal?.throwIfCanceled()}
    }
    private fun repair(parent:Layer,next:Layer,dest:Layer,old:JSONObject,delta:JSONObject,signal:CancellationSignal):Boolean{
        val loss=delta.getJSONArray("losses")
        val parts=old.getJSONArray("parts")
        val affected=mutableSetOf<Int>()
        for(j in 0 until loss.length()){
            val field=loss.getString(j)
            val index=field.substringAfter('/').toIntOrNull()?:continue
            when(field.substringBefore('/')){
                "absent","shape","fragmentation","swatch"->affected.add(index)
                "relation"->{
                    val edge=old.getJSONArray("appliedLinks").getJSONArray(index)
                    for(t in 0 until edge.length())if(t!=1)affected.add(edge.getInt(t))
                }
            }
        }
        val boxes=affected.mapNotNull{index->
            val box=parts.optJSONObject(index)?.getJSONArray("box")?:return@mapNotNull null
            val lo=box.getJSONArray(0);val hi=box.getJSONArray(1)
            val resolution=old.getJSONArray("observedResolution")
            val observedW=resolution.getInt(0);val observedH=resolution.getInt(1)
            require(observedW>0&&observedH>0)
            val sx=next.w.toDouble()/observedW;val sy=next.h.toDouble()/observedH
            Rect((lo.getInt(0)*sx).toInt()-3,(lo.getInt(1)*sy).toInt()-3,
                ceil((hi.getInt(0)+1)*sx).toInt()+3,ceil((hi.getInt(1)+1)*sy).toInt()+3)
        }.distinct()
        if(boxes.isEmpty())return false
        RandomAccessFile(parent.file,"r").use{base->
            DataInputStream(next.file.inputStream().buffered()).use{input->
                dest.file.outputStream().buffered().use{output->
                    val row=ByteArray(next.w*4)
                    for(y in 0 until next.h){
                        signal.throwIfCanceled()
                        input.readFully(row)
                        val active=boxes.filter{y in it.top until it.bottom}
                        if(active.isNotEmpty()){
                            val ref=parent.project(base,0,y,next.w,1,next.w,next.h)
                            for(x in 0 until next.w){
                                val weight=active.maxOf{minOf(min(x-it.left,it.right-x-1),min(y-it.top,it.bottom-y-1))}.coerceIn(0,4)
                                if(weight==0)continue
                                for(k in x*4 until x*4+3)row[k]=(((row[k].toInt() and 255)*(5-weight)+(ref[k].toInt() and 255)*weight)/5).toByte()
                            }
                        }
                        output.write(row)
                    }
                }
            }
        }
        return true
    }
    private fun coherentRepair(parent:Layer,next:Layer,dest:Layer,old:JSONObject,delta:JSONObject,signal:CancellationSignal):JSONObject?{
        val plan=NexusArtworkCoherence.plan(old,delta,next.w,next.h)
        if(plan.regions.isEmpty())return null
        var affected=0L;var changed=0L;var coverage=0L;var core=0L
        RandomAccessFile(parent.file,"r").use{base->
            DataInputStream(next.file.inputStream().buffered()).use{input->
                dest.file.outputStream().buffered().use{output->
                    val row=ByteArray(Math.multiplyExact(next.w,4))
                    for(y in 0 until next.h){
                        signal.throwIfCanceled();input.readFully(row);val active=plan.active(y)
                        if(active.isNotEmpty()){
                            val ref=parent.project(base,0,y,next.w,1,next.w,next.h,signal)
                            for(x in 0 until next.w){
                                val weight=plan.weight(x,y,active);if(weight<=0.0)continue
                                affected++;if(weight==1.0)core++
                                val at=x*4;val alpha=row[at+3]
                                if(NexusArtworkCoherence.blend(row,ref,at,weight)){changed++;if(row[at+3]!=alpha)coverage++}
                            }
                        }
                        output.write(row)
                    }
                    require(input.read()==-1)
                }
            }
        }
        require(dest.file.length()==next.w.toLong()*next.h*4)
        if(changed==0L)return null
        return JSONObject().put("schema",NexusArtworkCoherence.SCHEMA).put("observedRepairRegions",plan.regions.size)
            .put("affectedPixels",affected).put("changedPixels",changed).put("changedCoveragePixels",coverage)
            .put("exactPrecedingCorePixels",core).put("oneContinuousConstruction",true)
            .put("canonicalIdentityEstablished",false)
    }
    /** Restore the retained raster at the requested next resolution without
     * starting another native generation or replacing an incomplete draft. */
    private fun preservePrecedingLevel(parent:Layer,next:Layer,scratch:File,signal:CancellationSignal){
        require(parent.file.canonicalFile!=next.file.canonicalFile&&scratch.canonicalFile==scratch.absoluteFile&&
            next.file.canonicalFile==next.file.absoluteFile&&scratch.canonicalFile!=parent.file.canonicalFile&&scratch!=next.file)
        try{
            RandomAccessFile(parent.file,"r").use{input->
                scratch.outputStream().use{output->
                    val buffered=output.buffered(131072)
                    for(y in 0 until next.h){signal.throwIfCanceled()
                        buffered.write(parent.project(input,0,y,next.w,1,next.w,next.h,signal))}
                    buffered.flush();output.fd.sync()
                }
            }
            require(scratch.length()==next.w.toLong()*next.h*4)
            signal.throwIfCanceled()
            android.system.Os.rename(scratch.path,next.file.path)
        }finally{if(scratch.exists())scratch.delete()}
    }
    private fun origins(n:Int,window:Int):List<Int>{
        if(n<=window)return listOf(0)
        val count=NexusCanvasCapacity.intervals(n,window)
        return object:AbstractList<Int>(){
            override val size=count+1
            override fun get(index:Int):Int{
                require(index in 0..count)
                return (index.toLong()*(n-window)/count).toInt()
            }
        }
    }

    private data class WiderView(val w:Int,val h:Int,val left:Double,val top:Double,val spanW:Double,val spanH:Double,val rgba:ByteArray,val whole:JSONObject?=null){
        fun wire()=whole?:JSONObject().put("schema","asterion.artwork-parent-overview/2").put("width",w).put("height",h)
            .put("frame",JSONArray(listOf(left,top,spanW,spanH))).put("rgba",NexusProgressiveCanvas.wire(rgba))
    }
    private fun wider(parent:Layer,input:RandomAccessFile,next:Layer,x:Int,y:Int,tw:Int,th:Int,scale:Double,signal:CancellationSignal):WiderView{
        require(scale>1.0&&scale.isFinite())
        val spanW=min(next.w.toDouble(),tw*scale);val spanH=min(next.h.toDouble(),th*scale)
        val left=(x+tw/2.0-spanW/2).coerceIn(0.0,next.w-spanW)
        val top=(y+th/2.0-spanH/2).coerceIn(0.0,next.h-spanH)
        val w=(tw/4).coerceAtLeast(8);val h=(th/4).coerceAtLeast(8)
        val projection=if(parent.linearTransfer)NexusCanvasProjection.projectRegionLinear(input,parent.w,parent.h,left,top,spanW,spanH,
            w,h,next.w,next.h,signal::throwIfCanceled)else NexusCanvasProjection.projectRegion(input,parent.w,parent.h,left,top,spanW,spanH,
            w,h,next.w,next.h,true,signal::throwIfCanceled)
        return WiderView(w,h,left,top,spanW,spanH,projection)
    }
    private fun refine(parent:Layer,next:Layer,tw:Int,th:Int,journal:NexusCanvasWindowJournal,edit:Rect?,signal:CancellationSignal,
                       progress:(String)->Unit,creativeCoverage:Boolean=false,contextScale:Double?=null,overlap:NexusArtworkOverlapEvidence?=null,packingPhase:Int=1,wholeParent:WiderView?=null,generate:(Int,Int,ByteArray,WiderView?)->ByteArray):Int{
        val xs=if(packingPhase==1)origins(next.w,tw)else NexusArtworkPackedGrid.origins(next.w,tw,packingPhase).starts
        val ys=if(packingPhase==1)origins(next.h,th)else NexusArtworkPackedGrid.origins(next.h,th,packingPhase).starts
        val sums=FloatArray(next.w*th*4);val mass=FloatArray(next.w*th)
        val row=ByteArray(next.w*4);val base=ByteArray(next.w*4)
        val wx=FloatArray(tw){sin(Math.PI*(it+0.5)/tw).toFloat().let{v->v*v}}
        val wy=FloatArray(th){sin(Math.PI*(it+0.5)/th).toFloat().let{v->v*v}}
        val toLinear=FloatArray(256){i->
            val v=i/255.0
            (if(v<=0.04045)v/12.92 else ((v+0.055)/1.055).pow(2.4)).toFloat()
        }
        fun srgb(x:Float):Byte{
            val v=x.coerceIn(0f,1f)
            return ((if(v<=0.0031308f)12.92*v else 1.055*v.toDouble().pow(1.0/2.4)-0.055)*255).roundToInt().toByte()
        }
        var changes=0
        RandomAccessFile(parent.file,"r").use{input->
            next.file.outputStream().buffered(131072).use{output->
                for((iy,y) in ys.withIndex()){
                    signal.throwIfCanceled()
                    for(x in xs){
                        if(edit!=null&&!Rect.intersects(edit,Rect(x,y,x+tw,y+th)))continue
                        val data=generate(x,y,parent.project(input,x,y,tw,th,next.w,next.h,signal),
                            wholeParent?:contextScale?.let{wider(parent,input,next,x,y,tw,th,it,signal)})
                        overlap?.window()
                        for(j in 0 until min(th,next.h-y))for(i in 0 until min(tw,next.w-x)){
                            val at=((y+j)%th)*next.w+x+i
                            val from=(j*tw+i)*4
                            val scale=wx[i]*wy[j]
                            val alpha=data[from+3].toInt() and 255
                            val colourWeight=if(creativeCoverage)scale*(alpha/255f) else scale
                            if(creativeCoverage&&overlap!=null)overlap.observe(scale,mass[at],alpha,sums[at*4+3],
                                sums[at*4],sums[at*4+1],sums[at*4+2],toLinear[data[from].toInt() and 255],
                                toLinear[data[from+1].toInt() and 255],toLinear[data[from+2].toInt() and 255])
                            for(c in 0..2)sums[at*4+c]+=colourWeight*toLinear[data[from+c].toInt() and 255]
                            sums[at*4+3]+=scale*alpha
                            mass[at]+=scale
                        }
                    }
                    val end=ys.getOrNull(iy+1)?:next.h
                    for(v in y until end){
                        if(edit!=null){input.seek(v.toLong()*next.w*4);input.readFully(base)}
                        for(u in 0 until next.w){
                            val at=(v%th)*next.w+u
                            val preserve=edit!=null&&!edit.contains(u,v)
                            if(!preserve)require(mass[at]>0f)
                            for(k in 0..3){
                                val q=at*4+k
                                val idx=u*4+k
                                row[idx]=when{
                                    preserve||edit!=null&&k==3->base[idx]
                                    k==3->(sums[q]/mass[at]).roundToInt().coerceIn(0,255).toByte()
                                    else->if(creativeCoverage){
                                        val covered=sums[at*4+3]/255f
                                        if(covered>0f)srgb(sums[q]/covered) else 0.toByte()
                                    }else srgb(sums[q]/mass[at])
                                }
                                if(edit!=null&&row[idx]!=base[idx])changes++
                                sums[q]=0f
                            }
                            mass[at]=0f
                        }
                        output.write(row)
                    }
                    progress("${next.w} × ${next.h} · row $end · ${journal.index} learned windows")
                }
            }
        }
        require(next.file.length()==next.w.toLong()*next.h*4)
        return changes
    }

    @Suppress("DEPRECATION")
    private fun original(file:File,layer:Layer,signal:CancellationSignal,opaque:Boolean=false){
        val d=checkNotNull(BitmapRegionDecoder.newInstance(file.path,false))
        try{
            require(d.width==layer.w&&d.height==layer.h){"Use the original pixel dimensions for an edit"}
            layer.file.outputStream().buffered().use{out->
                val rows=(262144/layer.w).coerceIn(1,32)
                for(y in 0 until layer.h step rows){
                    signal.throwIfCanceled()
                    val bitmap=checkNotNull(d.decodeRegion(Rect(0,y,layer.w,min(y+rows,layer.h)),BitmapFactory.Options().apply{inScaled=false}))
                    try{
                        val decoded=rgba(NexusRasterSurvey.hex(bitmap))
                        if(opaque)for(i in 3 until decoded.size step 4)require(decoded[i].toInt()==-1){
                            "For transparency, open the general canvas instead."
                        }
                        out.write(decoded)
                    }finally{bitmap.recycle()}
                }
            }
        }finally{d.recycle()}
    }

    private fun straightOriginal(c:Context,file:File,layer:Layer,sha:String,signal:CancellationSignal){
        val digest=MessageDigest.getInstance("SHA-256")
        var readiness=0L
        fun check(){
            signal.throwIfCanceled()
            val now=android.os.SystemClock.elapsedRealtime()
            if(now>=readiness){NexusPhoneBudget.ready(c,signal);readiness=now+750L}
        }
        check()
        layer.file.outputStream().buffered(65536).use{out->
            DataInputStream(DigestInputStream(file.inputStream().buffered(65536),digest)).use{input->
                NexusCanvasPngProof.decode(input,layer.w,layer.h,{bytes,offset,length->out.write(bytes,offset,length)},::check)
                require(input.read()==-1)
            }
        }
        require(p.hex(digest.digest())==sha&&layer.file.length()==layer.w.toLong()*layer.h*4){
            "The original retained RGBA did not reopen exactly."
        }
    }

    /** Decode a separately verified original into disposable straight RGBA
     * for the same acquired Artwork encoder observation as a new result. */
    fun decodeArtworkOriginal(source:File,raw:File,width:Int,height:Int,signal:CancellationSignal){
        original(source,Layer(raw,width,height,true),signal)
        require(raw.length()==NexusCanvasCapacity.pixels(width,height)*4)
    }

    fun texture(source:File,destination:File,width:Int,height:Int,signal:CancellationSignal,limit:Long=NexusCanvasCapacity.encoded(width,height)){
        val raw=File(checkNotNull(destination.parentFile),"texture.rgba")
        val layer=Layer(raw,width,height)
        try{original(source,layer,signal);png(layer,destination,signal,limit)}finally{raw.delete()}
    }

    fun encodeRaw(source:File,file:File,width:Int,height:Int,signal:CancellationSignal,limit:Long=NexusCanvasCapacity.encoded(width,height)){
        require(source.length()==width.toLong()*height*4)
        png(Layer(source,width,height),file,signal,limit)
    }

    private fun png(layer:Layer,file:File,signal:CancellationSignal,limit:Long=Long.MAX_VALUE,raw:MessageDigest?=null):String{
        val hash=MessageDigest.getInstance("SHA-256")
        file.outputStream().use{disk->
            val out=DataOutputStream(DigestOutputStream(disk,hash).buffered(131072))
            var remaining=limit-8
            fun chunk(name:String,data:ByteArray,off:Int=0,len:Int=data.size){
                require(len+12L<=remaining){"Encoded PNG exceeds the approved extent"}
                remaining-=len+12L
                val type=name.toByteArray(Charsets.US_ASCII)
                val crc=CRC32();crc.update(type);crc.update(data,off,len)
                out.writeInt(len);out.write(type);out.write(data,off,len);out.writeInt(crc.value.toInt())
            }
            out.write(byteArrayOf(137.toByte(),80,78,71,13,10,26,10))
            val header=ByteArrayOutputStream()
            DataOutputStream(header).apply{writeInt(layer.w);writeInt(layer.h);write(byteArrayOf(8,6,0,0,0))}
            chunk("IHDR",header.toByteArray())
            val stream=object:OutputStream(){
                override fun write(v:Int){write(byteArrayOf(v.toByte()),0,1)}
                override fun write(data:ByteArray,off:Int,len:Int){if(len>0)chunk("IDAT",data,off,len)}
            }
            DeflaterOutputStream(BufferedOutputStream(stream,65536)).use{z->
                DataInputStream(layer.file.inputStream().buffered()).use{input->
                    val row=ByteArray(layer.w*4)
                    repeat(layer.h){signal.throwIfCanceled();input.readFully(row);raw?.update(row);z.write(0);z.write(row)}
                    require(input.read()==-1){"Trailing raster data"}
                }
            }
            chunk("IEND",ByteArray(0))
            out.flush();disk.fd.sync()
        }
        return p.hex(hash.digest())
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,brief:String,width:Int,height:Int,seed:String,
            selected:List<JSONObject>,uri:Uri?,rect:Rect?,signal:CancellationSignal,measurement:((File,JSONObject)->Unit)?=null,review:((JSONObject)->Unit)?=null,approved:NexusCanvasCapacity.Plan?=null,project:String?=null,permit:String?=null,
            retainedEdit:NexusCanvasOriginal?=null,onSaved:((NexusIntegratedResults.Saved)->Unit)?=null,
            signedTask:JSONObject?=null,checkSignedTask:((NativePackage?)->Unit)?=null,
            checkSignedConditioning:((JSONArray)->Unit)?=null,artwork:NexusArtworkPlan?=null,
            privateReview:NexusArtworkPrivateReview.Opening?=null,onPrivateSaved:((NexusArtworkPrivateReview.Result)->Unit)?=null,
            subjectLocalizerDigest:String?=null,originalInitiative:String?=null,originalSelection:String?=null,
            onTechnicalFailure:((JSONObject)->Unit)?=null,subordinateStylePin:JSONObject?=null,
            ownerReferences:List<E04Original> = emptyList(),ownerReferenceLayout:Boolean=false,matchedCoherenceProtocol:String?=null,matchedProjectionTransfer:String?=null,initialPrivateProduction:Boolean=false,progress:(String)->Unit){
        require((signedTask==null)==(checkSignedTask==null)&&(signedTask==null)==(checkSignedConditioning==null))
        require(ownerReferences.isEmpty()||artwork!=null&&uri==null&&rect==null&&retainedEdit==null&&measurement==null&&signedTask==null&&artwork.renderingProtocol=="coverage-native/2")
        require(!ownerReferenceLayout||ownerReferences.isNotEmpty())
        originalInitiative?.let{require(p.uuid.matches(it)&&project!=null&&artwork!=null&&privateReview==null&&signedTask==null&&measurement==null&&pin.kind=="integrated")}
        require(onTechnicalFailure==null||originalInitiative!=null)
        require(originalSelection==null||originalInitiative!=null&&originalSelection==NexusArtworkOriginalSelection.PROTOCOL)
        val originalParentAdmission=originalSelection==NexusArtworkOriginalSelection.PROTOCOL
        require((privateReview==null)==(onPrivateSaved==null))
        require(matchedCoherenceProtocol==null||privateReview!=null&&matchedCoherenceProtocol in setOf(NexusArtworkCoherence.SCHEMA,NexusArtworkCoherence.LEGACY))
        if(privateReview!=null){
            // Same complete five-pass generator, separate exact private
            // destination. Never obtain a general-edition or Library lease.
            require(privateReview.pin==pin&&pin.kind=="candidate"&&artwork!=null&&signedTask==null&&measurement==null&&
                project==null&&onSaved==null&&uri==null&&rect==null&&retainedEdit==null&&permit==null)
            NexusArtworkPrivateReview.requireSame(c,privateReview,signal)
        }
        if(signedTask!=null)require(permit==null&&measurement==null&&uri==null&&rect==null&&retainedEdit==null)
        require(retainedEdit==null||(uri==null&&measurement==null))
        require(artwork==null||(pin.profile in setOf("E01","E02")&&uri==null&&rect==null&&measurement==null&&permit==null&&retainedEdit==null))
        require(approved==null||approved.artwork==artwork)
        val artworkCorrection=artwork==null&&pin.profile in setOf("E01","E02")&&approved?.grid?.artworkHead!=null&&
            (uri!=null||retainedEdit!=null)&&rect!=null&&measurement==null&&permit==null
        val artworkRouting=artwork!=null||artworkCorrection
        // Only the independently qualified private first-edition trial may use
        // the ordinary no-prompt input route without a serving edition.
        require(!initialPrivateProduction||privateReview!=null&&brief.isEmpty()&&selected.isEmpty()&&
            ownerReferences.isEmpty()&&artwork?.preference==null&&artwork?.observeLatentPreference==false&&
            matchedCoherenceProtocol==NexusArtworkCoherence.SCHEMA&&matchedProjectionTransfer==NexusCanvasProjection.LINEAR)
        val independent=brief.isEmpty()&&artwork!=null&&signedTask==null&&(privateReview==null||initialPrivateProduction)&&originalInitiative==null
        require(pin.profile in setOf("E01","E02")&&(brief.isNotBlank()||independent)&&seed.isNotBlank())
        NexusCanvasCapacity.pixels(width,height)
        if(width>4096||height>4096)require(approved!=null){"Review a large canvas plan before starting"}
        if(measurement!=null)require(uri==null&&rect==null&&permit==null&&project==null&&review==null&&onSaved==null)
        val oneCopy=measurement!=null||privateReview!=null||NexusCanvasCapacity.samePrivateVolume(c)
        approved?.let{
            require(it.grid.revision==pin.revision&&width==it.width&&height==it.height&&it.edit==(uri!=null||retainedEdit!=null))
            // Retained inputs were admitted at selection and already count
            // against free space. A fresh import still reserves the full copy.
            if(measurement==null&&uri!=null)it.admit(c.noBackupFilesDir,it.original,oneCopy)
            NexusPhoneBudget.ready(c,signal)
        }
        // Development measurements use their own explicitly paired arms.
        val route=if(measurement==null&&privateReview==null)NexusMeasuredProduction.current(c,pin,permit)else null
        if(route!=null)require(seed=="0"&&selected.isEmpty()&&brief.lineSequence().none{it.trimStart().startsWith('@')}&&
            width.toLong()*height>=1048576L&&(rect==null||rect!=Rect(0,0,width,height))){
            "Open the general canvas for other dimensions, inputs, scene markup, seeds or whole-image edits."
        }
        val scene=NexusSceneGoals.parse(brief,independent)
        // Preserve the established input policy of independently measured
        // routes, even if the device has the same PNG under a general edit.
        val lossless=retainedEdit?.straightRgba==true&&route==null&&measurement==null
        val source=retainedEdit?.verified(c,width,height,signal)
            ?:uri?.let{NexusRasterSurvey.capture(c,it,signal,approved?.original?:Long.MAX_VALUE)}
        require((source==null)==(rect==null))
        if(rect!=null)require(!rect.isEmpty&&Rect(0,0,width,height).contains(rect))
        if(artwork!=null&&signedTask==null)require(selected.none{it.optString("profile")=="K02"}){"Run Methodology Knowledge through its own production entry point"}
        val nativeArtwork=if(artworkCorrection)NexusArtworkKnowledge.prepareCorrection(c,selected,signal,pin.profile)else artwork?.let{NexusArtworkKnowledge.prepare(c,selected,seed,it,signal,pin.profile,approved?.grid,JNI_REQUEST_BYTES,subordinateStylePin)}
        val localizer=subjectLocalizerDigest?.let{digest->
            require(privateReview==null&&measurement==null&&route==null&&artwork!=null&&pin.kind=="integrated")
            NexusArtworkSubjectLocalization.read(c,pin,digest)
        }
        // Acquire exact K01 rosters before the long-lived producer session
        // opens. Nested Knowledge sessions would replace its cancellation
        // listener and compete with the resident image codec.
        val transferOriginals=if(localizer?.artifact?.optString("schema")==NexusArtworkSubjectLocalization.TRANSFER&&
            nativeArtwork!=null&&NexusArtworkIdentityReference.subjects(nativeArtwork.construction)==null){
            try{
                val requested=selected.filter{it.optString("profile")=="K01"}
                val verified=requested.mapNotNull{NexusArtworkKnowledge.localizerOriginals(c,it,signal)}.toMap()
                verified.takeIf{it.size==requested.size}
            }catch(error:Exception){signal.throwIfCanceled();null}
        }else null
        val rules=nativeArtwork?.rules?:route?.operators(c,signal)?:NexusVisualKnowledge.production(c,pin.profile,selected,signal)
        checkSignedConditioning?.invoke(rules)
        NexusSceneGoals.compose(scene,rules)
        val regional=JSONArray()
        for(i in 0 until rules.length()){
            val r=rules.getJSONObject(i)
            // Identity and absolute theme position belong to the whole frame.
            if(r.getString("profile") in setOf("K02","K04"))regional.put(r)
        }
        val subordinateStyle=nativeArtwork?.subordinateStyle
        val globalStyleRule=if(artwork?.renderingProtocol=="coverage-native/2")
            (0 until regional.length()).map(regional::getJSONObject).singleOrNull{it.optString("profile")=="K04"&&it.optJSONObject("model")?.optString("kind")=="Tone"&&it.optDouble("strength",0.0)>0.0}
            else null
        val record=JSONObject().put("schema","nexus.progressive-canvas/6").put("comparison",measurement!=null).put("revision",pin.revision)
            .put("executable",pin.sha).put("width",width).put("height",height).put("brief",brief).put("scene",scene)
            .put("seed",p.digest(seed)).put("rules",rules).put("edit",rect?.flattenToString()).put("source",source?.nameWithoutExtension)
        if(artwork!=null){
            localizer?.let{
                record.put("artworkSubjectLocalizerDigest",it.artifact.getString("digest"))
                if(artwork.localizerAreaProjection)record.put("artworkLocalizerAreaProjectionProtocol",NexusArtworkGlobalField.LOCALIZER_AREA_PROJECTION)
            }
            globalStyleRule?.let{record.put("artworkStyleTransportProtocol",NexusArtworkStyleRank.SCHEMA).put("artworkStyleTransportSource",NexusArtworkStyleRank.pin(it))}
            record.put("artworkPlan",artwork.continuousWire())
            if(artwork.coarseMatchedStyleDetail&&artwork.renderingProtocol=="coverage-native/2"&&
                (subordinateStyle!=null||(0 until regional.length()).any{val rule=regional.getJSONObject(it);val field=rule.optJSONObject("structure")?.optJSONObject("field")
                    rule.optString("profile")=="K04"&&(field?.optJSONObject("lift")!=null||field?.optJSONObject("chroma_lift")!=null)}))
                record.put("artworkMatchedStyleDetailProtocol","asterion.k04-coarse-matched-detail/1")
            subordinateStyle?.let{record.put("artworkSubordinateStyleDetail",it.attachment)}
            if(artwork.globalContextFusion&&artwork.renderingProtocol=="coverage-native/2")record.put("artworkGlobalFieldProtocol",NexusArtworkGlobalField.SCHEMA)
            if(artwork.identityGlobalComposition&&record.has("artworkGlobalFieldProtocol"))
                record.put("artworkIdentityGlobalCompositionProtocol",NexusArtworkGlobalField.IDENTITY_COMPOSITION)
            if(artwork.relationalContext)record.put("artworkRelationalContextProtocol",NexusArtworkGlobalField.RELATIONAL_CONTEXT)
            if(artwork.relationalContext&&artwork.scopedAppearanceContext)record.put("artworkScopedContextProtocol",NexusArtworkGlobalField.SCOPED_CONTEXT)
            if(artwork.hybridSubjectContext&&artwork.relationalContext)record.put("artworkHybridSubjectContextProtocol",NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)
            if(artwork.relationalContext&&artwork.foundationSubjectContext)record.put("artworkFoundationSubjectContextProtocol",NexusArtworkGlobalField.FOUNDATION_SUBJECT_CONTEXT)
            if(artwork.foundationGlobalBand)record.put("artworkFoundationGlobalVelocityProtocol",NexusArtworkLattice.GLOBAL_BAND)
            if(artwork.latentDetailDecode)record.put("artworkLatentDetailProtocol",LATENT_DETAIL)
            if(artwork.independentDetailFlow)record.put("artworkIndependentDetailFlowProtocol",INDEPENDENT_DETAIL_FLOW)
            if(artwork.sharedIndependentDetail)record.put("artworkSharedIndependentDetailProtocol",SHARED_INDEPENDENT_DETAIL)
            if(artwork.parentSharedDetail&&artwork.sharedIndependentDetail&&artwork.independentDetailFlow&&artwork.renderingProtocol=="coverage-native/2")
                record.put("artworkParentDetailProtocol",NexusArtworkParentDetail.SCHEMA)
            if(artwork.sharedStructuralRefinement&&artwork.renderingProtocol=="coverage-native/2")record.put("artworkParentStructureProtocol",NexusArtworkStructuralLattice.SCHEMA)
            if(artwork.regionalFineEvidence&&artwork.renderingProtocol=="coverage-native/2")record.put("artworkRegionalFineProtocol",NexusArtworkRegionalTexture.SCHEMA)
            if(artwork.completeDirection&&artwork.renderingProtocol=="coverage-native/2")record.put("artworkCompleteDirectionProtocol",NexusArtworkDirection.SCHEMA)
            if(artwork.globalContextFusion&&artwork.globalBandVelocity&&artwork.renderingProtocol=="coverage-native/2")
                record.put("artworkGlobalBandProtocol",NexusArtworkGlobalField.BAND)
            if(artwork.lateGlobalRefinement&&record.has("artworkGlobalFieldProtocol"))record.put("artworkLateGlobalProtocol","asterion.artwork-late-global-field/1")
            record.put("artworkHead",checkNotNull(approved?.grid?.artworkHead){"Choose the exact acquired Artwork head before starting"})
            val nativePlan=checkNotNull(nativeArtwork)
            record.put("artworkConstruction",nativePlan.construction).put("artworkKnowledgeEvidence",nativePlan.evidence)
            nativePlan.methodologySource?.let{record.put("methodologyExecutionProtocol","observed-native/1").put("methodologySourceDigest",p.digest(it))}

            if(artwork.sceneRegistration&&artwork.globalContextFusion&&artwork.renderingProtocol=="coverage-native/2"&&nativePlan.construction.optJSONObject("themeRasterSource")!=null)
                record.put("artworkSceneRegistrationProtocol",if(artwork.sceneAxisLayout)NexusArtworkGlobalField.AXIS_LAYOUT else NexusArtworkGlobalField.REGISTRATION)
            if(artwork.themeRelativeLight&&artwork.globalContextFusion&&artwork.renderingProtocol=="coverage-native/2"&&
                nativePlan.construction.optJSONObject("themeRasterSource")?.optJSONArray("relations")?.let{rows->(0 until rows.length()).any{rows.getJSONObject(it).optString("kind")=="light-ratio"}}==true)
                record.put("artworkLightRegistrationProtocol",NexusArtworkGlobalField.LIGHT_FIELD)
            if(nativePlan.visualReferences.length()>0)record.put("artworkIdentityReferenceProtocol",NexusArtworkIdentityReference.FEEDBACK_PLAN)
                .put("artworkIdentityReferenceSources",NexusArtworkIdentityReference.manifest(nativePlan.visualReferences)).also{
                    if(artwork.renderingProtocol=="coverage-native/2")it.put("artworkFineReferenceProtocol",NexusArtworkIdentityReference.FINE)}
            nativePlan.physicalReference?.let{record.put("artworkPhysicalReferenceProtocol",NexusArtworkPhysicalReference.VIEW).put("artworkPhysicalAuthority",it.getJSONObject("authority"))
                if(artwork.globalContextFusion&&artwork.renderingProtocol=="coverage-native/2")record.put("artworkPhysicalFeedbackProtocol",NexusArtworkPhysicalReference.FEEDBACK)
                if(artwork.renderingProtocol=="coverage-native/2"&&NexusArtworkPhysicalReference.detailAdmitted(it,width,height))record.put("artworkPhysicalDetailProtocol",NexusArtworkPhysicalReference.DETAIL)}
            if(artwork.physicalGlobalComposition&&artwork.physicalParentContext&&record.has("artworkPhysicalDetailProtocol")&&record.has("artworkLateGlobalProtocol"))
                record.put("artworkPhysicalGlobalCompositionProtocol",NexusArtworkGlobalField.PHYSICAL_COMPOSITION)
            if(artwork.physicalSurfaceVisibility&&record.has("artworkPhysicalDetailProtocol"))
                record.put("artworkPhysicalVisibilityProtocol",NexusArtworkPhysicalReference.VISIBILITY)
            if(artwork.trainedTextureInput)record.put("artworkTrainedTextureInputProtocol",NexusArtworkPhysicalReference.TRAINED_TEXTURE)
            if(artwork.physicalParentContext&&record.has("artworkPhysicalDetailProtocol"))
                record.put("artworkPhysicalParentContextProtocol",NexusArtworkPhysicalReference.PARENT_CONTEXT)
            if(artwork.physicalSubjectGeometry&&record.has("artworkPhysicalParentContextProtocol")&&
                (nativePlan.construction.optJSONArray("characters")?.length()?:0)>0)
                record.put("artworkPhysicalSubjectGeometryProtocol",NexusArtworkPhysicalReference.SUBJECT_GEOMETRY)
            if(artwork.physicalFoundation&&artwork.frameFit=="aspect-native/1"&&artwork.renderingProtocol=="coverage-native/2"&&record.has("artworkPhysicalReferenceProtocol"))
                record.put("artworkPhysicalFoundationProtocol",NexusArtworkPhysicalReference.FOUNDATION)
            if(artwork.jointFineEvidence&&record.has("artworkPhysicalDetailProtocol")&&record.has("artworkFineReferenceProtocol"))
                record.put("artworkJointFineProtocol",NexusArtworkPhysicalReference.PARTITION)
        }else if(artworkCorrection){
            val nativePlan=checkNotNull(nativeArtwork)
            record.put("artworkCorrection",true).put("artworkHead",checkNotNull(approved?.grid?.artworkHead))
                .put("artworkConstruction",nativePlan.construction).put("artworkKnowledgeEvidence",nativePlan.evidence)
        }
        if(ownerReferences.isNotEmpty())record.put("artworkOwnerReferenceRoster",NexusArtworkOwnerReferences.manifest(ownerReferences))
            .put("artworkOwnerReferenceCount",ownerReferences.size).put("artworkOwnerReferenceLayoutSelected",ownerReferenceLayout)
            .put("artworkOwnerReferenceProtocol",NexusArtworkOwnerReferences.BANK)
        privateReview?.let{record.put("privateArtworkReviewJob",it.job).put("privateArtworkReviewGrant",it.targetGrantPin)}
        if(initialPrivateProduction)record.put("initialPrivateProduction",NexusFirstVisualProductionProof.SCHEMA)
        require(matchedProjectionTransfer==null||privateReview!=null&&matchedProjectionTransfer in setOf(NexusCanvasProjection.LINEAR,"encoded/1"))
        if(matchedProjectionTransfer==NexusCanvasProjection.LINEAR)record.put("matchedProjectionTransfer",matchedProjectionTransfer)
        if(matchedCoherenceProtocol==NexusArtworkCoherence.SCHEMA)record.put("matchedArtworkCoherenceProtocol",matchedCoherenceProtocol)
        if(lossless)record.put("originalDecode","exact-straight-rgba/1")
        if(measurement!=null&&approved!=null)record.put("comparisonPlan",approved.wire())
        route?.mark(record)
        if(!project.isNullOrBlank())record.put("productionProject",project)
        originalInitiative?.let{record.put("originalInitiative",it)}
        originalSelection?.let{record.put("originalSelection",it)}
        signedTask?.let{
            require(it.get("schema")=="nexus.retained-signed-task/1"&&it.get("project")==project.orEmpty())
            record.put("signedTask",p.copy(it))
        }
        // A new native refinement rule starts a separate window journal.
        // Old saved PNGs and uncompleted old journals are not rewritten.
        NexusCanvasRefinement.bind(record)
        val workId=p.digest(record.toString())
        val dir=File(c.noBackupFilesDir,"nexus-canvas/"+workId)
        require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        RandomAccessFile(File(dir,"lock"),"rw").use{lock->
            (lock.channel.tryLock()?:error("This canvas is already running")).use{
                val publish=AtomicFile(File(dir,"canvas-publication.signed"))
                val output=File(dir,"output.png")
                val windows=File(dir,NexusCanvasWindowJournal.FILE)
                val legacyWindows=File(dir,NexusCanvasWindowJournal.LEGACY_FILE)
                require(windows.canonicalFile==windows.absoluteFile&&
                    (!windows.exists()||windows.isFile&&android.system.Os.lstat(windows.path).st_nlink.toLong()==1L))
                fun releaseCompletedDraft(){
                    if(windows.exists()&&windows.canonicalFile==windows&&windows.isFile)
                        RandomAccessFile(windows,"rw").use{it.setLength(0)}
                    NexusArtworkStructuralLattice.clear(dir);NexusArtworkParentDetail.clearFine(dir)
                    for(name in listOf("level-0.rgba","level-1.rgba","base.rgba","output.png","repair.rgba","artwork-candidate.rgba","artwork-phase-1.rgba","artwork-phase-2.rgba","artwork-phase-3.rgba","artwork-phase-4.rgba","artwork-winner-1.rgba","artwork-winner-2.rgba","artwork-winner-3.rgba","artwork-winner-4.rgba","artwork-enhanced.rgba","artwork-texture.rgba","artwork-packed-texture.rgba","artwork-texture-anchored.rgba","artwork-packed-texture-anchored.rgba","artwork-cooperative-texture.rgba","artwork-frame-trial.rgba","artwork-lattice-foundation.rgba","artwork-lattice-state.bin","artwork-lattice-state.bin.new","artwork-lattice-state.bin.bak","artwork-detail-lattice-state.bin","artwork-detail-lattice-state.bin.new","artwork-detail-lattice-state.bin.bak","artwork-detail-lattice-plan.signed","artwork-detail-lattice-plan.signed.new","artwork-detail-lattice-plan.signed.bak","artwork-analytic-foundation.rgba","artwork-analytic-foundation.signed","artwork-analytic-foundation.signed.new","artwork-analytic-foundation.signed.bak","artwork-physical-foundation.rgba","artwork-physical-foundation.signed","artwork-physical-foundation.signed.new","artwork-physical-foundation.signed.bak")){
                        if(privateReview!=null&&name=="output.png")continue
                        val file=File(dir,name)
                        if(file.exists()&&file.canonicalFile==file&&file.isFile)file.delete()
                    }
                    dir.listFiles()?.filter{it.name.matches(Regex("artwork-parent-detail-(?:base\\.bin|field\\.bin|plan\\.signed|source-tiles-[0-9a-f]{64}\\.bin)(?:\\.new|\\.bak)?"))}
                        ?.forEach{if(it.canonicalFile==it&&it.isFile)it.delete()}
                    dir.listFiles()?.filter{it.name.matches(Regex("(?:artwork-specialist-[0-9a-f]{64}|artwork-packed-route|artwork-k01-reference-[0-9a-f]{64}|artwork-k01-feedback-[0-9a-f]{64}|artwork-physical-detail-route-[0-9a-f]{64}|artwork-k01-fine-route-[0-9a-f]{64}|artwork-physical-feedback-[0-9a-f]{64})\\.signed(?:\\.new|\\.bak)?"))}
                        ?.forEach{if(it.canonicalFile==it&&it.isFile)it.delete()}
                }
                val previousPublication=if(measurement==null)NexusPhoneReview.load(publish)else null
                previousPublication?.let{sealed->
                    require(sealed.getString("schema")=="nexus.canvas-publication/1"&&sealed.getString("work")==workId)
                    val retained=sealed.getJSONObject("record")
                    require(retained.getString("canvasWork")==workId)
                    if(matchedCoherenceProtocol!=null)require(NexusArtworkMatchedComposition.coherence(retained)==matchedCoherenceProtocol)
                    if(matchedProjectionTransfer!=null)require(NexusCanvasProjection.transfer(retained)==matchedProjectionTransfer)
                    val extent=sealed.getLong("bytes")
                    val finished=output.isFile&&output.canonicalFile==output&&output.length()==extent
                    val resumable=listOf(windows,legacyWindows).any{
                        it.isFile&&it.canonicalFile==it.absoluteFile&&it.length()>0
                    }
                    route?.check(c)
                    checkSignedTask?.invoke(null)
                    if(privateReview!=null){
                        if(finished){
                            val exact=NexusArtworkPrivateReview.result(c,privateReview,workId,signal)
                            releaseCompletedDraft();progress("Recovered the exact private review PNG")
                            onPrivateSaved?.invoke(exact);return
                        }
                    }else{
                        val recovered=NexusIntegratedResults.recoverCanvasResult(c,pin,retained,extent,
                            finished||resumable,signal,project)
                        if(recovered!=null||finished){
                            val exact=recovered?:NexusIntegratedResults.retainProgressiveCanvas(c,pin,output,retained,signal,project)
                            releaseCompletedDraft()
                            retained.optJSONObject("review")?.let{review?.invoke(it)}
                            progress("Recovered the exact retained PNG")
                            onSaved?.invoke(exact)
                            return
                        }
                    }
                    if(output.exists())require(resumable&&output.canonicalFile==output&&output.isFile&&
                        output.length()<extent&&output.delete()){"The private Canvas draft changed"}
                    // A legacy ordinal-only draft is kept but never used as
                    // evidence for a new native request. Any regenerated
                    // PNG must still match the original signed publication.
                }
                // Keep the address of sealed and unfinished work. Exact
                // request-bound windows can reuse unchanged bytes; a changed
                // parent window is re-run, never relabelled as matching.
                val coverage=NexusCanvasProjection.coverage(route==null&&measurement==null,previousPublication?.getJSONObject("record"))
                // New ordinary studio work only; never reinterpret an
                // earlier signed publication, reviewed arm or Control task.
                if(coverage)record.put(NexusCanvasProjection.FIELD,NexusCanvasProjection.COVERAGE)
                // The work address is unchanged. Freeze the actual repair
                // protocol before any new native window. Existing signed
                // publications and unversioned interrupted drafts stay exact.
                val coherenceRouteFile=AtomicFile(File(dir,"artwork-coherence-route.signed"))
                val retainedCoherence=NexusPhoneReview.load(coherenceRouteFile)?.let{choice->
                    require(choice.getString("schema")=="nexus.artwork-coherence-route/1"&&choice.getString("work")==workId)
                    choice.getString("protocol")
                }
                val ordinaryCoherence=artwork!=null&&artwork.renderingProtocol=="coverage-native/2"&&
                    route==null&&measurement==null&&(privateReview==null||matchedCoherenceProtocol==NexusArtworkCoherence.SCHEMA)
                val priorConstruction=previousPublication==null&&dir.listFiles()?.any{
                    it.name !in setOf("lock","canvas-publication.signed","canvas-publication.signed.bak",
                        "artwork-coherence-route.signed","artwork-coherence-route.signed.bak","artwork-projection-transfer.signed","artwork-projection-transfer.signed.bak")
                }==true
                val coherence=NexusArtworkCoherence.select(ordinaryCoherence,previousPublication?.getJSONObject("record"),retainedCoherence,priorConstruction)
                if(matchedCoherenceProtocol!=null)require(coherence==matchedCoherenceProtocol)
                if(ordinaryCoherence&&previousPublication==null&&retainedCoherence==null)
                    NexusPhoneReview.save(coherenceRouteFile,JSONObject().put("schema","nexus.artwork-coherence-route/1")
                        .put("work",workId).put("protocol",coherence))
                val coherenceEnabled=coherence==NexusArtworkCoherence.SCHEMA
                if(coherenceEnabled)record.put(NexusArtworkCoherence.FIELD,coherence)
                val transferFile=AtomicFile(File(dir,"artwork-projection-transfer.signed"))
                val retainedTransfer=NexusPhoneReview.load(transferFile)?.let{choice->
                    require(choice.getString("schema")=="nexus.artwork-projection-transfer/1"&&choice.getString("work")==workId)
                    choice.getString("protocol")
                }
                val transferEligible=coherenceEnabled&&coverage&&ordinaryCoherence&&
                    (privateReview==null||matchedProjectionTransfer==NexusCanvasProjection.LINEAR)
                // A draft from before this transfer revision is never
                // reconstructed with changed native window conditioning.
                val transfer=NexusCanvasProjection.linearTransfer(transferEligible,previousPublication?.getJSONObject("record"),retainedTransfer,
                    priorConstruction||retainedCoherence!=null&&retainedTransfer==null&&matchedProjectionTransfer!=NexusCanvasProjection.LINEAR)
                if(matchedProjectionTransfer!=null)require(transfer==matchedProjectionTransfer)
                if(transferEligible&&previousPublication==null&&retainedTransfer==null)
                    NexusPhoneReview.save(transferFile,JSONObject().put("schema","nexus.artwork-projection-transfer/1").put("work",workId).put("protocol",transfer))
                val linearTransfer=transfer==NexusCanvasProjection.LINEAR
                if(linearTransfer)record.put(NexusCanvasProjection.TRANSFER_FIELD,transfer)
                if(measurement!=null&&approved!=null){
                    // This private arm has no owner originals, publication
                    // or gallery lease. Only the metered window journal is
                    // authoritative after an interrupted render.
                    require(dir.canonicalFile==dir.absoluteFile)
                    for(name in listOf("level-0.rgba","level-1.rgba","alternative.rgba","base.rgba","repair.rgba","comparison.png")){
                        val stale=File(dir,name)
                        require(stale.canonicalFile==stale.absoluteFile)
                        if(stale.exists())require(stale.isFile&&android.system.Os.lstat(stale.path).st_nlink.toLong()==1L&&stale.delete())
                    }
                    approved.admitComparison(dir)
                }else if(measurement!=null)require(dir.usableSpace>width.toLong()*height*32+(64L shl 20)){
                    "Insufficient working space for the canvas and its journal"
                }
                NexusVisualKnowledge.readArtwork(c,pin,signal,privateReview){native->
                    var activeArtworkRoute=artwork?.activeSpecialists
                    var currentSpecialistCandidate:NexusArtworkSpecialistCandidates.Candidate?=null
                    var latentDetailActive=false
                    var independentDetailActive=false
                    var independentDetailCalls=0L;var independentDetailDeferred=0L
                    var latentDetailCalls=0L;var latentDetailDeferred=0L
                    var retainedSpecialistWinner:NexusArtworkSpecialistCandidates.Winner?=null
                    val flowPlanFile=AtomicFile(File(dir,"artwork-flow-route-plan.signed"))
                    val publishedFlowCatalog=previousPublication?.optJSONObject("record")?.optJSONObject("artworkSpecialistCatalog")
                    val privateFlowCatalog=if(artwork!=null&&previousPublication==null)NexusPhoneReview.load(flowPlanFile)?.let{plan->
                        require(plan.getString("schema")=="nexus.artwork-flow-route-plan/1"&&plan.getString("work")==workId&&
                            plan.getString("revision")==pin.revision)
                        plan.getJSONObject("catalog")
                    }else null
                    var requestedDetailComposition=emptyList<String>()
                    fun request(mode:String)=JSONObject().put("method","nativeCanvas").put("mode",mode).put("expected",pin.revision).also{q->
                        if(artworkRouting){q.put("artworkStudio",true).put("maximumWireBytes",JNI_REQUEST_BYTES)
                            approved?.grid?.artworkHead?.let{q.put("artworkHead",it)}
                            activeArtworkRoute?.let{q.put("artworkSpecialists",JSONArray(it.sorted()))}
                            if(mode in setOf("layout","refine")&&requestedDetailComposition.isNotEmpty())
                                q.put("artworkDetailCompositionControls",JSONArray(requestedDetailComposition))
                            if(mode=="inspect"&&localizer!=null)q.put("artworkSubjectLocalizer",true)
                            if(mode=="inspect"&&artwork!=null&&(previousPublication==null||publishedFlowCatalog!=null))q.put("artworkSpecialistCatalog",true)
                            if(mode=="inspect"&&artwork!=null&&(previousPublication==null||previousPublication.optJSONObject("record")?.optJSONObject("artworkPackedTextureDetail")?.has("specialistMaterialization")==true))
                                q.put("artworkPackedSpecialistCatalog",true)}}
                    fun requireSpecialistRoute(answer:JSONObject){
                        activeArtworkRoute?.let{expected->
                            val route=answer.getJSONObject("artworkSpecialistRouting")
                            require(route.getString("schema")=="asterion.explicit-specialist-route/1")
                            val actual=route.getJSONArray("active")
                            require((0 until actual.length()).map{actual.getString(it)}.toSet()==expected)
                            currentSpecialistCandidate?.takeIf{it.requested!=null}?.observe(route)
                        }
                    }
                    val spec=JSONObject(native.request(request("inspect").toString()))
                    val acquiredOwnerReferences=if(ownerReferences.isEmpty())null else NexusArtworkOwnerReferences.prepare(c,dir,ownerReferences,ownerReferenceLayout,pin.revision,
                        spec.getString("artworkHead"),spec.getInt("width"),spec.getInt("height"),signal,{q->
                            q.put("method","nativeCanvas").put("artworkStudio",true).put("artworkHead",spec.getString("artworkHead"))
                                .put("expected",pin.revision).put("maximumWireBytes",JNI_REQUEST_BYTES)
                            require(p.utf8(q.toString()).size.toLong()<=JNI_REQUEST_BYTES){"E_RESOURCE_EXHAUSTED: exact selected reference projection transport"}
                            JSONObject(native.request(q.toString()))
                        },progress)
                    var ownerReferenceWindows=0L;var ownerChangedCodes=0L;var ownerMatchedCells=0L;var ownerProtectedCells=0L;var ownerLayoutObserved=false
                    val compositionControls=if(artwork?.completeDirection==true&&record.has("artworkCompleteDirectionProtocol")&&
                        source==null&&measurement==null)NexusArtworkCompositionControls.requested(scene.getString("text"),spec.optJSONObject("artworkCompositionControls"))
                    else emptyList()
                    requestedDetailComposition=spec.optJSONObject("artworkCompositionControls")?.optJSONArray("trainedDetailVocabulary")?.let{array->
                        val supported=(0 until array.length()).map(array::getString).toSet()
                        compositionControls.filter{it in supported}
                    }.orEmpty()
                    val procedure=nativeArtwork?.methodologySource?.let{source->
                        NexusMethodologyProduction.VisualExecution(source,checkNotNull(nativeArtwork.construction.optJSONObject("methodologyProcedure")))
                    }
                    fun methodologyOperation(args:JSONObject):JSONObject=JSONObject(native.request(args.put("method","nativeMethodologyTask")
                        .put("expected",pin.revision).toString()))
                    procedure?.let{state->checkNotNull(nativeArtwork).construction.put("methodologyProcedure",state.runBindings(::methodologyOperation))}
                    fun procedurePhase(stage:String,layer:Layer,digest:String){
                        procedure?.let{state->
                            val next=state.advance(stage,digest,layer.w,layer.h,::methodologyOperation)
                            // The next actual native window receives the
                            // newly observed task context, not the initial plan.
                            checkNotNull(nativeArtwork).construction.put("methodologyProcedure",next)
                        }
                    }

                    val independentDetailField=spec.optJSONObject("artworkIndependentDetailFlow")?.takeIf{it.optString("schema")==INDEPENDENT_DETAIL_FLOW}
                    val pinnedFlowCatalog=NexusArtworkSpecialistCandidates.Catalog.retained(spec.optJSONObject("artworkSpecialistCatalog"),
                        publishedFlowCatalog?:privateFlowCatalog)
                    val specialistCatalog=NexusArtworkSpecialistCandidates.Catalog.native(pinnedFlowCatalog)
                    if(pinnedFlowCatalog!=null&&specialistCatalog.roster.isNotEmpty()&&previousPublication==null&&privateFlowCatalog==null)
                        NexusPhoneReview.save(flowPlanFile,JSONObject().put("schema","nexus.artwork-flow-route-plan/1")
                            .put("work",workId).put("revision",pin.revision).put("catalog",pinnedFlowCatalog))
                    fun specialistPlan(phase:Int):NexusArtworkSpecialistCandidates.Plan?=artwork?.let{
                        NexusArtworkSpecialistCandidates.Plan(specialistCatalog.roster,1,phase,
                            it.activeSpecialists,retainedSpecialistWinner,specialistCatalog.preferFull,specialistCatalog.hierarchy)
                    }
                    fun beginSpecialistCandidate(phase:Int,attempt:Int,seed:String){
                        val plan=specialistPlan(phase)?:return
                        // Existing baseline candidate remains direct decoder; only one
                        // existing Foundation/Fine alternative uses the acquired latent head.
                        latentDetailActive=phase in setOf(0,NexusArtworkPlan.Phase.FINE_CONSTRUCTION.ordinal)&&
                            record.optString("artworkLatentDetailProtocol")==LATENT_DETAIL&&spec.optString("artworkLatentDetail")==LATENT_DETAIL
                        independentDetailActive=phase in setOf(0,NexusArtworkPlan.Phase.FINE_CONSTRUCTION.ordinal)&&
                            record.optString("artworkIndependentDetailFlowProtocol")==INDEPENDENT_DETAIL_FLOW&&independentDetailField!=null
                        independentDetailCalls=0L;independentDetailDeferred=0L
                        latentDetailCalls=0L;latentDetailDeferred=0L
                        currentSpecialistCandidate=plan.candidate(attempt,seed)
                        activeArtworkRoute=currentSpecialistCandidate?.requested
                    }
                    fun observeLatentDetail(q:JSONObject,r:JSONObject){
                        if(q.optString("artworkLatentDetail")==LATENT_DETAIL){
                            val proof=r.getJSONObject("artworkLatentDetail")
                            require(proof.getString("schema")==LATENT_DETAIL&&!proof.getBoolean("sourceRasterInput")&&!proof.getBoolean("teacherTargetsAllocated")&&!proof.getBoolean("qualityAccepted"))
                            when(proof.getString("state")){
                                "actual-acquired-latent-detail"->latentDetailCalls++
                                "resource-deferred-base"->latentDetailDeferred++
                                else->error("Unproved native latent pixel detail")
                            }
                        }else require(!r.has("artworkLatentDetail"))
                    }
                    fun observeIndependentDetail(q:JSONObject,r:JSONObject){
                        if(q.optString("artworkIndependentDetailFlow")==INDEPENDENT_DETAIL_FLOW){
                            val field=checkNotNull(independentDetailField);val proof=r.getJSONObject("artworkIndependentDetailFlow");val f=field.getInt("pixelCell")
                            require(proof.getString("schema")==INDEPENDENT_DETAIL_FLOW&&p.canonical(proof.getJSONObject("field"))==p.canonical(field)&&f>1&&
                                q.getInt("x")%f==0&&q.getInt("y")%f==0&&p.canonical(proof.getJSONArray("actualGlobalPhase"))==p.canonical(JSONArray(listOf(q.getInt("x")/f,q.getInt("y")/f)))&&
                                proof.getBoolean("independentState")&&!proof.getBoolean("sourceRasterInput")&&!proof.getBoolean("teacherTargetsAllocated")&&
                                proof.getBoolean("baseCellColorMeanRetained")&&proof.getBoolean("baseCoverageRetained")&&!proof.getBoolean("qualityAccepted"))
                            q.optJSONObject("artworkSharedDetail")?.let{shared->
                                require(shared.getString("kind")=="decode"&&proof.getString("state")=="actual-independent-latent-flow"&&
                                    proof.getString("sharedStateWireSha256")==p.digest(shared.getString("state")))
                            }?:require(!proof.has("sharedStateWireSha256"))
                            when(proof.getString("state")){
                                "actual-independent-latent-flow"->independentDetailCalls++
                                "resource-deferred-base"->independentDetailDeferred++
                                else->error("Unproved independent detail field execution")
                            }
                        }else require(!r.has("artworkIndependentDetailFlow"))
                    }
                    fun independentDetailUse():JSONObject?=if(independentDetailActive)JSONObject().put("schema",INDEPENDENT_DETAIL_FLOW).put("field",independentDetailField)
                        .put("actualNativeWindowsThisRun",independentDetailCalls).put("resourceDeferredBaseWindowsThisRun",independentDetailDeferred)
                        .put("baseCandidateRetained",true).put("artisticAcceptance","unreviewed")else null
                    fun latentDetailUse():JSONObject?=if(latentDetailActive)JSONObject().put("schema",LATENT_DETAIL).put("actualNativeWindowsThisRun",latentDetailCalls)
                        .put("resourceDeferredBaseWindowsThisRun",latentDetailDeferred).put("baseCandidateRetained",true).put("artisticAcceptance","unreviewed")else null
                    fun finishSpecialistCandidate(seed:String,sha:String,flow:Boolean=true):NexusArtworkSpecialistCandidates.Winner?{
                        val candidate=currentSpecialistCandidate?:return null
                        if(candidate.requested==null||!flow)return null
                        val request=JSONArray(candidate.requested.sorted())
                        val observed=candidate.materialize(sha)
                        val file=AtomicFile(File(dir,"artwork-specialist-${seed}.signed"))
                        val prior=NexusPhoneReview.load(file)?.takeIf{it.getString("work")==workId&&
                            it.getString("revision")==pin.revision&&it.getJSONArray("requested").toString()==request.toString()}
                            ?.getJSONObject("winner")?.let{NexusArtworkSpecialistCandidates.Winner.reopen(it)}
                            ?.takeIf{it.seed==seed&&it.rasterSha256==sha&&it.active==candidate.requested}
                        val retained=if(observed.actualNativeFlowReceipts>0)observed else prior?:observed
                        if(retained.actualNativeFlowReceipts>0)NexusPhoneReview.save(file,JSONObject()
                            .put("schema","nexus.artwork-specialist-materialization/1").put("work",workId).put("revision",pin.revision)
                            .put("requested",request).put("winner",retained.receipt()))
                        return retained
                    }
                    if(specialistCatalog.roster.isNotEmpty())record.put("artworkSpecialistCatalog",checkNotNull(pinnedFlowCatalog))
                    NexusCanvasRefinement.requireNative(spec)
                    val tw=spec.getInt("width");val th=spec.getInt("height")
                    val fixed=route?.let{
                        val canvas=JSONObject().put("width",width).put("height",height)
                        if(rect!=null)canvas.put("rect",JSONArray(listOf(rect.left,rect.top,rect.right,rect.bottom)))
                        NexusVisualReview.check(canvas,NexusCanvasCapacity.Grid(spec.getString("revision"),tw,th))
                    }
                    if(approved!=null){
                        require(!approved.grid.packedTexture||spec.optBoolean("artworkPackedTextureDetail"))
                        require(approved.grid==NexusCanvasCapacity.Grid(spec.getString("revision"),tw,th,if(artworkRouting)spec.getString("artworkHead")else null,approved.grid.packedTexture))
                        record.put("maximumPngBytes",approved.output).put("plannedWindows",approved.windows)
                            .put("peakCanvasBytes",approved.peakFor(oneCopy))
                    }
                    require(tw in 8..4096&&th in 8..4096&&(if(!artworkRouting)tw*th<=65536 else tw.toLong()*th*8+65536<=JNI_REQUEST_BYTES))
                    require(width.toLong()*th<=Int.MAX_VALUE/4&&width.toLong()*th*24<Runtime.getRuntime().maxMemory()/4){"Insufficient memory for this scanline band"}
                    val livePlan=approved?:if(measurement!=null)null else NexusCanvasCapacity.Plan(
                        NexusCanvasCapacity.Grid(pin.revision,tw,th,if(artworkRouting)spec.getString("artworkHead")else null,
                            artworkRouting&&spec.optBoolean("artworkPackedTextureDetail")),width,height,source!=null,artwork)
                    if(measurement==null)checkNotNull(livePlan).admitProduction(dir,oneCopy)
                    val base=File(dir,"base.rgba")
                    fun coverLayer(file:File,w:Int,h:Int)=Layer(file,w,h,coverage,linearTransfer)
                    val resources=ReviewResources(spec.getJSONObject("reviewResources"))
                    val reference=source?.let{coverLayer(base,width,height)}
                    var referenceSha:String?=null
                    fun observe(layer:Layer,compare:JSONObject?=null):JSONObject{
                        val q=request("review").put("scene",scene).put("knowledge",rules)
                            .put("regime",if(source==null)"original-creation" else "selective-transformation")
                            .put("sourceResolution",JSONArray(listOf(layer.w,layer.h))).put("rgba","")
                        if(nativeArtwork!=null)q.put("artworkConstruction",nativeArtwork.construction)
                        if(reference!=null)q.put("referenceRgba","").put("editableMask","")
                        if(compare!=null)q.put("compare",JSONObject().put("parts",compare.getJSONArray("parts")))
                        val capacity=resources.pixels(q,scene.getJSONArray("parts").length(),scene.getJSONArray("links").length(),
                            reference!=null,false,max(layer.w,layer.h))
                        val scale=min(1.0,sqrt(capacity.toDouble()/(layer.w.toLong()*layer.h)))
                        var sw=max(1,(layer.w*scale).toInt());var sh=max(1,(layer.h*scale).toInt())
                        if(sw.toLong()*sh>capacity)sw=max(1,capacity/sh)
                        if(sw.toLong()*sh>capacity)sh=max(1,capacity/sw)
                        val sampling=if(sw==layer.w&&sh==layer.h)"original-pixels" else "bilinear-projection"
                        val pixels=RandomAccessFile(layer.file,"r").use{layer.project(it,0,0,sw,sh,sw,sh,signal)}
                        q.put("width",sw).put("height",sh).put("observationSampling",sampling).put("rgba",wire(pixels))
                        if(reference!=null){
                            require(reference.w==layer.w&&reference.h==layer.h)
                            val original=RandomAccessFile(reference.file,"r").use{reference.project(it,0,0,sw,sh,sw,sh,signal)}
                            q.put("referenceRgba",wire(original)).put("editableMask",wire(projectedMask(requireNotNull(rect),sw,sh,layer.w,layer.h)))
                        }
                        val answer=reviewed(native,pin.revision,q)
                        require(answer.getJSONArray("observedResolution").toString()==JSONArray(listOf(sw,sh)).toString())
                        answer.put("appliedLinks",scene.getJSONArray("links")).put("observationSampling",sampling)
                            .put("sourceResolution",JSONArray(listOf(layer.w,layer.h)))
                            .put("fullResolutionSceneObservation",sw==layer.w&&sh==layer.h)
                        // Actual control fidelity on the same aspect-preserving
                        // native grid as ordinary acquisition. Only explicit
                        // exposed controls are compared, and never as taste.
                        if(compositionControls.isNotEmpty()){
                            NexusArtworkCompositionControls.observe(layer.file,layer.w,layer.h,tw,th,pin,spec.getString("artworkHead"),
                                compositionControls,JNI_REQUEST_BYTES,signal,{request("artworkCompositionObservation")},{native.request(it)})?.let{
                                // When actual independent K01/physical/style
                                // appearance feedback can decide ordering,
                                // do not turn an ordinary control tie into a
                                // stronger primary preference. The measured
                                // observation still belongs to this work.
                                it.put("comparisonAdmitted",nativeArtwork?.visualReferences?.length()==0&&
                                    nativeArtwork?.physicalReference==null&&globalStyleRule==null&&subordinateStyle==null)
                                answer.put("compositionControlObservation",it)
                            }
                        }
                        // Release projected rasters before exact-window traversal.
                        q.put("rgba","").remove("referenceRgba");q.remove("editableMask")
                        if(reference!=null){
                            val hash=referenceSha?:rasterDigest(reference,signal).also{referenceSha=it}
                            answer.put("projectedRegime",answer.getJSONObject("regime"))
                            answer.put("regime",preservation(native,pin.revision,resources,layer,reference,
                                requireNotNull(source).nameWithoutExtension,hash,requireNotNull(rect),signal))
                        }
                        return answer
                    }
                    fun preferenceObservation(layer:Layer,audit:JSONObject):JSONObject{
                        if(artwork?.observeLatentPreference!=true||audit.has("latentPreference"))return audit
                        signal.throwIfCanceled()
                        val projection=NexusArtworkFeatureProjection.project(layer.file,layer.w,layer.h,tw,th,signal)
                        val q=request("artworkPreferenceObservation").put("width",tw).put("height",th).put("rgba",NexusArtworkFeatureProjection.wire(projection))
                        val encoded=q.toString()
                        if(encoded.toByteArray(Charsets.UTF_8).size.toLong()>JNI_REQUEST_BYTES)return audit.put("latentPreferenceStatus","transport-capacity")
                        try{
                            val actual=JSONObject(native.request(encoded))
                            NexusArtworkFeatureProjection.verify(actual,projection,pin.revision,spec.getString("artworkHead"),tw,th,audit.getString("rgbaSha256"))
                            audit.put("latentPreference",actual)
                        }catch(cancel:android.os.OperationCanceledException){throw cancel}
                        catch(e:Exception){
                            signal.throwIfCanceled();val message=e.message.orEmpty()
                            if(!(message.contains("E_RESOURCE")||message.contains("E_BUDGET")||message.contains("E_UNAVAILABLE")||message.contains("E_PENDING")))throw e
                            audit.put("latentPreferenceStatus","unavailable")
                        }
                        return audit
                    }
                    val detailRegions=if(record.has("artworkRegionalFineProtocol"))NexusArtworkRegionalTexture.scopes(checkNotNull(nativeArtwork).construction)else emptyList()
                    fun auditArtwork(layer:Layer,forRanking:Boolean,captureStyle:Boolean=false,forceTexture:Boolean=false):JSONObject{
                        val result=NexusArtworkAudit.inspect(layer.file,layer.w,layer.h,tw,th,signal,includeTexture=!forRanking||forceTexture,includeStyleRank=captureStyle,regions=detailRegions)
                        return if(forRanking&&NexusArtworkPreference.wantsLatent(artwork?.preference,pin.revision,spec.optString("artworkHead")))preferenceObservation(layer,result) else result
                    }
                    var layoutSeed=record.getString("seed")
                    var anchor:JSONObject?=null
                    var currentPhase:NexusArtworkPlan.Phase?=if(artwork!=null)NexusArtworkPlan.Phase.FOUNDATION else null
                    
                    var textureCodec=false;var packedTexture=false
                    var packedRoute:NexusArtworkPackedRoute.Selection?=null
                    var contextWindows=0L
                    var wholeKey:String?=null;var wholeLatent:String?=null;var wholeObserved=0L;var wholeReused=0L;var wholeRequests=0L
                    var wholeRegistration:JSONObject?=null;var wholeLightRegistration:JSONObject?=null;var wholeStyleRegistration:JSONObject?=null
                    var styleFrame:JSONObject?=null
                    var styleWindows=0L
                    var styleDetailWindows=0L;var styleDetailObserved=0L;var styleDetailChanged=0L;var styleDetailDeferred=0L
                    var chromaticWindows=0L;var chromaticObserved=0L;var chromaticChanged=0L;var chromaticDeferred=0L
                    fun resetStyleDetail(){styleDetailWindows=0;styleDetailObserved=0;styleDetailChanged=0;styleDetailDeferred=0
                        chromaticWindows=0;chromaticObserved=0;chromaticChanged=0;chromaticDeferred=0}
                    fun styleDetailUse():JSONObject?=if(!record.has("artworkMatchedStyleDetailProtocol"))null else JSONObject()
                        .put("schema","asterion.k04-coarse-matched-detail/1").put("actualNativeWindowsThisRun",styleDetailWindows)
                        .put("actualObservedSamplesThisRun",styleDetailObserved).put("actualChangedSamplesThisRun",styleDetailChanged).put("resourceDeferredWindowsThisRun",styleDetailDeferred)
                        .also{if(chromaticWindows>0||chromaticDeferred>0)it.put("chromatic",JSONObject().put("schema","asterion.k04-opponent-detail/1")
                            .put("actualNativeWindowsThisRun",chromaticWindows).put("actualObservedSamplesThisRun",chromaticObserved)
                            .put("actualChangedSamplesThisRun",chromaticChanged).put("resourceDeferredWindowsThisRun",chromaticDeferred))}
                    fun styleUse():JSONObject?=styleFrame?.let{p.copy(it).apply{remove("counts");put("verifiedNativeWindows",styleWindows)}}
                    var tentativeSupport:JSONObject?=null
                    var tentativeWindows=0L
                    var localizerReferences:NexusArtworkLocalizerReferences.Prepared?=null
                    var localizerReferencesAttempted=false
                    fun localize(parent:Layer,parentSha:String):JSONObject?{
                        val retained=localizer?:return null
                        val construction=nativeArtwork?.construction?:return null
                        val cap=spec.optJSONObject("artworkSubjectLocalizer")?:return null
                        if(cap.optString("policy")!=NexusArtworkSubjectLocalization.POLICY||
                            cap.optString("codec")!=retained.artifact.getString("codec")||
                            NexusArtworkIdentityReference.subjects(construction)!=null)return null
                        val characters=construction.optJSONArray("characters")?:return null
                        val identities=(0 until characters.length()).map{characters.getJSONObject(it).getString("id")}
                        val authored=NexusArtworkIdentityReference.authoredSubjects(construction).associateBy{it.id}
                        val unplaced=identities.indices.filter{identities[it] !in authored}.toSet()
                        val hybrid=record.has("artworkHybridSubjectContextProtocol")&&spec.optString("artworkHybridSubjectContext")==NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT
                        if(authored.isNotEmpty()&&!hybrid)return null
                        val queries=retained.artifact.getJSONArray("queries")
                        val available=(0 until queries.length()).map{queries.getJSONObject(it).getString("identity")}.toSet()
                        val transfer=retained.artifact.getString("schema")==NexusArtworkSubjectLocalization.TRANSFER
                        if(identities.size<2||identities.distinct()!=identities)return null
                        if(transfer){
                            val excluded=retained.artifact.getJSONArray("excludedIdentities")
                            if(cap.optString("transferPolicy")!=NexusArtworkSubjectLocalization.TRANSFER_POLICY||
                                identities.size!=retained.artifact.getInt("queryCount")||(0 until excluded.length()).any{excluded.getString(it) in identities})return null
                        }else if(!available.containsAll(identities))return null
                        // A whole-raster area integral preserves tiny observed
                        // details and aspect. Older work and parents smaller
                        // than the fitted native source retain their exact prior
                        // sampling route, never silently enlarge a reference.
                        val areaFit=if(record.has("artworkLocalizerAreaProjectionProtocol")&&
                            cap.optString("areaProjectionPolicy")==NexusArtworkGlobalField.LOCALIZER_AREA_PROJECTION)
                            NexusArtworkGlobalField.fit(parent.w,parent.h,tw,th).takeIf{it[2]<=parent.w&&it[3]<=parent.h}
                        else null
                        val artifact=retained.artifact.getString("digest")
                        val key=p.digest(parentSha+"/"+artifact)
                        val stored=AtomicFile(File(dir,"artwork-tentative-support-$key.signed"))
                        fun verify(result:JSONObject):JSONObject{
                            require(result.getString("schema")=="asterion.artwork-tentative-subject-support/1"&&
                                result.getString("codec")==cap.getString("codec")&&result.getString("artifactDigest")==artifact&&
                                result.getString("candidateSha256")==parentSha&&result.getString("producerRevision")==pin.revision&&
                                result.getString("artworkHead")==spec.getString("artworkHead")&&!result.getBoolean("claimsCanonicalTruth")&&
                                !result.getBoolean("backgroundAccuracyEstablished")&&!result.getBoolean("authoredBounds")&&
                                p.sha.matches(result.getString("digest"))&&p.sha.matches(result.getString("projectionSha256"))&&
                                p.canonical(result.getJSONArray("canvas"))==p.canonical(JSONArray(listOf(parent.w,parent.h)))&&
                                p.canonical(result.getJSONArray("identities"))==p.canonical(JSONArray(identities)))
                            if(areaFit!=null){
                                val geometry=result.getJSONObject("projectionFrame")
                                require(geometry.getString("schema")==NexusArtworkGlobalField.LOCALIZER_AREA_PROJECTION&&
                                    p.canonical(geometry.getJSONArray("resolution"))==p.canonical(JSONArray(listOf(tw,th)))&&
                                    p.canonical(geometry.getJSONArray("fitted"))==p.canonical(JSONArray(areaFit.toList())))
                            }else require(!result.has("projectionFrame"))
                            if(transfer){
                                require(result.getBoolean("referenceConditionedTransfer"))
                                val refs=result.getJSONArray("referenceOriginals")
                                require(refs.length()==identities.size&&(0 until refs.length()).all{p.sha.matches(refs.getString(it))})
                            }
                            val grid=result.getJSONArray("grid");require(grid.length()==2)
                            val w=grid.getInt(0);val h=grid.getInt(1);val cells=result.getJSONArray("cells")
                            require(w>0&&h>0&&Math.multiplyExact(w,h)==cells.length())
                            for(i in 0 until cells.length())if(!cells.isNull(i))require(cells.getInt(i) in unplaced)
                            if(authored.isNotEmpty()){
                                val apertures=result.getJSONArray("hybridAuthoredApertures")
                                require(apertures.length()==identities.size)
                                for(i in identities.indices){
                                    val expected=authored[identities[i]]?.box
                                    if(expected==null)require(apertures.isNull(i))
                                    else {val bound=apertures.getJSONArray(i);require(bound.length()==4&&(0..3).all{bound.getDouble(it)==expected[it]})}
                                }
                            }else require(!result.has("hybridAuthoredApertures"))
                            return result
                        }
                        NexusPhoneReview.load(stored)?.let{saved->
                            require(saved.getString("work")==workId&&saved.getString("parent")==parentSha&&saved.getString("artifact")==artifact)
                            return saved.optJSONObject("support")?.let(::verify)
                        }
                        val candidate=if(areaFit!=null){
                            NexusArtworkGlobalField.project(parent.file,parent.w,parent.h,tw,th,parentSha,signal::throwIfCanceled)
                                .put("projectionPolicy",NexusArtworkGlobalField.LOCALIZER_AREA_PROJECTION)
                                .put("canvas",JSONArray(listOf(parent.w,parent.h)))
                        }else{
                            val rgba=RandomAccessFile(parent.file,"r").use{file->
                                NexusCanvasProjection.projectRegion(file,parent.w,parent.h,0.0,0.0,parent.w.toDouble(),parent.h.toDouble(),
                                    tw,th,parent.w,parent.h,true,signal::throwIfCanceled)
                            }
                            JSONObject().put("parentRasterSha256",parentSha)
                                .put("projectionSha256",p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(rgba)))
                                .put("canvas",JSONArray(listOf(parent.w,parent.h))).put("width",tw).put("height",th).put("rgba",p.hex(rgba))
                        }
                        val projection=candidate.getString("projectionSha256")
                        val q=request("artworkSubjectLocalizer").put("artifact",retained.raw)
                            .put("artworkConstruction",construction).put("candidate",candidate)
                        if(hybrid)q.put("artworkHybridSubjectContext",NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)
                        if(transfer){
                            if(!localizerReferencesAttempted){
                                localizerReferencesAttempted=true
                                val latent=spec.getJSONArray("latent")
                                val grid=NexusArtworkLocalizerEvaluation.Grid(tw,th,latent.getInt(0),latent.getInt(1),spec.getString("artworkHead"),
                                    cap.getString("codec"),retained.artifact.getJSONObject("head").getInt("width"))
                                localizerReferences=try{
                                    transferOriginals?.let{NexusArtworkLocalizerReferences.prepare(c,native,pin,retained.artifact,it,grid,signal)}
                                }catch(error:Exception){
                                    signal.throwIfCanceled()
                                    // An unavailable or stale optional acquisition must not
                                    // interrupt the authored/global production route.
                                    null
                                }finally{signal.setOnCancelListener(native::cancel)}
                            }
                            val references=localizerReferences?:return null
                            q.put("referenceSources",references.entries).put("selectedOriginals",references.selectedOriginals)
                        }
                        val wire=q.toString()
                        var reason:String?=null
                        val observed=if(p.utf8(wire).size.toLong()>JNI_REQUEST_BYTES){reason="transport-capacity";null}else try{
                            signal.throwIfCanceled()
                            verify(JSONObject(native.request(wire))).also{
                                require(it.getString("projectionSha256")==projection)
                                if(transfer){
                                    val refs=it.getJSONArray("referenceOriginals")
                                    require((0 until refs.length()).map(refs::getString).toSet()==checkNotNull(localizerReferences).originals)
                                }
                            }
                        }catch(error:Exception){
                            signal.throwIfCanceled()
                            val message=error.message.orEmpty()
                            reason=listOf("E_RESOURCE","E_BUDGET","E_INCONCLUSIVE","E_UNAVAILABLE","E_PENDING","E_SCOPE","E_EVIDENCE")
                                .firstOrNull{message.contains(it)}?:throw error
                            null
                        }
                        val supported=observed?.takeIf{result->
                            val cells=result.getJSONArray("cells")
                            val observed=(0 until cells.length()).mapNotNull{i->if(cells.isNull(i))null else cells.getInt(i)}.toSet()
                            if(authored.isEmpty())observed.size>=2 else observed.any{it in unplaced}
                        }
                        NexusPhoneReview.save(stored,JSONObject().put("work",workId).put("parent",parentSha).put("artifact",artifact)
                            .put("support",supported?:JSONObject.NULL).put("state",if(supported!=null)"tentative" else reason?:"insufficient-resolved-subjects"))
                        return supported
                    }
                    var identityPlans:JSONArray?=null
                    var identityParent:String?=null
                    var fineReference=false
                    var fineReferenceFallbacks=JSONObject()
                    var fineReferenceRoute:AtomicFile?=null
                    var referenceAcquisition:JSONArray?=null
                    var referencePlanReopened=false
                    fun beginFineReference(active:Boolean){
                        fineReference=active;fineReferenceFallbacks=JSONObject();fineReferenceRoute=null
                        if(active){val proof=AtomicFile(File(dir,"artwork-k01-fine-route-$layoutSeed.signed"));fineReferenceRoute=proof
                            NexusPhoneReview.load(proof)?.let{prior->
                                require(prior.getString("schema")==NexusArtworkIdentityReference.FINE&&prior.getString("work")==workId&&prior.getString("seed")==layoutSeed&&prior.getString("parentRasterSha256")==identityParent)
                                fineReferenceFallbacks=prior.getJSONObject("fallbacks")
                            }}
                    }
                    fun deferFineReference(key:String,reason:String){
                        fineReferenceFallbacks.put(key,reason)
                        NexusPhoneReview.save(checkNotNull(fineReferenceRoute),JSONObject().put("schema",NexusArtworkIdentityReference.FINE).put("work",workId).put("seed",layoutSeed)
                            .put("parentRasterSha256",identityParent).put("fallbacks",fineReferenceFallbacks))
                    }
                    var identityGlobalWindows=0L
                    var identityWindows=0L;var identityRequests=0L;var identityCells=0L;var identityCodes=0L;var identityLocalCells=0L;var identityLocalCodes=0L;var identityOverlapCells=0L
                    fun identityUse():JSONObject?=identityPlans?.let{plans->JSONObject().put("schema",NexusArtworkIdentityReference.FEEDBACK_PLAN)
                        .put("parentRasterSha256",identityParent).put("plans",plans).put("requestBoundWindows",identityRequests)
                        .put("observedNativeWindowsThisRun",identityWindows).put("changedLatentCellsThisRun",identityCells)
                        .put("changedLatentCodesThisRun",identityCodes).put("localChangedLatentCellsThisRun",identityLocalCells).also{if((0 until plans.length()).any{plans.getJSONObject(it).has("overlapSupport")})it.put("observedOverlapChangedLatentCellsThisRun",identityOverlapCells)}
                        .put("localChangedLatentCodesThisRun",identityLocalCodes).put("namedPartEstablished",false).put("identityEstablished",false)
                        .put("currentParentLocalOnly",fineReference).put("actualFineFallbackWindows",fineReferenceFallbacks).put("referencePlanReopened",referencePlanReopened)
                        .also{if(record.has("artworkIdentityGlobalCompositionProtocol"))it.put("coherentGlobalConditioningWindows",identityGlobalWindows)}
                        .also{row->referenceAcquisition?.let{row.put("referenceAcquisition",it)}}}
                    fun referencePlans(parent:Layer,parentSha:String):JSONArray?{
                        referenceAcquisition=null;referencePlanReopened=false
                        val nativePlan=nativeArtwork?:return null
                        val artworkPlan=artwork?:return null
                        val refs=nativePlan.visualReferences
                        val construction=nativePlan.construction
                        val subjects=NexusArtworkIdentityReference.subjects(construction)?:return null
                        if(refs.length()==0||artworkPlan.renderingProtocol!="coverage-native/2")return null
                        val sourceById=(0 until refs.length()).map(refs::getJSONObject).associateBy{it.getString("identity")}
                        val proof=AtomicFile(File(dir,"artwork-k01-reference-$parentSha.signed"));val prior=NexusPhoneReview.load(proof)
                        if(prior!=null){
                            require(prior.getString("schema")==NexusArtworkIdentityReference.FEEDBACK_PLAN&&prior.getString("work")==workId&&prior.getString("revision")==pin.revision&&prior.getString("head")==spec.getString("artworkHead")&&prior.getString("parentRasterSha256")==parentSha)
                            val plans=prior.getJSONArray("plans")
                            for(i in 0 until plans.length()){
                                val plan=plans.getJSONObject(i);val id=plan.getString("identity")
                                require(plan.getString("schema")==NexusArtworkIdentityReference.FEEDBACK_PLAN)
                                NexusArtworkIdentityReference.verifyPlan(plan,checkNotNull(sourceById[id]),subjects.single{it.id==id},parentSha,pin.revision,spec.getString("artworkHead"))
                            }
                            referenceAcquisition=prior.optJSONArray("referenceAcquisition");referencePlanReopened=true
                            return plans.takeIf{it.length()>0}
                        }
                        val plans=JSONArray();val unsettled=JSONArray();val acquisitions=JSONArray()
                        RandomAccessFile(parent.file,"r").use{file->for(subject in subjects){
                            signal.throwIfCanceled();val source=sourceById[subject.id]?:continue
                            var allowOverlap=artworkPlan.localOverlapSupport&&construction.optJSONObject("themeRasterSource")!=null&&subjects.any{it.id!=subject.id&&it.box[0]<subject.box[2]&&subject.box[0]<it.box[2]&&it.box[1]<subject.box[3]&&subject.box[1]<it.box[3]}
                            var crop=NexusArtworkIdentityReference.parent(file,parent.w,parent.h,subject,subjects,source.getInt("side"),parentSha,signal::throwIfCanceled,allowOverlap)?:continue
                            val q=request("artworkIdentityReferencePlan").put("referenceProtocol",NexusArtworkIdentityReference.FEEDBACK_PLAN).put("referenceAcquisitionReceipt",true).put("identity",subject.id).put("knowledgePin",source.getJSONObject("knowledgePin"))
                                .put("artworkConstruction",construction).put("knowledge",regional).put("bounds",JSONArray(subject.box))
                                .put("parent",crop).put("references",source.getJSONArray("views"))
                            if(artworkPlan.localReferenceAssessment)q.put("referenceLocalAssessment",true)
                            if(artworkPlan.localReferenceGeometry)q.put("referenceLocalGeometry",true)
                            if(artworkPlan.localPerspectiveGeometry)q.put("referenceLocalPerspective",true)
                            if(allowOverlap)q.put("referenceOverlapSupport",NexusArtworkIdentityReference.OVERLAP)
                            try{
                                fun observeReference():JSONObject{
                                    val text=q.toString();require(text.toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){"E_RESOURCE_EXHAUSTED: exact K01 reference projection request"}
                                    progress("Observing the selected Character’s visual reference through the acquired image encoder")
                                    return JSONObject(native.request(text))
                                }
                                val reply=try{observeReference()}catch(e:Exception){signal.throwIfCanceled()
                                    val reason=listOf("E_RESOURCE","E_BUDGET","E_INCONCLUSIVE","E_UNAVAILABLE","E_PENDING").firstOrNull{e.message.orEmpty().contains(it)}
                                    if(!allowOverlap||reason==null)throw e
                                    crop=NexusArtworkIdentityReference.parent(file,parent.w,parent.h,subject,subjects,source.getInt("side"),parentSha,signal::throwIfCanceled)?:throw e
                                    allowOverlap=false;q.remove("referenceOverlapSupport");q.put("parent",crop)
                                    unsettled.put(JSONObject().put("identity",subject.id).put("state","projected-overlap-deferred").put("reason",reason))
                                    observeReference()
                                };val plan=reply.getJSONObject("plan");require(plan.getString("schema")==NexusArtworkIdentityReference.FEEDBACK_PLAN);NexusArtworkIdentityReference.verifyPlan(plan,source,subject,parentSha,pin.revision,spec.getString("artworkHead"))
                                if(allowOverlap){val proof=plan.getJSONObject("overlapSupport");require(p.same(proof.getJSONObject("themeAuthority"),construction.getJSONObject("themeAuthority")));NexusArtworkIdentityReference.verifyOverlap(crop,proof)}
                                acquisitions.put(NexusArtworkIdentityReference.verifyAcquisition(plan,source,reply.getJSONObject("referenceAcquisition")))
                                if(NexusArtworkIdentityReference.hasDirection(plan)||NexusArtworkIdentityReference.hasAssessment(plan))plans.put(plan)else unsettled.put(JSONObject().put("identity",subject.id).put("state","no-supported-latent-direction"))
                            }catch(e:Exception){signal.throwIfCanceled();val message=e.message.orEmpty()
                                if(!(message.contains("E_RESOURCE")||message.contains("E_BUDGET")||message.contains("E_INCONCLUSIVE")||message.contains("E_UNAVAILABLE")||message.contains("E_PENDING")))throw e
                                unsettled.put(JSONObject().put("identity",subject.id).put("state","reference-observation-unavailable"))
                            }
                        }}
                        // Freeze actual optional choices once for this exact work/parent.
                        NexusPhoneReview.save(proof,JSONObject().put("schema",NexusArtworkIdentityReference.FEEDBACK_PLAN).put("work",workId).put("revision",pin.revision)
                            .put("head",spec.getString("artworkHead")).put("parentRasterSha256",parentSha).put("plans",plans).put("unsettled",unsettled).put("referenceAcquisition",acquisitions))
                        referenceAcquisition=acquisitions
                        return plans.takeIf{it.length()>0}
                    }
                    /** Observe actual rendered candidates through the same acquired
                     * encoder already used for the independently observed K01
                     * views. Freeze the resulting exact raster/plan observation
                     * or resource deferral, rather than re-running on resume. */
                    fun referenceAssessment(layer:Layer,rasterSha:String,allPlans:JSONArray?):JSONArray?{
                        val nativePlan=nativeArtwork?:return null
                        val plans=allPlans?.let{rows->(0 until rows.length()).map(rows::getJSONObject).filter(NexusArtworkIdentityReference::hasAssessment)}?:return null
                        if(plans.isEmpty())return null
                        val subjects=NexusArtworkIdentityReference.subjects(nativePlan.construction)?:return null
                        val ids=JSONArray(plans.map{it.getString("digest")})
                        val key=p.digest(rasterSha+"/"+ids.toString())
                        val proof=AtomicFile(File(dir,"artwork-k01-feedback-$key.signed"))
                        val prior=NexusPhoneReview.load(proof)
                        if(prior!=null){
                            require(prior.getString("schema")==NexusArtworkIdentityReference.FEEDBACK&&prior.getString("work")==workId&&
                                prior.getString("rasterSha256")==rasterSha&&p.canonical(prior.getJSONArray("plans"))==p.canonical(ids))
                            return prior.optJSONArray("observations")?.takeIf{it.length()==plans.size}
                        }
                        val observations=JSONArray()
                        RandomAccessFile(layer.file,"r").use{file->for(plan in plans){
                            signal.throwIfCanceled()
                            val subject=subjects.single{it.id==plan.getString("identity")}
                            val source=(0 until nativePlan.visualReferences.length()).map(nativePlan.visualReferences::getJSONObject).single{it.getString("identity")==subject.id}
                            val crop=NexusArtworkIdentityReference.parent(file,layer.w,layer.h,subject,subjects,source.getInt("side"),rasterSha,signal::throwIfCanceled,plan.has("overlapSupport"))?:continue
                            val q=request("artworkIdentityReferenceObservation").put("referenceProtocol",NexusArtworkIdentityReference.FEEDBACK_PLAN)
                                .put("identity",subject.id).put("knowledgePin",source.getJSONObject("knowledgePin")).put("artworkConstruction",nativePlan.construction)
                                .put("knowledge",regional).put("bounds",JSONArray(subject.box)).put("candidate",crop).put("plan",plan)
                            try{
                                val text=q.toString();require(text.toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){"E_RESOURCE_EXHAUSTED: exact K01 candidate observation"}
                                val actual=JSONObject(native.request(text));observations.put(NexusArtworkIdentityReference.verifyAssessment(plan,crop,actual))
                            }catch(e:Exception){signal.throwIfCanceled();val msg=e.message.orEmpty()
                                if(!(msg.contains("E_RESOURCE")||msg.contains("E_BUDGET")||msg.contains("E_INCONCLUSIVE")||msg.contains("E_UNAVAILABLE")||msg.contains("E_PENDING")))throw e
                            }
                        }}
                        NexusPhoneReview.save(proof,JSONObject().put("schema",NexusArtworkIdentityReference.FEEDBACK).put("work",workId)
                            .put("rasterSha256",rasterSha).put("plans",ids).put("observations",observations))
                        return observations.takeIf{it.length()==plans.size}
                    }
                    fun physicalReference(parentSha:String):WiderView?{
                        val plan=nativeArtwork?:return null;val source=plan.physicalReference?:return null
                        val authority=source.getJSONObject("authority");val sha=authority.getString("physicalSourceSha256")
                        val proof=AtomicFile(File(dir,"artwork-physical-$sha.signed"));val previous=NexusPhoneReview.load(proof)
                        val view=if(previous!=null){
                            require(previous.getString("schema")==NexusArtworkPhysicalReference.VIEW&&previous.getString("work")==workId&&
                                previous.getString("revision")==pin.revision&&previous.getString("head")==spec.getString("artworkHead")&&p.same(previous.getJSONObject("authority"),authority))
                            previous.optJSONObject("projection")?.let{NexusArtworkPhysicalReference.verify(source,it,pin.revision,spec.getString("artworkHead"),width,height)}?:run{
                                record.put("authoredPhysicalObservationStatus",JSONObject().put("sourceSha256",sha).put("state","unavailable").put("reason",previous.optString("reason")));return null
                            }
                        }else{
                            val q=request("artworkPhysicalReference").put("artworkConstruction",plan.construction).put("physicalReferenceWire",source.getString("wire"))
                                .put("physicalCanvas",JSONArray(listOf(width,height))).put("seed",p.digest(record.getString("seed")+"/authored-physical/"+sha))
                            var deferred:String?=null
                            val result=try{
                                val text=q.toString();require(text.toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){"E_RESOURCE_EXHAUSTED: exact authored physical source transport"}
                                progress("Observing the selected Theme's actual material, geometry and lighting")
                                NexusArtworkPhysicalReference.verify(source,JSONObject(native.request(text)),pin.revision,spec.getString("artworkHead"),width,height)
                            }catch(e:Exception){signal.throwIfCanceled();val msg=e.message.orEmpty()
                                val reason=listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE","E_INCOMPLETE","E_TYPE","E_SHAPE","E_EVIDENCE","E_RANGE","E_GEOMETRY","E_NUMERIC","E_UNSUPPORTED","E_INCONSISTENT","E_UNACCEPTED").firstOrNull{msg.contains(it)}?:throw e
                                deferred=reason;null
                            }
                            NexusPhoneReview.save(proof,JSONObject().put("schema",NexusArtworkPhysicalReference.VIEW).put("work",workId).put("revision",pin.revision)
                                .put("head",spec.getString("artworkHead")).put("authority",authority).put("projection",result?:JSONObject.NULL)
                                .put("state",if(result==null)"unavailable" else "actual-rendered-source-observation").put("reason",deferred?:JSONObject.NULL))
                            result?:run{record.put("authoredPhysicalObservationStatus",JSONObject().put("sourceSha256",sha).put("state","unavailable").put("reason",deferred));return null}
                        }
                        record.put("authoredPhysicalObservationStatus",JSONObject().put("sourceSha256",sha).put("state","actual-rendered-source-observation").put("physicalReceiptSha256",view.getString("physicalReceiptSha256")))
                        val bound=p.copy(view).put("parentRasterSha256",parentSha)
                        return WiderView(bound.getInt("width"),bound.getInt("height"),0.0,0.0,width.toDouble(),height.toDouble(),ByteArray(0),bound)
                    }
                    /** Lazy exact actual candidate observation. Do not spend
                     * another source-encoder call when earlier structural and
                     * Character evidence already settles the candidate. */
                    fun physicalAssessment(layer:Layer,rasterSha:String,physicalView:JSONObject?):JSONObject?{
                        val view=physicalView?:return null;val plan=nativeArtwork?:return null
                        val authority=checkNotNull(plan.physicalReference).getJSONObject("authority")
                        val receiptSha=view.getString("physicalReceiptSha256");val key=p.digest(rasterSha+"/"+receiptSha)
                        val proof=AtomicFile(File(dir,"artwork-physical-feedback-$key.signed"));val prior=NexusPhoneReview.load(proof)
                        if(prior!=null){
                            require(prior.getString("schema")==NexusArtworkPhysicalReference.FEEDBACK&&prior.getString("work")==workId&&prior.getString("rasterSha256")==rasterSha&&
                                prior.getString("physicalReceiptSha256")==receiptSha&&p.same(prior.getJSONObject("authority"),authority))
                            return prior.optJSONObject("observation")
                        }
                        var reason:String?=null
                        val actual=try{
                            val candidate=NexusArtworkGlobalField.project(layer.file,layer.w,layer.h,view.getInt("width"),view.getInt("height"),rasterSha,signal::throwIfCanceled)
                            val q=request("artworkPhysicalAppearanceObservation").put("canvas",JSONArray(listOf(layer.w,layer.h))).put("artworkConstruction",plan.construction)
                                .put("knowledge",regional).put("physicalReference",view).put("candidateProjection",candidate)
                            val text=q.toString();require(text.toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){"E_RESOURCE_EXHAUSTED: exact physical comparison observation"}
                            NexusArtworkPhysicalReference.verifyFeedback(view,candidate,JSONObject(native.request(text)),authority,pin.revision,spec.getString("artworkHead"))
                        }catch(e:Exception){signal.throwIfCanceled();val msg=e.message.orEmpty()
                            reason=listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE","E_INCONCLUSIVE").firstOrNull{msg.contains(it)}?:throw e;null}
                        NexusPhoneReview.save(proof,JSONObject().put("schema",NexusArtworkPhysicalReference.FEEDBACK).put("work",workId).put("rasterSha256",rasterSha)
                            .put("physicalReceiptSha256",receiptSha).put("authority",authority).put("observation",actual?:JSONObject.NULL).put("reason",reason?:JSONObject.NULL))
                        return actual
                    }
                    var physicalDetailSource:JSONObject?=null
                    var physicalDetailPartitioned=false
                    var physicalPackedPhase=1;var physicalPackedWindows=0L;var physicalPackedPixels=0L;var physicalPackedChanges=0L;var physicalPackedFallbacks=JSONObject()
                    var physicalDetailFallbacks=JSONObject()
                    var physicalDetailRoute:AtomicFile?=null
                    var physicalDetailRequests=0L;var physicalDetailObserved=0L;var physicalDetailPixels=0L;var physicalDetailCells=0L;var physicalDetailCodes=0L
                    var physicalDetailReceiptChain="";var physicalDetailPreparedReuse=0L;var physicalDetailPreparationWork=0L;var physicalDetailPreparedPeak=0L
                    var physicalSurfaceObserved=0L;var physicalSurfaceMixed=0L
                    fun beginPhysicalDetail(source:JSONObject?){
                        physicalDetailSource=source;physicalDetailFallbacks=JSONObject();physicalPackedFallbacks=JSONObject();physicalDetailRoute=null
                        physicalDetailRequests=0;physicalDetailObserved=0;physicalDetailPixels=0;physicalDetailCells=0;physicalDetailCodes=0;physicalDetailReceiptChain="";physicalDetailPreparedReuse=0;physicalDetailPreparationWork=0;physicalDetailPreparedPeak=0;physicalSurfaceObserved=0;physicalSurfaceMixed=0;physicalPackedWindows=0;physicalPackedPixels=0;physicalPackedChanges=0
                        if(source!=null){
                            val proof=AtomicFile(File(dir,"artwork-physical-detail-route-$layoutSeed.signed"));physicalDetailRoute=proof
                            NexusPhoneReview.load(proof)?.let{prior->
                                require(prior.getString("schema")==NexusArtworkPhysicalReference.DETAIL&&prior.getString("work")==workId&&prior.getString("seed")==layoutSeed&&
                                    prior.getString("sourceSha256")==source.getJSONObject("authority").getString("physicalSourceSha256"))
                                physicalDetailFallbacks=prior.getJSONObject("fallbacks");physicalPackedFallbacks=prior.optJSONObject("packedFallbacks")?:JSONObject()
                            }
                        }
                    }
                    fun deferPhysicalDetail(windowKey:String,reason:String){
                        val source=checkNotNull(physicalDetailSource);val proof=checkNotNull(physicalDetailRoute)
                        physicalDetailFallbacks.put(windowKey,reason)
                        NexusPhoneReview.save(proof,JSONObject().put("schema",NexusArtworkPhysicalReference.DETAIL).put("work",workId).put("seed",layoutSeed)
                            .put("sourceSha256",source.getJSONObject("authority").getString("physicalSourceSha256")).put("fallbacks",physicalDetailFallbacks).put("packedFallbacks",physicalPackedFallbacks))
                    }
                    fun trainedTexturePhase(base:Int):Int{
                        if(!record.has("artworkTrainedTextureInputProtocol"))return base
                        val scale=spec.optInt("artworkTextureScale",1)
                        if(base<2||scale<2)return 1
                        var a=base;var b=scale
                        while(b!=0){val r=a%b;a=b;b=r}
                        val phase=base.toLong()/a*scale
                        return if(phase<=minOf(tw,th))phase.toInt() else 1
                    }
                    fun relationalContext(q:JSONObject){
                        if(record.has("artworkCompleteDirectionProtocol")&&spec.optString("artworkCompleteDirection")==NexusArtworkDirection.SCHEMA)
                            q.put("artworkCompleteDirection",NexusArtworkDirection.SCHEMA)
                        if(record.has("artworkRelationalContextProtocol")&&spec.optString("artworkRelationalContext")==NexusArtworkGlobalField.RELATIONAL_CONTEXT&&q.has("artworkConstruction"))
                            q.put("artworkRelationalContext",NexusArtworkGlobalField.RELATIONAL_CONTEXT)
                        if(q.has("artworkRelationalContext")&&record.has("artworkScopedContextProtocol")&&spec.optString("artworkScopedContext")==NexusArtworkGlobalField.SCOPED_CONTEXT&&
                            q.optString("artworkPhase") in setOf("fine-construction","final-coherence")){
                            q.put("artworkScopedContext",NexusArtworkGlobalField.SCOPED_CONTEXT)
                            if(record.has("artworkHybridSubjectContextProtocol")&&spec.optString("artworkHybridSubjectContext")==NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)
                                q.put("artworkHybridSubjectContext",NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)
                            tentativeSupport?.let{support->q.put("artworkTentativeSubjectSupport",support)
                                .put("artworkTentativeParentSha256",support.getString("candidateSha256"))}
                        }
                    }
                    fun verifyLiteralDirection(q:JSONObject,answer:JSONObject){
                        if(q.has("artworkCompleteDirection")){
                            val prior=record.optJSONObject("artworkLastCompleteDirectionObservation")
                            val actual=answer.getJSONObject("artworkCompleteDirection")
                            if(prior==null||!p.same(prior,actual)){
                                val proof=NexusArtworkDirection.verify(q.getString("instruction"),answer)
                                // Actual successful native flow, never a requested
                                // policy or a claim that the artwork obeys it.
                                record.put("artworkLastCompleteDirectionObservation",proof)
                            }else require(prior.getString("suppliedInstructionSha256")==p.digest(q.getString("instruction")))
                        }else require(!answer.has("artworkCompleteDirection"))
                    }
                    fun verifyRelationalContext(expected:Boolean,answer:JSONObject){
                        if(expected){
                            val proof=answer.getJSONObject("artworkRelationalContext");val base=proof.getLong("basePages");val bridges=proof.getLong("actualBridgePages")
                            require(proof.getString("schema")==NexusArtworkGlobalField.RELATIONAL_CONTEXT&&proof.getString("sourceCurriculum")=="exact-observed-production-typed-fields/2"&&
                                base>0&&bridges>=0&&Math.addExact(base,bridges)==proof.getLong("totalPages")&&proof.getBoolean("actualAcquiredEncoderExecuted")&&proof.getBoolean("originalSegmentsRetained"))
                        }else require(!answer.has("artworkRelationalContext"))
                    }
                    fun generate(journal:NexusCanvasWindowJournal,mode:String,w:Int,h:Int,x:Int,y:Int,src:ByteArray?,overview:WiderView?=null):ByteArray{
                        signal.throwIfCanceled()
                        val q=request(mode).put("width",w).put("height",h).put("x",x).put("y",y)
                            .put("seed",layoutSeed).put("instruction",scene.getString("text"))
                            .put("knowledge",if(src==null)rules else regional)
                        (approved?:fixed)?.let{q.put("progressiveFrame",it.wire())}
                        if(artwork!=null){
                            val phase=if(mode=="layout")"foundation"
                                else (currentPhase?.takeUnless{it==NexusArtworkPlan.Phase.FOUNDATION}?:NexusArtworkPlan.Phase.IDENTITY_GEOMETRY).wire
                            q.put("artworkPhase",phase)
                            if(phase=="foundation"&&mode=="layout")acquiredOwnerReferences?.layout?.let{q.put("artworkOwnerReferenceLayout",it)}
                            if(phase=="material-light"&&!textureCodec)acquiredOwnerReferences?.let{q.put("artworkOwnerReferenceBank",it.bank)}
                            if(!textureCodec&&record.has("artworkMatchedStyleDetailProtocol")){
                                q.put("artworkStyleDetail","asterion.k04-coarse-matched-detail/1")
                                subordinateStyle?.let{q.put("artworkSubordinateStyleLaw",it.rule)}
                            }
                            if(artwork.renderingProtocol=="coverage-native/2")q.put("artworkCompositor","coverage-native/2")
                            nativeArtwork?.construction?.takeIf{it.length()>0}?.let{q.put("artworkConstruction",it)}
                            if(!textureCodec)relationalContext(q)
                            if(latentDetailActive&&!textureCodec&&phase in setOf("foundation","fine-construction")&&artwork.renderingProtocol=="coverage-native/2")q.put("artworkLatentDetail",LATENT_DETAIL)
                            if(independentDetailActive&&!textureCodec&&phase in setOf("foundation","fine-construction")&&artwork.renderingProtocol=="coverage-native/2")q.put("artworkIndependentDetailFlow",INDEPENDENT_DETAIL_FLOW)
                            if(textureCodec){q.remove("artworkDetailCompositionControls");q.put("artworkTextureCodec",true);if(packedTexture){q.put("artworkTexturePacked",true)
                                packedRoute?.let{q.put("artworkTextureSpecialists",it.wire())}}}
                            else artwork.steps?.let{q.put("artworkSteps",it)}
                        }
                        if(artworkCorrection){
                            q.put("artworkCorrection",true)
                            nativeArtwork?.construction?.takeIf{it.length()>0}?.let{q.put("artworkConstruction",it)}
                        }
                        val fineWindow="$w/$h/$x/$y"
                        if(src!=null){
                            if(!textureCodec)identityPlans?.let{plans->if(!fineReference||!fineReferenceFallbacks.has(fineWindow)){
                                q.put("artworkIdentityReferencePlans",plans).put("artworkIdentityParent",checkNotNull(identityParent))
                                if(fineReference)q.put("artworkFineReference",true)}}
                            if(!textureCodec)styleFrame?.let{q.put("artworkStyleRankFrame",it)}
                            q.put("rgba",wire(src))
                            anchor?.let{q.put("composition",it)}
                        }
                        if(q.has("artworkIdentityReferencePlans")&&q.toString().toByteArray(Charsets.UTF_8).size.toLong()>JNI_REQUEST_BYTES){
                            // An optional reference hypothesis may exceed the
                            // actual transport envelope at a large native head.
                            // Keep the baseline path and report actual requests.
                            q.remove("artworkIdentityReferencePlans");q.remove("artworkIdentityParent")
                            if(fineReference){q.remove("artworkFineReference");deferFineReference(fineWindow,"transport-capacity")}
                        }
                        val physicalWindow="$w/$h/$x/$y"
                        val detailSource=if(textureCodec)null else physicalDetailSource
                        val jointPhysicalOverview=overview?.whole?.takeIf{view->
                            record.has("artworkPhysicalGlobalCompositionProtocol")&&spec.optString("artworkPhysicalGlobalComposition")==NexusArtworkGlobalField.PHYSICAL_COMPOSITION&&
                                view.optString("schema")==NexusArtworkGlobalField.SCHEMA&&view.optString("lateGlobalRefinement")=="asterion.artwork-late-global-field/1"
                        }
                        if(detailSource!=null&&src!=null&&(overview==null||jointPhysicalOverview!=null)&&!physicalDetailFallbacks.has(physicalWindow)){
                            val authority=detailSource.getJSONObject("authority")
                            val physicalSeed=p.digest(record.getString("seed")+"/authored-physical/"+authority.getString("physicalSourceSha256"))
                            q.put("artworkPhysicalDetail",JSONObject().put("schema",NexusArtworkPhysicalReference.DETAIL).put("wire",detailSource.getString("wire")).put("seed",physicalSeed)
                                .also{if(physicalDetailPartitioned)it.put("subjectPartition",NexusArtworkPhysicalReference.PARTITION)
                                    if(record.has("artworkPhysicalVisibilityProtocol"))it.put("visibility",NexusArtworkPhysicalReference.VISIBILITY)
                                    if(record.has("artworkPhysicalParentContextProtocol"))it.put("parentContext",NexusArtworkPhysicalReference.PARENT_CONTEXT)
                                    if(record.has("artworkPhysicalSubjectGeometryProtocol"))it.put("subjectGeometry",NexusArtworkPhysicalReference.SUBJECT_GEOMETRY)
                                    if(physicalPackedPhase>1&&!physicalPackedFallbacks.has(physicalWindow))it.put("packedResidual",NexusArtworkPhysicalReference.PACKED_RESIDUAL)})
                            if(q.toString().toByteArray(Charsets.UTF_8).size.toLong()>JNI_REQUEST_BYTES){q.remove("artworkPhysicalDetail");deferPhysicalDetail(physicalWindow,"transport-capacity")}
                        }
                        if(record.has("artworkTrainedTextureInputProtocol")&&(packedTexture||q.optJSONObject("artworkPhysicalDetail")?.has("packedResidual")==true))
                            q.put("artworkTrainedTextureInput",NexusArtworkPhysicalReference.TRAINED_TEXTURE)
                        if(overview!=null){
                            val view=overview.wire()
                            val withIdentity=q.has("artworkIdentityReferencePlans")
                            val coherent=withIdentity&&record.has("artworkIdentityGlobalCompositionProtocol")&&
                                spec.optString("artworkIdentityGlobalComposition")==NexusArtworkGlobalField.IDENTITY_COMPOSITION&&
                                NexusArtworkGlobalField.sameIdentityParent(view,q.optString("artworkIdentityParent"))
                            // Keep Character binding when the exact full frame
                            // is unavailable. An unrelated local crop cannot
                            // substitute for a shared whole-parent context.
                            if((!withIdentity||coherent)&&q.toString().toByteArray(Charsets.UTF_8).size.toLong()+view.toString().length+(if(view.optString("sceneRegistration") in setOf(NexusArtworkGlobalField.REGISTRATION,NexusArtworkGlobalField.AXIS_LAYOUT)||view.optString("lightRegistration")==NexusArtworkGlobalField.LIGHT_FIELD||view.optString("styleRegistration")==NexusArtworkGlobalField.STYLE_FIELD)160 else 64)+(if(record.has("artworkGlobalBandProtocol"))96 else 0)+(if(coherent)160 else 0)+(if(jointPhysicalOverview!=null&&q.has("artworkPhysicalDetail"))256 else 0)<=JNI_REQUEST_BYTES){
                                q.put("artworkOverview",view)
                                if(coherent)q.put("artworkIdentityGlobalComposition",NexusArtworkGlobalField.IDENTITY_COMPOSITION)
                                if(jointPhysicalOverview!=null&&q.has("artworkPhysicalDetail")){
                                    q.getJSONObject("artworkPhysicalDetail").put("parentRasterSha256",view.getString("parentRasterSha256"))
                                    q.put("artworkPhysicalGlobalComposition",NexusArtworkGlobalField.PHYSICAL_COMPOSITION)
                                }
                                if(record.has("artworkGlobalBandProtocol")&&view.optString("schema") in setOf("asterion.artwork-parent-overview/2",NexusArtworkGlobalField.SCHEMA,NexusArtworkPhysicalReference.VIEW))
                                    q.put("artworkGlobalBand",NexusArtworkGlobalField.BAND)
                                if(view.optString("lateGlobalRefinement")=="asterion.artwork-late-global-field/1")q.put("artworkLateGlobalRefinement","asterion.artwork-late-global-field/1")
                                if(view.optString("sceneRegistration") in setOf(NexusArtworkGlobalField.REGISTRATION,NexusArtworkGlobalField.AXIS_LAYOUT))q.put("artworkSceneRegistration",view.getString("sceneRegistration"))
                                if(view.optString("lightRegistration")==NexusArtworkGlobalField.LIGHT_FIELD)q.put("artworkLightRegistration",NexusArtworkGlobalField.LIGHT_FIELD)
                                if(view.optString("styleRegistration")==NexusArtworkGlobalField.STYLE_FIELD)q.put("artworkStyleRegistration",NexusArtworkGlobalField.STYLE_FIELD)
                            }
                        }
                        if(q.has("artworkTentativeSubjectSupport")&&p.utf8(q.toString()).size.toLong()>JNI_REQUEST_BYTES){
                            q.remove("artworkTentativeSubjectSupport");q.remove("artworkTentativeParentSha256")
                        }
                        // Exact local/global composition can be deferred by the
                        // real device's working grant. Pin a successful downgrade
                        // to local conditioning at this request identity. Resume
                        // must not repeatedly regenerate/truncate a committed
                        // window suffix trying the previously failed wider path.
                        fun removeOverview(){
                            q.remove("artworkOverview");q.remove("artworkSceneRegistration");q.remove("artworkLightRegistration")
                            q.remove("artworkStyleRegistration");q.remove("artworkLateGlobalRefinement");q.remove("artworkGlobalBand")
                            q.remove("artworkIdentityGlobalComposition")
                            q.remove("artworkPhysicalGlobalComposition")
                            q.optJSONObject("artworkPhysicalDetail")?.remove("parentRasterSha256")
                        }
                        // Pin a resource-driven whole-parent downgrade for the
                        // same phase and exact window, before any subsequent
                        // independent physical or identity fallback.
                        val physicalGlobalFallback=jointPhysicalOverview?.let{AtomicFile(File(dir,"physical-global-local-$layoutSeed-$w-$h-$x-$y.signed"))}
                        physicalGlobalFallback?.let{file->NexusPhoneReview.load(file)?.let{prior->
                            require(prior.getString("work")==workId&&prior.getString("parent")==checkNotNull(jointPhysicalOverview).getString("parentRasterSha256"))
                            removeOverview()
                        }}
                        fun physicalGlobalProof():AtomicFile?=if(q.has("artworkPhysicalGlobalComposition"))
                            AtomicFile(File(dir,"physical-global-window-${p.digest(q)}.signed"))else null
                        val compositionKey=if(q.has("artworkIdentityGlobalComposition"))p.digest(q)else null
                        val compositionFallback=compositionKey?.let{AtomicFile(File(dir,"identity-global-local-$it.signed"))}
                        compositionFallback?.let{file->NexusPhoneReview.load(file)?.let{prior->
                            require(prior.getString("request")==compositionKey&&prior.getString("route")=="local")
                            removeOverview()
                        }}
                        fun compositionProof():AtomicFile?=if(q.has("artworkIdentityGlobalComposition"))
                            AtomicFile(File(dir,"identity-global-window-${p.digest(q)}.signed"))else null
                        fun ownerReferenceProof():AtomicFile?=if(q.has("artworkOwnerReferenceLayout")||q.has("artworkOwnerReferenceBank"))
                            AtomicFile(File(dir,"owner-reference-window-${p.digest(q)}.signed"))else null
                        fun observeOwnerReference(proof:JSONObject){
                            if(q.has("artworkOwnerReferenceLayout")){
                                val expected=q.getJSONObject("artworkOwnerReferenceLayout")
                                require(proof.getString("schema")==NexusArtworkOwnerReferences.LAYOUT&&proof.getString("originalSha256")==expected.getString("originalSha256")&&
                                    proof.getString("projectionSha256")==expected.getString("projectionSha256")&&p.sha.matches(proof.getString("latentSha256"))&&
                                    proof.getBoolean("sourceEncoderExecuted")&&proof.getBoolean("sourceConditionedFlowExecuted")&&proof.getBoolean("nativeDecoderExecuted")&&
                                    !proof.getBoolean("rawSourcePixelsPasted"))
                            }else{
                                val expected=q.getJSONObject("artworkOwnerReferenceBank")
                                require(proof.getString("schema")==NexusArtworkOwnerReferences.BANK&&proof.getString("bankId")==expected.getString("bankId")&&
                                    proof.getInt("sourceCount")==expected.getInt("sourceCount")&&p.sha.matches(proof.getString("momentInputDigest"))&&proof.getLong("changedLatentCodes")>=0&&
                                    proof.getDouble("absoluteLatentDelta").let{it.isFinite()&&it>=0.0}&&proof.getBoolean("spatialCodeOrderRetained")&&
                                    proof.getBoolean("sourceConditionedFlowExecuted")&&proof.getBoolean("nativeDecoderExecuted")&&!proof.getBoolean("rawSourcePixelsPasted")&&
                                    !proof.getBoolean("canonicalIdentityEstablished"))
                                val regions=proof.getJSONObject("featureRegions")
                                require(regions.getString("schema")==expected.getJSONObject("featureRegions").getString("schema")&&
                                    regions.getString("schema") in setOf(NexusArtworkOwnerReferences.REGION_LEGACY,NexusArtworkOwnerReferences.REGION_SUPPORTED)&&regions.getBoolean("observedLocalFeatureCorrespondence")&&
                                    !regions.getBoolean("semanticIdentityEstablished")&&!regions.getBoolean("rawPixelsCopied")&&regions.getLong("changedTargetCells")>=0&&regions.getLong("protectedIdentityCells")>=0)
                            }
                        }
                        fun execute():ByteArray=journal.next(q.toString()){wire->
                            val r=JSONObject(native.request(wire))
                            require(r.getString("revision")==pin.revision&&r.getInt("width")==tw&&r.getInt("height")==th)
                            if(src!=null)NexusCanvasRefinement.requireNative(r)
                            if(artworkCorrection)require(r.getString("artworkHead")==spec.getString("artworkHead")&&r.getBoolean("artworkCorrection"))
                            if(artwork!=null)require(r.getString("artworkHead")==spec.getString("artworkHead")&&r.getString("artworkPhase")==q.getString("artworkPhase")&&
                                (if(textureCodec)r.optBoolean("artworkTextureCodec")&&r.optBoolean("artworkTexturePacked")==packedTexture&&r.getInt("artworkSteps")==0 else artwork.steps==null||r.getInt("artworkSteps")==artwork.steps)&&
                                (artwork.renderingProtocol=="legacy/1"||r.getString("artworkCompositor")==artwork.renderingProtocol))
                            ownerReferenceProof()?.let{sidecar->
                                val field=if(q.has("artworkOwnerReferenceLayout"))"artworkOwnerReferenceLayout" else "artworkOwnerReferenceBank"
                                val proof=r.getJSONObject(field);observeOwnerReference(proof)
                                NexusPhoneReview.save(sidecar,JSONObject().put("request",p.digest(q)).put("proof",proof))
                            }
                            verifyLiteralDirection(q,r)
                            verifyRelationalContext(q.has("artworkRelationalContext"),r)
                            observeLatentDetail(q,r);observeIndependentDetail(q,r)
                            if(q.has("artworkScopedContext")){
                                val scope=r.getJSONObject("artworkScopedContext")
                                val global=scope.getLong("globalPages");val scoped=scope.getLong("scopedPages");val skipped=scope.getLong("noExclusiveSupportPages");val total=scope.getLong("sourcePages")
                                val active=scope.getLong("activeApertures")
                                require(scope.getString("schema")==NexusArtworkGlobalField.SCOPED_CONTEXT&&global>0&&scoped>=0&&skipped>=0&&active in 0L..scoped&&
                                    Math.addExact(global,scoped)==scope.getLong("actualFlowPages")&&Math.addExact(Math.addExact(global,scoped),skipped)==total&&
                                    total==NexusArtworkDirection.completeContextPages(r)&&p.canonical(scope.getJSONArray("grid"))==p.canonical(spec.getJSONArray("latent"))&&
                                    p.sha.matches(scope.getString("weightsSha256"))&&NexusArtworkGlobalField.scopedOwnershipObserved(scope,scoped)&&scope.getBoolean("globalRelationsRetained"))
                                val tentative=q.optJSONObject("artworkTentativeSubjectSupport")
                                if(tentative!=null){
                                    require(!scope.getBoolean("authoredScopeOnly")&&scope.getString("tentativeSubjectSupportDigest")==tentative.getString("digest"))
                                    tentativeWindows=Math.addExact(tentativeWindows,1L)
                                }else require(scope.getBoolean("authoredScopeOnly"))
                            }else require(!r.has("artworkScopedContext"))
                            if(!textureCodec&&!q.optBoolean("artworkAnalyticFoundation"))requireSpecialistRoute(r)
                            if(textureCodec&&packedTexture&&q.has("artworkTrainedTextureInput")){
                                val proof=r.getJSONObject("artworkTrainedTextureInput")
                                require(proof.getString("schema")==NexusArtworkPhysicalReference.TRAINED_TEXTURE&&proof.getInt("scale")==spec.getInt("artworkTextureScale")&&!proof.getBoolean("trainingTargetsAllocated"))
                            }
                            if(textureCodec&&packedTexture)packedRoute?.observe(r.getJSONObject("artworkTextureSpecialistRouting"))
                            q.optJSONObject("artworkStyleRankFrame")?.let{NexusArtworkStyleRank.verify(it,r.getJSONObject("artworkStyleTransport"))}
                            if(q.has("artworkStyleDetail")){
                                val detail=r.getJSONObject("artworkStyleDetail");val observed=detail.getLong("actualObservedSamples");val changed=detail.getLong("actualChangedSamples")
                                require(detail.getString("schema")=="asterion.k04-coarse-matched-detail/1"&&observed in 0L..tw.toLong()*th&&changed in 0L..observed)
                                when(detail.getString("state")){
                                    "actual-coarse-residual"->{
                                        require(q.getString("artworkPhase") in setOf("fine-construction","enhancement")&&detail.getString("coarseStencil")=="alpha-binomial-3x3"&&
                                            detail.getBoolean("proposalResidualSubtracted")&&detail.getBoolean("chromaPreservedBeforeFineCompositing")&&!detail.getBoolean("rawSourcePixelsPasted"))
                                        val rule=subordinateStyle?.rule?.takeIf{it.getJSONObject("structure").getJSONObject("field").has("lift")}
                                            ?:(0 until regional.length()).map(regional::getJSONObject).single{it.optString("profile")=="K04"&&it.optJSONObject("structure")?.optJSONObject("field")?.optJSONObject("lift")!=null}
                                        val source=detail.getJSONObject("sourceStyle")
                                        require(listOf("namespace","revision","sha256","manifestChunk").all{source.get(it)==rule.get(it)}&&detail.getDouble("strength")==rule.getDouble("strength"))
                                        subordinateStyle?.let{require(p.same(detail.getJSONObject("sourceAuthority"),it.attachment.getJSONObject("authority")))}
                                        styleDetailObserved=Math.addExact(styleDetailObserved,observed);styleDetailChanged=Math.addExact(styleDetailChanged,changed);styleDetailWindows++
                                    }
                                    "resource-deferred"->{require(observed==0L&&changed==0L);styleDetailDeferred++}
                                    "phase-not-detail","no-acquired-law","zero-style-strength"->require(observed==0L&&changed==0L)
                                    else->error("Unknown matched K04 detail evidence")
                                }
                            }
                            if(q.has("artworkStyleDetail")&&q.getString("artworkPhase") in setOf("fine-construction","enhancement")){
                                val colorRule=subordinateStyle?.rule?.takeIf{it.getJSONObject("structure").getJSONObject("field").has("chroma_lift")}
                                    ?:(0 until regional.length()).map(regional::getJSONObject).singleOrNull{it.optString("profile")=="K04"&&it.optJSONObject("structure")?.optJSONObject("field")?.optJSONObject("chroma_lift")!=null}
                                if(colorRule!=null){
                                    val detail=r.getJSONObject("artworkChromaticDetail");val observed=detail.getLong("actualObservedSamples");val changed=detail.getLong("actualChangedSamples");val source=detail.getJSONObject("sourceStyle")
                                    require(detail.getString("schema")=="asterion.k04-opponent-detail/1"&&observed in 0L..tw.toLong()*th&&changed in 0L..observed&&
                                        listOf("namespace","revision","sha256","manifestChunk").all{source.get(it)==colorRule.get(it)}&&detail.getDouble("strength")==colorRule.getDouble("strength")&&
                                        detail.getBoolean("luminanceNullBeforeCompositing")&&detail.getBoolean("proposalResidualSubtracted")&&!detail.getBoolean("rawSourcePixelsPasted"))
                                    subordinateStyle?.let{require(p.same(detail.getJSONObject("sourceAuthority"),it.attachment.getJSONObject("authority")))}
                                    when(detail.getString("state")){
                                        "actual-opponent-residual"->{chromaticWindows++;chromaticObserved=Math.addExact(chromaticObserved,observed);chromaticChanged=Math.addExact(chromaticChanged,changed)}
                                        "resource-deferred"->{require(observed==0L&&changed==0L);chromaticDeferred++}
                                        "zero-style-strength"->require(observed==0L&&changed==0L)
                                        else->error("Unknown actual K04 chromatic detail")
                                    }
                                }
                            }
                            q.optJSONArray("artworkIdentityReferencePlans")?.let{plans->
                                val actual=r.getJSONObject("artworkIdentityReference");NexusArtworkIdentityReference.verifyApplied(plans,q.getString("artworkIdentityParent"),actual)
                                if(q.optBoolean("artworkFineReference"))require(actual.getBoolean("localOnly")&&actual.getLong("changedLatentCodes")==actual.getLong("localChangedCodes"))
                                if((0 until q.getJSONArray("artworkIdentityReferencePlans").length()).any{q.getJSONArray("artworkIdentityReferencePlans").getJSONObject(it).has("overlapSupport")}){val overlap=actual.getLong("observedOverlapChangedCells");require(overlap in 0L..actual.getLong("changedLatentCells"));identityOverlapCells+=overlap}
                                else require(!actual.has("observedOverlapChangedCells"))
                                identityWindows++;identityCells+=actual.getLong("changedLatentCells");identityCodes+=actual.getLong("changedLatentCodes");identityLocalCells+=actual.getLong("localChangedCells");identityLocalCodes+=actual.getLong("localChangedCodes")
                            }
                            q.optJSONObject("artworkPhysicalDetail")?.let{detail->
                                val actual=NexusArtworkPhysicalReference.verifyDetail(checkNotNull(detailSource),r.getJSONObject("artworkPhysicalDetail"),pin.revision,spec.getString("artworkHead"),
                                    detail.getString("seed"),w,h,x,y,tw,th)
                                if(detail.has("packedResidual")){val packed=actual.getJSONObject("packedResidual");require(packed.getInt("packingPhase")==physicalPackedPhase);if(q.has("artworkTrainedTextureInput")&&packed.has("baseSpecialistRoute")){
                                    val proof=packed.getJSONObject("trainedTextureInput");require(proof.getString("schema")==NexusArtworkPhysicalReference.TRAINED_TEXTURE&&proof.getInt("scale")==spec.getInt("artworkTextureScale")&&proof.getBoolean("actualReconstructedMedia")&&!proof.getBoolean("trainingTargetsAllocated"))
                                };if(packed.getString("state")=="actual-learned-residual"){physicalPackedWindows++;physicalPackedPixels+=packed.getLong("actualObservedSamples");physicalPackedChanges+=packed.getLong("actualChangedSamples")}}else require(!actual.has("packedResidual"))
                                if(detail.has("subjectPartition")){
                                    val partition=actual.getJSONObject("subjectPartition");val grid=partition.getJSONArray("grid")
                                    val total=Math.multiplyExact(grid.getLong(0),grid.getLong(1));val reserved=partition.getLong("reservedLatentCells")
                                    val characters=checkNotNull(nativeArtwork).construction.getJSONArray("characters")
                                    require(partition.getString("schema")==NexusArtworkPhysicalReference.PARTITION&&partition.getInt("authoredSubjects")==characters.length()&&characters.length()>0&&
                                        grid.length()==2&&grid.getLong(0)>0&&grid.getLong(1)>0&&reserved in 0L..total&&
                                        actual.getLong("changedLatentCells")<=total-reserved&&partition.getBoolean("physicalCellsDisjointFromAuthoredSubjects")&&
                                        partition.getBoolean("actualK01LocalConditioning")==q.has("artworkIdentityReferencePlans"))
                                }else require(!actual.has("subjectPartition"))
                                if(detail.has("subjectGeometry")){
                                    val geometry=actual.getJSONObject("subjectGeometry")
                                    val covered=actual.getLong("coveredPixels")
                                    val unanimous=geometry.getLong("unanimousPixels");val opaque=geometry.getLong("opaquePixels")
                                    val accepted=geometry.getLong("admittedPixels");val retained=geometry.getLong("retainedParentPixels")
                                    val grid=geometry.getJSONArray("latentGrid")
                                    val cells=Math.multiplyExact(grid.getLong(0),grid.getLong(1))
                                    val reserved=geometry.getLong("geometryReservedLatentCells");val total=geometry.getLong("totalReservedLatentCells")
                                    val characters=checkNotNull(nativeArtwork).construction.getJSONArray("characters")
                                    val actualObjects=actual.optJSONObject("characterInstances")?.optInt("instances",0)?:0
                                    require(geometry.getString("schema")==NexusArtworkPhysicalReference.SUBJECT_GEOMETRY&&
                                        geometry.getInt("registeredSubjects")==characters.length()&&geometry.getInt("materializedCharacterObjects")==actualObjects&&
                                        p.sha.matches(geometry.getString("geometrySha256"))&&geometry.getLong("additionalRays")==0L&&!geometry.getBoolean("semanticIdentityEstablished")&&
                                        unanimous in 0L..covered&&opaque in 0L..unanimous&&accepted in 0L..covered&&retained==covered-accepted&&
                                        grid.length()==2&&cells>0&&reserved in 0L..cells&&total in reserved..cells&&actual.getLong("changedLatentCells")<=cells-total)
                                }else require(!actual.has("subjectGeometry"))
                                if(detail.has("parentContext")){
                                    val context=actual.getJSONObject("parentContext")
                                    require(context.getString("schema")==NexusArtworkPhysicalReference.PARENT_CONTEXT&&!context.getBoolean("rawSourcePixelsPastedIntoOutput"))
                                    if(context.optString("state")=="no-supported-aperture")require(!actual.getBoolean("nativeSourceEncoderExecuted"))
                                    else {
                                        val observed=context.getLong("physicalObservedPixels");val retained=context.getLong("parentRetainedPixels")
                                        val changed=context.getLong("changedPixels")
                                        require(actual.getBoolean("nativeSourceEncoderExecuted")&&observed>=0&&retained>=0&&Math.addExact(observed,retained)==Math.multiplyExact(tw.toLong(),th.toLong())&&changed in 0L..observed&&
                                            context.getString("sourceSha256")==actual.getString("sourceProjectionSha256")&&p.sha.matches(context.getString("encoderInputSha256"))&&context.getString("parentSha256")==wire(digest(checkNotNull(src))))
                                    }
                                }else require(!actual.has("parentContext"))
                                if(detail.has("visibility")){
                                    val evidence=actual.getJSONObject("firstSurfaceVisibility")
                                    val observed=evidence.getLong("observedPixels");val mixed=evidence.getLong("mixedPixels")
                                    require(evidence.getString("schema")==NexusArtworkPhysicalReference.VISIBILITY&&observed==actual.getLong("coveredPixels")&&mixed in 0L..observed&&
                                        p.sha.matches(evidence.getString("agreementSha256"))&&evidence.getBoolean("productionSamplesOnly")&&
                                        evidence.getLong("additionalRays")==0L&&!evidence.getBoolean("opaqueIdentityEstablished"))
                                    physicalSurfaceObserved=Math.addExact(physicalSurfaceObserved,observed);physicalSurfaceMixed=Math.addExact(physicalSurfaceMixed,mixed)
                                }else require(!actual.has("firstSurfaceVisibility"))
                                physicalDetailObserved++;physicalDetailPixels+=actual.getLong("coveredPixels");physicalDetailCells+=actual.getLong("changedLatentCells");physicalDetailCodes+=actual.getLong("changedLatentCodes")
                                physicalDetailReceiptChain=p.digest(physicalDetailReceiptChain+"/"+p.canonical(actual))
                                if(actual.optBoolean("actualPreparedSceneReuse"))physicalDetailPreparedReuse++
                                physicalDetailPreparationWork=Math.addExact(physicalDetailPreparationWork,actual.optLong("scenePreparationWork",0))
                                physicalDetailPreparedPeak=maxOf(physicalDetailPreparedPeak,actual.optLong("preparedSceneBytes",0))
                            }
                            physicalGlobalProof()?.let{sidecar->
                                val proof=r.getJSONObject("artworkPhysicalGlobalComposition")
                                NexusArtworkGlobalField.verifyPhysicalComposition(q,proof)
                                require(proof.getString("wholeParentLatentSha256")==r.getJSONObject("artworkContextFusion").getJSONObject("wholeParent").getString("latentSha256")&&
                                    proof.getLong("physicalChangedLatentCodes")==r.getJSONObject("artworkPhysicalDetail").getLong("changedLatentCodes")&&
                                    proof.getBoolean("physicalSourceEncoderExecuted")==r.getJSONObject("artworkPhysicalDetail").getBoolean("nativeSourceEncoderExecuted"))
                                NexusPhoneReview.save(sidecar,JSONObject().put("request",p.digest(q)).put("proof",proof))
                            }
                            compositionProof()?.let{sidecar->
                                val proof=r.getJSONObject("artworkIdentityGlobalComposition")
                                NexusArtworkGlobalField.verifyIdentityComposition(q,proof)
                                require(proof.getString("wholeParentLatentSha256")==r.getJSONObject("artworkContextFusion").getJSONObject("wholeParent").getString("latentSha256"))
                                NexusPhoneReview.save(sidecar,JSONObject().put("request",p.digest(q)).put("proof",proof))
                            }
                            if(q.has("artworkOverview")){
                                val actual=r.getJSONObject("artworkContextFusion")
                                require(actual.getString("schema")=="asterion.artwork-local-global-field/1"&&actual.getBoolean("sameStateAndTime")&&actual.getBoolean("coordinateAligned"))
                                val view=q.getJSONObject("artworkOverview")
                                if(q.has("artworkGlobalBand")){val proof=actual.getJSONObject("coarseBandVelocity");require(proof.getString("schema")==NexusArtworkGlobalField.BAND&&proof.getBoolean("actualAreaIncidence")&&proof.getBoolean("separateLocalVelocityRetained")&&proof.getBoolean("paddedLocalCellsExcluded"))}
                                else require(!actual.has("coarseBandVelocity"))
                                if(q.has("artworkLateGlobalRefinement"))require(actual.getString("lateGlobalRefinement")=="asterion.artwork-late-global-field/1"&&actual.getDouble("globalWeight")== (if(q.getString("artworkPhase")=="fine-construction")0.125 else 0.25))
                                else require(!actual.has("lateGlobalRefinement"))
                                if(view.getString("schema") in setOf(NexusArtworkGlobalField.SCHEMA,NexusArtworkPhysicalReference.VIEW)){
                                    if(view.getString("schema")==NexusArtworkPhysicalReference.VIEW)NexusArtworkPhysicalReference.verifyApplied(view,actual.getJSONObject("physicalReference"),checkNotNull(nativeArtwork).construction.getJSONObject("themePhysicalAuthority"))
                                    val proof=actual.getJSONObject("wholeParent")
                                    val(keys,latent)=NexusArtworkGlobalField.verify(view,proof,wholeLatent,wholeKey)
                                    if(q.has("artworkSceneRegistration")){
                                        val registration=proof.getJSONObject("sceneRegistration")
                                        val protocol=q.getString("artworkSceneRegistration");val actualProtocol=registration.getString("schema")
                                        require((actualProtocol==protocol||protocol==NexusArtworkGlobalField.AXIS_LAYOUT&&actualProtocol==NexusArtworkGlobalField.REGISTRATION)&&registration.getString("parentRasterSha256")==view.getString("parentRasterSha256")&&
                                            registration.getString("projectionSha256")==view.getString("projectionSha256"))
                                        when(registration.getString("state")){
                                            "registered"->{
                                                if(actualProtocol==NexusArtworkGlobalField.AXIS_LAYOUT){
                                                    val anchors=registration.getJSONArray("anchors")
                                                    require(registration.getBoolean("nonfolding")&&anchors.length()>=2)
                                                    if(!registration.getBoolean("rigidObservedApertures")){
                                                        require(registration.getBoolean("isotropicObservedApertures"))
                                                        var resized=false
                                                        for(i in 0 until anchors.length()){
                                                            val row=anchors.getJSONObject(i);val scale=row.getDouble("isotropicScale")
                                                            require(scale.isFinite()&&scale>0.0)
                                                            resized=resized||scale!=1.0
                                                            val bounds=listOf("actual","authored","observedAfter").map{field->
                                                                val value=row.getJSONArray(field);require(value.length()==4)
                                                                (0..3).map{value.getDouble(it)}.also{a->require(a.all{it.isFinite()&&it in 0.0..1.0}&&a[2]>a[0]&&a[3]>a[1])}
                                                            }
                                                            val fit=view.getJSONArray("fitted")
                                                            val quantum=1.0/minOf(fit.getInt(2),fit.getInt(3))
                                                            for(axis in 0..1)require(kotlin.math.abs((bounds[0][axis+2]-bounds[0][axis])*scale-(bounds[2][axis+2]-bounds[2][axis]))<=quantum+1e-12)
                                                        }
                                                        require(resized)
                                                    }
                                                    for(field in listOf("horizontalKnots","verticalKnots")){
                                                        val knots=registration.getJSONArray(field);require(knots.length()>=2)
                                                        var x=-1.0;var y=-1.0
                                                        for(i in 0 until knots.length()){val k=knots.getJSONArray(i);val sx=k.getDouble(0);val dz=k.getDouble(1);require(k.length()==2&&sx in 0.0..1.0&&dz in -1e-12..1.000000000001&&sx>x&&dz>y);x=sx;y=dz}
                                                        require(knots.getJSONArray(0).getDouble(0)==0.0&&knots.getJSONArray(0).getDouble(1)==0.0&&x==1.0&&y==1.0)
                                                    }
                                                    val evidence=registration.getJSONArray("actualGeometry");require(evidence.length()>0)
                                                    var improved=false
                                                    for(i in 0 until evidence.length()){val r=evidence.getJSONObject(i);val before=r.getDouble("before");val after=r.getDouble("after");require(before.isFinite()&&after.isFinite()&&before>=0.0&&after>=0.0&&after<=before+1e-12);improved=improved||after<before}
                                                    require(improved)
                                                }else{
                                                    val transform=registration.getJSONArray("transform")
                                                    require(transform.length()==3&&transform.getDouble(0)>0.0&&(0..2).all{transform.getDouble(it).isFinite()}&&
                                                        registration.getJSONArray("anchors").length()>=3&&registration.getBoolean("heldOutEveryAnchor")&&registration.getBoolean("positiveUniformScale"))
                                                }
                                                require(!registration.getBoolean("rawSourcePixelsPasted")&&registration.getString("artisticAcceptance")=="unreviewed"&&
                                                    p.same(registration.getJSONObject("source"),checkNotNull(nativeArtwork).construction.getJSONObject("themeAuthority"))&&
                                                    p.sha.matches(registration.getString("registeredProjectionSha256"))&&registration.getString("registeredProjectionSha256")!=view.getString("projectionSha256"))
                                            }
                                            "no-independent-registration"->Unit
                                            else->error("Unknown actual Theme registration evidence")
                                        }
                                        require(wholeRegistration==null||p.same(checkNotNull(wholeRegistration),registration));wholeRegistration=registration
                                    }else require(!proof.has("sceneRegistration"))
                                    if(q.has("artworkLightRegistration")){
                                        val registration=proof.getJSONObject("lightRegistration")
                                        require(registration.getString("schema")==NexusArtworkGlobalField.LIGHT_FIELD&&registration.getString("parentRasterSha256")==view.getString("parentRasterSha256")&&
                                            registration.getString("projectionSha256")==view.getString("projectionSha256"))
                                        when(registration.getString("state")){
                                            "registered"->{
                                                require(p.same(registration.getJSONObject("source"),checkNotNull(nativeArtwork).construction.getJSONObject("themeAuthority"))&&
                                                    registration.getBoolean("simultaneousDifferenceConstraints")&&registration.getBoolean("actualDisplayRatiosObserved")&&
                                                    !registration.getBoolean("rawSourcePixelsPasted")&&!registration.getBoolean("physicalRadianceEstablished")&&registration.getString("artisticAcceptance")=="unreviewed"&&
                                                    registration.getLong("changedProjectionPixels") in 1L..view.getInt("width").toLong()*view.getInt("height")&&registration.getInt("unresolvedImagePlaneRelations")>=0&&
                                                    p.sha.matches(registration.getString("registeredProjectionSha256"))&&registration.getString("registeredProjectionSha256")!=view.getString("projectionSha256"))
                                                val rows=registration.getJSONArray("relations");require(rows.length()>0)
                                                val authored=checkNotNull(nativeArtwork).construction.getJSONObject("themeRasterSource").getJSONArray("relations")
                                                val byId=(0 until authored.length()).map(authored::getJSONObject).associateBy{it.getString("id")}
                                                var improved=false
                                                for(i in 0 until rows.length()){
                                                    val row=rows.getJSONObject(i);val actual=checkNotNull(byId[row.getString("id")])
                                                    val old=row.getDouble("beforeResidual");val next=row.getDouble("afterResidual")
                                                    require(actual.getString("kind")=="light-ratio"&&actual.getString("from")==row.getString("from")&&actual.getString("to")==row.getString("to")&&
                                                        actual.getJSONArray("ratio").length()==2&&row.getJSONArray("authoredRange").length()==2&&(0..1).all{actual.getJSONArray("ratio").getDouble(it)==row.getJSONArray("authoredRange").getDouble(it)}&&actual.optDouble("strength",1.0)==row.getDouble("strength")&&
                                                        old.isFinite()&&next.isFinite()&&old>=0.0&&next>=0.0&&next<=old+1e-12&&row.getDouble("beforeRatio").let{it.isFinite()&&it>0.0}&&row.getDouble("afterRatio").let{it.isFinite()&&it>0.0})
                                                    improved=improved||next<old-1e-12
                                                    if(actual.has("learnedPreferredRatio")){
                                                        val target=actual.getDouble("learnedPreferredRatio");val prior=row.getDouble("beforePreferenceResidual");val measured=row.getDouble("afterPreferenceResidual")
                                                        require(registration.getBoolean("allObservedThemeInvariantsNonRegression")&&row.getDouble("learnedPreferredRatio")==target&&
                                                            target.isFinite()&&target>0.0&&target in actual.getJSONArray("ratio").getDouble(0)..actual.getJSONArray("ratio").getDouble(1)&&
                                                            prior.isFinite()&&measured.isFinite()&&prior>=0.0&&measured>=0.0&&measured<=prior+1e-12)
                                                        improved=improved||measured<prior-1e-12
                                                    }else require(!row.has("learnedPreferredRatio"))
                                                }
                                                require(improved)
                                            }
                                            "no-independent-registration"->Unit
                                            else->error("Unknown actual Theme light registration evidence")
                                        }
                                        require(wholeLightRegistration==null||p.same(checkNotNull(wholeLightRegistration),registration));wholeLightRegistration=registration
                                    }else require(!proof.has("lightRegistration"))
                                    if(q.has("artworkStyleRegistration")){
                                        val registration=proof.getJSONObject("styleRegistration")
                                        require(registration.getString("schema")==NexusArtworkGlobalField.STYLE_FIELD&&registration.getString("parentRasterSha256")==view.getString("parentRasterSha256")&&registration.getString("projectionSha256")==view.getString("projectionSha256"))
                                        when(registration.getString("state")){
                                            "registered"->{
                                                val construction=checkNotNull(nativeArtwork).construction
                                                require(p.same(registration.getJSONObject("source"),construction.getJSONObject("styleReferenceAuthority"))&&p.same(registration.getJSONObject("themeSource"),construction.getJSONObject("themeAuthority"))&&
                                                    registration.getBoolean("actualRegionalMeasurements")&&registration.getBoolean("authoredThemeNoRegression")&&registration.getBoolean("visibleOwnershipUnchanged")&&registration.getBoolean("alphaUnchanged")&&
                                                    !registration.getBoolean("rawSourcePixelsPasted")&&registration.getString("artisticAcceptance")=="unreviewed"&&registration.getLong("changedProjectionPixels") in 1L..view.getInt("width").toLong()*view.getInt("height")&&
                                                    p.sha.matches(registration.getString("registeredProjectionSha256"))&&registration.getString("registeredProjectionSha256")!=view.getString("projectionSha256"))
                                                val regions=construction.getJSONObject("themeRasterSource").getJSONArray("regions");val style=construction.getJSONObject("styleReferenceAppearanceEvidence").getJSONArray("roleConditionedRelativeAppearance")
                                                val rows=registration.getJSONArray("relations");require(rows.length()>0);var improved=false
                                                for(i in 0 until rows.length()){
                                                    val row=rows.getJSONObject(i);val region=(0 until regions.length()).map(regions::getJSONObject).single{it.getString("id")==row.getString("region")};val role=region.getJSONObject("styleRegion")
                                                    require(p.same(role,row.getJSONObject("role")))
                                                    val source=(0 until style.length()).map(style::getJSONObject).single{it.getString("acquiredRolePath")==role.getString("rolePath")&&it.getString("acquiredRegionLabel")==role.getString("regionLabel")}
                                                    require(source.getString("withheldOriginal")==row.getString("heldOriginal")&&p.canonical(source.getJSONArray("fitOriginals"))==p.canonical(row.getJSONArray("fitOriginals")))
                                                    val metrics=source.getJSONArray("conditionalRelativeAppearance");val metric=(0 until metrics.length()).map(metrics::getJSONObject).single{it.getString("metric")==row.getString("metric")};val range=row.getJSONArray("fitRange")
                                                    require(range.length()==2&&(0..1).all{range.getDouble(it)==metric.getJSONArray("fitRange").getDouble(it)})
                                                    val old=row.getDouble("beforeResidual");val next=row.getDouble("afterResidual");require(old.isFinite()&&next.isFinite()&&old>=0.0&&next in 0.0..old+1e-12);improved=improved||next<old-1e-12
                                                };require(improved)
                                            }
                                            "no-independent-registration"->Unit
                                            else->error("Unknown actual regional Style evidence")
                                        }
                                        require(wholeStyleRegistration==null||p.same(checkNotNull(wholeStyleRegistration),registration));wholeStyleRegistration=registration
                                    }else require(!proof.has("styleRegistration"))
                                    wholeKey=keys;wholeLatent=latent;wholeObserved++;if(proof.getBoolean("reusedEncoder"))wholeReused++
                                }
                            }
                            rgba(r.getString("rgba"))
                        }
                        var result:ByteArray?=null
                        while(result==null){try{result=execute()}catch(e:Exception){
                            signal.throwIfCanceled()
                            val message=e.message.orEmpty()
                            // A wider-context hypothesis is optional. If its
                            // actual resource envelope won't fit this window,
                            // render the signed local field instead. A failed
                            // attempt does not advance the exact window journal.
                            val joint=q.optJSONObject("artworkPhysicalDetail")?.optString("subjectPartition")==NexusArtworkPhysicalReference.PARTITION
                            val packedDetail=q.optJSONObject("artworkPhysicalDetail")
                            if(jointPhysicalOverview!=null&&q.has("artworkOverview")&&listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE").any{message.contains(it)}){
                                NexusPhoneReview.save(checkNotNull(physicalGlobalFallback),JSONObject().put("work",workId).put("parent",checkNotNull(jointPhysicalOverview).getString("parentRasterSha256")))
                                removeOverview()
                            }else if(packedDetail?.has("packedResidual")==true&&listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE").any{message.contains(it)}){
                                val physicalSource=checkNotNull(physicalDetailSource);val proof=checkNotNull(physicalDetailRoute)
                                physicalPackedFallbacks.put(physicalWindow,message.substringBefore(':'))
                                NexusPhoneReview.save(proof,JSONObject().put("schema",NexusArtworkPhysicalReference.DETAIL).put("work",workId).put("seed",layoutSeed)
                                    .put("sourceSha256",physicalSource.getJSONObject("authority").getString("physicalSourceSha256")).put("fallbacks",physicalDetailFallbacks).put("packedFallbacks",physicalPackedFallbacks))
                                checkNotNull(packedDetail).remove("packedResidual");q.remove("artworkTrainedTextureInput")
                            }else if(q.has("artworkPhysicalDetail")&&(joint||!q.has("artworkFineReference"))){
                                val reason=listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE","E_INCOMPLETE","E_TYPE","E_SHAPE","E_RANGE","E_GEOMETRY","E_NUMERIC","E_UNSUPPORTED","E_INCONSISTENT","E_UNACCEPTED","E_INCONCLUSIVE").firstOrNull{message.contains(it)}?:throw e
                                deferPhysicalDetail(physicalWindow,reason);q.remove("artworkPhysicalDetail");q.remove("artworkTrainedTextureInput");q.remove("artworkPhysicalGlobalComposition")
                            }else if(q.has("artworkIdentityGlobalComposition")&&listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE").any{message.contains(it)}){
                                // Preserve the local Character plans first.
                                NexusPhoneReview.save(checkNotNull(compositionFallback),JSONObject().put("request",checkNotNull(compositionKey)).put("route","local"))
                                removeOverview()
                            }else if(q.has("artworkFineReference")){
                                val reason=listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE","E_INCONCLUSIVE").firstOrNull{message.contains(it)}?:throw e
                                deferFineReference(fineWindow,reason);q.remove("artworkFineReference");q.remove("artworkIdentityReferencePlans");q.remove("artworkIdentityParent");q.remove("artworkIdentityGlobalComposition")
                            }else{
                                if(!q.has("artworkOverview")||!(message.contains("E_RESOURCE")||message.contains("E_BUDGET")||message.contains("E_PENDING")))throw e
                                removeOverview()
                            }
                        }}
                        if(q.has("artworkOverview")){contextWindows++;if(q.getJSONObject("artworkOverview").getString("schema") in setOf(NexusArtworkGlobalField.SCHEMA,NexusArtworkPhysicalReference.VIEW))wholeRequests++}
                        if(q.has("artworkPhysicalDetail"))physicalDetailRequests++
                        if(q.has("artworkStyleRankFrame"))styleWindows++
                        if(q.has("artworkIdentityReferencePlans"))identityRequests++
                        physicalGlobalProof()?.let{sidecar->
                            val retained=checkNotNull(NexusPhoneReview.load(sidecar)){"Missing retained physical and whole-parent conditioning proof"}
                            require(retained.getString("request")==p.digest(q))
                            NexusArtworkGlobalField.verifyPhysicalComposition(q,retained.getJSONObject("proof"))
                        }
                        compositionProof()?.let{sidecar->
                            val retained=checkNotNull(NexusPhoneReview.load(sidecar)){"Missing retained joint local/global conditioning proof"}
                            require(retained.getString("request")==p.digest(q))
                            NexusArtworkGlobalField.verifyIdentityComposition(q,retained.getJSONObject("proof"))
                            identityGlobalWindows=Math.addExact(identityGlobalWindows,1L)
                        }
                        ownerReferenceProof()?.let{sidecar->
                            val retained=checkNotNull(NexusPhoneReview.load(sidecar)){"Missing exact retained owner-reference flow proof"}
                            require(retained.getString("request")==p.digest(q))
                            val proof=retained.getJSONObject("proof");observeOwnerReference(proof)
                            if(q.has("artworkOwnerReferenceLayout"))ownerLayoutObserved=true
                            else{ownerReferenceWindows++;ownerChangedCodes=Math.addExact(ownerChangedCodes,proof.getLong("changedLatentCodes"));val regions=proof.getJSONObject("featureRegions")
                                ownerMatchedCells=Math.addExact(ownerMatchedCells,regions.getLong("changedTargetCells"));ownerProtectedCells=Math.addExact(ownerProtectedCells,regions.getLong("protectedIdentityCells"))}
                        }
                        return checkNotNull(result)
                    }
                    RandomAccessFile(windows,"rw").use{f->
                        val journal=NexusCanvasWindowJournal(f,tw*th*4,workId,signal::throwIfCanceled){index->
                            if(livePlan!=null){
                                require(index<livePlan.windows){"Canvas window allowance exhausted"}
                                if(index%32L==0L){
                                    NexusPhoneBudget.ready(c,signal)
                                    val copies=if(oneCopy)1L else 2L
                                    check(NexusPhoneBudget.spendable(dir)>=copies*livePlan.output){
                                        "E_STORAGE: low storage. Resume when space is available."
                                    }
                                }
                            }
                        }
                        val crops=NexusArtworkFraming.candidates(tw,th,width,height,artwork?.frameFit=="aspect-native/1")
                        val firstCrop=crops.first()
                        data class Foundation(val layer:Layer,val observed:JSONObject,val framing:JSONObject?)
                        fun materializeFoundation(raw:ByteArray,target:File,compare:JSONObject?=null):Foundation{
                            if(artwork?.frameFit!="aspect-native/1"){
                                target.writeBytes(raw);val layer=coverLayer(target,tw,th)
                                return Foundation(layer,observe(layer,compare),null)
                            }
                            require(raw.size.toLong()==tw.toLong()*th*4)
                            val trial=coverLayer(File(dir,"artwork-frame-trial.rgba"),firstCrop.width,firstCrop.height)
                            val layer=coverLayer(target,trial.w,trial.h)
                            var chosen=firstCrop;var chosenObservation:JSONObject?=null
                            val alternatives=JSONArray()
                            try{for(crop in if(artwork!=null)listOf(firstCrop)else crops){
                                signal.throwIfCanceled()
                                val original=crop.bytes(raw,tw,th);trial.file.writeBytes(original)
                                var measured=observe(trial,compare)
                                val alternative=JSONObject().put("crop",crop.wire())
                                val construction=nativeArtwork?.construction
                                val subjects=construction?.optJSONArray("characters")
                                if(artwork.subjectReconciliation&&subjects!=null&&subjects.length()>1&&construction.optJSONObject("scene")!=null){
                                    // This is a separate actual local proposal
                                    // from the immutable global layout. The
                                    // producer sees exact subject IDs and
                                    // measured appearance, never guesses a
                                    // region from order or colour.
                                    val compact=JSONObject().put("characters",JSONArray((0 until subjects.length()).map{i->
                                        val subject=subjects.getJSONObject(i)
                                        JSONObject().put("id",subject.getString("id")).also{j->subject.optJSONObject("appearance")?.let{j.put("appearance",it)}}
                                    })).put("scene",construction.getJSONObject("scene"))
                                    construction.optJSONObject("styleAuthority")?.let{compact.put("styleAuthority",it)}
                                    construction.optJSONObject("styleRules")?.let{compact.put("styleRules",it)}
                                    construction.optString("styleStudy").takeIf{it.isNotBlank()}?.let{compact.put("styleStudy",it)}
                                    // The bounded subject proposal must consume the very same
                                    // exact admitted K04 palette as the global render and review.
                                    val style=JSONArray((0 until rules.length()).map{rules.getJSONObject(it)}.filter{it.optString("profile")=="K04"})
                                    val q=request("artworkSubjectReconciliation").put("width",crop.width).put("height",crop.height)
                                        .put("rgba",wire(original)).put("artworkConstruction",compact).put("knowledge",style)
                                    val encoded=q.toString()
                                    if(encoded.toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){
                                        try{
                                            val result=JSONObject(native.request(encoded))
                                            require(result.getString("schema")=="asterion.artwork-subject-reconciliation/1"&&
                                                result.getString("revision")==pin.revision&&result.getString("artworkHead")==spec.getString("artworkHead")&&
                                                result.getInt("width")==crop.width&&result.getInt("height")==crop.height&&
                                                result.getString("sourceRasterSha256")==p.hex(digest(original))&&!result.getBoolean("canonicalIdentityEstablished"))
                                            val corrected=rgba(result.getString("rgba"));result.remove("rgba")
                                            require(corrected.size==original.size&&result.getString("candidateRasterSha256")==p.hex(digest(corrected)))
                                            if(!corrected.contentEquals(original)){
                                                trial.file.writeBytes(corrected)
                                                val observed=observe(trial,measured)
                                                if(artwork.improvesObservedIdentity(measured,observed,coherenceEnabled)){measured=observed;result.put("selection","observed-improvement")}
                                                else{trial.file.writeBytes(original);result.put("selection","original-composition-retained")}
                                            }else result.put("selection","unchanged")
                                            alternative.put("subjectReconciliation",result)
                                        }catch(cancel:android.os.OperationCanceledException){throw cancel}
                                        catch(e:Exception){
                                            signal.throwIfCanceled()
                                            // An optional appearance transfer
                                            // may be unavailable on this
                                            // admitted native working set.
                                            // A genuine integrity fault is not
                                            // converted into an aesthetic result.
                                            val message=e.message.orEmpty()
                                            if(!(message.contains("E_RESOURCE")||message.contains("E_BUDGET")||message.contains("E_UNAVAILABLE")))throw e
                                            trial.file.writeBytes(original)
                                            alternative.put("subjectReconciliation",JSONObject().put("selection","unavailable"))
                                        }
                                    }else alternative.put("subjectReconciliation",JSONObject().put("selection","transport-capacity"))
                                }
                                alternatives.put(alternative.put("observation",measured))
                                val previous=chosenObservation
                                if(previous==null||artwork.compare(NexusArtworkPlan.Phase.FOUNDATION,previous,measured,coherenceEnabled)){
                                    trial.file.copyTo(layer.file,overwrite=true)
                                    chosen=crop;chosenObservation=measured
                                }
                            }}finally{trial.file.delete()}
                            return Foundation(layer,checkNotNull(chosenObservation),JSONObject()
                                .put("schema","nexus.artwork-foundation-frame/1").put("nativeResolution",JSONArray(listOf(tw,th)))
                                .put("nativeRasterSha256",p.hex(digest(raw))).put("targetResolution",JSONArray(listOf(width,height)))
                                .put("crop",chosen.wire()).put("alternatives",alternatives))
                        }
                        fun latticeFoundation(seed:String,previous:JSONObject?):Foundation?{
                            if(artwork?.sharedFoundationLattice!=true||artwork.renderingProtocol!="coverage-native/2"||artwork.frameFit!="aspect-native/1")return null
                            val lattice=spec.optJSONObject("artworkLattice")?:return null
                            val latent=spec.getJSONArray("latent")
                            val g=NexusArtworkLattice.geometry(width,height,tw,th,latent.getInt(0),latent.getInt(1),lattice.getInt("latentChannels"))?:return null
                            val vm=Runtime.getRuntime();val available=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
                            val checkpoint=File(dir,"artwork-lattice-state.bin")
                            val checkpointBytes=g.count.toLong()*8L+4096L
                            if(g.workspace()>available/3||checkpointBytes+g.frameW.toLong()*g.frameH*8>NexusPhoneBudget.spendable(dir))return null
                            val steps=artwork.steps?:spec.getInt("artworkDefaultSteps")
                            require(steps in 1..spec.getInt("artworkMaximumSteps"))
                            val routeKey=activeArtworkRoute?.let{"/specialists/"+p.digest(JSONArray(it.sorted()).toString())}.orEmpty()
                            val relationKey=if(record.has("artworkRelationalContextProtocol")&&spec.optString("artworkRelationalContext")==NexusArtworkGlobalField.RELATIONAL_CONTEXT)"/relational-context/1" else ""
                            // One existing source-free lattice candidate receives exact
                            // K01/K03 subject placement in the visible output crop.
                            // Other Foundation candidates retain their original independent
                            // crop alternatives. No guessed identity or region is allowed.
                            val subjectCrop=if(relationKey.isNotEmpty()&&record.has("artworkFoundationSubjectContextProtocol")&&
                                spec.optString("artworkFoundationSubjectContext")==NexusArtworkGlobalField.FOUNDATION_SUBJECT_CONTEXT&&
                                nativeArtwork?.construction?.let{
                                    if(record.has("artworkHybridSubjectContextProtocol")&&spec.optString("artworkHybridSubjectContext")==NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)
                                        NexusArtworkIdentityReference.authoredSubjects(it).isNotEmpty()
                                    else NexusArtworkIdentityReference.subjects(it)?.isNotEmpty()
                                }==true)
                                NexusArtworkFraming.candidates(g.frameW,g.frameH,width,height,true).first() else null
                            val subjectScope=subjectCrop?.let{crop->JSONObject().put("schema",NexusArtworkGlobalField.FOUNDATION_SUBJECT_CONTEXT)
                                .put("frame",JSONArray(listOf(g.frameW,g.frameH))).put("target",JSONArray(listOf(width,height)))
                                .put("crop",JSONArray(listOf(crop.x,crop.y,crop.width,crop.height)))}
                            val scopeKey=subjectScope?.let{"/subject-field/"+p.digest(p.canonical(it))}.orEmpty()
                            val wholeField=record.optString("artworkFoundationGlobalVelocityProtocol")==NexusArtworkLattice.GLOBAL_BAND&&
                                lattice.optString("wholeFrameVelocity")==NexusArtworkLattice.GLOBAL_BAND
                            if(wholeField&&Math.addExact(g.workspace(),g.nativeCount.toLong()*8)>available/3)return null
                            var wholeCalls=0L
                            val globalKey=if(wholeField)"/"+NexusArtworkLattice.GLOBAL_BAND else ""
                            var scopedVelocityCalls=0L;var scopedPages=0L;var activeSubjectApertures=0L
                            val stateKey=p.digest("$workId/$seed/${spec.getString("artworkHead")}/${g.w}/${g.h}/${g.channels}/$steps$routeKey$relationKey$scopeKey$globalKey")
                            fun observation(tile:NexusArtworkLattice.Tile,state:FloatArray,kind:String,time:Float?=null,whole:Boolean=false):Pair<JSONObject,String>{
                                val wire=NexusArtworkLattice.wire(state)
                                val scope=JSONObject().put("schema","asterion.artwork-shared-heun/1").put("kind",kind)
                                    .put("shape",JSONArray(listOf(1,g.channels,g.th,g.tw))).put("state",wire)
                                time?.let{scope.put("time",it.toDouble())}
                                if(whole)scope.put("wholeFrameVelocity",NexusArtworkLattice.GLOBAL_BAND)
                                val q=request("layout").put("width",g.frameW).put("height",g.frameH)
                                    .put("x",tile.x*g.px).put("y",tile.y*g.py).put("seed",seed).put("instruction",scene.getString("text"))
                                    .put("knowledge",if(kind=="decode")regional else rules).put("artworkPhase","foundation").put("artworkCompositor","coverage-native/2")
                                    .put("artworkLattice",scope).put("artworkSteps",steps)
                                nativeArtwork?.construction?.takeIf{it.length()>0}?.let{q.put("artworkConstruction",it)}
                                if(kind=="velocity"){
                                    relationalContext(q);subjectScope?.let{
                                        q.put("artworkFoundationSubjectContext",it)
                                        if(record.has("artworkHybridSubjectContextProtocol")&&spec.optString("artworkHybridSubjectContext")==NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)
                                            q.put("artworkHybridSubjectContext",NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)
                                    }
                                }
                                if(kind=="decode"){styleFrame?.let{q.put("artworkStyleRankFrame",it)};if(latentDetailActive)q.put("artworkLatentDetail",LATENT_DETAIL);if(independentDetailActive)q.put("artworkIndependentDetailFlow",INDEPENDENT_DETAIL_FLOW)}
                                // The latent receptive frame may be padded for a portrait crop.
                                // Its exact dimensions are independently bound, not the final raster.
                                q.put("progressiveFrame",JSONObject().put("schema","asterion.progressive-frame/1")
                                    .put("window",JSONArray(listOf(tw,th))).put("revision",pin.revision).put("width",g.frameW).put("height",g.frameH))
                                require(q.toString().toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){"E_RESOURCE_EXHAUSTED: exact shared Artwork lattice wire"}
                                return q to p.digest(wire)
                            }
                            fun checked(answer:JSONObject,key:String,kind:String):JSONObject{
                                require(answer.getString("revision")==pin.revision&&answer.getString("artworkHead")==spec.getString("artworkHead"))
                                verifyRelationalContext(kind=="velocity"&&relationKey.isNotEmpty()&&(nativeArtwork?.construction?.length()?:0)>0,answer)
                                if(kind=="velocity"&&subjectScope!=null){
                                    val scope=answer.getJSONObject("artworkFoundationSubjectContext")
                                    val global=scope.getLong("globalPages");val local=scope.getLong("scopedPages");val skipped=scope.getLong("noExclusiveSupportPages");val active=scope.getLong("activeApertures")
                                    require(scope.getString("schema")==NexusArtworkGlobalField.FOUNDATION_SUBJECT_CONTEXT&&p.canonical(scope.getJSONObject("frameBinding"))==p.canonical(subjectScope)&&
                                        global>0&&local>=0&&skipped>=0&&active in 0L..local&&Math.addExact(global,local)==scope.getLong("actualFlowPages")&&
                                        Math.addExact(Math.addExact(global,local),skipped)==scope.getLong("sourcePages")&&scope.getLong("sourcePages")==NexusArtworkDirection.completeContextPages(answer)&&
                                        p.canonical(scope.getJSONArray("grid"))==p.canonical(spec.getJSONArray("latent"))&&p.sha.matches(scope.getString("weightsSha256"))&&scope.getBoolean("sourceFreeVelocity")&&
                                        scope.getBoolean("authoredScopeOnly")&&NexusArtworkGlobalField.scopedOwnershipObserved(scope,local)&&scope.getBoolean("globalRelationsRetained"))
                                    scopedVelocityCalls=Math.addExact(scopedVelocityCalls,1);scopedPages=Math.addExact(scopedPages,local);activeSubjectApertures=Math.addExact(activeSubjectApertures,active)
                                }else require(!answer.has("artworkFoundationSubjectContext"))
                                val receipt=answer.getJSONObject("artworkLattice")
                                require(receipt.getString("schema")=="asterion.artwork-shared-heun/1"&&receipt.getString("kind")==kind&&
                                    receipt.getString("inputWireSha256")==key&&receipt.getJSONArray("shape").toString()==JSONArray(listOf(1,g.channels,g.th,g.tw)).toString())
                                return receipt
                            }
                            progress("Constructing a shared global Artwork composition")
                            val initial=NexusArtworkLattice.read(checkpoint,stateKey,g,steps)
                                ?:NexusArtworkLattice.State(0,NexusArtworkLattice.noise(g,seed,signal::throwIfCanceled))
                            val final=NexusArtworkLattice.solve(g,steps,initial,signal::throwIfCanceled,{state->
                                NexusArtworkLattice.save(checkpoint,stateKey,state)
                                progress("Global composition · shared integration ${state.step}/$steps")
                            },overviewVelocity=if(wholeField){state,time->
                                val (q,hash)=observation(NexusArtworkLattice.Tile(0,0),state,"velocity",time,true)
                                val answer=JSONObject(native.request(q.toString()));requireSpecialistRoute(answer);verifyLiteralDirection(q,answer)
                                val receipt=checked(answer,hash,"velocity")
                                require(receipt.getDouble("time").toFloat()==time&&receipt.getString("wholeFrameVelocity")==NexusArtworkLattice.GLOBAL_BAND&&
                                    p.canonical(receipt.getJSONArray("wholeFrame"))==p.canonical(JSONArray(listOf(g.frameW,g.frameH))))
                                wholeCalls++
                                NexusArtworkLattice.parse(receipt.getString("velocity"),g.nativeCount)
                            }else null){tile,state,time->
                                val (q,hash)=observation(tile,state,"velocity",time)
                                val answer=JSONObject(native.request(q.toString()))
                                requireSpecialistRoute(answer);verifyLiteralDirection(q,answer)
                                val receipt=checked(answer,hash,"velocity")
                                require(receipt.getDouble("time").toFloat()==time&&!receipt.has("wholeFrameVelocity"))
                                NexusArtworkLattice.parse(receipt.getString("velocity"),g.nativeCount)
                            }
                            // Integrate the independent high-band field at the
                            // same immutable global state and time. The base
                            // lattice is already solved, and remains fixed as
                            // each exact native regional velocity condition.
                            val detailShape=independentDetailField?.optJSONArray("state")
                            val detailGeometry=if(independentDetailActive&&record.optString("artworkSharedIndependentDetailProtocol")==SHARED_INDEPENDENT_DETAIL&&
                                spec.optString("artworkSharedIndependentDetail")==SHARED_INDEPENDENT_DETAIL&&detailShape?.length()==4&&
                                detailShape.optInt(0)==1&&detailShape.optInt(2)==g.th&&detailShape.optInt(3)==g.tw&&
                                independentDetailField?.optInt("pixelCell")==g.px&&g.px==g.py)
                                runCatching{g.copy(channels=detailShape.getInt(1))}.getOrNull() else null
                            val detailCheckpoint=File(dir,"artwork-detail-lattice-state.bin")
                            val detailPlanFile=AtomicFile(File(dir,"artwork-detail-lattice-plan.signed"))
                            val detailKey=detailGeometry?.let{p.digest("$stateKey/$SHARED_INDEPENDENT_DETAIL/${NexusArtworkLattice.digest(final.values)}/${it.channels}")}
                            val priorDetail=if(detailKey!=null)NexusPhoneReview.load(detailPlanFile)?.takeIf{it.optString("key")==detailKey}?.also{
                                require(it.optString("schema")==SHARED_INDEPENDENT_DETAIL&&it.optString("mode") in setOf("shared","local"))
                            }else null
                            fun detailScope(dg:NexusArtworkLattice.Geometry,kind:String,values:FloatArray,time:Float?=null)=
                                JSONObject().put("schema",SHARED_INDEPENDENT_DETAIL).put("kind",kind)
                                    .put("shape",JSONArray(listOf(1,dg.channels,dg.th,dg.tw))).put("state",NexusArtworkLattice.wire(values))
                                    .also{row->time?.let{row.put("time",it.toDouble())}}
                            fun detailAdmitted(dg:NexusArtworkLattice.Geometry):Boolean{
                                val resident=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
                                val bytes=dg.count.toLong()*32+dg.nativeCount.toLong()*64+g.workspace()
                                val wire=dg.nativeCount.toLong()*8+g.nativeCount.toLong()*8+record.getJSONObject("artworkConstruction").toString().toByteArray(Charsets.UTF_8).size+131072L
                                return bytes<=resident/3&&wire<JNI_REQUEST_BYTES&&dg.count.toLong()*8+4096<=NexusPhoneBudget.spendable(dir)
                            }
                            var detailCalls=0L;var detailSemanticCells=0L
                            val sharedDetail=if(detailGeometry!=null&&detailKey!=null&&priorDetail?.optString("mode")!="local"){
                                val dg=detailGeometry
                                if(!detailAdmitted(dg)){
                                    if(priorDetail?.optString("mode")=="shared")error("E_RESOURCE_EXHAUSTED: retained shared detail lattice")
                                    null
                                }else try{
                                    val initialDetail=NexusArtworkLattice.read(detailCheckpoint,detailKey,dg,steps)
                                        ?:NexusArtworkLattice.State(0,NexusArtworkLattice.noise(dg,p.digest("$seed/$SHARED_INDEPENDENT_DETAIL"),signal::throwIfCanceled))
                                    NexusArtworkLattice.solve(dg,steps,initialDetail,signal::throwIfCanceled,{state->
                                        NexusArtworkLattice.save(detailCheckpoint,detailKey,state)
                                        progress("Fine appearance · shared integration ${state.step}/$steps")
                                    }){tile,state,time->
                                        val (q,baseHash)=observation(tile,g.slice(final.values,tile),"decode")
                                        q.remove("artworkLatentDetail");q.remove("artworkStyleRankFrame")
                                        val scope=detailScope(dg,"velocity",state,time)
                                        q.put("artworkSharedDetail",scope)
                                        if(independentDetailField?.has("semanticCondition")==true)subjectScope?.let{q.put("artworkDetailSemanticFrame",it)}
                                        val wire=q.toString()
                                        require(wire.toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){"E_RESOURCE_EXHAUSTED: shared detail state transport"}
                                        val answer=JSONObject(native.request(wire))
                                        val proof=answer.getJSONObject("artworkSharedDetail")
                                        require(answer.getString("revision")==pin.revision&&answer.getString("artworkHead")==spec.getString("artworkHead")&&
                                            proof.getString("schema")==SHARED_INDEPENDENT_DETAIL&&proof.getString("kind")=="velocity"&&
                                            proof.getDouble("time").toFloat()==time&&p.canonical(proof.getJSONArray("shape"))==p.canonical(scope.getJSONArray("shape"))&&
                                            proof.getString("inputWireSha256")==p.digest(scope.getString("state"))&&proof.getString("latentWireSha256")==baseHash&&
                                            p.canonical(proof.getJSONArray("globalCell"))==p.canonical(JSONArray(listOf(tile.x,tile.y))))
                                        detailCalls++
                                        if(independentDetailField?.has("semanticCondition")==true){
                                            val cells=proof.getLong("semanticContextCells");require(cells in 0L..dg.tw.toLong()*dg.th);detailSemanticCells=Math.addExact(detailSemanticCells,cells)
                                        }
                                        NexusArtworkLattice.parse(proof.getString("velocity"),dg.nativeCount)
                                    }
                                }catch(e:Exception){
                                    signal.throwIfCanceled()
                                    if(priorDetail?.optString("mode")=="shared"||listOf("E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE").none{e.message.orEmpty().contains(it)})throw e
                                    null
                                }
                            }else null
                            if(sharedDetail!=null){
                                val dg=checkNotNull(detailGeometry)
                                for(tile in g.tiles){
                                    signal.throwIfCanceled()
                                    val (q,_)=observation(tile,g.slice(final.values,tile),"decode")
                                    q.put("artworkSharedDetail",detailScope(dg,"decode",dg.slice(sharedDetail.values,tile)))
                                    require(q.toString().toByteArray(Charsets.UTF_8).size.toLong()<=JNI_REQUEST_BYTES){"E_RESOURCE_EXHAUSTED: actual shared detail decode transport"}
                                }
                            }
                            if(detailKey!=null&&priorDetail==null)NexusPhoneReview.save(detailPlanFile,JSONObject().put("schema",SHARED_INDEPENDENT_DETAIL)
                                .put("key",detailKey).put("mode",if(sharedDetail!=null)"shared" else "local"))
                            if(priorDetail?.optString("mode")=="shared")require(sharedDetail!=null)
                            styleWindows=0
                            val pixels=NexusArtworkLattice.decode(g,final.values,signal::throwIfCanceled){tile,state->
                                val (q,hash)=observation(tile,state,"decode")
                                if(sharedDetail!=null){val dg=checkNotNull(detailGeometry);q.put("artworkSharedDetail",detailScope(dg,"decode",dg.slice(sharedDetail.values,tile)))}
                                val pixels=journal.next(q.toString()){wire->
                                    val answer=JSONObject(native.request(wire));checked(answer,hash,"decode");observeLatentDetail(q,answer);observeIndependentDetail(q,answer)
                                    require(answer.getInt("width")==tw&&answer.getInt("height")==th&&answer.getInt("artworkSteps")==0)
                                    q.optJSONObject("artworkStyleRankFrame")?.let{NexusArtworkStyleRank.verify(it,answer.getJSONObject("artworkStyleTransport"))}
                                    rgba(answer.getString("rgba"))
                                }
                                if(q.has("artworkStyleRankFrame"))styleWindows++
                                pixels
                            }
                            val target=File(dir,"artwork-lattice-foundation.rgba")
                            val trial=File(dir,"artwork-frame-trial.rgba")
                            val alternatives=JSONArray();var selected:NexusArtworkFraming.Crop?=null;var observed:JSONObject?=null
                            try{for(crop in listOf(subjectCrop?:NexusArtworkFraming.candidates(g.frameW,g.frameH,width,height,true).first())){
                                signal.throwIfCanceled()
                                trial.writeBytes(crop.bytes(pixels,g.frameW,g.frameH));val candidate=coverLayer(trial,crop.width,crop.height)
                                val measured=observe(candidate,previous)
                                alternatives.put(JSONObject().put("crop",crop.wire()).put("observation",measured))
                                if(observed==null||artwork.compare(NexusArtworkPlan.Phase.FOUNDATION,checkNotNull(observed),measured,coherenceEnabled)){
                                    trial.copyTo(target,overwrite=true);selected=crop;observed=measured
                                }
                            }}finally{trial.delete()}
                            val crop=checkNotNull(selected)
                            return Foundation(coverLayer(target,crop.width,crop.height),checkNotNull(observed),JSONObject()
                                .put("schema","nexus.artwork-foundation-frame/1").put("nativeResolution",JSONArray(listOf(g.frameW,g.frameH)))
                                .put("nativeRasterSha256",p.hex(digest(pixels))).put("targetResolution",JSONArray(listOf(width,height)))
                                .put("crop",crop.wire()).put("alternatives",alternatives).put("sharedLattice",JSONObject()
                                    .put("schema","nexus.artwork-shared-heun/1").put("globalLatent",JSONArray(listOf(1,g.channels,g.h,g.w)))
                                    .put("nativeLatent",JSONArray(listOf(1,g.channels,g.th,g.tw))).put("completedSteps",final.step)
                                    .put("fieldWindows",g.tiles.size).put("decodedWindows",g.tiles.size)
                                    .put("sameStateAndTime",true).put("latentSha256",NexusArtworkLattice.digest(final.values))
                                    .also{row->styleUse()?.let{row.put("globalStyleRank",it)}
                                        latentDetailUse()?.let{row.put("acquiredLatentDetail",it)}
                                        independentDetailUse()?.let{row.put("acquiredIndependentDetail",it)}
                                        if(sharedDetail!=null)row.put("sharedIndependentDetail",JSONObject().put("schema",SHARED_INDEPENDENT_DETAIL)
                                            .put("stateSha256",NexusArtworkLattice.digest(sharedDetail.values)).put("baseLatentSha256",NexusArtworkLattice.digest(final.values))
                                            .put("globalShape",JSONArray(checkNotNull(detailGeometry).let{listOf(1,it.channels,it.h,it.w)}))
                                            .put("completedSteps",sharedDetail.step).put("actualVelocityCallsThisRun",detailCalls).put("decodedWindows",g.tiles.size).put("semanticContextCellObservationsThisRun",detailSemanticCells)
                                            .put("sameStateAndTime",true).put("sourceRasterInput",false).put("artisticAcceptance","unreviewed"))
                                        if(wholeField)row.put("globalVelocity",JSONObject().put("schema",NexusArtworkLattice.GLOBAL_BAND).put("actualNativeWholeFrameCallsThisRun",wholeCalls)
                                            .put("completedStepCount",final.step).put("exactAreaStateRestriction",true).put("sameHeunTime",true).put("localWithinMacroBlockDifferencesRetained",true).put("artisticAcceptance","unreviewed"))
                                        subjectScope?.let{scope->row.put("authoredSubjectScope",p.copy(scope).put("actualVelocityCallsThisRun",scopedVelocityCalls)
                                            .put("scopedPageObservationsThisRun",scopedPages).put("activeApertureObservationsThisRun",activeSubjectApertures)
                                            .put("resumableStateKey",stateKey).put("fixedVisibleCrop",true).put("artisticAcceptance","unreviewed"))}}))
                        }
                        fun analyticFoundation(seed:String,previous:JSONObject?):Foundation?{
                            if(artwork?.analyticFoundation!=true||artwork.renderingProtocol!="coverage-native/2"||
                                !spec.optBoolean("artworkAnalyticFoundation"))return null
                            val sidecar=AtomicFile(File(dir,"artwork-analytic-foundation.signed"))
                            val q=request("layout").put("width",width).put("height",height).put("x",0).put("y",0).put("seed",seed)
                                .put("instruction",scene.getString("text")).put("knowledge",rules).put("artworkPhase","foundation")
                                .put("artworkCompositor","coverage-native/2").put("artworkAnalyticFoundation",true)
                            nativeArtwork?.construction?.takeIf{it.length()>0}?.let{q.put("artworkConstruction",it)}
                            approved?.let{q.put("progressiveFrame",it.wire())}
                            val key=p.digest(q)
                            fun verified(answer:JSONObject):Pair<ByteArray,JSONObject>{
                                require(answer.getString("revision")==pin.revision&&answer.getString("artworkHead")==spec.getString("artworkHead")&&
                                    answer.getInt("width")==tw&&answer.getInt("height")==th&&answer.getInt("artworkSteps")==0)
                                val proof=answer.getJSONObject("artworkAnalyticFoundation")
                                val raw=rgba(answer.getString("rgba"))
                                require(proof.getString("schema")=="asterion.artwork-acquired-analytic-foundation/1"&&proof.getString("producerRevision")==pin.revision&&
                                    proof.getString("operation")=="produce/drawing/"+spec.getString("artworkHead")&&proof.getString("rgbaSha256")==p.hex(digest(raw))&&
                                    raw.size==tw*th*4&&p.sha.matches(proof.getString("pngSha256"))&&p.sha.matches(proof.getString("constructionSha256")))
                                return raw to proof
                            }
                            if(NexusPhoneBudget.spendable(dir)<tw.toLong()*th*12+(2L shl 20))return null
                            progress("Constructing the acquired analytic drawing and structural foundation")
                            val retained=NexusPhoneReview.load(sidecar)
                            val answer=if(retained?.optString("request")==key&&retained.optString("schema")=="nexus.artwork-analytic-foundation/1"){
                                retained.getJSONObject("response").also{verified(it)}
                            }else{
                                val actual=JSONObject(native.request(q.toString()));verified(actual)
                                NexusPhoneReview.save(sidecar,JSONObject().put("schema","nexus.artwork-analytic-foundation/1").put("request",key).put("response",actual))
                                actual
                            }
                            val (raw,proof)=verified(answer)
                            val selected=materializeFoundation(raw,File(dir,"artwork-analytic-foundation.rgba"),previous)
                            val frame=selected.framing?:JSONObject().put("schema","nexus.artwork-foundation-frame/1")
                                .put("nativeResolution",JSONArray(listOf(tw,th))).put("nativeRasterSha256",p.hex(digest(raw)))
                            val summary=p.copy(proof)
                            val actualConstruction=summary.optJSONObject("nativeConstruction")
                            val available=9L*1024*1024-record.toString().length.toLong()*4-131072
                            if(actualConstruction==null||actualConstruction.toString().length.toLong()*4>available/4){
                                summary.remove("nativeConstruction");summary.put("structuredStateRetained",false)
                            }else summary.put("structuredStateRetained",true)
                            frame.put("analyticConstruction",summary)
                            return Foundation(selected.layer,selected.observed,frame)
                        }
                        fun physicalFoundation(seed:String,parent:Layer,previous:JSONObject):Foundation?{
                            if(!record.has("artworkPhysicalFoundationProtocol"))return null
                            val source=checkNotNull(nativeArtwork).physicalReference?:return null
                            val view=physicalReference(rasterDigest(parent,signal))?.whole?:return null
                            val sidecar=AtomicFile(File(dir,"artwork-physical-foundation.signed"))
                            val q=request("layout").put("width",width).put("height",height).put("x",0).put("y",0).put("seed",seed)
                                .put("instruction",scene.getString("text")).put("knowledge",rules).put("artworkPhase","foundation")
                                .put("artworkCompositor","coverage-native/2").put("artworkPhysicalFoundation",view)
                                .put("artworkConstruction",checkNotNull(nativeArtwork).construction)
                            relationalContext(q)
                            artwork?.steps?.let{q.put("artworkSteps",it)}
                            approved?.let{q.put("progressiveFrame",it.wire())}
                            val crop=NexusArtworkFraming.candidates(tw,th,width,height,true).first()
                            fun verified(answer:JSONObject):Pair<ByteArray,JSONObject>{
                                verifyLiteralDirection(q,answer)
                                verifyRelationalContext(q.has("artworkRelationalContext"),answer)
                                val proof=answer.getJSONObject("artworkPhysicalFoundation")
                                require(answer.getString("revision")==pin.revision&&answer.getString("artworkHead")==spec.getString("artworkHead")&&
                                    answer.getInt("width")==tw&&answer.getInt("height")==th&&answer.getString("artworkPhase")=="foundation"&&answer.getString("artworkCompositor")=="coverage-native/2"&&
                                    answer.getInt("artworkSteps")>0&&(artwork?.steps==null||answer.getInt("artworkSteps")==artwork?.steps)&&
                                    proof.getString("schema")==NexusArtworkPhysicalReference.FOUNDATION&&p.same(proof.getJSONObject("source"),source.getJSONObject("authority"))&&
                                    proof.getString("physicalReceiptSha256")==view.getString("physicalReceiptSha256")&&proof.getString("projectionSha256")==view.getString("projectionSha256")&&
                                    proof.getJSONArray("canvas").toString()==JSONArray(listOf(width,height)).toString()&&proof.getJSONArray("nativeResolution").toString()==JSONArray(listOf(tw,th)).toString()&&
                                    proof.getJSONArray("nativeCrop").toString()==JSONArray(listOf(crop.x,crop.y,crop.width,crop.height)).toString()&&
                                    p.sha.matches(proof.getString("sourceLatentSha256"))&&proof.getBoolean("sourceEncoderExecuted")&&proof.getBoolean("sourceConditionedFlowExecuted")&&
                                    proof.getBoolean("nativeDecoderExecuted")&&!proof.getBoolean("rawSourcePixelsPasted")&&proof.getString("artisticAcceptance")=="unreviewed")
                                val raw=rgba(answer.getString("rgba"));require(raw.size.toLong()==tw.toLong()*th*4)
                                return raw to proof
                            }
                            val encoded=q.toString()
                            if(encoded.toByteArray(Charsets.UTF_8).size.toLong()>JNI_REQUEST_BYTES||NexusPhoneBudget.spendable(dir)<tw.toLong()*th*12+(2L shl 20))return null
                            val key=p.digest(q)
                            val retained=NexusPhoneReview.load(sidecar)
                            val answer=if(retained?.optString("request")==key&&retained.optString("schema")==NexusArtworkPhysicalReference.FOUNDATION){
                                retained.getJSONObject("response").also{verified(it)}
                            }else{
                                progress("Constructing the authored camera and physical scene through the acquired image flow")
                                val actual=JSONObject(native.request(encoded));verified(actual)
                                NexusPhoneReview.save(sidecar,JSONObject().put("schema",NexusArtworkPhysicalReference.FOUNDATION).put("request",key).put("response",actual))
                                actual
                            }
                            requireSpecialistRoute(answer)
                            val(raw,proof)=verified(answer)
                            val target=coverLayer(File(dir,"artwork-physical-foundation.rgba"),crop.width,crop.height)
                            target.file.writeBytes(crop.bytes(raw,tw,th))
                            // Do not run generic alternative framing here: the
                            // camera's exact global image-plane fit is evidence.
                            return Foundation(target,observe(target,previous),JSONObject().put("schema","nexus.artwork-foundation-frame/1")
                                .put("nativeResolution",JSONArray(listOf(tw,th))).put("targetResolution",JSONArray(listOf(width,height)))
                                .put("nativeRasterSha256",p.hex(digest(raw))).put("crop",crop.wire()).put("physicalCameraConstruction",proof))
                        }
                        beginSpecialistCandidate(0,0,layoutSeed)
                        val foundation=if(source==null){
                            progress("1/5 · Foundation")
                            val foundationRoute=AtomicFile(File(dir,"artwork-continuous-foundation.signed"))
                            val savedRoute=NexusPhoneReview.load(foundationRoute)
                            savedRoute?.let{require(it.getString("work")==workId&&it.getString("seed")==layoutSeed)}
                            fun pinFoundation(route:String){if(artwork!=null&&savedRoute==null)NexusPhoneReview.save(foundationRoute,
                                JSONObject().put("schema","nexus.artwork-continuous-foundation/1").put("work",workId).put("seed",layoutSeed).put("route",route))}
                            val retainedRoute=savedRoute?.optString("route")
                            val latticeStarted=File(dir,"artwork-lattice-state.bin").exists()||File(dir,"artwork-lattice-state.bin.bak").exists()
                            val initial=if(artwork!=null&&!ownerReferenceLayout&&!record.has("artworkPhysicalFoundationProtocol")&&retainedRoute!="ordinary"){
                                if(retainedRoute=="lattice"||latticeStarted){
                                    checkNotNull(latticeFoundation(layoutSeed,null)){"E_RESOURCE_EXHAUSTED: the retained foundation lattice is pending"}.also{pinFoundation("lattice")}
                                }else if(retainedRoute=="analytic"){
                                    checkNotNull(analyticFoundation(layoutSeed,null)){"E_RESOURCE_EXHAUSTED: the retained analytic foundation is pending"}
                                }else{
                                    val lattice=latticeFoundation(layoutSeed,null)
                                    if(lattice!=null){pinFoundation("lattice");lattice}
                                    else analyticFoundation(layoutSeed,null)?.also{pinFoundation("analytic")}
                                }
                            }else null
                            initial?:run{pinFoundation("ordinary");materializeFoundation(generate(journal,"layout",width,height,0,0,null),base)}
                        }else{
                            val layer=coverLayer(base,width,height)
                            if(lossless)straightOriginal(c,source,layer,checkNotNull(retainedEdit).sha,signal)
                            else original(source,layer,signal,route!=null)
                            Foundation(layer,observe(layer),null)
                        }
                        var layer=foundation.layer
                        var observation=foundation.observed
                        var selectedFrame=foundation.framing
                        val foundationStyle=if(source==null&&artwork?.sharedFoundationLattice==true)globalStyleRule?.let{
                            NexusArtworkStyleRank.scan(layer.file,layer.w,layer.h,signal::throwIfCanceled)
                        }else null
                        styleFrame=globalStyleRule?.let{foundationStyle?.observation?.frame(it)}
                        retainedSpecialistWinner=if(source==null&&currentSpecialistCandidate?.requested!=null)
                            finishSpecialistCandidate(layoutSeed,foundationStyle?.rasterSha256?:rasterDigest(layer,signal)) else null
                        val solutions=JSONArray().put(JSONObject().put("seed",layoutSeed).put("observation",observation)
                            .also{row->selectedFrame?.let{row.put("framing",it)}
                                retainedSpecialistWinner?.let{row.put("specialistMaterialization",it.receipt())};latentDetailUse()?.let{row.put("acquiredLatentDetail",it)}})
                        if(artwork==null)record.put("options",solutions)
                        if(artwork!=null&&source==null&&!ownerReferenceLayout&&record.has("artworkPhysicalFoundationProtocol")){
                            physicalFoundation(layoutSeed,layer,observation)?.let{physical->layer=physical.layer;observation=physical.observed;selectedFrame=physical.framing
                                retainedSpecialistWinner=finishSpecialistCandidate(layoutSeed,rasterDigest(layer,signal))
                                solutions.getJSONObject(0).put("observation",observation).put("framing",selectedFrame).also{proof->
                                    proof.remove("specialistMaterialization");retainedSpecialistWinner?.let{proof.put("specialistMaterialization",it.receipt())}
                                }}
                        }
                        if(route==null&&source==null&&artwork==null&&observation.getJSONObject("errors").length()>0){
                            val alternateFile=File(dir,"alternative.rgba")
                            var winner=layoutSeed
                            var analyticAttempted=false
                            for(attempt in 1 until (artwork?.candidates?:3)){
                                val errors=observation.getJSONObject("errors")
                                if(artwork==null&&errors.keys().asSequence().none{errors.getDouble(it)>0.025})break
                                signal.throwIfCanceled()
                                layoutSeed=p.digest(record.getString("seed")+"/layout/"+attempt)
                                beginSpecialistCandidate(0,attempt,layoutSeed)
                                progress("Comparing materialized layout "+(attempt+1))
                                val physical=if(attempt==(artwork?.candidates?:3)-1&&record.has("artworkPhysicalFoundationProtocol"))try{physicalFoundation(layoutSeed,layer,observation)}catch(e:Exception){
                                    signal.throwIfCanceled();val message=e.message.orEmpty()
                                    if(!(message.contains("E_RESOURCE")||message.contains("E_BUDGET")||message.contains("E_PENDING")||message.contains("E_UNAVAILABLE")||message.contains("E_INCONCLUSIVE")))throw e
                                    record.put("artworkPhysicalFoundationStatus","temporarily-unavailable");null
                                }else null
                                val shared=if(physical==null&&attempt==1&&artwork?.sharedFoundationLattice==true)try{latticeFoundation(layoutSeed,observation)}catch(e:Exception){
                                    signal.throwIfCanceled()
                                    val message=e.message.orEmpty()
                                    if(!(message.contains("E_RESOURCE")||message.contains("E_BUDGET")||message.contains("E_PENDING")||message.contains("E_UNAVAILABLE")))throw e
                                    // A selected shared detail composition has already
                                    // committed its decode request identity. Do not replay
                                    // it as a different local candidate after partial output.
                                    val detailPlan=NexusPhoneReview.load(AtomicFile(File(dir,"artwork-detail-lattice-plan.signed")))
                                    if(detailPlan?.optString("schema")==SHARED_INDEPENDENT_DETAIL&&detailPlan.optString("mode")=="shared")throw e
                                    record.put("artworkLatticeStatus","temporarily-unavailable");null
                                }else null
                                if(shared==null&&physical==null)beginSpecialistCandidate(0,attempt,layoutSeed)
                                val analytic=if(physical==null&&shared==null&&!analyticAttempted&&artwork?.analyticFoundation==true){
                                    analyticAttempted=true
                                    try{analyticFoundation(layoutSeed,observation)}catch(e:Exception){
                                        signal.throwIfCanceled()
                                        val message=e.message.orEmpty()
                                        if(!(message.contains("E_RESOURCE")||message.contains("E_BUDGET")||message.contains("E_PENDING")||message.contains("E_UNAVAILABLE")))throw e
                                        record.put("artworkAnalyticStatus","not-realized");null
                                    }
                                }else null
                                val proposal=physical?:shared?:analytic?:materializeFoundation(generate(journal,"layout",width,height,0,0,null),alternateFile,observation)
                                val measured=proposal.observed
                                val specialist=if(currentSpecialistCandidate?.requested!=null)
                                    finishSpecialistCandidate(layoutSeed,rasterDigest(proposal.layer,signal),analytic==null) else null
                                val change=NexusSceneGoals.changes(observation,measured,coherenceEnabled)
                                val evidence=JSONObject().put("seed",layoutSeed).put("against",winner)
                                    .put("observation",measured).put("change",change).also{row->proposal.framing?.let{framing->
                                        val copy=p.copy(framing);copy.optJSONObject("analyticConstruction")?.remove("nativeConstruction")
                                        row.put("framing",copy)
                                    };latentDetailUse()?.takeIf{physical==null&&analytic==null}?.let{row.put("acquiredLatentDetail",it)};independentDetailUse()?.takeIf{physical==null&&analytic==null}?.let{row.put("acquiredIndependentDetail",it)}}
                                val choose=if(artwork==null)change.getBoolean("prefer")else {
                                    val phase=NexusArtworkPlan.Phase.FOUNDATION
                                    val better=artwork.compare(phase,observation,measured,coherenceEnabled)
                                    if(better||!artwork.sharedFoundationLattice||artwork.compare(phase,measured,observation,coherenceEnabled)||
                                        change.getJSONArray("losses").length()>0||artwork.defects(measured).isNotEmpty()||
                                        minOf(layer.w,layer.h,proposal.layer.w,proposal.layer.h)<16)better
                                    else{
                                        val previousAudit=auditArtwork(layer,true);val candidateAudit=auditArtwork(proposal.layer,true)
                                        evidence.put("fullRaster",candidateAudit)
                                        val preference=NexusArtworkPreference.prefer(artwork.preference,observation,previousAudit,measured,candidateAudit)
                                        // Only an otherwise tied construction can benefit from
                                        // greater *actual learned* spatial capacity. Resolution
                                        // alone is not an artistic verdict, and any observed
                                        // clipping regression prevents this technical tie-break.
                                        val wider=shared!=null&&candidateAudit.getLong("pixels")>previousAudit.getLong("pixels")&&
                                            candidateAudit.getLong("visible")>0L&&candidateAudit.getLong("observedEdges")>0L&&
                                            candidateAudit.getDouble("clippedVisibleFraction")<=previousAudit.getDouble("clippedVisibleFraction")+1.0/255
                                        evidence.put("foundationTieBreak",if(preference)"held-out-owner-preference" else if(wider)"actual-spatial-capacity" else "no-observed-gain")
                                        preference||wider
                                    }
                                }
                                specialist?.let{evidence.put("specialistMaterialization",it.receipt())}
                                solutions.put(evidence)
                                if(choose){
                                    retainedSpecialistWinner=specialist
                                    if(physical!=null||shared!=null||analytic!=null){layer=proposal.layer}
                                    else{proposal.layer.file.copyTo(base,overwrite=true);layer=coverLayer(base,proposal.layer.w,proposal.layer.h)}
                                    winner=layoutSeed;observation=measured;selectedFrame=proposal.framing
                                }
                            }
                            layoutSeed=winner
                            alternateFile.delete()
                        }
                        activeArtworkRoute=artwork?.activeSpecialists?:retainedSpecialistWinner?.active?:specialistPlan(0)?.active(0)
                        currentSpecialistCandidate=null
                        selectedFrame?.let{record.put("artworkFoundationFrame",it)}
                        record.put("selectedSeed",layoutSeed)
                        val artworkPhases=JSONArray()
                        if(artwork!=null)artworkPhases.put(JSONObject().put("phase","foundation")
                            .put("construction",solutions.getJSONObject(0)).put("rasterSha256",rasterDigest(layer,signal)))
                        if(artwork!=null)procedurePhase("foundation",layer,artworkPhases.getJSONObject(0).getString("rasterSha256"))
                        if(route==null)anchor=JSONObject().put("parts",observation.getJSONArray("parts"))
                            .put("links",scene.getJSONArray("links")).put("scales",observation.getJSONArray("scales"))
                        val levels=JSONArray()
                        val sizes=mutableListOf(width to height)
                        if(source==null){
                            var w=width;var h=height
                            while(w>tw*2||h>th*2){
                                w=(w+1)/2;h=(h+1)/2
                                sizes.add(w to h)
                            }
                        }
                        for((level,size) in sizes.reversed().withIndex()){
                            val next=coverLayer(File(dir,"level-${level%2}.rgba"),size.first,size.second)
                            val changes=refine(layer,next,tw,th,journal,rect,signal,progress,artwork?.renderingProtocol=="coverage-native/2"){x,y,data,view->
                                generate(journal,"refine",next.w,next.h,x,y,data,view)
                            }
                            if(rect!=null)require(changes>0){"No decoded changes inside this selection"}
                            val measured=observe(next)
                            val delta=NexusSceneGoals.changes(observation,measured,coherenceEnabled)
                            val levelRecord=JSONObject().put("width",next.w).put("height",next.h)
                                .put("windowsThrough",journal.index).put("changes",delta)
                            // One selective repair pass. Revert only damaged supports
                            // to their parent projection and feather inside each box.
                            if(route==null&&rect==null&&delta.getJSONArray("losses").length()>0){
                                val repaired=coverLayer(File(dir,"repair.rgba"),next.w,next.h)
                                if(coherenceEnabled){
                                    try{
                                        coherentRepair(layer,next,repaired,observation,delta,signal)?.let{blend->
                                            val trial=observe(repaired)
                                            val diff=NexusArtworkCoherence.repairDecision(observation,measured,trial,NexusSceneGoals.changes(measured,trial,true))
                                            levelRecord.put("repairBlend",blend).put("repair",diff)
                                            if(diff.getBoolean("prefer"))repaired.file.copyTo(next.file,overwrite=true)
                                        }
                                    }finally{repaired.file.delete()}
                                }else if(repair(layer,next,repaired,observation,delta,signal)){
                                    val trial=observe(repaired)
                                    val diff=NexusSceneGoals.changes(measured,trial)
                                    levelRecord.put("repair",diff)
                                    if(diff.getBoolean("prefer"))repaired.file.copyTo(next.file,overwrite=true)
                                    repaired.file.delete()
                                }
                            }
                            var levelObservation=if(levelRecord.optJSONObject("repair")?.optBoolean("prefer")==true)observe(next)else measured
                            if(coherenceEnabled){
                                val losses=NexusArtworkCoherence.hardLosses(NexusSceneGoals.changes(observation,levelObservation,true))
                                if(losses.isNotEmpty()){
                                    preservePrecedingLevel(layer,next,File(dir,"repair.rgba"),signal)
                                    levelObservation=observe(next)
                                    levelRecord.put("retainedPrecedingLevel",JSONObject().put("schema",NexusArtworkCoherence.SCHEMA)
                                        .put("unresolvedAttemptLosses",JSONArray(losses)).put("rasterSha256",rasterDigest(next,signal))
                                        .put("actualObservedProjection",levelObservation).put("remainingObservedLosses",NexusSceneGoals.changes(observation,levelObservation,true).getJSONArray("losses"))
                                        .put("additionalCreation",false))
                                }
                            }
                            observation=levelObservation
                            levels.put(levelRecord)
                            layer=next
                        }
                        if(artwork!=null){
                            // Both the raw foundation and subsequent candidate windows are bound to
                            // exact native requests. Every phase starts from the same previous winner.
                            var acquiredIdentityEvidence:JSONArray?=null
                            var retainedIdentityFeedback:JSONArray?=null
                            var physicalAppearanceSource:JSONObject?=null
                            var retainedPhysicalFeedback:JSONObject?=null
                            var retainedPhaseRaster:JSONObject?=null
                            for(phase in NexusArtworkPlan.Phase.entries.drop(1)){
                                currentPhase=phase
                                val parent=layer
                                val parentSeed=layoutSeed
                                val styleScan=globalStyleRule?.let{NexusArtworkStyleRank.scan(parent.file,parent.w,parent.h,signal::throwIfCanceled)}
                                val parentSha=styleScan?.rasterSha256?:rasterDigest(parent,signal)
                                styleFrame=globalStyleRule?.let{styleScan?.observation?.frame(it)}
                                val parentObservation=observation
                                val detailRanking=record.has("artworkRegionalFineProtocol")&&phase in setOf(NexusArtworkPlan.Phase.FINE_CONSTRUCTION,NexusArtworkPlan.Phase.FINAL_COHERENCE)
                                val parentRasterAudit=if(originalParentAdmission||detailRanking){
                                    retainedPhaseRaster?.takeIf{it.getString("rgbaSha256")==parentSha&&(!detailRanking||it.has("textureEvidence"))}?:auditArtwork(parent,true,forceTexture=detailRanking)
                                }else null
                                val materialPhysical=if(phase==NexusArtworkPlan.Phase.MATERIAL_LIGHT&&record.has("artworkPhysicalFeedbackProtocol"))physicalReference(parentSha)else null
                                if(materialPhysical?.whole!=null)physicalAppearanceSource=materialPhysical.whole
                                val hasPhysicalFine=phase==NexusArtworkPlan.Phase.FINE_CONSTRUCTION&&record.has("artworkPhysicalDetailProtocol")&&artwork.renderingProtocol=="coverage-native/2"
                                val fineAttempt=if(phase==NexusArtworkPlan.Phase.FINE_CONSTRUCTION&&record.has("artworkFineReferenceProtocol")){
                                    0
                                }else -1
                                val selectedReferencePlans=if(phase==NexusArtworkPlan.Phase.IDENTITY_GEOMETRY)referencePlans(parent,parentSha)else null
                                val finePlans=if(fineAttempt>=0)referencePlans(parent,parentSha)else null
                                val independentSupport=if(phase in setOf(NexusArtworkPlan.Phase.FINE_CONSTRUCTION,NexusArtworkPlan.Phase.FINAL_COHERENCE))
                                    localize(parent,parentSha) else null
                                if(selectedReferencePlans!=null){acquiredIdentityEvidence=selectedReferencePlans;retainedIdentityFeedback=referenceAssessment(parent,parentSha,acquiredIdentityEvidence)}
                                val trial=coverLayer(File(dir,"artwork-candidate.rgba"),width,height)
                                val winner=coverLayer(File(dir,"artwork-phase-${phase.ordinal}.rgba"),width,height)
                                val candidates=JSONArray()
                                var best:JSONObject?=null
                                var bestAudit:JSONObject?=null
                                var bestSeed=""
                                var bestSpecialist:NexusArtworkSpecialistCandidates.Winner?=null
                                var bestReferenceFeedback:JSONArray?=null
                                var bestPhysicalFeedback:JSONObject?=null
                                var parentPhysicalMeasured=false
                                var bestSharedFine=false
                                run phaseConstruction@{ val attempt=0
                                    signal.throwIfCanceled()
                                    // Candidate zero always preserves the normal unscoped path.
                                    tentativeSupport=independentSupport;tentativeWindows=0
                                    layoutSeed=p.digest(record.getString("seed")+"/"+phase.wire+"/"+parentSha)
                                    beginSpecialistCandidate(phase.ordinal,attempt,layoutSeed)
                                    progress("${phase.ordinal+1}/5 · ${phase.label}")
                                    contextWindows=0;styleWindows=0;resetStyleDetail();identityGlobalWindows=0;identityWindows=0;identityRequests=0;identityCells=0;identityCodes=0;identityLocalCells=0;identityLocalCodes=0;identityOverlapCells=0
                                    wholeKey=null;wholeLatent=null;wholeObserved=0;wholeReused=0;wholeRequests=0;wholeRegistration=null;wholeLightRegistration=null;wholeStyleRegistration=null
                                    val detailAttempt=phase==NexusArtworkPlan.Phase.FINE_CONSTRUCTION&&attempt==fineAttempt&&finePlans!=null
                                    identityPlans=if(detailAttempt)finePlans?.let{rows->JSONArray((0 until rows.length()).map(rows::getJSONObject)
                                        .filter(NexusArtworkIdentityReference::hasLocalDirection)).takeIf{it.length()>0}}
                                    else selectedReferencePlans?.let{rows->JSONArray((0 until rows.length()).map(rows::getJSONObject)
                                        .filter(NexusArtworkIdentityReference::hasDirection)).takeIf{it.length()>0}}
                                    identityParent=if(identityPlans!=null)parentSha else null;beginFineReference(detailAttempt&&identityPlans!=null)
                                    val jointFine=hasPhysicalFine&&detailAttempt&&identityPlans!=null&&record.has("artworkJointFineProtocol")
                                    val physicalFine=if(hasPhysicalFine)nativeArtwork?.physicalReference else null
                                    physicalDetailPartitioned=jointFine
                                    val packing=trainedTexturePhase(spec.optInt("artworkPackedBasePhase",1))
                                    physicalPackedPhase=if(physicalFine!=null&&artwork.physicalPackedResidual&&packing in 2..minOf(tw,th)&&
                                        NexusArtworkPackedGrid.origins(width,tw,packing).aligned&&NexusArtworkPackedGrid.origins(height,th,packing).aligned)packing else 1
                                    val independentPacking=if(independentDetailActive){
                                        val f=checkNotNull(independentDetailField).getInt("pixelCell")
                                        val aligned=NexusArtworkPackedGrid.phase(listOf(physicalPackedPhase,f).filter{it>=2},minOf(tw,th))
                                        if(aligned>1&&NexusArtworkPackedGrid.origins(width,tw,aligned).aligned&&NexusArtworkPackedGrid.origins(height,th,aligned).aligned)aligned
                                        else{independentDetailActive=false;physicalPackedPhase}
                                    }else physicalPackedPhase
                                    beginPhysicalDetail(physicalFine)
                                    val coherentIdentity=identityPlans!=null&&record.has("artworkIdentityGlobalCompositionProtocol")&&
                                        spec.optString("artworkIdentityGlobalComposition")==NexusArtworkGlobalField.IDENTITY_COMPOSITION
                                    val contextScale=if((identityPlans==null||coherentIdentity)&&artwork.globalContextFusion&&artwork.renderingProtocol=="coverage-native/2"&&
                                        phase in setOf(NexusArtworkPlan.Phase.IDENTITY_GEOMETRY,NexusArtworkPlan.Phase.MATERIAL_LIGHT))1.5 else null
                                    // Preserve the local/wider alternative. The third existing
                                    // candidate can see the same full-scene native representation
                                    // in every window, without rerunning its source encoder.
                                    val physical=if(phase==NexusArtworkPlan.Phase.MATERIAL_LIGHT)materialPhysical else null
                                    val registerScene=phase==NexusArtworkPlan.Phase.IDENTITY_GEOMETRY&&record.has("artworkSceneRegistrationProtocol")
                                    val registerLight=phase==NexusArtworkPlan.Phase.MATERIAL_LIGHT&&record.has("artworkLightRegistrationProtocol")
                                    // Use separate existing candidates for authored illumination and
                                    // held Style treatment, never increase the five-pass candidate count.
                                    val registerStyle=false // K04 remains a native construction rule, not a separate style correction.
                                    // Use the otherwise uncommitted third alternative in late passes.
                                    // No additional candidate, and no replacement of actual regional
                                    // Character or physical source hypotheses. The full parent is
                                    // encoded once, then the acquired field sees its coordinates
                                    // and the same integration state/time as every local window.
                                    val jointPhysicalGlobal=physicalFine!=null&&record.has("artworkPhysicalGlobalCompositionProtocol")&&spec.optString("artworkPhysicalGlobalComposition")==NexusArtworkGlobalField.PHYSICAL_COMPOSITION
                                    val lateGlobal=record.has("artworkLateGlobalProtocol")&&(identityPlans==null||coherentIdentity)&&(physicalFine==null||jointPhysicalGlobal)&&
                                        phase in setOf(NexusArtworkPlan.Phase.FINE_CONSTRUCTION,NexusArtworkPlan.Phase.FINAL_COHERENCE)&&(width>tw||height>th)
                                    val whole=physical?:if((contextScale!=null||lateGlobal)&&(width>tw||height>th||registerScene||registerLight||registerStyle)&&parent.w==width&&parent.h==height){
                                        val ow=(tw/4).coerceAtLeast(1);val oh=(th/4).coerceAtLeast(1)
                                        val fitted=NexusArtworkGlobalField.fit(width,height,ow,oh)
                                        if(fitted[2]<=width&&fitted[3]<=height){
                                            val view=NexusArtworkGlobalField.project(parent.file,width,height,ow,oh,parentSha,signal::throwIfCanceled)
                                            if(registerScene)view.put("sceneRegistration",record.getString("artworkSceneRegistrationProtocol"))
                                            if(registerLight&&!registerStyle)view.put("lightRegistration",NexusArtworkGlobalField.LIGHT_FIELD)
                                            if(registerStyle)view.put("styleRegistration",NexusArtworkGlobalField.STYLE_FIELD)
                                            if(lateGlobal)view.put("lateGlobalRefinement","asterion.artwork-late-global-field/1")
                                            WiderView(ow,oh,0.0,0.0,width.toDouble(),height.toDouble(),ByteArray(0),view)
                                        }else null
                                    }else null
                                    val registered=whole?.whole?.let{it.has("sceneRegistration")||it.has("lightRegistration")||it.has("styleRegistration")}==true
                                    val structure=if(!(acquiredOwnerReferences!=null&&phase==NexusArtworkPlan.Phase.MATERIAL_LIGHT)&&record.optString("artworkParentStructureProtocol")==NexusArtworkStructuralLattice.SCHEMA&&
                                        NexusArtworkStructuralLattice.eligible(phase,1,identityPlans!=null,physical!=null||physicalFine!=null,registered)){
                                        val relation=record.has("artworkRelationalContextProtocol")&&spec.optString("artworkRelationalContext")==NexusArtworkGlobalField.RELATIONAL_CONTEXT
                                        val spatial=relation&&record.has("artworkScopedContextProtocol")&&spec.optString("artworkScopedContext")==NexusArtworkGlobalField.SCOPED_CONTEXT
                                        NexusArtworkStructuralLattice.render(native,dir,parent.file,trial.file,width,height,pin,spec,
                                            checkNotNull(nativeArtwork).construction,layoutSeed,parentSha,artwork.steps?:spec.getInt("artworkDefaultSteps"),workId,JNI_REQUEST_BYTES,
                                            phase,scene.getString("text"),rules,regional,styleFrame,relation,spatial,spatial&&record.has("artworkHybridSubjectContextProtocol"),
                                            record.has("artworkCompleteDirectionProtocol")&&spec.optString("artworkCompleteDirection")==NexusArtworkDirection.SCHEMA,activeArtworkRoute,
                                            signal,{request("refine")},::requireSpecialistRoute){message->progress("${phase.label} · $message")}
                                    }else null
                                    // The common highband is an independent acquired field. Keep
                                    // candidate zero's ordinary specialist route, the late global
                                    // alternative and every explicit owner-selected specialist arm.
                                    // Only the otherwise available second arm can use this field.
                                    val fineShared=if(detailRanking&&phase==NexusArtworkPlan.Phase.FINE_CONSTRUCTION&&identityPlans==null&&
                                        physicalFine==null&&tentativeSupport==null&&physical==null&&artwork.activeSpecialists==null&&
                                        record.optString("artworkParentDetailProtocol")==NexusArtworkParentDetail.SCHEMA){
                                        NexusArtworkParentDetail.render(native,NexusArtworkParentDetail.fineDirectory(dir,layoutSeed),parent.file,trial.file,width,height,pin,spec,
                                            checkNotNull(nativeArtwork).construction,layoutSeed,parentSha,artwork.steps?:spec.getInt("artworkDefaultSteps"),workId,JNI_REQUEST_BYTES,signal,{request("refine")}){message->progress("${phase.label} · $message")}
                                    }else null
                                    val overlap=if(structure==null&&fineShared==null&&artwork.overlapEvidence&&artwork.renderingProtocol=="coverage-native/2")NexusArtworkOverlapEvidence()else null
                                    if(structure==null&&fineShared==null)refine(parent,trial,tw,th,journal,null,signal,{message->progress("${phase.label} · $message")},artwork.renderingProtocol=="coverage-native/2",contextScale,overlap,packingPhase=independentPacking,wholeParent=whole){x,y,data,view->
                                        generate(journal,"refine",width,height,x,y,data,view)
                                    }
                                    // Texture residual is an internal fine-construction operation
                                    // on this same raster, not an independently ranked generation.
                                    var integratedTexture:JSONObject?=null
                                    var finePreTextureSha:String?=null
                                    val textureScale=spec.optInt("artworkTextureScale",0)
                                    if(phase==NexusArtworkPlan.Phase.FINE_CONSTRUCTION&&artwork.textureCodecAlternative&&
                                        spec.optBoolean("artworkTextureCodec")&&textureScale>=2){
                                        val detail=coverLayer(File(dir,"artwork-texture.rgba"),width,height)
                                        val merged=coverLayer(File(dir,"artwork-texture-anchored.rgba"),width,height)
                                        val bytes=Math.multiplyExact(Math.multiplyExact(width.toLong(),height.toLong()),8L)
                                        val predecessor=rasterDigest(trial,signal);finePreTextureSha=predecessor
                                        val texturePlan=AtomicFile(File(dir,"artwork-continuous-texture-$layoutSeed.signed"))
                                        val previous=NexusPhoneReview.load(texturePlan)
                                        previous?.let{require(it.getString("work")==workId&&it.getString("parent")==predecessor)}
                                        val admitted=previous?.getBoolean("admitted")?: (bytes<=NexusPhoneBudget.spendable(dir))
                                        if(previous==null)NexusPhoneReview.save(texturePlan,JSONObject()
                                            .put("schema","nexus.artwork-continuous-texture/1").put("work",workId).put("parent",predecessor).put("admitted",admitted))
                                        if(admitted){
                                            require(bytes<=NexusPhoneBudget.spendable(dir)){"E_RESOURCE_EXHAUSTED: retained fine texture workspace"}
                                            try{
                                                textureCodec=true
                                                refine(trial,detail,tw,th,journal,null,signal,{message->progress("Fine construction · $message")},true){x,y,data,view->
                                                    generate(journal,"refine",width,height,x,y,data,view)
                                                }
                                                integratedTexture=NexusArtworkTextureResidual.compose(trial.file,detail.file,merged.file,width,height,textureScale){signal.throwIfCanceled()}
                                                    .put("parentRasterSha256",predecessor).put("continuousFineConstruction",true)
                                                    .put("resultRasterSha256",rasterDigest(merged,signal))
                                                merged.file.copyTo(trial.file,overwrite=true)
                                            }finally{textureCodec=false;detail.file.delete();merged.file.delete()}
                                        }
                                    }
                                    val measured=observe(trial,parentObservation)
                                    val audit=auditArtwork(trial,true,forceTexture=detailRanking)
                                    val exactPreTextureSha=finePreTextureSha?:audit.getString("rgbaSha256")
                                    fineShared?.let{require(it.getString("candidateSha256")==exactPreTextureSha)}
                                    overlap?.let{audit.put("nativeWindowOverlap",it.receipt())}
                                    structure?.let{proof->require(proof.getString("candidateSha256")==exactPreTextureSha);audit.put("nativeWindowOverlap",proof.getJSONObject("nativeWindowOverlap"))}
                                    integratedTexture?.let{proof->require(proof.getString("parentRasterSha256")==exactPreTextureSha&&proof.getString("resultRasterSha256")==audit.getString("rgbaSha256"));audit.put("nativePreTextureRasterSha256",exactPreTextureSha)}
                                    val trialSha=audit.getString("rgbaSha256")
                                    val specialist=finishSpecialistCandidate(layoutSeed,exactPreTextureSha,flow=fineShared==null)
                                    val referenceFeedback=referenceAssessment(trial,trialSha,acquiredIdentityEvidence)
                                    candidates.put(JSONObject().put("seed",layoutSeed).put("rasterSha256",trialSha)
                                        .put("observation",measured).put("fullRaster",audit).put("changes",NexusSceneGoals.changes(parentObservation,measured,coherenceEnabled))
                                        .also{row->integratedTexture?.let{row.put("integratedTexture",it)};structure?.let{row.put("sharedParentStructure",it)};fineShared?.let{row.put("sharedFineDetail",it)}
                                            if(structure==null&&fineShared==null)contextScale?.let{row.put("actualFusedWindows",contextWindows);if(whole==null)row.put("widerParentScale",it)}
                                            if(structure==null&&fineShared==null)whole?.whole?.let{view->row.put(if(view.getString("schema")==NexusArtworkPhysicalReference.VIEW)"authoredPhysicalField" else "globalParentField",p.copy(view).apply{remove("rgba");put("requestBoundWindows",wholeRequests)
                                                put("nativeObservedWindowsThisRun",wholeObserved);put("reusedEncoderWindowsThisRun",wholeReused);wholeKey?.let{put("encoderKey",it)};wholeLatent?.let{put("latentSha256",it)}
                                                wholeRegistration?.let{put("actualSceneRegistration",it)};wholeLightRegistration?.let{put("actualLightRegistration",it)};wholeStyleRegistration?.let{put("actualStyleRegistration",it)}})}
                                            specialist?.let{row.put("specialistMaterialization",it.receipt())};if(fineShared==null){latentDetailUse()?.let{row.put("acquiredLatentDetail",it)};independentDetailUse()?.let{row.put("acquiredIndependentDetail",it)}};styleUse()?.let{row.put("globalStyleRank",it)};styleDetailUse()?.let{row.put("matchedStyleDetail",it)};identityUse()?.let{row.put("k01ReferenceConditioning",it)}
                                            referenceFeedback?.let{row.put("k01ObservedAppearance",it)}
                                            tentativeSupport?.let{support->row.put("tentativeSubjectLocalization",JSONObject()
                                                .put("supportDigest",support.getString("digest")).put("parentSha256",parentSha)
                                                .put("actualNativeWindowsThisRun",tentativeWindows).put("canonicalIdentityEstablished",false)
                                                .also{proof->
                                                    support.optJSONObject("projectionFrame")?.let{proof.put("projectionFrame",it)}
                                                    support.optJSONArray("hybridAuthoredApertures")?.let{proof.put("protectedAuthoredApertures",it)}
                                                })}
                                            physicalFine?.let{row.put("authoredPhysicalDetail",JSONObject().put("schema",NexusArtworkPhysicalReference.DETAIL).put("source",it.getJSONObject("authority"))
                                                .also{proof->if(jointFine)proof.put("subjectPartition",NexusArtworkPhysicalReference.PARTITION)
                                                    if(record.has("artworkPhysicalVisibilityProtocol"))proof.put("firstSurfaceVisibility",JSONObject().put("schema",NexusArtworkPhysicalReference.VISIBILITY)
                                                        .put("observedPixelsThisRun",physicalSurfaceObserved).put("mixedPixelsThisRun",physicalSurfaceMixed).put("additionalRays",0))}
                                                .put("requestBoundWindows",physicalDetailRequests).put("nativeObservedWindowsThisRun",physicalDetailObserved).put("coveredPixelObservationsThisRun",physicalDetailPixels)
                                                .put("changedLatentCellsThisRun",physicalDetailCells).put("changedLatentCodesThisRun",physicalDetailCodes).put("receiptChainThisRun",physicalDetailReceiptChain).also{if(physicalPackedPhase>1)it.put("packedResidual",JSONObject().put("schema",NexusArtworkPhysicalReference.PACKED_RESIDUAL).put("packingPhase",physicalPackedPhase).put("actualWindowsThisRun",physicalPackedWindows).put("actualObservedSamplesThisRun",physicalPackedPixels).put("actualChangedSamplesThisRun",physicalPackedChanges).put("fallbacks",physicalPackedFallbacks))}
                                                .put("actualPreparedReuseWindowsThisRun",physicalDetailPreparedReuse).put("actualScenePreparationWorkThisRun",physicalDetailPreparationWork)
                                                .put("peakPreparedSceneBytesThisRun",physicalDetailPreparedPeak).put("actualFallbackWindows",physicalDetailFallbacks).put("artisticAcceptance","unreviewed"))}})
                                    // Autonomous selection ranks only candidates which are
                                    // individually admissible against the immutable parent.
                                    // Earlier jobs keep their exact previous ranking contract.
                                    var admissiblePhysical:JSONObject?=null
                                    if(originalParentAdmission){
                                        val parentIdentity=NexusArtworkOriginalSelection.identity(referenceFeedback,retainedIdentityFeedback)
                                        val sceneAllowed=!artwork.preserveParent(phase,parentObservation,measured,coherenceEnabled)
                                        val defects=artwork.defects(measured)
                                        val rasterAllowed=NexusArtworkAudit.textureNonRegression(checkNotNull(parentRasterAudit),audit)
                                        val identityGate=NexusArtworkOriginalSelection.admission(sceneAllowed,defects,parentIdentity,
                                            NexusArtworkOriginalSelection.Relation.UNAVAILABLE,NexusArtworkOriginalSelection.observedIdentity(retainedIdentityFeedback),false,rasterAllowed)
                                        if(identityGate.allowed&&physicalAppearanceSource!=null){
                                            if(!parentPhysicalMeasured){
                                                // Exact source-key sidecar already deduplicates
                                                // native work; a different physical source is not
                                                // a reusable predecessor observation.
                                                retainedPhysicalFeedback=physicalAssessment(parent,parentSha,physicalAppearanceSource)
                                                parentPhysicalMeasured=true
                                            }
                                            // Compare actual source-dependent physical residuals
                                            // only when the predecessor has comparable observations.
                                            if(NexusArtworkOriginalSelection.observedPhysical(retainedPhysicalFeedback))
                                                admissiblePhysical=physicalAssessment(trial,trialSha,physicalAppearanceSource)
                                        }
                                        val gate=NexusArtworkOriginalSelection.admission(sceneAllowed,defects,parentIdentity,
                                            NexusArtworkOriginalSelection.physical(admissiblePhysical,retainedPhysicalFeedback),
                                            NexusArtworkOriginalSelection.observedIdentity(retainedIdentityFeedback),
                                            identityGate.allowed&&NexusArtworkOriginalSelection.observedPhysical(retainedPhysicalFeedback),rasterAllowed)
                                        candidates.getJSONObject(candidates.length()-1).also{row->
                                            row.put("parentAdmission",gate.wire());admissiblePhysical?.let{row.put("physicalObservedAppearance",it)}
                                        }
                                        if(!gate.allowed)return@phaseConstruction
                                    }
                                    if(detailRanking){
                                        val parentTech=checkNotNull(parentRasterAudit)
                                        val allowed=NexusArtworkAudit.textureNonRegression(parentTech,audit)
                                        val measuredGain=NexusArtworkAudit.measurableFineGain(parentTech,audit)
                                        candidates.getJSONObject(candidates.length()-1).put("detailParentEvidence",JSONObject().put("nonRegression",allowed).put("measurableGain",measuredGain))
                                        if(!allowed||fineShared!=null&&!measuredGain)return@phaseConstruction
                                    }
                                    // Commit the sole phase construction, subject to the existing
                                    // measured integrity gate against its preceding state.
                                    trial.file.copyTo(winner.file,overwrite=true)
                                    best=measured;bestAudit=audit;bestSeed=layoutSeed;bestSpecialist=specialist
                                    bestReferenceFeedback=referenceFeedback;bestPhysicalFeedback=admissiblePhysical;bestSharedFine=fineShared!=null
                                }
                                identityPlans=null;identityParent=null;beginFineReference(false);beginPhysicalDetail(null)
                                trial.file.delete()
                                val candidate=best?:parentObservation
                                val regression=NexusSceneGoals.changes(parentObservation,candidate,coherenceEnabled).getJSONArray("losses")
                                // Retain attempted evidence. Do not silently call a degraded candidate
                                // an improvement or branch from multiple supposed survivors.
                                val referenceRegression=NexusArtworkIdentityReference.compareFeedback(bestReferenceFeedback,retainedIdentityFeedback)==1
                                // A genuine structural improvement can outweigh
                                // a reference tradeoff. When the scene comparison
                                // is tied, avoid a measured identity regression.
                                val parentSceneTie=!artwork.compare(phase,parentObservation,candidate,coherenceEnabled)&&!artwork.compare(phase,candidate,parentObservation,coherenceEnabled)
                                val referenceTieRegression=referenceRegression&&parentSceneTie
                                val otherwiseAcceptable=best!=null&&!artwork.preserveParent(phase,parentObservation,candidate,coherenceEnabled)&&artwork.defects(candidate).isEmpty()&&!referenceTieRegression
                                var physicalRegression=false
                                if(otherwiseAcceptable&&parentSceneTie&&physicalAppearanceSource!=null&&NexusArtworkIdentityReference.compareFeedback(bestReferenceFeedback,retainedIdentityFeedback)!=-1){
                                    bestPhysicalFeedback=bestPhysicalFeedback?:physicalAssessment(winner,checkNotNull(bestAudit).getString("rgbaSha256"),physicalAppearanceSource)
                                    retainedPhysicalFeedback=retainedPhysicalFeedback?:physicalAssessment(parent,parentSha,physicalAppearanceSource)
                                    physicalRegression=NexusArtworkPhysicalReference.compareFeedback(bestPhysicalFeedback,retainedPhysicalFeedback)==1
                                    for(i in 0 until candidates.length())if(candidates.getJSONObject(i).getString("seed")==bestSeed)bestPhysicalFeedback?.let{candidates.getJSONObject(i).put("physicalObservedAppearance",it)}
                                }
                                val use=otherwiseAcceptable&&!physicalRegression
                                if(use){layer=winner;observation=candidate;layoutSeed=bestSeed;if(!bestSharedFine)retainedSpecialistWinner=bestSpecialist;retainedIdentityFeedback=bestReferenceFeedback;retainedPhysicalFeedback=bestPhysicalFeedback}
                                else{winner.file.delete();layer=parent;observation=parentObservation;layoutSeed=parentSeed}
                                if(originalParentAdmission||detailRanking)retainedPhaseRaster=if(use)checkNotNull(bestAudit)else parentRasterAudit
                                currentSpecialistCandidate=null
                                activeArtworkRoute=artwork.activeSpecialists?:retainedSpecialistWinner?.active?:specialistPlan(phase.ordinal)?.active(0)
                                // The previous layer remains available until the new winner is secured.
                                if(use && parent.file.name.startsWith("artwork-phase"))parent.file.delete()
                                artworkPhases.put(JSONObject().put("phase",phase.wire).put("parentRasterSha256",parentSha)
                                    .put("construction",candidates.optJSONObject(0)).put("state",if(use)"constructed" else "retained-preceding-state")
                                    .put("rasterSha256",rasterDigest(layer,signal))
                                    .also{row->if(originalParentAdmission)row.put("parentAdmissionObserved",candidates.optJSONObject(0)?.optJSONObject("parentAdmission")?.optBoolean("admissible")==true)
                                        .put("parentFullRaster",checkNotNull(parentRasterAudit))
                                        else if(detailRanking)row.put("parentFullRaster",checkNotNull(parentRasterAudit))}
                                    .also{row->row.put("retainedObservedAppearanceRegression",referenceTieRegression).put("retainedPhysicalAppearanceRegression",physicalRegression);retainedPhysicalFeedback?.let{row.put("retainedPhysicalObservedAppearance",it)};retainedIdentityFeedback?.let{row.put("retainedK01ObservedAppearance",it)};retainedSpecialistWinner?.takeIf{it.rasterSha256==row.getString("rasterSha256")}?.let{row.put("specialistWinner",it.receipt())}})
                                if(phase==NexusArtworkPlan.Phase.MATERIAL_LIGHT&&acquiredOwnerReferences!=null){
                                    require(ownerReferenceWindows>0){"The selected originals did not reach actual material-light source conditioning"}
                                    record.put("artworkOwnerReferenceUse",JSONObject().put("schema",NexusArtworkOwnerReferences.BANK)
                                        .put("sourceCount",ownerReferences.size).put("sourceRoster",acquiredOwnerReferences.sourceRoster)
                                        .put("receiptRoster",acquiredOwnerReferences.receiptRoster).put("bankId",acquiredOwnerReferences.bank.getString("bankId"))
                                        .put("actualNativeWindows",ownerReferenceWindows).put("changedLatentCodes",ownerChangedCodes)
                                        .put("matchedFeatureCells",ownerMatchedCells).put("protectedIdentityCells",ownerProtectedCells)
                                        .put("materialPhaseAdmitted",use).put("layoutFlowObserved",ownerLayoutObserved)
                                        .put("canonicalIdentityEstablished",false).put("artisticAcceptance","unreviewed"))
                                }
                                procedurePhase(phase.wire,layer,artworkPhases.getJSONObject(artworkPhases.length()-1).getString("rasterSha256"))
                            }
                            // Final coherence closes the same continuous construction.
                            // The full-resolution current raster is the sole published artwork.
                            val selectedAudit=auditArtwork(layer,false,captureStyle=globalStyleRule!=null)
                            selectedAudit.remove("styleRankObservation")
                            if(ownerReferenceLayout)require(ownerLayoutObserved){"The selected composition reference did not reach the native foundation source flow"}
                            record.put("artworkFullRaster",preferenceObservation(layer,selectedAudit))
                            retainedPhysicalFeedback?.takeIf{it.getString("candidateRasterSha256")==selectedAudit.getString("rgbaSha256")}?.let{record.put("artworkFinalPhysicalObservedAppearance",it)}
                            retainedIdentityFeedback?.takeIf{rows->(0 until rows.length()).all{rows.getJSONObject(it).getString("rasterSha256")==selectedAudit.getString("rgbaSha256")}}
                                ?.let{record.put("artworkFinalK01ObservedAppearance",it)}
                            record.put("artworkCreationProtocol","continuous/1").put("artworkPhases",artworkPhases).put("artisticAcceptance","unreviewed")
                            subordinateStyle?.let{detail->
                                NexusSubordinateStyleLaw.applied(record,detail.proof,detail.attachment.getJSONObject("subordinate"))?.let{
                                    record.put("artworkSubordinateStyleApplied",it.put("finalRgbaSha256",selectedAudit.getString("rgbaSha256")))
                                }
                            }
                            procedure?.let{record.put("methodologyExecution",it.receipt())}
                            val defects=artwork.defects(observation)
                            if(defects.isNotEmpty()){
                                onTechnicalFailure?.invoke(JSONObject().put("schema","nexus.original-artwork-defect/1")
                                    .put("producer",pin.sha).put("revision",pin.revision).put("canvasWork",workId)
                                    .put("rgbaSha256",record.getJSONObject("artworkFullRaster").getString("rgbaSha256"))
                                    .put("observed",p.copy(observation)).put("defects",JSONArray(defects))
                                    .put("ownerAccepted",false))
                            }
                            require(defects.isEmpty()){defects.joinToString("; ")}
                        }
                        f.fd.sync()
                        observation.put("appliedLinks",scene.getJSONArray("links"))
                            .put("withheld",scene.optJSONArray("withheld")?:JSONArray())
                        if(measurement!=null&&approved!=null){
                            // One required layout, two optional candidates,
                            // then every planned window at every level.
                            require(journal.index in (approved.windows-2L)..approved.windows)
                            observation.put("windowsObserved",journal.index)
                        }
                        if(previousPublication==null)review?.invoke(observation)
                        record.put("review",observation)
                        if(measurement!=null)measurement(layer.file,observation)else{
                            if(source!=null)require(observation.getJSONObject("regime").getLong("changedProtectedPixels")==0L){
                                "The observed output changed protected source pixels"
                            }
                            val target=if(previousPublication==null)output else File.createTempFile("canvas-rebuild-",null,dir)
                            try{
                                val raw=MessageDigest.getInstance("SHA-256")
                                val sha=png(layer,target,signal,approved?.output?:NexusCanvasCapacity.encoded(width,height),raw)
                                val decodedRaw=p.hex(raw.digest())
                                if(artwork!=null)require(record.getJSONObject("artworkFullRaster").getString("rgbaSha256")==decodedRaw){"The reopened artwork differs from the full-resolution candidate"}
                                val regionalCapture=if(artwork!=null&&previousPublication==null)NexusArtworkFinalRegionalStyle.plan(record)?.let{
                                    NexusArtworkFinalRegionalStyle.Capture(width,height,it)
                                }else null
                                record.put("progressivePng",NexusCanvasPngProof.read(target,width,height,decodedRaw,sha,regionalCapture?.let{it::add},signal::throwIfCanceled))
                                regionalCapture?.let{record.put("artworkFinalRegionalStyle",it.finish(decodedRaw,sha))}
                                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                                BitmapFactory.decodeFile(target.path,bounds)
                                require(bounds.outWidth==width&&bounds.outHeight==height)
                                signal.throwIfCanceled()
                                route?.check(c)
                                checkSignedTask?.invoke(native)
                                if(artwork!=null)selected.forEach{row->NexusVisualKnowledge.read(c,NexusKnowledgeFiles.binding(row),signal){Unit}}
                                privateReview?.let{NexusArtworkPrivateReview.requireSame(c,it,signal)}
                                signal.throwIfCanceled()
                                record.put("levels",levels).put("window",spec).put("canvasWork",workId).put("encodedSha256",sha)
                                val retained=if(previousPublication==null){
                                    NexusPhoneReview.save(publish,JSONObject().put("schema","nexus.canvas-publication/1")
                                        .put("work",workId).put("bytes",target.length()).put("record",record))
                                    record
                                }else{
                                    val original=NexusCanvasWindowJournal.originalPublication(previousPublication,record,target.length())
                                    require(!output.exists()&&target.renameTo(output))
                                    original
                                }
                                if(privateReview!=null){
                                    val exact=NexusArtworkPrivateReview.result(c,privateReview,workId,signal)
                                    onPrivateSaved?.invoke(exact)
                                }else{
                                    val exact=NexusIntegratedResults.retainProgressiveCanvas(c,pin,output,retained,signal,project)
                                    if(previousPublication!=null)retained.optJSONObject("review")?.let{review?.invoke(it)}
                                    onSaved?.invoke(exact)
                                }
                            }finally{if(target!=output)target.delete()}
                        }
                        // Keep incomplete journals for recovery. A retained PNG is independent.
                        f.setLength(0)
                        NexusArtworkStructuralLattice.clear(dir);NexusArtworkParentDetail.clearFine(dir)
                        for(name in listOf("level-0.rgba","level-1.rgba","base.rgba","output.png","repair.rgba","artwork-candidate.rgba","artwork-phase-1.rgba","artwork-phase-2.rgba","artwork-phase-3.rgba","artwork-phase-4.rgba","artwork-winner-1.rgba","artwork-winner-2.rgba","artwork-winner-3.rgba","artwork-winner-4.rgba","artwork-enhanced.rgba","artwork-texture.rgba","artwork-packed-texture.rgba","artwork-texture-anchored.rgba","artwork-packed-texture-anchored.rgba","artwork-cooperative-texture.rgba","artwork-frame-trial.rgba","artwork-lattice-foundation.rgba","artwork-lattice-state.bin","artwork-lattice-state.bin.new","artwork-lattice-state.bin.bak","artwork-detail-lattice-state.bin","artwork-detail-lattice-state.bin.new","artwork-detail-lattice-state.bin.bak","artwork-detail-lattice-plan.signed","artwork-detail-lattice-plan.signed.new","artwork-detail-lattice-plan.signed.bak","artwork-analytic-foundation.rgba","artwork-analytic-foundation.signed","artwork-analytic-foundation.signed.new","artwork-analytic-foundation.signed.bak"))if(privateReview==null||name!="output.png")File(dir,name).delete()
                    }
                }
            }
        }
    }
}
