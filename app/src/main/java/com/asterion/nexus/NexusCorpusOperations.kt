package com.asterion.nexus

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Operational source broker shared by the embedded host and optional
 * external transport. It never interprets or executes Asterion semantics. */
internal object NexusCorpusOperations{
    private val P=NexusCorpusProtocol
    fun dispatch(c:Context,op:String,p:NexusPartnerBridge.Partner,b:JSONObject,budget:Int):JSONObject{
        NexusPartnerBridge.requireCorpusApproval(c,p)
        fun fields(vararg names:String)=P.keys(b,setOf("contract","requestId")+names)
        fun lease()=NexusCorpusSnapshots.lease(c,p,b.getJSONObject("snapshot"))
        return when(op){
            "capabilities"->{
                fields()
                // Legacy records are a migration source, not a remotely writable authority.
                val embedded=p.pkg==c.packageName
                val operations=mutableListOf("capabilities","collections","libraryChildren","libraryMetadata","libraryOriginal","begin","page","migration",
                    "original","renew","release","preparations","cancelPreparation","inventoryBegin","inventoryStatus","inventoryPage","inventoryMetadata","inventoryOriginal","inventoryVerify","inventoryCancel","inventoryResume","inventoryReport","changes")
                if(!embedded)operations.addAll(listOf("taxonomy","mutationStatus"))
                else operations.addAll(listOf("researchBegin","researchCheck","libraryRetainedSearch"))
                JSONObject().put("operations",JSONArray(operations))
                    .put("canonicalOperations",JSONArray())
                    .put("canonicalRole","legacy-read-only-migration-source")
                    .put("embeddedHost",p.pkg==c.packageName)
                    .put("libraryRead","inherited-full-library")
                    .put("requiresCollectionApproval",false)
                    .put("canonicalMode","migration-source-only").put("canonicalAuthority",P.AUTHORITY)
                    .put("authorityEpoch",NexusCorpusConsent.epoch(c))
                    .put("immutableSnapshots",true).put("idempotentCanonicalTransactions",false)
                    .put("coverage","live-provider-inventories-registered-originals-and-device-proof-receipts")
                    .put("inventoryReport",true).put("inventoryReportUnit","observed-source-location")
                    .put("registeredInventory",true).put("optionalAssetExperience",true)
                    .put("separateResearchAuthorization",embedded)
                    .put("maximumPageRows",P.MAX_PAGE).put("maximumReplyBytes",256*1024)
                    .put("endpoint","content://"+c.packageName+".corpus")
            }
            "collections"->{
                fields()
                JSONObject().put("collections",JSONArray(NexusCorpusConsent.scopes(c,p).map{it.publicJson()}))
            }
            "libraryChildren"->{fields("collectionId","folderToken","cursor","limit");NexusLiveLibrary.children(c,p,b,budget-512)}
            "libraryRetainedSearch"->{fields("filter","queryDigest","cursor","limit");NexusLiveLibrary.retainedSearch(c,p,b,budget-1024)}
            "libraryMetadata"->{fields("assetToken","resolveContentRating");NexusLiveLibrary.metadata(c,p,b)}
            "libraryOriginal"->{fields("assetToken");NexusLiveLibrary.original(c,p,b)}
            "begin"->{
                fields("query","purposes")
                if(p.pkg==c.packageName)P.require(P.purposes(b.getJSONArray("purposes"))==listOf("library_read"),
                    "PERMISSION","Inherited Library read does not grant research or construction")
                NexusCorpusSnapshots.begin(c,p,b)
            }
            "researchBegin"->{
                fields("query","purposes","authorizationId")
                val grant=NexusResearchSourceAuthority.requireLive(c,p,P.text(b,"authorizationId",64),
                    b.getJSONObject("query"),b.getJSONArray("purposes"))
                NexusCorpusSnapshots.begin(c,p,b,grant)
            }
            "researchCheck"->{
                fields("snapshot","assetId","assetRevision","originalSha256","purpose")
                val l=lease()
                P.require(p.pkg==c.packageName&&l.pin.has("researchAuthorization"),"PERMISSION","Exact embedded research authorization required")
                val result=JSONObject().put("live",true).put("snapshotId",l.pin.getString("id"))
                    .put("revision",l.pin.getString("revision"))
                val originalFields=listOf("assetId","assetRevision","originalSha256","purpose")
                if(originalFields.any{b.has(it)}){
                    P.require(originalFields.all{b.has(it)},"SCHEMA","Exact original-use identity required")
                    val asset=NexusCorpusSnapshots.sourceById(c,l,P.text(b,"assetId",256)).asset
                    NexusCorpusEvidence.checkPinned(c,asset)
                    P.require(asset.getString("assetRevision")==P.text(b,"assetRevision",128)&&
                        asset.getString("originalSha256")==P.text(b,"originalSha256",64),
                        "STALE","Research original differs from its pinned revision")
                    val purpose=P.text(b,"purpose",80)
                    P.require(purpose in listOf("research","construct_owned_file")&&
                        purpose in P.purposes(l.pin.getJSONArray("purposes"))&&l.scope.allowsPurpose(purpose),
                        "PERMISSION","Research original purpose is outside current authorization")
                    for(key in originalFields)result.put(key,b.get(key))
                }
                result
            }
            "page","taxonomy","migration"->{
                P.require(op!="taxonomy"||p.pkg!=c.packageName,"UNSUPPORTED","Use native K07 authority; legacy records are available through migration only")
                fields("snapshot","cursor","limit")
                NexusCorpusSnapshots.page(c,lease(),b,op,budget-512)
            }
            "changes"->{fields("snapshot","cursor","limit");NexusCorpusSnapshots.changes(c,lease(),b,budget-512)}
            "inventoryBegin"->{fields("collectionId","purpose","inventoryKey");NexusCorpusInventory.begin(c,p,b)}
            "inventoryStatus"->{fields("inventoryId");NexusCorpusInventory.status(c,p,P.text(b,"inventoryId",64))}
            "inventoryReport"->{fields("inventoryId");NexusCorpusInventory.report(c,p,P.text(b,"inventoryId",64))}
            "inventoryPage"->{fields("inventoryId","cursor","limit");NexusCorpusInventory.page(c,p,b,budget-512)}
            "inventoryMetadata"->{fields("inventoryId","assetId","sourceRevision","resolveContentRating");NexusCorpusInventory.metadata(c,p,b)}
            "inventoryOriginal"->{fields("inventoryId","assetId","sourceRevision");NexusCorpusInventory.original(c,p,b)}
            "inventoryVerify"->{fields("inventoryId","assetId","sourceRevision","retry");NexusCorpusInventory.verify(c,p,b)}
            "inventoryCancel"->{fields("inventoryId");NexusCorpusInventory.cancel(c,p,P.text(b,"inventoryId",64))}
            "inventoryResume"->{fields("inventoryId");NexusCorpusInventory.resume(c,p,P.text(b,"inventoryId",64))}
            "canonical"->throw NexusCorpusProtocol.Denied("UNSUPPORTED","Canonical effects belong to the native Asterion authority; legacy Fusion is read-only through this interface")
            "mutationStatus"->{
                P.require(p.pkg!=c.packageName,"UNSUPPORTED","Embedded canonical recovery belongs to native K07")
                fields("idempotencyKey","canonicalAuthority","authorityEpoch","mutationDigest")
                NexusCorpusWriteback.status(c,p,b)
            }
            "renew"->{fields("snapshot");NexusCorpusSnapshots.renew(c,p,b.getJSONObject("snapshot"))}
            "release"->{fields("snapshot");NexusCorpusSnapshots.release(c,p,b.getJSONObject("snapshot"))}
            "preparations"->{fields();NexusCorpusSnapshots.preparation(c,p)}
            "cancelPreparation"->{fields("snapshotId");NexusCorpusSnapshots.cancelPreparation(c,p,P.text(b,"snapshotId",64))}
            "original"->{
                fields("snapshot","assetId","assetRevision","originalSha256","purpose","observedSource")
                val l=lease();val source=NexusCorpusSnapshots.sourceById(c,l,P.text(b,"assetId",256))
                val asset=source.asset
                NexusCorpusEvidence.checkPinned(c,asset)
                P.require(asset.getString("assetRevision")==P.text(b,"assetRevision",128)&&
                    asset.getString("originalSha256")==P.text(b,"originalSha256",64),
                    "STALE","Original differs from pinned revision")
                val purpose=P.text(b,"purpose",80)
                P.require(purpose in P.purposes(l.pin.getJSONArray("purposes"))&&l.scope.allowsPurpose(purpose),
                    "PERMISSION","Purpose is outside approved snapshot")
                val observed=if(b.has("observedSource")){
                    P.require(p.pkg==c.packageName&&purpose=="library_read"&&source.kind=="terabox",
                        "PERMISSION","Observed cloud witnesses are limited to the embedded Library")
                    NexusObservedCloudRead.Witness(b.getJSONObject("observedSource")).also{
                        NexusCorpusInventory.requireExactCloudRead(c,l,source,it)
                    }
                }else null
                val expires=l.pin.getLong("expiresAtEpochMs")
                val token=token(l,source.ordinal,purpose,expires,observed)
                val builder=Uri.Builder().scheme("content").authority(c.packageName+".corpus")
                    .appendPath("original").appendPath(l.pin.getString("id")).appendPath(source.ordinal.toString())
                    .appendPath(purpose).appendPath(expires.toString())
                observed?.let{builder.appendPath(it.inventory).appendPath(it.revision)}
                val uri=builder.appendPath(token).build()
                val original=JSONObject()
                for(key in listOf("assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime"))
                    original.put(key,asset.get(key))
                for(key in NexusCorpusEvidence.fields)if(asset.has(key))original.put(key,asset.get(key))
                original.put("uri",uri.toString()).put("purpose",purpose).put("expiresAtEpochMs",expires)
                observed?.let{original.put("observedSource",it.json())}
                JSONObject().put("original",original)
            }
            else->throw NexusCorpusProtocol.Denied("UNSUPPORTED","Operation not implemented by Nexus")
        }
    }
    fun token(l:NexusCorpusSnapshots.Lease,ordinal:Long,purpose:String,expires:Long,observed:NexusObservedCloudRead.Witness?=null)=
        P.signature(l.state.getString("cursorSecret"),
            l.pin.getString("id")+":"+l.pin.getString("revision")+":"+ordinal+":"+purpose+":"+expires+(observed?.suffix()?:""))
}
