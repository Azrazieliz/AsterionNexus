package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.SeekableXml
import com.openlocal.office.core.SeekableZip
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InterruptedIOException
import java.net.URI

/** Passive exact document package structure; retains no authored content,
 * macros or extracted original. Actual member XML is streamed to its CRC. */
internal object NexusOfficeContainerObservation {
    val extensions=setOf("docx","xlsx","pptx","odt","ods")
    private const val REL="http://schemas.openxmlformats.org/package/2006/relationships"
    private const val TYPES="http://schemas.openxmlformats.org/package/2006/content-types"
    private const val OFFICE="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    private const val MANIFEST="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0"
    private data class Office(val mime:String,val root:String,val transitional:String,val strict:String)
    private val ooxml=mapOf(
        "docx" to Office("application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml","document",
            "http://schemas.openxmlformats.org/wordprocessingml/2006/main","http://purl.oclc.org/ooxml/wordprocessingml/main"),
        "xlsx" to Office("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml","workbook",
            "http://schemas.openxmlformats.org/spreadsheetml/2006/main","http://purl.oclc.org/ooxml/spreadsheetml/main"),
        "pptx" to Office("application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml","presentation",
            "http://schemas.openxmlformats.org/presentationml/2006/main","http://purl.oclc.org/ooxml/presentationml/main")
    )
    private val odf=mapOf("odt" to "text","ods" to "spreadsheet")
    private val mainTypes=setOf("http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument",
        "http://purl.oclc.org/ooxml/officeDocument/relationships/officeDocument")

    fun inspect(c:Context,original:ParcelFileDescriptor,bytes:Long,extension:String,stop:()->Boolean):JSONObject {
        require(extension in extensions)
        NexusSpreadsheetStream.Scratch(c,"automation-office-directory").use{scratch->
            SeekableZip(original,File(scratch.directory,"directory.sqlite")).use{zip->
                check(zip.size()==bytes){"Selected document extent changed"}
                zip.validateOfficeParts()
                if(stop())throw InterruptedIOException("Document inspection paused")
                if(extension in ooxml)inspectOffice(zip,ooxml.getValue(extension),stop)
                else inspectOpenDocument(zip,odf.getValue(extension),stop)
                return JSONObject().put("container",extension).put("documentPackageVerified",true)
                    .put("requiredPackageXmlVerified",true).put("packageFileCount",zip.fileCount())
            }
        }
    }
    private fun part(raw:String):String {
        val uri=URI(raw)
        check(!uri.isAbsolute&&uri.rawAuthority==null&&uri.rawQuery==null&&uri.rawFragment==null){"External document target"}
        val path=uri.path.removePrefix("/")
        check(path.isNotEmpty()&&!path.contains('\\')&&path.split('/').all{it.isNotEmpty()&&it!="."&&it!=".."&&
            it.none{ch->ch.isISOControl()}}){"Unsafe document package target"}
        return path
    }
    private fun inspectOffice(zip:SeekableZip,expected:Office,stop:()->Boolean){
        var main:String?=null
        var relRoot=false
        SeekableXml.parse(zip,"_rels/.rels",{stop()}){p,event->
            if(event==XmlPullParser.START_TAG){
                if(p.depth==1){
                    check(p.name=="Relationships"&&p.namespace==REL){"Missing package relationships root"}
                    relRoot=true
                }
                if(p.depth==2&&p.namespace==REL&&p.name=="Relationship"&&p.getAttributeValue(null,"Type") in mainTypes){
                    check(main==null&&p.getAttributeValue(null,"TargetMode").let{it==null||it=="Internal"}){"Ambiguous document main part"}
                    main=part(checkNotNull(p.getAttributeValue(null,"Target")))
                }
            }
        }
        check(relRoot){"No package relationships"}
        val path=checkNotNull(main){"Missing primary document relationship"}
        var contentType:String?=null
        var typeRoot=false
        SeekableXml.parse(zip,"[Content_Types].xml",{stop()}){p,event->
            if(event==XmlPullParser.START_TAG){
                if(p.depth==1){
                    check(p.name=="Types"&&p.namespace==TYPES){"Missing content type declarations"}
                    typeRoot=true
                }
                if(p.depth==2&&p.namespace==TYPES&&p.name=="Override"&&part(checkNotNull(p.getAttributeValue(null,"PartName")))==path){
                    check(contentType==null){"Ambiguous primary document content type"}
                    contentType=checkNotNull(p.getAttributeValue(null,"ContentType"))
                }
            }
        }
        check(typeRoot&&contentType==expected.mime){"Declared document kind differs"}
        var actualRoot=false
        SeekableXml.parse(zip,path,{stop()}){p,event->
            if(event==XmlPullParser.START_TAG&&p.depth==1){
                check(p.name==expected.root&&(p.namespace==expected.transitional||p.namespace==expected.strict)){
                    "Actual primary XML type differs"
                }
                actualRoot=true
            }
        }
        check(actualRoot){"Empty primary document XML"}
    }
    private fun inspectOpenDocument(zip:SeekableZip,kind:String,stop:()->Boolean){
        val expected="application/vnd.oasis.opendocument.$kind".toByteArray(Charsets.US_ASCII)
        val mimetype=zip.getEntry("mimetype")
        if(mimetype!=null){
            check(mimetype.size==expected.size.toLong()){"OpenDocument MIME differs"}
            zip.verifiedMember(mimetype).use{input->
                for(b in expected)check(input.read()==(b.toInt() and 255)){"OpenDocument MIME differs"}
                check(input.read()==-1){"Unexpected MIME content"}
            }
        }
        var declared:String?=null
        var manifestRoot=false
        SeekableXml.parse(zip,"META-INF/manifest.xml",{stop()}){p,event->
            if(event==XmlPullParser.START_TAG){
                if(p.depth==1){
                    check(p.name=="manifest"&&p.namespace==MANIFEST){"Missing OpenDocument manifest root"}
                    manifestRoot=true
                }
                if(p.depth==2&&p.name=="file-entry"&&p.namespace==MANIFEST&&p.getAttributeValue(MANIFEST,"full-path")=="/"){
                    check(declared==null){"Ambiguous OpenDocument root type"}
                    declared=checkNotNull(p.getAttributeValue(MANIFEST,"media-type"))
                }
            }
        }
        check(manifestRoot&&declared==String(expected,Charsets.US_ASCII)){"Manifest document type differs"}
        var actualRoot=false
        var body=false
        var typedBody=false
        SeekableXml.parse(zip,"content.xml",{stop()}){p,event->
            if(event==XmlPullParser.START_TAG){
                if(p.depth==1){
                    check(p.namespace==OFFICE&&p.name=="document-content"){"Wrong OpenDocument root"}
                    actualRoot=true
                }
                if(p.depth==2){body=p.namespace==OFFICE&&p.name=="body"}
                if(p.depth==3&&body){
                    check(!typedBody&&p.namespace==OFFICE&&p.name==kind){"Wrong OpenDocument body type"}
                    typedBody=true
                }
            }
        }
        check(actualRoot&&typedBody){"Missing typed OpenDocument body"}
    }
}
