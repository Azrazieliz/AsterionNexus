package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import com.openlocal.office.core.BookArchive
import com.azrael.pixivdumpsync.NexusPdfHybridReading
import com.azrael.pixivdumpsync.NexusPdfReadingOrder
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
        try{out.write(text.toByteArray(Charsets.UTF_8));f.finishWrite(out)}catch(e:Throwable){f.failWrite(out);throw e}
    }
    private fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
    }
    private fun member(i:Int)="EPUB/page-"+i+".xhtml"

    private fun nativeBlocks(page:PdfRenderer.Page,stop:()->Boolean)=if(Build.VERSION.SDK_INT>=35)page.textContents.mapNotNull{part->
            active(stop)
            part.text.takeIf{it.isNotBlank()}?.let{
                NexusPdfReadingOrder.Block(it,part.bounds.map{r->
                    NexusPdfReadingOrder.Rect(r.left.toDouble(),r.top.toDouble(),r.right.toDouble(),r.bottom.toDouble())
                })
            }
        }else emptyList()
    private data class HybridCapture(val capture:NexusPdfReflow.Capture,val confirmed:NexusPdfHybridReading.Result)
    private fun hybrid(context:Context,page:PdfRenderer.Page,index:Int,language:String?,stop:()->Boolean,
                       native:List<NexusPdfReadingOrder.Block>,retainObservation:(NexusBookOcr.Result)->Unit={}):HybridCapture {
        fun blocks(result:NexusBookOcr.Result):List<NexusPdfReadingOrder.Block>{
            NexusPdfReflow.scanned(result,index) // validate actual complete OCR region roster
            require(abs(result.sourceWidth.toLong()*page.height-result.sourceHeight.toLong()*page.width)<=
                maxOf(page.width,page.height,result.sourceWidth,result.sourceHeight).toLong()){
                "PDF scan geometry disagrees with source page "+(index+1)
            }
            return result.regions.map{r->NexusPdfReadingOrder.Block(r.text,listOf(
                NexusPdfReadingOrder.Rect(r.x*page.width,r.y*page.height,
                    (r.x+r.width)*page.width,(r.y+r.height)*page.height)))}
        }
        // A selectable header or text overlay does NOT prove that the page
        // has no image-borne dialogue/body. Always compare actual rendered
        // OCR against the native text geometry, retaining distinct regions.
        val result=scan(context,page,language,stop);retainObservation(result)
        val observed=blocks(result)
        var repeatResult:NexusBookOcr.Result?=null
        val confirmed=NexusPdfHybridReading.confirmed(native,observed,page.width.toDouble(),page.height.toDouble(),stop){
            val repeat=scan(context,page,language,stop)
            require(repeat.modelId==result.modelId&&repeat.modelVersion==result.modelVersion){
                "PDF OCR capability changed during independent page readback"
            }
            repeatResult=repeat
            blocks(repeat)
        }?:throw NexusBookEnglishStaging.Incomplete("PDF page "+(index+1)+" has unreconciled native/OCR wording or ambiguous reading geometry")
        val body=confirmed.parts.joinToString("\n"){it.text}
        require(body.length<=BookArchive.domReadBudget()){"The actual available memory cannot admit this text page."}
        val capture=NexusPdfReflow.scanned(result,index)
        return HybridCapture(capture.copy(text=body,confidence=listOfNotNull(capture.confidence,repeatResult?.regions?.minOfOrNull{it.confidence}).minOrNull()),confirmed)
    }
    private fun capture(context:Context,page:PdfRenderer.Page,index:Int,language:String,stop:()->Boolean):NexusPdfReflow.Capture =
        hybrid(context,page,index,language,stop,nativeBlocks(page,stop)).capture

    /** A normal Gallery question must examine the actual rendered page,
     * even if its native layer contains selectable text. Reuse strict hybrid
     * geometry admission without publishing or modifying the PDF. */
    data class IndexedEvidence(val text:String,val coverage:String,val model:String,val version:String)
    @JvmStatic fun readerEvidence(context:Context,page:PdfRenderer.Page,index:Int,language:String?,stop:()->Boolean):NexusPdfSession.TextEvidence{
        val evidence=indexedEvidence(context,page,index,language,stop)
        return NexusPdfSession.TextEvidence(evidence.text,evidence.coverage)
    }
    @JvmStatic fun indexedEvidence(context:Context,page:PdfRenderer.Page,index:Int,language:String?,stop:()->Boolean):IndexedEvidence{
        active(stop)
        var observed:NexusBookOcr.Result?=null
        val native=try{nativeBlocks(page,stop)}catch(e:Exception){
            active(stop);if(e is android.os.OperationCanceledException||e is InterruptedException||e is InterruptedIOException)throw e
            val raw=scan(context,page,language,stop)
            val partial=checkNotNull(NexusPdfDocumentEvidence.fallback("",raw.text,raw.boxesDetected,raw.linesRecognized))
            return IndexedEvidence(partial.text,partial.coverage,raw.modelId,raw.modelVersion)
        }
        val result=try{NexusPdfDocumentEvidence.reconciled(hybrid(context,page,index,language,stop,native){observed=it}.confirmed)}
        catch(e:Exception){
            active(stop);if(e is android.os.OperationCanceledException||e is InterruptedException||e is InterruptedIOException)throw e
            val raw=observed
            NexusPdfDocumentEvidence.fallback(native.joinToString("\n"){it.text},raw?.text,raw?.boxesDetected,raw?.linesRecognized)?:throw e
        }
        return IndexedEvidence(result.text,result.coverage,observed?.modelId.orEmpty(),observed?.modelVersion.orEmpty())
    }

    /** The private index shares the same actual scan, not the translation
     * or reflow. An unconfirmed language stays null on its OCR receipt. */
    @JvmStatic fun scan(context:Context,page:PdfRenderer.Page,language:String?,stop:()->Boolean):NexusBookOcr.Result{
        active(stop)
        val scale=minOf(2000.0/page.width.coerceAtLeast(1),2400.0/page.height.coerceAtLeast(1))
        val width=(page.width*scale).roundToInt().coerceAtLeast(1)
        val height=(page.height*scale).roundToInt().coerceAtLeast(1)
        val file=File.createTempFile("pdf-ocr-",".png",context.cacheDir)
        try {
            val limit=width.toLong()*height*5+65536L
            if(NexusPhoneBudget.spendable(context.cacheDir)<limit)throw NexusBookOcr.StorageUnavailable()
            val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            try{
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                active(stop)
                file.outputStream().use{raw->
                    val guarded=object:OutputStream(){
                        var left=limit
                        override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
                        override fun write(data:ByteArray,offset:Int,count:Int){
                            active(stop)
                            if(count>left||count>NexusPhoneBudget.spendable(context.cacheDir))
                                throw NexusBookOcr.StorageUnavailable()
                            raw.write(data,offset,count)
                            left-=count
                        }
                    }
                    guarded.buffered(65536).use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
                }
            }finally{bitmap.recycle()}
            active(stop)
            val result=NexusBookOcr.stagedPage(context,file,language)
            active(stop)
            return result
        }finally{file.delete()}
    }

    private data class Metadata(val nav:ByteArray,val opf:ByteArray)
    /** Enforce the real reader's package and navigation limits, not an
     * arbitrary number of pages or a blanket total text-file allowance. */
    private fun metadata(item:NexusRegistry.Item,count:Int,created:Long,stop:()->Boolean):Metadata {
        val manifest=StringBuilder();val spine=StringBuilder();val nav=StringBuilder()
        val max=BookArchive.domReadBudget()
        for(i in 0 until count){
            if(i%256==0)active(stop)
            manifest.append("<item id='p").append(i).append("' href='page-").append(i).append(".xhtml' media-type='application/xhtml+xml'/>")
            spine.append("<itemref idref='p").append(i).append("'/>")
            nav.append("<li><a href='page-").append(i).append(".xhtml'>Page ").append(i+1).append("</a></li>")
            require(manifest.length+spine.length<=max && nav.length<=max){"Page inventory exceeds the native reader metadata budget."}
        }
        val navigation="<?xml version='1.0'?><html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'><head><title>Contents</title></head><body><nav epub:type='toc'><ol>"+nav+"</ol></nav></body></html>"
        val stamp=java.time.Instant.ofEpochMilli(created).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
        val packageText="<?xml version='1.0'?><package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'><metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>urn:sha256:"+item.sha256+"</dc:identifier><dc:title>"+esc(item.displayName+" — English reading draft")+"</dc:title><dc:language>en</dc:language><meta property='dcterms:modified'>"+stamp+"</meta></metadata><manifest><item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>"+manifest+"</manifest><spine>"+spine+"</spine></package>"
        val result=Metadata(navigation.toByteArray(Charsets.UTF_8),packageText.toByteArray(Charsets.UTF_8))
        require(result.nav.size<=max&&result.opf.size<=max){"The native EPUB reader cannot open this page inventory."}
        return result
    }

    fun step(context:Context,item:NexusRegistry.Item,work:File,next:Int,language:String,revision:String,
             stop:()->Boolean,translate:(String)->String,checkpoint:(Int,Int)->Unit,
             review:NexusProseReview.Recorder):File?{
        active(stop)
        val uri=NexusTranslationInput.selectedUri(context,NexusRegistry(context),item)
        val fd=context.contentResolver.openFileDescriptor(uri,"r")?:error("PDF source unavailable")
        val renderer=try{PdfRenderer(fd)}catch(e:Exception){fd.close();throw e}
        renderer.use{pdf->
            val count=pdf.pageCount
            require(count>0&&count.toLong()+4<=250000&&next in 0..count)
            if(next==0)metadata(item,count,0L,stop)
            fun pageFile(i:Int)=File(work,"pdf-text-"+i+".xhtml")
            fun proofFile(i:Int)=File(work,"pdf-text-"+i+".json")
            fun retained(i:Int)=NexusTranslationCheckpoint.retainedPage(proofFile(i),64*1024,stop,{proof->
                proof.getString("source")==item.sha256&&proof.getString("revision")==revision&&proof.getInt("page")==i&&
                    proof.getString("format")=="pdf-reading-page/2"&&proof.get("empty") is Boolean&&
                    proof.optString("sourceCoverage")=="native-rendered-reconciled-v1"&&proof.getString("method")=="ocr"&&proof.getInt("width")>0&&proof.getInt("height")>0
            },mapOf("sha256" to pageFile(i)))
            if(next<count){
                active(stop)
                val ready=retained(next)
                if(ready!=null)review.recordPdfPage(next,ready)
                else{
                    review.begin(next,"PDF page")
                    val proof=pdf.openPage(next).use{page->
                        val source=capture(context,page,next,language,stop)
                        active(stop)
                        NexusPdfReflow.write(pageFile(next),next,page.width,page.height,source,translate,stop)
                    }.put("source",item.sha256).put("revision",revision).put("sourceCoverage","native-rendered-reconciled-v1")
                    review.seal()
                    review.recordPdfPage(next,proof)
                    atomic(proofFile(next),proof.toString())
                }
                checkpoint(next+1,count)
                if(next+1<count)return null
            }
            val meta=metadata(item,count,review.pdfStart(),stop)
            var total=meta.nav.size.toLong()+meta.opf.size+4096L
            var readable=0
            for(i in 0 until count){
                active(stop)
                val proof=retained(i)
                if(proof==null){checkpoint(i,count);return null}
                check(proof.toString()==review.pdfProof(i).toString()){"Retained PDF page extraction changed."}
                if(!proof.getBoolean("empty"))readable++
                total=Math.addExact(total,pageFile(i).length()+512L)
            }
            require(readable>0){"No readable PDF prose detected"}
            require(total<=NexusPhoneBudget.spendable(work)){"Not enough room for the PDF reading edition."}
            val out=File(work,"edition.epub")
            NexusDraftHandoff.archive(out,stop).use{zip->
                fun entry(name:String)=NexusDraftHandoff.entry(name)
                fun add(name:String,bytes:ByteArray){zip.putNextEntry(entry(name));zip.write(bytes);zip.closeEntry()}
                val mime="application/epub+zip".toByteArray(Charsets.US_ASCII)
                zip.putNextEntry(entry("mimetype").apply{method=ZipEntry.STORED;size=mime.size.toLong();crc=CRC32().apply{update(mime)}.value})
                zip.write(mime);zip.closeEntry()
                add("META-INF/container.xml","<?xml version='1.0'?><container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'><rootfiles><rootfile full-path='EPUB/package.opf' media-type='application/oebps-package+xml'/></rootfiles></container>".toByteArray())
                for(i in 0 until count){
                    active(stop)
                    zip.putNextEntry(entry(member(i)))
                    pageFile(i).inputStream().use{it.copyTo(zip)}
                    zip.closeEntry()
                }
                add("EPUB/nav.xhtml",meta.nav)
                add("EPUB/package.opf",meta.opf)
            }
            require(NexusZipExtraction.open(out){stop()}.use{it.plan.files.size}==4+count){"PDF reading edition archive incomplete"}
            // Check the actual page spine and decoded text after reopening
            // through the production reader, not merely CRC/container success.
            BookArchive(context,Uri.fromFile(out),true).use{book->
                require(book.chapterCount()==count){"The reopened draft lost PDF pages."}
                for(i in 0 until count){
                    active(stop)
                    val proof=review.pdfProof(i)
                    check(book.chapterMember(i)==member(i)){"PDF reading order changed."}
                    val chapter=book.chapter(i)
                    val html=chapter.getString("html")
                    check(!chapter.getBoolean("fixed_layout")&&NexusLorePolicy.digest(html)==proof.getString("sha256")){
                        "PDF reading page bytes or reflow status changed."
                    }
                    review.readWording("PDF page",i){nextWord->NexusPdfReflow.readback(html,proof,nextWord,stop)}
                }
            }
            // The queue now performs one exact final source readback on
            // both this draft and a resumed pre-registration handoff.
            return out
        }
    }
}
