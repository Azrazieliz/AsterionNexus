package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/** Witness for the actual nativeMeasuredGeometry artifact, not an edit or delivery grant. */
internal object NexusGeometryRetained {
    const val MIME="model/gltf-binary"
    const val FILE="output-0.glb"
    private val p=NexusCorpusProtocol

    data class Proof(val operation:String,val resource:String,val bytes:Long,val sha:String,val namespace:String,
                     val revision:String,val producer:String,val request:String,val knowledge:String,val route:String,val task:String?){
        fun checkSaved(item:NexusIntegratedResults.Saved,id:String,project:String?){
            require(item.id==id&&item.profile=="E03"&&item.file==FILE&&item.mime==MIME&&item.bytes==bytes&&item.sha==sha&&
                item.namespace==namespace&&item.revision==revision&&item.producer==producer&&item.project.orEmpty()==project.orEmpty()){
                "The saved model does not match this native operation."
            }
        }
    }

    fun proof(result:JSONObject,namespace:String,revision:String,producer:String):Proof {
        val artifacts=result.getJSONArray("artifacts")
        require(result.get("namespace")==namespace&&result.get("revision")==revision&&result.get("sourceRevision")==revision&&
            namespace.isNotBlank()&&p.sha.matches(revision)&&p.sha.matches(producer)&&artifacts.length()==1)
        val a=artifacts.getJSONObject(0)
        val resource=a.getString("resource")
        require(a.get("namespace")==namespace&&a.get("revision")==revision&&a.get("mime")==MIME&&
            a.get("outputView")==false&&a.get("id")==resource&&resource.isNotBlank()){
            "The native operation did not return its own complete GLB."
        }
        val request=result.getJSONObject("geometryRequest")
        val route=request.getString("schema")
        require(route in setOf("nexus.direct-geometry/1","nexus.measured-geometry/1")&&
            request.get("producer")==producer&&request.get("revision")==revision&&request.get("zeroSeed")==true)
        val operation=result.getString("operationDigest")
        val sha=a.getString("sha256")
        val direction=request.getString("instructionDigest")
        val knowledge=request.getString("knowledgeDigest")
        require(listOf(operation,sha,direction,knowledge).all(p.sha::matches))
        val task=if(!result.has("signedTask"))null else result.getJSONObject("signedTask").let{binding->
            val receiver=binding.getJSONObject("receiver")
            require(route=="nexus.direct-geometry/1"&&binding.get("schema")=="nexus.retained-signed-task/1"&&
                p.sha.matches(binding.getString("taskDigest"))&&p.uuid.matches(binding.getString("issuer"))&&
                binding.get("issuer")!=namespace&&binding.get("issuer")!=binding.getJSONObject("carrier").get("namespace")&&
                receiver.get("profile")=="E03"&&receiver.get("namespace")==namespace&&
                receiver.get("revision")==revision&&receiver.get("sha256")==producer)
            p.digest(binding)
        }
        return Proof(operation,resource,p.integer(a,"size",36L,0xffff_ffffL),sha,namespace,revision,producer,direction,knowledge,route,task)
    }

    /** Independently reopen the portable model and measure actual active
     * geometry, material UV bindings and assembled skin, not producer metadata.
     * Reserve working space from live heap headroom. The JVM ByteBuffer address
     * range is an implementation requirement, not a model complexity target. */
    fun observeEditable(file:File,bytes:Long,sha:String,active:()->Unit):JSONObject {
        checkGlb(file,bytes,active)
        require(p.sha.matches(sha))
        val runtime=Runtime.getRuntime()
        val free=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
        require(free>0&&bytes<=Int.MAX_VALUE.toLong()){"Editable model qualification needs an available mapped source workspace"}
        val observation=RandomAccessFile(file,"r").use{r->
            NexusGeometryTrialObservation.inspect(r.channel.map(FileChannel.MapMode.READ_ONLY,0,bytes),
                active,bytes,free/4,assemblyReadback=true)
        }
        checkEditableObservation(observation)
        return JSONObject().put("schema","nexus.editable-glb-readback/1").put("artifactSha256",sha)
            .put("artifactBytes",bytes).put("observation",observation)
    }
    internal fun checkEditableObservation(row:JSONObject){
        require(row.getBoolean("independentStructuralReadback")&&row.getLong("vertices")>0&&
            row.getLong("triangles")>0&&row.getLong("measuredTriangles")==row.getLong("triangles")&&
            row.getLong("unmeasuredPrimitives")==0L&&row.getDouble("localSurfaceArea").let{it.isFinite()&&it>0.0}){
            "The reopened model contains incomplete or unusable geometry."
        }
        val assembly=row.getJSONObject("assemblyReadback")
        require(assembly.getLong("unmeasuredTriangles")==0L&&assembly.getDouble("worldSurfaceArea").let{it.isFinite()&&it>0.0}&&
            assembly.getLong("missingTextureCoordinates")==0L&&
            assembly.getLong("completeSkinPrimitives")==row.getLong("riggedPrimitives")&&
            assembly.getLong("completeWeightPrimitives")==row.getLong("riggedPrimitives")){
            "The reopened model does not establish usable assembled skin or material bindings."
        }
        val defects=row.getJSONArray("localDefects")
        val invalid=setOf("default-skin-collapsed-face","world-transform-collapsed-face",
            "unweighted-skinned-vertex","out-of-palette-weighted-joint","invalid-skin-weight","unbound-texture-coordinate")
        require((0 until defects.length()).none{index->val d=defects.getJSONObject(index)
            d.getString("defect") in invalid&&d.getLong("count")>0}){
            "The reopened editable model has invalid skeletal deformation or texture coordinates."
        }
    }
    fun checkEditableReceipt(studio:JSONObject,item:NexusIntegratedResults.Saved){
        // Previously retained results are not reconstructed or relabelled.
        if(studio.optString("schema")!="nexus.geometry-studio/2")return
        val readback=studio.getJSONObject("editableGlbReadback")
        require(readback.getString("schema")=="nexus.editable-glb-readback/1"&&
            readback.getString("artifactSha256")==item.sha&&readback.getLong("artifactBytes")==item.bytes)
        checkEditableObservation(readback.getJSONObject("observation"))
    }

    /** The signed producer emits one v2 JSON chunk and one embedded BIN chunk.
     * Check both extents against the exact stage without loading the mesh.
     * This is a framing check, not interchange or independent quality approval. */
    fun checkGlb(file:File,bytes:Long,active:()->Unit){
        active()
        require(file.canonicalFile==file&&file.isFile&&bytes in 36L..0xffff_ffffL)
        RandomAccessFile(file,"r").use{r->
            fun word()=Integer.reverseBytes(r.readInt()).toLong() and 0xffff_ffffL
            require(r.length()==bytes&&word()==0x46546c67L&&word()==2L&&word()==bytes){"Invalid saved GLB header."}
            val json=word()
            require(json in 4..bytes-32&&json%4L==0L&&word()==0x4e4f534aL){"Invalid saved GLB scene chunk."}
            r.seek(20L+json)
            val bin=word()
            require(bin>=4&&bin%4L==0L&&word()==0x004e4942L&&bin==bytes-r.filePointer&&r.length()==bytes){
                "The saved GLB does not contain its complete geometry buffer."
            }
        }
        active()
    }
}
