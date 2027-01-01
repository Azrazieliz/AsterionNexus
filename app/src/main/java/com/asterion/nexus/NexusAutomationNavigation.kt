package com.asterion.nexus

import kotlin.math.abs
import kotlin.math.max

/** Only these four screens participate in local Automation navigation.
 * Specialist actions are contextual, not a fifth everyday view. */
internal object NexusAutomationNavigation {
    val sections = listOf("Activity", "Review", "Tiers", "Laboratory")
    fun adjacent(section:String, direction:Int):String? {
        val index=sections.indexOf(section)
        return if(index<0||direction !in listOf(-1,1))null else sections.getOrNull(index+direction)
    }
    fun migrated(section:String):String=when(section){
        "Review:files","Preference suggestions"->"Review"
        "Preferences"->"Tiers"
        "Autonomy","In action","Intelligence","Organize","Taxonomy","Core:Automation","Core:Dashboard"->"Activity"
        else->section
    }

    /** The child has first refusal. A swipe is only interpreted at release;
     * consumed movement, multi-touch and hold gestures never change screens. */
    class Swipe(private val threshold:Float,private val holdMs:Long) {
        private var blocked=false
        private var maxVertical=0f
        fun observe(dx:Float,dy:Float,elapsed:Long,childConsumed:Boolean,multiple:Boolean,released:Boolean):Int {
            if(childConsumed||multiple||elapsed>=holdMs)blocked=true
            maxVertical=max(maxVertical,abs(dy))
            if(!released||blocked||abs(dx)<threshold||abs(dx)<maxVertical*1.6f)return 0
            return if(dx<0)1 else -1
        }
        fun cancel(){blocked=true}
    }
}
