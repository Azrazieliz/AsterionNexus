package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

/** DownloadManager transport success is not proof of an original file. */
class OriginalFileReceiptTest {
    @Test fun exactAvifMayBeDeclaredInALaterCompatibleBrand(){
        val data=java.util.Base64.getDecoder().decode(
            "AAAAIGZ0eXBtaWYxAAAAAG1pYWZNQTFCbWlmMWF2aWYAAADrbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAcGljdAAAAAAAAAAAAAAAAAAAAAAOcGl0bQAAAAAAAQAAAB5pbG9jAAAAAEQAAAEAAQAAAAEAAAETAAAAKgAAAChpaW5mAAAAAAABAAAAGmluZmUCAAAAAAEAAGF2MDFDb2xvcgAAAABqaXBycAAAAEtpcGNvAAAAFGlzcGUAAAAAAAAAEAAAAAwAAAAQcGl4aQAAAAADCAgIAAAADGF2MUOBAAwAAAAAE2NvbHJuY2x4AAEADQAGgAAAABdpcG1hAAAAAAAAAAEAAQQBAoMEAAAAMm1kYXQSAAoJGAz+2iAhoNCAMhsUx4eGZQIIIJ5QAAAAOtxBfmJOWlWfqLJCkQY=")
        fun receipt(head:ByteArray)=OriginalFileReceipt.inspect("原画.avif",head,byteArrayOf(),data.size.toLong())
        assertTrue(receipt(data).valid)
        assertEquals(317L,receipt(data).bytes)
        assertFalse(receipt(data.copyOf(30)).valid)
        assertFalse(receipt(data.copyOf().apply{this[3]=28}).valid)
        assertFalse(receipt(data.copyOf().apply{this[3]=31}).valid)
        assertFalse(receipt(data.copyOf().also{"ZavifZZZ".toByteArray(Charsets.US_ASCII).copyInto(it,24)}).valid)
        assertFalse(receipt(data.copyOf().also{"mp41".toByteArray(Charsets.US_ASCII).copyInto(it,28)}).valid)
    }

    @Test fun interruptedComicInspectionReopensTheSameSavedArchive(){
        val artwork=java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGOQmGAAAAGcANmP2yD7AAAAAElFTkSuQmCC")
        fun archive(leaf:String)=java.io.ByteArrayOutputStream().let{output->
            java.util.zip.ZipOutputStream(output).use{zip->
                zip.putNextEntry(java.util.zip.ZipEntry(leaf))
                zip.write(artwork)
                zip.closeEntry()
            }
            output.toByteArray()
        }
        val saved=archive("原画.png")
        val header=OriginalFileReceipt.inspect("原画.cbz",saved,saved,saved.size.toLong())
        assertTrue(header.valid)
        var polls=0
        val stopped=OriginalFileReceipt.verifyStructure(header){
            ArchiveIntegrity.inspect(saved.inputStream(),"ZIP",1,stop={++polls==3})
        }
        assertFalse(stopped.valid)
        assertTrue(stopped.retryRead)
        assertEquals(saved.size.toLong(),stopped.bytes)
        assertFalse(DirectRetryPolicy.shouldRetryInvalidReceipt(stopped,0,0,1000,manual=false))
        assertFalse(DirectRetryPolicy.shouldRetryInvalidReceipt(stopped,0,0,1000,manual=true))

        val delayed=OriginalFileReceipt.verifyStructure(header){
            val inaccessible=object:java.io.FilterInputStream(saved.inputStream()){
                override fun read():Int=throw java.io.IOException("Staged read temporarily unavailable")
                override fun read(bytes:ByteArray,offset:Int,length:Int):Int=
                    throw java.io.IOException("Staged read temporarily unavailable")
            }
            ArchiveIntegrity.inspect(inaccessible,"ZIP",1)
        }
        assertFalse(delayed.valid)
        assertTrue(delayed.retryRead)
        assertEquals(saved.size.toLong(),delayed.bytes)
        assertFalse(DirectRetryPolicy.shouldRetryInvalidReceipt(delayed,0,0,1000,manual=false))
        assertFalse(DirectRetryPolicy.shouldRetryInvalidReceipt(delayed,0,0,1000,manual=true))
        for(failure in listOf(java.util.zip.ZipException("Invalid entry CRC"),
            java.io.EOFException("Truncated archive"))){
            val malformed=OriginalFileReceipt.verifyStructure(header){throw failure}
            assertFalse(malformed.valid)
            assertFalse(malformed.retryRead)
        }

        val reopened=OriginalFileReceipt.verifyStructure(header){
            assertEquals(1,ArchiveIntegrity.inspect(saved.inputStream(),"ZIP",1).images)
        }
        assertTrue(reopened.valid)
        java.util.zip.ZipInputStream(saved.inputStream()).use{zip->
            assertEquals("原画.png",zip.nextEntry.name)
            assertArrayEquals(artwork,zip.readNBytes(artwork.size+1))
        }
        val broken=archive("not-an-image.txt")
        val invalid=OriginalFileReceipt.verifyStructure(header){
            ArchiveIntegrity.inspect(broken.inputStream(),"ZIP",1)
        }
        assertFalse(invalid.valid)
        assertFalse(invalid.retryRead)
    }

    @Test fun rejectHtmlSavedAsZipOrImage(){
        val html="<html><title>Access denied</title></html>"
            .toByteArray(Charsets.UTF_8)
        val zip=OriginalFileReceipt.inspect("book.epub",html,html,5000)
        assertFalse(zip.valid)
        assertTrue(zip.reason.contains("HTML"))
        assertFalse(OriginalFileReceipt.inspect("artwork.png",html,byteArrayOf(),5000).valid)
        assertFalse(OriginalFileReceipt.inspect("video.mp4",html,byteArrayOf(),5000).valid)
    }
    @Test fun recognizeVerifiedImageAndVideoHeaders(){
        val png=byteArrayOf(-119,80,78,71,13,10,26,10)+ByteArray(32)
        assertTrue(OriginalFileReceipt.inspect("original.png",png,byteArrayOf(),10000).valid)
        val mp4=byteArrayOf(0,0,0,24)+
            "ftypisom0000".toByteArray(Charsets.US_ASCII)
        assertTrue(OriginalFileReceipt.inspect("video.mp4",mp4,byteArrayOf(),10000).valid)
        assertFalse(OriginalFileReceipt.inspect("video.mkv",mp4,byteArrayOf(),10000).valid)
    }
    @Test fun requireZipCentralDirectoryEndNotJustHeader(){
        val head=byteArrayOf(0x50,0x4b,0x03,0x04)+ByteArray(64)
        val missingEnd=OriginalFileReceipt.inspect("asset.zip",head,ByteArray(64),1024)
        assertFalse(missingEnd.valid)
        val end=byteArrayOf(0x50,0x4b,0x05,0x06)+ByteArray(18)
        assertTrue(OriginalFileReceipt.inspect("asset.zip",head,end,1024).valid)
        assertTrue(OriginalFileReceipt.inspect("book.epub",head,end,1024).valid)
    }
    @Test fun rejectShortAndMisidentifiedFiles(){
        assertFalse(OriginalFileReceipt.inspect("asset.zip",ByteArray(10),ByteArray(22),10).valid)
        val gif="GIF89a".toByteArray()+ByteArray(24)
        assertTrue(OriginalFileReceipt.inspect("anim.gif",gif,ByteArray(0),2048).valid)
        assertFalse(OriginalFileReceipt.inspect("anim.webp",gif,ByteArray(0),2048).valid)
    }
    @Test fun completeWebpOriginalCanBeSmallerThan64Bytes(){
        val lossless=java.util.Base64.getDecoder().decode(
            "UklGRjAAAABXRUJQVlA4TCQAAAAvH8AHAA/wE5g/6N6ne/4DD2raNmBa/qBzdwCI6P8EKA8+EAU=")
        val lossy=java.util.Base64.getDecoder().decode(
            "UklGRjIAAABXRUJQVlA4ICYAAADQAgCdASogACAAPqlQokwmJKMiKAgAwBUJaQAAPaOgAP73CIAAAA==")
        fun inspect(bytes:ByteArray,total:Long=bytes.size.toLong(),name:String="原画.webp")=
            OriginalFileReceipt.inspect(name,bytes,byteArrayOf(),total)
        assertEquals(56,lossless.size)
        assertEquals(58,lossy.size)
        for(bytes in listOf(lossless,lossy)){
            assertTrue(inspect(bytes).valid)
            assertFalse(inspect(bytes.copyOf(bytes.size-1),bytes.size.toLong()).valid)
            assertFalse(inspect(bytes.copyOf(bytes.size-1)).valid)
            assertFalse(inspect(bytes.copyOf().apply{this[4]=0}).valid)
            assertFalse(inspect(bytes.copyOf().apply{this[16]=0}).valid)
            assertFalse(inspect(bytes.copyOf().apply{this[12]='J'.code.toByte()}).valid)
            assertFalse(inspect(bytes,name="original.png").valid)
            assertFalse(OriginalFileReceipt.expectedSize(inspect(bytes),bytes.size+1L).valid)
        }
        val access="Forbidden".toByteArray(Charsets.UTF_8)
        assertTrue(inspect(access).accessPage)
    }
    @Test fun declaredTransferSizeMustMatchPersistedOriginalBytes(){
        val valid=OriginalFileReceipt.Check(true,"Header verified",1024L)
        assertTrue(OriginalFileReceipt.expectedSize(valid,1024L).valid)
        assertTrue(OriginalFileReceipt.expectedSize(valid,-1L).valid)
        val truncated=OriginalFileReceipt.expectedSize(valid,2048L)
        assertFalse(truncated.valid)
        assertTrue(truncated.reason.contains("incomplete"))
        assertFalse(OriginalFileReceipt.expectedSize(
            OriginalFileReceipt.Check(false,"Invalid bytes",1024L),1024L).valid)
    }
    @Test fun realArchivePassesAndTruncationFails(){
        val output=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(output).use{zip->
            zip.putNextEntry(java.util.zip.ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("OEBPS/chapter.xhtml"))
            zip.write("<html>Chapter one</html>".toByteArray())
            zip.closeEntry()
        }
        val bytes=output.toByteArray()
        fun inspect(data:ByteArray)=OriginalFileReceipt.inspect("real.epub",
            data.copyOfRange(0,minOf(512,data.size)),
            data.copyOfRange(maxOf(0,data.size-65557),data.size),data.size.toLong())
        assertTrue(inspect(bytes).valid)
        assertFalse(inspect(bytes.copyOf(bytes.size-15)).valid)
    }
    @Test fun shortAccessPageIsNotAutomaticallyRetried(){
        for(body in listOf("<html>sign in</html>","""{"error":"unauthorized"}""","Forbidden")){
            val payload=body.toByteArray(Charsets.UTF_8)
            val receipt=OriginalFileReceipt.inspect("book.epub",payload,byteArrayOf(),payload.size.toLong())
            assertFalse(receipt.valid)
            assertTrue(receipt.accessPage)
            assertFalse(DirectRetryPolicy.shouldRetryInvalidReceipt(receipt,0,50L,100L,false))
            assertTrue(DirectRetryPolicy.shouldRetryInvalidReceipt(receipt,0,50L,100L,true))
        }
        val truncated=OriginalFileReceipt.inspect("book.epub",byteArrayOf(80,75,3,4),byteArrayOf(),4L)
        assertFalse(truncated.valid)
        assertFalse(truncated.accessPage)
        assertTrue(DirectRetryPolicy.shouldRetryInvalidReceipt(truncated,0,50L,100L,false))
        assertFalse(DirectRetryPolicy.shouldRetryInvalidReceipt(truncated,2,50L,100L,false))
    }

    @Test fun errorJsonIsNotAnAssetOriginal(){
        val body="""{"error":"authentication required"}"""
            .padEnd(4096,' ').toByteArray()
        assertFalse(OriginalFileReceipt.inspect("source.bin",
            body.copyOf(512),ByteArray(0),body.size.toLong()).valid)
    }
}
