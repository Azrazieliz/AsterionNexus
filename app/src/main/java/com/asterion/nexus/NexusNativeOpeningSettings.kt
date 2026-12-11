package com.asterion.nexus

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Remember an owner-selected public configuration for one exact opening.
 * No private signing keys, learned rights or package-provided grants are stored. */
internal object NexusNativeOpeningSettings {
    data class Saved(val uri:Uri,val digest:String,val durable:Boolean)
    fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_native_opening_settings",Context.MODE_PRIVATE)
    internal fun openingKey(source:String,revision:String,dependencies:List<String>,project:String?=null):String{
        val value=JSONArray().put(source).put(revision).put(JSONArray(dependencies))
        if(project!=null)value.put(project)
        return digest(value.toString().toByteArray(Charsets.UTF_8))
    }
    private fun key(source:Uri,revision:String,dependencies:List<Uri>,project:String?)=
        openingKey(source.toString(),revision,dependencies.map{it.toString()},project)
    private fun dependencyPrefs(c:Context)=c.getSharedPreferences("nexus_native_dependency_selection",Context.MODE_PRIVATE)
    data class Dependencies(val uris:List<Uri>,val available:Boolean)
    fun dependencies(c:Context,source:Uri,revision:String,project:String?):Dependencies?{
        val raw=dependencyPrefs(c).getString(key(source,revision,emptyList(),project),null)?:return null
        val rows=JSONArray(raw);require(rows.length()<=256)
        val uris=(0 until rows.length()).map{Uri.parse(rows.getString(it))}
        require(uris.distinct().size==uris.size&&uris.all{it.scheme=="content"&&it!=source}){"Invalid retained cooperating file selection"}
        return Dependencies(uris,uris.all{NexusRetainedRead.has(c,it)})
    }
    fun rememberDependencies(c:Context,source:Uri,revision:String,project:String?,uris:List<Uri>){
        require(uris.size<=256&&uris.distinct().size==uris.size&&uris.all{it.scheme=="content"&&it!=source})
        uris.forEach{NexusRetainedRead.retain(c,it)}
        check(dependencyPrefs(c).edit().putString(key(source,revision,emptyList(),project),
            JSONArray(uris.map{it.toString()}).toString()).commit()){"Could not retain cooperating file selection"}
    }
    fun read(c:Context,source:Uri,revision:String,dependencies:List<Uri>,project:String?=null):Saved?=runCatching{
        val raw=prefs(c).getString(key(source,revision,dependencies,project),null)?:return null
        val value=JSONObject(raw)
        Saved(Uri.parse(value.getString("uri")),value.getString("digest"),value.getBoolean("durable")).also{
            require(it.uri.scheme=="content"&&it.digest.matches(Regex("[a-f0-9]{64}")))
            require(NexusRetainedRead.has(c,it.uri))
        }
    }.getOrNull()
    fun remember(c:Context,source:Uri,revision:String,dependencies:List<Uri>,saved:Saved,project:String?=null){
        require(saved.uri.scheme=="content"&&saved.digest.matches(Regex("[a-f0-9]{64}")))
        NexusRetainedRead.retain(c,saved.uri)
        val store=prefs(c);val edit=store.edit()
        val records=store.all.entries.mapNotNull{(key,value)->runCatching{key to JSONObject(value as String).getLong("saved")}.getOrNull()}
            .sortedByDescending{it.second}
        records.drop(31).forEach{edit.remove(it.first)}
        edit.putString(key(source,revision,dependencies,project),JSONObject().put("uri",saved.uri.toString())
            .put("digest",saved.digest).put("durable",saved.durable).put("saved",System.currentTimeMillis()).toString()).apply()
    }
    fun forget(c:Context,source:Uri,revision:String,dependencies:List<Uri>,project:String?=null){
        prefs(c).edit().remove(key(source,revision,dependencies,project)).apply()
    }
}
