package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs

/** A local-pose derivative of a completed cut, never another animator.
 * Files writes the GLB document and samples the same E04 pivot curves.
 * The host copies the exact observed BIN once, appends the ordered lanes
 * and authenticates the reopenable local artifact before any disclosure. */
internal object NexusAnimationRigClip{
    const val MIME="model/gltf-binary"
    private const val DOMAIN="nexus.private.e04-clip/1\n"
    private const val PENDING="nexus.private.e04-clip-progress/1\n"
    private const val PAGE=65536
    private val p=NexusCorpusProtocol
    private val store=NexusAnimationTakes
    private val files=NexusIntegratedResults
    private val wire=NexusAnimationSequence
    data class Artifact(val file:File,val sha:String,val bytes:Long,val receipt:JSONObject)
    private data class Cut(val directory:File,val proof:NexusCreativeRig,val source:File,val shot:E04Shot,
        val rig:E04Rig,val fps:Int,val binding:JSONObject,val grant:Long,val memory:Long,val stem:E04ShapeStem?){
        val file get()=File(directory,"joints.glb")
        val receipt get()=File(directory,"receipt")
        val checkpoint get()=File(directory,"cursor")
        val sourceStart get()=proof.detail.getJSONObject("surface").getLong("positionOffset")
        val binary get()=proof.bytes-sourceStart
    }

    private fun bind(c:Context,pin:NexusPrivateReviewSource.Binding,plan:String,shot:String,signal:CancellationSignal):Cut{
        require(pin.profile=="E04"&&pin.kind=="integrated"&&p.sha.matches(plan)&&p.uuid.matches(shot))
        val result=files.sequence(c,pin,plan)
        require(result.take.project.isNotBlank()&&!result.record.has("measuredProduction"))
        files.verify(result.file,result.saved,signal)
        val index=result.take.shots.indexOfFirst{it.id==shot}
        require(index>=0)
        val cut=result.take.shots[index]
        val model=checkNotNull(cut.surface)
        val rig=checkNotNull(model.skin)
        require(cut.frames in 2 until Int.MAX_VALUE&&(rig.keys.isNotEmpty()||rig.shapes.isNotEmpty())){
            "Key a changing joint or blend shape before exporting."
        }
        rig.shapes.forEach{it.check(cut.frames)}
        val observed=result.record.getJSONArray("shotEvidence").getJSONObject(index)
        require(observed.get("id")==shot&&observed.getInt("frames")==cut.frames)
        require(!observed.has("repair")){"A region repair combines takes. Render a whole cut before exporting its motion."}
        val evidence=observed.getJSONObject("surface")
        require(evidence.get("id")==model.id&&evidence.get("sha256")==model.sha)
        val confirmed=rig.publication(evidence,model.followVertex,cut.frames)
        val ref=NexusIntegratedResults.Saved(model.result,"E03","",MIME,model.file,model.size,model.sha,0L)
        val (item,file)=files.resolve(c,files.uri(c,ref))
        require(item.profile=="E03"&&item.mime==MIME&&item.id==model.result&&item.file==model.file&&
            item.bytes==model.size&&item.sha==model.sha&&item.namespace==model.namespace&&item.producer==model.producer&&
            item.revision==model.revision&&item.project==result.take.project)
        files.verify(file,item,signal)
        val proof=NexusCreativeRig.reopen(file,item)
        require(rig.matches(E04Rig.select(proof))&&p.same(evidence.getJSONObject("geometry"),proof.detail.getJSONObject("surface")))
        require(evidence.opt("motionMap")==model.motionMap)
        NexusAnimationRemap.confirm(c,result.take.project,model,proof)
        val binding=JSONObject().put("schema","nexus.e04-joint-clip/1").put("plan",plan).put("shot",shot)
            .put("project",result.take.project).put("sequence",result.take.sequence).put("asset",model.id)
            .put("picture",result.saved.sha).put("producer",pin.sha).put("revision",pin.revision)
            .put("motionMap",model.motionMap)
            .put("namespace",pin.namespace).put("sourceSha256",model.sha).put("sourceRevision",model.revision)
            .put("sourceProducer",model.producer).put("sourceNamespace",model.namespace)
            .put("frameCount",cut.frames).put("fps",result.take.fps).put("cutEvidence",p.digest(confirmed))
            .put("curves",p.digest(rig.json())).put("paletteSha256",rig.palette)
        rig.morph?.speech?.let{
            val first=result.take.shots.take(index).fold(0){n,row->Math.addExact(n,row.frames)}
            NexusSpeechShape.verify(c,result.take,cut,first,result.codec.count,signal)
            val actual=confirmed.getJSONObject("speechShape")
            val weights=E04WeightChain(it.start)
            for(frame in 0 until cut.frames){
                signal.throwIfCanceled()
                weights.add(frame,checkNotNull(rig.morph).sample(frame,rig.smooth).toFloat())
            }
            require(weights.finish(cut.frames)==actual.getString("weightDigest"))
            binding.put("speechShape",actual)
        }
        if(rig.additionalMorphs.any{it.speech!=null}){
            val first=result.take.shots.take(index).fold(0){n,row->Math.addExact(n,row.frames)}
            NexusSpeechShape.verify(c,result.take,cut,first,result.codec.count,signal)
            val actual=confirmed.getJSONArray("additionalSpeechShapes")
            val shapes=rig.additionalMorphs.filter{it.speech!=null}
            require(actual.length()==shapes.size)
            shapes.forEachIndexed{i,shape->
                val observed=actual.getJSONObject(i);require(observed.getInt("vertex")==shape.vertex)
                val weights=E04WeightChain(checkNotNull(shape.speech).start)
                for(frame in 0 until cut.frames){signal.throwIfCanceled();weights.add(frame,shape.sample(frame,rig.smooth).toFloat())}
                require(weights.finish(cut.frames)==observed.getString("weightDigest"))
            }
            binding.put("additionalSpeechShapes",actual)
        }
        val stem=if(rig.morph?.response==null)null else{
            val first=result.take.shots.take(index).fold(0){n,row->Math.addExact(n,row.frames)}
            val linked=checkNotNull(E04PulseSession.Sources(c,result.take,result.codec.count,signal).stem(cut,first))
            val observedSound=confirmed.getJSONObject("shapeSound")
            require(p.same(observedSound,linked.proof(cut.frames,observedSound.getString("weightDigest")))){
                "The original cue, timing or sound producer changed."
            }
            binding.put("shapeSound",observedSound)
            linked
        }
        val root=store.directory(store.base(c,pin),"pivot-clips")
        val dir=store.directory(root,p.digest(binding))
        val resources=NexusIntegratedExecutables.retained(c,pin).admission.resources
        val grant=minOf(0xffff_ffffL,NexusCreatorSpans.STORAGE_LIMIT,NexusNativeTaskOptions.positiveInteger(resources,"output_bytes"))
        val memory=NexusNativeTaskOptions.positiveInteger(resources,"memory_bytes")
        return Cut(dir,proof,file,cut,rig,result.take.fps,binding,grant,memory,stem)
    }

    private fun sign(domain:String,body:JSONObject):ByteArray{
        val row=JSONObject().put("body",body).put("publicKey",p.hex(NexusExecutableKeys.operator().encoded))
            .put("signature",p.hex(NexusExecutableKeys.sign(p.utf8(domain+p.canonical(body)))))
        return p.utf8(p.canonical(row))
    }
    private fun read(file:File,domain:String):JSONObject{
        require(file.isFile&&file.canonicalFile==file&&file.length() in 1..Runtime.getRuntime().maxMemory()/48)
        val signed=JSONObject(file.readText())
        require(NexusControlCreativeBrief.verify(signed,domain)==wire.sha(NexusExecutableKeys.operator().encoded))
        return signed.getJSONObject("body")
    }
    private fun hash(file:File,extent:Long,signal:CancellationSignal):MessageDigest{
        val md=MessageDigest.getInstance("SHA-256")
        require(file.canonicalFile==file&&file.isFile&&file.length()>=extent&&extent>0)
        file.inputStream().use{stream->
            val buffer=ByteArray(PAGE)
            var left=extent
            while(left>0){
                signal.throwIfCanceled()
                val count=stream.read(buffer,0,minOf(left,PAGE.toLong()).toInt())
                require(count>0)
                md.update(buffer,0,count)
                left-=count
            }
        }
        return md
    }
    private fun verified(cut:Cut,signal:CancellationSignal):Artifact{
        val record=read(cut.receipt,DOMAIN)
        val sha=record.getString("sha256")
        val size=record.getLong("bytes")
        require(p.same(record.getJSONObject("binding"),cut.binding)&&record.get("mime")==MIME&&
            record.get("interpolation")=="STEP"&&record.get("qualityAccepted")==false&&record.get("trainingAuthorized")==false)
        require(record.has("morph")== (cut.rig.additionalMorphs.isEmpty()&&cut.rig.morph!=null)&&record.has("morphs")==cut.rig.additionalMorphs.isNotEmpty())
        require(size in 1..cut.grant&&cut.file.length()==size&&p.sha.matches(sha)&&p.hex(hash(cut.file,size,signal).digest())==sha)
        return Artifact(cut.file,sha,size,record)
    }
    fun open(c:Context,pin:NexusPrivateReviewSource.Binding,plan:String,shot:String,signal:CancellationSignal):Artifact=
        verified(bind(c,pin,plan,shot,signal),signal)

    /** Only after the Control grant, signed delivery and original APNG
     * identity were checked. Rejoin the signed private clip; sealAsset
     * independently checks all returned bytes before exposing a range. */
    fun disclosed(c:Context,item:NexusIntegratedResults.Saved,delivery:JSONObject):File{
        val dependencies=delivery.getJSONObject("dependencies")
        val tech=delivery.getJSONObject("technical")
        val bindingKey=dependencies.getString("clipBinding")
        require(item.profile=="E04"&&item.mime=="image/apng"&&!item.project.isNullOrBlank()&&p.sha.matches(bindingKey))
        val pin=NexusIntegratedExecutables.retainedBinding(c,"E04",item.producer)
        val dir=File(store.base(c,pin),"pivot-clips/"+bindingKey)
        require(dir.isDirectory&&dir.canonicalFile==dir)
        val local=read(File(dir,"receipt"),DOMAIN)
        val binding=local.getJSONObject("binding")
        val source=dependencies.getJSONObject("sourceProducer")
        require(p.digest(binding)==bindingKey&&binding.get("schema")=="nexus.e04-joint-clip/1"&&
            binding.get("project")==item.project&&binding.get("picture")==item.sha&&binding.get("plan")==dependencies.get("plan")&&
            binding.get("producer")==item.producer&&binding.get("namespace")==item.namespace&&binding.get("revision")==item.revision&&
            binding.get("sourceSha256")==tech.get("sourceSha256")&&binding.get("paletteSha256")==tech.get("paletteSha256")&&
            binding.get("sourceProducer")==source.get("sha256")&&binding.get("sourceRevision")==source.get("revision")&&
            binding.get("sourceNamespace")==source.get("namespace")&&binding.get("shot")==tech.get("shot")&&
            binding.get("asset")==dependencies.get("asset")&&binding.get("curves")==p.digest(dependencies.getJSONObject("curves"))&&
            binding.get("cutEvidence")==dependencies.get("cutEvidence")&&binding.getInt("frameCount")==tech.getInt("frames")&&
            binding.getInt("fps")==tech.getInt("fps")&&local.get("sha256")==delivery.get("sha256")&&
            local.getLong("bytes")==delivery.getLong("bytes")&&local.get("mime")==MIME&&tech.get("format")==MIME&&
            local.get("interpolation")=="STEP"&&local.get("qualityAccepted")==false&&local.get("trainingAuthorized")==false)
        for(name in listOf("scope","targets","binaryStart","clockStart","samples","clipSpace","clock","headerSha256"))
            require(p.canonical(local.get(name))==p.canonical(dependencies.get(name)))
        require(!local.has("morphs")){"Use the ordinary Gallery export for an independent multi-shape model; this historical disclosure uses a single-target contract."}
        require(local.has("morph")== (tech.get("morph")==true)&&dependencies.has("morph")==local.has("morph"))
        if(local.has("morph")){
            val morph=local.getJSONObject("morph")
            require(p.same(morph,dependencies.getJSONObject("morph"))&&morph.has("shapeSound")==tech.has("cueDelivery"))
            if(morph.has("shapeSound")){
                val audio=morph.getJSONObject("shapeSound")
                require(p.same(audio,binding.getJSONObject("shapeSound"))&&audio.get("source")==tech.get("cueSourceSha256")&&
                    audio.getJSONObject("response").get("cue")==tech.get("cue"))
            }
        }
        return File(dir,"joints.glb")
    }
    private fun extent(header:ByteArray,total:Long,binary:Long){
        require(header.size>=32&&header.size%4==0&&binary==total-header.size)
        val words=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        require(words.int==0x46546c67&&words.int==2&&(words.int.toLong() and 0xffff_ffffL)==total)
        require(words.int==header.size-28&&words.int==0x4e4f534a)
        words.position(header.size-8)
        require((words.int.toLong() and 0xffff_ffffL)==binary&&words.int==0x004e4942)
    }
    internal fun observeLanes(file:RandomAccessFile,start:Long,frames:Int,fps:Int,channels:Int,
                              morph:E04ShapeClip?=null,check:()->Unit)=observeMultiLanes(file,start,frames,fps,channels,listOfNotNull(morph),check)
    internal fun observeMultiLanes(file:RandomAccessFile,start:Long,frames:Int,fps:Int,channels:Int,
                                  shapes:List<E04ShapeClip>,check:()->Unit){
        require(start>=0&&frames in 2 until Int.MAX_VALUE&&fps in 1..65535)
        val samples=frames+1
        val tracks=shapes.firstOrNull()?.layout?:E04ClipLayout(samples,channels)
        require(shapes.size==tracks.shapeCount&&shapes.all{it.layout==tracks}&&shapes.map{it.target}==shapes.indices.toList())
        require(tracks.channels==channels&&tracks.samples==samples&&file.length()==Math.addExact(start,tracks.tail))
        file.seek(start)
        val bytes=ByteArray(PAGE)
        val words=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var moves=false
        for(lane in 0..channels){
            val stride=if(lane==0)4 else 16
            var i=0
            var last=-1.0
            val first=DoubleArray(4)
            val previous=DoubleArray(4)
            val sample=DoubleArray(4)
            while(i<samples){
                check()
                val count=minOf(samples-i,bytes.size/stride)
                file.readFully(bytes,0,count*stride)
                words.position(0)
                repeat(count){
                    if(lane==0){
                        val seconds=words.float.toDouble()
                        val delay=i-seconds*fps
                        require(seconds.isFinite()&&seconds>=0&&seconds>last&&delay>=0&&delay<0.5)
                        last=seconds
                    }else{
                        var norm=0.0;var same=0.0;var opposite=0.0
                        for(d in 0..3){
                            val v=words.float.toDouble()
                            sample[d]=v
                            norm+=v*v
                            if(i==0)first[d]=v
                            same=maxOf(same,abs(v-first[d]))
                            opposite=maxOf(opposite,abs(v+first[d]))
                            if(i==frames)require(previous[d]==v)
                        }
                        require(abs(norm-1.0)<=1e-6)
                        moves=moves||minOf(same,opposite)>1e-6
                        sample.copyInto(previous)
                    }
                    i++
                }
            }
        }
        for(shape in shapes)moves=shape.observe(file,check)||moves
        require(file.filePointer==file.length()&&moves){"The sampled clip contains no changing joint or shape track."}
    }

    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,plan:String,shot:String,signal:CancellationSignal,
                report:(String)->Unit):Artifact=NexusPhoneBudget.exclusive(c,signal){
        val cut=bind(c,pin,plan,shot,signal)
        if(cut.receipt.exists())return@exclusive verified(cut,signal)
        val source=cut.source
        val original=cut.proof
        val samples=Math.addExact(cut.shot.frames,1)
        val targets=cut.rig.keys.map{it.joint}.distinct()
        val vertices=if(cut.rig.shapes.isNotEmpty())original.detail.getJSONObject("surface").getInt("vertices") else 0
        val tracks=E04ClipLayout(samples,targets.size,vertices,cut.rig.shapes.size)
        val tail=tracks.tail
        require(cut.binary in 1..cut.grant&&tail<cut.grant-cut.binary){"The signed export allowance does not cover this rig and shot."}
        val free=Runtime.getRuntime().let{it.maxMemory()-(it.totalMemory()-it.freeMemory())}
        val meta=minOf(free/48,cut.memory/48,Int.MAX_VALUE/8L)
        require(cut.sourceStart in 32L..meta&&meta>=PAGE){"Not enough free memory to reopen the GLB header."}
        val prior=ByteArray(cut.sourceStart.toInt())
        source.inputStream().buffered().use{java.io.DataInputStream(it).readFully(prior)}
        extent(prior,source.length(),cut.binary)
        val json=prior.copyOfRange(20,prior.size-8)
        val request=JSONObject().put("method","nativeAnimationSequence").put("expected",pin.revision)
            .put("plan",plan).put("sourceSha256",original.sha).put("cutEvidence",cut.binding.get("cutEvidence"))
            .put("skin",cut.rig.placement(original,source)).put("fps",cut.fps).put("duration",cut.shot.frames)
            .put("binaryBytes",cut.binary)
        val requestBytes=p.utf8(request.toString()).size
        require(requestBytes<=meta)
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun invoke(query:JSONObject):JSONObject{
                NexusPhoneBudget.ready(c,signal)
                val decoded=JSONObject(native.request(query.toString()))
                signal.throwIfCanceled()
                require(decoded.get("schema")=="asterion.e04-pivot-clip/1"&&decoded.get("mime")==MIME&&
                    decoded.get("revision")==pin.revision&&decoded.get("namespace")==pin.namespace&&
                    decoded.get("sourceSha256")==original.sha&&decoded.getLong("tailBytes")==tail&&
                    decoded.getInt("samples")==samples&&decoded.get("qualityAccepted")==false&&
                    decoded.has("morph")== (cut.rig.additionalMorphs.isEmpty()&&cut.rig.morph!=null)&&decoded.has("morphs")==cut.rig.additionalMorphs.isNotEmpty())
                return decoded
            }
            fun readback(row:JSONObject,n:Int)=wire.unpack(row.getString("data"),n).also{require(wire.sha(it)==row.getString("sha256"))}
            report("Checking the source rig, time base and channel layout…")
            val layout=invoke(p.copy(request).put("mode","pivot-header").put("json",JSONObject()
                .put("bytes",json.size).put("sha256",wire.sha(json)).put("data",wire.hex(json))))
            val total=layout.getLong("bytes")
            val binary=layout.getLong("binaryBytes")
            val head=layout.getInt("prefixBytes")
            val scope=layout.getString("scope")
            require(total in 1..cut.grant&&binary==tail+cut.binary&&head in 32..meta&&p.sha.matches(scope))
            require(p.canonical(JSONArray(targets))==p.canonical(layout.getJSONArray("targets")))
            val prefix=readback(layout,head)
            extent(prefix,total,binary)
            val origin=head+cut.binary
            val metadata=JSONObject().put("binding",cut.binding).put("scope",scope).put("targets",JSONArray(targets))
                .put("headerSha256",wire.sha(prefix)).put("bytes",total).put("mime",MIME)
                .put("binaryStart",head).put("clockStart",origin).put("interpolation","STEP")
                .put("samples",samples).put("clipSpace","right-handed glTF joint rotations; placement and camera excluded")
                .put("clock","binary32 seconds, step at or just before source frame; final pose held to clip duration")
                .put("qualityAccepted",false).put("trainingAuthorized",false)
            val multi=cut.rig.additionalMorphs.isNotEmpty()
            val speechRows=cut.binding.optJSONArray("additionalSpeechShapes")
            val shapes=cut.rig.shapes.mapIndexed{ordinal,shape->
                val isPrimary=cut.rig.morph==shape
                val speech=if(!multi)null else if(isPrimary)cut.binding.optJSONObject("speechShape") else speechRows?.let{a->
                    (0 until a.length()).map(a::getJSONObject).singleOrNull{it.getInt("vertex")==shape.vertex}
                }
                tracks.bind(layout,head.toLong(),origin,shape,cut.rig.smooth,ordinal)
                    .copy(sound=if(isPrimary)cut.binding.optJSONObject("shapeSound")else null,speech=speech)
            }
            if(shapes.isNotEmpty()){
                if(multi)metadata.put("morphs",JSONArray(shapes.map{it.json()}))else metadata.put("morph",shapes.single().json())
                metadata.put("clipSpace","right-handed glTF rest morph before skinning; placement and camera excluded")
            }
            val marker=p.digest(metadata)
            val checkpoint=AtomicFile(cut.checkpoint)
            val hasCheckpoint=cut.checkpoint.exists()||File(cut.checkpoint.path+".bak").exists()
            if(hasCheckpoint)checkpoint.openRead().close()
            val cursor=if(hasCheckpoint)read(cut.checkpoint,PENDING)else null
            var lane=cursor?.getInt("lane")?:0
            var position=cursor?.getInt("next")?:0
            val retained=if(cursor==null)0L else Math.addExact(origin,tracks.offset(lane,position))
            val path=cut.file
            require(path.canonicalFile==path&&(!path.exists()||path.isFile)&&path.length() in retained..total)
            require(NexusPhoneBudget.spendable(cut.directory)>=total-path.length()+PAGE){"Private storage reserve reached"}
            val outputHash=if(cursor==null)MessageDigest.getInstance("SHA-256")else{
                require(cursor.get("binding")==marker&&cursor.getLong("extent")==retained)
                val held=hash(path,retained,signal)
                require(snapshot(held,path,retained,signal)==cursor.get("hash")){"The private rig checkpoint changed."}
                held
            }
            RandomAccessFile(path,"rw").use{out->
                out.seek(retained)
                // Only uncommitted bytes under the exact private derivative
                // key can be rewritten. Never truncate source or publication.
                var savedAt=SystemClock.elapsedRealtime()
                fun checkpointNow(){
                    signal.throwIfCanceled()
                    out.fd.sync()
                    val end=out.filePointer
                    val raw=sign(PENDING,JSONObject().put("binding",marker).put("lane",lane).put("next",position)
                        .put("extent",end).put("hash",snapshot(outputHash,path,end,signal)))
                    val pending=checkpoint.startWrite()
                    try{pending.write(raw);pending.fd.sync();checkpoint.finishWrite(pending)}
                    catch(e:Throwable){checkpoint.failWrite(pending);throw e}
                    savedAt=SystemClock.elapsedRealtime()
                }
                fun emit(block:ByteArray,n:Int=block.size){
                    signal.throwIfCanceled()
                    require(n in 1..block.size&&out.filePointer<=total-n)
                    require(NexusPhoneBudget.spendable(cut.directory)>maxOf(0L,out.filePointer+n-out.length())+PAGE)
                    out.write(block,0,n)
                    outputHash.update(block,0,n)
                }
                if(cursor==null){
                    report("Preserving the original mesh, weights, inverse binds and texture…")
                    emit(prefix)
                    val sourceHash=MessageDigest.getInstance("SHA-256")
                    sourceHash.update(prior)
                    source.inputStream().use{stream->
                        stream.channel.position(cut.sourceStart)
                        val block=ByteArray(PAGE)
                        var left=cut.binary
                        while(left>0){
                            if(left%1048576L<PAGE)NexusPhoneBudget.ready(c,signal)
                            val n=stream.read(block,0,minOf(left,PAGE.toLong()).toInt())
                            require(n>0)
                            sourceHash.update(block,0,n)
                            emit(block,n)
                            left-=n
                        }
                        require(stream.read()==-1)
                    }
                    require(out.filePointer==origin&&p.hex(sourceHash.digest())==original.sha)
                    checkpointNow()
                }
                request.put("mode","pivot-page").put("scope",scope)
                var previous=-1
                var maximum=if(shapes.isEmpty())PAGE/16 else minOf(PAGE/maxOf(16,tracks.stride(targets.size+1)).toLong(),(meta-requestBytes-1024L)/48L).toInt()
                require(maximum>0){"Not enough room for one shape page."}
                while(lane<=tracks.last){
                    signal.throwIfCanceled()
                    require(out.filePointer==origin+tracks.offset(lane,position))
                    val rows=tracks.rows(lane)
                    val n=minOf(maximum,rows-position)
                    val kind=tracks.track(lane)
                    if(lane!=previous){
                        report(when{
                            lane==0->"Writing the shot clock…"
                            kind!=null->"Writing blend shape · "+kind
                            else->"Joint "+lane+" of "+targets.size+" · pivot-"+targets[lane-1]
                        })
                        previous=lane
                    }
                    val page=try{
                        request.remove("shapeWindow")
                        if(kind=="weight"&&cut.stem!=null){
                            // Terminal hold may be alone in its page. Ask
                            // only for the last real frame in that case.
                            val start=minOf(position,cut.shot.frames-1)
                            val until=minOf(position+n,cut.shot.frames)
                            request.put("shapeWindow",cut.stem.window(start,until-start))
                        }
                        tracks.supply(request,out,head.toLong(),lane,position,n)
                        invoke(request.put("lane",lane).put("start",position).put("count",n))
                    }catch(e:Exception){
                        signal.throwIfCanceled()
                        val reason=e.message.orEmpty()
                        if(n==1||(!reason.contains("E_RESOURCE")&&!reason.contains("E_LIMIT")))throw e
                        maximum=n/2;continue
                    }
                    require(page.get("scope")==scope&&page.getInt("lane")==lane&&page.getInt("start")==position&&
                        page.getInt("count")==n&&page.opt("track")==kind)
                    if(shapes.isNotEmpty()){
                        if(multi){
                            require(p.canonical(page.getJSONArray("morphs"))==p.canonical(layout.getJSONArray("morphs")))
                            tracks.target(lane)?.let{require(page.getInt("shape")==it)}
                        }else require(p.same(page.getJSONObject("morph"),layout.getJSONObject("morph")))
                    }
                    if(lane in 1..targets.size)require(page.getInt("pivot")==targets[lane-1])
                    else require(!page.has("pivot"))
                    emit(readback(page,n*tracks.stride(lane)))
                    position+=n
                    if(position==rows){lane++;position=0}
                    if(lane>tracks.last||SystemClock.elapsedRealtime()-savedAt>=2500)checkpointNow()
                }
                require(out.filePointer==total&&out.length()==total)
                out.fd.sync()
                report("Checking every time sample, joint rotation and shape target…")
                observeMultiLanes(out,origin,cut.shot.frames,cut.fps,targets.size,shapes){NexusPhoneBudget.ready(c,signal)}
            }
            val sha=p.hex(outputHash.digest())
            require(sha==p.hex(hash(path,total,signal).digest()))
            metadata.put("sha256",sha)
            signal.throwIfCanceled()
            store.write(cut.receipt,sign(DOMAIN,metadata))
            verified(cut,signal).also{checkpoint.delete()}
        }
    }
    private fun snapshot(md:MessageDigest,path:File,length:Long,signal:CancellationSignal):String{
        val copy=try{md.clone() as MessageDigest}catch(_:CloneNotSupportedException){hash(path,length,signal)}
        return p.hex(copy.digest())
    }
}
