package com.asterion.nexus

import java.util.Locale

/** Container declarations only. Never infer a dub from a filename, country,
 * script or absent metadata. ISO 639-1/2 aliases must compare identically. */
internal object NexusEpisodeLanguage {
    @JvmStatic fun declared(raw:String?):String? {
        val label=raw?.trim()?.lowercase(Locale.ROOT)?.replace('_','-')?.substringBefore('-')
            ?.takeIf{it.matches(Regex("[a-z]{2,3}"))} ?: return null
        if(label in setOf("und","mul","mis","zxx"))return null
        val language=if(label.length==2)runCatching{Locale.forLanguageTag(label).getISO3Language()}
            .getOrNull()?.takeIf{it.length==3}?:label else label
        return when(language){
            "fre"->"fra";"ger"->"deu";"chi"->"zho";"dut"->"nld";"gre"->"ell";"cze"->"ces"
            "rum"->"ron";"slo"->"slk";"wel"->"cym";"alb"->"sqi";"arm"->"hye";"baq"->"eus"
            "bur"->"mya";"geo"->"kat";"ice"->"isl";"mac"->"mkd";"mao"->"mri";"may"->"msa"
            "per"->"fas";"tib"->"bod"
            else->language
        }
    }

    fun mixed(languages:List<String?>)=languages.mapNotNull(::declared).distinct().size>1

    fun selected(sources:List<NexusVideoExport.Source>,tracks:List<Int>):List<String?> {
        require(sources.size==tracks.size)
        return sources.mapIndexed { i,source -> source.audioTracks.firstOrNull{it.index==tracks[i]}?.language }
    }

    /** MediaPlayer indices are not MediaExtractor indices. Admit one
     * unambiguous language mapping across the two reported inventories, or
     * the sole track when the declarations do not contradict one another.
     * Duplicate-language commentary and unknown dubs cannot be guessed. */
    fun previewIndex(available:List<NexusVideoExport.AudioTrack>,selected:Int,
                     player:Map<Int,String?>):Int? {
        if(selected<0 || available.size!=player.size || player.keys.any{it<0})return null
        val track=available.singleOrNull{it.index==selected}?:return null
        if(player.size==1)return player.keys.single().takeUnless{
            mixed(listOf(track.language,player.getValue(it)))
        }
        val language=declared(track.language)?:return null
        val indexed=available.map{declared(it.language)}
        if(indexed.count{it==language}!=1 ||
            indexed.groupingBy{it}.eachCount()!=player.values.map(::declared).groupingBy{it}.eachCount())return null
        return player.entries.singleOrNull{declared(it.value)==language}?.key
    }

    /** Track position is not evidence of the main dub. A manual
     * selection can still use any supported track from the exact original. */
    fun uniqueMain(available:List<NexusVideoExport.AudioTrack>,index:Int):Boolean =
        when(available.size){
            0 -> index<0
            1 -> available.single().index==index
            else -> available.singleOrNull{it.main}?.index==index
        }

    fun requireCoherent(sources:List<NexusVideoExport.Source>,tracks:List<Int>) {
        require(sources.size==tracks.size)
        val ambiguous=sources.indices.firstOrNull{!uniqueMain(sources[it].audioTracks,tracks[it])}
        if(ambiguous!=null)throw NexusEpisodeFallback.ProfileReviewRequired(
            "Episode "+(ambiguous+1)+" has no unique matching main audio track. Choose the track in the timeline or mute the output.")
        if(mixed(selected(sources,tracks)))throw NexusEpisodeFallback.ProfileReviewRequired(
            "The main audio changes language between episodes. Choose matching tracks, confirm the language change or mute the output.")
    }
}
