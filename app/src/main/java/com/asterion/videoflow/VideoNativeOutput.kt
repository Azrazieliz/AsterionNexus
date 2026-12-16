package com.asterion.videoflow

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale

/** Only the exact file returned by the native transfer can enter final
 * verification. Older candidates next to it aren't alternate originals. */
internal class VideoNativeOutput private constructor(
    val file:File,val bytes:Long,val sha256:String?
){
    fun requireCurrent(directory:File):File {
        if(file.canonicalFile!=File(directory.canonicalFile,file.name) ||
            !Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS) ||
            file.length()!=bytes)
            throw IOException("The selected native video changed before final verification")
        return file
    }

    companion object {
        private val receipt=Regex("""([1-9][0-9]{0,18})\|([0-9a-f]{64})\n""")

        fun capture(directory:File,file:File,receiptRequired:Boolean):VideoNativeOutput{
            val ext=file.extension.lowercase(Locale.ROOT)
            val count=file.length()
            if(ext !in setOf("mp4","m4v","mkv","webm","mov","ts") || count<=0L)
                throw IOException("The native transfer did not return a video file")
            val proof=if(!receiptRequired)null else {
                val marker=File(directory,file.name+".receipt")
                if(!Files.isRegularFile(marker.toPath(),LinkOption.NOFOLLOW_LINKS) || marker.length() !in 67L..85L)
                    throw IOException("The selected native video has no completed transfer receipt")
                val match=receipt.matchEntire(marker.readText(Charsets.US_ASCII))
                if(match==null || match.groupValues[1].toLongOrNull()!=count)
                    throw IOException("The selected native video does not match the transfer receipt")
                match.groupValues[2]
            }
            return VideoNativeOutput(file,count,proof).also{it.requireCurrent(directory)}
        }
    }
}
