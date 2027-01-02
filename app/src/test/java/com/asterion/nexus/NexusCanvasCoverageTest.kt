package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException

class NexusCanvasCoverageTest{
    @get:Rule val folder=TemporaryFolder()
    fun bytes(vararg rgba:Int)=ByteArray(rgba.size){rgba[it].toByte()}
    private fun sample(pixel:ByteArray,coverage:Boolean=true):ByteArray{
        val file=folder.newFile().also{it.writeBytes(pixel)}
        return RandomAccessFile(file,"r").use{NexusCanvasProjection.project(it,2,1,1,0,1,1,3,1,coverage)}
    }

    @Test fun hiddenRgbDoesNotTintTheResampledVisiblePixel(){
        val redBehind=bytes(255,0,0,0,0,30,200,255)
        val greenBehind=bytes(0,255,0,0,0,30,200,255)
        val expected=bytes(0,30,200,128)
        assertArrayEquals(expected,sample(redBehind))
        assertArrayEquals(expected,sample(greenBehind))
        assertArrayEquals(bytes(128,15,100,128),sample(redBehind,false))
        assertArrayEquals(bytes(63,155,168,128),sample(bytes(220,80,40,64,10,180,210,192)))
    }

    @Test fun opaqueAndExactOriginalWindowsStayBitIdenticalIncludingTransparentPadding(){
        val opaque=ByteArray(19*7*4){i->if((i and 3)==3)(-1).toByte()else(i*47).toByte()}
        val raster=folder.newFile().also{it.writeBytes(opaque)}
        RandomAccessFile(raster,"r").use{
            assertArrayEquals(NexusCanvasProjection.project(it,19,7,30,11,11,4,36,13,false),
                NexusCanvasProjection.project(it,19,7,30,11,11,4,36,13,true))
        }
        val original=bytes(12,65,123,0,207,54,30,128,255,1,65,255,8,7,6,0)
        val source=folder.newFile().also{it.writeBytes(original)}
        RandomAccessFile(source,"r").use{
            assertArrayEquals(original,NexusCanvasProjection.project(it,2,2,0,0,2,2,2,2,true))
            assertThrows(CancellationException::class.java){
                NexusCanvasProjection.project(it,2,2,0,0,2,2,4,4,true){throw CancellationException()}
            }
        }
        assertArrayEquals(original,source.readBytes())
    }

    @Test fun widerContextSamplesTheSameParentWithoutStretchingOrReplacingPixels(){
        val pixels=ByteArray(8*4*4){i->when(i%4){0->((i/4%8)*20).toByte();1->((i/4/8)*30).toByte();3->255.toByte();else->0}}
        val source=folder.newFile().also{it.writeBytes(pixels)}
        RandomAccessFile(source,"r").use{raster->
            val old=NexusCanvasProjection.project(raster,8,4,2,1,2,2,8,4,true)
            val same=NexusCanvasProjection.projectRegion(raster,8,4,2.0,1.0,2.0,2.0,2,2,8,4,true)
            assertArrayEquals(old,same)
            val wider=NexusCanvasProjection.projectRegion(raster,8,4,1.0,0.0,4.0,4.0,2,2,8,4,true)
            assertArrayEquals(bytes(30,15,0,255,70,15,0,255,30,75,0,255,70,75,0,255),wider)
            assertThrows(IllegalArgumentException::class.java){
                NexusCanvasProjection.projectRegion(raster,8,4,7.0,1.0,2.0,2.0,2,2,8,4,true)
            }
        }
        assertArrayEquals(pixels,source.readBytes())
    }

    @Test fun independentlyMeasuredAndHistoricalPublicationsKeepTheirOriginalProjection(){
        val former=JSONObject().put("canvasWork","a".repeat(64)).put("encodedSha256","b".repeat(64))
        val current=JSONObject(former.toString()).put(NexusCanvasProjection.FIELD,NexusCanvasProjection.COVERAGE)
        assertTrue(NexusCanvasProjection.coverage(true,null))
        assertTrue(NexusCanvasProjection.coverage(true,current))
        assertFalse(NexusCanvasProjection.coverage(false,null))
        assertFalse(NexusCanvasProjection.coverage(true,former))
        assertFalse(NexusCanvasProjection.coverage(false,former))
        assertThrows(IllegalArgumentException::class.java){NexusCanvasProjection.coverage(false,current)}
        assertThrows(IllegalArgumentException::class.java){
            NexusCanvasProjection.coverage(true,current.put(NexusCanvasProjection.FIELD,"unknown"))
        }
        assertEquals(2,former.length())
    }

    @Test fun linearLightMidpointPreservesEnergyAndHiddenCoverage(){
        val source=folder.newFile().also{it.writeBytes(bytes(0,0,0,255,255,255,255,255))}
        RandomAccessFile(source,"r").use{raster->
            assertArrayEquals(bytes(128,128,128,255),NexusCanvasProjection.project(raster,2,1,1,0,1,1,3,1,true))
            assertArrayEquals(bytes(188,188,188,255),NexusCanvasProjection.projectLinear(raster,2,1,1,0,1,1,3,1))
            assertArrayEquals(source.readBytes(),NexusCanvasProjection.projectLinear(raster,2,1,0,0,2,1,2,1))
        }
        source.writeBytes(bytes(255,0,0,0,0,30,200,255))
        RandomAccessFile(source,"r").use{raster->
            assertArrayEquals(bytes(0,30,200,128),NexusCanvasProjection.projectLinear(raster,2,1,1,0,1,1,3,1))
            assertArrayEquals(NexusCanvasProjection.projectLinear(raster,2,1,1,0,1,1,3,1),
                NexusCanvasProjection.projectRegionLinear(raster,2,1,1.0,0.0,1.0,1.0,1,1,3,1))
        }
    }
    @Test fun signedTransferVersionCannotChangeHistoricalOrInterruptedWork(){
        val old=JSONObject()
        val new=JSONObject().put(NexusCanvasProjection.TRANSFER_FIELD,NexusCanvasProjection.LINEAR)
        assertEquals("encoded/1",NexusCanvasProjection.linearTransfer(true,old,null,false))
        assertEquals("encoded/1",NexusCanvasProjection.linearTransfer(true,null,null,true))
        assertEquals(NexusCanvasProjection.LINEAR,NexusCanvasProjection.linearTransfer(true,null,null,false))
        assertEquals(NexusCanvasProjection.LINEAR,NexusCanvasProjection.linearTransfer(true,null,NexusCanvasProjection.LINEAR,true))
        assertEquals(NexusCanvasProjection.LINEAR,NexusCanvasProjection.linearTransfer(true,new,NexusCanvasProjection.LINEAR,false))
        assertThrows(IllegalArgumentException::class.java){NexusCanvasProjection.linearTransfer(true,old,NexusCanvasProjection.LINEAR,false)}
        assertThrows(IllegalArgumentException::class.java){NexusCanvasProjection.linearTransfer(false,new,null,false)}
    }
}
