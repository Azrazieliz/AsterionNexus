package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/** Native K06 acquisition from existing verified ordinary videos, not
 * generated animation receipts, screen screenshots, prescribed rigs or
 * guessed gestures. Use a genuine contiguous presentation-time window,
 * full-resolution decoded frames, no audio, no interpolation or frame
 * repetition. A small work slice is not a limit on the source timeline.
 * Motion remains anonymous screen-space evidence, not anatomical identity,
 * physical causality or a promise to loop an arbitrary recording. */
internal object NexusOrdinaryMotionDiscovery {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.ordinary-library-motion-study/1"
    private const val BACKOFF=30L*60*1000
    private data class Task(val sha:String,val location:Long,val start:Long,val bytes:Long,val attempt:String)
    private data class Frame(val uri:Uri,val sha:String,val time:Long)
    private data class Observation(val frames:List<Frame>,val fps:Int,val next:Long,val duration:Long,
                                   val track:Int,val cadenceError:Long,val decode:JSONObject,val termination:String,val windows:Int=1)
    internal class Inconclusive(message:String):IllegalStateException(message)
    private class Exhausted(message:String):IllegalStateException(message)
    private class Equivalent(val namespace:String,val signature:String):IllegalStateException("Measured native Motion already retained")
    private class Unsupported(message:String):IllegalStateException(message)
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-ordinary-motion-discovery.db",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(slot INTEGER PRIMARY KEY,last_location INTEGER NOT NULL)")
            db.execSQL("INSERT INTO frontier VALUES(1,0)")
            db.execSQL("""CREATE TABLE candidates(sha TEXT PRIMARY KEY,location INTEGER NOT NULL,bytes INTEGER NOT NULL,
                after_us INTEGER NOT NULL DEFAULT 0,due INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'candidate',
                namespace TEXT NOT NULL DEFAULT '',source_stamp TEXT NOT NULL DEFAULT '')""")
            db.execSQL("CREATE INDEX motion_due ON candidates(state,due)")
            signatures(db)
        }
        private fun signatures(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE motion_signatures(sha TEXT NOT NULL,namespace TEXT NOT NULL,start_us INTEGER NOT NULL,
                mask TEXT NOT NULL,cycle INTEGER NOT NULL,duration_us INTEGER NOT NULL,signature TEXT NOT NULL,
                PRIMARY KEY(sha,namespace))""")
            db.execSQL("CREATE INDEX motion_similarity ON motion_signatures(sha,mask,cycle,duration_us)")
            db.execSQL("""CREATE TABLE motion_intervals(sha TEXT NOT NULL,start_us INTEGER NOT NULL,end_us INTEGER NOT NULL,
                outcome TEXT NOT NULL,related_namespace TEXT NOT NULL,signature_sha TEXT NOT NULL,PRIMARY KEY(sha,start_us))""")
            db.execSQL("""CREATE TABLE exact_motion_captures(sha TEXT NOT NULL,capture TEXT NOT NULL,namespace TEXT NOT NULL,
                signature_sha TEXT NOT NULL,PRIMARY KEY(sha,capture))""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2)
            db.execSQL("ALTER TABLE candidates ADD COLUMN source_stamp TEXT NOT NULL DEFAULT ''")
            signatures(db)
            // Recover the existing signed first interval and continue, not
            // discard its Knowledge or replay the entire video.
            db.execSQL("UPDATE candidates SET state='candidate',due=0 WHERE state='retained'")
        }
        fun seed(c:Context):Boolean{
            val db=writableDatabase
            val after=db.rawQuery("SELECT last_location FROM frontier WHERE slot=1",null).use{check(it.moveToFirst());it.getLong(0)}
            val roster=NexusRegistry(c).videoMotionCandidatesAfter(after,64)
            db.beginTransactionNonExclusive()
            try{
                for(row in roster.items){
                    if(!p.sha.matches(row.sha256)||row.length<=0||row.locationId<=0)continue
                    // Temporary device episodes and publication staging are
                    // never ordinary permanent Library evidence.
                    if(row.sourceKind==NexusDeviceEpisodes.KIND||NexusRegistry(c).isPublicationStaging(row.sha256))continue
                    db.execSQL("INSERT OR IGNORE INTO candidates(sha,location,bytes) VALUES(?,?,?)",
                        arrayOf(row.sha256,row.locationId,row.length))
                }
                db.execSQL("UPDATE frontier SET last_location=? WHERE slot=1",arrayOf(roster.cursor))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return roster.items.isNotEmpty()
        }
        fun next():Task?=readableDatabase.rawQuery("""SELECT sha,location,after_us,bytes,namespace FROM candidates
            WHERE state='candidate' AND due<=? ORDER BY due,location LIMIT 1""",arrayOf(System.currentTimeMillis().toString())).use{r->
            if(r.moveToFirst())Task(r.getString(0),r.getLong(1),r.getLong(2),r.getLong(3),r.getString(4))else null
        }
        fun result(task:Task,state:String,after:Long=task.start,due:Long=0,namespace:String=""){
            writableDatabase.execSQL("UPDATE candidates SET state=?,after_us=?,due=?,namespace=? WHERE sha=? AND location=? AND after_us=?",
                arrayOf(state,after,due,namespace,task.sha,task.location,task.start))
        }
        fun defer(task:Task){
            writableDatabase.execSQL("UPDATE candidates SET due=? WHERE sha=? AND location=? AND after_us=?",
                arrayOf(System.currentTimeMillis()+BACKOFF,task.sha,task.location,task.start))
        }
        fun stamp(task:Task):String=readableDatabase.rawQuery("SELECT source_stamp FROM candidates WHERE sha=? AND location=?",
            arrayOf(task.sha,task.location.toString())).use{it.moveToFirst();it.getString(0)}
        fun stamp(task:Task,value:String){
            writableDatabase.execSQL("UPDATE candidates SET source_stamp=? WHERE sha=? AND location=? AND bytes=?",
                arrayOf(value,task.sha,task.location,task.bytes))
        }
        fun equivalentTo(task:Task,signature:JSONObject,s:CancellationSignal):String?{
            val duration=signature.getLong("durationUs")
            val wanted=signature.getString("mask")
            return readableDatabase.rawQuery("""SELECT namespace,signature FROM motion_signatures WHERE sha=? AND mask=? AND cycle=?
                AND duration_us BETWEEN ? AND ?""",arrayOf(task.sha,wanted,if(signature.getBoolean("cyclic"))"1"else "0",
                (duration*85/100).toString(),(duration*118/100).toString()),s).use{rows->
                while(rows.moveToNext()){
                    s.throwIfCanceled()
                    if(equivalent(signature,JSONObject(rows.getString(1))))return@use rows.getString(0)
                }
                null
            }
        }
        fun exact(task:Task,capture:String):Pair<String,String>?=readableDatabase.rawQuery(
            "SELECT namespace,signature_sha FROM exact_motion_captures WHERE sha=? AND capture=?",arrayOf(task.sha,capture)).use{r->
            if(r.moveToFirst())r.getString(0) to r.getString(1)else null
        }
        fun progress(task:Task,next:Long,state:String,outcome:String,namespace:String="",signature:String="",capture:String=""){
            val db=writableDatabase
            db.beginTransactionNonExclusive()
            try{
                db.execSQL("INSERT OR REPLACE INTO motion_intervals VALUES(?,?,?,?,?,?)",
                    arrayOf(task.sha,task.start,next,outcome,namespace,signature))
                if(capture.isNotBlank()&&namespace.isNotBlank()&&signature.isNotBlank())
                    db.execSQL("INSERT OR IGNORE INTO exact_motion_captures VALUES(?,?,?,?)",arrayOf(task.sha,capture,namespace,signature))
                result(task,state,next,System.currentTimeMillis())
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun retained(task:Task,namespace:String,proof:JSONObject,signature:JSONObject){
            val db=writableDatabase
            val timestamps=proof.getJSONArray("timestampsUs")
            val next=maxOf(task.start+1L,proof.optLong("nextCaptureUs",timestamps.getLong(timestamps.length()-1)))
            val duration=proof.getLong("sourceDurationUs")
            db.beginTransactionNonExclusive()
            try{
                db.execSQL("INSERT OR REPLACE INTO motion_signatures VALUES(?,?,?,?,?,?,?)",arrayOf(task.sha,namespace,timestamps.getLong(0),
                    signature.getString("mask"),if(signature.getBoolean("cyclic"))1 else 0,signature.getLong("durationUs"),signature.toString()))
                db.execSQL("INSERT OR REPLACE INTO motion_intervals VALUES(?,?,?,?,?,?)",
                    arrayOf(task.sha,task.start,next,"retained",namespace,p.digest(signature)))
                db.execSQL("INSERT OR REPLACE INTO exact_motion_captures VALUES(?,?,?,?)",
                    arrayOf(task.sha,captureKey(proof),namespace,p.digest(signature)))
                result(task,if(next>=duration)"exhausted"else "candidate",next,System.currentTimeMillis())
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** A capture can span any number of ordinary decode work slices.
     * Frames are private temporary derived study observations, not local
     * Library originals. Keep only the current exact source trajectory,
     * bound to its candidate cursor, until it is signed or resolved. */
    private class Pending(c:Context,private val task:Task,private val s:CancellationSignal){
        private val root=File(c.cacheDir.canonicalFile,"nexus-ordinary-motion-pending")
        private val dir=File(root,task.sha)
        private val journal:android.util.AtomicFile
        private val frames=ArrayList<Frame>()
        private var fps=0;private var track=-1;private var duration=0L
        private var decode=JSONObject();private var error=0L;private var next=task.start;private var termination="work-slice"
        private var windows=0;private var storage=0L
        init{
            require(p.sha.matches(task.sha)&&root.canonicalFile==root&&(root.isDirectory||root.mkdir())&&dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdir()))
            journal=android.util.AtomicFile(File(dir,"capture.json"))
            val old=try{journal.openRead().use{input->
                val bytes=input.channel.size();require(NexusJournalWire.admitLocal(bytes))
                JSONObject(input.readBytes().toString(Charsets.UTF_8))
            }}catch(_:java.io.FileNotFoundException){null}
            if(old!=null&&old.optString("sha")==task.sha&&old.optLong("location")==task.location&&old.optLong("sourceBytes")==task.bytes&&old.optLong("start")==task.start){
                try{
                    fps=old.getInt("fps");track=old.getInt("track");duration=old.getLong("duration")
                    decode=old.getJSONObject("decode");error=old.getLong("error");next=old.getLong("next");termination=old.getString("termination")
                    windows=old.getInt("windows");val rows=old.getJSONArray("frames")
                    for(i in 0 until rows.length()){
                        s.throwIfCanceled();val row=rows.getJSONObject(i);val file=file(i)
                        require(file.isFile&&file.length()==row.getLong("bytes")&&digest(file,s)==row.getString("sha"))
                        storage=Math.addExact(storage,file.length());frames.add(Frame(Uri.fromFile(file),row.getString("sha"),row.getLong("time")))
                    }
                    require(frames.isNotEmpty()&&frames.zipWithNext().all{(a,b)->a.time<b.time})
                }catch(cancel:OperationCanceledException){throw cancel}
                catch(_:Exception){clear()}
            }else clear()
            // A crash before atomic metadata commit must not make an
            // unbound raster eligible. Delete only our own ordinal files.
            dir.listFiles()?.forEach{file->
                val ordinal=Regex("frame-([0-9]+)\\.png").matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull()
                if(ordinal!=null&&ordinal>=frames.size&&file.canonicalFile==file)file.delete()
            }
        }
        private fun file(i:Int)=File(dir,"frame-$i.png").also{require(it.canonicalFile==it)}
        fun clear(){
            journal.delete()
            dir.listFiles()?.forEach{file->if(Regex("frame-[0-9]+\\.png").matches(file.name)&&file.canonicalFile==file)file.delete()}
            frames.clear();fps=0;track=-1;duration=0;decode=JSONObject();error=0;next=task.start;termination="work-slice";windows=0;storage=0
        }
        fun count()=frames.size
        fun anchor()=frames.lastOrNull()?.time?:task.start
        fun clock()=fps
        fun bytes()=storage
        fun pending()=termination=="work-slice"
        fun resumeResource(){termination="work-slice";next=anchor();if(frames.isNotEmpty())save()}
        fun observation()=Observation(frames.toList(),fps,next,duration,track,error,decode,termination,windows)
        private fun save(){
            val row=JSONObject().put("schema","nexus.pending-ordinary-motion/1").put("sha",task.sha).put("location",task.location)
                .put("sourceBytes",task.bytes).put("start",task.start).put("fps",fps).put("track",track).put("duration",duration)
                .put("decode",decode).put("error",error).put("next",next).put("termination",termination).put("windows",windows)
                .put("frames",JSONArray(frames.mapIndexed{i,frame->JSONObject().put("sha",frame.sha).put("time",frame.time).put("bytes",file(i).length())}))
            val bytes=p.utf8(row.toString());require(NexusJournalWire.admitLocal(bytes.size.toLong())&&bytes.size.toLong()<=NexusPhoneBudget.spendable(dir))
            val out=journal.startWrite();try{out.write(bytes);journal.finishWrite(out)}catch(failure:Throwable){journal.failWrite(out);throw failure}
        }
        fun seal(reason:String){
            require(frames.size>=4&&fps>0)
            termination=reason;next=frames.last().time;save()
        }
        // Only the exact observed prefix is proposed after a real native
        // host-size refusal. The omitted suffix is still on the immutable
        // Library original and resumes from the prefix's last clock sample.
        // Do not claim full capture/action completion or modify user files.
        fun shortenForResource(prefix:Int){
            require(prefix in 4 until frames.size&&fps>0)
            val oldSize=frames.size;val tail=frames.subList(prefix,oldSize).toList()
            val oldStorage=storage;val oldError=error;val oldNext=next;val oldTermination=termination
            frames.subList(prefix,oldSize).clear()
            try{
                storage=frames.indices.fold(0L){sum,i->Math.addExact(sum,file(i).length())}
                error=frames.indices.maxOf{i->abs(frames[i].time-(frames.first().time+(i*1_000_000L+fps/2)/fps))}
                next=frames.last().time;termination="resource-window";save()
            }catch(failure:Throwable){
                frames.addAll(tail);storage=oldStorage;error=oldError;next=oldNext;termination=oldTermination;throw failure
            }
            // Atomic journal is already durable; unbound scratch files
            // are also removed automatically after restart.
            for(i in prefix until oldSize)file(i).delete()
        }
        fun append(window:Observation,maximum:Long){
            if(window.frames.isEmpty()){
                // A slow decoder slice may retry without discarding an
                // existing complete prefix or falsely reporting completion.
                if(window.termination!="end-of-source")throw IllegalStateException("No new Motion decode evidence in work slice")
                if(frames.isEmpty()){track=window.track;duration=window.duration;decode=window.decode}
                termination="end-of-source";next=duration
                if(frames.isNotEmpty())save()
                return
            }
            var first=0
            if(frames.isNotEmpty()){
                val overlap=window.frames.first();val old=frames.last()
                if(overlap.time!=old.time||overlap.sha!=old.sha||window.track!=track||window.duration!=duration||
                    !p.same(window.decode,decode)||(window.fps>0&&fps>0&&window.fps!=fps)){
                    if(frames.size>=4&&fps>0){termination="clock-or-raster-boundary";next=maxOf(old.time+1,overlap.time);save();return}
                    throw Inconclusive("No exact shared Motion boundary")
                }
                first=1
            }else{track=window.track;duration=window.duration;decode=window.decode}
            if(fps<=0)fps=window.fps
            var added=0
            for(i in first until window.frames.size){
                s.throwIfCanceled();val frame=window.frames[i]
                val expected=if(frames.isNotEmpty()&&fps>0)frames.first().time+(frames.size*1_000_000L+fps/2)/fps else frame.time
                val drift=abs(frame.time-expected)
                if(fps>0&&drift>maxOf(1000L,50_000L/fps)){
                    termination="clock-drift-boundary";next=frame.time
                    if(frames.isNotEmpty())save()
                    return
                }
                val source=File(checkNotNull(frame.uri.path));val target=file(frames.size)
                require(source.canonicalFile==source&&source.isFile&&source.length()>0)
                // Pending PNG observations and the full-resolution RGBA
                // originals used by native tracking coexist at production.
                val rasterBytes=Math.multiplyExact(Math.multiplyExact(decode.getLong("width"),decode.getLong("height")),4L)
                val combined=Math.addExact(Math.addExact(storage,source.length()),Math.multiplyExact(frames.size.toLong()+1,rasterBytes))
                if(combined>maximum){
                    require(frames.size>=4&&fps>0){"Complete four-frame original Motion does not fit the storage grant"}
                    termination="resource-window";next=frame.time;save();return
                }
                val length=source.length()
                require(!target.exists())
                // Both are scoped cache directories on the same device.
                // Moving avoids a second file-sized temporary allocation.
                require(source.renameTo(target)){"Could not durably retain the measured frame"}
                try{require(target.length()==length&&digest(target,s)==frame.sha&&target.setReadOnly())}
                catch(failure:Throwable){target.delete();throw failure}
                storage=Math.addExact(storage,length);error=maxOf(error,drift);frames.add(Frame(Uri.fromFile(target),frame.sha,frame.time));added++
            }
            if(fps>0){
                // The first slice may have held one frame before clock
                // resolution. Recompute the exact global quantization now.
                error=frames.indices.maxOf{i->abs(frames[i].time-(frames.first().time+(i*1_000_000L+fps/2)/fps))}
                require(error<=maxOf(1000L,50_000L/fps))
            }
            if(added>0)windows=Math.incrementExact(windows)
            else if(window.termination=="work-slice")throw IllegalStateException("No additional exact Motion frame in work slice")
            termination=window.termination;next=window.next
            if(frames.isNotEmpty())save()
        }
    }
    private fun selected(c:Context,task:Task):NexusRegistry.Item{
        val item=NexusVideoInputs.selected(c,task.sha,task.location)
        require(item.length==task.bytes&&item.sourceKind!=NexusDeviceEpisodes.KIND&&
            !NexusRegistry(c).isPublicationStaging(task.sha)){"Ordinary Motion source changed"}
        return item
    }
    private fun source(c:Context,item:NexusRegistry.Item,task:Task,store:Store,s:CancellationSignal):ParcelFileDescriptor{
        s.throwIfCanceled()
        if(item.sourceKind=="cloud-verified")return NexusCloudRetention.openExactRemote(c,item)
        val registry=NexusRegistry(c)
        require(registry.localPresent(item)){"Selected original unavailable"}
        val original=registry.original(item)
        val fd=ParcelFileDescriptor.open(original,ParcelFileDescriptor.MODE_READ_ONLY)
        try{
            val before=android.system.Os.fstat(fd.fileDescriptor)
            val stamp=listOf(before.st_dev,before.st_ino,before.st_size,before.st_mtime,before.st_mtim.tv_nsec,
                before.st_ctime,before.st_ctim.tv_nsec).joinToString(":")
            if(before.st_size==item.length&&store.stamp(task)==stamp)return fd
            val hash=MessageDigest.getInstance("SHA-256")
            var seen=0L
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use{input->
                val block=ByteArray(32768)
                while(true){
                    s.throwIfCanceled();val n=input.read(block);if(n<0)break
                    if(n>0){seen+=n;require(seen<=item.length);hash.update(block,0,n)}
                }
            }
            require(seen==item.length&&p.hex(hash.digest())==item.sha256&&sameStat(before,android.system.Os.fstat(fd.fileDescriptor))){
                "Selected Motion source verification failed"
            }
            android.system.Os.lseek(fd.fileDescriptor,0L,android.system.OsConstants.SEEK_SET)
            store.stamp(task,stamp)
            return fd
        }catch(failure:Throwable){fd.close();throw failure}
    }
    private fun sameStat(a:android.system.StructStat,b:android.system.StructStat)=
        a.st_size==b.st_size&&a.st_ino==b.st_ino&&a.st_dev==b.st_dev&&
        a.st_mtime==b.st_mtime&&a.st_mtim.tv_nsec==b.st_mtim.tv_nsec&&
        a.st_ctime==b.st_ctime&&a.st_ctim.tv_nsec==b.st_ctim.tv_nsec
    /** Full decoded crop in ordinary SDR. If colour metadata is missing or
     * unsupported, use decoded luma only; this is explicitly a motion
     * observation, not an accepted colour reconstruction. No pixel sampling. */
    private fun frame(image:Image,format:MediaFormat,file:File,s:CancellationSignal):JSONObject{
        require(image.format==ImageFormat.YUV_420_888&&image.planes.size==3){"Flexible video raster unavailable"}
        val rect=image.cropRect;val width=rect.width();val height=rect.height()
        require(width>=12&&height>=12)
        val planes=image.planes
        val buffers=planes.map{it.buffer}
        val standard=if(format.containsKey(MediaFormat.KEY_COLOR_STANDARD))format.getInteger(MediaFormat.KEY_COLOR_STANDARD)else 0
        val range=if(format.containsKey(MediaFormat.KEY_COLOR_RANGE))format.getInteger(MediaFormat.KEY_COLOR_RANGE)else 0
        val transfer=if(format.containsKey(MediaFormat.KEY_COLOR_TRANSFER))format.getInteger(MediaFormat.KEY_COLOR_TRANSFER)else 0
        val colour=standard in setOf(MediaFormat.COLOR_STANDARD_BT601_NTSC,MediaFormat.COLOR_STANDARD_BT601_PAL,MediaFormat.COLOR_STANDARD_BT709)&&
            range in setOf(MediaFormat.COLOR_RANGE_FULL,MediaFormat.COLOR_RANGE_LIMITED)&&transfer==MediaFormat.COLOR_TRANSFER_SDR_VIDEO
        val full=range==MediaFormat.COLOR_RANGE_FULL
        fun sample(plane:Int,x:Int,y:Int):Int{
            val row=planes[plane];val buffer=buffers[plane]
            val index=buffer.position().toLong()+y.toLong()*row.rowStride+x.toLong()*row.pixelStride
            require(index in buffer.position().toLong() until buffer.limit().toLong()){"Video decoder plane stride mismatch"}
            return buffer.get(index.toInt()).toInt() and 255
        }
        val heap=Runtime.getRuntime()
        val free=heap.maxMemory()-(heap.totalMemory()-heap.freeMemory())
        require(width.toLong()*height*8L+width*4L<=free){"Insufficient working memory for native-resolution motion observation"}
        require(width.toLong()*height*4L<=NexusPhoneBudget.spendable(file.parentFile!!)){"Insufficient Motion staging space"}
        val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val row=IntArray(width)
        try{
            for(y in 0 until height){
                s.throwIfCanceled()
                for(x in 0 until width){
                    val sx=rect.left+x;val sy=rect.top+y
                    val l=sample(0,sx,sy).toDouble()
                    val yy=if(range==MediaFormat.COLOR_RANGE_LIMITED)(l-16)*255.0/219 else l
                    var r=yy;var g=yy;var b=yy
                    if(colour){
                        val u=sample(1,sx/2,sy/2)-128;val v=sample(2,sx/2,sy/2)-128
                        val cb=if(full)u.toDouble()else u*255.0/224
                        val cr=if(full)v.toDouble()else v*255.0/224
                        val hd=standard==MediaFormat.COLOR_STANDARD_BT709
                        r+=if(hd)1.5748*cr else 1.402*cr
                        g-=(if(hd).1873 else .344136)*cb+(if(hd).4681 else .714136)*cr
                        b+=if(hd)1.8556*cb else 1.772*cb
                    }
                    row[x]=(0xff shl 24) or (r.roundToInt().coerceIn(0,255) shl 16) or
                        (g.roundToInt().coerceIn(0,255) shl 8) or b.roundToInt().coerceIn(0,255)
                }
                bitmap.setPixels(row,0,width,0,y,width,1)
            }
            file.outputStream().use{out->check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));out.fd.sync()}
        }finally{bitmap.recycle()}
        return JSONObject().put("width",width).put("height",height).put("colorStandard",standard)
            .put("colorRange",range).put("colorTransfer",transfer).put("lumaOnly",!colour)
            .put("basis","decoded-cropped-presentation-raster").put("scaled",false)
    }
    private fun digest(file:File,s:CancellationSignal):String{
        val sha=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val bytes=ByteArray(32768);while(true){
            s.throwIfCanceled();val n=input.read(bytes);if(n<0)break;if(n>0)sha.update(bytes,0,n)
        }}
        return p.hex(sha.digest())
    }
    private fun observe(c:Context,item:NexusRegistry.Item,task:Task,stage:File,
                        admission:NexusNativeTaskOptions.Admission,store:Store,s:CancellationSignal,maximumFrames:Int,knownClock:Int,alreadyStored:Long):Observation{
        source(c,item,task,store,s).use{fd->
            val localStat=if(item.sourceKind=="cloud-verified")null else android.system.Os.fstat(fd.fileDescriptor)
            val ex=MediaExtractor()
            var codec:MediaCodec?=null
            var started=false
            try{
                ex.setDataSource(fd.fileDescriptor)
                val tracks=(0 until ex.trackCount).filter{ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
                if(tracks.size!=1)throw Unsupported("Video track ambiguous")
                val track=tracks.single();val format=ex.getTrackFormat(track)
                val duration=if(format.containsKey(MediaFormat.KEY_DURATION))format.getLong(MediaFormat.KEY_DURATION)else 0
                if(duration<=0)throw Unsupported("Original duration unknown")
                if(duration<=task.start)throw Exhausted("Motion source has no further clock interval")
                val mime=format.getString(MediaFormat.KEY_MIME)?:error("Video format unavailable")
                ex.selectTrack(track);ex.seekTo(task.start,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                val decoder=MediaCodec.createDecoderByType(mime);codec=decoder
                decoder.configure(format,null,null,0);decoder.start();started=true
                val info=MediaCodec.BufferInfo()
                var endIn=false;var endOut=false
                var fps=knownClock;var maxError=0L;var decode:JSONObject?=null;val desiredFrames=maximumFrames
                var termination="end-of-source"
                val frames=ArrayList<Frame>()
                var nextUs=task.start
                var stagedBytes=0L
                val stageMaximum=minOf(admission.maximumScratchStorageBytes,admission.maximumScratchWriteBytes)
                val begin=SystemClock.elapsedRealtime()
                while(!endOut){
                    s.throwIfCanceled()
                    if(SystemClock.elapsedRealtime()-begin>45_000L){termination="work-slice";if(frames.isNotEmpty())nextUs=frames.last().time;break}
                    if(!endIn){
                        val i=decoder.dequeueInputBuffer(5000L)
                        if(i>=0){
                            val buffer=decoder.getInputBuffer(i)?:error("Missing video input")
                            buffer.clear()
                            val pts=ex.sampleTime
                            // The decoder owns actual presentation order.
                            // Stop after its selected output interval, not a
                            // guessed packet timestamp or truncated GOP.
                            val n=if(pts<0)-1 else ex.readSampleData(buffer,0)
                            if(n<0){decoder.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);endIn=true}
                            else{
                                require(ex.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                                decoder.queueInputBuffer(i,0,n,pts,0);ex.advance()
                            }
                        }
                    }
                    val i=decoder.dequeueOutputBuffer(info,5000L)
                    if(i>=0)try{
                        val pts=info.presentationTimeUs
                        if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)endOut=true
                        if(info.size<=0||pts<task.start)continue
                        if(pts>=duration){termination="end-of-source";nextUs=duration;break}
                        if(frames.isNotEmpty()&&pts<=frames.last().time)throw Inconclusive("Non-monotonic presentation clock")
                        if(frames.size==1&&fps<=0){
                            fps=(1_000_000.0/(pts-frames.first().time)).roundToInt()
                            if(fps !in 1..240){termination="clock-unrepresentable";nextUs=pts;fps=0;break}
                        }
                        if(fps>0&&knownClock<=0){
                            val expected=frames.first().time+(frames.size*1_000_000L+fps/2)/fps
                            val drift=abs(pts-expected)
                            if(drift>maxOf(1000L,50_000L/fps)){
                                if(frames.isNotEmpty()){termination="clock-drift-boundary";nextUs=pts;break}
                                throw Inconclusive("Variable cadence is not a continuous finite native interval")
                            }
                            maxError=maxOf(maxError,drift)
                        }
                        val output=File(stage,"frame-${frames.size}.png")
                        val image=decoder.getOutputImage(i)?:error("Missing exact decoded frame")
                        val observed=image.use{frame(it,decoder.outputFormat,output,s)}
                        require(decode==null||p.same(decode!!,observed)){"Source raster configuration changed"}
                        decode=observed
                        val newExtent=Math.addExact(stagedBytes,output.length())
                        if(Math.addExact(alreadyStored,newExtent)>stageMaximum){
                            output.delete();require(frames.isNotEmpty()){"No additional Motion source frame fits the temporary storage grant"}
                            termination="resource-window";nextUs=pts;break
                        }
                        stagedBytes=newExtent
                        frames.add(Frame(Uri.fromFile(output),digest(output,s),pts))
                        nextUs=pts+1L
                        if(frames.size>=desiredFrames){
                            termination="resource-window"
                            // Preserve one real boundary observation for
                            // the next finite interval; never lose a clock
                            // edge by rounding to an invented frame time.
                            nextUs=pts;break
                        }
                    }finally{decoder.releaseOutputBuffer(i,false)}
                }
                if(localStat!=null){
                    val after=android.system.Os.fstat(fd.fileDescriptor)
                    require(sameStat(localStat,after)){"Local Motion original changed during decoding"}
                }
                if(endOut){termination="end-of-source";nextUs=duration}
                return Observation(frames,fps,nextUs.coerceAtMost(duration),duration,track,maxError,decode?:JSONObject(),termination)
            }finally{
                if(started)runCatching{codec?.stop()}
                codec?.release();ex.release()
            }
        }
    }
    internal fun requireNative(actual:JSONObject,proof:JSONObject){
        require(proof.getString("schema")==SCHEMA&&actual.getInt("clockHz")==proof.getInt("clockHz"))
        val roots=proof.getJSONArray("decodedFrameSha256")
        val evidence=actual.getJSONObject("correspondence").getJSONArray("rasters")
        require(roots.length()==evidence.length()&&roots.length()>=4)
        for(i in 0 until roots.length())require(roots.getString(i)==evidence.getJSONObject(i).getString("sha256"))
        val extent=actual.getJSONObject("correspondence").getJSONArray("sourceExtent")
        val drivers=actual.getJSONObject("drivers")
        val moving=drivers.keys().asSequence().any{id->
            val row=drivers.getJSONObject(id);val controls=row.optJSONArray("controls")?:return@any false
            row.optString("basis") in setOf("observed-finite-hermite","observed-periodic-hermite")&&
                row.optString("frame")=="normalised-screen-xy-down"&&controls.length()==roots.length()&&
                (1 until controls.length()).any{i->
                    val x=controls.getJSONArray(i);val first=controls.getJSONArray(0)
                    abs(x.getDouble(0)-first.getDouble(0))*extent.getInt(0)>=1.0||
                        abs(x.getDouble(1)-first.getDouble(1))*extent.getInt(1)>=1.0
                }
        }
        if(!moving)throw Inconclusive("Native source yielded no complete nonstationary reusable Motion path")
        require(actual.getJSONObject("correspondence").getString("schema")==NexusOriginalMotionRasters.TRANSPORT&&
            !actual.getJSONObject("correspondence").getBoolean("previewUsedAsEvidence"))
    }
    /** Exact reuse of a previously measured, bound input. Absolute clip
     * start is not part of a motion law; relative observed PTS, decoder
     * configuration and all decoded frame roots are. No approximation
     * can avoid actual native correspondence on unfamiliar observations. */
    private fun captureKey(proof:JSONObject):String{
        val times=proof.getJSONArray("timestampsUs")
        val start=times.getLong(0)
        return p.digest(JSONObject().put("frames",proof.getJSONArray("decodedFrameSha256"))
            .put("relativeClock",JSONArray((0 until times.length()).map{times.getLong(it)-start}))
            .put("clockHz",proof.getInt("clockHz")).put("decode",proof.getJSONObject("decode")))
    }
    /** Compare actual signed native screen trajectories, not clip titles,
     * durations alone, or high-level labels. Preserve full control paths to
     * evaluate shape at both sources' observed phases; no sparse preview
     * sample can erase an intermediate excursion. Only same-source,
     * same-region, same-loop, close-duration movement is suppressible. */
    internal fun trajectorySignature(actual:JSONObject,proof:JSONObject):JSONObject{
        requireNative(actual,proof)
        val extent=actual.getJSONObject("correspondence").getJSONArray("sourceExtent")
        val w=extent.getInt(0);val h=extent.getInt(1)
        val drivers=actual.getJSONObject("drivers")
        val paths=JSONObject()
        for(name in drivers.keys().asSequence().sorted()){
            val driver=drivers.getJSONObject(name)
            if(driver.optString("basis") !in setOf("observed-finite-hermite","observed-periodic-hermite"))continue
            val raw=driver.getJSONArray("controls");val first=raw.getJSONArray(0)
            val xy=List(raw.length()){i->
                val point=raw.getJSONArray(i)
                listOf((point.getDouble(0)-first.getDouble(0))*w,(point.getDouble(1)-first.getDouble(1))*h)
            }
            val peak=xy.maxOf{point->kotlin.math.hypot(point[0],point[1])}
            if(peak<1.0)continue
            val length=xy.zipWithNext().sumOf{(a,b)->kotlin.math.hypot(b[0]-a[0],b[1]-a[1])}
            paths.put(name,JSONObject().put("basis",driver.getString("basis")).put("controls",JSONArray(xy.map{JSONArray(it)}))
                .put("peak",peak).put("length",length))
        }
        require(paths.length()>0)
        val times=proof.getJSONArray("timestampsUs")
        return JSONObject().put("schema","nexus.measured-motion-similarity/1")
            .put("mask",paths.keys().asSequence().sorted().joinToString("|"))
            .put("cyclic",actual.getJSONObject("cycle").optBoolean("allDriversPeriodic"))
            .put("durationUs",times.getLong(times.length()-1)-times.getLong(0))
            .put("width",w).put("height",h).put("paths",paths)
    }
    internal fun equivalent(a:JSONObject,b:JSONObject):Boolean{
        if(a.optString("schema")!="nexus.measured-motion-similarity/1"||b.optString("schema")!=a.optString("schema")||
            a.getString("mask")!=b.getString("mask")||a.getBoolean("cyclic")!=b.getBoolean("cyclic")||
            a.getInt("width")!=b.getInt("width")||a.getInt("height")!=b.getInt("height"))return false
        val durationA=a.getLong("durationUs").toDouble();val durationB=b.getLong("durationUs").toDouble()
        if(minOf(durationA,durationB)<=0||abs(durationA-durationB)>maxOf(durationA,durationB)*0.15)return false
        val pathsA=a.getJSONObject("paths");val pathsB=b.getJSONObject("paths")
        fun point(raw:JSONArray,t:Double):DoubleArray{
            val x=t*(raw.length()-1);val i=x.toInt().coerceIn(0,raw.length()-1)
            val j=(i+1).coerceAtMost(raw.length()-1);val f=x-i
            val lo=raw.getJSONArray(i);val hi=raw.getJSONArray(j)
            return DoubleArray(2){axis->lo.getDouble(axis)*(1-f)+hi.getDouble(axis)*f}
        }
        for(name in pathsA.keys().asSequence()){
            val x=pathsA.getJSONObject(name);val y=pathsB.optJSONObject(name)?:return false
            if(x.getString("basis")!=y.getString("basis"))return false
            val peak=maxOf(x.getDouble("peak"),y.getDouble("peak"))
            val tolerance=maxOf(1.5,peak*0.08)
            if(abs(x.getDouble("peak")-y.getDouble("peak"))>tolerance||
                abs(x.getDouble("length")-y.getDouble("length"))>maxOf(x.getDouble("length"),y.getDouble("length"))*0.15+1.5)return false
            val px=x.getJSONArray("controls");val py=y.getJSONArray("controls")
            if(px.length()<4||py.length()<4)return false
            // Union of both exact phase grids covers every original
            // control, including a narrow excursion between sparse bins.
            for(n in listOf(px.length(),py.length()))for(i in 0 until n){
                val t=i.toDouble()/(n-1)
                val u=point(px,t);val v=point(py,t)
                if(kotlin.math.hypot(u[0]-v[0],u[1]-v[1])>tolerance)return false
            }
        }
        return true
    }
    @Synchronized fun runSlice(c:Context,s:CancellationSignal):Boolean=Store(c).use{store->
        val seeded=store.seed(c)
        val task=store.next()?:return@use seeded
        if(task.attempt.isNotBlank()){
            try{
                val existing=NexusKnowledgeFiles.current(c,task.attempt)
                if(existing!=null){
                    val observed=NexusVisualKnowledge.evaluation(c,existing,s).getJSONObject("motion")
                    // The native signed source survives loss of a catalogue
                    // convenience row. Use that authority rather than
                    // reconstructing observations from a title or URI.
                    val proof=observed.getJSONObject("ordinaryLibraryCapture")
                    existing.optJSONObject("autonomousStudy")?.optJSONObject("libraryMotion")?.let{require(p.same(it,proof))}
                    require(proof.getString("sourceSha256")==task.sha&&proof.getLong("sourceLocation")==task.location&&
                        proof.getLong("sourceBytes")==task.bytes)
                    store.retained(task,task.attempt,proof,trajectorySignature(observed,proof));Pending(c,task,s).clear();return@use true
                }
                // Failed/interrupted signing has no authority. The exact
                // same interval may be resumed without suppressing a work.
                store.result(task,"candidate")
            }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){
                s.throwIfCanceled();store.result(task,"candidate",due=System.currentTimeMillis()+BACKOFF,namespace=task.attempt)
                return@use seeded
            }
        }
        val item=try{selected(c,task)}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){
            store.result(task,"candidate",due=System.currentTimeMillis()+BACKOFF);return@use seeded
        }
        val creator=try{NexusApprovedCreateEdition.open(c,"E09",null,s)}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){
            return@use seeded
        }
        val admission=NexusIntegratedExecutables.retained(c,creator).admission
        try{
            NexusIntegratedExecutables.learningLease(c,"E09"){
                NexusPhoneBudget.exclusive(c,s){
                    NexusPortableStage.open(c.cacheDir.canonicalFile,s::throwIfCanceled).use{stage->
                        val pending=Pending(c,task,s)
                        val capacity=NexusMotionCapacity.available(c,admission,s,true).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        require(capacity>=4){"Complete pending Motion exceeds current native resource grant"}
                        if(pending.count()>capacity)pending.shortenForResource(capacity)
                        val scratch=minOf(admission.maximumScratchStorageBytes,admission.maximumScratchWriteBytes)
                        if(pending.pending()){
                            if(pending.count()==capacity)pending.seal("resource-window")
                            else{
                                val nextTask=task.copy(start=pending.anchor())
                                val limit=capacity-pending.count()+(if(pending.count()>0)1 else 0)
                                val window=observe(c,item,nextTask,stage.directory,admission,store,s,limit,pending.clock(),pending.bytes())
                                pending.append(window,scratch)
                                if(pending.pending()){
                                    // Do not issue partial one-slice motions.
                                    // Resume at the exact last measured frame with
                                    // the durable complete prior clock prefix.
                                    if(pending.count()==capacity)pending.seal("resource-window")else return@use true
                                }
                            }
                        }
                        val obs=pending.observation()
                        fun advance(outcome:String,related:String="",signature:String="",capture:String=""){
                            val next=maxOf(obs.next,task.start+1L)
                            store.progress(task,next,if(next>=obs.duration)"exhausted"else "candidate",outcome,related,signature,capture)
                            pending.clear()
                        }
                        if(obs.frames.size<4||obs.fps<=0){
                            if(obs.termination=="resource-window"){pending.resumeResource();throw IllegalStateException("Current resources do not admit a complete four-frame original Motion")}
                            advance("insufficient-clock-coverage");return@use true
                        }
                        val roots=obs.frames.map{it.sha}
                        if(roots.distinct().size<3){advance("stationary-or-repeated-raster");return@use true}
                        val proof=JSONObject().put("schema",SCHEMA).put("sourceSha256",task.sha)
                            .put("sourceLocation",task.location).put("sourceBytes",task.bytes).put("videoTrack",obs.track)
                            .put("timestampsUs",JSONArray(obs.frames.map{it.time})).put("clockHz",obs.fps)
                            .put("maxClockQuantizationUs",obs.cadenceError).put("decodedFrameSha256",JSONArray(roots))
                            .put("decode",obs.decode).put("sourceDurationUs",obs.duration)
                            .put("captureTermination",obs.termination).put("nextCaptureUs",obs.next).put("decodedClockWindows",obs.windows)
                            .put("wholeSource",false).put("loopEstablished",false).put("rigIdentityEstablished",false)
                            .put("independentlyAccepted",false)
                        val capture=captureKey(proof)
                        store.exact(task,capture)?.let{(related,signature)->
                            advance("exact-capture-reuse",related,signature,capture);return@use true
                        }
                        val namespace=UUID.nameUUIDFromBytes(p.utf8("ordinary-motion/"+task.sha+"/"+obs.frames.first().time)).toString()
                        val existing=NexusKnowledgeFiles.current(c,namespace)
                        if(existing!=null){
                            val observed=NexusVisualKnowledge.evaluation(c,existing,s).getJSONObject("motion")
                            require(p.same(observed.getJSONObject("ordinaryLibraryCapture"),proof))
                            existing.optJSONObject("autonomousStudy")?.optJSONObject("libraryMotion")?.let{require(p.same(it,proof))}
                            store.retained(task,namespace,proof,trajectorySignature(observed,proof));pending.clear();return@use true
                        }
                        val proposed=JSONObject().put("schema","nexus.observed-knowledge-study/1").put("profile","K06")
                            .put("namespace",namespace).put("group",p.digest(proof)).put("qualityAccepted",false)
                            .put("libraryMotion",proof).put("observations",JSONArray(listOf(proof)))
                        fun current(){
                            s.throwIfCanceled()
                            require(selected(c,task).registeredSelectionKey()==item.registeredSelectionKey()){"Motion source revision changed"}
                            require(NexusKnowledgeFiles.current(c,namespace)==null){"Motion successor already exists"}
                        }
                        var signature:JSONObject?=null
                        try{
                            store.result(task,"candidate",namespace=namespace)
                            val result=NexusVisualKnowledge.create(c,"K06","Measured finite Library motion "+task.sha.take(10),
                                obs.frames.map{it.uri},null,emptyList(),s,obs.fps,"",emptyList(),emptyList(),creator,
                                autonomousStudy=proposed,exactOriginals=roots,beforeCommit=::current,motionNovelty={actual->
                                    val measured=trajectorySignature(actual,proof)
                                    store.equivalentTo(task,measured,s)?.let{throw Equivalent(it,p.digest(measured))}
                                    signature=measured
                                }){}
                            require(result.optString("namespace")==namespace&&result.optBoolean("visual"))
                            store.retained(task,namespace,proof,checkNotNull(signature));pending.clear()
                        }catch(inconclusive:Inconclusive){advance("native-inconclusive")}
                        catch(equivalent:Equivalent){advance("trajectory-equivalent",equivalent.namespace,equivalent.signature,capture)}
                        catch(failure:Exception){
                            s.throwIfCanceled()
                            val message=failure.message.orEmpty()
                            if(message.contains("E_RESOURCE_EXHAUSTED: complete Motion host materialization")){
                                val prefix=Regex("suggestedPrefix=([0-9]+)").find(message)?.groupValues?.get(1)?.toIntOrNull()
                                if(prefix!=null&&prefix in 4 until pending.count()){
                                    pending.shortenForResource(prefix);store.defer(task);return@use true
                                }
                            }
                            if(message.contains("E_INCONCLUSIVE: not enough reversible original-pixel Motion")||
                                message.contains("E_INCONCLUSIVE: no measurable movement in original frames"))
                                advance("native-inconclusive")
                            else throw failure
                        }
                        true
                    }
                }
            }
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(failure:Exception){
            s.throwIfCanceled()
            if(failure is Exhausted){store.result(task,"exhausted");Pending(c,task,s).clear()}
            else if(failure is Unsupported){store.result(task,"source-unrepresented");Pending(c,task,s).clear()}
            else if(failure is Inconclusive){store.defer(task)}
            else store.defer(task)
            seeded
        }
    }
}
