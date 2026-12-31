package com.asterion.nexus

import kotlin.math.abs
import kotlin.math.min

/**
 * Observe a single gesture, in pixels, after descendants have seen each event.
 * A clickable claims DOWN even before it knows whether the user meant to tap.
 * Respect that claim for taps without disabling an otherwise unclaimed edge
 * swipe on a full grid. A consumed move, a second pointer or a direction
 * change toward scrolling permanently disqualifies this contact.
 */
internal class NexusNavigationGesture(
    startX:Float,width:Float,private val pxPerDp:Float,
    private val slop:Float,private val longPressMs:Long,private val childPressed:Boolean
){
    enum class Action { NONE, EMPTY_TAP, INWARD }
    private val inward=if(startX<width/2f)1f else -1f
    private val nearEdge=min(startX,width-startX) in 24f*pxPerDp..56f*pxPerDp
    private var stopped=false
    private var moved=false

    fun cancel(){stopped=true}

    fun observe(dx:Float,dy:Float,elapsedMs:Long,consumed:Boolean,pressed:Boolean,
                release:Boolean,allowInward:Boolean):Action {
        if(stopped)return Action.NONE
        if(consumed||!dx.isFinite()||!dy.isFinite()||elapsedMs !in 0L until longPressMs){
            cancel()
            return Action.NONE
        }
        if(dx*dx+dy*dy>slop*slop)moved=true
        if(!pressed){
            cancel()
            return if(!childPressed&&!moved&&release)Action.EMPTY_TAP else Action.NONE
        }
        if(moved){
            if(!nearEdge||!allowInward||abs(dy)>24f*pxPerDp||dx*inward< -slop){
                cancel()
            }else if(dx*inward>=48f*pxPerDp){
                cancel()
                return Action.INWARD
            }
        }
        return Action.NONE
    }
}

/** Metadata can only claim a contact if no child has already taken it.
 * Once declined, a later change of direction cannot reopen it. */
internal class NexusMetadataContact(private val horizontal:Boolean,private val slop:Float,private val threshold:Float){
    enum class Action { WAIT, STOP, REVEAL }
    private var finished=false

    fun observe(dx:Float,dy:Float,pointers:Int,pressed:Boolean,childConsumed:Boolean):Action{
        if(finished)return Action.STOP
        val action=if(pointers!=1||!pressed||childConsumed)Action.STOP
            else when(NexusReaderPagePolicy.metadataGesture(horizontal,dx,dy,slop,threshold)){
                1->Action.REVEAL
                -1->Action.STOP
                else->Action.WAIT
            }
        if(action!=Action.WAIT)finished=true
        return action
    }
}

/** Gesture ownership latches until all fingers lift, including after a pinch
 * returns to 1x. Before touch slop, leave single-finger jitter to the tap
 * recognizer. An unzoomed drag is always the pager/list's own gesture. */
internal class NexusImageContact(private val touchSlop:Float){
    private var owned=false
    fun ownsMotion(pressed:Int,scale:Float,dx:Float,dy:Float):Boolean{
        if(!NexusReaderPagePolicy.transformOwnsMotion(owned,pressed,scale))return false
        if(pressed>=2||dx*dx+dy*dy>touchSlop*touchSlop)owned=true
        return owned
    }
}

/** One completed vertical reverse contact may reveal floating chrome. The
 * total travelled distance (not final displacement) rejects long or returning
 * drags. A fling and a competing horizontal or multi-touch gesture disqualify
 * the contact permanently. No result is published before release. */
internal class NexusChromeScrollContact(private val density:Float) {
    private var reverse=0f
    private var forward=0f
    private var horizontal=0f
    private var cancelled=false
    fun begin(){reverse=0f;forward=0f;horizontal=0f;cancelled=false}
    fun cancel(){cancelled=true}
    fun fling(){cancelled=true}
    fun motion(x:Float,y:Float){
        if(!x.isFinite()||!y.isFinite()||density<=0f){cancel();return}
        horizontal+=abs(x)/density
        if(y>0f)reverse+=y/density else forward-=y/density
    }
    fun hide()=forward>4f||reverse>84f||horizontal>12f
    fun release()=!cancelled&&reverse in 12f..84f&&forward<=4f&&horizontal<=12f
}
