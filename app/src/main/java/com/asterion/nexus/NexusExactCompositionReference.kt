package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONObject
import java.io.File

/** The only Artwork exception to ordinary signed Knowledge inputs: an
 * explicitly requested, source-derived composition with an owned, separately
 * catalogued corroborating reference. No acquisition for the support source. */
internal object NexusExactCompositionReference {
    private val p=NexusCorpusProtocol
    fun support(r:JSONObject):JSONObject?=r.optJSONObject("supportingOriginal")
    fun roots(r:JSONObject):Map<String,String> = listOf(r,checkNotNull(support(r))).associate{it.getString("sha256") to it.getString("work")}
    fun owned(c:Context,r:JSONObject,knowledge:List<JSONObject>,signal:CancellationSignal,recheck:()->Unit):E04Original?{
        val sha=r.getString("sha256");val bytes=r.getLong("bytes")
        recheck()
        try{return E04Original.reopenExact(c,sha,bytes,signal)}
        catch(e:OperationCanceledException){throw e}
        catch(_:Exception){signal.throwIfCanceled()}
        val account=com.azrael.pixivdumpsync.NduSettings.currentAccountScope(c)
        val browser=com.azrael.pixivdumpsync.NduSettings.browserForReceipt(c,account).orEmpty()
        val registry=NexusRegistry(c)
        for(row in registry.voiceStudySources(sha,browser).filter{it.length==bytes&&it.mime.startsWith("image/")}){
            recheck();signal.throwIfCanceled()
            if(if(row.sourceKind=="cloud-verified")browser.isNotBlank()&&registry.exactVerifiedCloudLocation(row)!=null else registry.localPresent(row)){
                try{return E04Original.captureExact(c,NexusLibraryProvider.uriForItem(c,row),sha,bytes,signal)}
                catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
        }
        for(row in knowledge.filter{it.optString("profile") in setOf("K03","K04")||it.optString("profile")=="K01"&&it.optBoolean("visual")}){
            recheck();signal.throwIfCanceled()
            NexusGeometryReferenceViews.recoverExactEmbedded(c,row,sha,bytes,signal)?.let{return it}
        }
        return null
    }
    fun admit(c:Context,profile:String,producer:NexusPrivateReviewSource.Binding,support:E04Original,
              preferred:NexusPrivateReviewSource.Binding?,targetBytes:Long,signal:CancellationSignal):JSONObject{
        require(profile in setOf("E01","E02"))
        val grid=NexusCanvasCapacity.inspect(c,producer,signal,artwork=true,artworkTarget=1536 to 2048)
        val creator=NexusApprovedCreateEdition.open(c,"E09",preferred,signal)
        require(NexusControlAssetWork.general(c,"E09")==creator)
        NexusVisualKnowledge.read(c,creator,signal){native->
            val retained=NexusIntegratedExecutables.retained(c,creator)
            val total=Math.addExact(targetBytes,support.bytes)
            require(targetBytes>0&&total<=minOf(retained.admission.resources.getLong("read_bytes"),
                retained.admission.maximumStoreBytes,NexusPhoneBudget.spendable(c.noBackupFilesDir)/2,NexusPhoneBudget.spendable(c.cacheDir)))
            val manifest=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                .put("namespace",creator.namespace).put("revision",creator.revision).put("manifestChunk",retained.manifest).toString()))
            require(manifest.getBoolean("complete")&&manifest.getJSONObject("exports").has("construct/file/K03/main"))
            require(NexusDirectCreatorPerception.open(c,creator,signal,native)?.supportsThemeEvidence()==true)
        }
        return JSONObject().put("producer",producer.sha).put("revision",producer.revision).put("operation","construct/file/K03/main")
            .put("views",2).put("width",grid.w).put("height",grid.h).put("head",grid.artworkHead)
            .put("creator",NexusPrivateReviewSource.uri(c,creator).toString()).put("support",support.json())
    }
    fun stillCurrent(c:Context,r:JSONObject,a:JSONObject,signal:CancellationSignal):Boolean {
        val creator=NexusPrivateReviewSource.parse(c,Uri.parse(a.getString("creator")))
        if(NexusControlAssetWork.general(c,"E09")!=creator)return false
        val retainedSupport=E04Original.read(a.getJSONObject("support"));val exact=checkNotNull(support(r))
        if(retainedSupport.sha!=exact.getString("sha256")||retainedSupport.bytes!=exact.getLong("bytes"))return false
        return NexusRasterSurvey.originalStatus(c,retainedSupport.sha,retainedSupport.bytes,signal)==NexusRasterSurvey.OriginalStatus.EXACT&&
            NexusDownloadV11Store(c).use{it.referenceCatalogueMatches(exact.getString("work"),exact.getString("member"),retainedSupport.sha,retainedSupport.bytes)}
    }
    fun construct(c:Context,r:JSONObject,admission:JSONObject,target:E04Original,project:String,title:String,
                  brief:String,signal:CancellationSignal,recheck:()->Unit):Pair<JSONObject,JSONObject>?{
        recheck();require(stillCurrent(c,r,admission,signal))
        val support=E04Original.read(admission.getJSONObject("support"))
        val creator=NexusPrivateReviewSource.parse(c,Uri.parse(admission.getString("creator")))
        val groups=roots(r)
        require(target.sha==r.getString("sha256")&&target.bytes==r.getLong("bytes"))
        val row=NexusDirectReferenceCreator.run(c,"K03",title,brief,null,null,emptyList(),null,creator,project,signal,
            projectComposition=listOf(target to checkNotNull(groups[target.sha]),support to checkNotNull(groups[support.sha])),recheck={
                recheck();require(stillCurrent(c,r,admission,signal))
            })
        require(row.getString("producerSha256")==creator.sha&&row.getString("producerRevision")==creator.revision)
        return NexusArtworkKnowledge.projectComposition(c,row,groups,signal)?.let{row to it}
    }
    fun consumed(c:Context,saved:NexusIntegratedResults.Saved,proof:JSONObject,signal:CancellationSignal):Boolean{
        val (retained,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved));require(saved==retained)
        NexusIntegratedResults.verify(file,saved,signal)
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.isFile&&NexusJournalWire.admitLocal(receipt.length()))
        val sha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(receipt.readBytes()))
        return NexusCompositionProof.consumed(NexusIntegratedResults.evolutionReceipt(c,saved.id,sha,signal).getJSONObject("nativeResult"),proof)
    }
}
