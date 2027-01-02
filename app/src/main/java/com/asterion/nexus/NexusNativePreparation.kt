package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.asterion.runtime.NexusAcquisition
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Nexus schedules the genuine upstream acquisition preparation, not a
 * parallel classifier or corpus index. Ordinary inherited Library read has
 * no dependency on this owner-initiated evidence preparation. The native
 * store owns discovery/verification/admission frontiers; preferences retain
 * only the immutable request keys and latest visible receipt. */
internal object NexusNativePreparation {
    private const val PREF="nexus_native_preparation_v1"
    private const val KEY="job:"
    internal const val ARTWORK_RECIPE_REVISION=2
    private val storeLock=Any()
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun name(id:String,generation:Long)="nexus-native-preparation:"+id+":"+generation
    private fun write(c:Context,j:JSONObject){
        check(prefs(c).edit().putString(KEY+j.getString("id"),j.toString()).commit()){
            "Native preparation request could not be retained"
        }
    }
    @Synchronized fun records(c:Context):List<JSONObject> =
        prefs(c).all.entries.filter{it.key.startsWith(KEY)}.mapNotNull{(_,value)->
            (value as? String)?.let{runCatching{JSONObject(it)}.getOrNull()}
        }.sortedByDescending{it.optLong("updated")}
    @Synchronized fun read(c:Context,id:String):JSONObject?=
        prefs(c).getString(KEY+id,null)?.let{JSONObject(it)}
    /** Persist the actual source connection, never just its stable root ID.
     * Older records can recover a non-legacy epoch only from their already
     * admitted inventory key; a queued legacy request must not be retargeted. */
    internal fun requirePreparedConnection(scope:NexusCorpusConsent.Scope,recorded:String?,retainedInventoryId:String?,frontierInventoryId:String?){
        if(recorded!=null)NexusCorpusConsent.requireConnection(scope,recorded)
        else if(scope.connectionEpoch!=NexusCorpusConsent.LEGACY_CONNECTION)
            NexusCorpusProtocol.require(retainedInventoryId!=null,"REVOKED","Unbound historical preparation cannot use a reconnected source")
        if(frontierInventoryId!=null)NexusCorpusProtocol.require(retainedInventoryId==frontierInventoryId,
            "STALE","Prepared inventory no longer matches its retained request")
    }
    internal fun requireReviewedInventory(expected:String?,actual:String?){
        if(expected!=null)NexusCorpusProtocol.require(expected==actual,"STALE",
            "The reviewed original population is no longer available. Review the current source again.")
    }
    internal fun requireReviewedCapture(expected:JSONObject?,actual:NexusCorpusInventory.CapturePin?){
        if(expected!=null)NexusCorpusProtocol.require(actual!=null&&NexusCorpusProtocol.same(expected,actual.json()),
            "STALE","The reviewed Library catalogue changed. Open the source and review it again.")
    }
    fun requireLiveConnection(c:Context,job:JSONObject,requireReady:Boolean=false,
                              expectedInventoryId:String?=null,expectedCapture:NexusCorpusInventory.CapturePin?=null):NexusCorpusConsent.Scope{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val collection=job.getString("collection")
        val scope=NexusCorpusConsent.requireScope(c,owner,collection)
        val recorded=job.optString("connectionEpoch","").takeIf{it.isNotEmpty()}
        val frontier=job.optJSONObject("frontier")?.optJSONObject("inventory")?.optString("inventoryId")?.takeIf{it.isNotEmpty()}
        val reviewed=job.optString("reviewedInventoryId","").takeIf{it.isNotEmpty()}
        val capture=if(job.has("reviewedCatalogue"))job.getJSONObject("reviewedCatalogue") else null
        val includeCapture=capture!=null||expectedCapture!=null
        val retained=if(requireReady||frontier!=null||recorded==null||reviewed!=null||expectedInventoryId!=null||includeCapture)
            NexusCorpusInventory.findObservationByKey(c,owner,collection,job.getString("inventoryKey"),includeCapture) else null
        requirePreparedConnection(scope,recorded,retained?.id,frontier)
        requireReviewedInventory(reviewed,retained?.id)
        requireReviewedInventory(expectedInventoryId,retained?.id)
        requireReviewedCapture(capture,retained?.capture)
        requireReviewedCapture(expectedCapture?.json(),retained?.capture)
        if(requireReady)NexusCorpusProtocol.require(frontier!=null&&retained?.state=="READY",
            "STALE","Prepared original population is no longer available")
        return scope
    }
    private fun schedule(c:Context,id:String,generation:Long){
        val conditions=Constraints.Builder().setRequiresStorageNotLow(true)
        val job=read(c,id)
        if(job!=null&&NexusLocalCourseFence.profile(job)!=null){
            val opening=localPreparationOpening(c,job)?:run{pause(c,id);return}
            conditions.setRequiresBatteryNotLow(true).setRequiresCharging(opening.automatic).setRequiresDeviceIdle(opening.automatic)
        }
        if(job?.let{it.optBoolean("automaticArtwork")||it.optBoolean("animationOriginalPreparation")||it.optBoolean("soundOriginalPreparation")||it.optBoolean("writingOriginalPreparation")}==true){
            conditions.setRequiresBatteryNotLow(true)
            if(job?.has("animationLabPopulation")!=true&&job?.has("neutralVisualPopulation")!=true&&job?.has("neutralSoundPopulation")!=true)conditions.setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
        }
        val request=OneTimeWorkRequestBuilder<NexusNativePreparationWorker>()
            .setInputData(workDataOf("id" to id,"generation" to generation))
            .setConstraints(conditions.build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,10,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id,generation),ExistingWorkPolicy.KEEP,request).result.get(30,TimeUnit.SECONDS)
    }
    internal fun recoverable(j:JSONObject):Boolean=j.optString("id").isNotBlank()&&
        j.optString("collection").isNotBlank()&&j.optString("inventoryKey").isNotBlank()&&
        j.optString("snapshotRequestId").isNotBlank()&&j.optLong("generation",0L)>0L&&
        j.optString("state") in setOf("queued","running")
    /** Repair scheduling interruption without creating new inventory keys or
     * resuming a deliberately paused or blocked evidence selection. */
    @Synchronized fun recover(c:Context):List<String>{
        val errors=ArrayList<String>()
        for(j in records(c).filter(::recoverable)){
            val id=j.getString("id")
            try{resume(c,id,manual=false)}catch(e:InterruptedException){
                Thread.currentThread().interrupt();errors.add("$id: scheduling recovery interrupted");break
            }catch(e:Exception){errors.add("$id: "+(e.message?:"Preparation scheduling unavailable"))}
        }
        return errors
    }
    /** Local review only: no key, learning grant, media bytes or worker. */
    internal data class SourceReview(val scope:NexusCorpusConsent.Scope,
                                     val observation:NexusLibraryInventory.PreparedObservation?)

    internal fun requireReviewMatches(review:SourceReview,scope:NexusCorpusConsent.Scope,
                                       observation:NexusLibraryInventory.PreparedObservation?){
        NexusCorpusProtocol.require(review.scope==scope,"REVOKED",
            "The Library source connection changed. Open the source and review it again.")
        NexusCorpusProtocol.require(review.observation==observation,"STALE",
            "The retained Library inventory changed. Review the current source before preparing it.")
    }

    fun review(c:Context,shown:NexusCorpusConsent.Scope):SourceReview{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val scope=NexusCorpusConsent.requireScope(c,owner,shown.id)
        requireReviewMatches(SourceReview(shown,null),scope,null)
        require(scope.kind in setOf("terabox","device-tree","registry-all")&&scope.allowsInventoryPurpose("library_read")){
            "Native observed selection requires an actual Library read source"
        }
        val observation=NexusLibraryInventory.preparedObservation(c,scope.id)
        val draft=SourceReview(scope,observation)
        requireReviewMatches(draft,NexusCorpusConsent.requireScope(c,owner,scope.id),observation)
        return draft
    }

    internal fun requireReviewActive(){
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preparation cancelled")
    }

    /** E01's standing Library learning switch also authorizes preparing the
     * actual verified image population. This never creates, expands or
     * replaces an acquisition/teaching grant. Do not resume a manual stop. */
    @Synchronized fun retainArtworkPartitions(c:Context,parent:JSONObject,plan:String,frontiers:JSONObject,geometry:Boolean=false,animation:Boolean=false,sound:Boolean=false,visualLab:Boolean=false){
        require(listOf(geometry,animation,sound,visualLab).count{it}<=1)
        require((if(geometry)parent.optBoolean("geometryOriginalPreparation") else if(animation)parent.optBoolean("animationOriginalPreparation") else if(sound)parent.optBoolean("soundOriginalPreparation") else if(visualLab)parent.has("neutralVisualPopulation") else NexusArtworkLearning.anyEnabled(c))&&NexusCorpusProtocol.sha.matches(plan))
        val current=read(c,parent.getString("id"))?:error("Artwork preparation no longer retained")
        require(current.getString("state")=="prepared"&&NexusCorpusProtocol.same(current.getJSONObject("frontier"),parent.getJSONObject("frontier")))
        requireLiveConnection(c,current,true)
        for(role in listOf("construction","development","sealed")){
            val f=frontiers.getJSONObject(role);val proof=f.getJSONObject("admission").getJSONObject("artworkPartition")
            require(proof.getString("role")==role&&proof.getString("plan")==plan&&proof.getBoolean("complete")&&f.getBoolean("complete"))
            val id=UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8("${if(geometry)"E03" else if(animation)"E04" else if(sound)"E05" else if(visualLab)parent.getJSONObject("neutralVisualPopulation").getString("profile") else "E01"}-native-partition/$plan/$role")).toString()
            val saved=read(c,id)
            if(saved!=null){require(NexusCorpusProtocol.same(saved.getJSONObject("frontier"),f));continue}
            val row=JSONObject(current.toString()).put("id",id).put("generation",1L).put("state","prepared")
                .put("frontier",f).put("snapshotRequestId",f.getString("snapshotRequestId")).put("artworkPartitionRole",role)
                .put("artworkPartitionParent",parent.getString("id")).put("updated",System.currentTimeMillis()).put("error","")
            row.remove("automaticArtwork")
            requireLiveConnection(c,row,true);write(c,row)
        }
    }
    @Synchronized fun startArtwork(c:Context,review:SourceReview):String?{
        require(NexusArtworkLearning.anyEnabled(c))
        val observation=review.observation?.takeIf{it.capture!=null&&"image/*" in it.mediaTypes}?:return null
        if(records(c).any{it.optString("inventoryKey")==observation.key&&it.optInt("artworkRecipeRevision")==ARTWORK_RECIPE_REVISION})return null
        return start(c,review,listOf("image/*"),automaticArtwork=true)
    }
    @Synchronized fun stopArtwork(c:Context){
        for(job in records(c).filter{it.optBoolean("automaticArtwork")&&it.optString("state") in setOf("queued","running")}){
            pauseArtwork(c,job.getString("id"))
        }
    }
    @Synchronized internal fun pauseArtwork(c:Context,id:String){
        val row=read(c,id)?:return
        if(!row.optBoolean("automaticArtwork")||row.optString("state") !in setOf("queued","running"))return
        pause(c,id)
        read(c,id)?.takeIf{it.optString("state")=="paused"}?.let{it.put("automaticArtworkStopped",true);write(c,it)}
    }
    @Synchronized fun resumeArtworkStopped(c:Context,id:String):Boolean{
        if(!NexusArtworkLearning.anyEnabled(c))return false
        val row=read(c,id)?:return false
        if(!row.optBoolean("automaticArtwork")||!row.optBoolean("automaticArtworkStopped")||row.optString("state")!="paused")return false
        row.remove("automaticArtworkStopped");write(c,row);resume(c,id,manual=false);return true
    }
    /** Public original population carries exact independent source families.
     * It never authorizes or selects the owner's Library for training. */
    /** Every new local source preparation is bound to the exact current
     * signed course before WorkManager enrollment. Legacy source jobs can
     * be rejoined only from the same retained lab population. */
    internal fun localPreparationOpening(c:Context,job:JSONObject):NexusSelfTraining.WorkerOpening?{
        val profile=NexusLocalCourseFence.profile(job)?:return null
        val lab=NexusLocalCourseFence.owningLab(job,NexusSelfTraining.status(c,profile))?:return null
        val opening=NexusSelfTraining.workerOpening(c,profile,lab)?:return null
        return opening.takeIf{it.owner?.permits(c)!=false}
    }
    internal fun localPreparationAllowed(c:Context,job:JSONObject):Boolean=
        NexusLocalCourseFence.profile(job)==null||localPreparationOpening(c,job)!=null
    private fun bindLocal(c:Context,job:JSONObject,profile:String,lab:String):String{
        require(NexusLocalCourseFence.profile(job)==profile&&NexusSelfTraining.localChildAllowed(c,profile,lab))
        if(job.has("localStudyLab"))require(job.getString("localStudyLab")==lab&&job.getString("localStudyProfile")==profile)
        job.put("localStudyLab",lab).put("localStudyProfile",profile)
        write(c,job);val id=job.getString("id")
        // If a concurrent Pause arrived after the first check, keep its
        // exact preparation but do not start an unowned activation.
        if(!localPreparationAllowed(c,job))pause(c,id)
        return id
    }
    private fun startLocal(c:Context,job:JSONObject,profile:String,lab:String):String{
        val id=bindLocal(c,job,profile,lab)
        if(localPreparationAllowed(c,job)){
            if(job.getString("state") in setOf("queued","running"))schedule(c,id,job.getLong("generation"))
        }else pause(c,id)
        return id
    }
    @Synchronized fun pauseLocalCourse(c:Context,profile:String,lab:String,known:Set<String>){
        for(job in records(c))if(job.getString("id") in known||job.optString("localStudyLab")==lab&&job.optString("localStudyProfile")==profile)
            pause(c,job.getString("id"))
    }
    @Synchronized fun promoteLocalCourse(c:Context,profile:String,lab:String,known:Set<String>,retryBlocked:Boolean=false){
        val eligible=if(retryBlocked)setOf("queued","running","paused","blocked")else setOf("queued","running")
        for(job in records(c))if((job.getString("id") in known||job.optString("localStudyLab")==lab&&job.optString("localStudyProfile")==profile)&&
            job.optString("state") in eligible){
            val id=job.getString("id");pause(c,id);resume(c,id,true)
        }
    }
    @Synchronized fun startNeutralVisualLab(c:Context,population:JSONObject,lab:String):String{
        require(NexusNeutralVisualDataset.matches(c,population)&&NexusCorpusProtocol.sha.matches(population.getString("approval")))
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val scope=NexusCorpusConsent.scopes(c,owner).single{it.kind=="registry-all"}
        val digest=NexusCorpusProtocol.digest(population)
        records(c).firstOrNull{!it.has("artworkPartitionRole")&&it.optString("neutralVisualDigest")==digest&&
            it.optString("state") in setOf("queued","running","prepared","paused","blocked")}?.let{return startLocal(c,it,population.getString("profile"),lab)}
        val id=UUID.randomUUID().toString()
        val job=JSONObject().put("id",id).put("collection",scope.id).put("mimes",JSONArray().put("image/*"))
            .put("inventoryKey","neutral-visual:$id").put("snapshotRequestId",UUID.randomUUID().toString())
            .put("connectionEpoch",scope.connectionEpoch).put("generation",1L).put("state","queued").put("updated",System.currentTimeMillis())
            .put("neutralVisualDigest",digest).put("neutralVisualPopulation",population)
        return startLocal(c,job,population.getString("profile"),lab)
    }

    /** The inventory provider must never enumerate or verify unrelated
     * personal originals for a neutral public source. A missing retained
     * exact job is a failure, never a fallback to broad registry scanning. */
    internal fun neutralVisualInventory(c:Context,key:String,collection:String):JSONObject?{
        if(!key.startsWith("neutral-visual:"))return null
        val id=key.removePrefix("neutral-visual:");require(NexusCorpusProtocol.uuid.matches(id))
        val job=checkNotNull(read(c,id));require(job.getString("inventoryKey")==key&&job.getString("collection")==collection)
        val population=job.getJSONObject("neutralVisualPopulation")
        require(job.getString("neutralVisualDigest")==NexusCorpusProtocol.digest(population)&&NexusNeutralVisualDataset.matches(c,population))
        return population
    }

    @Synchronized fun startNeutralSoundLab(c:Context,population:JSONObject,lab:String):String{
        require(NexusNeutralSoundDataset.matches(c,population)&&NexusCorpusProtocol.sha.matches(population.getString("approval")))
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val scope=NexusCorpusConsent.scopes(c,owner).single{it.kind=="registry-all"}
        val digest=NexusCorpusProtocol.digest(population)
        records(c).firstOrNull{!it.has("artworkPartitionRole")&&it.optString("neutralSoundDigest")==digest&&
            it.optString("state") in setOf("queued","running","prepared","paused","blocked")}?.let{return startLocal(c,it,"E05",lab)}
        val id=UUID.randomUUID().toString()
        val job=JSONObject().put("id",id).put("collection",scope.id).put("mimes",JSONArray(soundMimes))
            .put("inventoryKey","neutral-sound:$id").put("snapshotRequestId",UUID.randomUUID().toString())
            .put("connectionEpoch",scope.connectionEpoch).put("generation",1L).put("state","queued").put("updated",System.currentTimeMillis())
            .put("soundOriginalPreparation",true).put("neutralSoundDigest",digest).put("neutralSoundPopulation",population)
        return startLocal(c,job,"E05",lab)
    }

    /** The inventory provider must never enumerate or verify unrelated
     * personal originals for a neutral public source. A missing retained
     * exact job is a failure, never a fallback to broad registry scanning. */
    internal fun neutralSoundInventory(c:Context,key:String,collection:String):JSONObject?{
        if(!key.startsWith("neutral-sound:"))return null
        val id=key.removePrefix("neutral-sound:");require(NexusCorpusProtocol.uuid.matches(id))
        val job=checkNotNull(read(c,id));require(job.getString("inventoryKey")==key&&job.getString("collection")==collection)
        val population=job.getJSONObject("neutralSoundPopulation")
        require(job.getString("neutralSoundDigest")==NexusCorpusProtocol.digest(population)&&NexusNeutralSoundDataset.matches(c,population))
        return population
    }

    /** Local test population uses ordinary same-app read transport but
     * an independent immutable selection. Never substitute TeraBox or an
     * existing unrestricted Library training job. */
    internal fun neutralGeometryInventory(c:Context,key:String,collection:String):JSONObject?{
        if(!key.startsWith("neutral-geometry:"))return null
        val id=key.removePrefix("neutral-geometry:");require(NexusCorpusProtocol.uuid.matches(id))
        val job=checkNotNull(read(c,id));require(job.getString("inventoryKey")==key&&job.getString("collection")==collection)
        val population=job.getJSONObject("geometryLabPopulation")
        require(job.getString("geometryLabDigest")==NexusCorpusProtocol.digest(population)&&NexusGeometryLabDataset.matchesExact(c,population))
        return population
    }
    @Synchronized fun startGeometryLab(c:Context,population:JSONObject,lab:String):String{
        require(population.getString("schema")=="nexus.geometry-lab-population/1"&&NexusCorpusProtocol.sha.matches(population.getString("approval")))
        val exact=population.optInt("curriculumVersion")==NexusGeometryLabDataset.POPULATION_VERSION
        if(exact)require(NexusGeometryLabDataset.matchesExact(c,population))
        val items=population.getJSONArray("items");require(items.length()>=3)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val scope=NexusCorpusConsent.scopes(c,owner).single{it.kind=="registry-all"}
        val digest=NexusCorpusProtocol.digest(population)
        records(c).firstOrNull{!it.has("artworkPartitionRole")&&it.optString("geometryLabDigest")==digest&&
            it.optString("state") in setOf("queued","running","prepared","paused","blocked") }?.let{return startLocal(c,it,"E03",lab)}
        val id=UUID.randomUUID().toString()
        val job=JSONObject().put("id",id).put("collection",scope.id).put("mimes",JSONArray().put("model/gltf-binary"))
            .put("inventoryKey",if(exact)"neutral-geometry:$id" else UUID.randomUUID().toString()).put("snapshotRequestId",UUID.randomUUID().toString())
            .put("connectionEpoch",scope.connectionEpoch).put("generation",1L).put("state","queued").put("updated",System.currentTimeMillis())
            .put("geometryOriginalPreparation",true).put("geometryLabDigest",digest).put("geometryLabPopulation",population)
        return startLocal(c,job,"E03",lab)
    }
    internal fun neutralAnimationInventory(c:Context,key:String,collection:String):JSONObject?{
        if(!key.startsWith("neutral-animation:"))return null
        val id=key.removePrefix("neutral-animation:");require(NexusCorpusProtocol.uuid.matches(id))
        val job=checkNotNull(read(c,id));require(job.getString("inventoryKey")==key&&job.getString("collection")==collection)
        val population=job.getJSONObject("animationLabPopulation")
        require(job.getString("animationLabDigest")==NexusCorpusProtocol.digest(population)&&NexusAnimationLabDataset.matchesExact(c,population))
        return population
    }
    @Synchronized fun startAnimationLab(c:Context,population:JSONObject,lab:String):String{
        require(population.getString("schema")=="nexus.animation-lab-population/1"&&NexusCorpusProtocol.sha.matches(population.getString("approval")))
        val exact=population.optInt("curriculumVersion")==NexusAnimationLabDataset.VERSION
        if(exact)require(NexusAnimationLabDataset.matchesExact(c,population))
        require(population.getJSONArray("items").length()>=3)
        val owner=NexusPartnerBridge.embeddedOwner(c);val scope=NexusCorpusConsent.scopes(c,owner).single{it.kind=="registry-all"}
        val digest=NexusCorpusProtocol.digest(population)
        records(c).firstOrNull{!it.has("artworkPartitionRole")&&it.optString("animationLabDigest")==digest&&
            it.optString("state") in setOf("queued","running","prepared","paused","blocked")}?.let{return startLocal(c,it,"E04",lab)}
        val id=UUID.randomUUID().toString()
        val job=JSONObject().put("id",id).put("collection",scope.id).put("mimes",JSONArray().put("model/gltf-binary"))
            .put("inventoryKey",if(exact)"neutral-animation:$id" else UUID.randomUUID().toString()).put("snapshotRequestId",UUID.randomUUID().toString())
            .put("connectionEpoch",scope.connectionEpoch).put("generation",1L).put("state","queued").put("updated",System.currentTimeMillis())
            .put("animationOriginalPreparation",true).put("animationLabDigest",digest).put("animationLabPopulation",population)
        return startLocal(c,job,"E04",lab)
    }
    /** Geometry uses the same retained incremental Library inventory, but
     * admits a separate original-GLB population rather than reusing the
     * Artwork selection or demanding a manually constructed source JSON. */
    @Synchronized fun startGeometry(c:Context,review:SourceReview):String?{
        val observation=review.observation?.takeIf{it.capture!=null&&"model/*" in it.mediaTypes}?:return null
        return start(c,review,listOf("model/gltf-binary"),automaticGeometry=true)
    }
    /** Select original moving-image files directly from the maintained exact
     * catalogue, never every still photograph or a manually authored clip. */
    internal fun animationMimes(c:Context)=listOf("image/apng","image/gif","video/*") + if(NexusIndependentAnimationSeed.supportsSpatialOriginals(c))listOf("model/gltf-binary")else emptyList()
    @Synchronized fun startAnimation(c:Context,review:SourceReview):String?{
        review.observation?.takeIf{it.capture!=null&&it.mediaTypes.any{m->m.startsWith("video/")||m in setOf("image/*","image/apng","image/gif")||NexusIndependentAnimationSeed.supportsSpatialOriginals(c)&&m in setOf("model/*","model/gltf-binary")}}?:return null
        return start(c,review,animationMimes(c),automaticAnimation=true)
    }
    internal val soundMimes=listOf("audio/*","application/ogg","application/x-flac")
    @Synchronized fun startSound(c:Context,review:SourceReview):String?{
        review.observation?.takeIf{it.capture!=null&&it.mediaTypes.any{m->m.startsWith("audio/")||m in soundMimes}}?:return null
        return start(c,review,soundMimes,automaticSound=true)
    }
    internal val writingMimes=listOf("text/plain","text/markdown","application/epub+zip")
    @Synchronized fun startWriting(c:Context,review:SourceReview):String?{
        review.observation?.takeIf{it.capture!=null&&it.mediaTypes.any{m->m.startsWith("text/")||m in writingMimes||m=="application/*"}}?:return null
        return start(c,review,writingMimes,automaticWriting=true)
    }
    @Synchronized fun start(c:Context,review:SourceReview,mimes:List<String>,automaticArtwork:Boolean=false,automaticGeometry:Boolean=false,automaticAnimation:Boolean=false,automaticSound:Boolean=false,automaticWriting:Boolean=false):String{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        require(!automaticWriting||!automaticArtwork&&!automaticGeometry&&!automaticAnimation&&!automaticSound&&review.scope.kind=="terabox"&&review.scope.inherited&&review.scope.root=="/"&&review.observation?.capture!=null&&mimes==writingMimes)
        if(automaticArtwork)require(NexusArtworkLearning.anyEnabled(c)&&review.scope.kind=="terabox"&&review.scope.inherited&&review.scope.root=="/"&&review.observation?.capture!=null)
        require(!automaticSound||!automaticArtwork&&!automaticGeometry&&!automaticAnimation&&review.scope.kind=="terabox"&&review.scope.inherited&&review.scope.root=="/"&&review.observation?.capture!=null&&mimes==soundMimes)
        require(!automaticAnimation||!automaticArtwork&&!automaticGeometry&&review.scope.kind=="terabox"&&review.scope.inherited&&review.scope.root=="/"&&review.observation?.capture!=null&&mimes==animationMimes(c))
        require(!automaticGeometry||!automaticArtwork&&review.scope.kind=="terabox"&&review.scope.inherited&&
            review.scope.root=="/"&&review.observation?.capture!=null&&mimes==listOf("model/gltf-binary"))
        val collection=review.scope.id
        requireReviewActive()
        requireReviewMatches(review,NexusCorpusConsent.requireScope(c,owner,collection),
            NexusLibraryInventory.preparedObservation(c,collection))
        val scope=review.scope
        val previous=review.observation
        val policy=mimes.distinct().sorted()
        require(policy.size in 1..64&&policy.all{it.matches(Regex("[a-zA-Z0-9.+-]+/([a-zA-Z0-9.+-]+|[*])"))})
        val encoded=JSONArray(policy).toString()
        records(c).firstOrNull{!it.has("artworkPartitionRole")&&it.getString("collection")==collection&&it.getJSONArray("mimes").toString()==encoded&&
            it.getString("state") in setOf("queued","running","paused","blocked","prepared")&&
            (!automaticArtwork||it.optInt("artworkRecipeRevision")==ARTWORK_RECIPE_REVISION)&&
            (previous==null||it.getString("inventoryKey")==previous.key)&&
            runCatching{requireLiveConnection(c,it,it.getString("state")=="prepared",previous?.id,previous?.capture)}.isSuccess}?.let{
            requireReviewActive()
            requireReviewMatches(review,NexusCorpusConsent.requireScope(c,owner,collection),previous)
            val id=it.getString("id")
            if(automaticGeometry&&!it.optBoolean("geometryOriginalPreparation")){
                it.put("geometryOriginalPreparation",true);write(c,it)
            }
            if(automaticAnimation&&!it.optBoolean("animationOriginalPreparation")){it.put("animationOriginalPreparation",true);write(c,it)}
            if(automaticSound&&!it.optBoolean("soundOriginalPreparation")){it.put("soundOriginalPreparation",true);write(c,it)}
            if(automaticWriting&&!it.optBoolean("writingOriginalPreparation")){it.put("writingOriginalPreparation",true);write(c,it)}
            if(it.getString("state")!="prepared"&&!automaticArtwork)resume(c,id)
            return id
        }
        if(previous!=null)require(records(c).none{it.getString("inventoryKey")==previous.key&&
            (!automaticArtwork||it.optInt("artworkRecipeRevision")==ARTWORK_RECIPE_REVISION)&&
            (!(automaticGeometry||automaticAnimation||automaticSound||automaticWriting)||it.getJSONArray("mimes").toString()==encoded)}){
            "The retained inventory already has a native selection; recover that exact selection instead of repeating discovery"
        }
        requireReviewActive()
        requireReviewMatches(review,NexusCorpusConsent.requireScope(c,owner,collection),previous)
        val id=UUID.randomUUID().toString()
        val job=JSONObject().put("id",id).put("collection",collection).put("mimes",JSONArray(policy))
            .put("inventoryKey",previous?.key?:UUID.randomUUID().toString()).put("snapshotRequestId",UUID.randomUUID().toString())
            .put("connectionEpoch",scope.connectionEpoch).put("generation",1L).put("state","queued").put("updated",System.currentTimeMillis())
        if(automaticArtwork)job.put("automaticArtwork",true).put("artworkRecipeRevision",ARTWORK_RECIPE_REVISION)
        if(automaticGeometry)job.put("geometryOriginalPreparation",true)
        if(automaticAnimation)job.put("animationOriginalPreparation",true)
        if(automaticSound)job.put("soundOriginalPreparation",true)
        if(automaticWriting)job.put("writingOriginalPreparation",true)
        if(previous!=null){
            job.put("reviewedInventoryId",previous.id)
            previous.capture?.let{job.put("reviewedCatalogue",it.json())}
        }
        // Do not schedule a different inventory even if an updated account
        // index promoted another population immediately after confirmation.
        requireLiveConnection(c,job,expectedInventoryId=previous?.id,expectedCapture=previous?.capture)
        requireReviewActive()
        if(automaticArtwork)require(NexusArtworkLearning.anyEnabled(c))
        write(c,job)
        requireReviewActive()
        schedule(c,id,1L)
        return id
    }
    @Synchronized fun resume(c:Context,id:String,manual:Boolean=true){
        val job=read(c,id)?:throw IOException("Preparation request unavailable")
        require(job.getString("state") in setOf("queued","running","paused","blocked"))
        if(!localPreparationAllowed(c,job)){pause(c,id);return}
        val liveScope=requireLiveConnection(c,job)
        if(!job.has("connectionEpoch")){job.put("connectionEpoch",liveScope.connectionEpoch);write(c,job)}
        val state=job.getString("state")
        val wasAutomatic=job.optBoolean("automaticArtwork")
        if(wasAutomatic&&!manual&&!NexusArtworkLearning.anyEnabled(c)){pauseArtwork(c,id);return}
        if(wasAutomatic&&manual){job.remove("automaticArtwork");job.remove("automaticArtworkStopped");write(c,job)}
        var generation=job.optLong("generation",0L)
        if(state in setOf("paused","blocked")||wasAutomatic&&manual){
            if(wasAutomatic&&manual)WorkManager.getInstance(c).cancelUniqueWork(name(id,generation))
            // Keep the exact inventory and snapshot request keys. Only the
            // worker activation identity changes; stale callbacks cannot
            // overwrite a resumed or cancelled generation.
            generation=Math.addExact(generation,1L)
            job.put("generation",generation).put("state","queued").put("error","")
                .put("updated",System.currentTimeMillis())
            write(c,job)
        }
        schedule(c,id,generation)
    }
    /** Retry only a bounded set of the exact native frontier's transient
     * provider failures. Persist the selected IDs before any retry so a
     * process death between provider and native commits is recoverable. */
    @Synchronized fun retryFailed(c:Context,id:String):Int{
        val job=read(c,id)?:throw IOException("Preparation request unavailable")
        require(job.getString("state")=="blocked"){"Only a blocked preparation can retry failed originals"}
        val frontier=job.getJSONObject("frontier")
        require(frontier.getString("stage")=="inventory-blocked"){"No blocked original verification frontier"}
        val inventory=frontier.getJSONObject("inventory").getString("inventoryId")
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val liveScope=requireLiveConnection(c,job)
        job.put("connectionEpoch",liveScope.connectionEpoch)
        val retained=job.optJSONArray("retryAssets")
        val selected=if(retained!=null&&retained.length()>0)retained else
            JSONArray(NexusCorpusInventory.retryableAssets(c,owner,inventory,32))
        require(selected.length()>0){"No transient failed originals are available to retry; inspect stale or unavailable source evidence"}
        val generation=Math.addExact(job.optLong("generation",0L),1L)
        job.remove("automaticArtwork")
        job.put("retryAssets",selected).put("retryInventory",inventory)
            .put("generation",generation).put("state","queued").put("error","")
            .put("updated",System.currentTimeMillis())
        write(c,job);schedule(c,id,generation)
        return selected.length()
    }
    @Synchronized private fun consumeRetry(c:Context,id:String,generation:Long,asset:String):Boolean{
        val current=read(c,id)?:return false
        if(!active(c,id,generation))return false
        val remaining=current.getJSONArray("retryAssets")
        require(remaining.length()>0&&remaining.getString(0)==asset){"Verification retry frontier changed"}
        if(remaining.length()==1){current.remove("retryAssets");current.remove("retryInventory")}
        else current.put("retryAssets",JSONArray((1 until remaining.length()).map{remaining.getString(it)}))
        current.put("updated",System.currentTimeMillis());write(c,current)
        return true
    }
    @Synchronized fun pause(c:Context,id:String){
        val job=read(c,id)?:return
        if(job.getString("state") !in setOf("queued","running"))return
        job.put("state","paused").put("updated",System.currentTimeMillis())
            .put("error","Native preparation paused; already scheduled provider verification may finish.")
        write(c,job)
        WorkManager.getInstance(c).cancelUniqueWork(name(id,job.optLong("generation",0L)))
    }
    @Synchronized fun active(c:Context,id:String,generation:Long):Boolean{
        val job=read(c,id)?:return false
        return job.optLong("generation",0L)==generation&&job.getString("state") in setOf("queued","running")
    }
    @Synchronized fun update(c:Context,id:String,generation:Long,state:String,frontier:JSONObject?=null,error:String=""):Boolean{
        val job=read(c,id)?:return false
        if(!active(c,id,generation))return false
        if(frontier!=null)job.put("frontier",frontier)
        if(state=="prepared")requireLiveConnection(c,job,true)
        job.put("state",state).put("updated",System.currentTimeMillis()).put("error",error)
        write(c,job)
        return true
    }
    fun advance(c:Context,job:JSONObject,signal:CancellationSignal):JSONObject=synchronized(storeLock){
        signal.throwIfCanceled()
        if(!active(c,job.getString("id"),job.optLong("generation",0L)))
            throw java.io.InterruptedIOException("Native preparation generation is no longer active")
        if(!localPreparationAllowed(c,job)){
            pause(c,job.getString("id"));throw java.io.InterruptedIOException("Owning local preparation course paused or superseded")
        }
        requireLiveConnection(c,job)
        NexusNativeHost.initialize(c)
        // The metadata-only native journal is bounded and does not contain
        // original media. Reopen its actual persisted state each activation.
        NexusCorpusClient.embedded(c).use{client->
            // A transient discovery failure has a real upstream recovery
            // operation. A stale/changed source is not silently restarted.
            val frontier=job.optJSONObject("frontier")
            if(frontier?.optString("stage")=="inventory-discovery-blocked"){
                val retained=frontier.getJSONObject("inventory")
                if(retained.optJSONObject("discoveryFailure")?.optBoolean("resumeAvailable")==true){
                    val inventory=retained.getString("inventoryId")
                    val actual=client.inventoryStatus(inventory)
                    if(actual.getString("state")=="FAILED"&&actual.optString("errorCode") in setOf("UNAVAILABLE","RESOURCE"))
                        client.inventoryResume(inventory)
                }
            }
            NexusCorpusStorage.open(c).use{store->
                val retry=job.optJSONArray("retryAssets")
                if(retry!=null&&retry.length()>0){
                    val id=job.getString("id")
                    val generation=job.getLong("generation")
                    val inventory=job.getString("retryInventory")
                    require(inventory==job.getJSONObject("frontier").getJSONObject("inventory").getString("inventoryId"))
                    // Bounded activation avoids requeuing an entire population.
                    for(index in 0 until minOf(retry.length(),8)){
                        signal.throwIfCanceled()
                        if(!active(c,id,generation))throw java.io.InterruptedIOException("Native retry paused")
                        val asset=retry.getString(index)
                        try{
                            store.retryObserved(client,inventory,asset,signal)
                        }catch(alreadyAdvanced:IOException){
                            // Only the precise native state rejection can
                            // mean an earlier activation committed the retry.
                            if(alreadyAdvanced.message!="E_SCOPE: only an explicitly failed observed original may retry")throw alreadyAdvanced
                        }
                        if(!consumeRetry(c,id,generation,asset))
                            throw java.io.InterruptedIOException("Native retry paused")
                    }
                    val current=read(c,id)?:throw IOException("Preparation unavailable")
                    if((current.optJSONArray("retryAssets")?.length()?:0)>0)
                        return@synchronized JSONObject(job.getJSONObject("frontier").toString())
                            .put("stage","inventory-retry").put("complete",false)
                }
                NexusAcquisition.prepareEmbeddedSelection(client,store,job.getString("collection"),
                    job.getString("inventoryKey"),job.getJSONArray("mimes"),job.getString("snapshotRequestId"),
                    64,32,64,signal).also{receipt->
                    val current=JSONObject(job.toString()).put("frontier",receipt)
                    requireLiveConnection(c,current,receipt.getBoolean("complete"))
                }
            }
        }
    }
}

/** Future authorized on-device job. No intelligence execution occurs here.
 * Each native activation is bounded; WorkManager continues the same exact
 * request after interruption, and never starts a replacement population. */
class NexusNativePreparationWorker(context:Context,parameters:WorkerParameters):Worker(context,parameters){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        val id=inputData.getString("id")?:return Result.failure()
        val generation=inputData.getLong("generation",0L)
        val job=NexusNativePreparation.read(c,id)?:return Result.failure()
        if(!NexusNativePreparation.update(c,id,generation,"running"))return Result.success()
        val local=NexusLocalCourseFence.profile(job)!=null
        val opening=if(local)NexusNativePreparation.localPreparationOpening(c,job)else null
        if(local&&opening==null){NexusNativePreparation.pause(c,id);return Result.success()}
        if(opening?.automatic==true&&!NexusInitiativePower.intensiveReady(c)){
            NexusNativePreparation.update(c,id,generation,"queued",error="Waiting for charging and device idle.");return Result.retry()
        }
        val power=if(opening?.automatic==true)NexusInitiativePower.watch(c,signal)else null
        val deadline=SystemClock.elapsedRealtime()+7*60*1000L
        try{
            while(!isStopped&&SystemClock.elapsedRealtime()<deadline){
                signal.throwIfCanceled()
                if(!NexusNativePreparation.active(c,id,generation))return Result.success()
                val current=NexusNativePreparation.read(c,id)?:return Result.success()
                if(current.optLong("generation",0L)!=generation)return Result.success()
                if(!NexusNativePreparation.localPreparationAllowed(c,current)){NexusNativePreparation.pause(c,id);return Result.success()}
                if(current.optBoolean("automaticArtwork")&&!NexusArtworkLearning.anyEnabled(c)){
                    NexusNativePreparation.pauseArtwork(c,id);return Result.success()
                }
                val receipt=NexusNativePreparation.advance(c,current,signal)
                signal.throwIfCanceled()
                if(!NexusNativePreparation.localPreparationAllowed(c,current)){NexusNativePreparation.pause(c,id);return Result.success()}
                val stage=receipt.getString("stage")
                when{
                    receipt.getBoolean("complete")->{
                        NexusNativePreparation.update(c,id,generation,"prepared",receipt);return Result.success()
                    }
                    stage in setOf("inventory-blocked","inventory-discovery-blocked")->{
                        NexusNativePreparation.update(c,id,generation,"blocked",receipt,
                            "The native source frontier is incomplete. Inspect the retained failure before resuming.")
                        return Result.success()
                    }
                    !NexusNativePreparation.update(c,id,generation,"running",receipt)->return Result.success()
                }
                Thread.sleep(1500)
            }
            return if(isStopped)Result.success() else Result.retry()
        }catch(e:Exception){
            if(isStopped||!NexusNativePreparation.active(c,id,generation))return Result.success()
            if(signal.isCanceled){
                if(opening?.automatic==true){NexusNativePreparation.update(c,id,generation,"queued",error="Waiting for charging and device idle.");return Result.retry()}
                return Result.success()
            }
            val message=e.message?:"Native preparation interrupted"
            if(message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned")||
                message.contains("Verification queue is full")){
                NexusNativePreparation.update(c,id,generation,"queued",error=message)
                return Result.retry()
            }
            NexusNativePreparation.update(c,id,generation,"blocked",error=message)
            return Result.success()
        }finally{power?.close()}
    }
}
