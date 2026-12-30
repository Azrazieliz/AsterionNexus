package com.azrael.pixivdumpsync

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.asterion.nexus.NexusPhoneBudget
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Private recoverable text from that book selection's authorized transfer.
 * The old unbound text caches remain on disk but cannot satisfy this receipt.
 * The final EPUB still goes through the independent exact Library readback. */
internal class NovelRoutedChapters(context:Context,private val source:String,private val selection:String){
    val directory:File=checkNotNull(path(context,source,selection)).also{
        check(it.isDirectory||it.mkdirs()){"Unable to prepare private chapter storage"}
    }

    fun read(chapter:NovelChapter):NovelText? {
        val file=receipt(chapter.url)
        if(!file.isFile||file.length()<=0L)return null
        // Memory pressure cannot turn an already exact retained chapter
        // into a reason to download the same original again.
        NovelChapterTransport.admitParsing(file.length())
        return try{
            var actualSource:String?=null;var actualSelection:String?=null
            var actualChapter:String?=null;var received:String?=null;var number:Double?=null
            val paragraphs=mutableListOf<String>();val seen=hashSetOf<String>()
            JsonReader(file.inputStream().bufferedReader(Charsets.UTF_8)).use{reader->
                reader.isLenient=false;reader.beginObject()
                while(reader.hasNext()){
                    val name=reader.nextName();require(seen.add(name))
                    when(name){
                        "source"->actualSource=reader.nextString()
                        "selection"->actualSelection=reader.nextString()
                        "chapter"->actualChapter=reader.nextString()
                        "received"->received=reader.nextString()
                        "number"->number=reader.nextDouble()
                        "paragraphs"->{reader.beginArray();while(reader.hasNext()){
                            require(reader.peek()==JsonToken.STRING);paragraphs+=reader.nextString()
                        };reader.endArray()}
                        else->throw IOException("Unrecognized private chapter receipt")
                    }
                }
                reader.endObject();require(reader.peek()==JsonToken.END_DOCUMENT)
            }
            check(actualSource==source&&actualSelection==selection&&actualChapter==chapter.url&&number==chapter.number&&
                NovelEpubParser.chapterAddress(source,chapter.url)&&received!=null&&
                NovelEpubParser.sameReaderPage(java.net.URI(chapter.url).toASCIIString(),checkNotNull(received)))
            check(paragraphs.any(String::isNotBlank))
            NovelText(chapter.title,paragraphs)
        }catch(e:Exception){null}
    }

    fun keep(chapter:NovelChapter,received:String,text:NovelText,active:()->Unit){
        active()
        check(NovelEpubParser.sameReaderPage(java.net.URI(chapter.url).toASCIIString(),received))
        val target=receipt(chapter.url)
        val staging=File(directory,target.name+".part")
        try{
            staging.outputStream().use{raw->
                val guarded=object:FilterOutputStream(raw){
                    override fun write(bytes:ByteArray,offset:Int,length:Int){
                        active()
                        if(NexusPhoneBudget.spendable(directory)<length)throw IOException("Insufficient temporary text storage")
                        out.write(bytes,offset,length)
                    }
                    override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
                }
                JsonWriter(OutputStreamWriter(guarded.buffered(),Charsets.UTF_8)).use{writer->
                    writer.beginObject().name("source").value(source).name("selection").value(selection)
                        .name("chapter").value(chapter.url).name("number").value(chapter.number)
                        .name("received").value(received).name("paragraphs").beginArray()
                    for(paragraph in text.paragraphs){active();writer.value(paragraph)}
                    writer.endArray().endObject();writer.flush();raw.fd.sync()
                }
            }
            active()
            Files.move(staging.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        }finally{staging.delete()}
    }

    private fun receipt(address:String)=File(directory,digest(address,16)+".json")

    companion object{
        private val selectionId=Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val chapterFile=Regex("[0-9a-f]{32}\\.json")
        private fun digest(raw:String,length:Int):String=MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8)).take(length)
            .joinToString(""){"%02x".format(it.toInt() and 255)}
        private fun path(context:Context,source:String,selection:String?):File? {
            if(selection==null||!selectionId.matches(selection))return null
            return File(context.filesDir,"novel-epub-cache/"+digest(source,16)+"/routed-v1/"+selection)
        }
        fun count(context:Context,source:String,selection:String?):Int=
            path(context,source,selection)?.listFiles()?.count{
                it.isFile&&it.length()>0L&&chapterFile.matches(it.name)
            }?:0
    }
}
