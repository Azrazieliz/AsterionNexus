package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Local navigation history only, never a new library or account index. */
internal data class NexusFolderTarget(val scope:String,val path:String)
internal data class NexusFolderVisit(val target:NexusFolderTarget,val visits:Int,val lastOpened:Long)

internal object NexusFolderVisits{
    private const val LIMIT=48
    private fun prefs(context:Context)=context.getSharedPreferences("nexus_home_locations",Context.MODE_PRIVATE)
    fun valid(target:NexusFolderTarget):Boolean=target.scope.isNotBlank()&&target.path.startsWith("/")&&
        target.path.length<=4096&&target.path.split('/').drop(1).all{it.isNotBlank()&&it!="."&&it!=".."&&'\\' !in it&&it.none(Char::isISOControl)}
    fun increment(rows:List<NexusFolderVisit>,target:NexusFolderTarget,now:Long):List<NexusFolderVisit>{
        if(!valid(target)||target.path=="/")return rows
        val old=rows.firstOrNull{it.target==target}
        return (rows.filterNot{it.target==target}+NexusFolderVisit(target,
            ((old?.visits?:0).toLong()+1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),now))
            .sortedByDescending{it.lastOpened}.take(LIMIT)
    }
    fun ranked(rows:List<NexusFolderVisit>,authorized:Set<String>,limit:Int=6):List<NexusFolderVisit> =
        rows.filter{it.target.scope in authorized&&valid(it.target)&&it.target.path!="/"}
            .sortedWith(compareByDescending<NexusFolderVisit>{it.visits}.thenByDescending{it.lastOpened})
            .distinctBy{it.target}.take(limit.coerceIn(0,LIMIT))
    /** Preserve every real location. Distinguish identical leaf names with
     * their nearest differing ancestor and, when necessary, account label. */
    fun hint(target:NexusFolderTarget,locations:List<NexusFolderVisit>,accounts:Map<String,String>):String{
        val leaf=target.path.substringAfterLast('/')
        val peers=locations.map{it.target}.filter{it!=target&&it.path.substringAfterLast('/')==leaf}
        // A unique leaf needs no repetition of its parent's shelf tile.
        if(peers.isEmpty())return ""
        val account=if(peers.any{it.scope!=target.scope})accounts[target.scope] else null
        fun parents(entry:NexusFolderTarget)=entry.path.split('/').dropLast(1).asReversed()
            .filter{it.isNotBlank()&&it!=leaf}
        val local=peers.filter{it.scope==target.scope}.map(::parents)
        val names=parents(target)
        val hint=names.indices.firstOrNull{index->local.none{it.getOrNull(index)==names[index]}}
            ?.let{names[it]}
            // Two crossed pairs can share every ancestor in isolation.
            // Retain the shortest distinguishing branch rather than making
            // two different folders look like identical cards.
            ?: (1..names.size).firstOrNull{depth->
                local.none{it.take(depth)==names.take(depth)}
            }?.let{depth->names.take(depth).asReversed().joinToString(" / ")}
            ?:names.firstOrNull()
        return listOfNotNull(account,hint).distinct().joinToString(" · ")
    }
    private fun read(context:Context):List<NexusFolderVisit> = runCatching{
        val array=JSONArray(prefs(context).getString("locations","[]")?:"[]")
        (0 until minOf(array.length(),LIMIT)).mapNotNull{index->
            val row=array.optJSONObject(index)?:return@mapNotNull null
            val target=NexusFolderTarget(row.optString("scope"),row.optString("path"))
            if(!valid(target))null else NexusFolderVisit(target,row.optInt("count").coerceAtLeast(1),row.optLong("last"))
        }
    }.getOrDefault(emptyList())
    @Synchronized fun record(context:Context,target:NexusFolderTarget){
        if(!valid(target))return
        val rows=increment(read(context),target,System.currentTimeMillis())
        val array=JSONArray()
        rows.forEach{row->array.put(JSONObject().put("scope",row.target.scope).put("path",row.target.path)
            .put("count",row.visits).put("last",row.lastOpened))}
        prefs(context).edit().putString("locations",array.toString()).apply()
    }
    @Synchronized fun recent(context:Context,authorized:Set<String>):List<NexusFolderVisit> = ranked(read(context),authorized)
}
