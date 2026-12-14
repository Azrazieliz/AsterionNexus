package com.azrael.pixivdumpsync

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import android.content.Context
import com.azrael.galleryflow.SiteSession
import java.net.URI
import java.net.URLEncoder
import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.TimeUnit

/** Evidence-based performer following. A search-title match is NOT a person
 * identity. Only an actual accessible first-party performer profile with a
 * matching prominent name can establish a follow.
 */
internal object PerformerIdentity {
    data class Proof(val displayName:String,val profileUrl:String,
                     val provider:String,val videoProfile:Boolean=true)
    // FullPorner publishes first-party /pornstar/<slug> profiles too.
    // Search discovery spans all approved providers separately; identity
    // verification requires an actual first-party person page.
    private val acceptedHosts=setOf(
        "pornhub.com","watchporn.to","fullporner.com","cums.net",
        "pimpbunny.com",
        // xChina publishes first-party model /model/id-<opaque>.html
        // pages. The ID cannot be derived from a name; live profile
        // search + visible heading verification are mandatory.
        "xchina.co")
    private val namePath=Regex("""^/(?:model|pornstar|models|pornstars|profiles)/([a-z0-9-]+)/?$""",
        RegexOption.IGNORE_CASE)

    fun slug(name:String):String=Normalizer.normalize(name,Normalizer.Form.NFKD)
        .lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"),"-")
        .trim('-').take(90)

    private fun nameKey(name:String)=Normalizer.normalize(name,Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("""[^\p{L}\p{N}]+""")," ").trim()

    private fun host(url:String):String=runCatching{
        URI(url).host.orEmpty().lowercase(Locale.ROOT)
            .removePrefix("www.").removePrefix("en.")
    }.getOrDefault("")

    fun isProfileUrl(name:String,address:String):Boolean {
        val uri=runCatching{URI(address)}.getOrNull()?:return false
        if(uri.scheme!="https" || uri.userInfo!=null || uri.port !in setOf(-1,443) ||
            uri.rawQuery!=null || uri.rawFragment!=null || uri.rawPath!=uri.path ||
            host(address) !in acceptedHosts)return false
        val wanted=slug(name)
        if(nameKey(name).isBlank()||wanted.isBlank()&&host(address)!="xchina.co")return false
        if(host(address)=="pimpbunny.com"){
            // First-party profile pages are photo/creator evidence, not
            // proof that a third-party video with this name depicts them.
            // These are discovered links: never accept invented source IDs.
            val path=uri.path.orEmpty().trim('/')
            val matched=Regex("""^models?/([a-z0-9._-]{2,120})$""",
                RegexOption.IGNORE_CASE).matchEntire(path)?:return false
            return slug(matched.groupValues[1])==wanted
        }
        if(host(address)=="xchina.co"){
            // Real 2026 publisher URL:
            // https://en.xchina.co/model/id-5ff0cb8a616f1.html
            // It is a PERSON page, not evidence of video ownership.
            return Regex("""^/model/id-[a-f0-9]{8,24}\.html$""",
                RegexOption.IGNORE_CASE).matches(uri.path.orEmpty())
        }
        if(host(address)=="cums.net"){
            // First-party CUMS profiles use /model/<name>-<site-ID>/,
            // not a guessable /model/<name>/ address.
            val path=uri.path.orEmpty().trim('/')
            val matched=Regex("""^model/([a-z0-9-]+)-([a-z0-9]{5,12})$""",
                RegexOption.IGNORE_CASE).matchEntire(path)?:return false
            return matched.groupValues[1].lowercase()==wanted
        }
        val match=namePath.matchEntire(uri.path.orEmpty())?:return false
        return wanted==match.groupValues[1].lowercase()
    }

    /** Opaque IDs and same-name profiles are not interchangeable. Ignore
     * only provider aliases and trailing slashes, never a different path. */
    internal fun samePersonPage(name:String,expected:String,actual:String):Boolean =
        isProfileUrl(name,expected) && isProfileUrl(name,actual) &&
            host(expected)==host(actual) &&
            URI(expected).rawPath.trimEnd('/')==URI(actual).rawPath.trimEnd('/')

    fun matchesEvidence(name:String,address:String,document:Document,page:String=address):Boolean {
        if(!isProfileUrl(name,address))return false
        val later=page!=address
        if(later&&!com.asterion.videoflow.VideoCatalogContinuation.belongs(address,page))return false
        fun exact(candidate:String):Boolean{
            if(!later)return samePersonPage(name,address,candidate)
            if(!com.asterion.videoflow.VideoCatalogContinuation.belongs(address,candidate))return false
            val before=URI(page)
            val after=URI(candidate)
            return host(page)==host(candidate)&&before.rawPath.trimEnd('/')==after.rawPath.trimEnd('/')&&
                before.rawQuery==after.rawQuery
        }
        val observed=document.location()
        if((later||observed.isNotBlank()) && !exact(observed))return false
        // A paginated profile can declare its own URL or its parent as
        // canonical. A sibling, another page, or a redirect to page one is
        // never evidence that this particular history page was checked.
        if(document.select("link[rel=canonical]").any{
            val target=it.absUrl("href")
            !samePersonPage(name,address,target)&&!exact(target)
        })return false
        val unrelated="aside,nav,footer,.related,.recommended,.suggested,.sidebar,"+
            ".recommendations,.trending,.advertisement,[hidden],[aria-hidden=true]"
        val headings=document.select("h1,.model-name,.pornstar-name,.performer-name")
            .asSequence().filter{it.closest(unrelated)==null}.map{nameKey(it.text())}
            .filter{it.isNotBlank()}.toList()
        fun matches(value:String)=value==nameKey(name) ||
            (host(address)=="cums.net" && value==nameKey(name+" Porn and Nude Videos"))
        if(headings.isNotEmpty())return headings.all(::matches)
        // A Person and a matching name on unrelated JSON-LD nodes (or a
        // recommended card's itemprop) cannot substitute for the page owner.
        return document.select("script[type=application/ld+json]").any{node->
            runCatching{
                val person=org.json.JSONObject(node.data().ifBlank{node.html()})
                person.optString("@type").equals("Person",true) &&
                    matches(nameKey(person.optString("name"))) &&
                    samePersonPage(name,address,person.optString("url"))
            }.getOrDefault(false)
        }
    }

    /**
     * CUMS publishes real model links with opaque IDs. Discover exact
     * first-party links instead of guessing an ID or trusting a video title.
     */
    private fun discoverCumsProfileUrls(name:String,context:Context?):List<String>{
        val directory="https://cums.net/model/"
        if(ProviderRetirement.isRetired(directory))return emptyList()
        val html=runCatching {
            val response=Jsoup.connect(directory)
                .userAgent("Mozilla/5.0 (Linux; Android 17; Mobile)")
                .followRedirects(false).ignoreHttpErrors(true)
                .apply{SiteSession.cookie(directory)?.let{header("Cookie",it)}}
                .timeout(7_000).maxBodySize(2_500_000).execute()
            if(response.statusCode() in 200..299)response.body()
            else if(context!=null && SiteSession.bound(context,directory))
                BrowserPageFetch.html(context,directory)
            else return emptyList()
        }.getOrNull()?:return emptyList()
        val doc=Jsoup.parse(html,directory)
        return doc.select("a[href*='/model/']").mapNotNull{a->
            val url=a.absUrl("href")
            url.takeIf{isProfileUrl(name,it)}
        }.distinct()
    }

    /**
     * Search the configured discovery path for already-approved
     * first-party performer profiles. The old implementation guessed only four
     * URL slugs, so valid real models with provider-assigned profile paths
     * were categorically rejected. Search snippets NEVER establish identity:
     * every discovered URL still needs a live first-party profile with a
     * matching visible heading and canonical identity.
     */
    internal fun discoveredProfileUrls(name:String,html:String,base:String):List<String>{
        val doc=Jsoup.parse(html,base)
        val results=LinkedHashSet<String>()
        for(a in doc.select("a[href]").take(500)){
            val href=a.absUrl("href")
            val uri=runCatching{URI(href)}.getOrNull()?:continue
            val query=uri.rawQuery.orEmpty()
            val wrapped=query.split('&').firstOrNull{
                it.startsWith("uddg=") || it.startsWith("url=")
            }?.substringAfter('=')
            val candidate=when{
                wrapped!=null->runCatching{
                    URLDecoder.decode(wrapped,"UTF-8")
                }.getOrNull().orEmpty()
                else->href
            }
            if(isProfileUrl(name,candidate) ||
                PublicCreatorEvidence.trustedProfileCandidate(name,candidate))
                results+=candidate
            if(results.size>=30)break
        }
        return results.toList()
    }

    private fun searchProfileCandidates(name:String):List<String>{
        val query=URLEncoder.encode("\""+name.trim()+"\" model creator performer gravure","UTF-8")
        val engines=listOf("https://www.bing.com/search?q="+query)
        val pool=Executors.newFixedThreadPool(1)
        try{
            val tasks=engines.map{address->pool.submit<List<String>>{
                runCatching {
                    val response=Jsoup.connect(address)
                        .userAgent("Mozilla/5.0 (Linux; Android 17; Mobile)")
                        .followRedirects(true).ignoreHttpErrors(true)
                        .timeout(4_500).maxBodySize(1_500_000).execute()
                    if(response.statusCode() !in 200..299)emptyList()
                    else discoveredProfileUrls(name,response.body(),address)
                }.getOrDefault(emptyList())
            }}
            return tasks.flatMap{runCatching{
                it.get(5,TimeUnit.SECONDS)
            }.getOrDefault(emptyList())}.distinct().take(30)
        }finally{pool.shutdownNow()}
    }

    /** Only official profile patterns grounded in provider documentation are
     * candidates; each must pass HTTP, canonical-path and visible-name checks.
     */
    data class Lookup(val matches:List<Proof>,val attempted:Int,val completed:Int)
    internal fun choices(proofs:List<Proof>):List<Proof> =
        proofs.sortedWith(compareByDescending<Proof>{it.videoProfile}
            .thenBy{it.provider}.thenBy{it.profileUrl})
            .distinctBy{it.videoProfile to (host(it.profileUrl)+URI(it.profileUrl).rawPath.trimEnd('/'))}

    fun lookupAll(name:String,context:Context?=null,selected:String?=null):Lookup {
        val needle=name.trim()
        val handle=slug(needle)
        if(!PerformerFollowPolicy.permittedName(needle))return Lookup(emptyList(),0,0)
        // A known publisher page is one candidate, not a shortcut that
        // prevents discovery of an actual first-party video profile.
        val known=if(handle.length<2)emptyList() else listOf(
            "https://www.pornhub.com/model/$handle",
            "https://www.pornhub.com/pornstar/$handle",
            "https://watchporn.to/models/$handle/",
            "https://fullporner.com/pornstar/$handle"
        )
        val candidates=if(selected!=null)listOf(selected) else
            known + listOfNotNull(PublicCreatorEvidence.verifiedReference(needle)) +
                (if(known.isEmpty())emptyList() else discoverCumsProfileUrls(needle,context)) +
                searchProfileCandidates(needle)
        val urls=candidates.distinct().filterNot(ProviderRetirement::isRetired)
            .filter{isProfileUrl(needle,it)||PublicCreatorEvidence.isPublisherPage(it)}
        if(urls.isEmpty())return Lookup(emptyList(),0,0)
        val pool=Executors.newFixedThreadPool(4)
        val completion=ExecutorCompletionService<Proof?>(pool)
        try{
            for(candidate in urls){
                completion.submit {
                    runCatching {
                        val response=Jsoup.connect(candidate)
                            .userAgent("Mozilla/5.0 (Linux; Android 17; Mobile)")
                            .followRedirects(false).ignoreHttpErrors(true)
                            .apply{SiteSession.cookie(candidate)?.let{header("Cookie",it)}}
                            .timeout(6_500).maxBodySize(1_800_000).execute()
                        val doc=if(response.statusCode() in 200..299)
                            response.parse()
                        else if(context!=null && SiteSession.bound(context,candidate))
                            Jsoup.parse(BrowserPageFetch.html(context,candidate),candidate)
                        else null
                        if(doc!=null && matchesEvidence(needle,candidate,doc))
                            Proof(needle,candidate,host(candidate),videoProfile=true)
                        else if(doc!=null && PublicCreatorEvidence.publishedPerson(
                                needle,candidate,doc))
                            Proof(needle,candidate,host(candidate),videoProfile=false)
                        else null
                    }.getOrNull()
                }
            }
            val deadline=System.nanoTime()+12_000_000_000L
            val matches=mutableListOf<Proof>()
            var completed=0
            while(completed<urls.size){
                val remaining=deadline-System.nanoTime()
                if(remaining<=0L)break
                val result=completion.poll(remaining,TimeUnit.NANOSECONDS)?:break
                result.get()?.let{matches.add(it)}
                completed++
            }
            return Lookup(choices(matches),urls.size,completed)
        }finally{
            pool.shutdownNow()
        }
    }

    /** Legacy callers may only accept a unique result. Network completion
     * order is never authority to choose between different people. */
    fun lookup(name:String,context:Context?=null):Proof?=
        lookupAll(name,context).let{if(it.completed==it.attempted)it.matches.singleOrNull() else null}
}
