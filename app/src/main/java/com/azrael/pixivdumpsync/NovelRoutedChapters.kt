package com.azrael.pixivdumpsync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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
        if(!file.isFile||file.length() !in 1..LIMIT)return null
        return runCatching{
            val value=JSONObject(file.readText())
            check(value.getString("source")==source&&value.getString("selection")==selection&&
                value.getString("chapter")==chapter.url&&value.getDouble("number")==chapter.number&&
                NovelEpubParser.chapterAddress(source,chapter.url)&&
                NovelEpubParser.sameReaderPage(java.net.URI(chapter.url).toASCIIString(),value.getString("received")))
            val list=value.getJSONArray("paragraphs")
            val paragraphs=(0 until list.length()).map{list.getString(it)}
            check(paragraphs.sumOf{it.length}>=80)
            NovelText(chapter.title,paragraphs)
        }.getOrNull()
    }

    fun exists(chapter:NovelChapter):Boolean=
        receipt(chapter.url).let{it.isFile&&it.length() in 1..LIMIT}

    fun keep(chapter:NovelChapter,received:String,text:NovelText,active:()->Unit){
        active()
        check(NovelEpubParser.sameReaderPage(java.net.URI(chapter.url).toASCIIString(),received))
        val target=receipt(chapter.url)
        val staging=File(directory,target.name+".part")
        try{
            val record=JSONObject().apply{
                put("source",source);put("selection",selection)
                put("chapter",chapter.url);put("number",chapter.number);put("received",received)
                put("paragraphs",JSONArray(text.paragraphs))
            }.toString().toByteArray(Charsets.UTF_8)
            check(record.size.toLong() in 1..LIMIT){"Chapter text is too large to retain safely"}
            staging.outputStream().use{output->
                output.write(record)
                output.fd.sync()
            }
            active()
            Files.move(staging.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        }finally{staging.delete()}
    }

    private fun receipt(address:String)=File(directory,digest(address,16)+".json")

    companion object{
        // Bound the locale-encoded text projection independently of the
        // existing HTML body limit. JSON can escape controls and Unicode.
        private const val LIMIT=2L*NovelChapterTransport.BODY_LIMIT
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
                it.isFile&&it.length() in 1..LIMIT&&chapterFile.matches(it.name)
            }?:0
    }
}
