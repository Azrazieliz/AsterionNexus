package com.asterion.nexus

import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Independently authored parametric exercises. These are known geometric
 * tasks, not simulated evidence that an untrained E03 already made art.
 * Every model crosses the same original GLB preparation and holdout path. */
internal object NexusGeometryLabModels {
    val families=listOf("ellipsoid","capsule","tapered-vessel","waisted","lobed","curved")
    data class Model(val bytes:ByteArray,val expectedVertices:Int,val expectedTriangles:Int,val family:String)
    private fun array(values:Iterable<*>)=JSONArray(values.toList())
    private fun radius(family:String,t:Double,theta:Double):Double{
        val s=sin(PI*t)
        return when(family){
            "ellipsoid"->s
            "capsule"->s.pow(.45)
            "tapered-vessel"->s.pow(.72)*(.65+.7*t)
            "waisted"->s*(.55+.45*cos(2*PI*t).pow(2))
            "lobed"->s*(1+.18*cos(5*theta)*s)
            "curved"->s*(.85+.22*sin(PI*t))
            else->error("Unknown authored lab surface")
        }
    }
    fun build(family:String,detail:Int=32,check:()->Unit={}):Model=buildVariant(family,detail,true,check)
    fun buildStatic(family:String,detail:Int=32,check:()->Unit={}):Model=buildVariant(family,detail,false,check)
    private fun buildVariant(family:String,detail:Int,rigged:Boolean,check:()->Unit):Model{
        require(family in families&&detail>=16)
        val rings=detail/2;val lon=detail
        val points=ArrayList<DoubleArray>();val tex=ArrayList<DoubleArray>()
        fun point(t:Double,theta:Double){
            val r=if(t==0.0||t==1.0)0.0 else radius(family,t,theta)
            val x=(if(family=="curved").40*sin(PI*t)else 0.0)+r*cos(theta)
            points.add(doubleArrayOf(x,2*t-1,r*sin(theta)*(if(family=="ellipsoid").68 else 1.0)))
            tex.add(doubleArrayOf(theta/(2*PI),t))
        }
        point(0.0,0.0)
        for(i in 1 until rings){check();for(j in 0 until lon)point(i.toDouble()/rings,2*PI*j/lon)}
        point(1.0,0.0)
        val faces=ArrayList<IntArray>()
        fun v(r:Int,j:Int)=1+(r-1)*lon+(j+lon)%lon
        for(j in 0 until lon)faces.add(intArrayOf(0,v(1,j),v(1,j+1)))
        for(i in 1 until rings-1){check();for(j in 0 until lon){
            val a=v(i,j);val b=v(i+1,j);val d=v(i,j+1);val e=v(i+1,j+1)
            faces.add(intArrayOf(a,b,d));faces.add(intArrayOf(d,b,e))
        }}
        for(j in 0 until lon)faces.add(intArrayOf(points.lastIndex,v(rings-1,j+1),v(rings-1,j)))
        // Area-weighted actual normals and independent triangle incidence.
        val normals=Array(points.size){DoubleArray(3)}
        val edges=hashMapOf<Pair<Int,Int>,Int>()
        for(f in faces){val a=points[f[0]];val b=points[f[1]];val c=points[f[2]]
            val x=DoubleArray(3){b[it]-a[it]};val y=DoubleArray(3){c[it]-a[it]}
            val cross=doubleArrayOf(x[1]*y[2]-x[2]*y[1],x[2]*y[0]-x[0]*y[2],x[0]*y[1]-x[1]*y[0])
            require(cross.sumOf{it*it}>1e-18)
            for(i in f)for(k in 0..2)normals[i][k]+=cross[k]
            for(k in 0..2){val p=f[k];val q=f[(k+1)%3];val e=min(p,q) to max(p,q);edges[e]=(edges[e]?:0)+1}
        }
        require(edges.values.all{it==2})
        for(n in normals){val len=sqrt(n.sumOf{it*it});require(len>0);for(k in n.indices)n[k]/=len}
        val binary=ByteArrayOutputStream()
        val views=JSONArray();val accessors=JSONArray()
        fun view(bytes:ByteArray,target:Int?=null):Int{
            while(binary.size()%4!=0)binary.write(0)
            val id=views.length();val row=JSONObject().put("buffer",0).put("byteOffset",binary.size()).put("byteLength",bytes.size)
            if(target!=null)row.put("target",target);views.put(row);binary.write(bytes);return id
        }
        fun floats(values:List<Double>)=ByteBuffer.allocate(values.size*4).order(ByteOrder.LITTLE_ENDIAN).apply{
            values.forEach{putFloat(it.toFloat())}
        }.array()
        fun accessor(data:ByteArray,count:Int,type:String,component:Int,target:Int?=null,range:Pair<List<Double>,List<Double>>?=null):Int{
            val id=accessors.length();val row=JSONObject().put("bufferView",view(data,target)).put("componentType",component).put("count",count).put("type",type)
            range?.let{row.put("min",array(it.first)).put("max",array(it.second))};accessors.put(row);return id
        }
        val p=accessor(floats(points.flatMap{it.toList()}),points.size,"VEC3",5126,34962,
            (0..2).map{k->points.minOf{it[k]}} to (0..2).map{k->points.maxOf{it[k]}})
        val n=accessor(floats(normals.flatMap{it.toList()}),points.size,"VEC3",5126,34962)
        val uv=accessor(floats(tex.flatMap{it.toList()}),points.size,"VEC2",5126,34962)
        val jointAccessors=if(rigged){
            val joints=ByteBuffer.allocate(points.size*8).order(ByteOrder.LITTLE_ENDIAN)
            val weights=ArrayList<Double>()
            for(a in points){
                val q=((a[1]+1)*1.5).coerceIn(0.0,3.0);val lo=floor(q).toInt();val high=min(3,lo+1);val w=q-lo
                joints.putShort(lo.toShort()).putShort(high.toShort()).putShort(0).putShort(0)
                weights.addAll(listOf(1-w,w,0.0,0.0))
            }
            accessor(joints.array(),points.size,"VEC4",5123,34962) to accessor(floats(weights),points.size,"VEC4",5126,34962)
        }else null
        val indices=ByteBuffer.allocate(faces.size*12).order(ByteOrder.LITTLE_ENDIAN)
        faces.forEach{f->f.forEach{indices.putInt(it)}}
        val ix=accessor(indices.array(),faces.size*3,"SCALAR",5125,34963)
        val ib=if(rigged){val binds=ArrayList<Double>()
            for(j in 0..3){for(k in 0..15)binds.add(when(k){0,5,10,15->1.0;13->1.0-j*2.0/3;else->0.0})}
            accessor(floats(binds),4,"MAT4",5126)
        }else null
        // A self-contained, deterministic lossless texture, independent of
        // Android bitmap implementations and suitable for local test readback.
        val png=ByteArrayOutputStream()
        val out=DataOutputStream(png)
        out.write(byteArrayOf(137.toByte(),80,78,71,13,10,26,10))
        fun chunk(name:String,bytes:ByteArray){
            val kind=name.toByteArray(Charsets.US_ASCII)
            val crc=CRC32().apply{update(kind);update(bytes)}
            out.writeInt(bytes.size);out.write(kind);out.write(bytes);out.writeInt(crc.value.toInt())
        }
        val header=ByteBuffer.allocate(13).putInt(64).putInt(64).put(8).put(2).put(0).put(0).put(0).array()
        chunk("IHDR",header)
        val compressed=ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use{pixels->
            for(y in 0..63){check();pixels.write(0);for(x in 0..63){
                val grid=(x/8+y/8)%2
                pixels.write((70+grid*90+families.indexOf(family)*9).coerceAtMost(255))
                pixels.write(70+y*2);pixels.write(100+x*2)
            }}
        }
        chunk("IDAT",compressed.toByteArray());chunk("IEND",byteArrayOf())
        val im=view(png.toByteArray())
        while(binary.size()%4!=0)binary.write(0)
        val data=binary.toByteArray()
        val nodes=JSONArray().put(JSONObject().put("name","Procedural $family").put("mesh",0).also{if(rigged)it.put("skin",0)})
        if(rigged)for(j in 0..3){
            val node=JSONObject().put("name","Lab joint $j").put("translation",array(listOf(0.0,if(j==0)-1.0 else 2.0/3,0.0)))
            if(j<3)node.put("children",array(listOf(j+2)));nodes.put(node)
        }
        val attributes=JSONObject().put("POSITION",p).put("NORMAL",n).put("TEXCOORD_0",uv).also{
            jointAccessors?.let{(ji,wt)->it.put("JOINTS_0",ji).put("WEIGHTS_0",wt)}
        }
        val doc=JSONObject().put("asset",JSONObject().put("version","2.0").put("generator","Asterion geometry laboratory"))
            .put("scene",0).put("scenes",JSONArray().put(JSONObject().put("nodes",array(if(rigged)listOf(0,1)else listOf(0)))))
            .put("nodes",nodes).also{if(rigged)it.put("skins",JSONArray().put(JSONObject().put("joints",array(listOf(1,2,3,4))).put("skeleton",1).put("inverseBindMatrices",checkNotNull(ib))))}
            .put("meshes",JSONArray().put(JSONObject().put("primitives",JSONArray().put(JSONObject()
                .put("attributes",attributes).put("indices",ix).put("material",0).put("mode",4)))))
            .put("materials",JSONArray().put(JSONObject().put("pbrMetallicRoughness",JSONObject().put("baseColorTexture",JSONObject().put("index",0))
                .put("metallicFactor",0.0).put("roughnessFactor",0.8))))
            .put("textures",JSONArray().put(JSONObject().put("source",0)))
            .put("images",JSONArray().put(JSONObject().put("bufferView",im).put("mimeType","image/png")))
            .put("buffers",JSONArray().put(JSONObject().put("byteLength",data.size))).put("bufferViews",views).put("accessors",accessors)
        val json=doc.toString().toByteArray(Charsets.UTF_8);val padded=(json.size+3) and -4
        val total=28+padded+data.size
        val glb=ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).putInt(0x46546c67).putInt(2).putInt(total)
            .putInt(padded).putInt(0x4e4f534a).put(json)
        repeat(padded-json.size){glb.put(32.toByte())}
        glb.putInt(data.size).putInt(0x004e4942).put(data)
        return Model(glb.array(),points.size,faces.size,family)
    }
}
