package com.asterion.nexus

import org.json.JSONObject

/** An inherited discovery watch is not an acquisition objective. */
internal object NexusDownloadV11WatchPolicy {
    const val ACTION="discover"
    private const val PREFIX="retained-watch:"
    fun resultKey(id:String)=PREFIX+id
    fun isResultKey(query:String)=query.startsWith(PREFIX)
    enum class Repair { NONE, DISCOVERY, HELD_DISCOVERY }
    fun repair(action:String,scope:String,aliases:List<String>,metadata:String,provenance:String):Repair {
        if(action!="maintain")return Repair.NONE
        val original=runCatching{JSONObject(provenance)}.getOrNull()?:return Repair.HELD_DISCOVERY
        if(!original.has("legacyMode")||!original.has("externalOnly"))return Repair.HELD_DISCOVERY
        val current=runCatching{JSONObject(metadata)}.getOrNull()?:return Repair.HELD_DISCOVERY
        // Previously shipped Maintain dialog always writes the exceptions
        // roster, even when empty. A pause/resume alone writes no such field.
        if(current.optJSONArray("exceptions")!=null&&current.optInt("legacyMode",-1)==original.optInt("legacyMode",-2)&&
            current.optBoolean("externalOnly") == original.optBoolean("externalOnly"))return Repair.NONE
        return if(scope=="past+future"&&aliases.isEmpty()&&metadata==provenance)Repair.DISCOVERY else Repair.HELD_DISCOVERY
    }
}

/** Monitoring is evidence of relevance, never independent download authority.
 * Keep exact previously selected-title continuation and verified related-title
 * maintenance separate from subject discovery. */
internal object NexusDownloadV11SubjectPolicy {
    const val MONITOR="monitor"
    private fun metadata(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun normalized(s:String)=java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC)
        .trim().replace(Regex("\\s+")," ").lowercase(java.util.Locale.ROOT)
    fun legacySelectedBook(o:NexusDownloadV11Store.Objective):Boolean {
        if(o.module!="Books"||o.action!="maintain")return false
        val m=metadata(o.metadata)
        return m.optString("legacyIntent")=="maintained-series"&&m.optBoolean("legacyAccountVerified")&&
            m.optBoolean("legacyDestinationVerified")&&m.optString("exactWorkUrl").isNotBlank()
    }
    fun currentLegacyBook(c:android.content.Context,o:NexusDownloadV11Store.Objective):Boolean {
        if(!legacySelectedBook(o))return false
        val m=metadata(o.metadata)
        val scope=m.optString("uploadScope");val category=m.optString("legacyCategory")
        val destination=m.optString("legacyDestination")
        return scope.isNotBlank()&&destination.isNotBlank()&&category.isNotBlank()&&
            com.azrael.pixivdumpsync.NduSettings.configured(c)&&
            scope==com.azrael.pixivdumpsync.NduSettings.currentAccountScope(c)&&
            NexusPublicationFolders.configuredForJob(c,scope,category)==destination
    }
    fun exactLegacyBook(o:NexusDownloadV11Store.Objective,identity:String,raw:String):Boolean{
        if(!legacySelectedBook(o))return false
        val objective=metadata(o.metadata);val work=metadata(raw)
        val url=objective.optString("exactWorkUrl")
        return (NexusControlDownloadAuthority.sameExact(identity,url)||
            NexusControlDownloadAuthority.sameExact(work.optString("workUrl"),url))
    }
    fun linkedLegacyBook(c:android.content.Context,o:NexusDownloadV11Store.Objective,identity:String,raw:String):Boolean{
        val objective=metadata(o.metadata);val work=metadata(raw)
        return currentLegacyBook(c,o)&&exactLegacyBook(o,identity,raw)&&
            work.optString("legacyExactObjective")==o.id&&
            listOf("uploadScope","legacyDestination","legacyCategory","legacyRequest").all{work.optString(it)==objective.optString(it)}
    }
    fun maintainsSelectedBook(o:NexusDownloadV11Store.Objective):Boolean {
        if(o.module!="Books"||o.action!="maintain")return false
        val m=metadata(o.metadata)
        return (o.id.startsWith("related:")&&m.optString("relatedOrigin").isNotBlank()&&m.optString("relatedAddress").isNotBlank())||
            legacySelectedBook(o)
    }
    fun normalizedObjective(o:NexusDownloadV11Store.Objective):NexusDownloadV11Store.Objective =
        if(o.action=="maintain"&&o.module!="Games"&&!maintainsSelectedBook(o))
            o.copy(action=MONITOR,metadata=metadata(o.metadata).put("previousObjectiveAction","maintain").toString())
        else o
    /** A selected artist's numeric provider identity and reciprocally
     * verified profile links, never a display name, can resolve a namesake. */
    fun artistBindings(platform:String,artistId:String,links:org.json.JSONArray?):org.json.JSONArray{
        require(platform in setOf("Pixiv","X")&&artistId.matches(Regex("[1-9][0-9]*")))
        val result=org.json.JSONArray().put(JSONObject().put("site",platform).put("id",artistId))
        if(links!=null)for(i in 0 until links.length()){
            val link=links.optJSONObject(i)?:continue
            val id=link.optString("artistId")
            val host=runCatching{java.net.URI(link.optString("url")).host?.lowercase()}.getOrNull()
            val site=when(host){"pixiv.net","www.pixiv.net"->"Pixiv";"x.com","www.x.com","twitter.com","www.twitter.com"->"X";else->null}
            if(site!=null&&id.matches(Regex("[1-9][0-9]*"))&&link.optString("evidence").contains("Reciprocal"))
                result.put(JSONObject().put("site",site).put("id",id))
        }
        return result
    }
    private fun boundArtist(o:NexusDownloadV11Store.Objective,raw:String):Boolean?{
        val bindings=metadata(o.metadata).optJSONArray("verifiedSubjectBindings")?:return null
        val facts=metadata(raw)
        val actualId=facts.optString("artistId")
        val platform=facts.optString("site")
        return (0 until bindings.length()).any{i->
            val row=bindings.optJSONObject(i)
            row!=null&&(if(row.optString("kind")=="publisher-person")
                NexusDownloadPeopleIdentity.matchesPublisher(o.module,raw,row.optString("id"))
                else row.optString("site")==platform&&row.optString("id")==actualId&&actualId.isNotBlank())
        }
    }
    /** An unbound name is enough for discovery and source research; it is
     * not independently enough to identify a person or strengthen an
     * acquisition forecast. Exact selected provider identities are safe;
     * other typed subject terms may inform their own matching work. */
    fun relevance(o:NexusDownloadV11Store.Objective,title:String,raw:String):Boolean{
        val type=metadata(o.metadata).optString("subjectKind",if(o.module=="Books")"title" else "person")
        if(type=="person")return boundArtist(o,raw)==true
        return matches(o,title,raw)
    }
    fun matches(o:NexusDownloadV11Store.Objective,title:String,raw:String):Boolean{
        boundArtist(o,raw)?.let{return it}
        val names=(listOf(o.subject)+o.aliases).map(::normalized).filter(String::isNotBlank).toSet()
        val facets=NexusDownloadV11Preference.facets(raw)
        val type=metadata(o.metadata).optString("subjectKind",if(o.module=="Books")"title" else "person")
        val facts=when{
            maintainsSelectedBook(o)||type=="title"->listOf(title)+facets.filter{it.key in setOf("title","series","franchise")}.map{it.value}
            type=="character"->facets.filter{it.key=="character"}.map{it.value}
            type=="series"->facets.filter{it.key in setOf("series","franchise")}.map{it.value}
            else->facets.filter{it.key in setOf("artist","creator","author","performer")}.map{it.value}
        }
        return facts.any{normalized(it) in names}
    }
}
