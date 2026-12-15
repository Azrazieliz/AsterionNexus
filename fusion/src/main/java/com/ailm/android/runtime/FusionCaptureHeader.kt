package com.ailm.android.runtime

import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/**
 * Observe a bounded prefix while hashing an original, never issue another
 * provider request just to obtain EXIF. A pre-verified staging file can
 * supply the prefix locally. Unsupported, late or truncated tags stay null.
 * Keep the camera's wall clock: DateTimeOriginal alone is not a UTC instant.
 */
internal class FusionCaptureHeader {
    private val prefix=ByteArray(128*1024)
    private var used=0
    var bytesRead=0L
        private set

    fun observe(data:ByteArray,length:Int){
        bytesRead=Math.addExact(bytesRead,length.toLong())
        val take=minOf(length,prefix.size-used)
        if(take>0){
            data.copyInto(prefix,used,0,take)
            used+=take
        }
    }

    fun readLocal(open:()->InputStream?){
        try{
            open()?.use { input ->
                while(used<prefix.size&&!Thread.currentThread().isInterrupted){
                    val read=input.read(prefix,used,prefix.size-used)
                    if(read<=0)break
                    used+=read
                }
            }
        }catch(_:Exception){used=0}
    }

    fun localDate():String?{
        if(used<12||Thread.currentThread().isInterrupted)return null
        return try{
            ByteArrayInputStream(prefix,0,used).use{input->
                parse(ExifInterface(input).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            }
        }catch(_:Exception){null}catch(_:OutOfMemoryError){null}
    }

    companion object {
        private val format=DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss",Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
        private val output=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss",Locale.ROOT)

        fun parse(raw:String?):String?{
            val value=raw?.trim()?.takeIf{it.length==19}?:return null
            return runCatching{LocalDateTime.parse(value,format).takeIf{it.year>0}?.format(output)}.getOrNull()
        }
    }
}
