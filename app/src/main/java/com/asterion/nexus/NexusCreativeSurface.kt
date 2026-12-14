package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Export only NexusStereoSurface's observed geometry. Its local GLB asset.extras
 * includes original identities and private calibration. Replace the *entire*
 * JSON region before the existing range reader seals or exposes a byte. Never
 * grant the private descriptor, copy the mesh, or mutate the retained source.
 */
internal object NexusCreativeSurface {
    private val p=NexusCorpusProtocol
    private const val JSON_START=20
    private fun DataInputStream.little()=Integer.reverseBytes(readInt())
    private fun DataInputStream.scalar()=Float.fromBits(little()).also{require(it.isFinite())}

    class Projection internal constructor(private val privateJson:ByteArray,private val publicJson:ByteArray,
                                          val format:JSONObject,val detail:JSONObject){
        init{require(privateJson.isNotEmpty()&&privateJson.size==publicJson.size)}

        fun project(start:Long,block:ByteArray,n:Int){
            require(start>=0&&n in 0..block.size)
            val end=JSON_START+publicJson.size
            if(start>=end)return
            val first=maxOf(0,JSON_START-start.toInt())
            val stop=minOf(n,end-start.toInt())
            for(i in first until stop){
                val at=start.toInt()+i-JSON_START
                require(block[i]==privateJson[at])
                block[i]=publicJson[at]
            }
        }
        fun digest(file:File,check:()->Unit):String{
            val sha=MessageDigest.getInstance("SHA-256")
            val block=ByteArray(NexusControlSources.MAX_READ)
            var start=0L
            file.inputStream().use{input->
                while(true){
                    check()
                    val n=input.read(block)
                    if(n<0)break
                    require(n>0)
                    project(start,block,n);sha.update(block,0,n);start+=n
                }
            }
            require(start==file.length())
            return p.hex(sha.digest())
        }
    }

    private class Texture(input:InputStream,val extent:Long):FilterInputStream(input){
        var remaining=extent
        override fun read():Int{
            require(remaining>0)
            return super.read().also{require(it>=0);remaining--}
        }
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            if(len==0)return 0
            require(remaining>0)
            return super.read(b,off,minOf(len.toLong(),remaining).toInt()).also{require(it>0);remaining-=it}
        }
    }

    /** One material, one UV set and one embedded image. Build positively from
     * observed dimensions instead of trusting an extensible JSON allow/deny list. */
    internal fun shape(vertices:Int,triangles:Int,png:Long,lo:JSONArray,hi:JSONArray):JSONObject{
        val points=20L*vertices;val faces=12L*triangles
        return JSONObject("""{
          "asset":{"version":"2.0","generator":"Asterion Nexus"},
          "scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
          "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1},"indices":2,"material":0}]}],
          "materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0},"metallicFactor":0,"roughnessFactor":1}}],
          "textures":[{"source":0}],"images":[{"bufferView":2,"mimeType":"image/png"}],
          "buffers":[{"byteLength":${points+faces+png}}],
          "bufferViews":[{"buffer":0,"byteLength":$points,"byteStride":20,"target":34962},
            {"buffer":0,"byteOffset":$points,"byteLength":$faces,"target":34963},
            {"buffer":0,"byteOffset":${points+faces},"byteLength":$png}],
          "accessors":[{"bufferView":0,"componentType":5126,"count":$vertices,"type":"VEC3","min":$lo,"max":$hi},
            {"bufferView":0,"byteOffset":12,"componentType":5126,"count":$vertices,"type":"VEC2"},
            {"bufferView":1,"componentType":5125,"count":${triangles*3},"type":"SCALAR"}]
        }""")
    }

    fun inspect(file:File,privateDigest:String,expected:JSONObject?,
                maximum:Long=NexusControlSources.MAX_BYTES,check:()->Unit):Projection{
        check()
        val length=file.length()
        require(maximum in 64L..0xffff_ffffL&&length in 64L..maximum&&file.canonicalFile==file&&file.isFile)
        val physical=MessageDigest.getInstance("SHA-256")
        return DataInputStream(DigestInputStream(file.inputStream(),physical).buffered(131072)).use{inside->
            with(inside){
                require(little()==0x46546c67&&little()==2&&(little().toLong() and 0xffff_ffffL)==length)
                val jsonBytes=little()
                require(jsonBytes in 4..(1 shl 20)&&jsonBytes%4==0&&little()==0x4e4f534a)
                val privateJson=ByteArray(jsonBytes).also{readFully(it)}
                val source=JSONObject(String(privateJson,Charsets.UTF_8))
                val asset=source.getJSONObject("asset")
                val record=asset.getJSONObject("extras")
                require(record.get("schema")=="nexus.rectified-surface/2"&&record.get("hiddenGeometryConstructed")==false)
                require(expected==null||p.same(record,expected))
                asset.remove("extras")
                val w=record.getInt("fullWidth");val h=record.getInt("fullHeight")
                val vertices=record.getInt("vertices");val triangles=record.getInt("triangles")
                require(w in 32..65536&&h in 32..65536&&vertices>=3&&triangles>0)
                val mesh=20L*vertices+12L*triangles
                val bin=little().toLong() and 0xffff_ffffL
                require(bin>mesh&&length==28+jsonBytes+bin&&little()==0x004e4942)
                val png=source.getJSONArray("bufferViews").getJSONObject(2).getLong("byteLength")
                require(png in 1..bin-mesh&&bin==(mesh+png+3)/4*4)
                val pos=source.getJSONArray("accessors").getJSONObject(0)
                val lo=pos.getJSONArray("min");val hi=pos.getJSONArray("max")
                require(lo.length()==3&&hi.length()==3&&p.same(source,shape(vertices,triangles,png,lo,hi)))

                val min=FloatArray(3){Float.POSITIVE_INFINITY}
                val max=FloatArray(3){Float.NEGATIVE_INFINITY}
                val sections=MessageDigest.getInstance("SHA-256")
                val binary=DataInputStream(DigestInputStream(inside,sections))
                repeat(vertices){vertex->
                    if(vertex%4096==0)check()
                    repeat(3){axis->
                        val v=binary.scalar()
                        if(axis==2)require(v<0)
                        min[axis]=minOf(min[axis],v);max[axis]=maxOf(max[axis],v)
                    }
                    repeat(2){require(binary.scalar() in 0f..1f)}
                }
                val vertexDigest=p.hex(sections.digest())
                fun extent(claim:JSONArray,observed:FloatArray):JSONArray{
                    // Match the writer's tolerance for identical boundary vertices
                    // across two overlapping regions. Publish actual extrema.
                    for(i in 0..2)require(abs(claim.getDouble(i)-observed[i])<=maxOf(1e-6,abs(observed[i])*1e-5))
                    return JSONArray(observed.map{it.toDouble()})
                }
                val lower=extent(lo,min);val upper=extent(hi,max)
                repeat(triangles){triangle->
                    if(triangle%4096==0)check()
                    val a=binary.little();val b=binary.little();val d=binary.little()
                    require(a in 0 until vertices&&b in 0 until vertices&&d in 0 until vertices&&a!=b&&a!=d&&b!=d)
                }
                val indexDigest=p.hex(sections.digest())
                val texture=Texture(binary,png)
                NexusCreativeMedia.png(DataInputStream(texture),w,h,check)
                require(texture.remaining==0L)
                val textureDigest=p.hex(sections.digest())
                repeat((bin-mesh-png).toInt()){require(readUnsignedByte()==0)}
                require(read()==-1&&p.hex(physical.digest())==privateDigest)
                val clean=p.utf8(p.canonical(shape(vertices,triangles,png,lower,upper)))
                require(clean.size<=jsonBytes)
                val padded=ByteArray(jsonBytes){32}
                clean.copyInto(padded)
                val format=JSONObject().put("format","model/gltf-binary").put("version","2.0")
                    .put("unit","meter").put("axes","RH +X right +Y up -Z view").put("topology","triangles")
                    .put("lod",0).put("skin",false).put("morph",false).put("collision",false)
                    .put("textureWidth",w).put("textureHeight",h).put("uv","TEXCOORD_0")
                    .put("material","baked-display-baseColor").put("color","unprofiled-rgba8")
                val detail=JSONObject().put("vertices",vertices).put("triangles",triangles)
                    .put("min",lower).put("max",upper).put("vertexSha256",vertexDigest)
                    .put("indexSha256",indexDigest).put("pngSha256",textureDigest)
                    .put("pngOffset",28L+jsonBytes+mesh).put("pngBytes",png)
                    .put("import","Static observed surface; preserve 1 meter units, winding and UV. No closed volume or dynamic relighting guarantee.")
                Projection(privateJson,padded,format,detail)
            }
        }
    }
}
