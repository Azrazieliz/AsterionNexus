package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.*

/** Private immutable text evidence for actual independently verified clean
 * English page rasters. Never put dialogue sidecars inside an ordinary
 * ZIP, fabricate personal approval, or treat a corrected new revision as
 * the wording of an earlier physically distinct edition. */
internal object NexusCertifiedComicText {
    private const val SCHEMA="nexus.clean-comic-text/1"
    private val p=NexusCorpusProtocol
    private val hash=Regex("[0-9a-f]{64}")
    class DB(c:Context):SQLiteOpenHelper(c,"nexus_certified_comic_text.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE comic_text_pages(scope TEXT NOT NULL,page INTEGER NOT NULL,member TEXT NOT NULL,
                image TEXT NOT NULL,bytes INTEGER NOT NULL,proof TEXT NOT NULL,PRIMARY KEY(scope,page)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE comic_text_editions(scope TEXT PRIMARY KEY,output TEXT NOT NULL,source TEXT NOT NULL,
                revision TEXT NOT NULL,kind TEXT NOT NULL,bytes INTEGER NOT NULL,pages INTEGER NOT NULL,release_location INTEGER,
                created INTEGER NOT NULL)""")
            db.execSQL("CREATE INDEX comic_text_output ON comic_text_editions(output,bytes,pages)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,next:Int){error("No destructive certified comic text migration")}
    }
    data class Binding(val scope:String,val output:String,val source:String,val revision:String,val pages:Int,val kind:String)
    data class Page(val text:String,val model:String,val version:String)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Certified comic text verification paused")}
    private fun compact(text:String):String=buildString{
        val value=java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val points=value.codePoints().iterator()
        while(points.hasNext()){val cp=points.nextInt();if(Character.isLetterOrDigit(cp))appendCodePoint(cp)}
    }
    private fun literal(text:String):String=buildString{
        val value=java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC)
        val points=value.codePoints().iterator()
        while(points.hasNext()){val cp=points.nextInt();if(!Character.isWhitespace(cp)&&!Character.isSpaceChar(cp))appendCodePoint(cp)}
    }
    private data class Region(val key:String,val text:String,val box:NexusComicDialogue.Block,val replaced:Boolean,val observed:Int)
    /** Associate actual independently recognized output regions with the
     * sealed dialogue replacements. Exact replacement wording is retained
     * only where the reopened pixels yield the same observed letters.
     * Already-English untouched regions are included, never overwritten.
     * Page order is actual Reader ordinal; intra-page panel geometry remains
     * a proposal except an explicitly retained owner dialogue order. */
    fun capture(result:NexusBookOcr.Result,receipt:JSONObject?,w:Int,h:Int,language:String?,
                image:String,bytes:Long,stop:()->Boolean):JSONObject?{
        active(stop)
        if(!hash.matches(image)||bytes<=0||w<=0||h<=0||result.modelId.isBlank()||result.modelVersion.isBlank()||
            result.boxesDetected!=result.regions.size||result.linesRecognized!=result.regions.size||
            literal(result.text)!=literal(result.regions.joinToString("\n"){it.text})||
            result.regions.any{r->
                !listOf(r.x,r.y,r.width,r.height,r.confidence).all{it.isFinite()}||r.confidence !in 0.85..1.0||
                r.x<0||r.y<0||r.width<=0||r.height<=0||r.x+r.width>1.000001||r.y+r.height>1.000001||
                r.text.isBlank()||r.text.any{it=='\u0000'||it=='\uFFFD'}
            })return null
        val entries=receipt?.let{NexusComicReviewPolicy.entries(it)}.orEmpty()
        if(entries.any{!it.replaced||it.bounds==null||it.dialogueKey==null||!NexusComicReviewPolicy.validWording(it.english)})return null
        val ownerOrder=receipt?.optJSONObject("dialogue_order")?.optString("order")
        if(ownerOrder=="changed_regions"||ownerOrder=="ambiguous")return null
        val sourceLayout=receipt?.optJSONObject("source_layout")
        val untouched=sourceLayout?.getJSONArray("untouched")
        val seenUntouched=HashSet<String>()
        val assigned=HashMap<String,MutableList<NexusBookOcr.Region>>()
        val groups=ArrayList<Region>()
        for((i,region) in result.regions.withIndex()){
            active(stop)
            val x=(region.x+region.width/2)*w;val y=(region.y+region.height/2)*h
            val matches=entries.filter{entry->val b=checkNotNull(entry.bounds);x>=b.left&&x<b.right&&y>=b.top&&y<b.bottom}
            if(matches.size>1)return null
            val selected=matches.singleOrNull()
            if(selected!=null){
                if(NexusTranslationQueue.hasCjk(region.text))return null
                assigned.getOrPut(checkNotNull(selected.dialogueKey)){ArrayList()}.add(region)
            }
            else{
                val key=if(untouched==null){
                    if(NexusTranslationQueue.hasCjk(region.text))return null
                    p.digest("observed-english:"+image+":"+i+":"+region.text)
                }
                else{
                    // Match independently reopened untouched lettering to
                    // the actual source OCR region, not translated geometry
                    // or a new guessed order from an English OCR detector.
                    val matched=(0 until untouched.length()).map{untouched.getJSONObject(it)}.filter{row->
                        val b=row.getJSONArray("rect")
                        x>=b.getInt(0)&&x<b.getInt(2)&&y>=b.getInt(1)&&y<b.getInt(3)&&
                            compact(row.getString("source"))==compact(region.text)&&compact(region.text).isNotBlank()
                    }.singleOrNull()?:return null
                    if(NexusTranslationQueue.hasCjk(region.text)&&!matched.optBoolean("outside_dialogue"))return null
                    matched.getString("key").also{if(!seenUntouched.add(it))return null}
                }
                val left=floor(region.x*w).toInt().coerceIn(0,w-1);val top=floor(region.y*h).toInt().coerceIn(0,h-1)
                val right=ceil((region.x+region.width)*w).toInt().coerceIn(left+1,w)
                val bottom=ceil((region.y+region.height)*h).toInt().coerceIn(top+1,h)
                groups.add(Region(key,region.text,NexusComicDialogue.Block(key,left,top,right,bottom),false,1))
            }
        }
        for(entry in entries){
            active(stop)
            val key=checkNotNull(entry.dialogueKey)
            val actual=assigned[key]?.sortedWith(compareBy<NexusBookOcr.Region>{it.y+it.height/2}.thenBy{it.x})?:return null
            if(compact(entry.english).isBlank()||compact(entry.english)!=compact(actual.joinToString(" "){it.text}))
                return null
            val b=checkNotNull(entry.bounds)
            groups.add(Region(key,entry.english,NexusComicDialogue.Block(key,b.left,b.top,b.right,b.bottom),true,actual.size))
        }
        if(groups.map{it.key}.distinct().size!=groups.size||groups.size>10000)return null
        val byKey=groups.associateBy{it.key}
        if(untouched!=null&&seenUntouched.size!=untouched.length())return null
        val retainedOrder=entries.map{checkNotNull(it.dialogueKey)}
        val ordered=if(sourceLayout!=null){
            // Preserve full source layout when it is supported and the
            // independently observed output has the exact same group set.
            // An owner permutation of only dialogue cannot implicitly
            // establish positions for unrelated unchanged captions.
            val raw=sourceLayout.getJSONArray("keys")
            val full=List(raw.length()){raw.getString(it)}
            if(!NexusComicDialogue.validKeys(full)||full.toSet()!=byKey.keys)return null
            val order=if(ownerOrder=="owner"&&groups.size==entries.size)retainedOrder
            else{
                if(sourceLayout.optString("method")!=NexusComicDialogue.METHOD||
                    sourceLayout.optInt("ambiguous_sections",-1)!=0||
                    full.filter{checkNotNull(byKey[it]).replaced}!=retainedOrder)return null
                full
            }
            order.map{checkNotNull(byKey[it])}
        }else{
            // Historical reports/unchanged English pages without an exact
            // retained source schedule have only a geometry proposal.
            val plan=NexusComicDialogue.plan(groups.map{it.box},if(language in setOf("ja","ko","zh"))checkNotNull(language)else "ko",stop){_,_,_,_,_->false}
            if(!plan.confirmed&&!(ownerOrder=="owner"&&groups.size==entries.size))return null
            val translatedOrder=retainedOrder.iterator()
            val found=plan.keys.map{key->if(checkNotNull(byKey[key]).replaced)checkNotNull(byKey[translatedOrder.next()])else checkNotNull(byKey[key])}
            if(translatedOrder.hasNext())return null
            found
        }
        val rows=JSONArray()
        for(group in ordered)rows.put(JSONObject().put("key",group.key).put("text",group.text)
            .put("rect",JSONArray(listOf(group.box.left,group.box.top,group.box.right,group.box.bottom)))
            .put("independentlyMatchedReplacement",group.replaced).put("observedRegions",group.observed))
        val text=ordered.joinToString("\n"){it.text}
        return JSONObject().put("schema",SCHEMA).put("image",image).put("bytes",bytes)
            .put("width",w).put("height",h).put("model",result.modelId).put("version",result.modelVersion)
            .put("detected",result.boxesDetected).put("recognized",result.linesRecognized).put("groups",rows)
            .put("body",text).put("bodySha256",p.digest(text)).put("allObservedRegionsRepresented",true)
            .put("allLetterRecallIndependentlyProven",false).put("intraPageSemanticOrderIndependentlyProven",false)
            .put("orderAuthority",when{
                sourceLayout!=null&&ownerOrder!="owner"->"retained-observed-source-layout"
                sourceLayout!=null&&ownerOrder=="owner"&&groups.size!=entries.size->"owner-dialogue-with-compatible-observed-source-layout"
                entries.isEmpty()->"observed-geometry-proposal"
                ownerOrder=="owner"&&groups.size==entries.size->"owner-dialogue-order"
                ownerOrder=="owner"->"owner-dialogue-plus-geometric-untouched"
                else->"source-dialogue-proposal-plus-geometric-untouched"
            }).put("ownerAccepted",false)
    }
    private fun valid(proof:JSONObject,image:String,bytes:Long):Boolean{
        if(proof.optString("schema")!=SCHEMA||proof.optString("image")!=image||proof.optLong("bytes")!=bytes||
            !hash.matches(image)||bytes<=0||!proof.optBoolean("allObservedRegionsRepresented")||
            !proof.has("ownerAccepted")||proof.optBoolean("ownerAccepted")||proof.optInt("detected",-1)!=proof.optInt("recognized",-2))return false
        val rows=proof.optJSONArray("groups")?:return false
        val observed=(0 until rows.length()).map{rows.getJSONObject(it).optInt("observedRegions",0)}
        if(observed.any{it<=0}||observed.sumOf{it.toLong()}!=proof.optLong("recognized"))return false
        val combined=(0 until rows.length()).map{rows.getJSONObject(it).getString("text")}.joinToString("\n")
        return combined==proof.optString("body")&&p.digest(combined)==proof.optString("bodySha256")&&
            proof.optString("model").isNotBlank()&&proof.optString("version").isNotBlank()
    }
    private fun putPage(db:SQLiteDatabase,scope:String,page:Int,name:String,proof:JSONObject){
        val image=proof.getString("image");val bytes=proof.getLong("bytes")
        require(valid(proof,image,bytes)&&page>=0&&name.isNotBlank())
        val sealed=db.rawQuery("SELECT 1 FROM comic_text_editions WHERE scope=?",arrayOf(scope)).use{it.moveToFirst()}
        if(sealed){
            // A committed physical edition's exact text ledger is immutable.
            check(db.rawQuery("SELECT member,image,bytes FROM comic_text_pages WHERE scope=? AND page=?",arrayOf(scope,page.toString())).use{
                it.moveToFirst()&&it.getString(0)==name&&it.getString(1)==image&&it.getLong(2)==bytes
            })
            return
        }
        db.execSQL("INSERT OR REPLACE INTO comic_text_pages(scope,page,member,image,bytes,proof) VALUES(?,?,?,?,?,?)",
            arrayOf(scope,page,name,image,bytes,p.canonical(proof)))
    }
    fun stage(c:Context,scope:String,page:Int,name:String,proof:JSONObject?){
        if(proof==null)return
        DB(c).use{h->putPage(h.writableDatabase,scope,page,name,proof)}
    }
    private fun seal(db:SQLiteDatabase,scope:String,source:String,revision:String,output:String,bytes:Long,
                     pages:Int,kind:String,release:Long?):Boolean{
        if(!hash.matches(source)||!hash.matches(output)||bytes<=0||pages<=0)return false
        val complete=db.rawQuery("SELECT count(*),min(page),max(page) FROM comic_text_pages WHERE scope=?",arrayOf(scope)).use{
            it.moveToFirst()&&it.getInt(0)==pages&&it.getInt(1)==0&&it.getInt(2)==pages-1
        }
        if(!complete)return false
        db.execSQL("INSERT OR IGNORE INTO comic_text_editions(scope,output,source,revision,kind,bytes,pages,release_location,created) VALUES(?,?,?,?,?,?,?,?,?)",
            arrayOf(scope,output,source,revision,kind,bytes,pages,release,System.currentTimeMillis()))
        return db.rawQuery("SELECT output,source,revision,kind,bytes,pages FROM comic_text_editions WHERE scope=?",arrayOf(scope)).use{
            it.moveToFirst()&&it.getString(0)==output&&it.getString(1)==source&&it.getString(2)==revision&&it.getString(3)==kind&&it.getLong(4)==bytes&&it.getInt(5)==pages
        }
    }
    /** The caller already proved final clean image member hashes and order
     * in the actual Reader. Join all staged text evidence to that exact
     * output digest; a missing page leaves no certified volume. */
    fun sealOrdinary(c:Context,scope:String,source:String,revision:String,release:NexusRegistry.Item,count:Int):Boolean=
        DB(c).use{h->seal(h.writableDatabase,scope,source,revision,release.sha256,release.length,count,"ordinary",release.locationId)}
    fun sealDownload(c:Context,source:String,policy:String,output:String,bytes:Long,members:JSONArray,work:java.io.File,
                     read:(java.io.File)->JSONObject?,stop:()->Boolean):Boolean{
        val scope="download:"+p.digest(source+":"+policy+":"+output)
        DB(c).use{h->val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                for(i in 0 until members.length()){
                    active(stop)
                    val map=members.getJSONObject(i)
                    val reading=read(java.io.File(work,"page-"+i+".receipt"))?.optJSONObject("reading")?:return false
                    if(!valid(reading,map.getString("outputSha256"),map.getLong("outputBytes")))return false
                    putPage(db,scope,i,map.getString("outputPath"),reading)
                }
                if(!seal(db,scope,source,policy,output,bytes,members.length(),"download",null))return false
                db.setTransactionSuccessful();return true
            }finally{db.endTransaction()}
        }
    }
    /** Select only the actually issued physical edition. A later source
     * correction generates a distinct output hash/revision, never text
     * substitutions into this immutable copy. For a newly indexed ordinary
     * release, the exact source's current readiness must still admit it. */
    @JvmStatic fun current(c:Context,item:NexusRegistry.Item,count:Int):Binding?{
        val registry=NexusRegistry(c);val current=registry.findLocation(item.locationId,item.sha256)?:return null
        if(current.length!=item.length||current.sourceKind!=item.sourceKind||current.accountKey!=item.accountKey)return null
        return DB(c).use{h->val candidates=ArrayList<Binding>()
            h.readableDatabase.rawQuery("SELECT scope,source,revision,kind,pages,release_location FROM comic_text_editions WHERE output=? AND bytes=? AND (?=0 OR pages=?)",
                arrayOf(item.sha256,item.length.toString(),count.toString(),count.toString())).use{rows->
                while(rows.moveToNext()){
                    val scope=rows.getString(0);val source=rows.getString(1);val revision=rows.getString(2);val kind=rows.getString(3);val pages=rows.getInt(4)
                    val authorized=when(kind){
                        "download"->NexusLoreStore(c).snapshot(source).policy==revision&&
                            (item.sourceKind!=NexusComicRelease.KIND||NexusTranslationReadingReadiness.readyComic(c,item)!=null)
                        "ordinary"->!rows.isNull(5)&&registry.findLocation(rows.getLong(5),item.sha256)?.let{
                            NexusTranslationReadingReadiness.readyComic(c,it)!=null
                        }==true
                        else->false
                    }
                    if(authorized)candidates.add(Binding(scope,item.sha256,source,revision,pages,kind))
                }
            }
            candidates.singleOrNull()
        }
    }
    @JvmStatic fun read(c:Context,binding:Binding,page:Int,name:String,input:InputStream,stop:()->Boolean):Page{
        active(stop)
        val row=DB(c).use{h->h.readableDatabase.rawQuery("SELECT member,image,bytes,proof FROM comic_text_pages WHERE scope=? AND page=?",
            arrayOf(binding.scope,page.toString())).use{r->
            if(!r.moveToFirst())throw IOException("Missing exact certified comic reading page")
            Triple(r.getString(0),r.getString(1),r.getLong(2)) to JSONObject(r.getString(3))
        }}
        val (expected,image,bytes)=row.first
        if(name!=expected||!valid(row.second,image,bytes))throw IOException("Certified comic reading page identity changed")
        // Actual selected archive member, not the receipt alone, discharges
        // this resumable indexing step. Read through exact extent and hash.
        val digest=MessageDigest.getInstance("SHA-256");val buf=ByteArray(65536);var n=0L
        while(true){active(stop);val length=input.read(buf);if(length<0)break;if(length==0||length>bytes-n)throw IOException("Comic page extent changed")
            digest.update(buf,0,length);n+=length}
        val actual=digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
        if(n!=bytes||actual!=image)throw IOException("Certified comic reading page hash changed")
        return Page(row.second.getString("body"),row.second.getString("model"),row.second.getString("version"))
    }
}
