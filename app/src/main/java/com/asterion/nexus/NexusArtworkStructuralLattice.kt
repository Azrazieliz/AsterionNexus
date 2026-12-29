package com.asterion.nexus

import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*

/** A structural/material alternative, distinct from the ordinary local
 * refinement, the K01/physical hypotheses and the high-band Texturifier.
 * The actual prior winner is encoded once on an aligned common lattice.
 * Every local and whole-frame signed conditional field evaluates the SAME
 * immutable integration state at each Heun time. A final streaming render
 * crops padding and measures real decoder overlap before compositing.
 * No artistic acceptance is inferred from integration or overlap. */
internal object NexusArtworkStructuralLattice{
    const val SCHEMA="asterion.artwork-parent-shared-structure/1"
    private const val LATTICE="asterion.artwork-shared-heun/1"
    private const val PREFIX="artwork-structure-"
    private const val PROJECTION="asterion.artwork-padded-area-parent/1"
    private val p=NexusCorpusProtocol
    private fun hash(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun wire(bytes:ByteArray)=p.hex(bytes)
    private fun decode(wire:String,count:Int):ByteArray{
        require(wire.length.toLong()==count.toLong()*2)
        return ByteArray(count){i->((wire[i*2].digitToInt(16) shl 4) or wire[i*2+1].digitToInt(16)).toByte()}
    }
    private fun digest(file:File,expected:Long,cancel:()->Unit):String{
        require(file.length()==expected)
        val hash=MessageDigest.getInstance("SHA-256");var count=0L
        file.inputStream().buffered().use{input->
            val block=ByteArray(65536)
            while(true){cancel();val n=input.read(block);if(n<0)break;hash.update(block,0,n);count+=n}
        }
        require(count==expected&&file.length()==expected)
        return p.hex(hash.digest())
    }
    private fun floats(bytes:ByteArray,count:Int):FloatArray{
        require(bytes.size==Math.multiplyExact(count,4))
        val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count){buffer.float.also{require(it.isFinite())}}
    }
    private fun weights(n:Int)=FloatArray(n){sin(Math.PI*(it+.5)/n).let{v->(v*v).toFloat()}}
    private val linear=FloatArray(256){i->val v=i/255.0;(if(v<=.04045)v/12.92 else ((v+.055)/1.055).pow(2.4)).toFloat()}
    private fun srgb(x:Float):Byte{
        val v=x.coerceIn(0f,1f)
        return (255*(if(v<=.0031308f)12.92*v else 1.055*v.toDouble().pow(1.0/2.4)-.055)).roundToInt().coerceIn(0,255).toByte()
    }
    /** Exact area restriction of the real visible parent into the native
     * raster covering the SAME padded global frame as the latent overview.
     * Each source pixel is integrated in linear associated colour; missing
     * bottom/right cells are genuine zero coverage, not replicated edges. */
    internal fun projectParent(file:File,g:NexusArtworkLattice.Geometry,width:Int,height:Int,parentSha:String,cancel:()->Unit):ByteArray{
        require(width in 1..g.frameW&&height in 1..g.frameH)
        val tw=g.tileW;val th=g.tileH;val cw=g.frameW;val ch=g.frameH
        val row=ByteArray(Math.multiplyExact(width,4));val horizontal=DoubleArray(Math.multiplyExact(tw,4))
        val sums=DoubleArray(Math.multiplyExact(Math.multiplyExact(tw,th),4));val md=MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file,"r").use{input->
            for(y in 0 until height){
                cancel();input.readFully(row);md.update(row);horizontal.fill(0.0)
                for(x in 0 until width){
                    val k=x*4;val a=(row[k+3].toInt() and 255)/255.0
                    if(a<=0.0)continue
                    var cursor=x.toLong()*tw;val end=(x+1L)*tw
                    while(cursor<end){
                        val dest=(cursor/cw).toInt();val last=minOf(end,(dest+1L)*cw);val weight=(last-cursor).toDouble()*a
                        val at=dest*4
                        for(c in 0..2)horizontal[at+c]+=linear[row[k+c].toInt() and 255]*weight
                        horizontal[at+3]+=weight;cursor=last
                    }
                }
                var cursor=y.toLong()*th;val end=(y+1L)*th
                while(cursor<end){
                    val dest=(cursor/ch).toInt();val last=minOf(end,(dest+1L)*ch);val weight=(last-cursor).toDouble()
                    for(i in horizontal.indices)sums[dest*horizontal.size+i]+=horizontal[i]*weight
                    cursor=last
                }
            }
            require(input.read()==-1&&p.hex(md.digest())==parentSha){"E_INTEGRITY: actual parent changed during whole projection"}
        }
        val out=ByteArray(sums.size);val area=cw.toDouble()*ch
        for(i in out.indices step 4){
            if(i%4096==0)cancel()
            val alpha=sums[i+3];val code=(alpha/area*255).roundToInt().coerceIn(0,255)
            if(code>0){
                out[i+3]=code.toByte()
                for(c in 0..2)out[i+c]=srgb((sums[i+c]/alpha).toFloat())
            }
        }
        return out
    }

    /** The native decoder is not globally convolution-invariant. Preserve
     * every actually decoded window in temporary custody and measure its
     * disagreements rather than declaring them absent because latent state
     * agrees. Stream a ridge of output rows from the same exact windows,
     * not a full-resolution in-memory RGBA/float tensor. */
    internal fun compose(g:NexusArtworkLattice.Geometry,width:Int,height:Int,preserveAlpha:Boolean,input:File,target:File,
                         cancel:()->Unit,read:(Int,Int,ByteArray)->Unit):JSONObject{
        require(width in 1..g.frameW&&height in 1..g.frameH)
        val overlap=NexusArtworkOverlapEvidence()
        repeat(g.tiles.size){overlap.window()}
        val wx=weights(g.tileW);val wy=weights(g.tileH)
        val rgba=ByteArray(Math.multiplyExact(g.tileW,4));val parent=ByteArray(Math.multiplyExact(width,4))
        val row=ByteArray(parent.size);val sum=FloatArray(parent.size);val mass=FloatArray(width)
        val byY=g.tiles.withIndex().groupBy{it.value.y*g.py}
        var changed=0L;var alphaChanged=0L
        RandomAccessFile(input,"r").use{org->RandomAccessFile(target,"rw").use{out->
            out.setLength(0)
            for(y in 0 until height){
                cancel();sum.fill(0f);mass.fill(0f);org.readFully(parent)
                for((top,tiles) in byY){
                    if(y<top||y-top>=g.tileH)continue
                    val ty=y-top
                    for(entry in tiles){
                        cancel()
                        read(entry.index,ty,rgba)
                        val left=entry.value.x*g.px;val count=min(width-left,g.tileW).coerceAtLeast(0)
                        for(x in 0 until count){
                            val i=x+left;val q=x*4;val k=i*4;val w=wx[x]*wy[ty]
                            val a=rgba[q+3].toInt() and 255
                            if(preserveAlpha)require(a==(parent[k+3].toInt() and 255)){"E_INTEGRITY: material structure changed exact parent coverage"}
                            val r=linear[rgba[q].toInt() and 255];val z=linear[rgba[q+1].toInt() and 255];val b=linear[rgba[q+2].toInt() and 255]
                            overlap.observe(w,mass[i],a,sum[k+3],sum[k],sum[k+1],sum[k+2],r,z,b)
                            val aw=w*(a/255f)
                            sum[k]+=aw*r;sum[k+1]+=aw*z;sum[k+2]+=aw*b;sum[k+3]+=w*a;mass[i]+=w
                        }
                    }
                }
                for(x in 0 until width){val k=x*4;require(mass[x]>0f)
                    row[k+3]=if(preserveAlpha)parent[k+3]else (sum[k+3]/mass[x]).roundToInt().coerceIn(0,255).toByte()
                    if(row[k+3]!=parent[k+3])alphaChanged++
                    val cover=sum[k+3]/255f
                    for(c in 0..2){
                        row[k+c]=if(cover>0f)srgb(sum[k+c]/cover)else parent[k+c]
                        if(row[k+c]!=parent[k+c]&&row[k+3].toInt()!=0)changed++
                    }
                }
                out.write(row)
            }
            out.fd.sync()
        }}
        return JSONObject().put("nativeWindowOverlap",overlap.receipt()).put("changedVisibleColourSamples",changed).put("changedAlphaSamples",alphaChanged)
    }

    /** Disjoint route eligibility leaves candidate zero as the incumbent
     * unscoped alternative. Authored registration, K01, and physical-source
     * hypotheses never get replaced to make this route appear available. */
    internal fun eligible(phase:NexusArtworkPlan.Phase,attempt:Int,reference:Boolean,physical:Boolean,registered:Boolean):Boolean=
        attempt>0&&!reference&&!physical&&!registered&&phase in setOf(NexusArtworkPlan.Phase.IDENTITY_GEOMETRY,NexusArtworkPlan.Phase.MATERIAL_LIGHT)

    fun render(native:NativePackage,dir:File,parent:File,target:File,width:Int,height:Int,pin:NexusPrivateReviewSource.Binding,
               spec:JSONObject,construction:JSONObject,seed:String,parentSha:String,steps:Int,workId:String,jniBytes:Long,
               phase:NexusArtworkPlan.Phase,instruction:String,rules:JSONArray,regional:JSONArray,styleFrame:JSONObject?,
               relation:Boolean,spatial:Boolean,hybrid:Boolean,completeDirection:Boolean,active:Set<String>?,signal:CancellationSignal,
               request:()->JSONObject,verifyRoute:(JSONObject)->Unit,progress:(String)->Unit):JSONObject?{
        if(spec.optString("artworkParentStructure")!=SCHEMA)return null
        require(phase in setOf(NexusArtworkPlan.Phase.IDENTITY_GEOMETRY,NexusArtworkPlan.Phase.MATERIAL_LIGHT)&&steps>0&&p.sha.matches(parentSha))
        val tw=spec.getInt("width");val th=spec.getInt("height");val latent=spec.getJSONArray("latent");val shape=spec.getJSONObject("artworkLattice")
        val g=NexusArtworkParentDetail.fullGeometry(width,height,tw,th,latent.getInt(0),latent.getInt(1),shape.getInt("latentChannels"))?:return null
        if(g.tiles.size<2)return null
        val expected=Math.multiplyExact(Math.multiplyExact(width.toLong(),height.toLong()),4L)
        val scope=JSONObject().put("schema",SCHEMA).put("work",workId).put("producer",pin.revision).put("head",spec.getString("artworkHead"))
            .put("parent",parentSha).put("construction",p.digest(construction)).put("seed",seed).put("steps",steps).put("phase",phase.wire)
            .put("instructionSha256",p.digest(instruction)).put("rulesSha256",p.digest(p.canonical(rules))).put("regionalSha256",p.digest(p.canonical(regional)))
            .put("styleFrameSha256",styleFrame?.let(p::digest)?:JSONObject.NULL).put("relationalContext",relation).put("spatialContext",spatial).put("hybrid",hybrid).put("completeDirection",completeDirection)
            .put("specialists",active?.let{JSONArray(it.sorted())}?:JSONObject.NULL)
            .put("visibleFrame",JSONArray(listOf(width,height))).put("frame",JSONArray(listOf(g.frameW,g.frameH)))
            .put("grid",JSONArray(listOf(1,g.channels,g.h,g.w))).put("macroField",NexusArtworkLattice.GLOBAL_BAND)
        val key=p.digest(scope)
        val root=File(dir,PREFIX+key)
        if(!root.exists()&&!root.mkdirs())return null
        require(root.canonicalFile==root.absoluteFile&&root.isDirectory)
        val routeFile=AtomicFile(File(root,"route.signed"))
        val previous=NexusPhoneReview.load(routeFile)?.also{require(it.getString("key")==key&&p.same(it.getJSONObject("scope"),scope)&&it.getString("route") in setOf("ordinary","shared"))}
        if(previous?.optString("route")=="ordinary")return null
        fun saveRoute(route:String,proof:JSONObject?=null){
            NexusPhoneReview.save(routeFile,JSONObject().put("key",key).put("scope",scope).put("route",route).also{if(proof!=null)it.put("proof",proof)})
        }
        val finished=File(root,"candidate.rgba")
        previous?.optJSONObject("proof")?.let{proof->
            signal.throwIfCanceled()
            require(digest(parent,expected,signal::throwIfCanceled)==parentSha)
            if(finished.isFile&&finished.length()==expected&&digest(finished,expected,signal::throwIfCanceled)==proof.getString("candidateSha256")){
                finished.copyTo(target,overwrite=true)
                proof.optJSONObject("specialistReceipt")?.let(verifyRoute)
                return p.copy(proof).put("resumedCompletedCandidate",true)
            }
            // Damaged disposable media may be rederived; the sealed
            // candidate digest is still required below. Never substitute.
            require(!finished.exists()||finished.canonicalFile==finished.absoluteFile)
            finished.delete()
        }
        // Every allocation is derived from real signed tile size, the
        // actual canvas and available resources. No fixed output size cap.
        val tileBytes=Math.multiplyExact(Math.multiplyExact(tw,th),4)
        val memory=g.count.toLong()*40+g.nativeCount.toLong()*96+tileBytes.toLong()*16+width.toLong()*32+(2L shl 20)
        val disk=Math.addExact(Math.addExact(g.count.toLong()*16+g.nativeCount.toLong()*8,g.tiles.size.toLong()*(tileBytes.toLong()+32+g.nativeCount.toLong()*4+32)),expected+8192)
        val constructionBytes=p.utf8(construction.toString()).size.toLong()
        val ruleBytes=maxOf(p.utf8(rules.toString()).size,p.utf8(regional.toString()).size).toLong()
        val wireAllowance=maxOf(2L*g.nativeCount*8, g.nativeCount.toLong()*8+tileBytes.toLong()*2)+
            constructionBytes+ruleBytes+(styleFrame?.let{p.utf8(it.toString()).size.toLong()}?:0L)+131072
        val vm=Runtime.getRuntime();val available=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        if(memory>available/3||disk>NexusPhoneBudget.spendable(root)||wireAllowance>jniBytes){
            if(previous?.optString("route")=="shared")throw NexusResidentBudget.MemoryPressure()
            saveRoute("ordinary");return null
        }
        fun base(tile:NexusArtworkLattice.Tile,kind:String)=request().apply{
            if(kind!="velocity")remove("artworkSpecialists")
            put("width",g.frameW).put("height",g.frameH).put("x",tile.x*g.px).put("y",tile.y*g.py)
            put("seed",seed).put("artworkPhase",phase.wire).put("artworkCompositor","coverage-native/2").put("artworkSteps",steps)
            put("progressiveFrame",JSONObject().put("schema","asterion.progressive-frame/1").put("window",JSONArray(listOf(tw,th)))
                .put("revision",pin.revision).put("width",g.frameW).put("height",g.frameH))
            put("artworkParentStructure",JSONObject().put("schema",SCHEMA).put("kind",kind).put("parentRasterSha256",parentSha)
                .put("phase",phase.wire).put("visibleFrame",scope.getJSONArray("visibleFrame")))
        }
        fun shapeRow(kind:String,state:String)=JSONObject().put("schema",LATTICE).put("kind",kind)
            .put("shape",JSONArray(listOf(1,g.channels,g.th,g.tw))).put("state",state)
        fun nativeCall(q:JSONObject,tile:NexusArtworkLattice.Tile,kind:String):Pair<JSONObject,JSONObject>{
            signal.throwIfCanceled()
            val raw=q.toString();require(p.utf8(raw).size.toLong()<=jniBytes){"E_RESOURCE_EXHAUSTED: exact shared parent structure request"}
            val a=JSONObject(native.request(raw));val proof=a.getJSONObject("artworkParentStructure")
            require(a.getString("revision")==pin.revision&&a.getString("artworkHead")==spec.getString("artworkHead")&&!a.getBoolean("qualityAccepted")&&
                proof.getString("schema")==SCHEMA&&proof.getString("kind")==kind&&proof.getString("phase")==phase.wire&&proof.getString("parentRasterSha256")==parentSha&&
                p.canonical(proof.getJSONArray("visibleFrame"))==p.canonical(scope.getJSONArray("visibleFrame"))&&
                p.canonical(proof.getJSONArray("frame"))==p.canonical(scope.getJSONArray("frame"))&&
                p.canonical(proof.getJSONArray("globalCell"))==p.canonical(JSONArray(listOf(tile.x,tile.y)))&&
                !proof.getBoolean("claimsCanonicalTruth"))
            return a to proof
        }
        try{
            require(digest(parent,expected,signal::throwIfCanceled)==parentSha)
            val baseFile=File(root,"parent.bin");val baseKey=p.digest("$key/source")
            val source=RandomAccessFile(parent,"r").use{input->
                NexusArtworkLattice.read(baseFile,baseKey,g,0)?.values?:run{
                    progress("Encoding one common actual parent structure")
                    val values=RandomAccessFile(File(root,"source-windows"),"rw").use{cache->
                        val journal=NexusCanvasWindowJournal(cache,Math.multiplyExact(g.nativeCount,4),baseKey,signal::throwIfCanceled){i->require(i<g.tiles.size.toLong())}
                        NexusArtworkLattice.field(g,FloatArray(g.count),0f,signal::throwIfCanceled){at,_,_->
                            val rgba=NexusArtworkParentDetail.tile(input,width,height,at.x*g.px,at.y*g.py,tw,th,signal::throwIfCanceled)
                            val sourceSha=hash(rgba)
                            val q=base(at,"encode").put("rgba",wire(rgba))
                            q.getJSONObject("artworkParentStructure").put("sourceTileSha256",sourceSha)
                            val data=journal.next(q.toString()){
                                val (_,proof)=nativeCall(q,at,"encode");val v=proof.getString("latent")
                                require(proof.getString("sourceTileSha256")==sourceSha&&proof.getString("latentWireSha256")==p.digest(v))
                                decode(v,Math.multiplyExact(g.nativeCount,4))
                            }
                            floats(data,g.nativeCount)
                        }
                    }
                    NexusArtworkLattice.save(baseFile,baseKey,NexusArtworkLattice.State(0,values));File(root,"source-windows").delete()
                    values
                }
            }
            val sourceSha=NexusArtworkLattice.digest(source)
            val wholeGrid=NexusArtworkLattice.Geometry(g.tw,g.th,g.channels,g.tw,g.th,g.px,g.py)
            val wholeKey=p.digest("$key/$sourceSha/$PROJECTION")
            val wholeFile=File(root,"whole-parent.bin");val wholeSeal=AtomicFile(File(root,"whole-parent.signed"))
            val wholePrior=NexusPhoneReview.load(wholeSeal)
            val wholeOld=NexusArtworkLattice.read(wholeFile,wholeKey,wholeGrid,0)?.takeIf{state->
                wholePrior!=null&&wholePrior.optString("key")==wholeKey&&wholePrior.optString("latentSha256")==NexusArtworkLattice.digest(state.values)&&p.sha.matches(wholePrior.optString("projectionSha256"))
            }
            val wholeSource=wholeOld?.values?:run{
                val actual=projectParent(parent,g,width,height,parentSha,signal::throwIfCanceled)
                val projectionSha=hash(actual);val at=NexusArtworkLattice.Tile(0,0)
                val q=base(at,"overview-encode").put("rgba",wire(actual))
                q.getJSONObject("artworkParentStructure").put("sourceTileSha256",projectionSha).put("wholeProjection",PROJECTION)
                val (_,proof)=nativeCall(q,at,"overview-encode");val v=proof.getString("latent")
                require(proof.getString("sourceTileSha256")==projectionSha&&proof.getString("wholeProjection")==PROJECTION&&proof.getString("latentWireSha256")==p.digest(v))
                val state=NexusArtworkLattice.parse(v,g.nativeCount)
                NexusArtworkLattice.save(wholeFile,wholeKey,NexusArtworkLattice.State(0,state))
                NexusPhoneReview.save(wholeSeal,JSONObject().put("key",wholeKey).put("projectionSha256",projectionSha).put("latentSha256",NexusArtworkLattice.digest(state)))
                state
            }
            val wholeDigest=NexusArtworkLattice.digest(wholeSource)
            val wholeProof=checkNotNull(NexusPhoneReview.load(wholeSeal))
            require(wholeProof.getString("key")==wholeKey&&wholeProof.getString("latentSha256")==wholeDigest)
            val stateKey=p.digest("$key/$sourceSha/$wholeDigest/field");val checkpoint=File(root,"field.bin")
            val storedState=NexusArtworkLattice.read(checkpoint,stateKey,g,steps)
            var localCalls=0L;var globalCalls=0L
            var exactRoute:JSONObject?=null
            val routeReceipt=AtomicFile(File(root,"specialist.signed"))
            if(active!=null)NexusPhoneReview.load(routeReceipt)?.let{row->
                require(row.getString("key")==stateKey);exactRoute=row.getJSONObject("answer").also(verifyRoute)
            }
            val directionFile=AtomicFile(File(root,"direction.signed"))
            var directionProof=if(completeDirection)NexusPhoneReview.load(directionFile)?.takeIf{it.optString("key")==stateKey}?.optJSONObject("proof") else null
            directionProof?.let{NexusArtworkDirection.verify(instruction,JSONObject().put("artworkCompleteDirection",it))}
            val initial=storedState?.takeIf{(active==null||it.step==0||exactRoute!=null)&&(!completeDirection||it.step==0||directionProof!=null)}
                ?:NexusArtworkLattice.State(0,NexusArtworkLattice.noise(g,p.digest("$seed/$SCHEMA/$parentSha"),signal::throwIfCanceled))
            fun velocity(at:NexusArtworkLattice.Tile,state:FloatArray,time:Float,whole:Boolean):FloatArray{
                val actualSource=NexusArtworkLattice.wire(if(whole)wholeSource else g.slice(source,at))
                val actualState=NexusArtworkLattice.wire(state)
                val lattice=shapeRow("velocity",actualState).put("time",time.toDouble())
                if(whole)lattice.put("wholeFrameVelocity",NexusArtworkLattice.GLOBAL_BAND)
                val q=base(at,"velocity").put("instruction",instruction).put("knowledge",rules).put("artworkConstruction",construction).put("artworkLattice",lattice)
                if(completeDirection)q.put("artworkCompleteDirection",NexusArtworkDirection.SCHEMA)
                if(relation)q.put("artworkRelationalContext",NexusArtworkGlobalField.RELATIONAL_CONTEXT)
                if(spatial){q.put("artworkScopedContext",NexusArtworkGlobalField.SCOPED_CONTEXT);if(hybrid)q.put("artworkHybridSubjectContext",NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)}
                val conditionedSha=if(whole)wholeDigest else sourceSha
                q.getJSONObject("artworkParentStructure").put("sourceLatticeSha256",conditionedSha).put("sourceState",actualSource).put("sourceWireSha256",p.digest(actualSource))
                val (answer,binding)=nativeCall(q,at,"velocity");val proof=answer.getJSONObject("artworkLattice")
                require(binding.getBoolean("sourceConditionedVelocityExecuted")&&binding.getString("sourceLatticeSha256")==conditionedSha&&binding.getString("sourceWireSha256")==p.digest(actualSource)&&
                    proof.getString("schema")==LATTICE&&proof.getString("kind")=="velocity"&&proof.getDouble("time").toFloat()==time&&
                    proof.getString("inputWireSha256")==p.digest(actualState)&&p.canonical(proof.getJSONArray("shape"))==p.canonical(lattice.getJSONArray("shape")))
                if(whole){
                    require(proof.getString("wholeFrameVelocity")==NexusArtworkLattice.GLOBAL_BAND&&p.canonical(proof.getJSONArray("wholeFrame"))==p.canonical(scope.getJSONArray("frame")));globalCalls++
                }else{require(!proof.has("wholeFrameVelocity"));localCalls++}
                if(completeDirection){
                    if(directionProof==null){
                        val current=NexusArtworkDirection.verify(instruction,answer)
                        directionProof=current;NexusPhoneReview.save(directionFile,JSONObject().put("key",stateKey).put("proof",current))
                    }else require(p.same(checkNotNull(directionProof),answer.getJSONObject("artworkCompleteDirection"))){"E_INTEGRITY: literal context course changed between structural windows"}
                }
                if(relation)require(answer.getJSONObject("artworkRelationalContext").getBoolean("actualAcquiredEncoderExecuted"))
                if(spatial)require(binding.getJSONObject("subjectContext").getBoolean("globalRelationsRetained"))
                verifyRoute(answer)
                if(active!=null){
                    val route=JSONObject().put("artworkSpecialistRouting",answer.getJSONObject("artworkSpecialistRouting"))
                    if(exactRoute==null){exactRoute=route;NexusPhoneReview.save(routeReceipt,JSONObject().put("key",stateKey).put("answer",route))}
                }
                return NexusArtworkLattice.parse(proof.getString("velocity"),g.nativeCount)
            }
            val final=NexusArtworkLattice.solve(g,steps,initial,signal::throwIfCanceled,{state->
                NexusArtworkLattice.save(checkpoint,stateKey,state)
                progress("Coherent ${phase.label} · ${state.step}/$steps")
            },overviewVelocity={state,time->velocity(NexusArtworkLattice.Tile(0,0),state,time,true)}){at,state,time->velocity(at,state,time,false)}
            val fieldSha=NexusArtworkLattice.digest(final.values)
            val decodeKey=p.digest("$key/$sourceSha/$fieldSha/decoder")
            val decodedFile=File(root,"decoded-windows")
            val observed=RandomAccessFile(parent,"r").use{input->RandomAccessFile(decodedFile,"rw").use{spool->
                val journal=NexusCanvasWindowJournal(spool,tileBytes,decodeKey,signal::throwIfCanceled){i->require(i<g.tiles.size.toLong())}
                for(at in g.tiles){
                    signal.throwIfCanceled()
                    val rgba=NexusArtworkParentDetail.tile(input,width,height,at.x*g.px,at.y*g.py,tw,th,signal::throwIfCanceled)
                    val tileSha=hash(rgba);val state=NexusArtworkLattice.wire(g.slice(final.values,at))
                    val q=base(at,"decode").put("rgba",wire(rgba)).put("knowledge",regional).put("artworkConstruction",construction)
                        .put("artworkLattice",shapeRow("decode",state))
                    styleFrame?.let{q.put("artworkStyleRankFrame",it)}
                    q.getJSONObject("artworkParentStructure").put("sourceTileSha256",tileSha).put("sourceLatticeSha256",sourceSha)
                        .put("fieldLatticeSha256",fieldSha).put("fieldWireSha256",p.digest(state))
                    journal.next(q.toString()){
                        val (answer,proof)=nativeCall(q,at,"decode")
                        val pixels=decode(answer.getString("rgba"),tileBytes)
                        require(answer.getInt("width")==tw&&answer.getInt("height")==th&&proof.getBoolean("nativeDecodedProposal")&&proof.getString("outputSha256")==hash(pixels)&&
                            proof.getString("sourceTileSha256")==tileSha&&proof.getString("sourceLatticeSha256")==sourceSha&&proof.getString("fieldLatticeSha256")==fieldSha&&
                            proof.getString("fieldWireSha256")==p.digest(state)&&answer.getJSONObject("artworkLattice").getString("inputWireSha256")==p.digest(state))
                        styleFrame?.let{NexusArtworkStyleRank.verify(it,answer.getJSONObject("artworkStyleTransport"))}
                        pixels
                    }
                }
                require(journal.index==g.tiles.size.toLong())
                compose(g,width,height,phase==NexusArtworkPlan.Phase.MATERIAL_LIGHT,parent,finished,signal::throwIfCanceled){index,y,row->
                    spool.seek(index.toLong()*(tileBytes.toLong()+NexusCanvasWindowJournal.OVERHEAD)+NexusCanvasWindowJournal.OVERHEAD+y.toLong()*tw*4)
                    spool.readFully(row)
                }
            }}
            require(digest(parent,expected,signal::throwIfCanceled)==parentSha)
            val outputSha=digest(finished,expected,signal::throwIfCanceled)
            previous?.optJSONObject("proof")?.let{require(it.getString("candidateSha256")==outputSha){"E_INTEGRITY: recovered original structural candidate changed"}}
            val proof=observed.put("schema",SCHEMA).put("phase",phase.wire).put("parentRasterSha256",parentSha).put("candidateSha256",outputSha)
                .put("sourceLatticeSha256",sourceSha).put("wholeSourceLatentSha256",wholeDigest).put("actualWholeProjectionSha256",wholeProof.getString("projectionSha256"))
                .put("wholeProjection",PROJECTION).put("fieldLatticeSha256",fieldSha).put("frame",scope.getJSONArray("frame"))
                .put("visibleFrame",scope.getJSONArray("visibleFrame")).put("completedSteps",final.step).put("sourceWindows",g.tiles.size)
                .put("decodedWindows",g.tiles.size).put("localVelocityCallsThisRun",localCalls).put("wholeFrameVelocityCallsThisRun",globalCalls)
                .put("macroVelocity",NexusArtworkLattice.GLOBAL_BAND).put("sameStateAndTime",true).put("actualNativeSourceConditioning",true)
                .put("artisticAcceptance","unreviewed").also{row->
                    exactRoute?.let{row.put("specialistReceipt",it)}
                    directionProof?.let{row.put("actualCompleteDirection",it)}
                    styleFrame?.let{row.put("actualGlobalStyleRankWindows",g.tiles.size).put("styleFrameSha256",p.digest(it))}
                }
            saveRoute("shared",proof)
            finished.copyTo(target,overwrite=true)
            listOf(baseFile,checkpoint,wholeFile,decodedFile).forEach{it.delete()}
            return proof
        }catch(error:Exception){
            signal.throwIfCanceled();target.delete()
            if(previous?.optString("route")=="shared"||listOf("E_RESOURCE","E_BUDGET","E_INCONCLUSIVE","E_PENDING","E_UNAVAILABLE","memory","workspace","resident","allocation").none{error.message.orEmpty().contains(it)})throw error
            clearRoot(root);require(root.mkdirs());saveRoute("ordinary");return null
        }
    }

    private fun clearRoot(root:File){
        // Delete only our own private temporary files, never follow a
        // directory link or recurse through unexpected nested custody.
        if(root.canonicalFile!=root.absoluteFile||!root.isDirectory)return
        root.listFiles().orEmpty().forEach{if(it.canonicalFile==it.absoluteFile&&it.isFile)it.delete()}
        root.delete()
    }
    fun clear(dir:File){dir.listFiles().orEmpty().filter{it.isDirectory&&it.name.matches(Regex("$PREFIX[0-9a-f]{64}"))}.forEach(::clearRoot)}
}
