package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import java.security.MessageDigest

/** Publisher-specific identity facts remain separate from visual guesses,
 * generic uploader names, and preference descriptors. */
internal object NexusAcquiredNaming {
    private const val FIELD="publisherNaming"
    fun label(value:String):String?=Normalizer.normalize(value.trim(),Normalizer.Form.NFC)
        .takeIf{it.isNotBlank()&&it!="."&&it!=".."&&it.none{c->c=='/'||c=='\\'||c.isISOControl()}&&it.toByteArray(Charsets.UTF_8).size<=255}
    private fun fold(value:String)=Normalizer.normalize(value,Normalizer.Form.NFC).lowercase(Locale.ROOT)
    private fun names(value:Any?):List<String>?{
        if(value==null||value==JSONObject.NULL)return null
        return when(value){
            is String->label(value)?.let(::listOf)
            is JSONObject->label(value.optString("name"))?.let(::listOf)
            is JSONArray->{
                val all=ArrayList<String>()
                for(i in 0 until value.length())all.addAll(names(value.opt(i))?:return null)
                all.takeIf{it.isNotEmpty()}
            }
            else->null
        }
    }
    private fun canonical(values:List<String>):List<String> = values.distinctBy(::fold).sortedBy(::fold)
    /** A cast list with unspecified gender/roles is not an actress roster.
     * Explicit actress-only credits, or a full typed cast whose entries each
     * have a declared gender, can establish the exact unordered combination.
     * A site's uploader/creator account never establishes the person depicted. */
    fun extract(row:JSONObject):JSONObject{
        val out=JSONObject()
        val explicit=listOf("actresses","actress").mapNotNull{names(row.opt(it))?.let(::canonical)}.distinct()
        fun typedCast(field:String):List<String>?{
            val cast:List<JSONObject?> = when(val value=row.opt(field)){
                is JSONArray->List(value.length()){value.optJSONObject(it)}
                is JSONObject->listOf(value)
                else->emptyList()
            }
            fun gender(person:JSONObject)=person.optString("gender").substringAfterLast('/').substringAfterLast('#').lowercase(Locale.ROOT)
            if(cast.isEmpty()||cast.any{person->person==null||names(person)==null||gender(person) !in setOf("female","male","woman","man")})return null
            return canonical(cast.filterNotNull().filter{gender(it) in setOf("female","woman")}.mapNotNull{names(it)?.singleOrNull()})
        }
        val typed=listOfNotNull(typedCast("actor"),typedCast("performer"))
        val actress=(explicit+typed).distinct().singleOrNull()
        if(actress!=null&&actress.isNotEmpty())out.put("actresses",JSONArray(actress))
        val typedModel=row.optJSONObject("model")?.takeIf{it.optString("@type").substringAfterLast('/').substringAfterLast('#')=="Person"}
        val cosplay=listOfNotNull(names(row.opt("cosplayer"))?.let(::canonical),names(typedModel)?.let(::canonical)).distinct().singleOrNull()
        val performer=names(row.opt("performer"))?.let(::canonical)
        if(cosplay!=null)cosplay.singleOrNull()?.let{out.put("cosplayer",it)}
        else performer?.singleOrNull()?.let{out.put("singlePerformer",it)}
        names(row.opt("character"))?.let(::canonical)?.singleOrNull()?.let{out.put("character",it)}
        names(row.opt("transformation"))?.singleOrNull()?.let{out.put("transformation",it)}
        names(row.opt("objectName"))?.singleOrNull()?.let{out.put("object",it)}
        return out
    }
    fun retained(facts:JSONObject):JSONObject=facts.optJSONObject(FIELD)?:JSONObject()
    fun actresses(facts:JSONObject):List<String>?{
        val row=retained(facts)
        val typed=names(row.opt("actresses"))?.let(::canonical)
        val legacy=listOf("actresses","actress").mapNotNull{names(facts.opt(it))?.let(::canonical)}
        return (listOfNotNull(typed)+legacy).filter{it.isNotEmpty()}.distinct().singleOrNull()
    }
    fun combination(names:List<String>):String {
        require(names.isNotEmpty());return MessageDigest.getInstance("SHA-256")
            .digest(JSONArray(canonical(names).map(::fold)).toString().toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it)}
    }
    fun performer(facts:JSONObject):String?=retained(facts).let{row->
        val model=facts.optJSONObject("model")?.takeIf{it.optString("@type").substringAfterLast('/').substringAfterLast('#')=="Person"}
        val candidates=listOfNotNull(label(row.optString("cosplayer")),label(row.optString("singlePerformer")),
            names(facts.opt("cosplayer"))?.singleOrNull(),names(model)?.singleOrNull())
        candidates.distinct().singleOrNull()
    }
    fun character(facts:JSONObject):String?=(listOfNotNull(label(retained(facts).optString("character")))+
        names(facts.opt("character")).orEmpty()).distinct().singleOrNull()
    data class Model(val character:String?,val objectName:String?,val transformation:String?)
    fun model(facts:JSONObject):Model?{
        val nested=retained(facts)
        val characters=(listOfNotNull(label(nested.optString("character")))+names(facts.opt("character")).orEmpty()).distinct()
        val objects=(listOfNotNull(label(nested.optString("object")))+names(facts.opt("objectName")).orEmpty()).distinct()
        val forms=(listOfNotNull(label(nested.optString("transformation")))+names(facts.opt("transformation")).orEmpty()).distinct()
        if(characters.size>1||objects.size>1||forms.size>1||characters.isNotEmpty()==objects.isNotEmpty()||
            objects.isNotEmpty()&&forms.isNotEmpty())return null
        return Model(characters.singleOrNull(),objects.singleOrNull(),forms.singleOrNull())
    }
    /** The publisher's exact selected title may itself explicitly state a
     * numbered episode. Do not recover a number from an arbitrary filename,
     * loose numeral, translated nickname, or incomplete series marker. */
    fun episode(facts:JSONObject,title:String=""):Pair<String,Long>?{
        val series=names(facts.opt("series"))?.singleOrNull()
        val number=facts.optString("episode").toLongOrNull()?.takeIf{it>0}
        val explicit=Regex("^(.+?)\\s+(?:[-–—:]\\s*)?(?:episode|ep\\.)\\s+([0-9]+)$",RegexOption.IGNORE_CASE)
            .matchEntire(title.trim())?.let{match->
                val stated=label(match.groupValues[1].trim().trimEnd('-',':','–','—'))?:return@let null
                val n=match.groupValues[2].toLongOrNull()?.takeIf{it>0}?:return@let null
                stated to n
            }
        if(explicit!=null&&(series!=null&&!series.equals(explicit.first,true)||number!=null&&number!=explicit.second))return null
        if(series!=null&&number!=null)return series to number
        if(explicit!=null)return (series?:explicit.first) to (number?:explicit.second)
        return null
    }
    fun filename(stem:String,extension:String,number:Long?=null):String?{
        val exact=label(stem)?:return null
        require(extension.matches(Regex("[a-z0-9]+(?:\\.[a-z0-9]+)*")))
        return (exact+(number?.let{" $it"}?:"")+"."+extension).takeIf{it.toByteArray(Charsets.UTF_8).size<=255}
    }
}
