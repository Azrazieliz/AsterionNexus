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
        val cast:List<JSONObject?> = when(val value=row.opt("actor")){
            is JSONArray->List(value.length()){value.optJSONObject(it)}
            is JSONObject->listOf(value)
            else->emptyList()
        }
        val typed=if(cast.isNotEmpty()&&cast.all{person->
                person!=null&&names(person)!=null&&person.optString("gender").substringAfterLast('/').lowercase(Locale.ROOT) in setOf("female","male","woman","man")
            }) canonical(cast.filterNotNull().filter{it.optString("gender").substringAfterLast('/').lowercase(Locale.ROOT) in setOf("female","woman")}
                .mapNotNull{names(it)?.singleOrNull()}) else emptyList()
        val actress=(explicit+listOf(typed).filter{it.isNotEmpty()}).distinct().singleOrNull()
        if(actress!=null&&actress.isNotEmpty())out.put("actresses",JSONArray(actress))
        val cosplay=names(row.opt("cosplayer"))?.let(::canonical)
        val performer=names(row.opt("performer"))?.let(::canonical)
        if(cosplay!=null)cosplay.singleOrNull()?.let{out.put("cosplayer",it)}
        else performer?.singleOrNull()?.let{out.put("singlePerformer",it)}
        names(row.opt("character"))?.let(::canonical)?.singleOrNull()?.let{out.put("character",it)}
        label(row.optString("transformation"))?.let{out.put("transformation",it)}
        label(row.optString("objectName"))?.let{out.put("object",it)}
        return out
    }
    fun retained(facts:JSONObject):JSONObject=facts.optJSONObject(FIELD)?:JSONObject()
    fun actresses(facts:JSONObject):List<String>?{
        val row=retained(facts)
        return names(row.opt("actresses"))?.let(::canonical)?.takeIf{it.isNotEmpty()}
    }
    fun combination(names:List<String>):String {
        require(names.isNotEmpty());return MessageDigest.getInstance("SHA-256")
            .digest(JSONArray(canonical(names).map(::fold)).toString().toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it)}
    }
    fun performer(facts:JSONObject):String?=retained(facts).let{row->
        label(row.optString("cosplayer"))?:label(row.optString("singlePerformer"))
    }
    fun episode(facts:JSONObject):Pair<String,Long>?{
        val series=label(facts.optString("series"))?:return null
        val number=facts.optString("episode").toLongOrNull()?.takeIf{it>0}?:return null
        return series to number
    }
    fun filename(stem:String,extension:String,number:Long?=null):String?{
        val exact=label(stem)?:return null
        require(extension.matches(Regex("[a-z0-9]+(?:\\.[a-z0-9]+)*")))
        return (exact+(number?.let{" $it"}?:"")+"."+extension).takeIf{it.toByteArray(Charsets.UTF_8).size<=255}
    }
}
