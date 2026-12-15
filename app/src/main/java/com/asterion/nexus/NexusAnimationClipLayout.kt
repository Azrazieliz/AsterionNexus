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
internal data class E04ClipLayout(val samples:Int,val channels:Int,val vertices:Int=0){
    init{
        require(samples>=3&&channels in 0..65536&&vertices>=0&&(vertices==0||vertices>=3))
        require(channels>0||vertices>0)
    }
    val last=channels+if(vertices==0)0 else 3
    val firstShape=samples*(4L+channels*16L)
    val tail=if(vertices==0)firstShape else firstShape+samples*4L+vertices*24L
    fun track(lane:Int)=when(lane-channels){1->"weight";2->"position";3->"normal";else->null}
    fun rows(lane:Int)=if(lane<=channels+1)samples else vertices
    fun stride(lane:Int)=when{lane==0||lane==channels+1->4;lane<=channels->16;else->12}
    fun offset(lane:Int,index:Int):Long{
        require(lane in 0..last+1)
        if(lane==last+1){require(index==0);return tail}
        require(index in 0 until rows(lane))
        val start=when{
            lane==0->0L
            lane<=channels->samples*(4L+16L*(lane-1))
            lane==channels+1->firstShape
            lane==channels+2->firstShape+samples*4L
            else->firstShape+samples*4L+12L*vertices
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
            if(lane==channels+3)stream("normals",binary+12L*vertices)
        }finally{file.seek(at)}
    }
    fun bind(layout:JSONObject,binary:Long,clock:Long,shape:E04Sculpt,smooth:Boolean):E04ShapeClip{
        val facts=layout.getJSONObject("morph")
        require(vertices>0&&vertices==facts.getInt("vertices")&&facts.get("type")=="POSITION+NORMAL"&&
            facts.get("interpolation")=="STEP"&&shape.vertex in 0 until vertices&&binary>=0&&binary+24L*vertices<=clock)
        val shift=facts.getJSONArray("delta")
        val vector=List(3){shift.getDouble(it).toFloat()}
        require(shift.length()==3&&vector.all{it.isFinite()}&&vector.any{it!=0f})
        return E04ShapeClip(this,shape,smooth,binary,clock,vector)
    }
}

internal data class E04ShapeClip(val layout:E04ClipLayout,val curve:E04Sculpt,val smooth:Boolean,
                                val binary:Long,val clock:Long,val push:List<Float>,val sound:JSONObject?=null){
    fun json()=JSONObject().put("vertices",layout.vertices).put("target",0).put("type","POSITION+NORMAL")
        .put("interpolation","STEP").put("delta",JSONArray(push.map{it.toDouble()}))
        .put("weightStart",clock+layout.firstShape)
        .put("positionStart",clock+layout.offset(layout.channels+2,0))
        .put("normalStart",clock+layout.offset(layout.channels+3,0)).put("shapeSound",sound)
    /** Inspect final bytes, not the transport declaration. Verify measured
     * extrema, sampled pose parity, the terminal hold and normal endpoints.
     * Never materialize a second copy of the rig. */
    fun observe(file:RandomAccessFile,check:()->Unit):Boolean{
        require(file.filePointer==clock+layout.firstShape)
        val block=ByteBuffer.allocate(48*1024).order(ByteOrder.LITTLE_ENDIAN)
        val original=ByteBuffer.allocate(block.capacity()).order(ByteOrder.LITTLE_ENDIAN)
        require((curve.response!=null)==(sound!=null))
        val actual=sound?.let{E04ShapeStem.disclose(curve,it)}
        val chain=actual?.let{E04WeightChain(it.getString("start"))}
        var first=0f;var last=0f;var moves=false
        var start=0
        while(start<layout.samples){
            check()
            val count=minOf(layout.samples-start,block.capacity()/4)
            file.readFully(block.array(),0,count*4)
            block.position(0)
            repeat(count){i->
                val frame=start+i
                val value=block.float
                val keyed=curve.sample(minOf(frame,layout.samples-2),smooth)
                require(value in 0f..1f&&value<=keyed+1e-6)
                if(chain==null)require(abs(keyed-value)<1e-6)
                else if(frame<layout.samples-1)chain.add(frame,value)
                if(frame==0)first=value
                if(frame==layout.samples-1)require(value==last)
                last=value
                moves=moves||value!=first
            }
            start+=count
        }
        if(chain!=null){
            val evidence=checkNotNull(actual)
            require(evidence.getInt("frames")==layout.samples-1&&chain.finish(layout.samples-1)==evidence.get("weightDigest")){
                "The exported weight samples do not match the completed shot."
            }
        }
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
