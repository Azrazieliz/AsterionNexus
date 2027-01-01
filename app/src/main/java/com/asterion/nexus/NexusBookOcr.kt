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

    private fun recognizeCjk(app:Context,file:File,language:String?):Result {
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
        return Result(text,model,version,boxes,lines.size,regions,width,height)
    }
    private fun recognizeFile(app:Context,file:File,language:String?):Result {
        if(language=="ko")return korean(app,file)?:throw EngineUnavailable("Verified Korean OCR model unavailable")
        val cjk=recognizeCjk(app,file,language)
        if(language=="mul"){
            val k=korean(app,file)?:throw EngineUnavailable("Verified Korean OCR model unavailable for mixed page")
            return reconcileMixed(cjk,k){recoverMixedRegion(app,file,it)}
        }
        // Unknown page language: explicit source scopes retain their own
        // recognizer. An unscoped page with independent Kana and Hangul
        // observations in distinct regions needs dual coverage, not a
        // page-wide model choice that omits one language.
        if(language==null) {
            val k=korean(app,file)
            if(k!=null){
                val hangul=k.regions.filter{scriptCount(it.text,Character.UnicodeScript.HANGUL)>0&&it.confidence>=0.90}
                val kana=cjk.regions.filter{scriptCount(it.text,Character.UnicodeScript.HIRAGANA)+
                    scriptCount(it.text,Character.UnicodeScript.KATAKANA)>0&&it.confidence>=0.85}
                fun overlaps(a:Region,b:Region)=minOf(a.x+a.width,b.x+b.width)>maxOf(a.x,b.x)&&
                    minOf(a.y+a.height,b.y+b.height)>maxOf(a.y,b.y)
                val mixed=NexusTranslationQueue.scriptEvidence(cjk.text).mixed||kana.any{a->hangul.any{b->!overlaps(a,b)}}
                if(mixed)return reconcileMixed(cjk,k){recoverMixedRegion(app,file,it)}
                if(kana.isEmpty()&&scriptCount(k.text,Character.UnicodeScript.HANGUL)>=3&&hangul.isNotEmpty()&&
                    k.regions.size==k.boxesDetected&&k.regions.size==k.linesRecognized)
                    return k
            }
        }
        return cjk
    }
    /** Reopen the exact pixels of a conflicting detector component at
     * native crop resolution. Both OCR engines must independently yield the
     * same complete lettering/geometry in that crop. Never compose a word
     * from whichever engine happens to assign the larger probability. */
    @Suppress("DEPRECATION")
    private fun recoverMixedRegion(app:Context,file:File,region:Region):List<Region>? {
        if(NexusPhoneBudget.spendable(app.cacheDir)<=0)throw StorageUnavailable()
        val decoder=try{android.graphics.BitmapRegionDecoder.newInstance(file.absolutePath,false)}
        catch(_:IOException){return null}?:return null
        try{
            val width=decoder.width;val height=decoder.height
            if(width<=0||height<=0)return null
            val left=kotlin.math.floor(region.x*width).toInt().coerceIn(0,width-1)
            val top=kotlin.math.floor(region.y*height).toInt().coerceIn(0,height-1)
            val right=kotlin.math.ceil((region.x+region.width)*width).toInt().coerceIn(left+1,width)
            val bottom=kotlin.math.ceil((region.y+region.height)*height).toInt().coerceIn(top+1,height)
            val rect=android.graphics.Rect(left,top,right,bottom)
            NexusComicResources.page(app,rect.width(),rect.height())
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Mixed-script OCR cancelled")
            val bitmap=decoder.decodeRegion(rect,android.graphics.BitmapFactory.Options().apply{
                inPreferredConfig=android.graphics.Bitmap.Config.ARGB_8888
            })?:return null
            val crop=try{File.createTempFile("mixed-ocr-",".png",app.cacheDir)}
                catch(e:IOException){bitmap.recycle();throw e}
            try{
                bitmap.usePixels(crop)
                val a=recognizeCjk(app,crop,"mul")
                val b=korean(app,crop)?:throw EngineUnavailable("Verified Korean OCR model unavailable for mixed region")
                // No recursive crop or single-engine confidence fallback.
                val matched=try{reconcileMixed(a,b,strictWording=true)}catch(e:java.io.InterruptedIOException){throw e}
                    catch(_:IOException){return null}
                return matched.regions.map{line->
                    Region(line.text,(left+line.x*rect.width())/width,(top+line.y*rect.height())/height,
                        line.width*rect.width()/width,line.height*rect.height()/height,line.confidence)
                }
            }finally{if(!bitmap.isRecycled)bitmap.recycle();crop.delete()}
        }finally{decoder.recycle()}
    }
    private fun android.graphics.Bitmap.usePixels(file:File){
        try{file.outputStream().use{output->
            if(!compress(android.graphics.Bitmap.CompressFormat.PNG,100,output))throw IOException("Mixed-script OCR crop encoding failed")
        }}finally{recycle()}
    }
    /** Both actual offline recognizers study the same source. Independent
     * spatial and wording correspondence may include equivalent split
     * lines; competing recognitions or unmatched regions remain an
     * evidence failure, not fabricated readable text. */
    internal fun reconcileMixed(cjk:Result,korean:Result,strictWording:Boolean=false,
                                recover:((Region)->List<Region>?)?=null):Result {
        fun complete(r:Result)=r.sourceWidth>0&&r.sourceHeight>0&&r.regions.size==r.boxesDetected&&
            r.regions.size==r.linesRecognized&&java.text.Normalizer.normalize(r.text,java.text.Normalizer.Form.NFKC).filterNot(Char::isWhitespace)==
                java.text.Normalizer.normalize(r.regions.joinToString(""){it.text},java.text.Normalizer.Form.NFKC).filterNot(Char::isWhitespace)&&
            r.regions.all{line->
                listOf(line.x,line.y,line.width,line.height,line.confidence).all{it.isFinite()}&&line.x>=0&&line.y>=0&&
                    line.width>0&&line.height>0&&line.x+line.width<=1.000001&&line.y+line.height<=1.000001&&
                    line.confidence in 0.0..1.0&&line.text.isNotBlank()
            }
        fun norm(s:String)=java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC).filterNot(Char::isWhitespace)
        fun intersection(a:Region,b:Region):Double=
            (minOf(a.x+a.width,b.x+b.width)-maxOf(a.x,b.x)).coerceAtLeast(0.0)*
                (minOf(a.y+a.height,b.y+b.height)-maxOf(a.y,b.y)).coerceAtLeast(0.0)
        fun area(a:Region)=a.width*a.height
        fun envelope(rows:List<Region>):Region{
            val left=rows.minOf{it.x};val top=rows.minOf{it.y}
            return Region("",left,top,rows.maxOf{it.x+it.width}-left,rows.maxOf{it.y+it.height}-top,1.0)
        }
        fun iou(a:Region,b:Region):Double {
            val shared=intersection(a,b)
            return shared/(area(a)+area(b)-shared)
        }
        if(!complete(cjk)||!complete(korean)||
            kotlin.math.abs(cjk.sourceWidth.toLong()*korean.sourceHeight-cjk.sourceHeight.toLong()*korean.sourceWidth)>
            maxOf(cjk.sourceWidth,cjk.sourceHeight,korean.sourceWidth,korean.sourceHeight))
            throw IOException("Mixed-script OCR coverage does not agree")
        // Two real recognizers often segment the exact same visible line
        // differently (one long Korean line vs two CJK fragments). Build
        // bipartite geometry components rather than requiring identical
        // detector line counts. Every fragment still needs corroboration.
        val left=cjk.regions;val right=korean.regions
        val leftEdges=List(left.size){mutableListOf<Int>()};val rightEdges=List(right.size){mutableListOf<Int>()}
        for(i in left.indices)for(j in right.indices){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Mixed-script OCR cancelled")
            if(intersection(left[i],right[j])/minOf(area(left[i]),area(right[j]))>=0.65){
                leftEdges[i].add(j);rightEdges[j].add(i)
            }
        }
        if(leftEdges.any{it.isEmpty()}||rightEdges.any{it.isEmpty()})throw IOException("Mixed-script OCR regions lack independent correspondence")
        val visitedL=HashSet<Int>();val visitedR=HashSet<Int>();val lines=ArrayList<Region>()
        var recoveredComponents=0
        // Independently measured horizontal/vertical fragments may be
        // concatenated only if their ordering and geometry are unambiguous.
        fun ordered(rows:List<Region>,vertical:Boolean):List<Region>?{
            if(rows.size<=1)return rows
            val order=if(vertical)rows.sortedBy{it.y}else rows.sortedBy{it.x}
            if(order.zipWithNext().any{(a,b)->
                val beforeEnd=if(vertical)a.y+a.height else a.x+a.width
                val nextStart=if(vertical)b.y else b.x
                val advance=if(vertical)minOf(a.height,b.height)else minOf(a.width,b.width)
                val crossOverlap=if(vertical)(minOf(a.x+a.width,b.x+b.width)-maxOf(a.x,b.x))/minOf(a.width,b.width)
                    else (minOf(a.y+a.height,b.y+b.height)-maxOf(a.y,b.y))/minOf(a.height,b.height)
                beforeEnd-nextStart>advance*0.25||crossOverlap<0.5
            })return null
            return order
        }
        for(start in left.indices){
            if(!visitedL.add(start))continue
            val ls=mutableListOf<Int>();val rs=mutableListOf<Int>()
            val queue=java.util.ArrayDeque<Pair<Boolean,Int>>()
            queue.add(true to start)
            while(queue.isNotEmpty()){
                val (isLeft,index)=queue.removeFirst()
                if(isLeft){ls.add(index);for(next in leftEdges[index])if(visitedR.add(next))queue.add(false to next)}
                else{rs.add(index);for(next in rightEdges[index])if(visitedL.add(next))queue.add(true to next)}
            }
            val a=ls.sorted().map{left[it]};val b=rs.sorted().map{right[it]}
            val boxA=envelope(a);val boxB=envelope(b)
            if(iou(boxA,boxB)<0.65)throw IOException("Mixed-script OCR grouped geometry is ambiguous")
            fun recoverComponent():Boolean {
                val box=envelope(a+b)
                val revised=recover?.invoke(box)?.takeIf{it.isNotEmpty()}?:return false
                if(revised.any{r->r.text.isBlank()||r.confidence !in 0.85..1.0||
                        !listOf(r.x,r.y,r.width,r.height).all{it.isFinite()}||r.width<=0||r.height<=0||
                        intersection(box,r)/area(r)<0.99})return false
                val revisedBox=envelope(revised)
                // The recrop must continue to account for every old
                // detector fragment, not merely one readable substring.
                if(iou(revisedBox,box)<0.65||(a+b).any{old->intersection(revisedBox,old)/area(old)<0.75}||
                    revised.any{fresh->(left+right).any{other->other !in a&&other !in b&&intersection(fresh,other)/area(fresh)>0.1}})return false
                val vertical=box.height>box.width*1.5
                val sorted=ordered(revised,vertical)?:return false
                lines+=sorted;recoveredComponents++
                return true
            }
            if(a.size!=1||b.size!=1){
                val vertical=boxA.height>boxA.width*1.5&&boxB.height>boxB.width*1.5
                val aa=ordered(a,vertical)?:throw IOException("Mixed-script OCR fragment order is ambiguous")
                val bb=ordered(b,vertical)?:throw IOException("Mixed-script OCR fragment order is ambiguous")
                if(norm(aa.joinToString(""){it.text})!=norm(bb.joinToString(""){it.text})||
                    (aa+bb).any{it.confidence<0.85}){
                    if(recoverComponent())continue
                    throw IOException("Mixed-script OCR fragmented wording is not independently resolved")
                }
                // Preserve an actual recognizer's admitted original boxes;
                // do not manufacture a merged line or invented text.
                lines+=when{
                    aa.size<bb.size->aa
                    bb.size<aa.size->bb
                    aa.minOf{it.confidence}>=bb.minOf{it.confidence}->aa
                    else->bb
                }
                continue
            }
            val aa=a.single();val bb=b.single()
            val le=NexusTranslationQueue.scriptEvidence(aa.text)
            val re=NexusTranslationQueue.scriptEvidence(bb.text)
            val chosen=when{
                norm(aa.text)==norm(bb.text)&&(!strictWording||minOf(aa.confidence,bb.confidence)>=0.85)->if(aa.confidence>=bb.confidence)aa else bb
                strictWording||le.mixed||re.mixed->null
                le.language=="ja"&&re.language!="ko"&&aa.confidence>=0.85->aa
                re.language=="ko"&&le.language!="ja"&&bb.confidence>=0.90&&
                    (le.language=="ko"||bb.confidence>aa.confidence+0.07)->bb
                le.language=="ja"&&aa.confidence>=0.90&&aa.confidence>bb.confidence+0.10->aa
                NexusTranslationQueue.hasCjk(aa.text)&&re.language==null&&aa.confidence>=0.90&&aa.confidence>bb.confidence+0.10->aa
                else->null
            }
            if(chosen==null){
                if(recoverComponent())continue
                throw IOException("Mixed-script OCR wording is not independently resolved")
            }
            // Preserve the region geometry from the CJK full-page receipt;
            // both recognizers already established correspondence.
            lines+=chosen.copy(x=aa.x,y=aa.y,width=aa.width,height=aa.height)
        }
        return Result(lines.joinToString("\n"){it.text},cjk.modelId+"+"+korean.modelId,
            cjk.modelVersion+"+"+korean.modelVersion+(if(recoveredComponents>0)":dual-region-reopen-v1" else ""),
            lines.size,lines.size,lines,cjk.sourceWidth,cjk.sourceHeight)
    }

}
