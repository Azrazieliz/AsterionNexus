package com.asterion.nexus

import java.util.Locale

/** Script evidence narrows the signed pronunciation inventory, never invents
 * phones. Kana is strong Japanese evidence; Hangul is strong Korean evidence.
 * Bare Han, shared scripts, and mixed Japanese/Korean input are not assigned a
 * language by guess. The acquired grapheme-to-phone planner remains responsible
 * for every actual spoken symbol, rather than delegating to handset TTS. */
internal object NexusVoiceLanguage {
    const val POLICY="nexus.voice-script-language/1"
    fun hint(text:String):String? {
        var kana=false;var hangul=false
        val chars=text.codePoints().iterator()
        while(chars.hasNext()){
            when(Character.UnicodeScript.of(chars.nextInt())){
                Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA->kana=true
                Character.UnicodeScript.HANGUL->hangul=true
                else->Unit
            }
        }
        return when{
            kana&&!hangul->"ja"
            hangul&&!kana->"ko"
            else->null
        }
    }
    private fun primary(tag:String):String=when(val value=tag.trim().lowercase(Locale.ROOT).replace('_','-').substringBefore('-')){
        "jpn","japanese"->"ja"
        "kor","korean"->"ko"
        else->value
    }
    fun requested(text:String,acquired:Iterable<String>):String{
        val language=hint(text)?:return ""
        val choices=acquired.distinct().filter{primary(it)==language}
        require(choices.isNotEmpty()){"The retained E06 edition has no acquired ${if(language=="ja")"Japanese" else "Korean"} pronunciation inventory. No independent or phone voice was substituted."}
        // A bare language tag is the canonical unqualified inventory when it
        // exists. Otherwise an exact single variant is safe; multiple signed
        // dialect inventories require the owner's explicit pronunciation form.
        return choices.firstOrNull{it.equals(language,true)}?:choices.singleOrNull()
            ?:error("Several acquired regional $language inventories are available. Select one explicitly for this performance.")
    }
}
