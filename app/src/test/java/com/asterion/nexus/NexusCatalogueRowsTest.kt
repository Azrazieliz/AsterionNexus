package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class NexusCatalogueRowsTest {
    @Test fun exactLongMultilingualRosterAndResumeAtRowBoundary(){
        val first="{\"title\":\""+"作品한국語".repeat(4000)+"\"}"
        val second="{\"id\":\"exact\"}"
        val file=File.createTempFile("catalogue-rows-",".jsonl")
        try{
            file.writeText("$first\n$second\n",Charsets.UTF_8)
            val offset=RandomAccessFile(file,"r").use{r->
                val row=NexusCatalogueRows.read(r,0){}!!
                assertEquals(first,row.text);assertEquals(first.toByteArray(Charsets.UTF_8).size,row.bytes)
                assertEquals(row.bytes.toLong()+1L,r.filePointer);r.filePointer
            }
            RandomAccessFile(file,"r").use{r->
                r.seek(offset);assertEquals(second,NexusCatalogueRows.read(r,0){}!!.text)
                assertNull(NexusCatalogueRows.read(r,0){})
            }
            file.writeText("unfinished")
            RandomAccessFile(file,"r").use{r->assertThrows(IOException::class.java){NexusCatalogueRows.read(r,0){}}}
        }finally{file.delete()}
    }
}
