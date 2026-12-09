package com.azrael.pixivdumpsync

/** Evidence read back from TeraBox after a file upload, not an upload request. */
data class NduRemoteReceipt @JvmOverloads constructor(
    val path:String,
    val size:Long,
    val fsId:Long,
    val remoteMd5:String?,
    val verifiedAt:Long,
    val remoteModifiedSeconds:Long=0,
    val previewUnavailable:Boolean?=null,
    val readbackSha256:String?=null,
    val readbackAt:Long=0
) {
    val hashVerified:Boolean get() = remoteMd5?.matches(Regex("[a-fA-F0-9]{32}"))==true
    val fullReadbackVerified:Boolean get()=hashVerified&&size>0&&fsId>0&&
        readbackSha256?.matches(Regex("[0-9a-f]{64}"))==true&&readbackAt>0
    /** Call only after complete readback against the exact admitted source. */
    internal fun withReadback(sha:String,at:Long):NduRemoteReceipt{
        require(hashVerified&&size>0&&fsId>0&&sha.matches(Regex("[0-9a-f]{64}"))&&at>0)
        return copy(verifiedAt=at,readbackSha256=sha,readbackAt=at)
    }
}

/** Strict, deterministic checks before a cloud transfer can be called verified. */
object NduRemoteProof {
    /** Metadata errors, missing arrays, foreign rows and incomplete hashes
     * are uncertainty, never permission to create at an occupied path. */
    internal fun exactPathRow(response:org.json.JSONObject,path:String):org.json.JSONObject?{
        if(response.opt("errno")?.toString()!="0")throw java.io.IOException("Cloud path observation rejected")
        val rows=response.optJSONArray("info")?:throw java.io.IOException("Cloud path observation missing")
        if(rows.length()==0)return null
        if(rows.length()!=1)throw java.io.IOException("Ambiguous cloud path observation")
        val row=rows.optJSONObject(0)?:throw java.io.IOException("Invalid cloud path observation")
        if(row.opt("errno")?.toString()?.let{it!="0"}==true||row.optString("path")!=path)
            throw java.io.IOException("Unconfirmed cloud path observation")
        return row
    }

    fun matches(
        expectedPath:String,expectedSize:Long,localMd5:String,
        remotePath:String,remoteSize:Long,remoteFsId:Long,
        remoteMd5:String?,requireHash:Boolean=false
    ):Boolean {
        if(expectedPath.isBlank() || expectedSize<=0 || remoteFsId<=0L ||
            remotePath!=expectedPath || remoteSize!=expectedSize)return false
        val hash=remoteMd5?.trim().orEmpty()
        if(requireHash && hash.isBlank())return false
        if(hash.isNotBlank() &&
            !hash.equals(localMd5,ignoreCase=true))return false
        return true
    }
}
