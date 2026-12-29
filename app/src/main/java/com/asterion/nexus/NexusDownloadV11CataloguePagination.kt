package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.GalleryListing
import java.net.URI

/** An unfamiliar cursor name is not a permanent ban, but only an exact
 * publisher-declared successor can introduce it. Preserve all registered
 * path/query identity and allow exactly one new public cursor parameter.
 * The root and cursor name are retained in the ordinary fenced position;
 * no URL construction, token extraction or cross-site request is involved. */
internal class NexusDownloadV11CataloguePagination(val root:String,val retainedKey:String?){
    private val syntax=Regex("[A-Za-z][A-Za-z0-9_.-]*")
    private fun pairs(address:String):List<String> = URI(address).rawQuery.orEmpty().split('&').filter(String::isNotBlank)
    private fun key(pair:String)=pair.substringBefore('=')
    private fun scoped(address:String):Boolean=GalleryListing.retainable(root)&&GalleryListing.retainable(address)&&
        AdaptiveProviderUrl.samePublisher(root,address)&&URI(root).rawPath.orEmpty().trimEnd('/')==URI(address).rawPath.orEmpty().trimEnd('/')
    private fun extra(address:String):String?{
        if(!scoped(address))return null
        val original=pairs(root);val candidate=pairs(address)
        if(candidate.size!=original.size+1)return null
        // Find one newly added key without changing the order, spelling,
        // repeated identity fields or values of the original selection.
        val additions=candidate.indices.filter{i->candidate.filterIndexed{j,_->i!=j}==original}
        val field=additions.singleOrNull()?.let(candidate::get)?:return null
        val name=key(field)
        if(!syntax.matches(name)||field.substringAfter('=',"").isBlank()||original.any{key(it).equals(name,true)})return null
        // Do not admit encoded aliases or duplicate decoded parameter
        // names as a new cursor under a different spelling.
        val parsed=AdaptiveProviderUrl.parse(address)?:return null
        if(parsed.queryParameterValues(name).size!=1)return null
        return name
    }
    fun admitsCurrent(address:String):Boolean=AdaptiveProviderUrl.sameSelection(root,address)||
        (if(retainedKey!=null)extra(address)==retainedKey else AdaptiveProviderEngine.paginationSibling(root,address))
    /** Only use after a genuine explicit rel=next / selected typed Next
     * declaration was observed on this exact current document. */
    fun observedKey(current:String,target:String):String?{
        if(!admitsCurrent(current)||AdaptiveProviderUrl.sameSelection(current,target))return null
        val candidate=extra(target)?:return null
        if(retainedKey!=null)return candidate.takeIf{candidate==retainedKey}
        // The first unknown cursor can only be established from the exact
        // registered root. A later change of pagination scheme is pending,
        // not an invitation to reinterpret a query identity.
        return candidate.takeIf{AdaptiveProviderUrl.sameSelection(root,current)}
    }
    fun knownSuccessor(current:String,target:String):Boolean=retainedKey==null&&
        AdaptiveProviderEngine.paginationSibling(current,target)&&AdaptiveProviderEngine.paginationSibling(root,target)
}
