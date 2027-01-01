package com.azrael.pixivdumpsync

import kotlin.math.*
import java.io.InterruptedIOException

/** Admit selectable text and image-borne text together only when the
 * actual visual observations can be mapped to the native text layer.
 * No global string subtraction (which loses repeated words or captions). */
internal object NexusPdfHybridReading {
    data class Part(val text:String,val nativeIndices:List<Int>,val observedIndices:List<Int>)
    data class Result(val parts:List<Part>,val nativeOrder:String,val observedOrder:String,val authority:String)
    private fun compact(raw:String):String=buildString{
        val value=java.text.Normalizer.normalize(raw,java.text.Normalizer.Form.NFKC)
        val points=value.codePoints().iterator()
        while(points.hasNext()){val cp=points.nextInt();if(!Character.isWhitespace(cp)&&!Character.isSpaceChar(cp)&&cp!=0x00ad)appendCodePoint(cp)}
    }
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Hybrid PDF reading paused")}
    private fun intersection(a:NexusPdfReadingOrder.Rect,b:NexusPdfReadingOrder.Rect)=
        (min(a.right,b.right)-max(a.left,b.left)).coerceAtLeast(0.0)*(min(a.bottom,b.bottom)-max(a.top,b.top)).coerceAtLeast(0.0)
    private fun area(a:NexusPdfReadingOrder.Rect)=(a.right-a.left)*(a.bottom-a.top)
    private fun matches(a:NexusPdfReadingOrder.Rect,b:NexusPdfReadingOrder.Rect):Boolean{
        val cross=intersection(a,b)
        return cross>0.0&&cross/min(area(a),area(b))>=0.55
    }
    fun reconcile(nativeInput:List<NexusPdfReadingOrder.Block>,ocrInput:List<NexusPdfReadingOrder.Block>,
                  width:Double,height:Double,stop:()->Boolean):Result?{
        val native=nativeInput.filter{it.text.isNotBlank()}
        val ocr=ocrInput.filter{it.text.isNotBlank()}
        if(width<=0||height<=0||!width.isFinite()||!height.isFinite())return null
        fun valid(block:NexusPdfReadingOrder.Block)=block.lines.isNotEmpty()&&block.lines.all{
            it.valid()&&it.left>=-1.0&&it.top>=-1.0&&it.right<=width+1.0&&it.bottom<=height+1.0
        }
        if((native+ocr).any{!valid(it)})return null
        if(ocr.isEmpty())return if(native.isEmpty())Result(emptyList(),"source-layout-only","source-layout-only","image-only")else null
        val observed=NexusPdfReadingOrder.order(ocr,width)
        if(!observed.reflow||observed.indices.size!=ocr.size)return null
        if(native.isEmpty())return Result(observed.indices.map{Part(ocr[it].text,emptyList(),listOf(it))},
            "source-layout-only",observed.method,"rendered-ocr-only-independent-readback")
        val nOrder=NexusPdfReadingOrder.order(native,width)
        if(!nOrder.reflow||nOrder.indices.size!=native.size)return null
        val total=Math.addExact(native.size,ocr.size)
        val parent=IntArray(total){it}
        fun find(v:Int):Int{var x=v;while(parent[x]!=x){parent[x]=parent[parent[x]];x=parent[x]};return x}
        fun merge(a:Int,b:Int){val left=find(a);val right=find(b);if(left!=right)parent[right]=left}
        // Store only the bipartite components, not an NxM match matrix.
        // Partial geometric overlap is not sufficient to suppress native
        // or observed wording. Uncertain cross-component overlap is held.
        for((i,n) in native.withIndex()){
            active(stop)
            var found=false
            for((j,o) in ocr.withIndex()){
                if(j%64==0)active(stop)
                if(n.lines.any{a->o.lines.any{b->matches(a,b)}}){merge(i,native.size+j);found=true}
            }
            if(!found)return null
        }
        for((i,n) in native.withIndex()){
            active(stop)
            for((j,o) in ocr.withIndex()){
                if(j%64==0)active(stop)
                if(find(i)!=find(native.size+j)&&n.lines.any{a->o.lines.any{b->intersection(a,b)>0.1*min(area(a),area(b))}})
                    return null
            }
        }
        val nativeGroups=nOrder.indices.groupBy{find(it)}
        val observedGroups=observed.indices.groupBy{find(native.size+it)}
        val nativeGroupOrder=nOrder.indices.map{find(it)}.distinct()
        val actualNativeOrder=observed.indices.map{find(native.size+it)}.filter{it in nativeGroups}.distinct()
        if(nativeGroupOrder!=actualNativeOrder)return null
        val actual=ArrayList<Part>()
        var cursor=0
        while(cursor<observed.indices.size){
            active(stop)
            val group=find(native.size+observed.indices[cursor])
            val ids=observedGroups.getValue(group)
            // Components may not swallow intervening unmapped scanned text.
            if(observed.indices.subList(cursor,minOf(observed.indices.size,cursor+ids.size))!=ids)return null
            val detected=ids.joinToString("\n"){ocr[it].text}
            val natives=nativeGroups[group].orEmpty()
            val reading=if(natives.isEmpty())detected else{
                val actualNative=natives.joinToString("\n"){native[it].text}
                if(compact(actualNative)!=compact(detected))return null
                actualNative
            }
            actual+=Part(reading,natives,ids);cursor+=ids.size
        }
        if(actual.flatMap{it.nativeIndices}!=nOrder.indices||actual.flatMap{it.observedIndices}!=observed.indices)return null
        return Result(actual,nOrder.method,observed.method,
            if(actual.any{it.nativeIndices.isEmpty()})"hybrid-native-and-ocr-independent-readback" else "native-and-rendered-ocr-reconciled")
    }

    /** Shared admission for the reflow fallback. An OCR-only region (or
     * an ostensibly blank page) needs a fresh, complete source observation.
     * Do not substitute native text when OCR is absent or contradictory. */
    fun confirmed(native:List<NexusPdfReadingOrder.Block>,observed:List<NexusPdfReadingOrder.Block>,
                  width:Double,height:Double,stop:()->Boolean,
                  reopen:()->List<NexusPdfReadingOrder.Block>):Result? {
        val result=reconcile(native,observed,width,height,stop)?:return null
        if(result.parts.isEmpty()||result.parts.any{it.nativeIndices.isEmpty()})
            if(!sameObservation(observed,reopen(),stop))return null
        return result
    }

    /** Separate recognition of the same decoded raster has to recover the
     * complete observed region list, same source wording and matching
     * geometry. Repeated identical text is resolved by geometry, not text. */
    fun sameObservation(first:List<NexusPdfReadingOrder.Block>,second:List<NexusPdfReadingOrder.Block>,stop:()->Boolean):Boolean{
        if(first.size!=second.size)return false
        val used=HashSet<Int>()
        for(a in first){
            active(stop)
            val matching=second.indices.filter{j->j !in used&&compact(a.text)==compact(second[j].text)&&
                a.lines.size==second[j].lines.size&&a.lines.zip(second[j].lines).all{(x,y)->matches(x,y)&&
                    intersection(x,y)/max(area(x),area(y))>=0.75}}
            if(matching.size!=1)return false
            used+=matching.single()
        }
        return used.size==second.size
    }
}
