package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.*

/** One decoded reference strip, one synthesized scanline and four preceding
 * luminance rows. Measurement has no access to the producer until it closes
 * the complete final layer. No comparison outputs enter the user's gallery. */
internal object NexusCanvasFidelity {
    private val p=NexusCorpusProtocol
    val dimensions=listOf("canvasRed","canvasGreen","canvasBlue","canvasAlpha","canvasHorizontalEdges",
        "canvasVerticalEdges","canvasCurvature","canvasBroadContrast","canvasChroma","lightLayout","detailLayout")
    private class Field(width:Int){
        val luminance=Array(5){IntArray(width)}
        val light=LongArray(64)
        val detail=LongArray(64)
    }
    @Suppress("DEPRECATION")
    private fun measure(c:Context,original:File,layer:File,w:Int,h:Int,signal:CancellationSignal):JSONObject{
        val vm=Runtime.getRuntime()
        // Ten preceding luminance rows, RGBA + Android row, decoder
        // workspace and an actual strip. Never decode a thin full frame.
        val available=(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/4
        val free=available-64L*w-(1L shl 20)
        if(free<8L*w)throw NexusResidentBudget.MemoryPressure()
        val strip=minOf(32L,free/(8L*w)).toInt()
        val decoder=checkNotNull(BitmapRegionDecoder.newInstance(original.path,false))
        val digest=MessageDigest.getInstance("SHA-256")
        val errors=LongArray(dimensions.size)
        val a=Field(w);val z=Field(w)
        try{
            require(decoder.width==w&&decoder.height==h&&layer.length()==w.toLong()*h*4)
            val row=ByteArray(w*4);val pixels=IntArray(w)
            DataInputStream(layer.inputStream().buffered(131072)).use{input->
                var untilCheck=0L
                for(top in 0 until h step strip){
                    signal.throwIfCanceled()
                    if(top.toLong()>=untilCheck){
                        NexusPhoneBudget.ready(c,signal)
                        untilCheck=top+maxOf(1L,1048576L/w)
                    }
                    val end=min(h,top+strip)
                    val block=checkNotNull(decoder.decodeRegion(Rect(0,top,w,end),BitmapFactory.Options().apply{inScaled=false}))
                    try{
                        for(y in top until end){
                            signal.throwIfCanceled()
                            block.getPixels(pixels,0,w,0,y-top,w,1)
                            input.readFully(row);digest.update(row)
                            val ca=a.luminance[y%5];val cz=z.luminance[y%5]
                            val pa=a.luminance[(y+4)%5];val pz=z.luminance[(y+4)%5]
                            for(x in 0 until w){
                                val originalPixel=pixels[x]
                                require((originalPixel ushr 24)==255){"Opaque comparison originals required"}
                                val r=(originalPixel ushr 16) and 255
                                val g=(originalPixel ushr 8) and 255
                                val b=originalPixel and 255
                                val vr=row[x*4].toInt() and 255
                                val vg=row[x*4+1].toInt() and 255
                                val vb=row[x*4+2].toInt() and 255
                                errors[0]=errors[0]+abs(vr-r);errors[1]=errors[1]+abs(vg-g);errors[2]=errors[2]+abs(vb-b)
                                errors[3]=errors[3]+255-(row[x*4+3].toInt() and 255)
                                errors[8]=errors[8]+abs((vr-vg)-(r-g))+abs((vb-vg)-(b-g))
                                val i=8*(8*y/h)+8*x/w
                                val l=(54*r+183*g+19*b+128) shr 8
                                val v=(54*vr+183*vg+19*vb+128) shr 8
                                ca[x]=l;cz[x]=v
                                a.light[i]=a.light[i]+l;z.light[i]=z.light[i]+v
                                if(x>0){
                                    val dx=l-ca[x-1];val ex=v-cz[x-1]
                                    errors[4]=errors[4]+abs(ex-dx)
                                    a.detail[i]=a.detail[i]+abs(dx);z.detail[i]=z.detail[i]+abs(ex)
                                    if(x>=2)errors[6]=errors[6]+abs((dx-ca[x-1]+ca[x-2])-(ex-cz[x-1]+cz[x-2]))
                                }
                                if(y>0){
                                    val dy=l-pa[x];val ey=v-pz[x]
                                    errors[5]=errors[5]+abs(ey-dy)
                                    a.detail[i]=a.detail[i]+abs(dy);z.detail[i]=z.detail[i]+abs(ey)
                                    if(y>=2)errors[6]=errors[6]+abs((dy-pa[x]+a.luminance[(y+3)%5][x])-(ey-pz[x]+z.luminance[(y+3)%5][x]))
                                }
                                if(x>=4)errors[7]=errors[7]+abs((v-cz[x-4])-(l-ca[x-4]))
                                if(y>=4)errors[7]=errors[7]+abs((v-z.luminance[(y+1)%5][x])-(l-a.luminance[(y+1)%5][x]))
                            }
                        }
                    }finally{block.recycle()}
                }
            }
        }finally{decoder.recycle()}
        for(i in 0..63){
            errors[9]+=abs(a.light[i]-z.light[i]);errors[10]+=abs(a.detail[i]-z.detail[i])
        }
        return JSONObject().put("width",w).put("height",h).put("rgbaSha256",p.hex(digest.digest()))
            .put("errors",JSONObject().apply{dimensions.forEachIndexed{i,d->put(d,errors[i])}})
    }
    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,case:JSONObject,seed:String,signal:CancellationSignal,fresh:Boolean=false,
            selected:List<JSONObject> = emptyList()):JSONObject{
        val w=case.getInt("width");val h=case.getInt("height")
        val file=NexusRasterSurvey.original(c,case.getString("sha256"),signal)
        val binding=if(selected.isEmpty())"" else "/"+p.digest(JSONObject().apply{
            for(row in selected)put(NexusJointActivation.key(row),row.getString("sha256"))
        })
        val id=p.digest("canvas-fidelity/3/"+pin.sha+"/"+p.digest(case)+"/"+seed+binding)
        val dir=File(c.noBackupFilesDir,"nexus-fidelity").also{require(it.isDirectory||it.mkdirs()||it.isDirectory)}
        val cache=AtomicFile(File(dir,id))
        if(!fresh&&cache.baseFile.exists()){
            val value=runCatching{cache.openRead().use{
                require(it.channel.size() in 1..32768)
                JSONObject(it.readBytes().toString(Charsets.UTF_8))
            }}.getOrNull()
            val result=value?.optJSONObject("measurement")
            if(result!=null&&value.optString("digest")==p.digest(id+"/"+p.canonical(result)))return result
        }
        val approved=case.optJSONObject(NexusCanvasComparisonPlan.KEY)?.let{
            NexusCanvasComparisonPlan.bind(case,NexusCanvasCapacity.inspect(c,pin,signal))
        }
        var result:JSONObject?=null
        NexusProgressiveCanvas.run(c,pin,case.optString("sceneBrief",case.getString("brief")),w,h,seed,selected,null,null,signal,
            approved=approved,measurement={layer,review->
                val measured=measure(c,file,layer,w,h,signal).put("scene",review)
                if(approved!=null){
                    val output=File(checkNotNull(layer.parentFile),"comparison.png")
                    require(output.absoluteFile==output.canonicalFile&&!output.exists())
                    NexusPhoneBudget.ready(c,signal)
                    try{
                        NexusProgressiveCanvas.encodeRaw(layer,output,w,h,signal,approved.output)
                        val proof=NexusCanvasPngProof.read(output,w,h,measured.getString("rgbaSha256"),null,signal)
                        measured.put("progressivePng",proof).put("revision",pin.revision)
                            .put("gridWidth",approved.grid.w).put("gridHeight",approved.grid.h)
                            .put("windowAllowance",approved.windows)
                            .put("workload",p.digest(case.getJSONObject(NexusCanvasComparisonPlan.KEY)))
                    }finally{if(output.exists())check(output.delete()){"Could not release the private comparison PNG"}}
                }
                result=measured
            }){}
        val observation=checkNotNull(result)
        if(fresh)return observation
        val raw=JSONObject().put("measurement",observation).put("digest",p.digest(id+"/"+p.canonical(observation)))
        val out=cache.startWrite()
        try{out.write(p.utf8(raw.toString()));cache.finishWrite(out)}catch(e:Throwable){cache.failWrite(out);throw e}
        return observation
    }
}
