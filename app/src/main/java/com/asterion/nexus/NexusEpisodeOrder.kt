package com.asterion.nexus

import java.util.Locale

/** Conservative inference: never sort unrelated titles or ambiguous numbers.
 * The caller still owns the playback order and may edit the suggestion. */
internal object NexusEpisodeOrder {
    data class Plan(val indices:List<Int>,val title:String?,val recognized:Boolean)
    private data class Episode(val title:String,val season:Int,val number:Int)
    private val extension=Regex("(?i)\\.(?:mp4|mkv|avi|webm|mov|m4v|ts|wmv|flv)$")
    private val seasonEpisode=Regex("(?i)^(.+?)[ ._\\-]+s(\\d{1,3})[ ._\\-]*e(\\d{1,4})(?:$|[ ._\\-]+.*)")
    private val explicit=Regex("(?i)^(.+?)[ ._\\-]+(?:episode|ep|e)[ ._\\-]*(\\d{1,4})(?:$|[ ._\\-]+.*)")
    private val terminal=Regex("^(.+?)[ ._\\-]+(\\d{1,3})$")
    private fun title(value:String)=value.replace('_',' ').trim(' ','-','.','_')
    private fun normalized(value:String)=value.lowercase(Locale.ROOT).replace(Regex("[ ._\\-]+")," ").trim()
    private fun parse(name:String):Episode?{
        val stem=name.replace(extension,"")
        seasonEpisode.matchEntire(stem)?.let{return Episode(title(it.groupValues[1]),it.groupValues[2].toInt(),it.groupValues[3].toInt())}
        explicit.matchEntire(stem)?.let{return Episode(title(it.groupValues[1]),0,it.groupValues[2].toInt())}
        terminal.matchEntire(stem)?.let{return Episode(title(it.groupValues[1]),0,it.groupValues[2].toInt())}
        return null
    }
    fun plan(names:List<String>):Plan{
        val original=names.indices.toList()
        if(names.size<2)return Plan(original,null,false)
        val episodes=names.map(::parse)
        val first=episodes.first()?:return Plan(original,null,false)
        val common=normalized(first.title)
        if(common.isBlank()||episodes.any{it==null||normalized(it.title)!=common})return Plan(original,null,false)
        val parsed=episodes.filterNotNull()
        if(parsed.map{it.season to it.number}.distinct().size!=names.size)return Plan(original,first.title,false)
        val sorted=original.sortedWith(compareBy<Int>{parsed[it].season}.thenBy{parsed[it].number})
        return Plan(sorted,first.title,true)
    }
}
