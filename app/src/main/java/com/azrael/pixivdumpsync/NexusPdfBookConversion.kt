package com.azrael.pixivdumpsync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.azrael.galleryflow.AdaptiveFileFormat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.*

/** Actual source-derived edition. The input is a verified seekable PDF,
 * never a guessed publisher preview. Every source page is accounted for.
 * On API 35+ native text is extracted without an external AI or OCR model;
 * when no text layer exists the exact rendered page is the readable fallback.
 * All written-page appearances remain available as reference images. */
internal object NexusPdfBookConversion {
    data class Edition(val file:File,val name:String,val mime:String,val format:String,
                       val sha:String,val sourceSha:String,val sourceBytes:Long)
    private fun quote(raw:String):String=buildString{
        raw.codePoints().forEach{cp->
            when(cp){
                38->append("&amp;");60->append("&lt;");62->append("&gt;");34->append("&quot;");39->append("&apos;")
                else->if(cp==9||cp==10||cp==13||cp in 0x20..0xD7FF||cp in 0xE000..0xFFFD||cp in 0x10000..0x10FFFF)
                    appendCodePoint(cp) else append('\uFFFD')
            }
        }
    }
    private fun sha(file:File,check:()->Unit):String{
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val buffer=ByteArray(128*1024)
            while(true){check();val count=input.read(buffer);if(count<0)break;if(count>0)digest.update(buffer,0,count)}
        }
        return digest.digest().joinToString(""){"%02x".format(Locale.ROOT,it)}
    }
    internal fun rasterSize(width:Int,height:Int):Pair<Int,Int>{
        require(width>0&&height>0)
        val scale=minOf(200.0/72.0,4096.0/max(width,height),sqrt(12_000_000.0/(width.toDouble()*height)))
        return maxOf(1,floor(width*scale).toInt()) to maxOf(1,floor(height*scale).toInt())
    }
    fun convert(c:Context,source:File,rawTitle:String,format:String,stop:()->Boolean):Edition{
        require(format in setOf("EPUB","ZIP"))
        fun checkActive(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("PDF conversion interrupted")}
        checkActive()
        val extent=source.length();require(extent>0)
        AdaptiveFileFormat.PDF.verifyFile(source)
        val sourceSha=sha(source,::checkActive)
        val title=rawTitle.trim().ifBlank{"PDF book"}
        val name=NduTeraboxClient.safeFileName(title).take(100).ifBlank{"PDF book"}+if(format=="EPUB")".epub" else ".zip"
        val working=File(c.cacheDir,"nexus-pdf-editions")
        if(!working.isDirectory&&!working.mkdirs())throw IOException("PDF conversion storage unavailable")
        val target=File.createTempFile("edition-",if(format=="EPUB")".epub" else ".zip",working)
        try{
            val fd=ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer=try{PdfRenderer(fd)}catch(e:Exception){fd.close();throw e}
            var pageCount=0
            renderer.use{pdf->
                pageCount=pdf.pageCount
                require(pageCount>0){"PDF has no pages"}
                FileOutputStream(target).use{raw->
                    ZipOutputStream(raw.buffered()).use{zip->
                        fun entry(name:String):ZipEntry=ZipEntry(name).apply{time=0}
                        fun write(name:String,body:String,stored:Boolean=false){
                            val bytes=body.toByteArray(Charsets.UTF_8)
                            val e=entry(name)
                            if(stored){e.method=ZipEntry.STORED;e.size=bytes.size.toLong();e.crc=CRC32().apply{update(bytes)}.value}
                            zip.putNextEntry(e);zip.write(bytes);zip.closeEntry()
                        }
                        val manifest=StringBuilder();val spine=StringBuilder();val nav=StringBuilder()
                        val pages=org.json.JSONArray()
                        if(format=="EPUB"){
                            write("mimetype","application/epub+zip",true)
                            write("META-INF/container.xml","""<?xml version="1.0" encoding="UTF-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
                        }
                        for(index in 0 until pageCount){
                            checkActive()
                            if(working.usableSpace<512L*1024*1024)throw IOException("Insufficient PDF conversion space")
                            pdf.openPage(index).use{page->
                                val number=index+1
                                val id="p"+number
                                val (width,height)=rasterSize(page.width,page.height)
                                val imagePath=if(format=="EPUB")"page-"+number+".png" else "%06d.webp".format(Locale.ROOT,number)
                                val text=if(format=="EPUB"&&Build.VERSION.SDK_INT>=35)
                                    page.textContents.map{it.text}.filter{it.isNotBlank()} else emptyList()
                                val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                                try{
                                    bitmap.eraseColor(Color.WHITE)
                                    val matrix=Matrix().apply{setScale(width.toFloat()/page.width,height.toFloat()/page.height)}
                                    page.render(bitmap,null,matrix,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    checkActive()
                                    zip.putNextEntry(entry(if(format=="EPUB")"OEBPS/"+imagePath else imagePath))
                                    if(!bitmap.compress(if(format=="EPUB")Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.WEBP_LOSSLESS,100,zip))
                                        throw IOException("PDF page raster could not be encoded")
                                    zip.closeEntry()
                                }finally{bitmap.recycle()}
                                pages.put(org.json.JSONObject().put("page",number).put("sourceWidth",page.width).put("sourceHeight",page.height)
                                    .put("rasterWidth",width).put("rasterHeight",height).put("textBlocks",text.size).put("image",imagePath))
                                if(format=="EPUB"){
                                    val chapter="page-"+number+".xhtml"
                                    val body=if(text.isEmpty())"""<figure><img src="$imagePath" alt="Source page $number" style="max-width:100%;height:auto"/></figure>"""
                                        else text.joinToString(""){"<p>"+quote(it)+"</p>"}+
                                            """<details><summary>Source page layout</summary><figure><img src="$imagePath" alt="Source page $number" style="max-width:100%;height:auto"/></figure></details>"""
                                    write("OEBPS/"+chapter,"""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Page $number</title><meta charset="utf-8"/></head><body>$body</body></html>""")
                                    manifest.append("""<item id="$id" href="$chapter" media-type="application/xhtml+xml"/><item id="img$number" href="$imagePath" media-type="image/png"/>""")
                                    spine.append("""<itemref idref="$id"/>""");nav.append("""<li><a href="$chapter">Page $number</a></li>""")
                                }
                            }
                        }
                        val provenance=org.json.JSONObject().put("version",1).put("operation","pdf-edition-v1")
                            .put("sourceSha256",sourceSha).put("sourceBytes",extent).put("sourceMime","application/pdf")
                            .put("format",format).put("pageCount",pageCount).put("pages",pages)
                        if(format=="EPUB"){
                            write("OEBPS/nav.xhtml","""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol>$nav</ol></nav></body></html>""")
                            val modified=Instant.ofEpochSecond((source.lastModified().takeIf{it>0}?:System.currentTimeMillis())/1000).toString()
                            write("OEBPS/content.opf","""<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="bookid">urn:sha256:$sourceSha:epub</dc:identifier><dc:source>urn:sha256:$sourceSha</dc:source><dc:title>${quote(title)}</dc:title><dc:language>und</dc:language><meta property="dcterms:modified">$modified</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest><spine>$spine</spine></package>""")
                        }
                        write("nexus-pdf-source.json",provenance.toString())
                        zip.finish();zip.flush();raw.fd.sync()
                    }
                }
            }
            checkActive()
            check(source.length()==extent&&sha(source,::checkActive)==sourceSha){"PDF input changed during conversion"}
            target.inputStream().use{ArchiveIntegrity.inspect(it,format,if(format=="ZIP")pageCount else null)}
            java.util.zip.ZipFile(target).use{zip->
                check(zip.getEntry("nexus-pdf-source.json")!=null)
                for(i in 1..pageCount){
                    val image=if(format=="EPUB")"OEBPS/page-"+i+".png" else "%06d.webp".format(Locale.ROOT,i)
                    check(zip.getEntry(image)?.size?.let{it>0}==true){"PDF source page missing from edition"}
                    if(format=="EPUB")check(zip.getEntry("OEBPS/page-"+i+".xhtml")?.size?.let{it>0}==true)
                }
            }
            return Edition(target,name,if(format=="EPUB")"application/epub+zip" else "application/vnd.comicbook+zip",
                format,sha(target,::checkActive),sourceSha,extent)
        }catch(e:Throwable){target.delete();throw e}
    }
}
