package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Only an actually constructed, signed Theme's explicit scene, camera,
 * spectral sensor and display law can contribute this material hypothesis. */
internal object NexusArtworkPhysicalReference {
    const val SOURCE="asterion.theme-radiometric-scene/1"
    const val VIEW="asterion.artwork-physical-reference/1"
    const val RECEIPT="asterion.artwork-authored-radiometric-observation/1"
    private val p=NexusCorpusProtocol
    fun capture(scene:JSONObject,authority:JSONObject):JSONObject?{
        val actual=scene.optJSONObject("physicalScene")?.takeIf{it.optString("schema")==SOURCE}?:return null
        if(actual.optJSONObject("scene")==null||actual.optJSONObject("camera")==null||actual.optJSONObject("transport")?.optString("schema")!="asterion.transport/1"||actual.optJSONObject("display")==null)return null
        val wire=p.canonical(actual)
        val pin=p.copy(authority).put("physicalSourceSha256",p.digest(wire))
        return JSONObject().put("authority",pin).put("wire",wire)
    }
    fun unchanged(source:JSONObject,scene:JSONObject)=scene.optJSONObject("physicalScene")?.let{p.digest(p.canonical(it))==source.getJSONObject("authority").getString("physicalSourceSha256")}==true
    fun summary(source:JSONObject):JSONObject{
        val physical=JSONObject(source.getString("wire"));val scene=physical.getJSONObject("scene");val camera=physical.getJSONObject("camera")
        val materials=scene.optJSONArray("materials")?:JSONArray()
        val kinds=(0 until materials.length()).mapNotNull{materials.optJSONObject(it)?.optString("kind")?.takeIf(String::isNotBlank)}.distinct().sorted()
        return JSONObject().put("schema","asterion.artwork-authored-physical-scene-summary/1").put("sourceSha256",source.getJSONObject("authority").getString("physicalSourceSha256"))
            .put("lengthUnit",scene.optString("lengthUnit")).put("spectralUnit",scene.optString("spectralUnit"))
            .put("triangles",scene.optJSONArray("triangles")?.length()?:0).put("materials",materials.length()).put("materialKinds",JSONArray(kinds))
            .put("media",scene.optJSONArray("media")?.length()?:0).put("pointLights",scene.optJSONArray("pointLights")?.length()?:0)
            .put("camera",JSONObject().also{j->for(key in listOf("position","forward","up","focalLength","sensorWidth","sensorHeight","focusDistance","apertureRadius"))camera.opt(key)?.let{j.put(key,it)}})
    }
    private fun bytes(hex:String):ByteArray{
        require(hex.length%2==0&&hex.all{it in '0'..'9'||it in 'a'..'f'})
        return ByteArray(hex.length/2){i->((hex[i*2].digitToInt(16)*16)+hex[i*2+1].digitToInt(16)).toByte()}
    }
    fun verify(source:JSONObject,result:JSONObject,revision:String,head:String,w:Int,h:Int):JSONObject{
        val auth=source.getJSONObject("authority")
        require(result.getString("schema")==VIEW&&result.getString("physicalSourceSha256")==auth.getString("physicalSourceSha256"))
        val wire=result.getString("physicalReceiptWire")
        require(p.digest(wire)==result.getString("physicalReceiptSha256"))
        val receipt=JSONObject(wire)
        require(receipt.getString("schema")==RECEIPT&&p.same(receipt.getJSONObject("source"),auth)&&receipt.getString("producerRevision")==revision&&receipt.getString("artworkHead")==head&&
            receipt.getJSONArray("canvas").toString()==JSONArray(listOf(w,h)).toString()&&receipt.getString("projectionSha256")==result.getString("projectionSha256")&&
            receipt.getJSONArray("fitted").toString()==result.getJSONArray("fitted").toString()&&receipt.getBoolean("samplingComplete")&&
            receipt.getString("geometry")=="actual-authored-triangles"&&receipt.getString("empiricalAcceptance")=="pending"&&receipt.getString("artisticAcceptance")=="unreviewed")
        val tw=result.getInt("width");val th=result.getInt("height");require(tw>0&&th>0&&receipt.getJSONArray("projectionResolution").toString()==JSONArray(listOf(tw,th)).toString())
        val rgba=bytes(result.getString("rgba"));require(rgba.size==Math.multiplyExact(Math.multiplyExact(tw,th),4)&&p.hex(MessageDigest.getInstance("SHA-256").digest(rgba))==result.getString("projectionSha256"))
        return result
    }
    fun verifyApplied(view:JSONObject,actual:JSONObject,authority:JSONObject){
        require(actual.getString("schema")==RECEIPT&&actual.getString("projectionSha256")==view.getString("projectionSha256")&&
            actual.getString("physicalReceiptSha256")==view.getString("physicalReceiptSha256")&&p.same(actual.getJSONObject("source"),authority)&&
            actual.getBoolean("samplingComplete")&&actual.getString("artisticAcceptance")=="unreviewed")
    }
}
