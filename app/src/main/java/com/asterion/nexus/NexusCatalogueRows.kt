package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveCatalogueResources
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Complete UTF-8 catalogue spool rows, never truncated titles or identities.
 * A bounded read buffer locates the next row; actual retained row bytes and
 * concurrent page size are checked against live memory before growing it. */
internal object NexusCatalogueRows {
    data class Row(val text:String,val bytes:Int)
    fun read(input:RandomAccessFile,retained:Long,active:()->Unit):Row?{
        require(retained>=0L)
        if(input.filePointer==input.length())return null
        val out=ByteArrayOutputStream();val buffer=ByteArray(8192)
        while(true){
            active();val start=input.filePointer;val n=input.read(buffer)
            if(n<0)throw IOException("Catalogue row was not completely published")
            if(n==0)continue
            var end=0;while(end<n&&buffer[end]!=10.toByte())end++
            // Accounting includes the retained page and at least one full
            // new row representation; the resource policy adds parse cost.
            AdaptiveCatalogueResources.check(Math.addExact(retained,Math.addExact(out.size().toLong(),end.toLong())))
            out.write(buffer,0,end)
            if(end<n){
                input.seek(Math.addExact(start,end.toLong()+1L))
                val bytes=out.toByteArray()
                val text=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
                if(text.isEmpty())throw IOException("Empty catalogue row")
                return Row(text,bytes.size)
            }
        }
    }
}
