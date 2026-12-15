package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Size
import com.openlocal.office.core.FgDerivedPreviewCache
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.FgRounderVideoPreviews
import com.openlocal.office.core.ReaderCovers
import java.io.IOException
import java.io.InterruptedIOException

/** Original-derived WebP lane shared by the device gallery and background
 * preparation. A weak/missing provider metadata revision is display-only;
 * it cannot be advertised as durable or used as an acquisition proof. */
internal object NexusDevicePreviews {
    private val P=NexusCorpusProtocol
    internal fun kind(name:String,mime:String):String?=when{
        mime.startsWith("image/")->"still"
        mime.startsWith("video/")->"video"
        mime in setOf("application/pdf","application/epub+zip","application/vnd.comicbook+zip","application/vnd.comicbook-rar")||
            name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT) in setOf("pdf","epub","cbz","cbr")||
            NexusFolderPolicy.visible("Books",name,mime,false)->"book"
        else->null
    }
    internal fun key(uri:String,identity:String,kind:String)=
        FgDerivedPreviewCache.identity("nexus-device-preview-v1",uri,identity,kind)
    private fun checkThread(){if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Preview interrupted")}
    fun durationKey(uri:Uri,size:Long,modified:Long):String?=
        NexusDeviceRevision.Observation(size,modified).revision(uri)?.identity()
    private fun decodeOriginal(c:Context,uri:Uri,name:String,kind:String,size:Long,
        measured:java.util.function.LongConsumer=java.util.function.LongConsumer{}):Bitmap?{
        checkThread()
        return when(kind){
            "still"->FgRounderOriginalPreviews.decodePreviewSource(ImageDecoder.createSource(c.contentResolver,uri))
            "video"->{
                val decoder=MediaMetadataRetriever()
                try{decoder.setDataSource(c,uri);FgRounderVideoPreviews.frame(decoder,measured)}
                finally{decoder.release()}
            }
            else->if(name.endsWith(".cbr",true)||name.endsWith(".rar",true))
                NexusRarBook.scopedDocument(c,uri).use(NexusBookCovers::raster)
            else ReaderCovers.generateBitmap(c,uri,name,size)
        }
    }
    fun load(c:Context,uri:Uri,name:String,mime:String,bytes:Long,modified:Long,durable:Boolean,regenerate:Boolean=false):Bitmap?{
        val kind=kind(name,mime)?:return null
        val displayPin=NexusDeviceDisplayPin(NexusObservedDeviceImage(bytes,modified))
        fun observed():NexusDeviceRevision? {
            checkThread()
            val facts=NexusDeviceRevision.observe(c,uri)
            P.require(displayPin.admit(facts?.size(),facts?.modified()),"STALE","Device preview source changed")
            return facts?.revision(uri)
        }
        val initial=observed()
        if(initial==null){
            if(durable)throw NexusCorpusProtocol.Denied("UNSUPPORTED","Provider has no retained size/time revision")
            // Unversioned originals may be decoded for display only.
            // Provider thumbnails are not authoritative original pixels.
            val image=decodeOriginal(c,uri,name,kind,bytes)
            try{observed()}catch(e:Exception){image?.recycle();throw e}
            return image
        }
        val cacheKey=key(uri.toString(),initial.identity(),kind)
        fun confirm(){
            checkThread()
            P.require(observed()==initial,"STALE","Device preview revision or permission changed")
        }
        confirm()
        var duration=-1L
        val generator=FgDerivedPreviewCache.Generator{
            confirm()
            val image=decodeOriginal(c,uri,name,kind,initial.size()){duration=it}?:throw IOException("No original-derived preview")
            try{
                if(kind=="video"&&!FgRounderVideoPreviews.usableFrame(image))throw IOException("No usable video frame")
                confirm()
                FgDerivedPreviewCache.Produced(image,true)
            }catch(e:Exception){image.recycle();throw e}
        }
        val bitmap=if(regenerate)FgDerivedPreviewCache.regenerate(c,cacheKey,generator)
            else FgDerivedPreviewCache.load(c,cacheKey,generator)
        confirm()
        if(durable&&!FgDerivedPreviewCache.hasVerifiedDurable(c,cacheKey))throw IOException("Persistent WebP not retained")
        if(kind=="video"&&duration>0L)com.openlocal.office.core.FgVideoTiming.remember(initial.identity(),duration)
        return bitmap
    }
    /** The inventory is an observation, not permission to read a changed
     * document. Re-open only the exact registered tree and observed revision. */
    fun prepare(c:Context,s:NexusCorpusConsent.Scope,e:NexusCorpusInventory.Entry):Boolean{
        if(kind(e.name,e.mime)==null)return false
        P.require(e.bytes>=0&&e.modified>0,"UNSUPPORTED","Provider exposes no stable metadata revision for persistent previews")
        val actual=NexusCorpusDevice.stat(c,s.root,e.path)
        P.require(!actual.directory&&NexusCorpusDevice.revision(s.root,actual)==e.revision&&actual.name==e.name,
            "STALE","Device document changed since inventory observation")
        val uri=NexusCorpusDevice.document(c,s.root,e.path)
        load(c,uri,e.name,e.mime,e.bytes,e.modified,true)?:throw IOException("No preview")
        val after=NexusCorpusDevice.stat(c,s.root,e.path)
        P.require(NexusCorpusDevice.revision(s.root,after)==e.revision&&after.name==e.name,"STALE","Device document changed during preview")
        return true
    }
}
