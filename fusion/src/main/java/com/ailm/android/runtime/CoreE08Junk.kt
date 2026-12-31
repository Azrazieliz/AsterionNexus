package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/** Review-only recognition of unwanted media. Runs on the same exact E08
 * observation, not on filenames, content ratings, or unknown identities. */
internal object CoreE08Junk {
    const val REVIEW = "native_junk_candidate"
    data class Suggestion(val kind:String,val reason:String,val observationProof:String?=null)
    private data class Example(val sha:String,val location:String,val raster:String?,val vector:DoubleArray,val junk:Boolean)
    private data class Group(val rows:List<Example>,val junk:Boolean)
    private data class Model(val weights:DoubleArray,val bias:Double,val threshold:Double) {
        fun score(v:DoubleArray)=if(v.size==weights.size)v.indices.sumOf{v[it]*weights[it]}+bias else Double.NaN
    }
    private data class Cached(val ref:CoreOwnerArtworkAnalysis.Ref,val account:String,val epoch:Long,val model:Model?)
    @Volatile private var cache:Cached?=null
    private val epoch=java.util.concurrent.atomic.AtomicLong()
    fun invalidate(){epoch.incrementAndGet();cache=null}

    fun ensureSchema(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_junk_decisions(
            image_id INTEGER NOT NULL,account TEXT NOT NULL,source_sha TEXT NOT NULL,
            edition TEXT NOT NULL,authority INTEGER NOT NULL,proof TEXT NOT NULL,
            location TEXT NOT NULL,raster TEXT,embedding TEXT,junk INTEGER NOT NULL,
            review_id INTEGER NOT NULL,PRIMARY KEY(image_id,account,source_sha))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS fusion_e08_junk_fit ON fusion_e08_junk_decisions(account,edition,authority)")
        db.execSQL("CREATE INDEX IF NOT EXISTS fusion_e08_junk_review ON fusion_e08_junk_decisions(review_id)")
    }
    private fun account(pin:StandaloneRuntime.NexusRatingSource)=pin.account.orEmpty()
    fun decision(db:SQLiteDatabase,image:Int,pin:StandaloneRuntime.NexusRatingSource):Boolean?{
        val sha=pin.sha256?:return null
        return db.rawQuery("""SELECT d.junk FROM fusion_e08_junk_decisions d JOIN review_items r ON r.review_id=d.review_id
            WHERE d.image_id=? AND d.account=? AND d.source_sha=? AND r.status IN ('approved','rejected')""",
            arrayOf(image.toString(),account(pin),sha)).use{if(it.moveToFirst())it.getInt(0)==1 else null}
    }
    fun suppressMembership(db:SQLiteDatabase,image:Int,sha:String,revision:String):Boolean=
        db.rawQuery("""SELECT 1 FROM fusion_e08_junk_decisions d JOIN review_items r ON r.review_id=d.review_id
            WHERE d.image_id=? AND d.source_sha=? AND d.junk=1 AND r.status='approved'
            UNION ALL SELECT 1 FROM review_items WHERE image_id=? AND review_type=? AND comparison_key=? AND status='pending' LIMIT 1""",
            arrayOf(image.toString(),sha,image.toString(),REVIEW,revision)).use{it.moveToFirst()}

    private fun normalize(a:JSONArray?):DoubleArray?{
        if(a==null||a.length()==0)return null
        val v=DoubleArray(a.length()){a.optDouble(it,Double.NaN)}
        val n=sqrt(v.sumOf{it*it})
        return if(n.isFinite()&&n>0)DoubleArray(v.size){v[it]/n}else null
    }
    private fun verified(raw:String,sha:String,bytes:Long):JSONObject?=runCatching{
        val e=JSONObject(raw);val original=e.getJSONObject("original");val w=e.getJSONObject("checkpoint")
        e.takeIf{e.optString("schema")=="nexus.core-native-recognition/1"&&original.optString("sha256")==sha&&
            original.optLong("size")==bytes&&w.optString("task")==e.optString("task")&&w.optString("checkpoint").isNotBlank()&&
            w.optBoolean("recoveredActualBytes")&&w.opt("newExecution")==false}
    }.getOrNull()
    fun verifiedObservation(raw:String,pin:StandaloneRuntime.NexusRatingSource)=
        verified(raw,pin.sha256.orEmpty(),pin.bytes?:-1L)!=null
    private fun embedding(e:JSONObject)=e.optJSONObject("learnedFeatures")?.takeIf{it.optBoolean("learningAllowed")}?.optJSONArray("image")

    /** Native accepted scene evidence is sufficient to *suggest* a review.
     * Text-bearing art, watermark, preview word, rating or no character
     * alone are deliberately not junk signals. */
    fun observed(e:JSONObject):Suggestion?{
        val tags=e.optJSONArray("acceptedTags")?:return null
        for(i in 0 until tags.length()){
            val row=tags.optJSONObject(i)?:continue
            if(row.optString("scope")!="illustration"||!row.optDouble("confidence").isFinite())continue
            when(row.optString("name").trim().lowercase(java.util.Locale.ROOT).replace('_',' ')){
                "advertisement","promotional material","promotional preview","paid preview","advertising banner"->
                    return Suggestion("promotion","E08 recognized advertising or promotional material.")
                "placeholder image","loading placeholder","broken image placeholder","tracking pixel"->
                    return Suggestion("junk","E08 recognized a placeholder rather than ordinary media.")
            }
        }
        return null
    }
    fun textSuggestion(text:String):Suggestion?{
        val witness=java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt()and 255)}
        if(ContentTriagePolicy.unequivocalPaidPreviewOcr(text))
            return Suggestion("promotion","The original contains an explicit paid-preview offer.",witness)
        val s=text.lowercase(java.util.Locale.ROOT).replace(Regex("\\s+")," ")
        val action=listOf("subscribe now","buy now","order now","shop now","join now","sign up now","limited time offer","use code","discount code").any{it in s}
        val offer=listOf("discount","% off","special offer","limited time","subscription","exclusive access","free trial","promo code").any{it in s}
        return if(action&&offer)Suggestion("promotion","Text in the original contains both an offer and a promotional call to action.",witness)else null
    }

    /** Two distinct ordinary observation routes must concur on the actual
     * unwanted work. A promotional word, watermark, content classification,
     * an uncertain character or an uncalibrated visual resemblance alone
     * is never enough for irreversible cleanup. */
    fun automaticPromotionProof(raw:String,pin:StandaloneRuntime.NexusRatingSource,ocr:Suggestion?):String?{
        val value=verified(raw,pin.sha256?:return null,pin.bytes?:return null)?:return null
        val text=ocr?.takeIf{it.kind=="promotion"}?.observationProof?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?:return null
        val tags=value.optJSONArray("acceptedTags")?:return null
        val qualifying=(0 until tags.length()).mapNotNull{tags.optJSONObject(it)}.filter{
            it.optString("scope")=="illustration"&&it.optDouble("confidence",Double.NaN).let{n->n.isFinite()&&n in 0.95..1.0}&&
                it.optString("name").trim().lowercase(java.util.Locale.ROOT).replace('_',' ') in
                    setOf("advertisement","promotional material","promotional preview","paid preview","advertising banner")
        }
        // A genuine recognized illustration subject is a conflicting
        // signal, not disposable just because an ad text appeared in it.
        if(qualifying.isEmpty()||value.optJSONArray("subjects")?.length()!=0||
            value.optJSONArray("acceptedSeriesSubjects")?.length()?.let{it>0}==true)return null
        val receipt=JSONObject().put("schema","asterion.verified-promotion/1").put("sha",pin.sha256)
            .put("native",java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt()and 255)})
            .put("ocr",text).put("tags",JSONArray(qualifying))
        return java.security.MessageDigest.getInstance("SHA-256").digest(receipt.toString().toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt()and 255)}
    }

    /** Reuse the exact saved native filing proposal after a rejected Junk
     * suggestion; the caller must still check the live K07/K01 pins. */
    fun retainedRoute(e:JSONObject):CoreOwnerArtworkAnalysis.NativeRoute?=runCatching{
        fun pin(j:JSONObject)=CoreOwnerArtworkAnalysis.KnowledgePin(j.getString("namespace"),j.getString("revision"),j.getString("sha"))
        val taxonomy=pin(e.getJSONObject("filingTaxonomy"))
        val rows=e.getJSONArray("filingSubjects")
        val accepted=e.getJSONArray("acceptedSeriesSubjects")
        val subjects=(0 until rows.length()).map{i->
            val row=rows.getJSONObject(i)
            val match=(0 until accepted.length()).map(accepted::getJSONObject).first{a->
                a.getString("identity")==row.getString("identity")&&a.getString("name")==row.getString("name")&&
                    a.getString("seriesCode")==row.getString("seriesCode")&&a.getString("series")==row.getString("series")}
            CoreOwnerArtworkAnalysis.RecognizedSubject(row.getString("identity"),row.getString("name"),row.getString("seriesCode"),
                row.getString("series"),row.getDouble("prominence"),pin(match.getJSONObject("knowledge")))
        }
        val scenery=e.optBoolean("scenery")
        if(scenery)require(e.optString("interpretation")=="grounded-interpretation"&&
            e.getJSONArray("subjects").length()==0&&e.getJSONArray("nativeSubjectSlots").length()==0&&
            accepted.length()==0&&rows.length()==0)
        CoreOwnerArtworkAnalysis.NativeRoute(taxonomy,subjects,e.optBoolean("originalCharacter"),scenery)
    }.getOrNull()

    /** Retain only explicit owner decisions with the actual retained visual
     * witness. The same image's repeated reviews replace, not multiply, its vote. */
    fun teach(db:SQLiteDatabase,image:Int,pin:StandaloneRuntime.NexusRatingSource,ref:CoreOwnerArtworkAnalysis.Ref,
                            review:Long,proof:String,raw:String,junk:Boolean):Boolean{
        check(db.inTransaction())
        val sha=pin.sha256?:return false
        val e=verified(raw,sha,pin.bytes?:return false)?:return false
        val v=embedding(e)?.takeIf{normalize(it)!=null}
        db.insertWithOnConflict("fusion_e08_junk_decisions",null,ContentValues().apply{
            put("image_id",image);put("account",account(pin));put("source_sha",sha);put("edition",ref.edition)
            put("authority",ref.authority);put("proof",proof);put("review_id",review);put("junk",if(junk)1 else 0)
            put("location",pin.remoteId?.toString()?:"image:$image")
            put("raster",CoreE08RasterWitness.key(e.optJSONObject("decodedRasterWitness"),sha))
            put("embedding",v?.toString())
        },SQLiteDatabase.CONFLICT_REPLACE).also{check(it!=-1L)}
        invalidate()
        return true
    }
    fun forget(db:SQLiteDatabase,image:Int):Boolean{
        val changed=db.delete("fusion_e08_junk_decisions","image_id=? AND review_id IN (SELECT review_id FROM review_items WHERE status='pending')",
            arrayOf(image.toString()))
        if(changed>0)invalidate()
        return changed>0
    }

    fun suggest(db:SQLiteDatabase,pin:StandaloneRuntime.NexusRatingSource,ref:CoreOwnerArtworkAnalysis.Ref,raw:String):Suggestion?{
        val e=verified(raw,pin.sha256?:return null,pin.bytes?:return null)?:return null
        observed(e)?.let{return it}
        val v=normalize(embedding(e))?:return null
        val scope=account(pin)
        val at=epoch.get()
        val model=cache?.takeIf{it.ref==ref&&it.account==scope&&it.epoch==at}
            ?:Cached(ref,scope,at,fit(db,ref,scope)).also{if(epoch.get()==at)cache=it}
        if(epoch.get()!=at)return null
        val m=model.model?:return null
        return if(m.score(v)>m.threshold)Suggestion("junk","E08 found visual similarities to your confirmed Junk examples, distinguished from kept examples.")else null
    }
    private fun fit(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,account:String):Model?{
        val samples=db.rawQuery("""SELECT d.source_sha,d.location,d.raster,d.embedding,d.junk
            FROM fusion_e08_junk_decisions d JOIN review_items r ON r.review_id=d.review_id
            WHERE d.account=? AND d.edition=? AND d.authority=? AND d.embedding IS NOT NULL AND r.status IN ('approved','rejected')""",
            arrayOf(account,ref.edition,ref.authority.toString())).use{r->buildList{
            while(r.moveToNext()){
                val v=runCatching{normalize(JSONArray(r.getString(3)))}.getOrNull()?:continue
                add(Example(r.getString(0),r.getString(1),if(r.isNull(2))null else r.getString(2),v,r.getInt(4)==1))
            }
        }}
        if(samples.isEmpty()||samples.any{it.vector.size!=samples.first().vector.size})return null
        // Disjoint connected components prevent copies, same remote object,
        // raster or numerical duplicates from validating their own prediction.
        val parent=IntArray(samples.size){it}
        fun root(i:Int):Int{var j=i;while(parent[j]!=j){parent[j]=parent[parent[j]];j=parent[j]};return j}
        val seen=hashMapOf<String,Int>()
        for((i,s) in samples.withIndex()){
            val keys=listOf("sha:"+s.sha,"location:"+s.location,"vector:"+s.vector.joinToString(","))+
                listOfNotNull(s.raster?.let{"raster:"+it})
            for(key in keys){val previous=seen.putIfAbsent(key,i)?:continue;parent[root(i)]=root(previous)}
        }
        val groups=samples.indices.groupBy(::root).values.mapNotNull{indices->
            val rows=indices.map(samples::get);val label=rows.map{it.junk}.distinct().singleOrNull()?:return@mapNotNull null
            Group(rows,label)
        }
        if(listOf(true,false).any{label->groups.count{it.junk==label}<2})return null
        val dimension=samples.first().vector.size
        val centers=groups.map{g->DoubleArray(dimension){d->g.rows.sumOf{it.vector[d]}/g.rows.size}}
        val positives=groups.count{it.junk}
        val negatives=groups.size-positives
        val sumA=DoubleArray(dimension);val sumB=DoubleArray(dimension)
        for(i in groups.indices){
            val sum=if(groups[i].junk)sumA else sumB
            for(d in 0 until dimension)sum[d]+=centers[i][d]
        }
        fun build(held:Int?):Model{
            val excludeA=held!=null&&groups[held].junk
            val excludeB=held!=null&&!groups[held].junk
            val a=DoubleArray(dimension){d->(sumA[d]-(if(excludeA)centers[held!!][d]else 0.0))/(positives-if(excludeA)1 else 0)}
            val b=DoubleArray(dimension){d->(sumB[d]-(if(excludeB)centers[held!!][d]else 0.0))/(negatives-if(excludeB)1 else 0)}
            val w=DoubleArray(dimension){a[it]-b[it]};return Model(w,-0.5*a.indices.sumOf{w[it]*(a[it]+b[it])},0.0)
        }
        // Group-out predictions are review calibration only, not a claim of
        // independently sealed accuracy or autonomous deletion authority.
        var threshold=0.0;var weakestPositive=Double.POSITIVE_INFINITY
        for(i in groups.indices){
            val held=groups[i];val candidate=build(i)
            val scores=held.rows.map{candidate.score(it.vector)}
            if(scores.any{!it.isFinite()})return null
            if(held.junk)weakestPositive=minOf(weakestPositive,scores.min())
            else threshold=maxOf(threshold,scores.max())
        }
        if(weakestPositive<=threshold)return null
        return build(null).copy(threshold=threshold)
    }
}
