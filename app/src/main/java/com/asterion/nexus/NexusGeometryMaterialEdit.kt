package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Editable per-primitive material revision. Append an independent material
 * rather than modifying every primitive sharing the old material. Geometry,
 * UVs, textures, rigs, morphs, animations and unrelated material declarations
 * remain byte-for-byte identical in the BIN and semantically identical in JSON. */
internal object NexusGeometryMaterialEdit {
    data class Surface(val mesh:Int,val primitive:Int,val name:String,val rgba:List<Double>,val metallic:Double,val roughness:Double)
    data class Edit(val mesh:Int,val primitive:Int,val rgba:List<Double>,val metallic:Double,val roughness:Double){
        init{require(mesh>=0&&primitive>=0&&rgba.size==4&&(rgba+metallic+roughness).all{it.isFinite()&&it in 0.0..1.0})}
    }
    data class Result(val sha:String,val bytes:Long,val retainedBufferSha:String)
    private data class Scene(val json:JSONObject,val tail:Long)
    private val p=NexusCorpusProtocol
    private fun read(file:File,signal:CancellationSignal):Scene=read(file,signal::throwIfCanceled)
    private fun read(file:File,active:()->Unit):Scene{
        NexusGeometryRetained.checkGlb(file,file.length(),active)
        return RandomAccessFile(file,"r").use{r->
            r.seek(12);val size=Integer.reverseBytes(r.readInt()).toLong() and 0xffff_ffffL
            val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
            require(size<=Int.MAX_VALUE&&size<=heap/4){"The model scene declarations exceed the available edit workspace"}
            r.seek(20);val raw=ByteArray(size.toInt());r.readFully(raw)
            Scene(JSONObject(String(raw,StandardCharsets.UTF_8)),r.filePointer)
        }
    }
    private fun row(root:JSONObject,mesh:Int,primitive:Int)=root.getJSONArray("meshes").getJSONObject(mesh)
        .getJSONArray("primitives").getJSONObject(primitive)
    private fun material(root:JSONObject,primitive:JSONObject):JSONObject=
        if(primitive.has("material"))root.getJSONArray("materials").getJSONObject(primitive.getInt("material")) else JSONObject()
    private fun factors(mat:JSONObject):JSONObject=mat.optJSONObject("pbrMetallicRoughness")?:JSONObject()
    fun surfaces(file:File,signal:CancellationSignal):List<Surface>{
        val root=read(file,signal).json
        val meshes=root.getJSONArray("meshes")
        val results=ArrayList<Surface>()
        repeat(meshes.length()){m->
            val mesh=meshes.getJSONObject(m); val primitives=mesh.getJSONArray("primitives")
            repeat(primitives.length()){i->
                signal.throwIfCanceled()
                val mat=material(root,primitives.getJSONObject(i));val f=factors(mat)
                val color=f.optJSONArray("baseColorFactor")
                val name=mesh.optString("name").ifBlank{"Mesh "+(m+1)}+" · "+mat.optString("name").ifBlank{"Surface "+(i+1)}
                results.add(Surface(m,i,name,List(4){j->color?.getDouble(j)?:1.0},
                    f.optDouble("metallicFactor",1.0),f.optDouble("roughnessFactor",1.0)))
            }
        }
        return results
    }
    private fun digest(file:File,offset:Long,signal:CancellationSignal):String=digest(file,offset,signal::throwIfCanceled)
    private fun digest(file:File,offset:Long,active:()->Unit):String{
        val md=MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file,"r").use{r->r.seek(offset);val bytes=ByteArray(65536)
            while(true){active();val n=r.read(bytes);if(n<0)break;if(n>0)md.update(bytes,0,n)}}
        return p.hex(md.digest())
    }
    fun verify(file:File,sha:String,signal:CancellationSignal){
        require(digest(file,0,signal)==sha){"The retained editable material revision changed"}
        NexusGeometryRetained.observeEditable(file,file.length(),sha,signal::throwIfCanceled)
    }
    internal fun editedScene(original:JSONObject,edit:Edit):JSONObject{
        val edited=JSONObject(original.toString())
        val primitive=row(edited,edit.mesh,edit.primitive)
        val originalMaterial=if(primitive.has("material"))primitive.getInt("material")else null
        val oldMaterial=material(edited,primitive)
        val cloned=JSONObject(oldMaterial.toString())
        val f=factors(cloned).put("baseColorFactor",JSONArray(edit.rgba))
            .put("metallicFactor",edit.metallic).put("roughnessFactor",edit.roughness)
        cloned.put("pbrMetallicRoughness",f)
        // Do not change alpha mode implicitly: users can shade a transparent
        // surface without destroying established masking/blend semantics.
        val materials=edited.optJSONArray("materials")?:JSONArray().also{edited.put("materials",it)}
        val newMaterial=materials.length();materials.put(cloned)
        primitive.put("material",newMaterial)
        // KHR_animation_pointer addresses a material by its JSON index.
        // Cloning a material without retaining these channels would freeze
        // the edited primitive in every clip while its siblings still move.
        // Keep the original channels/samplers and append exact retargeted
        // channels for the clone; no animation samples or BIN bytes change.
        if(originalMaterial!=null){
            val prefix="/materials/$originalMaterial/"
            val replacement="/materials/$newMaterial/"
            val animations=edited.optJSONArray("animations")?:JSONArray()
            for(a in 0 until animations.length()){
                val channels=animations.getJSONObject(a).getJSONArray("channels")
                val originalCount=channels.length()
                for(i in 0 until originalCount){
                    val channel=channels.getJSONObject(i)
                    val target=channel.optJSONObject("target")?:continue
                    if(target.optString("path")!="pointer")continue
                    val pointer=target.optJSONObject("extensions")?.optJSONObject("KHR_animation_pointer")?.optString("pointer")?:continue
                    if(!pointer.startsWith(prefix))continue
                    val copy=JSONObject(channel.toString())
                    copy.getJSONObject("target").getJSONObject("extensions").getJSONObject("KHR_animation_pointer")
                        .put("pointer",replacement+pointer.removePrefix(prefix))
                    channels.put(copy)
                }
            }
        }
        return edited
    }
    /** An interrupted edit may have fully written its exact candidate but
     * died before publishing its pointer. Independently prove the requested
     * scene and retained BIN on recovery; never rebuild a completed copy. */
    fun recover(source:File,expectedSha:String,target:File,edit:Edit,signal:CancellationSignal):Result=
        recoverExact(source,expectedSha,target,edit,signal::throwIfCanceled)
    internal fun recoverExact(source:File,expectedSha:String,target:File,edit:Edit,active:()->Unit):Result{
        require(source.canonicalFile!=target.canonicalFile&&digest(source,0,active)==expectedSha)
        val before=read(source,active)
        val expected=editedScene(before.json,edit)
        val actual=read(target,active)
        val retainedBuffer=digest(source,before.tail,active)
        require(p.same(actual.json,expected)&&digest(target,actual.tail,active)==retainedBuffer){
            "The interrupted material revision does not match the retained source and requested edit"
        }
        val sha=digest(target,0,active)
        NexusGeometryRetained.observeEditable(target,target.length(),sha,active)
        require(digest(source,0,active)==expectedSha)
        return Result(sha,target.length(),retainedBuffer)
    }
    fun revise(source:File,expectedSha:String,target:File,edit:Edit,signal:CancellationSignal):Result{
        require(source.canonicalFile!=target.canonicalFile&&digest(source,0,signal)==expectedSha)
        val scene=read(source,signal)
        val original=scene.json
        val edited=editedScene(original,edit)
        val utf=edited.toString().toByteArray(StandardCharsets.UTF_8)
        val padding=(4-utf.size%4)%4
        val tailSize=source.length()-scene.tail
        val total=Math.addExact(20L+utf.size+padding,tailSize)
        require(total<=0xffff_ffffL){"The revised scene exceeds the GLB 32-bit file extent"}
        require(NexusPhoneBudget.spendable(target.parentFile!!)>=total){"Free space for a recoverable model revision"}
        // Observe original and derivative independently; do not certify new
        // geometry from valid framing or producer metadata.
        NexusGeometryRetained.observeEditable(source,source.length(),expectedSha,signal::throwIfCanceled)
        val originalBuffer=digest(source,scene.tail,signal)
        try{
            RandomAccessFile(target,"rw").use{out->
                out.setLength(0)
                fun word(v:Long)=out.writeInt(Integer.reverseBytes(v.toInt()))
                word(0x46546c67L);word(2);word(total);word((utf.size+padding).toLong());word(0x4e4f534aL)
                out.write(utf);repeat(padding){out.writeByte(32)}
                RandomAccessFile(source,"r").use{input->
                    input.seek(scene.tail);val bytes=ByteArray(65536)
                    while(true){signal.throwIfCanceled();val n=input.read(bytes);if(n<0)break;if(n>0)out.write(bytes,0,n)}
                };out.fd.sync()
            }
            val reopened=read(target,signal)
            require(p.same(reopened.json,edited)&&digest(target,reopened.tail,signal)==originalBuffer&&
                digest(source,0,signal)==expectedSha){"Material revision did not preserve the exact source model"}
            val sha=digest(target,0,signal)
            verify(target,sha,signal)
            return Result(sha,total,originalBuffer)
        }catch(e:Throwable){target.delete();throw e}
    }
}
