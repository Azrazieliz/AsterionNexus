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
    /** Metadata of the actual selected work only, never a search snippet or
     * recommendation. Independent matching requires explicit original-title,
     * author and source-language evidence, in addition to the complete roster. */
    fun identityEvidence(doc:Document,rows:List<JSONObject>):JSONObject?{
        val direct=selected(doc,rows);val local=scopes(doc)
        fun strings(value:Any?):List<String> = when(value){
            is String->listOf(value)
            is JSONObject->listOfNotNull(text(value,"name"))
            is JSONArray->(0 until value.length()).flatMap{strings(value.opt(it))}
            else->emptyList()
        }
        fun clean(values:List<String>)=values.map(String::trim).filter(String::isNotBlank).distinct()
        val titles=clean(direct.flatMap{strings(it.opt("name"))+strings(it.opt("alternateName"))}+
            local.map{it.attr("data-book-title")})
        val originals=clean(direct.flatMap{strings(it.opt("originalTitle"))+strings(it.opt("originalName"))}+
            local.map{it.attr("data-original-title")})
        val authors=clean(direct.flatMap{strings(it.opt("author"))}+local.map{it.attr("data-author")})
        if(titles.isEmpty()||authors.isEmpty())return null
        return JSONObject().put("schema","nexus.selected-book-identity/1").put("workUrl",doc.location())
            .put("titles",JSONArray(titles)).put("originalTitles",JSONArray(originals)).put("authors",JSONArray(authors))
    }
    private fun normalized(raw:String)=java.text.Normalizer.normalize(raw,java.text.Normalizer.Form.NFKC)
        .lowercase(java.util.Locale.ROOT).replace(Regex("[\\p{P}\\p{Z}\\s]+"),"")
    private fun names(row:JSONObject,key:String)=row.optJSONArray(key)?.let{a->
        (0 until a.length()).map{normalized(a.optString(it))}.filter(String::isNotBlank).toSet()
    }.orEmpty()
    private fun kind(raw:String)=normalized(raw).let{when(it){"ln","lightnovel"->"lightnovel";"wn","webnovel"->"webnovel";else->it}}
    fun independentClaim(original:JSONObject,english:JSONObject):JSONObject?{
        val a=original.optString("workUrl");val b=english.optString("workUrl")
        if(!GalleryListing.retainable(a)||!GalleryListing.retainable(b)||AdaptiveProviderUrl.sameSelection(a,b))return null
        val sourceLang=lang(original.opt("language"))
        if(sourceLang !in setOf("ja","ko","zh")||lang(english.opt("language"))!="en")return null
        val sourceAuthority=original.optJSONObject("publisherBookOrigin")?:return null
        val donorAuthority=english.optJSONObject("publisherBookOrigin")?:return null
        if(sourceAuthority.optString("schema")!="nexus.publisher-book-origin/1"||donorAuthority.optString("schema")!="nexus.publisher-book-origin/1"||
            !AdaptiveProviderUrl.sameSelection(a,sourceAuthority.optString("workUrl"))||
            !AdaptiveProviderUrl.sameSelection(b,donorAuthority.optString("workUrl"))||
            sourceAuthority.optString("state")!="publisher-original-nonenglish"&&
                !(sourceAuthority.optString("state")=="original-language-unresolved"&&lang(sourceAuthority.opt("originalLanguage"))==sourceLang)||
            donorAuthority.optString("state")!="translation-or-source-language-different"||
            lang(donorAuthority.opt("originalLanguage"))!=sourceLang)return null
        val publication=kind(original.optString("bookKind"))
        val edition=original.optString("bookEdition")
        if(publication.isBlank()||edition.isBlank()||publication!=kind(english.optString("bookKind"))||
            edition!=english.optString("bookEdition")||original.optString("bookFormat") !in setOf("written","illustrated")||
            original.optString("bookFormat")!=english.optString("bookFormat"))return null
        val source=original.optJSONObject("selectedBookIdentity")?:return null
        val donor=english.optJSONObject("selectedBookIdentity")?:return null
        if(source.optString("schema")!="nexus.selected-book-identity/1"||donor.optString("schema")!="nexus.selected-book-identity/1"||
            !AdaptiveProviderUrl.sameSelection(a,source.optString("workUrl"))||!AdaptiveProviderUrl.sameSelection(b,donor.optString("workUrl")))return null
        val sourceNames=names(source,"titles")+names(source,"originalTitles")
        val donorOriginal=names(donor,"originalTitles")
        val sourceAuthors=names(source,"authors");val donorAuthors=names(donor,"authors")
        if(sourceNames.intersect(donorOriginal).isEmpty()||sourceAuthors.isEmpty()||sourceAuthors!=donorAuthors)return null
        // Explicit conflicting links override otherwise matching text.
        if(english.optJSONArray("related")?.let{rows->(0 until rows.length()).mapNotNull(rows::optJSONObject)
            .any{it.optString("relation")=="translationOfWork"&&(!AdaptiveProviderUrl.sameSelection(a,it.optString("url"))||
                !AdaptiveProviderUrl.sameSelection(b,it.optString("sourceWorkUrl")))}}==true)return null
        return JSONObject().put("relation","independently-matched-translation").put("sourceWorkUrl",a).put("url",b)
            .put("language","en").put("sourceLanguage",sourceLang).put("bookKind",publication).put("bookEdition",edition)
            .put("originalIdentity",source).put("englishIdentity",donor)
            .put("sourceLanguageAuthority",sourceAuthority).put("englishLanguageAuthority",donorAuthority)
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
    /** An advancing public search is distinct from an unavailable or
     * exhausted index. Only genuinely advancing discovery delays expensive
     * foreign-source conversion; existing verified reading editions remain. */
    internal fun searchCoverage(queries:List<String>,finished:Set<String>,query:String,complete:Boolean,
                                cursor:Long,next:Long?):JSONObject{
        val covered=finished.filter{it in queries}.toMutableSet()
        if(complete)covered.add(query)
        val allCovered=queries.all{it in covered}
        return JSONObject().put("completedQueries",JSONArray(queries.filter{it in covered}))
            .put("allPublicQueriesCovered",allCovered).put("advancingEnglishDiscovery",!allCovered&&(
                complete||next!=null&&next>cursor))
    }
    fun search(c:Context,work:NexusDownloadV11Contract.Work,stop:()->Boolean,englishTarget:Boolean=false,
               inspect:(String,String)->JSONObject?):JSONObject{
        val data=JSONObject(work.metadata)
        val prefs=c.getSharedPreferences("nexus-book-origin-search",Context.MODE_PRIVATE)
        val key=key(data)+(if(englishTarget)":english"else ":original");val now=System.currentTimeMillis()
        val creator=data.optString("creator").trim()
        val medium=if(data.optString("bookFormat")=="illustrated")"comic"else "novel"
        val identity=data.optJSONObject("selectedBookIdentity")
        val aliases=buildList{
            // Original-script and independently declared alternative titles
            // are useful on public catalogues with different transliterations.
            for(field in listOf("originalTitles","titles"))identity?.optJSONArray(field)?.let{a->
                for(i in 0 until a.length())add(a.optString(i).trim())
            }
            add(work.title.trim())
        }.filter(String::isNotBlank).distinct()
        val queries=aliases.map{title->
            (title+" "+creator+(if(englishTarget)" English "+medium else " original "+medium+" original language")).trim()
        }.filter(AsterionSearchHub::publicWebQuery).distinct()
        if(queries.isEmpty())return JSONObject().put("state","public-query-unavailable")
        val previous=(prefs.getString(key,null)?:if(!englishTarget)prefs.getString(key(data),null)else null)
            ?.let{runCatching{JSONObject(it)}.getOrNull()}
        if(previous!=null&&now<previous.optLong("retryAt"))return previous
        val priorQuery=previous?.optString("query")
        val priorIndex=priorQuery?.let{queries.indexOf(it)}?:-1
        val index=when{
            priorIndex<0->0
            previous?.optBoolean("publicIndexComplete")==true->(priorIndex+1)%queries.size
            else->priorIndex
        }
        val query=queries[index]
        active(stop)
        val provider="bing"
        val cursor=if(query!=priorQuery||previous?.optBoolean("publicIndexComplete")==true)1L
            else previous?.optLong("next",1L)?.takeIf{it>0L}?:1L
        val page=try{KeywordSources.generalWeb(c,query,cursor,provider)}
            catch(e:Exception){active(stop);return JSONObject(previous?.toString()?:"{}").put("query",query).put("state","public-index-unavailable").put("advancingEnglishDiscovery",false).put("publicIndexComplete",false).put("next",cursor).put("retryAt",now+60_000L).also{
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
        val finished=linkedSetOf<String>()
        previous?.optJSONArray("completedQueries")?.let{a->for(i in 0 until a.length())finished.add(a.optString(i))}
        if(previous?.optBoolean("publicIndexComplete")==true)priorQuery?.let(finished::add)
        val coverage=searchCoverage(queries,finished,query,complete,cursor,page.nextFirst)
        val result=coverage.put("state",if(candidates.length()>0)"actual-compatible-edition-leads"else "compatible-edition-unresolved")
            .put("query",query).put("provider",page.provider).put("next",page.nextFirst?:if(complete)1L else cursor)
            .put("retryAt",now+if(complete&&index==queries.lastIndex)30L*60_000L else 60_000L)
            .put("publicIndexComplete",complete).put("observedOriginalCandidates",candidates)
        prefs.edit().putString(key,result.toString()).apply()
        return result
    }
}
