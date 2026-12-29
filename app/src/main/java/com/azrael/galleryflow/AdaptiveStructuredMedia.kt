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

    private fun mediaType(record:JSONObject):String?{
        val kinds=types(record).filter{it=="ImageObject"||it=="ImageGallery"||it=="VideoObject"}
        if(kinds.size>1||kinds.isNotEmpty()&&values(record.opt("@type")).any{it !is String})incomplete()
        return kinds.singleOrNull()
    }

    private fun slots(value:Any?):List<Any?>{
        if(value !is JSONObject||!value.has("@list"))return values(value)
        // A list wrapper is not itself an alternative original or a
        // reference to another list. Do not select one of two claims.
        if(value.keys().asSequence().any{it!="@list"&&it!="@index"})incomplete()
        val list=value.opt("@list") as? JSONArray?:incomplete()
        if(list.length()==0)incomplete()
        return values(list)
    }

    // Android's JSON reader can silently overwrite repeated object keys.
    // Check decoded names before that loss, and bound recursive parsing.
    internal fun checkShape(data:String){
        val stack=mutableListOf<MutableSet<String>?>()
        var index=0
        while(index<data.length){
            when(val ch=data[index++]){
                '"'->{
                    val start=index-1
                    while(index<data.length&&data[index]!='"'){
                        if(data[index]=='\\')index++
                        index++
                    }
                    if(index>=data.length)incomplete()
                    index++
                    val end=index
                    while(index<data.length&&data[index].isWhitespace())index++
                    if(index<data.length&&data[index]==':'){
                        val keys=stack.lastOrNull()?:incomplete()
                        val raw=data.substring(start+1,end-1)
                        val key=if('\\' !in raw)raw else
                            JSONTokener(data.substring(start,end)).nextValue() as? String?:incomplete()
                        if(!keys.add(key))incomplete()
                        index++
                    }
                }
                '[','{'->{
                    if(stack.size>=48)incomplete()
                    stack.add(if(ch=='{')hashSetOf() else null)
                }
                ']','}'->if(stack.isEmpty()||(stack.removeAt(stack.lastIndex)==null)!=(ch==']'))incomplete()
                ':','\'','/','#','=',';','\u0000'->incomplete()
            }
        }
        if(stack.isNotEmpty())incomplete()
    }

    fun read(page:String,scripts:Sequence<String>,limit:Int,
             candidate:(String,MediaKind)->AdaptiveCandidate?):Selection{
        val records=mutableListOf<JSONObject>()
        var budget=12L*200_000L // previous aggregate inspection allowance, no prefix sampling
        for(data in scripts){
            if(data.isBlank())continue
            budget-=data.length
            if(budget<0||data.length>200_000)incomplete()
            val parsed=try{
                checkShape(data)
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
        val inlineIds=hashMapOf<String,JSONObject>()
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
            if(parent is JSONObject&&parent.has("url")&&
                AdaptiveProviderUrl.resolve(page,parent.optString("url"))!=page)return false
            if(parent!=null&&fragment!=null){
                val owner=declarations[fragment]
                if(owner!=null){
                    val target=owner.singleOrNull()?:incomplete()
                    if(types(target).none{it=="WebPage"||it=="ItemPage"||it=="ImageGallery"})return false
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
                if(id!=null){
                    val previous=inlineIds.put(id,row)
                    if(declarations.containsKey(id)||previous!=null&&previous!==row)incomplete()
                }else if('#' in key&&mediaType(row)!=null)incomplete()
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
        val claims=hashMapOf<String,JSONObject>()
        var gallery:List<AdaptiveCandidate>?=null
        fun register(item:JSONObject,original:AdaptiveCandidate):String{
            val identity=AdaptiveProviderEngine.mediaIdentity(original.url)
            val previous=claims.put(identity,item)
            if(previous!=null&&previous!==item)incomplete()
            return identity
        }
        fun original(item:JSONObject,kind:MediaKind):AdaptiveCandidate{
            val raw=item.opt("contentUrl") as? String?:incomplete()
            if('#' in raw||item.has("mainEntityOfPage")&&!selected(item))incomplete()
            val result=candidate(raw,kind)?:incomplete()
            return if(kind==MediaKind.IMAGE)result.copy(advertisedWidth=item.optInt("width").takeIf{it>0})
                else result
        }
        fun accept(item:JSONObject,main:Boolean=false){
            val kind=mediaType(item)?:return
            val id=localId(item.optString("@id"))
            if(id!=null&&declarations[id].orEmpty().size>1)incomplete()
            if(main&&item.has("mainEntityOfPage")&&!selected(item))incomplete()
            if(main&&kind!="ImageGallery"&&!item.has("contentUrl"))incomplete()
            when{
                kind=="ImageGallery"->{
                    if(item.has("url")&&AdaptiveProviderUrl.resolve(page,item.optString("url"))!=page)incomplete()
                    // image often names a cover. Only fall back to it when
                    // no explicit associatedMedia sequence was published.
                    val field=if(item.has("associatedMedia"))"associatedMedia" else "image"
                    val members=slots(item.opt(field))
                    if(members.isEmpty()||members.size>limit)incomplete()
                    val declared=members.map{entry->
                        val row=resolve(entry)
                        if(mediaType(row)!="ImageObject")incomplete()
                        original(row,MediaKind.IMAGE)
                    }
                    if(declared.distinctBy{AdaptiveProviderEngine.mediaIdentity(it.url)}.size!=declared.size||
                        item.has("numberOfItems")&&item.optString("numberOfItems").toIntOrNull()!=declared.size||
                        gallery!=null&&gallery!=declared)incomplete()
                    gallery=declared
                }
                kind=="ImageObject"&&item.has("contentUrl")->{
                    val image=original(item,MediaKind.IMAGE)
                    images[register(item,image)]=image
                    if(images.size>limit)incomplete()
                }
                kind=="VideoObject"&&item.has("contentUrl")->{
                    val name=item.optString("name")
                    if(name.contains("trailer",true)||name.contains("preview",true))return
                    val video=original(item,MediaKind.VIDEO)
                    videos[register(item,video)]=video
                    if(videos.size>1)incomplete()
                }
            }
        }
        for(row in records){
            if(!selected(row))continue
            val kinds=types(row)
            if("WebPage" in kinds||"ItemPage" in kinds){
                val entities=slots(row.opt("mainEntity")).map{resolve(it)}
                val roles=entities.map(::mediaType)
                if(entities.size>1&&roles.any{it!=null}&&roles.any{it!="ImageObject"})incomplete()
                if("ImageObject" in roles){
                    if(entities.size>limit||row.has("numberOfItems")&&
                        row.optString("numberOfItems").toIntOrNull()!=entities.size)incomplete()
                    val photos=entities.map{original(it,MediaKind.IMAGE)}
                    if(photos.distinctBy{AdaptiveProviderEngine.mediaIdentity(it.url)}.size!=photos.size||
                        gallery!=null&&gallery!=photos)incomplete()
                    gallery=photos
                }
                for(entry in entities)accept(entry,main=true)
            }
            if("ImageObject" in kinds||"VideoObject" in kinds||"ImageGallery" in kinds)accept(row)
        }
        gallery?.let{declared->
            val members=declared.mapTo(hashSetOf()){AdaptiveProviderEngine.mediaIdentity(it.url)}
            if(images.keys.any{it !in members})incomplete()
        }
        return Selection(gallery?:images.values.toList(),videos.values.toList(),gallery!=null||images.size>1)
    }
}
