package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.azrael.pixivdumpsync.ProviderRetirement
import com.azrael.pixivdumpsync.RegistrationMedia
import org.json.JSONObject

/** Registration retirement is not a content rejection or a public-search filter. */
internal object NexusDownloadV11WebsitePolicy {
    private const val Removed = "ownerRemovedWebsite"
    private const val RemovedAt = "ownerRemovedWebsiteAt"
    private fun meta(source:Source)=runCatching{JSONObject(source.metadata)}.getOrDefault(JSONObject())
    fun removed(source:Source)=meta(source).optBoolean(Removed)
    fun historicalRemoval(url:String)=ProviderRetirement.isRetired(url)||RegistrationMedia.removedGallerySource(url)
    fun key(url:String)=RegistrationMedia.key(url).let{if(it=="twitter.com")"x.com" else it}
    fun registered(source:Source)=!meta(source).optBoolean("transient")&&
        !meta(source).optBoolean("gameMaintenanceOnly")&&meta(source).optString("legacyExactObjective").isBlank()
    fun retire(source:Source)=source.copy(enabled=false,
        metadata=meta(source).put(Removed,true).put(RemovedAt,System.currentTimeMillis()).toString())
    fun restore(source:Source)=source.copy(enabled=true,metadata=meta(source).apply{
        remove(Removed);remove(RemovedAt);put("ownerRegistered",true)
    }.toString())
    fun discoveryMetadata(metadata:JSONObject)=metadata.apply{remove(Removed);remove(RemovedAt)}
    fun continuous(source:Source):Source {
        if(!registered(source)||removed(source))return source
        if(historicalRemoval(source.url)&&!meta(source).optBoolean("ownerRegistered"))return retire(source)
        return source.copy(enabled=true)
    }
    fun mayRegisterAutomatically(url:String,retained:List<Source>)=
        !historicalRemoval(url)&&retained.none{removed(it)&&key(it.url)==key(url)}
}
