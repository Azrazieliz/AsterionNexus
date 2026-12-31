package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

/** A pose at an exact sample on the shot clock. Endpoints remain in the
 * original wire fields so existing takes keep their exact timing and poses. */
internal data class E04SurfaceKey(val frame:Int,val pose:List<Double>) {
    init{require(frame>0&&pose.size==7&&pose.all{it.isFinite()})}
    fun json()=JSONObject().put("frame",frame).put("pose",JSONArray(pose))
    companion object{
        fun read(row:JSONObject):E04SurfaceKey{
            require(row.keys().asSequence().toSet()==setOf("frame","pose"))
            val frame=when(val x=row.get("frame")){
                is Int->x
                is Long->Math.toIntExact(x)
                else->error("Expected a whole shot frame")
            }
            val coordinates=row.getJSONArray("pose")
            require(coordinates.length()==7)
            return E04SurfaceKey(frame,List(7){coordinates.getDouble(it)})
        }
    }
}

/** Immutable E03 observation in an E04 shot, never the other way around.
 * Poses: center XYZ, world-space bounding diagonal, pitch, yaw, roll. */
internal data class E04Surface(
    val result:String,val file:String,val size:Long,val sha:String,val namespace:String,val producer:String,val revision:String,
    val id:String=UUID.randomUUID().toString(),val from:List<Double> = neutral,val to:List<Double> = from,val ease:Boolean=true,
    val keys:List<E04SurfaceKey> = emptyList(),val planted:Boolean=false,val supportPlane:Boolean=false,val skin:E04Rig?=null,
    val followVertex:Int?=null,val motionMap:String?=null,val generalRigClip:String?=null,val generalRigStage:Boolean=false,
    val phaseBindings:List<E04PhaseRigBinding> = emptyList(),val ownerOriginal:Boolean=false
){
    init{
        val p=NexusCorpusProtocol
        require(p.uuid.matches(result)&&p.uuid.matches(namespace)&&p.uuid.matches(id))
        if(ownerOriginal){val original=E04OriginalModel(sha,size);require(file=="original.glb"&&result==original.id&&namespace==original.id&&producer==E04OriginalModel.custody&&revision==sha&&generalRigStage&&generalRigClip!=null)}
        else require(file.matches(Regex("output-[0-9]+\\.glb")))
        require(size in 64..0xffff_ffffL&&listOf(sha,producer,revision).all{p.sha.matches(it)})
        require(!supportPlane||planted)
        require(motionMap==null||skin!=null&&p.sha.matches(motionMap))
        require(!generalRigStage||generalRigClip!=null)
        require(phaseBindings.isEmpty()||skin!=null&&phaseBindings.distinctBy{it.joint to it.scheduledFrame}.size==phaseBindings.size)
        require(generalRigClip==null||p.sha.matches(generalRigClip)&&skin==null&&motionMap==null&&followVertex==null&&!planted&&!supportPlane)
        require(followVertex==null||skin!=null&&followVertex>=0){"Tracking a vertex needs the prepared project rig"}
        require(keys.zipWithNext().all{(a,b)->a.frame<b.frame}){"Object keyframes must be unique and ordered"}
    }
    val projection get()=if(generalRigStage)"native-general-rig-stage/1" else if(generalRigClip!=null)"native-general-rig-layer/1" else if(skin==null)NexusAnimationSurface.SCHEMA else E04Rig.PROJECTION
    fun sameSource(other:E04Surface)=(skin?.let{a->other.skin?.let{a.matches(it)}==true}?: (other.skin==null))&&
        copy(from=other.from,to=other.to,ease=other.ease,keys=other.keys,planted=other.planted,
            supportPlane=other.supportPlane,skin=other.skin,followVertex=other.followVertex,motionMap=other.motionMap,phaseBindings=other.phaseBindings)==other
    fun check(frames:Int,distance:Double){
        require(frames>0&&keys.all{it.frame in 1 until frames-1}){"Move or remove object keys outside this shot"}
        require(skin?.keys?.all{it.frame<frames}!=false){"Move or remove joint samples outside this shot"}
        skin?.shapes?.forEach{it.check(frames)}
        require(phaseBindings.all{it.matches(skin,frames)}){"Rebind or detach the selected phase action after changing its key or shot duration."}
        for(key in listOf(from,to)+keys.map{it.pose}){
            require(key.size==7&&key.all{it.isFinite()})
            val center=key[2];val radius=key[3]/2
            require(radius>0&&center+radius<=0&&center-radius> -distance){"Fit the 3D surface between camera and backdrop at both motion keys"}
        }
        require(frames>1||from==to){"A single frame needs a fixed object pose"}
    }
    fun poseAt(frame:Int,frames:Int):List<Double>{
        require(frame in 0 until frames)
        if(frame==0)return from
        if(frame==frames-1)return to
        val insertion=keys.binarySearchBy(frame){it.frame}
        if(insertion>=0)return keys[insertion].pose
        val right=-insertion-1
        val left=keys.getOrNull(right-1)
        val next=keys.getOrNull(right)?.takeIf{it.frame<frames-1}
        val span=(next?.frame?:frames-1)-(left?.frame?:0)
        require(span>0)
        val t=(frame-(left?.frame?:0)).toDouble()/span
        val phase=if(ease)t*t*(3.0-2.0*t)else t
        val a=left?.pose?:from
        val b=next?.pose?:to
        return List(7){a[it]*(1.0-phase)+b[it]*phase}
    }
    fun json(publicView:Boolean=false)=JSONObject().put("id",id).put("profile",if(ownerOriginal)"OriginalModel" else "E03").put("namespace",namespace)
        .put("sha256",sha).put("bytes",size).put("producer",producer).put("revision",revision)
        .put("from",JSONArray(from)).put("to",JSONArray(to)).put("ease",ease)
        .apply{
            if(keys.isNotEmpty())put("keys",JSONArray(keys.map{it.json()}))
            if(planted)put("plantLowPoint",true)
            if(supportPlane)put("checkSupport",true)
            if(skin!=null)put("skin",skin.json())
            if(followVertex!=null)put("followVertex",followVertex)
            if(!publicView){if(phaseBindings.isNotEmpty())put("phaseBindings",JSONArray(phaseBindings.map{it.json()}));put("result",result);put("file",file);put("motionMap",motionMap);generalRigClip?.let{put("generalRigClip",it)};if(generalRigStage)put("generalRigStage",true)}
        }
    companion object{
        val neutral=listOf(0.0,0.0,-0.5,0.65,0.0,0.0,0.0)
        fun read(row:JSONObject):E04Surface{
            fun pose(k:String):List<Double>{
                val a=row.getJSONArray(k);require(a.length()==7)
                return List(7){a.getDouble(it)}
            }
            val original=row.getString("profile")=="OriginalModel";require(original||row.get("profile")=="E03")
            return E04Surface(row.getString("result"),row.getString("file"),row.getLong("bytes"),row.getString("sha256"),
                row.getString("namespace"),row.getString("producer"),row.getString("revision"),row.getString("id"),
                pose("from"),pose("to"),row.getBoolean("ease"),
                row.optJSONArray("keys")?.let{keys->List(keys.length()){E04SurfaceKey.read(keys.getJSONObject(it))}}?:emptyList(),
                exactFlag(row,"plantLowPoint"),exactFlag(row,"checkSupport"),
                if(row.has("skin"))E04Rig.read(row.getJSONObject("skin"))else null,
                if(row.has("followVertex"))row.get("followVertex") as Int else null,
                if(row.has("motionMap"))row.get("motionMap") as String else null,
                row.optString("generalRigClip").takeIf{it.isNotBlank()},exactFlag(row,"generalRigStage"),
                row.optJSONArray("phaseBindings")?.let{v->List(v.length()){E04PhaseRigBinding.read(v.getJSONObject(it))}}?:emptyList(),original)
        }
        private fun exactFlag(row:JSONObject,field:String):Boolean{
            val value=row.opt(field)?:return false
            require(value is Boolean)
            return value
        }
        fun selectOriginal(original:E04OriginalModel,distance:Double,clip:String):E04Surface{
            val pose=neutral.toMutableList().apply{set(2,-distance/2);set(3,distance*0.65)}
            return E04Surface(original.id,"original.glb",original.bytes,original.sha,original.id,E04OriginalModel.custody,original.sha,
                from=pose,generalRigClip=clip,generalRigStage=true,ownerOriginal=true)
        }
        fun select(saved:NexusIntegratedResults.Saved,distance:Double):E04Surface{
            require(saved.profile=="E03"&&saved.mime=="model/gltf-binary")
            val pose=neutral.toMutableList().apply{set(2,-distance/2);set(3,distance*0.65)}
            return E04Surface(saved.id,saved.file,saved.bytes,saved.sha,saved.namespace,saved.producer,saved.revision,from=pose)
        }
    }
}

/** Stream de-indexed source triangles in original face order, retaining only
 * a bounded vertex-page working set. Files, not the UI, computes the camera
 * projection, perspective texture coordinates and depth comparisons. */
internal class NexusAnimationSurface private constructor(
    private val mesh:E04Surface,private val saved:NexusIntegratedResults.Saved,private val file:File,
    private val facts:JSONObject,private val width:Int,private val height:Int,private val texture:JSONObject,
    private val placement:JSONObject,private val work:Long,private val memory:Long,private val stem:E04ShapeStem?
){
    private val p=NexusCorpusProtocol
    private val frames=NexusAnimationSequence
    private val area=width.toLong()*height
    private val vertices=facts.getInt("vertices")
    private val triangles=facts.getInt("triangles")
    private val indexOffset=if(mesh.skin==null)facts.getLong("pngOffset")-triangles*12L else facts.getLong("indexOffset")
    private val vertexOffset=if(mesh.skin==null)indexOffset-vertices*20L else facts.getLong("positionOffset")
    private val stride=20+4*(mesh.skin?.joints?:0)
    private val poseHash=mesh.skin?.let{MessageDigest.getInstance("SHA-256")}
    private val watch=mesh.followVertex?.let{
        JSONObject().put("vertex",it).put("source",mesh.sha).put("point",placement.getJSONObject("watch").getString("sha256"))
    }
    private val tracking=watch?.let{MessageDigest.getInstance("SHA-256")}
    private val digest=MessageDigest.getInstance("SHA-256")
    private val stamp=file.lastModified()
    private var untilFrame=0
    private val speech=mesh.skin?.morph?.speech
    private var weightDigest=stem?.start?:speech?.start
    private val additionalSpeech=mesh.skin?.additionalMorphs.orEmpty().mapIndexedNotNull{i,shape->shape.speech?.let{Triple(i,shape,it)}}
    private var additionalDigests=additionalSpeech.map{it.third.start}
    private var covered=0L
    private var visible=0L
    private var worldAnchor:List<Double>?=null

    private fun sourceStillPresent(){
        require(file.canonicalFile==file&&file.isFile&&file.length()==mesh.size&&file.lastModified()==stamp){
            "The selected 3D surface changed during projection"
        }
    }

    private inner class Geometry(private val input:RandomAccessFile){
        private val window=minOf(2048L,memory/(stride+16)).coerceAtLeast(1).toInt()
        private val pages=LinkedHashMap<Int,ByteArray>(16,0.75f,true)
        private val maximum=(memory/(window.toLong()*stride)).coerceAtLeast(1)
        private fun point(index:Int,destination:ByteArray,start:Int,signal:CancellationSignal){
            require(index in 0 until vertices)
            val page=index/window
            val offset=(index%window)*stride
            val block=pages[page]?:run{
                if(pages.size.toLong()>=maximum)pages.remove(pages.keys.first())
                val first=page*window
                val n=minOf(vertices-first,window)
                val bytes=if(mesh.skin!=null)E04Rig.page(input,facts,mesh.skin.joints,first,n,signal) else{
                    input.seek(vertexOffset+first*20L)
                    ByteArray(n*20).also{input.readFully(it)}
                }
                pages[page]=bytes
                bytes
            }
            block.copyInto(destination,start,offset,offset+stride)
        }
        fun read(first:Int,count:Int,signal:CancellationSignal):ByteArray{
            require(first>=0&&count in 1..triangles-first)
            val indices=ByteArray(Math.multiplyExact(count,12))
            input.seek(indexOffset+first*12L);input.readFully(indices)
            val words=ByteBuffer.wrap(indices).order(ByteOrder.LITTLE_ENDIAN)
            val data=ByteArray(Math.multiplyExact(count,3*stride))
            repeat(3*count){i->
                if(i%256==0)signal.throwIfCanceled()
                point(words.int,data,stride*i,signal)
            }
            return data
        }
    }

    fun project(base:File,camera:JSONObject,signal:CancellationSignal,invoke:(JSONObject)->JSONObject,
                report:(String)->Unit):JSONObject{
        sourceStillPresent()
        require(camera.getInt("offset")==untilFrame)
        val count=camera.getInt("count")
        val extent=Math.toIntExact(area*8L*count)
        if(watch!=null){
            require(!camera.has("focus"))
            // The actual observed landmark, not the raw rig or tracker,
            // is carried from each depth window into this same camera.
            camera.put("watch",watch)
        }
        val drive=stem?.window(untilFrame,count,checkNotNull(weightDigest))
        val speechWindow=speech?.let{JSONObject().put("schema","e04.speech-shape-window/1").put("source",it.source)
            .put("cue",it.cue).put("offset",untilFrame).put("count",count).put("prior",checkNotNull(weightDigest))}
        val expectedSpeech=speech?.let{
            val chain=E04WeightChain(checkNotNull(weightDigest),untilFrame)
            val rig=checkNotNull(mesh.skin);val shape=checkNotNull(rig.morph)
            repeat(count){i->chain.add(untilFrame+i,shape.sample(untilFrame+i,rig.smooth).toFloat())}
            chain.finish(untilFrame+count)
        }
        val additionalWindows=if(additionalSpeech.isEmpty())null else JSONArray(additionalSpeech.mapIndexed{i,(index,_,speech)->
            JSONObject().put("schema","e04.speech-shape-window/1").put("shape",index).put("source",speech.source).put("cue",speech.cue)
                .put("offset",untilFrame).put("count",count).put("prior",additionalDigests[i])
        })
        val expectedAdditional=additionalSpeech.mapIndexed{i,(_,shape,_)->
            val chain=E04WeightChain(additionalDigests[i],untilFrame)
            repeat(count){j->chain.add(untilFrame+j,shape.sample(untilFrame+j,checkNotNull(mesh.skin).smooth).toFloat())}
            chain.finish(untilFrame+count)
        }
        val scope=p.digest(p.copy(camera).put("schema",mesh.projection).put("edition",base.name).put("shapeWindow",drive).put("speechWindow",speechWindow)
            .put("additionalSpeechWindows",additionalWindows).put("placement",placement).put("source",mesh.sha).put("texture",texture.getString("sha256")))
        val directory=NexusAnimationTakes.directory(base,"surface-windows")
        val path=File(directory,scope)
        require(path.canonicalFile==path)
        val cache=AtomicFile(path)
        // An interrupted page can be replayed, not accepted as a completed
        // window. Neither a camera nor a texture edit reuses old depth.
        fun checked(surface:JSONObject):JSONObject{
            require(surface.getInt("total")==triangles&&surface.getInt("consumed") in 1..triangles)
            require(p.sha.matches(surface.getString("camera"))&&p.sha.matches(surface.getString("geometry")))
            require(surface.has("skinPose")== (mesh.skin!=null))
            if(mesh.skin!=null)require(p.sha.matches(surface.getString("skinPose")))
            require(surface.has("weightDigest")== (stem!=null||speech!=null))
            if(stem!=null)require(p.sha.matches(surface.getString("weightDigest")))
            if(speech!=null)require(surface.getString("weightDigest")==expectedSpeech)
            require(surface.has("additionalWeightDigests")==additionalSpeech.isNotEmpty())
            if(additionalSpeech.isNotEmpty())require(p.canonical(surface.getJSONArray("additionalWeightDigests"))==p.canonical(JSONArray(expectedAdditional)))
            require(surface.has("tracking")== (watch!=null))
            if(watch!=null){
                val track=surface.getJSONObject("tracking")
                require(track.get("vertex")==mesh.followVertex&&p.sha.matches(track.getString("sha256"))&&
                    track.getString("data").length==Math.multiplyExact(count,48)&&track.get("seen") is Boolean)
                require(frames.sha(frames.unpack(track.getString("data"),Math.multiplyExact(count,24)))==track.get("sha256"))
                if(surface.getInt("consumed")==triangles)require(track.get("seen")==true)
            }
            if(mesh.planted&&surface.getInt("consumed")==triangles)require(surface.getBoolean("anchorObserved"))
            return surface
        }
        fun remember(surface:JSONObject)=NexusAnimationSurfaceCache.write(cache,directory,scope,surface,extent,signal)
        var previous=if(path.exists()||File(path.path+".bak").exists())try{
            checked(NexusAnimationSurfaceCache.read(cache,scope,extent,signal))
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){null}else null
        var first=previous?.getInt("consumed")?:0
        if(first<triangles){
            // Bound a page by current working memory and the request's
            // metered vertex work. Fine-grained raster charges can still
            // refuse a dense page; split it without changing face order.
            val maxByWork=maxOf(1L,work/((8192L+512L*(mesh.skin?.joints?:0))*count))
            val maxByMemory=memory/maxOf(1024L,24L*stride)
            val maxByEncoding=Int.MAX_VALUE/(6L*stride)
            var page=minOf(maxByWork,maxByMemory,maxByEncoding,triangles.toLong()).coerceAtLeast(1).toInt()
            RandomAccessFile(file,"r").use{handle->
                val geometry=Geometry(handle)
                var lastSaved=android.os.SystemClock.elapsedRealtime()
                while(first<triangles){
                    signal.throwIfCanceled()
                    sourceStillPresent()
                    val n=minOf(page,triangles-first)
                    val data=geometry.read(first,n,signal)
                    val sha=frames.sha(data)
                    val request=p.copy(camera).put("mode","surface").put("meshSha256",mesh.sha)
                        .put("texture",texture).put("placement",placement).put("triangles",frames.hex(data))
                        .put("pageSha256",sha).put("totalTriangles",triangles).put("firstTriangle",first)
                        .put("previousSurface",previous).put("shapeWindow",drive).put("speechWindow",speechWindow).put("additionalSpeechWindows",additionalWindows)
                    report("3D · frame "+untilFrame+" · faces "+first+" / "+triangles)
                    val reply=try{invoke(request)}catch(e:Exception){
                        signal.throwIfCanceled()
                        val reason=e.message.orEmpty()
                        if(n==1||(!reason.contains("E_RESOURCE")&&!reason.contains("E_LIMIT")))throw e
                        page=n/2
                        continue
                    }
                    require(reply.getString("meshSha256")==mesh.sha&&reply.getString("pageSha256")==sha)
                    val surface=checked(reply.getJSONObject("surface"))
                    val ending=first+n
                    require(surface.getInt("consumed")==ending)
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(ending==triangles||now-lastSaved>=1500L){
                        // The streamed write already verifies the complete
                        // pixel hash before promoting the atomic checkpoint.
                        remember(surface);lastSaved=now
                    }else NexusAnimationSurfaceCache.verify(surface,extent,signal)
                    first=ending
                    previous=surface
                }
            }
        }
        sourceStillPresent()
        val result=checkNotNull(previous)
        digest.update(p.utf8(result.getString("sha256")))
        untilFrame=Math.addExact(untilFrame,count)
        return result
    }

    fun observe(projection:JSONObject,surface:JSONObject,count:Int){
        require(projection.getString("projection")==mesh.projection)
        val actual=projection.getJSONObject("surfaceEvidence")
        require(actual.get("sha256")==surface.get("sha256"))
        if(poseHash!=null){
            val witness=surface.getString("skinPose")
            require(actual.get("skinPose")==witness&&p.sha.matches(witness))
            poseHash.update(p.utf8(witness))
            if(tracking!=null){
                val row=surface.getJSONObject("tracking")
                val packed=frames.unpack(row.getString("data"),Math.multiplyExact(count,24))
                require(p.same(checkNotNull(watch),actual.getJSONObject("watch"))&&
                    row.get("sha256")==actual.get("trackSha256")&&frames.sha(packed)==row.get("sha256"))
                tracking.update(packed)
            }
            if(stem!=null||speech!=null){
                val next=surface.getString("weightDigest")
                require(next==actual.get("weightDigest")&&next!=weightDigest&&p.sha.matches(next))
                weightDigest=next
            }
            if(additionalSpeech.isNotEmpty()){
                val next=surface.getJSONArray("additionalWeightDigests")
                require(next.length()==additionalDigests.size&&p.canonical(actual.getJSONArray("additionalWeightDigests"))==p.canonical(next))
                additionalDigests=List(next.length()){i->next.getString(i).also{require(p.sha.matches(it)&&it!=additionalDigests[i])}}
            }
        }
        if(mesh.planted){
            require(actual.getBoolean("anchorObserved"))
            if(mesh.supportPlane)require(actual.getBoolean("supportPlaneChecked"))
            val world=actual.getJSONArray("anchorWorld")
            require(world.length()==3&&p.canonical(world)==p.canonical(surface.getJSONArray("anchorWorld")))
            val values=List(3){world.getDouble(it)}
            require(values.all{it.isFinite()}&&(worldAnchor==null||worldAnchor==values)){
                "The actual projected point moved between frame windows"
            }
            worldAnchor=values
        }
        val hit=actual.getLong("sampled");val clear=actual.getLong("unblocked")
        require(hit in 0..area*count&&clear in 0..hit)
        covered=Math.addExact(covered,hit);visible=Math.addExact(visible,clear)
    }
    fun evidence(total:Int,signal:CancellationSignal):JSONObject{
        require(total==untilFrame)
        sourceStillPresent()
        NexusIntegratedResults.verify(file,saved,signal)
        return JSONObject().put("id",mesh.id).put("sha256",mesh.sha)
            .put("geometry",facts).put("placement",if(mesh.skin==null)placement else JSONObject().apply{
                for(k in placement.keys())if(k!="skin"&&k!="anchor"&&k!="watch")put(k,placement.get(k))
                put("skin",mesh.skin.json())
                placement.optJSONObject("anchor")?.let{put("anchor",p.copy(it).apply{remove("weights")})}
            }).put("sampled",covered).put("unblocked",visible)
            .put("skinPoseDigest",poseHash?.let{p.hex(it.digest())}).put("motionMap",mesh.motionMap)
            .put("shapeSound",stem?.proof(total,checkNotNull(weightDigest)))
            .put("speechShape",speech?.json()?.put("consumedFrames",total)?.put("weightDigest",checkNotNull(weightDigest)))
            .apply{if(additionalSpeech.isNotEmpty())put("additionalSpeechShapes",JSONArray(additionalSpeech.mapIndexed{i,(_,shape,speech)->
                speech.json().put("vertex",shape.vertex).put("consumedFrames",total).put("weightDigest",additionalDigests[i])}))}
            .put("tracking",tracking?.let{JSONObject().put("vertex",mesh.followVertex).put("frames",total)
                .put("worldSha256",p.hex(it.digest()))})
            .put("texturePlate",texture.getString("sha256")).put("depthWindowsDigest",p.hex(digest.digest()))
            .apply{
                if(mesh.planted)put("pinnedWorldPoint",JSONArray(checkNotNull(worldAnchor)))
                if(mesh.supportPlane)put("sampledSupportPlaneChecked",true)
            }
    }

    companion object{
        const val SCHEMA="perspective-rigid-surface/1"
        private fun texture(file:File,format:JSONObject,detail:JSONObject,w:Int,h:Int,signal:CancellationSignal):JSONObject{
            val options=BitmapFactory.Options().apply{inScaled=false;inSampleSize=1;inPreferredConfig=Bitmap.Config.ARGB_8888}
            val largest=maxOf(format.getInt("textureWidth"),format.getInt("textureHeight"))
            val blend=detail.optJSONObject("material")?.opt("alphaMode")=="BLEND"
            while(largest/options.inSampleSize/2>=maxOf(w,h))options.inSampleSize*=2
            val image=file.inputStream().use{source->
                source.channel.position(detail.getLong("pngOffset"))
                requireNotNull(BitmapFactory.decodeStream(source,null,options))
            }
            try{
                val target=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                try{
                    // UV coordinates span the full texture, unlike fitting a
                    // 2D reference plate. Never crop or recenter its chart.
                    Canvas(target).drawBitmap(image,null,Rect(0,0,w,h),Paint(Paint.FILTER_BITMAP_FLAG))
                    val rgba=ByteArray(Math.multiplyExact(Math.multiplyExact(w,h),4))
                    val row=IntArray(w)
                    repeat(h){y->
                        signal.throwIfCanceled()
                        target.getPixels(row,0,w,0,y,w,1)
                        for((x,color) in row.withIndex()){
                            val i=(w*y+x)*4
                            rgba[i]=(color ushr 16).toByte();rgba[i+1]=(color ushr 8).toByte()
                            rgba[i+2]=color.toByte()
                            rgba[i+3]=if(blend)(color ushr 24).toByte()else (-1).toByte()
                        }
                    }
                    return JSONObject().put("sha256",NexusAnimationSequence.sha(rgba)).put("data",NexusAnimationSequence.hex(rgba))
                }finally{target.recycle()}
            }finally{image.recycle()}
        }
        /** Read the actual GLB position stream (not a projected pixel).
         * A deterministic lowest point is valid only if a triangle uses it.
         * The native window also checks its coordinates against actual pages. */
        private fun lowestVertex(file:File,detail:JSONObject,skin:E04Rig?,signal:CancellationSignal):JSONObject{
            fun check()=signal.throwIfCanceled()
            val vertices=detail.getInt("vertices")
            val triangles=detail.getInt("triangles")
            val indexed=if(skin==null)detail.getLong("pngOffset")-triangles*12L else detail.getLong("indexOffset")
            val offset=if(skin==null)indexed-vertices*20L else detail.getLong("positionOffset")
            val stride=if(skin==null)20 else 12
            require(vertices>=3&&triangles>0&&offset>=0)
            return RandomAccessFile(file,"r").use{source->
                source.seek(offset)
                var index=-1
                var min=Float.POSITIVE_INFINITY
                var point=floatArrayOf()
                val data=ByteArray(20*1024)
                val buffer=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                var first=0
                while(first<vertices){
                    check()
                    val n=minOf(vertices-first,1024)
                    source.readFully(data,0,n*stride)
                    for(i in 0 until n){
                        val x=buffer.getFloat(i*stride)
                        val y=buffer.getFloat(i*stride+4)
                        val z=buffer.getFloat(i*stride+8)
                        require(x.isFinite()&&y.isFinite()&&z.isFinite())
                        if(y<min){min=y;index=first+i;point=floatArrayOf(x,y,z)}
                    }
                    first+=n
                }
                require(index>=0&&source.filePointer==offset+vertices.toLong()*stride)
                source.seek(indexed)
                var remaining=Math.multiplyExact(triangles.toLong(),3L)
                var seen=false
                while(remaining>0&&!seen){
                    check()
                    val n=minOf(remaining,data.size/4L).toInt()
                    source.readFully(data,0,n*4)
                    seen=(0 until n).any{buffer.getInt(it*4)==index}
                    remaining-=n
                }
                require(seen){"The lowest observed point has no supporting triangle. Use free placement for this surface."}
                JSONObject().put("vertex",index).put("local",JSONArray(point.map{it.toDouble()})).apply{
                    if(skin!=null){
                        val row=E04Rig.page(source,detail,skin.joints,index,1,signal)
                        put("weights",NexusAnimationSequence.hex(row.copyOfRange(20,row.size)))
                    }
                }
            }
        }

        fun prepare(c:Context,mesh:E04Surface?,project:String,w:Int,h:Int,window:Int,
                    pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,stem:E04ShapeStem?=null):NexusAnimationSurface?{
            require(mesh?.skin?.morph?.response==stem?.drive)
            if(mesh==null)return null
            NexusPhoneBudget.ready(c,signal)
            val ref=NexusIntegratedResults.Saved(mesh.result,"E03","","model/gltf-binary",mesh.file,mesh.size,mesh.sha,0L)
            val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,ref))
            require(saved.profile=="E03"&&saved.mime==ref.mime&&saved.id==mesh.result&&saved.file==mesh.file&&
                saved.bytes==mesh.size&&saved.sha==mesh.sha&&saved.namespace==mesh.namespace&&saved.revision==mesh.revision&&
                saved.producer==mesh.producer&&saved.project.orEmpty()==project){"Restore the exact project surface"}
            val receipt=File(file.parentFile,"receipt.json")
            require(receipt.canonicalFile==receipt&&receipt.isFile&&NexusJournalWire.admitLocal(receipt.length(),copies=12))
            val record=JSONObject(receipt.readText()).getJSONObject("nativeResult")
            val geometry:JSONObject
            val format:JSONObject
            val proof=if(mesh.skin==null){
                require(record.getString("revision")==mesh.revision&&record.getString("executable")==mesh.producer)
                val view=NexusCreativeSurface.inspect(file,mesh.sha,record,0xffff_ffffL){signal.throwIfCanceled()}
                geometry=view.detail;format=view.format
                null
            }else{
                NexusIntegratedResults.verify(file,saved,signal)
                val direct=NexusCreativeRig.approve(record,saved)
                require(mesh.skin.matches(E04Rig.select(direct)))
                NexusAnimationRemap.confirm(c,project,mesh,direct)
                geometry=direct.detail.getJSONObject("surface");format=direct.format
                direct
            }
            val low=geometry.getJSONArray("min");val high=geometry.getJSONArray("max")
            val center=JSONArray()
            var square=0.0
            for(k in 0..2){
                val a=low.getDouble(k);val z=high.getDouble(k)
                center.put((z+a)*0.5);square+=(z-a)*(z-a)
            }
            require(square>0.0&&square.isFinite())
            val placement=JSONObject().put("center",center).put("diagonal",kotlin.math.sqrt(square))
                .put("from",JSONArray(mesh.from)).put("to",JSONArray(mesh.to)).put("ease",mesh.ease)
                .apply{if(mesh.keys.isNotEmpty())put("keys",JSONArray(mesh.keys.map{it.json()}))}
            if(mesh.skin!=null)placement.put("skin",mesh.skin.placement(checkNotNull(proof),file))
            mesh.followVertex?.let{vertex->
                require(vertex in 0 until geometry.getInt("vertices")){"Restore a valid tracking vertex"}
                val row=RandomAccessFile(file,"r").use{
                    E04Rig.page(it,geometry,checkNotNull(mesh.skin).joints,vertex,1,signal)
                }
                placement.put("watch",JSONObject().put("vertex",vertex)
                    .put("sha256",NexusAnimationSequence.sha(row)).put("data",NexusAnimationSequence.hex(row)))
            }
            if(mesh.planted)placement.put("anchor",lowestVertex(file,geometry,mesh.skin,signal))
            if(mesh.supportPlane)placement.put("checkSupport",true)
            val grant=NexusIntegratedExecutables.retained(c,pin).admission.resources
            val free=Runtime.getRuntime().let{it.maxMemory()-(it.totalMemory()-it.freeMemory())}
            val reserved=Math.addExact(window*48L,Math.multiplyExact(maxOf(w,h).toLong()*maxOf(w,h),24L))
            require(window<=Int.MAX_VALUE/4&&reserved<free/2&&free/32>=65536L){"Not enough safe working memory for this mesh and texture window"}
            val page=minOf(free/32,NexusNativeTaskOptions.positiveInteger(grant,"memory_bytes")/16)
            require(page>=65536L)
            val work=NexusNativeTaskOptions.positiveInteger(grant,"work")
            require(page>=24L*(20L+4L*(mesh.skin?.joints?:0))){"Not enough safe working room for one complete rigged triangle"}
            val tex=texture(file,format,geometry,w,h,signal)
            return NexusAnimationSurface(mesh,saved,file,geometry,w,h,tex,placement,work,page,stem)
        }
    }
}
