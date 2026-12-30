package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/** Ordinary E03 matched-seed alternative after independently observing a
 * concrete defect in the actual native GLB. The existing lab's normalized
 * measurement comparator is reused without training or fabricated artistic
 * acceptance. Failed alternatives remain private, the usable predecessor wins. */
internal object NexusOriginalGeometryCorrection {
    private val p=NexusCorpusProtocol
    fun observation(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):JSONObject{
        require(saved.profile=="E03"&&saved.mime==NexusGeometryRetained.MIME)
        val uri=NexusIntegratedResults.uri(c,saved)
        val pin=NexusIntegratedExecutables.retainedBinding(c,"E03",saved.producer)
        val grant=NexusIntegratedExecutables.retained(c,pin).admission
        return NexusGeneratedResultLease.acquire(c,uri,saved,signal).use{lease->
            lease.inspect(c,uri,signal){file,_->
                RandomAccessFile(file,"r").use{r->
                    NexusGeometryTrialObservation.inspect(r.channel.map(FileChannel.MapMode.READ_ONLY,0,r.length()),
                        signal::throwIfCanceled,grant.maximumStoreBytes,grant.resources.getLong("memory_bytes")/8,assemblyReadback=true)
                }.put("outputSha256",saved.sha)
            }
        }.also{actual->
            // This was already independently reopened under an immutable
            // generated-result lease. Retain only its compatible compact
            // factual geometry observation; never request another read.
            try{NexusGeometryPreferenceObservation.retain(c,saved.sha,saved.bytes,actual)}
            catch(failure:Exception){
                signal.throwIfCanceled()
                android.util.Log.w("NexusGeometryPreference","Optional compact observation deferred",failure)
            }
        }
    }
    /** Reopen the exact retained native result, including its verified bound
     * construction observation. Not a metadata-only reference proposal. */
    fun retainedStudio(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):JSONObject{
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved));require(exact==saved&&saved.profile=="E03")
        NexusIntegratedResults.verify(file,saved,signal);NexusIntegratedResults.geometryState(c,saved,signal)
        val receipt=java.io.File(file.parentFile,"receipt.json");require(receipt.isFile&&NexusJournalWire.admitLocal(receipt.length()))
        val digest=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(receipt.readBytes()))
        val native=NexusIntegratedResults.evolutionReceipt(c,saved.id,digest,signal).getJSONObject("nativeResult")
        val studio=native.getJSONObject("geometryStudio")
        for(name in listOf("acquiredReferenceFitWitness","supplementalNativeReferenceProof"))studio.optJSONObject(name)?.let{proof->
            val objects=native.getJSONArray("objects")
            require(proof.getString("revision")==saved.revision&&proof.getString("namespace")==saved.namespace&&
                proof.getString("inputDigest")==native.getJSONObject("inputBinding").getString("inputsDigest")&&
                (0 until objects.length()).map(objects::getJSONObject).any{it.optString("type")=="owned:E03-construction"&&it.optString("object")==proof.getString("object")})
        }
        return studio
    }
    fun compareReference(earlier:JSONObject,alternative:JSONObject,reference:JSONObject,nativeStudio:JSONObject,seed:String):JSONObject{
        require(earlier.getString("schema")=="nexus.geometry-trial-observation/2"&&alternative.getString("schema")=="nexus.geometry-trial-observation/2")
        val source=earlier.getString("outputSha256");val digest=p.digest(earlier)
        fun candidate(row:JSONObject)=JSONObject().put("sourceSha256",source).put("seed",seed).put("sourceObservationDigest",digest).put("observation",row)
        val observed=NexusGeometryLabDiagnosis.compare(candidate(earlier),candidate(alternative),null)
        val noMissingSurface=alternative.getLong("unmeasuredPrimitives")<=earlier.getLong("unmeasuredPrimitives")&&
            alternative.getLong("trianglePrimitives")>=earlier.getLong("trianglePrimitives")&&alternative.getLong("activeNodes")>=earlier.getLong("activeNodes")&&
            (earlier.getDouble("localSurfaceArea")==0.0||alternative.getDouble("localSurfaceArea")>0.0)
        val assembly=NexusGeometryOriginalPreservation.compare(earlier,alternative)
        val used=runCatching{NexusGeometryReferenceRepair.useful(reference,nativeStudio)}.getOrDefault(false)
        return observed.put("noMissingMeasuredSurface",noMissingSurface).put("nativeObservedReferenceImprovement",used)
            .put("editableAssemblyPreservation",assembly)
            .put("selected",observed.getBoolean("noObservedRegression")&&noMissingSurface&&used&&assembly.getBoolean("preserved"))
            .put("previous",source).put("candidate",alternative.getString("outputSha256"))
            .put("independentQualityAccepted",false).put("differentReferenceRostersPreventDirectErrorComparison",true)
    }
    fun correction(direction:String,defect:JSONObject):String{
        val problem=when(defect.getString("defect")){
            "zero-area-face"->"Resolve measured zero-area triangles using non-collinear coherent surface construction."
            "unreferenced-vertex"->"Resolve measured unused isolated vertices while retaining the intended whole surface."
            "nonmanifold-edge-incidence"->"Resolve measured excessive edge incidence without removing intended components."
            "unweighted-skinned-vertex"->"Resolve actual vertices lacking skin influence; keep the intended editable rig."
            "out-of-palette-weighted-joint"->"Resolve invalid weighted joint references without losing the intended rig or geometry."
            "world-transform-collapsed-face"->"Resolve actual nondegenerate local faces collapsed by the scene transform hierarchy. Preserve the editable surface and intended placement."
            "default-skin-collapsed-face"->"Resolve actual nondegenerate local faces collapsed in the exported default skinned pose. Preserve the skeleton, weight channels and intended surface."
            "unbound-texture-coordinate"->"Supply coherent texture coordinates for the actual bound material texture sets while preserving editable material assignments."
            "invalid-skin-weight"->"Correct invalid skin influence weights while preserving all intended joint sets and the editable rig."
            else->error("Unsupported measured native geometry problem")
        }
        return direction+"\nCorrect an observed construction deficiency: "+problem
    }
    fun compare(earlier:JSONObject,alternative:JSONObject,focus:JSONObject,seed:String):JSONObject{
        require(earlier.getString("schema")=="nexus.geometry-trial-observation/2"&&alternative.getString("schema")=="nexus.geometry-trial-observation/2")
        val source=earlier.getString("outputSha256");val digest=p.digest(earlier)
        fun candidate(row:JSONObject)=JSONObject().put("sourceSha256",source).put("seed",seed).put("sourceObservationDigest",digest).put("observation",row)
        val observed=NexusGeometryLabDiagnosis.compare(candidate(earlier),candidate(alternative),JSONObject().put("localDefect",focus))
        val noMissingSurface=alternative.getLong("unmeasuredPrimitives")<=earlier.getLong("unmeasuredPrimitives")&&
            alternative.getLong("trianglePrimitives")>=earlier.getLong("trianglePrimitives")&&alternative.getLong("activeNodes")>=earlier.getLong("activeNodes")&&
            (earlier.getDouble("localSurfaceArea")==0.0||alternative.getDouble("localSurfaceArea")>0.0)
        val assembly=NexusGeometryOriginalPreservation.compare(earlier,alternative)
        return observed.put("noMissingMeasuredSurface",noMissingSurface).put("editableAssemblyPreservation",assembly)
            .put("selected",observed.getBoolean("noObservedRegression")&&observed.getBoolean("focusedImprovement")&&noMissingSurface&&assembly.getBoolean("preserved"))
            .put("previous",source).put("candidate",alternative.getString("outputSha256"))
            .put("independentQualityAccepted",false)
    }
}
