package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Palette ordinal, exact zero-based shot sample, then local X/Y/Z angles
 * in the right-handed rest frame. No mapping of learned pivots to anatomy. */
internal data class E04PivotKey(val joint:Int,val frame:Int,val angles:List<Double>){
    init{require(joint>=0&&frame>=0&&angles.size==3&&angles.all{it.isFinite()})}
    fun json()=JSONArray().put(joint).put(frame).apply{for(angle in angles)put(angle)}
    companion object{
        fun read(a:JSONArray):E04PivotKey{
            require(a.length()==5&&a.get(0) is Int&&a.get(1) is Int)
            return E04PivotKey(a.getInt(0),a.getInt(1),List(3){a.getDouble(it+2)})
        }
    }
}

internal data class E04Rig(
    val joints:Int,val palette:String,val smooth:Boolean=true,val keys:List<E04PivotKey> = emptyList(),
    val morph:E04Sculpt?=null,
    val additionalMorphs:List<E04Sculpt> = emptyList()
){
    val shapes get()=listOfNotNull(morph)+additionalMorphs
    init{
        require(joints in 1..65536&&NexusCorpusProtocol.sha.matches(palette))
        require(additionalMorphs.none{it.response!=null}&&shapes.distinctBy{it.vertex}.size==shapes.size){"Independent shapes need distinct rest vertices; sound-energy response belongs to the primary shape."}
        require(keys.all{it.joint<joints}&&keys.zipWithNext().all{(a,b)->
            a.joint<b.joint||a.joint==b.joint&&a.frame<b.frame
        }){"Use ordered, unique joint samples from this palette"}
    }
    fun matches(other:E04Rig)=joints==other.joints&&palette==other.palette
    fun json()=JSONObject().put("schema",when{
        additionalMorphs.isNotEmpty()->"e04.pivot-poses/4"
        morph==null->"e04.pivot-poses/1"
        morph.response==null->"e04.pivot-poses/2"
        else->"e04.pivot-poses/3"
    }).put("joints",joints)
        .put("paletteSha256",palette).put("smooth",smooth).put("keys",JSONArray(keys.map{it.json()}))
        .apply{morph?.let{put("morph",it.json())};if(additionalMorphs.isNotEmpty())put("additionalMorphs",JSONArray(additionalMorphs.map{it.json()}))}
    fun at(joint:Int,frame:Int):List<Double>{
        val rows=keys.filter{it.joint==joint}
        val before=rows.lastOrNull{it.frame<=frame}
        val start=before?.angles?:listOf(0.0,0.0,0.0)
        val next=rows.firstOrNull{it.frame>frame}?:return start
        val left=before?.frame?:0
        val t=(frame-left).toDouble()/(next.frame-left)
        val phase=if(smooth)t*t*(3-2*t)else t
        return List(3){start[it]*(1.0-phase)+next.angles[it]*phase}
    }
    fun set(joint:Int,frame:Int,angles:List<Double>):E04Rig{
        val others=keys.filterNot{it.joint==joint&&it.frame==frame}
        return copy(keys=(others+E04PivotKey(joint,frame,angles)).sortedWith(compareBy({it.joint},{it.frame})))
    }
    fun carry()=copy(keys=keys.asReversed().distinctBy{it.joint}.asReversed().map{it.copy(frame=0)},morph=morph?.carry(),additionalMorphs=additionalMorphs.map{it.carry()})
    fun placement(proof:NexusCreativeRig,file:File):JSONObject{
        require(matches(select(proof)))
        val material=proof.detail.getJSONObject("surface").getJSONObject("material")
        return json().put("data",proof.palette).put("sha256",palette)
            .put("baseColor",material.getJSONObject("pbrMetallicRoughness").getJSONArray("baseColorFactor"))
            .put("blend",material.opt("alphaMode")=="BLEND")
            .apply{morph?.let{put("morph",it.placement(file,proof.detail.getJSONObject("surface")))}
                if(additionalMorphs.isNotEmpty())put("additionalMorphs",JSONArray(additionalMorphs.map{it.placement(file,proof.detail.getJSONObject("surface"))}))}
    }
    companion object{
        const val PROJECTION="perspective-pivot-skin/1"
        private val p=NexusCorpusProtocol
        fun read(row:JSONObject):E04Rig{
            val keys=row.getJSONArray("keys")
            val result=E04Rig(row.getInt("joints"),row.getString("paletteSha256"),row.getBoolean("smooth"),
                List(keys.length()){E04PivotKey.read(keys.getJSONArray(it))},row.optJSONObject("morph")?.let{E04Sculpt.read(it)},
                row.optJSONArray("additionalMorphs")?.let{a->List(a.length()){E04Sculpt.read(a.getJSONObject(it))}}?:emptyList())
            require(p.same(result.json(),row))
            return result
        }
        fun select(proof:NexusCreativeRig)=E04Rig(proof.format.getInt("joints"),
            proof.detail.getJSONObject("surface").getString("paletteSha256"))
        fun open(c:Context,item:NexusIntegratedResults.Saved,project:String,distance:Double,signal:CancellationSignal):E04Surface{
            val files=NexusIntegratedResults
            val (actual,file)=files.resolve(c,files.uri(c,item))
            require(item==actual&&actual.project.orEmpty()==project)
            files.verify(file,actual,signal)
            val path=File(file.parentFile,"receipt.json")
            require(path.canonicalFile==path&&path.isFile&&NexusJournalWire.admitLocal(path.length(),copies=12))
            val record=JSONObject(path.readText()).getJSONObject("nativeResult")
            val surface=E04Surface.select(item,distance)
            if(record.has("geometryExchange")){
                val proof=NexusCreativeRig.approve(record,item)
                signal.throwIfCanceled()
                return surface.copy(skin=select(proof))
            }
            require(record.opt("schema")=="nexus.rectified-surface/2"&&record.get("revision")==item.revision&&
                record.get("executable")==item.producer){"Choose Stereo or a direct rig prepared for interchange"}
            return surface
        }

        /** Reopen one page, never allocate jointCount × all model vertices.
         * JOINTS is proven to contain 0..n in order; still compare each
         * ordinal before packing a dense row for the Files page. */
        fun page(input:RandomAccessFile,facts:JSONObject,joints:Int,first:Int,n:Int,signal:CancellationSignal):ByteArray{
            val count=facts.getInt("vertices")
            require(joints in 1..65536&&first>=0&&n in 1..count-first)
            val stride=20+joints*4
            val data=ByteArray(Math.multiplyExact(stride,n))
            val block=ByteArray(Math.multiplyExact(n,16))
            fun span(tag:String,width:Int,dest:Int){
                input.seek(facts.getLong(tag)+first.toLong()*width)
                input.readFully(block,0,n*width)
                repeat(n){i->block.copyInto(data,i*stride+dest,i*width,(i+1)*width)}
            }
            span("positionOffset",12,0)
            span("uvOffset",8,12)
            val bytes=ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
            repeat((joints+3)/4){set->
                signal.throwIfCanceled()
                val offset=facts.getLong("paletteOffset")+set*count.toLong()*24L
                input.seek(offset+8L*first)
                input.readFully(block,0,n*8)
                for(i in 0 until n)for(lane in 0..3){
                    val ordinal=set*4+lane
                    val id=bytes.getShort(i*8+lane*2).toInt() and 65535
                    require(id==if(ordinal<joints)ordinal else 0)
                }
                input.seek(offset+8L*count+16L*first)
                input.readFully(block)
                for(i in 0 until n){
                    val keep=4*minOf(4,joints-set*4)
                    block.copyInto(data,i*stride+20+set*16,i*16,i*16+keep)
                    for(j in keep until 16)require(block[i*16+j]==0.toByte())
                }
            }
            return data
        }
    }

    /** Do not disclose private package IDs, hidden calibration or the
     * retained rig bytes in a movie. The user can grant the GLB separately. */
    fun publication(facts:JSONObject,expectedTrack:Int?,expectedFrames:Int):JSONObject{
        val geometry=facts.getJSONObject("geometry")
        val sample=facts.getJSONObject("placement").getJSONObject("skin")
        require(p.same(sample,json())&&geometry.get("paletteSha256")==palette)
        val receipt=JSONObject().put("materialView","unlit-sRGB-tint-ordered-alpha-4x4")
            .put("paletteSha256",palette).put("skinPoseDigest",facts.getString("skinPoseDigest").also{require(p.sha.matches(it))})
        for(key in listOf("position","uv","index","influence","inverseBind","png")){
            val name=key+"Sha256"
            receipt.put(name,geometry.getString(name).also{require(p.sha.matches(it))})
        }
        require(facts.has("tracking")== (expectedTrack!=null))
        if(expectedTrack!=null)facts.getJSONObject("tracking").let{
            val vertex=it.getInt("vertex")
            val count=it.getInt("frames")
            val digest=it.getString("worldSha256")
            require(vertex==expectedTrack&&vertex in 0 until geometry.getInt("vertices")&&count==expectedFrames&&count>0&&p.sha.matches(digest))
            receipt.put("tracking",JSONObject().put("vertex",vertex).put("frames",count).put("worldSha256",digest))
        }
        require(facts.has("shapeSound")== (morph?.response!=null))
        require(facts.has("speechShape")== (morph?.speech!=null))
        morph?.let{
            require(it.vertex in 0 until geometry.getInt("vertices"))
            if(it.response!=null){
                val sound=facts.getJSONObject("shapeSound")
                require(sound.get("frames")==expectedFrames)
                receipt.put("shapeSound",E04ShapeStem.disclose(it,sound))
            }
            it.speech?.let{speech->
                val observed=facts.getJSONObject("speechShape");val body=p.copy(observed)
                require(body.remove("consumedFrames")==expectedFrames&&p.sha.matches(body.remove("weightDigest") as String)&&p.same(body,speech.json()))
                receipt.put("speechShape",observed)
            }
            receipt.put("shape",it.json()).put("normalSha256",geometry.getString("normalSha256"))
        }
        require(facts.has("additionalSpeechShapes")==additionalMorphs.any{it.speech!=null})
        if(additionalMorphs.isNotEmpty()){
            val additional=additionalMorphs.filter{it.speech!=null}
            val observed=facts.optJSONArray("additionalSpeechShapes")?:JSONArray()
            require(observed.length()==additional.size&&additionalMorphs.all{it.vertex in 0 until geometry.getInt("vertices")})
            additional.forEachIndexed{i,shape->
                val body=p.copy(observed.getJSONObject(i))
                require(body.remove("vertex")==shape.vertex&&body.remove("consumedFrames")==expectedFrames&&p.sha.matches(body.remove("weightDigest") as String)&&p.same(body,checkNotNull(shape.speech).json()))
            }
            if(observed.length()>0)receipt.put("additionalSpeechShapes",observed)
            receipt.put("additionalShapes",JSONArray(additionalMorphs.map{it.json()})).put("normalSha256",geometry.getString("normalSha256"))
        }
        return receipt
    }
}
