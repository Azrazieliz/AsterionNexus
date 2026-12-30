package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveCatalogueResources
import com.azrael.galleryflow.GalleryListing
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.net.URI

/** Resolve only actual in-document publisher JSON-LD reference edges from
 * the exact selected work. A graph identifier is not a downloadable URL,
 * and a same-page fragment is never itself authority to select a graph node.
 * No remote graph/context expansion or arbitrary related-work traversal. */
internal object NexusDownloadV11AttachmentGraph{
    private val media=setOf("ImageObject","VideoObject","AudioObject","MediaObject","DigitalDocument")
    private val primaryEdges=setOf("hasPart","associatedMedia","encoding")
    private val knownEdges=primaryEdges+setOf("mainEntity","track","itemListElement","item")
    private sealed interface Step
    private data class Enter(val raw:Any,val nested:Boolean,val main:Boolean,val accept:(JSONObject)->Unit):Step
    private data class Leave(val id:String?):Step
    data class Resolution(val rows:List<JSONObject>,val unresolved:Set<String>,val resolved:Set<String>,val contradictory:Boolean){
        val incomplete get()=contradictory||unresolved.any{it !in resolved}
    }
    private fun text(row:JSONObject,key:String)=row.opt(key)?.takeIf{it!=JSONObject.NULL&&it !is JSONArray&&it !is JSONObject}
        ?.toString()?.trim()?.takeIf{it.isNotEmpty()&&it!="null"}
    private fun values(value:Any?):List<Any>{
        val out=mutableListOf<Any>()
        val pending=java.util.ArrayDeque<Any>()
        if(value!=null&&value!=JSONObject.NULL)pending.add(value)
        while(pending.isNotEmpty()){
            val item=pending.removeLast()
            when(item){
                is JSONArray->for(i in item.length()-1 downTo 0){
                    item.opt(i)?.takeIf{it!=JSONObject.NULL}?.let(pending::add)
                }
                is JSONObject->if(item.has("@list"))item.opt("@list")?.takeIf{it!=JSONObject.NULL}?.let(pending::add)else out+=item
                else->out+=item
            }
            AdaptiveCatalogueResources.check(0L,pending.size.toLong())
        }
        return out
    }
    private fun typeValues(o:JSONObject):Set<String> = values(o.opt("@type")).mapNotNull{(it as? String)?.substringAfterLast('/')?.substringAfterLast('#')}.toSet()
    private fun referenceOnly(o:JSONObject)=o.has("@id")&&o.keys().asSequence().all{it=="@id"||it=="@type"}
    /** Preserve the fragment of an actual graph identifier. The transport's
     * normalized HTTPS parser intentionally strips it and cannot be used
     * alone for graph identity. A reference never causes a network request. */
    private fun id(page:String,raw:String?):String?{
        if(raw.isNullOrBlank()||raw.any{it.isISOControl()||it=='\\'}||raw.startsWith("_:"))return null
        val absolute=runCatching{URI(page).resolve(URI(raw))}.getOrNull()?:return null
        val normalized=AdaptiveProviderUrl.parse(absolute.toASCIIString())?.toString()?:return null
        if(!GalleryListing.retainable(normalized))return null
        return normalized+(absolute.rawFragment?.let{"#"+it}?: "")
    }
    private fun url(page:String,raw:String?):String?{
        val identity=id(page,raw)?:return null
        return identity.takeUnless{'#' in it}
    }
    private fun contentLocator(page:String,raw:String?):String?{
        if(raw.isNullOrBlank())return null
        val absolute=runCatching{URI(page).resolve(URI(raw))}.getOrNull()?:return null
        if(absolute.rawFragment!=null)return null
        return AdaptiveProviderUrl.parse(absolute.toASCIIString())?.toString()
    }
    private fun exact(doc:Document,row:JSONObject):Boolean{
        val declared=text(row,"url")?:text(row,"@id")?:return false
        return url(doc.location(),declared)?.let{AdaptiveProviderUrl.sameSelection(doc.location(),it)}==true
    }
    private fun fields(o:JSONObject)=o.keys().asSequence().toList()
    private fun shallow(o:JSONObject)=JSONObject().also{out->
        for(k in fields(o))if(k!="@graph"&&k !in knownEdges)out.put(k,o.opt(k))
    }
    private fun sameValue(a:Any?,b:Any?):Boolean{
        if(a===b)return true
        if(a==null||b==null)return false
        val pending=java.util.ArrayDeque<Pair<Any,Any>>()
        pending.add(a to b)
        while(pending.isNotEmpty()){
            val (left,right)=pending.removeLast()
            when{
                left is JSONObject&&right is JSONObject->{
                    val keys=fields(left).toSet()
                    if(keys!=fields(right).toSet())return false
                    for(k in keys)pending.add((left.opt(k)?:JSONObject.NULL) to (right.opt(k)?:JSONObject.NULL))
                }
                left is JSONArray&&right is JSONArray->{
                    if(left.length()!=right.length())return false
                    for(i in 0 until left.length())pending.add((left.opt(i)?:JSONObject.NULL) to (right.opt(i)?:JSONObject.NULL))
                }
                left is JSONObject||left is JSONArray||right is JSONObject||right is JSONArray->return false
                left!=right->return false
            }
            AdaptiveCatalogueResources.check(0L,pending.size.toLong())
        }
        return true
    }
    /** Only attachment relationships, and only actual MusicAlbum/Playlist
     * tracks or ItemList wrappers reached through those relationships.
     * Root ItemLists remain catalogue navigation, not selected media. */
    private fun edges(row:JSONObject,nested:Boolean,main:Boolean):List<String>{
        val types=typeValues(row)
        val edges=primaryEdges.toMutableList()
        if(main)edges+="mainEntity"
        if(types.any{it in setOf("MusicAlbum","MusicPlaylist")})edges+="track"
        if(nested&&"ItemList" in types)edges+="itemListElement"
        if(nested&&"ListItem" in types)edges+="item"
        return edges.filter(row::has)
    }
    fun children(row:JSONObject,nested:Boolean):List<JSONObject> = edges(row,nested,false).flatMap{key->
        values(row.opt(key)).filterIsInstance<JSONObject>()
    }
    fun resolve(doc:Document,all:List<JSONObject>):Resolution{
        val roots=mutableListOf<JSONObject>()
        val seenRoots=java.util.IdentityHashMap<JSONObject,Boolean>()
        val top=java.util.ArrayDeque<JSONObject>()
        for(row in all.asReversed())top.add(row)
        while(top.isNotEmpty()){
            val row=top.removeLast()
            if(seenRoots.put(row,true)!=null)continue
            roots+=row
            for(child in values(row.opt("@graph")).filterIsInstance<JSONObject>().asReversed())top.add(child)
            AdaptiveCatalogueResources.check(0L,top.size.toLong())
        }
        // Inline definitions can be named by a second exact attachment
        // edge. Index their actual declared objects, but never elevate
        // nested entities into directly selected roots.
        val definitions=linkedMapOf<String,MutableList<JSONObject>>()
        val indexed=java.util.IdentityHashMap<JSONObject,Boolean>()
        val index=java.util.ArrayDeque<JSONObject>()
        for(row in roots.asReversed())index.add(row)
        while(index.isNotEmpty()){
            val row=index.removeLast()
            if(indexed.put(row,true)!=null)continue
            val key=id(doc.location(),text(row,"@id"))
            if(key!=null&&!referenceOnly(row))definitions.getOrPut(key){mutableListOf()}.add(row)
            for(field in knownEdges)for(child in values(row.opt(field)).filterIsInstance<JSONObject>())index.add(child)
            AdaptiveCatalogueResources.check(0L,index.size.toLong())
        }
        val missing=linkedSetOf<String>();val resolved=linkedSetOf<String>()
        var contradictory=false
        val joined=hashMapOf<String,JSONObject?>()
        fun definition(key:String):JSONObject?{
            if(joined.containsKey(key))return joined[key]
            val alternatives=definitions[key].orEmpty()
            if(alternatives.size<=1)return alternatives.singleOrNull().also{joined[key]=it}
            val merged=JSONObject().put("@id",text(alternatives.first(),"@id"))
            for(candidate in alternatives)for(field in fields(candidate)){
                if(field=="@id")continue
                if(merged.has(field)&&!sameValue(merged.opt(field),candidate.opt(field))){
                    contradictory=true;joined[key]=null;return null
                }
                merged.put(field,candidate.opt(field))
            }
            joined[key]=merged;return merged
        }
        fun material(raw:Any):Pair<JSONObject,String?>?{
            val inline=raw as? JSONObject
            val key=id(doc.location(),if(inline==null)raw as? String else text(inline,"@id"))
            if(inline==null&&key==null){contradictory=true;return null}
            val definition=key?.let(::definition)
            if(key!=null&&definitions[key].orEmpty().isNotEmpty()&&definition==null){
                missing+=key;return null
            }
            if(inline==null||referenceOnly(inline)){
                if(definition==null){if(key!=null)missing+=key else contradictory=true;return null}
                // A typed reference must not contradict the actual graph
                // definition it names; graph identifiers stay exact.
                if(inline!=null&&typeValues(inline).isNotEmpty()&&!typeValues(definition).containsAll(typeValues(inline))){
                    contradictory=true;return null
                }
                resolved+=checkNotNull(key)
                return definition to key
            }
            if(definition==null||definition===inline)return inline to key
            // Explicit partial inline declarations may complement the
            // exact same defined node, but never override its existing facts.
            val merged=JSONObject()
            for(k in fields(definition))merged.put(k,definition.opt(k))
            for(k in fields(inline)){
                if(k=="@id")continue
                if(merged.has(k)&&!sameValue(merged.opt(k),inline.opt(k))){contradictory=true;return null}
                merged.put(k,inline.opt(k))
            }
            resolved+=checkNotNull(key)
            return merged to key
        }
        fun expand(raw:JSONObject):JSONObject?{
            var result:JSONObject?=null
            val pending=java.util.ArrayDeque<Step>()
            val active=hashSetOf<String>()
            pending.add(Enter(raw,false,true){result=it})
            while(pending.isNotEmpty()){
                AdaptiveCatalogueResources.check(0L,pending.size.toLong())
                when(val step=pending.removeLast()){
                    is Leave->step.id?.let(active::remove)
                    is Enter->{
                        val (row,key)=material(step.raw)?:continue
                        if(key!=null&&!active.add(key)){contradictory=true;continue}
                        val out=shallow(row)
                        val content=row.opt("contentUrl")
                        val mediaNode=typeValues(row).any{it in media}
                        if(content!=null&&content!=JSONObject.NULL){
                            val items=values(content)
                            val urls=items.map{value->
                                contentLocator(doc.location(),when(value){
                                    is String->value
                                    is JSONObject->text(value,"@id")?:text(value,"url")
                                    else->null
                                })
                            }.distinct()
                            val actual=urls.singleOrNull()
                            if(actual==null){if(mediaNode)contradictory=true}
                            else out.put("contentUrl",actual)
                        }else if(mediaNode&&step.nested&&!step.main&&edges(row,true,false).isEmpty()){
                            // A typed declared attachment without either
                            // original bytes or an explicit encoding/part is
                            // incomplete; do not certify its siblings alone.
                            if(key!=null){missing+=key;resolved.remove(key)}else contradictory=true
                        }
                        step.accept(out)
                        pending.add(Leave(key))
                        val children=mutableListOf<Enter>()
                        for(field in edges(row,step.nested,step.main)){
                            val actual=row.opt(field);val items=values(actual)
                            val asList=actual is JSONArray||actual is JSONObject&&actual.has("@list")
                            if(asList){
                                val arr=JSONArray();out.put(field,arr)
                                for(item in items)children+=Enter(item,true,field=="mainEntity"){arr.put(it)}
                            }else for(item in items)children+=Enter(item,true,field=="mainEntity"){out.put(field,it)}
                        }
                        for(child in children.asReversed())pending.add(child)
                    }
                }
            }
            return result
        }
        val direct=roots.filter{exact(doc,it)}
        val picked=if(direct.isNotEmpty())direct else roots.filter{row->
            typeValues(row).any{it in media||it=="ImageGallery"}&&
                (text(row,"url")==null||text(row,"url")?.let{u->url(doc.location(),u)?.let{AdaptiveProviderUrl.sameSelection(doc.location(),it)}}==true)
        }.singleOrNull()?.let(::listOf).orEmpty()
        val output=mutableListOf<JSONObject>()
        for(raw in picked){
            val selected=expand(raw)?:continue
            val described=values(selected.opt("mainEntity")).filterIsInstance<JSONObject>()
            if(typeValues(selected).any{it in setOf("WebPage","ItemPage","CollectionPage")}&&described.size==1)
                output+=described
            output+=selected
            if(described.size!=1||typeValues(selected).none{it in setOf("WebPage","ItemPage","CollectionPage")})output+=described
        }
        return Resolution(output,missing,resolved,contradictory)
    }
}
