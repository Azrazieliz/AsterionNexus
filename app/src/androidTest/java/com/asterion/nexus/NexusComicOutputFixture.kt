package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Native bitmap fixture, no OCR, inference, owner books or cloud operations. */
object NexusComicOutputFixture {
    fun verify(context:Context) {
        val source=Bitmap.createBitmap(420,220,Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.WHITE)
        val page=checkNotNull(source.copy(Bitmap.Config.ARGB_8888,true))
        val file=File.createTempFile("reopen-proof-", ".png", context.cacheDir)
        try {
            val rect=Rect(30,20,385,175)
            val proof=checkNotNull(NexusComicInk.fit("A long walk home.",Color.BLACK,rect,6,32){false})
            proof.use { it.apply(Canvas(page)) }
            check(!proof.evidence.getBoolean("clipped"))
            check(NexusComicInk.fit("Does not fit",Color.BLACK,Rect(0,0,10,10),4,18){false}==null)
            val report=JSONObject().put("width",420).put("height",220).put("unresolved",JSONArray())
                .put("replaced",JSONArray().put(JSONObject().put("rect",JSONArray(listOf(30,20,385,175)))))
            fun write(){
                file.outputStream().use{check(page.compress(Bitmap.CompressFormat.PNG,100,it))}
            }
            val expected=NexusComicOutputProof.planned(page){false}
            write()
            val receipt=NexusComicOutputProof.verify(source,file,report,expected){false}
            check(receipt.getLong("changed_pixels")>0L&&receipt.getLong("outside_changes")==0L)
            page.setPixel(0,0,Color.RED)
            write()
            val different=NexusComicOutputProof.planned(page){false}
            check(runCatching { NexusComicOutputProof.verify(source,file,report,different){false} }.isFailure)
            page.setPixel(0,0,Color.WHITE)
            page.setPixel(33,24,Color.RED)
            write()
            check(runCatching { NexusComicOutputProof.verify(source,file,report,expected){false} }.isFailure)
        }finally{file.delete();page.recycle();source.recycle()}
    }
}
