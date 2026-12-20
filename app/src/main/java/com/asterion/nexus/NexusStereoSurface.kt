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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlin.math.*

/** A single calibrated mesh over the original pixel lattice. Each journal
 * entry owns disjoint cells including the observations on their boundary.
 * Only vertices incident to a verified face are emitted. */
internal object NexusStereoSurface {
    private val p=NexusCorpusProtocol
    private fun stream(file:File)=DataOutputStream(file.outputStream().buffered(131072))
    private fun DataOutputStream.le(value:Int)=writeInt(Integer.reverseBytes(value))

    internal data class StagedGlb(val file:File,val sha:String)

    internal class Mesh(val cols:Int,val rows:Int,val directory:File){
        // Rectified subcharts visit at most 17 grid rows, left to right.
        // Only the final row can be referenced by the following strip.
        private val ids=IntArray(cols*minOf(rows,17)){-1}
        private var firstRow=0
        private var lastRow=-1
        val points=File(directory,"points")
        val faces=File(directory,"faces")
        private val min=FloatArray(3){Float.POSITIVE_INFINITY}
        private val max=FloatArray(3){Float.NEGATIVE_INFINITY}
        var vertices=0
        var triangles=0
        var minimumCorrelation=1.0

        fun append(page:JSONObject,x:Int,y:Int,nx:Int,ny:Int,point:RandomAccessFile,index:DataOutputStream){
            require(nx in 2..33&&ny in 2..17&&x>=0&&x+nx<=cols&&y>=0&&y+ny<=rows)
            if(y!=firstRow){
                require(x==0&&y==lastRow)
                val from=(lastRow-firstRow)*cols
                ids.copyInto(ids,0,from,from+cols)
                ids.fill(-1,cols)
                firstRow=y
            }
            if(x==0)lastRow=y+ny-1
            require(lastRow==y+ny-1)
            val positions=page.getJSONArray("points")
            require(positions.length()==nx*ny)
            val indices=IntArray(nx*ny){-1}
            val block=ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            val prior=ByteArray(20)
            fun resolve(k:Int):Int{
                require(k in indices.indices)
                if(indices[k]>=0)return indices[k]
                val key=(k/nx)*cols+x+k%nx
                val q=positions.getJSONArray(k)
                block.clear()
                for(i in 0..4){
                    val f=q.getDouble(i).toFloat()
                    require(f.isFinite())
                    if(i>=3)require(f in 0f..1f)
                    block.putFloat(f)
                }
                minimumCorrelation=minOf(minimumCorrelation,q.getDouble(5))
                if(ids[key]<0){
                    ids[key]=vertices++
                    point.seek(ids[key]*20L);point.write(block.array())
                    // The accessor describes the stored floats, not later
                    // overlapping observations that weld to this vertex.
                    for(i in 0..2){
                        val f=block.getFloat(i*4)
                        min[i]=minOf(min[i],f);max[i]=maxOf(max[i],f)
                    }
                }else{
                    // Crops can round the same projection slightly differently.
                    // Never weld two inconsistent observations.
                    point.seek(ids[key]*20L);point.readFully(prior)
                    val old=ByteBuffer.wrap(prior).order(ByteOrder.LITTLE_ENDIAN)
                    for(i in 0..4){
                        val a=old.float
                        val b=block.getFloat(i*4)
                        require(abs(a-b)<=maxOf(1e-6f,abs(a)*1e-5f)){"Conflicting stereo depth at region boundary"}
                    }
                }
                indices[k]=ids[key]
                return ids[key]
            }
            val list=page.getJSONArray("faces")
            require(list.length()<=2*(nx-1)*(ny-1))
            for(i in 0 until list.length()){
                val f=list.getJSONArray(i)
                val a=resolve(f.getInt(0));val b=resolve(f.getInt(1));val d=resolve(f.getInt(2))
                require(a!=b&&a!=d&&b!=d)
                index.le(a);index.le(b);index.le(d)
                triangles++
            }
        }

        fun glbDocument(textureBytes:Long,record:JSONObject):ByteArray{
            require(points.length()==20L*vertices&&faces.length()==12L*triangles&&triangles>0&&textureBytes>0)
            val buffer=points.length()+faces.length()+textureBytes
            fun extent(n:FloatArray)=n.joinToString(",","[","]")
            return """{
              "asset":{"version":"2.0","generator":"Asterion Nexus","extras":$record},
              "scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
              "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1},"indices":2,"material":0}]}],
              "materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0},"metallicFactor":0,"roughnessFactor":1}}],
              "textures":[{"source":0}],"images":[{"bufferView":2,"mimeType":"image/png"}],
              "buffers":[{"byteLength":$buffer}],
              "bufferViews":[{"buffer":0,"byteLength":${points.length()},"byteStride":20,"target":34962},
                {"buffer":0,"byteOffset":${points.length()},"byteLength":${faces.length()},"target":34963},
                {"buffer":0,"byteOffset":${points.length()+faces.length()},"byteLength":${textureBytes}}],
              "accessors":[{"bufferView":0,"componentType":5126,"count":$vertices,"type":"VEC3","min":${extent(min)},"max":${extent(max)}},
                {"bufferView":0,"byteOffset":12,"componentType":5126,"count":$vertices,"type":"VEC2"},
                {"bufferView":1,"componentType":5125,"count":${triangles*3},"type":"SCALAR"}]
            }""".toByteArray(Charsets.UTF_8)
        }

        fun glb(texture:File,record:JSONObject,signal:CancellationSignal):StagedGlb{
            val textureBytes=texture.length()
            val buffer=points.length()+faces.length()+textureBytes
            val maximum=record.getLong("maximumGlbBytes")
            require(buffer in 1..maximum&&maximum<=0xffff_ffffL)
            val bin=(buffer+3)/4*4
            val document=glbDocument(textureBytes,record)
            val length=(document.size+3)/4*4
            val total=28L+length+bin
            require(total<=maximum){"The complete GLB needs more than the chosen allowance. Raise it and resume."}
            require(2*total+(8L shl 20)<=NexusPhoneBudget.spendable(directory)){
                "Free space for the completed GLB and retained copy, then resume."
            }
            val result=File(directory,"surface.glb")
            require(result.canonicalFile==result&&(!result.exists()||result.isFile&&
                android.system.Os.stat(result.path).st_nlink.toLong()==1L))
            val digest=MessageDigest.getInstance("SHA-256")
            FileOutputStream(result).use{file->
                DataOutputStream(DigestOutputStream(file,digest).buffered(131072)).use{out->
                    out.le(0x46546c67);out.le(2);out.le(total.toInt())
                    out.le(length);out.le(0x4e4f534a);out.write(document)
                    repeat(length-document.size){out.write(32)}
                    out.le(bin.toInt());out.le(0x004e4942)
                    val block=ByteArray(131072)
                    for(file in listOf(points,faces,texture))file.inputStream().use{input->
                        while(true){
                            signal.throwIfCanceled()
                            val size=input.read(block)
                            if(size<0)break
                            out.write(block,0,size)
                        }
                    }
                    repeat((bin-buffer).toInt()){out.write(0)}
                    out.flush()
                    file.fd.sync()
                }
            }
            require(result.length()==total)
            return StagedGlb(result,p.hex(digest.digest()))
        }
    }

    private fun page(journal:RandomAccessFile,key:String,generate:()->String):JSONObject{
        val start=journal.filePointer
        fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").apply{update(key.toByteArray())}.digest(bytes)
        if(journal.length()>=start+36){
            val n=journal.readInt()
            require(n in 1..1048576)
            if(journal.length()>=start+36+n){
                val hash=ByteArray(32);journal.readFully(hash)
                val data=ByteArray(n);journal.readFully(data)
                require(digest(data).contentEquals(hash)){"Stereo checkpoint changed"}
                return JSONObject(data.toString(Charsets.UTF_8))
            }
        }
        journal.setLength(start)
        val data=generate().toByteArray()
        require(data.size in 1..1048576)
        journal.seek(start);journal.writeInt(data.size);journal.write(digest(data));journal.write(data)
        return JSONObject(data.toString(Charsets.UTF_8))
    }

    private fun retireSurfaceWork(directory:File,journal:RandomAccessFile){
        journal.setLength(0)
        journal.fd.sync()
        for(name in listOf("surface.glb","left.png","faces","points")){
            val scratch=File(directory,name)
            if(scratch.canonicalFile==scratch&&scratch.isFile)scratch.delete()
        }
    }

    @Suppress("DEPRECATION")
    fun reconstruct(c:Context,pin:NexusPrivateReviewSource.Binding,uris:List<Uri>,calibration:List<Double>,spacing:Int,
                    fraction:Double?,witness:Uri?,signal:CancellationSignal,maximumBytes:Long=256L shl 20,project:String?=null,progress:(String)->Unit):String{
        require(maximumBytes in (1L shl 20)..(1L shl 32))
        NexusPhoneBudget.ready(c,signal)
        require(if(fraction==null)pin.profile=="E03"&&witness==null else pin.profile=="E02"&&fraction>0&&fraction<1)
        require(pin.kind=="integrated"&&uris.size==2&&calibration.size==7)
        val (f,b,cx,cy,near)=calibration
        val far=calibration[5]
        require(calibration.all{it.isFinite()&&it>=0}&&f>0&&b>0&&near>0&&far>near&&calibration[6]>0)
        require(f*b/near<=384&&f*b*(1/near-1/far)>=4){"Use a depth interval covering at least four disparity pixels, with near disparity at most 384 px."}
        require(spacing in 2..32)
        val files=uris.map{NexusRasterSurvey.capture(c,it,signal)}
        require(files[0]!=files[1]){"Choose distinct rectified captures"}
        val decoders=mutableListOf<BitmapRegionDecoder>()
        try{
            files.forEach{decoders+=checkNotNull(BitmapRegionDecoder.newInstance(it.path,false))}
            val w=decoders.first().width;val h=decoders.first().height
            // owned_stereo_window admits 16-bit chart coordinates. Native
            // working regions stay at their original bounded subchart sizes.
            require(w in 32..65536&&h in 32..65536&&decoders.last().width==w&&decoders.last().height==h&&cx<w&&cy<h){
                "Provide matching rectified frames within the native 32–65,536 pixel chart, with the principal point inside."
            }
            val area=NexusCanvasCapacity.pixels(w,h)
            val image=NexusCanvasCapacity.encoded(w,h)
            val cols=(w-11)/spacing+1;val rows=(h-11)/spacing+1
            require(cols>=2&&rows>=2){"Use smaller sample spacing for this pair"}
            val runtime=Runtime.getRuntime()
            val available=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
            val band=if(fraction==null)cols*minOf(rows,17)*4L else w*49L*8L+w*32L*4L
            val geometry=cols.toLong()*rows*20+24L*(cols-1)*(rows-1)
            val output=if(fraction==null)minOf(maximumBytes,0xffff_ffffL,geometry+image+(1L shl 20))
                else minOf(maximumBytes,image)
            val working=if(fraction==null)minOf(geometry,output)else area*4
            val tail=if(fraction==null)minOf(image,output)+maxOf(area*4,2*output)else 2*output
            val record=JSONObject().put("schema","nexus.rectified-surface/2").put("revision",pin.revision).put("executable",pin.sha)
                .put("originals",JSONArray(files.map{it.nameWithoutExtension})).put("fullWidth",w).put("fullHeight",h)
                .put("spacing",spacing).put("camera",JSONArray(calibration)).put("cameraOrder","fPx baselineM cxPx cyPx nearM farM maxEdgeM")
                .put("calibration","user supplied, parallel pinholes").put("texture","left display image, includes lighting")
                .put("hiddenGeometryConstructed",false).put("independentlyVerified",false)
            if(fraction!=null)record.put("schema","nexus.stereo-projection/2").put("fraction",fraction)
                .put("width",w).put("height",h).put("texture","linear-light reprojection of two rectified display images")
            if(!project.isNullOrBlank())record.put("productionProject",project)
            val work=if(fraction==null)NexusSurfacePublication.work(pin.namespace,pin.revision,pin.sha,project,record)else null
            val revision=work?.digest?:p.digest(record)
            val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-stereo/$revision")
            require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
            val observations=File(dir,"observations")
            require(observations.canonicalFile==observations)
            RandomAccessFile(observations,"rw").use{journal->
                (journal.channel.tryLock()?:error("Already reconstructing this pair")).use{
                    if(work!=null&&NexusIntegratedResults.recoverSurface(c,pin,work,output,signal)!=null){
                        retireSurfaceWork(dir,journal)
                        return "The exact saved surface is ready in Results and export."
                    }
                    require(band+(12L shl 20)<available/3){"Not enough free app memory for this scanline band"}
                    val mesh=Mesh(if(fraction==null)cols else 1,if(fraction==null)rows else 1,dir)
                    val projection=fraction?.let{NexusStereoProjection(w,h,signal)}
                    val pad=ceil(f*b/near).toInt()+6
                    val dx=minOf(32,128/spacing)
                    val dy=minOf(16,maxOf(1,48/spacing))
                    val pages=((cols-2)/dx+1)*((rows-2)/dy+1)
                    // Charge the actual growing journal in bounded groups;
                    // a verified retained prefix already consumes disk space.
                    fun reserve(){
                        val built=mesh.points.length()+mesh.faces.length()
                        require(projection!=null||built<output){"The supported mesh exceeds the output allowance. Raise it and resume."}
                        val need=maxOf(0L,working-built)+tail+(25L shl 20)
                        require(need<=NexusPhoneBudget.spendable(dir)){
                            "Free space for the next regions, encoding and retained copy. Completed regions can be resumed."
                        }
                    }
                    var completed=0
                    NexusVisualKnowledge.read(c,pin,signal){native->
                        RandomAccessFile(mesh.points,"rw").use{points->
                            points.setLength(0)
                            stream(mesh.faces).use{faces->
                                for(j in 0 until rows-1 step dy)for(i in 0 until cols-1 step dx){
                                    signal.throwIfCanceled()
                                    if(completed%16==0)reserve()
                                    if(completed%32==0)NexusPhoneBudget.ready(c,signal)
                                    val nx=minOf(cols-i,dx+1);val ny=minOf(rows-j,dy+1)
                                    val x=5+i*spacing;val y=5+j*spacing
                                    val crop=Rect(maxOf(0,x-pad),y-5,minOf(w,x+(nx-1)*spacing+pad+1),y+(ny-1)*spacing+6)
                                    val result=page(journal,"$revision/$i/$j/$nx/$ny"){
                                        fun pixels(decoder:BitmapRegionDecoder):String{
                                            val bitmap=checkNotNull(decoder.decodeRegion(crop,BitmapFactory.Options().apply{inScaled=false}))
                                            try{
                                                require(bitmap.width==crop.width()&&bitmap.height==crop.height())
                                                return NexusRasterSurvey.hex(bitmap)
                                            }finally{bitmap.recycle()}
                                        }
                                        val q=p.copy(record).put("method","nativeStereoWindow").put("expected",pin.revision)
                                            .put("x",x).put("y",y).put("columns",nx).put("rows",ny)
                                            .put("u",crop.left).put("v",crop.top).put("width",crop.width()).put("height",crop.height())
                                            .put("left",pixels(decoders[0])).put("right",pixels(decoders[1]))
                                        native.request(q.toString())
                                    }
                                    require(result.getString("revision")==pin.revision)
                                    if(projection==null)mesh.append(result,i,j,nx,ny,points,faces)
                                    else projection.append(result,crop.left,y,crop.width(),(ny-1)*spacing+1,points)
                                    completed++
                                    if(completed%32==0)journal.fd.sync()
                                    if(completed%8==0||completed==pages)progress("$completed / $pages regions · ${projection?.triangles?:mesh.triangles} supported faces")
                                }
                            }
                        }
                    }
                    journal.fd.sync()
                    if(projection!=null){
                        val withheld=witness?.let{NexusRasterSurvey.capture(c,it,signal)}
                        require(withheld==null||withheld !in files){"Supply a separate camera for measurement"}
                        reserve()
                        val detail=projection.finish(mesh.points,withheld,record)
                        progress("Encoding the projected view")
                        val view=File(dir,"view.png")
                        record.put("maximumPngBytes",output)
                        NexusProgressiveCanvas.encodeRaw(mesh.points,view,w,h,signal,output)
                        record.put("progressivePng",NexusCanvasPngProof.read(view,w,h,record.getString("rgbaSha256"),null,signal))
                        signal.throwIfCanceled()
                        NexusIntegratedResults.retainCanvas(c,pin,view,record,signal,project)
                        journal.setLength(0)
                        listOf(mesh.points,mesh.faces,view).forEach{it.delete()}
                        return "Saved a calibrated view. $detail"
                    }
                    require(mesh.triangles>0){"No reciprocal surface survived the depth and interior checks. Verify calibration and capture texture."}
                    val texture=File(dir,"left.png")
                    progress("Embedding the left display texture")
                    reserve()
                    val textureLimit=minOf(image,output-mesh.points.length()-mesh.faces.length())
                    NexusProgressiveCanvas.texture(files[0],texture,w,h,signal,textureLimit)
                    // The save ceiling is not an input to geometry or the
                    // journal key. Raising it need not repeat native matches.
                    val origin=checkNotNull(work)
                    record.put("surfaceWork",origin.digest).put("maximumGlbBytes",output)
                    record.put("vertices",mesh.vertices).put("triangles",mesh.triangles).put("gridSites",cols*rows)
                        .put("minimumVertexCorrelation",mesh.minimumCorrelation)
                    val result=mesh.glb(texture,record,signal)
                    signal.throwIfCanceled()
                    NexusIntegratedResults.retainSurface(c,pin,origin,result.file,result.sha,record,output,signal)
                    retireSurfaceWork(dir,journal)
                    return "Saved ${mesh.vertices} vertices and ${mesh.triangles} faces. Unobserved regions remain open."
                }
            }
        }finally{decoders.forEach{it.recycle()}}
    }
}
