package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** Public structured entity links are research leads, not visual identity
 * labels. Only actual typed links survive; keywords, names and URLs of
 * private works are never sent to another provider. */
internal object NexusPublicIdentityLead {
    private val item=Regex("Q[1-9][0-9]{0,19}")
    const val FIELD="publicFictionalIdentityLead"
    private const val SCHEMA="nexus.public-fictional-identity-lead/1"
    data class Pairing(val work:String,val character:String){
        init{require(item.matches(work)&&item.matches(character)&&work!=character)}
        fun json()=JSONObject().put("schema",SCHEMA).put("work",work).put("character",character)
    }
    fun parse(row:JSONObject):Pairing?=runCatching{
        row.optJSONObject(FIELD)?.takeIf{it.optString("schema")==SCHEMA&&it.length()==3}
            ?.let{Pairing(it.getString("work"),it.getString("character"))}
    }.getOrNull()
    private fun values(v:Any?):List<Any> = when(v){
        is JSONArray-> (0 until v.length()).flatMap{values(v.opt(it))}
        is JSONObject,is String-> listOf(v)
        else->emptyList()
    }
    private fun publicItem(v:String):String?=runCatching{
        val u=URI(v)
        if(u.scheme!="https"||u.host?.lowercase(Locale.ROOT) !in setOf("www.wikidata.org","wikidata.org")||
            u.userInfo!=null||u.port!=-1||u.query!=null||u.fragment!=null)return@runCatching null
        if(u.rawPath.startsWith("/wiki/")||u.rawPath.startsWith("/entity/"))u.rawPath.substringAfterLast('/').takeIf(item::matches) else null
    }.getOrNull()
    private fun ids(entity:JSONObject)=listOf("@id","sameAs").flatMap{key->values(entity.opt(key))}
        .mapNotNull{v->if(v is JSONObject)publicItem(v.optString("@id")) else publicItem(v as String)}.distinct()
    private fun types(entity:JSONObject)=values(entity.opt("@type")).mapNotNull{(it as? String)?.substringAfterLast('/')?.substringAfterLast('#')}.toSet()
    private fun fictional(entity:JSONObject)=types(entity).contains("FictionalCharacter")||
        values(entity.opt("additionalType")).mapNotNull{if(it is JSONObject)publicItem(it.optString("@id"))else publicItem(it as String)}.contains("Q95074")
    /** Require a single explicitly typed image, a single fictional character
     * and a single series/work with structured Wikidata IDs. A gallery page,
     * creator/actor, tag, untyped Person, or multi-character scene abstains. */
    fun extract(selected:List<JSONObject>):Pairing?{
        val image=selected.filter{types(it).contains("ImageObject")}.singleOrNull()?:return null
        if(selected.any{it!==image&&types(it).any{t->t in setOf("ImageGallery","ImageObject","VideoObject","AudioObject")}})return null
        val subjects=values(image.opt("character"))
        if(subjects.any{it !is JSONObject||!fictional(it)})return null
        val people=(subjects+values(image.opt("about"))).filterIsInstance<JSONObject>()
        val roles=people.filter(::fictional)
        if(roles.isEmpty()||people.any{!fictional(it)&&types(it).any{t->t in setOf("Person","FictionalCharacter")}})return null
        val character=roles.map{ids(it).singleOrNull()?:return null}.distinct().singleOrNull()?:return null
        val works=(values(image.opt("partOfSeries"))+values(image.opt("isBasedOn"))).filterIsInstance<JSONObject>()
            .filter{types(it).any{t->t in setOf("CreativeWork","CreativeWorkSeries","TVSeries","BookSeries","VideoGameSeries","Movie","Book","VideoGame","ComicSeries")}}
        val work=works.map{ids(it).singleOrNull()?:return null}.distinct().singleOrNull()?:return null
        return if(work!=character)Pairing(work,character)else null
    }
    /** A conservative publisher-family key: subdomains cannot corroborate
     * themselves. Shared country suffixes may coalesce unrelated sources,
     * which only makes admission more conservative. */
    fun publisher(url:String):String?=runCatching{
        val uri=URI(url);val host=uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')?:return@runCatching null
        if(uri.scheme!="https"||uri.userInfo!=null||uri.port !in setOf(-1,443))return@runCatching null
        val labels=host.split('.')
        if(labels.size<2||labels.any{!it.matches(Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))}||
            !labels.last().matches(Regex("[a-z]{2,63}"))||labels.last() in setOf("local","internal","test","example"))return@runCatching null
        labels.takeLast(2).joinToString(".")
    }.getOrNull()
    data class Claim(val pair:Pairing,val publisher:String,val publication:String,val original:String,val raster:String)
    /** Distinct visual originals, distinct retained publication and distinct
     * provider domains must converge. Conflicting explicit pairs abstain;
     * even convergence only initiates independent public membership study. */
    fun corroborate(rows:List<Claim>):Pairing?{
        val pair=rows.map{it.pair}.distinct().singleOrNull()?:return null
        if(rows.any{a->rows.any{b->a.publisher!=b.publisher&&a.publication!=b.publication&&a.original!=b.original&&a.raster!=b.raster}})return pair
        return null
    }
}
