package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.*

/** An optional composition of the actual learned texture candidate, after
 * native-window compositing. It contributes only the candidate's fine-band
 * residual relative to the same alpha-aware area/bilinear projection used
 * in texture acquisition. No procedural texture or missing image content is
 * invented. The parent and unanchored candidate remain independent results. */
internal object NexusArtworkTextureResidual {
    private val linear=DoubleArray(256){i->val v=i/255.0;if(v<=.04045)v/12.92 else ((v+.055)/1.055).pow(2.4)}
    private fun encoded(v:Double):Double {val x=v.coerceIn(0.0,1.0);return 255*(if(x<=.0031308)12.92*x else 1.055*x.pow(1/2.4)-.055)}
    private fun code(bytes:ByteArray,at:Int)=bytes[at].toInt() and 255
    private fun decode(bytes:ByteArray,at:Int)=linear[code(bytes,at)]
    private fun divCeil(n:Int,d:Int)=n/d+if(n%d==0)0 else 1
    private data class Position(val a:Int,val z:Int,val f:Double)
    private fun position(p:Int,scale:Int,n:Int):Position{
        val v=((p+.5)/scale-.5).coerceIn(0.0,n-1.0);val a=v.toInt();return Position(a,min(n-1,a+1),v-a)
    }
    /** Independent sequential coarse reader; only two reduced scanlines are
     * resident. Raw pixels are read once per local stream, not reacquired or
     * decoded from the Library again. */
    private class Projection(file:File,private val w:Int,private val h:Int,private val scale:Int):AutoCloseable{
        private val input=DataInputStream(file.inputStream().buffered(131072))
        private val raw=ByteArray(Math.multiplyExact(w,4));private val lw=divCeil(w,scale);private val lh=divCeil(h,scale)
        private var current=DoubleArray(Math.multiplyExact(lw,4));private var next=DoubleArray(current.size)
        private var currentId=-1;private var nextId=-1;private var readId=0
        private val horizontal=Array(w){position(it,scale,lw)}
        private lateinit var row:Position
        private fun reduce(id:Int,target:DoubleArray,cancel:()->Unit){
            check(id==readId);readId++;target.fill(0.0)
            val begin=Math.multiplyExact(id,scale);val rows=min(scale,h-begin)
            repeat(rows){cancel();input.readFully(raw)
                for(x in 0 until w){val at=x*4;val p=(x/scale)*4;val a=code(raw,at+3)/255.0
                    target[p+3]+=a;for(c in 0..2)target[p+c]+=decode(raw,at+c)*a
                }
            }
            for(x in 0 until lw){val p=x*4;val count=rows.toLong()*min(scale,w-x*scale)
                for(c in 0..3)target[p+c]/=count.toDouble()
            }
        }
        fun start(y:Int,cancel:()->Unit){
            row=position(y,scale,lh)
            if(currentId!=row.a){
                if(nextId==row.a){val tmp=current;current=next;next=tmp;nextId=-1}else reduce(row.a,current,cancel)
                currentId=row.a
            }
            if(row.z!=row.a&&nextId!=row.z){reduce(row.z,next,cancel);nextId=row.z}
        }
        /** premultiplied linear-light RGB and alpha, in the same interpolation
         * order as actual native texture conditioning. */
        fun at(x:Int,out:DoubleArray){
            val horizontal=horizontal[x];val a=horizontal.a*4;val z=horizontal.z*4
            val dx=horizontal.f;val dy=row.f;val other=if(row.z==row.a)current else next
            val aa=(1-dx)*(1-dy);val za=dx*(1-dy);val az=(1-dx)*dy;val zz=dx*dy
            for(c in 0..3)out[c]=current[a+c]*aa+current[z+c]*za+other[a+c]*az+other[z+c]*zz
        }
        override fun close(){input.close()}
    }
    private fun sumAt(values:DoubleArray,indices:IntArray,n:Int,channel:Int,shift:Double):Double{
        var sum=0.0;for(i in 0 until n)sum+=(values[indices[i]*3+channel]+shift).coerceIn(0.0,255.0);return sum
    }
    /** Solve the closest integer encoded-channel projection with exact group
     * sum. All members of a group have identical actual parent alpha, hence
     * this preserves the original premultiplied encoded color sum exactly.
     * Saturation is handled before rounding, not patched by a random pixel. */
    private fun conserve(parent:Array<ByteArray>,output:Array<ByteArray>,desired:DoubleArray,indices:IntArray,n:Int,channel:Int,w:Int,centered:DoubleArray){
        var total=0L;var ideal=0.0;var differs=false
        for(i in 0 until n){val p=indices[i];val old=code(parent[p/w],p%w*4+channel);val wanted=desired[p*3+channel]
            total+=old;ideal+=wanted;if(wanted.roundToInt()!=old)differs=true
        }
        if(!differs)return
        var shift=(total-ideal)/n
        if(abs(sumAt(desired,indices,n,channel,shift)-total)>1e-8){
            // Only a saturated group needs the monotone bounded solve.
            var lo=-255.0;var hi=255.0
            repeat(40){val mid=(lo+hi)*.5;if(sumAt(desired,indices,n,channel,mid)<total)lo=mid else hi=mid}
            shift=(lo+hi)*.5
        }
        var actual=0L
        for(i in 0 until n){val p=indices[i];val value=(desired[p*3+channel]+shift).coerceIn(0.0,255.0)
            centered[i]=value;val rounded=value.roundToInt();output[p/w][p%w*4+channel]=rounded.toByte();actual+=rounded
        }
        // The centered continuous solution already has the desired sum, so
        // integer rounding leaves at most a small per-member correction.
        // Pick the least squared-error incremental correction deterministically.
        var remaining=total-actual
        val step=if(remaining>0)1 else -1
        fun old(i:Int):Int{val p=indices[i];return code(output[p/w],p%w*4+channel)}
        fun available(i:Int)=(old(i)+step) in 0..255
        fun cost(i:Int)=2*step*(old(i)-centered[i])+1
        // Ordinary factor-2/3 cells are cheaper with a direct scan. Larger
        // authored reduction factors use a marginal-cost heap rather than
        // quadratic repeated scans; this threshold chooses an algorithm,
        // never caps source or output size.
        val heap=if(n>32&&remaining!=0L)java.util.PriorityQueue<Int>(Comparator{a,z->
            val order=cost(a).compareTo(cost(z));if(order==0)a.compareTo(z)else order
        }).also{q->for(i in 0 until n)if(available(i))q.add(i)}else null
        while(remaining!=0L){
            val best=if(heap!=null)heap.poll()?:-1 else{
                var index=-1;var least=Double.POSITIVE_INFINITY
                for(i in 0 until n)if(available(i)){val value=cost(i);if(value<least){index=i;least=value}}
                index
            }
            check(best>=0){"No exact integer coarse color correction"}
            val p=indices[best];val at=p%w*4+channel;output[p/w][at]=(old(best)+step).toByte();remaining-=step
            if(heap!=null&&available(best))heap.add(best)
        }
    }
    /** The optional anchored candidate conserves the parent's actual alpha
     * and per-cell alpha-weighted RGB code sums exactly. Linear-light area
     * color is independently checked after quantization: if a cell exceeds
     * a measured one-code interval, that cell remains byte-identical parent.
     * This is a technical anchor, not an aesthetic acceptance criterion. */
    fun compose(parent:File,candidate:File,output:File,w:Int,h:Int,scale:Int,cancel:()->Unit={}):JSONObject{
        require(w>0&&h>0&&scale>=2)
        val bytes=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),4L)
        require(parent.isFile&&candidate.isFile&&parent.length()==bytes&&candidate.length()==bytes&&
            parent.canonicalFile!=candidate.canonicalFile&&output.canonicalFile!=parent.canonicalFile&&output.canonicalFile!=candidate.canonicalFile)
        val maxRows=min(h,scale);val rowBytes=Math.multiplyExact(w,4);val blockPixels=Math.multiplyExact(w,maxRows)
        val cellPixels=Math.multiplyExact(min(w,scale),maxRows)
        val estimated=Math.addExact(Math.multiplyExact(blockPixels.toLong(),36L),Math.addExact(Math.multiplyExact(w.toLong(),192L),Math.multiplyExact(cellPixels.toLong(),if(cellPixels>32)64L else 12L)))
        val heap=Runtime.getRuntime();require(estimated<heap.maxMemory()-(heap.totalMemory()-heap.freeMemory())){"Not enough actual memory for texture residual composition"}
        val parentRows=Array(maxRows){ByteArray(rowBytes)};val candidateRows=Array(maxRows){ByteArray(rowBytes)}
        val outputRows=Array(maxRows){ByteArray(rowBytes)};val desired=DoubleArray(Math.multiplyExact(blockPixels,3))
        val group=IntArray(cellPixels);val centered=DoubleArray(cellPixels);val localP=DoubleArray(4);val localC=DoubleArray(4)
        val present=IntArray(256);val usedAlpha=IntArray(min(256,cellPixels));var compared=0L;var changed=0L;var cells=0L;var restored=0L;var weightSum=0.0
        var peakLinearError=0.0;var peakLinearAllowance=0.0
        Projection(parent,w,h,scale).use{pp->Projection(candidate,w,h,scale).use{cp->
            DataInputStream(parent.inputStream().buffered(131072)).use{pin->DataInputStream(candidate.inputStream().buffered(131072)).use{cin->
                FileOutputStream(output).buffered(131072).use{out->
                    for(by in 0 until h step scale){cancel();val rows=min(scale,h-by)
                        for(y in 0 until rows){pin.readFully(parentRows[y]);cin.readFully(candidateRows[y]);parentRows[y].copyInto(outputRows[y])
                            pp.start(by+y,cancel);cp.start(by+y,cancel)
                            for(x in 0 until w){val at=x*4;val p=(y*w+x)*3
                                val pa=code(parentRows[y],at+3)/255.0;val ca=code(candidateRows[y],at+3)/255.0
                                if(pa==0.0||ca==0.0){for(c in 0..2)desired[p+c]=code(parentRows[y],at+c).toDouble();continue}
                                pp.at(x,localP);cp.at(x,localC)
                                var disagreement=abs(localP[3]-localC[3]);var localResolution=0.0
                                for(c in 0..2){disagreement=max(disagreement,abs(localP[c]-localC[c]))
                                    localResolution=max(localResolution,abs(decode(parentRows[y],at+c)*pa-localP[c]))}
                                val scaleEvidence=localResolution+2.0/255.0
                                val ratio=disagreement/scaleEvidence
                                val agreement=min(pa,ca)/max(pa,ca)/(1+ratio*ratio)
                                compared++;weightSum+=agreement
                                for(c in 0..2){val original=decode(parentRows[y],at+c);val prediction=decode(candidateRows[y],at+c)
                                    val coarseP=if(localP[3]>0)localP[c]/localP[3] else original
                                    val coarseC=if(localC[3]>0)localC[c]/localC[3] else prediction
                                    val detail=(prediction-coarseC)-(original-coarseP)
                                    desired[p+c]=if(detail==0.0)code(parentRows[y],at+c).toDouble() else encoded(original+agreement*detail)
                                }
                            }
                        }
                        for(bx in 0 until w step scale){val right=min(w,bx+scale);cells++;var used=0
                            // Only actual overlapping visible support can
                            // participate, and touch only alpha groups present
                            // in this cell (normally one opaque group).
                            for(y in 0 until rows)for(x in bx until right){val at=x*4+3;val a=code(parentRows[y],at)
                                if(a==0||code(candidateRows[y],at)==0)continue
                                if(present[a]==0)usedAlpha[used++]=a;present[a]++
                            }
                            for(i in 0 until used){val a=usedAlpha[i];val count=present[a];present[a]=0;if(count<2)continue
                                var n=0
                                for(y in 0 until rows)for(x in bx until right){val at=x*4+3
                                    if(code(parentRows[y],at)==a&&code(candidateRows[y],at)>0)group[n++]=y*w+x
                                }
                                check(n==count)
                                for(c in 0..2)conserve(parentRows,outputRows,desired,group,n,c,w,centered)
                            }
                            // Reopen actual quantized cell statistics. Preserve
                            // encoded alpha-weighted sums exactly, and reject
                            // only this optional residual cell if its actual
                            // linear-light area difference exceeds one code
                            // quantization interval averaged over coverage.
                            var valid=true;var cellError=0.0;var cellAllowance=0.0
                            for(c in 0..2){var oldSum=0L;var newSum=0L;var error=0.0;var allowance=0.0;var alphaMass=0.0
                                for(y in 0 until rows)for(x in bx until right){val at=x*4;val alpha=code(parentRows[y],at+3)
                                    check(code(outputRows[y],at+3)==alpha)
                                    val old=code(parentRows[y],at+c);val new=code(outputRows[y],at+c)
                                    oldSum+=alpha.toLong()*old;newSum+=alpha.toLong()*new
                                    val a=alpha/255.0;alphaMass+=a;error+=a*(linear[new]-linear[old])
                                    val interval=max(linear[min(255,old+1)]-linear[old],linear[old]-linear[max(0,old-1)])
                                    allowance+=a*interval
                                }
                                check(oldSum==newSum){"Encoded coarse anchor changed"}
                                if(alphaMass>0){cellError=max(cellError,abs(error)/alphaMass);cellAllowance=max(cellAllowance,allowance/alphaMass)}
                                if(abs(error)>allowance+1e-12)valid=false
                            }
                            if(!valid){restored++;for(y in 0 until rows){val a=bx*4;val z=right*4;parentRows[y].copyInto(outputRows[y],a,a,z)}}
                            else{peakLinearError=max(peakLinearError,cellError);peakLinearAllowance=max(peakLinearAllowance,cellAllowance)}
                            for(y in 0 until rows)for(x in bx until right){val at=x*4;if(parentRows[y][at]!=outputRows[y][at]||parentRows[y][at+1]!=outputRows[y][at+1]||parentRows[y][at+2]!=outputRows[y][at+2])changed++}
                        }
                        for(y in 0 until rows)out.write(outputRows[y])
                    }
                    check(pin.read()==-1&&cin.read()==-1)
                }
            }}
        }}
        check(output.length()==bytes)
        return JSONObject().put("schema","nexus.artwork-texture-residual-anchor/1").put("width",w).put("height",h).put("scale",scale)
            .put("comparedVisiblePixels",compared).put("changedPixels",changed).put("coarseCells",cells).put("restoredPhysicalCells",restored)
            .put("meanCandidateAgreement",if(compared>0)weightSum/compared else JSONObject.NULL)
            .put("alphaPreservedExactly",true).put("premultipliedEncodedCoarseSumsPreservedExactly",true)
            .put("maximumObservedLinearCoarseError",peakLinearError).put("maximumObservedOneCodeAllowance",peakLinearAllowance)
            .put("artisticAcceptance","unreviewed")
    }

    const val COOPERATION="nexus.artwork-local-learned-texture-cooperation/1"
    data class Source(val route:String,val file:File,val sha:String)
    private data class Area(val x:Int,val y:Int,val w:Int,val h:Int)
    private fun readArea(input:RandomAccessFile,imageWidth:Int,area:Area,cancel:()->Unit):Array<ByteArray> =
        Array(area.h){row->cancel();input.seek(((area.y+row).toLong()*imageWidth+area.x)*4);ByteArray(area.w*4).also(input::readFully)}
    private fun writeArea(output:RandomAccessFile,imageWidth:Int,area:Area,rows:Array<ByteArray>,cancel:()->Unit){
        for(y in rows.indices){cancel();output.seek(((area.y+y).toLong()*imageWidth+area.x)*4);output.write(rows[y])}
    }
    private fun sha(file:File,cancel:()->Unit):String{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(131072).use{input->val bytes=ByteArray(131072);while(true){cancel();val n=input.read(bytes);if(n<0)break;if(n>0)digest.update(bytes,0,n)}}
        return NexusCorpusProtocol.hex(digest.digest())
    }
    private fun localEvidence(rows:Array<ByteArray>,width:Int,fit:Boolean):JSONObject?{
        val height=rows.size;val horizontal=width>=height
        val size=if(horizontal)width else height;val split=size/2
        // The fit and held-out stencil interiors are disjoint, including
        // their two-pixel directional support. No same-pixel pseudo holdout.
        val from=if(fit)0 else split;val to=if(fit)split else size
        val w=if(horizontal)to-from else width;val h=if(horizontal)height else to-from
        if(w<5||h<5)return null
        val evidence=NexusArtworkTextureEvidence(w,h,BooleanArray(w),BooleanArray(h));val row=ByteArray(w*4)
        for(y in 0 until h){if(horizontal){rows[y].copyInto(row,0,from*4,to*4);evidence.append(row)}else evidence.append(rows[from+y])}
        return evidence.receipt().takeIf{it.optDouble("visibleDirectionWeight",0.0)>0.0}
    }
    private fun eligible(old:JSONObject?,next:JSONObject?):Boolean = NexusArtworkTextureEvidence.compare(old,next)==true
    private fun noLoss(old:JSONObject?,next:JSONObject?):Boolean = old!=null&&next!=null&&
        NexusArtworkTextureEvidence.compare(old,next)!=false&&
        abs(old.optDouble("visibleDirectionWeight")-next.optDouble("visibleDirectionWeight"))<=old.optDouble("visibleDirectionWeight")*.01

    /** Local cooperation between distinct *already generated and anchored*
     * specialist candidates. No extra generator call, enhancement stencil,
     * interpolation of absent details or synthetic target. Full source
     * resolution is scanned in bounded, scale-aligned work windows. A local
     * candidate must win fit evidence and not conflict with any same-support
     * competitor on the independently withheld half. A separate complete
     * final raster admission still belongs to the ordinary five-pass studio. */
    fun cooperate(parent:Source,alternatives:List<Source>,output:File,width:Int,height:Int,scale:Int,cancel:()->Unit={}):JSONObject?{
        require(width>0&&height>0&&scale>=2&&alternatives.size>=2)
        val sources=listOf(parent)+alternatives
        val size=Math.multiplyExact(Math.multiplyExact(width.toLong(),height.toLong()),4L)
        require(sources.map{it.file.canonicalFile}.distinct().size==sources.size&&output.canonicalFile !in sources.map{it.file.canonicalFile})
        require(sources.all{it.file.isFile&&it.file.canonicalFile==it.file.absoluteFile&&it.file.length()==size&&NexusCorpusProtocol.sha.matches(it.sha)})
        if(alternatives.map{it.sha}.distinct().size<2||alternatives.any{it.sha==parent.sha})return null
        for(source in sources)require(sha(source.file,cancel)==source.sha){"Exact learned cooperation source changed"}
        // A processing window, never an output or source-size limit. Its
        // scale is derived from the signed coarse anchor and actual 5-pixel
        // evidence, with extents further reduced by the real heap grant.
        val memory=Runtime.getRuntime().let{it.maxMemory()-(it.totalMemory()-it.freeMemory())}
        val sideCells=max(8,((40L+scale-1)/scale).toInt());val side=Math.multiplyExact(sideCells.toLong(),scale.toLong())
        val tileW=min(width.toLong(),side).toInt();val tileH=min(height.toLong(),side).toInt()
        val required=try{Math.multiplyExact(Math.multiplyExact(tileW.toLong(),tileH.toLong()),(alternatives.size.toLong()+4)*32)}catch(_:ArithmeticException){return null}
        if(required>memory/4)return null
        val readers=mutableListOf<RandomAccessFile>();val adopted=LongArray(alternatives.size);val changed=LongArray(alternatives.size)
        var retained=0L;var boundaries=0L;var observed=0L;var splits=0L
        try{for(source in sources)readers.add(RandomAccessFile(source.file,"r"));RandomAccessFile(output,"rw").use{out->out.setLength(size)
            fun render(area:Area):Boolean{
                val base=readArea(readers[0],width,area,cancel)
                val candidates=alternatives.indices.map{readArea(readers[it+1],width,area,cancel)}
                // Every source was independently anchored against this very
                // parent. Recheck exact actual coverage even before choosing.
                for(candidate in candidates)for(y in 0 until area.h)for(x in 0 until area.w)require(candidate[y][4*x+3]==base[y][4*x+3]){"Learned detail coverage changed"}
                val fitBase=localEvidence(base,area.w,true);val fit=candidates.map{localEvidence(it,area.w,true)}
                val allowed=alternatives.indices.filter{a->eligible(fitBase,fit[a])&&fit.indices.all{z->z==a||noLoss(fit[z],fit[a])}}
                val choice=allowed.maxWithOrNull(compareBy<Int>{fit[it]!!.getDouble("coherentFineGradient")}.thenBy{-it})?:return false
                val heldBase=localEvidence(base,area.w,false);val held=candidates.map{localEvidence(it,area.w,false)}
                if(!eligible(heldBase,held[choice])||held.indices.any{it!=choice&&!noLoss(held[it],held[choice])})return false
                val candidate=candidates[choice];val result=Array(area.h){base[it].clone()}
                val desired=DoubleArray(Math.multiplyExact(Math.multiplyExact(area.w,area.h),3));val cap=Math.multiplyExact(min(area.w,scale),min(area.h,scale))
                val group=IntArray(cap);val centered=DoubleArray(cap);val alphaCounts=IntArray(256)
                var localChanged=0L;var localBoundary=0L
                for(by in 0 until area.h step scale)for(bx in 0 until area.w step scale){cancel()
                    val right=min(area.w,bx+scale);val bottom=min(area.h,by+scale)
                    // The entire outer anchor cell is the original parent.
                    // No two conflicting learned fields directly touch.
                    // The next cell uses exact integer-conserving half
                    // transfer; every interior cell keeps the learned bytes.
                    val left=if(area.x==0)Int.MAX_VALUE else bx/scale
                    val top=if(area.y==0)Int.MAX_VALUE else by/scale
                    val lastX=if(area.x+area.w==width)Int.MAX_VALUE else (area.w-right)/scale
                    val lastY=if(area.y+area.h==height)Int.MAX_VALUE else (area.h-bottom)/scale
                    val distance=minOf(left,top,lastX,lastY);val amount=when(distance){0->0.0;1->0.5;else->1.0}
                    if(amount==0.0){localBoundary++;continue}
                    alphaCounts.fill(0)
                    for(y in by until bottom)for(x in bx until right){val at=x*4;val a=code(base[y],at+3);if(a==0)continue;alphaCounts[a]++
                        for(c in 0..2)desired[(y*area.w+x)*3+c]=code(base[y],at+c)+amount*(code(candidate[y],at+c)-code(base[y],at+c))}
                    for(a in 1..255){if(alphaCounts[a]<2)continue
                        var n=0;for(y in by until bottom)for(x in bx until right)if(code(base[y],4*x+3)==a)group[n++]=y*area.w+x
                        check(n==alphaCounts[a]);for(c in 0..2)conserve(base,result,desired,group,n,c,area.w,centered)
                    }
                    var valid=true
                    for(c in 0..2){var oldSum=0L;var newSum=0L;var error=0.0;var allowance=0.0
                        for(y in by until bottom)for(x in bx until right){val at=x*4;val alpha=code(base[y],at+3);val old=code(base[y],at+c);val new=code(result[y],at+c)
                            check(code(result[y],at+3)==alpha);oldSum+=alpha.toLong()*old;newSum+=alpha.toLong()*new
                            val a=alpha/255.0;error+=a*(linear[new]-linear[old]);allowance+=a*max(linear[min(255,old+1)]-linear[old],linear[old]-linear[max(0,old-1)])}
                        check(oldSum==newSum){"Cooperative coarse color anchor changed"};if(abs(error)>allowance+1e-12)valid=false
                    }
                    if(!valid)for(y in by until bottom)base[y].copyInto(result[y],bx*4,bx*4,right*4)
                    for(y in by until bottom)for(x in bx until right){val at=x*4;if((0..2).any{base[y][at+it]!=result[y][at+it]})localChanged++}
                }
                // Independently inspect the actual quantised cooperative
                // result including transition pixels, not the preblend arm.
                val actualFit=localEvidence(result,area.w,true);val actualHeld=localEvidence(result,area.w,false)
                if(localChanged==0L||!eligible(fitBase,actualFit)||!eligible(heldBase,actualHeld))return false
                writeArea(out,width,area,result,cancel)
                adopted[choice]++;changed[choice]+=localChanged;boundaries+=localBoundary;observed+=area.w.toLong()*area.h
                return true
            }
            fun visit(area:Area){cancel();if(render(area))return
                // Divergent or weak regional evidence can refine its spatial
                // allocation rather than choosing an unrelated global arm.
                // Children end at an actual parent coarse-cell boundary.
                val splitWidth=area.w>=area.h;val extent=if(splitWidth)area.w else area.h
                val cut=(extent/2/scale)*scale;val minimum=max(10L,scale*4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                if(cut>=minimum&&extent-cut>=minimum){splits++
                    if(splitWidth){visit(Area(area.x,area.y,cut,area.h));visit(Area(area.x+cut,area.y,area.w-cut,area.h))}
                    else{visit(Area(area.x,area.y,area.w,cut));visit(Area(area.x,area.y+cut,area.w,area.h-cut))}
                }else{writeArea(out,width,area,readArea(readers[0],width,area,cancel),cancel);retained+=area.w.toLong()*area.h}
            }
            var y=0;while(y<height){val h=min(tileH,height-y);var x=0;while(x<width){val w=min(tileW,width-x);visit(Area(x,y,w,h));x+=w};y+=h}
            out.fd.sync()
        }}finally{readers.asReversed().forEach{it.close()}}
        check(observed+retained==width.toLong()*height&&output.length()==size)
        // Do not call a spatial copy of one arm cooperation. Require actual
        // contributing pixels from at least two independent learned fields.
        if(changed.count{it>0}<2)return null
        return JSONObject().put("schema",COOPERATION).put("parentRasterSha256",parent.sha).put("outputRasterSha256",sha(output,cancel))
            .put("inputs",JSONArray(alternatives.indices.map{i->JSONObject().put("route",alternatives[i].route).put("rasterSha256",alternatives[i].sha).put("admittedRegions",adopted[i]).put("changedPixels",changed[i])}))
            .put("fullResolutionPixels",observed+retained).put("locallyAdmittedPixels",observed).put("exactRetainedParentPixels",retained)
            .put("adaptiveRegionSplits",splits).put("originalTransitionAnchorCells",boundaries).put("fitAndHeldoutStencilDisjoint",true)
            .put("alphaAndEncodedCoarseSumsPreserved",true).put("artisticAcceptance","unreviewed")
    }

}
