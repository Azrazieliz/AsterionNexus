package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/** One rest-space target in the E04 pose. Public controls refer to a
 * vertex ordinal of a separately authorized rig, never rest geometry. */
internal data class E04ShapeKey(val frame:Int,val value:Double){
    init{require(frame>=0&&value in 0.0..1.0)}
    fun json()=JSONArray().put(frame).put(value)
}
internal data class E04Sculpt(
    val vertex:Int,val radius:Double,val offset:List<Double>,val keys:List<E04ShapeKey>,val response:E04Pulse?=null,val speech:E04SpeechShape?=null
){
    init{
        require(response==null||response.channel=="shape")
        require(speech==null||response==null&&speech.keys==NexusSpeechShape.keyDigest(keys))
        require(vertex>=0&&radius>0&&radius<1&&offset.size==3&&offset.sumOf{it*it}<0.25)
        require(keys.isNotEmpty()&&keys.zipWithNext().all{(a,b)->a.frame<b.frame})
    }
    fun check(frames:Int){
        require(keys.last().frame<frames){"Move or remove shape keys outside this shot"}
        require(offset.any{it!=0.0}){"Give the shape a direction or remove it"}
    }
    fun json()=JSONObject().put("schema","e04.rest-sculpt/1").put("vertex",vertex)
        .put("radius",radius).put("offset",JSONArray(offset)).put("keys",JSONArray(keys.map{it.json()}))
        .put("response",response?.json()).apply{speech?.let{put("speech",it.json())}}
    fun sample(frame:Int,smooth:Boolean):Double{
        val i=keys.binarySearchBy(frame){it.frame}
        if(i>=0)return keys[i].value
        val prior=keys.getOrNull(-i-2)
        val left=prior?.frame?:0
        val before=prior?.value?:0.0
        val after=keys.getOrNull(-i-1)?:return before
        val ratio=(frame-left).toDouble()/(after.frame-left)
        val t=if(smooth)ratio*ratio*(3-2*ratio)else ratio
        return (before*(1-t)+after.value*t).coerceIn(0.0,1.0)
    }
    fun set(frame:Int,value:Double)=copy(speech=null,keys=(keys.filterNot{it.frame==frame}+E04ShapeKey(frame,value)).sortedBy{it.frame})
    fun carry()=copy(speech=null,keys=listOf(keys.last().copy(frame=0)))

    /** max-axis span comes from the actual observed extrema. The selected
     * point has full support and at least one other vertex has zero. */
    fun placement(file:File,facts:JSONObject):JSONObject{
        val count=facts.getInt("vertices")
        require(vertex in 0 until count){"Choose a vertex of this exact model"}
        val rest=RandomAccessFile(file,"r").use{read(it,facts,vertex)}
        val low=facts.getJSONArray("min");val high=facts.getJSONArray("max")
        val span=(0..2).maxOf{i->
            val a=low.getDouble(i).toFloat().toDouble()
            val z=high.getDouble(i).toFloat().toDouble()
            require(rest[i] in a..z)
            max(rest[i]-a,z-rest[i])
        }
        require(span>0&&span.isFinite())
        return json().put("vertices",count).put("rest",JSONArray(rest)).put("span",span)
    }
    companion object{
        fun read(row:JSONObject):E04Sculpt{
            val a=row.getJSONArray("keys")
            val shape=E04Sculpt(row.get("vertex") as Int,row.getDouble("radius"),
                List(3){row.getJSONArray("offset").getDouble(it)},
                List(a.length()){i->
                    val key=a.getJSONArray(i)
                    E04ShapeKey(key.get(0) as Int,key.getDouble(1))
                },row.optJSONObject("response")?.let{E04Pulse.read(it)},row.optJSONObject("speech")?.let{E04SpeechShape.read(it)})
            require(NexusCorpusProtocol.same(shape.json(),row))
            return shape
        }
        private fun read(file:RandomAccessFile,facts:JSONObject,i:Int):List<Double>{
            require(i in 0 until facts.getInt("vertices"))
            file.seek(facts.getLong("positionOffset")+12L*i)
            val buffer=ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            file.readFully(buffer.array())
            return List(3){buffer.float.toDouble().also{require(it.isFinite())}}
        }

        /** Sparse front/side/top study only. Every exact source vertex is
         * still available by ordinal and the native pose uses ALL of them. */
        fun study(c:Context,mesh:E04Surface,project:String,signal:CancellationSignal):E04Landmarks{
            val files=NexusIntegratedResults
            val ref=NexusIntegratedResults.Saved(mesh.result,"E03","",NexusAnimationRigClip.MIME,mesh.file,mesh.size,mesh.sha,0L)
            val (saved,file)=files.resolve(c,files.uri(c,ref))
            require(saved.project==project&&saved.id==mesh.result&&saved.sha==mesh.sha&&saved.file==mesh.file&&
                saved.producer==mesh.producer&&saved.namespace==mesh.namespace&&saved.revision==mesh.revision&&saved.bytes==mesh.size)
            files.verify(file,saved,signal)
            val proof=NexusCreativeRig.reopen(file,saved)
            require(checkNotNull(mesh.skin).matches(E04Rig.select(proof)))
            val facts=proof.detail.getJSONObject("surface")
            val count=facts.getInt("vertices")
            val n=minOf(count,1536)
            val shown=RandomAccessFile(file,"r").use{input->
                List(n){k->
                    signal.throwIfCanceled()
                    val index=(k*(count-1L)/(n-1)).toInt()
                    E04Landmarks.Point(index,read(input,facts,index))
                }
            }
            val low=facts.getJSONArray("min")
            val high=facts.getJSONArray("max")
            val midpoint=List(3){(low.getDouble(it)+high.getDouble(it))/2}
            val size=(0..2).maxOf{high.getDouble(it)-low.getDouble(it)}
            require(size.isFinite()&&size>0)
            return E04Landmarks(count,shown,midpoint,size,file,facts)
        }
        fun exact(study:E04Landmarks,index:Int)=E04Landmarks.Point(index,
            RandomAccessFile(study.path,"r").use{read(it,study.facts,index)})
    }
}
internal class E04Landmarks(
    val count:Int,val shown:List<Point>,val mid:List<Double>,val size:Double,val path:File,val facts:JSONObject
){
    data class Point(val index:Int,val xyz:List<Double>)
}
