package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONArray
import org.json.JSONObject

/** Persist individual independent development/sealed source codec
 * measurements. One actual visit per selected work is measured; we do not
 * confuse this finite qualification with full creative competence. */
internal object NexusNeutralSoundHeldout {
    private val p=NexusCorpusProtocol
    fun step(c:Context,job:JSONObject,row:JSONObject,signal:CancellationSignal,current:()->Unit):JSONObject?{
        current();val id=job.getString("id");val opener=NexusArtworkPrivateReview.open(c,id,signal)
        val grant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,job,signal)
        require(grant.sourceProfile=="E05"&&opener.pin.profile=="E05"&&job.getString("localLab")==row.getString("id"))
        val state=row.optJSONObject("neutralSoundEvaluationV2")?:JSONObject().put("candidate",opener.pin.sha).put("revision",opener.pin.revision)
            .put("grant",NexusNativeAcquisitionJobs.grantPin(grant)).put("partition",0).put("ordinal",0L).put("results",JSONArray()).also{row.put("neutralSoundEvaluationV2",it)}
        require(state.getString("candidate")==opener.pin.sha&&state.getString("revision")==opener.pin.revision&&state.getString("grant")==NexusNativeAcquisitionJobs.grantPin(grant))
        val parts=listOf("development","sealed");val results=state.getJSONArray("results")
        while(state.getInt("partition")<parts.size){
            val part=parts[state.getInt("partition")];val binding=grant.evaluationBindings.getJSONObject(part).getJSONObject("sound")
            val ordinal=state.getLong("ordinal");val count=binding.getLong("selectionCount");require(count>0&&ordinal in 0..count)
            if(ordinal==count){state.put("partition",state.getInt("partition")+1).put("ordinal",0L);continue}
            val prep=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")))
            require(NexusNeutralSoundDataset.matches(c,prep.getJSONObject("neutralSoundPopulation")))
            NexusNativePreparation.requireLiveConnection(c,prep,true)
            val seed=NexusIndependentSoundSeed.open(c,signal);require(seed.revision==grant.revision&&seed.namespace==grant.namespace)
            val actual=NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
                val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId");val admitted=store.requireObservedAdmission(client,inventory,snapshot)
                require(admitted.getString("digest")==binding.getString("selectionDigest")&&admitted.getString("revision")==binding.getString("snapshotRevision")&&admitted.getLong("count")==count&&
                    admitted.getJSONObject("artworkPartition").getString("role")==part)
                val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0);NexusCorpusEvidence.checkPinned(c,asset)
                val sha=asset.getString("originalSha256");require(NexusNeutralSoundDataset.sources(c).any{it.sha==sha})
                require((0 until results.length()).none{results.getJSONObject(it).getString("originalSha256")==sha})
                val options=p.copy(seed.admission.trust).put("compute",true).put("edit",false).put("revision",seed.revision)
                    .put("preservedBaselineSha256",seed.sha).put("mediaScratchBytes",minOf(seed.admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.filesDir)))
                NexusNativeTaskOptions.applyOpeningGrant(options,seed.admission);NexusResidentBudget.requireOpening(c,options)
                val observation=NativePackage.openEmbedded(seed.file,options.toString(),client).use{native->
                    signal.setOnCancelListener(native::cancel)
                    try{store.prepare(client,native,snapshot,asset.getString("assetId"),"library_read",seed.profile.getString("preparation"),seed.revision,
                        JSONObject().put("soundVisit",0),minOf(seed.profile.getJSONObject("soundSourcePolicy").getLong("maximumOriginalBytes"),seed.admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.filesDir)/3),signal).getJSONObject("observation")
                    }finally{signal.setOnCancelListener(null)}}
                require(observation.getJSONObject("source").getString("sha256")==sha)
                NexusArtworkPrivateReview.read(c,opener,signal){candidate->
                    val request=JSONObject().put("method","nativeSoundSequence").put("mode","evaluate-heldout-codec").put("expected",opener.pin.revision)
                        .put("sourceObservation",observation).put("originalSha256",sha)
                    JSONObject(candidate.request(request.toString())).also{result->
                        require(result.getString("schema")=="asterion.heldout-sound-codec-observation/2"&&result.getString("revision")==opener.pin.revision&&
                            result.getString("originalSha256")==sha&&result.getLong("validSamples")>0&&!result.getBoolean("generalMusicalQualityEstablished"))
                        result.put("partition",part).put("snapshot",snapshot).put("sourceVisit",0)
                    }
                }
            }}
            current();results.put(actual);state.put("ordinal",ordinal+1);return null
        }
        require(results.length()>=2&&(0 until results.length()).map{results.getJSONObject(it).getString("partition")}.toSet()==parts.toSet())
        return JSONObject().put("schema","nexus.initial-public-sound-observation/2").put("candidate",opener.pin.sha).put("revision",opener.pin.revision)
            .put("corpusSha256",NexusNeutralSoundDataset.SHA).put("observations",results.length()).put("results",results)
            .put("allBeatSilence",(0 until results.length()).all{results.getJSONObject(it).getBoolean("beatsSilence")})
            .put("allBeatEqualScalarBaseline",(0 until results.length()).all{results.getJSONObject(it).getBoolean("numericalContinuationEligible")}).put("generalMusicalQualityEstablished",false)
    }
}
