package com.azrael.pixivdumpsync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.azrael.galleryflow.AdaptiveFileFormat
import com.asterion.nexus.NexusBookOcr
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
 * On API 35+ native text is extracted directly. Scanned EPUB pages may
 * use the retained offline OCR engine for a supplementary, unreviewed
 * text layer; the source raster remains primary on those pages. */
internal object NexusPdfBookConversion {
    class Edition internal constructor(val file:File,val name:String,val mime:String,val format:String,
                       val sha:String,val sourceSha:String,val sourceBytes:Long,
                       private val accept:()->Unit,private val release:()->Unit):java.io.Closeable{
        private var closed=false
        fun accepted(){check(!closed);accept()}
        override fun close(){if(!closed){closed=true;release()}}
    }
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
    /** The caller's received PDF is part of the selection. A second valid
     * PDF with the same length must not become the source of this edition. */
    internal fun proveInput(source:File,extent:Long,expectedSha:String?,check:()->Unit):String{
        require(extent>0&&(expectedSha==null||expectedSha.matches(Regex("[0-9a-f]{64}"))))
        check()
        if(source.length()!=extent)throw IOException("PDF input extent differs from the original receipt")
        val actual=sha(source,check)
        if(source.length()!=extent||expectedSha!=null&&actual!=expectedSha)
            throw IOException("PDF input differs from the original receipt")
        return actual
    }
    fun convert(c:Context,source:File,rawTitle:String,format:String,extent:Long,expectedSha:String?,
                publicationRaster:Boolean=false,privateRoot:File?=null,stop:()->Boolean):Edition{
        require(format in setOf("EPUB","ZIP")&&(!publicationRaster||format=="ZIP"&&privateRoot!=null))
        fun checkActive(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("PDF conversion interrupted")}
        checkActive()
        // Validation, rendering and final readback must open the same inode,
        // not look up a mutable stage pathname a second time. PdfRenderer
        // takes ownership of a duplicate, not our pinned descriptor.
        return ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY).use{held->
            convertHeld(c,File("/proc/self/fd/"+held.fd),held,rawTitle,format,extent,expectedSha,publicationRaster,privateRoot,::checkActive)
        }
    }
    private fun convertHeld(c:Context,source:File,held:ParcelFileDescriptor,rawTitle:String,format:String,
                            extent:Long,expectedSha:String?,publicationRaster:Boolean,privateRoot:File?,checkActive:()->Unit):Edition{
        val sourceSha=proveInput(source,extent,expectedSha,checkActive)
        AdaptiveFileFormat.PDF.verifyFile(source)
        val title=rawTitle.trim().ifBlank{"PDF book"}
        val name=NduTeraboxClient.safeFileName(title).take(100).ifBlank{"PDF book"}+if(format=="EPUB")".epub" else ".zip"
        val working=NexusPdfEditionJournal.open(c,sourceSha,extent,format,title,privateRoot,publicationRaster)
        fun result(hash:String)=Edition(working.edition,name,if(format=="EPUB")"application/epub+zip" else "application/vnd.comicbook+zip",
            format,hash,sourceSha,extent,working::accepted,working::close)
        try{
            working.recoverEdition(checkActive)?.let{return result(it)}
            val fd=ParcelFileDescriptor.dup(held.fileDescriptor)
            val renderer=try{PdfRenderer(fd)}catch(e:Exception){fd.close();throw e}
            var count=0
            var ocrUnavailable=false
            renderer.use{pdf->
                count=pdf.pageCount
                require(count>0){"PDF has no pages"}
                val embedded=if(publicationRaster)NexusPdfNativeRaster.open(c,source,working.dir,checkActive)else null
                embedded.use{candidateDocument->
                val document=candidateDocument?.takeIf{it.numberOfPages==count}
                for(index in 0 until count){
                    checkActive()
                    val number=index+1
                    if(working.recoverPage(number,count,checkActive)!=null)continue
                    if(working.dir.usableSpace<512L*1024*1024)throw IOException("Insufficient PDF conversion space")
                    pdf.openPage(index).use{page->
                        val native=if(publicationRaster)NexusPdfNativeRaster.page(c,document,index,page,checkActive)else null
                        val (width,height)=if(native!=null)native.bitmap.width to native.bitmap.height else if(publicationRaster){
                            // A PDF is not itself a raster; materialize its complete
                            // page at a declared 300 dpi without silently reducing
                            // resolution to fit old preview-size caps.
                            val w=ceil(page.width*300.0/72.0);val h=ceil(page.height*300.0/72.0)
                            require(w in 1.0..Int.MAX_VALUE.toDouble()&&h in 1.0..Int.MAX_VALUE.toDouble())
                            com.asterion.nexus.NexusComicResources.page(c,w.toInt(),h.toInt())
                            w.toInt() to h.toInt()
                        }else rasterSize(page.width,page.height)
                        val reading=if(format=="EPUB"&&Build.VERSION.SDK_INT>=35){
                            val blocks=page.textContents.map{content->NexusPdfReadingOrder.Block(content.text,
                                content.bounds.map{b->NexusPdfReadingOrder.Rect(b.left.toDouble(),b.top.toDouble(),b.right.toDouble(),b.bottom.toDouble())})}
                            require(blocks.sumOf{it.text.length.toLong()}<=2_000_000L){"PDF page text exceeds the conversion working budget"}
                            NexusPdfReadingOrder.order(blocks,page.width.toDouble())
                        }else NexusPdfReadingOrder.Result(emptyList(),"source-layout-only",false)
                        val bitmap=native?.bitmap?:Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                        val image=working.image(number)
                        val part=File(working.dir,image.name+".part")
                        try{
                            if(native==null){
                                bitmap.eraseColor(Color.WHITE)
                                val matrix=Matrix().apply{setScale(width.toFloat()/page.width,height.toFloat()/page.height)}
                                page.render(bitmap,null,matrix,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                            checkActive()
                            FileOutputStream(part).use{raw->
                                if(!bitmap.compress(if(format=="EPUB")Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.WEBP_LOSSLESS,100,raw))
                                    throw IOException("PDF page raster could not be encoded")
                                raw.fd.sync()
                            }
                            val pixelSha=if(publicationRaster){
                                val expected=com.asterion.nexus.NexusComicOutputProof.planned(bitmap){checkActive();false}
                                val actual=android.graphics.BitmapFactory.decodeFile(part.path,android.graphics.BitmapFactory.Options().apply{
                                    inScaled=false;inPreferredConfig=Bitmap.Config.ARGB_8888
                                })?:throw IOException("The rendered PDF page could not be reopened")
                                try{
                                    check(actual.width==width&&actual.height==height&&com.asterion.nexus.NexusComicOutputProof.planned(actual){checkActive();false}==expected){
                                        "The lossless PDF page did not preserve the complete native rendered pixels"
                                    }
                                }finally{actual.recycle()}
                                expected
                            }else ""
                            if(!part.renameTo(image))throw IOException("Cannot retain converted PDF page")
                            val layer=if(format!="EPUB"||reading.text.isNotEmpty())NexusPdfTextEvidence.native(reading)
                            else if(ocrUnavailable)NexusPdfTextEvidence.unavailable("compatible-offline-engine-unavailable")
                            else try{
                                checkActive()
                                val recognized=image.inputStream().buffered().use{NexusBookOcr.recognize(c,it)}
                                checkActive()
                                NexusPdfTextEvidence.recognized(recognized)
                            }catch(e:NexusBookOcr.EngineUnavailable){
                                checkActive();ocrUnavailable=true
                                NexusPdfTextEvidence.unavailable("compatible-offline-engine-unavailable")
                            }catch(e:InterruptedIOException){throw e}
                            catch(e:Exception){
                                checkActive()
                                NexusPdfTextEvidence.unavailable("offline-recognition-failed")
                            }
                            working.retainPage(number,count,org.json.JSONObject()
                                .put("sourceWidth",page.width).put("sourceHeight",page.height)
                                .put("rasterWidth",width).put("rasterHeight",height)
                                .put("renderPolicy",if(native!=null)NexusPdfNativeRaster.POLICY else if(publicationRaster)"complete-300dpi-display-v1" else "legacy-preview")
                                .put("embeddedRasterEvidence",native?.evidence?:org.json.JSONObject.NULL)
                                .put("renderedPixelSha256",pixelSha)
                                .put("text",org.json.JSONArray(layer.text)).put("readingOrder",layer.method)
                                .put("reflow",layer.reflow).put("textEvidence",layer.evidence),checkActive)
                        }finally{bitmap.recycle();part.delete()}
                    }
                }
                }
            }
            proveInput(source,extent,sourceSha,checkActive)
            // Completed page receipts are immutable across interrupted archive
            // assembly. Verify each once while packaging, preserving all pages.
            FileOutputStream(working.building).use{raw->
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
                    for(number in 1..count){
                        checkActive()
                        val row=working.recoverPage(number,count,checkActive)
                            ?:throw IOException("A retained PDF page needs regeneration: "+number)
                        val image=working.image(number)
                        if(working.dir.usableSpace<512L*1024*1024+image.length())throw IOException("Insufficient PDF edition assembly space")
                        val imagePath=image.name
                        zip.putNextEntry(entry(if(format=="EPUB")"OEBPS/"+imagePath else imagePath))
                        image.inputStream().buffered().use{input->
                            val buffer=ByteArray(128*1024)
                            while(true){checkActive();val n=input.read(buffer);if(n<0)break;if(n>0)zip.write(buffer,0,n)}
                        }
                        zip.closeEntry()
                        val text=row.getJSONArray("text")
                        val proof=org.json.JSONObject(row.toString()).apply{remove("binding");remove("text");remove("pageCount");put("textBlocks",text.length())}
                        pages.put(proof)
                        if(format=="EPUB"){
                            val id="p"+number
                            val chapter="page-"+number+".xhtml"
                            val raster="""<figure><img src="$imagePath" alt="Source page $number" style="max-width:100%;height:auto"/></figure>"""
                            val prose=(0 until text.length()).joinToString(""){"<p dir=\"auto\" style=\"white-space:pre-wrap\">"+quote(text.getString(it))+"</p>"}
                            val body=when{
                                text.length()==0->raster
                                row.optJSONObject("textEvidence")?.optString("kind")=="offline-ocr"->
                                    raster+"""<details><summary>Offline OCR text (unreviewed recognition and reading order)</summary>$prose</details>"""
                                row.getBoolean("reflow")->prose+"""<details><summary>Source page layout</summary>$raster</details>"""
                                else->raster+"""<details><summary>Extracted text (logical reading order unverified)</summary>$prose</details>"""
                            }
                            write("OEBPS/"+chapter,"""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Page $number</title><meta charset="utf-8"/></head><body>$body</body></html>""")
                            manifest.append("""<item id="$id" href="$chapter" media-type="application/xhtml+xml"/><item id="img$number" href="$imagePath" media-type="image/png"/>""")
                            spine.append("""<itemref idref="$id"/>""");nav.append("""<li><a href="$chapter">Page $number</a></li>""")
                        }
                    }
                    val provenance=org.json.JSONObject().put("version",if(format=="EPUB")3 else 2).put("operation","pdf-edition-v1")
                        .put("sourceSha256",sourceSha).put("sourceBytes",extent).put("sourceMime","application/pdf")
                        .put("format",format).put("pageCount",count).put("pages",pages)
                    if(format=="EPUB"){
                        write("OEBPS/nav.xhtml","""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol>$nav</ol></nav></body></html>""")
                        val modified=Instant.ofEpochSecond((source.lastModified().takeIf{it>0}?:System.currentTimeMillis())/1000).toString()
                        write("OEBPS/content.opf","""<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="bookid">urn:sha256:$sourceSha:epub</dc:identifier><dc:source>urn:sha256:$sourceSha</dc:source><dc:title>${quote(title)}</dc:title><dc:language>und</dc:language><meta property="dcterms:modified">$modified</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest><spine>$spine</spine></package>""")
                    }
                    write("nexus-pdf-source.json",provenance.toString())
                    zip.finish();zip.flush();raw.fd.sync()
                }
            }
            checkActive()
            working.building.inputStream().use{ArchiveIntegrity.inspect(it,format,if(format=="ZIP")count else null)}
            java.util.zip.ZipFile(working.building).use{zip->
                check(zip.getEntry("nexus-pdf-source.json")!=null)
                for(i in 1..count){
                    val image=if(format=="EPUB")"OEBPS/"+working.image(i).name else working.image(i).name
                    check(zip.getEntry(image)?.size?.let{it>0}==true){"PDF source page missing from edition"}
                    if(format=="EPUB")check(zip.getEntry("OEBPS/page-"+i+".xhtml")?.size?.let{it>0}==true)
                }
            }
            val hash=sha(working.building,checkActive)
            working.installEdition(count,hash)
            return result(hash)
        }catch(e:Throwable){working.building.delete();working.close();throw e}
    }
}
