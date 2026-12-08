package com.asterion.nexus

import org.json.JSONArray
import java.util.Locale

/** Explicit publisher metadata may resolve Han-only text, but cannot
 * silently override contradictory observed scripts or a multilingual book. */
internal object NexusEpubLanguage{
    data class Choice(val language:String?,val authority:String)
    private fun code(raw:String):String?{
        val value=raw.trim().replace('_','-').lowercase(Locale.ROOT)
        if(!value.matches(Regex("[a-z]{2,3}(-[a-z0-9]{2,8})*")))return null
        return when(val base=value.substringBefore('-')){
            "jpn","ja"->"ja"
            "kor","ko"->"ko"
            "zho","chi","zh"->"zh"
            "und","mul"->null
            else->base
        }
    }
    fun matches(raw:String,language:String)=code(raw)==language
    fun unspecified(raw:String):Boolean=raw.trim().let{it.isEmpty()||it.equals("und",true)}
    fun mixedDeclaration(raw:String):Boolean=raw.trim().substringBefore('-').substringBefore('_').equals("mul",true)
    fun choose(declared:JSONArray,script:String?,mixedScripts:Boolean=false):Choice{
        val raw=(0 until declared.length()).mapNotNull{declared.opt(it) as? String}
        if(mixedScripts||raw.any(::mixedDeclaration))return Choice(null,"conflicting-source-evidence")
        val tags=raw.mapNotNull(::code).toSet()
        if(tags.isEmpty())return Choice(script,"detected")
        if(tags.size!=1)return Choice(null,"conflicting-source-evidence")
        val tag=tags.single()
        return if(tag !in setOf("ja","ko","zh")||script!=null&&script!=tag)
            Choice(null,"conflicting-source-evidence")
        else Choice(tag,"source-metadata")
    }
}
