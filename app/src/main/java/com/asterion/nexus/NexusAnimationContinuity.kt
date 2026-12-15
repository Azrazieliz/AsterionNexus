package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.abs

/** Private owner diagnostic only. No training, sealed review inputs,
 * placement labels or expected masks. Report cuts separately: a camera
 * change, fast motion or stylization can legitimately lower overlap. */
internal object NexusAnimationContinuity {
    private val p=NexusCorpusProtocol
    private const val FRAME="asterion.e08-cut-observation/1"
    private const val RECORD="nexus.private-cut-check/1"
    private const val BRIEF="Scene"
    private val storage=Any()
    data class Offer(val observer:NexusPrivateReviewSource.Binding,val scope:String,val pins:String,
                     val characters:Int,val catalog:Boolean,val total:Int)
    data class Report(val next:Int,val complete:Boolean,val row:JSONObject?)
    fun offer(c:Context,take:NexusAnimationEditorial.Take):Offer{
        val item=take.file
        require(!item.project.isNullOrBlank()&&item.profile=="E04"){"Open a take in its named project."}
        val pin=try{NexusControlAssetWork.general(c,"E08")}
        catch(_:IllegalStateException){error("Open an available general Identification edition first.")}
        val approved=NexusIntegratedExecutables.productionKnowledge(c,pin)?:JSONObject()
        var characters=0
        var catalog=false
        for(role in approved.keys()){
            if(role.startsWith("K07:")){
                catalog=true
            }else{
                require(role.startsWith("K01:"))
                val row=NexusKnowledgeFiles.resolve(c,role.substringAfter(':'),approved.getString(role))
                require(row.getString("profile")=="K01"&&row.optString("project")==item.project){
                    "The current Identification references are not all in this project."
                }
                characters++
            }
        }
        val total=take.cuts.fold(0){n,cut->Math.addExact(n,cut.frames)}
        val scope=p.digest(JSONObject().put("schema",RECORD).put("take",take.scope).put("project",item.project)
            .put("namespace",pin.namespace).put("revision",pin.revision).put("sha256",pin.sha)
            .put("operatorPins",approved).put("brief",BRIEF).put("frames",total))
        return Offer(pin,scope,p.digest(approved),characters,catalog,total)
    }
    private fun slot(c:Context,offer:Offer,name:String):AtomicFile{
        require(p.sha.matches(offer.scope))
        val parent=File(c.noBackupFilesDir.canonicalFile,"nexus-e04-editorial")
        val dir=File(parent,"continuity-"+offer.scope)
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        val path=File(dir,name+".signed")
        require(path.canonicalFile==path)
        return AtomicFile(path)
    }
    private fun load(c:Context,offer:Offer,name:String):JSONObject?=synchronized(storage){
        NexusPhoneReview.load(slot(c,offer,name))?.also{
            require(it.get("schema")==RECORD&&it.get("scope")==offer.scope&&it.get("entry")==name)
        }
    }
    private fun save(c:Context,offer:Offer,name:String,row:JSONObject){
        val value=row.put("schema",RECORD).put("scope",offer.scope).put("entry",name)
        synchronized(storage){
            val file=slot(c,offer,name)
            require(NexusPhoneBudget.spendable(checkNotNull(file.baseFile.parentFile))>
                Math.addExact(4096L,NexusSymbolicRequest.signed(value).size.toLong())){"Allow space for the next private checkpoint."}
            NexusPhoneReview.save(file,value)
            require(p.same(checkNotNull(NexusPhoneReview.load(file)),value))
        }
    }
    fun report(c:Context,offer:Offer,take:NexusAnimationEditorial.Take,cut:Int):Report{
        val status=load(c,offer,"cursor")?:return Report(0,false,null)
        val next=status.getInt("next")
        val complete=status.getBoolean("complete")
        require(next in 0..offer.total&&(!complete||next==offer.total))
        val row=if(!complete)null else checkNotNull(load(c,offer,"cut-$cut")).also{
            require(it.get("shot")==take.cuts[cut].id&&it.get("seen")==take.cuts[cut].frames)
        }
        return Report(next,complete,row)
    }

    /** Absolute second difference of *displayed* premultiplied RGBA.
     * Neither hidden RGB nor an intentional edit boundary creates a spike. */
    internal fun acceleration(a:ByteArray,b:ByteArray,z:ByteArray,check:()->Unit={}):Double{
        require(a.isNotEmpty()&&a.size%4==0&&a.size==b.size&&a.size==z.size)
        var sum=0L
        fun sample(bytes:ByteArray,i:Int,alpha:Int)=if(i%4==3)alpha*255 else (bytes[i].toInt() and 255)*alpha
        var start=0
        while(start<z.size){
            if(start%65536==0)check()
            val aa=a[start+3].toInt() and 255
            val ab=b[start+3].toInt() and 255
            val az=z[start+3].toInt() and 255
            for(i in start..start+3)sum+=abs(sample(a,i,aa)-2*sample(b,i,ab)+sample(z,i,az))
            start+=4
        }
        return sum/(z.size.toDouble()*2*255*255)
    }
    internal fun start(shot:String)=JSONObject().put("shot",shot).put("seen",0)
        .put("gaps",0).put("appearance",0).put("links",0L).put("new",0L).put("lost",0L)
        .put("measured",0).put("sum",0.0)


    /** Missing support is an absence of evidence, not agreement. Preserve
     * the before/after counts and the weakest actual linked pair. */
    internal fun record(cut:JSONObject,frame:Int,answer:JSONObject,previous:String?,change:Double?){
        require(frame==cut.getInt("seen")&&answer.get("canonicalWrite")==false&&answer.get("qualityAccepted")==false)
        val current=answer.getInt("regions")
        require(current>=0)
        if(current==0)cut.put("gaps",cut.getInt("gaps")+1)
        if(answer.getInt("appearanceSupport")>0)cut.put("appearance",cut.getInt("appearance")+1)
        if(change!=null){
            require(frame>=2&&change in 0.0..1.0)
            if(change>cut.optDouble("variation",-1.0))cut.put("variation",change).put("at",frame-1)
        }
        if(previous==null){
            require(frame==0&&answer.isNull("pair"))
        }else{
            val pair=answer.getJSONObject("pair")
            val old=pair.getInt("oldRegions");val linked=pair.getInt("links")
            require(pair.get("previous")==previous&&old>=0&&linked in 0..minOf(current,old)&&
                pair.getInt("lost")==old-linked&&pair.getInt("new")==current-linked)
            val present=current>0||old>0
            require(pair.isNull("support")!=present&&pair.isNull("peakShift")== (linked==0)&&
                pair.isNull("weakest")== (linked==0))
            if(linked!=0){
                val weak=pair.getJSONObject("weakest")
                require(weak.getDouble("cosine") in 0.0..1.0&&weak.getDouble("iou") in 0.0..1.0&&
                    pair.getDouble("peakShift") in 0.0..1.415)
            }
            if(present)require(pair.getDouble("support") in 0.0..1.0)
            if(frame==0)cut.put("cutBoundary",pair)
            else{
                for(key in listOf("links","new","lost"))cut.put(key,Math.addExact(cut.getLong(key),pair.getLong(key)))
                if(present){
                    val score=pair.getDouble("support")
                    cut.put("sum",cut.getDouble("sum")+score).put("measured",cut.getInt("measured")+1)
                    if(score<(cut.optJSONObject("weak")?.getDouble("support")?:2.0))
                        cut.put("weak",pair).put("edge",frame)
                }
            }
        }
        cut.put("seen",frame+1)
    }

    private fun observe(c:Context,native:NativePackage,offer:Offer,rules:JSONArray,clock:NexusAnimationFrames,
                        n:Int,png:ByteArray,previous:String?,maximum:Long,signal:CancellationSignal):JSONObject{
        require(png.size.toLong() in 1..maximum){"This observer does not admit the complete frame. No thumbnail was substituted."}
        val sha=NexusAnimationSequence.sha(png)
        val pin=offer.observer
        // One short-lived private lossless original. The APNG reader rewraps
        // its exact compressed chunk, without clipping, scaling or rerendering.
        val dir=c.cacheDir.canonicalFile
        require(NexusPhoneBudget.spendable(dir)>3L*png.size+2L*1024*1024){"Free space for one full observation."}
        val tmp=File(dir,"director-check-"+offer.scope+".png")
        require(tmp.canonicalFile==tmp&&(!tmp.exists()||tmp.isFile&&tmp.delete())&&tmp.createNewFile())
        val original=try{
            FileOutputStream(tmp).use{it.write(png)}
            signal.throwIfCanceled()
            JSONObject(native.request(JSONObject().put("method","nativeImport")
                .put("path",tmp.path).put("mime","image/png").put("filename","original")
                .put("maximumBytes",maximum).put("purpose","host-selected production input")
                .put("expectedBytes",png.size).put("expectedSha256",sha).toString()))
        }finally{tmp.delete()}
        require(original.get("state")=="observed_input"&&original.get("sha256")==sha&&original.getLong("size")==png.size.toLong())
        val timeline=JSONObject().put("schema",FRAME).put("scope",offer.scope).put("fps",clock.fps).put("frames",clock.count)
            .put("width",clock.w).put("height",clock.h).put("frame",n).put("previous",previous)
        signal.throwIfCanceled()
        val answer=JSONObject(native.request(JSONObject().put("method","nativeIdentificationEvidence").put("mode","observe")
            .put("expected",pin.revision).put("brief",BRIEF).put("knowledge",rules).put("original",original)
            .put("timeline",timeline).toString()))
        val release=JSONObject(native.request(JSONObject().put("method","nativeReleaseInput")
            .put("namespace",original.getString("namespace")).put("revision",original.getString("revision")).toString()))
        require(release.get("released")==true&&release.get("namespace")==original.get("namespace")&&
            release.get("revision")==original.get("revision")&&release.get("originalLibraryBytesDeleted")==false)
        for(key in listOf("schema","scope","fps","frames","width","height","frame"))require(answer.get(key)==timeline.get(key))
        require(answer.get("namespace")==pin.namespace&&answer.get("revision")==pin.revision&&
            answer.get("sourceSha256")==sha&&p.sha.matches(answer.getString("observationSha256"))&&
            answer.getInt("appearanceSupport") in 0..rules.length()&&
            answer.getInt("regions") in 0..answer.getJSONArray("observationShape").getInt(0))
        return answer
    }

    fun run(c:Context,producer:NexusPrivateReviewSource.Binding,plan:String,take:NexusAnimationEditorial.Take,approved:Offer,
            signal:CancellationSignal,progress:(Int)->Unit)=NexusPhoneBudget.exclusive(c,signal){
        val pin=approved.observer
        val store=NexusIntegratedExecutables
        fun current(){
            NexusPhoneBudget.ready(c,signal)
            require(NexusControlAssetWork.general(c,"E08")==pin&&
                p.digest(store.productionKnowledge(c,pin)?:JSONObject())==approved.pins){"Identification or its active references changed. Check the new selection first."}
        }
        require(offer(c,take)==approved)
        require(NexusAnimationEditorial.open(c,producer,plan,take.file,signal)==take)
        val result=NexusIntegratedResults.sequence(c,producer,plan)
        require(result.saved==take.file&&result.take.project==take.file.project&&result.take.brief==null){
            "Use an owner-authored local take. A Control brief does not authorize new observers."
        }
        val clock=result.codec
        val free=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        require(clock.count==approved.total&&clock.stride*16L<free/2){"Allow working memory for a full-resolution frame interval."}
        val cursor=load(c,approved,"cursor")
        if(cursor!=null&&cursor.getBoolean("complete")){require(cursor.getInt("next")==clock.count);return@exclusive}
        val next=cursor?.getInt("next")?:0
        require(next in 0..approved.total)
        val pins=store.productionKnowledge(c,pin)?:JSONObject()
        require(p.digest(pins)==approved.pins)
        current()
        val rules=if(pins.length()>0)NexusJointActivation.production(c,pin,pins,signal)else JSONArray()
        current()
        var chain=cursor?.getString("chain")?:approved.scope
        var last=cursor?.getString("last")
        var observation=cursor?.getString("observation")
        var active=cursor?.optJSONObject("pending")
        var ordinal=0
        var penultimate:ByteArray?=null
        var previous:ByteArray?=null
        val shots=result.record.getJSONArray("shotEvidence")
        require(shots.length()==take.cuts.size)
        fun checkpoint(complete:Boolean){
            save(c,approved,"cursor",JSONObject().put("next",ordinal).put("complete",complete).put("chain",chain)
                .put("last",last).put("observation",observation).put("pending",active)
                .put("take",take.scope).put("profile",pin.profile).put("observer",pin.sha)
                .put("namespace",pin.namespace).put("revision",pin.revision).put("approved",pins))
        }
        NexusVisualKnowledge.read(c,pin,signal){native->
            val contract=NexusIdentificationEvidence.layout(native,pin)
            require(contract.getLong("maximumBrief")>=p.utf8(BRIEF).size)
            clock.open(result.file,result.digest).use{reader->
                for((index,shot)in take.cuts.withIndex()){
                    val shotData=shots.getJSONObject(index)
                    require(shotData.get("id")==shot.id&&shotData.getInt("frames")==shot.frames)
                    val colors=MessageDigest.getInstance("SHA-256")
                    val first=ordinal
                    val end=first+shot.frames
                    if(next<end){
                        if(active==null)active=start(shot.id)
                        val at=checkNotNull(active)
                        require(at.get("shot")==shot.id&&at.getInt("seen")==maxOf(0,next-first))
                    }
                    repeat(shot.frames){local->
                        signal.throwIfCanceled()
                        var png:ByteArray?=null
                        val pixels=if(ordinal>=next-1)reader.next{png=it}else reader.next()
                        colors.update(pixels)
                        if(ordinal>=next-1){
                            current()
                            val resume=ordinal<next
                            val previousSha=if(resume)null else last
                            val answer=observe(c,native,approved,rules,clock,ordinal,checkNotNull(png),previousSha,
                                contract.getLong("maximumBytes"),signal)
                            png=null
                            current()
                            if(resume){
                                require(answer.get("sourceSha256")==last&&answer.get("observationSha256")==observation&&answer.isNull("pair")){
                                    "The last checked frame no longer gives the same Identification response."
                                }
                            }else{
                                val score=if(local<2)null else acceleration(checkNotNull(penultimate),checkNotNull(previous),pixels,signal::throwIfCanceled)
                                record(checkNotNull(active),local,answer,last,score)
                                chain=p.digest(chain+"/"+p.canonical(answer))
                                last=answer.getString("sourceSha256")
                                observation=answer.getString("observationSha256")
                            }
                        }
                        penultimate=previous;previous=pixels
                        ordinal++
                        if(ordinal==end)require(p.hex(colors.digest())==shotData.get("rgbaSha256"))
                        if(ordinal>next){
                            if(ordinal==end){
                                val finished=checkNotNull(active)
                                require(finished.get("seen")==shot.frames)
                                save(c,approved,"cut-$index",finished.put("prefix",chain))
                                active=null
                            }
                            checkpoint(false)
                            progress(ordinal)
                        }
                    }
                }
                reader.finish()
            }
        }
        current()
        require(ordinal==approved.total&&active==null&&offer(c,take)==approved)
        require(NexusAnimationEditorial.open(c,producer,plan,take.file,signal)==take)
        checkpoint(true)
    }
}
