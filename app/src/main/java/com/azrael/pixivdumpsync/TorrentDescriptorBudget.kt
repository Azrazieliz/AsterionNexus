package com.azrael.pixivdumpsync

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Metadata is kept in JVM/native byte arrays. Admit on available heap rather
 * than a fixed content-size ceiling; reserve room for parser objects, native
 * copies and stream expansion. Failed admission leaves the work retryable. */
internal object TorrentDescriptorBudget {
    fun availableHeap():Long=Runtime.getRuntime().let{it.maxMemory()-(it.totalMemory()-it.freeMemory())}
    fun allowance(available:Long=availableHeap()):Long=minOf(Int.MAX_VALUE.toLong()-16,available.coerceAtLeast(0)/8)
    fun allows(bytes:Long,available:Long=availableHeap())=bytes>=0&&bytes<=allowance(available)
    fun read(file:File):ByteArray{
        require(file.isFile&&allows(file.length())){"Insufficient working memory for torrent descriptor"}
        return file.inputStream().use{read(it)}
    }
    fun read(input:InputStream,stop:()->Unit={}):ByteArray{
        val output=ByteArrayOutputStream(); val buffer=ByteArray(32*1024)
        val allowance=allowance()
        while(true){
            stop();val count=input.read(buffer);if(count<0)break
            if(count==0)throw IOException("Torrent descriptor made no read progress")
            if(count.toLong()+output.size()>allowance)throw IOException("Insufficient working memory for torrent descriptor; retry later")
            output.write(buffer,0,count)
        }
        return output.toByteArray()
    }
}
