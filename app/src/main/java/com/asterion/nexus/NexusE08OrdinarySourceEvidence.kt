package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Cache only derived exact signed alias results. The actual corpus and
 * historical publisher receipts remain authoritative. A revision change
 * automatically changes the lookup key. */
internal object NexusE08SourceAliasCache {
    private val cache=object:LinkedHashMap<String,String>(256,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,String>?):Boolean=size>8192
    }
    @Synchronized fun get(revision:String,label:String):JSONObject?=cache[revision+"\u0000"+label]?.let(::JSONObject)
    @Synchronized fun put(revision:String,label:String,value:JSONObject){cache[revision+"\u0000"+label]=value.toString()}
}

/** Positive-unlabelled source witness, never an owner verdict. A publisher
 * tag describes a publication and may be weak at individual-original level,
 * particularly a multipart illustration. No inferred labels, rating,
 * predicted tags, search query, title tokens or source-wide preferences
 * enter this authority. */
internal object NexusE08OrdinarySourceEvidence {
    private val p=NexusCorpusProtocol
    internal fun isVisualOriginal(mime:String):Boolean{
        val value=mime.substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
        return value.startsWith("image/")&&value.length>6||value.startsWith("video/")&&value.length>6
    }
    private fun strings(a:JSONArray?):List<String> = if(a==null)emptyList()else
        (0 until a.length()).mapNotNull{(a.opt(it) as? String)?.trim()?.takeIf{v->v.isNotBlank()&&v.none(Char::isISOControl)}}
    internal fun aliasGroups(facts:JSONObject):List<List<String>>{
        val explicit=facts.optJSONObject("publisherTagEvidence")
        val result=mutableListOf<List<String>>()
        if(explicit!=null&&explicit.optString("kind") in setOf("pixiv-publication","x-publication","structured-selected-work")){
            val groups=explicit.optJSONArray("aliases")?:JSONArray()
            for(i in 0 until groups.length())strings(groups.optJSONArray(i)).distinct().takeIf{it.isNotEmpty()}?.let(result::add)
        }else if(facts.optString("site") in setOf("Pixiv","X")){
            // Historical platform adapters retained the exact actual
            // provider tag list, sometimes with a translated duplicate.
            strings(facts.optJSONArray("tags")).distinct().forEach{result+=listOf(it)}
        }
        val typed=facts.optJSONObject("publisherNaming")
        if(typed!=null)for(field in listOf("character","series")){
            typed.optString(field).trim().takeIf{it.isNotBlank()&&it.none(Char::isISOControl)}?.let{result+=listOf(it)}
        }
        return result.distinct()
    }
    /** An alias group contributes at most one uniquely supported signed
     * term. A differing translation is uncertainty, not a second vote. */
    internal fun resolveGroups(groups:List<List<String>>,resolved:JSONObject):List<JSONObject> =
        groups.mapNotNull{group->
            val candidates=group.mapNotNull{resolved.optJSONObject(it)}.distinctBy{it.optString("family")+":"+it.optString("id")}
            candidates.singleOrNull()
        }.distinctBy{it.optString("family")+":"+it.optString("id")}

    /** The publisher partition is available from the exact acquisition
     * receipt even before K07 can resolve any terms. The raw pixel trainer
     * must reserve the same artist/source cohort before updating weights,
     * rather than letting held semantics use a raw encoder already taught
     * on every held original by construction. */
    private fun artistGroup(publication:NexusDownloadV11Store.OrdinaryPublication):String?{
        val facts=publication.facts
        val typed=facts.optJSONObject("publisherNaming")?.optJSONArray("creatorIdentities")
        val creator=(0 until (typed?.length()?:0)).mapNotNull{typed?.optJSONObject(it)?.optString("identity")
            ?.takeIf(String::isNotBlank)}.distinct().singleOrNull()
        // A provider's actual stable account ID is the primary observed
        // identity unless the publication supplies a typed cross-source ID.
        return creator?.let{p.digest("publisher-creator:"+it)}?:facts.optString("artistId").takeIf{it.isNotBlank()}?.let{
            p.digest("publisher-artist:"+facts.optString("site")+":"+it)
        }?:NexusDownloadPeopleIdentity.identities(facts.optString("e08ReceivingModule","Artworks"),publication.source,facts.toString())
            .singleOrNull()?.let{p.digest(it.key)}
    }
    /** Exact content can appear under multiple publisher accounts. Until
     * cross-source identity corroborates them, never let the first mirror
     * manufacture an artist-independent validation partition. Keep all
     * witnessed account groups and only one unambiguous artist group. */
    internal fun artistCohort(artists:Collection<String?>):JSONObject{
        val distinct=artists.filterNotNull().filter(p.sha::matches).distinct().sorted()
        return JSONObject().apply{
            distinct.singleOrNull()?.let{put("artistGroup",it)}
            if(distinct.size>1)put("unresolvedArtistGroups",JSONArray(distinct))
        }
    }
    /** Exact verified publication roster, independent of receipt order. */
    internal fun publicationCohort(publications:Collection<String>):JSONObject{
        val ids=publications.filter(p.sha::matches).distinct().sorted()
        return JSONObject().apply{if(ids.isNotEmpty())put("publicationGroups",JSONArray(ids)).put("group",ids.first())}
    }
    fun trainingPartitionPin(c:Context,sha:String,bytes:Long,signal:CancellationSignal):JSONObject{
        require(p.sha.matches(sha)&&bytes>0);signal.throwIfCanceled()
        val family=com.ailm.android.runtime.StandaloneRuntime.e08ReviewSourceFamily(sha)
        val publications=NexusDownloadV11Store(c).use{it.ordinaryArtworkPublications(sha,bytes)}
        signal.throwIfCanceled()
        val cohort=publicationCohort(publications.map{it.publication})
        val result=artistCohort(publications.map(::artistGroup)).put("group",cohort.optString("group").takeIf(p.sha::matches)?:family).put("duplicateGroup",family)
        cohort.optJSONArray("publicationGroups")?.takeIf{it.length()>1||!result.has("artistGroup")}?.let{result.put("publicationGroups",it)}
        return result
    }
    fun forOriginal(c:Context,sha:String,bytes:Long,signal:CancellationSignal):JSONObject?{
        if(!p.sha.matches(sha)||bytes<=0)return null
        val publications=NexusDownloadV11Store(c).use{it.ordinaryArtworkPublications(sha,bytes)}
        if(publications.isEmpty())return null
        signal.throwIfCanceled()
        val groups=publications.map{it to aliasGroups(it.facts)}
        val labels=groups.flatMap{it.second.flatten()}.distinct()
        val canonical=NexusCoreRecognitionNative(c).sourceCanonicalTopics(labels,signal)?:return null
        val resolved=canonical.getJSONObject("labels")
        val topics=linkedSetOf<String>();val characters=linkedSetOf<String>();val series=linkedSetOf<String>()
        val support=JSONArray()
        for((publication,aliases) in groups){
            signal.throwIfCanceled()
            val actual=resolveGroups(aliases,resolved)
            for(term in actual){
                when(term.getString("family")){
                    "CH"->{characters+=term.getString("id");term.optString("seriesId").takeIf{it.isNotBlank()}?.let(series::add)}
                    "SE"->series+=term.getString("id")
                    "RT"->Unit
                    else->topics+=term.getString("id")
                }
            }
            val facts=publication.facts
            val artist=artistGroup(publication)
            val publisherFacts=JSONObject().put("site",facts.optString("site")).put("postId",facts.optString("postId"))
                .put("artistId",facts.optString("artistId")).put("artistName",facts.optString("artistName"))
                .put("aliases",JSONArray(aliases.map{JSONArray(it)}))
                .put("description",facts.optJSONObject("publisherTagEvidence")?.optString("description")?: "")
                .put("canonical",JSONArray(actual))
            support.put(JSONObject().put("publication",publication.publication).put("publisher",p.digest(publication.publisher))
                .put("artist",artist?:JSONObject.NULL).put("source",p.digest(publication.source))
                .put("member",p.digest(publication.member)).put("version",publication.version)
                .put("verifiedAt",publication.verifiedAt).put("singleOriginal",publication.singleOriginal)
                .put("metadataDigest",p.digest(publisherFacts)).put("canonical",JSONArray(actual)))
        }
        // A whole publication, not every attachment or mirror, is the unit
        // of held-out separation. Exactly identical bytes share a second
        // group across independent publisher pages and renamed locations.
        val publicationCohort=publicationCohort(publications.map{it.publication})
        val artistCohort=artistCohort((0 until support.length()).map{support.getJSONObject(it).optString("artist").takeIf(p.sha::matches)})
        val witness=artistCohort.put("schema","nexus.e08-ordinary-publisher-evidence/1").put("sourceSha",sha).put("sourceBytes",bytes)
            .put("taxonomy",canonical.getJSONObject("taxonomy")).put("support",support)
            .put("topics",JSONArray(topics.sorted())).put("characters",JSONArray(characters.sorted())).put("series",JSONArray(series.sorted()))
            .put("group",publicationCohort.getString("group"))
            .put("duplicateGroup",p.digest("e08-exact-original:$sha:$bytes")).put("positiveOnly",true)
            .put("weakPublicationLabels",true).put("ownerConfirmed",false).put("canonicalWrite",false)
        // A host such as Pixiv is not itself the creator/publisher of
        // every work. Use the actual publishing account as the group;
        // retaining the host separately prevents collapsing all artists
        // from one hosting platform into a single validation population.
        witness.optString("artistGroup").takeIf(p.sha::matches)?.let{artist->
            // A canonical same creator may have several distinct publisher
            // accounts; that is one artist, not independent publisher proof.
            (0 until support.length()).mapNotNull{i->
                if(support.getJSONObject(i).optString("artist")==artist)p.digest("publisher-account:"+publications[i].publisher+":"+artist)else null
            }.distinct().singleOrNull()?.let{witness.put("publisherGroup",it)}
        }
        // Keep a sole known-artist receipt's exact old pin/digest: its
        // existing artist partition and primary publication already bind
        // complete custody. New multi-witness/unknown-artist pins need the
        // explicit list to fence all alternative publication identities.
        publicationCohort.getJSONArray("publicationGroups").takeIf{it.length()>1||!witness.has("artistGroup")}?.let{witness.put("publicationGroups",it)}
        witness.put("evidenceDigest",p.digest(witness))
        return witness
    }
}
