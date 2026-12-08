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
            if(row.has("inventoryId"))continue
            try{
                val actual=NexusCorpusInventory.begin(c,owner,JSONObject().put("collectionId",row.getString("collectionId"))
                    .put("purpose","library_read").put("inventoryKey",row.getString("key"))).getJSONObject("inventory")
                row.put("inventoryId",actual.getString("inventoryId"));row.remove("error")
            }catch(e:Exception){row.put("error",if(e is NexusCorpusProtocol.Denied)e.safeReason else "Source inventory unavailable")}
            save(c,run)
        }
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
