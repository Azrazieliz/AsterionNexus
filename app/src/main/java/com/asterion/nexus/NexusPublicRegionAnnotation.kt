package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * Ordinary W3C Web Annotation localized metadata. This is unsigned
 * publisher-source attribution, not an evaluator attestation. Only an
 * explicitly attached Annotation, one exact media fragment and a typed
 * concept/property body are eligible. Text captions/tags, unlocated
 * concept links and missing labels never supply negative or visual truth.
 */
internal object NexusPublicRegionAnnotation {
    const val FIELD="publicLocalRegionAnnotations"
    private const val SCHEMA="nexus.public-local-region-annotation/1"
    private val p=NexusCorpusProtocol
    private fun list(v:Any?):List<Any> = when(v){
        is JSONArray->(0 until v.length()).flatMap{list(v.opt(it))}
        is JSONObject,is String->listOf(v)
        else->emptyList()
    }
    private fun url(value:String,media:Boolean=false):String?=runCatching{
        val u=URI(value)
        if(u.scheme!="https"||u.host==null||u.userInfo!=null||media&&u.fragment!=null||u.port !in setOf(-1,443))return@runCatching null
        u.toASCIIString()
    }.getOrNull()
    private fun id(row:JSONObject)=listOf(row.optString("id"),row.optString("@id")).filter(String::isNotBlank).distinct().singleOrNull()
    private fun type(row:JSONObject,short:String,full:String):Boolean {
        val types=list(row.opt("type"))+list(row.opt("@type"))
        return types.any{it==short||it==full}
    }
    private fun oa(value:String)=value.substringAfterLast('#').substringAfterLast('/')
    private fun numeric(s:Any?):Long?=when(s){
        is Number->s.toLong().takeIf{it>0&&it.toDouble()==s.toDouble()}
        is String->s.toLongOrNull()?.takeIf{it>0}
        else->null
    }
    private fun pixels(v:String):List<Long>?{
        val match=Regex("xywh=(?:pixel:)?([0-9]+),([0-9]+),([0-9]+),([0-9]+)").matchEntire(v)?:return null
        val values=match.groupValues.drop(1).map{it.toLongOrNull()?:return null}
        return values.takeIf{it[2]>0&&it[3]>0}
    }
    private fun text(row:JSONObject):String?=listOf(row.opt("name"),row.opt("label"),row.opt("prefLabel"))
        .filterIsInstance<String>().filter{it.isNotBlank()&&it.none(Char::isISOControl)}.distinct().singleOrNull()
    private fun bodyValue(row:JSONObject):String?=listOf(row.opt("description"),row.opt("definition"))
        .filterIsInstance<String>().filter{it.isNotBlank()&&it.none(Char::isISOControl)}.distinct().singleOrNull()
    data class Source(val wire:JSONObject){
        val concept get()=wire.getString("concept")
        val name get()=wire.getString("name")
        val positive get()=wire.getBoolean("positive")
        val annotation get()=wire.getString("annotation")
        val creator get()=wire.getString("creator")
        val source get()=wire.getString("sourceUrl")
        val digest get()=p.digest(wire)
        val bounds get()=wire.getJSONArray("bounds")
        val extent get()=wire.getJSONArray("extent")
    }
    /** OA JSON-LD materialized graph references resolve only an exact ID
     * directly named by the selected ImageObject. No walk of arbitrary
     * recommendation graphs or external documents. */
    fun extract(selected:List<JSONObject>,graph:List<JSONObject>):JSONArray?{
        val image=selected.filter{type(it,"ImageObject","https://schema.org/ImageObject")||
            type(it,"ImageObject","http://schema.org/ImageObject")}.singleOrNull()?:return null
        val content=url(image.optString("contentUrl"),true)?:return null
        val width=numeric(image.opt("width"))?:return null;val height=numeric(image.opt("height"))?:return null
        val declared=image.optString("sha256").takeIf(String::isNotBlank)
        if(declared!=null&&!p.sha.matches(declared.lowercase()))return null
        fun resolve(v:Any):JSONObject?{
            if(v is JSONObject&&v.length()>1)return v
            val key=(if(v is JSONObject)id(v) else v as? String)?:return null
            return graph.filter{id(it)==key}.distinctBy(p::digest).singleOrNull()
        }
        val actual=mutableListOf<JSONObject>()
        for(link in list(image.opt("subjectOf"))){
            val a=resolve(link)?:continue
            if(!type(a,"Annotation","http://www.w3.org/ns/oa#Annotation"))continue
            val explicitlyOa=(list(a.opt("type"))+list(a.opt("@type"))).contains("http://www.w3.org/ns/oa#Annotation")||
                list(a.opt("@context")).any{it=="http://www.w3.org/ns/anno.jsonld"||it=="https://www.w3.org/ns/anno.jsonld"}
            if(!explicitlyOa)continue
            val annotation=id(a)?.let{url(it)}?:continue
            val creator=list(a.opt("creator")).singleOrNull()?.let{v->if(v is JSONObject)id(v) else v as? String}?.let{url(it)}?:continue
            val motivation=list(a.opt("motivation")).singleOrNull()?.let{it as? String}?.let(::oa)?:continue
            val target=list(a.opt("target")).singleOrNull()?.let(::resolve)?:continue
            if(!type(target,"SpecificResource","http://www.w3.org/ns/oa#SpecificResource"))continue
            val source=list(target.opt("source")).singleOrNull()?.let{v->if(v is JSONObject)id(v) else v as? String}?.let{url(it,true)}?:continue
            if(source!=content)continue
            val selector=list(target.opt("selector")).singleOrNull()?.let(::resolve)?:continue
            if(!type(selector,"FragmentSelector","http://www.w3.org/ns/oa#FragmentSelector"))continue
            if(selector.has("conformsTo")&&selector.optString("conformsTo")!="http://www.w3.org/TR/media-frags/"&&
                selector.optString("conformsTo")!="https://www.w3.org/TR/media-frags/")continue
            val bounds=pixels(selector.optString("value"))?:continue
            val (x,y,w,h)=bounds
            if(x>width-w||y>height-h||x==0L&&y==0L&&w==width&&h==height)continue
            val body=list(a.opt("body")).singleOrNull()?.let(::resolve)?:continue
            val purposes=list(body.opt("purpose"))
            if(purposes.isNotEmpty()&&purposes.any{it !is String||oa(it)!=motivation})continue
            val concept:String;val positive:Boolean
            if(motivation=="tagging"&&(type(body,"DefinedTerm","https://schema.org/DefinedTerm")||
                    type(body,"Concept","http://www.w3.org/2004/02/skos/core#Concept")||
                    type(body,"SemanticTag","http://www.w3.org/ns/oa#SemanticTag"))){
                concept=id(body)?.let{url(it)}?:continue;positive=true
            }else if(motivation in setOf("describing","assessing")&&type(body,"PropertyValue","https://schema.org/PropertyValue")){
                // Explicit Boolean property assertion on that *localized*
                // target is the only unsigned negative form admitted here.
                concept=body.optString("propertyID").let{url(it)}?:continue
                positive=body.opt("value") as? Boolean?:continue
            }else continue
            val name=text(body)?:continue
            val row=JSONObject().put("schema",SCHEMA).put("annotation",annotation).put("creator",creator)
                .put("concept",concept).put("name",name).put("definition",bodyValue(body)?:JSONObject.NULL)
                .put("sourceUrl",source).put("extent",JSONArray(listOf(height,width))).put("bounds",JSONArray(bounds))
                .put("positive",positive).put("motivation",motivation).put("sourceMetadataDigest",p.digest(a))
                .put("sourceConceptDigest",p.digest(body))
            declared?.let{row.put("publisherSha256",it.lowercase())}
            actual.add(row)
        }
        return JSONArray(actual.distinctBy(p::digest)).takeIf{it.length()>0}
    }
    fun parse(row:JSONObject,publisher:String,memberUrl:String,sha:String,extent:JSONArray):Source?=runCatching{
        require(row.getString("schema")==SCHEMA&&row.getString("sourceUrl")==memberUrl&&
            url(memberUrl,true)==memberUrl&&row.getJSONArray("extent").toString()==extent.toString()&&
            NexusPublicIdentityLead.publisher(row.getString("annotation"))==publisher&&url(row.getString("creator"))!=null&&
            url(row.getString("concept"))!=null&&row.getString("name").isNotBlank()&&row.get("positive") is Boolean&&
            p.sha.matches(row.getString("sourceMetadataDigest"))&&p.sha.matches(row.getString("sourceConceptDigest")))
        if(row.has("publisherSha256"))require(row.getString("publisherSha256")==sha)
        val b=row.getJSONArray("bounds");require(b.length()==4&&extent.length()==2)
        val h=extent.getLong(0);val w=extent.getLong(1);val x=b.getLong(0);val y=b.getLong(1);val rw=b.getLong(2);val rh=b.getLong(3)
        require(h>0&&w>0&&x>=0&&y>=0&&rw>0&&rh>0&&x<=w-rw&&y<=h-rh&& !(x==0L&&y==0L&&rw==w&&rh==h))
        Source(p.copy(row))
    }.getOrNull()
    fun contains(bounds:JSONArray,patch:JSONArray):Boolean=runCatching{
        require(bounds.length()==4&&patch.length()==4)
        val (x,y,w,h)=(0..3).map(bounds::getLong);val (a,b,c,d)=(0..3).map(patch::getLong)
        x>=0&&y>=0&&w>0&&h>0&&a>=x&&b>=y&&c>0&&d>0&&a<=Math.addExact(x,w)-c&&b<=Math.addExact(y,h)-d
    }.getOrDefault(false)
}
