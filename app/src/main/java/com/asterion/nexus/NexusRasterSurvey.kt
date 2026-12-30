package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.*

/** Immutable private encoded originals, resumable pixel observations and
 * small signed summaries. Never open a path supplied by a Knowledge file. */
internal object NexusRasterSurvey {
    private val p=NexusCorpusProtocol
    // Keep evaluator-held originals and per-window summaries out of the
    // ordinary Knowledge and learning source index, even after interruption.
    internal fun isolated(c:Context)=File(NexusSealedCases.mediaDirectory(c),"composition").also{
        require((it.isDirectory||it.mkdir()||it.isDirectory)&&it.canonicalFile==it.absoluteFile)
    }
    private fun root(c:Context,review:Boolean=false)=if(review)isolated(c)else File(c.noBackupFilesDir,"nexus-raster-v1").also{
        require((it.isDirectory||it.mkdirs()||it.isDirectory)&&it.canonicalFile==it.absoluteFile)
    }
    private fun hash(f:File,signal:CancellationSignal):String{
        val digest=MessageDigest.getInstance("SHA-256")
        f.inputStream().use{input->
            val bytes=ByteArray(131072)
            while(true){
                signal.throwIfCanceled()
                val n=input.read(bytes)
                if(n<0)break
                digest.update(bytes,0,n)
            }
        }
        return p.hex(digest.digest())
    }
    enum class OriginalStatus { ABSENT, EXACT, DAMAGED, UNCERTAIN }

    /** Only a missing entry or a stable, readable regular file with wrong
     * bytes permits the existing exact-reference acquisition path. Do not
     * mistake permission/I/O failures, replacement races, or symlinks for
     * absence. Never change custody here; captureExact repairs atomically
     * only after independently verifying the incoming exact bytes. */
    fun originalStatus(c:Context,digest:String,bytes:Long,signal:CancellationSignal):OriginalStatus{
        require(p.sha.matches(digest)&&bytes>0)
        signal.throwIfCanceled()
        try{
            val directory=root(c)
            val dirStamp=NexusPrivateFileStamp(android.system.Os.lstat(directory.path))
            if(!android.system.OsConstants.S_ISDIR(dirStamp.mode))return OriginalStatus.UNCERTAIN
            val file=File(directory,digest+".source")
            val before=try{NexusPrivateFileStamp(android.system.Os.lstat(file.path))}
            catch(e:android.system.ErrnoException){
                signal.throwIfCanceled()
                return if(e.errno==android.system.OsConstants.ENOENT&&
                    dirStamp==NexusPrivateFileStamp(android.system.Os.lstat(directory.path)))OriginalStatus.ABSENT
                else OriginalStatus.UNCERTAIN
            }
            if(!android.system.OsConstants.S_ISREG(before.mode)||file.canonicalFile!=file.absoluteFile)return OriginalStatus.UNCERTAIN
            val flags=android.system.OsConstants.O_RDONLY or android.system.OsConstants.O_NOFOLLOW or
                android.system.OsConstants.O_CLOEXEC or android.system.OsConstants.O_NONBLOCK
            val fd=android.system.Os.open(file.path,flags,0)
            try{
                if(before!=NexusPrivateFileStamp(android.system.Os.fstat(fd)))return OriginalStatus.UNCERTAIN
                val actual=MessageDigest.getInstance("SHA-256")
                var total=0L
                val buffer=ByteArray(131072)
                while(true){
                    signal.throwIfCanceled()
                    val n=android.system.Os.read(fd,buffer,0,buffer.size)
                    if(n==0)break
                    if(n<0||n>buffer.size||n.toLong()>before.bytes-total)return OriginalStatus.UNCERTAIN
                    total+=n
                    actual.update(buffer,0,n)
                }
                signal.throwIfCanceled()
                if(total!=before.bytes||before!=NexusPrivateFileStamp(android.system.Os.fstat(fd))||
                    before!=NexusPrivateFileStamp(android.system.Os.lstat(file.path))||
                    dirStamp!=NexusPrivateFileStamp(android.system.Os.lstat(directory.path)))return OriginalStatus.UNCERTAIN
                val actualSha=p.hex(actual.digest())
                // Correct digest but contradictory signed length is not a
                // damaged original, and fetching those same bytes cannot fix it.
                return if(actualSha!=digest)OriginalStatus.DAMAGED
                    else if(total==bytes)OriginalStatus.EXACT else OriginalStatus.UNCERTAIN
            }finally{android.system.Os.close(fd)}
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(_:Exception){signal.throwIfCanceled();return OriginalStatus.UNCERTAIN}
    }
    fun original(c:Context,digest:String,signal:CancellationSignal,review:Boolean=false):File{
        require(p.sha.matches(digest))
        return File(root(c,review),digest+".source").also{
            require(it.isFile&&it.canonicalFile==it.absoluteFile&&hash(it,signal)==digest){"Original is unavailable or changed"}
        }
    }
    /** Rejoin a verified owner-selected generated PNG without copying its
     * bytes. Only this app's immutable project result can be an alias source. */
    fun reuseResult(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal,review:Boolean=false,inspect:(File)->Unit):File?{
        require(saved.profile in setOf("E01","E02")&&saved.mime=="image/png"&&saved.project!=null)
        val (exact,source)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
        require(exact==saved)
        NexusIntegratedResults.verify(source,saved,signal)
        inspect(source)
        val dir=root(c,review)
        val target=File(dir,saved.sha+".source")
        require(target.canonicalFile==target.absoluteFile)
        synchronized(this){
            signal.throwIfCanceled()
            if(!target.exists())try{
                android.system.Os.link(source.path,target.path)
            }catch(e:android.system.ErrnoException){
                if(e.errno in setOf(android.system.OsConstants.EXDEV,android.system.OsConstants.EPERM,
                        android.system.OsConstants.EOPNOTSUPP))return null
                if(e.errno!=android.system.OsConstants.EEXIST)throw e
            }
            val fd=android.system.Os.open(dir.path,android.system.OsConstants.O_RDONLY,0)
            try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
        }
        return original(c,saved.sha,signal,review)
    }

    fun capture(c:Context,uri:Uri,signal:CancellationSignal,limit:Long=Long.MAX_VALUE,review:Boolean=false,
                expectedOriginalSha:String?=null,beforeRetain:((File)->Unit)?=null,repairDamagedExact:Boolean=false):File{
        require(!review||beforeRetain==null)
        require(!repairDamagedExact||(!review&&expectedOriginalSha!=null&&p.sha.matches(expectedOriginalSha)))
        val dir=root(c,review)
        val tmp=File.createTempFile("capture-",".partial",dir)
        try{
            val key=if(uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
                require(tmp.delete())
                NexusCloudOriginals.stage(c,uri,tmp,limit){signal.isCanceled}
            }else{
                val digest=MessageDigest.getInstance("SHA-256")
                FileOutputStream(tmp).use{out->
                    checkNotNull(c.contentResolver.openInputStream(uri)).use{input->
                        val bytes=ByteArray(131072)
                        var written=0L
                        while(true){
                            signal.throwIfCanceled()
                            val n=input.read(bytes)
                            if(n<0)break
                            require(n<=limit-written){"The selected source exceeds the approved original byte limit"}
                            require(n>0){"The original made no progress"}
                            if(written%(8L shl 20)<bytes.size)require(NexusPhoneBudget.spendable(dir)>=minOf(limit-written,8L shl 20)){
                                "Preserve the phone storage reserve"
                            }
                            digest.update(bytes,0,n)
                            out.write(bytes,0,n)
                            written+=n
                        }
                        require(written>0)
                    }
                    out.fd.sync()
                }
                p.hex(digest.digest())
            }
            signal.throwIfCanceled()
            require(expectedOriginalSha==null||key==expectedOriginalSha){"An approved Creator original changed."}
            beforeRetain?.invoke(tmp)
            signal.throwIfCanceled()
            val target=File(dir,"$key.source")
            synchronized(this){
                if(!target.exists())require(tmp.renameTo(target))
                else if(repairDamagedExact){
                    require(target.canonicalFile==target.absoluteFile&&target.isFile)
                    if(hash(target,signal)!=key){
                        // Only the already verified exact expected original
                        // may atomically repair damaged app-private custody.
                        signal.throwIfCanceled()
                        java.nio.file.Files.move(tmp.toPath(),target.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    }
                }
                val fd=android.system.Os.open(dir.path,android.system.OsConstants.O_RDONLY,0)
                try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
            }
            return original(c,key,signal,review)
        }finally{tmp.delete()}
    }

    private fun save(path:File,value:JSONObject){
        val wire=value.toString()
        val atom=AtomicFile(path)
        val out=atom.startWrite()
        try{
            out.write(p.utf8(p.digest(wire)+"\n"+wire))
            atom.finishWrite(out)
        }catch(e:Throwable){atom.failWrite(out);throw e}
    }
    private fun read(path:File):JSONObject?=try{
        val text=AtomicFile(path).openRead().use{
            require(it.channel.size() in 66L..1048576L)
            it.readBytes().toString(Charsets.UTF_8)
        }
        val raw=text.substringAfter('\n')
        if(p.digest(raw)==text.substringBefore('\n'))JSONObject(raw) else null
    }catch(_:Exception){null}

    fun hex(bitmap:Bitmap):String{
        val digits="0123456789abcdef"
        val row=IntArray(bitmap.width)
        return buildString(bitmap.width*bitmap.height*8){
            for(y in 0 until bitmap.height){
                bitmap.getPixels(row,0,row.size,0,y,row.size,1)
                for(argb in row){
                    val v=Integer.rotateLeft(argb,8)
                    for(shift in 28 downTo 0 step 4)append(digits[(v ushr shift) and 15])
                }
            }
        }
    }
    private data class Window(val x:Int,val y:Int,val w:Int,val h:Int,val scale:Int)

    @Suppress("DEPRECATION")
    fun collect(c:Context,file:File,session:NativePackage,revision:String,signal:CancellationSignal,
                landmarks:Boolean,progress:(String)->Unit):JSONObject=
        collect(c,file,session,revision,signal,landmarks,false,false,progress)
    internal fun collect(c:Context,file:File,session:NativePackage,revision:String,signal:CancellationSignal,
                landmarks:Boolean,review:Boolean,chromatic:Boolean=false,progress:(String)->Unit):JSONObject{
        val key=file.nameWithoutExtension
        val home=root(c,review)
        require(p.sha.matches(key)&&file==File(home,"$key.source")&&file.canonicalFile==file.absoluteFile)
        val dir=File(home,key).also{require((it.isDirectory||it.mkdir()||it.isDirectory)&&it.canonicalFile==it.absoluteFile)}
        RandomAccessFile(File(dir,"survey.lock"),"rw").use{lock->
            (lock.channel.tryLock()?:error("Original already under analysis")).use{
                val done=File(dir,(if(landmarks)"summary-corners" else "summary")+if(chromatic)"-chroma" else "")
                read(done)?.takeIf{it.has("lift")&&(!chromatic||it.has("chromaLift")&&it.has("nativeColourHistogram"))&&it.optString("sha256")==key&&it.optString("schema")=="asterion.raster-survey/1"}?.let{return it}
                val decoder=checkNotNull(BitmapRegionDecoder.newInstance(file.path,false)){"Region decoder unavailable for this format"}
                try{
                    val w=decoder.width
                    val h=decoder.height
                    require(w in 1..1048576&&h in 1..1048576)
                    val edge=if(Runtime.getRuntime().maxMemory()>=(256L shl 20))256 else 128
                    var scale=1
                    while(max(w,h).toLong()>512L*scale)scale*=2
                    val peaks=Array(16){mutableListOf<JSONArray>()}
                    val chromaticPeaks=Array(16){mutableListOf<JSONArray>()}
                    fun mergePoints(points:JSONArray, destination:Array<MutableList<JSONArray>> = peaks){
                        for(i in 0 until points.length()){
                            val point=points.getJSONArray(i)
                            val x=point.getInt(0);val y=point.getInt(1)
                            require(x in 0 until w&&y in 0 until h&&point.getString(2).length==16)
                            val slot=destination[4*(4*y/h)+4*x/w]
                            slot.add(point)
                            slot.sortByDescending{it.getDouble(3)}
                            if(slot.size>3)slot.removeAt(3)
                        }
                    }
                    val weights=DoubleArray(16)
                    val lift=Array(4){DoubleArray(28)}
                    val chroma=Array(2){Array(4){DoubleArray(28)}}
                    val nativeContour=Array(2){Array(8){LongArray(32)}}
                    val colourCounts=Array(3){LongArray(256)}
                    var colourVisible=0L
                    var nativeContourComplete=chromatic

                    val sums=Array(16){DoubleArray(14)}
                    var peak= -1.0
                    var focus=JSONArray()
                    val digest=MessageDigest.getInstance("SHA-256")
                    var covered=0L
                    var count=0
                    val total=((w+edge-1)/edge).toLong()*((h+edge-1)/edge)
                    val options=BitmapFactory.Options().apply{inScaled=false;inPreferredConfig=Bitmap.Config.ARGB_8888}
                    fun window(t:Window):JSONObject{
                        signal.throwIfCanceled()
                        val colorWindow=chromatic&&t.scale==1
                        val cache=File(dir,"r-${t.scale}-$edge-${t.x}-${t.y}"+(if(landmarks&&t.scale==1)"-corners" else "")+if(colorWindow)"-chroma" else "")
                        read(cache)?.takeIf{it.has("lift")&&(!colorWindow||it.has("chromaLift")&&it.has("nativeColourHistogram"))&&it.optString("sha256")==key&&it.optInt("schema")==1&&it.optInt("x")==t.x&&
                            it.optInt("y")==t.y&&it.optInt("step")==t.scale&&it.optInt("cw")==t.w&&it.optInt("ch")==t.h}?.let{return it}
                        val x=max(0,t.x-4);val y=max(0,t.y-4)
                        val right=min((w+t.scale-1)/t.scale,t.x+t.w+4)
                        val bottom=min((h+t.scale-1)/t.scale,t.y+t.h+4)
                        options.inSampleSize=t.scale
                        val bitmap=checkNotNull(decoder.decodeRegion(Rect(x*t.scale,y*t.scale,min(w,right*t.scale),min(h,bottom*t.scale)),options))
                        val bytes=try{
                            if(t.scale==1)require(bitmap.width==right-x&&bitmap.height==bottom-y)
                            val result=Bitmap.createScaledBitmap(bitmap,right-x,bottom-y,true)
                            try{hex(result)}finally{if(result!==bitmap)result.recycle()}
                        }finally{bitmap.recycle()}
                        val q=JSONObject().put("method","nativeRasterSurvey").put("expected",revision)
                            .put("sha256",key).put("width",w).put("height",h).put("step",t.scale)
                            .put("landmarks",landmarks).put("x",t.x).put("y",t.y).put("cw",t.w).put("ch",t.h).put("rgba",bytes)
                        if(colorWindow)q.put("chromaLift",true)
                        val result=JSONObject(session.request(q.toString()))
                        require(result.getString("sha256")==key&&result.getString("pixelDigest")==p.digest(bytes)&&(!colorWindow||result.has("chromaLift")&&result.has("nativeColourHistogram")))
                        require(NexusPhoneBudget.spendable(dir)>p.utf8(result.toString()).size.toLong()+8192L){"Preserve room for the survey"}
                        save(cache,result)
                        return result
                    }
                    // Coarse survey orders fine work. Only full-resolution cores
                    // vote in sufficient statistics, including all quiet areas.
                    if(scale>1){
                        progress("Examining layout · $w × $h")
                        val a=(w+scale-1)/scale;val z=(h+scale-1)/scale
                        for(y in 0 until z step edge)for(x in 0 until a step edge){
                            val coarse=window(Window(x,y,min(edge,a-x),min(edge,z-y),scale)).getJSONArray("cells")
                            for(i in 0..15){
                                val cell=coarse.getJSONArray(i)
                                weights[i]+=cell.getDouble(4)+cell.getDouble(7)
                            }
                        }
                    }
                    // Traverse each global cell in priority order without a
                    // queue proportional to the number of source pixels.
                    for(cell in (0..15).sortedByDescending{weights[it]}){
                        val x0=cell%4;val y0=cell/4
                        fun first(k:Int,n:Int)=((k*n+3)/4+edge-1)/edge*edge
                        for(y in first(y0,h) until first(y0+1,h) step edge)
                            for(x in first(x0,w) until first(x0+1,w) step edge){
                                if(count%8==0)NexusPhoneBudget.ready(c,signal)
                                val t=Window(x,y,min(edge,w-x),min(edge,h-y),1)
                                val r=window(t)
                                if(landmarks){mergePoints(r.getJSONArray("landmarks"));r.optJSONArray("chromaticLandmarks")?.let{mergePoints(it,chromaticPeaks)}}
                                val cells=r.getJSONArray("cells")
                                for(i in 0..15){
                                    val values=cells.getJSONArray(i)
                                    for(k in 0..13)sums[i][k]+=values.getDouble(k)
                                }
                                val moments=r.getJSONArray("lift")
                                for(i in 0..3){
                                    val sample=moments.getJSONArray(i)
                                    for(k in 0..27)lift[i][k]+=sample.getDouble(k)
                                }
                                if(chromatic){
                                    val histogram=r.getJSONObject("nativeColourHistogram")
                                    val pixels=t.w.toLong()*t.h;val visible=histogram.getLong("visible")
                                    require(histogram.getString("schema")=="asterion.native-rgb-histogram/1"&&histogram.getLong("corePixels")==pixels&&visible in 0L..pixels)
                                    val counts=histogram.getJSONArray("counts");require(counts.length()==3)
                                    for(c in 0..2){
                                        val row=counts.getJSONArray(c);require(row.length()==256)
                                        var coverage=0L
                                        for(k in 0..255){val n=row.getLong(k);require(n>=0)
                                            coverage=Math.addExact(coverage,n);colourCounts[c][k]=Math.addExact(colourCounts[c][k],n)}
                                        require(coverage==visible)
                                    }
                                    colourVisible=Math.addExact(colourVisible,visible)
                                    val contour=r.optJSONObject("nativeContourHistogram")
                                    if(contour==null)nativeContourComplete=false
                                    if(nativeContourComplete&&contour!=null){
                                        require(contour.getString("schema")=="asterion.native-contour-histogram/1"&&contour.getJSONArray("radiiPixels").toString()=="[1,2]")
                                        val scales=contour.getJSONArray("counts");require(scales.length()==2)
                                        for(s in 0..1){
                                            val groups=scales.getJSONArray(s);require(groups.length()==8)
                                            var coverage=0L
                                            for(g in 0..7){
                                                val row=groups.getJSONArray(g);require(row.length()==32)
                                                for(k in 0..31){val n=row.getLong(k);require(n>=0)
                                                    coverage=Math.addExact(coverage,n)
                                                    nativeContour[s][g][k]=Math.addExact(nativeContour[s][g][k],n)}
                                            }
                                            require(coverage<=t.w.toLong()*t.h)
                                        }
                                    }
                                    val opponent=r.getJSONArray("chromaLift");require(opponent.length()==2)
                                    for(c in 0..1){val rows=opponent.getJSONArray(c);require(rows.length()==4)
                                        for(j in 0..3){val sample=rows.getJSONArray(j);require(sample.length()==28)
                                            for(k in 0..27)chroma[c][j][k]+=sample.getDouble(k)}}
                                }
                                val priority=r.getDouble("energy")+r.getDouble("detail")
                                if(priority>peak){peak=priority;focus=r.getJSONArray("focus")}
                                digest.update(p.utf8("$x,$y,${t.w},${t.h}:"+r.getString("pixelDigest")+"\n"))
                                covered+=t.w.toLong()*t.h
                                count++
                                if(count<=3||count%8==0||count.toLong()==total)progress("$w × $h · $count of $total original regions")
                            }
                    }
                    require(covered==w.toLong()*h&&count.toLong()==total)
                    val cells=JSONArray()
                    for(row in sums){
                        val mass=row[0].coerceAtLeast(1.0)
                        cells.put(JSONArray(row.map{it/mass}))
                    }
                    val result=JSONObject().put("schema","asterion.raster-survey/1").put("sha256",key)
                        .put("width",w).put("height",h).put("covered",covered).put("edge",edge).put("windows",count)
                        .put("cells",cells).put("lift",JSONArray(lift.map{a->JSONArray(a.map{it/covered.toDouble()})})).put("focus",focus).put("coverageDigest",p.hex(digest.digest()))
                    if(chromatic){
                        require(colourVisible in 0L..covered&&colourCounts.all{it.sum()==colourVisible})
                        result.put("chromaLift",JSONArray(chroma.map{axis->JSONArray(axis.map{row->JSONArray(row.map{it/covered.toDouble()})})}))
                        result.put("nativeColourHistogram",JSONObject().put("schema","asterion.native-rgb-histogram/1")
                            .put("corePixels",covered).put("visible",colourVisible)
                            .put("counts",JSONArray(colourCounts.map{JSONArray(it.toList())})))
                    }
                    if(nativeContourComplete)result.put("nativeContourHistogram",JSONObject().put("schema","asterion.native-contour-histogram/1")
                        .put("radiiPixels",JSONArray(listOf(1,2))).put("counts",JSONArray(nativeContour.map{axis->JSONArray(axis.map{row->JSONArray(row.toList())})})))

                    if(landmarks){result.put("landmarks",JSONArray(peaks.flatMap{it}));result.put("chromaticLandmarks",JSONArray(chromaticPeaks.flatMap{it}))}
                    save(done,result)
                    return result
                }finally{decoder.recycle()}
            }
        }
    }
}
