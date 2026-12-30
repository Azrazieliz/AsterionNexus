package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class NexusAutomationPolicyTest {
    @Test fun defaultOnMasterAndIndependentChoicesAreDurableWithoutTouchingOtherWork() {
        val stored=mutableMapOf<String,Boolean>("app_power" to true)
        val pending=mapOf("original" to "exact-account/id/md5", "cursor" to "419:current-work")
        fun read()=NexusAutomationPolicy.readPersisted{stored[it]?:true}
        fun change(feature:NexusAutomationPolicy.Feature?,value:Boolean)=NexusAutomationPolicy.changePersisted(
            {stored[it]?:true},{key,next->stored[key]=next;true},feature,value)
        val all=NexusAutomationPolicy.Feature.entries
        assertTrue(read().master);assertTrue(all.all(read()::permits))
        assertTrue(change(NexusAutomationPolicy.Feature.JUNK,false))
        assertFalse(read().permits(NexusAutomationPolicy.Feature.JUNK))
        assertTrue(all.filterNot{it==NexusAutomationPolicy.Feature.JUNK}.all(read()::permits))
        assertTrue(change(null,false))
        assertTrue(all.none(read()::permits))
        assertTrue(change(NexusAutomationPolicy.Feature.DUPLICATES,false))
        assertTrue(change(null,true))
        assertFalse(read().permits(NexusAutomationPolicy.Feature.JUNK))
        assertFalse(read().permits(NexusAutomationPolicy.Feature.DUPLICATES))
        assertTrue(read().permits(NexusAutomationPolicy.Feature.RECOGNITION))
        assertTrue(read().permits(NexusAutomationPolicy.Feature.ORGANIZATION))
        assertTrue(read().permits(NexusAutomationPolicy.Feature.LOW_RATING))
        assertTrue(change(NexusAutomationPolicy.Feature.JUNK,true))
        assertFalse(change(NexusAutomationPolicy.Feature.JUNK,true))
        assertTrue(read().permits(NexusAutomationPolicy.Feature.JUNK))
        assertEquals(true,stored["app_power"])
        assertEquals(mapOf("original" to "exact-account/id/md5","cursor" to "419:current-work"),pending)
        assertEquals(setOf("app_power","master","feature_junk","feature_duplicates"),stored.keys)
    }
}
