package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Ordinary name + series preflight. Existing exact K01 revisions reopen
 * directly. Discovery is not equivalent to constructing full visual,
 * geometric and other Character representations. */
internal object NexusDirectCharacterLookup{
    data class Member(val name:String,val series:String,val reference:String,val saved:JSONObject?,val researchSetup:String?=null,val publicMember:NexusK07Wikidata.Member?=null,val indexed:JSONObject?=null)
    data class Found(val matches:List<Member>,val indexAvailable:Boolean)
    private fun same(a:String,b:String)=NexusK07Wikidata.normalized(a)==NexusK07Wikidata.normalized(b)
    private fun opening(c:Context,s:CancellationSignal):String?{
        val rows=NexusNativeResearchSetups.distinct(NexusNativeResearchSetups.records(c)+NexusNativeAcquisitionJobs.records(c))
        return NexusNativeAcquisitionJobs.characterResearchSetups(c,rows,s).singleOrNull()?.getString("id")
    }
    fun find(c:Context,name:String,series:String,s:CancellationSignal):Found{
        require(name.isNotBlank()&&series.isNotBlank())
        val files=NexusKnowledgeFiles.entries(c,s).filter{it.optString("profile")=="K01"}
        val exact=files.filter{row->
            val aliases=listOf(NexusCharacterReceipt.name(row))+NexusCharacterReceipt.aliases(row)
            aliases.any{same(it,name)}&&listOfNotNull(NexusCharacterReceipt.series(row),NexusCharacterReceipt.seriesTitle(row),row.optString("directReferenceSeries").takeIf{it.isNotBlank()}).any{same(it,series)}
        }
        if(exact.isNotEmpty())return Found(exact.map{Member(NexusCharacterReceipt.name(it),NexusCharacterReceipt.seriesTitle(it)?:series,
            it.getString("namespace"),it)},true)
        val index=try{NexusK07Transfer.characterLookup(c,name,series,s)}
            catch(stop:android.os.OperationCanceledException){throw stop}
            catch(_:Exception){s.throwIfCanceled();null}
        if(!index.isNullOrEmpty()){
            val matches=index.map{row->
                val character=row.getJSONObject("character");val work=row.getJSONObject("series")
                val id=character.getString("canonicalId");val source=character.optJSONObject("character")
                val saved=files.singleOrNull{entry->source!=null&&entry.getString("namespace")==source.optString("namespace")&&
                    entry.getString("revision")==source.optString("revision")&&entry.getString("manifestChunk")==source.optString("manifestChunk")}
                Member(character.optString("name",name),work.optString("name",series),id,saved,indexed=row)
            }
            val setup=if(matches.any{it.saved==null})opening(c,s)else null
            return Found(matches.map{if(it.saved==null)it.copy(researchSetup=setup)else it},true)
        }
        val locale=java.util.Locale.getDefault().language
        val work=NexusK07Wikidata.work(c,setOf(series),locale,null,s)
        val found=NexusK07Wikidata.findCharacter(c,work,name,locale,s)
        val setup=if(found.isNotEmpty())opening(c,s)else null
        return Found(found.map{Member(it.name,work.name,it.id,null,setup,publicMember=it)},index!=null)
    }
}
