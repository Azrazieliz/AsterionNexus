package com.asterion.nexus

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

class NexusAuthoredBookEditionTest {
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){(it.toInt()and 255).toString(16).padStart(2,'0')}
    @Test fun exactUnicodeSpineAndSegmentedCapacity(){
        val dir=java.nio.file.Files.createTempDirectory("authored-book-test").toFile()
        try {
            val first=("Chapter <one> & information\r\n— é 宇宙 😀\n".repeat(900)).toByteArray()
            val second="Second chapter\nNo dropped text.".toByteArray()
            val all=first+byteArrayOf(10,10)+second
            val source=File(dir,"source.txt").apply{writeBytes(all)}
            val chapters=listOf(NexusAuthoredBookEdition.Chapter(0,first.size.toLong(),sha(first)),
                NexusAuthoredBookEdition.Chapter(first.size.toLong()+2,second.size.toLong(),sha(second)))
            val out=File(dir,"book.epub")
            val edition=NexusAuthoredBookEdition.build(source,out,chapters,"A & B",sha(all),5L,16384,{Long.MAX_VALUE},{})
            assertTrue(edition.parts.size>2)
            assertEquals(2,edition.parts.last().chapter)
            assertEquals(sha(out.readBytes()),edition.sha)
            ZipFile(out).use{zip->
                assertEquals("mimetype",zip.entries().nextElement().name)
                val opf=zip.getInputStream(zip.getEntry("EPUB/book.opf")).bufferedReader().use{it.readText()}
                assertTrue(opf.contains("A &amp; B"))
                assertEquals(edition.parts.size,Regex("<itemref ").findAll(opf).count())
            }
            val secondBuild=NexusAuthoredBookEdition.build(source,File(dir,"same.epub"),chapters,"A & B",sha(all),5L,16384,{Long.MAX_VALUE},{})
            assertEquals(edition.sha,secondBuild.sha)
        }finally{dir.deleteRecursively()}
    }
    @Test fun wrongSourceDoesNotYieldOwnedEdition(){
        val dir=java.nio.file.Files.createTempDirectory("authored-book-reject").toFile()
        try{
            val source=File(dir,"source").apply{writeText("One\n\nTwo")}
            val out=File(dir,"book")
            val chapters=listOf(NexusAuthoredBookEdition.Chapter(0,3,sha("One".toByteArray())),
                NexusAuthoredBookEdition.Chapter(5,3,sha("Not".toByteArray())))
            val result=runCatching{NexusAuthoredBookEdition.build(source,out,chapters,"Test",sha(source.readBytes()),0L,16384,{Long.MAX_VALUE},{})}
            assertTrue(result.isFailure);assertFalse(out.exists())
        }finally{dir.deleteRecursively()}
    }
}
