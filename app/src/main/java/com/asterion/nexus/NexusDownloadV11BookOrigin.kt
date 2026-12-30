package com.asterion.nexus

import android.content.Context
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import com.azrael.pixivdumpsync.KeywordSources
import com.azrael.pixivdumpsync.AsterionSearchHub
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.io.InterruptedIOException

/** Original language and edition completeness are separate from the
 * language of a translated reader or search result. Publisher claims
 * must identify the actual selected book, not a site-wide language. */
internal object NexusDownloadV11BookOrigin{
    private val bookTypes=setOf("Book","Novel","Manuscript","ComicStory","ComicIssue","GraphicNovel")
    private fun text(o:JSONObject,key:String)=o.optString(key).takeIf{it.isNotBlank()&&it!="null"}
    private fun types(row:JSONObject):Set<String> = when(val type=row.opt("@type")){
        is String->listOf(type)
        is JSONArray->List(type.length()){type.optString(it)}
        else->emptyList()
    }.map{it.substringAfterLast('/').substringAfterLast('#')}.toSet()
    private fun lang(value:Any?):String?=when(value){
        is String->NexusDownloadV11BookLanguage.language(value)
        is JSONObject->NexusDownloadV11BookLanguage.language(text(value,"identifier")?:text(value,"name"))
        else->null
    }
    private fun flag(value:Any?)=value==true||value is String&&value.equals("true",true)
    private fun selected(doc:Document,rows:List<JSONObject>)=rows.filter{row->
        types(row).any{it in bookTypes}&&(text(row,"url")?:text(row,"@id"))?.let{AdaptiveProviderUrl.resolve(doc.location(),it)}
            ?.let{AdaptiveProviderUrl.sameSelection(doc.location(),it)}==true
    }
    private fun scopes(doc:Document)=doc.select("[data-work-url]").filter{e->
        e.closest("[hidden],aside,.related,.recommendations,.recommended,.advertisement,.ads,nav,header,footer")==null&&
            AdaptiveProviderUrl.resolve(doc.location(),e.attr("data-work-url"))?.let{AdaptiveProviderUrl.sameSelection(doc.location(),it)}==true
    }
    fun evidence(doc:Document,rows:List<JSONObject>):JSONObject?{
        val direct=selected(doc,rows);val scopes=scopes(doc)
        val language=(direct.mapNotNull{lang(it.opt("inLanguage"))}+scopes.mapNotNull{lang(it.attr("data-book-language"))}).distinct()
        val original=(direct.flatMap{listOfNotNull(lang(it.opt("originalLanguage")),lang(it.opt("sourceLanguage")))}+
            scopes.flatMap{listOfNotNull(lang(it.attr("data-original-language")),lang(it.attr("data-book-original-language")))}).distinct()
        val explicitOriginal=direct.any{flag(it.opt("isOriginalWork"))||flag(it.opt("isOriginal"))}||
            scopes.any{flag(it.attr("data-original-work"))||flag(it.attr("data-original-fiction"))}
        val translation=direct.any{it.has("translationOfWork")||flag(it.opt("isTranslation"))||
            !it.optString("translator").isBlank()}||scopes.any{it.attr("data-translation-of-work-url").isNotBlank()}
        if(language.size>1||original.size>1||explicitOriginal&&translation)
            return JSONObject().put("schema","nexus.publisher-book-origin/1").put("workUrl",doc.location()).put("state","conflicting")
        if(language.singleOrNull()==null&&original.singleOrNull()==null&&!explicitOriginal&&!translation)return null
        val actual=language.singleOrNull()
        val origin=original.singleOrNull()
        val state=when{
            translation||origin!=null&&actual!=null&&origin!=actual->"translation-or-source-language-different"
            actual=="en"&&(origin=="en"||explicitOriginal)||actual==null&&origin=="en"&&explicitOriginal->"publisher-original-english"
            explicitOriginal&&actual!=null->"publisher-original-nonenglish"
            else->"original-language-unresolved"
        }
        return JSONObject().put("schema","nexus.publisher-book-origin/1").put("workUrl",doc.location()).put("state",state)
            .put("editionLanguage",actual?:JSONObject.NULL).put("originalLanguage",origin?:JSONObject.NULL)
            .put("explicitOriginal",explicitOriginal).put("explicitTranslation",translation)
    }
    /** Untyped generic rel=original commonly means an image download and
     * cannot serve as the original book relation. Only a publisher's
     * explicit selected-work translation relation admits a source lead. */
    fun domRelations(doc:Document):List<JSONObject> = scopes(doc).mapNotNull{e->
        val raw=e.attr("data-translation-of-work-url").ifBlank{e.attr("data-original-book-url")}
        if(raw.isBlank())return@mapNotNull null
        val url=AdaptiveProviderUrl.resolve(doc.location(),raw)?.takeIf{GalleryListing.retainable(it)}?:return@mapNotNull null
        if(AdaptiveProviderUrl.sameSelection(doc.location(),url))return@mapNotNull null
        JSONObject().put("relation","translationOfWork").put("url",url).put("sourceWorkUrl",doc.location())
            .put("language",lang(e.attr("data-original-language"))?:JSONObject.NULL)
    }.distinctBy{it.optString("url")}
    fun originalEnglish(data:JSONObject):Boolean{
        val authority=data.optJSONObject("publisherBookOrigin")?:return false
        val language=lang(data.opt("language"))?:lang(authority.opt("editionLanguage"))?:
            lang(authority.opt("originalLanguage")).takeIf{authority.optBoolean("explicitOriginal")}
        return authority.optString("schema")=="nexus.publisher-book-origin/1"&&
            authority.optString("state")=="publisher-original-english"&&language=="en"&&
            AdaptiveProviderUrl.sameSelection(data.optString("workUrl"),authority.optString("workUrl"))&&
            !authority.optBoolean("explicitTranslation")&&data.optString("translator").isBlank()&&
            data.optJSONArray("related")?.let{rows->(0 until rows.length()).none{rows.optJSONObject(it)?.optString("relation")=="translationOfWork"}}!=false
    }
    fun declaredEnglish(data:JSONObject)=lang(data.opt("language"))=="en"||
        lang(data.optJSONObject("publisherBookOrigin")?.opt("editionLanguage"))=="en"
    private fun key(data:JSONObject)=NexusCorpusProtocol.digest(data.optString("workUrl")+"\n"+
        data.optString("publisherIdentity")+"\n"+data.optString("bookKind")+"\n"+data.optString("bookEdition"))
    fun previousEnglishObservation(c:Context,data:JSONObject)=c.getSharedPreferences("nexus-book-origin-observations",Context.MODE_PRIVATE)
        .contains(key(data))
    fun exactPriorEnglish(c:Context,work:NexusDownloadV11Contract.Work):JSONObject?{
        val member=work.members.singleOrNull()?.takeIf{it.method=="direct"&&it.sha256!=null&&it.bytes!=null}?:return null
        val data=JSONObject(work.metadata)
        val row=c.getSharedPreferences("nexus-book-origin-observations",Context.MODE_PRIVATE).getString(key(data),null)
            ?.let{runCatching{JSONObject(it)}.getOrNull()}?:return null
        return row.takeIf{member.sha256?.equals(it.optString("sha256"),true)==true&&member.bytes==it.optLong("bytes",-1L)}
    }
    fun noteEnglishObservation(c:Context,data:JSONObject,sha:String,bytes:Long){
        require(sha.matches(Regex("[0-9a-f]{64}"))&&bytes>0L&&GalleryListing.retainable(data.optString("workUrl")))
        if(!c.getSharedPreferences("nexus-book-origin-observations",Context.MODE_PRIVATE).edit().putString(key(data),
            JSONObject().put("sha256",sha).put("bytes",bytes).toString()).commit())
            throw java.io.IOException("Unable to preserve unresolved English source observation")
    }
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Original edition discovery paused")}
    /** One ordinary public-index page per discovery turn. Results are
     * metadata leads only; no registration, source download or grant.
     * An actual reverse relation still requires a separately verified
     * reciprocal English source relation before it can authorize reuse. */
    fun search(c:Context,work:NexusDownloadV11Contract.Work,stop:()->Boolean,
               inspect:(String,String)->JSONObject?):JSONObject{
        val data=JSONObject(work.metadata)
        val prefs=c.getSharedPreferences("nexus-book-origin-search",Context.MODE_PRIVATE)
        val key=key(data);val now=System.currentTimeMillis()
        val creator=data.optString("creator")
        val medium=if(data.optString("bookFormat")=="illustrated")"comic"else "novel"
        val query=(work.title.trim()+" "+creator.trim()+" original "+medium+" original language").trim().take(180).trim()
        val previous=prefs.getString(key,null)?.let{runCatching{JSONObject(it)}.getOrNull()}
            ?.takeIf{it.optString("query")==query}
        if(previous!=null&&now<previous.optLong("retryAt"))return previous
        if(!AsterionSearchHub.publicWebQuery(query))return JSONObject().put("state","public-query-unavailable")
        active(stop)
        val provider=previous?.optString("provider","bing")?:"bing"
        val cursor=previous?.optLong("next",1L)?.takeIf{it>0L}?:1L
        val page=try{KeywordSources.generalWeb(c,query,cursor,provider)}
            catch(e:Exception){active(stop);return JSONObject(previous?.toString()?:"{}").put("query",query).put("state","public-index-unavailable").put("retryAt",now+60_000L).also{
                prefs.edit().putString(key,it.toString()).apply()
            }}
        val retained=linkedMapOf<String,JSONObject>()
        previous?.optJSONArray("observedOriginalCandidates")?.let{a->for(i in 0 until a.length()){
            a.optJSONObject(i)?.let{row->row.optString("publisherUrl").takeIf{GalleryListing.retainable(it)}?.let{retained[it]=row}}
        }}
        for(hit in page.hits){
            active(stop)
            val url=KeywordSources.generalPublisherUrl(hit.url)?.takeIf{GalleryListing.retainable(it)}?:continue
            if(AdaptiveProviderUrl.sameSelection(data.optString("workUrl"),url))continue
            val actual=inspect(url,hit.title)
            if(actual!=null)retained[actual.getString("publisherUrl")]=actual.put("observedAt",now)
        }
        val candidates=JSONArray(retained.values.toList())
        val complete=page.nextFirst==null&&!page.incomplete
        val result=JSONObject().put("state",if(candidates.length()>0)"actual-reverse-source-leads"else "reciprocal-source-unresolved")
            .put("query",query).put("provider",page.provider).put("next",page.nextFirst?:if(complete)1L else cursor)
            .put("retryAt",now+if(complete)30L*60_000L else 60_000L)
            .put("publicIndexComplete",complete).put("observedOriginalCandidates",candidates)
        prefs.edit().putString(key,result.toString()).apply()
        return result
    }
}
