package com.asterion.nexus

import org.json.JSONObject

/** The native result is the declared output, not the ordinal of its
 * construction among the other retained objects. No trust comes from a
 * filename, receipt index hint, or a derived observation. */
internal object NexusIdentificationRetained {
    private val p=NexusCorpusProtocol
    const val TYPE="owned:E08-result"
    data class Primary(val page:Int,val objectId:String,val namespace:String,val revision:String,val sha:String)

    fun primary(native:JSONObject,namespace:String,revision:String):Primary?{
        if(!native.has("evidenceRoute"))return null // older alternative routes are not widened
        val route=native.getJSONObject("evidenceRoute")
        val sha=native.getString("sourceSha256")
        require(route.getString("schema")=="asterion.identification-route/1"&&
            route.getString("operation")=="produce/identification"&&route.get("canonicalWrite")==false&&
            route.getString("namespace")==namespace&&route.getString("revision")==revision&&
            native.getString("namespace")==namespace&&native.getString("revision")==revision&&
            native.getString("state")=="unaccepted-candidate"&&native.get("published")==false&&
            native.get("qualityAccepted")==false&&native.get("canonicalWrite")==false&&p.sha.matches(sha))
        val outputs=native.getJSONArray("outputs")
        val objects=native.getJSONArray("objects")
        require(outputs.length()==1&&objects.length() in 1..256)
        val output=outputs.getJSONObject(0)
        val id=output.getString("object")
        val construction=native.getString("construction")
        require(construction.isNotBlank()&&id.isNotBlank()&&id!=construction&&
            output.getString("namespace")==namespace&&output.getString("revision")==revision)
        val index=(0 until objects.length()).singleOrNull{
            objects.getJSONObject(it).getString("object")==id
        }?:error("The declared Identification result has no unique retained object.")
        val actual=objects.getJSONObject(index)
        require(actual.getString("type")==TYPE&&actual.getString("namespace")==namespace&&
            actual.getString("revision")==revision)
        return Primary(index,id,namespace,revision,sha)
    }

    fun source(primary:Primary,record:JSONObject):JSONObject {
        require(record.getString("id")==primary.objectId&&record.getString("type")==TYPE)
        val body=record.getJSONObject("payload")
        val original=body.getJSONObject("source")
        require(body.getString("schema")=="asterion.initial-recognition-observation/1"&&
            body.getString("source_revision")==primary.revision&&body.getString("observationRole")=="native-observation"&&
            body.get("canonical_write")==false&&body.getString("empiricalAcceptance")=="pending"&&
            original.getString("sha256")==primary.sha&&p.uuid.matches(original.getString("namespace"))&&
            p.sha.matches(original.getString("revision"))&&original.getString("object").startsWith(original.getString("namespace")+":")&&
            original.getLong("size")>0L&&
            original.getString("mime") in setOf("image/png","image/jpeg","image/webp")){
            "The saved Identification page is not the exact original-bound native observation."
        }
        return original
    }
}
