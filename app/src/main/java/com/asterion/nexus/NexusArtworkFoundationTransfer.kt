package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Owner Train may reuse the independently accepted other visual encoder
 * only on a fresh target. Signed intent binds donor, source and accepted
 * numerical codec, not donor media or its complete generator. */
internal object NexusArtworkFoundationTransfer {
    const val KEY="visualFoundationTransfer"
    private const val SCHEMA="asterion.owner-visual-foundation-grant/1"
    private const val POLICY="persistent-related-work-partitions/1"
    private val p=NexusCorpusProtocol
    private fun asciiId(v:String)=v.isNotEmpty()&&v.length<=128&&v.all{it in 'a'..'z'||it in 'A'..'Z'||it in '0'..'9'||it=='-'||it=='_'}
    fun validate(configuration:JSONObject,request:JSONObject,sourceProfile:String){
        val g=configuration.optJSONObject(KEY)
        if(g==null){require(!configuration.has(KEY)&&!request.has(KEY));return}
        require(p.same(g,request.getJSONObject(KEY))&&g.keys().asSequence().toSet()==setOf("schema","sourceProfile","targetProfile","sourceNamespace","sourceRevision",
            "sourceTargetNamespace","job","requestDigest","acceptedCandidateSha256","acceptedCodec","holdoutPolicy"))
        require(g.getString("schema")==SCHEMA&&g.getString("holdoutPolicy")==POLICY&&g.getString("targetProfile")==sourceProfile&&
            setOf(g.getString("targetProfile"),g.getString("sourceProfile"))==setOf("E01","E02")&&sourceProfile==request.getString("derivative")&&
            request.getString("mode")=="original"&&!request.has("incrementalParent")&&g.getString("sourceTargetNamespace")!=request.getString("namespace")&&asciiId(g.getString("job")))
        require(listOf("sourceNamespace","sourceTargetNamespace").all{p.uuid.matches(g.getString(it))}&&
            listOf("sourceRevision","requestDigest","acceptedCandidateSha256","acceptedCodec").all{p.sha.matches(g.getString(it))})
    }

    private fun donorPlan(c:Context,g:NexusNativeAcquisition.Grant):String?{
        val binding=g.bindings.optJSONObject("artwork")?:return null
        val row=NexusNativePreparation.read(c,binding.getString("jobId"))?:return null
        val frontier=row.getJSONObject("frontier");val proof=frontier.getJSONObject("admission")
        if(frontier.getString("snapshotId")!=binding.getString("snapshotId")||frontier.getJSONObject("inventory").getString("inventoryId")!=binding.getString("inventoryId")||
            proof.getString("digest")!=binding.getString("selectionDigest")||proof.getString("revision")!=binding.getString("snapshotRevision")||
            proof.getLong("count")!=binding.getLong("selectionCount")||proof.getJSONObject("artworkPartition").getString("role")!="construction")return null
        return proof.getJSONObject("artworkPartition").getString("plan")
    }

    @Synchronized fun choose(c:Context,seed:NexusIndependentArtworkSeed.Edition,target:String,account:String,capture:String,targetPlan:String,
                             signal:CancellationSignal):JSONObject?{
        val profile=seed.profile;require(profile in setOf("E01","E02")&&p.sha.matches(targetPlan))
        val scope=JSONObject().put("targetProfile",profile).put("target",target).put("sourceRevision",seed.revision)
            .put("account",account).put("capture",capture).put("targetPlan",targetPlan)
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-artwork-visual-foundation").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
        val file=AtomicFile(File(dir,p.digest(scope)+".signed"))
        NexusPhoneReview.load(file)?.let{saved->
            require(p.same(saved.getJSONObject("scope"),scope))
            return saved.optJSONObject("grant")
        }
        // An existing target or any previously started job keeps its own
        // origin. Never switch an accepted target or overwrite its learning.
        val untouched=NexusIntegratedExecutables.acquisition(c,profile)==null&&!NexusIntegratedExecutables.hasRetainedState(c,profile)&&
            NexusNativeAcquisitionJobs.records(c).none{it.optString("targetDerivative")==profile}
        if(!untouched)return null
        val other=if(profile=="E01")"E02" else "E01"
        fun resolve():JSONObject?{
            val pin=NexusIntegratedExecutables.acceptedCorpusHead(c,other)?:return null
            val row=NexusNativeAcquisitionJobs.records(c).firstOrNull{r->r.optString("targetDerivative")==other&&r.optString("state")=="boundary"&&
                r.optJSONObject("preparedLibrary")?.optString("account")==account&&r.optJSONObject("receipt")?.optString("phase")=="complete"&&
                r.getJSONObject("receipt").optJSONObject("privateCandidate")?.optString("sha256")==pin.sha}?:return null
            val candidate=row.getJSONObject("receipt").getJSONObject("privateCandidate")
            if(!candidate.getBoolean("signedCandidateReopened")||candidate.getString("profile")!=other)return null
            val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal);val bind=candidate.getJSONObject("binding")
            require(g.sourceProfile==other&&g.namespace==bind.getString("sourceNamespace")&&g.revision==bind.getString("sourceRevision")&&
                g.job==bind.getString("job")&&g.request.getString("namespace")==bind.getString("targetNamespace"))
            val keys=g.trust.trust.getJSONObject("trustedKeys").getJSONArray(g.namespace)
            // The same exact current local owner signer must have authorized
            // the other source journal; no arbitrary foreign trust import.
            if(keys.length()!=1||keys.getString(0)!=seed.publicKey||NexusExecutableKeys.retainedPublicKey(c)!=seed.publicKey)return null
            val donorPlan=donorPlan(c,g)?:return null
            if(!NexusArtworkPartitions.foundationPopulation(c,donorPlan,targetPlan,signal))return null
            val root=File(c.noBackupFilesDir.canonicalFile,"asterion-native-acquisition-work/"+g.revision+"/"+g.job)
            if(!root.isDirectory||root.canonicalFile!=root.absoluteFile||!File(root,"CURRENT").isFile)return null
            val codec=NexusVisualKnowledge.read(c,pin,signal){native->
                val observed=JSONObject(native.request(JSONObject().put("method","nativeCanvas").put("mode","inspect").put("expected",pin.revision)
                    .put("artworkStudio",true).put("artworkSubjectLocalizer",true).toString()))
                require(observed.getString("revision")==pin.revision)
                observed.optJSONObject("artworkSubjectLocalizer")?.optString("codec")?.takeIf(p.sha::matches)
            }?:return null
            require(NexusIntegratedExecutables.acceptedCorpusHead(c,other)==pin)
            return JSONObject().put("schema",SCHEMA).put("sourceProfile",other).put("targetProfile",profile).put("sourceNamespace",g.namespace)
                .put("sourceRevision",g.revision).put("sourceTargetNamespace",bind.getString("targetNamespace")).put("job",g.job)
                .put("requestDigest",bind.getString("requestDigest")).put("acceptedCandidateSha256",pin.sha).put("acceptedCodec",codec).put("holdoutPolicy",POLICY)
        }
        val grant=try{resolve()}catch(error:Exception){signal.throwIfCanceled();null}
        // Even an independent decision is frozen for this fresh source so an
        // unrelated later donor acceptance cannot create a second target job.
        NexusPhoneReview.save(file,JSONObject().put("scope",scope).put("grant",grant?:JSONObject.NULL))
        return grant
    }
    fun bind(trust:JSONObject,configuration:JSONObject,request:JSONObject,selected:JSONObject,publicKey:String){
        configuration.put(KEY,p.copy(selected));request.put(KEY,p.copy(selected))
        val namespace=selected.getString("sourceNamespace")
        val keys=trust.getJSONObject("trustedKeys")
        require(!keys.has(namespace)||p.canonical(keys.getJSONArray(namespace))==p.canonical(JSONArray(listOf(publicKey))))
        keys.put(namespace,JSONArray(listOf(publicKey)))
        validate(configuration,request,request.getString("derivative"))
    }
}
