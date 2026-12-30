package com.asterion.nexus

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer
import java.io.*
import java.security.MessageDigest

/** Exact editable Word literal accessibility slots. Applied only after
 * ordinary body rewrite, with all other XML wording, IDs, relationship
 * destinations, field values and formatting independently re-opened. */
internal object NexusWordReadableAttributes {
    private val word=setOf("http://schemas.openxmlformats.org/wordprocessingml/2006/main","http://purl.oclc.org/ooxml/wordprocessingml/main")
    private val drawing=setOf("http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing",
        "http://purl.oclc.org/ooxml/drawingml/wordprocessingDrawing","http://schemas.openxmlformats.org/drawingml/2006/picture",
        "http://purl.oclc.org/ooxml/drawingml/picture","http://schemas.openxmlformats.org/drawingml/2006/main",
        "http://purl.oclc.org/ooxml/drawingml/main","http://schemas.microsoft.com/office/word/2010/wordprocessingShape")
    private val excluded=setOf("del","moveFrom","ins","moveTo","fldSimple","sdt")
    private const val XML="http://www.w3.org/XML/1998/namespace"
    private data class Frame(val ns:String,val name:String,val excluded:Boolean,val language:String?)
    private data class Attr(val ns:String,val name:String,val prefix:String,val value:String)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Word reading metadata paused")}
    private fun digest()=MessageDigest.getInstance("SHA-256")
    private fun hex(value:ByteArray)=value.joinToString(""){"%02x".format(it.toInt()and 255)}
    private fun literal(owner:Frame,parent:Frame?,a:Attr):Boolean{
        if(owner.excluded)return false
        if(owner.ns in word&&a.ns in word){
            if(owner.name in setOf("tblCaption","tblDescription")&&parent?.ns in word&&parent?.name=="tblPr"&&a.name=="val")return true
            if(owner.name=="hyperlink"&&a.name=="tooltip")return true
        }
        return owner.ns in drawing&&owner.name in setOf("docPr","cNvPr")&&a.ns.isEmpty()&&a.name in setOf("descr","title")
    }
    private data class Evidence(val structure:String,val source:String,val target:String,val changed:Boolean,val needsTranslation:Boolean)
    private fun scan(input:InputStream,output:OutputStream?,stop:()->Boolean,translate:((String,String?)->String)?,
                     needed:((String)->Boolean)?=null,requireEnglish:Boolean=false,
                     selectedLanguage:String?=null,approved:Set<String> = emptySet()):Evidence{
        val parser=Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        parser.setInput(input,null)
        val writer=output?.let{Xml.newSerializer().apply{setOutput(it,"UTF-8");startDocument("UTF-8",null)}}
        val shape=digest();val source=NexusEpubReadableAttributes.Proof();val target=NexusEpubReadableAttributes.Proof()
        val frames=ArrayList<Frame>();var pending:MessageDigest?=null;var ordinal=0L;var changed=false
        var fields=0L;var uncertainField=false;var needsTranslation=false;var readingCarry=""
        fun field(value:String){
            val bytes=value.toByteArray(Charsets.UTF_8);shape.update(java.nio.ByteBuffer.allocate(8).putLong(bytes.size.toLong()).array());shape.update(bytes)
        }
        fun flush(){pending?.let{field("text");shape.update(it.digest())};pending=null}
        fun text(value:String){
            if(value.isEmpty())return
            val d=pending?:digest().also{pending=it}
            for(ch in value){d.update((ch.code ushr 8).toByte());d.update(ch.code.toByte())}
        }
        while(true){
            active(stop)
            when(val event=parser.nextToken()){
                XmlPullParser.START_TAG->{
                    flush()
                    val ns=parser.namespace.orEmpty();val name=parser.name
                    val attrs=(0 until parser.attributeCount).map{i->
                        Attr(parser.getAttributeNamespace(i).orEmpty(),parser.getAttributeName(i),parser.getAttributePrefix(i).orEmpty(),parser.getAttributeValue(i))
                    }
                    if(ns in word&&name=="fldChar"){
                        val type=attrs.singleOrNull{it.ns in word&&it.name=="fldCharType"}?.value
                        when(type){
                            "begin"->fields=Math.incrementExact(fields)
                            "end"->if(fields>0)fields-- else uncertainField=true
                            "separate"->if(fields<=0)uncertainField=true
                            else->uncertainField=true
                        }
                    }
                    val parent=frames.lastOrNull()
                    val localLanguage=attrs.singleOrNull{it.ns==XML&&it.name=="lang"}?.value?:parent?.language
                    val scope=Frame(ns,name,parent?.excluded==true||ns in word&&name in excluded,localLanguage)
                    field("start");field(ns);field(name);field(parser.prefix.orEmpty())
                    val declarations=sortedMapOf<String,String>()
                    for(i in parser.getNamespaceCount(parser.depth-1) until parser.getNamespaceCount(parser.depth)){
                        val prefix=parser.getNamespacePrefix(i).orEmpty();val uri=parser.getNamespaceUri(i).orEmpty()
                        declarations[prefix]=uri;writer?.setPrefix(prefix,uri)
                    }
                    for((prefix,uri)in declarations){field("ns");field(prefix);field(uri)}
                    writer?.startTag(ns,name)
                    val at=ordinal;ordinal=Math.incrementExact(ordinal)
                    for(a in attrs.sortedWith(compareBy<Attr>{it.ns}.thenBy{it.name}.thenBy{it.prefix})){
                        field("attr");field(a.ns);field(a.name);field(a.prefix)
                        val value=if(fields==0L&&!uncertainField&&literal(scope,parent,a)){
                            field("literal-reading-slot");source.observe(at,a.ns,a.name,a.value)
                            if(needed?.invoke(a.value)==true)needsTranslation=true
                            if(requireEnglish)NexusBookEnglishStaging.requireEnglishReadableLiteral(a.value,
                                scope.language?.takeUnless{NexusBookEnglishStaging.language(it)==selectedLanguage},approved)
                            val actual=translate?.invoke(a.value,scope.language)?:a.value
                            target.observe(at,a.ns,a.name,actual);if(actual!=a.value)changed=true
                            actual
                        }else{field(a.value);a.value}
                        writer?.attribute(a.ns,a.name,value)
                    }
                    frames.add(scope)
                }
                XmlPullParser.END_TAG->{
                    flush();field("end");field(parser.namespace.orEmpty());field(parser.name)
                    val scope=frames.removeAt(frames.lastIndex)
                    if(requireEnglish&&scope.ns in word&&scope.name=="t")check(readingCarry.isEmpty()){"Incomplete Word reading scalar"}
                    check(scope.ns==parser.namespace.orEmpty()&&scope.name==parser.name){"Word metadata ancestry changed"}
                    writer?.endTag(scope.ns,scope.name)
                }
                XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF,XmlPullParser.IGNORABLE_WHITESPACE->{
                    val value=parser.text?:error("Unresolved Word metadata entity")
                    if(requireEnglish&&frames.lastOrNull()?.let{it.ns in word&&it.name=="t"&&!it.excluded}==true){
                        val combined=readingCarry+value
                        val end=if(combined.lastOrNull()?.isHighSurrogate()==true)combined.length-1 else combined.length
                        readingCarry=combined.substring(end)
                        NexusBookEnglishStaging.requireEnglishReadableLiteral(combined.substring(0,end))
                    }
                    text(value);writer?.text(value)
                }
                XmlPullParser.COMMENT->{flush();field("comment");field(parser.text.orEmpty());writer?.comment(parser.text.orEmpty())}
                XmlPullParser.PROCESSING_INSTRUCTION->{flush();field("pi");field(parser.text.orEmpty());writer?.processingInstruction(parser.text.orEmpty())}
                XmlPullParser.DOCDECL->error("Word metadata DTD prohibited")
                XmlPullParser.END_DOCUMENT->{
                    flush();check(frames.isEmpty()){"Incomplete Word metadata document"}
                    writer?.endDocument();writer?.flush()
                    return Evidence(hex(shape.digest()),source.seal(),target.seal(),changed,needsTranslation)
                }
                else->if(event!=XmlPullParser.START_DOCUMENT)error("Unsupported Word metadata XML event")
            }
        }
    }
    fun inspect(input:InputStream,stop:()->Boolean):String=scan(input,null,stop,null).source
    fun verifyEnglish(input:InputStream,stop:()->Boolean,selectedLanguage:String,approved:Set<String>):String=
        scan(input,null,stop,null,requireEnglish=true,selectedLanguage=selectedLanguage,approved=approved).source
    fun rewrite(file:File,expectedSource:String,stop:()->Boolean,needed:(String)->Boolean,translate:(String,String?)->String):NexusEpubReadableAttributes.Receipt{
        val original=file.inputStream().use{scan(it,null,stop,null,needed)}
        check(original.source==expectedSource){"Word body rewrite altered an original accessibility literal"}
        if(!original.needsTranslation)return NexusEpubReadableAttributes.Receipt(original.source,original.source,false)
        val pending=File(file.parentFile,file.name+".reading-attributes")
        try{
            val planned=FileOutputStream(pending).use{raw->
                val guarded=object:FilterOutputStream(raw){
                    var remaining=NexusPhoneBudget.spendable(checkNotNull(file.parentFile))
                    override fun write(bytes:ByteArray,offset:Int,count:Int){active(stop);check(count<=remaining){"Waiting for private Word reading metadata storage"};out.write(bytes,offset,count);remaining-=count}
                    override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
                }
                val value=file.inputStream().use{input->scan(input,guarded,stop,translate)}
                raw.fd.sync();value
            }
            check(planned.source==expectedSource){"Word body rewrite altered an original accessibility literal"}
            if(planned.changed){
                val reopened=pending.inputStream().use{scan(it,null,stop,null)}
                check(reopened.structure==planned.structure&&reopened.source==planned.target){"Word metadata rewrite changed protected source structure or exact target wording"}
                active(stop);android.system.Os.rename(pending.absolutePath,file.absolutePath)
            }
            return NexusEpubReadableAttributes.Receipt(planned.source,planned.target,planned.changed)
        }finally{pending.delete()}
    }
}
