package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import org.json.JSONObject

/** Carries an already verified provider witness to the pinned snapshot read.
 * It narrows the descriptor; it is not permission to train or publish. */
internal object NexusObservedCloudRead {
    private val P=NexusCorpusProtocol
    data class Witness(val inventory:String,val revision:String){
        init{P.require(P.uuid.matches(inventory)&&P.sha.matches(revision),"SCHEMA","Invalid observed cloud original binding")}
        constructor(raw:JSONObject):this(P.text(raw,"inventoryId",64),P.text(raw,"sourceRevision",64)){
            P.keys(raw,setOf("inventoryId","sourceRevision"))
        }
        fun json()=JSONObject().put("inventoryId",inventory).put("sourceRevision",revision)
        fun suffix()=":observed-cloud/1:"+inventory+":"+revision
    }

    /** Do not adopt a newer live clock or another account's equivalent
     * digest. Both the inventory and snapshot must identify this object. */
    fun pin(witness:Witness,scope:NexusCorpusConsent.Scope,expected:NexusCorpusConsent.Scope,
            entry:NexusCorpusInventory.Entry,source:NexusCorpusSnapshots.Source,verifiedSha:String?):FgCloudRevision.Selection{
        val asset=source.asset
        P.require(scope==expected&&scope.kind=="terabox"&&source.kind=="terabox"&&
            scope.account==source.account&&P.inside(scope.root,source.path),
            "PERMISSION","Observed original belongs to another Library source")
        val milliseconds=FgCloudRevision.fromProviderSeconds(entry.modified)
        P.require(milliseconds>0,"UNAVAILABLE","The verified TeraBox observation has no exact revision clock")
        val recordedRevision=P.digest(entry.id+":"+entry.bytes+":"+entry.md5+":"+entry.modified+":"+entry.path)
        P.require(entry.revision==recordedRevision&&entry.revision==witness.revision&&entry.id==asset.getString("assetId")&&
            entry.fsId>0&&entry.fsId==source.fsId&&entry.path==source.path&&
            entry.bytes>0&&entry.bytes==asset.getLong("originalBytes")&&entry.mime==asset.getString("mime")&&
            verifiedSha!=null&&P.sha.matches(verifiedSha)&&verifiedSha==asset.getString("originalSha256")&&
            entry.md5.matches(Regex("[0-9a-f]{32}"))&&entry.md5==source.md5,
            "STALE","Snapshot and observed original no longer have the same provider identity and verified bytes")
        return FgCloudRevision.Selection(entry.path,entry.fsId,entry.bytes,milliseconds,entry.md5).also{
            P.require(it.modified==milliseconds,"UNAVAILABLE","The captured provider clock cannot be represented exactly")
        }
    }
}
