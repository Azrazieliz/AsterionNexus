package com.asterion.nexus

import com.openlocal.office.core.FgVideoSubtitles
import java.util.Locale

internal object NexusSubtitleGroupNaming {
    private fun stem(path:String)=path.substringAfterLast('/').substringBeforeLast('.')
    /** The ordinary subtitle opener determines the exact same basename and
     * known format/language association. No fuzzy title, episode or actor
     * matching. Preserve the actual suffix (including OVEST/embedded labels). */
    fun targetSubtitle(video:String,subtitle:String,newVideo:String):String?{
        val oldStem=stem(video)
        if(oldStem.isBlank()||!subtitle.regionMatches(0,oldStem+".",0,oldStem.length+1,ignoreCase=true))return null
        val mime=when(subtitle.substringAfterLast('.',"").lowercase(Locale.ROOT)){
            "srt"->"application/x-subrip";"ass","ssa"->"text/x-ssa";"vtt"->"text/vtt";"ttml"->"application/ttml+xml";else->return null
        }
        if(FgVideoSubtitles.assemblyTextKey(video,subtitle,mime)==null)return null
        val target=stem(newVideo)+subtitle.substring(oldStem.length)
        return NexusAcquiredNaming.label(target)
    }
}
