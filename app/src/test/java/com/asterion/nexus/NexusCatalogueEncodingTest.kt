package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

class NexusCatalogueEncodingTest {
    private fun fixture(bytes:ByteArray,operation:(File)->Unit){
        val file=File.createTempFile("publisher-catalogue-",".xml")
        try{file.writeBytes(bytes);operation(file)}finally{file.delete()}
    }
    private fun parse(file:File,http:String?=null):List<String>{
        val source=NexusCatalogueEncoding.resolve(file,http){}
        val values=mutableListOf<String>();var text=StringBuilder()
        source.reader(file).use{input->
            val parser=SAXParserFactory.newInstance().newSAXParser()
            parser.parse(InputSource(input),object:DefaultHandler(){
                override fun startElement(uri:String?,local:String?,qName:String?,attributes:org.xml.sax.Attributes?){if(qName=="a")text=StringBuilder()}
                override fun characters(ch:CharArray,start:Int,length:Int){text.append(ch,start,length)}
                override fun endElement(uri:String?,local:String?,qName:String?){if(qName=="a")values+=text.toString()}
            })
        }
        return values
    }
    @Test fun exactMultilingualPublisherCharactersReachSax(){
        val label="日本語の作品"
        val xml="<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><html><main><a href=\"/work/1\">$label</a></main></html>"
        fixture(xml.toByteArray(Charset.forName("Shift_JIS"))){file->assertEquals(listOf(label),parse(file))}
        val unicode="<?xml version=\"1.0\" encoding=\"UTF-16\"?><html><main><a>한국어 中文 $label</a></main></html>"
        fixture(unicode.toByteArray(Charsets.UTF_16)){file->assertEquals(listOf("한국어 中文 $label"),parse(file,"utf-16"))}
        fixture(byteArrayOf(0xef.toByte(),0xbb.toByte(),0xbf.toByte())+"<html><main><a>$label</a></main></html>".toByteArray()){
            file->assertEquals(listOf(label),parse(file))
        }
    }
    @Test fun malformedOrConflictingPublisherBytesAreNotSilentlyReplaced(){
        fixture("<html>bad".toByteArray()+byteArrayOf(0xc3.toByte(),0x28)+"</html>".toByteArray()){file->
            assertThrows(IOException::class.java){NexusCatalogueEncoding.resolve(file,null){}.reader(file).use{it.readText()}}
        }
        fixture("<html/>".toByteArray(Charsets.UTF_16)){file->
            assertThrows(IOException::class.java){NexusCatalogueEncoding.resolve(file,"utf-8") {}}
        }
    }
}
