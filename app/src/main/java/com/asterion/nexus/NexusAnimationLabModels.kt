package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.ByteArrayOutputStream
import kotlin.math.*

/** Independent explicit local motion exercises over real skinned source
 * geometry. These are authored numerical lessons, not professional artwork. */
internal object NexusAnimationLabModels {
    data class Model(val family:String,val action:String,val rest:ByteArray,val animated:ByteArray,val seconds:Double,val channels:Int)
    data class Clip(val document:JSONObject,val binary:ByteArray)
    data class Channel(val node:Int,val path:String,val times:DoubleArray,val values:List<DoubleArray>)
    data class Observation(val action:String,val channels:List<Channel>,val duration:Double,val sourceRotationNormError:Double=0.0,val sourceOrientationsNormalized:Boolean=false)
    fun reopen(raw:ByteArray):Clip{
        val b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        require(b.int==0x46546c67&&b.int==2&&b.int==raw.size)
        val j=b.int;require(j>0&&j<=b.remaining()-4&&b.int==0x4e4f534a)
        val bytes=ByteArray(j);b.get(bytes);val document=JSONObject(bytes.toString(Charsets.UTF_8))
        val n=b.int;require(n>=0&&b.int==0x004e4942&&n==b.remaining())
        val bin=ByteArray(n);b.get(bin);return Clip(document,bin)
    }
    private fun pack(doc:JSONObject,data:ByteArray):ByteArray{
        require(data.size%4==0);doc.getJSONArray("buffers").getJSONObject(0).put("byteLength",data.size)
        val text=doc.toString().toByteArray(Charsets.UTF_8);val padded=(text.size+3) and -4
        val total=Math.addExact(Math.addExact(28,padded),data.size)
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply{
            putInt(0x46546c67).putInt(2).putInt(total).putInt(padded).putInt(0x4e4f534a).put(text)
            repeat(padded-text.size){put(32.toByte())};putInt(data.size).putInt(0x004e4942).put(data)
        }.array()
    }
    fun bindVerifiedAction(raw:ByteArray,action:String):ByteArray{
        val parsed=reopen(raw);val animations=parsed.document.getJSONArray("animations")
        animations.getJSONObject(animations.length()-1).put("name",action)
        val output=pack(parsed.document,parsed.binary);val check=reopen(output)
        require(check.binary.contentEquals(parsed.binary)&&observe(output,last=true).action==action)
        return output
    }
    fun build(family:String,check:()->Unit={}):Model{
        val i=NexusGeometryLabModels.families.indexOf(family);require(i>=0)
        // Different rest topology/material and independent literal action
        // curves. Each family is one indivisible work for partitioning.
        val rest=NexusGeometryLabModels.build(family,detail=24+2*i,check=check).bytes
        val parsed=reopen(rest);val doc=parsed.document
        val action=listOf("Travel right and gently lean left","Rise, rotate and return","Travel forward with alternating bends",
            "Lower the centre and straighten upward","Turn sideways while stepping diagonally","Sway backwards and twist")[i]
        val duration=1.25+i*.25
        val clock=DoubleArray(13){duration*it/12.0}
        val data=ByteArrayOutputStream();data.write(parsed.binary)
        val accessors=doc.getJSONArray("accessors");val views=doc.getJSONArray("bufferViews")
        fun accessor(values:List<DoubleArray>,width:Int,clock:Boolean=false):Int{
            check();while(data.size()%4!=0)data.write(0)
            val offset=data.size();val raw=ByteBuffer.allocate(Math.multiplyExact(Math.multiplyExact(values.size,width),4)).order(ByteOrder.LITTLE_ENDIAN)
            values.forEach{v->require(v.size==width&&v.all(Double::isFinite));v.forEach{raw.putFloat(it.toFloat())}}
            data.write(raw.array());val view=views.length();views.put(JSONObject().put("buffer",0).put("byteOffset",offset).put("byteLength",raw.capacity()))
            val a=JSONObject().put("bufferView",view).put("componentType",5126).put("count",values.size).put("type",when(width){1->"SCALAR";3->"VEC3";4->"VEC4";else->error("width")})
            if(clock)a.put("min",JSONArray().put(values.first()[0])).put("max",JSONArray().put(values.last()[0]))
            return accessors.length().also{accessors.put(a)}
        }
        val input=accessor(clock.map{doubleArrayOf(it)},1,true);val samplers=JSONArray();val channels=JSONArray()
        fun channel(node:Int,path:String,values:List<DoubleArray>){
            val sampler=samplers.length();samplers.put(JSONObject().put("input",input).put("output",accessor(values,if(path=="rotation")4 else 3)).put("interpolation","LINEAR"))
            channels.put(JSONObject().put("sampler",sampler).put("target",JSONObject().put("node",node).put("path",path)))
        }
        val rootRest=doc.getJSONArray("nodes").getJSONObject(1).getJSONArray("translation")
        channel(1,"translation",clock.map{time->
            val t=time/duration;val smooth=t*t*(3-2*t)
            val d=when(i){0->doubleArrayOf(.6*smooth,0.0,0.0);1->doubleArrayOf(0.0,.4*sin(PI*t),0.0)
                2->doubleArrayOf(0.0,.12*sin(2*PI*t),.7*smooth);3->doubleArrayOf(0.0,-.35*sin(PI*t),0.0)
                4->doubleArrayOf(.38*smooth,.1*sin(PI*t),.4*smooth);else->doubleArrayOf(.18*sin(2*PI*t),0.0,-.55*smooth)}
            DoubleArray(3){k->rootRest.getDouble(k)+d[k]}
        })
        for(node in 2..4)channel(node,"rotation",clock.map{time->
            val t=time/duration;val axis=(i+node)%3;val v=(.22+.04*(node-2))*when(i){
                0->sin(PI*t);1->sin(2*PI*t);2->sin(2*PI*t+(node-2)*.65);3->-sin(PI*t);4->t;else->sin(3*PI*t+(node-2)*.3)}
            DoubleArray(4){k->when(k){axis->sin(v/2);3->cos(v/2);else->0.0}}
        })
        doc.put("animations",JSONArray().put(JSONObject().put("name",action).put("samplers",samplers).put("channels",channels)))
        val animated=pack(doc,data.toByteArray())
        return Model(family,action,rest,animated,duration,channels.length())
    }
    /** An independent byte/accessor reader, not the writer's arrays. */
    fun observe(raw:ByteArray,last:Boolean=false,normalizeAuthoredSource:Boolean=false):Observation{
        val parsed=reopen(raw);val d=parsed.document;val animations=d.getJSONArray("animations");require(animations.length()>0)
        val a=animations.getJSONObject(if(last)animations.length()-1 else 0);val samplers=a.getJSONArray("samplers")
        fun accessor(index:Int,width:Int):List<DoubleArray>{
            val access=d.getJSONArray("accessors").getJSONObject(index);require(access.getInt("componentType")==5126&&!access.has("sparse"))
            val count=access.getInt("count");require(count>0&&access.getString("type")==when(width){1->"SCALAR";3->"VEC3";4->"VEC4";else->error("width")})
            val view=d.getJSONArray("bufferViews").getJSONObject(access.getInt("bufferView"));require(view.getInt("buffer")==0)
            val relative=access.optInt("byteOffset");val stride=view.optInt("byteStride",4*width)
            val end=Math.addExact(relative,Math.addExact(Math.multiplyExact(count-1,stride),width*4));require(stride>=width*4&&relative>=0&&end<=view.getInt("byteLength"))
            val offset=Math.addExact(view.optInt("byteOffset"),relative);require(offset>=0&&Math.addExact(view.optInt("byteOffset"),end)<=parsed.binary.size)
            val b=ByteBuffer.wrap(parsed.binary).order(ByteOrder.LITTLE_ENDIAN)
            return List(count){i->DoubleArray(width){k->b.getFloat(offset+i*stride+4*k).toDouble().also{require(it.isFinite())}}}
        }
        val rows=a.getJSONArray("channels");val unique=mutableSetOf<Pair<Int,String>>();val channels=ArrayList<Channel>()
        var normError=0.0
        for(i in 0 until rows.length()){
            val r=rows.getJSONObject(i);val target=r.getJSONObject("target");val path=target.getString("path");val node=target.getInt("node")
            require(node in 0 until d.getJSONArray("nodes").length()&&unique.add(node to path))
            val width=when(path){"translation"->3;"rotation"->4;else->continue}
            val s=samplers.getJSONObject(r.getInt("sampler"));require(s.optString("interpolation","LINEAR")=="LINEAR")
            val times=accessor(s.getInt("input"),1).map{it[0]}.toDoubleArray();val rawValues=accessor(s.getInt("output"),width)
            require(times.size>=2&&rawValues.size==times.size&&times[0]>=0&&times.indices.drop(1).all{times[it]>times[it-1]})
            val values=if(width==4)rawValues.map{q->
                val squared=q.sumOf{it*it};require(squared.isFinite()&&squared>0.0)
                normError=maxOf(normError,abs(squared-1.0))
                if(normalizeAuthoredSource){val n=sqrt(squared);q.map{it/n}.toDoubleArray()}
                else q.also{require(abs(squared-1.0)<1e-4)} // generated output stays strict
            }else rawValues
            channels.add(Channel(node,path,times,values))
        }
        require(channels.isNotEmpty());return Observation(a.optString("name"),channels,channels.maxOf{it.times.last()},normError,normalizeAuthoredSource)
    }
    fun compare(expected:Observation,actual:Observation,rest:Clip):JSONObject{
        require(expected.duration>0&&actual.duration>0)
        val nodes=rest.document.getJSONArray("nodes")
        fun at(channel:Channel,t:Double):DoubleArray{
            val i=channel.times.indexOfFirst{it>=t};if(i==0)return channel.values[0];if(i<0)return channel.values.last()
            val f=(t-channel.times[i-1])/(channel.times[i]-channel.times[i-1]);val x=channel.values[i-1];val y=channel.values[i]
            if(channel.path=="rotation"){
                val dot=x.indices.sumOf{k->x[k]*y[k]};val z=if(dot<0)y.map{-it}.toDoubleArray()else y
                val angle=acos(abs(dot).coerceIn(0.0,1.0));val sin=sin(angle)
                val out=DoubleArray(4){k->if(sin<1e-8)x[k]*(1-f)+z[k]*f else (x[k]*sin((1-f)*angle)+z[k]*sin(f*angle))/sin}
                val length=sqrt(out.sumOf{it*it});return out.map{it/length}.toDoubleArray()
            }
            return DoubleArray(x.size){k->x[k]*(1-f)+y[k]*f}
        }
        fun resting(node:Int,path:String):DoubleArray{
            val source=nodes.getJSONObject(node).optJSONArray(path)
            return if(source!=null)DoubleArray(source.length()){source.getDouble(it)}else if(path=="rotation")doubleArrayOf(0.0,0.0,0.0,1.0)else DoubleArray(3)
        }
        fun error(path:String,a:DoubleArray,z:DoubleArray):Double=if(path=="rotation"){
            val norm=sqrt(a.sumOf{it*it}*z.sumOf{it*it});require(norm>0)
            2*acos((abs(a.indices.sumOf{k->a[k]*z[k]})/norm).coerceIn(0.0,1.0))/PI
        }
            else sqrt(a.indices.sumOf{k->(a[k]-z[k]).pow(2)})/2.0 // exact two-unit authored skeleton
        val source=expected.channels.associateBy{it.node to it.path};val produced=actual.channels.associateBy{it.node to it.path}
        val keys=source.keys+produced.keys;var mismatch=0.0;var restMismatch=0.0;var count=0
        // Common physical time; no motion-retiming to conceal a clock error.
        val times=expected.channels.flatMap{it.times.asList()}.distinct().sorted()
        for((node,path)in keys)for(t in times){
            val base=resting(node,path);val a=source[node to path]?.let{at(it,t)}?:base;val z=produced[node to path]?.let{at(it,t)}?:base
            mismatch+=error(path,a,z);restMismatch+=error(path,a,base);count++
        }
        require(count>0)
        return JSONObject().put("actualIndependentKeyReadback",true).put("expectedTracks",source.size).put("actualTracks",produced.size)
            .put("comparedChannelSamples",count).put("referenceDuration",expected.duration).put("actualDuration",actual.duration)
            .put("motionError",mismatch/count).put("stillRestError",restMismatch/count).put("motionImprovesOnRest",mismatch<restMismatch)
            .put("artisticAcceptance",false)
    }
}
