package com.azrael.galleryflow

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Resolve the publisher's selected JSON-LD membership, not every image or
 * video mentioned on the page. References are inert, page-local fragment
 * identifiers. No context, graph, object id or embed URL is dereferenced.
 * Every emitted contentUrl still requires the normal transport proof. */
internal object AdaptiveStructuredMedia {
    data class Selection(
        val images:List<AdaptiveCandidate> = emptyList(),
        val videos:List<AdaptiveCandidate> = emptyList(),
        val explicitGallery:Boolean=false
    )

    private fun incomplete():Nothing=throw AdapterException(
        "Selected publisher metadata is incomplete or ambiguous. Previous verified items were retained.")

    private fun values(value:Any?):List<Any?> = when(value){
        null->emptyList()
        is JSONArray->List(value.length()){value.opt(it)}
        else->listOf(value)
    }

    private fun types(record:JSONObject)=values(record.opt("@type")).mapNotNull{
        (it as? String)?.removePrefix("https://schema.org/")?.removePrefix("http://schema.org/")
    }.toSet()

    // Do not hand arbitrarily deep documents to Android's recursive JSON
    // reader, even when they fit the HTTP page budget.
    private fun checkDepth(data:String){
        var quote='\u0000'
        var escape=false
        var depth=0
        for(ch in data){
            if(quote!='\u0000'){
                if(escape)escape=false else if(ch=='\\')escape=true else if(ch==quote)quote='\u0000'
            }else when(ch){
                '"','\''->quote=ch
                '[','{'->if(++depth>48)incomplete()
                ']','}'->if(--depth<0)incomplete()
            }
        }
        if(quote!='\u0000'||depth!=0)incomplete()
    }

    fun read(page:String,scripts:Sequence<String>,limit:Int,
             candidate:(String,MediaKind)->AdaptiveCandidate?):Selection{
        val records=mutableListOf<JSONObject>()
        var budget=12L*200_000L // previous aggregate inspection allowance, no prefix sampling
        for(data in scripts){
            if(data.isBlank())continue
            budget-=data.length
            if(budget<0||data.length>200_000)incomplete()
            checkDepth(data)
            val parsed=try{
                val tokenizer=JSONTokener(data)
                tokenizer.nextValue().also{if(tokenizer.nextClean()!='\u0000')incomplete()}
            }catch(_:org.json.JSONException){incomplete()}
            for(root in values(parsed)){
                if(root !is JSONObject)continue
                records+=root
                for(node in values(root.opt("@graph"))){
                    records+=(node as? JSONObject?:incomplete())
                }
            }
        }
        if(records.isEmpty())return Selection()
        fun localId(ref:String):String?{
            val id=ref.substringAfter('#',"")
            if(id.isEmpty()||id.length>8192||id.any{it<=' '||it=='#'})return null
            if(!ref.startsWith('#')&&AdaptiveProviderUrl.resolve(page,ref)!=page)return null
            return id
        }
        val declarations=records.filter{it.has("@type")||it.has("contentUrl")||it.has("associatedMedia")||
            it.has("image")||it.has("mainEntity")}
            .mapNotNull{row->localId(row.optString("@id"))?.let{it to row}}.groupBy({it.first},{it.second})
        fun selected(row:JSONObject):Boolean{
            val parent=row.opt("mainEntityOfPage")
            val url=when(parent){
                is String->parent
                is JSONObject->parent.optString("@id").ifBlank{parent.optString("url")}
                null->row.optString("url").ifBlank{row.optString("@id")}
                else->return false
            }
            // A fragment on an unrelated ImageObject is not evidence that
            // the image is the main entity of this page.
            if(parent==null&&!row.has("url")&&'#' in url&&
                types(row).none{it=="WebPage"||it=="ItemPage"||it=="VideoObject"&&!url.startsWith('#')})
                return false
            val fragment=localId(url)
            if(parent!=null&&fragment!=null){
                if(parent is JSONObject&&parent.has("url")&&
                    AdaptiveProviderUrl.resolve(page,parent.optString("url"))!=page)return false
                val owner=declarations[fragment]
                if(owner!=null){
                    val target=owner.singleOrNull()?:incomplete()
                    if(target.has("url")&&AdaptiveProviderUrl.resolve(page,target.optString("url"))!=page)return false
                }else if(url.startsWith('#'))return false
            }
            return fragment!=null||AdaptiveProviderUrl.resolve(page,url)==page
        }
        fun resolve(value:Any?):JSONObject{
            val row=value as? JSONObject
            val key=when(value){
                is String->value
                is JSONObject->value.optString("@id")
                else->incomplete()
            }
            val id=localId(key)
            if(row!=null&&(row.has("contentUrl")||row.has("associatedMedia")||row.has("image"))){
                if(id!=null&&declarations.containsKey(id))incomplete()
                return row
            }
            if(row!=null&&(key.isBlank()||row.has("@type")&&types(row).none{
                    it=="ImageObject"||it=="ImageGallery"||it=="VideoObject"}))return row
            val target=declarations[id?:incomplete()]?.singleOrNull()?:incomplete()
            if(row!=null&&types(row).any{it !in types(target)})incomplete()
            if(target.has("mainEntityOfPage")&&!selected(target))incomplete()
            return target
        }
        val images=linkedMapOf<String,AdaptiveCandidate>()
        val videos=linkedMapOf<String,AdaptiveCandidate>()
        var gallery:List<AdaptiveCandidate>?=null
        fun original(item:JSONObject,kind:MediaKind):AdaptiveCandidate{
            val raw=item.opt("contentUrl") as? String?:incomplete()
            if('#' in raw||item.has("mainEntityOfPage")&&!selected(item))incomplete()
            val result=candidate(raw,kind)?:incomplete()
            return if(kind==MediaKind.IMAGE)result.copy(advertisedWidth=item.optInt("width").takeIf{it>0})
                else result
        }
        fun accept(item:JSONObject,main:Boolean=false){
            val kinds=types(item)
            if(main&&item.has("mainEntityOfPage")&&!selected(item))incomplete()
            if(kinds.count{it=="ImageGallery"||it=="ImageObject"||it=="VideoObject"}>1)incomplete()
            if(main&&("ImageObject" in kinds||"VideoObject" in kinds)&&!item.has("contentUrl"))incomplete()
            when{
                "ImageGallery" in kinds->{
                    // image often names a cover. Only fall back to it when
                    // no explicit associatedMedia sequence was published.
                    val field=if(item.has("associatedMedia"))"associatedMedia" else "image"
                    val members=item.opt(field)
                    val slots=values(if(members is JSONObject&&members.has("@list"))members.opt("@list") else members)
                    if(slots.isEmpty()||slots.size>limit)incomplete()
                    val declared=slots.map{entry->
                        val row=resolve(entry)
                        if("ImageObject" !in types(row))incomplete()
                        original(row,MediaKind.IMAGE)
                    }
                    if(declared.distinctBy{AdaptiveProviderEngine.mediaIdentity(it.url)}.size!=declared.size||
                        item.has("numberOfItems")&&item.optString("numberOfItems").toIntOrNull()!=declared.size||
                        gallery!=null&&gallery!=declared)incomplete()
                    gallery=declared
                }
                "ImageObject" in kinds&&item.has("contentUrl")->{
                    val image=original(item,MediaKind.IMAGE)
                    images[AdaptiveProviderEngine.mediaIdentity(image.url)]=image
                    if(images.size>limit)incomplete()
                }
                "VideoObject" in kinds&&item.has("contentUrl")->{
                    val name=item.optString("name")
                    if(name.contains("trailer",true)||name.contains("preview",true))return
                    val video=original(item,MediaKind.VIDEO)
                    videos[AdaptiveProviderEngine.mediaIdentity(video.url)]=video
                    if(videos.size>1)incomplete()
                }
            }
        }
        for(row in records){
            if(!selected(row))continue
            val kinds=types(row)
            if("WebPage" in kinds||"ItemPage" in kinds){
                val entities=values(row.opt("mainEntity")).map{resolve(it)}
                val sequence=entities.filter{"ImageObject" in types(it)}
                if(sequence.isNotEmpty()){
                    if(sequence.size>limit)incomplete()
                    val photos=sequence.map{original(it,MediaKind.IMAGE)}
                    if(photos.distinctBy{AdaptiveProviderEngine.mediaIdentity(it.url)}.size!=photos.size||
                        gallery!=null&&gallery!=photos)incomplete()
                    gallery=photos
                }
                for(entry in entities)accept(entry,main=true)
            }
            if("ImageObject" in kinds||"VideoObject" in kinds||"ImageGallery" in kinds)accept(row)
        }
        return Selection(gallery?:images.values.toList(),videos.values.toList(),gallery!=null)
    }
}
