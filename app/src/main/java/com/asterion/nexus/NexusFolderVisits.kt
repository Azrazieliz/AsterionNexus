package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Local navigation history only, never a new library or account index. */
internal data class NexusFolderTarget(val scope:String,val path:String)

/** Search selections keep their provider object. Older Home shortcuts
 * deliberately address only a path and must not acquire upload authority. */
internal data class NexusFolderRequest(val target:NexusFolderTarget,val objectId:Long?){
    fun state():List<String>{
        val id=objectId
        require(id==null||id>0)
        return listOfNotNull(target.scope,target.path,id?.toString())
    }
    companion object{
        /** Reuse the same bounded window as the folder scroll anchors.
         * Only a Back/breadcrumb to a real ancestor in this account may
         * recover a pin. Do not copy it to a Home shortcut or sibling. */
        fun ancestorId(keys:List<String>,scope:String,child:String,parent:String):Long?{
            if(scope.isBlank()||parent=="/"||!child.startsWith("$parent/"))return null
            for(key in keys.asReversed()){
                val parts=runCatching{JSONArray(key)}.getOrNull()?:continue
                if(parts.optString(0)!=parent||parts.optString(1)!=scope)continue
                return parts.optString(2).takeIf{it.startsWith("id:")}?.drop(3)?.toLongOrNull()?.takeIf{it>0}
            }
            return null
        }

        fun restore(saved:List<String>):NexusFolderRequest?{
            if(saved.size !in 2..3)return null
            val target=NexusFolderTarget(saved[0],saved[1])
            if(!NexusFolderVisits.valid(target))return null
            val id=if(saved.size==2)null else (saved[2].toLongOrNull()?.takeIf{it>0L}?:return null)
            return NexusFolderRequest(target,id)
        }
    }
}
internal data class NexusFolderVisit(val target:NexusFolderTarget,val visits:Int,val lastOpened:Long,
                                    val pinned:Boolean=false)

internal object NexusFolderVisits{
    private const val LIMIT=48
    private const val PIN="pin:"
    private fun prefs(context:Context)=context.getSharedPreferences("nexus_home_locations",Context.MODE_PRIVATE)
    fun valid(target:NexusFolderTarget):Boolean=target.scope.isNotBlank()&&target.path.startsWith("/")&&
        target.path.length<=4096&&NexusNavigationFrame.validQuery(target.path)&&
        target.path.split('/').drop(1).all{it.isNotBlank()&&it!="."&&it!=".."&&'\\' !in it&&it.none(Char::isISOControl)}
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
    /** A path shortcut carries no account credentials, file identity, or
     * upload authority. It is independent of the rolling frequency window. */
    fun key(target:NexusFolderTarget)=NexusCorpusProtocol.digest(target.scope+"\u0000"+target.path)
    fun pinned(context:Context,target:NexusFolderTarget)=valid(target)&&prefs(context).contains(PIN+key(target))
    @Synchronized fun pin(context:Context,target:NexusFolderTarget,enabled:Boolean){
        require(valid(target))
        val name=PIN+key(target)
        val edit=prefs(context).edit()
        if(enabled){
            check(com.openlocal.office.core.FgTeraboxClient.scopeActive(context,target.scope))
            edit.putString(name,JSONObject().put("scope",target.scope).put("path",target.path)
                .put("at",System.currentTimeMillis()).toString())
        }else edit.remove(name)
        edit.apply()
    }
    fun shelf(rows:List<NexusFolderVisit>,pins:List<Pair<NexusFolderTarget,Long>>,authorized:Set<String>):List<NexusFolderVisit>{
        val recent=rows.associateBy{it.target}
        val chosen=pins.asSequence().filter{it.first.scope in authorized&&valid(it.first)}
            .sortedByDescending{it.second}.distinctBy{it.first}
            .map{(target,_)->recent[target]?.copy(pinned=true)?:NexusFolderVisit(target,0,0L,true)}
            .toList()
        val selected=chosen.mapTo(hashSetOf()){it.target}
        return chosen+ranked(rows.filterNot{it.target in selected},authorized)
    }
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
    private fun store(context:Context,rows:List<NexusFolderVisit>){
        val array=JSONArray()
        rows.forEach{row->array.put(JSONObject().put("scope",row.target.scope).put("path",row.target.path)
            .put("count",row.visits).put("last",row.lastOpened))}
        prefs(context).edit().putString("locations",array.toString()).apply()
    }
    @Synchronized fun record(context:Context,target:NexusFolderTarget){
        if(valid(target))store(context,increment(read(context),target,System.currentTimeMillis()))
    }
    @Synchronized fun forgetVisits(context:Context,target:NexusFolderTarget){
        store(context,read(context).filterNot{it.target==target})
    }
    fun recent(context:Context,authorized:Set<String>):List<NexusFolderVisit>{
        // All returns a point-in-time map; hashing its pins must not hold
        // the lock used by a foreground folder visit.
        val pins=prefs(context).all.mapNotNull{(name,raw)->
            if(!name.startsWith(PIN)||raw !is String)return@mapNotNull null
            runCatching{
                val value=JSONObject(raw)
                val target=NexusFolderTarget(value.getString("scope"),value.getString("path"))
                require(name==PIN+key(target))
                target to value.getLong("at")
            }.getOrNull()
        }
        return shelf(read(context),pins,authorized)
    }
}
