package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import java.io.File
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.Locale
import java.util.zip.ZipFile

/** A clean illustrated release may carry corrections only when the old
 * immutable receipt and the current original geometry establish the exact
 * occurrence independently. Review rejections, abstentions, withdrawals
 * and missing old receipts are not new automatic acceptance. */
internal object NexusMixedComicAuthority {
    data class Snapshot(val digest:String,val clear:Boolean,val rebindable:Boolean,
                        val wordings:Long,val orders:Long,val lastPage:Int){
        fun certified(certificate:JSONObject):Boolean=
            rebindable&&certificate.optString("comicSourceAuthority")==digest&&
                (clear||certificate.optLong("historicalWordings",-1)==wordings&&certificate.optLong("historicalOrders",-1)==orders)
    }
    fun install(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_review_source_epoch ON comic_review_events(source_sha,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_review_source_region ON comic_review_events(source_sha,draft_sha,page,region_key,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_order_source_page ON comic_dialogue_events(source_sha,language,page,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_acceptance_source_epoch ON comic_acceptance(source_sha,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_acceptance_source_page ON comic_acceptance(source_sha,draft_sha,page,id)")
    }
    private const val CURRENT_ORDER="""e.ordered_keys IS NOT NULL AND e.id=(SELECT MAX(x.id) FROM comic_dialogue_events x
        WHERE x.source_sha=e.source_sha AND x.language=e.language AND x.page=e.page)"""
    fun snapshot(db:SQLiteDatabase,source:String):Snapshot {
        fun exists(sql:String)=db.rawQuery(sql,arrayOf(source)).use{it.moveToFirst()}
        fun number(sql:String)=db.rawQuery(sql,arrayOf(source)).use{check(it.moveToFirst());it.getLong(0)}
        fun epoch(table:String)=number("SELECT COALESCE(MAX(id),0) FROM $table WHERE source_sha=?")
        val review=epoch("comic_review_events");val order=epoch("comic_dialogue_events");val acceptance=epoch("comic_acceptance")
        val wordings=number("SELECT count(*) FROM comic_wording WHERE source_sha=?")
        val orders=number("SELECT count(*) FROM comic_dialogue_events e WHERE e.source_sha=? AND $CURRENT_ORDER")
        val lastPage=maxOf(number("SELECT coalesce(max(page),-1) FROM comic_wording WHERE source_sha=?"),
            number("SELECT coalesce(max(page),-1) FROM comic_dialogue_events e WHERE e.source_sha=? AND $CURRENT_ORDER")).toInt()
        val rebindable=!exists("""SELECT 1 FROM comic_review_events e WHERE e.source_sha=? AND e.decision IN ('needs_revision','abstain')
                AND e.id=(SELECT MAX(x.id) FROM comic_review_events x WHERE x.source_sha=e.source_sha AND x.draft_sha=e.draft_sha
                    AND x.page=e.page AND x.region_key=e.region_key) LIMIT 1""")&&
            !exists("""SELECT 1 FROM comic_review_events e WHERE e.source_sha=? AND e.decision='correct'
                AND e.id=(SELECT MAX(x.id) FROM comic_review_events x WHERE x.source_sha=e.source_sha AND x.draft_sha=e.draft_sha
                    AND x.page=e.page AND x.region_key=e.region_key)
                AND NOT EXISTS(SELECT 1 FROM comic_wording w WHERE w.source_sha=e.source_sha AND w.page=e.page
                    AND w.region_key=e.region_key AND w.event_id>=e.id) LIMIT 1""")&&
            !exists("""SELECT 1 FROM comic_acceptance e WHERE e.source_sha=? AND e.kind='reopened'
                AND e.id=(SELECT MAX(x.id) FROM comic_acceptance x WHERE x.source_sha=e.source_sha AND x.draft_sha=e.draft_sha AND x.page=e.page) LIMIT 1""")
        val clear=rebindable&&wordings==0L&&orders==0L
        // Unchanged clean certificates retain their historic exact digest.
        val identity=if(clear)"mixed-comic-authority/1:$source:$review:$order:$acceptance:true"
            else "mixed-comic-authority/2:$source:$review:$order:$acceptance:$rebindable:$wordings:$orders:$lastPage"
        return Snapshot(NexusLorePolicy.digest(identity),clear,rebindable,wordings,orders,lastPage)
    }
    data class Page(val edits:List<NexusComicHistoricalCorrespondence.Edit>,val orders:List<Pair<Long,List<NexusComicHistoricalCorrespondence.Region>>>){
        fun bind(current:List<NexusComicHistoricalCorrespondence.Region>)=
            NexusComicHistoricalCorrespondence.bind(current,edits,orders)
                ?:throw NexusBookEnglishStaging.Incomplete("Historical illustrated corrections or dialogue order do not uniquely correspond to the current source regions")
    }
    /** Retrieve only the prior page(s) addressed by exact owner decisions.
     * Compare the actual old sealed output page against the current exact
     * source bitmap outside its historical lettering rectangles; a repeated
     * literal on a different page is not enough to transfer a correction.
     */
    fun page(c:Context,source:String,page:Int,expected:Snapshot,original:Bitmap,stop:()->Boolean):Page{
        fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Historical lettering verification paused")}
        data class W(val draft:String,val revision:String,val key:String,val literal:String,val english:String)
        data class O(val draft:String,val revision:String,val event:Long,val keys:List<String>)
        val (wordings,orders)=NexusTranslationQueue.DB(c).use{h->
            val db=h.readableDatabase
            if(snapshot(db,source)!=expected)throw InterruptedIOException("Historical illustrated decisions changed")
            val words=db.rawQuery("""SELECT e.draft_sha,e.revision,w.region_key,w.source_text,w.english
                FROM comic_wording w JOIN comic_review_events e ON e.id=w.event_id AND e.source_sha=w.source_sha
                AND e.page=w.page AND e.region_key=w.region_key AND e.source_text=w.source_text AND e.english=w.english AND e.decision='correct'
                WHERE w.source_sha=? AND w.page=?""",arrayOf(source,page.toString())).use{r->
                buildList{while(r.moveToNext())add(W(r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4)))}}
            val order=db.rawQuery("""SELECT e.draft_sha,e.revision,e.id,e.ordered_keys FROM comic_dialogue_events e
                WHERE e.source_sha=? AND e.page=? AND $CURRENT_ORDER""",arrayOf(source,page.toString())).use{r->
                buildList{while(r.moveToNext())add(O(r.getString(0),r.getString(1),r.getLong(2),r.getString(3).split(',')))}}
            words to order
        }
        val registry=NexusRegistry(c)
        val retained=hashMapOf<Pair<String,String>,List<NexusComicHistoricalCorrespondence.Region>>()
        fun regions(draft:String,revision:String)=retained.getOrPut(draft to revision){
            active()
            val pair=NexusTranslationQueue.DB(c).use{h->NexusTranslationQueue.locations(h.readableDatabase,source,revision,draft)}
            val item=NexusTranslationCopies.resolve(registry,draft,pair?.draft?:0L)
                ?:throw NexusBookEnglishStaging.Incomplete("The exact historic illustrated decision archive is unavailable")
            if(!registry.translationSourceMatches(draft,source,revision))throw NexusBookEnglishStaging.Incomplete("Historic illustrated decision lineage changed")
            fun checkPage(old:JSONObject,bytes:Long,open:()->java.io.InputStream):JSONObject{
                if(old.getString("source")!=source||old.getString("revision")!=revision||old.getInt("page")!=page||
                    old.getInt("width")!=original.width||old.getInt("height")!=original.height)
                    throw NexusBookEnglishStaging.Incomplete("Historic illustrated decision page correspondence changed")
                val pixelProof=old.optJSONObject("pixel_readback")
                    ?:throw NexusBookEnglishStaging.Incomplete("Historic illustrated edition lacks independently verifiable source-page geometry")
                if(pixelProof.optInt("outside_changes",-1)!=0||pixelProof.optString("type")!="native-png-argb-stripes/1")
                    throw NexusBookEnglishStaging.Incomplete("Historic illustrated decision has no safe outside-artwork readback")
                if(bytes<=0L||bytes>NexusPhoneBudget.spendable(c.cacheDir))
                    throw NexusBookEnglishStaging.Pending("Waiting for resources to verify historic illustrated page pixels")
                val temp=File.createTempFile("historic-comic-",".png",c.cacheDir)
                try{
                    temp.outputStream().use{out->open().use{input->
                        NexusTranslationCheckpoint.verifyAndCopy(page,input,out,bytes,old.getString("sha256"),stop)
                    }}
                    try{NexusComicOutputProof.verify(original,temp,old,pixelProof.getString("pixels_sha256"),stop)}
                    catch(e:InterruptedIOException){throw e}
                    catch(e:InterruptedException){throw e}
                    catch(e:Exception){throw NexusBookEnglishStaging.Incomplete("Historic illustrated page artwork does not correspond to the current source page",e)}
                }finally{temp.delete()}
                return old
            }
            val proof=NexusComicPageIndex.verified(c,item,page,stop){_,old,bytes,open->checkPage(old,bytes,open)}
                ?:NexusCloudRetention.processingFile(c,item,stop).use{held->ZipFile(held.file).use{zip->
                    fun read(path:String):JSONObject{
                        val e=zip.getEntry(path)?:throw NexusBookEnglishStaging.Incomplete("Historic illustrated decision page proof missing")
                        val free=Runtime.getRuntime().let{it.maxMemory()-(it.totalMemory()-it.freeMemory())}
                        if(e.isDirectory||e.size !in 1..minOf(Int.MAX_VALUE.toLong(),free/8))throw NexusBookEnglishStaging.Pending("Waiting for resources to verify historic illustrated page evidence")
                        val bytes=ByteArray(e.size.toInt())
                        zip.getInputStream(e).use{input->var at=0;while(at<bytes.size){active();val n=input.read(bytes,at,minOf(65536,bytes.size-at));check(n>0);at+=n};check(input.read()==-1)}
                        return JSONObject(Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString())
                    }
                    val name="nexus-review/pages/"+String.format(Locale.ROOT,"%05d.json",page+1)
                    val old=if(zip.getEntry(name)!=null)read(name)
                        else read("nexus-review.json").also{check(it.getString("source")==source&&it.getString("revision")==revision)}.getJSONArray("pages").getJSONObject(page)
                    val image=zip.getEntry(String.format(Locale.ROOT,"%05d.png",page+1))
                        ?:throw NexusBookEnglishStaging.Incomplete("Historic illustrated decision page is unavailable")
                    if(image.isDirectory)throw NexusBookEnglishStaging.Incomplete("Historic illustrated decision page is not an image member")
                    checkPage(old,image.size){zip.getInputStream(image)}
                }}
            NexusComicReviewPolicy.sourceRegions(proof)
        }
        val edits=wordings.map{w->
            val region=regions(w.draft,w.revision).singleOrNull{it.key==w.key&&it.source==w.literal}
                ?:throw NexusBookEnglishStaging.Incomplete("The exact historical wording has no unique original ink region")
            NexusComicHistoricalCorrespondence.Edit(region,w.english)
        }
        val mappedOrders=orders.map{o->
            val old=regions(o.draft,o.revision)
            o.event to o.keys.map{key->old.singleOrNull{it.dialogue==key}
                ?:throw NexusBookEnglishStaging.Incomplete("The exact historical dialogue order has no unique original ink region")}
        }
        active()
        return Page(edits,mappedOrders)
    }
}
