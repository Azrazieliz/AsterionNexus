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
import java.security.MessageDigest
import kotlin.math.*

/** A single calibrated mesh over the original pixel lattice. Each journal
 * entry owns disjoint cells including the observations on their boundary.
 * Only vertices incident to a verified face are emitted. */
internal object NexusStereoSurface {
    private val p=NexusCorpusProtocol
    private fun stream(file:File)=DataOutputStream(file.outputStream().buffered(131072))
    private fun DataOutputStream.le(value:Int)=writeInt(Integer.reverseBytes(value))

    private class Mesh(val cols:Int,rows:Int,val directory:File){
        val ids=IntArray(cols*rows){-1}
        val points=File(directory,"points")
        val faces=File(directory,"faces")
        val min=FloatArray(3){Float.POSITIVE_INFINITY}
        val max=FloatArray(3){Float.NEGATIVE_INFINITY}
        var vertices=0
        var triangles=0
        var minimumCorrelation=1.0

        fun append(page:JSONObject,x:Int,y:Int,nx:Int,ny:Int,point:RandomAccessFile,index:DataOutputStream){
            val positions=page.getJSONArray("points")
            require(positions.length()==nx*ny)
            val indices=IntArray(nx*ny){-1}
            val block=ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            val prior=ByteArray(20)
            fun resolve(k:Int):Int{
                require(k in indices.indices)
                if(indices[k]>=0)return indices[k]
                val key=(y+k/nx)*cols+x+k%nx
                val q=positions.getJSONArray(k)
                block.clear()
                for(i in 0..4){
                    val f=q.getDouble(i).toFloat()
                    require(f.isFinite())
                    if(i<3){min[i]=minOf(min[i],f);max[i]=maxOf(max[i],f)}
                    else require(f in 0f..1f)
                    block.putFloat(f)
                }
                minimumCorrelation=minOf(minimumCorrelation,q.getDouble(5))
                if(ids[key]<0){
                    ids[key]=vertices++
                    point.seek(ids[key]*20L);point.write(block.array())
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

        fun glb(texture:File,record:JSONObject,signal:CancellationSignal):File{
            require(points.length()==20L*vertices&&faces.length()==12L*triangles&&triangles>0)
            val buffer=points.length()+faces.length()+texture.length()
            require(buffer in 1..(255L shl 20))
            val bin=((buffer+3)/4*4).toInt()
            fun extent(n:FloatArray)=n.joinToString(",","[","]")
            val document="""{
              "asset":{"version":"2.0","generator":"Asterion Nexus","extras":$record},
              "scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
              "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1},"indices":2,"material":0}]}],
              "materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0},"metallicFactor":0,"roughnessFactor":1}}],
              "textures":[{"source":0}],"images":[{"bufferView":2,"mimeType":"image/png"}],
              "buffers":[{"byteLength":$buffer}],
              "bufferViews":[{"buffer":0,"byteLength":${points.length()},"byteStride":20,"target":34962},
                {"buffer":0,"byteOffset":${points.length()},"byteLength":${faces.length()},"target":34963},
                {"buffer":0,"byteOffset":${points.length()+faces.length()},"byteLength":${texture.length()}}],
              "accessors":[{"bufferView":0,"componentType":5126,"count":$vertices,"type":"VEC3","min":${extent(min)},"max":${extent(max)}},
                {"bufferView":0,"byteOffset":12,"componentType":5126,"count":$vertices,"type":"VEC2"},
                {"bufferView":1,"componentType":5125,"count":${triangles*3},"type":"SCALAR"}]
            }""".toByteArray()
            val length=(document.size+3)/4*4
            val result=File(directory,"surface.glb")
            stream(result).use{out->
                out.le(0x46546c67);out.le(2);out.le(28+length+bin)
                out.le(length);out.le(0x4e4f534a);out.write(document)
                repeat(length-document.size){out.write(32)}
                out.le(bin);out.le(0x004e4942)
                val block=ByteArray(131072)
                for(file in listOf(points,faces,texture))file.inputStream().use{input->
                    while(true){
                        signal.throwIfCanceled()
                        val size=input.read(block)
                        if(size<0)break
                        out.write(block,0,size)
                    }
                }
                repeat(bin-buffer.toInt()){out.write(0)}
            }
            require(result.length()==28L+length+bin)
            return result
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

    @Suppress("DEPRECATION")
    fun reconstruct(c:Context,pin:NexusPrivateReviewSource.Binding,uris:List<Uri>,calibration:List<Double>,spacing:Int,
                    fraction:Double?,witness:Uri?,signal:CancellationSignal,progress:(String)->Unit):String{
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
            require(w in 32..4096&&h in 32..4096&&decoders.last().width==w&&decoders.last().height==h&&cx<w&&cy<h){
                "Provide matching rectified frames of 32–4096 pixels per side with the principal point inside."
            }
            val cols=(w-11)/spacing+1;val rows=(h-11)/spacing+1
            require(cols>=2&&rows>=2&&cols.toLong()*rows*4<Runtime.getRuntime().maxMemory()/6){"Choose a suitable sampling interval for this image and memory budget"}
            val record=JSONObject().put("schema","nexus.rectified-surface/1").put("revision",pin.revision).put("executable",pin.sha)
                .put("originals",JSONArray(files.map{it.nameWithoutExtension})).put("fullWidth",w).put("fullHeight",h)
                .put("spacing",spacing).put("camera",JSONArray(calibration)).put("cameraOrder","fPx baselineM cxPx cyPx nearM farM maxEdgeM")
                .put("calibration","user supplied, parallel pinholes").put("texture","left display image, includes lighting")
                .put("hiddenGeometryConstructed",false).put("independentlyVerified",false)
            if(fraction!=null)record.put("schema","nexus.stereo-projection/1").put("fraction",fraction)
                .put("width",w).put("height",h).put("texture","linear-light reprojection of two rectified display images")
            val revision=p.digest(record)
            val dir=File(c.noBackupFilesDir,"nexus-stereo/$revision")
            require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
            val mesh=Mesh(if(fraction==null)cols else 1,if(fraction==null)rows else 1,dir)
            val projection=fraction?.let{NexusStereoProjection(w,h,signal)}
            RandomAccessFile(File(dir,"observations"),"rw").use{journal->
                (journal.channel.tryLock()?:error("Already reconstructing this pair")).use{
                    val pad=ceil(f*b/near).toInt()+6
                    val dx=minOf(32,128/spacing)
                    val dy=minOf(16,maxOf(1,48/spacing))
                    val pages=((cols-2)/dx+1)*((rows-2)/dy+1)
                    require(dir.usableSpace>cols.toLong()*rows*220+pages*2048L+w.toLong()*h*12+(32L shl 20)){
                        "Insufficient private space. Increase sample spacing or free storage."
                    }
                    var completed=0
                    NexusVisualKnowledge.read(c,pin,signal){native->
                        RandomAccessFile(mesh.points,"rw").use{points->
                            points.setLength(0)
                            stream(mesh.faces).use{faces->
                                for(j in 0 until rows-1 step dy)for(i in 0 until cols-1 step dx){
                                    signal.throwIfCanceled()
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
                        val detail=projection.finish(mesh.points,withheld,record)
                        progress("Encoding the projected view")
                        val output=File(dir,"view.png")
                        NexusProgressiveCanvas.encodeRaw(mesh.points,output,w,h,signal)
                        signal.throwIfCanceled()
                        NexusIntegratedResults.retainCanvas(c,pin,output,record)
                        journal.setLength(0)
                        listOf(mesh.points,mesh.faces,output).forEach{it.delete()}
                        return "Saved a calibrated view. $detail"
                    }
                    require(mesh.triangles>0){"No reciprocal surface survived the depth and interior checks. Verify calibration and capture texture."}
                    val texture=File(dir,"left.png")
                    progress("Embedding the left display texture")
                    NexusProgressiveCanvas.texture(files[0],texture,w,h,signal)
                    record.put("vertices",mesh.vertices).put("triangles",mesh.triangles).put("gridSites",cols*rows)
                        .put("minimumVertexCorrelation",mesh.minimumCorrelation)
                    val result=mesh.glb(texture,record,signal)
                    signal.throwIfCanceled()
                    NexusIntegratedResults.retainSurface(c,pin,result,record)
                    journal.setLength(0)
                    listOf(result,texture,mesh.faces,mesh.points).forEach{it.delete()}
                    return "Saved ${mesh.vertices} vertices and ${mesh.triangles} faces. Unobserved regions remain open."
                }
            }
        }finally{decoders.forEach{it.recycle()}}
    }
}
