package com.asterion.videoflow

import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.AdapterException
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
    private val ordinals=setOf("p","page","paged")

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
    // Repeated selection keys may be order-sensitive. Cursor comparison
    // never grants a different filter, playlist or creator on the same host.
    private fun scope(uri:URI)=parameters(uri).filterNot{key(it) in keys}
    private fun page(uri:URI)=parameters(uri).filter{key(it) in keys}

    internal fun samePage(requested:String,landing:String):Boolean{
        if(!retainable(requested,pagination=true)||!retainable(landing,pagination=true)||
            !VideoSiteProfiles.sameProvider(requested,landing))return false
        if(AdaptiveProviderUrl.sameSelection(requested,landing))return true
        val source=URI(requested)
        val target=URI(landing)
        if(source.rawFragment!=null||source.rawQuery!=target.rawQuery||path(source)!=path(target))return false
        // Only the specific aliases already accepted by a native publisher
        // may redirect across hosts. A sibling path is never a landing alias.
        val selected=VideoSiteProfiles.selectedPublisher(requested)
        return if(selected!=null)selected==VideoSiteProfiles.selectedPublisher(landing)
            else source.host.removePrefix("www.") in VideoSiteProfiles.coveredHosts
    }

    private fun position(root:String,uri:URI):Long?{
        val explicit=page(uri).filter{key(it) in ordinals}
        if(explicit.isNotEmpty())return explicit.singleOrNull()?.substringAfter('=')?.toLongOrNull()
        if(path(uri)==path(URI(root)))return null
        return numbers.find(path(uri))?.groupValues?.get(1)?.toLongOrNull()
    }

    /** Compare raw identity components. A query-only link must retain its
     * listing path (java.net.URI.resolve("?…") otherwise drops the leaf). */
    fun belongs(root:String,target:String):Boolean {
        if(!retainable(target,pagination=true)|| !VideoSiteProfiles.sameProvider(root,target) ||
            VideoSiteProfiles.selectedIdentity(target)!=null)return false
        val original=URI(root)
        val next=URI(target)
        if(original.host.removePrefix("www.")!=next.host.removePrefix("www.") && VideoSiteProfiles.selectedPublisher(root)==null &&
            original.host.removePrefix("www.") !in VideoSiteProfiles.coveredHosts)return false
        if(VideoSiteProfiles.selectedPublisher(root)!=null &&
            VideoSiteProfiles.selectedPublisher(root)!=VideoSiteProfiles.selectedPublisher(target))return false
        if(scope(original)!=scope(next))return false
        val entry=path(original)
        val candidate=path(next)
        val base=if(entry.isEmpty() && original.host.removePrefix("www.")=="fullporner.com")
            "/home" else entry
        val paging=page(next)
        if(paging.distinctBy(::key).size!=paging.size || paging.count{key(it) in ordinals}>1 ||
            candidate!=entry&&paging.any{key(it) in ordinals} ||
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
        val oldNumber=position(root,prior)?:if(path(prior)==entry&&page(prior).none{key(it) in ordinals})1L else null
        val nextNumber=position(root,next)
        if(paging.any{key(it) in ordinals} || candidate!=entry){
            if(oldNumber==null || nextNumber==null || nextNumber<=oldNumber ||
                nextNumber-oldNumber!=1L)return false
        }
        for(name in listOf("offset","start")){
            val to=paging.singleOrNull{key(it)==name}?.substringAfter('=')?.toLongOrNull()?:continue
            val from=page(prior).singleOrNull{key(it)==name}?.substringAfter('=')?.toLongOrNull()?:0L
            if(to<=from)return false
        }
        return true
    }

    fun resolve(doc:Document,root:String,current:String,hits:List<VideoHit>):VideoPage{
        fun blocked()=VideoPage(hits,null,continuationBlocked=true)
        if((current!=root&&!belongs(root,current))||!samePage(current,doc.location()))
            return VideoPage(emptyList(),null,continuationBlocked=true)
        // Reuse the complete adaptive control grammar, but keep the native
        // publisher's exact route, bare numbered performer paths and aliases.
        val result=try{
            AdaptiveProviderEngine.continuation(doc,true,
                {retainable(it,pagination=true)&&VideoSiteProfiles.sameProvider(root,it)},
                native=URI(root).host.removePrefix("www.") in setOf("fullporner.com","watchporn.to"),
                sibling={_,target->belongs(root,target)},
                orderOf={target->position(root,URI(target))?.takeIf{it in 1L..Int.MAX_VALUE.toLong()}?.toInt()})
        }catch(_:AdapterException){return blocked()}
        val next=result.address
        if(result.blocked||next!=null&&!advances(root,current,next))return blocked()
        return VideoPage(hits,next,explicitEnd=result.explicitEnd)
    }
}
