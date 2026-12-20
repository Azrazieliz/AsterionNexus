package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapRegionDecoder
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** A user-approved private raster source, never a sealed evaluator case.
 * The crop editor and the native edit must see the same unrotated pixels:
 * no provider re-open, EXIF reinterpretation or duplicate retained source. */
internal class NexusCanvasOriginal private constructor(
    val sha:String,val width:Int,val height:Int,val bytes:Long,
    private val path:File,private val device:Long,private val inode:Long,private val stamp:Long,
    val straightRgba:Boolean,private val ephemeralSigned:Boolean=false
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
        if(ephemeralSigned)return current().also{file->verifiedSignedPng(file,sha,w,h,signal);current()}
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

        private fun decoding(file:File)=AtomicFile(File(file.parentFile,file.nameWithoutExtension+".straight-rgba.signed").also{
            require(it.canonicalFile==it.absoluteFile)
        })
        private fun codec(file:File,size:Pair<Int,Int>)=JSONObject().put("schema","nexus.canvas-origin-decoding/1")
            .put("decode","exact-straight-rgba/1").put("sha256",file.nameWithoutExtension)
            .put("width",size.first).put("height",size.second)

        private fun open(file:File,size:Pair<Int,Int>):NexusCanvasOriginal{
            val stat=Os.stat(file.path)
            val policy=NexusPhoneReview.load(decoding(file))
            if(policy!=null)require(NexusCorpusProtocol.same(policy,codec(file,size)))
            return NexusCanvasOriginal(file.nameWithoutExtension,size.first,size.second,stat.st_size,
                file,stat.st_dev,stat.st_ino,file.lastModified(),policy!=null).also{it.current()}
        }
        private fun verifiedSignedPng(file:File,sha:String,w:Int,h:Int,signal:CancellationSignal){
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            try{
                java.io.DataInputStream(java.security.DigestInputStream(file.inputStream().buffered(65536),digest)).use{input->
                    NexusCanvasPngProof.decode(input,w,h,signal::throwIfCanceled)
                    require(input.read()==-1){"Trailing bytes after the exact source PNG"}
                }
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(failure:Exception){
                throw java.io.IOException("The signed edit needs an exact Canvas straight-RGBA PNG.",failure)
            }
            require(NexusCorpusProtocol.hex(digest.digest())==sha){"The embedded original changed before editing."}
        }

        /** Only the actively held private stage; never look up another copy by digest. */
        fun signedStage(c:Context,file:File,sha:String,bytes:Long,w:Int,h:Int,signal:CancellationSignal):NexusCanvasOriginal{
            signal.throwIfCanceled()
            require(NexusCorpusProtocol.sha.matches(sha)&&file.name=="$sha.source"&&
                file.parentFile?.parentFile==File(c.cacheDir.canonicalFile,NexusSignedCanvasEdit.STAGE)&&
                file.canonicalFile==file&&file.isFile&&bytes>0&&file.length()==bytes)
            NexusCanvasCapacity.pixels(w,h)
            val stat=Os.stat(file.path)
            return NexusCanvasOriginal(sha,w,h,stat.st_size,file,stat.st_dev,stat.st_ino,file.lastModified(),
                straightRgba=true,ephemeralSigned=true).also{it.current()}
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
            val captured=if(file==null){
                val copy=retain(c,NexusIntegratedResults.uri(c,saved),saved.bytes,signal)
                require(copy.sha==saved.sha)
                expected=copy.width to copy.height
                copy.current()
            }else file
            val size=checkNotNull(expected)
            // This policy describes app-authored PNG storage, not a new
            // original grant. Its exact bytes are still checked on every use.
            signal.throwIfCanceled()
            NexusPhoneReview.save(decoding(captured),codec(captured,size))
            return open(captured,size)
        }
        fun restore(c:Context,sha:String,signal:CancellationSignal):NexusCanvasOriginal{
            val file=NexusRasterSurvey.original(c,sha,signal)
            return open(file,dimensions(file))
        }
    }
}
