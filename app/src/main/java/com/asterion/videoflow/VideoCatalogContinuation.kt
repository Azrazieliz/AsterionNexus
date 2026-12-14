package com.asterion.videoflow

import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.pixivdumpsync.SourceIndexParser
import org.jsoup.nodes.Document
import java.net.URI

/** A continuation is evidence of more of THIS listing, not permission to
 * open another creator on the same host. Keep unknown controls incomplete. */
internal object VideoCatalogContinuation {
    private val numbers=Regex("""(?i)/(?:page/|p/|paged/)?([0-9]{1,12})$""")
    private val keys=setOf("page","paged","p","offset","cursor","start","after","before",
        "next","next_cursor","page_cursor","page_token","pagetoken","continuation",
        "continuationtoken","continuation_token","startafter","start_after")
    private val confidential=Regex("""(?i)(?:.*(?:token|signature|password|secret|credential|authorization|session).*|key|sig|auth|hash|expires?|x-amz-.+|x-goog-.+)""")
    private val controls="a[rel=next][href],link[rel=next][href],"+
        "a.next[href],.pagenavi a.next[href],.pagination-next a[href],"+
        ".wp-pagenavi a.nextpostslink[href],.wp-pag__next a[href],"+
        ".pagination a[aria-label=Next][href],a[aria-label='Next page'][href]"
    private val unrepresentable="button[rel=next],button[data-next],.pagination button.next,"+
        ".pagination [data-next-page],.pagination [data-load-more],a[rel=next]:not([href])"

    fun retainable(address:String,pagination:Boolean=false):Boolean {
        if('#' in address || !SourceIndexParser.safe(address))return false
        val parsed=AdaptiveProviderUrl.parse(address)?:return false
        return parsed.queryParameterNames.none{name->
            confidential.matches(name) && !(pagination && name.lowercase() in keys)
        }
    }

    private fun path(uri:URI)=uri.rawPath.orEmpty().trimEnd('/')
    private fun parameters(uri:URI)=uri.rawQuery.orEmpty().split('&').filter{it.isNotBlank()}
    private fun key(pair:String)=pair.substringBefore('=').lowercase()
    private fun scope(uri:URI)=parameters(uri).filterNot{key(it) in keys}.sorted()
    private fun page(uri:URI)=parameters(uri).filter{key(it) in keys}

    /** Compare raw identity components. A query-only link must retain its
     * listing path (java.net.URI.resolve("?…") otherwise drops the leaf). */
    fun belongs(root:String,target:String):Boolean {
        if(!retainable(target,pagination=true)|| !VideoSiteProfiles.sameProvider(root,target) ||
            VideoSiteProfiles.selectedIdentity(target)!=null)return false
        val original=URI(root)
        val next=URI(target)
        if(original.host!=next.host && VideoSiteProfiles.selectedPublisher(root)==null &&
            original.host.removePrefix("www.") !in VideoSiteProfiles.coveredHosts)return false
        if(VideoSiteProfiles.selectedPublisher(root)!=null &&
            VideoSiteProfiles.selectedPublisher(root)!=VideoSiteProfiles.selectedPublisher(target))return false
        if(scope(original)!=scope(next))return false
        val entry=path(original)
        val candidate=path(next)
        val base=if(entry.isEmpty() && original.host.removePrefix("www.")=="fullporner.com")
            "/home" else entry
        val paging=page(next)
        if(paging.distinctBy(::key).size!=paging.size ||
            paging.any{it.substringAfter('=',"").isBlank()})return false
        if(candidate!=entry && (candidate==base || !numbers.containsMatchIn(candidate) ||
                candidate.replace(numbers,"")!=base))return false
        if(candidate==entry && paging.isEmpty())return false
        return true
    }

    fun advances(root:String,current:String,target:String):Boolean {
        if(!belongs(root,target))return false
        val prior=URI(current)
        val next=URI(target)
        val paging=page(next)
        val candidate=path(next)
        val entry=path(URI(root))
        if(candidate==path(prior) && paging.sorted()==page(prior).sorted())return false
        fun position(uri:URI):Long? {
            val offset=page(uri).singleOrNull{key(it) in setOf("p","page","paged")}
            return if(offset!=null)offset.substringAfter('=').toLongOrNull()
                else if(path(uri)==entry)1L
                else numbers.find(path(uri))?.groupValues?.get(1)?.toLongOrNull()
        }
        val oldNumber=position(prior)
        val nextNumber=position(next)
        if(paging.any{key(it) in setOf("p","page","paged")} || candidate!=entry){
            if(oldNumber==null || nextNumber==null || nextNumber<=oldNumber ||
                nextNumber-oldNumber!=1L)return false
        }
        return true
    }

    fun resolve(doc:Document,root:String,current:String,hits:List<VideoHit>):VideoPage{
        fun blocked()=VideoPage(hits,null,continuationBlocked=true)
        val links=doc.select(controls).filter{
            it.closest("[disabled],[aria-disabled=true],.disabled,aside,.related,.ads,[data-ad]")==null
        }
        if(links.isNotEmpty()){
            val targets=linkedSetOf<String>()
            for(link in links){
                val raw=link.attr("href").trim()
                if('#' in raw)return blocked()
                val next=AdaptiveProviderUrl.resolve(doc.location(),raw)?:return blocked()
                if(!advances(root,current,next))return blocked()
                targets+=next
            }
            return targets.singleOrNull()?.let{VideoPage(hits,it)}?:blocked()
        }
        if(doc.select(unrepresentable).any{
            it.closest("[disabled],[aria-disabled=true],.disabled,aside,.related,.ads,[data-ad]")==null
        })return blocked()
        val fallback=try{
            VideoSiteProfiles.next(doc,root,current) ?: SourceIndexParser.next(doc,root,current,strict=true)
        }catch(_:IllegalStateException){return blocked()}
        return if(fallback!=null&&!advances(root,current,fallback))blocked() else VideoPage(hits,fallback)
    }
}
