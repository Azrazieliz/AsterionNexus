package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import kotlin.math.*

/** A learned temporal detail pass, not an interpolation export. Native
 * clip encoding establishes the coherent low-frequency trajectory; all
 * spatial windows evolve at the same Heun time on one NCTHW latent. */
internal object NexusAnimationDetail {
    private val p=NexusCorpusProtocol
    private val lattice=NexusArtworkLattice
    private val store=NexusAnimationTakes
    internal const val SCHEMA="asterion.e04-shared-heun/1"
    data class Layout(val w:Int,val h:Int,val nativeW:Int,val nativeH:Int,val frames:Int,val grid:NexusArtworkLattice.Geometry){
        val stride=Math.multiplyExact(Math.multiplyExact(w,h),4)
        val sourceStride=Math.multiplyExact(Math.multiplyExact(nativeW,nativeH),4)
        val tileBytes=Math.multiplyExact(sourceStride,frames)
        val gridPixels=Math.multiplyExact(grid.frameW,grid.frameH)
        fun memory():Long=Math.addExact(grid.count.toLong()*36,gridPixels.toLong()*24+tileBytes.toLong()*16)
    }
    fun layout(native:JSONObject,w:Int,h:Int):Layout{
        val detail=native.optJSONObject("temporalDetail")?:error("This learned Animation edition predates temporal detail. Train the updated edition to enable expanded resolution.");require(detail.getString("schema")==SCHEMA)
        val a=detail.getJSONArray("latentShape");require(a.length()==5&&a.getInt(0)==1)
        val nw=native.getInt("width");val nh=native.getInt("height");val frames=native.getInt("frames")
        val tw=a.getInt(4);val th=a.getInt(3);require(nw%tw==0&&nh%th==0&&w>=nw&&h>=nh)
        val x=nw/tw;val y=nh/th
        val g=NexusArtworkLattice.Geometry((w.toLong()+x-1).div(x).toInt(),(h.toLong()+y-1).div(y).toInt(),Math.multiplyExact(a.getInt(1),a.getInt(2)),tw,th,x,y,true)
        return Layout(w,h,nw,nh,frames,g)
    }
    /** Actual coarse samples at the geometry addressed by this native tile.
     * The decoder's final unused temporal tail is padded, never published. */
    internal fun coarseTile(l:Layout,coarse:ByteArray,count:Int,tile:NexusArtworkLattice.Tile,cancel:()->Unit):ByteArray{
        require(count in 1..l.frames&&coarse.size==count*l.sourceStride)
        val out=ByteArray(l.tileBytes);val gx=tile.x*l.grid.px;val gy=tile.y*l.grid.py
        for(t in 0 until l.frames){val from=minOf(t,count-1)*l.sourceStride
            for(y in 0 until l.nativeH){cancel();val sy=((gy+y+.5)*l.nativeH/l.h-.5).coerceIn(0.0,(l.nativeH-1).toDouble());val y0=floor(sy).toInt();val y1=minOf(y0+1,l.nativeH-1);val dy=sy-y0
                for(x in 0 until l.nativeW){val sx=((gx+x+.5)*l.nativeW/l.w-.5).coerceIn(0.0,(l.nativeW-1).toDouble());val x0=floor(sx).toInt();val x1=minOf(x0+1,l.nativeW-1);val dx=sx-x0
                    for(c in 0..3){fun value(xx:Int,yy:Int)=coarse[from+(yy*l.nativeW+xx)*4+c].toInt() and 255
                        val a=value(x0,y0)*(1-dx)+value(x1,y0)*dx;val b=value(x0,y1)*(1-dx)+value(x1,y1)*dx
                        out[t*l.sourceStride+(y*l.nativeW+x)*4+c]=(a*(1-dy)+b*dy).roundToInt().coerceIn(0,255).toByte()}
                }
            }
        };return out
    }
    /** Preserve the already authored coarse scene and motion. The signed
     * temporal decoder contributes detail relative to its own downsampled
     * result, not a second unrelated composition. */
    internal fun preserveTrajectory(l:Layout,decoded:ByteArray,coarse:ByteArray,frame:Int,cancel:()->Unit):ByteArray{
        require(decoded.size==l.stride&&coarse.size>=Math.multiplyExact(frame+1,l.sourceStride))
        val nw=l.nativeW;val nh=l.nativeH;val means=LongArray(l.sourceStride);val counts=IntArray(nw*nh)
        for(y in 0 until l.h){cancel();val cy=(y.toLong()*nh/l.h).toInt();for(x in 0 until l.w){val cx=(x.toLong()*nw/l.w).toInt();val c=cy*nw+cx;counts[c]++;for(k in 0..3)means[c*4+k]+=(decoded[(y*l.w+x)*4+k].toInt() and 255).toLong()}}
        val at=frame*l.sourceStride;val residual=FloatArray(l.sourceStride){i->require(counts[i/4]>0);(coarse[at+i].toInt() and 255)-means[i].toFloat()/counts[i/4]}
        var opaque=true;for(i in 3 until l.sourceStride step 4)if((coarse[at+i].toInt() and 255)!=255){opaque=false;break}
        for(y in 0 until l.h){cancel();val sy=((y+.5)*nh/l.h-.5).coerceIn(0.0,(nh-1).toDouble());val y0=floor(sy).toInt();val y1=minOf(y0+1,nh-1);val dy=sy-y0
            for(x in 0 until l.w){val sx=((x+.5)*nw/l.w-.5).coerceIn(0.0,(nw-1).toDouble());val x0=floor(sx).toInt();val x1=minOf(x0+1,nw-1);val dx=sx-x0
                for(k in 0..3){val p=(y*l.w+x)*4+k;if(k==3&&opaque){decoded[p]=(-1).toByte();continue};fun value(xx:Int,yy:Int)=residual[(yy*nw+xx)*4+k]
                    val d=(value(x0,y0)*(1-dx)+value(x1,y0)*dx)*(1-dy)+(value(x0,y1)*(1-dx)+value(x1,y1)*dx)*dy
                    decoded[p]=((decoded[p].toInt() and 255)+d).roundToInt().coerceIn(0,255).toByte()}
            }
        };return decoded
    }
    /** Fine detail is a different temporal scale from coarse motion.
     * Match actual consecutive coarse planes in both directions. Only
     * those unambiguous corresponding cells can carry residual detail
     * across two native windows. The native output remains authoritative
     * when evidence is weak or the measured candidate regresses.
     * Retain at most one prior output and its coarse plane. */
    internal class Boundary {
        companion object { const val SCHEMA="e04.verified-coarse-reciprocal-seams/1" }
        private var previous:ByteArray?=null
        private var previousCoarse:ByteArray?=null
        fun clear(){previous=null;previousCoarse=null}
        data class Result(val pixels:ByteArray,val evidence:JSONObject?)
        internal data class Match(val x:Int,val y:Int,val loss:Int,val alternative:Int)
        private fun value(bytes:ByteArray,w:Int,x:Int,y:Int,k:Int)=bytes[(y*w+x)*4+k].toInt() and 255
        private fun loss(from:ByteArray,to:ByteArray,w:Int,h:Int,x:Int,y:Int,u:Int,v:Int):Int{
            if(x !in 1 until w-1||y !in 1 until h-1||u !in 1 until w-1||v !in 1 until h-1)return Int.MAX_VALUE
            var cost=0
            for(dy in -1..1)for(dx in -1..1){
                if(value(from,w,x+dx,y+dy,3)!=255||value(to,w,u+dx,v+dy,3)!=255)return Int.MAX_VALUE
                for(k in 0..2)cost+=abs(value(from,w,x+dx,y+dy,k)-value(to,w,u+dx,v+dy,k))
            }
            return cost
        }
        // Coarse-to-fine local search: work depends on actual plane extent
        // rather than exhaustively testing every candidate position.
        internal fun match(from:ByteArray,to:ByteArray,w:Int,h:Int,x:Int,y:Int):Match? {
            var u=x;var v=y
            var step=Integer.highestOneBit((minOf(w,h)/4).coerceAtLeast(1))
            var best=Int.MAX_VALUE;var alternative=Int.MAX_VALUE
            while(step>=1){
                var bx=u;var by=v;best=Int.MAX_VALUE;alternative=Int.MAX_VALUE
                for(dy in -1..1)for(dx in -1..1){
                    val a=u+dx*step;val b=v+dy*step;val score=loss(from,to,w,h,x,y,a,b)
                    if(score<best){alternative=best;best=score;bx=a;by=b}
                    else if(score<alternative)alternative=score
                }
                u=bx;v=by;step/=2
            }
            // Demand unique local support and actual photometric agreement.
            if(best==Int.MAX_VALUE||alternative==Int.MAX_VALUE||best>27*16||alternative<=best+maxOf(9,best/5))return null
            return Match(u,v,best,alternative)
        }
        private data class Metric(val squared:Long,val energy:Long,val samples:Long)
        fun apply(l:Layout,decoded:ByteArray,coarse:ByteArray,frame:Int,count:Int,check:()->Unit):Result{
            val current=coarse.copyOfRange(frame*l.sourceStride,(frame+1)*l.sourceStride)
            val old=previous;val oldCoarse=previousCoarse
            val free=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
            // Native latent/tile decoding is still live. Yield this optional
            // continuity correction under real execution-memory pressure. The job retries
            // rather than changing already committed frame behavior on recovery.
            val supported=free>3L*l.stride+2L*l.sourceStride
            if(!supported)throw NexusResidentBudget.MemoryPressure()
            var output=decoded;var evidence:JSONObject?=null
            if(frame<2&&old!=null&&oldCoarse!=null&&old.size==l.stride&&oldCoarse.size==l.sourceStride){
                val nw=l.nativeW;val nh=l.nativeH;val cells=nw*nh
                val dx=IntArray(cells);val dy=IntArray(cells);val valid=BooleanArray(cells);var matches=0
                for(y in 1 until nh-1){check();for(x in 1 until nw-1){
                    val forward=match(current,oldCoarse,nw,nh,x,y)?:continue
                    val reverse=match(oldCoarse,current,nw,nh,forward.x,forward.y)?:continue
                    if(reverse.x!=x||reverse.y!=y)continue
                    val index=y*nw+x;valid[index]=true;dx[index]=forward.x-x;dy[index]=forward.y-y;matches++
                }}
                if(matches>0){
                    val candidate=decoded.copyOf()
                    fun visit(bytes:ByteArray,modify:Boolean):Metric{
                        var square=0L;var energy=0L;var samples=0L
                        for(y in 0 until l.h){check();val cy=(y.toLong()*nh/l.h).toInt()
                            for(x in 0 until l.w){
                                val cx=(x.toLong()*nw/l.w).toInt();val cell=cy*nw+cx
                                if(!valid[cell])continue
                                val ox=x+(dx[cell].toDouble()*l.w/nw).roundToInt()
                                val oy=y+(dy[cell].toDouble()*l.h/nh).roundToInt()
                                if(ox !in 0 until l.w||oy !in 0 until l.h)continue
                                val pixel=(y*l.w+x)*4;val prior=(oy*l.w+ox)*4
                                if((bytes[pixel+3].toInt() and 255)!=255||(old[prior+3].toInt() and 255)!=255)continue
                                val previousCell=((cy+dy[cell])*nw+cx+dx[cell])*4
                                for(k in 0..2){
                                    val base=current[cell*4+k].toInt() and 255
                                    val residual=(bytes[pixel+k].toInt() and 255)-base
                                    val target=(old[prior+k].toInt() and 255)-(oldCoarse[previousCell+k].toInt() and 255)
                                    if(modify){
                                        val strength=if(frame==0).5 else .25
                                        bytes[pixel+k]=(base+residual+(target-residual)*strength).roundToInt().coerceIn(0,255).toByte()
                                    }else{
                                        val delta=residual-target
                                        square=Math.addExact(square,delta.toLong()*delta);energy=Math.addExact(energy,abs(residual).toLong());samples++
                                    }
                                }
                            }
                        }
                        return Metric(square,energy,samples)
                    }
                    val before=visit(decoded,false);visit(candidate,true)
                    // Re-anchor the actual coarse scene after residual
                    // transport. Measure the emitted candidate, not an
                    // intermediate delta that never reaches the movie.
                    val adjusted=preserveTrajectory(l,candidate,coarse,frame,check)
                    val after=visit(adjusted,false)
                    val accepted=before.samples>0&&after.samples==before.samples&&after.squared<before.squared&&
                        after.energy.toDouble()>=before.energy.toDouble()*0.9
                    if(accepted)output=adjusted
                    evidence=JSONObject().put("schema",SCHEMA).put("windowFrame",frame).put("reciprocalCells",matches)
                        .put("comparedSamples",before.samples).put("residualLossBefore",before.squared)
                        .put("residualLossProposed",after.squared).put("residualLossEmitted",if(accepted)after.squared else before.squared)
                        .put("detailEnergyBefore",before.energy).put("detailEnergyProposed",after.energy).put("accepted",accepted)
                        .put("identityOrHiddenSurfaceEstablished",false)
                }
            }
            // Only beginning corrections and the exact terminal emitted
            // frame enter the next comparison; no duplicate movie bank.
            if(frame<2||frame==count-1){previous=output;previousCoarse=current}else clear()
            return Result(output,evidence)
        }
    }

    /** A single window is resumable. Exact coarse bytes, Knowledge scene,
     * target extent and producer pin are bound to every latent checkpoint. */
    fun render(l:Layout,base:File,coarse:ByteArray,count:Int,instruction:String,construction:JSONObject?,producer:String,seed:String,steps:Int,
               signal:CancellationSignal,invoke:(JSONObject)->JSONObject,report:(String)->Unit,emit:(ByteArray)->Unit):JSONObject=
        render(l,base,coarse,count,instruction,construction,producer,seed,steps,signal,invoke,report,emit,null)
    fun render(l:Layout,base:File,coarse:ByteArray,count:Int,instruction:String,construction:JSONObject?,producer:String,seed:String,steps:Int,
               signal:CancellationSignal,invoke:(JSONObject)->JSONObject,report:(String)->Unit,emit:(ByteArray)->Unit,boundary:Boundary?):JSONObject{
        require(count in 1..l.frames&&coarse.size==count*l.sourceStride&&steps>0&&p.sha.matches(producer)&&p.sha.matches(seed))
        require(l.memory()<Runtime.getRuntime().maxMemory()/2){"The selected temporal-detail resolution exceeds available working memory"}
        val grid=l.grid;val identity=p.digest(JSONObject().put("schema",SCHEMA).put("producer",producer).put("coarse",NexusAnimationSequence.sha(coarse)).put("count",count)
            .put("target",JSONArray(listOf(l.w,l.h))).put("instruction",instruction).put("construction",construction).put("seed",seed).put("steps",steps))
        val folder=store.directory(store.directory(base,"temporal-detail"),identity);val stateFile=File(folder,"state")
        fun check(){signal.throwIfCanceled()}
        fun call(mode:String,q:JSONObject):JSONObject=invoke(q.put("mode",mode)).also{require(it.getString("detailSchema")==SCHEMA)}
        // Rectified flow was trained from noise at zero toward actual clips
        // at one. Begin on the same trajectory, using the acquired codec for
        // the actual coarse clip and a shared reproducible spatial noise field.
        val start=(steps.toLong()*3/4).toInt();val time=start.toFloat()/steps
        var state=lattice.read(stateFile,identity,grid,steps)?.takeIf{it.step>=start}
        if(state==null){
            report("Encoding the actual moving-image detail windows")
            val clean=lattice.field(grid,FloatArray(grid.count),0f,::check){tile,_,_->
                val bytes=coarseTile(l,coarse,count,tile,::check)
                val row=call("detail-encode",JSONObject().put("rgba",NexusAnimationSequence.hex(bytes)))
                require(row.getString("sourceSha256")==NexusAnimationSequence.sha(bytes))
                lattice.parse(row.getString("latentWire"),grid.nativeCount)
            }
            val noise=lattice.noise(grid,seed,::check)
            val initial=FloatArray(grid.count){i->time*clean[i]+(1f-time)*noise[i]}
            state=NexusArtworkLattice.State(start,initial);lattice.save(stateFile,identity,state)
        }
        val solved=lattice.solve(grid,steps,checkNotNull(state),::check,{next->lattice.save(stateFile,identity,next);report("Refining shared temporal detail · ${next.step}/$steps")}){_,local,t->
            val wire=lattice.wire(local);val query=JSONObject().put("instruction",instruction).put("state",wire).put("time",t.toDouble())
            construction?.let{query.put("animationConstruction",it)}
            val row=call("detail-velocity",query)
            require(row.getDouble("time").toFloat()==t&&row.getString("inputWireSha256")==NexusAnimationSequence.sha(p.utf8(wire)))
            lattice.parse(row.getString("latentWire"),grid.nativeCount)
        }
        // Cache each native decoded temporal tile on disk, then merge one
        // output frame at a time. Full-resolution video never occupies RAM.
        val tiles=grid.tiles.map{tile->
            check();val wire=lattice.wire(grid.slice(solved.values,tile));val key=p.digest(identity+"/${tile.x}/${tile.y}/"+NexusAnimationSequence.sha(p.utf8(wire)))
            val index=File(folder,key+".sha");val bytesFile=File(folder,key+".rgba")
            val prior=if(index.isFile&&index.length()==64L&&bytesFile.isFile&&bytesFile.length()==l.tileBytes.toLong())index.readText()else ""
            if(!p.sha.matches(prior)||NexusAnimationSequence.sha(bytesFile.readBytes())!=prior){
                require(NexusPhoneBudget.spendable(folder)>l.tileBytes.toLong()+l.stride){"Insufficient storage for the next native detail tile"}
                val row=call("detail-decode",JSONObject().put("state",wire));require(row.getString("inputWireSha256")==NexusAnimationSequence.sha(p.utf8(wire)))
                val bytes=NexusAnimationSequence.unpack(row.getString("orderedRgba"),l.tileBytes);val digest=NexusAnimationSequence.sha(bytes);require(digest==row.getString("sha256"))
                store.write(bytesFile,bytes);store.write(index,p.utf8(digest))
            }
            tile to bytesFile
        }.toMap()
        val seams=JSONArray()
        for(t in 0 until count){
            check();val frame=lattice.decode(grid,solved.values,::check){tile,_->
                java.io.RandomAccessFile(tiles.getValue(tile),"r").use{f->f.seek(t.toLong()*l.sourceStride);ByteArray(l.sourceStride).also(f::readFully)}
            }
            val out=if(l.w==grid.frameW&&l.h==grid.frameH)frame else ByteArray(l.stride).also{raw->for(y in 0 until l.h)frame.copyInto(raw,y*l.w*4,y*grid.frameW*4,y*grid.frameW*4+l.w*4)}
            val native=preserveTrajectory(l,out,coarse,t,::check)
            val result=boundary?.apply(l,native,coarse,t,count,::check)
            result?.evidence?.let{seams.put(it)}
            emit(result?.pixels?:native)
        }
        // Completed native integration is the durable checkpoint. Decoded
        // tile bytes are a disposable cache; never accumulate a second raw
        // copy of a multi-minute movie beside its retained picture stream.
        for(file in tiles.values){check();if(file.canonicalFile==file){file.delete();File(file.parentFile,file.nameWithoutExtension+".sha").delete()}}
        return JSONObject().put("schema",SCHEMA).put("state",lattice.digest(solved.values)).put("source",NexusAnimationSequence.sha(coarse)).put("width",l.w).put("height",l.h)
            .put("tiles",tiles.size).put("refinementStart",start).put("steps",steps).put("frames",count).put("coarseTrajectoryPreserved",true).put("artisticAcceptance",false)
            .apply{if(boundary!=null)put("temporalBoundaryEvidence",seams)}
    }
}
