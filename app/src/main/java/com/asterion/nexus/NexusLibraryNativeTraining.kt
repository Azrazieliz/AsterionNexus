package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONObject

/** The normal Cloud Library can reopen an independently authorized native
 * run. A browser grant alone neither enrols new material nor starts work.
 * Only the newest reviewed catalogue for this exact source is offered here;
 * older retained jobs still belong to their original recovery controls. */
internal object NexusLibraryNativeTraining {
    private val P=NexusCorpusProtocol
    private val resumable=setOf("paused","blocked","waiting")
    data class Job(val id:String,val generation:Long,val pin:String,val name:String,val derivative:String,val start:Boolean)
    data class Review(val requestedAccount:String,val source:NexusCorpusConsent.Scope,
                      val catalogue:NexusLibraryInventory.PreparedObservation,val job:Job,val originals:Long)

    enum class Missing { ACCOUNT, CATALOGUE, REVIEWABLE_GRANT }
    data class Listing(val choices:List<Review>,val missing:Missing?){
        init { require(choices.isEmpty()==(missing!=null)) }
    }

    fun exactSource(requested:String,available:List<NexusCorpusConsent.Scope>):NexusCorpusConsent.Scope?{
        val sources=available.filter{it.kind=="terabox"&&it.inherited&&it.root=="/"&&P.uuid.matches(it.account)}
        return if(requested.isBlank())sources.singleOrNull() else sources.singleOrNull{it.account==requested}
    }

    /** The same cloud population may supply several approved recipes.
     * Count it once; never describe overlapping snapshots as whole coverage. */
    fun populationCount(construction:JSONObject,inventory:String):Long{
        require(construction.length()>0){"No admitted cloud construction population"}
        data class Pin(val snapshot:String,val revision:String,val digest:String,val count:Long)
        val pins=construction.keys().asSequence().map{name->
            val row=construction.getJSONObject(name)
            val admission=row.getJSONObject("admission")
            require(row.getJSONObject("inventory").getString("inventoryId")==inventory&&
                row.get("complete")==true&&row.get("intelligenceExecuted")==false)
            Pin(row.getString("snapshotId"),admission.getString("revision"),admission.getString("digest"),admission.getLong("count"))
        }.toSet()
        val pin=pins.singleOrNull()
        require(pin!=null&&pin.snapshot.isNotBlank()&&pin.revision.isNotBlank()&&P.sha.matches(pin.digest)&&pin.count>0L){
            "Cloud construction banks must use a single exact verified population"
        }
        return pin.count
    }

    fun requireIndependentInventories(construction:String,development:JSONObject,sealed:JSONObject){
        fun ids(role:JSONObject)=role.keys().asSequence().map{
            role.getJSONObject(it).getJSONObject("inventory").getString("inventoryId")
        }.toSet()
        val dev=ids(development);val held=ids(sealed)
        require(dev.isNotEmpty()&&held.isNotEmpty()&&construction !in dev&&construction !in held&&
            dev.intersect(held).isEmpty()){"Independent development and sealed admissions must not reuse a construction or evaluation observation"}
    }

    internal fun requireReviewedIdentity(review:Review,source:NexusCorpusConsent.Scope?,
        catalogue:NexusLibraryInventory.PreparedObservation?,row:JSONObject){
        require(source==review.source&&catalogue==review.catalogue){
            "The Cloud Library account or catalogue changed. Open Train again."
        }
        require(job(row)==review.job){"The reviewed native job changed. Open Train again."}
    }

    internal fun job(row:JSONObject):Job?{
        if(row.optBoolean("unreadable")||row.optString("kind") !in setOf("acquisition","creator")||
            row.optString("state") !in resumable)return null
        val mode=row.optString("mode")
        if(mode!="advance"&&mode!="start")return null
        // The worker writes this boolean before dispatching its idempotent native
        // start. A missing or malformed journal marker is not authority to start.
        if(mode=="start"&&row.opt("startAttempted") !is Boolean)return null
        val id=row.getString("id")
        val generation=row.getLong("generation")
        val grant=row.getString("grantPin")
        require(P.sha.matches(id)&&P.sha.matches(grant)&&generation>0L)
        val name=P.text(row,"targetNamespace",256)
        val derivative=P.text(row,"targetDerivative",16)
        require(derivative.matches(Regex("[EK][0-9]{2}"))&&derivative!="K07")
        val identity=JSONObject()
        // Host status reports change independently, but these exact opening,
        // queue intent and scope fields must still match after confirmation.
        for(key in listOf("id","kind","family","namespace","revision","job","workingName","workingSourcePin",
            "grantPin","grantUri","creatorGrantPin","creatorGrantUri","keyUri","creatorKeyUri","reviewerUri",
            "dependencies","targetNamespace","targetDerivative","generation","mode","state","startAttempted"))
            identity.put(key,row.opt(key)?:JSONObject.NULL)
        return Job(id,generation,P.digest(identity),name,derivative,mode=="start")
    }

    private fun cancelled(signal:CancellationSignal){
        signal.throwIfCanceled()
        if(Thread.currentThread().isInterrupted)throw OperationCanceledException()
    }

    private fun catalogue(c:Context,source:NexusCorpusConsent.Scope):NexusLibraryInventory.PreparedObservation?{
        val result=NexusLibraryInventory.preparedObservation(c,source.id)
        return result?.takeIf{it.capture!=null}
    }

    private fun validate(c:Context,row:JSONObject,requested:String,source:NexusCorpusConsent.Scope,
                         catalogue:NexusLibraryInventory.PreparedObservation,signal:CancellationSignal):Review{
        cancelled(signal)
        val job=checkNotNull(job(row)){"The selected retained training is not paused or waiting"}
        val opening=NexusNativeAcquisitionJobs.opening(c,row,signal)
        val grant=opening.grant
        require(grant.namespace==row.getString("namespace")&&grant.revision==row.getString("revision")&&
            grant.job==row.getString("job")&&grant.request.getString("namespace")==job.name&&
            grant.request.getString("derivative")==job.derivative){
            "The reviewed native job and its target no longer have the same authority"
        }
        val count=NexusNativeAcquisition.libraryFrontiers(c,grant,source,catalogue,signal)
        cancelled(signal)
        return Review(requested,source,catalogue,job,count)
    }

    fun available(c:Context,requested:String,signal:CancellationSignal):Listing{
        cancelled(signal)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val source=exactSource(requested,NexusCorpusConsent.scopes(c,owner))?:return Listing(emptyList(),Missing.ACCOUNT)
        val currentCatalogue=try{catalogue(c,source)}catch(e:OperationCanceledException){throw e}
            catch(_:Exception){cancelled(signal);null}?:return Listing(emptyList(),Missing.CATALOGUE)
        val choices=ArrayList<Review>()
        for(row in NexusNativeAcquisitionJobs.displayRecords(c)){
            cancelled(signal)
            try{
                if(job(row)!=null)choices.add(validate(c,row,requested,source,currentCatalogue,signal))
            }catch(e:OperationCanceledException){throw e}
             catch(_:Exception){cancelled(signal)}
        }
        require(exactSource(requested,NexusCorpusConsent.scopes(c,owner))==source&&catalogue(c,source)==currentCatalogue){
            "Cloud Library changed. Review the current source again."
        }
        cancelled(signal)
        return Listing(choices,Missing.REVIEWABLE_GRANT.takeIf{choices.isEmpty()})
    }

    fun requireCurrent(c:Context,row:JSONObject,review:Review,signal:CancellationSignal){
        cancelled(signal)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val source=exactSource(review.requestedAccount,NexusCorpusConsent.scopes(c,owner))
        requireReviewedIdentity(review,source,if(source==review.source)catalogue(c,review.source)else null,row)
        require(validate(c,row,review.requestedAccount,review.source,review.catalogue,signal)==review){
            "The reviewed native job changed. Open Train again."
        }
        require(exactSource(review.requestedAccount,NexusCorpusConsent.scopes(c,owner))==source&&
            catalogue(c,review.source)==review.catalogue){"The Cloud Library changed during review"}
        cancelled(signal)
    }
}
