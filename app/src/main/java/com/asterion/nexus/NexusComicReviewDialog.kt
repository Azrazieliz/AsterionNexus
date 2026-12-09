package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import kotlin.math.*

/** Review the actual original and independent translated page in reader
 * context. Retained region decisions are immutable-artifact-bound. */
internal object NexusComicReviewDialog{
    @JvmStatic fun available(context:Context,sha:String):Boolean=runCatching{
        val registry=NexusRegistry(context)
        val item=registry.find(sha)?:return false
        NexusComicEdition.supports(item.mime)&&registry.hasTranslationSource(sha)
    }.getOrDefault(false)
    private data class Page(val source:String,val draft:String,val revision:String,val index:Int,
        val width:Int,val height:Int,val entries:List<NexusComicReviewPolicy.Entry>,val original:Bitmap,val translated:Bitmap,
        val decisions:Map<String,String>)
    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun read(zip:ZipFile,name:String,limit:Int,stop:AtomicBoolean):ByteArray{
        val entry=zip.getEntry(name)?:throw IOException("Review evidence unavailable")
        require(entry.size in 1..limit.toLong())
        return zip.getInputStream(entry).use{input->
            val result=ByteArrayOutputStream();val buffer=ByteArray(65536)
            while(true){
                if(stop.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Review closed")
                val n=input.read(buffer);if(n<0)break;if(n==0||n>limit-result.size())throw IOException("Review evidence extent changed")
                result.write(buffer,0,n)
            }
            require(result.size().toLong()==entry.size)
            result.toByteArray()
        }
    }
    private fun load(context:Context,draft:String,page:Int,stop:AtomicBoolean):Page{
        val registry=NexusRegistry(context)
        val item=registry.find(draft)?:error("Draft unavailable")
        val evidence=NexusCloudRetention.processingFile(context,item){stop.get()}.use{input->
            ZipFile(input.file).use{zip->
                val report=JSONObject(String(read(zip,"nexus-review.json",32*1024*1024,stop),Charsets.UTF_8))
                val source=report.getString("source");val revision=report.getString("revision")
                require(registry.translationSourceMatches(draft,source,revision)){"Review provenance does not match the retained edition"}
                val pages=report.getJSONArray("pages")
                require(page in 0 until pages.length())
                val row=pages.getJSONObject(page)
                val proof=if(report.optInt("receipt_format")==2){
                    val bytes=read(zip,"nexus-review/pages/"+String.format(Locale.ROOT,"%05d.json",page+1),8*1024*1024,stop)
                    require(digest(bytes)==row.getString("receipt_sha256")){"Review receipt changed"}
                    JSONObject(String(bytes,Charsets.UTF_8))
                }else row
                require(proof.getString("source")==source&&proof.getString("revision")==revision&&proof.getInt("page")==page)
                Triple(source,revision,proof)
            }
        }
        val (source,revision,proof)=evidence
        val original=registry.find(source)?:error("Original unavailable")
        NexusCloudRetention.requireProcessingSource(context,original)
        if(stop.get())throw InterruptedIOException("Review closed")
        val a=NexusRasterEdition.open(context,original).use{pages->require(page in 0 until pages.count);pages.page(page)}
        try{
            if(stop.get())throw InterruptedIOException("Review closed")
            val b=NexusRasterEdition.open(context,item).use{pages->require(page in 0 until pages.count);pages.page(page)}
            try{
                return Page(source,draft,revision,page,proof.getInt("width"),proof.getInt("height"),
                    NexusComicReviewPolicy.entries(proof),a,b,NexusTranslationQueue(context).comicDecisions(draft,page))
            }catch(e:Throwable){b.recycle();throw e}
        }catch(e:Throwable){a.recycle();throw e}
    }
    private fun crop(image:Bitmap,region:NexusComicReviewPolicy.Bounds?,w:Int,h:Int):Bitmap{
        if(region==null)return image
        val sx=image.width.toDouble()/w;val sy=image.height.toDouble()/h
        val padding=maxOf(8,minOf(region.right-region.left,region.bottom-region.top)/4)
        val left=floor((region.left-padding)*sx).toInt().coerceIn(0,image.width-1)
        val top=floor((region.top-padding)*sy).toInt().coerceIn(0,image.height-1)
        val right=ceil((region.right+padding)*sx).toInt().coerceIn(left+1,image.width)
        val bottom=ceil((region.bottom+padding)*sy).toInt().coerceIn(top+1,image.height)
        return Bitmap.createBitmap(image,left,top,right-left,bottom-top)
    }
    @JvmStatic fun show(activity:Activity,draft:String,page:Int){
        val stop=AtomicBoolean(false);val work=Executors.newSingleThreadExecutor()
        val app=activity.applicationContext
        val queue=NexusTranslationQueue(app)
        val panel=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(activity,16),dp(activity,8),dp(activity,16),dp(activity,16))}
        val scroll=ScrollView(activity).apply{addView(panel)}
        val dialog=AlertDialog.Builder(activity).setTitle("Page "+(page+1)+" lettering")
            .setView(scroll).setNegativeButton("Close",null).create()
        var data:Page?=null;var selected=0
        val images=mutableListOf<Bitmap>()
        fun label(value:String,heading:Boolean=false):TextView=TextView(activity).apply{
            text=value;setTextColor(0xffe7e9ed.toInt());textSize=if(heading)16f else 14f
            if(heading)setTypeface(typeface,Typeface.BOLD);setPadding(0,dp(activity,6),0,dp(activity,6))
            setTextIsSelectable(!heading)
        }
        panel.setBackgroundColor(0xff17191f.toInt())
        fun clear(){
            panel.removeAllViews()
            // Display-list/render-thread references can outlive removal
            // from the view tree. Release our references rather than recycle
            // bitmaps that have already been submitted for rendering.
            images.clear()
        }
        fun action(title:String,run:()->Unit){panel.addView(Button(activity).apply{text=title;isAllCaps=false;setOnClickListener{run()}})}
        fun picture(title:String,bitmap:Bitmap){
            panel.addView(label(title,true));images.add(bitmap)
            val view=NexusReaderImageView(activity){}
            val height=dp(activity,260)
            panel.addView(view,LinearLayout.LayoutParams(-1,height));view.showPage(bitmap,page)
        }
        val localDecisions=linkedMapOf<String,String>()
        fun render(){
            val p=data?:return
            clear()
            if(p.entries.isEmpty()){
                panel.addView(label("No retained text regions on this page."))
                picture("Original",p.original);picture("Draft",p.translated);return
            }
            selected=selected.coerceIn(0,p.entries.lastIndex)
            val e=p.entries[selected]
            panel.addView(label("Region "+(selected+1)+" / "+p.entries.size,true))
            panel.addView(label(e.reason))
            panel.addView(label("Decision: "+(localDecisions[e.key]?:p.decisions[e.key]?:"Not reviewed")))
            if(e.bounds==null)panel.addView(label("Exact region geometry unavailable; showing the full page."))
            picture("Original",crop(p.original,e.bounds,p.width,p.height))
            picture("Translated draft",crop(p.translated,e.bounds,p.width,p.height))
            if(e.source.isNotBlank())panel.addView(label(e.source))
            val wording=EditText(activity).apply{
                setText(e.english);hint="Correct English wording";setTextColor(0xffe7e9ed.toInt())
                isEnabled=e.editable;minLines=2
            }
            if(e.editable||e.english.isNotBlank())panel.addView(wording)
            fun save(decision:String){
                if(stop.get())return
                val value=if(decision=="correct")wording.text.toString().trim() else e.english
                panel.isEnabled=false
                for(i in 0 until panel.childCount)panel.getChildAt(i).isEnabled=false
                work.submit{
                    val error=runCatching{queue.recordComicReview(p.source,p.draft,p.revision,p.index,e,decision,value)}.exceptionOrNull()
                    activity.runOnUiThread{
                        if(stop.get()||activity.isDestroyed)return@runOnUiThread
                        panel.isEnabled=true
                        if(error!=null){Toast.makeText(activity,error.message?:"Review could not be saved",Toast.LENGTH_LONG).show();render()}
                        else{
                            localDecisions[e.key]=decision
                            if(decision=="correct"){
                                Toast.makeText(activity,"Correction saved; a new independent draft is queued",Toast.LENGTH_LONG).show()
                                dialog.dismiss()
                            }else render()
                        }
                    }
                }
            }
            action("Reviewed"){save("reviewed")}
            action("Needs revision"){save("needs_revision")}
            action("Abstain"){save("abstain")}
            if(e.editable)action("Save wording and regenerate draft"){save("correct")}
            else panel.addView(label("Artwork or OCR uncertainty remains unresolved; wording does not authorize reconstruction."))
            if(selected>0)action("Previous region"){selected--;render();scroll.scrollTo(0,0)}
            if(selected<p.entries.lastIndex)action("Next region"){selected++;render();scroll.scrollTo(0,0)}
        }
        panel.addView(ProgressBar(activity))
        dialog.setOnDismissListener{
            stop.set(true);work.shutdownNow();clear();data=null
        }
        dialog.show()
        work.submit{
            val result=runCatching{load(app,draft,page,stop)}
            activity.runOnUiThread{
                if(stop.get()||activity.isDestroyed){result.getOrNull()?.let{it.original.recycle();it.translated.recycle()};return@runOnUiThread}
                result.onSuccess{data=it;render()}.onFailure{clear();panel.addView(label(it.message?:"Review evidence unavailable"))}
            }
        }
    }
    private fun dp(context:Context,n:Int)=(n*context.resources.displayMetrics.density+0.5f).toInt()
}
