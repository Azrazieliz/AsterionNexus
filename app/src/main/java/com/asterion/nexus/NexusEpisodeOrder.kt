package com.asterion.nexus

import java.util.Locale

/** Filename evidence is advisory. No selection, saved timeline or source
 * identity changes until the owner deliberately chooses a different order. */
internal object NexusEpisodeOrder {
    const val mp4Policy="Automatic MP4 uses one main audio track. Fused originals are retired after the complete saved assembly is certified; originals with unpreserved unique tracks or scenes remain intact."
    data class Plan(val indices:List<Int>,val title:String?,val recognized:Boolean,
                    val notes:List<String> = emptyList()) {
        val changesOrder get()=recognized && indices.indices.any { indices[it]!=it }
        val outputTitle get()=title?.trim()?.takeIf{validTitle(it)}
    }
    fun validTitle(value:String)=value.length in 1..150&&value.none{it=='/'||it=='\\'||it.isISOControl()}
    data class Episode(val title:String,val season:Int?,val number:Int)
    private val extension=Regex("(?i)\\.(?:mp4|mkv|avi|webm|mov|m4v|ts|wmv|flv)$")
    private val seasonEpisode=Regex("(?i)^(.+?)[ ._\\-]+s(\\d{1,3})[ ._\\-]*e(\\d{1,4})(?:$|[ ._\\-]+.*)")
    private val compactSeason=Regex("(?i)^(.+?)[ ._\\-]+(\\d{1,2})x(\\d{1,4})(?:$|[ ._\\-]+.*)")
    private val explicit=Regex("(?i)^(.+?)[ ._\\-]+(?:episode|ep|e)[ ._\\-]*(\\d{1,4})(?:$|[ ._\\-]+.*)")
    private val numbered=Regex("^(.+?)[ ._\\-]*第\\s*(\\d{1,4})\\s*[話话集回](?:$|[ ._\\-]+.*)")
    private val terminal=Regex("(?i)^(.+?)[ ._\\-]+(\\d{1,3})(?:v[1-9]\\d?)?$")
    private val bracketEpisode=Regex("(?i)^(.+?)[ ._\\-]*[\\[(](\\d{1,4})(?:v[1-9]\\d?)?[\\])]$")
    private val prefixed=Regex("(?i)^(\\d{1,4})[ ._\\-]+(.+)$")
    private val bareSuffix=Regex("^(.+?[^\\d])([0-9]{1,3})$")
    // Drop technical suffixes only. Unknown tags may be story titles,
    // specials, ranges or alternate cuts; never discard those to force a match.
    private val trailer=Regex("""(?:\[([^\[\]]{1,120})]|\(([^()]{1,120})\))$""")
    private val technical=Regex("""(?i)(?:(?=[0-9a-f]*[a-f])[0-9a-f]{8}|\d{3,4}[pi]|\d{3,4}x\d{3,4}|[248]k|web|webdl|dl|bd|blu|ray|bluray|bdremux|bdrip|webrip|[hx]26[45]|av1|hevc|avc|aac|flac|opus|hdr10\+?|hdr|sdr|(?:8|10|12)bit)""")
    private val tagSeparators=Regex("""[ .,_\-]+""")
    private fun stem(name:String):String{
        var value=name.replace(extension,"").trimEnd()
        while(true){
            val suffix=trailer.find(value)?:break
            val tag=suffix.groupValues[1].ifEmpty{suffix.groupValues[2]}.trim()
            if(!tagSeparators.split(tag).all{technical.matches(it)})break
            value=value.substring(0,suffix.range.first).trimEnd(' ','.','_','-')
        }
        return value
    }
    private val special=Regex("(?i)(?:^|[^\\p{L}\\p{N}])(?:ova|oad|special|bonus|recap|trailer|preview|ncop|nced|sp)(?=$|[^\\p{L}])|番外編|特別編|総集編")
    private val complex=Regex("""(?i)(?:\be|ep[ ._\-]*|s\d+[ ._\-]*e|episode[ ._\-]*|\b\d{1,2}x|[ ._\-])\d{1,4}(?:[.]\d{1,2}(?!\d)|(?:\s*[-+&~–]\s*e?|[ _]*e)\d{1,4}(?![\dpix]))""")
    private fun title(value:String)=value.trim(' ','-','.','_')
    private fun normalized(value:String)=value.lowercase(Locale.ROOT).replace(Regex("[ ._\\-]+")," ").trim()
    private fun parse(stem:String):Episode?{
        for(format in listOf(seasonEpisode,compactSeason))format.matchEntire(stem)?.let{
            return Episode(title(it.groupValues[1]),it.groupValues[2].toInt(),it.groupValues[3].toInt())
        }
        for(format in listOf(explicit,numbered,terminal,bracketEpisode))format.matchEntire(stem)?.let{
            return Episode(title(it.groupValues[1]),null,it.groupValues[2].toInt())
        }
        prefixed.matchEntire(stem)?.let{return Episode(title(it.groupValues[2]),null,it.groupValues[1].toInt())}
        bareSuffix.matchEntire(stem)?.let{return Episode(title(it.groupValues[1]),null,it.groupValues[2].toInt())}
        return null
    }
    fun episode(name:String):Episode?=parse(stem(name))
    fun plan(names:List<String>):Plan{
        val original=names.indices.toList()
        if(names.size<2)return Plan(original,null,false)
        val stems=names.map(::stem)
        val parsed=stems.mapNotNull(::parse)
        val notes=mutableListOf<String>()
        val unusual=stems.any{special.containsMatchIn(it)||complex.containsMatchIn(it)} ||
            parsed.any{it.season==0||it.number==0}
        if(unusual)notes.add("Possible special or combined episode. Check where it belongs.")
        if(parsed.size!=names.size){
            if(parsed.isNotEmpty())notes.add("Some filenames have no clear episode number.")
            return Plan(original,null,false,notes)
        }
        val first=parsed.first()
        val common=normalized(first.title)
        if(common.isBlank() || parsed.any{normalized(it.title)!=common}){
            notes.add("Series names differ. Check that these files belong together.")
            return Plan(original,null,false,notes)
        }
        val seasons=parsed.groupBy{it.season}
        if(seasons.size>1){
            if(null in seasons){
                notes.add("Season numbers appear on only some files.")
                return Plan(original,first.title,false,notes)
            }
            notes.add("The selection spans multiple seasons.")
        }
        val repeats=parsed.groupBy{it.season to it.number}.values.firstOrNull{it.size>1}
        if(repeats!=null){
            notes.add("Repeated episode number "+repeats.first().number+". Check for different cuts or dubs.")
            return Plan(original,first.title,false,notes)
        }
        val gaps=seasons.entries.flatMap { (season,episodes)->
            episodes.map{it.number}.sorted().zipWithNext().mapNotNull{(a,b)->
                if(b-a<=1)null else (if(season==null)"" else "S$season ")+"E$a to E$b"
            }
        }
        if(gaps.isNotEmpty())notes.add("Numbering jumps from "+gaps.first()+
            if(gaps.size>1)" and at "+(gaps.size-1)+" other places." else ".")
        if(unusual)return Plan(original,first.title,false,notes)
        val sorted=original.sortedWith(compareBy<Int>{parsed[it].season?:0}.thenBy{parsed[it].number})
        return Plan(sorted,first.title,true,notes)
    }
}
