package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import android.util.AtomicFile
import com.openlocal.office.core.BookArchive
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.security.MessageDigest

/** One page of reflowed text, never a replacement PDF. Offsets are UTF-16
 * positions in the retained extraction order, not PDF-object or layout
 * coordinates. The original PDF remains the authority for images and layout. */
internal object NexusPdfReflow {
    data class Capture(val text:String,val method:String,val model:String="",val version:String="",
                       val lines:Int=0,val confidence:Double?=null)
    data class Segment(val start:Int,val end:Int,val after:Int,val value:String)
    private val separator=Regex("\\r\\n|[\\r\\n\\u2028\\u2029]")

    fun install(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE prose_pdf_pages(run TEXT NOT NULL,part INTEGER NOT NULL,
            source_sha TEXT NOT NULL,evidence TEXT NOT NULL,created INTEGER NOT NULL,PRIMARY KEY(run,part))""")
    }

    /** Do not accept 'all regions confident' when missing geometry caused
     * the adapter to drop the low-confidence rows from the region list. */
    fun scanned(result:NexusBookOcr.Result,page:Int):Capture {
        val lines=result.regions
        fun compact(s:String)=s.filterNot(Char::isWhitespace)
        require(result.sourceWidth>0&&result.sourceHeight>0&&result.modelId.isNotBlank()&&
            result.modelVersion.isNotBlank()&&result.boxesDetected==result.linesRecognized&&
            result.linesRecognized==lines.size&&lines.all{line->
                line.confidence in 0.85..1.0&&line.text.isNotBlank()&&line.x>=0&&line.y>=0&&
                    line.width>0&&line.height>0&&line.x+line.width<=1.000001&&line.y+line.height<=1.000001
            }&&compact(result.text)==compact(lines.joinToString(""){it.text})){
            "PDF scan needs OCR review at page "+(page+1)
        }
        return Capture(result.text,"ocr",result.modelId,result.modelVersion,lines.size,lines.minOfOrNull{it.confidence})
    }
    fun segments(text:String):Sequence<Segment> = sequence {
        var from=0
        for(split in separator.findAll(text)){
            val end=split.range.first
            val after=split.range.last+1
            yield(Segment(from,end,after,text.substring(from,end)))
            from=after
        }
        if(from<text.length)yield(Segment(from,text.length,text.length,text.substring(from)))
    }

    private fun MessageDigest.block(start:Int,end:Int,after:Int,text:String){
        val bytes=text.toByteArray(Charsets.UTF_8)
        update((start.toString()+":"+end+":"+after+":"+bytes.size+":").toByteArray(Charsets.US_ASCII))
        update(bytes)
    }
    private fun MessageDigest.hex()=digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun escape(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
    private fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
    }

    fun write(file:File,page:Int,width:Int,height:Int,capture:Capture,translate:(String)->String,
              stop:()->Boolean):JSONObject{
        val content=MessageDigest.getInstance("SHA-256")
        val xhtml=MessageDigest.getInstance("SHA-256")
        val target=AtomicFile(file)
        val bound=minOf(BookArchive.MAX_CHAPTER_BYTES.toLong(),NexusPhoneBudget.spendable(checkNotNull(file.parentFile)))
        var blocks=0;var readable=0;var length=0L
        val stream=target.startWrite()
        try {
            val writer=stream.buffered()
            fun emit(s:String){
                val b=s.toByteArray(Charsets.UTF_8)
                check(b.size<=bound-length){"Page "+(page+1)+" exceeds the reader or storage allowance for a reflowed chapter."}
                writer.write(b)
                xhtml.update(b)
                length+=b.size
            }
            val note=when{
                capture.text.isBlank()->"No readable text captured. Check this page in the original PDF."
                capture.method=="ocr"->"From OCR. Check the wording and illustrations in the original PDF."
                else->"Reflowed text. Images and original layout remain in the PDF."
            }
            emit("""<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en"><head>
                <title>Page """+(page+1)+"""</title><style>body{margin:1em;font-family:serif;line-height:1.55}
                h1{font-size:1.1em}aside{font:0.85em sans-serif;margin-bottom:1.6em}p{white-space:pre-wrap;margin:0.65em 0}
                p:empty{min-height:1em}</style></head><body><h1>Page """+(page+1)+
                "</h1><aside>"+note+"</aside><section data-pdf-page=\""+page+"\">")
            for(block in segments(capture.text)){
                active(stop)
                val changed=if(block.value.isBlank())block.value else {
                    readable++
                    translate(block.value).also{require(it.isNotBlank()){"PDF paragraph lost its wording."}}
                }
                require(changed.none{it<' ' && it!='\t'||it=='\ufffe'||it=='\uffff'} &&
                    Charsets.UTF_8.newEncoder().canEncode(changed)){"PDF paragraph contains unsupported control or encoding."}
                emit("<p data-from=\""+block.start+"\" data-to=\""+block.end+"\" data-next=\""+block.after+"\">")
                emit(escape(changed))
                emit("</p>")
                content.block(block.start,block.end,block.after,changed)
                blocks++
            }
            emit("</section></body></html>")
            writer.flush()
            active(stop)
            target.finishWrite(stream)
        }catch(error:Throwable){target.failWrite(stream);throw error}
        return JSONObject().put("format","pdf-reading-page/2").put("page",page).put("width",width).put("height",height)
            .put("method",capture.method).put("ocr",capture.method=="ocr").put("ocr_model",capture.model)
            .put("ocr_version",capture.version).put("ocr_lines",capture.lines)
            .put("ocr_min",capture.confidence?:JSONObject.NULL).put("empty",readable==0)
            .put("source_chars",capture.text.length).put("extraction_sha256",NexusLorePolicy.digest(capture.text))
            .put("blocks",blocks).put("content_sha256",content.hex()).put("sha256",xhtml.hex())
    }

    /** Check the actual HTML the native reader returned. Notices and titles
     * must not count as translated passages. No inference during readback. */
    fun readback(html:String,proof:JSONObject,next:()->String?,stop:()->Boolean) {
        check(proof.getString("format")=="pdf-reading-page/2")
        val doc=Jsoup.parse(html,"",Parser.xmlParser())
        val section=doc.select("section[data-pdf-page]").single()
        check(section.attr("data-pdf-page")==proof.getInt("page").toString())
        val hash=MessageDigest.getInstance("SHA-256")
        var start=0;var blocks=0;var readable=0
        var phrase=next()
        for(p in section.children()){
            active(stop)
            val from=p.attr("data-from").toInt()
            val end=p.attr("data-to").toInt()
            val after=p.attr("data-next").toInt()
            check(p.nodeName()=="p"&&p.children().isEmpty()&&from==start&&end>=from&&after>=end&&after-end<=2)
            val value=p.textNodes().joinToString(""){it.getWholeText()}
            hash.block(from,end,after,value)
            if(value.isNotBlank())readable++
            var cursor=0
            while(true){
                val target=phrase?:break
                check(target.isNotBlank())
                val found=value.indexOf(target,cursor)
                if(found<0)break
                cursor=found+target.length
                phrase=next()
            }
            start=after
            blocks++
        }
        check(phrase==null&&blocks==proof.getInt("blocks")&&start==proof.getInt("source_chars")&&
            (readable==0)==proof.getBoolean("empty")&&hash.hex()==proof.getString("content_sha256")){
            "The PDF reading draft lost wording, source offsets or paragraph order."
        }
    }
}
