package com.azrael.pixivdumpsync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Durable owner-scoped manual request journal. Claim never deletes a request.
 * Provider content and the actual archive cursor remain in AppDb. */
internal object PixivBackfillRequests {
    private const val PREFS="asterion_pixiv_manual_backfill_v1"
    private const val KEY="queued_requests"
    private val activeClaims=mutableSetOf<String>()
    data class Request(val id:String,val owner:String,val artist:String?,val selectedOnly:Boolean,val state:String)
    private fun prefs(c:Context)=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    private fun load(c:Context):List<JSONObject>{
        // Do not silently erase a corrupt or unattributed old queue.
        val a=JSONArray(prefs(c).getString(KEY,"[]"))
        val rows=(0 until a.length()).map{a.getJSONObject(it)}
        var changed=false
        for(row in rows){
            if(row.optString("id").isBlank()){row.put("id",UUID.randomUUID().toString());changed=true}
            if(!row.has("state")){row.put("state","ready");changed=true}
            if(row.optString("state")=="running"&&row.getString("id") !in activeClaims){
                row.put("state","ready").put("due_ms",0L);changed=true
            }
        }
        check(rows.map{it.getString("id")}.distinct().size==rows.size){"Duplicate Pixiv backfill journal identity"}
        if(changed)save(c,rows)
        return rows
    }
    private fun save(c:Context,rows:List<JSONObject>){
        val a=JSONArray();rows.forEach{a.put(it)}
        check(prefs(c).edit().putString(KEY,a.toString()).commit()){"Cannot retain manual Pixiv requests"}
    }
    private fun decode(row:JSONObject)=Request(row.getString("id"),row.optString("account"),
        row.optString("artist").takeIf{it.isNotBlank()},row.optBoolean("selected_only",true),row.getString("state"))
    @Synchronized fun enqueue(c:Context,owner:String,artist:String?,selectedOnly:Boolean,retry:Boolean=false):Request{
        require(owner.matches(Regex("[0-9]+"))&&(artist==null||artist.matches(Regex("[0-9]+"))))
        val rows=load(c)
        val old=rows.firstOrNull{it.optString("account")==owner&&it.optString("artist")==artist.orEmpty()&&
            it.optBoolean("selected_only",true)==selectedOnly}
        if(old!=null){
            if(retry&&old.getString("state")!="running"){old.put("state","ready").put("due_ms",0L).put("attempts",0);save(c,rows)}
            return decode(old)
        }
        val row=JSONObject().put("id",UUID.randomUUID().toString()).put("account",owner)
            .put("artist",artist.orEmpty()).put("selected_only",selectedOnly)
            .put("requested_ms",System.currentTimeMillis()).put("state","ready")
        save(c,rows+row)
        return decode(row)
    }
    @Synchronized fun next(c:Context,owner:String):Request?=load(c).firstOrNull{
        it.optString("account")==owner&&it.getString("state")=="ready"&&it.optLong("due_ms")<=System.currentTimeMillis()
    }?.let(::decode)
    @Synchronized fun nextDelay(c:Context,owner:String):Long?=load(c).filter{
        it.optString("account")==owner&&it.getString("state")=="ready"
    }.minOfOrNull{(it.optLong("due_ms")-System.currentTimeMillis()).coerceAtLeast(0L)}
    @Synchronized fun claim(c:Context,id:String,owner:String):Request{
        val rows=load(c)
        val row=rows.singleOrNull{it.getString("id")==id&&it.optString("account")==owner}
            ?:error("Manual request no longer belongs to this account")
        check(row.getString("state")=="ready"&&row.optLong("due_ms")<=System.currentTimeMillis()){"Manual request is not ready"}
        row.put("state","running");save(c,rows)
        activeClaims.add(id)
        return decode(row)
    }
    @Synchronized fun finish(c:Context,id:String,owner:String,completed:Boolean,retry:Boolean=false){
        try{
            val rows=load(c)
            val row=rows.singleOrNull{it.getString("id")==id&&it.optString("account")==owner}?:return
            if(row.getString("state")!="running"||id !in activeClaims)return
            if(completed)save(c,rows.filterNot{it===row})
            else if(retry){
                val attempt=row.optInt("attempts").coerceIn(0,5)
                row.put("state","ready").put("attempts",attempt+1)
                    .put("due_ms",System.currentTimeMillis()+minOf(300_000L,15_000L*(1L shl attempt)))
                save(c,rows)
            }else{row.put("state","held");save(c,rows)}
        }finally{activeClaims.remove(id)}
    }
    /** Explicit foreground recovery only; never revive another account or
     * an old row whose account is not established. */
    @Synchronized fun recover(c:Context,owner:String):Int{
        require(owner.matches(Regex("[0-9]+")))
        check(SessionStore.verifiedAccount(c)==owner){"Reconnect the original Pixiv account first"}
        val rows=load(c)
        val resumable=rows.filter{it.optString("account")==owner&&it.getString("state") in setOf("ready","held")}
        if(resumable.isEmpty())return 0
        resumable.forEach{it.put("state","ready").put("due_ms",0L).put("attempts",0)}
        save(c,rows)
        return resumable.size
    }
    @Synchronized fun cancel(c:Context,owner:String){
        if(owner.isBlank())return
        val rows=load(c)
        save(c,rows.filterNot{it.optString("account")==owner})
        activeClaims.removeAll(rows.filter{it.optString("account")==owner}.map{it.getString("id")}.toSet())
    }
    @Synchronized fun isRunning(c:Context,id:String,owner:String):Boolean=load(c).any{
        it.optString("id")==id&&it.optString("account")==owner&&it.optString("state")=="running"
    }
    @Synchronized fun count(c:Context,owner:String):Int=load(c).count{it.optString("account")==owner}
}
