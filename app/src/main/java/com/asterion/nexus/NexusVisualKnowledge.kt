package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import kotlinx.serialization.json.*
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Acquire one bounded projection at a time. Always hash the same private
 * snapshot that is decoded, including for non-seekable document providers. */
internal object NexusVisualKnowledge {
    private val files=NexusKnowledgeFiles
    private val p=NexusCorpusProtocol
    private data class StudyOwner(val binding:NexusPrivateReviewSource.Binding,val admission:NexusNativeTaskOptions.Admission)
    internal fun studyAdmission(c:Context,pin:NexusPrivateReviewSource.Binding):NexusNativeTaskOptions.Admission=
        if(pin.kind=="knowledge")files.studyEvolutionAdmission(c,pin)else NexusIntegratedExecutables.retained(c,pin).admission
    private fun measurementPredecessor(pin:NexusPrivateReviewSource.Binding)=JSONObject()
        .put("profile",pin.profile).put("namespace",pin.namespace).put("revision",pin.revision)
    private fun applyMeasuredReport(c:Context,prior:JSONObject,raw:String,signal:CancellationSignal,intakeBatch:String?,beforeCommit:()->Unit={}):JSONObject{
        val pin=files.binding(prior)
        val packet=JSONObject(raw)
        require(packet.getString("schema")=="asterion.knowledge-measured-batch/1"&&
            packet.getString("knowledgeNamespace")==pin.namespace&&packet.getString("knowledgeRevision")==pin.revision&&
            packet.getString("sourceMeasurement")=="actual-native-specialist-report"&&!packet.getBoolean("qualityAccepted"))
        val evidence=packet.getJSONArray("evidence")
        for(i in 0 until evidence.length())require(p.sha.matches(evidence.getString(i)))
        if(packet.getJSONArray("measurements").length()==0)
            return p.copy(prior).put("selected",true).put("measurementNoChange",true)
        val request=JSONObject().put("operation","learn").put("law","measured-domain")
            .put("observations",packet).put("evidence",evidence)
        intakeBatch?.let{request.put("intakeBatch",it)}
        val result=NexusKnowledgeEvolution.apply(c,prior,request,signal,beforeCommit)
        if(result.optString("state")=="no-change")return p.copy(prior).put("selected",true).put("measurementNoChange",true)
        require(result.optString("state")=="evolved")
        return result.getJSONObject("row").put("selected",true)
    }
    private fun <T> readStudy(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                              artist:NexusArtistOriginals?=null,block:(NativePackage)->T):T=
        readGranted(c,pin,signal,artist,independentStudy=pin.kind=="knowledge",block=block)
    private val roles=mapOf("K01" to "CharacterRegions","K05" to "ArtistContrast","K06" to "Motion","K03" to "Layout","K04" to "Tone","K02" to "Affine")
    internal fun writingRelations(value:JSONObject?):Boolean=value!=null&&
        ((value.optJSONArray("rules")?.length()?:0)>0||
            (value.optJSONObject("semanticMemory")?.optJSONObject("signatures")?.length()?:0)>0)
    fun accepts(row:JSONObject,consumer:String):Boolean{
        return if(consumer=="E09"&&row.optString("profile")=="K01")row.has("title")
        else if(consumer=="E08")row.optString("profile")=="K07"||row.optString("profile")=="K01"&&row.optBoolean("visual")&&!row.optBoolean("provisionalUnresolvedCharacter")
        else if(consumer=="E06")when(row.optString("profile")){
            "K01"->row.optBoolean("vocalEvidence")
            "K05"->NexusArtistKnowledgeStatus.hasEnvelope(row)
            else->false
        }
        else if(consumer=="E05"&&NexusArtistReferenceDynamics.accepts(row))true
        else if(consumer=="E07"&&NexusWritingMethodologyCooperation.accepts(row))true
        else if(consumer=="E04"&&NexusArtworkKnowledge.typedConstruction(row))true
        else if(consumer=="E04"&&NexusMotionPhaseCooperation.accepts(row))true
        else if(consumer=="E04"&&(NexusResponsiveMotion.accepts(row)||NexusSignedRigMotion.accepts(row)))true
        else row.optBoolean("visual")&&when(consumer){
            "E01","E02"->row.optString("profile") in setOf("K01","K02","K03","K04")
            "E03"->row.optString("profile") in setOf("K02","K03","K04")
            "E04"->row.optString("profile") in setOf("K01","K02","K03","K04","K06")
            "E07"->row.optBoolean("writingRelations")||writingRelations(row.optJSONObject("comparison")?.optJSONObject("relations"))
            "E05"->row.optString("profile")=="K05"
            "E09"->row.optString("profile") in roles
            else->false
        }
    }
    fun list(c:Context,consumer:String="E09",signal:CancellationSignal=CancellationSignal(),responsiveRig:Boolean=false,typedConstruction:Boolean=false,unavailable:()->Unit={}):List<JSONObject>{
        val entries=files.entries(c,signal,unavailable)
        val available=entries.map{row->
            if(consumer=="E04"&&row.optString("profile")=="K06"&&!NexusMotionAvailability.current(row))try{
                val observed=NexusMotionAvailability.inspect(c,row,signal)
                files.recordMotionInspection(c,files.binding(row),row.getString("manifestChunk"),observed)
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();unavailable();p.copy(row).put("responsiveMotion",false).put("temporalMotion",false).put("signedRigMotion",false)}
            else if(consumer!="E07"||row.optString("profile")!="K02"||row.optBoolean("writtenPolicyInspected")||
                NexusWritingMethodologyCooperation.accepts(row))row
            else try{
                signal.throwIfCanceled()
                val inspected=NexusWritingMethodologyCooperation.inspect(c,row,signal)
                files.recordWrittenMethodologyInspection(c,files.binding(row),inspected)
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();unavailable();row}
        }.filter{row->row.optString("profile")!="K07"&&accepts(row,consumer)&&
            (!row.optBoolean("provisionalUnresolvedCharacter")||!NexusUnknownCharacterKnowledge.contradicted(c,row,signal))&&
            (!(NexusResponsiveMotion.accepts(row)||NexusSignedRigMotion.accepts(row))||consumer!="E04"||responsiveRig)&&
            (consumer!="E04"||typedConstruction||row.optBoolean("visual")||!NexusArtworkKnowledge.typedConstruction(row))}
        return if(consumer=="E08")available+NexusK07Transfer.catalogs(c,signal) else available
    }
    fun label(row:JSONObject)=row.getString("profile")+" · "+row.optString("title",row.getString("namespace")).take(80)+" · "+row.getString("revision").take(10)

    fun projection(c:Context,uri:Uri,signal:CancellationSignal,detail:Boolean=false,review:Boolean=false,sealedPlan:JSONObject?=null,raster:java.io.OutputStream?=null,isolated:Boolean=false):JSONObject=
        studyOriginal(c,uri,signal,isolated){file,digest->sample(file,digest,signal,detail,review,sealedPlan,raster,c)}

    internal data class MotionRegionFrame(val sha:String,val rgba:String,val preview:Bitmap?)

    /** Both the view and the unchanged tracking projection must come from
     * the same staged bytes; a second provider read could show another file. */
    internal fun motionRegionFrame(c:Context,uri:Uri,viewport:Int,signal:CancellationSignal):MotionRegionFrame{
        var preview:Bitmap?=null
        try{
            return studyOriginal(c,uri,signal,false){file,digest->
                val tracking=sample(file,digest,signal,false,false,null,null,c).getString("rgba")
                val heap=Runtime.getRuntime()
                val allowance=(heap.maxMemory()-(heap.totalMemory()-heap.freeMemory())).coerceAtLeast(0L)/16L
                val detail=NexusMotionViewport.detail(file,viewport,allowance,signal::throwIfCanceled)
                preview=detail
                MotionRegionFrame(digest,tracking,detail)
            }
        }catch(failure:Throwable){preview?.recycle();throw failure}
    }

    internal fun <T> studyOriginal(c:Context,uri:Uri,signal:CancellationSignal,isolated:Boolean,
                                  use:(File,String)->T):T{
        if(uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
            val home=(if(isolated)NexusRasterSurvey.isolated(c)else c.cacheDir).canonicalFile
            return NexusPortableStage.open(home,signal::throwIfCanceled).use{held->
                val original=File(held.directory,"visual-original")
                val sha=NexusCloudOriginals.stage(c,uri,original){signal.isCanceled}
                signal.throwIfCanceled()
                use(original,sha)
            }
        }
        val tmp=File.createTempFile("study-",null,if(isolated)NexusRasterSurvey.isolated(c)else c.cacheDir)
        try{
            val digest=MessageDigest.getInstance("SHA-256")
            tmp.outputStream().use{output->
                checkNotNull(c.contentResolver.openInputStream(uri)).use{input->
                    val block=ByteArray(65536)
                    var size=0L
                    while(true){
                        signal.throwIfCanceled()
                        val n=input.read(block)
                        if(n<0)break
                        size+=n
                        if(size==n.toLong()||size/(4L shl 20)!=(size-n)/(4L shl 20)){
                            require(NexusPhoneBudget.spendable(tmp.parentFile?:c.cacheDir)>=(4L shl 20)){"Preserve the private storage reserve"}
                        }
                        digest.update(block,0,n)
                        output.write(block,0,n)
                    }
                }
            }
            signal.throwIfCanceled()
            return use(tmp,p.hex(digest.digest()))
        }finally{tmp.delete()}
    }

    /** Internal projection of the exact app-private stage, only for the
     * historical opacity/duplicate checks. E08 must still import the original
     * and bind its complete digest and extent before use. */
    internal fun stagedIdentificationProjection(c:Context,file:File,record:JSONObject,
                                                 signal:CancellationSignal):JSONObject{
        val digest=record.getString("sha256")
        require(file.canonicalFile==file&&file.isFile&&file.name.startsWith("observed-")&&
            file.name.endsWith(".pending")&&file.length()==record.getLong("size")&&p.sha.matches(digest))
        signal.throwIfCanceled()
        return sample(file,digest,signal,false,false,null,null,c).also{signal.throwIfCanceled()}
    }

    /** Development only. This is an already retained, content-addressed
     * non-review snapshot, never a mutable provider or sealed reference. */
    fun retainedProjection(c:Context,digest:String,signal:CancellationSignal):JSONObject{
        val file=NexusRasterSurvey.original(c,digest,signal)
        return sample(file,digest,signal,false,false,null,null,c)
    }
    internal fun sample(tmp:File,digest:String,signal:CancellationSignal,detail:Boolean,review:Boolean,
                       sealedPlan:JSONObject?,raster:java.io.OutputStream?,c:Context,fullResolution:Boolean=false,directionalStyle:Boolean=false):JSONObject{
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(tmp.path,options)
        require(options.outWidth>0&&options.outHeight>0){"Unsupported image dimensions"}
        if(sealedPlan!=null){
            require(review&&raster!=null&&options.outWidth==sealedPlan.getInt("width")&&options.outHeight==sealedPlan.getInt("height")){
                "The held original must match the requested frame exactly"
            }
            val bytes=NexusCanvasCapacity.pixels(options.outWidth,options.outHeight)*4L
            require(NexusPhoneBudget.spendable(c.noBackupFilesDir)>=bytes){"Insufficient room for the sealed raster and storage reserve"}
        }else require(raster==null)
        options.inJustDecodeBounds=false
        options.inSampleSize=1
        while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>512)options.inSampleSize*=2
        options.inPreferredConfig=Bitmap.Config.ARGB_8888
        options.inScaled=false
        val bitmap=requireNotNull(BitmapFactory.decodeFile(tmp.path,options)){"Image decoding failed"}
        fun project(side:Int):String{
            val pixels=IntArray(side*side)
            val reduced=Bitmap.createScaledBitmap(bitmap,side,side,true)
            try{reduced.getPixels(pixels,0,side,0,0,side,side)}
            finally{if(reduced!==bitmap)reduced.recycle()}
            val digits="0123456789abcdef"
            return buildString(pixels.size*8){
                for(argb in pixels){
                    val v=Integer.rotateLeft(argb,8)
                    for(shift in 28 downTo 0 step 4)append(digits[(v ushr shift) and 15])
                }
            }
        }
        val observed=try{
            JSONObject().put("sha256",digest).put("rgba",project(32))
                .apply{if(detail)put("detailRgba",project(64));if(review)put("detail",NexusReferenceDetail.measure(tmp,signal,raster))}
            .put("width",options.outWidth).put("height",options.outHeight)
        }finally{bitmap.recycle()}
        if(fullResolution){
            val survey=try{NexusOriginalPixelSurvey.measure(tmp,signal,directionalStyle)}
                catch(stop:android.os.OperationCanceledException){throw stop}
                catch(_:NexusResidentBudget.MemoryPressure){JSONObject().put("completeNativeResolution",false).put("technicalState","live-memory")}
                catch(_:OutOfMemoryError){JSONObject().put("completeNativeResolution",false).put("technicalState","live-memory")}
                catch(_:Exception){signal.throwIfCanceled();JSONObject().put("completeNativeResolution",false).put("technicalState","decoder-or-addressable-extent")}
            observed.put("originalResolutionSurvey",survey)
        }
        return observed
    }

    fun <T> read(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,block:(NativePackage)->T):T=
        readGranted(c,pin,signal,null,block=block)

    fun <T> readAnimation(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                          motion:List<JSONObject>,block:(NativePackage)->T):T=
        readGranted(c,pin,signal,null,motionDependencies=motion,block=block)

    fun <T> readArtwork(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                       privateReview:NexusArtworkPrivateReview.Opening?,block:(NativePackage)->T):T{
        if(privateReview==null)return read(c,pin,signal,block)
        require(pin.profile in setOf("E01","E02")&&privateReview.pin==pin)
        return NexusArtworkPrivateReview.read(c,privateReview,signal,block)
    }

    fun <T> comparison(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                       suite:JSONObject,block:(NativePackage)->T):T=
        readGranted(c,pin,signal,null,suite,block=block)

    private fun <T> readGranted(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                                artist:NexusArtistOriginals?,comparison:JSONObject?=null,independentStudy:Boolean=false,motionDependencies:List<JSONObject> = emptyList(),block:(NativePackage)->T):T{
        signal.throwIfCanceled()
        NexusNativeHost.initialize(c)
        val knowledge=pin.kind=="knowledge"
        require(knowledge||pin.kind=="integrated")
        val admission=if(knowledge){if(independentStudy)files.studyEvolutionAdmission(c,pin)else files.admission(c,pin)}
            else NexusIntegratedExecutables.retained(c,pin).admission
        val target=if(knowledge)files.file(c,pin,signal)else NexusIntegratedExecutables.file(c,pin,signal)
        val motionPins=motionDependencies.map{files.binding(it)}
        require(motionPins.distinct().size==motionPins.size&&motionPins.all{it.kind=="knowledge"&&it.profile=="K06"}&&
            (motionPins.isEmpty()||pin.profile=="E04"&&!knowledge&&!independentStudy&&artist==null&&comparison==null))
        val options=(if(motionPins.isEmpty())p.copy(admission.trust) else NexusMethodologyCooperators.trust(c,admission,
            motionPins.map{NexusPrivateReviewSource.uri(c,it)},signal=signal)).put("compute",true).put("edit",false)
            .put("revision",pin.revision).put("preservedBaselineSha256",pin.sha)
        // A production E01 edition can have much larger signed operands
        // than one resident phone step. Use the existing owner-bounded,
        // host-private inference scratch; never alter its memory/rights grant.
        if(!knowledge&&pin.profile in setOf("E01","E02","E03","E04"))NexusNativeHost.configureTrustedCompute(c,options,admission)
        else NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        if(!knowledge&&pin.profile=="E09"){
            // Disposable process-attested learned context fragments contain
            // no raw instruction or media. Native code owns verification;
            // an interrupted/restarted worker never accepts host vectors.
            val projection=File(c.cacheDir.canonicalFile,"asterion-disposable-projections")
            if((projection.isDirectory||projection.mkdirs())&&projection.canonicalFile==projection){
                val quota=runCatching{
                    val manager=checkNotNull(c.getSystemService(android.os.storage.StorageManager::class.java))
                    manager.getCacheQuotaBytes(manager.getUuidForPath(projection))
                }.getOrElse{NexusPhoneBudget.spendable(projection)}
                val available=minOf(quota,NexusPhoneBudget.spendable(projection)).coerceAtLeast(0L)
                if(available>0)options.put("projectionCache",JSONObject().put("directory",projection.path).put("maximumBytes",available))
            }
        }
        if(artist!=null)options.put("artistOriginals",artist.opening(pin))
        if(comparison!=null){
            require(artist==null&&!knowledge)
            NexusDevelopmentAudio.opening(pin,comparison,admission.resources)?.let{options.put("developmentAudio",it)}
        }
        if(motionPins.isNotEmpty()){
            options.put("preservedE04MotionDependencies",true).put("dependencies",JSONArray(motionPins.map{
                val file=files.file(c,it,signal);require(file.canonicalFile==file&&file.isFile&&file.length()==it.bytes)
                JSONObject().put("path",file.path).put("revision",it.revision).put("preservedSha256",it.sha)
            }))
        }
        NexusResidentBudget.requireOpening(c,options)
        return NativePackage.openEmbedded(target,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{signal.throwIfCanceled();block(native)}finally{signal.setOnCancelListener(null)}
        }
    }

    private fun invoke(native:NativePackage,name:String,inputs:JSONObject)=
        JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",name)
            .put("inputs",inputs).toString())).getJSONObject("result")
    private fun rule(native:NativePackage,profile:String,wire:((String)->Unit)?=null,strength:Double=1.0):JSONObject{
        val operation=when(profile){"K01"->"character.appearance";"K06"->"motion.condition";"K05"->"artist.condition";else->"visual.condition"}
        val raw=native.request(JSONObject().put("method","nativeInvoke").put("operation",operation)
            .put("inputs",JSONObject().put("strength",strength)).toString())
        val r=JSONObject(raw).getJSONObject("result").getJSONObject("condition")
        if(wire!=null&&r.optJSONObject("relations")?.optJSONObject("semanticMemory")!=null){
            // JSONObject may print a floating 1.0 as 1, which changes a
            // digest. Carry the runtime's number literals through the UI.
            val condition=Json.parseToJsonElement(raw).jsonObject.getValue("result").jsonObject.getValue("condition").jsonObject
            wire(condition.getValue("relations").jsonObject.getValue("semanticMemory").jsonObject.toString())
        }
        require(r.getDouble("strength")==strength&&r.getJSONObject("model").getString("kind")==roles.getValue(profile))
        return r
    }
    fun tensor(rgba:String,side:Int):JSONObject{
        val n=side*side
        require(rgba.length==8*n)
        val data=JSONArray()
        for(c in 0..3)for(i in 0 until n){
            val j=8*i+2*c
            val v=16*rgba[j].digitToInt(16)+rgba[j+1].digitToInt(16)
            data.put(v/127.5-1.0)
        }
        return JSONObject().put("shape",JSONArray().put(1).put(4).put(side).put(side)).put("values",data)
    }

    private fun render(tensor:JSONObject,side:Int):Bitmap{
        val n=side*side
        val samples=tensor.getJSONArray("values")
        require(tensor.getJSONArray("shape").toString()=="[1,4,$side,$side]"&&samples.length()==4*n)
        fun byte(index:Int):Int{
            val v=samples.getDouble(index)
            require(v.isFinite()&&v in -1.0..1.0)
            return Math.round((v+1.0)*127.5).toInt()
        }
        val pixels=IntArray(n){i->android.graphics.Color.argb(byte(i+3*n),byte(i),byte(i+n),byte(i+2*n))}
        return Bitmap.createBitmap(pixels,side,side,Bitmap.Config.ARGB_8888)
    }

    // One external observation, read once and never appended to either
    // study. Execute the retained apply exports with their own exact pins.
    data class Preview(val label:String,val bitmap:Bitmap)
    fun preview(c:Context,row:JSONObject,uri:Uri,signal:CancellationSignal):List<Preview>{
        val pin=files.binding(row)
        require(pin.profile in setOf("K02","K03","K04"))
        val source=projection(c,uri,signal,true)
        val media=tensor(source.getString("detailRgba"),64)
        val frames=mutableListOf(Preview("Original",render(media,64)))
        fun applyRevision(r:JSONObject,label:String){
            val selected=files.binding(r)
            require(selected.namespace==pin.namespace&&selected.profile==pin.profile)
            val rules=resolve(c,listOf(r),signal)
            var seen=false
            for(i in 0 until rules.length()){
                val rule=rules.getJSONObject(i)
                val exact=files.resolve(c,rule.getString("namespace"),rule.getString("sha256"))
                val originals=study(c,exact,signal).record.getJSONArray("originals")
                for(j in 0 until originals.length()){
                    val v=originals.getJSONObject(j)
                    if(v.getString("sha256")==source.getString("sha256")||v.getString("rgba")==source.getString("rgba"))seen=true
                }
            }
            val response=read(c,selected,signal){native->
                invoke(native,"visual.apply",JSONObject().put("media",media).put("strength",1)).getJSONObject("media")
            }
            frames.add(Preview(label+if(seen)" · study example" else "",render(response,64)))
        }
        val previous=row.optString("previousSha")
        if(previous.isNotBlank()){
            val prior=files.resolve(c,pin.namespace,previous)
            require(prior.getString("revision")==row.getString("previousRevision"))
            if(prior.optBoolean("visual"))applyRevision(prior,"Previous")
        }
        applyRevision(row,"Revision "+pin.revision.take(8))
        return frames
    }

    fun checkOperation(native:NativePackage,profile:String){
        val operation=rule(native,profile)
        if(profile=="K01"){
            val record=invoke(native,"character.observations",JSONObject()).getJSONObject("observations")
            require(record.getString("schema")=="asterion.character-regions/1"&&record.getJSONArray("originals").length()>=3)
            val view=record.getJSONArray("originals").getJSONObject(0)
            val comparison=invoke(native,"character.compare",JSONObject().put("strength",1)
                .put("media",tensor(view.getString("rgba"),32))).getJSONObject("media")
            val candidates=comparison.getJSONArray("comparisons")
            require(!comparison.getBoolean("canonicalWrite")&&comparison.getBoolean("requiresIndependentIdentification")&&candidates.length()==1)
            val measured=candidates.getJSONObject(0)
            require(measured.getString("candidate")==operation.getJSONObject("model").getString("identity")&&
                measured.isNull("identity")&&measured.getJSONArray("missing").length()==0&&
                measured.getJSONArray("regions").length()==record.getJSONObject("evaluation").getJSONObject("appearance").getInt("supported"))
            return
        }
        if(profile=="K05"){
            val input=JSONArray()
            repeat(640){i->input.put((if(i<320)0.1 else 0.3)*kotlin.math.sin(i*0.2))}
            val tensor=JSONObject().put("shape",JSONArray().put(1).put(1).put(input.length())).put("values",input)
            val result=invoke(native,"artist.apply",JSONObject().put("strength",1).put("sampleRate",16000).put("media",tensor)).getJSONObject("media")
            val samples=result.getJSONArray("values")
            require(result.getJSONArray("shape").toString()==tensor.getJSONArray("shape").toString()&&
                samples.length()==input.length()&&(0 until samples.length()).all{samples.getDouble(it).isFinite()})
            return
        }
        if(profile=="K06"){
            val tensor=JSONObject("""{"shape":[1,4,3,1,1],"values":[-1,0,1,-1,0,1,-1,0,1,1,1,1]}""")
            val result=invoke(native,"motion.apply",JSONObject().put("strength",1).put("media",tensor)).getJSONObject("media")
            val samples=result.getJSONArray("values")
            require(result.getJSONArray("shape").toString()=="[1,4,3,1,1]"&&samples.length()==12)
            for(i in 0..11){
                require(samples.getDouble(i) in -1.0..1.0)
                if(i%3!=1)require(samples.getDouble(i)==tensor.getJSONArray("values").getDouble(i))
            }
            return
        }
        val tensor=JSONObject("""{"shape":[1,4,2,2],"values":[-1,1,0,0,0,1,-1,0,1,0,0,-1,1,-1,1,1]}""")
        val out=invoke(native,"visual.apply",JSONObject().put("strength",1).put("media",tensor)).getJSONObject("media")
        val samples=out.getJSONArray("values")
        require(out.getJSONArray("shape").toString()=="[1,4,2,2]"&&samples.length()==16)
        for(i in 0..15){
            require(samples.getDouble(i) in -1.0..1.0)
            if(i>=12||i%4==1)require(samples.getDouble(i)==tensor.getJSONArray("values").getDouble(i))
        }
    }
    fun checkPins(deps:JSONArray,parents:JSONArray){
        require(deps.length()==parents.length()&&deps.length()<=2)
        for(i in 0 until parents.length()){
            val parent=parents.getJSONObject(i)
            val dep=(0 until deps.length()).map{deps.getJSONObject(it)}.single{it.getString("namespace")==parent.getString("namespace")}
            val policy=dep.getJSONObject("policy")
            require(dep.getInt("class")==3&&policy.getBoolean("embeddedVisualRule")&&
                policy.getString("sha256")==parent.getString("sha256")&&policy.getString("profile")==parent.getString("profile")&&
                dep.getString("revision")==parent.getString("revision")&&dep.getString("manifestChunk")==parent.getString("manifestChunk"))
        }
    }

    private data class Study(val record:JSONObject,val rule:JSONObject)
    private fun study(c:Context,row:JSONObject,signal:CancellationSignal,wires:MutableMap<String,String>?=null,pagedMotion:Boolean=false):Study{
        val pin=files.binding(row)
        require(row.getBoolean("visual")&&pin.profile in roles)
        if(row.optBoolean("provisionalUnresolvedCharacter"))
            require(!NexusUnknownCharacterKnowledge.contradicted(c,row,signal)){"Observed subject reference sources are now contradictory"}
        return read(c,pin,signal){native->
            fun query(op:String)=JSONObject().put("method","nativeQuery").put("namespace",pin.namespace)
                .put("revision",pin.revision).put("operation",op)
            val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(metadata.getBoolean("complete")&&metadata.getString("profile")==pin.profile)
            val root=metadata.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val objects=JSONObject(native.request(query("get").put("kind","objects").put("id",root).put("limit",1).toString())).getJSONArray("records")
            require(objects.length()==1)
            val payload=objects.getJSONObject(0).getJSONObject("payload")
            val data=if(pin.profile=="K01")invoke(native,"character.observations",JSONObject()).getJSONObject("observations")
                else payload.getJSONObject("data").getJSONObject("visualStudy")
            require(data.getString("schema") in when(pin.profile){
                "K01"->setOf("asterion.character-regions/1")
                "K05"->setOf("asterion.artist-contrast/1")
                "K06"->setOf("asterion.visual-transfer/1","asterion.motion-phase/1",NexusOriginalMotionRasters.TRANSPORT)
                else->setOf("asterion.visual-transfer/1")
            })
            checkPins(metadata.getJSONArray("dependencies"),data.getJSONArray("parents"))
            val learnedStrength=if(pin.profile=="K02")NexusMethodologyOutcomeTrials.selectedStrength(
                payload.getJSONObject("data").optJSONObject("methodology"),pin.namespace,metadata.getJSONObject("exports").optJSONObject("visual.apply")?.optString("closureHash").orEmpty(),metadata.getJSONObject("exports").optJSONObject("visual.condition")?.optString("closureHash").orEmpty()) else null
            val paged=if(pagedMotion&&pin.profile=="K06"&&data.getJSONArray("parents").length()==0)
                data.optJSONObject("motionNativeLaw")?.takeIf{it.optString("schema")=="asterion.motion-native-law/1"} else null
            val rule=(if(paged==null)rule(native,pin.profile,wires?.let{map->{raw:String->map[pin.sha]=raw}},learnedStrength?:1.0)
                else JSONObject().put("strength",1.0).put("motionNativeLaw",paged).put("model",
                    JSONObject().put("kind","Motion").put("fps",paged.getInt("fps")).put("intervals",paged.getLong("intervals"))
                        .put("cycle",paged.getBoolean("cycle")).apply{if(paged.getBoolean("adaptive"))put("adaptiveRasterAnchors",true)}))
                .put("profile",pin.profile).put("namespace",pin.namespace)
                .put("revision",pin.revision).put("sha256",pin.sha).put("manifestChunk",metadata.getString("manifestChunk"))
            if(pin.profile=="K06"){
                if(paged!=null){
                    // Native issuance reconciled these exact report windows
                    // with the source roster before signing the compact view.
                    data.optJSONObject("motionAcquiredContext")?.let{rule.put("motionAcquiredContext",it)}
                }else{
                    data.optJSONObject("evaluation")?.let{summary->data.put("evaluation",NexusOriginalMotionRasters.reopenReport(native,summary,signal))}
                    val motion=data.optJSONObject("evaluation")?.optJSONObject("motion")
                    NexusMotionAcquiredEvidence.context(motion,data.optString("revision"))?.let{rule.put("motionAcquiredContext",it)}
                }
            }
            if(pin.profile=="K01"){
                val identity=payload.getJSONObject("data").getJSONObject("character").getJSONObject("identity").getString("canonicalForm")
                require(rule.getJSONObject("model").getString("identity")==identity&&identity==(NexusCharacterReceipt.identity(row)?:row.getString("title")))
                rule.put("profileObject",root).put("identityObject",payload.getJSONObject("content").getJSONArray("character.identity").getString(0))
            }
            Study(data,rule)
        }
    }

    /** Comparison lives in the signed study, not a large duplicate in
     * each history row. Historical rows retain their original projection. */
    fun evaluation(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        val exact=files.metadata(c,files.binding(row))
        val pin=files.binding(exact)
        if(pin.profile=="K06")return read(c,pin,signal){native->
            fun query(op:String)=JSONObject().put("method","nativeQuery").put("namespace",pin.namespace).put("revision",pin.revision).put("operation",op)
            val meta=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",exact.getString("manifestChunk")).toString()))
            require(meta.getBoolean("complete")&&meta.getString("namespace")==pin.namespace&&meta.getString("revision")==pin.revision&&meta.getString("manifestChunk")==exact.getString("manifestChunk"))
            val id=meta.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val reply=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("pointer","/payload/data/visualStudy/evaluation").put("limit",1).toString()))
            val rows=reply.getJSONArray("records");require(reply.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==id&&rows.getJSONObject(0).getBoolean("present"))
            NexusOriginalMotionRasters.reopenReport(native,rows.getJSONObject(0).getJSONObject("value"),signal)
        }
        return study(c,exact,signal).record.getJSONObject("evaluation")
    }

    // Walk exact revisions, never the latest head. Reopen sequentially to
    // avoid retaining nested readers or sharing cancellation listeners.
    fun resolve(c:Context,selected:List<JSONObject>,signal:CancellationSignal,wires:MutableMap<String,String>?=null,
                motionStack:Boolean=false,writingStack:Boolean=false,characterStack:Boolean=false,pagedMotion:Boolean=false):JSONArray{
        val motions=sortedMapOf<String,JSONObject>()
        val characters=linkedMapOf<String,JSONObject>()
        val path=mutableSetOf<String>()
        val seen=mutableMapOf<String,JSONObject>()
        val byRole=mutableMapOf<String,JSONObject>()
        data class Pending(val pin:NexusPrivateReviewSource.Binding,val rule:JSONObject,val parents:JSONArray,var next:Int=0)
        val stack=java.util.ArrayDeque<Pending>()
        fun begin(row:JSONObject){
            signal.throwIfCanceled()
            val pin=files.binding(row)
            seen[pin.namespace]?.let{
                require(it.getString("sha256")==pin.sha&&it.getString("revision")==pin.revision){"Incompatible Knowledge revisions"}
                return
            }
            // Iterative ancestry traversal has no artificial dependency-depth
            // ceiling or recursive Java stack. Exact active cycles still fail.
            require(path.add(pin.namespace)){"Cyclic Knowledge closure"}
            val actual=study(c,row,signal,wires,pagedMotion)
            stack.addLast(Pending(pin,actual.rule,actual.record.getJSONArray("parents")))
        }
        fun verify(parent:JSONObject,exact:JSONObject){
            require(parent.getString("sha256")==exact.getString("sha256")&&parent.getString("manifestChunk")==exact.getString("manifestChunk")&&
                parent.getString("revision")==exact.getString("revision")&&parent.getString("profile")==exact.getString("profile")&&
                parent.getDouble("strength")==exact.getDouble("strength")&&
                Json.parseToJsonElement(parent.optJSONObject("proportions")?.toString()?:"null")==
                    Json.parseToJsonElement(exact.optJSONObject("proportions")?.toString()?:"null")&&
                Json.parseToJsonElement(parent.optJSONObject("relations")?.toString()?:"null")==
                    Json.parseToJsonElement(exact.optJSONObject("relations")?.toString()?:"null")&&
                Json.parseToJsonElement(parent.optJSONObject("structure")?.toString()?:"null")==
                    Json.parseToJsonElement(exact.optJSONObject("structure")?.toString()?:"null")&&
                Json.parseToJsonElement(parent.getJSONObject("model").toString())==Json.parseToJsonElement(exact.getJSONObject("model").toString())){
                "Embedded rule differs from its signed source"
            }
        }
        for(row in selected){
            begin(row)
            while(stack.isNotEmpty()){
                signal.throwIfCanceled()
                val current=stack.peekLast();val pin=current.pin
                if(current.next<current.parents.length()){
                    val exact=current.parents.getJSONObject(current.next)
                    val parent=seen[exact.getString("namespace")]
                    if(parent==null){
                        begin(files.resolve(c,exact.getString("namespace"),exact.getString("sha256")))
                        continue
                    }
                    verify(parent,exact);current.next++;continue
                }
                stack.removeLast();path.remove(pin.namespace)
                if(motionStack&&pin.profile=="K06"){
                    require(stack.isEmpty()&&current.parents.length()==0){"Motion must be an independent screen study"}
                    motions[pin.namespace]=current.rule
                }else if(characterStack&&pin.profile=="K01"){
                    require(stack.isEmpty()&&current.parents.length()==0){"Each Character appearance source must be independently reopened"}
                    characters[pin.namespace]=current.rule
                }else if(!writingStack)require(byRole.put(pin.profile,current.rule)==null){"Choose one revision per visual role, including embedded dependencies"}
                seen[pin.namespace]=current.rule
            }
        }
        if(writingStack)return JSONArray(seen.values.toList())
        return JSONArray(roles.keys.flatMap{role->
            if(motionStack&&role=="K06")motions.values.toList() else if(characterStack&&role=="K01")characters.values.toList() else listOfNotNull(byRole[role])
        })
    }

    // The first observation always comes from the signed canonical slot.
    // User-selected alternates cannot replace it or the identity authority.
    private fun canonical(c:Context,row:JSONObject,signal:CancellationSignal,targetWidth:Int=32,targetHeight:Int=32,fitAspect:Boolean=false):JSONObject{
        require(targetWidth>0&&targetHeight>0)
        val pin=files.binding(row)
        require(pin.profile=="K01")
        val envelope=NexusSurveyCapacity.canonicalPixels(files.admission(c,pin).resources.getLong("work"))
        NexusPhoneBudget.ready(c,signal)
        return read(c,pin,signal){native->
            fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            fun get(id:String):JSONObject{
                val reply=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("limit",1).toString()))
                val records=reply.getJSONArray("records")
                require(records.length()==1&&records.getJSONObject(0).getString("id")==id)
                return records.getJSONObject(0).getJSONObject("payload")
            }
            val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(metadata.getBoolean("complete")&&metadata.getString("profile")=="K01"&&metadata.getJSONArray("dependencies").length()==0)
            val root=get(metadata.getJSONObject("exports").getJSONObject("asterion.profile").getString("object"))
            val identity=root.getJSONObject("data").getJSONObject("character").getJSONObject("identity").getString("canonicalForm")
            val content=root.getJSONObject("content")
            require(identity==(NexusCharacterReceipt.identity(row)?:row.getString("title"))&&get(content.getJSONArray("character.identity").getString(0)).getString("canonicalForm")==identity)
            val illustration=get(content.getJSONArray("character.canonical").getString(0))
            val resource=illustration.getString("resource")
            val descriptor=get(resource)
            val mime=descriptor.getString("mime")
            val codec=when(mime){
                "image/png"->"png"
                "image/jpeg"->"jpeg"
                "image/webp"->"webp"
                "image/tiff"->"tiff"
                "image/x-ms-bmp","image/bmp"->"bmp"
                else->error("The canonical illustration requires a supported native still-image reader")
            }
            val digest=descriptor.getString("sha256")
            val size=NexusNativeTaskOptions.positiveInteger(descriptor,"size")
            require(p.sha.matches(digest))
            // Use the original resource, not a thumbnail or an Android
            // decode. The signed, clipped reader owns colour and orientation.
            NexusPhoneBudget.ready(c,signal)
            fun project(w:Int,h:Int)=JSONObject(native.request(query("conditionImage").put("id",resource).put("codec",codec)
                .put("conditioningChannels",4).put("conditioningExtent",JSONArray().put(w).put(h))
                .put("maximumSourceBytes",size).put("maximumPixels",envelope).toString()))
            var actualWidth=targetWidth;var actualHeight=targetHeight
            var projection=project(actualWidth,actualHeight)
            signal.throwIfCanceled()
            val evidence=projection.getJSONObject("native")
            val width=NexusNativeTaskOptions.positiveInteger(evidence,"width")
            val height=NexusNativeTaskOptions.positiveInteger(evidence,"height")
            val applied=evidence.getJSONObject("conditioning")
            require(projection.getString("sourceSha256")==digest&&evidence.getString("mime")==mime&&
                width<=envelope/height&&evidence.getBoolean("originalResourcePreserved")&&
                evidence.getBoolean("presentationOrientationApplied")&&!applied.getBoolean("canonicalRepresentationReplaced")&&
                !applied.getBoolean("fullOriginalDecodedCanvasRetained")&&!applied.getBoolean("fullOriginalCompressedProjectionRetained")&&
                applied.getString("filter")=="lanczos3"&&applied.isNull("globalOutputGrid")&&
                applied.getJSONArray("sourceWindow").toString()=="[0,0,$width,$height]"){
                "The canonical projection must cover the complete signed illustration"
            }
            if(fitAspect){
                if(width*targetHeight>=height*targetWidth){actualHeight=maxOf(1,(height*targetWidth/width).toInt())}
                else actualWidth=maxOf(1,(width*targetHeight/height).toInt())
                if(actualWidth!=targetWidth||actualHeight!=targetHeight){
                    projection=project(actualWidth,actualHeight)
                    val exact=projection.getJSONObject("native");val condition=exact.getJSONObject("conditioning")
                    require(projection.getString("sourceSha256")==digest&&exact.getLong("width")==width&&exact.getLong("height")==height&&
                        condition.getJSONArray("sourceWindow").toString()=="[0,0,$width,$height]"&&condition.getString("filter")=="lanczos3")
                }
            }
            val pixels=projection.getJSONObject("pixels")
            require(pixels.getJSONArray("shape").toString()=="[1,4,$actualHeight,$actualWidth]")
            val values=pixels.getJSONArray("values");val area=Math.multiplyExact(actualWidth,actualHeight)
            require(values.length()==Math.multiplyExact(area,4))
            val bytes=ByteArray(Math.multiplyExact(Math.multiplyExact(targetWidth,targetHeight),4))
            for(y in 0 until actualHeight){signal.throwIfCanceled();for(x in 0 until actualWidth)for(channel in 0..3){
                val v=values.getDouble(channel*area+y*actualWidth+x)
                require(v.isFinite()&&v in -1.0..1.0)
                val to=((y+(targetHeight-actualHeight)/2)*targetWidth+x+(targetWidth-actualWidth)/2)*4+channel
                bytes[to]=Math.round((v+1.0)*127.5).toByte()
            }}
            JSONObject().put("sha256",digest).put("canonicalResourceSha256",digest)
                .put("canonicalSource",JSONObject().put("width",width).put("height",height).put("bytes",size)
                    .put("mime",mime).put("sampler",applied.getString("implementation")))
                .put("rgba",p.hex(bytes)).put("resource",resource)
        }
    }

    /** An ordinary Character-led animation can bind the full signed
     * canonical visual reference in feature space without an external
     * illustration or a compulsory manual starting keyframe. */
    internal fun animationAnchor(c:Context,row:JSONObject,width:Int,height:Int,signal:CancellationSignal)=
        canonical(c,row,signal,width,height,true)

    /** Query syntax is not enrollment. The native K07 parser independently
     * resolves the literal ID under the selected signed definition; the
     * historical ordinal must come back with that exact spelling. */
    internal fun characterLookup(id:String):Boolean{
        val tail=id.removePrefix("CH")
        if(tail==id||id.length>1024)return false
        val stem=tail.substringBefore('-')
        if(stem.length<6||stem.any{it !in '0'..'9'}||stem.toULongOrNull()==null)return false
        if(stem==tail)return true
        val suffix=tail.substringAfter('-')
        return stem.length==6&&stem.toLong()>0&&suffix.length in 1..128&&
            suffix.all{it in '0'..'9'||it in 'A'..'Z'||it in 'a'..'z'||it in "._-"}
    }
    internal fun exactCharacter(id:String,entry:JSONObject):Boolean{
        if(!characterLookup(id)||entry.opt("canonicalId")!=id||entry.opt("identity")!=id)return false
        if('-' !in id)return entry.isNull("historicalIdentityOrdinal")
        val ordinal=entry.opt("historicalIdentityOrdinal")
        return (ordinal is Int||ordinal is Long)&&(ordinal as Number).toLong()==id.substring(2,8).toLong()
    }

    /** Reopen the signed Character evidence, not filenames or mutable
     * Library labels. The private evaluator receives only digest exclusions,
     * never the originals, and no exclusion values enter production. */
    fun comparisonEvidence(c:Context,selected:List<JSONObject>,signal:CancellationSignal):JSONArray{
        val excluded=sortedSetOf<String>()
        for(row in selected.filter{it.getString("profile") in setOf("K01","K03")}){
            signal.throwIfCanceled()
            val source=study(c,row,signal).record
            require(source.getJSONArray("originals").length()>0&&source.getJSONArray("parents").length()==0)
            for(name in listOf("originals","surveys")){
                val originals=source.optJSONArray(name)?:continue
                for(i in 0 until originals.length()){
                    val original=originals.getJSONObject(i)
                    excluded.add(original.getString("sha256").also{require(p.sha.matches(it))})
                    if(original.has("rgba"))excluded.add(p.digest(original.getString("rgba")))
                }
            }
        }
        return JSONArray(excluded.toList())
    }

    private fun comparison(c:Context,rows:List<JSONObject>,signal:CancellationSignal):JSONArray{
        val catalogs=rows.filter{it.optString("profile")=="K07"}
        val subjects=rows.filter{it.optString("profile")=="K01"}
        require(subjects.isNotEmpty()&&catalogs.size<=1){"Choose Characters and at most one K07 reference"}
        val rules=subjects.map{study(c,it,signal).rule}
        if(catalogs.isEmpty())return JSONArray(rules)
        // Exact migrated and historical K07 references are read in place,
        // with neither computation nor editing enabled. Resolve the host
        // receipt anew; never use caller-supplied opening grants or paths.
        val catalog=catalogs.single()
        val pin=NexusFirstFiles.binding(catalog)
        val receipt=NexusK07Transfer.resolve(c,pin.namespace,pin.sha)
        require(NexusFirstFiles.binding(receipt)==pin&&pin.profile=="K07")
        val target=if(receipt.optBoolean("workingK07"))NexusK07Transfer.working(c,receipt,signal)
            else NexusPrivateReviewSource.file(c,pin)
        val admission=NexusNativeTaskOptions.parse(receipt.getJSONObject("opening").toString())
        val options=p.copy(admission.trust).put("compute",false).put("edit",false).put("revision",pin.revision)
        if(receipt.optBoolean("workingK07"))options.put("canonicalRead",JSONObject().put("mode","prefix")
            .put("sha256",pin.sha).put("bytes",receipt.getLong("bytes")))
        else options.put("preservedBaselineSha256",pin.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        NativePackage.openEmbedded(target,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                for(rule in rules){
                    signal.throwIfCanceled()
                    val localId=rule.getJSONObject("model").getString("identity")
                    val canonical=characterLookup(localId)
                    val query=JSONObject().put("method","nativeQuery").put("namespace",pin.namespace).put("revision",pin.revision)
                        .put("operation","canonicalCatalog").put("canonicalNamespace","CH")
                    if(canonical)query.put("mode","get").put("canonicalId",localId)
                    else query.put("mode","character-source").put("characterNamespace",rule.getString("namespace"))
                    val response=JSONObject(native.request(query.toString()))
                    require(response.getString("canonicalAuthority")=="pinned-signed-K07"&&response.getString("revision")==pin.revision&&
                        response.getString("namespace")==pin.namespace&&response.getBoolean("complete")&&!response.getBoolean("ownerWrite"))
                    val entries=response.getJSONArray("entries")
                    require(entries.length()<=1)
                    val entry=entries.optJSONObject(0)
                    val source=entry?.optJSONObject("character")
                    val id=if(canonical)localId else entry?.optString("canonicalId").orEmpty()
                    val association=when{
                        entry==null->"unavailable"
                        !exactCharacter(id,entry)||(!canonical&&source?.optString("localIdentity")!=localId)->error("The exact signed K07 identity or historical enrollment differs")
                        entry.optString("lifecycle")!="active"->"inactive"
                        entry.optString("associationStatus")!="associated"->"unconfirmed"
                        source==null||source.optString("namespace")!=rule.getString("namespace")||
                            source.optString("revision")!=rule.getString("revision")||
                            source.optString("object") !in setOf(rule.getString("profileObject"),rule.getString("identityObject"))->"different-revision-or-object"
                        else->"exact"
                    }
                    val result=JSONObject().put("namespace",pin.namespace).put("revision",pin.revision)
                        .put("sha256",pin.sha).put("association",association).put("entryDigest",entry?.optString("entryDigest"))
                        .put("canonicalId",if(association=="exact")id else JSONObject.NULL).put("localIdentity",localId)
                    if(association=="exact"){
                        val attributes=checkNotNull(entry).getJSONObject("attributes")
                        val known=JSONObject()
                        val supported=JSONObject()
                        val absent=JSONArray()
                        val inapplicable=JSONArray()
                        val disputes=JSONArray()
                        for(family in attributes.keys()){
                            val attribute=attributes.getJSONObject(family)
                            when(attribute.getString("status")){
                                "known"->{
                                    val evidence=attribute.optJSONArray("evidence")?.length()?:0
                                    val terms=attribute.optJSONArray("values")?:JSONArray()
                                    val interval=attribute.optJSONObject("range")
                                    require(evidence>0&&(terms.length()>0||interval!=null)){"Canonical evidence unavailable"}
                                    known.put(family,terms)
                                    supported.put(family,JSONObject().put("values",terms).put("range",interval)
                                        .put("evidenceCount",evidence))
                                }
                                "conflicted"->disputes.put(family)
                                "unknown"->absent.put(family)
                                "inapplicable"->inapplicable.put(family)
                                else->error("Unsupported canonical evidence state")
                            }
                        }
                        result.put("canonicalAttributes",known).put("conflicts",disputes)
                            .put("supportedFamilies",supported).put("unknown",absent).put("inapplicable",inapplicable)
                    }
                    rule.put("taxonomy",result)
                }
            }finally{signal.setOnCancelListener(null)}
        }
        return JSONArray(rules)
    }

    fun production(c:Context,consumer:String,selected:List<JSONObject>,signal:CancellationSignal,pagedMotion:Boolean=false):JSONArray{
        if(selected.isEmpty())return JSONArray()
        if(consumer=="E08")return comparison(c,selected,signal)
        if(consumer=="E07"){
            val wires=mutableMapOf<String,String>()
            val visual=selected.filter{it.optBoolean("visual")&&(it.optBoolean("writingRelations")||
                writingRelations(it.optJSONObject("comparison")?.optJSONObject("relations")))}
            val all=if(visual.isEmpty())JSONArray()else resolve(c,visual,signal,wires,writingStack=true)
            val rules=linkedMapOf<String,JSONObject>()
            for(i in 0 until all.length()){
                val row=all.getJSONObject(i)
                if(writingRelations(row.optJSONObject("relations"))){
                    rules[row.getString("namespace")]=JSONObject().apply{
                        for(key in listOf("profile","namespace","revision","manifestChunk","sha256"))put(key,row.get(key))
                        val relations=p.copy(row.getJSONObject("relations"))
                        val memory=relations.optJSONObject("semanticMemory")
                        if(memory!=null){
                            put("semanticWire",wires.getValue(row.getString("sha256")))
                            relations.put("semanticMemory",JSONObject().apply{
                                for(key in listOf("schema","signatures","revision"))put(key,memory.get(key))
                            })
                            // The native composer recomputes all consequences.
                            relations.remove("semanticReasoning")
                        }
                        put("relations",relations)
                    }
                }
            }
            for(row in selected.filter(NexusWritingMethodologyCooperation::accepts)){
                val exact=NexusWritingMethodologyCooperation.source(c,row,signal)
                val namespace=exact.getString("namespace")
                val prior=rules[namespace]
                if(prior==null)rules[namespace]=exact
                else{
                    require(listOf("profile","revision","manifestChunk","sha256").all{prior.get(it)==exact.get(it)})
                    prior.put("writtenSourceSha256",exact.getString("writtenSourceSha256"))
                        .put("writtenPolicy",exact.getJSONObject("writtenPolicy"))
                    exact.optJSONObject("authoredProcedureIntent")?.let{prior.put("authoredProcedureIntent",it)}
                    exact.optJSONArray("procedureAlternatives")?.let{prior.put("procedureAlternatives",it)}
                }
            }
            require(rules.isNotEmpty()){"No retained writing relations or authored Methodology are available in these Knowledge editions"}
            return JSONArray(rules.values.toList())
        }
        if(consumer=="E05")return resolve(c,selected.filterNot{NexusArtistReferenceDynamics.accepts(it)&&!it.optBoolean("visual")},signal)
        val spatialThemes=selected.filter{it.optString("profile")=="K03"}
        val typedThemeComposition=consumer=="E04"&&spatialThemes.size>1&&spatialThemes.all(NexusArtworkKnowledge::typedConstruction)
        if(consumer!="E06")return resolve(c,if(consumer=="E04")selected.filterNot{NexusResponsiveMotion.accepts(it)||NexusSignedRigMotion.accepts(it)||NexusMotionPhaseCooperation.accepts(it)&&!it.optBoolean("visual")||
            NexusArtworkKnowledge.typedConstruction(it)&&(!it.optBoolean("visual")||typedThemeComposition&&it.optString("profile")=="K03")}else selected,signal,motionStack=consumer=="E04",characterStack=consumer=="E04",pagedMotion=pagedMotion&&consumer=="E04")
        val row=selected.singleOrNull()?:error("Choose one Character or Artist voice")
        val pin=files.binding(row)
        require(pin.profile in setOf("K01","K05")&&accepts(row,"E06"))
        return read(c,pin,signal){native->
            val result=JSONObject(native.request(JSONObject().put("method",if(pin.profile=="K05")"nativeArtistEnvelope" else "nativeCharacterEnvelope")
                .put("expected",pin.revision).put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(!result.getBoolean("canonicalOutput"))
            if(pin.profile=="K01")require(result.getString("attributedCharacter")==row.getString("title"))
            else{
                val evidence=result.getJSONObject("artistAcousticEvidence")
                require(result.getString("attributedArtist").isNotBlank()&&
                    evidence.getString("schema")=="asterion.artist-vocal-envelope-evidence/1"&&
                    evidence.getBoolean("exactOwnedSources")&&!evidence.getBoolean("operativeVoiceIdentityClaimed")&&
                    evidence.getInt("distinctDecodedSources")>=2&&evidence.getJSONArray("observations").length()==result.getJSONArray("evidence").length())
            }
            JSONArray().put(result.put("profile",pin.profile).put("namespace",pin.namespace).put("revision",pin.revision)
                .put("sha256",pin.sha).put("manifestChunk",row.getString("manifestChunk")))
        }
    }

    /** Identical full-resolution raster survey, diversity order, pinned
     * projection and K03 study source lowering in production and review.
     * No independent target passes through this function. */
    internal fun surveyInputs(c:Context,pin:NexusPrivateReviewSource.Binding,type:String,originals:JSONArray,bank:JSONArray,
                              uris:List<Uri>,signal:CancellationSignal,review:Boolean,signedDigests:List<String>?=null,reserveLatestStyleControl:Boolean=false,pagedTransport:Boolean=false,progress:(String)->Unit){
        require(signedDigests==null||signedDigests.size==uris.size)
        require((pin.profile=="E09"&&pin.kind=="integrated"||pin.kind=="knowledge"&&pin.profile==type)&&type in setOf("K01","K02","K03","K04"))
        require(!review||pin.kind=="integrated")
        if(review)require(type=="K03"&&originals.length()==0&&bank.length()==0&&uris.size>=3)
        val first=bank.length()
        NexusSurveyCapacity.check(c,type,studyAdmission(c,pin),
            first.toLong()+uris.size,signal,pagedTransport)
        val known=mutableSetOf<String>()
        for(i in 0 until originals.length())known.add(originals.getJSONObject(i).getString("sha256"))
        for(i in 0 until bank.length())known.add(bank.getJSONObject(i).getString("sha256"))
        readStudy(c,pin,signal){session->
            for((i,uri) in uris.withIndex()){
                NexusPhoneBudget.ready(c,signal)
                progress("Preserving original ${i+1} of ${uris.size}")
                val file=NexusRasterSurvey.capture(c,uri,signal,review=review,expectedOriginalSha=signedDigests?.get(i))
                require(known.add(file.nameWithoutExtension)){"Repeated original at position ${i+1}"}
                val survey=NexusRasterSurvey.collect(c,file,session,pin.revision,signal,type=="K01",review,chromatic=type=="K04"){step->
                    progress("Original ${i+1} of ${uris.size} · $step")
                }
                if(type!="K04")survey.remove("lift")
                bank.put(survey)
            }
        }
        // Every newly admitted whole view contributes unless its exact
        // small observation is already present. The complete original-
        // resolution bank still retains those distinct source identities.
        // K01's historical omitted teaching rows may rejoin from their
        // exact retained original; no canonical identity or new teaching
        // authority is inferred merely from a regional descriptor.
        val size=if(type=="K02")2 else 1
        require(!reserveLatestStyleControl||type=="K04"&&uris.isNotEmpty())
        val wholeRoots=HashSet<String>();val wholeProjections=HashSet<String>()
        for(i in 0 until originals.length()){
            val previous=originals.getJSONObject(i)
            wholeRoots.add(previous.getString("sha256"))
            wholeProjections.add(p.digest(previous.getString("rgba")))
        }
        val start=if(type=="K01"&&!review)0 else first
        val indexes=NexusSurveyCapacity.wholeViews(bank,start,size,originals.length(),signal)
        for(offset in indexes.indices step size){
            val group=ArrayList<JSONObject>(size);val groupDigests=HashSet<String>()
            var duplicateProjection=false
            for(j in 0 until size){
                val index=indexes[offset+j]
                // The newest full-resolution Style control is reserved
                // before any learned whole-view fitting in a successor.
                if(reserveLatestStyleControl&&index==bank.length()-1)continue
                signal.throwIfCanceled()
                val key=bank.getJSONObject(index).getString("sha256")
                if(key in wholeRoots)continue
                val file=try{NexusRasterSurvey.original(c,key,signal,review)}
                    catch(e:android.os.OperationCanceledException){throw e}
                    catch(e:Exception){
                        signal.throwIfCanceled()
                        if(type=="K01"&&index<first)continue else throw e
                    }
                val view=projection(c,Uri.fromFile(file),signal,true,isolated=review)
                require(view.getString("sha256")==key)
                val digest=p.digest(view.getString("rgba"))
                duplicateProjection=duplicateProjection||digest in wholeProjections||!groupDigests.add(digest)
                group.add(view)
            }
            // Never split a paired Methodology; exact duplicate coarse
            // observations are not independent evidence merely because
            // their native-resolution originals differ.
            if(group.size!=size||duplicateProjection)continue
            wholeProjections.addAll(groupDigests)
            group.forEach{wholeRoots.add(it.getString("sha256"));originals.put(it)}
        }
    }

    private fun originalMotion(c:Context,creator:NexusPrivateReviewSource.Binding,admission:NexusNativeTaskOptions.Admission,
                               launch:NexusPrivateReviewSource.Binding,project:String?,brief:String,uris:List<Uri>,
                               prior:JSONObject?,studyBase:NexusPrivateReviewSource.Binding?,previous:JSONObject?,model:JSONObject?,
                               fps:Int,motion:NexusMotionAreas?,signal:CancellationSignal,signedCreator:NexusSignedCreatorTask.Authority?,
                               intakeBatch:String?,measurementOnly:Boolean,autonomousStudy:JSONObject?,exactOriginals:List<String>?,beforeCommit:()->Unit,
                               motionNovelty:((JSONObject)->Unit)?,progress:(String)->Unit):JSONObject {
        val history=previous?.getJSONArray("originals")
        val oldEvaluation=previous?.getJSONObject("evaluation")?.getJSONObject("motion")
        if(history!=null){
            require(uris.size>history.length()&&oldEvaluation?.getInt("clockHz")==fps){
                "Select the saved original sequence in order, then add its next frames at the same rate."
            }
        }
        val regions=oldEvaluation?.getInt("regionMask")?:motion?.mask?:65535
        require(regions in 1..65535)
        NexusMotionCapacity.check(c,admission,uris.size.toLong(),signal,originalRaster=true)
        val namespace=prior?.getString("namespace")?:autonomousStudy?.getString("namespace")?:UUID.randomUUID().toString()
        return NexusOriginalMotionRasters.open(c,creator,admission,signal).use{held->
            for((i,uri) in uris.withIndex()){
                if(i%8==0)NexusPhoneBudget.ready(c,signal)
                progress("Reading original frame ${i+1} of ${uris.size}")
                // Both the low-memory preview and the full exact frame use
                // the same already-authorized staged Library original.
                studyOriginal(c,uri,signal,false){file,hash->
                    signedCreator?.let{require(hash==it.task.originals[i].sha){"An approved Motion frame changed."}}
                    exactOriginals?.let{require(hash==it[i]){"Observed source frame changed."}}
                    val frame=sample(file,hash,signal,false,false,null,null,c)
                    if(history!=null&&i<history.length())
                        require(history.getJSONObject(i).getString("sha256")==hash){"The earlier original frame order changed."}
                    if(i==0&&motion!=null)
                        require(motion.sha==hash&&motion.rgba==frame.getString("rgba")){"The opening frame changed. Select regions again."}
                    val raster=held.append(file,hash,frame)
                    if(history!=null&&i<history.length()){
                        val proof=oldEvaluation?.getJSONObject("correspondence")?.getJSONArray("rasters")
                            ?.getJSONObject(i)?:error("The saved original-resolution evidence is unavailable.")
                        require(proof.getString("rasterSha256")==raster.getString("rasterSha256")&&
                            proof.getInt("width")==raster.getInt("width")&&proof.getInt("height")==raster.getInt("height")){
                            "The earlier original raster changed."
                        }
                    }
                }
            }
            val request=JSONObject().put("method","nativeVisualStudy").put("expected",creator.revision)
                .put("derivative","K06").put("target",namespace).put("instruction",brief.trim()).put("fps",fps)
                .put("parents",JSONArray()).put("motionRegions",regions)
                .put("motionTransport",NexusOriginalMotionRasters.TRANSPORT)
                .put("motionOriginalStage",held.witness()).put("motionRoster",held.roster())
                .put("motionHostHeapBytes",NexusMotionCapacity.hostHeapGrant(signal))
            if(creator.kind=="integrated"&&prior==null&&signedCreator==null)
                request.put("motionAcquiredInterpretationPolicy","original-raster-windows/1").put("motionCycleEvidencePolicy","exact-local-seam/1")
                    .put("motionAdaptiveCoordinationPolicy","measured-relative-flow/1")
            autonomousStudy?.optJSONObject("libraryMotion")?.let{proof->
                require(prior==null&&proof.getString("schema")==NexusOrdinaryMotionDiscovery.SCHEMA)
                request.put("ordinaryLibraryMotionSource",proof)
            }
            model?.let{request.put("predecessor",it)}
            NexusPhoneBudget.ready(c,signal)
            if(creator.kind=="knowledge"){
                require(prior!=null&&files.requireStudySelection(c,prior)==creator)
                request.put("independentStudy",true)
                if(measurementOnly)request.put("measurementOnly",true).put("predecessor",measurementPredecessor(creator))
                intakeBatch?.let{request.put("intakeBatch",it)}
            }else require(NexusIntegratedExecutables.creatorStudyPin(c,launch)==launch){"The selected File Creator changed."}
            progress("Tracking movement at original resolution")
            val raw=readStudy(c,creator,signal){it.request(request.toString())}
        if(measurementOnly)return@use applyMeasuredReport(c,checkNotNull(prior),raw,signal,intakeBatch,beforeCommit)
        NexusMotionCapacity.beforeParse(raw,signal)
        val candidate=Json.parseToJsonElement(raw).jsonObject.toMutableMap()
        require(candidate.getValue("namespace").jsonPrimitive.content==namespace&&
            candidate.getValue("derivative").jsonPrimitive.content=="K06")
        val complete=held.report(JSONObject(candidate.toString()),signal)
        val motionReport=complete.getJSONObject("motion")
        val report=motionReport.getJSONObject("correspondence")
        require(report.getString("schema")==NexusOriginalMotionRasters.TRANSPORT&&
            report.get("previewUsedAsEvidence")==false)
        autonomousStudy?.optJSONObject("observedCycle")?.let{proof->
            val actual=motionReport
            NexusObservedAnimationCycle.requireNative(actual,proof)
        }
        autonomousStudy?.optJSONObject("libraryMotion")?.let{proof->
            val observed=motionReport
            require(NexusCorpusProtocol.same(observed.getJSONObject("ordinaryLibraryCapture"),proof))
            NexusOrdinaryMotionDiscovery.requireNative(observed,proof)
            motionNovelty?.invoke(observed)
        }
        if(prior!=null)candidate["expectedRevision"]=JsonPrimitive(prior.getString("revision"))
        progress("Signing and reopening the native Motion study")
        files.materialize(c,creator,JsonObject(candidate),raw,signal,JSONArray(),
            NexusIntegratedResults.Delivery(creator,project),studyBase=studyBase,signedCreator=signedCreator,
            autonomousStudy=autonomousStudy,beforeCommit=beforeCommit,motionSources=held)
        }
    }

    /** Construct only from the actual original finished native GLB. The
     * independent E09 reader reopens the bytes and repeats the measured
     * phase analysis; an Android observation is not construction authority. */
    internal fun createObservedRigCycle(c:Context,creator:NexusPrivateReviewSource.Binding,namespace:String,project:String,
                                        clip:NexusAnimationGeneralRig.Clip,proof:JSONObject,signal:CancellationSignal,beforeCommit:()->Unit):JSONObject{
        val observation=proof.getJSONObject("nativeObservation")
        val finite=observation.getString("state")=="observed-finite-local-motion"
        require(proof.getString("clipSha256")==clip.sha&&proof.getLong("clipBytes")==clip.bytes&&
            proof.getString("clipReceiptSha256")==p.digest(clip.receipt)&&(finite||observation.getString("state")=="observed-repeated-local-phase")&&
            observation.get("knowledgeIssued")==false&&observation.get("independentlyAccepted")==false&&p.uuid.matches(namespace))
        val selected=NexusCreatorStudyRoute.open(c,creator,signal)
        require(selected.binding==creator&&creator.profile=="E09")
        beforeCommit()
        val brief=if(finite)"Measured original finite local rig action" else "Measured original local rig motion cycle"
        val query=JSONObject().put("method","nativeVisualStudy").put("expected",creator.revision)
            .put("derivative","K06").put("target",namespace).put("instruction",brief)
            .put("sourceSha256",clip.sha).put("sourceBytes",clip.bytes)
            .put("rigCycleOriginal",JSONObject().put("clip",observation.getInt("clip")).put("frames",observation.getInt("frames"))
                .put("fps",observation.getInt("fps")).put("observation",observation).put("allowFinite",finite))
        val raw=readStudy(c,creator,signal){native->
            android.os.ParcelFileDescriptor.open(clip.file,android.os.ParcelFileDescriptor.MODE_READ_ONLY).use{fd->
                native.request(query.put("sourceFd",fd.fd).toString())
            }
        }
        signal.throwIfCanceled()
        val runtime=Runtime.getRuntime()
        require(Math.multiplyExact(raw.length.toLong(),24L)<=runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory()){
            "Exact signed rig cycle result exceeds current memory; original and observation retained"
        }
        val literal=Json.parseToJsonElement(raw).jsonObject
        val candidate=JSONObject(raw)
        val comparison=candidate.getJSONObject("comparison")
        require(candidate.getString("derivative")=="K06"&&candidate.getString("namespace")==namespace&&
            comparison.getString("schema")== (if(finite)"asterion.measured-rig-finite-study/1" else "asterion.measured-rig-cycle-study/1")&&comparison.getString("sourceSha256")==clip.sha&&
            p.same(comparison.getJSONObject("observation"),observation)&&comparison.get("independentlyAccepted")==false)
        val provenance=JSONObject().put("schema","nexus.observed-knowledge-study/1").put("namespace",namespace).put("profile","K06")
            .put("observedRigCycle",proof).put("qualityAccepted",false)
        beforeCommit()
        return files.materialize(c,creator,literal,raw,signal,JSONArray(),NexusIntegratedResults.Delivery(creator,project),
            autonomousStudy=provenance,beforeCommit=beforeCommit)
    }

    internal fun createSignedCreator(c:Context,authority:NexusSignedCreatorTask.Authority,originals:List<Uri>,
                                    signal:CancellationSignal,progress:(String)->Unit):JSONObject{
        val task=authority.task
        require(originals.size==task.originals.size&&originals.all{it.scheme=="file"})
        authority.verify(c,signal)
        return create(c,task.derivative,task.instruction,originals,null,emptyList(),signal,task.fps,task.artist,
            emptyList(),emptyList(),task.receiver,task.project,signedCreator=authority,progress={step->
                authority.live(c,signal)
                progress(step)
            })
    }

    fun create(c:Context,type:String,brief:String,uris:List<Uri>,prior:JSONObject?,reuse:List<JSONObject>,signal:CancellationSignal,fps:Int,artist:String,documents:List<Uri>,shapes:List<Uri>,
               producer:NexusPrivateReviewSource.Binding,project:String?=null,reviewed:NexusMeasuredProduction.Route?=null,
               motion:NexusMotionAreas?=null,signedCreator:NexusSignedCreatorTask.Authority?=null,
               intakeBatch:String?=null,beforeCommit:()->Unit={},autonomousStudy:JSONObject?=null,exactOriginals:List<String>?=null,characterStudyEvidence:JSONArray?=null,
               motionNovelty:((JSONObject)->Unit)?=null,progress:(String)->Unit):JSONObject{
        if(exactOriginals!=null)require(exactOriginals.size==uris.size&&exactOriginals.all(p.sha::matches))
        val independentCharacter=characterStudyEvidence?.let{proof->
            require(type=="K01"&&prior!=null&&producer.kind=="knowledge"&&NexusCharacterVariationStudy.eligible(prior)&&proof.length()==uris.size)
            val items=(0 until proof.length()).map(proof::getJSONObject);require(items.all{it.optBoolean("ownerConfirmed")&&p.sha.matches(it.getString("receiptProof"))})
            require(items.map{it.getString("sha")}==exactOriginals&&items.map{it.getString("sha")}.distinct().size==items.size&&
                items.count{it.getString("characterStudyRole")==NexusCharacterVariationStudy.TEACHING}>=2&&items.count{it.getString("characterStudyRole")==NexusCharacterVariationStudy.POSITIVE}>=1&&
                items.count{it.getString("characterStudyRole")==NexusCharacterVariationStudy.NEGATIVE}>=2)
            items
        }

        if(autonomousStudy!=null){
            require(type in setOf("K02","K03","K04","K06")&&prior==null&&signedCreator==null&&reviewed==null&&
                p.uuid.matches(autonomousStudy.getString("namespace"))&&autonomousStudy.optString("profile")==type)
            beforeCommit()
        }
        if(signedCreator!=null){
            val exact=signedCreator.task
            require(reviewed==null&&motion==null&&prior==null&&documents.isEmpty()&&shapes.isEmpty()&&reuse.isEmpty()&&
                producer==exact.receiver&&project.orEmpty()==exact.project&&type==exact.derivative&&
                brief==exact.instruction&&artist==exact.artist&&fps==exact.fps&&uris.size==exact.originals.size)
        }
        require(motion==null||type=="K06"&&prior==null&&reviewed==null){"Choose regions only when starting an independent Motion study"}
        NexusKnowledgeIntake.problem(type, brief, prior, uris.size, documents.size, shapes.size, reuse.size, artist, fps)
            ?.let { throw IllegalArgumentException(it) }
        require(type in roles)
        val independent=producer.kind=="knowledge"
        require(intakeBatch==null||independent&&p.sha.matches(intakeBatch))
        val studyBase=prior?.let{files.requireStudySelection(c,it)}
        // The exact independent appearance comparison uses the existing
        // Character sparse extension, not the generic enrolled numerical
        // field update. All richer signed profile laws remain untouched.
        val measurementOnly=if(independent&&prior!=null&&independentCharacter==null){
            val descriptor=NexusKnowledgeEvolution.describe(c,prior,signal)
            val fields=descriptor.optJSONObject("fields")
            descriptor.optJSONObject("evolutionOperations")?.has("measured-domain")==true&&fields!=null&&
                fields.keys().asSequence().any{key->fields.getJSONObject(key).optJSONObject("measurementLearning")
                    ?.optString("reportPointer")?.startsWith("/") == true}
        }else false
        if(measurementOnly)NexusKnowledgeIntake.problem(type,brief,p.copy(checkNotNull(prior)).put("visual",false),
            uris.size,documents.size,shapes.size,0,artist,fps)?.let{throw IllegalArgumentException(it)}
        val creator=if(independent){
            require(reviewed==null&&signedCreator==null&&prior!=null&&studyBase!=null&&producer.profile==type&&
                producer.namespace==studyBase.namespace&&reuse.isEmpty()){"Develop this file without changing its identity or dependencies"}
            StudyOwner(studyBase,studyAdmission(c,studyBase))
        }else{
            NexusCreatorStudyRoute.validate(type,producer,reviewed?.certificate)
            val actual=if(reviewed!=null){
                require(reviewed.pin==producer)
                require(type=="K03"&&prior==null&&reuse.isEmpty()&&documents.isEmpty()&&shapes.isEmpty()&&
                    uris.size>=3&&artist.isBlank()&&fps==0){"This reviewed route only supports a new composition from original images."}
                NexusCreatorReview.check(c,reviewed,signal)
                NexusIntegratedExecutables.retained(c,reviewed.pin)
            }else NexusCreatorStudyRoute.open(c,producer,signal)
            StudyOwner(actual.binding,actual.admission)
        }
        signal.throwIfCanceled()
        reuse.forEach{files.requireStudySelection(c,it)}
        val canonicalBase=if(type=="K01")canonical(c,requireNotNull(prior){"Select a retained signed Character"},signal)else null
        val predecessor=prior?.takeIf{!measurementOnly&&it.optBoolean("visual")}?.let{require(it.getString("profile")==type);study(c,it,signal)}
        val previous=predecessor?.record
        val purpose=if(independent&&previous!=null)previous.getString("instruction")else brief.trim()
        if(type=="K06"&&(previous==null||previous.optString("schema")==NexusOriginalMotionRasters.TRANSPORT)){
            require(reuse.isEmpty()&&documents.isEmpty()&&shapes.isEmpty())
            return originalMotion(c,creator.binding,creator.admission,producer,project,purpose,uris,prior,studyBase,
                previous,predecessor?.rule,fps,motion,signal,signedCreator,intakeBatch,measurementOnly,autonomousStudy,exactOriginals,beforeCommit,motionNovelty,progress)
        }
        val rebind=previous!=null&&reuse.isNotEmpty()
        if(rebind){
            require(type=="K02"||type=="K04")
            progress("Reopening the previous dependency chain")
            resolve(c,listOf(requireNotNull(prior)),signal)
        }
        val originals=previous?.getJSONArray("originals")?:JSONArray()
        if(canonicalBase!=null){
            if(originals.length()==0)originals.put(canonicalBase)
            else require(originals.getJSONObject(0).getString("rgba")==canonicalBase.getString("rgba")&&
                originals.getJSONObject(0).getString("sha256")==canonicalBase.getString("sha256")){"Canonical appearance changed"}
        }
        val scalable=type in setOf("K01","K02","K03","K04")
        val bank=previous?.optJSONArray("surveys")?:JSONArray()
        // Text/mesh source resources have their own separately authorized
        // writer today. Keep their historical mixed-input route until both
        // exact pack binders are compatible.
        val pageTheme=type=="K03"&&documents.isEmpty()&&shapes.isEmpty()&&
            (previous?.optJSONArray("written")?.length()?:0)==0&&(previous?.optJSONArray("meshes")?.length()?:0)==0
        if(scalable){
            if(uris.isEmpty()&&bank.length()>0)
                NexusSurveyCapacity.check(c,type,creator.admission,bank.length().toLong(),signal,pageTheme)
            if(type=="K02")require(uris.size%2==0){"Complete each aligned pair"}
        }else if(type=="K06")NexusMotionCapacity.check(c,creator.admission,originals.length().toLong()+uris.size,signal)
        if(type=="K06"&&previous!=null)require(previous.getJSONObject("evaluation").getJSONObject("motion").getInt("clockHz")==fps){"Match the existing frame rate"}
        if(type=="K05"){
            require(artist.isNotBlank()&&artist.length<=256&&uris.isNotEmpty()&&uris.size%2==0&&
                originals.length()+uris.size>=6){"Supply at least three complete matched pairs with attribution"}
            require(documents.isEmpty()&&shapes.isEmpty()&&reuse.isEmpty())
            if(previous!=null)require(originals.getJSONObject(1).getString("attribution")==artist.trim()){"Cannot change the attributed artist"}
            val target=prior?.getString("namespace")?:UUID.randomUUID().toString()
            return NexusArtistOriginals.withSources(c,creator.binding,target,artist.trim(),if(measurementOnly)null else prior,previous,uris,signal,progress){sources->
                val retained=sources.originals()
                signedCreator?.let{signed->
                    require(retained.length()==signed.task.originals.size)
                    signed.task.originals.forEachIndexed{i,pin->
                        val actual=retained.getJSONObject(i)
                        require(actual.getString("sha256")==pin.sha&&actual.getLong("bytes")==pin.bytes&&actual.getInt("sourceOrdinal")==i){
                            "An approved recording changed or its pair order was replaced."
                        }
                    }
                }
                val query=JSONObject().put("method","nativeVisualStudy").put("expected",creator.binding.revision)
                    .put("derivative","K05").put("target",target).put("instruction",purpose)
                    .put("fps",0).put("originals",retained).put("parents",JSONArray())
                if(predecessor!=null)query.put("predecessor",predecessor.rule)
                if(independent){query.put("independentStudy",true);intakeBatch?.let{query.put("intakeBatch",it)}}
                if(measurementOnly)query.put("measurementOnly",true).put("predecessor",measurementPredecessor(creator.binding))
                NexusPhoneBudget.ready(c,signal)
                progress("Comparing complete recordings and rendering the separate control")
                val raw=readStudy(c,creator.binding,signal,sources){it.request(query.toString())}
                if(measurementOnly)return@withSources applyMeasuredReport(c,checkNotNull(prior),raw,signal,intakeBatch)
                val candidate=Json.parseToJsonElement(raw).jsonObject.toMutableMap()
                require(candidate.getValue("namespace").jsonPrimitive.content==target&&
                    candidate.getValue("derivative").jsonPrimitive.content=="K05")
                if(prior!=null)candidate["expectedRevision"]=JsonPrimitive(prior.getString("revision"))
                progress("Signing and reopening the complete Artist study")
                files.materialize(c,creator.binding,JsonObject(candidate),raw,signal,JSONArray(),
                    NexusIntegratedResults.Delivery(creator.binding,project),artist=sources,studyBase=studyBase,signedCreator=signedCreator)
            }
        }
        val inherited=previous?.getJSONArray("parents")?:JSONArray()
        val exact=(0 until inherited.length()).map{inherited.getJSONObject(it)}
        val requested=reuse.associateBy{it.getString("namespace")}
        if(rebind)require(requested.size==reuse.size&&reuse.all{row->exact.any{
            it.getString("namespace")==row.getString("namespace")&&it.getString("profile")==row.getString("profile")&&
                it.getString("revision")!=row.getString("revision")
        }}){"Choose a different revision of an existing dependency"}
        val parents=if(independent&&previous!=null){
            // Reopen these exact dependency pins, but use the identical
            // embedded signed operator in the retained study.
            resolve(c,exact.map{r->files.resolve(c,r.getString("namespace"),r.getString("sha256"))},signal)
            inherited
        }else resolve(c,if(previous==null)reuse else exact.map{r->
            requested[r.getString("namespace")]?:files.resolve(c,r.getString("namespace"),r.getString("sha256"))
        },signal)
        if(rebind)require(parents.length()==inherited.length()){"The replacement introduces additional dependencies"}
        val oldCount=originals.length()
        val heldCount=if(independent&&previous!=null)when(type){"K02"->2;"K03","K04"->1;else->0}else 0
        val characterControls=JSONArray()
        if(independentCharacter!=null){
            // Withheld sources never enter the appearance fit nor its full
            // regional bank. Preserve their exact derived observations in the
            // separately verified comparison for later predecessor checks.
            val teach=independentCharacter.indices.filter{independentCharacter[it].getString("characterStudyRole")==NexusCharacterVariationStudy.TEACHING}
            surveyInputs(c,creator.binding,type,originals,bank,teach.map(uris::get),signal,false,teach.map{independentCharacter[it].getString("sha")},progress=progress)
            val controls=independentCharacter.indices.filter{it !in teach}
            NexusSurveyCapacity.check(c,type,creator.admission,controls.size.toLong(),signal)
            readStudy(c,creator.binding,signal){session->for(i in controls){
                signal.throwIfCanceled();val proof=independentCharacter[i];val sha=proof.getString("sha")
                progress("Withheld independently confirmed Character source")
                val file=NexusRasterSurvey.capture(c,uris[i],signal,review=true,expectedOriginalSha=sha)
                val survey=NexusRasterSurvey.collect(c,file,session,creator.binding.revision,signal,true,true){step->progress("Held-out original · $step")}
                survey.remove("lift")
                val view=projection(c,Uri.fromFile(file),signal,true,isolated=true);require(view.getString("sha256")==sha&&survey.getString("sha256")==sha)
                characterControls.put(JSONObject().put("proof",proof).put("original",view).put("survey",survey))
            }}
        }else if(scalable&&uris.isNotEmpty()){
            surveyInputs(c,creator.binding,type,originals,bank,uris,signal,false,
                exactOriginals?:signedCreator?.task?.originals?.map{it.sha},reserveLatestStyleControl=type=="K04"&&independent&&previous!=null,pagedTransport=pageTheme,progress=progress)
        }else for((i,uri) in uris.withIndex()){
            if(type=="K06"&&i%8==0)NexusPhoneBudget.ready(c,signal)
            progress("Reading original ${i+1} of ${uris.size}")
            val projected=projection(c,uri,signal,type!="K06")
            exactOriginals?.let{require(projected.getString("sha256")==it[i]){"Observed source original changed."}}
            originals.put(projected)
        }
        if(heldCount>0&&originals.length()>oldCount){
            // Keep the earlier held originals independent of training.
            val held=(oldCount-heldCount until oldCount).map{originals.getJSONObject(it)}
            val fresh=(oldCount until originals.length()).map{originals.getJSONObject(it)}
            for(i in originals.length()-1 downTo oldCount-heldCount)originals.remove(i)
            fresh.forEach{originals.put(it)};held.forEach{originals.put(it)}
        }
        progress(if(type=="K06")"Tracking displacement and estimating action phases" else "Fitting and comparing visual mechanisms")
        var written=previous?.optJSONArray("written")?:JSONArray()
        var meshes=previous?.optJSONArray("meshes")?:JSONArray()
        // First or already paged studies need not route source text through
        // the Android JNI request and response. Historical inline studies
        // retain their prior exact encoding until a distinct migration.
        val paged=type in setOf("K02","K03")&&(documents.isNotEmpty()||shapes.isNotEmpty()||written.length()>0||meshes.length()>0)&&
            (previous?.optString("writtenStudyTransport")==NexusWrittenStudySources.TRANSPORT||written.length()==0&&meshes.length()==0)
        val sourcePages=if(paged)NexusWrittenStudySources.open(c,creator.binding,creator.admission,signal)else null
        var themeSources:NexusThemeSurveyRoster?=null
        try{
        if(sourcePages!=null&&previous!=null){
            val pin=checkNotNull(studyBase)
            written=sourcePages.prior(c,pin,written);meshes=sourcePages.prior(c,pin,meshes)
        }
        val previousPairs=meshes.length()/2
        val selector=if(previousPairs>0){
            val old=checkNotNull(previous).getJSONObject("evaluation").getJSONObject("proportions")
            require(meshes.length()%2==0&&previousPairs==old.getInt("pairCount"))
            if(old.has("selectorOrdinal"))old.getInt("selectorOrdinal").also{
                require(it in 3..previousPairs){"Check the retained comparison pair"}
            }else previousPairs
        }else null
        if(meshes.length()>0||shapes.isNotEmpty()){
            require(type=="K02"&&shapes.size%2==0&&previousPairs.toLong()+shapes.size/2>=3){
                "Use at least three complete before and after OBJ pairs"
            }
        }
        if(written.length()>0||documents.isNotEmpty()||meshes.length()>0||shapes.isNotEmpty()){
            require(type in setOf("K01","K02","K03"))
            val grant=if(sourcePages==null)NexusWrittenStudyAllowance.open(c,creator.admission,written,meshes,signal)else null
            for((i,uri) in documents.withIndex()){
                if(i%16==0)NexusPhoneBudget.ready(c,signal)
                progress("Reading complete observation ${i+1} of ${documents.size}")
                written.put(sourcePages?.selected(c,uri)?:checkNotNull(grant).append(c,uri,signal))
            }
            for((i,uri) in shapes.withIndex()){
                if(i%16==0)NexusPhoneBudget.ready(c,signal)
                progress("Reading paired geometry ${i+1} of ${shapes.size}")
                meshes.put(sourcePages?.selected(c,uri)?:checkNotNull(grant).append(c,uri,signal,mesh=true))
            }
        }
        val namespace=prior?.getString("namespace")?:autonomousStudy?.getString("namespace")?:UUID.randomUUID().toString()
        val request=JSONObject().put("method","nativeVisualStudy").put("expected",creator.binding.revision)
            .put("derivative",type).put("target",namespace).put("instruction",purpose)
            .put("fps",fps).put("originals",originals).put("parents",parents)
        if(independent){request.put("independentStudy",true);intakeBatch?.let{request.put("intakeBatch",it)}}
        if(type=="K06"){
            val regions=previous?.getJSONObject("evaluation")?.getJSONObject("motion")?.optInt("regionMask",65535)
                ?:motion?.mask?:65535
            require(regions in 1..65535){"Choose at least one Motion region"}
            if(motion!=null){
                val first=originals.getJSONObject(0)
                require(first.getString("sha256")==motion.sha&&first.getString("rgba")==motion.rgba){
                    "The opening frame changed. Select Motion regions again."
                }
            }
            request.put("motionRegions",regions).put("motionTransport","exact-hex/1")
        }
        if(bank.length()>0)request.put("surveys",bank)
        if(type=="K04"&&(autonomousStudy?.has("libraryStyle")==true||prior?.optJSONObject("autonomousStudy")?.has("libraryStyle")==true))
            request.put("ordinaryLibraryStyleStudy",true)
        if(type=="K03"&&(autonomousStudy?.has("libraryTheme")==true||prior?.optJSONObject("autonomousStudy")?.has("libraryTheme")==true))
            request.put("ordinaryLibraryThemeStudy",true)
        if(independentCharacter!=null)request.put("characterStudyEvidence",JSONArray(independentCharacter)).put("characterStudyControls",characterControls)

        if(meshes.length()>0)request.put("meshes",meshes)
        if(selector!=null)request.put("meshSelectorOrdinal",selector)
        if(written.length()>0)request.put("written",written)
        sourcePages?.let{request.put("writtenStudyTransport",NexusWrittenStudySources.TRANSPORT).put("writtenStudyStage",it.witness())}
        if(rebind){
            request.put("previousParents",inherited)
            progress("Comparing the prior and proposed chains on the same original")
        }
        if(type=="K01"){
            val original=checkNotNull(prior)
            request.put("identity",original.optString("canonicalIdentity",original.getString("title"))).put("predecessor",JSONObject()
                .put("profile","K01").put("namespace",namespace).put("revision",original.getString("revision")))
        }else predecessor?.let{request.put("predecessor",it.rule)}
        if(measurementOnly)request.put("measurementOnly",true).put("predecessor",measurementPredecessor(creator.binding))
        if(pageTheme&&bank.length()>=3){
            val held=NexusThemeSurveyRoster.open(c,creator.binding,creator.admission,originals,bank,signal)
            themeSources=held
            request.remove("originals");request.remove("surveys")
            request.put("themeSurveyTransport",NexusThemeSurveyRoster.TRANSPORT).put("themeSurveyStage",held.witness())
                .put("themeSurveyRoster",held.roster()).put("themeHostHeapBytes",NexusSurveyCapacity.hostHeapGrant(signal))
        }
        NexusPhoneBudget.ready(c,signal)
        if(independent)require(files.requireStudySelection(c,checkNotNull(prior))==creator.binding)
        else if(reviewed!=null)reviewed.check(c) else NexusIntegratedExecutables.creatorStudyPin(c,producer)
        val raw=readStudy(c,creator.binding,signal){it.request(request.toString())}
        if(measurementOnly)return applyMeasuredReport(c,checkNotNull(prior),raw,signal,intakeBatch,beforeCommit)
        if(type=="K06")NexusMotionCapacity.beforeParse(raw,signal)
        if(scalable)NexusSurveyCapacity.beforeParse(raw,signal)
        val candidate=Json.parseToJsonElement(raw).jsonObject.toMutableMap()
        require(candidate.getValue("namespace").jsonPrimitive.content==namespace&&candidate.getValue("derivative").jsonPrimitive.content==type)
        autonomousStudy?.optJSONObject("libraryStyle")?.let{proof->
            require(type=="K04"&&prior==null&&proof.getString("schema")==NexusLibraryStyleDiscovery.SCHEMA)
            val actual=JSONObject(candidate.getValue("comparison").toString())
            // Nomination is not style learning. Publish only if the
            // actual acquired full-original operator transferred across
            // distinct works and passed a frozen unseen source control.
            val observations=proof.getJSONArray("observations")
            require((0 until observations.length()).map{observations.getJSONObject(it).getString("originalSha256")}==exactOriginals)
            if(!NexusLibraryStyleDiscovery.transferable(actual,observations))throw NexusLibraryStyleDiscovery.Inconclusive()
        }
        autonomousStudy?.optJSONObject("libraryTheme")?.let{proof->
            require(type=="K03"&&prior==null&&proof.getString("schema")==NexusLibraryStyleDiscovery.THEME_SCHEMA)
            val actual=JSONObject(candidate.getValue("comparison").toString())
            val observations=proof.getJSONArray("observations")
            require((0 until observations.length()).map{observations.getJSONObject(it).getString("originalSha256")}==exactOriginals)
            val transfer=actual.optJSONObject("ordinaryLayoutGeneralization")
            val relations=actual.optJSONObject("sceneRelations")?.optJSONObject("independentComparison")
            if(transfer?.optBoolean("finalControlPassed")!=true||transfer.optBoolean("finalControlConsumedBySelection",true)||
                transfer.optInt("teachingControls")<2||relations==null||relations.optInt("supported")<=relations.optInt("opposed"))
                throw NexusLibraryStyleDiscovery.Inconclusive()
        }
        autonomousStudy?.optJSONObject("subordinateStyle")?.let{proof->
            require(type=="K04"&&prior==null)
            val actual=JSONObject(candidate.getValue("comparison").toString())
            val fitted=NexusSubordinateStyleLaw.fit(actual,proof)?:error("Native original K04 study established no independently held-supported detail residual")
            autonomousStudy.put("subordinateStyleFit",fitted)
        }
        if(prior!=null)candidate["expectedRevision"]=JsonPrimitive(prior.getString("revision"))
        if(reviewed!=null){
            require(parents.length()==0&&bank.length()==uris.size)
            NexusCreatorReview.check(c,reviewed,signal)
        }
        progress("Signing and reopening the native candidate")
        return files.materialize(c,creator.binding,JsonObject(candidate),raw,signal,parents,
            NexusIntegratedResults.Delivery(creator.binding,project,reviewed),studyBase=studyBase,signedCreator=signedCreator,beforeCommit=beforeCommit,autonomousStudy=autonomousStudy,writtenStudySources=sourcePages,themeSurveySources=themeSources)
        }finally{try{themeSources?.close()}finally{sourcePages?.close()}}
    }
}
