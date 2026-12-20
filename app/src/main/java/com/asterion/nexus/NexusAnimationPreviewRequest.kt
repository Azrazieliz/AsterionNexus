package com.asterion.nexus

/** An explicit presentation choice for the same retained result. A silent
 * picture preview is never a substitute for checking a timed saved cut. */
internal data class NexusAnimationPreviewRequest(val shot:Int?=null,val picturesOnly:Boolean=false){
    init { require(shot==null||shot>=0&&!picturesOnly) }

    inline fun <T> soundtrack(hasCues:Boolean,verify:()->T):T?=
        if(hasCues&&!picturesOnly)verify() else null

    fun mayCreditCut(shown:Long):Boolean=shot!=null&&!picturesOnly&&shown>0
}
