package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.util.AtomicFile
import org.json.JSONObject
import java.io.*
import java.util.zip.*
import kotlin.math.*

/** Conventional reflowable reading edition from PDF text or verified OCR.
 * The original PDF and its illustrations remain available and unchanged.
 * This is not a layout-preserving PDF or a comic-lettering adapter. */
internal object NexusPdfTextEdition {
    private fun esc(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")
    private fun atomic(file:File,text:String){
        val f=AtomicFile(file);val out=f.startWrite()
        try{out.write(text.toByteArray(Charsets.UTF_8));f.finishWrite(out)}catch(e:Exception){f.failWrite(out);throw e}
    }
    private fun sha(file:File):String=file.inputStream().use{stream->
        val digest=java.security.MessageDigest.getInstance("SHA-256");val buf=ByteArray(65536)
        while(true){val n=stream.read(buf);if(n<0)break;if(n>0)digest.update(buf,0,n)}
        digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    fun step(context:Context,item:NexusRegistry.Item,work:File,next:Int,language:String,revision:String,
             stop:()->Boolean,translate:(String)->String,checkpoint:(Int,Int)->Unit,
             begin:(Int,String)->Unit,seal:()->Unit):File?{
        fun checkStop(){if(stop())throw InterruptedException()}
        val uri=NexusLibraryProvider.uriFor(context,item.sha256)
        val fd=context.contentResolver.openFileDescriptor(uri,"r")?:error("PDF source unavailable")
        val renderer=try{PdfRenderer(fd)}catch(e:Exception){fd.close();throw e}
        renderer.use{pdf->
            val count=pdf.pageCount
            require(count in 1..3000&&next in 0..count)
            fun retained(i:Int)=NexusTranslationCheckpoint.retainedPage(File(work,"pdf-text-"+i+".json"),64*1024,stop,{proof->
                proof.getString("source")==item.sha256&&proof.getString("revision")==revision&&proof.getInt("page")==i&&
                    proof.get("empty") is Boolean
            },mapOf("sha256" to File(work,"pdf-text-"+i+".xhtml")))
            if(next<count){
                checkStop()
                if(retained(next)!=null)checkpoint(next+1,count)
                else{
                begin(next,"PDF page")
                var ocr=false
                val source=pdf.openPage(next).use{page->
                    var text=""
                    if(Build.VERSION.SDK_INT>=35)text=page.textContents.joinToString("\n"){it.text}
                    if(text.isBlank()){
                        // Scans need OCR; do not silently invent missing text.
                        ocr=true
                        val scale=minOf(2000.0/page.width.coerceAtLeast(1),2400.0/page.height.coerceAtLeast(1))
                        val bitmap=Bitmap.createBitmap((page.width*scale).roundToInt().coerceAtLeast(1),(page.height*scale).roundToInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                        try{
                            bitmap.eraseColor(Color.WHITE);page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val bytes=ByteArrayOutputStream().use{out->check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));out.toByteArray()}
                            val recognized=ByteArrayInputStream(bytes).use{NexusBookOcr.recognize(context,it,language)}
                            require(recognized.boxesDetected==recognized.linesRecognized&&recognized.regions.all{it.confidence>=0.85}){"PDF scan needs OCR review at page "+(next+1)}
                            text=recognized.text
                        }finally{bitmap.recycle()}
                    }
                    text
                }
                require(source.length<=500_000){"PDF page text budget exceeded"}
                checkStop()
                val paragraphs=source.split(Regex("\\r?\\n")).filter{it.isNotBlank()}
                val html=StringBuilder("<?xml version='1.0' encoding='utf-8'?><html xmlns='http://www.w3.org/1999/xhtml' xml:lang='en'><head><title>Page "+(next+1)+"</title><style>body{margin:1em;font-family:serif;line-height:1.55}p{margin:.65em 0}</style></head><body>")
                for(paragraph in paragraphs){checkStop();html.append("<p>").append(esc(translate(paragraph))).append("</p>")}
                html.append("</body></html>")
                seal()
                val page=File(work,"pdf-text-"+next+".xhtml");atomic(page,html.toString())
                atomic(File(work,"pdf-text-"+next+".json"),JSONObject().put("source",item.sha256).put("revision",revision).put("page",next)
                    .put("ocr",ocr).put("empty",paragraphs.isEmpty()).put("sha256",sha(page)).toString())
                checkpoint(next+1,count)
                }
                if(next+1<count)return null
            }
            var total=0L;var readable=0
            val hashes=ArrayList<String>(count)
            for(i in 0 until count){
                checkStop()
                val file=File(work,"pdf-text-"+i+".xhtml");val proof=retained(i)
                if(proof==null){checkpoint(i,count);return null}
                hashes.add(proof.getString("sha256"))
                if(!proof.getBoolean("empty"))readable++
                total+=file.length()
            }
            require(readable>0){"No readable PDF prose detected"}
            require(total<=128L*1024*1024&&work.usableSpace>total+64L*1024*1024)
            val out=File(work,"edition.epub")
            ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use{zip->
                fun add(name:String,text:String){zip.putNextEntry(ZipEntry(name));zip.write(text.toByteArray(Charsets.UTF_8));zip.closeEntry()}
                val mime="application/epub+zip".toByteArray(Charsets.US_ASCII)
                zip.putNextEntry(ZipEntry("mimetype").apply{method=ZipEntry.STORED;size=mime.size.toLong();crc=CRC32().apply{update(mime)}.value});zip.write(mime);zip.closeEntry()
                add("META-INF/container.xml","<?xml version='1.0'?><container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'><rootfiles><rootfile full-path='EPUB/package.opf' media-type='application/oebps-package+xml'/></rootfiles></container>")
                val manifest=StringBuilder();val spine=StringBuilder();val nav=StringBuilder()
                for(i in 0 until count){
                    checkStop()
                    zip.putNextEntry(ZipEntry("EPUB/page-"+i+".xhtml"));File(work,"pdf-text-"+i+".xhtml").inputStream().use{it.copyTo(zip)};zip.closeEntry()
                    manifest.append("<item id='p").append(i).append("' href='page-").append(i).append(".xhtml' media-type='application/xhtml+xml'/>")
                    spine.append("<itemref idref='p").append(i).append("'/>")
                    nav.append("<li><a href='page-").append(i).append(".xhtml'>Page ").append(i+1).append("</a></li>")
                }
                add("EPUB/nav.xhtml","<?xml version='1.0'?><html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'><head><title>Contents</title></head><body><nav epub:type='toc'><ol>"+nav+"</ol></nav></body></html>")
                val stamp=java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
                add("EPUB/package.opf","<?xml version='1.0'?><package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'><metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>urn:sha256:"+item.sha256+"</dc:identifier><dc:title>"+esc(item.displayName+" — English reading draft")+"</dc:title><dc:language>en</dc:language><meta property='dcterms:modified'>"+stamp+"</meta></metadata><manifest><item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>"+manifest+"</manifest><spine>"+spine+"</spine></package>")
            }
            require(NexusZipExtraction.inspect(out).files.size==4+count){"PDF reading edition archive incomplete"}
            ZipFile(out).use{zip->
                for(i in 0 until count){
                    checkStop()
                    val entry=zip.getEntry("EPUB/page-"+i+".xhtml")?:error("PDF reading page missing")
                    require(zip.getInputStream(entry).use{NexusTranslationCheckpoint.sha(it,stop)}==hashes[i]){
                        "PDF reading page readback mismatch"
                    }
                }
            }
            return out
        }
    }
}
