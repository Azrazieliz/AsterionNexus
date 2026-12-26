package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.PublicKey
import org.asterion.runtime.InitialAcquisition

/** Explicit advanced initialization only. Never called by default Train.
 * The owning host supplies the exact signed donor and signs the separately
 * approved fresh target. Native admission remains the authority. */
internal object NexusTextFoundationTransfer {
    private const val GRANT="asterion.owner-text-foundation-grant/1"
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun same(a:JSONObject,b:JSONObject)=NexusCorpusProtocol.canonical(a)==NexusCorpusProtocol.canonical(b)
    private fun parse(bytes:ByteArray)=JSONObject(bytes.toString(Charsets.UTF_8))
    private fun profile(row:JSONObject)=row.getString("profile")
    private fun arch(row:JSONObject)=row.getJSONObject("proposal").getJSONObject("architecture")
    private fun source(row:JSONObject)=arch(row).getJSONObject("source")
    private fun grant(target:JSONObject,donorRequest:ByteArray,donorProgress:ByteArray):JSONObject{
        val donor=parse(donorRequest);val proof=parse(donorProgress)
        require(setOf(profile(donor),profile(target))==setOf("E07","E09")&&donor.getString("job")!=target.getString("job"))
        require(source(donor).getString("purpose")=="initial-owned-acquisition"&&source(target).getString("purpose")=="initial-owned-acquisition")
        require(proof.getString("schema")=="asterion.initial-native-progress/2"&&proof.getString("storage")=="native-spans"&&
            proof.getString("profile")==profile(donor)&&proof.getString("job")==donor.getString("job")&&proof.getBoolean("complete")&&
            proof.getString("requestSha256")==sha(donorRequest)&&proof.getBoolean("acquisitionPerformed")&&proof.getBoolean("gradientMovement"))
        return JSONObject().put("schema",GRANT).put("sourceProfile",profile(donor)).put("targetProfile",profile(target))
            .put("job",donor.getString("job")).put("requestSha256",sha(donorRequest)).put("checkpointSha256",sha(donorProgress))
    }
    /** Call only in the explicit approved fresh-target enrollment flow, before signing its exact request. */
    fun bindFreshTarget(target:JSONObject,donorRequest:ByteArray,donorProgress:ByteArray):JSONObject{
        val copy=JSONObject(target.toString());val authority=copy.getJSONObject("authority");val origin=source(copy)
        require(!authority.has("textFoundationTransfer")&&!origin.has("textFoundationInitialization")&&!authority.has("adapterFocus")&&!authority.has("refinementFocus"))
        require(listOf("componentWritingInitialization","componentWritingParent","componentCreatorParent","acousticInitialization","visualInitialization","nativeEvolution").none(origin::has))
        val selected=grant(copy,donorRequest,donorProgress)
        authority.put("textFoundationTransfer",selected);origin.put("textFoundationInitialization",JSONObject(selected.toString()))
        return copy
    }
    fun advanceApproved(request:ByteArray,signature:ByteArray,previous:ByteArray?,previousSignature:ByteArray?,key:PublicKey,
                        targetRoot:File,maximumBytes:Long,donorRequest:ByteArray,donorSignature:ByteArray,
                        donorProgress:ByteArray,donorProgressSignature:ByteArray,donorRoot:File):ByteArray{
        val target=parse(request);val selected=grant(target,donorRequest,donorProgress)
        require(same(target.getJSONObject("authority").getJSONObject("textFoundationTransfer"),selected)&&
            same(source(target).getJSONObject("textFoundationInitialization"),selected)&&targetRoot.canonicalFile!=donorRoot.canonicalFile)
        if(previous!=null){val old=parse(previous).getJSONObject("refinementBase").getJSONObject("capacityMigration")
            require(old.getString("schema")=="asterion.text-foundation-transfer/1"&&same(old.getJSONObject("source"),selected))}
        return InitialAcquisition.advanceTextFoundationStored(request,signature,previous,previousSignature,key,targetRoot,maximumBytes,
            donorRequest,donorSignature,donorProgress,donorProgressSignature,donorRoot)
    }
}
