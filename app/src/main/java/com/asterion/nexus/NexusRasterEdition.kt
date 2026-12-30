package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.openlocal.office.core.BookArchive
import java.io.*

/** Read actual source pages for the current comic lettering, review and
 * independent readiness routes. The unused annotated-EPUB production
 * path was retired; ordinary illustrated editions use clean page ZIP. */
internal object NexusRasterEdition{
    fun supports(mime:String)=mime=="application/pdf"||mime in setOf("application/vnd.comicbook+zip","application/x-cbz","application/zip","application/x-zip-compressed")||NexusRarBook.supported(mime)
    internal fun raster(context:Context,native:Boolean,open:()->InputStream):Bitmap{
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        open().use { BitmapFactory.decodeStream(it,null,options) }
        require(options.outWidth>0&&options.outHeight>0){"Source page is not decodable"}
        if(native)NexusComicResources.page(context,options.outWidth,options.outHeight)
        var sample=1
        while(!native&&(maxOf(options.outWidth,options.outHeight)/sample>2048||
            options.outWidth.toLong()/sample*(options.outHeight.toLong()/sample)>4_194_304L))sample*=2
        val decoded=open().use{ BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{
            inScaled=false;inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888
        }) }?:error("Page decoding failed")
        if(native&&(decoded.width!=options.outWidth||decoded.height!=options.outHeight)){
            decoded.recycle()
            error("Page dimensions changed during decoding. No downsampled replacement was created.")
        }
        return decoded
    }
    internal interface Pages:Closeable{val count:Int;fun page(i:Int):Bitmap}
    internal fun open(context:Context,item:NexusRegistry.Item,native:Boolean=false):Pages{
        val registry=NexusRegistry(context)
        val uri=if(native)NexusTranslationInput.selectedUri(context,registry,item)else NexusLibraryProvider.uriForItem(context,item)
        fun descriptor()=if(native&&(uri.scheme=="file"||NexusLibraryProvider.retainedPin(context,uri)))
            context.contentResolver.openFileDescriptor(uri,"r")?:error("The selected retained original became unavailable")
            else NexusCloudRetention.openProcessingDescriptor(context,item)
        if(item.mime=="application/pdf"){
            val fd=descriptor()
            val pdf=try{PdfRenderer(fd)}catch(e:Exception){fd.close();throw e}
            return object:Pages{
                override val count=pdf.pageCount
                override fun page(i:Int):Bitmap=pdf.openPage(i).use{p->
                    val factor=minOf(2048.0/p.width.coerceAtLeast(1),2048.0/p.height.coerceAtLeast(1))
                    val image=Bitmap.createBitmap((p.width*factor).toInt().coerceAtLeast(1),(p.height*factor).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                    try{image.eraseColor(Color.WHITE);p.render(image,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);image}
                    catch(e:Exception){image.recycle();throw e}
                }
                override fun close(){pdf.close()}
            }
        }
        if(NexusRarBook.supported(item.mime)){
            val rar=if(native&&uri.scheme=="file")NexusRarBook(java.io.File(checkNotNull(uri.path)))else NexusCloudRetention.openRar(context,item)
            return object:Pages{
                override val count=rar.count()
                override fun page(i:Int):Bitmap {
                    val bounded=rar.page(i)
                    return raster(context,native){bounded.inputStream()}
                }
                override fun close(){rar.close()}
            }
        }
        // The worker needs the exact scoped processing descriptor. Using
        // the UI ContentProvider loses the typed reconnect/cooldown cause
        // and can turn a recoverable cloud ZIP into a failed translation.
        val comic=BookArchive(context,uri,false,null){
            descriptor()
        }
        if(comic.imageCount()<=0){comic.close();error("This archive contains no readable comic pages.")}
        return object:Pages{
            override val count=comic.imageCount()
            override fun page(i:Int):Bitmap{
                val path=Uri.parse(comic.archiveEntry(i)).encodedPath?:error("Comic page path missing")
                // BookArchive supplies its own checked member stream on
                // each pass. Do not duplicate a 128 MiB compressed member.
                return raster(context,native){
                    val response=comic.response(path)?:error("Comic page unavailable")
                    response.data?:error("Comic page data missing")
                }
            }
            override fun close(){comic.close()}
        }
    }
}
