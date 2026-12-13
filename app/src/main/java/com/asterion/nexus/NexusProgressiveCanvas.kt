package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.*

/** A persistent row-major journal of learned windows. Restart replays
 * verified bytes through the compositor, never the acquired flow. */
internal object NexusProgressiveCanvas {
    private val p=NexusCorpusProtocol
    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun rgba(hex:String):ByteArray{
        require(hex.length%8==0)
        return ByteArray(hex.length/2){(16*hex[2*it].digitToInt(16)+hex[2*it+1].digitToInt(16)).toByte()}
    }
    private fun wire(bytes:ByteArray):String{
        val digits="0123456789abcdef"
        return buildString(bytes.size*2){for(b in bytes){
            append(digits[(b.toInt() ushr 4) and 15]);append(digits[b.toInt() and 15])
        }}
    }
    private class Journal(private val f:RandomAccessFile,val n:Int,val signal:CancellationSignal){
        var index=0L
        fun next(generate:()->ByteArray):ByteArray{
            signal.throwIfCanceled()
            val offset=index*(n+32L)
            fun hash(v:ByteArray):ByteArray{
                val h=MessageDigest.getInstance("SHA-256")
                h.update(index.toString().toByteArray())
                return h.digest(v)
            }
            if(f.length()>=offset+n+32){
                f.seek(offset)
                val v=ByteArray(n);val check=ByteArray(32)
                f.readFully(v);f.readFully(check)
                require(hash(v).contentEquals(check)){"Corrupt canvas window. Choose a different seed to start a separate generation."}
                index++;return v
            }
            val v=generate()
            require(v.size==n)
            f.seek(offset);f.write(v);f.write(hash(v))
            index++
            if(index%32L==0L)f.fd.sync()
            return v
        }
    }

    /** At most two parent scanlines are needed for each projected row. */
    private class Layer(val file:File,val w:Int,val h:Int){
        fun project(data:RandomAccessFile,x:Int,y:Int,tw:Int,th:Int,cw:Int,ch:Int):ByteArray{
            val out=ByteArray(tw*th*4)
            val a=ByteArray(w*4);val z=ByteArray(w*4)
            for(j in 0 until th){
                val v=(((y+j+0.5)*h/ch)-0.5).coerceIn(0.0,h-1.0)
                val top=v.toInt();val fy=v-top
                data.seek(top.toLong()*w*4);data.readFully(a)
                if(top+1<h)data.readFully(z) else a.copyInto(z)
                for(i in 0 until tw){
                    val u=(((x+i+0.5)*w/cw)-0.5).coerceIn(0.0,w-1.0)
                    val l=u.toInt();val r=min(w-1,l+1);val fx=u-l
                    for(k in 0..3){
                        val f=(a[4*l+k].toInt() and 255)*(1-fx)+(a[4*r+k].toInt() and 255)*fx
                        val g=(z[4*l+k].toInt() and 255)*(1-fx)+(z[4*r+k].toInt() and 255)*fx
                        out[(j*tw+i)*4+k]=(f*(1-fy)+g*fy).roundToInt().toByte()
                    }
                }
            }
            return out
        }
    }
    private fun repair(parent:Layer,next:Layer,dest:Layer,old:JSONObject,delta:JSONObject,signal:CancellationSignal):Boolean{
        val loss=delta.getJSONArray("losses")
        val parts=old.getJSONArray("parts")
        val affected=mutableSetOf<Int>()
        for(j in 0 until loss.length()){
            val field=loss.getString(j)
            val index=field.substringAfter('/').toIntOrNull()?:continue
            when(field.substringBefore('/')){
                "absent","shape","fragmentation","swatch"->affected.add(index)
                "relation"->{
                    val edge=old.getJSONArray("appliedLinks").getJSONArray(index)
                    for(t in 0 until edge.length())if(t!=1)affected.add(edge.getInt(t))
                }
            }
        }
        val boxes=affected.mapNotNull{index->
            val box=parts.optJSONObject(index)?.getJSONArray("box")?:return@mapNotNull null
            val lo=box.getJSONArray(0);val hi=box.getJSONArray(1)
            val sx=next.w.toDouble()/min(192,parent.w);val sy=next.h.toDouble()/min(192,parent.h)
            Rect((lo.getInt(0)*sx).toInt()-3,(lo.getInt(1)*sy).toInt()-3,
                ceil((hi.getInt(0)+1)*sx).toInt()+3,ceil((hi.getInt(1)+1)*sy).toInt()+3)
        }.distinct()
        if(boxes.isEmpty())return false
        RandomAccessFile(parent.file,"r").use{base->
            DataInputStream(next.file.inputStream().buffered()).use{input->
                dest.file.outputStream().buffered().use{output->
                    val row=ByteArray(next.w*4)
                    for(y in 0 until next.h){
                        signal.throwIfCanceled()
                        input.readFully(row)
                        val active=boxes.filter{y in it.top until it.bottom}
                        if(active.isNotEmpty()){
                            val ref=parent.project(base,0,y,next.w,1,next.w,next.h)
                            for(x in 0 until next.w){
                                val weight=active.maxOf{minOf(min(x-it.left,it.right-x-1),min(y-it.top,it.bottom-y-1))}.coerceIn(0,4)
                                if(weight==0)continue
                                for(k in x*4 until x*4+3)row[k]=(((row[k].toInt() and 255)*(5-weight)+(ref[k].toInt() and 255)*weight)/5).toByte()
                            }
                        }
                        output.write(row)
                    }
                }
            }
        }
        return true
    }
    private fun origins(n:Int,window:Int):List<Int>{
        if(n<=window)return listOf(0)
        val count=ceil((n-window).toDouble()/(window*3/4)).toInt()
        return (0..count).map{it*(n-window)/count}
    }

    private fun refine(parent:Layer,next:Layer,tw:Int,th:Int,journal:Journal,edit:Rect?,
                       progress:(String)->Unit,generate:(Int,Int,ByteArray)->ByteArray):Int{
        val xs=origins(next.w,tw);val ys=origins(next.h,th)
        val sums=FloatArray(next.w*th*4);val mass=FloatArray(next.w*th)
        val row=ByteArray(next.w*4);val base=ByteArray(next.w*4)
        val wx=FloatArray(tw){sin(Math.PI*(it+0.5)/tw).toFloat().let{v->v*v}}
        val wy=FloatArray(th){sin(Math.PI*(it+0.5)/th).toFloat().let{v->v*v}}
        val toLinear=FloatArray(256){i->
            val v=i/255.0
            (if(v<=0.04045)v/12.92 else ((v+0.055)/1.055).pow(2.4)).toFloat()
        }
        fun srgb(x:Float):Byte{
            val v=x.coerceIn(0f,1f)
            return ((if(v<=0.0031308f)12.92*v else 1.055*v.toDouble().pow(1.0/2.4)-0.055)*255).roundToInt().toByte()
        }
        var changes=0
        RandomAccessFile(parent.file,"r").use{input->
            next.file.outputStream().buffered(131072).use{output->
                for((iy,y) in ys.withIndex()){
                    journal.signal.throwIfCanceled()
                    for(x in xs){
                        if(edit!=null&&!Rect.intersects(edit,Rect(x,y,x+tw,y+th)))continue
                        val data=journal.next{generate(x,y,parent.project(input,x,y,tw,th,next.w,next.h))}
                        for(j in 0 until min(th,next.h-y))for(i in 0 until min(tw,next.w-x)){
                            val at=((y+j)%th)*next.w+x+i
                            val from=(j*tw+i)*4
                            val scale=wx[i]*wy[j]
                            for(c in 0..2)sums[at*4+c]+=scale*toLinear[data[from+c].toInt() and 255]
                            sums[at*4+3]+=scale*(data[from+3].toInt() and 255)
                            mass[at]+=scale
                        }
                    }
                    val end=ys.getOrNull(iy+1)?:next.h
                    for(v in y until end){
                        if(edit!=null){input.seek(v.toLong()*next.w*4);input.readFully(base)}
                        for(u in 0 until next.w){
                            val at=(v%th)*next.w+u
                            val preserve=edit!=null&&!edit.contains(u,v)
                            if(!preserve)require(mass[at]>0f)
                            for(k in 0..3){
                                val q=at*4+k
                                val idx=u*4+k
                                row[idx]=when{
                                    preserve||edit!=null&&k==3->base[idx]
                                    k==3->(sums[q]/mass[at]).roundToInt().coerceIn(0,255).toByte()
                                    else->srgb(sums[q]/mass[at])
                                }
                                if(edit!=null&&row[idx]!=base[idx])changes++
                                sums[q]=0f
                            }
                            mass[at]=0f
                        }
                        output.write(row)
                    }
                    progress("${next.w} × ${next.h} · row $end · ${journal.index} learned windows")
                }
            }
        }
        require(next.file.length()==next.w.toLong()*next.h*4)
        return changes
    }

    @Suppress("DEPRECATION")
    private fun original(file:File,layer:Layer,signal:CancellationSignal){
        val d=checkNotNull(BitmapRegionDecoder.newInstance(file.path,false))
        try{
            require(d.width==layer.w&&d.height==layer.h){"Use the original pixel dimensions for an edit"}
            layer.file.outputStream().buffered().use{out->
                for(y in 0 until layer.h step 32){
                    signal.throwIfCanceled()
                    val bitmap=checkNotNull(d.decodeRegion(Rect(0,y,layer.w,min(y+32,layer.h)),BitmapFactory.Options().apply{inScaled=false}))
                    try{out.write(rgba(NexusRasterSurvey.hex(bitmap)))}finally{bitmap.recycle()}
                }
            }
        }finally{d.recycle()}
    }

    fun texture(source:File,destination:File,width:Int,height:Int,signal:CancellationSignal){
        val raw=File(checkNotNull(destination.parentFile),"texture.rgba")
        val layer=Layer(raw,width,height)
        try{original(source,layer,signal);png(layer,destination,signal)}finally{raw.delete()}
    }

    fun encodeRaw(source:File,file:File,width:Int,height:Int,signal:CancellationSignal){
        require(source.length()==width.toLong()*height*4)
        png(Layer(source,width,height),file,signal)
    }

    private fun png(layer:Layer,file:File,signal:CancellationSignal){
        DataOutputStream(file.outputStream().buffered(131072)).use{out->
            fun chunk(name:String,data:ByteArray,off:Int=0,len:Int=data.size){
                val type=name.toByteArray(Charsets.US_ASCII)
                val crc=CRC32();crc.update(type);crc.update(data,off,len)
                out.writeInt(len);out.write(type);out.write(data,off,len);out.writeInt(crc.value.toInt())
            }
            out.write(byteArrayOf(137.toByte(),80,78,71,13,10,26,10))
            val header=ByteArrayOutputStream()
            DataOutputStream(header).apply{writeInt(layer.w);writeInt(layer.h);write(byteArrayOf(8,6,0,0,0))}
            chunk("IHDR",header.toByteArray())
            val stream=object:OutputStream(){
                override fun write(v:Int){write(byteArrayOf(v.toByte()),0,1)}
                override fun write(data:ByteArray,off:Int,len:Int){if(len>0)chunk("IDAT",data,off,len)}
            }
            DeflaterOutputStream(BufferedOutputStream(stream,65536)).use{z->
                DataInputStream(layer.file.inputStream().buffered()).use{input->
                    val row=ByteArray(layer.w*4)
                    repeat(layer.h){signal.throwIfCanceled();input.readFully(row);z.write(0);z.write(row)}
                }
            }
            chunk("IEND",ByteArray(0))
        }
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,brief:String,width:Int,height:Int,seed:String,
            selected:List<JSONObject>,uri:Uri?,rect:Rect?,signal:CancellationSignal,measurement:((File,JSONObject)->Unit)?=null,review:((JSONObject)->Unit)?=null,progress:(String)->Unit){
        require(pin.profile in setOf("E01","E02")&&width in 16..4096&&height in 16..4096&&brief.isNotBlank()&&seed.isNotBlank())
        val scene=NexusSceneGoals.parse(brief)
        val source=uri?.let{NexusRasterSurvey.capture(c,it,signal)}
        require((source==null)==(rect==null))
        if(rect!=null)require(!rect.isEmpty&&Rect(0,0,width,height).contains(rect))
        val rules=NexusVisualKnowledge.production(c,pin.profile,selected,signal)
        NexusSceneGoals.compose(scene,rules)
        val regional=JSONArray()
        for(i in 0 until rules.length()){
            val r=rules.getJSONObject(i)
            // Identity and absolute theme position belong to the whole frame.
            if(r.getString("profile") in setOf("K02","K04"))regional.put(r)
        }
        val record=JSONObject().put("schema","nexus.progressive-canvas/5").put("comparison",measurement!=null).put("revision",pin.revision)
            .put("executable",pin.sha).put("width",width).put("height",height).put("brief",brief).put("scene",scene)
            .put("seed",p.digest(seed)).put("rules",rules).put("edit",rect?.flattenToString()).put("source",source?.nameWithoutExtension)
        val dir=File(c.noBackupFilesDir,"nexus-canvas/"+p.digest(record.toString()))
        require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        RandomAccessFile(File(dir,"lock"),"rw").use{lock->
            (lock.channel.tryLock()?:error("This canvas is already running")).use{
                require(dir.usableSpace>width.toLong()*height*32+(64L shl 20)){"Insufficient working space for the canvas and its journal"}
                NexusVisualKnowledge.read(c,pin,signal){native->
                    fun request(mode:String)=JSONObject().put("method","nativeCanvas").put("mode",mode).put("expected",pin.revision)
                    val spec=JSONObject(native.request(request("inspect").toString()))
                    val tw=spec.getInt("width");val th=spec.getInt("height")
                    require(tw in 8..4096&&th in 8..4096&&tw*th<=65536)
                    require(width.toLong()*th*24<Runtime.getRuntime().maxMemory()/4){"Insufficient memory for this scanline band"}
                    val base=File(dir,"base.rgba")
                    fun observe(layer:Layer,compare:JSONObject?=null):JSONObject{
                        val sw=min(layer.w,192);val sh=min(layer.h,192)
                        val pixels=RandomAccessFile(layer.file,"r").use{layer.project(it,0,0,sw,sh,sw,sh)}
                        val q=request("review").put("scene",scene).put("knowledge",rules)
                            .put("width",sw).put("height",sh).put("rgba",wire(pixels))
                        if(compare!=null)q.put("compare",JSONObject().put("parts",compare.getJSONArray("parts")))
                        return JSONObject(native.request(q.toString())).also{
                            require(it.getString("revision")==pin.revision&&!it.getBoolean("qualityAccepted"))
                            it.put("appliedLinks",scene.getJSONArray("links"))
                        }
                    }
                    var layoutSeed=record.getString("seed")
                    var anchor:JSONObject?=null
                    fun generate(mode:String,w:Int,h:Int,x:Int,y:Int,src:ByteArray?):ByteArray{
                        signal.throwIfCanceled()
                        val q=request(mode).put("width",w).put("height",h).put("x",x).put("y",y)
                            .put("seed",layoutSeed).put("instruction",scene.getString("text"))
                            .put("knowledge",if(src==null)rules else regional)
                        if(src!=null){
                            q.put("rgba",wire(src))
                            anchor?.let{q.put("composition",it)}
                        }
                        val r=JSONObject(native.request(q.toString()))
                        require(r.getString("revision")==pin.revision&&r.getInt("width")==tw&&r.getInt("height")==th)
                        return rgba(r.getString("rgba"))
                    }
                    RandomAccessFile(File(dir,"windows"),"rw").use{f->
                        val journal=Journal(f,tw*th*4,signal)
                        var layer=if(source==null){
                            progress("Constructing the global composition")
                            base.writeBytes(journal.next{generate("layout",width,height,0,0,null)})
                            Layer(base,tw,th)
                        }else Layer(base,width,height).also{original(source,it,signal)}
                        var observation=observe(layer)
                        val solutions=JSONArray().put(JSONObject().put("seed",layoutSeed).put("observation",observation))
                        record.put("options",solutions)
                        if(source==null&&observation.getJSONObject("errors").length()>0){
                            val alternate=Layer(File(dir,"alternative.rgba"),tw,th)
                            var winner=layoutSeed
                            for(attempt in 1..2){
                                val errors=observation.getJSONObject("errors")
                                if(errors.keys().asSequence().none{errors.getDouble(it)>0.025})break
                                signal.throwIfCanceled()
                                layoutSeed=p.digest(record.getString("seed")+"/layout/"+attempt)
                                progress("Comparing materialized layout "+(attempt+1))
                                alternate.file.writeBytes(journal.next{generate("layout",width,height,0,0,null)})
                                val measured=observe(alternate,observation)
                                val change=NexusSceneGoals.changes(observation,measured)
                                solutions.put(JSONObject().put("seed",layoutSeed).put("against",winner)
                                    .put("observation",measured).put("change",change))
                                if(change.getBoolean("prefer")){
                                    alternate.file.copyTo(base,overwrite=true)
                                    winner=layoutSeed
                                    observation=measured
                                }
                            }
                            layoutSeed=winner
                            alternate.file.delete()
                        }
                        record.put("selectedSeed",layoutSeed)
                        anchor=JSONObject().put("parts",observation.getJSONArray("parts"))
                            .put("links",scene.getJSONArray("links")).put("scales",observation.getJSONArray("scales"))
                        val levels=JSONArray()
                        val sizes=mutableListOf(width to height)
                        if(source==null){
                            var w=width;var h=height
                            while(w>tw*2||h>th*2){
                                w=(w+1)/2;h=(h+1)/2
                                sizes.add(w to h)
                            }
                        }
                        for((level,size) in sizes.reversed().withIndex()){
                            val next=Layer(File(dir,"level-${level%2}.rgba"),size.first,size.second)
                            val changes=refine(layer,next,tw,th,journal,rect,progress){x,y,data->
                                generate("refine",next.w,next.h,x,y,data)
                            }
                            if(rect!=null)require(changes>0){"No decoded changes inside this selection"}
                            val measured=observe(next)
                            val delta=NexusSceneGoals.changes(observation,measured)
                            val levelRecord=JSONObject().put("width",next.w).put("height",next.h)
                                .put("windowsThrough",journal.index).put("changes",delta)
                            // One selective repair pass. Revert only damaged supports
                            // to their parent projection and feather inside each box.
                            if(rect==null&&delta.getJSONArray("losses").length()>0){
                                val repaired=Layer(File(dir,"repair.rgba"),next.w,next.h)
                                if(repair(layer,next,repaired,observation,delta,signal)){
                                    val trial=observe(repaired)
                                    val diff=NexusSceneGoals.changes(measured,trial)
                                    levelRecord.put("repair",diff)
                                    if(diff.getBoolean("prefer"))repaired.file.copyTo(next.file,overwrite=true)
                                    repaired.file.delete()
                                }
                            }
                            observation=if(levelRecord.optJSONObject("repair")?.optBoolean("prefer")==true)observe(next)else measured
                            levels.put(levelRecord)
                            layer=next
                        }
                        f.fd.sync()
                        observation.put("appliedLinks",scene.getJSONArray("links"))
                            .put("withheld",scene.optJSONArray("withheld")?:JSONArray())
                        review?.invoke(observation)
                        record.put("review",observation)
                        if(measurement!=null)measurement(layer.file,observation)else{
                            val target=File(dir,"output.png")
                            png(layer,target,signal)
                            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                            BitmapFactory.decodeFile(target.path,bounds)
                            require(bounds.outWidth==width&&bounds.outHeight==height)
                            signal.throwIfCanceled()
                            NexusIntegratedResults.retainCanvas(c,pin,target,record.put("levels",levels).put("window",spec))
                        }
                        // Keep incomplete journals for recovery. A retained PNG is independent.
                        f.setLength(0)
                        for(name in listOf("level-0.rgba","level-1.rgba","base.rgba","output.png"))File(dir,name).delete()
                    }
                }
            }
        }
    }
}
