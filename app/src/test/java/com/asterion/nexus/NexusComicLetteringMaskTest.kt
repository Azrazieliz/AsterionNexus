package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusComicLetteringMaskTest{
    private val w=40;private val h=32
    private val box=NexusComicLetteringMask.Box(7,7,33,25)
    private fun rgb(r:Int,g:Int,b:Int)=0xff000000.toInt() or (r shl 16) or (g shl 8) or b
    private fun gradient()=IntArray(w*h){i->val x=i%w;val y=i/w;rgb(135+x*2,120+y*2,100+x+y)}
    @Test fun nonflatBackgroundReconstructedOnlyAtSupportedInkPixels(){
        val background=gradient()
        val source=background.copyOf()
        for(x in listOf(10,18,26))for(y in 11..21)source[y*w+x]=0xff000000.toInt()
        val plan=NexusComicLetteringMask.plan(source,w,h,listOf(box))!!
        assertFalse(plan.lightInk);assertEquals(33,plan.pixels)
        for(i in source.indices){
            if(plan.mask[i])assertEquals(background[i],plan.background[i])
            else assertEquals(background[i],source[i])
        }
        assertTrue(plan.heldOut>24);assertTrue(plan.heldOutMaximum<=1)
    }
    @Test fun lightLetteringOverDarkGradientSupported(){
        val source=IntArray(w*h){i->val x=i%w;val y=i/w;rgb(30+x,20+y,25+x/2)}
        for(x in listOf(10,18,26))for(y in 11..21)source[y*w+x]=0xffffffff.toInt()
        assertTrue(NexusComicLetteringMask.plan(source,w,h,listOf(box))!!.lightInk)
    }
    @Test fun texturedOrConnectedOutsideArtworkIsNotReconstructed(){
        val source=gradient()
        for(y in 0 until h)source[y*w+19]=0xff000000.toInt()
        assertNull(NexusComicLetteringMask.plan(source,w,h,listOf(box)))
        val texture=IntArray(w*h){i->if((i+i/w)%2==0)0xffbbbbbb.toInt() else 0xff222222.toInt()}
        assertNull(NexusComicLetteringMask.plan(texture,w,h,listOf(box)))
    }
    @Test fun periodicScreentoneRecoversOnlyObservedLatticePhases(){
        val background=IntArray(w*h){i->val x=i%w;val y=i/w;val v=if((x%4==0)&&(y%3==0))165 else 225;rgb(v,v,v)}
        val source=background.copyOf()
        for(x in listOf(10,18,26))for(y in 11..21)source[y*w+x]=0xff000000.toInt()
        val plan=NexusComicLetteringMask.plan(source,w,h,listOf(box))!!
        assertEquals("local-periodic-ink-mask/1",plan.method)
        assertEquals(4,plan.periodX);assertEquals(3,plan.periodY)
        assertEquals(33,plan.pixels);assertFalse(plan.lightInk)
        for(i in source.indices)if(plan.mask[i])assertEquals(background[i],plan.background[i])
            else assertEquals(background[i],source[i])
        assertEquals(0,plan.heldOutMaximum)
        for(y in 0..10)source[y*w+19]=0xff000000.toInt()
        assertNull(NexusComicLetteringMask.plan(source,w,h,listOf(box)))
    }
    @Test fun nonperiodicLineworkIsReconstructedFromBothVisibleSides(){
        val background=IntArray(w*h){i->val x=i%w;val y=i/w
            val v=when(y){in 9..11->148;in 16..17->186;in 24..26->155;else->205}
            rgb(v+x,v+x-7,v+x-13)}
        val source=background.copyOf()
        for(x in listOf(10,18,26))for(y in 11..21)source[y*w+x]=0xff000000.toInt()
        val plan=NexusComicLetteringMask.plan(source,w,h,listOf(box))!!
        assertEquals("local-directional-ink-mask/1",plan.method)
        assertEquals("horizontal",plan.direction)
        assertEquals(33,plan.pixels)
        for(i in source.indices)if(plan.mask[i])assertEquals(background[i],plan.background[i])
            else assertEquals(background[i],source[i])
        // A visible discontinuity cannot be invented under the lettering.
        for(y in 10..20)source[y*w+38]=0xff000000.toInt()
        assertNull(NexusComicLetteringMask.plan(source,w,h,listOf(box)))
    }
    @Test fun verticalNonperiodicLineworkHasIndependentEvidence(){
        val background=IntArray(w*h){i->val x=i%w;val y=i/w
            val v=when(x){in 9..11->140;in 16..17->173;in 24..26->160;else->205}
            rgb(v+y,v+y-7,v+y-13)}
        val source=background.copyOf()
        for(x in listOf(10,18,26))for(y in 11..21)source[y*w+x]=0xff000000.toInt()
        val plan=NexusComicLetteringMask.plan(source,w,h,listOf(box))!!
        assertEquals("vertical",plan.direction);assertEquals(33,plan.pixels)
        for(i in source.indices)if(plan.mask[i])assertEquals(background[i],plan.background[i])
    }
    @Test fun unexplainedColorAndCompetingInkPolaritiesAreRejected(){
        val source=gradient()
        for(y in 11..21){source[y*w+10]=0xff000000.toInt();source[y*w+20]=0xffffffff.toInt()}
        assertNull(NexusComicLetteringMask.plan(source,w,h,listOf(box)))
        for(y in 11..21)source[y*w+20]=0xffff0000.toInt()
        assertNull(NexusComicLetteringMask.plan(source,w,h,listOf(box)))
    }
}
