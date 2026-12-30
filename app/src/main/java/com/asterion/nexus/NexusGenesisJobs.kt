package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.KeyGenerator

/** Explicit foreground handoff only. The owner selects a policy and a
 * committed run, never an externally authored plan or tensor store. No input
 * URI, signer, evidence, invocation or continuation is persisted here. */
internal object NexusGenesisJobs {
    private const val KEY="nexus.genesis.operator.v1"
    private val p=NexusCorpusProtocol
    data class Candidate(val job:String,val profile:String,val requestSha256:String,val checkpointSha256:String,val step:Int)
    data class Permit(val grantSha256:String,val namespace:String,val maximumSourceBytes:Long,val maximumBytes:Long,
                      val maximumPriorBytes:Long,val predecessor:String,val preCreatorDigest:String?,val operatorSpkiPin:String,
                      val epoch:Long,val packagePublicKey:String,val heldOutCount:Int)
    data class Review(val candidate:Candidate,val namespace:String,val modelRevision:String,val selectorDigest:String,
                      val lineageSha256:String,val planSha256:String,val grantSha256:String,val components:List<String>,
                      val parameterCount:Int,val sourceBytes:Long,val maximumBytes:Long,val stage:String,
                      val operatorSpkiPin:String,val signerSha256:String,val preCreatorDigest:String?,val genesisSha256:String)
    private data class Bound(val input:NexusGenesisInput,val selection:Candidate,val model:String,val selector:String,
                             val parameters:Int,val roles:List<String>)
    private data class Authority(val permit:Permit,val grant:JSONObject,val chain:List<JSONObject>,val operator:PublicKey)

    fun available()=NexusGenesisInput.available()
    fun pairAvailable(lowering:Boolean)=NexusGenesisInput.pairAvailable(lowering)
    fun pairPreparationAvailable()=NexusGenesisInput.pairVerificationAvailable()
    // Files only lowers E07 through lowerFirstStored. A verified model
    // registry does not imply the writer supports that role. The paired
    // Sound workflow and the shelf are separate.
    fun singleJob(profile:String)=profile=="E07"
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun publicKey()=checkNotNull(store().getCertificate(KEY)){"Enroll the separate Genesis operator first."}.publicKey
    @Synchronized fun operator(c:Context,enroll:Boolean):String?{
        if(!store().containsAlias(KEY)){
            if(!enroll)return null
            check(available()&&c.noBackupFilesDir.isDirectory)
            val spec=KeyGenParameterSpec.Builder(KEY,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").apply{
                initialize(spec);generateKeyPair()
            }
        }
        return NexusGenesisInput.sha(publicKey().encoded)
    }
    private fun sign(bytes:ByteArray):ByteArray=Signature.getInstance("SHA256withECDSA").run{
        initSign(store().getKey(KEY,null) as PrivateKey);update(bytes);sign()
    }
    private fun unhex(text:String):ByteArray{
        require(text.length in 2..1024&&text.length%2==0&&text.all{it in "0123456789abcdef"})
        return ByteArray(text.length/2){text.substring(2*it,2*it+2).toInt(16).toByte()}
    }
    private fun JSONArray.texts()=(0 until length()).map{get(it) as String}
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-components").also{require(it.canonicalFile==it)}
    private fun job(c:Context,id:String):File{
        require(p.uuid.matches(id))
        return File(root(c),id).also{require(it.canonicalFile==it&&it.isDirectory)}
    }
    private fun requireRegistry(row:JSONObject,input:NexusGenesisInput):Bound{
        val candidate=Candidate(input.job,input.profile,input.requestSha,input.checkpointSha,input.step)
        for(field in listOf("qualityVerified","packageCreated","accepted","canonicalWrite"))require(row.get(field)==false)
        require(row.get("job")==candidate.job&&row.get("profile")==candidate.profile&&
            row.get("requestSha256")==candidate.requestSha256&&row.get("checkpointSha256")==candidate.checkpointSha256&&
            row.get("signerSha256")==input.signer&&row.get("approvalBinding")==input.approval)
        p.integer(row,"step",input.step.toLong(),input.step.toLong())
        val components=row.getJSONArray("components").texts()
        require(components.isNotEmpty()&&components.size==input.components.size&&components.toSet()==input.components.toSet())
        return Bound(input,candidate,NexusGenesisInput.hash(row.getString("modelRevision")),
            NexusGenesisInput.hash(row.getString("selectorDigest")),p.integer(row,"parameterCount",1,Int.MAX_VALUE.toLong()).toInt(),components)
    }
    private fun open(c:Context,id:String,profile:String,s:CancellationSignal):Bound?{
        s.throwIfCanceled()
        val input=NexusCreatorTraining.fullTerminal(c,id,profile,s)?:return null
        return registry(input,s)
    }
    private fun registry(input:NexusGenesisInput,s:CancellationSignal):Bound?{
        s.throwIfCanceled()
        val id=input.job
        val row=input.inspect()
        s.throwIfCanceled()
        require(row.getString("schema")=="asterion.initial-native-model-registry/1")
        if(row.opt("productionSourceBound")!=true)return null
        val state=requireRegistry(row,input)
        val manifest=row.getJSONObject("manifest")
        val selector=row.getJSONObject("selector")
        require(selector.get("model")==id&&selector.get("revision")==state.model&&
            manifest.get("schema")=="asterion.initial-native-owned-model/1"&&
            manifest.get("origin")=="asterion-developed"&&manifest.get("state")=="trained_candidate")
        return state
    }

    /** Already under the exact draft lease. No issuance or operator enrollment. */
    internal fun writingBound(input:NexusGenesisInput,s:CancellationSignal):Boolean {
        require(input.profile=="E07"&&input.step>=NexusGenesisWriting.STEPS&&input.step%NexusGenesisWriting.SLICE==0)
        return registry(input,s)!=null
    }

    /** Receipt for the exact newly acquired study only. No ordinary E09
     * candidate, no issuance authority, no substitute for the K06 gate. */
    data class CreatorStudy(val revision:String,val parameters:Int)
    internal fun creatorStudy(input:NexusGenesisInput,s:CancellationSignal):CreatorStudy {
        require(input.profile=="E09"&&input.step==16&&input.components==NexusCreatorIntake.roles)
        val state=checkNotNull(registry(input,s))
        return CreatorStudy(state.model,state.parameters)
    }

    data class SoundPairSource(val member:NexusGenesisPair.Member,val evidenceSigner:String)
    class SignedPairReview(raw:ByteArray,signature:ByteArray,val sha256:String){
        private val document=raw.clone()
        private val detached=signature.clone()
        fun bytes()=document.clone()
        fun signature()=detached.clone()
    }

    /** Inspect this explicitly selected source under its own lease. No
     * automatic default or fallback to another Writing registry. */
    fun soundPairSource(c:Context,profile:String,id:String,s:CancellationSignal):SoundPairSource?{
        require(profile=="E07"||NexusGenesisPair.canPreview(profile))
        if(!pairAvailable(true))return null
        s.throwIfCanceled()
        job(c,id)
        return NexusCreatorDrafts(c,id).exclusive{
            val bound=open(c,id,profile,s)?:return@exclusive null
            val v=bound.input
            SoundPairSource(NexusGenesisPair.Member(id,profile,v.requestSha,v.checkpointSha,
                v.approval,bound.model,bound.selector),v.signer)
        }
    }

    /** A bounded roster of recent private journals only. Every returned
     * source still undergoes native admission under its own exact lease. */
    fun pairCandidates(c:Context,targetProfile:String,s:CancellationSignal):List<SoundPairSource>{
        require(NexusGenesisPair.canPreview(targetProfile))
        if(!pairAvailable(true))return emptyList()
        val directory=root(c)
        if(!directory.isDirectory)return emptyList()
        val recent=java.util.TreeSet(compareBy<Pair<Long,String>>({it.first},{it.second}))
        java.nio.file.Files.newDirectoryStream(directory.toPath()).use{paths->
            for(entry in paths){
                s.throwIfCanceled()
                val id=entry.fileName.toString()
                if(!p.uuid.matches(id)||!java.nio.file.Files.isDirectory(entry,java.nio.file.LinkOption.NOFOLLOW_LINKS))continue
                recent.add(entry.toFile().lastModified() to id)
                if(recent.size>32)recent.pollFirst()
            }
        }
        return recent.descendingSet().flatMap{(_,id)->
            listOfNotNull(readRecentPair(c,targetProfile,id,s),readRecentPair(c,"E07",id,s))
        }
    }

    private fun readRecentPair(c:Context,profile:String,id:String,s:CancellationSignal):SoundPairSource?=try{
        soundPairSource(c,profile,id,s)
    }catch(cancel:OperationCanceledException){throw cancel}
    catch(_:Exception){s.throwIfCanceled();null}
    catch(_:LinkageError){null}

    /** Sign only a reviewed exact digest with the already-enrolled operator.
     * Both live, production-source-bound journals are checked before the
     * non-exportable key signs and before the signature leaves the leases. */
    fun signSoundReview(c:Context,reviewedRaw:ByteArray,reviewedSha256:String,s:CancellationSignal):SignedPairReview=
        signPairReview(c,reviewedRaw,reviewedSha256,s,false)
    fun signPreviewReview(c:Context,reviewedRaw:ByteArray,reviewedSha256:String,s:CancellationSignal):SignedPairReview=
        signPairReview(c,reviewedRaw,reviewedSha256,s,true)
    private fun signPairReview(c:Context,reviewedRaw:ByteArray,reviewedSha256:String,s:CancellationSignal,
                               preview:Boolean):SignedPairReview{
        s.throwIfCanceled()
        check(pairAvailable(true))
        val raw=reviewedRaw.clone()
        val text=NexusGenesisInput.exact(raw,NexusGenesisPair.MAX_LOWERING)
        val now=System.currentTimeMillis()
        val policy=if(preview)NexusGenesisPair.parsePreview(text,reviewedSha256,now)
            else NexusGenesisPair.parseLowering(text,reviewedSha256,now)
        val key=publicKey()
        val policyKey=NexusGenesisInput.sha(key.encoded)
        require(policyKey==policy.operator)
        val (first,second)=policy.lockOrder
        job(c,first);job(c,second)
        return NexusCreatorDrafts(c,first).exclusive{
            NexusCreatorDrafts(c,second).exclusive{
                fun current(){s.throwIfCanceled();policy.requireCurrent(System.currentTimeMillis())}
                current()
                pairedMember(c,policy,policy.target,true,s,::current)
                pairedMember(c,policy,policy.resolver,true,s,::current)
                current()
                val proof=sign(raw)
                require(NexusFirstPlan.verify(p.hex(key.encoded),p.hex(proof),NexusGenesisInput.exact(raw,NexusGenesisPair.MAX_LOWERING))==policyKey)
                current()
                SignedPairReview(raw,proof,reviewedSha256)
            }
        }
    }

    /** Explicit pre-signed pairing only. Never creates a key, selects a
     * resolver implicitly, persists an answer, lowers a model or authorizes
     * execution. Both enrollment leases are held until native readback. */
    fun inspectPair(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                    s:CancellationSignal):JSONObject=
        paired(c,scopeUtf8,signatureDer,approvedScopeSha256,s,lowering=false){grant,target,resolver,raw,signature,key,_->
            grant.receipt(target.inspectPair(resolver,raw,signature,key),System.currentTimeMillis())
        }

    /** Foreground private E05 transport. The result is not an issuance Review.
     * No unsigned plan, pack, signing key or journal path leaves the leases. */
    fun lowerPair(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                  s:CancellationSignal):NexusGenesisSound.Summary=
        paired(c,scopeUtf8,signatureDer,approvedScopeSha256,s,lowering=true){grant,target,resolver,raw,signature,key,check->
            NexusGenesisSound.lower(job(c,target.job),grant,target,resolver,raw,signature,key,check)
        }

    /** Other roles can verify and discard an exact local preview, but
     * only E05 has the separate preparation/issuance contract. */
    fun previewPair(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                    s:CancellationSignal):NexusGenesisSound.Summary=
        paired(c,scopeUtf8,signatureDer,approvedScopeSha256,s,lowering=true,preview=true){grant,target,resolver,raw,signature,key,check->
            NexusGenesisSound.lower(job(c,target.job),grant,target,resolver,raw,signature,key,check,true)
        }

    /** Private E09 adapter only. A replay uses an existing signed material;
     * a preview streams to an unlinked file and never signs, issues or installs. */
    fun creatorPair(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                    gateUtf8:ByteArray,enrolledChecker:PublicKey,maximumPriorBytes:Long,resources:JSONObject,
                    material:NexusGenesisJournal.Material?,s:CancellationSignal):NexusGenesisCreator.Summary =
        paired(c,scopeUtf8,signatureDer,approvedScopeSha256,s,lowering=true,creator=true){
                pair,target,resolver,raw,signature,key,live->
            val gate=NexusGenesisCreator.authorize(c,pair,gateUtf8,enrolledChecker,maximumPriorBytes,resources,s)
            live()
            gate.observe(job(c,target.job),target,resolver,raw,signature,key,material,live)
        }

    /** A private preparation is never a first-edition Review. It carries no
     * package signing capability, file path, mutable plan or execution grant. */
    data class PreparedSound(val namespace:String,val scopeSha256:String,val approvalSha256:String,
                             val planSha256:String,val lineageSha256:String,val verificationSha256:String,
                             val sourceBytes:Long,val chunks:Int)

    fun preparePair(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                    approval:NexusGenesisSoundPermit.Approval,s:CancellationSignal):PreparedSound=
        preparation(c,scopeUtf8,signatureDer,approvedScopeSha256,approval,s,true){result,_,_,_,_->result}

    fun reopenPair(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                   approval:NexusGenesisSoundPermit.Approval,s:CancellationSignal):PreparedSound=
        preparation(c,scopeUtf8,signatureDer,approvedScopeSha256,approval,s,false){result,_,_,_,_->result}

    private fun spend(marker:String){
        check(!store().containsAlias(marker))
        val spec=KeyGenParameterSpec.Builder(marker,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setDigests(KeyProperties.DIGEST_SHA256).build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,"AndroidKeyStore").apply{
            init(spec);generateKey()
        }
        check(store().containsAlias(marker))
    }

    private fun <T> preparation(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                               approval:NexusGenesisSoundPermit.Approval,s:CancellationSignal,create:Boolean,
                               use:(PreparedSound,NexusGenesisSoundPermit,NexusGenesisJournal.Ready,PublicKey,()->Unit)->T):T{
        s.throwIfCanceled()
        check(pairPreparationAvailable()){"Independent paired verification is absent. No Sound preparation was stored."}
        return paired(c,scopeUtf8,signatureDer,approvedScopeSha256,s,lowering=true){pair,target,resolver,raw,signature,key,live->
            val permit=NexusGenesisSoundPermit.approve(pair,approval,System.currentTimeMillis())
            fun current(){live();permit.requireCurrent(System.currentTimeMillis())}
            current()
            val marker=KEY+".sound-preparation."+permit.approvalSha256
            check(store().containsAlias(marker)!=create){"A consumed Sound preparation cannot be regenerated."}
            permit.verifyOrder(c,s)
            current()
            val lineage=permit.lineage()
            val directory=job(c,target.job)
            val base=File(directory,"sound-preparation-"+permit.approvalSha256)
            val journal=NexusGenesisJournal(base)
            val maximum=permit.maximumSourceBytes
            fun proof(material:NexusGenesisJournal.Material):JSONObject{
                current()
                require(material.lineage.contentEquals(lineage)&&NexusGenesisInput.sha(material.plan)==permit.planSha256)
                fun authentic(data:ByteArray,der:ByteArray)=Signature.getInstance("SHA256withECDSA").run{
                    initVerify(key);update(data);verify(der)
                }
                require(authentic(material.plan,material.signature)&&authentic(lineage,material.lineageSignature))
                val receipt=target.verifyPair(resolver,raw,signature,key,material)
                current()
                permit.verifyReceipt(receipt)
                return receipt
            }
            fun checkSource(bytes:ByteArray,input:InputStream,size:Long):Int{
                current()
                require(size in 1..maximum&&NexusGenesisInput.sha(bytes)==permit.planSha256)
                val plan=JSONObject(NexusJournalWire.planText(bytes))
                NexusGenesisSound.checkPayload(plan,pair,target.originals,resolver.originals)
                target.checkEvidence(plan,JSONArray(permit.policy.heldOut.sorted()))
                val chunks=plan.getJSONArray("chunks")
                verifyStream(input,size,chunks,true,::current)
                return chunks.length()
            }
            val build:((OutputStream)->NexusGenesisJournal.Material)?=if(!create)null else({sink->
                require(maximum<=directory.usableSpace/4){"Insufficient private space for verification and retention."}
                NexusGenesisSound.disposable(directory,maximum,::current){out,input->
                    val bytes=target.lowerPair(resolver,raw,signature,key,out)
                    checkSource(bytes,input,input.channel.size())
                    current()
                    val signed=NexusGenesisJournal.Material(bytes,sign(bytes),lineage,sign(lineage))
                    proof(signed)
                    // Burn the exact one-use permit outside the restorable
                    // filesystem before any verified private byte is retained.
                    spend(marker)
                    current()
                    input.channel.position(0)
                    require(input.copyTo(sink,128 shl 10)==input.channel.size())
                    signed
                }
            })
            journal.prepareOnce(permit.approvalSha256,maximum,::current,build){ready->
                check(store().containsAlias(marker))
                val size=ready.pack.length()
                val chunks=ready.pack.inputStream().use{checkSource(ready.material.plan,it,size)}
                val verification=proof(ready.material)
                val prepared=PreparedSound(permit.policy.namespace,pair.digest,permit.approvalSha256,permit.planSha256,
                    NexusGenesisInput.sha(lineage),p.digest(verification),size,chunks)
                use(prepared,permit,ready,key,::current)
            }
        }
    }

    /** A separate, package-specific decision. No key, plan or pack escapes
     * the two Creator leases or the retained preparation transaction. */
    data class SoundReview(val prepared:PreparedSound,val ownerSpkiPin:String,val grantSha256:String,
                           val packagePublicKey:String,val maximumBytes:Long,val genesisSha256:String,val stage:String)

    fun reviewSound(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                    preparation:NexusGenesisSoundPermit.Approval,issuance:NexusGenesisSoundPermit.Approval,
                    s:CancellationSignal):SoundReview=
        soundEdition(c,scopeUtf8,signatureDer,approvedScopeSha256,preparation,issuance,s){review,_,_,_,_->review}

    private fun <T> soundEdition(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                                 approval:NexusGenesisSoundPermit.Approval,issuance:NexusGenesisSoundPermit.Approval,
                                 s:CancellationSignal,action:(SoundReview,NexusFirstPlan.Plan,File,String,()->Unit)->T):T=
        preparation(c,scopeUtf8,signatureDer,approvedScopeSha256,approval,s,false){prepared,permit,ready,key,live->
            val auth=NexusGenesisSoundIssue.approve(permit,prepared,issuance,System.currentTimeMillis())
            fun current(){live();auth.requireCurrent(System.currentTimeMillis())}
            val plan=auth.plan(ready.material,key)
            current()
            val stage=NexusFirstFiles.genesisStage(c,plan)
            val marker=KEY+".sound-issued."+permit.approvalSha256
            NexusGenesisSoundIssue.stage(stage,store().containsAlias(marker))
            val review=SoundReview(prepared,permit.ownerPin,auth.grantSha256,auth.packagePublicKey,auth.maximum,
                checkNotNull(plan.genesisSha256),stage)
            current()
            action(review,plan,ready.pack,marker,::current)
        }

    fun createSound(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                    preparation:NexusGenesisSoundPermit.Approval,issuance:NexusGenesisSoundPermit.Approval,
                    reviewed:SoundReview,signer:Uri?,s:CancellationSignal):JSONObject{
        require(signer==null||signer.scheme=="content")
        return soundEdition(c,scopeUtf8,signatureDer,approvedScopeSha256,preparation,issuance,s){now,plan,pack,marker,live->
            require(now==reviewed){"The verified Sound preparation, owner, signer or output changed. Review it again."}
            NexusGenesisSoundIssue.stage(now.stage,store().containsAlias(marker),signer!=null)
            val consume:(()->Unit)?=if(now.stage!="new")null else ({
                live()
                spend(marker)
                live()
            })
            NexusFirstFiles.genesis(c,plan,pack,signer,now.stage,s,live,consume).also{receipt->
                require(receipt.get("profile")=="E05"&&receipt.get("namespace")==now.prepared.namespace&&
                    receipt.get("published")==false&&receipt.get("qualityAccepted")==false&&
                    receipt.getJSONObject("binding").get("genesisSha256")==now.genesisSha256)
            }
        }
    }

    private fun <T> paired(c:Context,scopeUtf8:ByteArray,signatureDer:ByteArray,approvedScopeSha256:String,
                           s:CancellationSignal,lowering:Boolean,preview:Boolean=false,creator:Boolean=false,
                           action:(NexusGenesisPair,NexusGenesisInput,NexusGenesisInput,ByteArray,ByteArray,PublicKey,()->Unit)->T):T{
        s.throwIfCanceled()
        val maximum=if(lowering)NexusGenesisPair.MAX_LOWERING else 4096
        require(scopeUtf8.size in 1..maximum&&signatureDer.size in 1..128)
        val raw=scopeUtf8.clone()
        val signature=signatureDer.clone()
        val text=NexusGenesisInput.exact(raw,maximum)
        val now=System.currentTimeMillis()
        require(!(preview&&creator)&&(!(preview||creator)||lowering))
        val grant=if(creator)NexusGenesisPair.parseCreator(text,approvedScopeSha256,now)
            else if(preview)NexusGenesisPair.parsePreview(text,approvedScopeSha256,now)
            else if(lowering)NexusGenesisPair.parseLowering(text,approvedScopeSha256,now)
            else NexusGenesisPair.parse(text,approvedScopeSha256,now)
        check(if(creator)lowering&&NexusGenesisInput.creatorAvailable() else pairAvailable(lowering)){
            "This exact runtime lacks the requested paired operation."
        }
        val key=publicKey()
        require(NexusFirstPlan.verify(p.hex(key.encoded),p.hex(signature),text)==grant.operator)
        fun checkTime(){s.throwIfCanceled();grant.requireCurrent(System.currentTimeMillis())}
        checkTime()
        val (first,second)=grant.lockOrder
        job(c,first);job(c,second)
        return NexusCreatorDrafts(c,first).exclusive{
            NexusCreatorDrafts(c,second).exclusive{
                val target=pairedMember(c,grant,grant.target,lowering,s,::checkTime)
                val resolver=pairedMember(c,grant,grant.resolver,lowering,s,::checkTime)
                checkTime()
                action(grant,target,resolver,raw,signature,key,::checkTime).also{checkTime()}
            }
        }
    }

    /** Call under both draft leases. The shared validator prevents local
     * signing and consuming an external envelope from diverging. */
    private fun pairedMember(c:Context,grant:NexusGenesisPair,member:NexusGenesisPair.Member,lowering:Boolean,
                             s:CancellationSignal,current:()->Unit):NexusGenesisInput{
        current()
        val input=checkNotNull(NexusCreatorTraining.fullTerminal(c,member.job,member.profile,s))
        require(input.signer==grant.host&&input.requestSha==member.request&&input.checkpointSha==member.checkpoint&&
            input.approval==member.approval&&input.job==member.job&&input.profile==member.profile)
        grant.lowering?.let{policy->require(input.originals.none{it in policy.heldOut})}
        current()
        val row=input.inspect()
        current()
        require(row.get("schema")=="asterion.initial-native-model-registry/1"&&
            ((!lowering&&member!=grant.resolver)||row.opt("productionSourceBound")==true))
        val bound=requireRegistry(row,input)
        require(bound.model==member.model&&bound.selector==member.selector)
        return input
    }

    /** A component with a reassuring progress label is not an eligible model.
     * Each row comes from verified native registry inspection, not metadata. */
    fun candidates(c:Context,profile:String,s:CancellationSignal):List<Candidate>{
        require(profile.matches(Regex("E0[1-9]")))
        if(!singleJob(profile)||!available())return emptyList()
        return root(c).list().orEmpty().filter{p.uuid.matches(it)}.sorted().mapNotNull{id->
            s.throwIfCanceled()
            try{
                job(c,id)
                NexusCreatorDrafts(c,id).exclusive{open(c,id,profile,s)?.selection}
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){s.throwIfCanceled();null}
            catch(_:LinkageError){null}
        }
    }

    private fun authority(c:Context,run:Bound,uri:Uri,expected:String?,s:CancellationSignal):Authority{
        require(uri.scheme=="content")
        val raw=NexusNativeMigration.readText(c,uri,s,128*1024)
        val digest=p.digest(raw)
        require(expected==null||expected==digest){"The reviewed Genesis grant changed. Review it again."}
        val j=JSONObject(raw)
        val candidate=run.selection
        val creator=candidate.profile=="E09"
        val names=setOf("schema","job","profile","namespace","requestSha256","checkpointSha256","operatorSpkiPin",
            "previous","maximumPriorBytes","maximumCandidateBytes","maximumSourceBytes","authorityEpoch","opening",
            "heldOutSha256","construct","writePrivate","phaseGrants")+(if(creator)setOf("preCreator")else emptySet())
        require(j.keys().asSequence().toSet()==names&&j.get("schema")=="nexus.initial-genesis-grant/1"&&
            j.get("job")==candidate.job&&j.get("profile")==candidate.profile&&j.get("requestSha256")==candidate.requestSha256&&
            j.get("checkpointSha256")==candidate.checkpointSha256&&j.get("construct")==true&&j.get("writePrivate")==true)
        val phases=j.getJSONArray("phaseGrants").texts()
        require(phases.size==3&&phases.toSet()==setOf("private_fixture_construction","product_execution","independent_evaluation"))
        val namespace=j.getString("namespace")
        val owner=UUID.fromString(namespace)
        require(owner.version()==4&&owner.variant()==2&&owner.toString()==namespace)
        val operator=publicKey()
        val pin=NexusGenesisInput.sha(operator.encoded)
        require(j.get("operatorSpkiPin")==pin&&pin!=run.input.signer)
        val holdouts=j.getJSONArray("heldOutSha256").texts().map{NexusGenesisInput.hash(it)}
        require(holdouts.distinct()==holdouts&&holdouts.none{it in run.input.originals})
        val epoch=p.integer(j,"authorityEpoch",0,Long.MAX_VALUE)
        val source=NexusNativeTaskOptions.positiveInteger(j,"maximumSourceBytes")
        val maximum=NexusNativeTaskOptions.positiveInteger(j,"maximumCandidateBytes")
        val prior=NexusNativeTaskOptions.positiveInteger(j,"maximumPriorBytes")
        val opening=j.getJSONObject("opening")
        p.keys(opening,setOf("trustedKeys","revokedKeys","minimumEpochs","resources","maximumStoreBytes"))
        require(opening.has("resources")&&opening.has("maximumStoreBytes"))
        val admission=NexusNativeTaskOptions.parse(opening.toString())
        require(maximum<=admission.maximumStoreBytes)
        val keys=admission.trust.getJSONObject("trustedKeys")
        require(keys.length()==1)
        val packageKey=NexusGenesisInput.hash(keys.getJSONArray(namespace).texts().single().lowercase())
        require(admission.trust.optJSONArray("revokedKeys")?.texts().orEmpty().none{it.equals(packageKey,true)})
        require((admission.trust.optJSONObject("minimumEpochs")?.optLong(namespace,0L)?:0L)<=epoch)
        val previous=j.getJSONObject("previous")
        val checker=j.optJSONObject("preCreator")
        require(creator==(checker!=null))
        val seed=checker?.let{p.digest(it.getString("signed"))}
        val proof=checker?.let{
            require(NexusGenesisInput.sha(unhex(it.getString("checkerSpkiHex")))!=run.input.signer)
            NexusFirstOrder.proof(it,pin,namespace,checkNotNull(seed))
        }
        val chain=NexusFirstOrder.chain(c,candidate.profile,namespace,previous,prior,admission,proof,s,all=true)
        val permit=Permit(digest,namespace,source,maximum,prior,previous.getString("revision"),seed,pin,epoch,packageKey,holdouts.size)
        return Authority(permit,j,chain,operator)
    }
    private fun <T> checked(c:Context,candidate:Candidate,uri:Uri,s:CancellationSignal,expected:String?,
                            block:(Bound,Authority)->T):T{
        check(singleJob(candidate.profile)){"Only Writing can be created from one acquisition in this runtime."}
        check(available()){"This runtime cannot lower and verify a native full model."}
        s.throwIfCanceled()
        job(c,candidate.job)
        return NexusCreatorDrafts(c,candidate.job).exclusive{
            val bound=checkNotNull(open(c,candidate.job,candidate.profile,s)){"No complete signed native model is attached."}
            require(bound.selection==candidate)
            val auth=authority(c,bound,uri,expected,s)
            s.throwIfCanceled()
            block(bound,auth)
        }
    }
    fun preview(c:Context,candidate:Candidate,grant:Uri,s:CancellationSignal):Permit=
        checked(c,candidate,grant,s,null){_,a->a.permit}

    private fun lineage(run:Bound,auth:Authority,planSha:String):JSONObject{
        val q=auth.permit
        val input=run.input
        return JSONObject().put("schema","asterion.initial-native-genesis-lineage/1").put("job",input.job)
            .put("profile",input.profile).put("namespace",q.namespace).put("requestSha256",input.requestSha)
            .put("checkpointSha256",input.checkpointSha).put("signerSha256",input.signer).put("approvalBinding",input.approval)
            .put("operatorSpkiPin",q.operatorSpkiPin).put("modelRevision",run.model).put("selectorDigest",run.selector)
            .put("planSha256",planSha).put("heldOutSha256",auth.grant.getJSONArray("heldOutSha256"))
            .put("predecessors",JSONArray(auth.chain)).put("preCreator",auth.grant.optJSONObject("preCreator")?:JSONObject.NULL)
    }
    private fun lower(run:Bound,auth:Authority,out:OutputStream,s:CancellationSignal):NexusGenesisJournal.Material{
        val q=auth.permit
        val plan=run.input.lower(q.namespace,q.epoch,q.maximumSourceBytes,q.preCreatorDigest,out)
        s.throwIfCanceled()
        NexusJournalWire.planText(plan)
        val lineage=p.utf8(p.canonical(lineage(run,auth,NexusGenesisInput.sha(plan))))
        return NexusGenesisJournal.Material(plan,sign(plan),lineage,sign(lineage))
    }
    private fun parse(auth:Authority,material:NexusGenesisJournal.Material):NexusFirstPlan.Plan{
        // Reuse every legacy native-plan/admission check. The independently
        // reviewed grant pins the complete source job, operator and policy;
        // the owner then confirms this exact lowered plan at Create.
        val q=auth.permit
        val plan=NexusFirstPlan.nativePlan(auth.grant,q.grantSha256,p.hex(auth.operator.encoded),
            p.hex(material.signature),NexusJournalWire.planText(material.plan))
        require(plan.profile==auth.grant.getString("profile")&&plan.operator==q.operatorSpkiPin&&plan.namespace==q.namespace)
        return plan
    }
    /** A previous successful registry lookup is not authority for a
     * lowering whose independent readback no longer binds source assets. */
    internal fun checkVerification(report:JSONObject,namespace:String,operator:String,lineage:String,plan:String){
        require(report.get("schema")=="asterion.initial-native-genesis-verification/1"&&
            report.opt("productionSourceBound")==true&&
            report.get("namespace")==namespace&&report.get("operatorSpkiPin")==operator&&
            report.get("lineageSha256")==lineage&&report.get("planSha256")==plan)
    }
    private fun verified(run:Bound,auth:Authority,ready:NexusGenesisJournal.Ready,
                         s:CancellationSignal):Pair<NexusFirstPlan.Plan,String>{
        val material=ready.material
        val plan=parse(auth,material)
        val q=auth.permit
        val signed=NexusGenesisInput.exact(material.lineage,256*1024)
        require(signed==p.canonical(lineage(run,auth,plan.planSha))&&
            NexusFirstPlan.verify(p.hex(auth.operator.encoded),p.hex(material.lineageSignature),signed)==q.operatorSpkiPin)
        val checker=plan.checker
        val checkerKey=checker?.let{KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unhex(it.getString("checkerSpkiHex"))))}
        s.throwIfCanceled()
        val report=run.input.verify(material,auth.operator,checker?.let{p.utf8(it.getString("signed"))},
            checker?.let{unhex(it.getString("signatureDerHex"))},checkerKey)
        val lineageSha=NexusGenesisInput.sha(material.lineage)
        checkVerification(report,q.namespace,q.operatorSpkiPin,lineageSha,plan.planSha)
        require(requireRegistry(report,run.input)==run)
        val records=plan.payload.getJSONObject("records").getJSONObject("objects")
        val acquisition=records.getJSONObject(plan.objectId).getJSONObject("payload").getJSONObject("data")
            .getJSONObject("initialOwnedAcquisition")
        require(acquisition.get("modelRevision")==run.model&&acquisition.get("selectorDigest")==run.selector)
        run.input.checkEvidence(plan.payload,auth.grant.getJSONArray("heldOutSha256"))
        verifyPack(ready.pack,plan.sourceBytes,plan.payload.getJSONArray("chunks"),s::throwIfCanceled)
        val genesis=p.digest(JSONObject().put("schema","nexus.genesis-binding/1").put("grantSha256",q.grantSha256)
            .put("lineageSha256",lineageSha).put("planSha256",plan.planSha).put("verification",report))
        return plan.copy(genesisSha256=genesis) to lineageSha
    }

    /** Reopen exact private payload before every single admission. The native
     * writer independently verifies typed chunk digests and complete closure. */
    internal fun verifyPack(pack:File,size:Long,chunks:JSONArray,check:()->Unit){
        require(pack.canonicalFile==pack&&pack.isFile&&pack.length()==size)
        pack.inputStream().use{verifyStream(it,size,chunks,false,check)}
    }

    internal fun verifyStream(stream:InputStream,size:Long,chunks:JSONArray,nativeOnly:Boolean,check:()->Unit){
        verifyStream(stream,size,chunks.length(),nativeOnly,check){chunks.getJSONObject(it)}
    }

    // Integrated lowering already has an exact JSON tree. Convert just the
    // current descriptor for the same independent byte and type checks.
    internal fun verifyStream(stream:InputStream,size:Long,count:Int,nativeOnly:Boolean,check:()->Unit,
                              descriptor:(Int)->JSONObject){
        require(size>0&&count in 1..100000)
        val buffer=ByteArray(128*1024)
        var cursor=0L
        for(i in 0 until count){
            check()
            val row=descriptor(i)
            require(row.getLong("offset")==cursor)
            var left=NexusNativeTaskOptions.positiveInteger(row,"length")
            require(left<=size-cursor)
            val digest=MessageDigest.getInstance("SHA-256")
            val typed=if(nativeOnly){
                require(row.get("kind")==6&&(row.get("offset") is Int||row.get("offset") is Long))
                NexusGenesisInput.nativeDigest(left)
            }else null
            while(left>0){
                check()
                val n=stream.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                require(n>0)
                digest.update(buffer,0,n);typed?.update(buffer,0,n)
                left-=n;cursor+=n
            }
            require(p.hex(digest.digest())==row.get("expectedSha256")){"Private acquired payload changed."}
            if(typed!=null)require(p.hex(typed.digest())==row.get("expectedDigest"))
        }
        require(cursor==size&&stream.read()==-1)
    }

    private fun <T> handle(c:Context,candidate:Candidate,grant:Uri,s:CancellationSignal,digest:String,stage:Boolean,
                           block:(Review,NexusFirstPlan.Plan,File)->T):T=
        checked(c,candidate,grant,s,digest){run,auth->
            val base=File(job(c,candidate.job),"genesis")
            val journal=NexusGenesisJournal(base)
            val q=auth.permit
            val key=p.digest("nexus.genesis-admission/1\n"+candidate.job+"\n"+q.grantSha256+"\n"+candidate.checkpointSha256)
            val build:((OutputStream)->NexusGenesisJournal.Material)?=if(stage)({stream->
                require(q.maximumSourceBytes<=base.usableSpace/2){"Insufficient private space for the approved source."}
                lower(run,auth,stream,s)
            })else null
            journal.use(key,q.maximumSourceBytes,s::throwIfCanceled,build){ready->
                val (plan,lineage)=verified(run,auth,ready,s)
                val action=NexusFirstFiles.genesisStage(c,plan)
                val reviewed=Review(candidate,q.namespace,run.model,run.selector,lineage,plan.planSha,digest,run.roles,
                    run.parameters,plan.sourceBytes,plan.maximum,if(action=="new"&&ready.resumed)"resume" else action,
                    q.operatorSpkiPin,run.input.signer,q.preCreatorDigest,checkNotNull(plan.genesisSha256))
                require(p.digest(NexusNativeMigration.readText(c,grant,s,128*1024))==digest){"Genesis grant changed."}
                s.throwIfCanceled()
                block(reviewed,plan,ready.pack)
            }
        }

    fun inspect(c:Context,candidate:Candidate,grant:Uri,s:CancellationSignal,expectedGrantSha256:String):Review=
        handle(c,candidate,grant,s,expectedGrantSha256,true){review,_,_->review}

    fun create(c:Context,review:Review,grant:Uri,signer:Uri?,s:CancellationSignal):JSONObject{
        if(signer!=null)require(signer.scheme=="content"&&
            !NexusNativeOutputGrant.overlaps(NexusNativeOutputGrant.identity(c,grant),NexusNativeOutputGrant.identity(c,signer)))
        return handle(c,review.candidate,grant,s,review.grantSha256,false){current,plan,pack->
            val expected=if(review.stage=="new")review.copy(stage="resume")else review
            require(current==expected){"The verified acquisition, private lowering or output changed. Review it again."}
            NexusFirstFiles.genesis(c,plan,pack,signer,current.stage,s)
        }
    }
}
