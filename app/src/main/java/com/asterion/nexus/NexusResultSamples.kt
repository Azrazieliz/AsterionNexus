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

    private class Pcm(val data:Long,val frames:Long,val rate:Int,val channels:Int,val bits:Int,val stride:Int)
    class FullWave(val wave:Wave,val rms:FloatArray,val fullScaleSamples:Long,val framesPerChannel:Long)
    private fun pcm(r:RandomAccessFile,check:()->Unit):Pcm{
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
        return Pcm(data,length/stride,rate,channels,bits,stride)
    }

    private fun sample(data:ByteArray,offset:Int,bits:Int):Int{
        val width=bits/8
        var value=if(bits==8)(data[offset].toInt() and 255)-128 else data[offset+width-1].toInt()
        for(j in width-2 downTo 0)value=(value shl 8) or (data[offset+j].toInt() and 255)
        return value
    }

    /** Fast compact view: a short interleaved interval per column. */
    fun wave(file:File,check:()->Unit):Wave=RandomAccessFile(file,"r").use{r->
        val pcm=pcm(r,check)
        val frames=pcm.frames
        val data=pcm.data
        val bytesPerFrame=pcm.stride
        val bitsPerSample=pcm.bits
        val peaks=FloatArray(minOf(128L,frames).toInt())
        val bytes=ByteArray(bytesPerFrame*64)
        val width=bitsPerSample/8
        for(i in peaks.indices){
            check()
            val start=frames*i/peaks.size
            val end=frames*(i+1)/peaks.size
            val count=minOf(end-start,64L)
            r.seek(data+(start+(end-start-count)/2)*bytesPerFrame)
            val limit=count.toInt()*bytesPerFrame
            r.readFully(bytes,0,limit)
            for(offset in 0 until limit step width){
                val value=sample(bytes,offset,bitsPerSample)
                peaks[i]=maxOf(peaks[i],(abs(value.toLong()).toDouble()/(1L shl(bitsPerSample-1))).toFloat())
            }
        }
        Wave(frames.toDouble()/pcm.rate,pcm.rate,pcm.channels,pcm.bits,peaks)
    }

    /** Complete full-scale and RMS observations for every interval. Individual
     * samples never stay resident beyond a single interleaved read tile. */
    fun fullWave(file:File,columns:Int,check:()->Unit,progress:(Long,Long)->Unit={_,_->}):FullWave=
        RandomAccessFile(file,"r").use{r->
            require(columns in 1..512)
            val pcm=pcm(r,check)
            val buckets=minOf(columns.toLong(),pcm.frames).toInt()
            val peaks=FloatArray(buckets)
            val rms=FloatArray(buckets)
            val width=pcm.bits/8
            val fullScale=1L shl(pcm.bits-1)
            val scale=1.0/fullScale.toDouble()
            val tile=maxOf(1,128*1024/pcm.stride)
            val bytes=ByteArray(tile*pcm.stride)
            var clipped=0L
            r.seek(pcm.data)
            progress(0L,pcm.frames)
            for(i in 0 until buckets){
                val start=pcm.frames*i/buckets
                val end=pcm.frames*(i+1)/buckets
                var left=end-start
                var peak=0L
                var sum=0.0
                while(left>0L){
                    check()
                    val n=minOf(left,tile.toLong()).toInt()
                    val extent=n*pcm.stride
                    r.readFully(bytes,0,extent)
                    for(offset in 0 until extent step width){
                        val observed=sample(bytes,offset,pcm.bits).toLong()
                        if(observed == -fullScale||observed == fullScale-1)clipped++
                        val magnitude=abs(observed)
                        peak=maxOf(peak,magnitude)
                        val amplitude=magnitude*scale
                        sum+=amplitude*amplitude
                    }
                    left-=n
                }
                peaks[i]=(peak*scale).toFloat()
                rms[i]=sqrt(sum/((end-start)*pcm.channels)).toFloat()
                progress(end,pcm.frames)
            }
            check()
            FullWave(Wave(pcm.frames.toDouble()/pcm.rate,pcm.rate,pcm.channels,pcm.bits,peaks),rms,clipped,pcm.frames)
        }

    data class Tone(val hz:Int,val dbfs:Double)
    data class Spectrum(val fromMs:Long,val untilMs:Long,val tones:List<Tone>)
    /** Hann-windowed tone probes on actual PCM, not a mastering judgment.
     * Keep per-channel powers separate so opposed channels cannot cancel. */
    fun spectrum(file:File,elapsedMs:Long,check:()->Unit):Spectrum=
        RandomAccessFile(file,"r").use{r->
            val p=pcm(r,check)
            require(elapsedMs>=0)
            val center=minOf(p.frames-1,Math.multiplyExact(elapsedMs,p.rate.toLong())/1000L)
            val count=minOf(p.frames,4096L).toInt()
            require(count>=32){"Not enough PCM frames for a spectral window"}
            val first=(center-count/2).coerceIn(0L,p.frames-count)
            val bytes=ByteArray(count*p.stride)
            r.seek(p.data+first*p.stride);r.readFully(bytes)
            val width=p.bits/8
            val normal=1.0/(1L shl(p.bits-1)).toDouble()
            val weights=DoubleArray(count){i->0.5-0.5*cos(2.0*PI*i/(count-1))}
            val sum=weights.sum()
            val tones=buildList{
                for(hz in listOf(63,125,250,500,1000,2000,4000,8000,16000)){
                    if(hz*2>=p.rate||hz.toDouble()*count/p.rate<2.0)continue
                    val w=2.0*PI*hz/p.rate
                    val cosine=DoubleArray(count){cos(w*it)}
                    val sine=DoubleArray(count){sin(w*it)}
                    var power=0.0
                    for(channel in 0 until p.channels){
                        check()
                        var real=0.0;var imag=0.0
                        for(i in 0 until count){
                            val magnitude=sample(bytes,i*p.stride+channel*width,p.bits)*normal*weights[i]
                            real+=magnitude*cosine[i];imag+=magnitude*sine[i]
                        }
                        power+=real*real+imag*imag
                    }
                    val amplitude=2.0*sqrt(power/p.channels)/sum
                    add(Tone(hz,20.0*log10(maxOf(amplitude,1e-8))))
                }
            }
            Spectrum(first*1000L/p.rate,(first+count)*1000L/p.rate,tones)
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
