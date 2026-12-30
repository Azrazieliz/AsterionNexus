package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.*

/** Native-resolution lettering for confidently enclosed speech regions.
 * Restore ink from the surrounding fill and retain ambiguous areas for review. */
internal object NexusComicEdition {
    fun supports(mime:String)=mime in setOf("application/vnd.comicbook+zip","application/x-cbz","application/zip","application/x-zip-compressed")||NexusRarBook.supported(mime)
    private const val MAX_COMPONENT=240_000
    private data class Line(val id:Int,val text:String,val confidence:Double,val box:Rect)
    private data class Bubble(val box:Rect,val color:Int)
    private fun near(pixel:Int,color:Int,tolerance:Int=15):Boolean=
        Color.alpha(pixel)==255&&abs(Color.red(pixel)-Color.red(color))<=tolerance&&
            abs(Color.green(pixel)-Color.green(color))<=tolerance&&abs(Color.blue(pixel)-Color.blue(color))<=tolerance
    private fun flat(pixel:Int):Boolean{
        val r=Color.red(pixel);val g=Color.green(pixel);val b=Color.blue(pixel)
        return Color.alpha(pixel)==255&&minOf(r,g,b)>=178&&maxOf(r,g,b)-minOf(r,g,b)<=68
    }
    private fun inkOn(pixel: Int, fill: Int): Boolean {
        if (Color.alpha(pixel) != 255) return false
        val opacity = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)).toFloat() /
            (Color.red(fill) + Color.green(fill) + Color.blue(fill))
        return opacity in 0f..0.98f &&
            abs(Color.red(pixel) - opacity * Color.red(fill)) <= 16f &&
            abs(Color.green(pixel) - opacity * Color.green(fill)) <= 16f &&
            abs(Color.blue(pixel) - opacity * Color.blue(fill)) <= 16f
    }
    private fun pad(box:Rect,n:Int,w:Int,h:Int)=Rect(maxOf(0,box.left-n),maxOf(0,box.top-n),minOf(w,box.right+n),minOf(h,box.bottom+n))
    private fun perimeter(box:Rect,pixel:(Int,Int)->Int,color:Int):Boolean{
        if(box.width()<3||box.height()<3)return false
        for(x in box.left until box.right)if(!near(pixel(x,box.top),color)||!near(pixel(x,box.bottom-1),color))return false
        for(y in box.top until box.bottom)if(!near(pixel(box.left,y),color)||!near(pixel(box.right-1,y),color))return false
        return true
    }

    private fun restoredFill(box: Rect, x: Int, y: Int, pixel: (Int, Int) -> Int): Int {
        val across = (x - box.left).toFloat() / (box.width() - 1)
        val down = (y - box.top).toFloat() / (box.height() - 1)
        val left = pixel(box.left, y)
        val right = pixel(box.right - 1, y)
        val top = pixel(x, box.top)
        val bottom = pixel(x, box.bottom - 1)
        fun channel(read: (Int) -> Int) = ((read(left) * (1 - across) + read(right) * across +
            read(top) * (1 - down) + read(bottom) * down) / 2f).roundToInt().coerceIn(0, 255)
        return Color.rgb(channel(Color::red), channel(Color::green), channel(Color::blue))
    }
    private fun bubble(line:Line,w:Int,h:Int,pixel:(Int,Int)->Int,stop:()->Boolean):Bubble?{
        val text=line.box
        val region=pad(text,maxOf(80,minOf(500,maxOf(text.width(),text.height())*2)),w,h)
        val rw=region.width();val rh=region.height()
        if(rw.toLong()*rh>1_500_000L)return null
        val seeds=listOf(text.left-3 to text.centerY(),text.right+2 to text.centerY(),
            text.centerX() to text.top-3,text.centerX() to text.bottom+2)
        for((sx,sy) in seeds){
            if(!region.contains(sx,sy))continue
            val color=pixel(sx,sy)
            if(!flat(color))continue
            val ink=pad(text,2,w,h)
            if(!perimeter(ink,pixel,color))continue
            val seen=BooleanArray(rw*rh);val queue=IntArray(minOf(MAX_COMPONENT,rw*rh))
            var read=0;var count=1;val start=(sy-region.top)*rw+sx-region.left
            queue[0]=start;seen[start]=true
            var l=sx;var t=sy;var r=sx+1;var b=sy+1
            var rejected=false
            while(read<count){
                if(read%4096==0&&stop())throw InterruptedIOException("Comic edition paused")
                val at=queue[read++];val x=at%rw;val y=at/rw
                if(x==0||y==0||x==rw-1||y==rh-1){rejected=true;break}
                val ax=x+region.left;val ay=y+region.top
                l=minOf(l,ax);r=maxOf(r,ax+1);t=minOf(t,ay);b=maxOf(b,ay+1)
                for(direction in 0..3){
                    val next=when(direction){0->at-1;1->at+1;2->at-rw;else->at+rw}
                    if(seen[next])continue
                    seen[next]=true
                    if(near(pixel(next%rw+region.left,next/rw+region.top),color)){
                        if(count==queue.size){rejected=true;break}
                        queue[count++]=next
                    }
                }
                if(rejected)break
            }
            val bounds=Rect(l,t,r,b)
            if(!rejected&&bounds.contains(ink)&&count>=ink.width()*ink.height()/3&&
                bounds.width()>ink.width()+4&&bounds.height()>ink.height()+4)return Bubble(bounds,color)
        }
        return null
    }
    internal fun render(original:Bitmap,result:NexusBookOcr.Result,language:String,translate:(String)->String,stop:()->Boolean):Pair<Bitmap,JSONObject> =
        render(original,result,language,translate,stop){_,_->null}
    internal fun render(original:Bitmap,result:NexusBookOcr.Result,language:String,translate:(String)->String,stop:()->Boolean,
                        order:NexusComicDialogue.Choice?=null,
                        contextual:((String,NexusProseContext.Prior?,String?,Boolean)->String)?=null,
                        corrected:(String,String)->String?):Pair<Bitmap,JSONObject>{
        val w=original.width;val h=original.height
        NexusComicResources.estimate(w,h) // guard bitmap extent even for direct render callers
        // Keep native resolution without a third page-sized allocation.
        // Bubble discovery revisits neighbouring pixels, so retain small
        // source tiles rather than an entire ARGB array on the JVM heap.
        val tileSide=64
        val tiles=object:LinkedHashMap<Long,IntArray>(24,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Long,IntArray>?):Boolean=size>24
        }
        val pixel={x:Int,y:Int->
            val tx=x/tileSide;val ty=y/tileSide
            val key=(ty.toLong() shl 32) or tx.toLong()
            val tile=tiles.getOrPut(key){
                val left=tx*tileSide;val top=ty*tileSide
                val width=minOf(tileSide,w-left);val height=minOf(tileSide,h-top)
                IntArray(tileSide*tileSide).also{original.getPixels(it,0,tileSide,left,top,width,height)}
            }
            tile[(y%tileSide)*tileSide+x%tileSide]
        }
        val out=original.copy(Bitmap.Config.ARGB_8888,true)?:error("Native page allocation failed")
        try{
            val canvas=Canvas(out)
            val unresolved=JSONArray()
            val replaced=JSONArray()
            val mismatch=result.sourceWidth<=0 || result.sourceHeight<=0 ||
                abs(result.sourceWidth.toLong()*h-result.sourceHeight.toLong()*w)>maxOf(w,h,result.sourceWidth,result.sourceHeight)
            if(mismatch){
                unresolved.put(JSONObject().put("reason","OCR geometry does not map to the complete original. No pixels changed."))
                return out to JSONObject().put("width",w).put("height",h).put("replaced",replaced).put("unresolved",unresolved)
                    .put("ocr_model",result.modelId).put("ocr_version",result.modelVersion).put("detected",result.boxesDetected)
                .put("source_language",language)
            }
            val groups=linkedMapOf<Rect,Pair<Bubble,MutableList<Line>>>()
            val localLines=mutableListOf<Line>()
            val recognized=mutableListOf<Line>()
            fun rect(r:Rect)=JSONArray(listOf(r.left,r.top,r.right,r.bottom))
            fun evidence(line:Line)=JSONObject().put("region",line.id).put("rect",rect(line.box))
                .put("source",line.text).put("confidence",line.confidence)
            for((id,region) in result.regions.withIndex()){
                if(stop())throw InterruptedIOException("Comic edition paused")
                // All OCR regions protect their existing lettering, even when no
                // translation is needed. Admission to a rewrite is separate.
                val box=Rect(floor(region.x*w).toInt().coerceIn(0,w-1),floor(region.y*h).toInt().coerceIn(0,h-1),
                    ceil((region.x+region.width)*w).toInt().coerceIn(1,w),ceil((region.y+region.height)*h).toInt().coerceIn(1,h))
                val line=Line(id,region.text,region.confidence,box)
                recognized.add(line)
                if(!NexusTranslationQueue.hasCjk(region.text))continue
                if(box.width()<=2||box.height()<=2||region.confidence<0.85){
                    unresolved.put(evidence(line).put("reason","Uncertain OCR or invalid lettering geometry"));continue
                }
                val detectedLanguage=NexusTranslationQueue.scriptEvidence(region.text)
                if(detectedLanguage.mixed||detectedLanguage.language!=null&&detectedLanguage.language!=language){
                    unresolved.put(evidence(line).put("reason","Conflicting source language; confirm original wording"));continue
                }
                val safe=bubble(line,w,h,pixel,stop)
                if(safe==null){localLines.add(line);continue}
                val existing=groups.getOrPut(safe.box){safe to mutableListOf()}
                existing.second.add(line)
            }
            if(result.boxesDetected>result.regions.size)unresolved.put(JSONObject().put("reason","Unrecognized text regions").put("count",result.boxesDetected-result.regions.size))
            // Recover only local predictable backgrounds for OCR regions
            // that were not admitted to a flat enclosed bubble. Group
            // neighboring aligned columns/lines conservatively, then check
            // the entire expanded region (including inter-line gaps).
            val localGroups=mutableListOf<MutableList<Line>>()
            fun vertical(line:Line)=language in setOf("ja","zh")&&line.box.height()>line.box.width()*1.5
            fun adjacent(a:Line,b:Line):Boolean{
                if(vertical(a)!=vertical(b))return false
                val p=a.box;val q=b.box
                val v=vertical(a)
                val overlap=if(v)minOf(p.bottom,q.bottom)-maxOf(p.top,q.top)
                    else minOf(p.right,q.right)-maxOf(p.left,q.left)
                val extent=if(v)minOf(p.height(),q.height()) else minOf(p.width(),q.width())
                val gap=if(v)maxOf(p.left,q.left)-minOf(p.right,q.right)
                    else maxOf(p.top,q.top)-minOf(p.bottom,q.bottom)
                val minor=if(v)minOf(p.width(),q.width()) else minOf(p.height(),q.height())
                return overlap>=extent*0.65&&gap>=0&&gap<=minOf(40,minor)
            }
            for(line in localLines.sortedWith(compareBy<Line>{it.box.top}.thenBy{if(language=="ja")-it.box.left else it.box.left})){
                val group=localGroups.singleOrNull{g->g.size<16&&g.any{adjacent(it,line)}}
                if(group==null)localGroups.add(mutableListOf(line))else group.add(line)
            }
            // Build the complete page schedule before translating anything.
            // Otherwise the shape of the background would force even the
            // first caption to be translated after the final closed bubble.
            data class Dialogue(val safe:Bubble?,val lines:List<Line>,val block:NexusComicDialogue.Block)
            fun dialogue(safe:Bubble?,lines:List<Line>):Dialogue {
                val bounds=safe?.box?:Rect(lines.first().box).apply{lines.drop(1).forEach{union(it.box)}}
                val stamp=lines.sortedBy{it.id}.joinToString(","){
                    it.id.toString()+":"+NexusComicReviewPolicy.regionKey(it.text,rect(it.box).toString())
                }
                val id=NexusLorePolicy.digest("$language:$w:$h:"+(safe!=null)+":"+rect(bounds)+":"+stamp)
                return Dialogue(safe,lines,NexusComicDialogue.Block(id,bounds.left,bounds.top,bounds.right,bounds.bottom))
            }
            val candidates=groups.values.map{dialogue(it.first,it.second)}+localGroups.map{dialogue(null,it)}
            val byKey=candidates.associateBy{it.block.key}
            fun layout(blocks:List<NexusComicDialogue.Block>)=NexusComicDialogue.plan(blocks,language,stop){x,start,end,from,to->
                NexusComicDialogue.gutter(x,start,end,from,to,pixel)
            }
            val untouched=recognized.filter{!NexusTranslationQueue.hasCjk(it.text)}.map{line->
                val key=NexusLorePolicy.digest("observed-source:"+language+":"+w+":"+h+":"+line.id+":"+
                    NexusComicReviewPolicy.regionKey(line.text,rect(line.box).toString()))
                key to line
            }
            // Include observed nontranslated text in source-panel geometry.
            // These are NOT new dialogue correction addresses. Existing
            // owner permutations continue to address the exact translated
            // source geometry/wording they originally selected.
            val completeLayout=layout(candidates.map{it.block}+untouched.map{(key,line)->
                val b=line.box;NexusComicDialogue.Block(key,b.left,b.top,b.right,b.bottom)
            })
            val sourcePlan=layout(candidates.map{it.block})
            val schedule=(if(completeLayout.confirmed)completeLayout.copy(keys=completeLayout.keys.filter{it in byKey})
                else sourcePlan).withOwner(order)
            val sourceLayout=completeLayout.receipt()
                .put("untouched",JSONArray(untouched.map{(key,line)->JSONObject().put("key",key)
                    .put("rect",rect(line.box)).put("source",line.text)}))
            fun readingLines(d:Dialogue):List<Line>{
                val lines=d.lines
                val verticalOrder=if(d.safe!=null)language in setOf("ja","zh")&&lines.count{it.box.height()>it.box.width()*1.5}*2>=lines.size
                    else lines.all(::vertical)
                return if(verticalOrder)lines.sortedWith(compareByDescending<Line>{it.box.centerX()}.thenBy{it.box.top})
                    else lines.sortedWith(compareBy<Line>{it.box.top}.thenBy{it.box.left})
            }
            fun literal(d:Dialogue)=readingLines(d).joinToString(if(language in setOf("ja","zh"))"" else " "){it.text}
            // Multiple Chinese vertical columns need an independently
            // observed in-bubble reading direction. An owner panel-order
            // choice does not certify the order of its internal lines.
            fun chineseLinesUnresolved(d:Dialogue):Boolean{
                if(language!="zh"||d.lines.size<=1)return false
                if(d.lines.any(::vertical))return true
                val ordered=d.lines.sortedBy{it.box.top}
                return ordered.zipWithNext().any{(a,b)->
                    a.box.bottom>b.box.top||minOf(a.box.right,b.box.right)<=maxOf(a.box.left,b.box.left)
                }
            }
            val ambiguousLines=byKey.filterValues(::chineseLinesUnresolved).keys
            val sources=schedule.keys.associateWith{literal(byKey.getValue(it))}
            val layoutRanks=completeLayout.keys.withIndex().associate{it.value to it.index}
            fun adjacent(a:String,b:String)=schedule.confirmed&&a !in ambiguousLines&&b !in ambiguousLines&&(untouched.isEmpty()||
                completeLayout.confirmed&&layoutRanks.getValue(b)==layoutRanks.getValue(a)+1)
            var preceding:NexusProseContext.Prior?=null
            for((ordinal,dialogueKey) in schedule.keys.withIndex()){
                if(stop())throw InterruptedIOException("Comic edition paused")
                val prior=preceding?.takeIf{adjacent(it.key,dialogueKey)}
                // Failed/abstained regions break the contextual chain; an
                // actual source neighbor can still be a bounded lookahead.
                preceding=null
                val next=schedule.keys.getOrNull(ordinal+1)?.takeIf{adjacent(dialogueKey,it)}?.let(sources::getValue)
                val leading=ordinal==0&&schedule.confirmed&&(untouched.isEmpty()||
                    completeLayout.confirmed&&completeLayout.keys.firstOrNull()==dialogueKey)
                fun infer(source:String)=if(contextual!=null&&schedule.confirmed)contextual.invoke(source,prior,next,leading)else translate(source)
                fun accepted(source:String,english:String){if(schedule.confirmed)
                    preceding=NexusProseContext.Prior(dialogueKey,source,english)}
                val (safe,lines)=byKey.getValue(dialogueKey)
                if(dialogueKey in ambiguousLines){
                    for(line in lines)unresolved.put(evidence(line).put("dialogue_key",dialogueKey)
                        .put("reason","Chinese in-bubble reading line direction is unresolved"))
                    continue
                }
                if(safe!=null){
                    fun reject(reason:String){for(line in lines)unresolved.put(evidence(line).put("dialogue_key",dialogueKey).put("reason",reason))}
                    if(groups.keys.any{it!=safe.box&&Rect.intersects(it,safe.box)}){reject("Overlapping bubble geometry");continue}
                    val region=Rect(lines.first().box)
                    lines.drop(1).forEach{region.union(it.box)}
                    val box=pad(region,2,w,h)
                    if(!safe.box.contains(box)||!perimeter(box,pixel,safe.color)){reject("Unsafe lettering boundary");continue}
                    val masks=lines.map{pad(it.box,1,w,h)}
                    if(recognized.any{other->lines.none{it.id==other.id}&&Rect.intersects(box,other.box)}){
                        reject("Another recognized region overlaps lettering");continue
                    }
                    var unsafe=false
                    for(y in box.top until box.bottom){
                        for(x in box.left until box.right){
                            val p=pixel(x,y)
                            if(!near(p,safe.color)&&(!inkOn(p,restoredFill(box,x,y,pixel))||masks.none{it.contains(x,y)})){unsafe=true;break}
                        }
                        if(unsafe)break
                    }
                    if(unsafe){reject("Artwork or unknown ink overlaps lettering");continue}
                    val ordered=readingLines(byKey.getValue(dialogueKey))
                    val source=sources.getValue(dialogueKey)
                    val geometry=JSONArray(ordered.map{rect(it.box)})
                    val key=NexusComicReviewPolicy.regionKey(source,geometry.toString())
                    fun wordingEvidence()=JSONObject().put("dialogue_key",dialogueKey).put("key",key).put("regions",JSONArray(ordered.map{it.id}))
                        .put("source",source).put("source_rect",rect(box)).put("rect",rect(box))
                        .put("geometry",geometry).put("editable_wording",true)
                    fun rejectWording(reason:String,english:String?=null){
                        unresolved.put(wordingEvidence().put("reason",reason).put("english",english?:JSONObject.NULL))
                    }
                    val text=try{corrected(key,source)?:infer(source)}catch(e:InterruptedException){throw e}catch(e:InterruptedIOException){throw e}catch(e:Exception){rejectWording("Translation or approved lore needs review");continue}
                    if(text.isBlank()||NexusTranslationQueue.hasCjk(text)){rejectWording("Incomplete English text");continue}
                    val center = Rect(safe.box).apply { inset(width() / 5, height() / 6) }
                    val lettering = if (center.width() * center.height() > box.width() * box.height() &&
                        (center.top until center.bottom).all { y ->
                            (center.left until center.right).all { x ->
                                near(pixel(x, y), safe.color) || (box.contains(x, y) && masks.any { it.contains(x, y) })
                            }
                        } && recognized.none{other->lines.none{it.id==other.id}&&Rect.intersects(center,other.box)}) center else box
                    val padding=maxOf(2,minOf(lettering.width(),lettering.height())/16)
                    val largest=maxOf(10,lines.map{minOf(it.box.width(),it.box.height())}.average().roundToInt())
                    val rectangular=NexusComicInk.fit(text,Color.BLACK,lettering,padding,largest,stop)
                    // A closed bubble is usually curved rather than a
                    // rectangle. Recover the actual connected fill and
                    // afford its verified row-specific widths to the
                    // lettering, without increasing the rewrite mask.
                    // Other observed text remains protected even if it
                    // shares the bubble's white or tinted background.
                    val protectedAreas=recognized.filter{other->lines.none{it.id==other.id}&&Rect.intersects(safe.box,other.box)}
                        .map{pad(it.box,1,w,h)}
                    val minimum=(rectangular?.evidence?.optInt("font_px")?:9)+1
                    val candidateShape=try{
                        if(minimum>largest)null else NexusComicInk.fitShape(text,Color.BLACK,safe.box,box,largest,minimum,stop){x,y->
                            protectedAreas.none{it.contains(x,y)}&&
                                (near(pixel(x,y),safe.color)||box.contains(x,y)&&masks.any{it.contains(x,y)})
                        }
                    }catch(e:Throwable){rectangular?.close();throw e}
                    // The output OCR/proof associates each replacement
                    // by its unique rectangle. Do not claim a glyph layout
                    // whose readback rectangle surrounds another recognized
                    // region even if the actual painted pixels skirt it.
                    val shaped=candidateShape?.let{candidate->
                        val envelope=Rect(box).apply{union(candidate.paintedBounds)}
                        if(protectedAreas.any{Rect.intersects(it,envelope)}){candidate.close();null}else candidate
                    }
                    val layer=shaped?:rectangular
                    if(shaped!=null)rectangular?.close()
                    if(layer==null){rejectWording("No verified complete lettering fit",text);continue}
                    val changed=Rect(box).apply{union(layer.paintedBounds)}
                    layer.use {
                        for (y in box.top + 1 until box.bottom - 1) {
                            for (x in box.left + 1 until box.right - 1) {
                                if (masks.none { it.contains(x, y) }) continue
                                val fill = restoredFill(box, x, y, pixel)
                                if (inkOn(pixel(x, y), fill)) out.setPixel(x, y, fill)
                            }
                        }
                        layer.apply(canvas)
                    }
                    replaced.put(wordingEvidence().put("english",text).put("rect",rect(changed))
                        .put("lettering",layer.evidence).put("restoration",JSONObject().put("method","enclosed-fill-ink-mask/1")))
                    accepted(source,text)
                    continue
                }
                val ordered=readingLines(byKey.getValue(dialogueKey))
                val source=sources.getValue(dialogueKey)
                val geometry=JSONArray(ordered.map{rect(it.box)})
                val key=NexusComicReviewPolicy.regionKey(source,geometry.toString())
                val region=Rect(ordered.first().box)
                ordered.drop(1).forEach{region.union(it.box)}
                val margin=maxOf(5,minOf(16,minOf(region.width(),region.height())/5))
                val patch=pad(region,margin,w,h)
                fun row()=JSONObject().put("dialogue_key",dialogueKey).put("key",key).put("regions",JSONArray(ordered.map{it.id}))
                    .put("source",source).put("source_rect",rect(region)).put("rect",rect(region))
                    .put("geometry",geometry).put("editable_wording",true)
                fun reject(reason:String,english:String?=null){
                    unresolved.put(row().put("reason",reason).put("english",english?:JSONObject.NULL))
                }
                if(patch.width().toLong()*patch.height()>NexusComicLetteringMask.MAX_PIXELS||
                    groups.keys.any{Rect.intersects(it,patch)}||
                    recognized.any{other->ordered.none{it.id==other.id}&&Rect.intersects(patch,other.box)}){
                    reject("Adjacent artwork or lettering evidence overlaps the local reconstruction");continue
                }
                val pw=patch.width();val ph=patch.height()
                val pixels=IntArray(pw*ph)
                original.getPixels(pixels,0,pw,patch.left,patch.top,pw,ph)
                val boxes=ordered.map{line->NexusComicLetteringMask.Box(line.box.left-patch.left,line.box.top-patch.top,
                    line.box.right-patch.left,line.box.bottom-patch.top)}
                val mask=NexusComicLetteringMask.plan(pixels,pw,ph,boxes,stop)
                if(mask==null){reject("Local artwork is not independently predictable; original lettering retained");continue}
                val text=try{corrected(key,source)?:infer(source)}
                    catch(e:InterruptedException){throw e}
                    catch(e:InterruptedIOException){throw e}
                    catch(e:Exception){reject("Translation or approved lore needs review");continue}
                if(text.isBlank()||NexusTranslationQueue.hasCjk(text)){reject("Incomplete English text",text);continue}
                // Keep the text inside the proven background extent. A
                // contrast failure cannot be repaired by an opaque box.
                val lettering=Rect(region)
                val padding=maxOf(1,minOf(lettering.width(),lettering.height())/20)
                val aw=lettering.width()-2*padding;val ah=lettering.height()-2*padding
                if(aw<=0||ah<=0){reject("Insufficient lettering area",text);continue}
                val ink=if(mask.lightInk)Color.WHITE else Color.BLACK
                fun luminance(p:Int):Double{
                    fun linear(v:Int):Double{val s=v/255.0;return if(s<=0.04045)s/12.92 else ((s+0.055)/1.055).pow(2.4)}
                    return 0.2126*linear(Color.red(p))+0.7152*linear(Color.green(p))+0.0722*linear(Color.blue(p))
                }
                val inkLum=luminance(ink)
                val contrast=(lettering.top until lettering.bottom).all{y->(lettering.left until lettering.right).all{x->
                    val background=luminance(mask.background[(y-patch.top)*pw+x-patch.left])
                    (maxOf(background,inkLum)+0.05)/(minOf(background,inkLum)+0.05)>=4.5
                }}
                if(!contrast){reject("English lettering has insufficient local contrast",text);continue}
                val largest=maxOf(10,ordered.map{minOf(it.box.width(),it.box.height())}.average().roundToInt())
                val layer=NexusComicInk.fit(text,ink,lettering,padding,largest,stop)
                if(layer==null){reject("No verified complete fit inside the restored area",text);continue}
                layer.use {
                    // Do not erase original ink before an actual complete,
                    // unclipped native glyph raster is available.
                    for(i in pixels.indices){
                        if(i%4096==0&&stop())throw InterruptedIOException("Comic edition paused")
                        if(mask.mask[i])out.setPixel(patch.left+i%pw,patch.top+i/pw,mask.background[i])
                    }
                    layer.apply(canvas)
                }
                val changed=pad(region,1,w,h)
                replaced.put(row().put("english",text).put("rect",rect(changed))
                    .put("lettering",layer.evidence)
                    .put("restoration",JSONObject().put("method",mask.method)
                        .put("period_x",if(mask.periodX>0)mask.periodX else JSONObject.NULL)
                        .put("period_y",if(mask.periodY>0)mask.periodY else JSONObject.NULL)
                        .put("direction",mask.direction?:JSONObject.NULL)
                        .put("changed_ink_pixels",mask.pixels).put("held_out_pixels",mask.heldOut)
                        .put("held_out_mean_channel_error",mask.heldOutMean).put("held_out_max_channel_error",mask.heldOutMaximum)
                        .put("ink",if(mask.lightInk)"light" else "dark")
                        .put("status","visual_review_required")))
                accepted(source,text)
            }
            return out to JSONObject().put("width",w).put("height",h).put("replaced",replaced).put("unresolved",unresolved)
                .put("ocr_model",result.modelId).put("ocr_version",result.modelVersion).put("detected",result.boxesDetected)
                .put("source_language",language).put("dialogue_order",schedule.receipt()).put("source_layout",sourceLayout)
        }catch(e:Throwable){out.recycle();throw e}
    }
    private fun atomic(file:File,bytes:ByteArray){
        val f=AtomicFile(file);val stream=f.startWrite()
        try{stream.write(bytes);f.finishWrite(stream)}catch(e:Exception){f.failWrite(stream);throw e}
    }
    /** Compress directly to disk, enforcing the actual byte budget as the
     * encoder writes. No page-sized compressed byte arrays are retained. */
    internal fun png(bitmap:Bitmap,file:File,maxBytes:Long,stop:()->Boolean){
        require(maxBytes>0){"Comic output storage budget exceeded"}
        val target=AtomicFile(file)
        val raw=target.startWrite()
        try{
            var written=0L
            val bounded=object:OutputStream(){
                private fun room(n:Int){
                    if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Comic edition paused")
                    if(n.toLong()>maxBytes-written)throw IOException("Comic page exceeds storage budget")
                    written+=n
                }
                override fun write(b:Int){room(1);raw.write(b)}
                override fun write(b:ByteArray,off:Int,len:Int){room(len);raw.write(b,off,len)}
                override fun flush(){raw.flush()}
            }
            check(bitmap.compress(Bitmap.CompressFormat.PNG,100,bounded)&&written>0){"PNG compression failed"}
            bounded.flush()
            target.finishWrite(raw)
        }catch(e:Throwable){target.failWrite(raw);throw e}
    }
    fun step(context:Context,item:NexusRegistry.Item,work:File,next:Int,language:String,revision:String,
             stop:()->Boolean,translate:(String)->String,checkpoint:(Int,Int)->Unit):File?=
        step(context,item,work,next,language,revision,stop,translate,checkpoint){_,_,_->null}
    fun step(context:Context,item:NexusRegistry.Item,work:File,next:Int,language:String,revision:String,
             stop:()->Boolean,translate:(String)->String,checkpoint:(Int,Int)->Unit,
             order:NexusComicDialogue.Choice?=null,
             contextual:((String,NexusProseContext.Prior?,String?,Boolean)->String)?=null,
             corrected:(Int,String,String)->String?):File?{
        require(supports(item.mime))
        NexusRasterEdition.open(context,item,true).use{pages->
            val count=pages.count
            require(next in 0..count)
            NexusComicResources.directory(context,count)
            fun retained(i:Int)=NexusTranslationCheckpoint.retainedPage(File(work,"comic-"+i+".json"),8*1024*1024,stop,{proof->
                proof.getString("source")==item.sha256&&proof.getString("revision")==revision&&proof.getInt("page")==i&&
                    proof.getInt("width")>0&&proof.getInt("height")>0&&proof.getJSONArray("replaced").length()<=10000&&
                    proof.getJSONArray("unresolved").length()<=10000&&
                    proof.getJSONObject("pixel_readback").getString("type")=="native-png-argb-stripes/1"&&
                    proof.getJSONObject("pixel_readback").getInt("outside_changes")==0
            },mapOf("sha256" to File(work,"comic-"+i+".png")))
            if(next<count){
                if(stop())throw InterruptedException()
                if(retained(next)!=null)checkpoint(next+1,count)
                else{
                val original=pages.page(next)
                try{
                    val input=File.createTempFile("comic-ocr-",".png",context.cacheDir)
                    val ocr=try{
                        png(original,input,minOf(NexusComicResources.PAGE_BYTES,NexusPhoneBudget.spendable(context.cacheDir)),stop)
                        if(stop())throw InterruptedException()
                        NexusBookOcr.stagedPage(context,input,language)
                    }finally{AtomicFile(input).delete()}
                    require(ocr.sourceWidth>0&&ocr.sourceHeight>0){"OCR geometry unavailable"}
                    val (rendered,receipt)=render(original,ocr,language,translate,stop,order,contextual){key,source->corrected(next,key,source)}
                    val page=File(work,"comic-"+next+".png")
                    val expected=try{
                        png(rendered,page,minOf(NexusComicResources.PAGE_BYTES,NexusPhoneBudget.spendable(work)),stop)
                        NexusComicOutputProof.planned(rendered,stop)
                    }finally{rendered.recycle()}
                    receipt.put("pixel_readback",NexusComicOutputProof.verify(original,page,receipt,expected,stop))
                        .put("source",item.sha256).put("revision",revision).put("page",next)
                        .put("sha256",page.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)})
                    // A page may be partially lettered. Every scheduled
                    // group must survive as either evidence or abstention.
                    NexusComicReviewPolicy.entries(receipt)
                    val receiptBytes=receipt.toString().toByteArray(Charsets.UTF_8)
                    require(receiptBytes.size<=8*1024*1024&&receiptBytes.size<=NexusPhoneBudget.spendable(work)){
                        "Page review evidence exceeds available receipt storage"
                    }
                    atomic(File(work,"comic-"+next+".json"),receiptBytes)
                    checkpoint(next+1,count)
                }finally{original.recycle()}
                }
                if(next+1<count)return null
            }
            NexusComicResources.directory(context,count)
            // An unchanged page is still a reviewable draft, not a
            // translated page. Preserve its evidence without accumulating
            // the complete volume of receipts in memory.
            val summary=File(work,"comic-summary.json")
            val total=try{NexusComicArchiveReport.write(summary,item.sha256,revision,count,stop,::retained)}
            catch(e:NexusTranslationCheckpoint.Invalid){checkpoint(e.index,count);return null}
            // The private archive becomes the independently registered
            // original by atomic transfer, not by allocating a second copy.
            val estimate=Math.addExact(total,summary.length()+(count*2L+1)*512L+4096L)
            require(estimate<=NexusPhoneBudget.spendable(work)){"Insufficient storage for the lettering archive"}
            val output=File(work,"edition.cbz")
            NexusDraftHandoff.archive(output,stop).use{zip->
                fun copy(file:File,name:String){
                    // PNG is already compressed. Stored entries permit an
                    // exact peak bound without another compressed buffer.
                    val crc=java.util.zip.CRC32()
                    val bytes=ByteArray(65536)
                    val length=file.length()
                    fun pass(write:Boolean)=file.inputStream().use { input->
                        var copied=0L
                        while(true){
                            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
                            val n=input.read(bytes)
                            if(n<0)break
                            check(n>0&&n<=length-copied)
                            if(write)zip.write(bytes,0,n)else crc.update(bytes,0,n)
                            copied+=n
                        }
                        check(copied==length)
                    }
                    pass(false)
                    val member=NexusDraftHandoff.entry(name).apply{method=ZipEntry.STORED;size=length;compressedSize=length}
                    member.crc=crc.value
                    zip.putNextEntry(member);pass(true);zip.closeEntry()
                }
                for(i in 0 until count){
                    val index=String.format(java.util.Locale.ROOT,"%05d",i+1)
                    copy(File(work,"comic-"+i+".png"),index+".png")
                    copy(File(work,"comic-"+i+".json"),"nexus-review/pages/"+index+".json")
                }
                copy(summary,"nexus-review.json")
            }
            val plan=NexusZipExtraction.open(output){stop()}.use{it.plan}
            require(plan.files.size==count*2+1){"Comic archive incomplete"}
            ZipFile(output).use{zip->
                val index=zip.getEntry("nexus-review.json")?:error("Comic review summary missing")
                require(index.size==summary.length()&&zip.getInputStream(index).use{
                    NexusTranslationCheckpoint.sha(it,stop)
                }==summary.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}){"Comic review summary mismatch"}
                val checked=NexusComicArchiveReport.read(zip,stop){row->
                    val i=row.number
                    if(stop())throw InterruptedException()
                    val entry=zip.getEntry(String.format(java.util.Locale.ROOT,"%05d.png",i+1))?:error("Comic page missing")
                    val receiptEntry=zip.getEntry("nexus-review/pages/"+String.format(java.util.Locale.ROOT,"%05d.json",i+1))?:error("Comic review evidence missing")
                    val receiptFile=File(work,"comic-"+i+".json")
                    require(receiptEntry.size==receiptFile.length()&&zip.getInputStream(receiptEntry).use{
                        NexusTranslationCheckpoint.sha(it,stop)
                    }==row.receipt){"Comic review evidence readback mismatch"}
                    val page=File(work,"comic-"+i+".png")
                    require(entry.size==page.length()&&zip.getInputStream(entry).use{
                        NexusTranslationCheckpoint.sha(it,stop)
                    }==row.image){"Comic page readback mismatch"}
                }
                require(checked!=null&&checked.count==count&&checked.revision==revision&&checked.source==item.sha256)
            }
            return output
        }
    }
}
