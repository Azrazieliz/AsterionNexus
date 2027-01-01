package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveCatalogueResources
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Resolve the publisher's XML byte encoding once. Both the bounded markup
 * scan and SAX consume the exact same strictly decoded characters, including
 * multibyte Asian encodings. Never inspect a UTF-16 document as ASCII bytes
 * or substitute U+FFFD for malformed source. */
internal object NexusCatalogueEncoding {
    data class Source(val charset:Charset,val bom:Int){
        fun reader(file:File):Reader{
            val input=file.inputStream().buffered()
            try{
                repeat(bom){if(input.read()<0)throw IOException("Catalogue encoding prefix changed")}
                return InputStreamReader(input,charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)).buffered()
            }catch(t:Throwable){input.close();throw t}
        }
    }
    private fun charset(name:String):Charset=try{Charset.forName(name)}catch(e:IllegalArgumentException){throw IOException("Publisher catalogue encoding unavailable: $name",e)}
    fun resolve(file:File,declaredHttpCharset:String?,active:()->Unit):Source{
        active()
        val prefix=file.inputStream().use{stream->IntArray(4){stream.read()}}
        fun starts(vararg values:Int)=values.indices.all{prefix[it]==values[it]}
        // XML byte signatures are independent of a provider's HTTP spelling.
        val detected=when{
            starts(0x00,0x00,0xfe,0xff)->"UTF-32BE" to 4
            starts(0xff,0xfe,0x00,0x00)->"UTF-32LE" to 4
            starts(0xef,0xbb,0xbf)->"UTF-8" to 3
            starts(0xfe,0xff)->"UTF-16BE" to 2
            starts(0xff,0xfe)->"UTF-16LE" to 2
            starts(0x00,0x00,0x00,0x3c)->"UTF-32BE" to 0
            starts(0x3c,0x00,0x00,0x00)->"UTF-32LE" to 0
            starts(0x00,0x3c,0x00,0x3f)->"UTF-16BE" to 0
            starts(0x3c,0x00,0x3f,0x00)->"UTF-16LE" to 0
            starts(0x4c,0x6f,0xa7,0x94)->"IBM037" to 0
            else->null
        }
        val explicit=declaredHttpCharset?.trim()?.takeIf{it.isNotEmpty()}?.let(::charset)
        if(detected!=null){
            val actual=charset(detected.first)
            if(explicit!=null&&explicit!=actual&&!((explicit.name()=="UTF-16"&&actual.name().startsWith("UTF-16"))||
                        (explicit.name()=="UTF-32"&&actual.name().startsWith("UTF-32"))))throw IOException("Conflicting catalogue byte signature and declared encoding")
            return Source(actual,detected.second)
        }
        if(explicit!=null)return Source(explicit,0)
        // An ASCII-compatible XML declaration can name any installed Java
        // charset. Read only the declaration, with live resource admission.
        // Do not infer the encoding from unrelated body text or metadata.
        if(starts(0x3c,0x3f,0x78,0x6d)){
            file.inputStream().buffered().use{input->
                val header=StringBuilder()
                var previous=-1
                while(true){
                    active();val next=input.read();if(next<0||next>127)throw IOException("Malformed XML declaration")
                    header.append(next.toChar())
                    if(header.length==6&&!header.toString().startsWith("<?xml ")&&!header[5].isWhitespace())break
                    if(previous==63&&next==62){
                        val declaration=header.toString()
                        if(declaration.startsWith("<?xml")&&declaration.getOrNull(5)?.isWhitespace()==true){
                            val name=Regex("""\bencoding\s*=\s*(['"])([A-Za-z][A-Za-z0-9._-]*)\1""").find(declaration)?.groupValues?.get(2)
                            if(name!=null)return Source(charset(name),0)
                        }
                        break
                    }
                    if(header.length%4096==0)AdaptiveCatalogueResources.check(header.length.toLong()*2)
                    previous=next
                }
            }
        }
        return Source(Charsets.UTF_8,0)
    }
}
