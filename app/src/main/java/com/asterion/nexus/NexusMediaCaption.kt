package com.asterion.nexus

/** Display labels only. Never use a cleaned title for selection, grouping,
 * queue order, source verification or details. Preserve unrecognized suffixes. */
internal object NexusMediaCaption {
    private val extension=Regex("""(?i)\.(?:mp4|mkv|avi|webm|mov|m4v|ts|wmv|flv|mpeg|mpg|epub|cbz|cbr|pdf|zip|rar|mobi|azw3)$""")
    private val video=Regex("""(?i)\.(?:mp4|mkv|avi|webm|mov|m4v|ts|wmv|flv|mpeg|mpg)$""")
    private const val TECH="""(?:[48]K|(?:480|576|720|1080|1440|2160|4320)[pi]|[xh]\.?26[45]|hevc|av[1c]|aac(?:2\.0|5\.1)?|flac|opus|web[ ._-]?dl|webrip|blu[ ._-]?ray|bdrip|hdr(?:10)?|sdr|10bit)"""
    private val suffix=Regex("""(?i)(?:[ ._-]+$TECH|\s*[\[(](?:[0-9a-f]{8}|$TECH(?:[ ._-]+$TECH)*)[\])])$""")
    private val episode=Regex("""(?i)(?:^|[ ._\-\[(])((?:S(\d{1,3})[ ._-]*E|E(?:P(?:ISODE)?)?)[ ._-]*(\d{1,4}))(?=$|[ ._\-\])])""")
    private val numbered=Regex("""\s+-\s+(\d{1,3})$""")
    private val whitespace=Regex("""\s+""")
    private fun clean(text:String)=text.replace(whitespace," ").trim(' ','_','.','-')
    /** Display the exact saved position. Reader indices can be pages or chapters;
     * playback positions are milliseconds. Never use this text to seek. */
    fun resumePosition(video:Boolean,position:Long,total:Long):String?{
        if(position<0||total<=position)return null
        if(!video)return (position+1).toString()+" / "+total
        val seconds=position/1000L
        val hours=seconds/3600
        val minutes=seconds/60%60
        val prefix=if(hours==0L)minutes.toString() else hours.toString()+":"+minutes.toString().padStart(2,'0')
        return prefix+":"+(seconds%60).toString().padStart(2,'0')
    }
    fun title(name:String):String{
        val stem=name.replace(extension,"").replace('_',' ').trim().ifBlank{return name}
        if(!video.containsMatchIn(name))return stem
        var text=stem
        while(true){
            val ending=suffix.find(text)?:break
            val short=clean(text.take(ending.range.first))
            if(short.isBlank())break
            text=short
        }
        val part=episode.find(text)
        if(part!=null){
            val token=part.groups[1]?:return text
            val season=part.groupValues[2]
            val number=part.groupValues[3]
            val marker=if(season.isEmpty())"Ep $number" else "S"+season+"E"+number
            val before=clean(text.take(token.range.first).trimEnd('[','('))
            val after=clean(text.drop(token.range.last+1).trimStart(']',')'))
            return listOf(marker,before,after).filter{it.isNotEmpty()}.joinToString(" · ")
        }
        // A named release can end in a number. Surface it without inventing
        // a season or reclassifying years or a book volume as an episode.
        val end=numbered.find(text)?:return clean(text).ifBlank{stem}
        return end.groupValues[1]+" · "+clean(text.take(end.range.first))
    }
}
