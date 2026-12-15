package com.azrael.pixivdumpsync

import java.util.concurrent.Executor

/** Requests invalidate earlier work immediately, even when a rapid OFF/ON
 * ends in the same boolean value. The caller supplies one serial I/O lane.
 * Process death discards these tickets; only the saved switch survives. */
internal class PowerChanges(private val executor:Executor){
    @Volatile private var latest=Any()
    fun ticket():Any=latest
    fun active(ticket:Any)=latest===ticket
    fun replace():Any=Any().also{latest=it}
    fun dispatch(ticket:Any,work:()->Unit){
        executor.execute{if(active(ticket))work()}
    }
}
