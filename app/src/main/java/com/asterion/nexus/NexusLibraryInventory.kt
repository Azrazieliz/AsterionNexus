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
            val rows=current.getJSONArray("sources")
            val known=(0 until rows.length()).map{rows.getJSONObject(it).getString("collectionId")}.toSet()
            // Recover existing request keys instead of silently abandoning
            // interrupted inventories. New connections get independent rows.
            for(source in sources)if(source.id !in known)rows.put(row(source))
            save(c,current)
        }else{
            save(c,JSONObject().put("sources",JSONArray(sources.map{row(it)})))
        }
        startMissing(c)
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
        if(NexusCorpusInventory.retainedCatalogueCurrent(c,owner,oldId)){
            NexusCorpusInventory.status(c,owner,oldId)
            return
        }
        val history=prior.optJSONArray("history")?:JSONArray()
        history.put(JSONObject().put("inventoryId",oldId).put("key",prior.getString("key")))
        rows.put(index,row(source).put("history",history))
        save(c,run)
        startMissing(c)
    }
    private fun row(source:NexusCorpusConsent.Scope)=JSONObject().put("collectionId",source.id)
        .put("sourceLabel",when(source.kind){"registry-all"->"Registered originals";"terabox"->"TeraBox "+source.id.take(8);else->"Device tree "+source.id.take(8)})
        .put("key",UUID.randomUUID().toString())
    private fun load(c:Context)=prefs(c).getString("run",null)?.let{JSONObject(it)}
    private fun save(c:Context,j:JSONObject){check(prefs(c).edit().putString("run",j.toString()).commit())}
    private fun startMissing(c:Context){
        val run=load(c)?:return
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val rows=run.getJSONArray("sources")
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            if(row.has("inventoryId")){
                // Recover a request retained before JobScheduler accepted it.
                try{NexusCorpusInventory.status(c,owner,row.getString("inventoryId"));row.remove("error")}
                catch(e:Exception){row.put("error",if(e is NexusCorpusProtocol.Denied)e.safeReason else "Source inventory unavailable")}
                save(c,run)
                continue
            }
            try{
                val actual=NexusCorpusInventory.begin(c,owner,JSONObject().put("collectionId",row.getString("collectionId"))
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
        val run=load(c)?:return null
        val rows=run.getJSONArray("sources")
        val row=(0 until rows.length()).map{rows.getJSONObject(it)}.firstOrNull{it.getString("collectionId")==collection}?:return null
        require(row.has("inventoryId")){"Complete the retained source inventory first"}
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val report=NexusCorpusInventory.report(c,owner,row.getString("inventoryId"))
        require(report.getJSONObject("inventory").getString("state")=="READY"){"Complete or recover source enumeration first"}
        val dimensions=report.getJSONObject("dimensions").getJSONObject("mime")
        val types=dimensions.keys().asSequence().filter{it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+"))}
            .map{it.substringBefore('/')+"/*"}.distinct().sorted().toList()
        return row.getString("key") to types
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
