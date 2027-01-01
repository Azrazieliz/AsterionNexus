package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/** Exact selected directory identity. Display labels are never join keys.
 * The saved route omits preview URLs and reloads them from retained facts. */
internal data class NexusDownloadPerson(
    val module:String,val key:String,val name:String,val handle:String="",
    val sourceId:String?=null,val platform:String?=null,val artistId:String?=null,
    val bindings:JSONArray?=null,val followed:Boolean=false,val avatar:String?=null
){
    val directoryKey get()=key
    val objectiveId get()=NexusCorpusProtocol.digest("v11-person:"+module+":"+key)
    fun encode():String=JSONObject().put("module",module).put("key",key).put("name",name).put("handle",handle)
        .put("source",sourceId).put("platform",platform).put("artist",artistId).put("bindings",bindings).toString()
    companion object{
        fun decode(raw:String?):NexusDownloadPerson?=runCatching{
            val m=JSONObject(raw?:return null)
            fun opt(name:String)=m.optString(name).takeIf{it.isNotBlank()&&it!="null"}
            val module=m.getString("module");val key=m.getString("key")
            require(module in setOf("Artworks","Cosplays","Porn","Audio")&&key.isNotBlank())
            NexusDownloadPerson(module,key,m.getString("name"),m.optString("handle"),opt("source"),opt("platform"),
                opt("artist"),m.optJSONArray("bindings"))
        }.getOrNull()
    }
}

internal object NexusDownloadPeopleIdentity {
    fun fold(raw:String)=Normalizer.normalize(raw,Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)
    private fun valid(raw:String)=raw.trim().takeIf{it.isNotBlank()&&it.none(Char::isISOControl)}
    fun artist(module:String,platform:String,id:String,name:String,handle:String,source:String,
               followed:Boolean=false,avatar:String?=null,links:JSONArray?=null):NexusDownloadPerson?{
        if(module!="Artworks"||platform !in setOf("Pixiv","X")||!id.matches(Regex("[1-9][0-9]*")))return null
        return NexusDownloadPerson(module,"artist:"+platform+":"+id,valid(name)?:valid(handle)?:id,
            valid(handle)?:id,source,platform,id,NexusDownloadV11SubjectPolicy.artistBindings(platform,id,links),followed,avatar)
    }
    fun identities(module:String,source:String,raw:String):List<NexusDownloadPerson>{
        val m=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
        if(module=="Artworks"){
            val platform=m.optString("site")
            val id=m.optString("artistId")
            val display=m.optString("artistName").ifBlank{m.optString("creator").ifBlank{m.optString("artist")}}
            val handle=if(platform=="Pixiv")id else m.optString("artist")
            artist(module,platform,id,display,handle,source)?.let{return listOf(it)}
        }
        if(module !in setOf("Artworks","Cosplays","Porn","Audio"))return emptyList()
        if(module=="Audio"&&m.optString("audioFormat")!="music")return emptyList()
        return NexusAcquiredNaming.directoryPeople(module,m).mapNotNull{person->
            val id=person.identity?:return@mapNotNull null
            val key="person:"+module+":"+id
            val profile=person.sourceIdentity?.takeIf{it.startsWith("https://")||it.startsWith("http://")}
            val handle=profile?.let{runCatching{java.net.URI(it).path.substringAfterLast('/')}.getOrNull()}.orEmpty()
            NexusDownloadPerson(module,key,person.name,valid(handle)?: "",source,
                if(module=="Artworks")"Other"else null,null,
                JSONArray().put(JSONObject().put("kind","publisher-person").put("id",id)))
        }.distinctBy{it.key}
    }
    fun matchesPublisher(module:String,raw:String,id:String):Boolean=
        identities(module,"",raw).any{it.key=="person:"+module+":"+id}
}
