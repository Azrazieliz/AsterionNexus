package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.security.PublicKey

/** Private E05 lowering only. The E07 journal contributes a request decoder,
 * not a second file or its study text. No admission, signing or issuance API. */
internal object NexusGenesisSound {
    private val p=NexusCorpusProtocol
    data class Summary(val scopeSha256:String,val planSha256:String,val sourceBytes:Long,val chunks:Int)

    /** Two independent file descriptors. Unlink the empty file before the
     * first write so even process death cannot strand an unsigned payload. */
    internal fun <T> disposable(dir:File,maximum:Long,check:()->Unit,
                               block:(OutputStream,FileInputStream)->T):T{
        check()
        require(dir.canonicalFile==dir&&dir.isDirectory&&maximum in 1..dir.usableSpace/2)
        val pack=File.createTempFile(".sound-",".tmp",dir)
        var linked=true
        try{
            require(pack.canonicalFile==pack)
            return pack.outputStream().use{out->pack.inputStream().use{input->
                check(pack.delete())
                linked=false
                block(NexusGenesisJournal.Bounded(out,maximum,check),input).also{check()}
            }}
        }finally{
            if(linked)check(pack.delete())
        }
    }

    private fun JSONObject.pin(member:NexusGenesisPair.Member){
        require(get("requestSha256")==member.request&&get("checkpointSha256")==member.checkpoint&&
            get("modelRevision")==member.model&&get("selectorDigest")==member.selector)
    }
    private fun JSONArray.roots():Set<String> =
        (0 until length()).map{NexusGenesisInput.hash(get(it) as String)}.toSet().also{require(it.size==length())}

    internal fun binding(plan:JSONObject,pair:NexusGenesisPair){
        require(pair.target.profile=="E05")
        previewBinding(plan,pair)
    }

    private fun previewBinding(plan:JSONObject,pair:NexusGenesisPair){
        val policy=requireNotNull(pair.lowering)
        require(NexusGenesisPair.canPreview(pair.target.profile))
        require(plan.get("schema")=="nexus.first-file-plan/1"&&plan.get("profile")==pair.target.profile&&
            plan.get("namespace")==policy.namespace&&plan.getJSONArray("dependencies").length()==0)
        val epoch=plan.get("authorityEpoch")
        require((epoch is Int||epoch is Long)&&(epoch as Number).toLong()==policy.epoch)
        val discovery=plan.getJSONObject("discovery")
        discovery.getJSONObject("initialOwnedRegistry").pin(pair.target)
        val resolver=discovery.getJSONObject("requestResolver")
        resolver.pin(pair.resolver)
        require(resolver.get("job")==pair.resolver.job&&resolver.get("scopeSha256")==pair.digest)
        NexusGenesisInput.hash(resolver.get("tokenizerRevision") as String)
    }

    internal fun checkPayload(plan:JSONObject,pair:NexusGenesisPair,originals:Set<String>,resolverOriginals:Set<String>){
        binding(plan,pair)
        val excluded=requireNotNull(pair.lowering).heldOut
        val spans=mutableMapOf<String,JSONObject>()
        val chunks=plan.getJSONArray("chunks")
        require(chunks.length() in 1..100000)
        val evidence=plan.getJSONArray("evidenceRoots").roots()
        val seen=mutableSetOf<String>()
        require(evidence.size==6&&originals.size==6)
        for(i in 0 until chunks.length()){
            val row=chunks.getJSONObject(i)
            val digest=NexusGenesisInput.hash(row.get("expectedDigest") as String)
            val sha=NexusGenesisInput.hash(row.get("expectedSha256") as String)
            require(digest !in excluded&&sha !in excluded&&sha !in resolverOriginals)
            if(digest in evidence)require(sha in originals&&seen.add(sha)) else require(sha !in originals)
            spans[digest]=row
        }
        require(seen==originals&&plan.getJSONArray("ownedRoots").roots()==spans.keys)
        val records=plan.getJSONObject("records")
        val exports=plan.getJSONObject("exports")
        for(name in exports.keys()){
            val policy=exports.getJSONObject(name).getJSONObject("policy")
            require(policy.get("scope")=="private"&&policy.get("publication")==false)
        }
        val id=exports.getJSONObject("asterion.profile").getString("object")
        val objects=records.getJSONObject("objects")
        val profile=objects.getJSONObject(id).getJSONObject("payload")
        val acquired=profile.getJSONObject("data").getJSONObject("initialOwnedAcquisition")
        require(acquired.get("modelRevision")==pair.target.model&&acquired.get("selectorDigest")==pair.target.selector&&
            acquired.getJSONArray("primaryOperations").length()==9&&p.same(acquired.getJSONObject("requestResolver"),
                plan.getJSONObject("discovery").getJSONObject("requestResolver")))
        NexusFirstPlan.admitOwned("E05",id,records,exports,spans)
        val ops=profile.getJSONObject("operations")
        for(name in listOf("produce/sound","asterion.request.resolve"))
            require(exports.getJSONObject(name).get("object")==ops.get(name))
        val decode=ops.getString("asterion.request.decode")
        val links=exports.getJSONObject("asterion.request.resolve").getJSONArray("closureRoots")
        require((0 until links.length()).any{
            val row=links.getJSONObject(it)
            row.get("table")=="mechanisms"&&row.get("id")==decode
        })
        val decoder=records.getJSONObject("mechanisms").getJSONObject(decode).getJSONObject("payload")
        require(decoder.get("nativeModelRevision")==pair.resolver.model&&decoder.get("acquisitionState")=="trained_candidate")
        val program=objects.getJSONObject(decoder.getString("program")).getJSONObject("payload")
        require(NexusCreatorWeights.check(program,decoder.getJSONObject("parameterAcquisition"),
            decoder.getJSONObject("parameters")){spans.getValue(it.getString("chunk"))}.isNotEmpty())
    }

    /** Files streams a row for each referenced tensor. Distinct slots can
     * have byte-identical values, even after learning. As in NexusFirstPlan,
     * index these by their authenticated content, not by their pack offset.
     * Evidence stays unique. verifyStream still checks every physical copy. */
    internal fun previewSpans(chunks:JSONArray,evidence:Set<String>,originals:Set<String>,
                              resolverOriginals:Set<String>,excluded:Set<String>):Map<String,JSONObject>{
        require(chunks.length() in 1..100000&&evidence.isNotEmpty()&&originals.isNotEmpty())
        val spans=mutableMapOf<String,JSONObject>()
        val seen=mutableSetOf<String>()
        var cursor=0L
        for(i in 0 until chunks.length()){
            val row=chunks.getJSONObject(i)
            val digest=NexusGenesisInput.hash(row.get("expectedDigest") as String)
            val sha=NexusGenesisInput.hash(row.get("expectedSha256") as String)
            require(digest !in excluded&&sha !in excluded&&sha !in resolverOriginals)
            val offset=row.get("offset")
            require(row.get("kind")==6&&(offset is Int||offset is Long)&&(offset as Number).toLong()==cursor)
            cursor=Math.addExact(cursor,NexusNativeTaskOptions.positiveInteger(row,"length"))
            require(cursor<=NexusCreatorSpans.STORAGE_LIMIT)
            val prior=spans.put(digest,row)
            if(prior!=null)require(listOf("kind","length","expectedSha256").all{prior.get(it)==row.get(it)})
            if(digest in evidence)require(sha in originals&&seen.add(sha)) else require(sha !in originals)
        }
        require(seen==originals&&evidence.all{it in spans})
        return spans
    }

    /** All non-Sound roles end at a disposable preview. Check target
     * profile, both model pins, private export policy and complete original
     * closure without promoting role-specific results to issuance evidence. */
    internal fun checkPreview(plan:JSONObject,pair:NexusGenesisPair,originals:Set<String>,resolverOriginals:Set<String>){
        previewBinding(plan,pair)
        val excluded=requireNotNull(pair.lowering).heldOut
        val evidence=plan.getJSONArray("evidenceRoots").roots()
        require(evidence.isNotEmpty()&&originals.isNotEmpty())
        val spans=previewSpans(plan.getJSONArray("chunks"),evidence,originals,resolverOriginals,excluded)
        require(plan.getJSONArray("ownedRoots").roots()==spans.keys)
        val exports=plan.getJSONObject("exports")
        for(name in exports.keys()){
            val policy=exports.getJSONObject(name).getJSONObject("policy")
            require(policy.get("scope")=="private"&&policy.get("publication")==false)
        }
        val id=exports.getJSONObject("asterion.profile").getString("object")
        val records=plan.getJSONObject("records")
        val acquired=records.getJSONObject("objects").getJSONObject(id).getJSONObject("payload")
            .getJSONObject("data").getJSONObject("initialOwnedAcquisition")
        require(acquired.get("modelRevision")==pair.target.model&&acquired.get("selectorDigest")==pair.target.selector&&
            p.same(acquired.getJSONObject("requestResolver"),plan.getJSONObject("discovery").getJSONObject("requestResolver")))
        NexusFirstPlan.admitOwned(pair.target.profile,id,records,exports,spans)
    }

    /** Caller holds both ordered source leases and pins the enrolled operator.
     * Files independently authenticates both terminal pairs and the exact scope. */
    fun lower(dir:File,pair:NexusGenesisPair,target:NexusGenesisInput,resolver:NexusGenesisInput,
              raw:ByteArray,signature:ByteArray,operator:PublicKey,check:()->Unit):Summary=
        lower(dir,pair,target,resolver,raw,signature,operator,check,false)

    fun lower(dir:File,pair:NexusGenesisPair,target:NexusGenesisInput,resolver:NexusGenesisInput,
              raw:ByteArray,signature:ByteArray,operator:PublicKey,check:()->Unit,preview:Boolean):Summary{
        require(if(preview)NexusGenesisPair.canPreview(pair.target.profile) else pair.target.profile=="E05")
        val policy=requireNotNull(pair.lowering)
        require(NexusGenesisInput.sha(raw)==pair.digest&&target.job==pair.target.job&&resolver.job==pair.resolver.job)
        return disposable(dir,policy.maximum,check){out,input->
            val bytes=target.lowerPair(resolver,raw,signature,operator,out)
            check()
            val size=input.channel.size()
            require(size in 1..policy.maximum)
            val plan=JSONObject(NexusGenesisInput.exact(bytes,6 shl 20))
            if(preview&&pair.target.profile!="E05")checkPreview(plan,pair,target.originals,resolver.originals)
            else checkPayload(plan,pair,target.originals,resolver.originals)
            val chunks=plan.getJSONArray("chunks")
            NexusGenesisJobs.verifyStream(input,size,chunks,true,check)
            Summary(pair.digest,NexusGenesisInput.sha(bytes),size,chunks.length())
        }
    }
}
