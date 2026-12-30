package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduSettings
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.nio.ByteBuffer
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.*

/**
 * Independent, locally acquired Latin language representation. No fixed
 * dictionary, language keywords, external model, or previous prediction is a
 * training label. Only exact complete original projections admitted by the
 * owner's ordinary E07 Train, with positive actual publisher source metadata,
 * can contribute. Acquisition and qualification do not use preference ratings.
 */
internal object NexusLatinLanguageLearning {
    private const val SCHEMA="nexus.latin-language-representations/1"
    private const val DIM=4096
    // Qualification operates at the same actual passage extent as inference.
    // Every actual text contributes to training; this is a representative
    // bounded evaluation reservoir, not a population or document-size cap.
    private const val LETTERS=256
    private const val RESERVOIR=24
    private val p=NexusCorpusProtocol
    private fun normalized(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    private fun check(signal:CancellationSignal){signal.throwIfCanceled();if(Thread.currentThread().isInterrupted)throw InterruptedException()}
    data class Witness(val language:String,val publisher:String,val creator:String,val work:String,val packageDigest:String){
        fun wire()=JSONObject().put("language",language).put("publisher",publisher).put("creator",creator)
            .put("work",work).put("packageDigest",packageDigest)
        companion object{fun read(row:JSONObject)=Witness(row.getString("language"),row.getString("publisher"),
            row.getString("creator"),row.getString("work"),row.getString("packageDigest"))}
    }
    /** Source language is attested, not ground-truth independently judged.
     * Synthetic merged/generated packages are not suitable label sources. */
    fun witness(c:Context,original:ZipFile,sha:String,signal:CancellationSignal):Witness? {
        check(signal)
        if(original.getEntry("META-INF/asterion-chapter-source.json")!=null||
            original.entries().asSequence().any{it.name.startsWith("volumes/")||it.name.startsWith("META-INF/asterion-")})
            return null
        // Known locally derived translated bytes cannot corroborate their
        // own generated package metadata. Exclude both ordinary translation
        // relations and actual retained B04 changed/derived package receipts.
        try{
            if(NexusRegistry(c).publicationEdition(sha)!=0L)return null
            NexusDownloadV11Store(c).use{store->
                store.readableDatabase.rawQuery("""SELECT b.metadata FROM bindings b JOIN objects o ON o.id=b.object_id WHERE o.sha=?
                    UNION SELECT b.metadata FROM book_packages b JOIN objects o ON o.id=b.object_id WHERE o.sha=?""",arrayOf(sha,sha)).use{r->
                    while(r.moveToNext()){
                        val row=JSONObject(r.getString(0))
                        val reading=row.optJSONObject("englishReading")
                        if(reading!=null&&(reading.optBoolean("changed")||reading.optLong("translatedPassages")>0))return null
                    }
                }
            }
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(_:Exception){check(signal);return null}
        fun xml(path:String):Pair<org.jsoup.nodes.Document,String>?{
            val entry=original.getEntry(path)?:return null
            val raw=original.getInputStream(entry).use{
                NexusEpubSourceSlices.markup(entry,path,entry.size,entry.crc,null,it,{signal.isCanceled})
            }
            val text=String(raw,Charsets.UTF_8)
            if(!p.utf8(text).contentEquals(raw)||text.contains("<!DOCTYPE",true)||text.contains("<!ENTITY",true))return null
            return Jsoup.parse(text,"",Parser.xmlParser()) to p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        }
        return try{
            val container=xml("META-INF/container.xml")?.first?:return null
            val root=container.getAllElements().filter{NexusEpubReadback.local(it)=="rootfile"}
                .singleOrNull()?.attr("full-path")?:return null
            if(root.startsWith('/')||root.contains('\\')||root.split('/').any{it in setOf("",".","..")})return null
            val (opf,digest)=xml(root)?:return null
            fun fields(name:String)=opf.getAllElements().filter{NexusEpubReadback.local(it)==name&&
                generateSequence(it.parent()){it.parent()}.any{node->NexusEpubReadback.local(node)=="metadata"}}
                .map{it.text().trim()}.filter{it.isNotBlank()}.distinct()
            val declaredLanguage=fields("language").mapNotNull{NexusBookEnglishStaging.language(it)}.distinct().singleOrNull()?:return null
            val language=if(declaredLanguage.length==3)Locale.getISOLanguages().firstOrNull{code->
                try{Locale(code).getISO3Language()==declaredLanguage}catch(_:java.util.MissingResourceException){false}
            }?:return null else declaredLanguage
            if(language !in Locale.getISOLanguages()||language in setOf("ja","ko","zh"))return null
            val source=fields("source").mapNotNull(NexusPublicIdentityLead::publisher).distinct().singleOrNull()?:return null
            val publisher=fields("publisher").map(::normalized).distinct().singleOrNull()?:return null
            val creator=fields("creator").map(::normalized).distinct().singleOrNull()?:return null
            val title=fields("title").map(::normalized).distinct().singleOrNull()?:return null
            val identifiers=fields("identifier")
            if(identifiers.isEmpty()||identifiers.all{it.startsWith("urn:sha256:",true)})return null
            // Source family is the conservative actual source URL domain;
            // different subdomains cannot corroborate each other. Creator
            // and title are separately fenced against cross-family leakage.
            Witness(language,p.digest(source),p.digest(creator),p.digest(creator+"\n"+title),
                p.digest(digest+"\n"+publisher+"\n"+identifiers.sorted().joinToString("\n")))
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(_:Exception){check(signal);null}
    }

    private fun vector(counts:LongArray):FloatArray{
        var norm=0.0;for(x in counts)norm+=x.toDouble()*x
        if(norm<=0.0)return FloatArray(DIM)
        val len=sqrt(norm)
        return FloatArray(DIM){(counts[it]/len).toFloat()}
    }
    private fun normalize(values:FloatArray):FloatArray{
        var norm=0.0;for(x in values)norm+=x.toDouble()*x
        if(norm>0){val scale=sqrt(norm);for(i in values.indices)values[i]=(values[i]/scale).toFloat()}
        return values
    }
    private fun cosine(a:FloatArray,b:FloatArray):Double{var total=0.0;for(i in a.indices)total+=a[i].toDouble()*b[i];return total}
    private fun wire(v:FloatArray)=ByteBuffer.allocate(DIM*4).apply{v.forEach{putFloat(it)}}.array()
    private fun floats(raw:ByteArray):FloatArray{
        require(raw.size==DIM*4);val b=ByteBuffer.wrap(raw)
        return FloatArray(DIM){b.float.also{require(it.isFinite()&&it>=0f)}}
    }
    private fun encodeSparse(v:LongArray):ByteArray{
        val pairs=v.indices.filter{v[it]>0}
        return ByteBuffer.allocate(4+pairs.size*6).apply{putInt(pairs.size);for(i in pairs){putShort(i.toShort());putInt(v[i].coerceAtMost(Int.MAX_VALUE.toLong()).toInt())}}.array()
    }
    private fun decodeSparse(raw:ByteArray):FloatArray{
        val b=ByteBuffer.wrap(raw);val n=b.int;require(n in 1..DIM&&raw.size==4+n*6)
        val counts=LongArray(DIM);var prior=-1
        repeat(n){val i=b.short.toInt() and 65535;val count=b.int;require(i in 0 until DIM&&i>prior&&count>0);prior=i;counts[i]=count.toLong()}
        return vector(counts)
    }

    private class Grams{
        val counts=LongArray(DIM)
        private val history=IntArray(4);private var n=0
        private var separator=true
        fun push(cp:Int){
            if(cp==32&&separator)return
            separator=cp==32
            if(n<4)history[n++]=cp else{for(i in 0..2)history[i]=history[i+1];history[3]=cp}
            for(size in 2..minOf(4,n)){
                var h=0x811c9dc5.toInt() xor size
                for(i in n-size until n)h=(h xor history[i])*16777619
                counts[h and (DIM-1)]++
            }
        }
        fun consume(cp:Int){
            val script=Character.UnicodeScript.of(cp)
            if(Character.isLetter(cp)&&script==Character.UnicodeScript.LATIN)push(Character.toLowerCase(cp))
            else if(Character.getType(cp)==Character.NON_SPACING_MARK.toInt()&&!separator)push(cp)
            else push(32)
        }
    }

    /** Source projection already reads every chapter. Reuse those exact
     * scalars immediately; no second download, repeated decoding or text
     * storage, and no numerical E07 edition dependency. */
    class Collector(private val sha:String,private val witness:Witness){
        private val all=Grams();private var window=Grams();private var local=0
        private var latin=0L;private var other=0L;private var ordinal=0L
        private data class Sample(val key:String,val data:ByteArray)
        private val reservoir=ArrayList<Sample>()
        fun consume(text:String,active:()->Unit){
            val points=text.codePoints().iterator();var examined=0
            while(points.hasNext()){
                if(examined++%2048==0)active()
                val cp=points.nextInt();val letter=Character.isLetter(cp)
                val isLatin=letter&&Character.UnicodeScript.of(cp)==Character.UnicodeScript.LATIN
                if(isLatin){latin++;local++}else if(letter)other++
                all.consume(cp);window.consume(cp)
                if(local==LETTERS){
                    val key=p.digest(sha+":"+(ordinal++))
                    val sample=Sample(key,encodeSparse(window.counts))
                    if(reservoir.size<RESERVOIR)reservoir.add(sample)
                    else {val worst=reservoir.indices.maxBy{reservoir[it].key};if(key<reservoir[worst].key)reservoir[worst]=sample}
                    window=Grams();local=0
                }
            }
        }
        fun receipt(projection:String):JSONObject?{
            if(latin<LETTERS*8L||other*100L>latin||reservoir.size<8)return null
            fun b64(raw:ByteArray)=android.util.Base64.encodeToString(raw,android.util.Base64.NO_WRAP)
            return JSONObject().put("schema",SCHEMA).put("source",sha).put("projection",projection)
                .put("witness",witness.wire()).put("latinLetters",latin).put("otherLetters",other)
                .put("observedWindows",ordinal).put("features",b64(wire(vector(all.counts))))
                .put("validationWindows",JSONArray(reservoir.sortedBy{it.key}.map{b64(it.data)}))
        }
    }

    private class DB(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-latin-language-learning.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE samples(account TEXT NOT NULL,approval TEXT NOT NULL,epoch TEXT NOT NULL,sha TEXT NOT NULL,
                projection TEXT NOT NULL,language TEXT NOT NULL,publisher TEXT NOT NULL,creator TEXT NOT NULL,work TEXT NOT NULL,
                role INTEGER NOT NULL,features BLOB NOT NULL,validation TEXT NOT NULL,PRIMARY KEY(account,approval,epoch,sha))""")
            db.execSQL("CREATE INDEX language_population ON samples(account,approval,epoch,language,role)")
            db.execSQL("CREATE TABLE attempted(account TEXT,approval TEXT,epoch TEXT,n INTEGER NOT NULL,PRIMARY KEY(account,approval,epoch))")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,next:Int)=error("No destructive language learning migration")
    }
    private fun scopeKey(account:String,approval:String,epoch:String)=p.digest(account+":"+approval+":"+epoch)
    private fun modelFile(c:Context,account:String,approval:String,epoch:String)=AtomicFile(File(c.noBackupFilesDir,"nexus-latin-"+scopeKey(account,approval,epoch)+".json"))
    private fun base64(s:String)=android.util.Base64.decode(s,android.util.Base64.NO_WRAP)
    private fun b64(bytes:ByteArray)=android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)

    /** Called only by the already started E07 Train from its exact verified
     * source projection. A receipt is observed once per bound original. */
    fun admit(c:Context,account:String,epoch:String,approval:JSONObject,sha:String,projection:String,receipt:JSONObject?,signal:CancellationSignal,live:()->Unit){
        if(receipt==null)return
        live();check(signal)
        require(receipt.getString("schema")==SCHEMA&&receipt.getString("source")==sha&&receipt.getString("projection")==projection)
        val w=Witness.read(receipt.getJSONObject("witness"))
        require(listOf(sha,projection,w.publisher,w.creator,w.work,w.packageDigest).all{p.sha.matches(it)})
        val binding=p.digest(approval)
        val features=base64(receipt.getString("features"));floats(features)
        val validation=receipt.getJSONArray("validationWindows")
        require(validation.length() in 8..RESERVOIR)
        for(i in 0 until validation.length())decodeSparse(base64(validation.getString(i)))
        // Partition by actual source family, not by individual passages.
        val role=when(w.publisher.take(6).toInt(16)%5){0->1;1->2;else->0}
        DB(c).use{helper->
            val db=helper.writableDatabase
            val exists=db.rawQuery("SELECT projection FROM samples WHERE account=? AND approval=? AND epoch=? AND sha=?",
                arrayOf(account,binding,epoch,sha)).use{r->if(r.moveToFirst())r.getString(0)else null}
            if(exists!=null){require(exists==projection);return}
            db.execSQL("INSERT OR IGNORE INTO samples VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf(account,binding,epoch,sha,projection,
                w.language,w.publisher,w.creator,w.work,role,features,validation.toString()))
            qualify(c,db,account,binding,epoch,signal,live)
        }
    }

    private data class Row(val sha:String,val language:String,val publisher:String,val role:Int)
    internal data class Threshold(val score:Double,val margin:Double)
    internal data class Decision(val language:String?,val revision:String,val observedLanguages:Set<String>,
                                 val qualified:Int,val compared:Int)
    private data class Choice(val language:String,val score:Double,val margin:Double)
    private fun rank(v:FloatArray,centres:Map<String,FloatArray>,excluded:String?=null):Choice?{
        val scores=centres.filterKeys{it!=excluded}.map{(language,centre)->language to cosine(v,centre)}
            .sortedByDescending{it.second}
        if(scores.size<2)return null
        return Choice(scores[0].first,scores[0].second,scores[0].second-scores[1].second)
    }
    private fun accepted(c:Choice?,limits:Map<String,Threshold>):Boolean{
        val candidate=c?:return false
        val t=limits[candidate.language]?:return false
        return candidate.score>=t.score&&candidate.margin>=t.margin
    }
    /** Same exact work/creator/projection cannot cross partitions even if
     * another publisher rehosts it. Distinct sources alone are insufficient. */
    private const val SAFE="""FROM samples s WHERE s.account=? AND s.approval=? AND s.epoch=?
        AND NOT EXISTS(SELECT 1 FROM samples x WHERE x.account=s.account AND x.approval=s.approval AND x.epoch=s.epoch
            AND x.role<>s.role AND (x.creator=s.creator OR x.work=s.work OR x.projection=s.projection))
        AND NOT EXISTS(SELECT 1 FROM samples x WHERE x.account=s.account AND x.approval=s.approval AND x.epoch=s.epoch
            AND x.role=s.role AND x.sha<s.sha AND (x.work=s.work OR x.projection=s.projection))"""

    private fun qualify(c:Context,db:SQLiteDatabase,account:String,approval:String,epoch:String,signal:CancellationSignal,live:()->Unit){
        val args=arrayOf(account,approval,epoch)
        val total=db.rawQuery("SELECT count(*) FROM samples WHERE account=? AND approval=? AND epoch=?",args).use{it.moveToFirst();it.getInt(0)}
        val attempted=db.rawQuery("SELECT n FROM attempted WHERE account=? AND approval=? AND epoch=?",args).use{if(it.moveToFirst())it.getInt(0)else 0}
        // Re-evaluate meaningful additions, not every successive E07 window.
        if(total<27||total-attempted<9)return
        live();check(signal)
        val counts=HashMap<Pair<String,Int>,Pair<Int,Int>>()
        db.rawQuery("SELECT language,role,count(*),count(DISTINCT publisher) "+SAFE+" GROUP BY language,role",args).use{r->
            while(r.moveToNext())counts[r.getString(0) to r.getInt(1)]=r.getInt(2) to r.getInt(3)
        }
        val languages=counts.keys.map{it.first}.distinct().filter{language->
            (0..2).all{role->counts[language to role]?.let{it.first>=3&&it.second>=(if(role==0)2 else 1)}==true}
        }.sorted()
        db.execSQL("INSERT OR REPLACE INTO attempted VALUES(?,?,?,?)",arrayOf(account,approval,epoch,total))
        if("en" !in languages||languages.size<3)return
        val centres=languages.associateWith{FloatArray(DIM)}.toMutableMap()
        db.rawQuery("SELECT sha,language,features "+SAFE+" AND role=0",args).use{r->
            while(r.moveToNext()){
                check(signal);val target=centres[r.getString(1)]?:continue
                val v=floats(r.getBlob(2));for(i in target.indices)target[i]+=v[i]
            }
        }
        centres.values.forEach{normalize(it)}
        data class Cal(var right:Int=0,var wrong:Int=0,var lowScore:Double=1.0,var lowMargin:Double=1.0,
                       var falseScore:Double=0.0,var falseMargin:Double=0.0)
        val calibration=languages.associateWith{Cal()}
        fun windows(role:Int,visit:(String,FloatArray)->Unit){
            db.rawQuery("SELECT language,validation "+SAFE+" AND role="+role,args).use{r->
                while(r.moveToNext()){
                    live();check(signal);val language=r.getString(0);if(language !in centres)continue
                    val samples=JSONArray(r.getString(1))
                    for(i in 0 until samples.length()){check(signal);visit(language,decodeSparse(base64(samples.getString(i))))}
                }
            }
        }
        windows(1){language,v->
            val top=rank(v,centres)?:return@windows
            val cal=calibration.getValue(top.language)
            if(top.language==language){cal.right++;cal.lowScore=min(cal.lowScore,top.score);cal.lowMargin=min(cal.lowMargin,top.margin)}
            else{cal.wrong++;cal.falseScore=max(cal.falseScore,top.score);cal.falseMargin=max(cal.falseMargin,top.margin)}
        }
        if(calibration.values.any{it.right<24})return
        val limits=calibration.mapValues{(_,v)->Threshold(max(v.lowScore*.98,v.falseScore+.01),max(v.lowMargin*.80,v.falseMargin+.01))}
        val seen=languages.associateWith{IntArray(3)}
        var openFalse=0
        windows(2){language,v->
            val measured=seen.getValue(language);measured[0]++
            val top=rank(v,centres)
            if(accepted(top,limits)){if(top!!.language==language)measured[1]++else measured[2]++}
            // Independently withheld source work, with its language removed
            // entirely: reject it as unfamiliar, not as the closest label.
            if(accepted(rank(v,centres,language),limits))openFalse++
        }
        live();check(signal)
        if(openFalse!=0||seen.values.any{it[0]<24||it[2]!=0||it[1]*100<it[0]*80})return
        val classes=JSONArray(languages.map{language->
            val t=limits.getValue(language);val n=seen.getValue(language)
            JSONObject().put("language",language).put("weights",b64(wire(centres.getValue(language))))
                .put("minimumScore",t.score).put("minimumMargin",t.margin).put("heldoutWindows",n[0]).put("heldoutCorrect",n[1])
                .put("heldoutWrongAccepted",n[2]).put("trainingWorks",counts.getValue(language to 0).first)
                .put("calibrationWorks",counts.getValue(language to 1).first).put("heldoutWorks",counts.getValue(language to 2).first)
        })
        val model=JSONObject().put("schema",SCHEMA).put("account",account).put("approval",approval).put("epoch",epoch)
            .put("sourceAttestedLabels",true).put("sourceFamilyAndWorkDisjoint",true)
            .put("semanticLanguageGroundTruthIndependentlyProven",false).put("nearDuplicateIndependenceProven",false).put("validatedPassageLetters",LETTERS)
            .put("population",total).put("heldoutUnrepresentedFalseAccepted",openFalse).put("classes",classes)
        model.put("revision",p.digest(model))
        NexusPhoneReview.save(modelFile(c,account,approval,epoch),model)
    }

    /** Exact acquired and independently held-out qualified model only. The
     * result is bounded statistical evidence, not proof of semantic fidelity
     * or perfect identification of arbitrary unrepresented languages. */
    class Verifier internal constructor(val revision:String,private val centres:Map<String,FloatArray>,
                                        private val thresholds:Map<String,Threshold>){
        fun identify(text:String):Decision?{
            val points=text.codePoints().toArray()
            val latin=points.indices.filter{Character.isLetter(points[it])&&Character.UnicodeScript.of(points[it])==Character.UnicodeScript.LATIN}
            if(latin.size<LETTERS||points.count{Character.isLetter(it)}-latin.size>latin.size/100)return null
            val starts=(0..latin.size-LETTERS step LETTERS).toMutableList()
            if(starts.last()!=latin.size-LETTERS)starts.add(latin.size-LETTERS)
            val observed=linkedSetOf<String>();var qualified=0
            for(start in starts){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                val grams=Grams();for(i in latin[start]..latin[start+LETTERS-1])grams.consume(points[i])
                val choice=rank(vector(grams.counts),centres)
                if(accepted(choice,thresholds)){
                    observed+=checkNotNull(choice).language;qualified++
                }
            }
            return Decision(observed.singleOrNull()?.takeIf{qualified==starts.size},revision,observed,qualified,starts.size)
        }
        /** Complete passage-window consensus from a repeatable exact scalar
         * stream. Same nonoverlapping and final overlapping windows as
         * identify(String); never classify a prefix. Keep only normalized
         * tokens spanning the last LETTERS Latin letters. If an unusually
         * long combining-mark run cannot fit real memory, independently
         * revisit the exact stream for the final window instead. */
        fun identifyStreaming(visit:((Int)->Unit)->Unit):Decision?{
            fun latin(cp:Int)=Character.isLetter(cp)&&Character.UnicodeScript.of(cp)==Character.UnicodeScript.LATIN
            val observed=linkedSetOf<String>()
            var qualified=0;var compared=0
            fun evaluate(grams:Grams){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                compared=Math.addExact(compared,1)
                val choice=rank(vector(grams.counts),centres)
                if(accepted(choice,thresholds)){observed+=checkNotNull(choice).language;qualified=Math.addExact(qualified,1)}
            }
            var latinCount=0L;var otherCount=0L;var local=0;var window:Grams?=null
            var tail:java.util.ArrayDeque<Int>?=java.util.ArrayDeque()
            var tailLetters=0;var tailTrailing=0;var tailSeparator=true
            visit{cp->
                val isLatin=latin(cp)
                if(isLatin){
                    latinCount=Math.addExact(latinCount,1L)
                    if(window==null)window=Grams()
                    val current=checkNotNull(window)
                    current.consume(cp);local++
                    if(local==LETTERS){evaluate(current);window=null;local=0}
                }else{
                    if(Character.isLetter(cp))otherCount=Math.addExact(otherCount,1L)
                    window?.consume(cp)
                }
                tail?.let{tokens->
                    val token=if(isLatin)Character.toLowerCase(cp)
                        else if(Character.getType(cp)==Character.NON_SPACING_MARK.toInt()&&!tailSeparator)cp else 32
                    if(token!=32||!tailSeparator){
                        tokens.addLast(token)
                        tailSeparator=token==32
                        if(isLatin){
                            tailLetters++;tailTrailing=0
                            while(tailLetters>LETTERS){
                                if(latin(tokens.removeFirst()))tailLetters--
                                while(tokens.isNotEmpty()&&!latin(tokens.peekFirst()))tokens.removeFirst()
                            }
                        }else tailTrailing++
                        if(tokens.size%1024==0){
                            val vm=Runtime.getRuntime();val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
                            if(tokens.size.toLong()*24L>free/4L)tail=null
                        }
                    }
                }
            }
            if(latinCount<LETTERS||otherCount>latinCount/100L)return null
            if(latinCount%LETTERS!=0L){
                val grams=Grams()
                val tokens=tail
                if(tokens!=null){
                    check(tailLetters==LETTERS)
                    repeat(tailTrailing){tokens.removeLast()}
                    for(token in tokens)grams.push(token)
                }else{
                    // Revisit only when retaining the exact tail would
                    // exceed actual working memory. Source adapter checks
                    // the full member's immutable SHA on each pass.
                    val start=latinCount-LETTERS;var seen=0L;var captured=0;var inside=false
                    visit{cp->
                        if(latin(cp)){
                            if(seen==start)inside=true
                            if(inside){grams.consume(cp);captured++}
                            seen=Math.addExact(seen,1L)
                            if(seen==latinCount)inside=false
                        }else if(inside)grams.consume(cp)
                    }
                    check(seen==latinCount&&captured==LETTERS){"Exact streamed language tail changed"}
                }
                evaluate(grams)
            }
            return Decision(observed.singleOrNull()?.takeIf{qualified==compared},revision,observed,qualified,compared)
        }
    }
    fun verifier(c:Context):Verifier?{
        return try{
        val upload=NduSettings.currentAccountScope(c)
        val account=NduSettings.browserForReceipt(c,upload)?.takeIf{it.isNotBlank()}?:return null
        val scope=NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)).singleOrNull{it.kind=="terabox"&&it.account==account}?:return null
        val approval=NexusArtworkTrainingSetup.writingConsent(c,account)?.let(p::digest)?:return null
        val model=NexusPhoneReview.load(modelFile(c,account,approval,scope.connectionEpoch))?:return null
        val revision=model.getString("revision")
        if(model.optString("schema")!=SCHEMA||model.optString("account")!=account||model.optString("approval")!=approval||
            model.optString("epoch")!=scope.connectionEpoch||model.optInt("validatedPassageLetters")!=LETTERS||
            model.optInt("heldoutUnrepresentedFalseAccepted",-1)!=0||!model.optBoolean("sourceFamilyAndWorkDisjoint")||
            p.digest(JSONObject(model.toString()).apply{remove("revision")})!=revision)return null
        val rows=model.getJSONArray("classes")
        val classes=(0 until rows.length()).map{rows.getJSONObject(it)}
        if(classes.size<3||classes.any{it.optInt("heldoutWrongAccepted",-1)!=0||it.optInt("heldoutWindows")<24||
                it.optInt("heldoutCorrect")*100<it.optInt("heldoutWindows")*80})return null
        val centres=classes.associate{it.getString("language") to floats(base64(it.getString("weights")))}
        val limits=classes.associate{it.getString("language") to Threshold(it.getDouble("minimumScore"),it.getDouble("minimumMargin"))}
        if("en" !in centres||centres.size!=classes.size)return null
        Verifier(revision,centres,limits)
        }catch(_:Exception){null}
    }
}
