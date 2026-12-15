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

    /** An explicit timeline shortcut, never an automatic choice. Each
     * occurrence must have exactly one declared track for that language;
     * a second dub or commentary cannot be resolved from its index. */
    fun sharedTracks(inventories:List<List<NexusVideoExport.AudioTrack>>):Map<String,List<Int>>{
        if(inventories.size<2)return emptyMap()
        val common=sortedMapOf<String,MutableList<Int>>()
        inventories.forEachIndexed{i,tracks->
            if(tracks.any{it.index<0}||tracks.distinctBy{it.index}.size!=tracks.size)return emptyMap()
            val unique=tracks.groupBy{declared(it.language)}
            if(i==0){
                for((code,choices) in unique)
                    if(code!=null&&choices.size==1)common[code]=mutableListOf(choices.single().index)
            }else{
                val iterator=common.entries.iterator()
                while(iterator.hasNext()){
                    val (code,indices)=iterator.next()
                    val track=unique[code]?.singleOrNull()
                    if(track==null)iterator.remove() else indices.add(track.index)
                }
            }
            if(common.isEmpty())return emptyMap()
        }
        return common
    }

    /** A cut may still be useful on identical bytes, but a prior acceptance
     * of a track inventory never transfers to another source location. */
    fun inventory(source:NexusVideoExport.Source)=NexusOriginalStore.sourceKey(buildString{
        fun field(text:String){append(text.length).append(':').append(text)}
        append("episode-inventory-v1:").append(source.item.sha256).append(':').append(source.item.locationId).append(':')
        field(source.item.sourceKind);field(source.item.accountKey)
        append(':').append(source.videoTrack).append(':').append(source.otherTracks)
        for(track in source.audioTracks){
            append(':').append(track.index).append(':').append(track.main).append(':')
            field(track.language);field(track.mime)
        }
    })
    fun scope(sources:List<NexusVideoExport.Source>,tracks:List<Int>,mute:Boolean):String{
        require(sources.size==tracks.size)
        val bindings=java.util.IdentityHashMap<NexusVideoExport.Source,String>()
        return NexusOriginalStore.sourceKey(buildString{
            append("episode-audio-v2:").append(mute)
            sources.forEachIndexed{i,source->
                append(':').append(bindings.getOrPut(source){inventory(source)}).append(':').append(tracks[i])
            }
        })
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
