package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Exact accessor extents for E04's streaming GLB operation. No shape:
 * the original clock + quaternion layout. With a target: append weights,
 * then the two three-component vertex streams. Cursors never conflate
 * a sample index with a mesh ordinal. */
internal data class E04ClipLayout(val samples:Int,val channels:Int,val vertices:Int=0,val shapeCount:Int=if(vertices==0)0 else 1){
    init{
        require(samples>=3&&channels in 0..65536&&vertices>=0&&(vertices==0||vertices>=3))
        require(channels>0||vertices>0)
        require(shapeCount>=0&&(vertices==0)==(shapeCount==0))
    }
    val last=Math.addExact(channels,if(shapeCount==0)0 else Math.addExact(1,Math.multiplyExact(shapeCount,2)))
    val firstShape=samples*(4L+channels*16L)
    val weights=Math.multiplyExact(samples*4L,shapeCount.toLong())
    val tail=Math.addExact(Math.addExact(firstShape,weights),Math.multiplyExact(vertices*24L,shapeCount.toLong()))
    fun track(lane:Int)=when{lane<=channels->null;lane==channels+1->"weight";(lane-channels)%2==0->"position";else->"normal"}
    fun target(lane:Int)=if(lane<=channels+1)null else (lane-channels-2)/2
    fun rows(lane:Int)=if(lane<=channels+1)samples else vertices
    fun stride(lane:Int)=when{lane==0->4;lane==channels+1->Math.multiplyExact(4,shapeCount);lane<=channels->16;else->12}
    fun offset(lane:Int,index:Int):Long{
        require(lane in 0..last+1)
        if(lane==last+1){require(index==0);return tail}
        require(index in 0 until rows(lane))
        val start=when{
            lane==0->0L
            lane<=channels->samples*(4L+16L*(lane-1))
            lane==channels+1->firstShape
            else->firstShape+weights+(lane-channels-2)*12L*vertices
        }
        return start+stride(lane).toLong()*index
    }
    /** Reuse the authenticated BIN we copied, not an external locator.
     * The same exact page can be regenerated after interruption. */
    fun supply(request:JSONObject,file:RandomAccessFile,binary:Long,lane:Int,index:Int,count:Int){
        if(lane<=channels+1)return
        val at=file.filePointer
        require(lane<=last&&count in 1..vertices-index&&binary>=0&&binary+24L*vertices<=at)
        val bytes=ByteArray(Math.multiplyExact(count,12))
        fun stream(name:String,base:Long){
            file.seek(base+12L*index);file.readFully(bytes)
            request.put(name,JSONObject().put("sha256",NexusAnimationSequence.sha(bytes)).put("data",NexusAnimationSequence.hex(bytes)))
        }
        try{
            stream("positions",binary)
            if(track(lane)=="normal")stream("normals",binary+12L*vertices)
        }finally{file.seek(at)}
    }
    fun bind(layout:JSONObject,binary:Long,clock:Long,shape:E04Sculpt,smooth:Boolean,target:Int=0):E04ShapeClip{
        require(target in 0 until shapeCount)
        val facts=layout.optJSONArray("morphs")?.getJSONObject(target)?:layout.getJSONObject("morph")
        require(vertices>0&&vertices==facts.getInt("vertices")&&facts.get("type")=="POSITION+NORMAL"&&
            facts.get("interpolation")=="STEP"&&shape.vertex in 0 until vertices&&binary>=0&&binary+24L*vertices<=clock)
        val shift=facts.getJSONArray("delta")
        val vector=List(3){shift.getDouble(it).toFloat()}
        require(shift.length()==3&&vector.all{it.isFinite()}&&vector.any{it!=0f})
        return E04ShapeClip(this,shape,smooth,binary,clock,vector,target=target)
    }
}

internal data class E04ShapeClip(val layout:E04ClipLayout,val curve:E04Sculpt,val smooth:Boolean,
                                val binary:Long,val clock:Long,val push:List<Float>,val sound:JSONObject?=null,
                                val target:Int=0,val speech:JSONObject?=null){
    fun json()=JSONObject().put("vertices",layout.vertices).put("target",target).put("type","POSITION+NORMAL")
        .put("interpolation","STEP").put("delta",JSONArray(push.map{it.toDouble()}))
        .put("weightStart",clock+layout.firstShape+target*4L)
        .put("positionStart",clock+layout.offset(layout.channels+2+target*2,0))
        .put("normalStart",clock+layout.offset(layout.channels+3+target*2,0)).put("shapeSound",sound)
        .apply{if(layout.shapeCount>1)put("weightStride",layout.shapeCount*4);speech?.let{put("speechShape",it)}}
    /** Inspect final bytes, not the transport declaration. Verify measured
     * extrema, sampled pose parity, the terminal hold and normal endpoints.
     * Never materialize a second copy of the rig. */
    fun observe(file:RandomAccessFile,check:()->Unit):Boolean{
        require(target in 0 until layout.shapeCount)
        val stride=Math.multiplyExact(4,layout.shapeCount)
        file.seek(clock+layout.firstShape)
        val block=ByteBuffer.allocate(maxOf(48*1024,stride)).order(ByteOrder.LITTLE_ENDIAN)
        val original=ByteBuffer.allocate(block.capacity()).order(ByteOrder.LITTLE_ENDIAN)
        require((curve.response!=null)==(sound!=null))
        val actual=sound?.let{E04ShapeStem.disclose(curve,it)}
        val chain=actual?.let{E04WeightChain(it.getString("start"))}?:speech?.let{E04WeightChain(checkNotNull(curve.speech).start)}
        var first=0f;var last=0f;var moves=false
        var start=0
        while(start<layout.samples){
            check()
            val count=minOf(layout.samples-start,block.capacity()/stride)
            file.readFully(block.array(),0,count*stride)
            repeat(count){i->
                val frame=start+i
                val value=block.getFloat(i*stride+target*4)
                val keyed=curve.sample(minOf(frame,layout.samples-2),smooth)
                require(value in 0f..1f&&value<=keyed+1e-6)
                if(actual==null)require(abs(keyed-value)<1e-6)
                if(chain!=null&&frame<layout.samples-1)chain.add(frame,value)
                if(frame==0)first=value
                if(frame==layout.samples-1)require(value==last)
                last=value
                moves=moves||value!=first
            }
            start+=count
        }
        if(chain!=null){
            val evidence=actual?:checkNotNull(speech)
            require(evidence.getInt(if(actual!=null)"frames" else "consumedFrames")==layout.samples-1&&chain.finish(layout.samples-1)==evidence.get("weightDigest")){
                "The exported weight samples do not match the completed shot."
            }
        }
        file.seek(clock+layout.offset(layout.channels+2+target*2,0))
        val low=FloatArray(3){Float.POSITIVE_INFINITY}
        val high=FloatArray(3){Float.NEGATIVE_INFINITY}
        var zero=false
        for(lane in 0..1){
            start=0
            while(start<layout.vertices){
                check()
                val count=minOf(layout.vertices-start,block.capacity()/12)
                val at=file.filePointer
                file.seek(binary+12L*(start+lane.toLong()*layout.vertices))
                file.readFully(original.array(),0,count*12)
                file.seek(at)
                file.readFully(block.array(),0,count*12)
                block.position(0);original.position(0)
                repeat(count){i->
                    var length=0.0
                    var changed=false
                    var moved=false
                    for(d in 0..2){
                        val delta=block.float
                        val base=original.float
                        val target=base+delta
                        require(base.isFinite()&&delta.isFinite()&&target.isFinite())
                        if(lane==0){
                            low[d]=minOf(low[d],delta);high[d]=maxOf(high[d],delta)
                            if(start+i==curve.vertex)require(delta==push[d])
                            changed=changed||delta!=0f
                            moved=moved||base!=target
                        }else length+=target.toDouble()*target
                    }
                    if(lane==0){
                        zero=zero||!changed
                        if(start+i==curve.vertex)require(moved)
                    }else require(abs(length-1.0)<0.001)
                }
                start+=count
            }
        }
        require(zero&&(0..2).all{low[it]==minOf(0f,push[it])&&high[it]==maxOf(0f,push[it])})
        return moves
    }
}
