package com.asterion.nexus

import android.content.Context
import android.content.Intent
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
    private fun key(source:Uri,revision:String,dependencies:List<Uri>)=
        digest(JSONArray().put(source.toString()).put(revision).put(JSONArray(dependencies.map{it.toString()})).toString().toByteArray(Charsets.UTF_8))
    fun read(c:Context,source:Uri,revision:String,dependencies:List<Uri>):Saved?=runCatching{
        val raw=prefs(c).getString(key(source,revision,dependencies),null)?:return null
        val value=JSONObject(raw)
        Saved(Uri.parse(value.getString("uri")),value.getString("digest"),value.getBoolean("durable")).also{
            require(it.uri.scheme=="content"&&it.digest.matches(Regex("[a-f0-9]{64}")))
            require(c.contentResolver.persistedUriPermissions.any{grant->grant.uri==it.uri&&grant.isReadPermission})
        }
    }.getOrNull()
    fun remember(c:Context,source:Uri,revision:String,dependencies:List<Uri>,saved:Saved){
        require(saved.uri.scheme=="content"&&saved.digest.matches(Regex("[a-f0-9]{64}")))
        c.contentResolver.takePersistableUriPermission(saved.uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        require(c.contentResolver.persistedUriPermissions.any{it.uri==saved.uri&&it.isReadPermission})
        val store=prefs(c);val edit=store.edit()
        val records=store.all.entries.mapNotNull{(key,value)->runCatching{key to JSONObject(value as String).getLong("saved")}.getOrNull()}
            .sortedByDescending{it.second}
        records.drop(31).forEach{edit.remove(it.first)}
        edit.putString(key(source,revision,dependencies),JSONObject().put("uri",saved.uri.toString())
            .put("digest",saved.digest).put("durable",saved.durable).put("saved",System.currentTimeMillis()).toString()).apply()
    }
    fun forget(c:Context,source:Uri,revision:String,dependencies:List<Uri>){
        prefs(c).edit().remove(key(source,revision,dependencies)).apply()
    }
}
