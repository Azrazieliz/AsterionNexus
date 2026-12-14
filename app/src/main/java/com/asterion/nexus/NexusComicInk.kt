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
                val evidence:JSONObject):Closeable {
        fun apply(canvas:Canvas){
            // Explicit source/destination rectangles avoid density rescaling.
            val source=Rect(guard,guard,image.width-guard,image.height-guard)
            canvas.drawBitmap(image,source,bounds,null)
        }
        override fun close(){image.recycle()}
    }

    private fun drawable(text:String,paint:TextPaint):Boolean {
        if(text.isBlank() || text.length>8192 || !Charsets.UTF_8.newEncoder().canEncode(text))return false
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
        for(size in largest downTo 10){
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
}
