package com.asterion.nexus

import org.json.JSONObject
import java.util.UUID

/** An app-private stereo result, not a signed editable E03 edition. */
internal object NexusSurfacePublication {
    const val SCHEMA="nexus.rectified-surface/2"
    const val MIME="model/gltf-binary"
    const val FILE="output-0.glb"
    private val p=NexusCorpusProtocol
    private val completion=setOf("surfaceWork","maximumGlbBytes","vertices","triangles","gridSites","minimumVertexCorrelation")
    private val inputs=setOf("schema","revision","executable","originals","fullWidth","fullHeight","spacing","camera",
        "cameraOrder","calibration","texture","hiddenGeometryConstructed","independentlyVerified")
    data class Work(val id:String,val digest:String,val namespace:String,val revision:String,val producer:String,
                    val project:String,val plan:String)

    fun work(namespace:String,revision:String,producer:String,project:String?,plan:JSONObject):Work {
        require(namespace.isNotBlank()&&p.sha.matches(revision)&&p.sha.matches(producer))
        val attribution=project?.takeUnless{it.isBlank()}.orEmpty()
        require(plan.keys().asSequence().toSet()==inputs+(if(attribution.isEmpty())emptySet() else setOf("productionProject")))
        require(plan.get("schema")==SCHEMA&&plan.get("revision")==revision&&plan.get("executable")==producer&&
            plan.optString("productionProject")==attribution&&plan.get("hiddenGeometryConstructed")==false&&
            plan.get("independentlyVerified")==false)
        val originals=plan.getJSONArray("originals")
        require(originals.length()==2&&p.sha.matches(originals.getString(0))&&p.sha.matches(originals.getString(1))&&
            originals.getString(0)!=originals.getString(1))
        val canonical=p.canonical(plan)
        val digest=p.digest(canonical)
        val id=UUID.nameUUIDFromBytes(p.utf8("nexus.e03-stereo-result/1/$namespace/$revision/$producer/$digest")).toString()
        return Work(id,digest,namespace,revision,producer,attribution,canonical)
    }

    private fun inputOf(record:JSONObject)=p.copy(record).apply{completion.forEach{remove(it)}}

    fun workFromCompleted(namespace:String,revision:String,producer:String,project:String?,record:JSONObject):Work=
        work(namespace,revision,producer,project,inputOf(record))

    fun record(work:Work,row:JSONObject):Long {
        require(row.get("surfaceWork")==work.digest&&p.canonical(inputOf(row))==work.plan)
        val grid=p.integer(row,"gridSites",3,Int.MAX_VALUE.toLong())
        p.integer(row,"vertices",3,grid)
        p.integer(row,"triangles",1,minOf(grid*2,Int.MAX_VALUE.toLong()))
        require(row.getDouble("minimumVertexCorrelation").isFinite())
        return p.integer(row,"maximumGlbBytes",1,0xffff_ffffL)
    }

    fun receipt(work:Work,row:JSONObject,maximum:Long) {
        require(row.get("schema")=="nexus.generated-content/1"&&row.get("id")==work.id&&
            row.get("profile")=="E03"&&row.get("namespace")==work.namespace&&row.get("revision")==work.revision&&
            row.get("executableSha256")==work.producer&&row.get("project")==work.project&&
            row.get("qualityAccepted")==false&&row.get("knowledgeFile")==false&&maximum>0)
        val extent=record(work,row.getJSONObject("nativeResult"))
        val files=row.getJSONArray("files")
        require(files.length()==1)
        val file=files.getJSONObject(0)
        require(file.get("mime")==MIME&&file.get("file")==FILE&&p.sha.matches(file.getString("sha256")))
        val size=p.integer(file,"bytes",28,extent)
        require(size<=maximum){"The exact saved surface exceeds the current GLB allowance. Increase the limit to reopen it."}
    }
}
