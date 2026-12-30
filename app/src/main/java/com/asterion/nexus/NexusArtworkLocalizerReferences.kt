package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONArray
import org.json.JSONObject

/** New selected Characters supply exact original reviewed pixels to a
 * frozen, independently held-identity-qualified codec. No further fitting,
 * canonical writes or generated K01 previews substitute for those originals. */
internal object NexusArtworkLocalizerReferences {
    private val p=NexusCorpusProtocol
    data class Prepared(val entries:JSONArray,val selectedOriginals:JSONObject,val originals:Set<String>)
    private data class Choice(val job:JSONObject,val role:String,val inventory:String,val snapshot:String,val revision:String,
                              val ordinal:Long,val asset:JSONObject,val window:JSONObject)
    fun prepare(c:Context,native:NativePackage,pin:NexusPrivateReviewSource.Binding,artifact:JSONObject,
                selected:Map<String,Set<String>>,grid:NexusArtworkLocalizerEvaluation.Grid,s:CancellationSignal):Prepared?{
        require(artifact.getString("schema")==NexusArtworkSubjectLocalization.TRANSFER)
        if(selected.size!=artifact.getInt("queryCount"))return null
        val excluded=artifact.getJSONArray("excludedIdentities").let{a->(0 until a.length()).map(a::getString).toSet()}
        if(selected.keys.any{it in excluded})return null
        val partitions=NexusArtworkSubjectLocalization.partitions(artifact)
        val roots=partitions.flatten().toMutableSet()
        val qualified=artifact.getJSONArray("sourcePartitions")
        val groups=mutableSetOf<String>()
        for(i in 0 until qualified.length()){
            val g=qualified.getJSONObject(i).getJSONArray("groups")
            for(j in 0 until g.length())groups.add(g.getString(j))
        }
        val admission=NexusIntegratedExecutables.retained(c,pin).admission
        val bytesLimit=minOf(admission.maximumStoreBytes,admission.resources.getLong("read_bytes"),NexusPhoneBudget.spendable(c.cacheDir))
        val choices=linkedMapOf<String,Choice>();var bytes=0L
        val jobs=NexusNativePreparation.records(c).filter{it.optString("state")=="prepared"&&it.optString("artworkPartitionRole") in setOf("construction","development","sealed")}
        return NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use storeScope@{store->
            for((identity,allowed) in selected){
                s.throwIfCanceled()
                search@for(job in jobs){
                    val f=job.getJSONObject("frontier");val proof=f.getJSONObject("admission")
                    val inventory=f.getJSONObject("inventory").getString("inventoryId");val snapshot=f.getString("snapshotId")
                    val role=job.getString("artworkPartitionRole")
                    try{
                        NexusNativePreparation.requireLiveConnection(c,job,true,expectedInventoryId=inventory)
                        val observed=store.requireObservedAdmission(client,inventory,snapshot)
                        require(observed.getString("digest")==proof.getString("digest")&&observed.getString("revision")==proof.getString("revision")&&
                            observed.getLong("count")==proof.getLong("count")&&observed.getJSONObject("artworkPartition").getString("role")==role)
                    }catch(e:Exception){s.throwIfCanceled();continue}
                    for(sha in allowed.sorted()){
                        if(sha in roots||selected.count{sha in it.value}!=1)continue
                        val matches=store.selectedReviewedOriginal(inventory,snapshot,role,sha)
                        for(i in 0 until matches.length()){
                            s.throwIfCanceled()
                            val found=matches.getJSONObject(i);val asset=found.getJSONObject("asset")
                            val extent=asset.getLong("originalBytes")
                            if(extent<=0||extent>bytesLimit-bytes||NexusArtworkLocalizerEvaluation.identityRoster(asset).any{it in excluded})continue
                            val sourceGroups=NexusArtworkLocalizerEvaluation.sourceGroups(asset)
                            if(sourceGroups.isEmpty()||sourceGroups.any{it in groups})continue
                            val window=NexusArtworkLocalizerEvaluation.assetWindow(asset,grid,setOf(identity),s).firstOrNull{
                                it.getString("identity")==identity&&it.getLong("maximumPixels")<=admission.resources.getLong("work")
                            }?:continue
                            choices[identity]=Choice(job,role,inventory,snapshot,proof.getString("revision"),found.getLong("ordinal"),asset,window)
                            bytes=Math.addExact(bytes,extent);roots.add(sha);groups.addAll(sourceGroups)
                            break@search
                        }
                    }
                }
                if(identity !in choices)return@storeScope null
            }
            // The durable transitive relation audit covers all qualification
            // and selected serving groups together, before opening originals.
            NexusCorpusPartition.auditLocalizerTransferReferences(c,partitions,choices.values.map{setOf(it.asset.getString("originalSha256"))},s)
            val entries=JSONArray();val admitted=JSONObject();val used=mutableSetOf<String>()
            for((identity,choice) in choices){
                s.throwIfCanceled()
                NexusNativePreparation.requireLiveConnection(c,choice.job,true,expectedInventoryId=choice.inventory)
                val latest=store.requireObservedAdmission(client,choice.inventory,choice.snapshot)
                require(latest.getString("revision")==choice.revision&&latest.getJSONObject("artworkPartition").getString("role")==choice.role)
                val asset=store.selectedAssets(choice.inventory,choice.snapshot,choice.ordinal,1).getJSONObject(0)
                require(p.same(asset,choice.asset))
                val sha=asset.getString("originalSha256");val size=asset.getLong("originalBytes")
                var lease=store.snapshot(choice.snapshot)
                if(lease.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30_000){lease=client.renew(lease);store.retain(lease)}
                require(lease.getString("id")==choice.snapshot&&lease.getString("revision")==choice.revision)
                val observed=NexusEmbeddedCorpus(c).captureOriginal(native,lease,asset.getString("assetId"),"library_read",size,s)
                s.setOnCancelListener(native::cancel)
                require(observed.getString("sha256")==sha&&observed.getLong("size")==size&&observed.getString("mime")==asset.getString("mime")&&
                    observed.getString("state")=="observed_input"&&observed.getBoolean("receiverUnchanged"))
                admitted.put(identity,JSONArray(listOf(sha)));used.add(sha)
                entries.put(JSONObject().put("input",observed).put("origin",choice.window.getJSONArray("origin")).put("snapshotId",choice.snapshot)
                    .put("snapshotRevision",choice.revision).put("maximumPixels",choice.window.getLong("maximumPixels")).put("ordinal",choice.ordinal))
            }
            // Opening verified cloud originals can itself refresh source
            // proofs. Recheck their current relation closure after capture,
            // using cached exact closures when nothing relevant changed.
            // Do not admit a tentative helper across a newly related source.
            NexusCorpusPartition.auditLocalizerTransferReferences(c,partitions,choices.values.map{setOf(it.asset.getString("originalSha256"))},s)
            // Native session owns imported handles for all candidate phases.
            Prepared(entries,admitted,used)
        }}
    }
}
