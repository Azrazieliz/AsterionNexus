package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex

/** Persistent metadata-only whole-Library inventory. Each actual source
 * uses the existing durable provider cursor; no acquisition or originals
 * are requested by this operation. Scope changes stay visible. */
internal object NexusLibraryInventory {
    private const val PREF="nexus_whole_library_inventory"
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    @Synchronized fun begin(c:Context){
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val sources=NexusCorpusConsent.scopes(c,owner)
        val current=load(c)
        if(current!=null){
            current.put("maintainRetainedCatalogues",true).put("explicitRetainedCatalogues",true)
            val rows=current.getJSONArray("sources")
            // Recover existing request keys only within the current
            // connection. Revoked source observations remain historical.
            syncConnections(c,owner,rows,sources)
            save(c,current)
        }else{
            save(c,JSONObject().put("maintainRetainedCatalogues",true).put("explicitRetainedCatalogues",true).put("sources",JSONArray(sources.map{adopt(c,owner,it)})))
        }
        startMissing(c)
        NexusLibraryInventoryJob.schedule(c)
        NexusLibraryInventoryJob.scheduleContinuation(c)
    }
    /** Used by a selected saved-search or Library Train metadata action.
     * Recheck the same connection before and after any provider work. No
     * sibling traversal, original fetch, semantic request or upload change. */
    internal fun observeForSearch(c:Context,target:NexusRetainedLibraryQuery.Source,
            retainedOnly:Boolean=false,maintainCatalogue:Boolean=true):String{
        if(retainedOnly&&(target.kind!="terabox"||target.state!="NOT_CAPTURED"))return ""
        val owner=NexusPartnerBridge.embeddedOwner(c)
        fun authorized():NexusCorpusConsent.Scope{
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Observation cancelled")
            val source=NexusCorpusConsent.requireScope(c,owner,target.collection)
            NexusCorpusConsent.requireConnection(source,target.connectionEpoch)
            NexusCorpusProtocol.require(source.inherited&&source.kind==target.kind&&source.root==target.root&&
                source.allowsInventoryPurpose("library_read"),"PERMISSION","Selected Library source changed")
            return source
        }
        val source=authorized()
        NexusCorpusInventory.validateRetainedQuerySources(c,owner,listOf(target))
        val existing=NexusCorpusInventory.latestRetainedObservation(c,owner,source.id)
        if(existing!=null){
            if(!maintainCatalogue&&target.inventory.isNotBlank()&&existing.id!=target.inventory)
                return "This account’s saved catalogue changed. Open Train again."
            if(existing.state=="READY")return "Saved observations are available."
            if(!retainedOnly)NexusCorpusInventory.status(c,owner,existing.id)
            return "Updating saved metadata."
        }
        if(source.kind=="terabox"){
            val client=FgTeraboxClient.forScope(c,source.account)
            FgTeraboxSearchIndex(c,client,source.account,null).use{index->
                // Consult the retained frontier first. Do not refresh a
                // directory merely because an existing index has not yet
                // been copied into the host observation journal.
                val prior=index.previewFrontier()
                if(!prior.complete||prior.generation<=0){
                    if(retainedOnly)return ""
                    var revision=prior.revision
                    // Continue only a productive, eligible task. A blocked
                    // provider or a non-advancing cursor requires explicit recovery.
                    while(true){
                        val slice=index.prepareArtworkCatalogSlice{!Thread.currentThread().isInterrupted}
                        authorized()
                        if(slice.complete)break
                        if(BrowseCoverage.needsSession(slice.reason))
                            return "Account access needs verification. Use Library search to sign in."
                        if(!slice.continuationReady||slice.revision<=revision)
                            return "Index incomplete. Check account access or retry this source later."
                        revision=slice.revision
                    }
                }
            }
        }
        return synchronized(this){
            val current=authorized()
            val run=load(c)?:JSONObject().put("sources",JSONArray())
            val rows=run.getJSONArray("sources")
            syncConnections(c,owner,rows,listOf(current))
            val selected=(0 until rows.length()).map{rows.getJSONObject(it)}.first{it.getString("collectionId")==current.id}
            // Persist the operation key before admission so an interrupted
            // dispatch cannot create a second independent observation.
            // An explicit one-source training preparation does not opt other
            // Library connections into recurring indexing or disable earlier consent.
            if(maintainCatalogue&&!retainedOnly)run.put("maintainRetainedCatalogues",true).put("explicitRetainedCatalogues",true)
            save(c,run)
            val key=selected.getString("key")
            val adopted=NexusCorpusInventory.latestRetainedObservation(c,owner,current.id)
                ?:NexusCorpusInventory.findObservationByKey(c,owner,current.id,key)
            if(!maintainCatalogue&&target.inventory.isNotBlank()&&adopted!=null&&adopted.id!=target.inventory)
                return@synchronized "This account’s saved catalogue changed. Open Train again."
            val prior=adopted?.id?:target.inventory.ifBlank{selected.optString("inventoryId")}
            val actual=if(prior.isNotBlank()){
                val state=NexusCorpusInventory.status(c,owner,prior).getJSONObject("inventory")
                if(retainedOnly&&state.getString("state")=="FAILED")return@synchronized ""
                when(NexusInventoryRefreshPolicy.action(state.getString("state"),state.optString("errorCode"))){
                    NexusInventoryRefreshPolicy.Action.RETRY->NexusCorpusInventory.resume(c,owner,prior).getJSONObject("inventory")
                    NexusInventoryRefreshPolicy.Action.WAIT,NexusInventoryRefreshPolicy.Action.PROMOTE->state
                    NexusInventoryRefreshPolicy.Action.REPLACE->return@synchronized "Check source permission or integrity before retrying."
                }
            }else if(current.kind=="terabox"){
                NexusCorpusInventory.beginCatalogueObservation(c,owner,current.id,key).getJSONObject("inventory")
            }else{
                NexusCorpusInventory.begin(c,owner,JSONObject().put("collectionId",current.id)
                    .put("purpose","library_read").put("inventoryKey",key)).getJSONObject("inventory")
            }
            authorized()
            val id=actual.getString("inventoryId")
            val registered=NexusCorpusInventory.latestRetainedObservation(c,owner,current.id)
            if(registered!=null&&registered.id==id)selected.put("key",registered.key)
            selected.put("inventoryId",id);selected.remove("error");save(c,run)
            when(actual.getString("state")){
                "READY"->"Saved observations are available."
                "SCANNING","PENDING"->"Updating saved metadata."
                else->"Source observation incomplete; check access before retrying."
            }
        }
    }
    /** A completed older browsing enumeration isn't a training capture.
     * Recover it by admitting a separate, catalogue-only metadata observation.
     * This never changes the selected browsing row or enlists another source
     * in the whole-Library maintenance worker. */
    internal fun recoverTrainingCatalogue(c:Context,target:NexusRetainedLibraryQuery.Source):String{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        require(target.state=="READY"&&target.capture.isBlank()&&target.inventory.isNotBlank())
        fun authorized():NexusCorpusConsent.Scope{
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Catalogue recovery cancelled")
            val source=NexusCorpusConsent.requireScope(c,owner,target.collection)
            NexusCorpusConsent.requireConnection(source,target.connectionEpoch)
            require(source.inherited&&source.kind=="terabox"&&target.kind==source.kind&&
                source.root=="/"&&target.root==source.root&&source.allowsInventoryPurpose("library_read"))
            val same=NexusCorpusInventory.retainedQuerySources(c,owner,only=source.id).singleOrNull()
            require(same==target){"The exact Library catalogue changed. Open Train again."}
            return source
        }
        val selected=authorized()
        val key="train-catalogue:"+NexusCorpusProtocol.digest(JSONArray()
            .put(selected.id).put(selected.connectionEpoch).put(target.inventory).toString())
        fun retained()=NexusCorpusInventory.findObservationByKey(c,owner,selected.id,key,includeCapture=true)
        fun status(id:String)=NexusCorpusInventory.status(c,owner,id).getJSONObject("inventory")
        fun progress()=
            "Preparing the saved catalogue for this account. Check again to see when it is ready."
        var existing=retained()
        if(existing?.state in setOf("PENDING","SCANNING")){
            status(checkNotNull(existing).id)
            authorized()
            return progress()
        }
        // Reuse a complete catalogue. If necessary, advance one existing
        // provider slice; each further explicit check keeps its durable cursor.
        val client=FgTeraboxClient.forScope(c,selected.account)
        FgTeraboxSearchIndex(c,client,selected.account,null).use{index->
            val before=index.previewFrontier()
            if(before.complete&&before.generation>0)return@use
            val step=index.prepareArtworkCatalogSlice{!Thread.currentThread().isInterrupted}
            authorized()
            if(!step.complete){
                if(BrowseCoverage.needsSession(step.reason))
                    return "Reconnect this TeraBox account in Library, then continue its catalogue."
                return if(step.continuationReady)"Catalogue progress saved. Continue preparing this account."
                    else "Catalogue preparation paused. Check this account’s access and try again."
            }
        }
        authorized()
        existing=retained()
        if(existing?.state=="READY"){
            require(existing.capture!=null){"The finished observation has no admissible catalogue capture."}
            return "Catalogue recovered. Check this account’s saved training."
        }
        if(existing?.state in setOf("PENDING","SCANNING")){
            status(checkNotNull(existing).id)
            return progress()
        }
        if(existing!=null){
            val current=status(existing.id)
            if(NexusInventoryRefreshPolicy.action(current.getString("state"),current.optString("errorCode"))!=
                NexusInventoryRefreshPolicy.Action.RETRY)
                return "This catalogue cannot be retried yet. Check access to this TeraBox account."
            authorized()
            NexusCorpusInventory.resume(c,owner,existing.id)
        }else{
            authorized()
            NexusCorpusInventory.beginCatalogueObservation(c,owner,selected.id,key)
        }
        return progress()
    }

    /** Explicit new source observation, not a rescan of the Library index.
     * Preserve earlier inventory identities so existing native jobs retain
     * their exact population. A complete TeraBox catalogue is reused. */
    @Synchronized fun refreshSource(c:Context,collection:String){
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val source=NexusCorpusConsent.requireScope(c,owner,collection)
        val run=load(c)?:throw IllegalStateException("Start the Library inventory first")
        val rows=run.getJSONArray("sources")
        syncConnections(c,owner,rows,listOf(source));save(c,run)
        val index=(0 until rows.length()).firstOrNull{rows.getJSONObject(it).getString("collectionId")==collection}
            ?:throw IllegalStateException("Source is not in this inventory")
        val prior=rows.getJSONObject(index)
        val oldId=prior.optString("inventoryId")
        if(oldId.isBlank()){
            startMissing(c,collection);NexusLibraryInventoryJob.schedule(c)
            NexusLibraryInventoryJob.scheduleContinuation(c);return
        }
        val inFlight=prior.optJSONObject("retainedRefresh")
        if(inFlight!=null){
            when(advancePending(c,owner,run,prior,source)){
                NexusInventoryRefreshPolicy.Action.WAIT,NexusInventoryRefreshPolicy.Action.RETRY,NexusInventoryRefreshPolicy.Action.PROMOTE->return
                NexusInventoryRefreshPolicy.Action.REPLACE->archiveFailedRefresh(c,run,prior)
            }
        }
        val oldState=NexusCorpusInventory.status(c,owner,oldId).getJSONObject("inventory")
        when(NexusInventoryRefreshPolicy.action(oldState.getString("state"),oldState.optString("errorCode"))){
            NexusInventoryRefreshPolicy.Action.WAIT->return
            NexusInventoryRefreshPolicy.Action.RETRY->{NexusCorpusInventory.resume(c,owner,oldId);return}
            else->{}
        }
        if(NexusCorpusInventory.retainedCatalogueCurrent(c,owner,oldId))return
        if(oldState.getString("state")=="READY"){
            // Explicit refresh may re-observe its source; never replace the
            // complete selected baseline with the in-flight observation.
            if(source.kind=="terabox"&&run.optBoolean("maintainRetainedCatalogues")){
                // Wake the existing scanner rather than start another traversal.
                NexusLibraryInventoryJob.scheduleContinuation(c)
            }else startPending(c,owner,run,prior,source,NexusInventoryRefreshPolicy.Mode.FULL)
            return
        }
        val history=prior.optJSONArray("history")?:JSONArray()
        history.put(JSONObject().put("inventoryId",oldId).put("key",prior.getString("key")))
        rows.put(index,row(source).put("history",history))
        save(c,run)
        startMissing(c,collection)
        NexusLibraryInventoryJob.schedule(c)
        NexusLibraryInventoryJob.scheduleContinuation(c)
    }
    private fun archiveFailedRefresh(c:Context,run:JSONObject,row:JSONObject){
        val pending=row.optJSONObject("retainedRefresh")?:return
        val history=row.optJSONArray("history")?:JSONArray()
        history.put(NexusCorpusProtocol.copy(pending).put("role","unpromoted-refresh"))
        row.put("history",history);row.remove("retainedRefresh");save(c,run)
    }
    private fun startPending(c:Context,owner:NexusPartnerBridge.Partner,run:JSONObject,row:JSONObject,
                             source:NexusCorpusConsent.Scope,mode:NexusInventoryRefreshPolicy.Mode,
                             deviceBaseline:String?=null,target:String?=null,probeKey:String?=null){
        check(row.optJSONObject("retainedRefresh")==null)
        val pending=JSONObject().put("baseline",row.getString("inventoryId")).put("key",UUID.randomUUID().toString()).put("mode",mode.name)
        if(mode in setOf(NexusInventoryRefreshPolicy.Mode.DEVICE,NexusInventoryRefreshPolicy.Mode.DIRECTORY)){
            require(deviceBaseline!=null&&target!=null)
            pending.put("deviceBaseline",deviceBaseline).put("target",target)
            if(mode==NexusInventoryRefreshPolicy.Mode.DIRECTORY)pending.put("probeKey",requireNotNull(probeKey))
        }
        row.put("retainedRefresh",pending);save(c,run)
        NexusLibraryInventoryJob.schedule(c)
        val action=advancePending(c,owner,run,row,source)
        if(action==NexusInventoryRefreshPolicy.Action.REPLACE||!pending.has("inventoryId"))
            throw IllegalStateException(pending.optString("error","Source observation has not been admitted"))
    }
    /** The operation key is durable before dispatch; begin is idempotent.
     * Every mode preserves the selected complete baseline until READY. */
    private fun advancePending(c:Context,owner:NexusPartnerBridge.Partner,run:JSONObject,row:JSONObject,
                               source:NexusCorpusConsent.Scope):NexusInventoryRefreshPolicy.Action{
        val pending=row.getJSONObject("retainedRefresh")
        check(pending.getString("baseline")==row.getString("inventoryId"))
        if(!pending.has("inventoryId")){
            val key=pending.getString("key")
            // If dispatch threw after committing its journal, recover its
            // exact key before classifying a pre-admission failure.
            val recovered=NexusCorpusInventory.findObservationByKey(c,owner,source.id,key)
            if(recovered!=null){
                pending.put("inventoryId",recovered.id);save(c,run)
            }else{
                if(pending.optString("state")=="FAILED_TO_DISPATCH"&&
                    NexusInventoryRefreshPolicy.dispatchFailure(pending.optString("errorCode"))==NexusInventoryRefreshPolicy.Action.REPLACE)
                    return NexusInventoryRefreshPolicy.Action.REPLACE
                val actual=try{
                    when(NexusInventoryRefreshPolicy.mode(pending.optString("mode"))){
                        NexusInventoryRefreshPolicy.Mode.RETAINED->NexusCorpusInventory.beginRetainedRefresh(c,owner,source.id,pending.getString("baseline"),key)
                        NexusInventoryRefreshPolicy.Mode.CATALOGUE->NexusCorpusInventory.beginCatalogueObservation(c,owner,source.id,key)
                        NexusInventoryRefreshPolicy.Mode.FULL->NexusCorpusInventory.begin(c,owner,JSONObject().put("collectionId",source.id).put("purpose","library_read").put("inventoryKey",key))
                        NexusInventoryRefreshPolicy.Mode.DEVICE->NexusCorpusInventory.beginDeviceRefresh(c,owner,source.id,pending.getString("deviceBaseline"),pending.getString("target"),key)
                        NexusInventoryRefreshPolicy.Mode.DIRECTORY->NexusCorpusInventory.beginDeviceDirectoryRefresh(c,owner,source.id,pending.getString("deviceBaseline"),pending.getString("target"),pending.getString("probeKey"),key)
                    }.getJSONObject("inventory")
                }catch(e:NexusCorpusProtocol.Denied){
                    pending.put("state","FAILED_TO_DISPATCH").put("errorCode",e.code).put("error",e.safeReason)
                    save(c,run)
                    return NexusInventoryRefreshPolicy.dispatchFailure(e.code)
                }
                pending.put("inventoryId",actual.getString("inventoryId"));save(c,run)
            }
        }
        val id=pending.getString("inventoryId")
        val actual=NexusCorpusInventory.status(c,owner,id).getJSONObject("inventory")
        pending.put("state",actual.getString("state")).put("errorCode",actual.optString("errorCode"));pending.remove("error")
        val action=NexusInventoryRefreshPolicy.action(actual.getString("state"),actual.optString("errorCode"))
        when(action){
            NexusInventoryRefreshPolicy.Action.PROMOTE->promote(row,pending)
            NexusInventoryRefreshPolicy.Action.RETRY->{
                save(c,run)
                NexusCorpusInventory.resume(c,owner,id)
                pending.put("state","PENDING").put("errorCode","")
            }
            NexusInventoryRefreshPolicy.Action.REPLACE->pending.put("error","Source observation could not complete: "+actual.optString("errorCode"))
            else->{}
        }
        save(c,run);return action
    }
    private fun promote(row:JSONObject,pending:JSONObject){
        val history=row.optJSONArray("history")?:JSONArray()
        history.put(JSONObject().put("inventoryId",row.getString("inventoryId")).put("key",row.getString("key")))
        row.put("history",history).put("inventoryId",pending.getString("inventoryId")).put("key",pending.getString("key"))
        row.remove("retainedRefresh");row.remove("error")
    }
    /** Background-only metadata observation of currently connected Library
     * sources. Adopt exact durable journals and preserve their request keys.
     * Never read originals, demand proof, acquire evidence or block ordinary
     * browsing. A completed baseline stays selected until its delta succeeds. */
    @Synchronized internal fun maintain(c:Context,stop:()->Boolean):Long?{
        if(stop()||Thread.currentThread().isInterrupted)return null
        val initialOwner=NexusPartnerBridge.embeddedOwner(c)
        val connected=NexusCorpusConsent.scopes(c,initialOwner)
        val initial=load(c)?:JSONObject().put("sources",JSONArray())
        var nextWake:Long?=null
        val initialRows=initial.getJSONArray("sources")
        // A normal app launch maintains the shared provider catalogue,
        // not an additional whole-Library native inventory. Only an explicit
        // inventory/search request opts into that separate retained capture.
        val explicit=initial.optBoolean("explicitRetainedCatalogues")
        initial.put("maintainRetainedCatalogues",explicit)
        syncConnections(c,initialOwner,initialRows,connected)
        save(c,initial)
        val authorized=connected.associateBy{it.id}
        for(i in 0 until initialRows.length()){
            if(stop()||Thread.currentThread().isInterrupted)return null
            val row=initialRows.getJSONObject(i)
            val source=authorized[row.getString("collectionId")]?:continue
            if(explicit&&!row.has("inventoryId")&&source.kind!="terabox")startMissing(c,source.id)
        }
        val run=load(c)?:return null
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val scopes=NexusCorpusConsent.scopes(c,owner).associateBy{it.id}
        val rows=run.getJSONArray("sources")
        val selected=(0 until rows.length()).map{rows.getJSONObject(it)}.associateBy{it.getString("collectionId")}
        val ordered=NexusInventoryRefreshPolicy.orderedSources(selected.keys.filter{it in scopes},run.optString("lastAttemptedSource"))
        for(collection in ordered){
            if(stop()||Thread.currentThread().isInterrupted)return null
            val row=selected.getValue(collection)
            val source=scopes.getValue(collection)
            // Persist before the potentially interruptible provider call.
            run.put("lastAttemptedSource",collection);save(c,run)
            try{
                // TeraBox catalogue maintenance must never be blocked by
                // the native inventory mirror or its optional learning jobs.
                val cloudManaged=source.kind=="terabox"
                val cloud=if(cloudManaged){
                    val client=FgTeraboxClient.forScope(c,source.account)
                    FgTeraboxSearchIndex(c,client,source.account,null).use{index->
                        // Suggestions are nonmutating and can use existing
                        // authorized metadata even before a provider check.
                        // A failed online refresh does not block this work.
                        val preceding=index.previewFrontier()
                        fun consumeEpisodes(){
                            if(!stop()&&runCatching{
                                client.requireScope(source.account)
                                NexusEpisodeProposals.capture(c,source.account,index,stop)
                            }.getOrDefault(false))
                                nextWake=NexusInventoryWakePolicy.earlier(nextWake,System.currentTimeMillis())
                        }
                        if(preceding.generation>0)consumeEpisodes()
                        index.prepareArtworkCatalogSlice{!stop()&&!Thread.currentThread().isInterrupted}.also{slice->
                            if(slice.generation>0&&(slice.generation!=preceding.generation||
                                slice.revision!=preceding.revision))consumeEpisodes()
                        }
                    }.also{slice->
                        // Reuse a successful live scan under the existing
                        // read scope; no upload grant or new probe is needed.
                        if(slice.sessionVerified&&!stop()&&!Thread.currentThread().isInterrupted)
                            runCatching{NexusBookCloudReplay.afterVerifiedRead(c,source.account)}
                        row.put("cloudDiscovery",JSONObject().put("generation",slice.generation).put("revision",slice.revision)
                            .put("complete",slice.complete).put("reason",slice.reason).put("continuationReady",slice.continuationReady)
                            .put("retryAt",slice.retryAtMs))
                        nextWake=NexusInventoryWakePolicy.earlier(nextWake,
                            NexusInventoryWakePolicy.fromSlice(slice.continuationReady,slice.retryAtMs,System.currentTimeMillis()))
                        save(c,run)
                    }
                }else null
                if(!run.optBoolean("explicitRetainedCatalogues"))continue
                val baseline=row.optString("inventoryId")
                val existing=if(baseline.isBlank())null else NexusCorpusInventory.status(c,owner,baseline).getJSONObject("inventory")
                if(existing!=null){
                    if(NexusInventoryRefreshPolicy.held(existing.getString("state"),existing.optString("errorCode")))continue
                    if(NexusInventoryRefreshPolicy.action(existing.getString("state"),existing.optString("errorCode"))==NexusInventoryRefreshPolicy.Action.WAIT)continue
                }
                val heldRefresh=row.optJSONObject("retainedRefresh")
                if(heldRefresh!=null&&NexusInventoryRefreshPolicy.held(heldRefresh.optString("state"),heldRefresh.optString("errorCode")))continue
                if(existing==null){
                    if(cloud?.complete==true){
                        val key=row.getString("key")
                        val recovered=NexusCorpusInventory.findObservationByKey(c,owner,source.id,key)
                        val id=recovered?.id?:NexusCorpusInventory.beginCatalogueObservation(c,owner,source.id,key).getJSONObject("inventory").getString("inventoryId")
                        row.put("inventoryId",id);row.remove("error");save(c,run)
                    }
                    continue
                }
                if(NexusInventoryRefreshPolicy.action(existing.getString("state"),existing.optString("errorCode"))==NexusInventoryRefreshPolicy.Action.RETRY){
                    if(!cloudManaged||cloud?.complete==true)NexusCorpusInventory.resume(c,owner,baseline)
                    continue
                }
                if(existing.getString("state")!="READY"){
                    // A terminal initial failure has no completed baseline
                    // to promote. Preserve it as history, obtain a fresh key
                    // and resume ordinary metadata-only discovery next slice.
                    if(run.optBoolean("maintainRetainedCatalogues")&&
                        NexusInventoryRefreshPolicy.initialRequestNeedsReplacement(existing.getString("state"),existing.optString("errorCode"))){
                        val history=row.optJSONArray("history")?:JSONArray()
                        history.put(JSONObject().put("inventoryId",baseline).put("key",row.getString("key"))
                            .put("state",existing.getString("state")).put("errorCode",existing.optString("errorCode")))
                        row.put("history",history).put("key",UUID.randomUUID().toString())
                        row.remove("inventoryId");row.remove("deviceRefresh");save(c,run)
                    }
                    continue
                }
                val pending=row.optJSONObject("retainedRefresh")
                if(pending!=null){
                    val action=advancePending(c,owner,run,row,source)
                    if(action==NexusInventoryRefreshPolicy.Action.REPLACE){
                        val mode=NexusInventoryRefreshPolicy.mode(pending.optString("mode"))
                        if(!NexusInventoryRefreshPolicy.automaticRefreshReplacementAllowed(
                            pending.optString("state"),pending.optString("errorCode"),mode,cloudManaged,
                            source.kind=="registry-all"&&run.optBoolean("maintainRetainedCatalogues")))continue
                        if(mode==NexusInventoryRefreshPolicy.Mode.DIRECTORY){
                            NexusCorpusInventory.abandonDeviceProbe(c,owner,source.id,pending.getString("deviceBaseline"),pending.getString("probeKey"))
                            archiveFailedRefresh(c,run,row)
                        }else if(NexusInventoryRefreshPolicy.automaticReplacementAllowed(mode,cloudManaged,
                            source.kind=="registry-all"&&run.optBoolean("maintainRetainedCatalogues"))){
                            archiveFailedRefresh(c,run,row)
                        }
                    }
                    continue
                }
                if(!run.optBoolean("maintainRetainedCatalogues"))continue
                if(source.kind=="device-tree"){
                    val completedAt=row.optLong("deviceProbeCompletedAt")
                    val now=System.currentTimeMillis()
                    if(row.optString("deviceProbeBaseline")==baseline&&completedAt>0&&now>=completedAt&&now-completedAt<30L*60*1000)continue
                    val slice=NexusCorpusInventory.probeDeviceSlice(c,owner,baseline,stop)
                    if(slice.more)nextWake=NexusInventoryWakePolicy.earlier(nextWake,System.currentTimeMillis())
                    val ready=slice.ready
                    if(ready!=null)startPending(c,owner,run,row,source,NexusInventoryRefreshPolicy.Mode.DIRECTORY,ready.baseline,ready.target,ready.key)
                    else if(!slice.more&&!stop()){
                        row.put("deviceProbeBaseline",baseline).put("deviceProbeCompletedAt",now);save(c,run)
                    }
                }else if(cloudManaged){
                    val mode=NexusInventoryRefreshPolicy.cloudCaptureMode(cloud?.complete==true,
                        NexusCorpusInventory.retainedCatalogueCurrent(c,owner,baseline),NexusCorpusInventory.retainedCatalogueAdvanced(c,owner,baseline))
                    if(mode!=null)startPending(c,owner,run,row,source,mode)
                }else if(source.kind=="registry-all"&&NexusCorpusInventory.retainedCatalogueAdvanced(c,owner,baseline))
                    startPending(c,owner,run,row,source,NexusInventoryRefreshPolicy.Mode.RETAINED)
            }catch(e:Exception){
                if(stop()||Thread.currentThread().isInterrupted)return null
                val error=if(e is NexusCorpusProtocol.Denied)e.safeReason else "Retained catalogue refresh unavailable"
                row.optJSONObject("retainedRefresh")?.put("error",error)?:row.put("error",error)
                save(c,run)
            }
        }
        return nextWake
    }
    /** Explicit single device observation, with the operation key retained
     * before scheduling. No other source is enumerated by this action. */
    @Synchronized fun observeDevice(c:Context,tree:android.net.Uri,folder:String?=null){
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val collection=NexusCorpusConsent.inheritedId("device-tree","",tree.toString())
        val source=NexusCorpusConsent.requireScope(c,owner,collection)
        val run=load(c)?:JSONObject().put("sources",JSONArray())
        val rows=run.getJSONArray("sources")
        if((0 until rows.length()).any{rows.getJSONObject(it).getString("collectionId")==collection}){
            syncConnections(c,owner,rows,listOf(source));save(c,run)
        }
        val index=(0 until rows.length()).firstOrNull{rows.getJSONObject(it).getString("collectionId")==collection}
        var prior=index?.let{rows.getJSONObject(it)}
        // A complete observation established through another host entry
        // point is still the exact baseline, not a reason to discard it.
        if(prior==null){
            val adopted=adopt(c,owner,source)
            if(adopted.has("inventoryId")){rows.put(adopted);prior=adopted;save(c,run)}
        }
        if(prior!=null&&!prior.has("inventoryId")){
            val recovered=NexusCorpusInventory.findObservationByKey(c,owner,collection,prior.getString("key"))
            if(recovered!=null){
                prior.put("inventoryId",recovered.id);save(c,run)
                if(recovered.state in setOf("PENDING","SCANNING")){
                    startMissing(c,collection);return
                }
            }
            // If no journal exists, the failed request is historical only;
            // this explicit new selection can proceed with a fresh key.
        }
        val priorPending=prior?.optJSONObject("retainedRefresh")
        if(prior!=null&&priorPending!=null){
            val same=NexusInventoryRefreshPolicy.matchesDeviceSelection(
                NexusInventoryRefreshPolicy.mode(priorPending.optString("mode")),priorPending.optString("target"),folder)
            when(advancePending(c,owner,run,prior,source)){
                NexusInventoryRefreshPolicy.Action.WAIT,NexusInventoryRefreshPolicy.Action.RETRY->{
                    require(same){"Another source observation is in progress; complete or recover it first"};return
                }
                NexusInventoryRefreshPolicy.Action.PROMOTE->if(same)return
                NexusInventoryRefreshPolicy.Action.REPLACE->archiveFailedRefresh(c,run,prior)
            }
        }
        val baseline=if(folder!=null)NexusCorpusInventory.latestDeviceBaseline(c,owner,collection)
            ?:throw IllegalStateException("Observe the whole device tree once to establish directory membership") else null
        val current=prior?.optString("inventoryId")?.takeIf{it.isNotBlank()}
        if(current!=null){
            val status=NexusCorpusInventory.status(c,owner,current).getJSONObject("inventory").getString("state")
            require(status !in setOf("PENDING","SCANNING")){"An observation is already running; recover it first"}
            if(status=="READY"&&prior!=null){
                startPending(c,owner,run,prior,source,if(folder==null)NexusInventoryRefreshPolicy.Mode.FULL else NexusInventoryRefreshPolicy.Mode.DEVICE,baseline,folder)
                return
            }
        }
        val next=row(source)
        val history=prior?.optJSONArray("history")?:JSONArray()
        if(prior!=null)history.put(JSONObject().put("inventoryId",current?:JSONObject.NULL).put("key",prior.getString("key")).put("error",prior.optString("error")))
        next.put("history",history)
        if(baseline!=null)next.put("deviceRefresh",JSONObject().put("baseline",baseline).put("target",folder))
        val selected=(0 until rows.length()).firstOrNull{rows.getJSONObject(it).getString("collectionId")==collection}
        if(selected==null)rows.put(next)else rows.put(selected,next)
        save(c,run)
        NexusLibraryInventoryJob.schedule(c)
        startMissing(c,collection)
        val result=load(c)!!.getJSONArray("sources")
        val actual=(0 until result.length()).map{result.getJSONObject(it)}.first{it.getString("collectionId")==collection}
        require(actual.has("inventoryId")){actual.optString("error","Device observation unavailable")}
    }
    /** Preserve old operation identities and the recorded history. A
     * reconnected root cannot retarget a revoked native observation. */
    private fun syncConnections(c:Context,owner:NexusPartnerBridge.Partner,rows:JSONArray,sources:List<NexusCorpusConsent.Scope>){
        for(source in sources){
            val index=(0 until rows.length()).firstOrNull{rows.getJSONObject(it).getString("collectionId")==source.id}
            if(index==null){rows.put(adopt(c,owner,source));continue}
            val old=rows.getJSONObject(index)
            if(old.optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION)==source.connectionEpoch)continue
            val history=old.optJSONArray("history")?:JSONArray()
            val retained=NexusCorpusProtocol.copy(old).apply{remove("history");put("role","revoked-connection")}
            history.put(retained)
            rows.put(index,adopt(c,owner,source).put("history",history))
        }
    }
    private fun row(source:NexusCorpusConsent.Scope)=JSONObject().put("collectionId",source.id)
        .put("connectionEpoch",source.connectionEpoch)
        .put("sourceLabel",when(source.kind){"registry-all"->"Registered originals";"terabox"->"TeraBox "+source.id.take(8);else->"Device tree "+source.id.take(8)})
        .put("key",UUID.randomUUID().toString())
    private fun adopt(c:Context,owner:NexusPartnerBridge.Partner,source:NexusCorpusConsent.Scope):JSONObject{
        val retained=NexusCorpusInventory.latestRetainedObservation(c,owner,source.id)
        return row(source).apply{if(retained!=null){put("inventoryId",retained.id);put("key",retained.key)}}
    }
    private fun load(c:Context)=prefs(c).getString("run",null)?.let{JSONObject(it)}
    private fun save(c:Context,j:JSONObject){check(prefs(c).edit().putString("run",j.toString()).commit())}
    private fun startMissing(c:Context,only:String?=null){
        val run=load(c)?:return
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val rows=run.getJSONArray("sources")
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            if(only!=null&&row.getString("collectionId")!=only)continue
            if(row.has("inventoryId")){
                // Recover a request retained before JobScheduler accepted it.
                try{NexusCorpusInventory.status(c,owner,row.getString("inventoryId"));row.remove("error")}
                catch(e:Exception){row.put("error",if(e is NexusCorpusProtocol.Denied)e.safeReason else "Source inventory unavailable")}
                save(c,run)
                continue
            }
            try{
                val source=NexusCorpusConsent.requireScope(c,owner,row.getString("collectionId"))
                NexusCorpusConsent.requireConnection(source,row.optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION))
                if(source.kind=="terabox"&&run.optBoolean("maintainRetainedCatalogues"))continue
                val targeted=row.optJSONObject("deviceRefresh")
                val actual=if(targeted!=null)NexusCorpusInventory.beginDeviceRefresh(c,owner,row.getString("collectionId"),
                    targeted.getString("baseline"),targeted.getString("target"),row.getString("key")).getJSONObject("inventory")
                else NexusCorpusInventory.begin(c,owner,JSONObject().put("collectionId",row.getString("collectionId"))
                    .put("purpose","library_read").put("inventoryKey",row.getString("key"))).getJSONObject("inventory")
                row.put("inventoryId",actual.getString("inventoryId"));row.remove("error")
            }catch(e:Exception){row.put("error",if(e is NexusCorpusProtocol.Denied)e.safeReason else "Source inventory unavailable")}
            save(c,run)
        }
    }
    internal data class PreparedObservation(val id:String,val key:String,val mediaTypes:List<String>,
                                            val capture:NexusCorpusInventory.CapturePin?=null)

    /** Reuse the exact durable provider observation for the first native
     * preparation. A historical expired or changed inventory never becomes
     * a silently refreshed native population. */
    @Synchronized fun preparedObservation(c:Context,collection:String):PreparedObservation?{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val source=NexusCorpusConsent.requireScope(c,owner,collection)
        val rows=load(c)?.getJSONArray("sources")
        val row=rows?.let{a->(0 until a.length()).map{a.getJSONObject(it)}.firstOrNull{
            it.getString("collectionId")==collection&&it.optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION)==source.connectionEpoch
        }}
        val retained=if(row==null)NexusCorpusInventory.latestRetainedObservation(c,owner,collection)?:return null else null
        val id=row?.optString("inventoryId")?.takeIf{it.isNotBlank()}?:retained?.id
        val key=row?.optString("key")?.takeIf{it.isNotBlank()}?:retained?.key
        val exact=if(id!=null&&key!=null)
            NexusCorpusInventory.findObservationByKey(c,owner,collection,key,includeCapture=true)
                ?.takeIf{it.id==id&&it.state=="READY"}
            else null
        // A metadata-only legacy row can remain the browsing baseline.
        // Train may use the newly completed same-account captured observation,
        // never the old uncaptured rows. Started jobs still recheck their exact
        // original inventory, capture and authorization independently.
        val replacement=if(source.kind=="terabox"&&exact?.capture==null){
            val latest=NexusCorpusInventory.latestRetainedObservation(c,owner,collection)
            latest?.takeIf{it.id!=exact?.id&&it.state=="READY"}?.let{chosen->
                NexusCorpusInventory.findObservationByKey(c,owner,collection,chosen.key,includeCapture=true)
                    ?.takeIf{it.id==chosen.id&&it.state=="READY"&&it.capture!=null}
            }
        }else null
        val observed=checkNotNull(replacement?:exact){"Complete or recover source enumeration first"}
        val report=NexusCorpusInventory.report(c,owner,observed.id)
        require(report.getJSONObject("inventory").getString("state")=="READY"){"Complete or recover source enumeration first"}
        val dimensions=report.getJSONObject("dimensions").getJSONObject("mime")
        val types=dimensions.keys().asSequence().filter{it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+"))}
            .map{it.substringBefore('/')+"/*"}.distinct().sorted().toList()
        return PreparedObservation(observed.id,observed.key,types,observed.capture)
    }
    @Synchronized fun reconciliation(c:Context):JSONObject?{
        val run=load(c)?:return null
        val rows=run.getJSONArray("sources")
        val selected=linkedMapOf<String,String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            val id=row.optString("inventoryId")
            if(id.isNotBlank())selected[row.getString("collectionId")]=id
        }
        return NexusCorpusInventory.reconcile(c,NexusPartnerBridge.embeddedOwner(c),selected)
    }
    @Synchronized fun reports(c:Context):List<JSONObject>{
        val run=load(c)?:return emptyList()
        val rows=run.getJSONArray("sources")
        if(run.optBoolean("maintainRetainedCatalogues")||(0 until rows.length()).any{rows.getJSONObject(it).optJSONObject("retainedRefresh")!=null})
            runCatching{NexusLibraryInventoryJob.schedule(c)}
        val owner=NexusPartnerBridge.embeddedOwner(c)
        return (0 until rows.length()).map{index->
            val retained=rows.getJSONObject(index)
            val pending=retained.optJSONObject("retainedRefresh")
            // Reporting is read-only except completion promotion; it never
            // starts a replacement provider traversal.
            if(pending!=null&&pending.has("inventoryId")){
                try{
                    val state=NexusCorpusInventory.status(c,owner,pending.getString("inventoryId")).getJSONObject("inventory")
                    pending.put("state",state.getString("state")).put("errorCode",state.optString("errorCode"))
                    if(NexusInventoryRefreshPolicy.action(state.getString("state"),state.optString("errorCode"))==NexusInventoryRefreshPolicy.Action.PROMOTE)
                        promote(retained,pending)
                    save(c,run)
                }catch(e:Exception){pending.put("error",if(e is NexusCorpusProtocol.Denied)e.safeReason else "Pending source observation unavailable");save(c,run)}
            }
            val row=NexusCorpusProtocol.copy(retained)
            if(row.has("inventoryId"))try{
                row.put("report",NexusCorpusInventory.report(c,owner,row.getString("inventoryId")));row.remove("error")
            }catch(e:Exception){row.put("error",if(e is NexusCorpusProtocol.Denied)e.safeReason else "Inventory unavailable")}
            row
        }
    }
}
