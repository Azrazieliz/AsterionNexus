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
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved));require(exact==saved&&saved.profile=="E03")
        NexusIntegratedResults.verify(file,saved,signal)
        val pin=NexusIntegratedExecutables.retainedBinding(c,"E03",saved.producer)
        val grant=NexusIntegratedExecutables.retained(c,pin).admission
        return RandomAccessFile(file,"r").use{r->
            NexusGeometryTrialObservation.inspect(r.channel.map(FileChannel.MapMode.READ_ONLY,0,r.length()),
                signal::throwIfCanceled,grant.maximumStoreBytes,grant.resources.getLong("memory_bytes")/8)
        }.put("outputSha256",saved.sha)
    }
    fun correction(direction:String,defect:JSONObject):String{
        val problem=when(defect.getString("defect")){
            "zero-area-face"->"Resolve measured zero-area triangles using non-collinear coherent surface construction."
            "unreferenced-vertex"->"Resolve measured unused isolated vertices while retaining the intended whole surface."
            "nonmanifold-edge-incidence"->"Resolve measured excessive edge incidence without removing intended components."
            "unweighted-skinned-vertex"->"Resolve actual vertices lacking skin influence; keep the intended editable rig."
            "out-of-palette-weighted-joint"->"Resolve invalid weighted joint references without losing the intended rig or geometry."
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
        return observed.put("noMissingMeasuredSurface",noMissingSurface)
            .put("selected",observed.getBoolean("noObservedRegression")&&observed.getBoolean("focusedImprovement")&&noMissingSurface)
            .put("previous",source).put("candidate",alternative.getString("outputSha256"))
            .put("independentQualityAccepted",false)
    }
}
