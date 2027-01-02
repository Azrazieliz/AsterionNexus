package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Compare the actual acquired packed texture production operation, on two
 * independently sealed native original crops. The generator receives only
 * a common coarse source. Detail evidence cannot approve general creation,
 * semantic identity, or replace the current operational edition. */
internal object NexusArtworkPackedHeldoutTrial {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.artwork-packed-heldout-trial/1"
    private const val FOCUS="asterion.independent-packed-artwork-correction/1"
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-artwork-packed-heldout").also{check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun directory(c:Context,id:String)=File(root(c),id).also{require(p.sha.matches(id));check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun statusFile(c:Context,id:String)=AtomicFile(File(directory(c,id),"status.signed"))
    fun status(c:Context,id:String)=NexusPhoneReview.load(statusFile(c,id))
    private fun save(c:Context,id:String,state:String,message:String,proof:JSONObject?=null){
        val row=JSONObject().put("schema",SCHEMA).put("job",id).put("state",state).put("message",message.take(500)).put("updated",System.currentTimeMillis())
        proof?.let{row.put("observation",it)};NexusPhoneReview.save(statusFile(c,id),row)
    }
    private val running=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    internal fun enter(id:String)=running.add(id)
    internal fun leave(id:String){running.remove(id)}
    fun pauseLocal(c:Context,id:String,lab:String){
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return
        if(row.optString("targetDerivative") in setOf("E01","E02")&&row.optString("localLab")==lab&&status(c,id)?.optString("state")!="complete")
            WorkManager.getInstance(c).cancelUniqueWork("nexus-artwork-packed-heldout-$id")
    }
    fun enqueue(c:Context,id:String,retryBlocked:Boolean=false,foreground:Boolean=false){
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return
        if(row.optString("targetDerivative") !in setOf("E01","E02")||row.optString("state")!="boundary"||
            row.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")!=true)return
        val old=status(c,id)?.optString("state")
        if(old=="complete"||old=="blocked"&&!retryBlocked)return
        val constraints=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
        if(!row.has("localLab"))constraints.setRequiredNetworkType(NetworkType.CONNECTED)
        else{
            val lab=row.getString("localLab");val profile=row.getString("targetDerivative")
            if(!NexusSelfTraining.localChildAllowed(c,profile,lab)||!NexusInitialVisualCourse.live(c,profile,lab))return
            val opening=NexusSelfTraining.workerOpening(c,profile,lab)?:return
            if(foreground&&opening.automatic)return
            constraints.setRequiresCharging(opening.automatic).setRequiresDeviceIdle(opening.automatic)
        }
        if(old=="blocked")save(c,id,"waiting","Continuing the same independent visual trial")
        val work=OneTimeWorkRequestBuilder<NexusArtworkPackedHeldoutTrialWorker>().setInputData(workDataOf("job" to id))
            .setConstraints(constraints.build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-artwork-packed-heldout-$id",if(foreground&&row.has("localLab"))ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,work)
    }
    private fun sha(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun checkedBytes(file:File,count:Int,expected:String,signal:CancellationSignal):ByteArray{
        signal.throwIfCanceled();require(file.isFile&&file.canonicalFile==file&&file.length()==count.toLong())
        return file.readBytes().also{require(it.size==count&&sha(it)==expected);signal.throwIfCanceled()}
    }
    private fun atomic(file:File,bytes:ByteArray){
        val target=AtomicFile(file);val out=target.startWrite()
        try{out.write(bytes);target.finishWrite(out)}catch(e:Throwable){target.failWrite(out);throw e}
    }
    private data class Grid(val w:Int,val h:Int,val head:String,val scale:Int,val channels:Int,val route:Set<String>,val packed:Boolean)
    private fun inspect(native:NativePackage,pin:NexusPrivateReviewSource.Binding,route:Set<String>,head:String?=null,allowBase:Boolean=false):Grid{
        val q=JSONObject().put("method","nativeCanvas").put("mode","inspect").put("expected",pin.revision)
            .put("artworkStudio",true).put("artworkPackedSpecialistCatalog",true).put("maximumWireBytes",4L*1024*1024)
        head?.let{q.put("artworkHead",it)}
        val row=JSONObject(native.request(q.toString()))
        val packed=row.optBoolean("artworkPackedTextureDetail")
        require(row.getString("revision")==pin.revision&&(packed||allowBase&&row.optBoolean("artworkTextureCodec")))
        val roster=row.optJSONObject("artworkPackedSpecialistCatalog")?.getJSONArray("declared")
        val available=if(roster==null)emptySet() else (0 until roster.length()).map{roster.getString(it)}.toSet()
        require(available.containsAll(route)){"The exact compared texture specialist is not supported on both editions"}
        return Grid(row.getInt("width"),row.getInt("height"),row.getString("artworkHead"),row.getInt("artworkTextureScale"),row.getInt("channels"),route,packed)
    }
    private data class Source(val key:String,val proof:JSONObject,val reference:ByteArray,val condition:ByteArray)
    @Suppress("DEPRECATION")
    private fun sample(c:Context,original:File,grid:Grid,sourceSha:String,signal:CancellationSignal):Pair<JSONObject,ByteArray>{
        val decoder=checkNotNull(BitmapRegionDecoder.newInstance(original.path,false))
        try{
            val w=decoder.width;val h=decoder.height;require(w>0&&h>0)
            val actualW=minOf(w,grid.w);val actualH=minOf(h,grid.h)
            val chooser=p.digest("$sourceSha/${grid.w}/${grid.h}/native-detail")
            val x=(chooser.take(15).toLong(16)%(w.toLong()-actualW+1)).toInt()
            val y=(chooser.substring(15,30).toLong(16)%(h.toLong()-actualH+1)).toInt()
            val data=ByteArray(Math.multiplyExact(Math.multiplyExact(grid.w,grid.h),4))
            val bitmap=checkNotNull(decoder.decodeRegion(Rect(x,y,x+actualW,y+actualH),BitmapFactory.Options().apply{inScaled=false;inPremultiplied=false}))
            try{
                require(bitmap.width==actualW&&bitmap.height==actualH)
                val row=IntArray(actualW)
                for(v in 0 until actualH){signal.throwIfCanceled();bitmap.getPixels(row,0,actualW,0,v,actualW,1)
                    for(u in 0 until actualW){val value=row[u];val at=(v*grid.w+u)*4
                        data[at]=(value shr 16).toByte();data[at+1]=(value shr 8).toByte();data[at+2]=value.toByte();data[at+3]=(value ushr 24).toByte()
                    }}
            }finally{bitmap.recycle()}
            return JSONObject().put("originalWidth",w).put("originalHeight",h).put("x",x).put("y",y).put("validWidth",actualW).put("validHeight",actualH) to data
        }finally{decoder.recycle()}
    }
    private fun overview(original:File,grid:Grid,signal:CancellationSignal):Pair<JSONObject,ByteArray>{
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false}
        BitmapFactory.decodeFile(original.path,bounds);val w=bounds.outWidth;val h=bounds.outHeight;require(w>0&&h>0)
        val (validW,validH)=NexusArtworkPackedHeldoutMetrics.fitOverview(w,h,grid.w,grid.h)
        val sample=Integer.highestOneBit(maxOf(1,w/validW,h/validH))
        val bitmap=checkNotNull(BitmapFactory.decodeFile(original.path,BitmapFactory.Options().apply{inScaled=false;inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888}))
        var projection:Bitmap?=null
        try{
            signal.throwIfCanceled()
            val observed=if(bitmap.width==validW&&bitmap.height==validH)bitmap else Bitmap.createScaledBitmap(bitmap,validW,validH,true).also{projection=it}
            val data=ByteArray(Math.multiplyExact(Math.multiplyExact(grid.w,grid.h),4));val row=IntArray(validW)
            for(y in 0 until validH){signal.throwIfCanceled();observed.getPixels(row,0,validW,0,y,validW,1)
                for(x in 0 until validW){val argb=row[x];val i=(y*grid.w+x)*4
                    data[i]=(argb shr 16).toByte();data[i+1]=(argb shr 8).toByte();data[i+2]=argb.toByte();data[i+3]=(argb ushr 24).toByte()}}
            return JSONObject().put("originalWidth",w).put("originalHeight",h).put("x",0).put("y",0)
                .put("validWidth",validW).put("validHeight",validH).put("wholeOriginalAspectPreserved",true)
                .put("nativeDecoderSample",sample) to data
        }finally{projection?.takeIf{it!==bitmap}?.recycle();bitmap.recycle()}
    }
    private fun streamSources(c:Context,g:NexusNativeAcquisition.Grant,grid:Grid,signal:CancellationSignal,partition:String,limit:Int?,neutral:Boolean,consume:(Source)->Unit){
        require(partition in setOf("sealed","development"))
        val binding=g.evaluationBindings.getJSONObject(partition).getJSONObject("artwork")
        val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId")
        val selection=binding.getString("selectionDigest")
        val record=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")));NexusNativePreparation.requireLiveConnection(c,record,true)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val observed=store.requireObservedAdmission(client,inventory,snapshot)
            require(observed.getString("digest")==selection&&observed.getString("revision")==binding.getString("snapshotRevision")&&
                observed.getLong("count")==binding.getLong("selectionCount")&&observed.getJSONObject("artworkPartition").getString("role")==partition)
            val count=binding.getLong("selectionCount");require(count>0)
            val start=p.digest("$selection/native-packed-heldout").take(15).toLong(16)%count
            val used=mutableSetOf<String>();var searched=0L
            while(searched<count&&(limit==null||used.size<limit)){
                signal.throwIfCanceled();val ordinal=if(searched<count-start)start+searched else searched-(count-start);searched++
                val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
                val originalSha=asset.getString("originalSha256");val size=asset.getLong("originalBytes")
                require(p.sha.matches(originalSha)&&size>0)
                if(!used.add(originalSha))continue
                // Both independent observation scales derive from the same
                // verified original, staged at most once in this iteration.
                // No file is staged when every exact derivative is retained.
                var temporary:File?=null
                fun staged():File{
                    temporary?.let{return it}
                    require(size<=NexusPhoneBudget.spendable(c.cacheDir))
                    var lease=store.snapshot(snapshot);if(lease.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30_000){lease=client.renew(lease);store.retain(lease)}
                    val tmp=File.createTempFile("packed-heldout-",".original",c.cacheDir).canonicalFile;temporary=tmp
                    client.original(lease,asset,"library_read",signal).use{original->
                        val digest=MessageDigest.getInstance("SHA-256");var received=0L
                        FileInputStream("/proc/self/fd/"+original.descriptor()).use{input->tmp.outputStream().use{output->
                            val block=ByteArray(128*1024)
                            while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;require(n>0&&n<=size-received);digest.update(block,0,n);output.write(block,0,n);received+=n}
                            output.fd.sync()
                        }}
                        require(received==size&&p.hex(digest.digest())==originalSha);original.checkLive()
                    }
                    return tmp
                }
                try{
                    var wholeFits=false
                    for(kind in if(neutral)listOf("detail","overview") else listOf("detail")){
                        if(kind=="overview"&&wholeFits)continue
                        val key=p.digest("$SCHEMA/$originalSha/$size/${grid.w}/${grid.h}/${grid.scale}"+(if(partition=="sealed")"" else "/$partition")+(if(neutral)"/public-valid-scale/2/$kind" else ""))
                        val dir=directory(c,key);val sourceFile=File(dir,"reference.rgba");val proofFile=AtomicFile(File(dir,"source.signed"))
                        val bytes=Math.multiplyExact(Math.multiplyExact(grid.w,grid.h),4)
                        val old=NexusPhoneReview.load(proofFile)
                        val (proof,ref)=if(old!=null){
                            require(old.getString("key")==key&&old.getString("originalSha256")==originalSha&&old.getLong("originalBytes")==size&&
                                old.getInt("gridWidth")==grid.w&&old.getInt("gridHeight")==grid.h&&old.getString("partition")==partition&&(!neutral||old.getString("sourceScale")==kind))
                            old to checkedBytes(sourceFile,bytes,old.getString("referenceSha256"),signal)
                        }else{
                            val (extent,data)=if(kind=="overview")overview(staged(),grid,signal)else sample(c,staged(),grid,originalSha,signal)
                            val proof=extent.put("schema",SCHEMA).put("key",key).put("partition",partition).put("selectionDigest",selection).put("ordinal",ordinal)
                                .put("originalSha256",originalSha).put("originalBytes",size).put("referenceSha256",sha(data)).put("gridWidth",grid.w).put("gridHeight",grid.h)
                            if(neutral)proof.put("sourceScale",kind)
                            atomic(sourceFile,data);NexusPhoneReview.save(proofFile,proof);proof to data
                        }
                        wholeFits=kind=="detail"&&proof.getInt("originalWidth")<=grid.w&&proof.getInt("originalHeight")<=grid.h
                        val conditionFile=File(dir,"condition.rgba");val conditionProof=AtomicFile(File(dir,"condition.signed"))
                        val validW=if(neutral)proof.getInt("validWidth")else grid.w;val validH=if(neutral)proof.getInt("validHeight")else grid.h
                        val cp=NexusPhoneReview.load(conditionProof)
                        val condition=if(cp!=null){
                            require(cp.getString("source")==proof.getString("referenceSha256")&&cp.getInt("scale")==grid.scale&&
                                (!neutral||cp.getInt("validWidth")==validW&&cp.getInt("validHeight")==validH))
                            checkedBytes(conditionFile,bytes,cp.getString("sha256"),signal)
                        }else NexusArtworkPackedHeldoutMetrics.condition(ref,grid.w,grid.h,grid.scale,validW,validH).also{data->
                            atomic(conditionFile,data);NexusPhoneReview.save(conditionProof,JSONObject().put("source",proof.getString("referenceSha256")).put("scale",grid.scale)
                                .put("sha256",sha(data)).also{if(neutral)it.put("validWidth",validW).put("validHeight",validH)})
                        }
                        val observedProof=p.copy(proof).put("retainedReferenceFromSelection",proof.getString("selectionDigest"))
                            .put("selectionDigest",selection).put("ordinal",ordinal).put("originalTransferRepeated",false).put("referenceCacheReused",old!=null)
                            .put("conditionSha256",sha(condition)).put("referenceFinePixelsSupplied",false)
                        if(neutral)observedProof.put("observedScales",JSONArray(if(wholeFits)listOf("detail","overview")else listOf(kind)))
                        consume(Source(key,observedProof,ref,condition))
                    }
                }finally{temporary?.delete()}
            }
            // Every retained selection remains live even when derivatives
            // are read directly from the independent local cache.
            NexusNativePreparation.requireLiveConnection(c,record,true)
        }}
    }
    private fun sources(c:Context,g:NexusNativeAcquisition.Grant,grid:Grid,signal:CancellationSignal,partition:String="sealed",limit:Int?=2):List<Source>{
        val out=mutableListOf<Source>();streamSources(c,g,grid,signal,partition,limit,false){out.add(it)};return out
    }
    private fun arm(c:Context,pin:NexusPrivateReviewSource.Binding,grid:Grid,source:Source,native:NativePackage,signal:CancellationSignal):JSONObject{
        val seed=p.digest("${source.key}/same-packed-enhancement")
        val scope=JSONObject().put("schema",SCHEMA).put("producer",pin.sha).put("revision",pin.revision).put("source",source.key)
            .put("condition",source.proof.getString("conditionSha256")).put("reference",source.proof.getString("referenceSha256"))
            .put("seed",seed).put("head",grid.head).put("channels",grid.channels).put("route",JSONArray(grid.route.sorted()))
            .also{if(!grid.packed)it.put("nativeBaseTextureCodec",true)}
        val key=p.digest(scope);val file=AtomicFile(File(directory(c,source.key),"$key.arm.signed"))
        NexusPhoneReview.load(file)?.let{cached->
            require(p.same(cached.getJSONObject("scope"),scope)&&p.sha.matches(cached.getString("rasterSha256")))
            return p.copy(cached).put("measurementCacheReused",true)
        }
        signal.throwIfCanceled()
        val q=JSONObject().put("method","nativeCanvas").put("mode","refine").put("expected",pin.revision)
            .put("artworkStudio",true).put("artworkHead",grid.head).put("maximumWireBytes",4L*1024*1024)
            .put("artworkPhase","enhancement").put("artworkCompositor","coverage-native/2").put("artworkTextureCodec",true)
            .also{if(grid.packed)it.put("artworkTexturePacked",true).put("artworkTextureSpecialists",JSONArray(grid.route.sorted()))}.put("width",grid.w).put("height",grid.h).put("x",0).put("y",0)
            .put("seed",seed).put("instruction","Refine the coarse original artwork.").put("knowledge",JSONArray()).put("rgba",p.hex(source.condition))
        val r=JSONObject(native.request(q.toString()))
        require(r.getString("revision")==pin.revision&&r.getString("artworkHead")==grid.head&&r.getInt("width")==grid.w&&r.getInt("height")==grid.h&&
            r.getBoolean("artworkTextureCodec")&&r.optBoolean("artworkTexturePacked")==grid.packed&&r.getInt("artworkSteps")==0)
        if(grid.packed){val route=r.getJSONObject("artworkTextureSpecialistRouting");val active=route.getJSONArray("active")
            require(route.getString("schema")=="asterion.explicit-specialist-route/1"&&(0 until active.length()).map{active.getString(it)}.toSet()==grid.route)}
        val hex=r.getString("rgba");require(hex.length==source.reference.size*2)
        val output=ByteArray(source.reference.size){i->hex.substring(i*2,i*2+2).toInt(16).toByte()}
        val metrics=NexusArtworkPackedHeldoutMetrics.measure(source.reference,output,grid.w,grid.h,source.proof.getInt("validWidth"),source.proof.getInt("validHeight"),signal::throwIfCanceled)
        return JSONObject().put("scope",scope).put("metrics",metrics).put("rasterSha256",sha(output)).put("measurementCacheReused",false).also{NexusPhoneReview.save(file,it)}
    }
    /** A first acquired visualization has no trained incumbent. Evaluate
     * the real signed native reconstruction, without fine target pixels,
     * against an independent area-reduced baseline on all public held works.
     * This tests only a local reconstruction capability; an artistic, semantic
     * or canonical identity qualification cannot be inferred. */
    private fun neutral(c:Context,id:String,row:JSONObject,g:NexusNativeAcquisition.Grant,signal:CancellationSignal){
        val stored=NexusArtworkTrainingSetup.stored(c,android.net.Uri.parse(row.getString("grantUri")).pathSegments.first())
        val identity=stored.getJSONObject("identity")
        require(identity.getString("neutralVisualCorpus")==NexusNeutralVisualDataset.SHA&&identity.getString("lab")==row.getString("localLab"))
        val opener=NexusArtworkPrivateReview.open(c,id,signal)
        val local=NexusSelfTraining.status(c,g.sourceProfile)
        val compact=local?.takeIf{it.optString("id")==row.getString("localLab")}?.optJSONObject("learnedVisualPrior")?.takeIf{
            it.optBoolean("finished")&&it.optBoolean("qualified")&&it.optJSONObject("identity")?.optString("corpus")==NexusNeutralVisualDataset.SHA&&
                it.optJSONObject("identity")?.optString("profile")==g.sourceProfile&&
                it.optJSONObject("identity")?.optString("population")==local.optJSONObject("neutralVisualPopulation")?.let(p::digest)}
        val learnedPrior=compact?.optJSONObject("model")?.let{NexusLearnedVisualPrior.Model.open(it)}
        save(c,id,"running","Testing the acquired native visual reconstruction on independent public originals")
        val observed=NexusArtworkPrivateReview.read(c,opener,signal){native->
            val grid=inspect(native,opener.pin,emptySet(),allowBase=true)
            val rows=JSONArray();val admission=NexusArtworkPackedHeldoutMetrics.IndependentAdmission()
            val populations=linkedMapOf<String,String>();val scales=linkedMapOf<String,MutableSet<String>>()
            for(partition in listOf("development","sealed"))streamSources(c,g,grid,signal,partition,limit=null,neutral=true){source->
                signal.throwIfCanceled();val original=source.proof.getString("originalSha256")
                require(populations.putIfAbsent(original,partition).let{it==null||it==partition})
                val covered=scales.getOrPut(original){mutableSetOf()};val observedScales=source.proof.getJSONArray("observedScales")
                for(i in 0 until observedScales.length())require(covered.add(observedScales.getString(i)))
                val baseline=NexusArtworkPackedHeldoutMetrics.measure(source.reference,source.condition,grid.w,grid.h,
                    source.proof.getInt("validWidth"),source.proof.getInt("validHeight"),signal::throwIfCanceled)
                val after=arm(c,opener.pin,grid,source,native,signal)
                val comparison=NexusArtworkPackedHeldoutMetrics.compare(baseline,after.getJSONObject("metrics"))
                val evidence=JSONObject().put("source",source.proof).put("before",baseline).put("after",after).put("change",comparison)
                if(learnedPrior!=null){
                    val roster=compact.getJSONObject("identity").getJSONArray("roster")
                    require((0 until roster.length()).any{i->val member=roster.getJSONObject(i)
                        member.getString("sha256")==original&&member.getString("role")==partition})
                    // Evaluate a separately fitted source-family-disjoint
                    // local prior as additional independent evidence, not a
                    // substitute for the signed native decoder or its gate.
                    val w=source.proof.getInt("validWidth");val h=source.proof.getInt("validHeight")
                    val exact=ByteArray(Math.multiplyExact(Math.multiplyExact(w,h),4))
                    for(y in 0 until h){signal.throwIfCanceled();source.reference.copyInto(exact,y*w*4,y*grid.w*4,(y*grid.w+w)*4)}
                    val observed=NexusLearnedVisualPrior.evaluate(exact,w,h,learnedPrior,signal::throwIfCanceled)
                    evidence.put("learnedLocalPriorIndependentDiagnostic",observed.wire()).put("learnedLocalPriorModelDigest",p.digest(learnedPrior.wire()))
                }
                rows.put(evidence);admission.include(comparison)
            }
            require(populations.values.toSet()==setOf("development","sealed")&&scales.values.all{it==setOf("overview","detail")})
            JSONObject().put("schema","nexus.initial-public-visual-observation/1").put("candidate",opener.pin.sha).put("revision",opener.pin.revision)
                .put("corpusSha256",NexusNeutralVisualDataset.SHA).put("observations",rows).put("nativePackedTexture",grid.packed)
                .put("wholeCompositionAndNativeDetail",true).put("distinctHeldOriginals",populations.size)
                .put("localReconstructionNonRegression",admission.qualified()).put("baseline","area-reduced-bilinear-valid-original/2")
                .put("generalArtisticQualityEstablished",false).put("semanticIdentityEstablished",false).put("activationAuthorized",false)
        }
        NexusArtworkPrivateReview.requireSame(c,opener,signal)
        save(c,id,"complete",if(observed.getBoolean("localReconstructionNonRegression"))"Independent public-image reconstruction improved; general artistic quality remains unqualified."
            else "Independent public-image reconstruction did not establish a clear gain without regression across both observation scales and all held works. Candidate retained privately.",observed)
    }

    fun run(c:Context,id:String,signal:CancellationSignal){
        if(status(c,id)?.optString("state")=="complete")return
        try{
            val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,id));val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
            if(row.has("localLab")&&g.sourceProfile in setOf("E01","E02")){neutral(c,id,row,g,signal);return}
            if(g.configuration.optJSONObject("artworkLocalizedReplay")?.optString("focus")!=FOCUS){
                save(c,id,"complete","This is not a packed corrective course; ordinary independent qualification remains required.");return
            }
            val opening=NexusArtworkPrivateReview.open(c,id,signal)
            var priorOpening:NexusArtworkPrivateReview.Opening?=null
            val incumbent=try{NexusOrdinaryVisualEdition.open(c,opening.pin.profile,signal)}catch(e:NexusOrdinaryVisualEdition.Unavailable){
                if(!e.missing)throw e
                val parent=g.request.getJSONObject("incrementalParent")
                val previous=NexusNativeAcquisitionJobs.records(c).firstOrNull{r->
                    val b=r.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optJSONObject("binding")
                    r.optString("targetDerivative")==opening.pin.profile&&b!=null&&b.optString("job")==parent.getString("job")&&b.optString("requestDigest")==parent.getString("requestDigest")
                }
                if(previous==null){save(c,id,"complete","No approved or exact numerical predecessor is available for independent detail comparison.");return}
                NexusArtworkPrivateReview.open(c,previous.getString("id"),signal).also{priorOpening=it}.pin
            }
            val active=row.getJSONObject("receipt").getJSONObject("progress").optJSONObject("specialistCapacity")?.optJSONObject("actualTeachingRoutes")?.optJSONObject("codec")?.optJSONArray("active")
            val route=if(active==null)emptySet()else(0 until active.length()).map{active.getString(it)}.toSet()
            save(c,id,"running","Reopening the same measured detail operation on both editions")
            // Open each exact file once. Complete source measurement and
            // cached incumbent comparison before the candidate's session.
            val (grid,sources,before)=NexusVisualKnowledge.readArtwork(c,incumbent,signal,priorOpening){native->
                val grid=inspect(native,incumbent,route)
                val sources=sources(c,g,grid,signal)
                Triple(grid,sources,if(sources.size<2)emptyList()else sources.map{arm(c,incumbent,grid,it,native,signal)})
            }
            if(sources.size<2){save(c,id,"complete","Two independent sealed originals are unavailable. The incumbent remains unchanged.");return}
            val after=NexusArtworkPrivateReview.read(c,opening,signal){native->
                val candidate=inspect(native,opening.pin,route,grid.head)
                if(candidate!=grid)null else sources.map{arm(c,opening.pin,grid,it,native,signal)}
            }
            if(after==null){save(c,id,"complete","The exact native detail conditions differ. The incumbent remains unchanged.");return}
            val observations=JSONArray();var improved=true
            for(i in sources.indices){
                val comparison=NexusArtworkPackedHeldoutMetrics.compare(before[i].getJSONObject("metrics"),after[i].getJSONObject("metrics"))
                improved=improved&&comparison.getBoolean("clearlyBetter")
                observations.put(JSONObject().put("source",sources[i].proof).put("before",before[i]).put("after",after[i]).put("change",comparison))
            }
            // Revalidate the actual operational producer, not a stale UI
            // label. A concurrent voluntary activation stays untouched.
            val same=priorOpening?.let{previous->NexusArtworkPrivateReview.requireSame(c,previous,signal);true}
                ?: (NexusOrdinaryVisualEdition.open(c,opening.pin.profile,signal)==incumbent)
            val proof=JSONObject().put("schema",SCHEMA).put("candidate",opening.pin.sha).put("incumbent",incumbent.sha).put("incumbentApproved",priorOpening==null)
                .put("observations",observations).put("sameSourceSeedRouteAndNativeGrid",true).put("localDetailClearlyImproved",improved&&same)
                .put("incumbentUnchanged",true).put("semanticIdentityEstablished",false).put("generalArtisticQualityEstablished",false).put("activationAuthorized",false)
            if(improved&&same&&priorOpening==null){
                // Full private progression is consequential enough to run
                // only after independent local improvement. Its original
                // incumbent render and fixed source evaluator are retained.
                save(c,id,"running","Independent detail improved. Checking one matching prior full creation.",proof)
                var lastFullUpdate=0L
                val full=try{NexusArtworkMatchedFullReview.run(c,id,opening,incumbent,signal){message->
                    val now=android.os.SystemClock.elapsedRealtime();if(now-lastFullUpdate>=1500L){lastFullUpdate=now;save(c,id,"running",message,proof)}
                }}
                catch(e:android.os.OperationCanceledException){throw e}
                catch(e:Exception){signal.throwIfCanceled();if(NexusGeometryHeldoutTrial.retryable(e))throw e
                    JSONObject().put("state","inconclusive").put("reason",e.message?:"Matched full creation unavailable")}
                proof.put("matchedFullCreation",full)
                val clearer=full.optBoolean("clearMeasuredPreservationGain")
                save(c,id,"complete",if(clearer)"Independent detail and matched full-frame preservation improved. Artistic approval still required."
                    else "Independent detail improved; full-frame preservation is not established. The operational edition remains unchanged.",proof)
            }else save(c,id,"complete",if(improved&&same)"Independent matched detail improved without measured regression; full artistic qualification remains required." else "No clear matched detail improvement. The operational edition remains unchanged.",proof)
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(e:Exception){if(signal.isCanceled)throw android.os.OperationCanceledException()
            if(NexusGeometryHeldoutTrial.retryable(e))throw e
            save(c,id,"blocked","Independent matched detail review unavailable: "+(e.message?:"source unavailable"))
        }
    }
}
class NexusArtworkPackedHeldoutTrialWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("job")?:return Result.failure()
        val c=applicationContext
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return Result.failure()
        val local=row.has("localLab");val profile=row.optString("targetDerivative");val lab=row.optString("localLab")
        val opening=if(local)NexusSelfTraining.workerOpening(c,profile,lab)else null
        if(local&&(opening==null||opening.owner?.permits(c)==false||!NexusInitialVisualCourse.live(c,profile,lab)))return Result.success()
        if(opening?.automatic==true&&!NexusInitiativePower.intensiveReady(c))return Result.retry()
        if(!NexusArtworkPackedHeldoutTrial.enter(id))return Result.retry()
        val power=if(opening?.automatic==true)NexusInitiativePower.watch(c,signal)else null
        return try{
            val channel="nexus-artwork-packed-qualification"
            val manager=c.getSystemService(NotificationManager::class.java);manager.createNotificationChannel(NotificationChannel(channel,"Artwork review",NotificationManager.IMPORTANCE_LOW))
            val note=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_menu_gallery).setContentTitle("Asterion Artwork").setContentText("Comparing independent detail quality").setOngoing(true).build()
            setForegroundAsync(ForegroundInfo(maxOf(1,id.take(7).toInt(16)),note,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get()
            NexusBackgroundLearningDemand.observe(c,signal).use{NexusArtworkPackedHeldoutTrial.run(c,id,signal)};Result.success()
        }catch(e:android.os.OperationCanceledException){
            if(local&&(!NexusSelfTraining.localChildAllowed(c,profile,lab)||!NexusInitialVisualCourse.live(c,profile,lab)))Result.success()else Result.retry()
        }catch(e:Exception){if(NexusGeometryHeldoutTrial.retryable(e))Result.retry()else Result.failure()}
        finally{power?.close();NexusArtworkPackedHeldoutTrial.leave(id)}
    }
}
