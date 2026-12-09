package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Explicit metadata-only whole-Library inventory. Each actual source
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
            current.put("maintainRetainedCatalogues",true)
            val rows=current.getJSONArray("sources")
            val known=(0 until rows.length()).map{rows.getJSONObject(it).getString("collectionId")}.toSet()
            // Recover existing request keys instead of silently abandoning
            // interrupted inventories. New connections get independent rows.
            for(source in sources)if(source.id !in known)rows.put(adopt(c,owner,source))
            save(c,current)
        }else{
            save(c,JSONObject().put("maintainRetainedCatalogues",true).put("sources",JSONArray(sources.map{adopt(c,owner,it)})))
        }
        startMissing(c)
        NexusLibraryInventoryJob.schedule(c)
    }
    /** Explicit new source observation, not a rescan of the Library index.
     * Preserve earlier inventory identities so existing native jobs retain
     * their exact population. A complete TeraBox catalogue is reused. */
    @Synchronized fun refreshSource(c:Context,collection:String){
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val source=NexusCorpusConsent.requireScope(c,owner,collection)
        val run=load(c)?:throw IllegalStateException("Start the Library inventory first")
        val rows=run.getJSONArray("sources")
        val index=(0 until rows.length()).firstOrNull{rows.getJSONObject(it).getString("collectionId")==collection}
            ?:throw IllegalStateException("Source is not in this inventory")
        val prior=rows.getJSONObject(index)
        val oldId=prior.optString("inventoryId")
        require(oldId.isNotBlank()){"Resume the incomplete source request first"}
        val inFlight=prior.optJSONObject("retainedRefresh")
        if(inFlight!=null){
            val recovered=if(inFlight.has("inventoryId"))inFlight.getString("inventoryId") else
                NexusCorpusInventory.findObservationByKey(c,owner,collection,inFlight.getString("key"))?.id
            if(recovered!=null){
                inFlight.put("inventoryId",recovered);save(c,run)
                val state=NexusCorpusInventory.status(c,owner,recovered).getJSONObject("inventory")
                when(NexusInventoryRefreshPolicy.action(state.getString("state"),state.optString("errorCode"))){
                    NexusInventoryRefreshPolicy.Action.WAIT->return
                    NexusInventoryRefreshPolicy.Action.RETRY->{NexusCorpusInventory.resume(c,owner,recovered);return}
                    NexusInventoryRefreshPolicy.Action.PROMOTE->{promote(prior,inFlight);save(c,run);return}
                    NexusInventoryRefreshPolicy.Action.REPLACE->{}
                }
            }
            prior.remove("retainedRefresh");save(c,run)
        }
        val oldState=NexusCorpusInventory.status(c,owner,oldId).getJSONObject("inventory")
        when(NexusInventoryRefreshPolicy.action(oldState.getString("state"),oldState.optString("errorCode"))){
            NexusInventoryRefreshPolicy.Action.WAIT->return
            NexusInventoryRefreshPolicy.Action.RETRY->{NexusCorpusInventory.resume(c,owner,oldId);return}
            else->{}
        }
        if(NexusCorpusInventory.retainedCatalogueCurrent(c,owner,oldId)){
            NexusCorpusInventory.status(c,owner,oldId)
            return
        }
        val history=prior.optJSONArray("history")?:JSONArray()
        history.put(JSONObject().put("inventoryId",oldId).put("key",prior.getString("key")))
        rows.put(index,row(source).put("history",history))
        save(c,run)
        startMissing(c,collection)
    }
    private fun promote(row:JSONObject,pending:JSONObject){
        val history=row.optJSONArray("history")?:JSONArray()
        history.put(JSONObject().put("inventoryId",row.getString("inventoryId")).put("key",row.getString("key")))
        row.put("history",history).put("inventoryId",pending.getString("inventoryId")).put("key",pending.getString("key"))
        row.remove("retainedRefresh");row.remove("error")
    }
    /** Maintain existing explicitly started whole-Library indexing.
     * No new original reads, verification or acquisition. An interrupted
     * explicitly requested initial observation may resume; automatic
     * revision refreshes themselves never traverse provider directories.
     * Keep the last complete observation selected until its delta succeeds. */
    @Synchronized internal fun maintain(c:Context,stop:()->Boolean){
        val initial=load(c)?:return
        if(!initial.optBoolean("maintainRetainedCatalogues"))return
        // Recover an initial explicitly requested observation whose key
        // survived but whose returned inventory ID did not. Reuse that key.
        val initialRows=initial.getJSONArray("sources")
        for(i in 0 until initialRows.length()){
            if(stop()||Thread.currentThread().isInterrupted)return
            val row=initialRows.getJSONObject(i)
            if(!row.has("inventoryId"))startMissing(c,row.getString("collectionId"))
        }
        val run=load(c)?:return
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val scopes=NexusCorpusConsent.scopes(c,owner).associateBy{it.id}
        val rows=run.getJSONArray("sources")
        for(i in 0 until rows.length()){
            if(stop()||Thread.currentThread().isInterrupted)return
            val row=rows.getJSONObject(i)
            val source=scopes[row.getString("collectionId")]?:continue
            if(source.kind !in setOf("registry-all","terabox"))continue
            val baseline=row.optString("inventoryId")
            if(baseline.isBlank())continue
            try{
                val existing=row.optJSONObject("retainedRefresh")
                val pending=if(existing!=null)existing else{
                    if(!NexusCorpusInventory.retainedCatalogueAdvanced(c,owner,baseline))continue
                    JSONObject().put("baseline",baseline).put("key",UUID.randomUUID().toString()).also{
                        row.put("retainedRefresh",it);save(c,run)
                    }
                }
                check(pending.getString("baseline")==baseline)
                if(!pending.has("inventoryId")){
                    val actual=NexusCorpusInventory.beginRetainedRefresh(c,owner,source.id,baseline,pending.getString("key")).getJSONObject("inventory")
                    pending.put("inventoryId",actual.getString("inventoryId"));save(c,run)
                }
                val id=pending.getString("inventoryId")
                val actual=NexusCorpusInventory.status(c,owner,id).getJSONObject("inventory")
                pending.put("state",actual.getString("state")).put("errorCode",actual.optString("errorCode"));pending.remove("error")
                when(NexusInventoryRefreshPolicy.action(actual.getString("state"),actual.optString("errorCode"))){
                    NexusInventoryRefreshPolicy.Action.PROMOTE->promote(row,pending)
                    NexusInventoryRefreshPolicy.Action.RETRY->NexusCorpusInventory.resume(c,owner,id)
                    else->{} // Preserve failed exact request; explicit refresh may replace it.
                }
                save(c,run)
            }catch(e:Exception){
                if(stop()||Thread.currentThread().isInterrupted)return
                val error=if(e is NexusCorpusProtocol.Denied)e.safeReason else "Retained catalogue refresh unavailable"
                row.optJSONObject("retainedRefresh")?.put("error",error)?:row.put("error",error)
                save(c,run)
            }
        }
    }
    /** Explicit single device observation, with the operation key retained
     * before scheduling. No other source is enumerated by this action. */
    @Synchronized fun observeDevice(c:Context,tree:android.net.Uri,folder:String?=null){
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val collection=NexusCorpusConsent.inheritedId("device-tree","",tree.toString())
        val source=NexusCorpusConsent.requireScope(c,owner,collection)
        val run=load(c)?:JSONObject().put("sources",JSONArray())
        val rows=run.getJSONArray("sources")
        val index=(0 until rows.length()).firstOrNull{rows.getJSONObject(it).getString("collectionId")==collection}
        val prior=index?.let{rows.getJSONObject(it)}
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
        val baseline=if(folder!=null)NexusCorpusInventory.latestDeviceBaseline(c,owner,collection)
            ?:throw IllegalStateException("Observe the whole device tree once to establish directory membership") else null
        val current=prior?.optString("inventoryId")?.takeIf{it.isNotBlank()}
        if(current!=null){
            val status=NexusCorpusInventory.status(c,owner,current).getJSONObject("inventory").getString("state")
            require(status !in setOf("PENDING","SCANNING")){"An observation is already running; recover it first"}
        }
        val next=row(source)
        val history=prior?.optJSONArray("history")?:JSONArray()
        if(prior!=null)history.put(JSONObject().put("inventoryId",current?:JSONObject.NULL).put("key",prior.getString("key")).put("error",prior.optString("error")))
        next.put("history",history)
        if(baseline!=null)next.put("deviceRefresh",JSONObject().put("baseline",baseline).put("target",folder))
        if(index==null)rows.put(next)else rows.put(index,next)
        save(c,run)
        startMissing(c,collection)
        val result=load(c)!!.getJSONArray("sources")
        val actual=(0 until result.length()).map{result.getJSONObject(it)}.first{it.getString("collectionId")==collection}
        require(actual.has("inventoryId")){actual.optString("error","Device observation unavailable")}
    }
    private fun row(source:NexusCorpusConsent.Scope)=JSONObject().put("collectionId",source.id)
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
    /** Reuse the exact durable provider observation for the first native
     * preparation. A historical expired or changed inventory never becomes
     * a silently refreshed native population. */
    @Synchronized fun preparedObservation(c:Context,collection:String):Pair<String,List<String>>?{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val rows=load(c)?.getJSONArray("sources")
        val row=rows?.let{a->(0 until a.length()).map{a.getJSONObject(it)}.firstOrNull{it.getString("collectionId")==collection}}
        val retained=if(row==null)NexusCorpusInventory.latestRetainedObservation(c,owner,collection)?:return null else null
        val id=row?.optString("inventoryId")?.takeIf{it.isNotBlank()}?:retained?.id
            ?:throw IllegalStateException("Complete the retained source inventory first")
        val key=row?.getString("key")?:retained!!.key
        val report=NexusCorpusInventory.report(c,owner,id)
        require(report.getJSONObject("inventory").getString("state")=="READY"){"Complete or recover source enumeration first"}
        val dimensions=report.getJSONObject("dimensions").getJSONObject("mime")
        val types=dimensions.keys().asSequence().filter{it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+"))}
            .map{it.substringBefore('/')+"/*"}.distinct().sorted().toList()
        return key to types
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
        if(run.optBoolean("maintainRetainedCatalogues"))runCatching{NexusLibraryInventoryJob.schedule(c)}
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val rows=run.getJSONArray("sources")
        return (0 until rows.length()).map{index->
            val row=NexusCorpusProtocol.copy(rows.getJSONObject(index))
            if(row.has("inventoryId"))try{
                row.put("report",NexusCorpusInventory.report(c,owner,row.getString("inventoryId")));row.remove("error")
            }catch(e:Exception){row.put("error",if(e is NexusCorpusProtocol.Denied)e.safeReason else "Inventory unavailable")}
            row
        }
    }
}
