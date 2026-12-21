package com.azrael.galleryflow

import org.jsoup.nodes.Document
import java.net.URI
import java.util.Locale

/** A page is a batch of stable publisher identities, never a count of how
 * many entries we happened to pass on a previous visit. A blocked cursor
 * preserves the discovered rows, but cannot certify the end of history. */
data class GalleryListingPage(
    val rows:List<GalleryRef>,
    val next:String?=null,
    val blocked:Boolean=false
)

/** Native gallery and generic album providers retain their own selectors
 * and original readers. Live and History use the same listing parser. */
interface PagedGallerySource : SourceAdapter {
    fun listingRoots(entity:SourceEntity):List<String> = listOf(entity.canonicalUrl)
    fun readListing(entity:SourceEntity,address:String):GalleryListingPage

    override fun enumerateGalleries(entity:SourceEntity):Sequence<GalleryRef> = sequence {
        val seen=hashSetOf<String>()
        for(root in listingRoots(entity))for(row in GalleryListing.stream(this@PagedGallerySource,entity,root)){
            if(seen.add(row.stableId))yield(row)
        }
    }
}

internal object GalleryListing {
    /** Compare the entire observed membership of one page, not its URL,
     * title, display order or overlap with an earlier page. Digest each
     * exact locator separately to bound scratch space for long URLs. */
    fun membership(addresses:Sequence<String>):String{
        val keys=addresses.map{com.asterion.nexus.NexusOriginalStore.sourceKey(it)}.distinct().sorted()
        return com.asterion.nexus.NexusOriginalStore.sourceKey(keys.joinToString(""))
    }

    private val restricted=Regex("(?i)^(?:auth|authorization|cookies?|ndus|token|(?:access|refresh|auth)[_-]token|secret|key|api[_-]?key|signature|sig|policy|session|session[_-]?id|sid|expires|password|passcode|credential|hmac|signed|awsaccesskeyid|key[_-]pair[_-]id|x[_-]amz[_-].*|x[_-]goog[_-].*)$")

    fun retainable(address:String):Boolean{
        val parsed=AdaptiveProviderUrl.parse(address)?:return false
        return '#' !in address&&runCatching{URI(address).host!=null}.getOrDefault(false)&&
            parsed.queryParameterNames.none{restricted.matches(it)}
    }

    fun pageIdentity(address:String):String {
        val uri=URI(address)
        return uri.host.lowercase(Locale.ROOT).removePrefix("www.")+
            uri.rawPath.orEmpty().trimEnd('/')+"?"+uri.rawQuery.orEmpty().split('&').sorted().joinToString("&")
    }

    private fun sameHost(a:String,b:String):Boolean=
        URI(a).host.removePrefix("www.").equals(URI(b).host.removePrefix("www."),true)

    fun stream(adapter:PagedGallerySource,entity:SourceEntity,root:String,
               authorized:()->Boolean={true}):Sequence<GalleryRef> = sequence{
        val pages=hashSetOf<String>()
        val memberships=hashSetOf<String>()
        val seen=hashMapOf<String,String>()
        var address:String?=root
        while(address!=null){
            if(!SyncControl.checkpoint())throw SyncCancelledException()
            check(authorized()){"The selected gallery feed changed"}
            val current=requireNotNull(address)
            if(!pages.add(pageIdentity(current)))throw AdapterException("The gallery publisher repeated a page")
            val page=read(adapter,entity,root,current)
            // Like History, reject a repeated page, not an overlapping
            // page that simply has no new albums to yield.
            if(!memberships.add(membership(page.rows.asSequence().map{it.stableId})))
                throw AdapterException("The gallery publisher repeated an earlier page")
            val fresh=page.rows.filter{row->
                val previous=seen[row.stableId]
                if(previous!=null&&previous!=row.canonicalUrl)
                    throw AdapterException("A gallery identity changed its publisher page")
                previous==null
            }
            for(row in fresh){
                seen[row.stableId]=row.canonicalUrl
                yield(row)
            }
            if(page.blocked)throw AdapterException("Gallery continuation unavailable; retry this page")
            address=page.next
        }
    }

    fun read(adapter:PagedGallerySource,entity:SourceEntity,root:String,address:String):GalleryListingPage {
        require(adapter.source==entity.source&&root in adapter.listingRoots(entity)&&
            retainable(root)&&retainable(address)&&sameHost(root,address)&&
            (address==root||AdaptiveProviderEngine.paginationSibling(root,address))){
            "The saved continuation no longer belongs to this registration"
        }
        val page=adapter.readListing(entity,address)
        if(page.rows.isEmpty())throw AdapterException("No gallery identities were returned. Check the source before continuing.")
        val originals=linkedMapOf<String,GalleryRef>()
        for(row in page.rows){
            require(row.source==entity.source&&row.entityStableId==entity.stableId&&
                row.stableId.isNotBlank()&&retainable(row.canonicalUrl)&&sameHost(root,row.canonicalUrl)){
                "The listing contains an unsupported or temporary gallery address"
            }
            val previous=originals[row.stableId]
            check(previous==null||previous.canonicalUrl==row.canonicalUrl){"Ambiguous gallery identity on this page"}
            if(previous==null)originals[row.stableId]=row.copy(title=row.title.take(512))
        }
        val next=page.next
        val blocked=page.blocked||next!=null&&(!retainable(next)||!sameHost(root,next)||
            !AdaptiveProviderEngine.paginationSibling(address,next)||
            !AdaptiveProviderEngine.paginationSibling(root,next))
        return GalleryListingPage(originals.values.toList(),if(blocked)null else next,blocked)
    }

    /** Do not turn redirect-to-home or a login page into a terminal listing. */
    fun verify(document:Document,address:String){
        val received=document.location()
        if(!retainable(received)||!AdaptiveProviderEngine.sameCursor(address,received))
            throw AdapterException("The publisher did not return the requested gallery page")
    }

    fun page(document:Document,address:String,rows:List<GalleryRef>):GalleryListingPage{
        verify(document,address)
        val cursor=try{
            AdaptiveProviderEngine.continuation(document,true,{url->sameHost(address,url)},native=true)
        }catch(e:AdapterException){
            // A repeated or conflicting Next still leaves real work in the
            // visible page. The page itself remains the retry checkpoint.
            return GalleryListingPage(rows,blocked=true)
        }
        return GalleryListingPage(rows,cursor.address,cursor.blocked)
    }
}
