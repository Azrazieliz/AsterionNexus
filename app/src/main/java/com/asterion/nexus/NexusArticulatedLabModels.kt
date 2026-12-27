package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/** Independently authored branched articulated objects, with two separate
 * closed weighted surfaces in one actual bind chart. Exercise extent is
 * deliberately small enough to teach complete pages, not a product limit. */
internal object NexusArticulatedLabModels {
    private fun array(v:Iterable<*>)=JSONArray(v.toList())
    fun build(family:String,check:()->Unit={}):NexusGeometryLabModels.Model{
        val variant=NexusGeometryLabModels.families.indexOf(family);require(variant>=0)
        val binary=ByteArrayOutputStream();val views=JSONArray();val accessors=JSONArray()
        fun floats(v:List<Float>)=ByteBuffer.allocate(v.size*4).order(ByteOrder.LITTLE_ENDIAN).apply{v.forEach{putFloat(it)}}.array()
        fun accessor(bytes:ByteArray,count:Int,type:String,component:Int,target:Int?=null):Int{
            while(binary.size()%4!=0)binary.write(0)
            val view=JSONObject().put("buffer",0).put("byteOffset",binary.size()).put("byteLength",bytes.size)
            target?.let{view.put("target",it)}
            val index=views.length();views.put(view);binary.write(bytes)
            val id=accessors.length();accessors.put(JSONObject().put("bufferView",index).put("componentType",component).put("count",count).put("type",type));return id
        }
        val primitives=JSONArray();val materials=JSONArray()
        val jointX=1f+0.125f*variant
        val jointY=0.25f*(variant%3)
        val axis=listOf(floatArrayOf(1f,0f,0f),floatArrayOf(-1f,0f,0f),
            floatArrayOf(0f,1f,0f),floatArrayOf(0f,-1f,0f),floatArrayOf(0f,0f,1f),floatArrayOf(0f,0f,-1f))
        // Eight independently authored consistently oriented triangular faces.
        val faces=listOf(0,2,4,2,1,4,1,3,4,3,0,4,2,0,5,1,2,5,3,1,5,0,3,5)
        for(part in 0..1){
            check()
            val sign=if(part==0)-1f else 1f
            val radius=floatArrayOf(.25f+.04f*variant,.5f+.03f*(variant+part),.3f+.025f*part)
            val center=floatArrayOf(sign*jointX,jointY,0f)
            val vertices=axis.flatMap{v->(0..2).map{k->center[k]+radius[k]*v[k]}}
            val normals=axis.flatMap{v->val n=(0..2).map{k->v[k]/radius[k]};val l=sqrt(n.sumOf{(it*it).toDouble()}).toFloat();n.map{it/l}}
            val position=accessor(floats(vertices),6,"VEC3",5126,34962)
            accessors.getJSONObject(position).put("min",array((0..2).map{k->center[k]-radius[k]})).put("max",array((0..2).map{k->center[k]+radius[k]}))
            val normal=accessor(floats(normals),6,"VEC3",5126,34962)
            val uv=accessor(floats(listOf(1f,.5f,0f,.5f,.5f,1f,.5f,0f,.75f,.5f,.25f,.5f)),6,"VEC2",5126,34962)
            val ids=ByteArray(6*4){if(it%4==0)(part+1).toByte() else 0}
            val weights=(0..5).flatMap{i->val w=if(i==part).5f else .75f;listOf(w,1f-w,0f,0f)}
            val ji=accessor(ids,6,"VEC4",5121,34962)
            val wt=accessor(floats(weights),6,"VEC4",5126,34962)
            val ix=accessor(faces.map(Int::toByte).toByteArray(),faces.size,"SCALAR",5121,34963)
            primitives.put(JSONObject().put("attributes",JSONObject().put("POSITION",position).put("NORMAL",normal).put("TEXCOORD_0",uv)
                .put("JOINTS_0",ji).put("WEIGHTS_0",wt)).put("indices",ix).put("material",part).put("mode",4))
            materials.put(JSONObject().put("name",if(part==0)"left shell" else "right shell")
                .put("pbrMetallicRoughness",JSONObject().put("baseColorFactor",array(if(part==0)listOf(.7,.2,.1,1.0)else listOf(.1,.2,.7,1.0)))
                    .put("metallicFactor",if(part==0).2 else .65).put("roughnessFactor",.5)))
        }
        val inverses=(0..2).flatMap{joint->
            val x=when(joint){1->jointX;2->-jointX;else->0f}
            (0..15).map{k->when(k){0,5,10,15->1f;12->x;13->if(joint==0)0f else -jointY;else->0f}}
        }
        val inverseBind=accessor(floats(inverses),3,"MAT4",5126)
        while(binary.size()%4!=0)binary.write(0)
        val data=binary.toByteArray()
        val nodes=JSONArray().put(JSONObject().put("name","shell").put("mesh",0).put("skin",0))
            .put(JSONObject().put("name","root").put("children",array(listOf(2,3))))
            .put(JSONObject().put("name","left").put("translation",array(listOf(-jointX,jointY,0f))))
            .put(JSONObject().put("name","right").put("translation",array(listOf(jointX,jointY,0f))))
        val doc=JSONObject().put("asset",JSONObject().put("version","2.0").put("generator","Asterion independent articulated laboratory"))
            .put("scene",0).put("scenes",JSONArray().put(JSONObject().put("name","Rig $family").put("nodes",array(listOf(0,1)))))
            .put("nodes",nodes).put("skins",JSONArray().put(JSONObject().put("skeleton",1).put("joints",array(listOf(1,2,3))).put("inverseBindMatrices",inverseBind)))
            .put("meshes",JSONArray().put(JSONObject().put("primitives",primitives))).put("materials",materials)
            .put("buffers",JSONArray().put(JSONObject().put("byteLength",data.size))).put("bufferViews",views).put("accessors",accessors)
        val json=doc.toString().toByteArray(Charsets.UTF_8);val padded=(json.size+3) and -4
        val length=28+padded+data.size;val glb=ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x46546c67).putInt(2).putInt(length).putInt(padded).putInt(0x4e4f534a).put(json)
        repeat(padded-json.size){glb.put(32.toByte())}
        glb.putInt(data.size).putInt(0x004e4942).put(data)
        return NexusGeometryLabModels.Model(glb.array(),12,16,family)
    }
}
