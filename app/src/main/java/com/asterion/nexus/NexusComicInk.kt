package com.asterion.nexus

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import org.json.JSONObject
import java.io.Closeable
import java.io.InterruptedIOException

/** Prove the actual native glyph raster fits before removing any old ink.
 * A measured advance is not proof: real glyphs can overhang both axes. */
internal object NexusComicInk {
    class Layer(private val image:Bitmap,private val bounds:Rect,private val guard:Int,
                val evidence:JSONObject,private val actualInk:Rect=bounds):Closeable {
        val paintedBounds get()=Rect(actualInk)
        fun apply(canvas:Canvas){
            // Explicit source/destination rectangles avoid density rescaling.
            val source=Rect(guard,guard,image.width-guard,image.height-guard)
            canvas.drawBitmap(image,source,bounds,null)
        }
        override fun close(){image.recycle()}
    }

    private fun drawable(text:String,paint:TextPaint):Boolean {
        if(text.isBlank() || !Charsets.UTF_8.newEncoder().canEncode(text))return false
        var at=0
        while(at<text.length){
            val code=text.codePointAt(at)
            at+=Character.charCount(code)
            if(code==10||code==13||code==9||Character.isSpaceChar(code))continue
            if(Character.isISOControl(code)||Character.getType(code)==Character.FORMAT.toInt()||
                !paint.hasGlyph(String(Character.toChars(code))))return false
        }
        return true
    }

    fun fit(text:String,ink:Int,bounds:Rect,padding:Int,largest:Int,stop:()->Boolean):Layer? {
        val aw=bounds.width()-2*padding
        val ah=bounds.height()-2*padding
        if(aw<=0||ah<=0)return null
        val paint=TextPaint(Paint.ANTI_ALIAS_FLAG).apply{
            color=ink
            typeface=Typeface.create("sans-serif",Typeface.NORMAL)
        }
        if(!drawable(text,paint))return null
        for(size in minOf(largest,ah) downTo 10){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Comic lettering paused")
            paint.textSize=size.toFloat()
            val layout=StaticLayout.Builder.obtain(text,0,text.length,paint,aw)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(true)
                .setLineSpacing(0f,1.05f).setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build()
            if(layout.lineCount==0||layout.height>ah||layout.getLineEnd(layout.lineCount-1)!=text.length||
                (0 until layout.lineCount).any{layout.getLineWidth(it)>aw+0.5f||layout.getEllipsisCount(it)>0})continue
            val guard=size
            val width=bounds.width()+2*guard
            val height=bounds.height()+2*guard
            val runtime=Runtime.getRuntime()
            val remaining=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
            if(width<1||height<1||width.toLong()*height>remaining/16)continue
            val layer=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            var retained=false
            try{
                val top=guard+(bounds.height()-layout.height)/2
                val canvas=Canvas(layer)
                canvas.translate((guard+padding).toFloat(),top.toFloat())
                layout.draw(canvas)
                val row=IntArray(width)
                var pixels=0L
                var strong=0L
                var overhang=false
                val drawn=BooleanArray(layout.lineCount)
                for(y in 0 until height){
                    if(y%128==0&&(stop()||Thread.currentThread().isInterrupted))throw InterruptedIOException("Lettering paused")
                    layer.getPixels(row,0,width,0,y,width,1)
                    for(x in row.indices){
                        val alpha=row[x] ushr 24
                        if(alpha==0)continue
                        if(x<guard||y<guard||x>=width-guard||y>=height-guard){
                            overhang=true
                            break
                        }
                        pixels++
                        if(alpha>=128){
                            strong++
                            drawn[layout.getLineForVertical(y-top)]=true
                        }
                    }
                    if(overhang)break
                }
                if(overhang||strong==0L||drawn.indices.any{line->
                    !drawn[line]&&text.substring(layout.getLineStart(line),layout.getLineEnd(line)).isNotBlank()
                })continue
                val proof=JSONObject().put("type","native-glyph-raster/1").put("font_px",size)
                    .put("line_count",layout.lineCount).put("ink_pixels",pixels).put("solid_pixels",strong)
                    .put("guard_px",guard).put("clipped",false)
                val result=Layer(layer,Rect(bounds),guard,proof)
                retained=true
                return result
            }finally{if(!retained)layer.recycle()}
        }
        return null
    }

    /** Fit a genuinely irregular enclosed speech region, not a rectangular
     * opacity overlay. Every usable pixel must be connected to the independently
     * observed source-fill seed, and every actual rendered native glyph pixel
     * must remain in that safe connected interior. Layout wraps complete text
     * across row-specific verified corridors; no clipping, omitted words,
     * stretching, guessed hidden background or changes to other regions. */
    fun fitShape(text:String,ink:Int,bounds:Rect,source:Rect,largest:Int,minimum:Int,
                 stop:()->Boolean,allowed:(Int,Int)->Boolean):Layer?{
        val w=bounds.width();val h=bounds.height();val area=w.toLong()*h
        if(w<3||h<3||area>Int.MAX_VALUE||minimum>largest||minimum<1||!bounds.contains(source))return null
        fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Shape lettering paused")}
        val rt=Runtime.getRuntime()
        val available=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory())
        // One local connected-component roster and a column-wise unsafe
        // prefix table. Reject real current memory pressure, not a chosen
        // global bubble/page extent. The existing rectangular fit remains.
        if(area*16L>available||w.toLong()*(h.toLong()+1)>Int.MAX_VALUE)return null
        val paint=TextPaint(Paint.ANTI_ALIAS_FLAG).apply{
            color=ink;typeface=Typeface.create("sans-serif",Typeface.NORMAL)
        }
        if(!drawable(text,paint))return null
        val eligible=BooleanArray(area.toInt())
        for(y in 0 until h){
            active()
            for(x in 0 until w)eligible[y*w+x]=allowed(bounds.left+x,bounds.top+y)
        }
        // The existing source rectangle perimeter is independently checked
        // before admitting this route. A nearby disconnected white area
        // in the bounding rectangle is not part of the same speech bubble.
        val seed=(source.top-bounds.top)*w+source.left-bounds.left
        if(seed !in eligible.indices||!eligible[seed])return null
        val connected=BooleanArray(eligible.size)
        val queue=IntArray(eligible.size);var read=0;var count=1
        queue[0]=seed;connected[seed]=true
        while(read<count){
            if(read%2048==0)active()
            val at=queue[read++];val x=at%w;val y=at/w
            fun visit(next:Int){
                if(eligible[next]&&!connected[next]){connected[next]=true;queue[count++]=next}
            }
            if(x>0)visit(at-1)
            if(x+1<w)visit(at+1)
            if(y>0)visit(at-w)
            if(y+1<h)visit(at+w)
        }
        val stride=h+1;val unsafe=IntArray(w*stride)
        for(x in 0 until w){
            if(x%32==0)active()
            for(y in 0 until h)unsafe[x*stride+y+1]=unsafe[x*stride+y]+
                (if(connected[y*w+x])0 else 1)
        }
        val anchor=(source.centerX()-bounds.left).coerceIn(0,w-1)
        fun corridor(top:Int,bottom:Int,padding:Int):Rect?{
            // Reserve an actual safe border all around each line, not just
            // around the entire bounding box.
            val y0=top-padding;val y1=bottom+padding
            if(y0<0||y1>h||top>=bottom)return null
            var begin=-1;var best:Rect?=null
            fun consider(end:Int){
                if(begin<0||end-begin<=padding*2)return
                val candidate=Rect(begin+padding,top,end-padding,bottom)
                val prior=best
                if(prior==null||candidate.width()>prior.width()||
                    candidate.width()==prior.width()&&kotlin.math.abs(candidate.centerX()-anchor)<kotlin.math.abs(prior.centerX()-anchor))best=candidate
            }
            for(x in 0 until w){
                val good=unsafe[x*stride+y1]==unsafe[x*stride+y0]
                if(good&&begin<0)begin=x else if(!good&&begin>=0){consider(x);begin=-1}
            }
            consider(w)
            return best
        }
        // Unicode line-break opportunities are actual source offsets. Never
        // cut a grapheme, invent a hyphen, or discard an explicit line break.
        val breaker=java.text.BreakIterator.getLineInstance(java.util.Locale.ROOT)
        breaker.setText(text)
        val breaks=ArrayList<Int>();var boundary=breaker.first()
        while(boundary!=java.text.BreakIterator.DONE){breaks.add(boundary);boundary=breaker.next()}
        if(breaks.firstOrNull()!=0||breaks.lastOrNull()!=text.length)return null
        data class Line(val first:Int,val last:Int,val box:Rect)
        data class Path(val lines:List<Line>,val cost:Double)
        fun wrap(rows:List<Rect>):List<Line>?{
            var states=linkedMapOf(0 to Path(emptyList(),0.0))
            for((rowIndex,row) in rows.withIndex()){
                active();val next=linkedMapOf<Int,Path>()
                for((start,path) in states){
                    if(start==breaks.lastIndex)continue
                    val first=breaks[start]
                    val lf=text.indexOf('\n',first);val cr=text.indexOf('\r',first)
                    val explicit=listOf(lf,cr).filter{it>=0}.minOrNull()
                    val hardEnd=explicit?.let{i->if(text[i]=='\r'&&i+1<text.length&&text[i+1]=='\n')i+2 else i+1}
                    for(end in start+1..breaks.lastIndex){
                        if(end%64==0)active()
                        val last=breaks[end]
                        if(hardEnd!=null&&last>hardEnd)break
                        val value=text.substring(first,last).trim()
                        val measured=paint.measureText(value)
                        if(!measured.isFinite())return null
                        if(measured>row.width()+0.5f)break
                        if(end==breaks.lastIndex&&rowIndex!=rows.lastIndex)continue
                        if(end!=breaks.lastIndex&&rowIndex==rows.lastIndex)continue
                        val slack=(row.width()-measured).coerceAtLeast(0f)/row.width()
                        val cost=path.cost+slack.toDouble()*slack
                        val previous=next[end]
                        if(previous==null||cost<previous.cost)next[end]=Path(path.lines+Line(first,last,Rect(row)),cost)
                    }
                }
                if(next.isEmpty())return null
                states=next
            }
            return states[breaks.lastIndex]?.lines
        }
        for(size in minOf(largest,h) downTo minimum){
            active();paint.textSize=size.toFloat()
            val metrics=paint.fontMetrics
            val lineHeight=kotlin.math.ceil((metrics.bottom-metrics.top+size*0.07f).toDouble()).toInt()
            val padding=maxOf(1,size/12)
            if(lineHeight<=0||lineHeight+padding*2>h)continue
            val maxLines=minOf(breaks.lastIndex,(h-padding*2)/lineHeight)
            if(maxLines<=0)continue
            val centers=listOf(h/2,source.centerY()-bounds.top).distinct()
            for(lines in 1..maxLines)for(center in centers){
                active()
                val top=center-lines*lineHeight/2
                if(top-padding<0||top+lines*lineHeight+padding>h)continue
                val rows=ArrayList<Rect>(lines)
                for(i in 0 until lines){
                    val y=top+i*lineHeight
                    val row=corridor(y,y+lineHeight,padding)?:break
                    rows.add(row)
                }
                if(rows.size!=lines)continue
                val layout=wrap(rows)?:continue
                require(layout.first().first==0&&layout.last().last==text.length&&
                    layout.zipWithNext().all{(a,b)->a.last==b.first})
                val guard=maxOf(1,size)
                val width=Math.addExact(w,Math.multiplyExact(2,guard));val height=Math.addExact(h,Math.multiplyExact(2,guard))
                val live=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory())
                if(width.toLong()*height>live/16L)continue
                val image=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                var retained=false
                try{
                    val canvas=Canvas(image)
                    var failed=false
                    for(line in layout){
                        active()
                        val value=text.substring(line.first,line.last).trim()
                        if(value.isEmpty())continue // explicit whitespace-only source line
                        val native=StaticLayout.Builder.obtain(value,0,value.length,paint,line.box.width())
                            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(true)
                            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build()
                        if(native.lineCount!=1||native.getLineEnd(0)!=value.length||native.height>line.box.height()||
                            native.getLineWidth(0)>line.box.width()+0.5f||native.getEllipsisCount(0)>0){failed=true;break}
                        val saved=canvas.save()
                        canvas.translate((guard+line.box.left).toFloat(),
                            (guard+line.box.top+(line.box.height()-native.height)/2).toFloat())
                        try{native.draw(canvas)}finally{canvas.restoreToCount(saved)}
                    }
                    if(failed)continue
                    val pixels=IntArray(width);var inkPixels=0L;var solid=0L
                    val drawn=BooleanArray(layout.size);val actual=Rect()
                    var outside=false
                    for(y in 0 until height){
                        if(y%32==0)active()
                        image.getPixels(pixels,0,width,0,y,width,1)
                        val localY=y-guard
                        val lineIndex=layout.indexOfFirst{localY>=it.box.top&&localY<it.box.bottom}
                        for(x in pixels.indices){
                            val alpha=pixels[x] ushr 24;if(alpha==0)continue
                            val localX=x-guard
                            if(localX !in 0 until w||localY !in 0 until h||lineIndex<0||
                                !layout[lineIndex].box.contains(localX,localY)||!connected[localY*w+localX]){
                                outside=true;break
                            }
                            val ax=localX+bounds.left;val ay=localY+bounds.top
                            if(inkPixels==0L)actual.set(ax,ay,ax+1,ay+1)else actual.union(ax,ay,ax+1,ay+1)
                            inkPixels++
                            if(alpha>=128){solid++;drawn[lineIndex]=true}
                        }
                        if(outside)break
                    }
                    if(outside||solid==0L||drawn.indices.any{i->!drawn[i]&&
                            text.substring(layout[i].first,layout[i].last).isNotBlank()})continue
                    val proof=JSONObject().put("type","native-shape-glyph-raster/1").put("font_px",size)
                        .put("line_count",layout.size).put("ink_pixels",inkPixels).put("solid_pixels",solid)
                        .put("guard_px",guard).put("clipped",false).put("connected_fill_pixels",count)
                        .put("source_text_extent",text.length).put("complete_line_boundaries",true)
                        .put("line_corridors",org.json.JSONArray(layout.map{line->
                            JSONObject().put("start",line.first).put("end",line.last).put("rect",org.json.JSONArray(listOf(
                                line.box.left+bounds.left,line.box.top+bounds.top,line.box.right+bounds.left,line.box.bottom+bounds.top)))
                        }))
                    val result=Layer(image,Rect(bounds),guard,proof,Rect(actual))
                    retained=true;return result
                }finally{if(!retained)image.recycle()}
            }
        }
        return null
    }
}
