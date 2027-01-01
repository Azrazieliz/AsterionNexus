package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgDerivedPreviewCache
import com.openlocal.office.core.FgEmbeddedPackagePreview
import com.openlocal.office.core.FgModelPreviewDependencies
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.FgRounderVideoPreviews
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTextPagePreview
import java.io.IOException

/** Shared original-derived cloud preview route for the provider catalogue
 * and its exact independently verified Library registration. The producer
 * key names the physical cloud object, not the particular screen/database
 * through which it was selected. Cached pixels never retain originals. */
internal data class NexusCloudPreviewSource(
    val scope:String,val path:String,val name:String,val size:Long,val modified:Long,
    val objectId:String,val checksum:String?,val book:Boolean
){
    val kind:String get()=NexusMediaPreviews.cacheKind(path,book)
    val key:String get()=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,objectId,size,modified,kind,checksum)
    val audioSignalKey:String? get()=if(kind=="audio-cover"&&checksum!=null)FgDerivedPreviewCache.cloudPreparedIdentity(
        scope,path,objectId,size,modified,com.openlocal.office.core.FgAudioSignalPreview.KIND,checksum)else null
    val oldKey:String get()=FgDerivedPreviewCache.cloudIdentity(scope,path,objectId,size,modified,kind)
    val textKey:String? get()=if(NexusTextPagePreview.supports(path))FgDerivedPreviewCache.cloudPreparedIdentity(
        scope,path,objectId,size,modified,FgTextPagePreview.KIND,checksum) else null
    val linkedModel:Boolean get()=NexusFilamentPreview.supports(path)
    val textPage:Boolean get()=NexusTextPagePreview.supports(path)
    val canAdoptRegistered:Boolean get()=kind in setOf("original-still","visible","audio-cover")&&!linkedModel&&!textPage
    fun linked(c:Context):String?=if(linkedModel)FgModelPreviewDependencies.cached(c,scope,path,objectId,size,modified,checksum)else null
    fun valid(image:Bitmap)=kind!="visible"||!FgRounderVideoPreviews.isVideo(path)||FgRounderVideoPreviews.usableFrame(image)

    fun uri()=FgTeraboxDocumentsProvider.uriForAccountSelection(scope,
        FgCloudRevision.Selection(path,objectId.toLong(),size,modified,checksum))

    /** Cache lookup is independent of transport. A weak clock-only legacy
     * preview remains usable for its exact original revision, but is not
     * promoted as a text or linked-resource content proof. */
    private fun keys(link:String?)=buildList{
        link?.let{add(it)}
        add(key)
        // A clock-only payload did not retain the original checksum.
        // Once a checksum is known, it cannot certify that content merely
        // because the provider reused its identity/clock/extent.
        if(!textPage&&modified>0&&checksum==null)add(oldKey)
        textKey?.let{add(it)}
        audioSignalKey?.let{add(it)}
        if(path.endsWith(".glb",true)&&checksum!=null)add(FgDerivedPreviewCache.cloudPreparedIdentity(
            scope,path,objectId,this@NexusCloudPreviewSource.size,modified,NexusFilamentPreview.STATIC_GEOMETRY_KIND,checksum))
        // Existing exact geometry-only OBJ previews were admitted only
        // when no MTL/usemtl references existed. Preserve their original
        // producer identity, never promote them to a material render.
        if(path.endsWith(".obj",true)&&checksum!=null)add(FgDerivedPreviewCache.cloudPreparedIdentity(
            scope,path,objectId,this@NexusCloudPreviewSource.size,modified,NexusMeshPreview.KIND,checksum))
    }.distinct()
    fun cachedMemory(c:Context,targetEdge:Int=0):Bitmap?{
        if(!FgTeraboxClient.retainedScopeActive(c,scope)||(textPage||linkedModel)&&modified<=0||textPage&&checksum==null)return null
        // A linked-resource model may have a changing dependency roster.
        // Its token is checked on the background path, not through SQLite
        // from composition. Self-contained exact models can reuse warm pixels.
        for(identity in keys(null)){
            val pixels=FgDerivedPreviewCache.peekDurableMemory(c,identity,targetEdge)?:continue
            if(valid(pixels)&&FgTeraboxClient.retainedScopeActive(c,scope))return pixels
        }
        return null
    }
    fun hasDurable(c:Context,includeLinked:Boolean=true):Boolean{
        if(!FgTeraboxClient.retainedScopeActive(c,scope)||
            (textPage||linkedModel)&&modified<=0||textPage&&checksum==null)return false
        return keys(if(includeLinked)linked(c)else null).any{identity->
            if(kind=="visible"&&FgRounderVideoPreviews.isVideo(path)){
                // A syntactically intact old WebP can still contain a black/
                // rejected poster. Use the same real frame predicate as the
                // original producer; invalid derived pixels cannot close
                // pending coverage merely because their hash is intact.
                FgDerivedPreviewCache.hasVerifiedDurable(c,identity)&&FgDerivedPreviewCache.loadDurable(c,identity){valid(it)}!=null
            }else FgDerivedPreviewCache.hasVerifiedDurable(c,identity)
        }
    }
    fun durable(c:Context,targetEdge:Int=0):Bitmap?{
        if(!FgTeraboxClient.retainedScopeActive(c,scope)||
            (textPage||linkedModel)&&modified<=0||textPage&&checksum==null)return null
        val link=linked(c)
        for(identity in keys(link)){
            val pixels=FgDerivedPreviewCache.loadDurable(c,identity,{valid(it)},targetEdge)?:continue
            if(identity==link&&linked(c)!=link)continue
            if(valid(pixels)&&FgTeraboxClient.retainedScopeActive(c,scope))return pixels
        }
        return null
    }

    fun produce(c:Context,client:FgTeraboxClient,regenerate:Boolean=false):Bitmap?{
        require(modified>0&&size>0&&objectId.matches(Regex("[1-9][0-9]*")))
        client.requireScope(scope)
        val previews=FgRounderOriginalPreviews(c,client)
        return when{
            NexusUgoiraDrawable.supports(name)->FgDerivedPreviewCache.load(c,key,{
                val decoded=NexusOriginalImage.decode(c,uri(),androidx.compose.ui.unit.IntSize(1920,1920),ugoiraExpected=true)
                try{
                    val animation=decoded.drawable as? NexusUgoiraDrawable?:throw IOException("Original Ugoira preview unavailable")
                    client.requireScope(scope)
                    FgDerivedPreviewCache.Produced(animation.firstFrame(),checksum!=null)
                }finally{decoded.close()}
            },false)
            linkedModel->NexusFilamentPreview.prepareCloud(c,client,path,name,size,modified,objectId,checksum)
            NexusMeshPreview.supports(name)->NexusMeshPreview.prepareCloud(c,client,path,name,size,modified,objectId,checksum)
            FgEmbeddedPackagePreview.supported(name)->FgEmbeddedPackagePreview.prepareCloud(c,client,path,name,size,modified,objectId,checksum)
                ?:if(textPage)NexusTextPagePreview.prepareCloud(c,client,path,name,size,modified,objectId,checksum) else null
            textPage->NexusTextPagePreview.prepareCloud(c,client,path,name,size,modified,objectId,checksum)
            kind=="audio-cover"->previews.prepareAudioArtwork(path,size,modified,objectId,checksum)
                ?:previews.prepareAudioSignal(path,size,modified,objectId,checksum)
            book->NexusBookCovers.load(c,uri(),name,size,modified,objectId,regenerate)
            kind=="original-still"||kind=="visible"->if(regenerate)
                previews.restoreOriginalPreview(path,size,modified,objectId,checksum)
                else previews.prepareOriginalPreview(path,size,modified,objectId,checksum)
            else->throw IOException("No admitted original preview producer")
        }
    }
}
