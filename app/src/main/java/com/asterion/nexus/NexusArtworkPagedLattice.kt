package com.asterion.nexus

import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*

/**
 * Disk-backed realization of the existing shared Heun field, not a second
 * independent tile generator. Every native call sees the same immutable
 * global snapshot, in the existing geometry/coordinate and Float format.
 * Merge order and arithmetic are identical to NexusArtworkLattice.field.
 *
 * All state-sized allocations are private files. Retained A/B snapshots
 * are exact SHA-bound under an existing signed work scope. An interrupted
 * velocity stage reuses its exact native window journal; changing the
 * producer, parent, state, construction or clock cannot reuse those bytes.
 */
internal object NexusArtworkPagedLattice {
    const val SCHEMA="nexus.artwork-paged-shared-heun/1"
    private const val PREFIX="artwork-parent-detail-paged-"
    private const val CHUNK=16384 // I/O quantum, never a lattice size limit
    private val p=NexusCorpusProtocol
    private fun extent(g:NexusArtworkLattice.Geometry)=Math.multiplyExact(g.count.toLong(),4L)
    private fun checked(file:File):File{
        require(file.canonicalFile==file.absoluteFile)
        if(file.exists()){
            val st=Os.lstat(file.path)
            require(OsConstants.S_ISREG(st.st_mode)&&st.st_nlink.toLong()==1L)
        }
        return file
    }
    fun directory(dir:File,key:String):File{
        require(p.sha.matches(key))
        val root=File(dir,PREFIX+key)
        require(root.canonicalFile==root.absoluteFile)
        require(root.isDirectory||root.mkdir())
        return root
    }
    private val scratchName=Regex("(?:base-[01]\\.raw|state-[01]\\.raw|first\\.(?:raw|cache)|second\\.(?:raw|cache)|apply\\.cache|predictor\\.raw|merge-mass\\.raw|(?:base|state)\\.signed(?:\\.new|\\.bak)?)")
    fun release(root:File){
        require(root.name.matches(Regex("$PREFIX[0-9a-f]{64}")))
        if(root.isDirectory&&root.canonicalFile==root.absoluteFile){
            root.listFiles().orEmpty().filter{it.name.matches(scratchName)}.forEach{file->
                if(file.isFile&&file.canonicalFile==file.absoluteFile)
                    runCatching{checked(file).delete()}
            }
            root.delete()
        }
    }
    fun clear(dir:File){
        dir.listFiles().orEmpty().filter{it.name.matches(Regex("$PREFIX[0-9a-f]{64}"))}.forEach(::release)
    }
    // Actual allocated scratch can be reclaimed/reused; sparse length is
    // not treated as allocated space or appended to the available budget.
    fun allocated(dir:File):Long{
        if(!dir.isDirectory)return 0
        require(dir.canonicalFile==dir.absoluteFile)
        var bytes=0L
        for(file in dir.listFiles().orEmpty().filter{it.name.matches(scratchName)}){
            checked(file)
            if(file.isFile){val st=Os.lstat(file.path);bytes=Math.addExact(bytes,Math.multiplyExact(st.st_blocks,512L))}
        }
        return bytes
    }
    fun disk(g:NexusArtworkLattice.Geometry,detail:NexusArtworkLattice.Geometry,targetBytes:Long):Long{
        require(targetBytes>0)
        val base=extent(g);val state=extent(detail)
        val mass=Math.multiplyExact(Math.multiplyExact(detail.w.toLong(),detail.h.toLong()),4L)
        val journal=Math.multiplyExact(detail.tiles.size.toLong(),Math.addExact(detail.nativeCount.toLong()*4,NexusCanvasWindowJournal.OVERHEAD))
        // Both independently replayable velocities, predictor, A/B state,
        // exact base and temporary merge mass. Allow scratch slack and
        // signed metadata without claiming full resident memory is needed.
        val solvePeak=Math.addExact(Math.addExact(Math.addExact(base,Math.multiplyExact(state,6L)),mass),Math.addExact(Math.multiplyExact(journal,2L),1L shl 20))
        val rgba=Math.multiplyExact(Math.multiplyExact(g.tileW.toLong(),g.tileH.toLong()),4L)
        val applyCache=Math.multiplyExact(g.tiles.size.toLong(),Math.addExact(rgba,NexusCanvasWindowJournal.OVERHEAD))
        // Solver scratch is released after the last exact committed state.
        // Do not add mutually exclusive phase maxima and unnecessarily
        // deny large output. Actual application keeps its own pixel journal
        // only until the completed ordinary canvas result is retained.
        val applyPeak=Math.addExact(Math.addExact(base,state),Math.addExact(Math.addExact(applyCache,targetBytes),1L shl 20))
        return maxOf(solvePeak,applyPeak)
    }
    private fun hash(file:File,cancel:()->Unit):String{
        checked(file);require(file.isFile)
        val length=file.length();val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(131072).use{input->
            val bytes=ByteArray(131072);var seen=0L
            while(true){cancel();val n=input.read(bytes);if(n<0)break;if(n>0){md.update(bytes,0,n);seen=Math.addExact(seen,n.toLong())}}
            require(seen==length&&file.length()==length)
        }
        return p.hex(md.digest())
    }
    private fun offset(g:NexusArtworkLattice.Geometry,c:Int,y:Int,x:Int):Long=
        ((c.toLong()*g.h+y)*g.w+x)*4L
    private fun bytes(values:FloatArray):ByteArray{
        val out=ByteBuffer.allocate(Math.multiplyExact(values.size,4)).order(ByteOrder.LITTLE_ENDIAN)
        for(v in values){require(v.isFinite());out.putFloat(v)}
        return out.array()
    }
    private fun unpack(data:ByteArray):FloatArray{
        val view=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(data.size/4){view.float.also{require(it.isFinite())}}
    }
    private fun read(input:RandomAccessFile,at:Long,row:ByteArray,count:Int):ByteBuffer{
        require(count>=0&&count.toLong()*4<=row.size)
        input.seek(at);input.readFully(row,0,count*4)
        return ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN)
    }
    private fun reset(file:File,length:Long):RandomAccessFile{
        val handle=RandomAccessFile(checked(file),"rw")
        try{handle.setLength(0);handle.setLength(length);return handle}
        catch(t:Throwable){handle.close();throw t}
    }
    class Snapshot internal constructor(val file:File,val geometry:NexusArtworkLattice.Geometry,val step:Int,val sha:String){
        fun slice(tile:NexusArtworkLattice.Tile,cancel:()->Unit):FloatArray{
            val g=geometry;require(tile in g.tiles&&file.length()==extent(g))
            val values=FloatArray(g.nativeCount);val row=ByteArray(g.tw*4)
            RandomAccessFile(checked(file),"r").use{input->
                for(c in 0 until g.channels)for(y in 0 until g.th){
                    cancel();val view=read(input,offset(g,c,tile.y+y,tile.x),row,g.tw)
                    for(x in 0 until g.tw)values[(c*g.th+y)*g.tw+x]=view.float.also{require(it.isFinite())}
                }
            }
            return values
        }
    }
    private fun marker(root:File,name:String):AtomicFile{
        val file=checked(File(root,name+".signed"))
        checked(File(root,file.name+".bak"));checked(File(root,file.name+".new"))
        return AtomicFile(file)
    }
    private fun load(root:File,name:String,key:String,g:NexusArtworkLattice.Geometry,steps:Int,cancel:()->Unit):Snapshot?{
        val body=NexusPhoneReview.load(marker(root,name))?:return null
        require(body.getString("schema")==SCHEMA&&body.getString("key")==key&&body.getLong("bytes")==extent(g)){"E_INTEGRITY: paged Artwork state scope changed"}
        val step=body.getInt("step");require(step in 0..steps)
        val slot=body.getInt("slot");require(slot in 0..1)
        val file=checked(File(root,"$name-$slot.raw"));val digest=body.getString("sha256")
        require(file.isFile&&file.length()==extent(g)&&p.sha.matches(digest)&&hash(file,cancel)==digest){"E_INTEGRITY: paged Artwork state bytes changed"}
        return Snapshot(file,g,step,digest)
    }
    private fun commit(root:File,name:String,key:String,g:NexusArtworkLattice.Geometry,step:Int,slot:Int,cancel:()->Unit):Snapshot{
        val file=checked(File(root,"$name-$slot.raw"));require(file.length()==extent(g))
        val sha=hash(file,cancel);cancel()
        NexusPhoneReview.save(marker(root,name),JSONObject().put("schema",SCHEMA).put("key",key)
            .put("bytes",extent(g)).put("step",step).put("slot",slot).put("sha256",sha))
        return Snapshot(file,g,step,sha)
    }
    private fun weights(n:Int)=FloatArray(n){sin(Math.PI*(it+.5)/n).let{v->(v*v).toFloat()}}
    /** Same Float operations and tile traversal as the resident solver.
     * Add into private raw rows, then normalize each complete cell only
     * after every contributing native window is present. */
    private fun field(root:File,g:NexusArtworkLattice.Geometry,target:File,cancel:()->Unit,evaluate:(NexusArtworkLattice.Tile)->FloatArray){
        val massFile=checked(File(root,"merge-mass.raw"))
        val massExtent=Math.multiplyExact(Math.multiplyExact(g.w.toLong(),g.h.toLong()),4L)
        val row=ByteArray(g.tw*4);val massRow=ByteArray(g.tw*4)
        val wx=weights(g.tw);val wy=weights(g.th)
        reset(target,extent(g)).use{sum->
            reset(massFile,massExtent).use{mass->
                for(tile in g.tiles){
                    cancel();val v=evaluate(tile)
                    require(v.size==g.nativeCount&&v.all(Float::isFinite)){"E_INTEGRITY: incomplete native paged velocity"}
                    for(y in 0 until g.th){
                        cancel()
                        val massAt=((tile.y+y).toLong()*g.w+tile.x)*4
                        val m=read(mass,massAt,massRow,g.tw)
                        for(x in 0 until g.tw){val i=x*4;m.putFloat(i,m.getFloat(i)+wx[x]*wy[y])}
                        mass.seek(massAt);mass.write(massRow)
                        for(c in 0 until g.channels){
                            val at=offset(g,c,tile.y+y,tile.x);val a=read(sum,at,row,g.tw)
                            for(x in 0 until g.tw){
                                val i=x*4;val q=(c*g.th+y)*g.tw+x
                                a.putFloat(i,a.getFloat(i)+wx[x]*wy[y]*v[q])
                            }
                            sum.seek(at);sum.write(row)
                        }
                    }
                }
                val values=ByteArray(CHUNK*4);val masses=ByteArray(CHUNK*4)
                val cells=g.w.toLong()*g.h
                for(c in 0 until g.channels){var position=0L;while(position<cells){
                    cancel();val n=minOf(CHUNK.toLong(),cells-position).toInt()
                    val at=(c*cells+position)*4
                    val a=read(sum,at,values,n);val m=read(mass,position*4,masses,n)
                    for(i in 0 until n){val weight=m.getFloat(i*4);require(weight>0f)
                        val value=a.getFloat(i*4)/weight;require(value.isFinite());a.putFloat(i*4,value)}
                    sum.seek(at);sum.write(values,0,n*4);position+=n
                }}
                sum.fd.sync()
            }
        }
        massFile.delete()
    }
    fun base(root:File,key:String,g:NexusArtworkLattice.Geometry,cancel:()->Unit,evaluate:(NexusArtworkLattice.Tile)->FloatArray):Snapshot{
        load(root,"base",key,g,0,cancel)?.let{return it}
        val file=File(root,"base-0.raw");field(root,g,file,cancel,evaluate)
        return commit(root,"base",key,g,0,0,cancel)
    }
    private fun unsigned(bytes:ByteArray,at:Int):Double{
        var n=0L;repeat(4){i->n=n or ((bytes[at+i].toInt() and 255).toLong() shl (8*i))}
        return (n+.5)/4294967296.0
    }
    /** Exact existing deterministic source-coordinate noise, streamed in
     * channel-major order into the same raw Float representation. */
    private fun noise(file:File,g:NexusArtworkLattice.Geometry,seed:String,cancel:()->Unit){
        require(p.sha.matches(seed))
        val md=MessageDigest.getInstance("SHA-256")
        val prefix=("nexus.artwork-shared-heun/1/noise/"+seed+"/${g.w}/${g.h}/${g.channels}/").toByteArray(Charsets.UTF_8)
        val coordinate=ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        val row=ByteBuffer.allocate(CHUNK*4).order(ByteOrder.LITTLE_ENDIAN)
        reset(file,extent(g)).use{out->
            for(c in 0 until g.channels)for(y in 0 until g.h){
                cancel()
                for(x in 0 until g.w){
                    coordinate.clear();coordinate.putInt(c).putInt(x).putInt(y);md.update(prefix);val h=md.digest(coordinate.array())
                    row.putFloat((sqrt(-2*ln(unsigned(h,0)))*cos(2*PI*unsigned(h,4))).toFloat())
                    if(!row.hasRemaining()){out.write(row.array());row.clear()}
                }
            }
            if(row.position()>0)out.write(row.array(),0,row.position())
            require(out.filePointer==extent(g));out.fd.sync()
        }
    }
    private fun combine(g:NexusArtworkLattice.Geometry,state:File,first:File,second:File?,target:File,dt:Float,cancel:()->Unit){
        val a=ByteArray(CHUNK*4);val z=ByteArray(CHUNK*4);val s=ByteArray(CHUNK*4)
        RandomAccessFile(checked(state),"r").use{initial->RandomAccessFile(checked(first),"r").use{v->
            val secondInput=second?.let{RandomAccessFile(checked(it),"r")}
            try{reset(target,extent(g)).use{out->
                var at=0L;while(at<g.count.toLong()){
                    cancel();val n=minOf(CHUNK.toLong(),g.count.toLong()-at).toInt()
                    val x=read(initial,at*4,s,n);val y=read(v,at*4,a,n);val q=secondInput?.let{read(it,at*4,z,n)}
                    for(i in 0 until n){
                        val old=x.getFloat(i*4);val f=y.getFloat(i*4)
                        val next=if(q==null)old+dt*f else old+dt*0.5f*(f+q.getFloat(i*4))
                        require(next.isFinite());x.putFloat(i*4,next)
                    }
                    out.write(s,0,n*4);at+=n
                };out.fd.sync()
            }}finally{secondInput?.close()}
        }}
    }
    data class Request(val wire:String,val evaluate:()->FloatArray)
    private fun velocity(root:File,key:String,g:NexusArtworkLattice.Geometry,state:Snapshot,time:Float,half:String,target:File,cancel:()->Unit,
                         prepare:(NexusArtworkLattice.Tile,FloatArray,Float)->Request){
        val scope=p.digest("$key/$SCHEMA/$half/${state.sha}/${time.toRawBits()}")
        RandomAccessFile(checked(File(root,"$half.cache")),"rw").use{backing->
            val sample=Math.multiplyExact(g.nativeCount,4)
            val cap=Math.multiplyExact(g.tiles.size.toLong(),sample.toLong()+NexusCanvasWindowJournal.OVERHEAD)
            val journal=NexusCanvasWindowJournal(backing,sample,scope,cancel){i->require(i<g.tiles.size.toLong()&&backing.length()<=cap)}
            field(root,g,target,cancel){tile->
                val request=prepare(tile,state.slice(tile,cancel),time)
                val raw=journal.next(request.wire){
                    bytes(request.evaluate()).also{require(it.size==sample)}
                }
                unpack(raw)
            }
            require(journal.index==g.tiles.size.toLong());backing.fd.sync()
        }
    }
    fun solve(root:File,key:String,g:NexusArtworkLattice.Geometry,steps:Int,seed:String,cancel:()->Unit,progress:(Int)->Unit,
              prepare:(NexusArtworkLattice.Tile,FloatArray,Float)->Request):Snapshot{
        require(steps>0)
        var current=load(root,"state",key,g,steps,cancel)?:run{
            noise(File(root,"state-0.raw"),g,seed,cancel);commit(root,"state",key,g,0,0,cancel)
        }
        val first=checked(File(root,"first.raw"));val second=checked(File(root,"second.raw"))
        val predictor=checked(File(root,"predictor.raw"));val dt=1f/steps
        fun releaseSolverScratch(previous:File){
            for(file in listOf(previous,first,second,predictor,File(root,"first.cache"),File(root,"second.cache"))){
                checked(file)
                if(file.exists())require(file.delete()){"E_RESOURCE: exact solver scratch could not be released"}
            }
        }
        // A kill can follow the signed final marker but precede transient
        // cleanup. Only after reopening and hashing that exact committed
        // state is it safe to recover the application phase's disk grant.
        if(current.step==steps){
            val other=if(current.file.name=="state-0.raw")"state-1.raw" else "state-0.raw"
            releaseSolverScratch(File(root,other))
        }else{
            // A nonfinal committed state cannot authorize old application
            // pixels. This exact work-local derived cache is disposable;
            // reclaim it before asking the solver for its own phase grant.
            val stale=checked(File(root,"apply.cache"))
            if(stale.exists())require(stale.delete()){"E_RESOURCE: stale derived application cache could not be released"}
        }
        for(i in current.step until steps){
            cancel()
            velocity(root,key,g,current,i.toFloat()/steps,"first",first,cancel,prepare)
            combine(g,current.file,first,null,predictor,dt,cancel)
            val trial=Snapshot(predictor,g,i,hash(predictor,cancel))
            velocity(root,key,g,trial,(i+1).toFloat()/steps,"second",second,cancel,prepare)
            val nextSlot=if(current.file.name=="state-0.raw")1 else 0
            val next=checked(File(root,"state-$nextSlot.raw"))
            combine(g,current.file,first,second,next,dt,cancel)
            val previous=current.file
            current=commit(root,"state",key,g,i+1,nextSlot,cancel)
            // Exact committed new state owns recovery; transient velocity
            // journals only serve the half-step until this atomic boundary.
            releaseSolverScratch(previous)
            progress(i+1)
        }
        return current
    }

    /** Exact final native application windows. Reopen only the bytes bound
     * to the actually selected parent, immutable final field and complete
     * native request. Caller independently reassembles all overlap and
     * validates real source alpha, hidden bytes and cell means again. */
    fun <T> apply(root:File,key:String,g:NexusArtworkLattice.Geometry,cancel:()->Unit,
                  render:(NexusCanvasWindowJournal)->T):T{
        require(p.sha.matches(key))
        val sample=Math.multiplyExact(Math.multiplyExact(g.tileW,g.tileH),4)
        val maximum=Math.multiplyExact(g.tiles.size.toLong(),Math.addExact(sample.toLong(),NexusCanvasWindowJournal.OVERHEAD))
        return RandomAccessFile(checked(File(root,"apply.cache")),"rw").use{backing->
            val journal=NexusCanvasWindowJournal(backing,sample,key,cancel){i->
                require(i<g.tiles.size.toLong()&&backing.length()<=maximum)
            }
            val result=render(journal)
            require(journal.index==g.tiles.size.toLong())
            backing.fd.sync()
            result
        }
    }
}
