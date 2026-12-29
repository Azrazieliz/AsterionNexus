package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import kotlin.math.*

/** Source separation for working Character references. A private hashed
 * source identity is not inferred from a page title, filename, tag, or host.
 * Low resolution comparison only detects possible shared depictions;
 * failure to find an overlap is not independent authorship assurance. */
internal object NexusDepictionIndependence {
    private val p=NexusCorpusProtocol
    const val FIELD="attributedDepictionLineage"
    data class Lineage(val works:Set<String>,val creators:Set<String>,val canonicalCreators:Set<String> = emptySet()){
        fun wire()=JSONObject().put("schema","nexus.attributed-depiction-lineage/1")
            .put("works",JSONArray(works.sorted())).put("creators",JSONArray(creators.sorted()))
            .put("canonicalCreators",JSONArray(canonicalCreators.sorted()))
    }
    private fun url(value:String):String?=runCatching{
        val uri=URI(value)
        if(uri.scheme!="https"||uri.host.isNullOrBlank()||uri.userInfo!=null||uri.query!=null||uri.fragment!=null||
            uri.port !in setOf(-1,443)||uri.path.isNullOrBlank()||uri.path=="/")return@runCatching null
        URI("https",uri.host.lowercase(java.util.Locale.ROOT),uri.path.trimEnd('/'),null).normalize().toASCIIString()
    }.getOrNull()
    private fun values(v:Any?):List<Any> = when(v){
        is JSONArray->(0 until v.length()).flatMap{values(v.opt(it))}
        is JSONObject,is String->listOf(v)
        else->emptyList()
    }
    private fun addresses(v:Any?):Set<String> = values(v).mapNotNull{value->
        url(if(value is JSONObject)value.optString("@id").ifBlank{value.optString("url")} else value as String)
    }.toSet()
    private fun images(selected:List<JSONObject>)=selected.filter{row->values(row.opt("@type")).filterIsInstance<String>()
        .any{it.substringAfterLast('/').substringAfterLast('#')=="ImageObject"}}
    /** Only explicit main artwork page/sameAs and creator identity can
     * anchor lineage. Image/CDN IDs alone do not prove an original work. */
    fun extract(selected:List<JSONObject>):Lineage?{
        val image=images(selected).singleOrNull()?:return null
        val creatorRows=(values(image.opt("creator"))+values(image.opt("author"))).filterIsInstance<JSONObject>()
        if(creatorRows.isEmpty())return null
        val creators=creatorRows.flatMap{row->addresses(row.opt("@id"))+addresses(row.opt("sameAs"))+addresses(row.opt("url"))}.toSet()
        val roots=addresses(image.opt("mainEntityOfPage"))+addresses(image.opt("sameAs"))
        if(creators.isEmpty()||roots.isEmpty()||roots.any{it in creators})return null
        val canonical=creators.mapNotNull{address->
            val uri=URI(address)
            if(uri.host in setOf("www.wikidata.org","wikidata.org")&&uri.path.matches(Regex("/(?:wiki|entity)/Q[1-9][0-9]{0,19}")))
                uri.path.substringAfterLast('/') else null
        }.map{p.digest("wikidata-creator:"+it)}.toSet()
        return Lineage(roots.map(p::digest).toSet(),creators.map(p::digest).toSet(),canonical)
    }
    fun parse(row:JSONObject):Lineage?=runCatching{
        val v=row.optJSONObject(FIELD)?:return@runCatching null
        if(v.getString("schema")!="nexus.attributed-depiction-lineage/1")return@runCatching null
        fun keys(name:String):Set<String>{val a=v.getJSONArray(name);return (0 until a.length()).map(a::getString).toSet().also{
            require(it.isNotEmpty()&&it.size==a.length()&&it.all(p.sha::matches))
        }}
        val canonical=v.optJSONArray("canonicalCreators")?.let{a->(0 until a.length()).map(a::getString).toSet().also{
            require(it.size==a.length()&&it.all(p.sha::matches))
        }}.orEmpty()
        Lineage(keys("works"),keys("creators"),canonical).also{require(it.works.intersect(it.creators).isEmpty())}
    }.getOrNull()
    fun different(a:Lineage?,b:Lineage?):Boolean=a!=null&&b!=null&&a.works.intersect(b.works).isEmpty()&&
        // Separately named platform handles alone may be the same creator.
        // Require an explicit common creator identity or two actual public
        // canonical creator links, not a guessed alias resolution.
        (a.creators.intersect(b.creators).isNotEmpty()||a.canonicalCreators.isNotEmpty()&&b.canonicalCreators.isNotEmpty())
    /** Exact 64x64 native-source detail projection reduced to a disposable
     * luminance descriptor, not the original. Preserve hashes/provenance
     * separately to make this comparison source-bound. */
    fun signature(rgba:String):String {
        require(rgba.length==64*64*8)
        return buildString(64*64*2){
            for(i in 0 until 64*64){
                val j=i*8
                val r=rgba.substring(j,j+2).toInt(16);val g=rgba.substring(j+2,j+4).toInt(16);val b=rgba.substring(j+4,j+6).toInt(16)
                val a=rgba.substring(j+6,j+8).toInt(16)/255.0
                val v=((0.299*r+0.587*g+0.114*b)*a+255.0*(1.0-a)).roundToInt().coerceIn(0,255)
                append("0123456789abcdef"[v ushr 4]);append("0123456789abcdef"[v and 15])
            }
        }
    }
    private fun samples(value:String):DoubleArray {
        require(value.length==8192)
        return DoubleArray(4096){value.substring(it*2,it*2+2).toInt(16)/255.0}
    }
    private fun sample(a:DoubleArray,x:Double,y:Double):Double{
        val u=x.coerceIn(0.0,63.0);val v=y.coerceIn(0.0,63.0)
        val i=floor(u).toInt();val j=floor(v).toInt();val du=u-i;val dv=v-j
        val k=min(63,i+1);val l=min(63,j+1)
        return (a[j*64+i]*(1-du)+a[j*64+k]*du)*(1-dv)+(a[l*64+i]*(1-du)+a[l*64+k]*du)*dv
    }
    private fun patch(a:DoubleArray,left:Int,top:Int,w:Int,h:Int,mirror:Boolean):DoubleArray=
        DoubleArray(64){i->val x=if(mirror)7-i%8 else i%8
            sample(a,left+(x+.5)*w/8.0-.5,top+(i/8+.5)*h/8.0-.5)}
    private fun centered(a:DoubleArray):DoubleArray?{
        val mean=a.average();val b=DoubleArray(a.size){a[it]-mean}
        val norm=sqrt(b.sumOf{it*it})
        return if(norm<0.24)null else DoubleArray(a.size){b[it]/norm}
    }
    private fun offsets(extent:Int):List<Int> =(0..64-extent step 3).toList().let{it+listOf(64-extent).filterNot(it::contains)}
    private fun possibleCrop(a:DoubleArray,b:DoubleArray):Boolean{
        val target=centered(patch(b,0,0,64,64,false))?:return true
        // Search anisotropic crop/resize, translations and mirror. A strong
        // observed overlap with enough structure is grounds to withhold,
        // never proof that two works have identical authorship.
        val extents=(16..64 step 4).toList()
        for(w in extents)for(h in extents)for(x in offsets(w))for(y in offsets(h)){
            for(m in listOf(false,true)){
                val current=centered(patch(a,x,y,w,h,m))?:continue
                if(current.indices.sumOf{current[it]*target[it]}>=0.94)return true
            }
        }
        return false
    }
    fun separated(first:String,second:String):Boolean=runCatching{
        val a=samples(first);val b=samples(second)
        centered(patch(a,0,0,64,64,false))!=null&&centered(patch(b,0,0,64,64,false))!=null&&
            !possibleCrop(a,b)&&!possibleCrop(b,a)
    }.getOrDefault(false)
}
