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
import kotlin.math.min

/** The exact five-pass raster is the base of one original-resolution
 * learned detail field. Encode overlapping source windows once, solve both
 * shared Heun stages on a common lattice, then apply the same learned
 * centered highband to the very same parent cells. No codec reconstruction
 * of the accepted scene and no averaging incompatible local detail paths. */
internal object NexusArtworkParentDetail {
    const val SCHEMA="asterion.artwork-parent-shared-detail/1"
    private const val SHARED="asterion.artwork-shared-independent-detail/1"
    private val p=NexusCorpusProtocol
    private fun decode(wire:String):ByteArray{
        require(wire.length%2==0&&wire.all{it in '0'..'9'||it in 'a'..'f'})
        return ByteArray(wire.length/2){i->((wire[i*2].digitToInt(16) shl 4) or wire[i*2+1].digitToInt(16)).toByte()}
    }
    private fun wire(bytes:ByteArray):String{
        val digits="0123456789abcdef"
        return buildString(bytes.size*2){for(b in bytes){
            append(digits[(b.toInt() ushr 4) and 15]);append(digits[b.toInt() and 15])
        }}
    }
    private fun hash(bytes:ByteArray)=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hashFile(file:File,signal:CancellationSignal):String{
        require(file.isFile&&file.canonicalFile==file.absoluteFile)
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(131072).use{input->
            val block=ByteArray(131072)
            while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;if(n>0)digest.update(block,0,n)}
        }
        return p.hex(digest.digest())
    }
    private const val FINE_PREFIX="artwork-fine-shared-"
    fun fineDirectory(dir:File,seed:String):File{
        require(p.sha.matches(seed))
        val root=File(dir,FINE_PREFIX+seed)
        if(!root.exists())require(root.mkdir())
        require(root.isDirectory&&root.canonicalFile==root.absoluteFile)
        return root
    }
    fun clearFine(dir:File){
        NexusArtworkPagedLattice.clear(dir)
        dir.listFiles().orEmpty().filter{it.name.matches(Regex("$FINE_PREFIX[0-9a-f]{64}"))}.forEach{root->
            if(root.canonicalFile==root.absoluteFile&&root.isDirectory){
                root.listFiles().orEmpty().forEach{if(it.canonicalFile==it.absoluteFile&&it.isFile)it.delete()}
                root.delete()
            }
        }
    }
    private fun readFloats(bytes:ByteArray,count:Int):FloatArray{
        require(bytes.size==Math.multiplyExact(count,4))
        val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count){data.float.also{require(it.isFinite())}}
    }

    /** Source windows retain actual one-to-one pixels, including transparent
     * source samples. Beyond the requested frame is padded zero coverage,
     * not replicated edge pixels or a stretched parent. */
    internal fun tile(parent:RandomAccessFile,width:Int,height:Int,x:Int,y:Int,tw:Int,th:Int,cancel:()->Unit):ByteArray{
        require(width>0&&height>0&&x>=0&&y>=0&&tw>0&&th>0)
        val out=ByteArray(Math.multiplyExact(Math.multiplyExact(tw,th),4))
        val columns=(width-x).coerceIn(0,tw);val rows=(height-y).coerceIn(0,th)
        if(columns==0||rows==0)return out
        for(j in 0 until rows){
            cancel()
            parent.seek(((y+j).toLong()*width+x)*4)
            parent.readFully(out,j*tw*4,columns*4)
        }
        return out
    }

    internal fun fullGeometry(width:Int,height:Int,tw:Int,th:Int,lw:Int,lh:Int,channels:Int):NexusArtworkLattice.Geometry?{
        if(listOf(width,height,tw,th,lw,lh,channels).any{it<=0}||tw%lw!=0||th%lh!=0)return null
        val sx=tw/lw;val sy=th/lh
        return try{
            val w=((width.toLong()+sx-1)/sx).coerceAtLeast(lw.toLong())
            val h=((height.toLong()+sy-1)/sy).coerceAtLeast(lh.toLong())
            if(w>Int.MAX_VALUE||h>Int.MAX_VALUE)null
            else NexusArtworkLattice.Geometry(w.toInt(),h.toInt(),channels,lw,lh,sx,sy,expanded=true)
        }catch(_:ArithmeticException){null}
    }

    /** Stream each acquired tile into the target. An aligned detail cell and
     * exact parent pixels must produce identical overlap bytes, independent
     * of window position. Verify all already written overlaps instead of
     * hiding inconsistent learned details in an average. */
    internal fun writeTile(out:RandomAccessFile,width:Int,height:Int,x:Int,y:Int,tw:Int,th:Int,
                           previousRowEnd:Int,previousColumnEnd:Int,rgba:ByteArray,cancel:()->Unit):Long{
        require(rgba.size==Math.multiplyExact(Math.multiplyExact(tw,th),4))
        val columns=(width-x).coerceIn(0,tw);val rows=(height-y).coerceIn(0,th)
        if(columns==0||rows==0)return 0
        val old=ByteArray(columns*4);var compared=0L
        for(j in 0 until rows){
            cancel()
            val already=(if(y+j<previousRowEnd)columns else (previousColumnEnd-x).coerceIn(0,columns))
            val position=((y+j).toLong()*width+x)*4
            if(already>0){
                out.seek(position);out.readFully(old,0,already*4)
                val from=j*tw*4
                for(i in 0 until already*4)require(old[i]==rgba[from+i]){"E_INCONCLUSIVE: shared learned detail disagrees in the same original global cell"}
                compared=Math.addExact(compared,already.toLong())
            }
            if(already<columns){
                out.seek(position+already*4L)
                out.write(rgba,(j*tw+already)*4,(columns-already)*4)
            }
        }
        return compared
    }

    /** Independently inspect bytes returned (or exactly replayed) by the
     * native parent application. Binary32 signed-unit arithmetic and final
     * 8-bit rounding may perturb a cell mean by less than one encoded code;
     * use that conservative allowance over the same visible alpha mass,
     * never a permissive global average that could hide a local drift. */
    private fun verifyAppliedPixels(source:ByteArray,pixels:ByteArray,tw:Int,th:Int,cell:Int,verifyMean:Boolean,cancel:()->Unit):Long{
        require(source.size==pixels.size&&source.size==Math.multiplyExact(Math.multiplyExact(tw,th),4))
        var changed=0L
        for(y in 0 until th){
            cancel()
            for(x in 0 until tw){
                val at=(y*tw+x)*4
                require(pixels[at+3]==source[at+3]){"E_INTEGRITY: parent detail alpha changed"}
                if(source[at+3].toInt()!=0){
                    for(c in 0..2)if(pixels[at+c]!=source[at+c])changed++
                }else for(c in 0..2)require(pixels[at+c]==source[at+c]){"E_INTEGRITY: hidden parent pixels changed"}
            }
        }
        if(verifyMean){
            require(cell>0&&tw%cell==0&&th%cell==0)
            fun code(data:ByteArray,at:Int)=data[at].toInt() and 255
            for(y0 in 0 until th step cell)for(x0 in 0 until tw step cell){
                cancel();var mass=0L;var r=0L;var g=0L;var b=0L
                for(y in y0 until y0+cell)for(x in x0 until x0+cell){
                    val at=(y*tw+x)*4;val a=code(source,at+3).toLong();mass+=a
                    r+=a*(code(pixels,at)-code(source,at))
                    g+=a*(code(pixels,at+1)-code(source,at+1))
                    b+=a*(code(pixels,at+2)-code(source,at+2))
                }
                require(maxOf(kotlin.math.abs(r),kotlin.math.abs(g),kotlin.math.abs(b))<=mass){
                    "E_INCONCLUSIVE: actual quantised detail shifts a parent cell mean"
                }
            }
        }
        return changed
    }

    /** Optional existing enhancement arm. The signed scope and durable
     * state never outlive their exact parent/producer/seed. All large media
     * stays row-streamed and no raster-sized accumulators are allocated. */
    fun render(native:NativePackage,dir:File,parent:File,target:File,width:Int,height:Int,pin:NexusPrivateReviewSource.Binding,
               spec:JSONObject,construction:JSONObject,seed:String,parentSha:String,steps:Int,workId:String,jniBytes:Long,
               signal:CancellationSignal,request:()->JSONObject,progress:(String)->Unit):JSONObject?{
        if(spec.optString("artworkParentDetail")!=SCHEMA)return null
        val field=spec.optJSONObject("artworkIndependentDetailFlow")?:return null
        val latent=spec.getJSONArray("latent");val shape=field.getJSONArray("state")
        if(shape.length()!=4||shape.getInt(0)!=1||shape.getInt(2)!=latent.getInt(1)||shape.getInt(3)!=latent.getInt(0))return null
        val tw=spec.getInt("width");val th=spec.getInt("height")
        val base=fullGeometry(width,height,tw,th,latent.getInt(0),latent.getInt(1),spec.getJSONObject("artworkLattice").getInt("latentChannels"))?:return null
        if(base.tiles.size<2||base.px!=base.py||field.getInt("pixelCell")!=base.px)return null
        val detail=try{base.copy(channels=shape.getInt(1))}catch(_:ArithmeticException){return null}
        require(steps>0&&p.sha.matches(parentSha)&&parent.length()==width.toLong()*height*4)
        require(hashFile(parent,signal)==parentSha){"Exact detail parent raster changed"}
        val scope=JSONObject().put("schema",SCHEMA).put("work",workId).put("producer",pin.revision).put("head",spec.getString("artworkHead"))
            .put("parent",parentSha).put("construction",p.digest(construction)).put("seed",seed).put("steps",steps)
            .put("visibleFrame",JSONArray(listOf(width,height))).put("frame",JSONArray(listOf(base.frameW,base.frameH)))
            .put("base",JSONArray(listOf(base.channels,base.h,base.w))).put("field",field)
        val key=p.digest(scope)
        val planFile=AtomicFile(File(dir,"artwork-parent-detail-plan.signed"))
        val previous=NexusPhoneReview.load(planFile)?.takeIf{it.optString("key")==key}
        previous?.let{require(p.same(it.getJSONObject("scope"),scope)&&it.getString("route") in setOf("shared","paged","ordinary"))}
        if(previous?.optString("route")=="ordinary")return null
        fun saveRoute(route:String,complete:Boolean=false){
            NexusPhoneReview.save(planFile,JSONObject().put("key",key).put("scope",scope).put("route",route)
                .also{if(route=="paged")it.put("complete",complete)})
        }
        val vm=Runtime.getRuntime();val available=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        val nativeWindowMemory=detail.nativeCount.toLong()*72+base.nativeCount.toLong()*24+tw.toLong()*th*16+(2L shl 20)
        val memory=detail.count.toLong()*32+base.count.toLong()*12+nativeWindowMemory
        val sourceCache=base.tiles.size.toLong()*(base.nativeCount.toLong()*4+NexusCanvasWindowJournal.OVERHEAD)
        val disk=detail.count.toLong()*8+base.count.toLong()*8+sourceCache+8192
        val wireAllowance=maxOf(detail.nativeCount.toLong()*8+base.nativeCount.toLong()*8+p.utf8(construction.toString()).size,
            detail.nativeCount.toLong()*8+tw.toLong()*th*8)+131072L
        val residentFits=memory<=available/3&&disk<=NexusPhoneBudget.spendable(dir)&&wireAllowance<=jniBytes
        val pagedPath=File(dir,"artwork-parent-detail-paged-$key")
        fun requirePrivateTarget(){
            require(target.canonicalFile==target.absoluteFile&&target.canonicalFile!=parent.canonicalFile)
            if(target.exists()){
                val actual=android.system.Os.lstat(target.path);val original=android.system.Os.lstat(parent.path)
                require(android.system.OsConstants.S_ISREG(actual.st_mode)&&actual.st_nlink.toLong()==1L&&
                    (actual.st_ino!=original.st_ino||actual.st_dev!=original.st_dev))
            }
        }
        // An interrupted, partially assembled output is not the source or
        // the retained result. Its exact apply journal survives separately.
        // Reclaim only this work-local target before measuring resumed free
        // space; the final application can reconstruct every byte.
        if(previous?.optString("route")=="paged"&&target.exists()){
            requirePrivateTarget();RandomAccessFile(target,"rw").use{it.setLength(0)}
        }
        val targetBytes=Math.multiplyExact(Math.multiplyExact(width.toLong(),height.toLong()),4L)
        val pagedDisk=try{Math.addExact(NexusArtworkPagedLattice.disk(base,detail,targetBytes),sourceCache)}catch(_:ArithmeticException){Long.MAX_VALUE}
        val pagedFree=try{Math.addExact(NexusPhoneBudget.spendable(dir),NexusArtworkPagedLattice.allocated(pagedPath))}catch(_:ArithmeticException){0L}
        val pagedFits=nativeWindowMemory+(1L shl 20)<=available/3&&pagedDisk<=pagedFree&&wireAllowance<=jniBytes
        // Keep existing retained routes authoritative. A new large canvas
        // can take the same global solver with a bounded disk workspace
        // instead of permanently dropping to independent tile refinement.
        val selectedRoute=previous?.getString("route")?:when{
            residentFits->"shared"
            pagedFits->"paged"
            else->{saveRoute("ordinary");return null}
        }
        if(selectedRoute=="shared"&&!residentFits||selectedRoute=="paged"&&!pagedFits)throw NexusResidentBudget.MemoryPressure()
        val paged=selectedRoute=="paged"
        val pagedRoot=if(paged)NexusArtworkPagedLattice.directory(dir,key)else null
        // Reserve the exact paged route before native work. Cancellation
        // or resource pressure never translates into ordinary fallback.
        if(paged&&previous==null)saveRoute("paged")
        val baseFile=File(dir,"artwork-parent-detail-base.bin");val baseKey=p.digest("$key/actual-parent-latent")
        val detailFile=File(dir,"artwork-parent-detail-field.bin")
        val cache=File(dir,"artwork-parent-detail-source-tiles-$baseKey.bin")
        fun scopeRow(kind:String)=JSONObject().put("schema",SCHEMA).put("kind",kind).put("parentRasterSha256",parentSha)
            .put("visibleFrame",scope.getJSONArray("visibleFrame"))
        fun baseRequest(tile:NexusArtworkLattice.Tile,kind:String):JSONObject=request().apply{
            remove("artworkSpecialists")
            put("width",base.frameW).put("height",base.frameH).put("x",tile.x*base.px).put("y",tile.y*base.py)
            put("seed",seed).put("artworkPhase","fine-construction").put("artworkCompositor","coverage-native/2")
            put("artworkSteps",steps).put("artworkIndependentDetailFlow",field.getString("schema"))
            put("progressiveFrame",JSONObject().put("schema","asterion.progressive-frame/1").put("window",JSONArray(listOf(tw,th)))
                .put("revision",pin.revision).put("width",base.frameW).put("height",base.frameH))
            put("artworkParentDetail",scopeRow(kind))
        }
        fun call(q:JSONObject,tile:NexusArtworkLattice.Tile,kind:String):Pair<JSONObject,JSONObject>{
            signal.throwIfCanceled()
            val raw=q.toString();require(p.utf8(raw).size.toLong()<=jniBytes){"E_RESOURCE_EXHAUSTED: exact parent detail transport"}
            val answer=JSONObject(native.request(raw));val proof=answer.getJSONObject("artworkParentDetail")
            require(answer.getString("revision")==pin.revision&&answer.getString("artworkHead")==spec.getString("artworkHead")&&
                proof.getString("schema")==SCHEMA&&proof.getString("kind")==kind&&proof.getString("parentRasterSha256")==parentSha&&
                p.canonical(proof.getJSONArray("visibleFrame"))==p.canonical(scope.getJSONArray("visibleFrame"))&&
                p.canonical(proof.getJSONArray("frame"))==p.canonical(scope.getJSONArray("frame"))&&
                p.canonical(proof.getJSONArray("globalCell"))==p.canonical(JSONArray(listOf(tile.x,tile.y)))&&
                !proof.getBoolean("claimsCanonicalTruth")&&!answer.getBoolean("qualityAccepted"))
            return answer to proof
        }
        try{
            RandomAccessFile(parent,"r").use{input->
                var encoded=0L
                data class Access(val sha:String,val slice:(NexusArtworkLattice.Tile)->FloatArray)
                fun <T> sourceWindows(render:((NexusArtworkLattice.Tile)->FloatArray)->T):T{
                    require(cache.canonicalFile==cache.absoluteFile&&(!cache.exists()||
                        cache.isFile&&android.system.Os.lstat(cache.path).st_nlink.toLong()==1L))
                    return RandomAccessFile(cache,"rw").use{backing->
                        val journal=NexusCanvasWindowJournal(backing,Math.multiplyExact(base.nativeCount,4),baseKey,signal::throwIfCanceled){i->
                            require(i<base.tiles.size.toLong()&&backing.length()<=sourceCache)
                        }
                        render{at->
                            val rgba=tile(input,width,height,at.x*base.px,at.y*base.py,tw,th,signal::throwIfCanceled)
                            val sha=hash(rgba)
                            val q=baseRequest(at,"encode").put("rgba",wire(rgba))
                            q.getJSONObject("artworkParentDetail").put("sourceTileSha256",sha)
                            val data=journal.next(q.toString()){
                                val (_,proof)=call(q,at,"encode");val wire=proof.getString("latent")
                                require(proof.getString("sourceTileSha256")==sha&&proof.getBoolean("actualOriginalResolution")&&proof.getString("latentWireSha256")==p.digest(wire))
                                encoded++;decode(wire)
                            }
                            readFloats(data,base.nativeCount)
                        }
                    }
                }
                val baseAccess=if(paged){
                    progress("Texturifier · encoding the actual full-resolution parent into a paged lattice")
                    val saved=sourceWindows{encode->NexusArtworkPagedLattice.base(checkNotNull(pagedRoot),baseKey,base,signal::throwIfCanceled,encode)}
                    cache.delete()
                    Access(saved.sha){at->saved.slice(at,signal::throwIfCanceled)}
                }else{
                    val stored=NexusArtworkLattice.read(baseFile,baseKey,base,0)
                    val baseState=stored?.values?:run{
                        progress("Texturifier · encoding the actual full-resolution parent once")
                        // The shared weighted partition reconciles actual
                        // original encoder features on the same cell grid.
                        val values=sourceWindows{encode->
                            NexusArtworkLattice.field(base,FloatArray(base.count),0f,signal::throwIfCanceled){at,_,_->encode(at)}
                        }
                        NexusArtworkLattice.save(baseFile,baseKey,NexusArtworkLattice.State(0,values));cache.delete()
                        values
                    }
                    Access(NexusArtworkLattice.digest(baseState)){at->base.slice(baseState,at)}
                }
                val baseDigest=baseAccess.sha
                val detailKey=p.digest("$key/$baseDigest")
                val detailSeed=p.digest("$seed/$SCHEMA/$parentSha")
                var velocityCalls=0L;var semanticCells=0L
                fun prepareVelocity(at:NexusArtworkLattice.Tile,values:FloatArray,time:Float):NexusArtworkPagedLattice.Request{
                    val baseWire=NexusArtworkLattice.wire(baseAccess.slice(at))
                    val detailWire=NexusArtworkLattice.wire(values)
                    val q=baseRequest(at,"velocity").put("instruction","Original artwork fine detail")
                        .put("artworkConstruction",construction)
                        .put("artworkLattice",JSONObject().put("schema","asterion.artwork-shared-heun/1").put("kind","decode")
                            .put("shape",JSONArray(listOf(1,base.channels,base.th,base.tw))).put("state",baseWire))
                        .put("artworkSharedDetail",JSONObject().put("schema",SHARED).put("kind","velocity")
                            .put("shape",shape).put("state",detailWire).put("time",time.toDouble()))
                    q.getJSONObject("artworkParentDetail").put("baseLatticeSha256",baseDigest)
                    // Exact request bytes (including all serving controls)
                    // bind reused native half-step windows.
                    return NexusArtworkPagedLattice.Request(q.toString()){
                        val (answer,binding)=call(q,at,"velocity");val proof=answer.getJSONObject("artworkSharedDetail")
                        require(binding.getString("baseLatticeSha256")==baseDigest&&proof.getString("schema")==SHARED&&proof.getString("kind")=="velocity"&&
                            proof.getDouble("time").toFloat()==time&&p.canonical(proof.getJSONArray("shape"))==p.canonical(shape)&&
                            proof.getString("inputWireSha256")==p.digest(detailWire)&&proof.getString("latentWireSha256")==p.digest(baseWire)&&
                            p.canonical(proof.getJSONArray("globalCell"))==p.canonical(JSONArray(listOf(at.x,at.y))))
                        velocityCalls++;semanticCells=Math.addExact(semanticCells,proof.getLong("semanticContextCells"))
                        NexusArtworkLattice.parse(proof.getString("velocity"),detail.nativeCount)
                    }
                }
                val finalAccess=if(paged){
                    val solved=NexusArtworkPagedLattice.solve(checkNotNull(pagedRoot),detailKey,detail,steps,detailSeed,signal::throwIfCanceled,
                        {step->progress("Texturifier · coherent paged fine appearance $step/$steps")},::prepareVelocity)
                    Access(solved.sha){at->solved.slice(at,signal::throwIfCanceled)}
                }else{
                    val state=NexusArtworkLattice.read(detailFile,detailKey,detail,steps)
                        ?:NexusArtworkLattice.State(0,NexusArtworkLattice.noise(detail,detailSeed,signal::throwIfCanceled))
                    val final=NexusArtworkLattice.solve(detail,steps,state,signal::throwIfCanceled,{checkpoint->
                        NexusArtworkLattice.save(detailFile,detailKey,checkpoint)
                        progress("Texturifier · coherent fine appearance "+checkpoint.step+"/"+steps)
                    }){at,values,time->prepareVelocity(at,values,time).evaluate()}
                    Access(NexusArtworkLattice.digest(final.values)){at->detail.slice(final.values,at)}
                }
                val fieldDigest=finalAccess.sha
                var compared=0L;var changed=0L;var previousY=-1;var previousRowEnd=0;var previousColumnEnd=0
                var appliedNative=0L;var appliedReused=0L
                progress("Texturifier · applying coherent learned detail to exact parent pixels")
                fun renderApplied(journal:NexusCanvasWindowJournal?){
                    requirePrivateTarget()
                    RandomAccessFile(target,"rw").use{out->
                        // Never trust a partially written raster. Reassemble
                        // from exact verified tile bytes and compare every
                        // truly overlapping cell in this invocation.
                        out.setLength(0);out.setLength(targetBytes)
                        for(at in base.tiles){
                            signal.throwIfCanceled()
                            val x=at.x*base.px;val y=at.y*base.py
                            if(y!=previousY){if(previousY>=0)previousRowEnd=min(height,previousY+th);previousY=y;previousColumnEnd=0}
                            val rgba=tile(input,width,height,x,y,tw,th,signal::throwIfCanceled);val sha=hash(rgba)
                            val detailWire=NexusArtworkLattice.wire(finalAccess.slice(at))
                            val q=baseRequest(at,"apply").put("rgba",wire(rgba))
                            q.getJSONObject("artworkParentDetail").put("sourceTileSha256",sha).put("baseLatticeSha256",baseDigest)
                                .put("fieldLatticeSha256",fieldDigest).put("detailState",detailWire)
                            var verified:Long?=null
                            fun materialize():ByteArray{
                                val (_,proof)=call(q,at,"apply");val pixels=decode(proof.getString("rgba"))
                                require(proof.getString("sourceTileSha256")==sha&&proof.getString("detailWireSha256")==p.digest(detailWire)&&
                                    proof.getString("baseLatticeSha256")==baseDigest&&proof.getString("fieldLatticeSha256")==fieldDigest&&
                                    proof.getString("outputSha256")==hash(pixels)&&pixels.size==rgba.size&&proof.getBoolean("actualParentAlphaPreserved")&&
                                    proof.getBoolean("parentCellMeanConstrained")&&!proof.getBoolean("baseCodecRedecoded"))
                                // Only save pixels after actual native proof
                                // and independent recipient verification.
                                verified=verifyAppliedPixels(rgba,pixels,tw,th,base.px,paged,signal::throwIfCanceled)
                                appliedNative=Math.addExact(appliedNative,1L)
                                return pixels
                            }
                            val pixels=if(journal!=null)journal.next(q.toString()){materialize()}else materialize()
                            val actual=verified?:verifyAppliedPixels(rgba,pixels,tw,th,base.px,paged,signal::throwIfCanceled).also{
                                appliedReused=Math.addExact(appliedReused,1L)
                            }
                            changed=Math.addExact(changed,actual)
                            compared=Math.addExact(compared,writeTile(out,width,height,x,y,tw,th,previousRowEnd,previousColumnEnd,pixels,signal::throwIfCanceled))
                            previousColumnEnd=min(width,x+tw)
                        }
                        out.fd.sync()
                    }
                }
                if(paged){
                    val applyKey=p.digest("$detailKey/${NexusArtworkPagedLattice.SCHEMA}/actual-apply/$parentSha/$baseDigest/$fieldDigest")
                    NexusArtworkPagedLattice.apply(checkNotNull(pagedRoot),applyKey,base,signal::throwIfCanceled,::renderApplied)
                }else renderApplied(null)
                require(appliedNative+appliedReused==base.tiles.size.toLong()){"E_INTEGRITY: incomplete parent application roster"}
                require(hashFile(parent,signal)==parentSha){"Exact detail parent raster changed during execution"}
                val candidateSha=hashFile(target,signal)
                if(paged)saveRoute("paged",complete=true)
                else if(previous==null)saveRoute("shared")
                return JSONObject().put("schema",SCHEMA).put("parentRasterSha256",parentSha).put("candidateSha256",candidateSha).put("sourceParentVerified",true).put("baseLatticeSha256",baseDigest)
                    .put("fieldLatticeSha256",fieldDigest).put("visibleFrame",scope.getJSONArray("visibleFrame")).put("frame",scope.getJSONArray("frame"))
                    .put("originalSourceWindows",base.tiles.size).put("newEncodedWindowsThisRun",encoded).put("sharedVelocityCallsThisRun",velocityCalls)
                    .put("semanticCellObservationsThisRun",semanticCells).put("identicalOverlapSamples",compared).put("changedColorSamplesIncludingOverlap",changed)
                    .put("actualParentAlphaPreserved",true).put("baseCodecRedecoded",false).put("artisticAcceptance","unreviewed")
                    .also{if(paged)it.put("latticeStorage",NexusArtworkPagedLattice.SCHEMA).put("exactImmutableHalfStepSnapshots",true)
                        .put("nativeApplicationWindowsThisRun",appliedNative).put("replayedApplicationWindowsThisRun",appliedReused)
                        .put("actualQuantisedParentCellMeansVerified",true)}
            }
        }catch(error:Exception){
            signal.throwIfCanceled()
            target.delete()
            // A genuinely incompatible optional learned field may be
            // declined before any completed shared result. Resource pressure
            // and interruption never silently replace a paged trajectory.
            if(paged){
                if(previous?.optBoolean("complete")!=true&&error.message.orEmpty().contains("E_INCONCLUSIVE")){
                    saveRoute("ordinary");NexusArtworkPagedLattice.release(checkNotNull(pagedRoot));cache.delete()
                    return null
                }
                throw error
            }
            if(previous?.optString("route")=="shared"||listOf("E_RESOURCE","E_BUDGET","E_INCONCLUSIVE","E_PENDING","E_UNAVAILABLE","memory","workspace","resident","allocation").none{error.message.orEmpty().contains(it)})throw error
            saveRoute("ordinary")
            return null
        }
    }
}
