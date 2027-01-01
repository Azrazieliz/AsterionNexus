package com.asterion.nexus

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/** The currently open exact-route web sessions are the only authority for
 * background service-worker requests. Closure wins over an in-flight check;
 * a false or exceptional verification cannot grant a background request. */
internal class NexusProtectedWebLeaseSet{
    private val current=ConcurrentHashMap<Any,()->Boolean>()
    fun acquire(verify:()->Boolean):Closeable{
        require(verify()){"Protected service-worker route unavailable"}
        val key=Any()
        current[key]=verify
        return Closeable{current.remove(key)}
    }
    fun permits():Boolean=current.entries.any{(key,verify)->
        runCatching{verify()}.getOrDefault(false)&&current[key]===verify
    }
}
