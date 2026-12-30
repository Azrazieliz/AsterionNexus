package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.openlocal.office.core.FgDerivedPreviewCache
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.ReaderCovers

/** One cover service for the existing native book surfaces. */
internal object NexusBookCovers{
    fun raster(archive:NexusRarBook):Bitmap{
        val candidates=(listOf(archive.coverIndex())+(0 until minOf(3,archive.count()))).distinct()
        var failure:Exception?=null
        for(index in candidates){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Cover cancelled")
            try{
                val bytes=archive.page(index)
                return FgRounderOriginalPreviews.decodePreviewSource(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)))
            }catch(cancelled:java.io.InterruptedIOException){throw cancelled}
            catch(error:Exception){failure=error}
        }
        throw java.io.IOException("No readable CBR cover",failure)
    }
    fun load(context:Context,uri:Uri,name:String,size:Long,modified:Long,objectId:String,regenerate:Boolean=false):Bitmap{
        if(!name.endsWith(".cbr",true)&&!name.endsWith(".rar",true))
            return ReaderCovers.load(context,uri,name,size,modified,objectId,regenerate)
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){
            val key=ReaderCovers.deviceKey("device-rar-cover",uri.toString(),size,modified,objectId)
            return FgDerivedPreviewCache.load(context,key){
                FgDerivedPreviewCache.Produced(NexusRarBook.scopedDocument(context,uri).use(::raster),
                    size>=0&&modified>0)
            }
        }
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val client=FgTeraboxClient.forScope(context,file.scope)
        client.requireScope(file.scope)
        val selected=FgTeraboxDocumentsProvider.revisionForUri(uri)
        val requested=NexusCloudPreviewKey.select(file.path,selected,file.size,size,modified,objectId)
        val indexed=if(selected?.md5==null||requested.modified<=0||requested.objectId.isEmpty())
            FgTeraboxSearchIndex.cachedPreviewMetadata(context,client,file.path,requested.size)else null
        val match=indexed?.takeIf{requested.accepts(it.size,it.modified,it.objectId)}
        val actualRevision=if(requested.modified>0)requested.modified else match?.modified?:0L
        val actualId=requested.objectId.ifEmpty{match?.objectId.orEmpty()}
        val length=if(requested.size>=0)requested.size else match?.size?:file.size
        val checksum=selected?.md5?:match?.checksum
        val key=FgDerivedPreviewCache.cloudPreparedIdentity(file.scope,file.path,actualId,length,actualRevision,"book-cover",checksum)
        val generator=FgDerivedPreviewCache.Generator{
            val pin=com.openlocal.office.core.FgCloudPreviewRevision.observe(client,file.scope,file.path,actualId,length,actualRevision,checksum)
            val exact=if(checksum!=null&&actualRevision>0&&actualId.isNotBlank()&&length>=0)
                FgTeraboxDocumentsProvider.uriForAccountSelection(file.scope,FgCloudRevision.Selection(file.path,actualId.toLong(),length,actualRevision,checksum))
                else uri
            val image=NexusRarBook.scopedCloudCover(context,exact).use(::raster)
            try{
                pin.verify(client)
                FgDerivedPreviewCache.Produced(image,pin.durable())
            }catch(changed:Exception){image.recycle();throw changed}
        }
        val bitmap=if(regenerate)FgDerivedPreviewCache.regenerate(context,key,generator)
            else FgDerivedPreviewCache.load(context,key,generator)
        client.requireScope(file.scope)
        return bitmap
    }
}
