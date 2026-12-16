package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*
import javax.xml.parsers.DocumentBuilderFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class NexusDocxEditionTest{
    private val ns="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private fun xml(body:String)="<w:document xmlns:w='$ns' xmlns:r='http://schemas.openxmlformats.org/officeDocument/2006/relationships'><w:body>"+body+"</w:body></w:document>"
    @Test fun sameStyleRunsGroupWithoutChangingStructure(){
        val input=xml("<w:p><w:r><w:t>日本</w:t></w:r><w:r><w:t>語</w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>本</w:t></w:r><w:hyperlink r:id='rId7'><w:r><w:t>雨</w:t></w:r></w:hyperlink></w:p>")
        val seen=mutableListOf<String>()
        val out=NexusDocxEdition.rewrite(input.toByteArray(),{false}){seen.add(it);"English"}
        assertEquals(listOf("日本語","本","雨"),seen)
        val f=DocumentBuilderFactory.newInstance().apply{isNamespaceAware=true}
        val doc=f.newDocumentBuilder().parse(out.inputStream())
        assertEquals(4,doc.getElementsByTagNameNS(ns,"t").length)
        assertEquals("English",doc.getElementsByTagNameNS(ns,"t").item(0).textContent)
        assertEquals("",doc.getElementsByTagNameNS(ns,"t").item(1).textContent)
        assertEquals(1,doc.getElementsByTagNameNS(ns,"b").length)
        val link=doc.getElementsByTagNameNS(ns,"hyperlink").item(0) as org.w3c.dom.Element
        assertEquals("rId7",link.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships","id"))
    }
    @Test fun fieldResultsNotRewritten(){
        val input=xml("<w:p><w:r><w:fldChar w:fldCharType='begin'/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r><w:r><w:t>日本語</w:t></w:r><w:r><w:fldChar w:fldCharType='end'/></w:r></w:p>")
        val result=NexusDocxEdition.rewrite(input.toByteArray(),{false}){error("Field changed")}
        assertTrue(String(result).contains("日本語"))
    }
    @Test fun onlyVisibleParagraphsReceiveTheActualReaderBlock(){
        val p="<w:p><w:r><w:t>雨</w:t></w:r></w:p>"
        val table="<w:tbl><w:tr><w:tc>"+p+p+"</w:tc></w:tr></w:tbl>"
        val source=xml("<w:p/>".repeat(35)+p+table+
            "<w:unhandled>"+p+"</w:unhandled>"+p)
        val seen=mutableListOf<NexusDocxEdition.Block?>()
        var cursor:NexusDocxEdition.Block?=null
        NexusDocxEdition.rewriteLocated(source.toByteArray(),{false},{cursor=it}){
            seen+=cursor;"Rain"
        }
        assertEquals(listOf(35,36,36,null,37),seen.map{it?.index})
        assertEquals(listOf(0,1,1,null,1),seen.map{it?.page})
        assertTrue(seen.filterNotNull().all{it.count==38})
    }
    @Test fun unsafeDtdRejected(){
        try{
            NexusDocxEdition.rewrite(("<!DOCTYPE w:document [<!ENTITY x 'unsafe'>]>"+xml("<w:p/>")).toByteArray(),{false}){it}
            fail("DTD accepted")
        }catch(_:IllegalArgumentException){}
    }
    @Test fun utf16DeclarationNeverReachesTheParser(){
        val input="<!DOCTYPE w:document SYSTEM 'urn:no-external-document'>"+xml("<w:p/>")
        val bytes=input.toByteArray(Charsets.UTF_16)
        assertTrue(runCatching{NexusDocxEdition.rewrite(bytes,{false}){it}}.exceptionOrNull() is IllegalArgumentException)
    }
    @Test fun readbackRequiresEachActualWordBodyOccurrence(){
        fun proof(first:String,second:String):Boolean{
            val queue=listOf(0,1).map{NexusDocxEdition.Wording("Rain",NexusDocxEdition.Block(it,2))}.iterator()
            val seen=NexusDocxEdition.VisibleBody(2){if(queue.hasNext())queue.next() else null}
            return runCatching{
                seen.visit(0,first);seen.visit(1,second);seen.finish()
            }.isSuccess
        }
        assertTrue(proof("<p><b>Rain</b></p>","<table><tr><td>Rain</td></tr></table>"))
        assertFalse(proof("<p>Rain Rain</p>","<img alt='Rain'>"))
        assertFalse(proof("<p>Rain</p>","<p><span class='fg-docx-marker'>Rain</span></p>"))
        assertFalse(proof("<p>Other</p>","<p>Rain Rain</p>"))
    }
    @Test fun imageSpellingExtentChecksumAndCancellation(){
        val file=File.createTempFile("word-",".zip")
        val path="word/media/e\u0301.png"
        val data=byteArrayOf(1,2,3,4,5)
        try{
            ZipOutputStream(file.outputStream()).use{zip->
                zip.putNextEntry(ZipEntry(path));zip.write(data);zip.closeEntry()
            }
            val part=NexusZipExtraction.open(file){false}.use{it.plan.files.single()}
            assertEquals("word/media/é.png",part.path)
            assertEquals(path,part.originalPath)
            ZipFile(file).use{zip->
                val decoded=ByteArrayOutputStream()
                NexusDocxEdition.member(zip,part,{false}){bytes,n->decoded.write(bytes,0,n)}
                assertArrayEquals(data,decoded.toByteArray())
                assertTrue(runCatching{NexusDocxEdition.member(zip,part,{true}){_,_->}}.exceptionOrNull() is InterruptedException)
                val entry=zip.getEntry(path)
                val crc=CRC32().apply{update(data)}.value
                fun rejected(payload:ByteArray)=runCatching{
                    NexusTranslationCheckpoint.member(entry,path,part.length,crc,payload.inputStream(),{false}){_,_->}
                }.isFailure
                assertTrue(rejected(data.copyOf(3)))
                assertTrue(rejected(data.copyOf(6)))
                assertTrue(rejected(data.copyOf().apply{set(1,9)}))
            }
        }finally{file.delete()}
    }
}
