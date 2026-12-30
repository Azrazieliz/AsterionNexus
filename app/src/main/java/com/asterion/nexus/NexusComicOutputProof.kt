package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Compare the actual encoded page against its source and the planned
 * pixels. The writer releases its mutable bitmap before this reopen, so
 * this check never needs a third native-resolution page. */
internal object NexusComicOutputProof {
    private data class Area(val index:Int,val l:Int,val t:Int,val r:Int,val b:Int)
    private fun areas(data:JSONArray,w:Int,h:Int,required:Boolean):List<Area> = buildList{
        for(i in 0 until data.length()){
            val rect=data.getJSONObject(i).optJSONArray("rect")
            if(!required&&rect==null)continue
            check(rect!=null && rect.length()==4)
            val area=Area(i,rect.getInt(0),rect.getInt(1),rect.getInt(2),rect.getInt(3))
            check(area.l>=0&&area.t>=0&&area.r<=w&&area.b<=h&&area.l<area.r&&area.t<area.b)
            add(area)
        }
    }.sortedBy{it.t}

    private fun walk(bitmap:Bitmap,stop:()->Boolean,visit:(Int,Int,IntArray,Int)->Unit):String{
        val digest=MessageDigest.getInstance("SHA-256")
        val pixels=IntArray(minOf(4096,bitmap.width))
        val bytes=ByteBuffer.allocate(pixels.size*4)
        val ints=bytes.asIntBuffer()
        var left=0
        while(left<bitmap.width){
            val n=minOf(pixels.size,bitmap.width-left)
            for(y in 0 until bitmap.height){
                if(y%64==0&&(stop()||Thread.currentThread().isInterrupted))throw InterruptedIOException("Page comparison paused")
                bitmap.getPixels(pixels,0,n,left,y,n,1)
                ints.position(0)
                ints.put(pixels,0,n)
                digest.update(bytes.array(),0,n*4)
                visit(left,y,pixels,n)
            }
            left+=n
        }
        return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    fun planned(bitmap:Bitmap,stop:()->Boolean)=walk(bitmap,stop){_,_,_,_->}

    fun verify(original:Bitmap,png:File,report:JSONObject,expected:String,stop:()->Boolean):JSONObject{
        val w=original.width;val h=original.height
        check(report.getInt("width")==w&&report.getInt("height")==h)
        val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(png.path,opts)
        check(opts.outWidth==w&&opts.outHeight==h&&opts.outMimeType=="image/png"){"Lettered page dimensions changed."}
        val changed=report.getJSONArray("replaced")
        val boxes=areas(changed,w,h,true)
        val protected=JSONArray()
        val unresolvedRows=report.getJSONArray("unresolved")
        for(i in 0 until unresolvedRows.length())protected.put(unresolvedRows.getJSONObject(i))
        val unchanged=report.optJSONObject("source_layout")?.optJSONArray("untouched")
        if(unchanged!=null)for(i in 0 until unchanged.length())protected.put(unchanged.getJSONObject(i))
        val unknown=areas(protected,w,h,false)
        val counts=LongArray(boxes.size)
        val source=IntArray(minOf(4096,w))
        val active=mutableListOf<Area>()
        val protectedAreas=mutableListOf<Area>()
        var start=0;var unresolved=0
        val page=checkNotNull(BitmapFactory.decodeFile(png.path,BitmapFactory.Options().apply{
            inScaled=false;inPreferredConfig=Bitmap.Config.ARGB_8888
        })){"Cannot reopen the lettered PNG."}
        try {
            check(page.width==w&&page.height==h)
            val actual=walk(page,stop){left,y,pixels,n->
                if(y==0){start=0;unresolved=0;active.clear();protectedAreas.clear()}
                active.removeAll{it.b<=y}
                protectedAreas.removeAll{it.b<=y}
                while(start<boxes.size&&boxes[start].t<=y)active.add(boxes[start++])
                while(unresolved<unknown.size&&unknown[unresolved].t<=y)protectedAreas.add(unknown[unresolved++])
                original.getPixels(source,0,n,left,y,n,1)
                for(i in 0 until n)if(source[i]!=pixels[i]){
                    val x=left+i
                    val target=active.singleOrNull{x>=it.l&&x<it.r}
                    check(target!=null&&protectedAreas.none{x>=it.l&&x<it.r}){
                        "The encoded page changed outside a unique lettering area. Original retained."
                    }
                    counts[target.index]++
                }
            }
            check(actual==expected){"Reopened lettering pixels differ from the planned page."}
            counts.forEachIndexed{i,count->
                check(count>0){"No pixel changes were found for a reported lettering replacement."}
                changed.getJSONObject(i).put("changed_pixels",count)
            }
            return JSONObject().put("type","native-png-argb-stripes/1").put("pixels_sha256",actual)
                .put("changed_pixels",counts.sum()).put("unchanged_pixels",w.toLong()*h-counts.sum())
                .put("outside_changes",0).put("visual_review_required",true)
        }finally{page.recycle()}
    }
}
