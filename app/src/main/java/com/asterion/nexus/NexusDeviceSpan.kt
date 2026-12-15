package com.asterion.nexus

/** Move at most one provider page per viewport edge. Adjacent full windows
 * overlap by two pages; neither search nor rotation expands resident rows. */
internal data class NexusDeviceSpan private constructor(
    val requested:Int,val before:Int,val through:Int,val matching:Int,val complete:Boolean
){
    val hasMore get()=through<matching||!complete
    val later get()=(through.toLong()+PAGE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val earlier get()=before+RESIDENT-PAGE
    companion object {
        const val PAGE=96
        const val RESIDENT=3*PAGE
        fun cover(requested:Int,matching:Int,complete:Boolean):NexusDeviceSpan{
            require(requested>0&&matching>=0&&(complete||matching>=requested))
            val through=minOf(requested,matching)
            // Keep page boundaries stable even on a short final page.
            val edge=((through.toLong()+PAGE-1)/PAGE*PAGE)
            val before=(edge-RESIDENT).coerceAtLeast(0L).toInt()
            return NexusDeviceSpan(requested,before,through,matching,complete)
        }
        // Same literal matching as the indexed device, cloud and Library pages.
        fun fold(value:String)=com.openlocal.office.core.FgFilenameSearch.fold(value)
    }
}
