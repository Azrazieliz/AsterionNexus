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
    data class Dependencies(val uris:List<Uri>,val available:Boolean,val catalog:Boolean=false,val automatic:Boolean=false)
    fun dependencies(c:Context,source:Uri,revision:String,project:String?):Dependencies?{
        val selected=key(source,revision,emptyList(),project)
        val store=dependencyPrefs(c)
        val raw=store.getString(selected,null)?:return null
        val catalog=store.getBoolean(selected+"-catalog",false)
        if(catalog)require(NexusJournalWire.admitLocal(NexusJournalWire.utf8Extent(raw)))
        val rows=JSONArray(raw);require(catalog||rows.length()<=256)
        val uris=(0 until rows.length()).map{Uri.parse(rows.getString(it))}
        require(uris.distinct().size==uris.size&&uris.all{it.scheme=="content"&&it!=source}){"Invalid retained cooperating file selection"}
        return Dependencies(uris,uris.all{NexusRetainedRead.has(c,it)},catalog,catalog&&store.getBoolean(selected+"-automatic",false))
    }
    fun rememberDependencies(c:Context,source:Uri,revision:String,project:String?,uris:List<Uri>,catalog:Boolean=false,automatic:Boolean=false){
        require(!automatic||catalog)
        require((catalog||uris.size<=256)&&uris.distinct().size==uris.size&&uris.all{it.scheme=="content"&&it!=source})
        if(catalog){
            require(uris.all{it.authority==c.packageName+".native-review"})
            require(NexusJournalWire.admitLocal(Math.multiplyExact(maxOf(1,uris.size).toLong(),768L),2))
        }
        uris.forEach{NexusRetainedRead.retain(c,it)}
        val selected=key(source,revision,emptyList(),project)
        val store=dependencyPrefs(c)
        val edit=store.edit().putString(selected,JSONArray(uris.map{it.toString()}).toString()).putBoolean(selected+"-catalog",catalog).putBoolean(selected+"-automatic",automatic)
        if(catalog){
            val retained=uris.map{NexusPrivateReviewSource.parse(c,it)}.map{it.namespace+":"+it.revision}.toSet()
            edit.putStringSet(selected+"-active",store.getStringSet(selected+"-active",emptySet()).orEmpty().intersect(retained))
        }else edit.remove(selected+"-active")
        check(edit.commit()){"Could not retain cooperating file selection"}
    }
    fun catalogActive(c:Context,source:Uri,revision:String,project:String?):Set<Pair<String,String>>{
        val selected=key(source,revision,emptyList(),project)
        return dependencyPrefs(c).getStringSet(selected+"-active",emptySet()).orEmpty().map{identity->
            val parts=identity.split(':',limit=2);require(parts.size==2&&NexusCorpusProtocol.uuid.matches(parts[0])&&NexusCorpusProtocol.sha.matches(parts[1]))
            parts[0] to parts[1]
        }.toSet()
    }
    @Synchronized fun noteCatalogSource(c:Context,source:Uri,revision:String,project:String?,namespace:String,sourceRevision:String,active:Boolean){
        require(NexusCorpusProtocol.uuid.matches(namespace)&&NexusCorpusProtocol.sha.matches(sourceRevision))
        val selected=key(source,revision,emptyList(),project)
        val store=dependencyPrefs(c);require(store.getBoolean(selected+"-catalog",false))
        val ids=store.getStringSet(selected+"-active",emptySet()).orEmpty().toMutableSet()
        val identity=namespace+":"+sourceRevision
        if(active)ids.add(identity)else ids.remove(identity)
        check(store.edit().putStringSet(selected+"-active",ids).commit()){"Could not retain active source selection"}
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
        // Exact public grant locators can be needed by retained native
        // tasks long after opening a different document. Never evict them
        // merely because another 32 openings occurred.
        check(edit.putString(key(source,revision,dependencies,project),JSONObject().put("uri",saved.uri.toString())
            .put("digest",saved.digest).put("durable",saved.durable).put("saved",System.currentTimeMillis()).toString()).commit()){
            "Could not retain the exact public opening"
        }
    }
    fun forget(c:Context,source:Uri,revision:String,dependencies:List<Uri>,project:String?=null){
        prefs(c).edit().remove(key(source,revision,dependencies,project)).apply()
    }
}
