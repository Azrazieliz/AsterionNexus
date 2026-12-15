package com.asterion.nexus

import org.json.JSONObject

/** Registered originals do not carry the source's last modified date.
 * Offer only orders for which the registry has an actual sort key. */
internal data class NexusRegisteredView(
    val order:String="Relevance",val filter:NexusFolderMetadataFilter=NexusFolderMetadataFilter()
){
    init{require(order in orders)}
    val active get()=filter.active||order!="Relevance"
    fun encode():String=JSONObject().put("order",order).put("name",filter.name)
        .apply{filter.minimum?.let{put("min",it)};filter.maximum?.let{put("max",it)}}.toString()

    companion object{
        val orders=listOf("Relevance","Name A–Z","Name Z–A","Largest first","Smallest first")
        val categories=listOf("All","Images","Books","Videos","Audio","Assets","Asterion","Other")
        fun decode(raw:String?):NexusRegisteredView{
            if(raw.isNullOrEmpty())return NexusRegisteredView()
            return try{
                val value=JSONObject(raw)
                fun size(key:String)=if(value.has(key))value.get(key).toString().toLong()else null
                val name=value.getString("name")
                require(NexusNavigationFrame.validQuery(name))
                NexusRegisteredView(value.getString("order"),NexusFolderMetadataFilter(
                    name,size("min"),size("max")))
            }catch(_:Exception){NexusRegisteredView()}
        }
    }
}
