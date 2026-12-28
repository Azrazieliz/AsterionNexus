package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicBoolean

/** Actual subjective Nexus ratings only. Automatic acquisition, owned
 * population, suggested scores and external likes/bookmarks are never labels.
 * Each rated exact digest contributes at most once to a module/feature, even
 * when several aliases or package memberships refer to the same original. */
internal object NexusDownloadV11Preference {
    data class Topics(val prefer:List<String>,val avoid:List<String>)
    private val updating=AtomicBoolean(false)
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-v11-explicit-media-preferences",Context.MODE_PRIVATE)
    private fun clean(raw:String)=Normalizer.normalize(raw,Normalizer.Form.NFKC).trim().takeIf{
        it.isNotBlank()&&!it.contains("://")&&!it.contains("magnet:",true)&&it.none(Char::isISOControl)
    }
    private fun features(raw:String):List<String>{
        val data=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
        val keys=listOf("tags","genres","genre","creator","creators","artist","artists","author","authors","series","character","theme","studio","performer","franchise")
        return keys.flatMap{key->when(val value=data.opt(key)){
            is String->listOf(value)
            is JSONArray->List(value.length()){value.optString(it)}
            else->emptyList()
        }}.mapNotNull(::clean).distinctBy{it.lowercase()}
    }
    fun current(c:Context,module:String):Topics{
        fun read(key:String)=runCatching{val a=JSONArray(prefs(c).getString("$module:$key","[]"));List(a.length()){a.getString(it)}}.getOrDefault(emptyList())
        return Topics(read("prefer"),read("avoid"))
    }
    private data class Statistic(var name:String,var sum:Long=0L,var count:Long=0L)
    fun refresh(c:Context){
        if(!updating.compareAndSet(false,true))return
        try{
            val registry=NexusRegistry(c)
            val ratings=registry.retainedResultIndex().use{helper->helper.readableDatabase.rawQuery(
                "SELECT sha256,score FROM file_ratings WHERE score BETWEEN 0 AND 100 ORDER BY sha256",null).use{r->
                buildList{while(r.moveToNext())add(r.getString(0) to r.getInt(1))}
            }}
            val stats=linkedMapOf<String,MutableMap<String,Statistic>>()
            NexusDownloadV11Store(c).use{store->
                for((sha,score) in ratings){
                    if(Thread.currentThread().isInterrupted)return
                    val contexts=store.workContextsForDigest(sha)
                    for((module,rows) in contexts.groupBy{it.module}){
                        val distinct=rows.flatMap{features(it.metadata)}.distinctBy{it.lowercase()}
                        for(feature in distinct){
                            val item=stats.getOrPut(module){linkedMapOf()}.getOrPut(feature.lowercase()){Statistic(feature)}
                            item.sum+=score-50L;item.count++
                        }
                    }
                }
                val editor=prefs(c).edit()
                for(module in store.modules()){
                    val evidence=stats[module]?.values.orEmpty()
                    fun ranked(positive:Boolean)=evidence.filter{if(positive)it.sum>0 else it.sum<0}
                        .sortedByDescending{kotlin.math.abs(it.sum).toDouble()/(it.count+2.0)}.map{it.name}
                    editor.putString("$module:prefer",JSONArray(ranked(true)).toString())
                    editor.putString("$module:avoid",JSONArray(ranked(false)).toString())
                }
                check(editor.commit()){"Explicit preference projection could not be retained"}
            }
        }finally{updating.set(false)}
    }
}
