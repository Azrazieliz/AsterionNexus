package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import kotlin.math.roundToInt

class NexusCanvasWindowJournalTest{
    @get:Rule val folder=TemporaryFolder()
    private val owner="a".repeat(64)
    private fun journal(file:RandomAccessFile,check:()->Unit={})=NexusCanvasWindowJournal(file,4,owner,check){}
    private val first=byteArrayOf(99,0,0,-1)
    private val second=byteArrayOf(11,22,33,-1)
    private val replacement=byteArrayOf(12,24,36,-1)

    @Test fun anAdaptiveBranchCannotReadAnotherRequestsValidWindow(){
        RandomAccessFile(folder.newFile(),"rw").use{file->
            val old=journal(file)
            old.next("{seed:0,x:0}"){first}
            old.next("{seed:0,x:4,parent:old}"){second}
            old.next("{seed:0,x:8,parent:old}"){second}
            val changed=journal(file)
            assertArrayEquals(first,changed.next("{seed:0,x:0}"){error("exact cached layout")})
            val request="{seed:1,x:4,parent:new}"
            assertArrayEquals(replacement,changed.next(request){ exact->
                assertEquals(request,exact)
                replacement
            })
            assertEquals(2*(4+NexusCanvasWindowJournal.OVERHEAD),file.length())
            assertArrayEquals(replacement,changed.next("{seed:1,x:8,parent:new}"){replacement})
            val replay=journal(file)
            replay.next("{seed:0,x:0}"){error("exact original layout")}
            assertArrayEquals(replacement,replay.next(request){error("exact new branch")})
        }
    }

    @Test fun cancelledRebranchPreservesTheBytesAndCorruptionRequiresANativeRetry(){
        RandomAccessFile(folder.newFile(),"rw").use{file->
            journal(file).next("first"){first}
            val bytes=ByteArray(file.length().toInt()).also{file.seek(0);file.readFully(it)}
            var checks=0
            assertThrows(IllegalStateException::class.java){
                journal(file){if(++checks==2)error("Stop before replacing this checkpoint")}.next("other"){second}
            }
            assertArrayEquals(bytes,ByteArray(bytes.size).also{file.seek(0);file.readFully(it)})
            file.seek(file.length()-1);file.writeByte(0)
            assertArrayEquals(first,journal(file).next("first"){exact->
                assertEquals("first",exact)
                first
            })
            assertArrayEquals(bytes,ByteArray(bytes.size).also{file.seek(0);file.readFully(it)})
        }
    }

    @Test fun existingSealAcceptsOnlyTheOriginalPngAndKeepsItsOriginalReceipt(){
        val old=JSONObject().put("canvasWork",owner).put("encodedSha256","b".repeat(64)).put("originalReview",true)
        val seal=JSONObject().put("schema","nexus.canvas-publication/1").put("work",owner).put("bytes",234L).put("record",old)
        val candidate=JSONObject().put("canvasWork",owner).put("encodedSha256","b".repeat(64)).put("changedReview",true)
        assertSame(old,NexusCanvasWindowJournal.originalPublication(seal,candidate,234))
        candidate.put("encodedSha256","c".repeat(64))
        assertThrows(IllegalArgumentException::class.java){NexusCanvasWindowJournal.originalPublication(seal,candidate,234)}
        assertEquals("b".repeat(64),old.getString("encodedSha256"))
    }

    @Test fun offCentreBilinearProjectionKeepsTheOriginalExactRgbaAndPadding(){
        val w=521
        val h=33
        val rgba=ByteArray(w*h*4){i->(i*31+i/13).toByte()}
        val file=folder.newFile().also{it.writeBytes(rgba)}
        val cw=899;val ch=65;val x=878;val y=62;val tw=32;val th=8
        fun pixel(i:Int)=rgba[i].toInt() and 255
        val expected=ByteArray(tw*th*4){i->
            val n=i/4;val k=i%4
            val u=(((x+n%tw+0.5)*w/cw)-0.5).coerceIn(0.0,w-1.0)
            val v=(((y+n/tw+0.5)*h/ch)-0.5).coerceIn(0.0,h-1.0)
            val l=u.toInt();val r=minOf(l+1,w-1);val fx=u-l
            val top=v.toInt();val bottom=minOf(top+1,h-1);val fy=v-top
            fun row(y:Int)=pixel((y*w+l)*4+k)*(1-fx)+pixel((y*w+r)*4+k)*fx
            (row(top)*(1-fy)+row(bottom)*fy).roundToInt().toByte()
        }
        RandomAccessFile(file,"r").use{
            assertArrayEquals(expected,NexusCanvasProjection.project(it,w,h,x,y,tw,th,cw,ch))
        }
    }
}
