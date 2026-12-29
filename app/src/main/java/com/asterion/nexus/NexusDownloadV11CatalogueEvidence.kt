package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveStructuredMedia
import com.azrael.galleryflow.GalleryListing
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document

/** Separate a selected publisher list from arbitrary JSON-LD elsewhere
 * on the same page. Its items, total and next relation have different
 * authority: an otherwise unscoped single direct roster can supply real
 * card candidates, but cannot prove exhaustive registered coverage. */
internal object NexusDownloadV11CatalogueEvidence {
    private const val EXCLUDED="header,nav,footer,aside,.related,.recommendations,.recommended,.advertisement,.ads,[data-ad],.carousel,.preview,.trailer,.teaser,[hidden]"
    private val pageTypes=setOf("CollectionPage","SearchResultsPage","WebPage","ItemPage","ProfilePage","ImageGallery")
    data class Evidence(val rows:List<JSONObject>,val counts:Set<Long>,val exactEmpty:Boolean,
                        val navigationEntities:List<JSONObject>,val scoped:Boolean,val contradictory:Boolean)
    private val cache=java.util.WeakHashMap<Document,Evidence>()
    fun observe(doc:Document):Evidence{
        synchronized(cache){cache[doc]?.let{return it}}
        val result=read(doc)
        synchronized(cache){cache[doc]=result}
        return result
    }
    private fun values(raw:Any?):List<Any> = when(raw){
        null,JSONObject.NULL->emptyList()
        is JSONArray->List(raw.length()){raw.opt(it)?:JSONObject.NULL}
        else->listOf(raw)
    }
    private fun types(row:JSONObject)=values(row.opt("@type")).mapNotNull{(it as? String)?.substringAfterLast('/')?.substringAfterLast('#')}.toSet()
    private fun scalar(row:JSONObject,key:String)= (row.opt(key) as? String)?.trim()?.takeIf(String::isNotBlank)
    private fun references(raw:Any?):List<String> = values(raw).flatMap{
        when(it){is String->listOf(it);is JSONObject->listOfNotNull(scalar(it,"url"),scalar(it,"@id"));else->emptyList()}
    }
    private fun read(doc:Document):Evidence{
        val at=doc.location()
        fun exact(raw:String):Boolean{
            if('#' in raw)return false
            return AdaptiveProviderUrl.resolve(at,raw)?.let{GalleryListing.retainable(it)&&AdaptiveProviderUrl.sameSelection(at,it)}==true
        }
        fun localId(raw:String):String?{
            val frag=raw.substringAfter('#',"");if(frag.isBlank()||frag.any{it<=' '||it=='#'})return null
            return frag.takeIf{raw.startsWith('#')||exact(raw.substringBefore('#'))}
        }
        val direct=ArrayList<JSONObject>();val all=ArrayList<JSONObject>()
        var malformed=false
        for(script in doc.select("script[type=application/ld+json]")){
            if(script.closest(EXCLUDED)!=null)continue
            val raw=script.data().ifBlank{script.html()}.trim()
            if(raw.isBlank())continue
            val decoded=try{
                AdaptiveStructuredMedia.checkShape(raw)
                val t=JSONTokener(raw);val value=t.nextValue();require(t.nextClean()=='\u0000');value
            }catch(_:Exception){malformed=true;continue}
            for(root in values(decoded))if(root is JSONObject){
                direct+=root;all+=root
                all+=values(root.opt("@graph")).mapNotNull{it as? JSONObject}
            }
        }
        val named=all.mapNotNull{row->scalar(row,"@id")?.let(::localId)?.let{it to row}}.groupBy({it.first},{it.second})
        fun resolve(raw:Any):JSONObject?{
            if(raw is String){
                val id=localId(raw)
                if(id!=null)return named[id]?.singleOrNull()
                return JSONObject().put("url",raw)
            }
            val row=raw as? JSONObject?:return null
            val id=scalar(row,"@id")?.let(::localId)
            // A page-local pointer without its actual selected entity must
            // never be mistaken for the enclosing page's own URL.
            if(id!=null&&row.keys().asSequence().all{it in setOf("@id","@type")}){
                val entity=named[id]?.singleOrNull()?:return null
                if(types(row).any{it !in types(entity)})return null
                return entity
            }
            if(id!=null&&named[id].orEmpty().any{it!==row&&it.toString()!=row.toString()})return null
            return row
        }
        fun pageScoped(row:JSONObject):Boolean{
            val rawUrl=references(row.opt("url"))
            if(rawUrl.isNotEmpty())return rawUrl.all(::exact)
            val id=scalar(row,"@id")?:return false
            return exact(id)
        }
        val pages=all.filter{types(it).any(pageTypes::contains)&&pageScoped(it)}
        val pageIds=pages.mapNotNull{scalar(it,"@id")?.let(::localId)}.toSet()
        fun selectedOwner(raw:String)=exact(raw)||localId(raw)?.let{it in pageIds}==true
        fun listAuthority(row:JSONObject):Boolean{
            val urls=references(row.opt("url"));val owners=references(row.opt("mainEntityOfPage"))
            if(row.has("url")&&urls.isEmpty()||row.has("mainEntityOfPage")&&owners.isEmpty()||
                urls.any{!exact(it)}||owners.any{!selectedOwner(it)})return false
            if(urls.isNotEmpty()||owners.isNotEmpty())return true
            return scalar(row,"@id")?.let(::exact)==true
        }
        fun compatibleMainEntity(row:JSONObject):Boolean{
            val urls=references(row.opt("url"));val owners=references(row.opt("mainEntityOfPage"))
            return (!row.has("url")||urls.isNotEmpty())&&(!row.has("mainEntityOfPage")||owners.isNotEmpty())&&
                urls.all(::exact)&&owners.all(::selectedOwner)
        }
        val mainEntities=pages.flatMap{page->values(page.opt("mainEntity")).mapNotNull(::resolve)}
        var contradictory=false
        val mainLists=mainEntities.filter{"ItemList" in types(it)}
        if(mainLists.any{!compatibleMainEntity(it)})contradictory=true
        val selected=(all.filter{"ItemList" in types(it)&&listAuthority(it)}+mainLists.filter(::compatibleMainEntity))
            .distinctBy{it.toString()}
        if(selected.any{row->scalar(row,"@id")?.let(::localId)?.let{id->named[id].orEmpty().distinctBy{it.toString()}.size>1}==true})contradictory=true
        // A sole direct ItemList with no binding can still supply ordinary
        // published candidate rows, not a count or navigation authority. A
        // graph-only/unrelated/explicitly different list is not that case.
        val unbound=direct.filter{row->"ItemList" in types(row)&&!row.has("url")&&!row.has("mainEntityOfPage")&&
            scalar(row,"@id")?.let{localId(it)!=null}!=false}.distinctBy{it.toString()}
        val roster=selected.ifEmpty{unbound.singleOrNull()?.let(::listOf).orEmpty()}
        val entries=ArrayList<JSONObject>();val counts=linkedSetOf<Long>();var exactEmpty=selected.isNotEmpty()
        for(list in roster){
            val items=list.opt("itemListElement")
            val actual=if(items is JSONObject&&items.has("@list")){
                if(items.keys().asSequence().any{it!="@list"&&it!="@index"}||items.opt("@list") !is JSONArray){contradictory=true;emptyList()}
                else values(items.opt("@list"))
            }else values(items)
            for(raw in actual){
                val wrapper=raw as? JSONObject
                val value=if(wrapper?.has("item")==true)wrapper.opt("item")?:JSONObject.NULL else raw
                val item=resolve(value)
                if(item==null){contradictory=true;continue}
                // Preserve genuine ListItem labels/locator fallbacks without
                // overwriting the selected target or its typed descriptor.
                val missing=if(wrapper!=null&&wrapper!==item)listOf("name","url","identifier","thumbnailUrl").filter{!item.has(it)&&wrapper.has(it)}else emptyList()
                entries+=if(missing.isEmpty())item else JSONObject(item.toString()).also{row->
                    for(field in missing)row.put(field,wrapper!!.get(field))
                }
            }
            if(selected.isNotEmpty()){
                val count=list.opt("numberOfItems")?.toString()?.toLongOrNull()?.takeIf{it>=0}
                if(list.has("numberOfItems")&&count==null||count!=null&&count<actual.size.toLong())contradictory=true
                count?.let(counts::add)
                exactEmpty=exactEmpty&&count==0L&&actual.isEmpty()
            }
        }
        if(counts.size>1)contradictory=true
        // Exact page and mainEntity media may provide their own typed next
        // relation. Lists not selected above never contribute navigation.
        val navigation=(pages+selected+mainEntities.filter{"ItemList" !in types(it)&&types(it).any(pageTypes::contains)&&compatibleMainEntity(it)})
            .distinctBy{it.toString()}
        val trustworthy=!contradictory&&!malformed
        return Evidence(entries,if(trustworthy)counts else emptySet(),exactEmpty&&trustworthy,
            if(trustworthy)navigation else emptyList(),selected.isNotEmpty(),contradictory)
    }
}
