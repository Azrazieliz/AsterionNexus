package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Compact observations of the actual admitted preview. Do not retain the
 * GLB, independent image payloads, external links or arbitrary extras. */
internal class NexusGltfSurvey private constructor(
    val summary:String,
    private val materials:JSONArray,
    private val textures:JSONArray,
    private val images:List<Texture>,
    val lighting:Boolean
){
    private data class Texture(val info:String,val picture:Bitmap?)
    data class Finish(val title:String,val text:String,val swatch:Int?,val picture:Bitmap?)
    val materialCount get()=materials.length()

    private fun texture(reference:JSONObject):Texture?{
        val source=textures.optJSONObject(reference.optInt("index",-1))?:return null
        val extensions=source.optJSONObject("extensions")
        val image=source.optInt("source",-1).takeIf{it>=0}
            ?:listOf("KHR_texture_basisu","EXT_texture_webp","MSFT_texture_dds").firstNotNullOfOrNull{
                extensions?.optJSONObject(it)?.optInt("source",-1)?.takeIf{index->index>=0}
            }
        return image?.let{images.getOrNull(it)}
    }

    /** Resolve one material on demand; no list of rendered material cards
     * is inflated for a model with many independently authored finishes. */
    fun material(index:Int):Finish{
        val entry=materials.getJSONObject(index)
        val title=entry.optString("name","").take(80).filterNot{it.isISOControl()||it in '\u202a'..'\u202e'||it in '\u2066'..'\u2069'}
        val p=entry.optJSONObject("pbrMetallicRoughness")
        val tint=p?.optJSONArray("baseColorFactor")
        val factors=DoubleArray(4){if(tint==null)1.0 else tint.optDouble(it,Double.NaN)}
        val valid=factors.all{it.isFinite()&&it in 0.0..1.0}
        val swatch=if(valid){
            fun channel(x:Double)=((if(x<=.0031308)12.92*x else 1.055*x.pow(1/2.4)-.055)*255).roundToInt().coerceIn(0,255)
            (255 shl 24) or (channel(factors[0]) shl 16) or (channel(factors[1]) shl 8) or channel(factors[2])
        }else null
        fun number(x:Double)=if(x.isFinite())String.format(Locale.getDefault(),"%.3f",x)else "unknown"
        var picture:Bitmap?=null
        val text=buildString{
            if(valid)append("Base color · linear RGBA\n").append(factors.joinToString("  ",transform=::number))
            else append("Undetermined base color")
            append("\nMetallic · ").append(number(p?.optDouble("metallicFactor",1.0)?:1.0))
            append("   Roughness · ").append(number(p?.optDouble("roughnessFactor",1.0)?:1.0))
            append("\n").append(if(entry.optBoolean("doubleSided"))"Two-sided" else "One-sided")
            append(" · ").append(when(entry.optString("alphaMode","OPAQUE")){"OPAQUE"->"Opaque";"BLEND"->"Alpha blend";"MASK"->"Cutout";else->"Custom alpha"})
            if(entry.optJSONObject("extensions")?.has("KHR_materials_unlit")==true)append(" · Unlit")
            fun map(label:String,info:JSONObject?,base:Boolean=false){
                if(info==null)return
                val selected=texture(info)
                val transform=info.optJSONObject("extensions")?.optJSONObject("KHR_texture_transform")
                val uv=transform?.optInt("texCoord",-1)?.takeIf{it>=0}?:info.optInt("texCoord",0)
                append("\n").append(label).append(" · UV ").append(uv).append(" · ").append(selected?.info?:"Declared map")
                if(base)picture=selected?.picture
            }
            map("Base color",p?.optJSONObject("baseColorTexture"),true)
            map("Metallic / roughness",p?.optJSONObject("metallicRoughnessTexture"))
            map("Normals",entry.optJSONObject("normalTexture"))
            map("Occlusion",entry.optJSONObject("occlusionTexture"))
            map("Emission",entry.optJSONObject("emissiveTexture"))
        }
        return Finish("Material ${index+1} / $materialCount"+if(title.isEmpty())"" else " · $title",text,swatch,picture)
    }

    companion object {
        private fun JSONArray?.count()=this?.length()?:0
        private fun stream(bytes:ByteBuffer,start:Int,size:Int):java.io.InputStream{
            require(start>=0&&size>0&&start<=bytes.limit()-size)
            val selected=bytes.duplicate().apply{position(start);limit(start+size)}.slice()
            return object:java.io.InputStream(){
                override fun read():Int=if(selected.hasRemaining())selected.get().toInt() and 255 else -1
                override fun read(b:ByteArray,off:Int,len:Int):Int{
                    if(len==0)return 0
                    if(!selected.hasRemaining())return -1
                    return minOf(len,selected.remaining()).also{selected.get(b,off,it)}
                }
                override fun skip(n:Long):Long=minOf(n.coerceAtLeast(0L),selected.remaining().toLong()).also{
                    selected.position(selected.position()+it.toInt())
                }
                override fun available()=selected.remaining()
            }
        }
        private fun texturePreview(bytes:ByteBuffer,start:Int,size:Int,mime:String,edge:Int,
                                   charge:(Long)->Unit):Texture{
            val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            val bitmap=mime in setOf("image/png","image/jpeg","image/webp")
            val (w,h)=if(bitmap){
                stream(bytes,start,size).use{BitmapFactory.decodeStream(it,null,options)}
                options.outWidth to options.outHeight
            }else if(mime=="image/ktx2"&&size>=68){
                val buffer=bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                // KTX 2 identifier must actually match its encoded format.
                val magic=byteArrayOf(0xAB.toByte(),0x4B,0x54,0x58,0x20,0x32,0x30,0xBB.toByte(),0x0D,0x0A,0x1A,0x0A)
                require(magic.indices.all{buffer.get(start+it)==magic[it]}){"Invalid KTX2 texture header"}
                val width=buffer.getInt(start+20);val height=buffer.getInt(start+24);val levels=buffer.getInt(start+40)
                require(width>0&&height>0&&buffer.getInt(start+28)==0&&buffer.getInt(start+32) in 0..1&&
                    buffer.getInt(start+36)==1&&levels in 1..(32-Integer.numberOfLeadingZeros(maxOf(width,height)))){"Unsupported KTX2 texture resource dimensions"}
                width to height
            }else if(mime in setOf("image/vnd-ms.dds","image/dds")&&size>=128){
                val buffer=bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                require(buffer.getInt(start)==0x20534444&&buffer.getInt(start+4)==124&&buffer.getInt(start+76)==32){"Invalid DDS header"}
                // A single 2D surface, not an unmeasured cube/array/volume.
                require(buffer.getInt(start+112)==0&&buffer.getInt(start+24) in 0..1&&buffer.getInt(start+84)!=0x30315844){"Unsupported DDS upload layout"}
                buffer.getInt(start+16) to buffer.getInt(start+12)
            }else throw java.io.IOException("Texture native upload extent unavailable: "+mime)
            require(w>0&&h>0){"Invalid encoded texture extent"}
            charge(Math.multiplyExact(w.toLong(),h.toLong()))
            val label="${w}×${h} "+mime.substringAfter('/').uppercase(Locale.ROOT)
            if(!bitmap||edge<16)return Texture(label,null)
            var sample=1
            while(maxOf(w,h).toLong()>edge.toLong()*sample&&sample<(1 shl 29))sample*=2
            options.inJustDecodeBounds=false;options.inSampleSize=sample;options.inScaled=false
            return Texture(label,stream(bytes,start,size).use{BitmapFactory.decodeStream(it,null,options)})
        }
        fun verifyTextureWorkspace(doc:NexusGltfAdmission.Document,bytes:ByteBuffer,signal:CancellationSignal,renderBudget:Long){
            val images=doc.json().optJSONArray("images");val views=doc.json().optJSONArray("bufferViews")
            var remaining=(renderBudget-doc.geometryBytes()).coerceAtLeast(0L)
            for(index in 0 until images.count()){
                signal.throwIfCanceled()
                val image=checkNotNull(images).getJSONObject(index)
                val view=checkNotNull(views).getJSONObject(image.getInt("bufferView"))
                texturePreview(bytes,doc.offset()+view.optInt("byteOffset",0),view.getInt("byteLength"),image.getString("mimeType"),0){pixels->
                    require(pixels<=remaining/12L){"Texture memory workspace exceeded"};remaining-=pixels*12L
                }
            }
        }
        fun read(doc:NexusGltfAdmission.Document,bytes:ByteBuffer,signal:CancellationSignal,renderBudget:Long):NexusGltfSurvey{
            val root=doc.json()
            val images=root.optJSONArray("images")
            val views=root.optJSONArray("bufferViews")
            val available=NexusGltfWorkspace.heapRoom()
            val edge=minOf(256,sqrt((available/64.0/maxOf(1,images.count()))/4.0).toInt())
            var remaining=(renderBudget-doc.geometryBytes()).coerceAtLeast(0L)
            val samples=List(images.count()){index->
                signal.throwIfCanceled()
                val image=checkNotNull(images).getJSONObject(index)
                val view=checkNotNull(views).getJSONObject(image.getInt("bufferView"))
                texturePreview(bytes,doc.offset()+view.optInt("byteOffset",0),
                    view.getInt("byteLength"),image.getString("mimeType"),edge){pixels->
                    // Decoded texture + GPU mip chain + upload/transcode copy.
                    require(pixels<=remaining/12L){"Texture memory workspace exceeded"}
                    remaining-=pixels*12L
                }
            }
            return describe(root,samples)
        }
        internal fun describe(root:JSONObject):NexusGltfSurvey=describe(root,emptyList())
        private fun describe(root:JSONObject,samples:List<Texture>):NexusGltfSurvey{
            val materials=root.optJSONArray("materials")?:JSONArray()
            val textures=root.optJSONArray("textures")?:JSONArray()
            val meshes=root.optJSONArray("meshes")
            val access=root.optJSONArray("accessors")
            val skins=root.optJSONArray("skins")
            var rows=0L;var primitives=0;var triangles=0L;var other=0
            var jointSets=0;var targets=0L;var joints=0L
            val positions=hashSetOf<Int>()
            for(i in 0 until meshes.count()){
                val parts=checkNotNull(meshes).getJSONObject(i).getJSONArray("primitives")
                for(j in 0 until parts.length()){
                    val part=parts.getJSONObject(j)
                    primitives++
                    val attributes=part.getJSONObject("attributes")
                    var sets=0
                    while(attributes.has("JOINTS_$sets")&&attributes.has("WEIGHTS_$sets"))sets++
                    jointSets=maxOf(jointSets,sets)
                    targets+=part.optJSONArray("targets").count()
                    val position=attributes.optInt("POSITION",-1)
                    if(position<0){other++;continue}
                    val vertices=checkNotNull(access).getJSONObject(position).getLong("count")
                    if(positions.add(position))rows+=vertices
                    val corners=if(part.has("indices"))access.getJSONObject(part.getInt("indices")).getLong("count") else vertices
                    when(part.optInt("mode",4)){
                        4->triangles+=corners/3
                        5,6->triangles+=(corners-2).coerceAtLeast(0L)
                        else->other++
                    }
                }
            }
            for(i in 0 until skins.count())joints+=checkNotNull(skins).getJSONObject(i).getJSONArray("joints").length()
            val summary=buildString{
                append("${meshes.count()} meshes · $primitives primitives\n")
                append("$rows position rows · $triangles triangle slots")
                if(other>0)append("\n$other other primitives")
                append("\n${materials.length()} materials · ${samples.size} embedded images")
                append("\n${skins.count()} skins · $joints joint entries")
                if(jointSets>0)append(" · up to $jointSets weight sets")
                append("\n$targets primitive morphs · ${root.optJSONArray("animations").count()} animation clips")
                append("\nCounts describe the file, before instancing or display scaling.")
            }
            val lighting=(0 until materials.length()).any{materials.getJSONObject(it).optJSONObject("extensions")?.has("KHR_materials_unlit")!=true}
            return NexusGltfSurvey(summary,materials,textures,samples,lighting||materials.length()==0)
        }
    }
}
