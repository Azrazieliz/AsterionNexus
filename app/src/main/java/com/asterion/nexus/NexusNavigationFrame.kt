package com.asterion.nexus

import org.json.JSONObject

/** Full navigation snapshot; never includes session secrets or file bytes. */
internal data class NexusNavigationFrame(
    val section:String,val category:String,val query:String,val cloud:Boolean,
    val account:String,val search:Boolean
){
    fun encode():String=JSONObject().put("section",section).put("category",category)
        .put("query",query).put("cloud",cloud).put("account",account).put("search",search).toString()
    companion object{
        fun decode(raw:String):NexusNavigationFrame?=runCatching{
            val row=JSONObject(raw)
            NexusNavigationFrame(row.getString("section"),row.optString("category","All"),
                row.optString("query",""),row.optBoolean("cloud",true),row.optString("account",""),row.optBoolean("search",false))
        }.getOrNull()
    }
}
