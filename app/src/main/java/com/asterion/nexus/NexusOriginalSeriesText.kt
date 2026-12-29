package com.asterion.nexus

/** Preserve an exact UTF-8 suffix on a code-point boundary without ever
 * splitting surrogate pairs to fit an acquired context. */
internal object NexusOriginalSeriesText {
    fun tail(text:String,budget:Int):String {
        require(budget>0)
        var i=text.length
        var used=0
        while(i>0){
            val cp=text.codePointBefore(i)
            val bytes=when{cp<=0x7f->1;cp<=0x7ff->2;cp<=0xffff->3;else->4}
            if(bytes>budget-used)break
            used+=bytes
            i-=Character.charCount(cp)
        }
        return text.substring(i)
    }
}
