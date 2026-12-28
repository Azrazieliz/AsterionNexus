package com.asterion.nexus

import android.content.Context
import org.json.JSONObject

/** Operational discovery evidence, separate from a catalogue frontier or
 * owner pause. A failed poll never establishes account expiry, a missing
 * original, or completion of any historical inventory. */
internal object NexusDownloadV11SourceHealth {
    enum class State { CHECKED, INCOMPLETE, UNAVAILABLE }
    data class Observation(val state:State,val observedAt:Long,val retryAt:Long)
    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences("nexus_download_v11_source_health",Context.MODE_PRIVATE)
    private fun key(source:NexusDownloadV11Contract.Source,scope:NexusDownloadV11Contract.Scope)=
        NexusCorpusProtocol.digest(source.module+"\u0000"+source.id+"\u0000"+scope.name)
    private fun applicable(scope:NexusDownloadV11Contract.Scope)=scope==NexusDownloadV11Contract.Scope.HISTORY||
        scope==NexusDownloadV11Contract.Scope.RELEASES
    fun record(c:Context,source:NexusDownloadV11Contract.Source,scope:NexusDownloadV11Contract.Scope,
               state:State,at:Long,retryAt:Long){
        if(!applicable(scope))return
        // Never persist raw exceptions, query strings, cookies or source URLs.
        prefs(c).edit().putString(key(source,scope),JSONObject()
            .put("state",state.name).put("at",at).put("retryAt",retryAt).toString()).apply()
    }
    fun observed(c:Context,source:NexusDownloadV11Contract.Source,scope:NexusDownloadV11Contract.Scope):Observation?{
        if(!applicable(scope))return null
        return runCatching{
            val row=JSONObject(prefs(c).getString(key(source,scope),null)?:return null)
            Observation(State.valueOf(row.getString("state")),row.getLong("at"),row.getLong("retryAt"))
        }.getOrNull()
    }
}
