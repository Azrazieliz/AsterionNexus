package com.asterion.nexus

import java.text.Normalizer
import java.util.Locale

/** Interpret only retained, exact audio-container observations. An artist
 * tag describes a claimed credit, not an owner judgement or authenticated
 * performer identity. Music/Sound comes from the actual folder context;
 * the filename alone and unknown or conflicting folders imply neither. */
internal object NexusTierAudioAttribution {
    data class Fact(val artist:String?,val genre:String?,val music:Boolean?)
    private fun clean(raw:String?):String?=raw?.let{
        Normalizer.normalize(it,Normalizer.Form.NFKC).trim().replace(Regex("\\s+")," ")
    }?.takeIf{it.isNotBlank()&&it.none(Char::isISOControl)&&!it.contains("://")&&!it.startsWith("magnet:",true)}
    fun fact(verified:Boolean,audioTracks:Int,videoTracks:Int,artist:String?,genre:String?,path:String?):Fact?{
        if(!verified||audioTracks<=0||videoTracks!=0)return null
        val folders=path?.substringBeforeLast('/',"").orEmpty().split('/')
        val music=folders.any{it.equals("Music",true)}
        val sound=folders.any{it.equals("Sound",true)}
        return Fact(clean(artist),clean(genre),when{music&&!sound->true;sound&&!music->false;else->null})
    }
    /** Equivalent source aliases may spell the label in different case.
     * Preserve an observed spelling; disagreement is not a new identity. */
    fun consensus(rows:Collection<Fact>):Fact?{
        if(rows.isEmpty())return null
        fun label(values:List<String>):String?=values.distinctBy{it.lowercase(Locale.ROOT)}
            .singleOrNull()
        return Fact(label(rows.mapNotNull{it.artist}),label(rows.mapNotNull{it.genre}),
            rows.mapNotNull{it.music}.distinct().singleOrNull())
    }
}
