package com.asterion.nexus

/** Presentation categories, never authority or a synthetic progress model. */
internal object NexusNativeJobPresentation {
    const val CURRENT="Current"
    const val HISTORY="History"
    const val ALL="All"
    val filters=listOf(CURRENT,HISTORY,ALL)
    fun matches(filter:String,state:String,unreadable:Boolean,reviewReady:Boolean=false):Boolean {
        val historical=!unreadable&&state in setOf("boundary","cancelled","withdrawn")&&!(state=="boundary"&&reviewReady)
        return when(filter){
            CURRENT->!historical
            HISTORY->historical
            ALL->true
            else->false
        }
    }
}
