package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.math.BigDecimal

/** Publisher-specific access assertions are attached to a selected work,
 * never to arbitrary prices/advertisements elsewhere on the page. A paid
 * work can be indexed for alternate-source discovery without becoming an
 * acquireable original. No access control is bypassed. */
internal object NexusDownloadPublisherAccess {
    enum class State { FREE, PAID_ONLY, CONFLICT, UNSPECIFIED }
    data class Assessment(val state:State,val evidence:Set<String>){
        val blocksAcquisition:Boolean get()=state in setOf(State.PAID_ONLY,State.CONFLICT)
        fun wire()=JSONObject().put("state",state.name).put("evidence",JSONArray(evidence.toList()))
    }
    private fun flag(row:JSONObject,key:String):Boolean? = when(val v=row.opt(key)){
        is Boolean->v
        is String->when(v.trim().lowercase()){ "true","https://schema.org/true","http://schema.org/true"->true
            "false","https://schema.org/false","http://schema.org/false"->false
            else->null }
        else->null
    }
    private fun objects(value:Any?):List<JSONObject> = when(value){
        is JSONObject->listOf(value)
        is JSONArray->(0 until value.length()).mapNotNull{value.optJSONObject(it)}
        else->emptyList()
    }
    private fun price(offer:JSONObject):BigDecimal? {
        val raw=offer.opt("price")?:offer.optJSONObject("priceSpecification")?.opt("price")?:return null
        return runCatching{raw.toString().trim().toBigDecimal()}.getOrNull()?.takeIf{it>=BigDecimal.ZERO}
    }
    fun assess(selected:List<JSONObject>,doc:Document?,hasOriginalRoster:Boolean):Assessment{
        val evidence=linkedSetOf<String>()
        var free=false;var paid=false
        for(row in selected){
            when(flag(row,"isAccessibleForFree")){
                true->{free=true;evidence.add("selected-work-accessible-for-free")}
                false->{paid=true;evidence.add("selected-work-not-accessible-for-free")}
                null->Unit
            }
            if(flag(row,"requiresSubscription")==true){paid=true;evidence.add("selected-work-requires-subscription")}
            val offers=objects(row.opt("offers"))
            val observed=offers.mapNotNull(::price)
            if(offers.isNotEmpty()&&observed.size==offers.size&&observed.all{it>BigDecimal.ZERO}&&!hasOriginalRoster){
                paid=true;evidence.add("selected-work-positive-price-only-no-original-roster")
            }
            if(offers.isNotEmpty()&&observed.any{it==BigDecimal.ZERO}){
                // A zero-priced offer need not provide the complete work;
                // it only establishes possible free access, never a roster.
                evidence.add("selected-work-free-offer-observed")
            }
        }
        // Only semantic access controls attached to the main selected
        // content, not arbitrary promo/subscribe buttons in navigation.
        if(!hasOriginalRoster&&doc!=null){
            val selectedRegions=doc.select("[itemprop=mainEntity]")
            val mains=doc.select("main")
            val articles=doc.select("article")
            val region=when{
                selectedRegions.size==1->selectedRegions.single()
                mains.size==1->mains.single()
                articles.size==1->articles.single()
                else->null
            }
            val gated=region?.let{ selected->
                selected.attr("data-paywall").equals("true",true)||
                    selected.attr("data-access").lowercase() in setOf("paid","subscription","purchase-required")||
                    selected.children().any{child->
                        child.attr("itemprop")=="isAccessibleForFree"&&child.attr("content").equals("false",true)||
                            child.attr("itemprop")=="requiresSubscription"&&child.attr("content").equals("true",true)
                    }
            }==true
            if(gated){paid=true;evidence.add("selected-content-explicit-payment-gate")}
        }
        return Assessment(when{paid&&free->State.CONFLICT;paid->State.PAID_ONLY;free->State.FREE;else->State.UNSPECIFIED},evidence)
    }
    fun blocks(work:NexusDownloadV11Contract.Work):Boolean = work.kind=="paid-only"||work.kind=="access-conflict"||
        runCatching{JSONObject(work.metadata).optJSONObject("publisherAccess")?.optString("state") in setOf(
            State.PAID_ONLY.name,State.CONFLICT.name)}.getOrDefault(false)
}

/** A receiving specialist is inferred from actual selected inventory and
 * publisher work types, never from a title containing a genre keyword. */
internal object NexusDownloadObservedCatalogue {
    data class Shape(val family:String,val compatibleModule:String?,val memberCount:Int,val distinctMime:Set<String>){
        fun wire()=JSONObject().put("family",family).put("compatibleModule",compatibleModule)
            .put("memberCount",memberCount).put("mime",JSONArray(distinctMime.sorted()))
    }
    private val bookExt=setOf("epub","pdf","fb2","mobi","azw3","cbz","cbr")
    private val modelExt=setOf("glb","gltf","obj","fbx","blend","pmx","pmd","stl")
    fun classify(work:NexusDownloadV11Contract.Work):Shape? {
        if(!work.completeInventory||work.members.isEmpty()||NexusDownloadPublisherAccess.blocks(work))return null
        val facts=JSONObject(work.metadata)
        val media=work.members
        val mime=media.map{it.mime.lowercase()}.toSet()
        val types=facts.optJSONArray("publisherSelectedTypes")?.let{a->(0 until a.length()).map{a.optString(it)}.toSet()}.orEmpty()
        val ext=media.map{it.name.substringAfterLast('.',"").lowercase()}
        val shape=when{
            facts.optString("bookFormat") in setOf("written","illustrated")||
                ext.all{it in bookExt}->"book-inventory" to "Books"
            types.any{it in setOf("Book","ComicStory","ComicIssue","GraphicNovel","Manuscript","Novel","PublicationVolume")}&&
                mime.any{it in setOf("application/zip","application/x-rar-compressed","text/plain","application/epub+zip")}->"book-inventory" to "Books"
            types.any{it in setOf("Book","ComicStory","ComicIssue","GraphicNovel","Manuscript","Novel","PublicationVolume")}&&
                mime.all{it.startsWith("image/")}->"book-image-roster-needs-specialist-qualification" to "Books"
            ext.any{it in modelExt}||facts.optString("format")=="koikatsu-card"||
                types.any{it in setOf("3DModel","Model3D")}&&mime.any{!it.startsWith("image/")}->"model-and-dependencies" to "3D Assets"
            types.any{it in setOf("3DModel","Model3D")}->"model-preview-needs-specialist-qualification" to null
            types.any{it in setOf("Audiobook","AudioBook")}||facts.optString("audioKind")=="audiobook"->"audiobook-not-audio-module" to null
            mime.all{it.startsWith("audio/")}->
                (if(media.size==1)"individual-recording" else "recording-roster") to "Audio"
            mime.all{it.startsWith("image/")}->
                (if(media.size==1)"individual-illustration-or-photo" else "image-publication-roster") to "Artworks"
            mime.any{it.startsWith("video/")}&&mime.all{it.startsWith("video/")||it.startsWith("audio/")||it.startsWith("text/")} ->
                "video-with-associated-media" to null
            mime.any{it.startsWith("image/")||it.startsWith("video/")} ->"mixed-media-set" to null
            else->"package-or-generic-original" to null
        }
        return Shape(shape.first,shape.second,media.size,mime)
    }
    fun annotate(work:NexusDownloadV11Contract.Work):NexusDownloadV11Contract.Work{
        val shape=classify(work)?:return work
        return work.copy(metadata=JSONObject(work.metadata).put("observedAcquisitionShape",shape.wire()).toString())
    }
}
