package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.ai.NexusKoreanBookOcr
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Book-only adapter to the retained native Core OCR pipeline.
 * No cloud translator, external application or speculative text generation. */
object NexusBookOcr {
    class EngineUnavailable(message:String):IOException(message)
    class StorageUnavailable:IOException("Free phone storage before processing this page")
    data class Region(val text:String,val x:Double,val y:Double,val width:Double,val height:Double,val confidence:Double)
    data class Result(val text:String,val modelId:String,val modelVersion:String,
                      val boxesDetected:Int,val linesRecognized:Int,val regions:List<Region>,val sourceWidth:Int,val sourceHeight:Int)
    private fun korean(context:Context,file:File):Result? {
        val k=NexusKoreanBookOcr.recognize(context,file)?:return null
        return Result(k.lines.joinToString("\n"){it.text},NexusKoreanBookOcr.ID,NexusKoreanBookOcr.VERSION,k.boxes,k.lines.size,
            k.lines.map{Region(it.text,it.x.toDouble()/k.width,it.y.toDouble()/k.height,it.w.toDouble()/k.width,it.h.toDouble()/k.height,it.confidence)},k.width,k.height)
    }
    private fun scriptCount(text:String,script:Character.UnicodeScript):Long =
        text.codePoints().filter{Character.UnicodeScript.of(it)==script}.count()
    @JvmStatic @JvmOverloads fun recognize(context:Context,input:InputStream,language:String?=null):Result{
        val app=context.applicationContext
        val file=File.createTempFile("nexus-book-ocr-",".page",app.cacheDir)
        try{
            file.outputStream().use{output->
                val buffer=ByteArray(65536)
                var total=0L
                while(true){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Book OCR cancelled")
                    val n=input.read(buffer)
                    if(n<0)break
                    if(n==0)throw IOException("OCR input stopped before the page ended")
                    total+=n
                    if(total>NexusComicResources.PAGE_BYTES)throw IOException("Page exceeds the OCR byte limit")
                    if(NexusPhoneBudget.spendable(app.cacheDir)<n)throw StorageUnavailable()
                    output.write(buffer,0,n)
                }
                if(total==0L)throw IOException("Empty page")
            }
            return recognizeFile(app,file,language)
        }finally{file.delete()}
    }

    /** A comic writer or a PDF renderer already has a bounded private PNG.
     * It retains deletion responsibility; never copy the whole page again. */
    internal fun stagedPage(context:Context,input:File,language:String?):Result {
        val app=context.applicationContext
        require(input.canonicalFile.parentFile==app.cacheDir.canonicalFile &&
            java.nio.file.Files.isRegularFile(input.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
            (input.name.startsWith("comic-ocr-")||input.name.startsWith("pdf-ocr-")) && input.name.endsWith(".png") &&
            input.length() in 1L..NexusComicResources.PAGE_BYTES){"Invalid staged OCR page"}
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Book OCR cancelled")
        return recognizeFile(app,input,language)
    }

    private fun recognizeFile(app:Context,file:File,language:String?):Result {
        if(language=="ko")return korean(app,file)?:throw EngineUnavailable("Verified Korean OCR model unavailable")
        StandaloneRuntime.initialize(app)
        val bundled=StandaloneRuntime.ensureBundledBookOcr()
        if(language in setOf("zh","mul")&&!bundled)throw EngineUnavailable("The verified Chinese recognizer is unavailable")
        val preferred=if(bundled)mapOf<String,Any>("model_id" to "asterion-ppocrv5-cjk","version" to "5.0.1") else emptyMap()
        val answer=StandaloneRuntime.runOcrPipeline(preferred+mapOf(
            "image_path" to file.absolutePath,
            "priority" to 5,
            "max_retries" to 0,
            "timeout_ms" to 120000L
        ))
        if(answer["ok"]!=true||answer["status"]!="succeeded"){
            val state=answer["status"]?.toString().orEmpty()
            if(state in setOf("incompatible","unsupported","invalid"))
                throw EngineUnavailable("Compatible verified local OCR model unavailable")
            throw IOException("Native OCR did not complete: "+state.take(60))
        }
        val result=answer["result"] as? Map<*,*>?:throw IOException("Native OCR returned no result")
        val text=result["text"] as? String?:throw IOException("Native OCR returned no text field")
        val stage=(answer["stages"] as? List<*>)?.filterIsInstance<Map<*,*>>()
            ?.lastOrNull{it["stage_type"]=="ocr"&&it["status"]=="succeeded"}
            ?:throw IOException("Native OCR execution receipt unavailable")
        val model=stage["model_id"]?.toString().orEmpty()
        val version=stage["model_version"]?.toString().orEmpty()
        if(model.isBlank()||version.isBlank())throw IOException("OCR model identity unavailable")
        if(language in setOf("zh","mul") && (model!="asterion-ppocrv5-cjk"||version!="5.0.1"))
            throw EngineUnavailable("Chinese OCR requires the admitted CJK recognizer")
        val lines=result["lines"] as? List<*>?:throw IOException("OCR region receipt unavailable")
        val boxes=(result["boxes_detected"] as? Number)?.toInt()
            ?:throw IOException("OCR detector receipt unavailable")
        if(boxes<0||lines.size>boxes)throw IOException("Inconsistent OCR region receipt")
        val width=(result["source_width"] as? Number)?.toInt()?:0
        val height=(result["source_height"] as? Number)?.toInt()?:0
        val regions=if(width>0&&height>0)lines.mapNotNull{raw->
            val line=raw as? Map<*,*>?:return@mapNotNull null
            val rect=line["bbox"] as? Map<*,*>?:return@mapNotNull null
            val x=(rect["x"] as? Number)?.toDouble()?:return@mapNotNull null
            val y=(rect["y"] as? Number)?.toDouble()?:return@mapNotNull null
            val w=(rect["w"] as? Number)?.toDouble()?:return@mapNotNull null
            val h=(rect["h"] as? Number)?.toDouble()?:return@mapNotNull null
            val score=(line["confidence"] as? Number)?.toDouble()?:return@mapNotNull null
            val value=line["text"] as? String?:return@mapNotNull null
            if(value.isBlank()||!listOf(x,y,w,h,score).all{it.isFinite()}||x<0||y<0||w<=0||h<=0||x+w>width||y+h>height||score !in 0.0..1.0)return@mapNotNull null
            Region(value,x/width,y/height,w/width,h/height,score)
        }else emptyList()
        val cjk=Result(text,model,version,boxes,lines.size,regions,width,height)
        if(language=="mul"){
            val k=korean(app,file)?:throw EngineUnavailable("Verified Korean OCR model unavailable for mixed page")
            return reconcileMixed(cjk,k)
        }
        // Unknown page language: only prefer Korean on strong Hangul evidence.
        // Japanese/Chinese explicitly selected pages retain their original recognizer.
        if(language==null&&scriptCount(text,Character.UnicodeScript.HIRAGANA)+scriptCount(text,Character.UnicodeScript.KATAKANA)<2) {
            val k=korean(app,file)
            if(k!=null&&k.regions.isNotEmpty()&&scriptCount(k.text,Character.UnicodeScript.HANGUL)>=3&&
                k.regions.filter{scriptCount(it.text,Character.UnicodeScript.HANGUL)>0}.map{it.confidence}.average()>=0.80)
                return k
        }
        return cjk
    }
    /** Both actual offline recognizers study the same source. Only an
     * independent one-to-one region correspondence can support combining
     * languages. Competing recognitions or unmatched regions remain a
     * source-evidence failure, not fabricated readable text. */
    internal fun reconcileMixed(cjk:Result,korean:Result):Result {
        fun complete(r:Result)=r.sourceWidth>0&&r.sourceHeight>0&&r.regions.size==r.boxesDetected&&
            r.regions.size==r.linesRecognized
        fun norm(s:String)=java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC).filterNot(Char::isWhitespace)
        fun overlap(a:Region,b:Region):Double{
            val intersection=(minOf(a.x+a.width,b.x+b.width)-maxOf(a.x,b.x)).coerceAtLeast(0.0)*
                (minOf(a.y+a.height,b.y+b.height)-maxOf(a.y,b.y)).coerceAtLeast(0.0)
            return intersection/(a.width*a.height+b.width*b.height-intersection)
        }
        if(!complete(cjk)||!complete(korean)||cjk.regions.size!=korean.regions.size||
            kotlin.math.abs(cjk.sourceWidth.toLong()*korean.sourceHeight-cjk.sourceHeight.toLong()*korean.sourceWidth)>
            maxOf(cjk.sourceWidth,cjk.sourceHeight,korean.sourceWidth,korean.sourceHeight))
            throw IOException("Mixed-script OCR coverage does not agree")
        val used=HashSet<Int>()
        val lines=cjk.regions.map{a->
            val candidates=korean.regions.withIndex().filter{overlap(a,it.value)>=0.65}
            val match=candidates.singleOrNull()?:throw IOException("Mixed-script OCR region geometry is ambiguous")
            if(!used.add(match.index))throw IOException("Mixed-script OCR regions overlap")
            val b=match.value
            val left=NexusTranslationQueue.scriptEvidence(a.text)
            val right=NexusTranslationQueue.scriptEvidence(b.text)
            val chosen=when{
                norm(a.text)==norm(b.text)->if(a.confidence>=b.confidence)a else b
                left.mixed||right.mixed->null
                left.language=="ja"&&right.language!="ko"&&a.confidence>=0.85->a
                right.language=="ko"&&left.language!="ja"&&b.confidence>=0.90&&
                    (left.language=="ko"||b.confidence>a.confidence+0.07)->b
                left.language=="ja"&&a.confidence>=0.90&&a.confidence>b.confidence+0.10->a
                NexusTranslationQueue.hasCjk(a.text)&&right.language==null&&a.confidence>=0.90&&a.confidence>b.confidence+0.10->a
                else->null
            }?:throw IOException("Mixed-script OCR wording is not independently resolved")
            // Preserve the region geometry from the CJK full-page receipt;
            // both recognizers already established correspondence.
            chosen.copy(x=a.x,y=a.y,width=a.width,height=a.height)
        }
        return Result(lines.joinToString("\n"){it.text},cjk.modelId+"+"+korean.modelId,
            cjk.modelVersion+"+"+korean.modelVersion,lines.size,lines.size,lines,cjk.sourceWidth,cjk.sourceHeight)
    }

}
