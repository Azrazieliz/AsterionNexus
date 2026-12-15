package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PowerChangesTest {
    @Test fun rapidOffOnDoesNotRetainOldResumeOrCancelNewJobs(){
        val queued=ArrayList<Runnable>()
        val changes=PowerChanges{queued.add(it)}
        val calls=ArrayList<String>()
        val old=changes.ticket()
        changes.dispatch(old){calls.add("stale resume")}
        changes.dispatch(changes.replace()){calls.add("stale stop")}
        val current=changes.replace()
        changes.dispatch(current){calls.add("current resume")}
        queued.forEach{it.run()}
        assertEquals(listOf("current resume"),calls)
        assertFalse(changes.active(old))
        assertTrue(changes.active(current))
    }
    @Test fun aRunningStopCanObserveAReplacementBeforeStartingAnotherEffect(){
        val queued=java.util.ArrayDeque<Runnable>()
        val changes=PowerChanges{queued.add(it)}
        val events=ArrayList<String>()
        val stop=changes.replace()
        changes.dispatch(stop){
            events.add("stop in flight")
            changes.dispatch(changes.replace()){events.add("restart")}
            if(changes.active(stop))events.add("cancel all")
        }
        while(queued.isNotEmpty())queued.removeFirst().run()
        assertEquals(listOf("stop in flight","restart"),events)
    }
}
