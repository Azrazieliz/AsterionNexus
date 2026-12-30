package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import org.json.JSONArray

/** Enumerate signed, canonical Character heads in bounded persisted visits.
 * A query is a discovery hint, not a K01 association on a publisher result. */
internal object NexusAssetKnowledgeDiscovery {
    const val ACTION="asset-knowledge-discovery"
    private const val PREFIX="asset-k01:"
    fun advance(c:Context,stop:()->Boolean):Boolean {
        val state=c.getSharedPreferences("download-k01-asset-frontier",Context.MODE_PRIVATE)
        val filter=NexusResultIndex.Filter(profile="K01",knowledgeOnly=true)
        val cursor=state.getString("cursor",null)?.let{NexusResultIndex.Cursor.decode(filter.scope(),it)}
        val page=NexusResultIndex.page(c,filter,cursor,16,readOnlyResults=true)
        if(page.incomplete)return false
        var progressed=false
        val signal=CancellationSignal()
        NexusDownloadV11Store(c).use{db->
            for(item in page.items){
                if(stop()){signal.cancel();return progressed}
                val row=NexusKnowledgeFiles.current(c,item.ref.id)?:continue
                if(row.optString("sha256")!=item.ref.sha||row.optString("profile")!="K01"||
                    row.optBoolean("provisionalUnresolvedCharacter")||row.optBoolean("authoredOriginalDesign"))continue
                val id=PREFIX+row.optString("namespace")
                val existing=db.objectiveById(id)
                if(existing!=null&&!existing.enabled)continue // explicit owner pause remains authoritative
                val character=row.optString("canonicalIdentity").ifBlank{row.optString("directReferenceIdentity")}
                val series=row.optString("seriesCode").ifBlank{row.optJSONObject("publicRosterProof")?.optString("series").orEmpty()}
                if(character.isBlank()||series.isBlank())continue
                val pin=NexusKnowledgeFiles.binding(row)
                if(existing!=null&&JSONObject(existing.metadata).optString("knowledgeRevision")==pin.revision)continue
                val match=try{NexusK07Transfer.characterLookup(c,character,series,signal,exactIds=true).singleOrNull()}
                    catch(_:Exception){if(stop())return progressed;continue}?:continue
                val subject=match.getJSONObject("character")
                val seriesRow=match.getJSONObject("series")
                val association=NexusKnowledgeQuestions.characterLink(subject)?:continue
                if(association.namespace!=pin.namespace||association.revision!=pin.revision||association.manifest!=row.optString("manifestChunk"))continue
                val inspected=try{NexusKnowledgeFiles.resolveAssociatedCharacter(c,association,signal)}
                    catch(_:Exception){if(stop())return progressed;continue}
                if(inspected==null)continue
                val name=subject.optString("canonicalName").ifBlank{subject.optString("name")}
                val seriesName=seriesRow.optString("canonicalName").ifBlank{seriesRow.optString("name")}
                if(name.isBlank()||seriesName.isBlank())continue
                val aliases=subject.optJSONArray("aliases")?.let{a->(0 until a.length()).mapNotNull{j->
                    when(val v=a.opt(j)){is String->v;is JSONObject->v.optString("name").takeIf(String::isNotBlank);else->null}
                }}.orEmpty().filter{it.isNotBlank()}.distinct()
                val meta=JSONObject().put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision)
                    .put("knowledgeSha",pin.sha).put("characterId",character).put("seriesId",series)
                    .put("characterName",name).put("seriesName",seriesName).put("characterAliases",JSONArray(aliases))
                db.putObjective(NexusDownloadV11Store.Objective(id,"3D Assets","$name $seriesName 3D model",
                    aliases.map{"$it $seriesName 3D model"},"past+future",ACTION,meta.toString()))
                progressed=true
            }
        }
        // Each traversal reaches the full current inventory. A later
        // traversal revisits changed heads, without rewriting equal goals.
        state.edit().putString("cursor",page.next?.encode(filter.scope())).apply()
        return progressed||page.next!=null
    }
    fun current(c:Context,o:NexusDownloadV11Store.Objective):Boolean{
        val meta=JSONObject(o.metadata)
        val current=NexusKnowledgeFiles.current(c,meta.optString("knowledgeNamespace"))?:return false
        return current.optString("profile")=="K01"&&current.optString("revision")==meta.optString("knowledgeRevision")&&
            current.optString("sha256")==meta.optString("knowledgeSha")
    }
    fun matches(w:NexusDownloadV11Contract.Work,o:NexusDownloadV11Store.Objective):Boolean{
        val proof=JSONObject(o.metadata)
        val observed=JSONObject(w.metadata)
        val name=proof.optString("characterName")
        val series=proof.optString("seriesName")
        fun phrase(value:String,text:String)=value.isNotBlank()&&Regex("(?<![\\p{L}\\p{N}])"+Regex.escape(value)+"(?![\\p{L}\\p{N}])",RegexOption.IGNORE_CASE).containsMatchIn(text)
        val names=listOf(name)+proof.optJSONArray("characterAliases")?.let{a->(0 until a.length()).map{a.optString(it)}}.orEmpty()
        val facts=listOf(w.title,observed.optString("character"),observed.optString("series"),observed.optString("description")).joinToString(" ")
        return names.any{phrase(it,facts)}&&phrase(series,facts)
    }
}
