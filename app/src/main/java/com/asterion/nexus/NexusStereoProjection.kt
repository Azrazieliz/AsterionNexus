package com.asterion.nexus

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.*

/** Merge all surfaces projecting into the same scanline band before
 * committing any pixel in it. Positive disparity orders visibility. */
internal class NexusStereoProjection(val width:Int,val height:Int,val signal:CancellationSignal){
    private var start=0
    private var lines=0
    private val depth=FloatArray(width*49)
    private val data=ByteArray(depth.size*4)
    private var visible=0L
    var triangles=0
        private set

    private fun flush(file:RandomAccessFile,count:Int){
        require(count in 0..lines)
        for(i in 0 until count*width)if(depth[i]>0)visible++
        file.seek(start*width*4L)
        file.write(data,0,width*count*4)
        val keep=(lines-count)*width
        depth.copyInto(depth,0,count*width,lines*width)
        data.copyInto(data,0,count*width*4,lines*width*4)
        depth.fill(0f,keep);data.fill(0,keep*4)
        start+=count;lines-=count
    }
    fun append(result:JSONObject,x:Int,y:Int,w:Int,h:Int,file:RandomAccessFile){
        triangles+=result.getInt("triangles")
        val page=result.getJSONObject("projection")
        require(page.getInt("width")==w&&page.getInt("rows")==h&&x>=0&&x+w<=width&&y+h<=height&&h in 1..49)
        if(lines==0)start=y
        if(start!=y){
            require(start+lines-1==y)
            flush(file,lines-1)
        }
        lines=h
        val wire=page.getString("visibilityRgba")
        require(wire.length==16*w*h)
        for(j in 0 until h){
            signal.throwIfCanceled()
            for(i in 0 until w){
                val off=(j*w+i)*16
                if(wire[off]=='0'&&wire.regionMatches(off,"00000000",0,8))continue
                val at=j*width+x+i
                var bits=0
                for(k in 0..7)bits=(bits shl 4) or wire[off+k].digitToInt(16)
                val d=Float.fromBits(bits)
                require(d.isFinite()&&d>0)
                if(d<=depth[at])continue
                depth[at]=d
                for(k in 0..3)data[4*at+k]=(wire[off+8+k*2].digitToInt(16)*16+wire[off+9+k*2].digitToInt(16)).toByte()
            }
        }
    }

    @Suppress("DEPRECATION")
    fun finish(file:File,witness:File?,record:JSONObject):String{
        RandomAccessFile(file,"rw").use{raw->
            flush(raw,lines)
            // Explicitly write uncovered rows, including top and bottom margins.
            raw.seek(0)
            val zeros=ByteArray(width*4)
            repeat(5){raw.write(zeros)}
            raw.seek(start*width*4L)
            repeat(height-start){raw.write(zeros)}
            require(visible>0&&raw.length()==width*height*4L){"No reciprocal visible surface. Check depth bounds and camera calibration."}
            record.put("observedPixels",visible).put("transparentPixels",width.toLong()*height-visible).put("triangles",triangles)
            val coverage="$visible of ${width*height} pixels have surface support."
            if(witness==null)return "$coverage No independent camera supplied."
            val decoder=checkNotNull(BitmapRegionDecoder.newInstance(witness.path,false))
            try{
                require(decoder.width==width&&decoder.height==height){"Held-out view must share the same camera intrinsics and raster size"}
                val error=LongArray(3)
                val row=ByteArray(width*4);val target=IntArray(width)
                var n=0L;var edges=0L;var gradient=0L
                val last=IntArray(width){Int.MIN_VALUE}
                raw.seek(0)
                for(top in 0 until height step 32){
                    signal.throwIfCanceled()
                    val end=minOf(top+32,height)
                    val block=checkNotNull(decoder.decodeRegion(Rect(0,top,width,end),BitmapFactory.Options().apply{inScaled=false}))
                    try{
                        for(y in top until end){
                            block.getPixels(target,0,width,0,y-top,width,1);raw.readFully(row)
                            var previous=Int.MIN_VALUE
                            for(x in 0 until width){
                                if(row[4*x+3].toInt()!=-1||(target[x] ushr 24)!=255){
                                    previous=Int.MIN_VALUE;last[x]=Int.MIN_VALUE;continue
                                }
                                var light=0
                                for(k in 0 until 3){
                                    val delta=(row[4*x+k].toInt() and 255)-((target[x] ushr (16-k*8)) and 255)
                                    error[k]=error[k]+abs(delta)
                                    light+=delta*when(k){0->54;1->183;else->19}
                                }
                                if(previous!=Int.MIN_VALUE){gradient+=abs(light-previous);edges++}
                                if(last[x]!=Int.MIN_VALUE){gradient+=abs(light-last[x]);edges++}
                                previous=light;last[x]=light;n++
                            }
                        }
                    }finally{block.recycle()}
                }
                require(n>0&&edges>0){"Held-out camera has no comparable opaque surface"}
                val means=error.map{it.toDouble()/n}
                val contrast=gradient.toDouble()/edges/256
                record.put("independentView",JSONObject().put("source",witness.nameWithoutExtension).put("overlap",n)
                    .put("meanAbsoluteRgb",JSONArray(means)).put("luminanceEdgeError",contrast).put("edges",edges)
                    .put("usedForFit",false).put("independence","distinct encoded original, capture provenance supplied by user"))
                return "$coverage Held-out overlap $n · mean absolute RGB error "+means.joinToString{String.format("%.2f",it)}+
                    " · edge error "+String.format("%.2f",contrast)+" in 8-bit levels."
            }finally{decoder.recycle()}
        }
    }
}
