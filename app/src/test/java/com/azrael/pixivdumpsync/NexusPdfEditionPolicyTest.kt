package com.azrael.pixivdumpsync

import org.junit.Test
import org.junit.Assert.*

class NexusPdfEditionPolicyTest {
    @Test fun pdfInputIsNotACompletedBookOutput(){
        NexusBookOutputPolicy.requireInputName("BOOKS","source.pdf")
        NexusBookOutputPolicy.requireInputName("COMICS","source.pdf")
        assertTrue(NexusBookOutputPolicy.pdfInput("COMICS","application/pdf"))
        assertTrue(runCatching{NexusBookOutputPolicy.requireName("BOOKS","source.pdf")}.isFailure)
        assertEquals("COMICS",SelectedOriginalDestination.areaForName("volume.pdf","COMICS"))
    }
    @Test fun validPdfWithSameExtentCannotReplaceTheReceivedOriginal(){
        // One valid page with a red rectangle. Changing the color retains
        // every PDF object/xref offset but changes the original's bytes.
        val selected=java.util.Base64.getDecoder().decode(
            "JVBERi0xLjQKMSAwIG9iago8PCAvVHlwZSAvQ2F0YWxvZyAvUGFnZXMgMiAwIFIgPj4KZW5kb2JqCjIgMCBvYmoKPDwgL1R5cGUgL1BhZ2VzIC9LaWRzIFszIDAgUl0gL0NvdW50IDEgPj4KZW5kb2JqCjMgMCBvYmoKPDwgL1R5cGUgL1BhZ2UgL1BhcmVudCAyIDAgUiAvTWVkaWFCb3ggWzAgMCAyMCAyMF0gL0NvbnRlbnRzIDQgMCBSID4+CmVuZG9iago0IDAgb2JqCjw8IC9MZW5ndGggMjYgPj4Kc3RyZWFtCjAuNSAwIDAgcmcKMCAwIDIwIDIwIHJlIGYKZW5kc3RyZWFtCmVuZG9iagp4cmVmCjAgNQowMDAwMDAwMDAwIDY1NTM1IGYgCjAwMDAwMDAwMDkgMDAwMDAgbiAKMDAwMDAwMDA1OCAwMDAwMCBuIAowMDAwMDAwMTE1IDAwMDAwIG4gCjAwMDAwMDAyMDAgMDAwMDAgbiAKdHJhaWxlcgo8PCAvU2l6ZSA1IC9Sb290IDEgMCBSID4+CnN0YXJ0eHJlZgoyNzUKJSVFT0YK")
        val extent=selected.size.toLong()
        val expected="932be200535ea14d2d8aef21d1eddba6fb4c5d6ecddb6dd6712af01be08d6133"
        val file=java.nio.file.Files.createTempFile("nexus-received-book-",".pdf").toFile()
        try{
            file.writeBytes(selected)
            com.azrael.galleryflow.AdaptiveFileFormat.PDF.verifyFile(file)
            assertEquals(expected,NexusPdfBookConversion.proveInput(file,extent,expected){})
            file.writeBytes(selected.copyOf().apply{this[234]='6'.code.toByte()})
            com.azrael.galleryflow.AdaptiveFileFormat.PDF.verifyFile(file)
            assertEquals(extent,file.length())
            assertThrows(java.io.IOException::class.java){
                NexusPdfBookConversion.proveInput(file,extent,expected){}
            }
            assertThrows(java.io.IOException::class.java){
                NexusPdfBookConversion.proveInput(file,extent+1L,null){}
            }
        }finally{file.delete()}
    }

    @Test fun nativeRasterPreservesRatioAndBoundsWorkingMemory(){
        val (w,h)=NexusPdfBookConversion.rasterSize(612,792)
        assertTrue(w>1440&&h>2000)
        assertTrue(kotlin.math.abs(w.toDouble()/h-612.0/792)<.002)
        val huge=NexusPdfBookConversion.rasterSize(20000,10000)
        assertTrue(huge.first.toLong()*huge.second<=12_000_000L)
    }
}
