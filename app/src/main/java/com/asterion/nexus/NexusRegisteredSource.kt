package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** The registered location is a source identity, not a canonical entity.
 * Keep the existing revision formula shared with verified snapshots. */
internal object NexusRegisteredSource {
    private val P=NexusCorpusProtocol
    fun id(location:Long):String {
        P.require(location>0,"SCHEMA","Registered location must be positive")
        return "registry-location:"+location
    }
    fun revision(location:Long,sha:String,bytes:Long):String {
        P.require(P.sha.matches(sha)&&bytes>=0,"INTEGRITY","Registered content identity is incomplete")
        return P.digest(id(location)+":"+sha+":"+bytes+":")
    }
    fun groups(collection:String,assetId:String):JSONArray =
        JSONArray().put(JSONObject().put("collectionId",collection)
            .put("kind","registry-all").put("sourceIdentity",assetId))

    fun pin(collection:String,location:Long,sha:String,bytes:Long,name:String,mime:String,donorKind:String,
            legacy:Boolean=false):JSONObject {
        P.require(donorKind.isNotBlank()&&donorKind!="cloud-verified","INTEGRITY","Expected actual registered donor")
        val id=id(location)
        val rev=revision(location,sha,bytes)
        val out=JSONObject().put("assetId",id).put("assetRevision",rev)
            .put("displayName",name).put("originalSha256",sha).put("originalBytes",bytes)
            .put("mime",mime).put("sourceKind",donorKind)
            .put("providerIdentity",location.toString()).put("providerMd5",JSONObject.NULL)
            .put("sourceGroups",groups(collection,id))
        // Legacy browsing tokens used the SHA as their content pin.
        // New tokens use the exact registered-source revision everywhere.
        if(!legacy)out.put("sourceRevision",rev)
        return out
    }
    // The path is the persisted location+digest tuple, not a provider MD5.
    fun inventoryHash(assetId:String,location:Long,path:String,bytes:Long,sourceRevision:String):String {
        val hash=path.substringAfter(':',"")
        P.require(assetId==id(location)&&path==location.toString()+":"+hash&&
            revision(location,hash,bytes)==sourceRevision,"INTEGRITY","Invalid registered inventory identity")
        return hash
    }
    fun inventoryPin(collection:String,assetId:String,location:Long,path:String,bytes:Long,sourceRevision:String,
                     name:String,mime:String,donor:String,verifiedAt:Long,donorCaptured:Boolean):JSONObject {
        val hash=inventoryHash(assetId,location,path,bytes,sourceRevision)
        return pin(collection,location,hash,bytes,name,mime,donor)
            .put("collectionId",collection).put("relativePath",JSONObject.NULL)
            .put("modified",JSONObject.NULL)
            .put("registeredVerifiedAtEpochMs",if(verifiedAt>0)verifiedAt else JSONObject.NULL)
            .put("donorKindStatus",if(donorCaptured)"captured-with-inventory" else "resolved-current-location")
            .put("digestEvidence","retained-registry-byte-proof")
            .put("verificationStatus","not-verified-by-this-inventory")
    }
    fun checkToken(token:JSONObject,location:Long,sha:String,bytes:Long){
        P.require(token.getLong("location")==location&&token.getString("sha")==sha,
            "STALE","Registered location changed")
        if(token.has("sourceRevision"))
            P.require(token.getString("sourceRevision")==revision(location,sha,bytes),
                "STALE","Registered source revision changed")
    }
}
