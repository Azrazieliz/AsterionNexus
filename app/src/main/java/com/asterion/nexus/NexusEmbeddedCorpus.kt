package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import org.asterion.runtime.NativePackage

/** Native same-APK host path. Metadata does not traverse Binder. Android's
 * private, scope-checked descriptor path is reused for media. No foreign
 * package, API credential, model or Nexus-specific intelligence is needed.
 * Only trusted Nexus host code can call these methods; package programs do
 * not receive a Context, an arbitrary JSON RPC or a descriptor factory. */
internal class NexusEmbeddedCorpus(context:Context){
    private val c=context.applicationContext
    private val P=NexusCorpusProtocol
    private fun owner()=NexusPartnerBridge.embeddedOwner(c)

    fun call(operation:String,body:JSONObject):JSONObject{
        P.require(operation !in setOf("canonical","mutationStatus","taxonomy"),"UNSUPPORTED","Canonical authority belongs to native Asterion; use migration for legacy records")
        P.require(P.utf8(body.toString()).size<=256*1024,"RESOURCE","Host metadata request exceeds admitted extent")
        val response=NexusCorpusOperations.dispatch(c,operation,owner(),P.copy(body),256*1024)
        P.require(P.utf8(response.toString()).size<=256*1024,"RESOURCE","Host metadata reply exceeds admitted extent")
        return response
    }
    /** Direct ordinary library read operations do not require a snapshot. */
    fun libraryChildren(collectionId:String,folderToken:String?,cursor:String?,limit:Int=100):JSONObject=
        call("libraryChildren",JSONObject().put("collectionId",collectionId)
            .put("folderToken",folderToken?:JSONObject.NULL).put("cursor",cursor?:JSONObject.NULL).put("limit",limit))
    fun libraryMetadata(assetToken:String,resolveContentRating:Boolean=false):JSONObject=
        call("libraryMetadata",JSONObject().put("assetToken",assetToken).put("resolveContentRating",resolveContentRating))
    fun openLibraryOriginal(assetToken:String,signal:CancellationSignal):android.os.ParcelFileDescriptor{
        val original=call("libraryOriginal",JSONObject().put("assetToken",assetToken)).getJSONObject("original")
        signal.throwIfCanceled()
        return c.contentResolver.openFileDescriptor(Uri.parse(original.getString("uri")),"r",signal)
            ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Original content unavailable")
    }
    /** Trusted same-app host access: actual content is available without
     * a prior registered SHA or an owner prompt. The descriptor may be a
     * sequential stream if the real device provider cannot seek. */
    fun openObserved(inventoryId:String,assetId:String,sourceRevision:String,signal:CancellationSignal):android.os.ParcelFileDescriptor{
        val original=call("inventoryOriginal",JSONObject().put("inventoryId",inventoryId)
            .put("assetId",assetId).put("sourceRevision",sourceRevision)).getJSONObject("original")
        signal.throwIfCanceled()
        return c.contentResolver.openFileDescriptor(Uri.parse(original.getString("uri")),"r",signal)
            ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Original content unavailable")
    }
    /** Real shared-runtime input method, matching the inspected native
     * sourceReceipt admission schema. The caller owns an already admitted
     * trusted NativePackage session, never an arbitrary untrusted file.
     * No additional media copy is made by Nexus. */
    fun captureOriginal(runtime:NativePackage,pin:JSONObject,assetId:String,purpose:String,
                        maximumBytes:Long,signal:CancellationSignal):JSONObject{
        val p=owner()
        val lease=NexusCorpusSnapshots.lease(c,p,pin)
        val source=NexusCorpusSnapshots.sourceById(c,lease,assetId).asset
        val extent=source.getLong("originalBytes")
        P.require(maximumBytes>0&&extent<=maximumBytes,"RESOURCE","Original exceeds admitted input budget")
        val request=JSONObject().put("snapshot",pin).put("assetId",assetId)
            .put("assetRevision",source.getString("assetRevision")).put("originalSha256",source.getString("originalSha256"))
            .put("purpose",purpose)
        val original=call("original",request).getJSONObject("original")
        val receipt=P.copy(original).apply{
            // The grant URI is transport-only; the retained evidence needs
            // exact provenance, not a reusable access token.
            remove("uri")
            put("contract",P.CONTRACT);put("sourceKind","NEXUS")
            put("providerPackage",p.pkg);put("providerSigner",p.signer)
            put("snapshotId",pin.getString("id"));put("snapshotRevision",pin.getString("revision"))
            put("taxonomyRevision",pin.getString("taxonomyRevision"));put("claimsCanonicalTruth",false)
            for(key in listOf("metadata","canonicalAssociations","observations","ratings","corrections","sourceGroups"))put(key,source.get(key))
            for(key in NexusCorpusEvidence.fields)if(source.has(key))put(key,source.get(key))
        }
        signal.throwIfCanceled()
        val fd=c.contentResolver.openFileDescriptor(Uri.parse(original.getString("uri")),"r",signal)
            ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Exact original descriptor unavailable")
        fd.use{
            signal.throwIfCanceled()
            val command=JSONObject().put("method","nativeImport").put("path","/proc/self/fd/"+it.fd)
                .put("mime",receipt.getString("mime")).put("filename",source.getJSONObject("metadata").getString("displayName"))
                .put("maximumBytes",maximumBytes).put("expectedBytes",extent)
                .put("expectedSha256",receipt.getString("originalSha256")).put("sourceReceipt",receipt)
                .put("purpose","Nexus original preparation")
            // Cancellation is scoped to the caller's exclusive native
            // session. The source descriptor also checks its live grant.
            synchronized(runtime){
                signal.setOnCancelListener{runtime.cancel()}
                try{
                    signal.throwIfCanceled()
                    val result=JSONObject(runtime.request(command.toString()))
                    signal.throwIfCanceled()
                    NexusCorpusSnapshots.lease(c,p,pin)
                    return result
                }finally{signal.setOnCancelListener(null)}
            }
        }
    }
}
