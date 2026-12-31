package com.asterion.nexus

import java.text.Normalizer
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Only explicit selected publisher language declarations. A translated
 * title, site locale, device locale or user's interface language conveys
 * no English release authority. Multiple declared languages are retained. */
internal object NexusGameLanguage {
    private fun normalized(raw:String)=Normalizer.normalize(raw.trim(),Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
    private val languages:Map<String,String> by lazy{
        buildMap{
            for(code in Locale.getISOLanguages()){
                val locale=Locale(code)
                val canonical=locale.language
                put(normalized(code),canonical)
                runCatching{locale.getISO3Language()}.getOrNull()?.let{put(normalized(it),canonical)}
                val englishName=locale.getDisplayLanguage(Locale.ENGLISH)
                if(englishName.isNotBlank())put(normalized(englishName),canonical)
                val nativeName=locale.getDisplayLanguage(locale)
                if(nativeName.isNotBlank())put(normalized(nativeName),canonical)
            }
            // Exact publisher language names, never contextual guesses.
            for(name in listOf("英語","英语","英文","영어","anglais","inglés","englisch","inglese"))
                put(normalized(name),"en")
        }
    }

    private fun code(value:String):String?{
        val n=normalized(value)
        languages[n]?.let{return it}
        val tag=n.replace('_','-')
        if(!tag.matches(Regex("[a-z]{2,3}(?:-[a-z0-9]{2,8})+")))return null
        return languages[tag.substringBefore('-')]
    }
    private fun strings(value:Any?):List<String> = when(value){
        is String->listOf(value)
        is JSONArray->(0 until value.length()).mapNotNull{value.opt(it) as? String}
        else->emptyList()
    }

    private fun one(value:Any?):Set<String> = when(value){
        is String->{
            val tokens=value.split(Regex("[,;]")).map(String::trim).filter(String::isNotBlank)
            val actual=tokens.mapNotNull(::code)
            if(actual.size==tokens.size)actual.toCollection(linkedSetOf())else emptySet()
        }
        is JSONObject->{
            val types=strings(value.opt("@type")).map{it.substringAfterLast('/').substringAfterLast('#')}
            val names=listOf("name","alternateName","identifier").flatMap{strings(value.opt(it))}
            val observed=names.mapNotNull(::code).toSet()
            // A single Language object cannot assert contradictory identities;
            // different elements in the publisher's language array can.
            if((types.isEmpty()||"Language" in types)&&observed.size==1)observed else emptySet()
        }
        else->emptySet()
    }

    fun declared(value:Any?):Set<String> =
        if(value is JSONArray)(0 until value.length()).flatMap{one(value.opt(it))}.toCollection(linkedSetOf())
        else one(value)
}
