package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** An autonomous adaptation's concrete input is an existing, exact authored
 * native output, never a catalogue recommendation or a taste prediction.
 * This source contract conveys project continuity, not owner approval or
 * canonical identity. Ordinary production still has to observe the pixels. */
internal object NexusProjectVisualReference {
    const val SCHEMA="nexus.project-visual-reference/1"
    const val ROLE="project-authored-original"
    private val hash=Regex("[0-9a-f]{64}")
    fun source(project:String,work:String,job:String,requestSha:String,receiptSha:String,
               output:JSONObject,delivery:JSONObject,brief:String):JSONObject{
        val row=JSONObject().put("schema",SCHEMA).put("project",project).put("work",work).put("job",job)
            .put("requestSha",requestSha).put("nativeReceiptSha",receiptSha).put("output",output).put("delivery",delivery)
            .put("brief",brief).put("ownerSelected",false).put("canonicalAuthorityCreated",false).put("externalAcquisition",false)
        validate(row);return row
    }
    fun validate(row:JSONObject){
        require(row.keys().asSequence().toSet()==setOf("schema","project","work","job","requestSha","nativeReceiptSha","output","delivery","brief","ownerSelected","canonicalAuthorityCreated","externalAcquisition"))
        require(row.getString("schema")==SCHEMA&&row.get("ownerSelected")==false&&row.get("canonicalAuthorityCreated")==false&&row.get("externalAcquisition")==false)
        for(key in listOf("project","work"))require(UUID.fromString(row.getString(key)).toString()==row.getString(key))
        for(key in listOf("job","requestSha","nativeReceiptSha"))require(hash.matches(row.getString(key)))
        require(row.getString("job")==row.getString("requestSha")&&row.getString("brief").isNotBlank())
        val o=row.getJSONObject("output");val d=row.getJSONObject("delivery")
        require(o.getString("profile") in setOf("E01","E02")&&o.getString("mime")=="image/png"&&o.getString("file")=="output-0.png")
        require(hash.matches(o.getString("sha"))&&hash.matches(o.getString("producer"))&&o.getLong("bytes")>0)
        require(d.getLong("location")>0&&d.getString("sha")==o.getString("sha")&&d.getLong("bytes")==o.getLong("bytes")&&d.getString("mime")==o.getString("mime"))
    }
    /** The signed Geometry graph emits the source fields through its actual
     * native construction record after consuming the visual feature slots.
     * A host-projected tensor or job declaration alone is not that witness. */
    fun nativeGeometryMatches(observed:JSONObject,selected:JSONArray,sourceDigest:String):Boolean{
        if(!hash.matches(sourceDigest)||observed.opt("actualReferenceFields")!=true||
            observed.opt("worldCalibrationClaimed")!=false||observed.opt("independentIdentityProof")!=false)return false
        val actual=observed.optJSONArray("references")?:return false
        if(NexusCorpusProtocol.canonical(actual)!=NexusCorpusProtocol.canonical(selected))return false
        val authored=(0 until actual.length()).map(actual::getJSONObject).filter{it.optString("sourceRole")==ROLE}
        return authored.size==1&&authored.single().let{it.optString("authoredReferenceSource")==sourceDigest&&
            it.opt("ownerSelected")==false&&it.opt("canonicalAuthorityCreated")==false&&it.opt("independentWorldCalibration")==false}
    }
    fun direction(profile:String,row:JSONObject):String{
        validate(row)
        val instruction=when(profile){
            "E03"->"Construct an original editable three-dimensional interpretation of the prior retained authored image. Use its actual supplied appearance as reference for shapes, materials and relationships; only its observed view is established, so invent coherent unseen geometry without claiming independent reconstruction or identity verification."
            "E04"->"Create an original animated continuation of the retained authored illustration. Use its actual supplied illustration as the opening source moment and preserve the scene and subject direction while developing a coherent movement. Do not copy any external work."
            else->error("No project visual adaptation route")
        }
        return instruction+"\nEarlier original scene direction:\n"+row.getString("brief")
    }
}
