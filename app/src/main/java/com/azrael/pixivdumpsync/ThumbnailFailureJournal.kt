package com.azrael.pixivdumpsync

import android.content.Context
import java.net.URI
import java.security.MessageDigest

/** Bounded private diagnostics; no poster URLs, titles, cookies or credentials. */
internal object ThumbnailFailureJournal {
    private const val PREF="asterion_thumbnail_failures_v1"
    private val guard=Any()
    private fun host(address:String?):String=runCatching{
        URI(address.orEmpty()).host.orEmpty().lowercase().removePrefix("www.")
    }.getOrDefault("").take(80)
    fun record(context:Context,referer:String?,reason:String){
        val provider=host(referer)
        if(provider.isEmpty())return
        val id=MessageDigest.getInstance("SHA-256")
            .digest(referer.orEmpty().toByteArray(Charsets.UTF_8))
            .take(6).joinToString(""){"%02x".format(it.toInt() and 255)}
        val key="failure:"+provider+":"+id
        val now=System.currentTimeMillis()
        synchronized(guard){
            val prefs=context.getSharedPreferences(PREF,Context.MODE_PRIVATE)
            if(now-prefs.getLong("when:"+key,0L)<30_000L)return
            if(reason.isBlank())return
            val edit=prefs.edit().putLong("when:"+key,now).remove(key)
            // Bound the current store while dropping any old untyped
            // reasons. Keep keyed cooldown history, never provider text.
            val cutoff=now-7L*24L*60L*60L*1000L
            if(now-prefs.getLong("compact_at",0L)>=3_600_000L){
                for((name,value) in prefs.all){
                    if(name.startsWith("failure:")||
                        (name.startsWith("when:failure:")&&(value !is Long||value<cutoff)))edit.remove(name)
                }
                edit.putLong("compact_at",now)
            }
            edit.apply()
        }
    }
    // Export counts only. Older rows may contain free-form publisher text;
    // never pass that legacy field or the registered hostname to the clipboard.
    fun report(context:Context,limit:Int=25):String{
        val typed=context.getSharedPreferences(PREF,Context.MODE_PRIVATE).all
        val timestamps=typed.asSequence()
            .filter{it.key.startsWith("when:failure:")}
            .mapNotNull{it.value as? Long}.filter{it>0}
        val recent=java.util.PriorityQueue<Long>()
        val window=limit.coerceIn(1,50)
        for(time in timestamps){
            if(recent.size<window)recent.add(time)
            else if(time>(recent.peek()?:0L)){recent.poll();recent.add(time)}
        }
        if(recent.isEmpty())return ""
        return "Recent distinct poster failures: "+recent.size+
            (if(recent.size==window)" (at least)" else "")+
            " · latest "+java.util.Date(recent.maxOrNull()?:return "")
    }
}
