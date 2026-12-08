package com.azrael.pixivdumpsync

import com.azrael.galleryflow.AdaptiveFileFormat
import java.io.File
import java.util.Locale

/** Acquisition format policy only. The existing PDF reader and old Library
 * originals are deliberately outside this policy. */
internal object NexusBookOutputPolicy {
    fun required(category:String):String?=when(CloudOriginalRouting.category(category)){
        "books"->"EPUB"
        "comics"->"ZIP"
        else->null
    }
    fun requireName(category:String,name:String){
        val extension=name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        when(required(category)){
            "EPUB"->require(extension=="epub"){
                "Written books require a complete EPUB; obtain EPUB or reconstruct the source text before publication."
            }
            "ZIP"->require(extension in setOf("zip","cbz")){
                "Illustrated books require a complete ZIP/CBZ of image pages."
            }
        }
    }
    fun requireAdaptive(area:String?,kind:com.azrael.galleryflow.MediaKind,mime:String?){
        when(required(area.orEmpty())){
            "EPUB"->require(kind==com.azrael.galleryflow.MediaKind.FILE&&
                AdaptiveFileFormat.fromMime(mime)==AdaptiveFileFormat.EPUB){"Written book output must be EPUB"}
            "ZIP"->require(kind==com.azrael.galleryflow.MediaKind.FILE&&
                AdaptiveFileFormat.fromMime(mime)==AdaptiveFileFormat.CBZ){"Illustrated book output must be a verified ZIP/CBZ"}
        }
    }
    fun verify(category:String,name:String,file:File):String?{
        val format=required(category)?:return null
        requireName(category,name)
        if(format=="EPUB")AdaptiveFileFormat.EPUB.verifyFile(file)
        else AdaptiveFileFormat.CBZ.verifyFile(file)
        return if(format=="EPUB")"application/epub+zip" else "application/vnd.comicbook+zip"
    }
}
