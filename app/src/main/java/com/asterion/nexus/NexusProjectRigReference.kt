package com.asterion.nexus

import org.json.JSONObject
import java.util.UUID

/** An actual retained native E03 project model supplies the concrete need for a
 * new E04 rig continuation. The inspected rig and eventual rendered native clip
 * are distinct from a request, a resemblance judgement or a rating. */
internal object NexusProjectRigReference {
    const val SCHEMA="nexus.project-rig-reference/1"
    private val p=NexusCorpusProtocol
    fun observation(sourceSha:String,receiverSha:String,namespace:String,revision:String,observed:JSONObject):JSONObject{
        require(observed.getString("schema")=="asterion.e04-general-rig/1"&&observed.getString("sourceSha256")==sourceSha&&
            observed.getString("namespace")==namespace&&observed.getString("revision")==revision&&
            observed.getBoolean("restTRSPreserved")&&observed.getBoolean("sourceGeometryUnmodified"))
        val joints=observed.getJSONArray("joints");require(joints.length()>0&&p.sha.matches(observed.getString("directRigDigest")))
        return JSONObject().put("receiver",receiverSha).put("namespace",namespace).put("revision",revision)
            .put("modelSha",sourceSha).put("rigDigest",observed.getString("directRigDigest"))
            .put("jointCount",joints.length()).put("inspection",p.digest(observed))
    }
    fun source(project:String,work:String,job:String,requestSha:String,receiptSha:String,
               output:JSONObject,delivery:JSONObject,brief:String,inspection:JSONObject):JSONObject{
        return JSONObject().put("schema",SCHEMA).put("project",project).put("work",work).put("job",job)
            .put("requestSha",requestSha).put("nativeReceiptSha",receiptSha).put("output",output).put("delivery",delivery)
            .put("brief",brief).put("rigInspection",inspection).put("ownerSelected",false)
            .put("externalAcquisition",false).put("independentQualityAccepted",false).also(::validate)
    }
    fun validate(row:JSONObject){
        require(row.keys().asSequence().toSet()==setOf("schema","project","work","job","requestSha","nativeReceiptSha","output","delivery","brief","rigInspection","ownerSelected","externalAcquisition","independentQualityAccepted"))
        require(row.getString("schema")==SCHEMA&&row.get("ownerSelected")==false&&row.get("externalAcquisition")==false&&row.get("independentQualityAccepted")==false)
        for(key in listOf("project","work","job"))require(UUID.fromString(row.getString(key)).toString()==row.getString(key))
        for(key in listOf("requestSha","nativeReceiptSha"))require(p.sha.matches(row.getString(key)))
        val o=row.getJSONObject("output");val d=row.getJSONObject("delivery");val i=row.getJSONObject("rigInspection")
        require(row.getString("brief").isNotBlank()&&o.getString("profile")=="E03"&&o.getString("id")==row.getString("job")&&
            o.getString("mime")=="model/gltf-binary"&&o.getString("file")=="output-0.glb"&&o.getLong("bytes")>=64)
        require(listOf("sha","producer","revision").all{p.sha.matches(o.getString(it))}&&p.uuid.matches(o.getString("namespace")))
        require(d.getLong("location")>0&&d.getString("sha")==o.getString("sha")&&d.getLong("bytes")==o.getLong("bytes")&&d.getString("mime")==o.getString("mime"))
        require(i.keys().asSequence().toSet()==setOf("receiver","namespace","revision","modelSha","rigDigest","jointCount","inspection")&&
            listOf("receiver","revision","rigDigest","inspection").all{p.sha.matches(i.getString(it))}&&p.uuid.matches(i.getString("namespace"))&&
            i.getString("modelSha")==o.getString("sha")&&i.getInt("jointCount")>0)
    }
    fun direction(row:JSONObject):String{
        validate(row)
        return "Animate the retained original editable 3D model using its actual rig, geometry and materials. Develop a coherent independent movement in the earlier project's setting; no external source or fabricated reconstruction.\nEarlier original scene direction:\n"+row.getString("brief")
    }
    /** A retained requested model alone is not evidence that animation used it.
     * Each rendered shot must retain its source-bound native general-rig clip,
     * actual sample clock and rendered proof. No appearance or motion quality claim. */
    fun rendered(source:JSONObject,record:JSONObject,take:JSONObject):Boolean=runCatching{
        validate(source)
        val o=source.getJSONObject("output");val i=source.getJSONObject("rigInspection")
        val rows=record.getJSONArray("shotEvidence");val shots=take.getJSONArray("shots")
        val frames=(0 until shots.length()).sumOf{shots.getJSONObject(it).getLong("frames")}
        var cursor=0L
        take.getString("project")==source.getString("project")&&rows.length()==shots.length()&&shots.length()>0&&record.getBoolean("exactTiming")&&
            (0 until shots.length()).all{index->
            val shot=shots.getJSONObject(index);val surface=shot.optJSONObject("surface")?:return@all false
            val row=rows.getJSONObject(index);val general=row.getJSONObject("generalRig");val native=general.getJSONObject("native")
            val start=cursor;cursor=Math.addExact(cursor,shot.getLong("frames"))
            val range=general.optJSONArray("clipRange")
            surface.getString("profile")=="E03"&&surface.getBoolean("generalRigStage")&&surface.getString("result")==o.getString("id")&&surface.getString("file")==o.getString("file")&&
                surface.getString("sha256")==o.getString("sha")&&surface.getLong("bytes")==o.getLong("bytes")&&surface.getString("producer")==o.getString("producer")&&
                surface.getString("namespace")==o.getString("namespace")&&surface.getString("revision")==o.getString("revision")&&
                general.getString("schema")=="nexus.e04-general-rig-layer/1"&&general.getString("clip")==surface.getString("generalRigClip")&&
                row.getString("id")==shot.getString("id")&&row.getLong("frames")==shot.getLong("frames")&&p.sha.matches(row.getString("rgbaSha256"))&&
                p.sha.matches(general.getString("renderDigest"))&&general.getInt("preparedWindows")+general.getInt("reusedPreparationWindows")>0&&
                native.getString("schema")=="asterion.e04-general-rig-clip/1"&&native.getString("sourceSha256")==o.getString("sha")&&
                native.getString("revision")==i.getString("revision")&&native.getString("namespace")==i.getString("namespace")&&
                native.getBoolean("sourceUnchanged")&&!native.getBoolean("qualityAccepted")&&native.getInt("fps")==take.getInt("fps")&&
                native.getLong("frames")==frames&&native.getString("sha256")==general.getString("sha256")&&p.sha.matches(native.getString("sha256"))&&
                (if(range==null)shots.length()==1 else range.length()==2&&range.getLong(0)==start&&range.getLong(1)==cursor)
        }
    }.getOrDefault(false)
}
