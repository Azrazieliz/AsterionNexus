package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusE08ReceiptHistoryTest {
    @Test fun allSavedReceiptsRemainReachableWithTiedClockAndInvalidEntry(){
        val all=(0..162).map{NexusE08ReceiptHistory.Cursor((it/20).toLong(),it.toString().padStart(3,'0'))}.shuffled(java.util.Random(1))
        val seen=mutableListOf<String>()
        var cursor:NexusE08ReceiptHistory.Cursor?=null
        do{
            val page=NexusE08ReceiptHistory.page(all.asSequence(),cursor,40){it.name.takeUnless{it=="123"}}
            seen+=page.rows
            val previous=cursor;cursor=page.next
            assertTrue(cursor==null||cursor!=previous)
        }while(cursor!=null)
        assertEquals((162 downTo 0).filter{it!=123}.map{it.toString().padStart(3,'0')},seen)
    }
}
