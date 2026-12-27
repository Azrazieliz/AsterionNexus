package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.InflaterInputStream

/** Independent, read-only evaluation of the accepted codec's actual frozen
 * subject localizer. Review metadata chooses original-resolution windows;
 * only the native evaluator measures their reviewed cells and calibration. */
internal object NexusArtworkLocalizerEvaluation {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.artwork-localizer-evaluation/1"
    private const val RESPONSE="asterion.artwork-identity-localizer-readonly-evaluation/1"
    private val mimes=setOf("image/png","image/jpeg","image/webp","image/gif","image/tiff","image/bmp","image/x-ms-bmp")
    private val roles=listOf("development","sealed")

    private data class Grid(val width:Int,val height:Int,val latentWidth:Int,val latentHeight:Int,val head:String,val codec:String,val features:Int)
    private fun memberStrings(rows:JSONArray)= (0 until rows.length()).map(rows::getString).toSet()
    private fun identityRoster(asset:JSONObject):Set<String> = buildSet{
        val associations=asset.getJSONArray("canonicalAssociations")
        for(i in 0 until associations.length()){
            val row=associations.getJSONObject(i)
            if(row.optString("scope")=="image"&&row.optString("sourceTable")=="fusion_image_characters"){
                row.optJSONObject("record")?.optString("character_id")?.takeIf{it.isNotBlank()}?.let(::add)
            }
        }
        val observations=asset.getJSONArray("observations")
        for(i in 0 until observations.length()){
            val row=observations.getJSONObject(i)
            val record=row.optJSONObject("record")?:continue
            if(row.optString("scope")=="image"&&row.optString("sourceTable")=="fusion_image_subjects"&&
                record.optString("status") in setOf("resolved","confirmed")){
                record.optString("resolved_character_id").takeIf{it.isNotBlank()}?.let(::add)
            }
        }
    }

    /** Select a genuinely supported original pixel (weighted median) from
     * the authenticated compressed run roster. Never invent a bbox or infer
     * unreviewed background to be a negative. Native independently decodes
     * the complete support and checks full visible latent cells. */
    internal fun reviewedOrigin(support:JSONObject,gridWidth:Int,gridHeight:Int,
                                check:()->Unit):Pair<JSONArray,Long>? {
        require(gridWidth>0&&gridHeight>0)
        if(support.optString("schema")!=NexusReviewedVisualRegion.SCHEMA||
            support.optString("encoding")!=NexusReviewedVisualRegion.ENCODING||
            !support.optBoolean("actualOriginalSupport")||support.optBoolean("claimsCanonicalTruth",true))return null
        val extent=support.getJSONArray("sourceExtent")
        require(extent.length()==2)
        val h=extent.getLong(0);val w=extent.getLong(1)
        require(h in 1..Int.MAX_VALUE.toLong()&&w in 1..Int.MAX_VALUE.toLong())
        val area=Math.multiplyExact(h,w)
        val count=support.getLong("sourcePixelCount");val runs=support.getLong("runCount")
        require(count in 1..area&&runs in 1..count)
        val hash=support.getString("runDigest");val wire=support.getString("runsZlibHex")
        require(p.sha.matches(hash)&&wire.isNotEmpty()&&wire.length%2==0&&wire.all{it in "0123456789abcdef"})
        val raw=ByteArray(wire.length/2){i->((wire[2*i].digitToInt(16) shl 4) or wire[2*i+1].digitToInt(16)).toByte()}
        val digest=MessageDigest.getInstance("SHA-256")
        var previous=0L;var observed=0L;var chosen=-1L
        val midpoint=count/2
        InflaterInputStream(ByteArrayInputStream(raw)).use{input->
            fun varint():Long{
                var n=0L
                for(i in 0..8){
                    val byte=input.read();require(byte>=0){"Incomplete reviewed original support"}
                    digest.update(byte.toByte());val payload=byte and 127
                    n=n or (payload.toLong() shl (7*i))
                    if(byte and 128==0){require(i==0||payload!=0);return n}
                }
                error("Reviewed original support coordinate overflow")
            }
            var index=0L
            while(index<runs){
                check();val start=Math.addExact(previous,varint());val length=varint()
                val end=Math.addExact(start,length)
                require(length>0&&end<=area)
                val next=Math.addExact(observed,length);require(next<=count)
                if(chosen<0&&midpoint in observed until next)chosen=start+midpoint-observed
                observed=next;previous=end;index++
            }
            require(input.read()==-1&&observed==count&&p.hex(digest.digest())==hash&&chosen>=0)
        }
        val x=chosen%w;val y=chosen/w
        val ox=(x-gridWidth/2L).coerceIn(0L,(w-gridWidth).coerceAtLeast(0))
        val oy=(y-gridHeight/2L).coerceIn(0L,(h-gridHeight).coerceAtLeast(0))
        return JSONArray(listOf(ox,oy)) to maxOf(area,Math.multiplyExact(gridWidth.toLong(),gridHeight.toLong()))
    }

    private fun verifyAdmission(c:Context,client:NexusCorpusClient,store:NexusCorpusStore,binding:JSONObject,role:String,s:CancellationSignal){
        s.throwIfCanceled()
        val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId")
        val preparation=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")))
        NexusNativePreparation.requireLiveConnection(c,preparation,true,expectedInventoryId=inventory)
        val observed=store.requireObservedAdmission(client,inventory,snapshot)
        require(observed.getString("digest")==binding.getString("selectionDigest")&&
            observed.getString("revision")==binding.getString("snapshotRevision")&&observed.getLong("count")==binding.getLong("selectionCount")&&
            observed.getJSONObject("artworkPartition").getString("role")==role)
    }
    private fun inspect(c:Context,native:NativePackage,pin:NexusPrivateReviewSource.Binding,codec:String,features:Int,s:CancellationSignal):Grid?{
        fun head(label:String?):Grid?{
            s.throwIfCanceled()
            val q=JSONObject().put("method","nativeCanvas").put("mode","inspect").put("expected",pin.revision)
                .put("artworkStudio",true).put("artworkSubjectLocalizer",true)
            label?.let{q.put("artworkHead",it)}
            val r=JSONObject(native.request(q.toString()))
            require(r.getString("revision")==pin.revision)
            val local=r.optJSONObject("artworkSubjectLocalizer")?:return null
            if(local.getString("codec")!=codec)return null
            val latent=r.getJSONArray("latent");require(latent.length()==2)
            return Grid(r.getInt("width"),r.getInt("height"),latent.getInt(0),latent.getInt(1),r.getString("artworkHead"),codec,features)
                .also{require(it.width>0&&it.height>0&&it.latentWidth>0&&it.latentHeight>0&&it.features>0)}
        }
        head(null)?.let{return it}
        // The preferred display head need not match the exact construction
        // fit. Discover only actual signed export names; no guessed labels.
        val edition=NexusIntegratedExecutables.retained(c,pin)
        val manifest=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
            .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",edition.manifest).toString()))
        require(manifest.getBoolean("complete")&&manifest.getString("revision")==pin.revision&&manifest.getString("profile")==pin.profile)
        val labels=manifest.getJSONObject("exports").keys().asSequence()
            .filter{it.startsWith("owned/")&&it.endsWith("/flow-source")}
            .map{it.removePrefix("owned/").removeSuffix("/flow-source")}.sorted().toList()
        for(label in labels){
            s.throwIfCanceled()
            val candidate=try{head(label)}catch(e:java.io.IOException){
                s.throwIfCanceled()
                if(generateSequence<Throwable>(e){it.cause}.any{it.message?.contains("E_RESOURCE_EXHAUSTED:")==true})continue
                throw e
            }
            if(candidate!=null)return candidate
        }
        return null
    }
    private fun assetWindow(asset:JSONObject,grid:Grid,queries:Set<String>,s:CancellationSignal):List<JSONObject>{
        if(asset.optJSONObject("metadata")?.optString("knowledgeStatus")!="exact-source-and-digest-bound"||
            asset.optString("mime") !in mimes)return emptyList()
        val original=asset.getString("originalSha256");require(p.sha.matches(original))
        val ids=identityRoster(asset)
        val rows=asset.getJSONArray("observations")
        val output=mutableListOf<JSONObject>();val used=mutableSetOf<String>()
        // The native evaluator declines mixed reviewed authority. Avoid
        // opening those originals at all, and never choose an outcome based
        // on the model's performance.
        val authorities=(0 until rows.length()).mapNotNull{i->
            rows.optJSONObject(i)?.takeIf{it.optString("scope")=="reviewed-region"&&it.optString("sourceTable")=="fusion_e08_region_teaching"}
                ?.optJSONObject("record")?.let{p.canonical(JSONArray(listOf(it.opt("edition"),it.opt("authority"))))}
        }.toSet()
        if(authorities.size>1)return emptyList()
        for(i in 0 until rows.length()){
            s.throwIfCanceled()
            val row=rows.getJSONObject(i)
            if(row.optString("scope")!="reviewed-region"||row.optString("sourceTable")!="fusion_e08_region_teaching")continue
            val record=row.optJSONObject("record")?:continue
            val id=record.optString("term")
            if(id !in ids||record.optInt("positive")!=1||record.optString("scope")!="subject"||
                record.optString("source_sha")!=original||!p.sha.matches(record.optString("proof")))continue
            val support=record.optJSONObject("source_support_json")?:continue
            if(support.optString("sourceSha256")!=original||support.optString("aperture")!=record.optString("aperture"))continue
            val (origin,maximum)=reviewedOrigin(support,grid.width,grid.height,s::throwIfCanceled)?:continue
            val className=if(id in queries)"selected" else "known-other"
            if(!used.add("$id:$origin"))continue
            output+=JSONObject().put("identity",id).put("class",className).put("origin",origin)
                .put("maximumPixels",maximum).put("reviewDigest",support.getString("runDigest"))
        }
        return output
    }
    private fun choose(c:Context,client:NexusCorpusClient,store:NexusCorpusStore,binding:JSONObject,role:String,
                       grid:Grid,queries:Set<String>,excluded:Set<String>,g:NexusNativeAcquisition.Grant,
                       s:CancellationSignal):JSONArray?{
        verifyAdmission(c,client,store,binding,role,s)
        val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId")
        val count=binding.getLong("selectionCount")
        val start=p.digest(binding.getString("selectionDigest")+"/reviewed-localizer/"+grid.codec+"/"+role).take(15).toLong(16)%count
        val selected=linkedMapOf<String,JSONObject>()
        val originals=mutableMapOf<String,String>()
        // One independently reviewed source window per covered query and
        // known-other class. The roster expands with the learned query bank,
        // never a hard two-image cap. Reserve actual latent/receipt memory
        // and original transfer/storage from the available operation grant.
        val producerBudget=minOf(NexusResidentBudget.unclaimed(c),g.trust.resources.getLong("memory_bytes"))
        val availableDisk=minOf(g.trust.maximumStoreBytes,NexusPhoneBudget.spendable(c.cacheDir),g.trust.resources.getLong("read_bytes"))
        val perCourse=Math.addExact(Math.multiplyExact(Math.multiplyExact(grid.latentWidth.toLong(),grid.latentHeight.toLong()),
            Math.addExact(Math.multiplyExact(grid.features.toLong(),32L),128L)),65536L)
        val courseCapacity=producerBudget/4/perCourse
        if(courseCapacity<=0||availableDisk<=0)return null
        var searched=0L;var bytes=0L
        fun cohortComplete()=selected.containsKey("known-other")&&queries.all{selected.containsKey("selected:$it")}
        while(searched<count&&!cohortComplete()&&selected.size.toLong()<courseCapacity){
            s.throwIfCanceled()
            val ordinal=if(searched<count-start)start+searched else searched-(count-start);searched++
            val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
            val original=asset.getString("originalSha256");val extent=asset.getLong("originalBytes")
            val id=asset.getString("assetId")
            if(original in excluded||extent<=0||extent>g.trust.resources.getLong("read_bytes")||
                originals[original]?.let{it!=id}==true)continue
            val projected=assetWindow(asset,grid,queries,s)
            for(window in projected){
                val className=window.getString("class")
                val key=if(className=="selected")"selected:"+window.getString("identity") else className
                if(key in selected||selected.size.toLong()>=courseCapacity||window.getLong("maximumPixels")>g.trust.resources.getLong("work"))continue
                // A positive-only roster must never consume the independent
                // known-other slot. After both observed categories exist,
                // extend the roster with additional query identities.
                if(className=="selected"&&!selected.containsKey("known-other")&&selected.keys.any{it.startsWith("selected:")})continue
                // Source retention is bounded by actual available storage,
                // while native independently meters work and pixel memory.
                val extra=if(original in originals)0L else extent
                if(extra>availableDisk-bytes||producerBudget<=0)continue
                window.put("ordinal",ordinal).put("assetId",asset.getString("assetId"))
                    .put("assetRevision",asset.getString("assetRevision")).put("metadataRevision",asset.getString("metadataRevision"))
                    .put("originalSha256",original).put("originalBytes",extent).put("mime",asset.getString("mime"))
                selected[key]=window
                if(extra>0){originals[original]=id;bytes+=extra}
            }
        }
        if(selected.keys.none{it.startsWith("selected:")}||!selected.containsKey("known-other"))return null
        // A source may support both classes in exactly the same window.
        return JSONArray(selected.values.distinctBy{it.getString("originalSha256")+":"+it.getJSONArray("origin")})
    }
    private fun stage(c:Context,native:NativePackage,pin:NexusPrivateReviewSource.Binding,g:NexusNativeAcquisition.Grant,
                      binding:JSONObject,role:String,grid:Grid,windows:JSONArray,queries:Set<String>,
                      receipt:String,calibration:String?,s:CancellationSignal):String?{
        return NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use stageStore@{store->
            verifyAdmission(c,client,store,binding,role,s)
            var lease=store.snapshot(binding.getString("snapshotId"))
            if(lease.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30_000){lease=client.renew(lease);store.retain(lease)}
            require(lease.getString("id")==binding.getString("snapshotId")&&lease.getString("revision")==binding.getString("snapshotRevision"))
            val inputs=linkedMapOf<String,JSONObject>()
            val importedAssetBySha=mutableMapOf<String,String>()
            val entries=JSONArray()
            try{
                for(i in 0 until windows.length()){
                    s.throwIfCanceled()
                    val row=windows.getJSONObject(i);val sha=row.getString("originalSha256")
                    val id=row.getString("assetId")
                    val existing=importedAssetBySha.putIfAbsent(sha,id);require(existing==null||existing==id)
                    val asset=store.selectedAssets(binding.getString("inventoryId"),binding.getString("snapshotId"),row.getLong("ordinal"),1).getJSONObject(0)
                    require(listOf("assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime").all{p.canonical(asset.get(it))==p.canonical(row.get(it))})
                    require(assetWindow(asset,grid,queries,s).any{p.canonical(it.getJSONArray("origin"))==p.canonical(row.getJSONArray("origin"))&&
                        it.getLong("maximumPixels")==row.getLong("maximumPixels")&&it.getString("reviewDigest")==row.getString("reviewDigest")})
                    val input=inputs[sha]?:run{
                        val bytes=row.getLong("originalBytes")
                        val maximum=minOf(g.trust.maximumStoreBytes,g.trust.resources.getLong("read_bytes"),NexusPhoneBudget.spendable(c.cacheDir))
                        if(bytes>maximum)throw NexusResidentBudget.MemoryPressure()
                        if(lease.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30_000){lease=client.renew(lease);store.retain(lease)}
                        val observed=NexusEmbeddedCorpus(c).captureOriginal(native,lease,row.getString("assetId"),"library_read",bytes,s)
                        s.setOnCancelListener(native::cancel)
                        require(observed.getString("sha256")==sha&&observed.getLong("size")==bytes&&observed.getString("mime")==row.getString("mime")&&
                            observed.getString("state")=="observed_input"&&observed.getBoolean("receiverUnchanged"))
                        inputs[sha]=observed;observed
                    }
                    entries.put(JSONObject().put("input",input).put("origin",row.getJSONArray("origin"))
                        .put("snapshotId",binding.getString("snapshotId")).put("snapshotRevision",binding.getString("snapshotRevision"))
                        .put("maximumPixels",row.getLong("maximumPixels")).put("ordinal",row.getLong("ordinal")))
                }
                s.throwIfCanceled();require(NexusIntegratedExecutables.acceptedCorpusHead(c,pin.profile)==pin)
                val request=JSONObject().put("method","nativeCanvas").put("mode","artworkSubjectLocalizerEvaluate")
                    .put("stage",role).put("artworkStudio",true).put("artworkHead",grid.head).put("expected",pin.revision)
                    .put("frozenReceipt",receipt).put("sources",entries)
                calibration?.let{request.put("calibration",it)}
                val reply=try{JSONObject(native.request(request.toString()))}
                catch(e:java.io.IOException){
                    s.throwIfCanceled()
                    if(generateSequence<Throwable>(e){it.cause}.any{it.message?.contains("E_INCONCLUSIVE:")==true})return@stageStore null
                    throw e
                }
                require(reply.getString("schema")==RESPONSE&&reply.getString("producerRevision")==pin.revision&&
                    reply.getString("artworkHead")==grid.head&&reply.getString("codec")==grid.codec&&reply.getString("stage")==role&&
                    !reply.getBoolean("optimizerExecuted")&&!reply.getBoolean("canonicalWrite")&&!reply.getBoolean("accepted"))
                verifyAdmission(c,client,store,binding,role,s)
                if(reply.isNull("artifactJson"))null else{
                    val raw=reply.getString("artifactJson");val artifact=JSONObject(raw)
                    require(artifact.getString("codec")==grid.codec&&p.sha.matches(artifact.getString("digest"))&&reply.getLong("sourceCount")>0)
                    raw
                }
            }finally{
                // All handles were consumed in one exact evaluation call;
                // release only afterwards (release invalidates query handles).
                for(input in inputs.values)runCatching{
                    native.request(JSONObject().put("method","nativeReleaseInput").put("namespace",input.getString("namespace"))
                        .put("revision",input.getString("revision")).toString())
                }
            }
        }}
    }

    @Synchronized fun evaluate(c:Context,pin:NexusPrivateReviewSource.Binding,g:NexusNativeAcquisition.Grant,
                               frozenReceipt:String,s:CancellationSignal):String?{
        require(pin.kind=="integrated"&&pin.profile in setOf("E01","E02")&&g.sourceProfile==pin.profile)
        require(NexusIntegratedExecutables.acceptedCorpusHead(c,pin.profile)==pin)
        val receipt=JSONObject(frozenReceipt)
        require(receipt.getString("schema")=="asterion.artwork-identity-localizer-construction-fit/1"&&
            receipt.getString("derivative")==pin.profile&&!receipt.getBoolean("accepted")&&!receipt.getBoolean("evaluationAccessed"))
        val frozen=receipt.optJSONObject("frozen")?:return null
        val codec=frozen.getString("codec")
        require(p.sha.matches(codec))
        val roster=frozen.getJSONArray("queries")
        val features=frozen.getJSONObject("head").getInt("width")
        val queries=(0 until roster.length()).map{roster.getJSONObject(it).getString("identity")}.toSet()
        if(queries.size<2)return null
        val parts=frozen.getJSONArray("sourcePartitions");require(parts.length()==2)
        val training=(0 until parts.length()).flatMap{
            memberStrings(parts.getJSONObject(it).getJSONArray("originals"))
        }.toSet()
        val bindings=JSONObject()
        for(role in roles){
            val binding=g.evaluationBindings.optJSONObject(role)?.optJSONObject("artwork")?:return null
            bindings.put(role,binding)
        }
        val scope=JSONObject().put("schema",SCHEMA).put("producer",pin.sha).put("revision",pin.revision)
            .put("fitSha256",p.digest(frozenReceipt)).put("bindings",bindings)
        val directory=File(c.noBackupFilesDir.canonicalFile,"nexus-artwork-localizer-evaluation").also{
            require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
        }
        val journal=AtomicFile(File(directory,p.digest(scope)+".signed"))
        val limit=NexusJournalWire.residentLimit(8)
        fun save(row:JSONObject)=NexusPhoneReview.save(journal,row,limit)
        val retained=NexusPhoneReview.load(journal,limit.toLong(),true)
        if(retained!=null)require(p.same(retained.getJSONObject("scope"),scope))
        val state=retained?:JSONObject().put("scope",scope)
        // A retained completed comparison never bypasses the current exact
        // source admission/connection checks. No original reread needed.
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            for(role in roles)verifyAdmission(c,client,store,bindings.getJSONObject(role),role,s)
        }}
        if(state.optBoolean("inconclusive"))return null
        return NexusVisualKnowledge.read(c,pin,s){native->
            val grid=inspect(c,native,pin,codec,features,s)?:return@read null
            val gridWire=JSONObject().put("head",grid.head).put("width",grid.width).put("height",grid.height).put("codec",codec)
                .put("latentWidth",grid.latentWidth).put("latentHeight",grid.latentHeight).put("features",features)
            if(state.has("grid"))require(p.same(state.getJSONObject("grid"),gridWire))else state.put("grid",gridWire)
            val plans=state.optJSONObject("plans")?:run{
                NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
                    val development=choose(c,client,store,bindings.getJSONObject("development"),"development",grid,queries,training,g,s)
                        ?:return@read null
                    val dev=(0 until development.length()).map{development.getJSONObject(it).getString("originalSha256")}.toSet()
                    val sealed=choose(c,client,store,bindings.getJSONObject("sealed"),"sealed",grid,queries,training+dev,g,s)
                        ?:return@read null
                    JSONObject().put("development",development).put("sealed",sealed)
                }}.also{state.put("plans",it);save(state)}
            }
            val calibration=state.optString("calibrationJson").takeIf{it.isNotBlank()}?:run{
                val raw=stage(c,native,pin,g,bindings.getJSONObject("development"),"development",grid,plans.getJSONArray("development"),queries,
                    frozenReceipt,null,s)?:run{state.put("inconclusive",true).put("inconclusiveStage","development");save(state);return@read null}
                val actual=JSONObject(raw);require(actual.getString("schema")=="asterion.artwork-identity-localizer-calibrated-fit/1"&&
                    actual.getString("frozenDigest")==frozen.getString("digest"))
                state.put("calibrationJson",raw).put("calibrationSha256",p.digest(raw));save(state);raw
            }
            require(p.digest(calibration)==state.getString("calibrationSha256"))
            val output=state.optString("artifactJson").takeIf{it.isNotBlank()}?:run{
                val raw=stage(c,native,pin,g,bindings.getJSONObject("sealed"),"sealed",grid,plans.getJSONArray("sealed"),queries,
                    frozenReceipt,calibration,s)?:run{state.put("inconclusive",true).put("inconclusiveStage","sealed");save(state);return@read null}
                val actual=JSONObject(raw);require(actual.getString("schema")=="asterion.artwork-identity-localizer-acquisition/1"&&
                    !actual.getBoolean("qualityAccepted")&&!actual.getBoolean("claimsCanonicalTruth"))
                state.put("artifactJson",raw).put("artifactSha256",p.digest(raw));save(state);raw
            }
            require(p.digest(output)==state.getString("artifactSha256"))
            require(NexusIntegratedExecutables.acceptedCorpusHead(c,pin.profile)==pin)
            s.throwIfCanceled();output
        }
    }
}
