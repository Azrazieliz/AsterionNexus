package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapRegionDecoder
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import java.io.File

/** A user-approved private raster source, never a sealed evaluator case.
 * The crop editor and the native edit must see the same unrotated pixels:
 * no provider re-open, EXIF reinterpretation or duplicate retained source. */
internal class NexusCanvasOriginal private constructor(
    val sha:String,val width:Int,val height:Int,val bytes:Long,
    private val path:File,private val device:Long,private val inode:Long,private val stamp:Long
){
    fun current():File{
        require(path.isFile&&path.canonicalFile==path&&path.lastModified()==stamp)
        val stat=Os.stat(path.path)
        require(stat.st_dev==device&&stat.st_ino==inode&&stat.st_size==bytes){"The saved image changed. Choose it again."}
        return path
    }

    /** The mutable display identity is not production authority. Rehash the
     * complete ordinary receipt again before resolving or resuming a job. */
    fun verified(c:Context,w:Int,h:Int,signal:CancellationSignal):File{
        require(width==w&&height==h)
        val file=NexusRasterSurvey.original(c,sha,signal)
        require(file==current())
        return file
    }

    companion object{
        @Suppress("DEPRECATION")
        private fun dimensions(file:File):Pair<Int,Int>{
            val reader=checkNotNull(BitmapRegionDecoder.newInstance(file.path,false)){
                "Choose a still image that supports native region decoding."
            }
            return try{
                NexusCanvasCapacity.pixels(reader.width,reader.height)
                reader.width to reader.height
            }finally{reader.recycle()}
        }

        private fun open(file:File,size:Pair<Int,Int>):NexusCanvasOriginal{
            val stat=Os.stat(file.path)
            return NexusCanvasOriginal(file.nameWithoutExtension,size.first,size.second,stat.st_size,
                file,stat.st_dev,stat.st_ino,file.lastModified()).also{it.current()}
        }
        fun retain(c:Context,uri:Uri,limit:Long,signal:CancellationSignal):NexusCanvasOriginal{
            require(uri.scheme=="content"&&limit>0)
            var checked:Pair<Int,Int>?=null
            val file=NexusRasterSurvey.capture(c,uri,signal,limit,beforeRetain={candidate->
                checked=dimensions(candidate)
            })
            return open(file,checkNotNull(checked))
        }
        fun reuse(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):NexusCanvasOriginal{
            var expected:Pair<Int,Int>?=null
            val file=NexusRasterSurvey.reuseResult(c,saved,signal){expected=dimensions(it)}
            return if(file==null){
                retain(c,NexusIntegratedResults.uri(c,saved),saved.bytes,signal).also{require(it.sha==saved.sha)}
            }else open(file,checkNotNull(expected))
        }
        fun restore(c:Context,sha:String,signal:CancellationSignal):NexusCanvasOriginal{
            val file=NexusRasterSurvey.original(c,sha,signal)
            return open(file,dimensions(file))
        }
    }
}
