package com.azrael.galleryflow

import com.azrael.pixivdumpsync.AlohaSources
import com.azrael.pixivdumpsync.ProviderRetirement
import com.azrael.pixivdumpsync.SiteControls

/** Manual authorization belongs to exactly one saved source tuple, not
 * every matching host. It changes neither Include nor recurring consent. */
internal object GalleryRequestScope {
    fun saved(record:EntityRecord)=SourceEntity(record.source,record.entityId,record.displayName,
        record.canonicalUrl,record.kind)

    /** A publisher adapter that recognizes the host but does not understand
     * the selected profile may return its default root. Never expand it. */
    internal fun sameSelection(address:String,entity:SourceEntity):Boolean{
        if(SiteControls.sameRegistration(address,entity.canonicalUrl))return true
        val requested=runCatching{java.net.URI(address)}.getOrNull()?:return false
        val actual=runCatching{java.net.URI(entity.canonicalUrl)}.getOrNull()?:return false
        val publisher=SiteControls.key(address)
        return requested.scheme=="https"&&actual.scheme=="https"&&
            requested.userInfo==null&&actual.userInfo==null&&
            requested.port==-1&&actual.port==-1&&
            requested.rawFragment==null&&actual.rawFragment==null&&
            (requested.host==actual.host || publisher=="buondua.net"&&
                SiteControls.key(entity.canonicalUrl)==publisher)&&
            requested.rawPath.orEmpty().trimEnd('/')==actual.rawPath.orEmpty().trimEnd('/')&&
            requested.rawQuery==actual.rawQuery
    }

    fun resolve(context:android.content.Context,address:String):SourceEntity {
        require(!com.azrael.pixivdumpsync.RegistrationMedia.removedGallerySource(address)){
            com.azrael.pixivdumpsync.RegistrationMedia.GALLERY_SOURCE_REMOVED
        }
        require(GalleryListing.retainable(address) &&
            !ProviderRetirement.isRetired(address)){"Choose an exact supported HTTPS page"}
        val entity=AdapterRegistry.forUrl(address,context).resolveEntity(address)
        check(sameSelection(address,entity)){
            "This website did not identify the selected collection. Choose an exact gallery or supported listing."
        }
        return entity
    }

    private fun matchesHost(entity:EntityRecord,host:String?):Boolean{
        if(host==null)return true
        val actual=SiteControls.key(entity.canonicalUrl)
        return actual.isNotBlank()&&(actual==host || actual=="buondua.net"&&host=="buondua.com")
    }

    fun exact(entities:List<EntityRecord>,id:String?,host:String?,source:String?):EntityRecord?{
        if(id.isNullOrBlank()&&host.isNullOrBlank())return null
        if(id=="site:all"&&host==null&&source==null)return null
        val matches=entities.filter{
            if(it.source==SourceId.FOUR_K_GIRL||ProviderRetirement.isRetired(it.canonicalUrl))return@filter false
            if(source!=null && it.source.wireName!=source || !matchesHost(it,host))return@filter false
            if(id!=null)it.entityId==id
            // Pre-identity host-only jobs referred to bundled home pages.
            // A path the owner later added is never a replacement grant.
            else it.kind=="site" && AlohaSources.all.any{site->
                SiteControls.sameRegistration(site.url,it.canonicalUrl)
            }
        }
        return matches.singleOrNull()
    }

    /** If the publisher does not return the saved boundary, neither an
     * empty page nor an arbitrary prefix proves the intervening gap closed. */
    fun checkedHead(rows:Sequence<GalleryRef>,cursor:String?,lost:()->Unit={}):List<GalleryRef>{
        if(cursor.isNullOrBlank())return rows.take(1).toList()
        val fresh=ArrayList<GalleryRef>()
        for(row in rows.take(101)){
            if(row.stableId==cursor)return fresh
            fresh.add(row)
        }
        lost()
        throw AdapterException("The previous gallery was not reached. Use Backfill to reconcile history.")
    }

    fun select(entities:List<EntityRecord>,id:String?,host:String?,source:String?,
               automatic:(EntityRecord)->Boolean):List<EntityRecord>{
        if(id==null&&host==null&&source==null)return entities.filter{it.selected&&
            !com.azrael.pixivdumpsync.RegistrationMedia.removedGallerySource(it.canonicalUrl)&&automatic(it)}
        val entity=exact(entities,id,host,source)
            ?:throw AdapterException("The selected gallery registration changed or is ambiguous. Choose its source again.")
        require(!com.azrael.pixivdumpsync.RegistrationMedia.removedGallerySource(entity.canonicalUrl)){
            com.azrael.pixivdumpsync.RegistrationMedia.GALLERY_SOURCE_REMOVED
        }
        return listOf(entity)
    }
}
