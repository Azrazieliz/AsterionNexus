package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.asterion.nexus.*

internal object NexusTranslationSimulation {
    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        NexusTranslationLocationFixture.checkAliases(context)
        NexusEpubRangeProofFixture.verify()
        NexusEpubRangeProofFixture.verifiedRange(context)
        NexusWordFlowFixture.verify(context)
        NexusComicDialogueFixture.checkHistory()
        NexusComicAcceptanceFixture.checkCoverage()
        val lore=NexusLoreStore(context)
        val a="a".repeat(64);val b="b".repeat(64);val c="c".repeat(64)
        val series="CI Lore Fixture "+System.nanoTime()
        lore.save(a,series,"遠坂凛 => Rin Tohsaka")
        lore.save(b,series,"")
        val first=lore.snapshot(a);val second=lore.snapshot(b)
        check(first.scope==second.scope&&first.policy==second.policy)
        check(lore.snapshot(c).scope!=first.scope)
        check(lore.translate(second,"fixture","遠坂凛"){error("Approved name must be used")}=="Rin Tohsaka")
        val source="遠坂凛が来た。"
        check(lore.translate(first,"fixture",source){"Rin Tohsaka arrived."}=="Rin Tohsaka arrived.")
        check(lore.translate(second,"fixture",source){error("Series memory was not reused")}=="Rin Tohsaka arrived.")
        check(runCatching{lore.translate(second,"fixture","遠坂凛が笑った。"){"She smiled."}}.isFailure)
        lore.save(b,series,"遠坂凛 => Tohsaka Rin")
        check(lore.snapshot(a).policy!=first.policy)
        status("SERIES_LORE_OK")
        NexusTranslationPageRecoveryFixture.checkRecovery(context)
        status("TRANSLATION_PAGE_RECOVERY_OK")
        // Synthetic OCR coordinates exercise actual native pixel rewriting,
        // not an OCR model or production language-quality claim.
        val w=400;val h=320
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(38,42,48))
        val canvas=Canvas(bitmap)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.WHITE}
        canvas.drawOval(RectF(55f,55f,345f,265f),paint)
        paint.color=Color.BLACK
        for(x in 132..257 step 18)canvas.drawRect(x.toFloat(),140f,(x+9).toFloat(),156f,paint)
        val line=NexusBookOcr.Region("こんにちは",125.0/w,132.0/h,152.0/w,40.0/h,0.99)
        val uncertain=NexusBookOcr.Region("背景",10.0/w,10.0/h,30.0/w,20.0/h,0.99)
        val ocr=NexusBookOcr.Result("こんにちは\n背景","fixture","1",2,2,listOf(line,uncertain),w,h)
        try{
            val (output,report)=NexusComicEdition.render(bitmap,ocr,"ja",{"Hello."},{false})
            try{
                check(output.width==w&&output.height==h)
                check(report.getJSONArray("replaced").length()==1){"Expected one safely reconstructed speech bubble: "+report}
                check(report.getJSONArray("unresolved").length()==0)
                val preserved=report.getJSONObject("source_layout").getJSONArray("untouched")
                check(preserved.length()==1&&preserved.getJSONObject(0).getString("source")=="背景"&&
                    preserved.getJSONObject(0).getBoolean("outside_dialogue"))
                val rect=report.getJSONArray("replaced").getJSONObject(0).getJSONArray("rect")
                var changed=0
                for(y in 0 until h)for(x in 0 until w){
                    if(bitmap.getPixel(x,y)==output.getPixel(x,y))continue
                    check(x>=rect.getInt(0)&&x<rect.getInt(2)&&y>=rect.getInt(1)&&y<rect.getInt(3)){"Artwork outside lettering changed"}
                    changed++
                }
                check(changed>100)
                status("COMIC_LETTERING_OK; native dimensions; confined pixel changes; non-dialogue region retained")
                // An overlapping recognized English label is protected even
                // though its wording needs no translation.
                val label=NexusBookOcr.Region("KEEP",150.0/w,140.0/h,40.0/w,16.0/h,0.99)
                val mixed=NexusBookOcr.Result("こんにちは\nKEEP","fixture","2",2,2,listOf(line,label),w,h)
                val (guarded,guardReport)=NexusComicEdition.render(bitmap,mixed,"ja",{"Hello."},{false})
                try{
                    check(guardReport.getJSONArray("replaced").length()==0){"Overlapping English lettering must be retained"}
                    for(y in 0 until h)for(x in 0 until w)check(bitmap.getPixel(x,y)==guarded.getPixel(x,y))
                }finally{guarded.recycle()}
                status("COMIC_EXISTING_LETTERING_PROTECTED")
            }finally{output.recycle()}
        }finally{bitmap.recycle()}
    }
}
