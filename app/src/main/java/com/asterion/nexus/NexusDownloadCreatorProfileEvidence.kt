package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveProviderUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.net.URI

/** A public index can identify a creator whose publications use another
 * script or display name. Require independent typed evidence on BOTH the
 * selected creator profile and its actual publication detail. A named page,
 * same-host directory, nearby cards, tags or a quoted/recommended work are
 * not proof that the creator made or appears in that work. */
internal object NexusDownloadCreatorProfileEvidence {
    private val people=setOf("Person","Organization","MusicGroup")
    private val fields=listOf("creator","author","byArtist","artist","actor","performer")
    private fun objects(value:Any?):List<JSONObject> = when(value){
        is JSONObject->listOf(value)
        is JSONArray->(0 until value.length()).mapNotNull{value.optJSONObject(it)}
        else->emptyList()
    }
    private fun strings(value:Any?):List<String> = when(value){
        is String->listOf(value.trim()).filter(String::isNotBlank)
        is JSONArray->(0 until value.length()).mapNotNull{value.opt(it) as? String}.map(String::trim).filter(String::isNotBlank)
        else->emptyList()
    }
    private fun types(row:JSONObject)=strings(row.opt("@type")).map{it.substringAfterLast('/').substringAfterLast('#')}.toSet()
    private fun names(row:JSONObject)=(strings(row.opt("name"))+strings(row.opt("alternateName")))
        .filter{it.length>0&&AdaptiveProviderUrl.parse(it)==null&&!it.startsWith("mailto:",true)}.distinct()
    /** Preserve identity fragment exactly. The public media URL parser
     * deliberately strips fragments; that is correct for requests, but wrong
     * when two distinct JSON-LD Person nodes share one document. */
    private fun identity(base:String,raw:String):String?=runCatching{
        val value=URI(base).resolve(raw).normalize()
        val plain=AdaptiveProviderUrl.parse(value.toASCIIString())?:return@runCatching null
        if(!AdaptiveProviderUrl.samePublisher(base,plain.toString())||value.rawUserInfo!=null)return@runCatching null
        val path=plain.encodedPath.removeSuffix("/").ifBlank{"/"}
        val query=plain.encodedQuery?.let{"?$it"}.orEmpty()
        val fragment=value.rawFragment?.takeIf{it.isNotBlank()}?.let{"#$it"}.orEmpty()
        "https://"+plain.host.removePrefix("www.")+path+query+fragment
    }.getOrNull()
    private fun ids(base:String,row:JSONObject)=fixedIds(base,strings(row.opt("@id"))+strings(row.opt("url")))
    private fun fixedIds(base:String,raw:List<String>)=raw.mapNotNull{identity(base,it)}.distinct()
    private fun entity(base:String,row:JSONObject,graph:List<JSONObject>):JSONObject?{
        val refs=ids(base,row)
        val matching=graph.filter{candidate->types(candidate).any{it in people}&&ids(base,candidate).any{it in refs}}
        if(matching.isEmpty())return row.takeIf{types(it).any{type->type in people}||refs.isNotEmpty()}
        // Graph identity references must not silently collapse contradictory
        // typed people or organisations just because a page included duplicates.
        val variants=(matching+row).map{candidate->ids(base,candidate).toSet() to names(candidate).toSet()}
        val urlSets=(matching+row).map{candidate->fixedIds(base,strings(candidate.opt("url"))).toSet()}.filter{it.isNotEmpty()}
        if(urlSets.size>1&&urlSets.reduce{a,b->a.intersect(b)}.isEmpty())return null
        val nonempty=variants.map{it.second}.filter(Set<String>::isNotEmpty)
        if(nonempty.size>1&&nonempty.reduce{a,b->a.intersect(b)}.isEmpty())return null
        val out=JSONObject(row.toString())
        val refsAll=variants.flatMap{it.first}.distinct()
        val namesAll=variants.flatMap{it.second}.distinct()
        if(refsAll.isNotEmpty())out.put("url",JSONArray(refsAll))
        if(namesAll.isNotEmpty())out.put("name",JSONArray(namesAll))
        return out
    }
    /** A uniquely observed, exact selected ProfilePage identifies its main
     * Person. A selected Blog identifies its explicitly typed own author
     * only if that person's profile actually corresponds to the selected
     * landing. General collection/search pages cannot create this witness. */
    fun observe(doc:Document,root:String,graph:List<JSONObject>):JSONObject?{
        if(!AdaptiveProviderUrl.sameSelection(root,doc.location()))return null
        val base=doc.location()
        val selected=graph.filter{row->
            types(row).any{it in setOf("ProfilePage","Blog")}&&
                (strings(row.opt("url"))+strings(row.opt("@id"))).any{raw->
                    AdaptiveProviderUrl.resolve(base,raw)?.let{AdaptiveProviderUrl.sameSelection(root,it)}==true
                }
        }
        val candidates=selected.flatMap{page->
            val isProfile="ProfilePage" in types(page)
            val field=if(isProfile)"mainEntity" else "author"
            objects(page.opt(field)).mapNotNull{raw->entity(base,raw,graph)?.let{isProfile to it}}
        }
        if(candidates.isEmpty())return null
        val rootId=identity(base,root)?:return null
        val valid=candidates.filter{(isProfile,candidate)->
            // An exact ProfilePage main entity must identify this profile,
            // not a different member card. A Blog may explicitly identify
            // its own one author on a distinct same-publisher profile.
            val refs=ids(base,candidate)
            if(isProfile)refs.any{it.substringBefore('#')==rootId.substringBefore('#')} else refs.isNotEmpty()
        }.map{it.second}
        if(valid.isEmpty()||valid.size!=candidates.size)return null
        val identities=valid.map{ids(base,it).toSet()}
        if(identities.reduce{a,b->a.intersect(b)}.isEmpty())return null
        val observedNames=valid.map(::names).filter{it.isNotEmpty()}
        if(observedNames.isEmpty()||observedNames.map{it.toSet()}.reduce{a,b->a.intersect(b)}.isEmpty())return null
        val aliases=observedNames.flatten().distinct().toMutableList()
        // The actual profile path may expose a Latin handle alongside a
        // different-script display name. Never use an arbitrary media path.
        NexusDownloadSearchRelevance.selectedProfileHandle(root)?.let(aliases::add)
        return JSONObject().put("schema","nexus.publisher-creator-profile/1").put("profile",root)
            .put("identities",JSONArray(identities.flatten().distinct()))
            .put("names",JSONArray(aliases.distinct()))
    }
    /** Capture only the independent selected work's typed creator/person
     * fields, not profile-page cards, unrelated graph nodes, or JSON keys. */
    fun credits(doc:Document,selected:List<JSONObject>,graph:List<JSONObject>):JSONArray{
        val base=doc.location()
        val out=JSONArray()
        for(row in selected)for(field in fields){
            for(raw in objects(row.opt(field))){
                val person=entity(base,raw,graph)?:continue
                val refs=ids(base,person)
                if(refs.isEmpty())continue
                out.put(JSONObject().put("role",field).put("identities",JSONArray(refs)).put("names",JSONArray(names(person))))
            }
        }
        return out
    }
    /** Transfer only actual profile names onto a work that carries an exact
     * independently observed credit identity. Conflicting identity groups or
     * another same-name person do not acquire the searched creator alias. */
    fun attach(query:String,profile:JSONObject?,metadata:JSONObject):Boolean{
        if(profile?.optString("schema")!="nexus.publisher-creator-profile/1")return false
        val names=strings(profile.optJSONArray("names"))
        if(NexusDownloadSearchRelevance.correspondence(query,names)<=0)return false
        val exact=strings(profile.optJSONArray("identities")).toSet()
        if(exact.isEmpty())return false
        val matching=objects(metadata.opt("publisherCreatorEvidence")).filter{credit->
            strings(credit.optJSONArray("identities")).any{it in exact}
        }
        if(matching.isEmpty())return false
        // The independent detail may use a new name (e.g. transliteration),
        // but only the profile's observed aliases are attached to this proof.
        val alias=metadata.optJSONArray("searchIdentityAliases")?:JSONArray()
        if((0 until alias.length()).none{strings(alias.optJSONArray(it)).toSet()==names.toSet()})alias.put(JSONArray(names))
        metadata.put("searchIdentityAliases",alias)
        metadata.put("publisherCreatorProfileProof",JSONObject(profile.toString())
            .put("matchedCredits",JSONArray(matching)).put("work",metadata.optString("workUrl")))
        return true
    }
}
