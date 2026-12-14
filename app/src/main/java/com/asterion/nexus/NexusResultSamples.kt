package com.asterion.nexus

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import kotlin.math.*

/** Bounded display samples of retained artifacts. Never a replacement for, or
 * modification of, the original. Offsets are Long even for the final RIFF/GLB
 * pages, and refer to the current file only. */
internal object NexusResultSamples {
    class Wave(val seconds:Double,val rate:Int,val channels:Int,val bits:Int,val peaks:FloatArray)
    class Mesh(val vertices:Int,val triangles:Int,val materials:Int,val skins:Int,val animations:Int,
               val points:FloatArray)
    private fun RandomAccessFile.u32()=Integer.reverseBytes(readInt()).toLong() and 0xffffffffL
    private fun RandomAccessFile.u16()=java.lang.Short.reverseBytes(readShort()).toInt() and 65535
    private fun RandomAccessFile.tag()=ByteArray(4).also{readFully(it)}.toString(Charsets.US_ASCII)

    /** Read a short interleaved interval per column, not one channel, not the
     * first seconds of the recording, and not a made-up waveform. */
    fun wave(file:File,check:()->Unit):Wave=RandomAccessFile(file,"r").use{r->
        require(r.tag()=="RIFF"&&r.u32()==r.length()-8&&r.tag()=="WAVE")
        var channels=0;var rate=0;var bits=0;var stride=0
        var data=-1L;var length=-1L
        while(r.filePointer<r.length()){
            check()
            val tag=r.tag();val extent=r.u32();val begin=r.filePointer
            require(extent<=r.length()-begin)
            when(tag){
                "fmt "->{
                    require(extent>=16&&channels==0&&r.u16()==1)
                    channels=r.u16();val sampleRate=r.u32();val byteRate=r.u32()
                    stride=r.u16();bits=r.u16()
                    require(channels in 1..32&&bits in setOf(8,16,24,32)&&stride==channels*bits/8)
                    require(sampleRate in 1L..Int.MAX_VALUE.toLong()&&stride*sampleRate==byteRate)
                    rate=sampleRate.toInt()
                }
                "data"->{require(data<0);data=begin;length=extent}
            }
            // Some Nexus RIFF writers omit padding after the very last odd block.
            r.seek(begin+extent+if(begin+extent<r.length())extent%2 else 0)
        }
        require(stride>0&&data>=0&&length>0&&length%stride==0L)
        val frames=length/stride
        val peaks=FloatArray(minOf(128L,frames).toInt())
        val bytes=ByteArray(stride*64)
        val width=bits/8
        for(i in peaks.indices){
            check()
            val start=frames*i/peaks.size
            val end=frames*(i+1)/peaks.size
            val count=minOf(end-start,64L)
            r.seek(data+(start+(end-start-count)/2)*stride)
            val limit=count.toInt()*stride
            r.readFully(bytes,0,limit)
            for(offset in 0 until limit step width){
                var value=if(bits==8)(bytes[offset].toInt() and 255)-128 else bytes[offset+width-1].toInt()
                for(j in width-2 downTo 0)value=(value shl 8) or (bytes[offset+j].toInt() and 255)
                peaks[i]=maxOf(peaks[i],(abs(value.toLong()).toDouble()/(1L shl(bits-1))).toFloat())
            }
        }
        Wave(frames.toDouble()/rate,rate,channels,bits,peaks)
    }

    /** Preview the first triangle primitive's *actual* topology in object space.
     * Full material, rig, transformations and all other meshes belong to the
     * existing 3D viewer. Never fetch external glTF resources for a thumbnail. */
    fun mesh(file:File,check:()->Unit):Mesh=RandomAccessFile(file,"r").use{r->
        check()
        require(r.tag()=="glTF"&&r.u32()==2L&&r.u32()==r.length())
        val size=r.u32()
        require(size in 2..minOf(2L*1024*1024,r.length()-20)&&r.tag()=="JSON")
        val doc=JSONObject(ByteArray(size.toInt()).also{r.readFully(it)}.toString(Charsets.UTF_8))
        val data=r.u32()
        require(r.tag()=="BIN\u0000"&&data<=r.length()-r.filePointer)
        val binStart=r.filePointer
        val buffer=doc.getJSONArray("buffers").getJSONObject(0)
        val extent=buffer.getLong("byteLength")
        require(!buffer.has("uri")&&extent in 1..data)
        val primitive=doc.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0)
        require(primitive.optInt("mode",4)==4)
        class Access(val begin:Long,val stride:Int,val count:Int,val type:Int)
        fun access(index:Int,position:Boolean):Access{
            val field=doc.getJSONArray("accessors").getJSONObject(index)
            require(!field.has("sparse")&&!field.optBoolean("normalized"))
            val view=doc.getJSONArray("bufferViews").getJSONObject(field.getInt("bufferView"))
            require(view.getInt("buffer")==0)
            val type=field.getInt("componentType")
            val width=if(position){
                require(type==5126&&field.getString("type")=="VEC3")
                12
            }else{
                require(field.getString("type")=="SCALAR")
                when(type){5121->1;5123->2;5125->4;else->error("Unsupported indices")}
            }
            val offset=view.optLong("byteOffset",0)
            val length=view.getLong("byteLength")
            val start=field.optLong("byteOffset",0)
            val stride=view.optInt("byteStride",width)
            val count=field.getLong("count")
            require(offset in 0..extent&&length in 1..extent-offset&&start in 0..length)
            require(stride in width..252&&count in 1L..Int.MAX_VALUE.toLong()&&(count-1)*stride+width<=length-start)
            return Access(binStart+offset+start,stride,count.toInt(),type)
        }
        val vertices=access(primitive.getJSONObject("attributes").getInt("POSITION"),true)
        val indices=if(primitive.has("indices"))access(primitive.getInt("indices"),false) else null
        val count=indices?.count?:vertices.count
        require(count>0&&count%3==0)
        val triangles=count/3
        val chosen=minOf(256,triangles)
        val xyz=FloatArray(chosen*9)
        val lower=DoubleArray(3){Double.POSITIVE_INFINITY}
        val upper=DoubleArray(3){Double.NEGATIVE_INFINITY}
        val scratch=ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        for(i in 0 until chosen){
            check()
            val first=(i.toLong()*(triangles-1)/max(1,chosen-1)).toInt()*3
            repeat(3){k->
                val index=if(indices==null)first+k else{
                    r.seek(indices.begin+(first+k).toLong()*indices.stride)
                    when(indices.type){5121->r.readUnsignedByte();5123->r.u16();else->r.u32().toInt()}
                }
                require(index in 0 until vertices.count)
                r.seek(vertices.begin+index.toLong()*vertices.stride)
                r.readFully(scratch.array())
                repeat(3){j->
                    val v=scratch.getFloat(j*4)
                    require(v.isFinite())
                    xyz[i*9+k*3+j]=v
                    lower[j]=min(lower[j],v.toDouble());upper[j]=max(upper[j],v.toDouble())
                }
            }
        }
        val scale=(0..2).maxOf{upper[it]-lower[it]}
        require(scale.isFinite()&&scale>0)
        for(i in xyz.indices){
            val j=i%3
            xyz[i]=((xyz[i]-(lower[j]+upper[j])/2)/scale).toFloat()
        }
        Mesh(vertices.count,triangles,doc.optJSONArray("materials")?.length()?:0,doc.optJSONArray("skins")?.length()?:0,
            doc.optJSONArray("animations")?.length()?:0,xyz)
    }
}
